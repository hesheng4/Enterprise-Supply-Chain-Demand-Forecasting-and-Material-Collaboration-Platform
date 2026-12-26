# -*- coding: utf-8 -*-
"""
需求预测核心算法模块（Python 机器学习预测微服务）
模型组合：
  1. LightGBM 梯度提升树回归（机器学习主模型，使用滞后特征 lag1/2/3、滚动均值、月份周期特征）
  2. Holt-Winters 季节/趋势指数平滑（统计模型基线）
  3. SMA 简单移动平均 / WMA 加权移动平均（1:2:3 权重，简单基线 & Java 侧降级兜底算法同源口径）
评估方法：滚动一步（Walk-forward / Rolling-origin）样本外回测，严格用 t 时刻之前的数据预测 t 时刻，绝不偷看未来数据（防数据泄漏）。
"""
import hashlib
import math
import time
import warnings
from datetime import datetime

import numpy as np
from lightgbm import LGBMRegressor
from statsmodels.tsa.holtwinters import ExponentialSmoothing

warnings.filterwarnings("ignore", category=FutureWarning)
warnings.filterwarnings("ignore", category=UserWarning)

FEATURE_LABELS = {
    "lag_1": "最近 1 个月消耗量(lag1)",
    "lag_2": "前 2 个月消耗量(lag2)",
    "lag_3": "前 3 个月消耗量(lag3)",
    "roll_mean_3": "近 3 个月平均消耗",
    "month_sin": "月份季节特征 sin(2πm/12)",
    "month_cos": "月份周期特征 cos(2πm/12)",
    "trend_idx": "时间趋势序号",
}

# 简单的内存模型缓存：key = md5(materialId + 历史数值序列)，避免同一物料历史没变时反复重训
_MODEL_CACHE = {}


def _parse_month_num(month_str):
    """'2025-07' -> (2025, 7)"""
    parts = str(month_str).strip().split('-')
    return int(parts[0]), int(parts[1])


def _next_month_str(month_str):
    y, m = _parse_month_num(month_str)
    m += 1
    if m > 12:
        y += 1
        m = 1
    return f"{y:04d}-{m:02d}"


def _clean_series(history):
    """把 [{month:'YYYY-MM', qty:123.4}, ...] 清洗成按月份升序的月份数组与数量数组（同月合并求和）"""
    agg = {}
    for item in history or []:
        m = str(item.get("month", ""))[:7]
        if len(m) != 7 or m[4] != '-':
            continue
        _parse_month_num(m)  # 校验日期格式合法
        q = float(item.get("qty", 0.0))
        agg[m] = agg.get(m, 0.0) + max(0.0, q)  # 消耗量不为负
    months = sorted(agg.keys())
    values = np.array([agg[m] for m in months], dtype=float)
    return months, values


def compute_metrics(actuals, preds):
    """计算 MAE、RMSE、WAPE（不用 MAPE，避免真实需求为 0 时除零崩溃）"""
    if not actuals:
        return {"mae": 0.0, "rmse": 0.0, "wape": 0.0}
    a = np.array(actuals, dtype=float)
    p = np.array(preds, dtype=float)
    abs_err = np.abs(a - p)
    mae = float(np.mean(abs_err))
    rmse = float(np.sqrt(np.mean((a - p) ** 2)))
    denom = float(np.sum(a))
    wape = float(np.sum(abs_err) / denom * 100.0) if denom > 1e-6 else 0.0
    return {"mae": round(mae, 2), "rmse": round(rmse, 2), "wape": round(wape, 2)}


def sma_forecast(arr, k=3):
    return float(np.mean(arr[-k:]))


def wma_forecast(arr, k=3):
    """权重比例 1:2:3（k 可配，权重为 1..k 归一化），k=3 时即 1/6, 2/6, 3/6"""
    w = np.arange(1, k + 1, dtype=float)
    w = w / np.sum(w)
    return float(np.dot(arr[-k:], w))


def moving_average_backtest(values, k, kind="SMA", max_backtests=10):
    n = len(values)
    if n < k + 1:
        return None  # 样本太少，连一次回测都做不了
    start_t = max(k, n - max_backtests)
    actuals, preds = [], []
    for t in range(start_t, n):
        window = values[t - k:t]
        p = float(np.mean(window)) if kind == "SMA" else wma_forecast(values[:t], k)
        actuals.append(values[t])
        preds.append(p)
    return compute_metrics(actuals, preds)


# ---------------- LightGBM 特征工程（严格无未来数据泄漏） ----------------
def _make_features(values_before_t, t_index, month_int):
    """
    根据 t 时刻之前的历史序列 values_before_t（长度 >= 3）构造预测 t 的特征向量。
    month_int 为被预测月份 t 的公历月份（1~12），用正弦余弦编码避免把 12 月和 1 月当成距离很远。
    """
    lag1 = float(values_before_t[-1])
    lag2 = float(values_before_t[-2])
    lag3 = float(values_before_t[-3])
    roll_mean_3 = float(np.mean(values_before_t[-3:]))
    rad = 2.0 * math.pi * month_int / 12.0
    return [lag1, lag2, lag3, roll_mean_3, math.sin(rad), math.cos(rad), float(t_index)]


FEATURE_NAMES = list(FEATURE_LABELS.keys())


def _month_int_at(months, t):
    if t < len(months):
        return _parse_month_num(months[t])[1]
    # t >= len(months) 说明在预测未来月份：用最后一个历史月份往后推算 (t - n) 个月
    extra = t - len(months) + 1
    m_str = months[-1]
    for _ in range(extra):
        m_str = _next_month_str(m_str)
    return _parse_month_num(m_str)[1]


def train_lgbm(values, months, window_months=3):
    t0 = time.time()
    X, y = [], []
    for t in range(3, len(values)):
        X.append(_make_features(values[:t], t, _month_int_at(months, t)))
        y.append(values[t])
    model = LGBMRegressor(
        n_estimators=120,
        learning_rate=0.05,
        max_depth=3,
        num_leaves=8,          # 限制叶子数防止小样本过拟合（供应链月度样本只有几十条！）
        min_child_samples=3,
        reg_lambda=1.0,        # L2 正则化防过拟合
        random_state=42,
        verbose=-1,
        n_jobs=2,              # 限制线程数，避免多微服务并发压测时 CPU 抢占飙高
    )
    model.fit(np.array(X), np.array(y))
    train_ms = int(round((time.time() - t0) * 1000))
    return model, train_ms, len(X)


def lgbm_backtest(values, months, max_backtests=8):
    """对每个回测点 t，只用 y[:t] 训练一个新 LightGBM 模型预测 y[t]（严格样本外滚动验证）"""
    n = len(values)
    if n < 8:  # 最少 8 个月数据才具备 5 条训练样本 + 回测空间，否则模型毫无意义
        return None
    start_t = max(5, n - max_backtests)
    actuals, preds = [], []
    for t in range(start_t, n):
        X, y = [], []
        for i in range(3, t):
            X.append(_make_features(values[:i], i, _month_int_at(months, i)))
            y.append(values[i])
        model = LGBMRegressor(
            n_estimators=120, learning_rate=0.05, max_depth=3, num_leaves=8,
            min_child_samples=3, reg_lambda=1.0, random_state=42, verbose=-1, n_jobs=2,
        )
        model.fit(np.array(X), np.array(y))
        x_pred = np.array([_make_features(values[:t], t, _month_int_at(months, t))])
        p = max(0.0, float(model.predict(x_pred)[0]))
        actuals.append(values[t])
        preds.append(p)
    return compute_metrics(actuals, preds)


def predict_lgbm_future(values, months, horizon=1):
    X, y = [], []
    for t in range(3, len(values)):
        X.append(_make_features(values[:t], t, _month_int_at(months, t)))
        y.append(values[t])
    model = LGBMRegressor(
        n_estimators=120, learning_rate=0.05, max_depth=3, num_leaves=8,
        min_child_samples=3, reg_lambda=1.0, random_state=42, verbose=-1, n_jobs=2,
    )
    model.fit(np.array(X), np.array(y))

    # 特征重要性（Gain 归一化百分比）
    raw_imp = model.booster_.feature_importance(importance_type="gain")
    total_imp = float(np.sum(raw_imp)) or 1.0
    imp_list = [
        {"feature": FEATURE_NAMES[i], "label": FEATURE_LABELS[FEATURE_NAMES[i]], "importance": round(float(raw_imp[i]) / total_imp * 100.0, 2)}
        for i in range(len(FEATURE_NAMES))
    ]
    imp_list.sort(key=lambda d: d["importance"], reverse=True)

    # 递归多步预测（第 2 步用第 1 步的预测值作为 lag_1）
    extended = list(values)
    path = []
    n = len(values)
    for h in range(horizon):
        t = n + h
        m_int = _month_int_at(months, t)
        feat = np.array([_make_features(np.array(extended), t, m_int)])
        p = max(0.0, float(model.predict(feat)[0]))
        path.append(round(p, 2))
        extended.append(p)
    return path, imp_list[:5], model


# ---------------- Holt-Winters 指数平滑 ----------------
def holt_winters_forecast_and_backtest(values, max_backtests=8):
    n = len(values)
    use_seasonal = n >= 24  # 季节模型至少需要 2 个完整季节周期（2×12=24 个月）
    note = "加法季节 Holt-Winters（季节周期 12 个月）" if use_seasonal else "历史不足 24 个月，采用 Holt 双参数线性趋势模型（不含季节项）"
    if n < 8:
        return None, note

    def _fit_predict(arr, steps=1):
        try:
            with warnings.catch_warnings():
                warnings.simplefilter("ignore")
                if use_seasonal:
                    m = ExponentialSmoothing(arr, trend="add", seasonal="add", seasonal_periods=12,
                                             initialization_method="estimated").fit(optimized=True, remove_bias=True)
                else:
                    m = ExponentialSmoothing(arr, trend="add", seasonal=None,
                                             initialization_method="estimated").fit(optimized=True, remove_bias=True)
                fc = m.forecast(steps)
                return max(0.0, float(fc[-1]))
        except Exception:
            # 极端序列拟合不收敛时回退为 Holt 非季节线性趋势，再不行回退为最近值
            try:
                with warnings.catch_warnings():
                    warnings.simplefilter("ignore")
                    m = ExponentialSmoothing(arr, trend="add", seasonal=None, initialization_method="estimated").fit()
                    return max(0.0, float(m.forecast(steps)[-1]))
            except Exception:
                return max(0.0, float(arr[-1]))

    start_t = max(6, n - max_backtests)
    actuals, preds = [], []
    for t in range(start_t, n):
        preds.append(_fit_predict(values[:t], 1))
        actuals.append(values[t])
    metrics = compute_metrics(actuals, preds)
    future_p = round(_fit_predict(values, 1), 2)
    metrics["predictQty"] = future_p
    return metrics, note


def run_full_forecast(payload):
    """
    执行完整预测计算并返回统一结构（供 FastAPI /predict 接口返回给 Java demand-service）
    payload 字段：materialId, materialCode, category, safetyStock, windowMonths, horizonMonths, history, forceRetrain
    """
    t_start = time.time()
    material_id = int(payload.get("materialId", 1))
    safety_stock = float(payload.get("safetyStock", 100.0))
    k = int(payload.get("windowMonths", 3) or 3)
    if k < 2:
        k = 2
    if k > 12:
        k = 12
    horizon = max(1, min(3, int(payload.get("horizonMonths", 1) or 1)))
    force = bool(payload.get("forceRetrain", True))

    months, values = _clean_series(payload.get("history"))
    n = len(values)
    next_month = _next_month_str(months[-1]) if n > 0 else datetime.now().strftime("%Y-%m")

    # 历史连移动平均窗口都不够时：按 BR-FCT-04 用安全库存*1.2 兜底
    insufficient_all = n < k

    # 1) SMA 与 WMA（基线，永远可算）
    sma_pred = round(sma_forecast(values, k), 2) if n >= k else round(math.ceil(safety_stock * 1.2), 2)
    wma_pred = round(wma_forecast(values, k), 2) if n >= k else round(math.ceil(safety_stock * 1.2), 2)
    sma_metrics = moving_average_backtest(values, k, "SMA") or {"mae": 0.0, "rmse": 0.0, "wape": 0.0}
    wma_metrics = moving_average_backtest(values, k, "WMA") or {"mae": 0.0, "rmse": 0.0, "wape": 0.0}
    sma_res = {**sma_metrics, "predictQty": sma_pred, "available": True, "modelVersion": "sma_baseline"}
    wma_res = {**wma_metrics, "predictQty": wma_pred, "available": True, "modelVersion": "wma_1_2_3"}

    # 2) LightGBM（机器学习主模型）
    hist_hash = hashlib.md5(f"{material_id}:{','.join(str(round(v, 3)) for v in values)}".encode()).hexdigest()[:12]
    model_version = f"lgb_{hist_hash}"
    lgb_res = None
    feature_importance = []
    lgb_metrics = lgbm_backtest(values, months) if n >= 8 else None
    if n >= 8:
        cache_key = f"{material_id}:{hist_hash}:{horizon}"
        cached = _MODEL_CACHE.get(cache_key) if not force else None
        if cached is not None:
            path, feature_importance = cached
            train_ms = 0
        else:
            t_train0 = time.time()
            path, feature_importance, _ = predict_lgbm_future(values, months, horizon)
            train_ms = int(round((time.time() - t_train0) * 1000))
            _MODEL_CACHE[cache_key] = (path, feature_importance)
            if len(_MODEL_CACHE) > 200:
                _MODEL_CACHE.clear()
        lgb_metrics = lgb_metrics or {"mae": 0.0, "rmse": 0.0, "wape": 0.0}
        lgb_res = {
            **lgb_metrics,
            "predictQty": path[0],
            "forecastPath": path,
            "available": True,
            "modelVersion": model_version,
        }
    else:
        # 历史不足 8 个月无法训练有效 ML：返回兜底值并标记 available=False
        fallback_p = wma_pred if n >= k else round(math.ceil(safety_stock * 1.2), 2)
        lgb_res = {
            "predictQty": fallback_p, "mae": 0.0, "rmse": 0.0, "wape": 0.0,
            "available": False, "modelVersion": "fallback_baseline",
            "fallbackReason": f"历史有效月份仅 {n} 个，少于 LightGBM 最小训练样本要求（8 个月），本次未启用 ML 模型，展示 WMA 基线建议"
        }

    # 3) Holt-Winters（统计基线）
    hw, hw_note = holt_winters_forecast_and_backtest(values)
    if hw is None:
        hw_res = {
            "predictQty": wma_pred, "mae": 0.0, "rmse": 0.0, "wape": 0.0,
            "available": False, "modelVersion": "fallback_baseline",
            "fallbackReason": f"历史仅 {n} 个月，不足以拟合 Holt-Winters，回退展示 WMA 基线"
        }
    else:
        hw_res = {**hw, "available": True, "modelVersion": "hw_additive", "note": hw_note}

    # 推荐模型规则：仅在 LightGBM 可用（available=True）且有回测样本时参与“最优模型”推荐，按 WAPE 最小且 MAE 非并列 0 选取
    candidates = []
    if lgb_res["available"] and (lgb_res["wape"] > 0 or lgb_res["mae"] > 0):
        candidates.append(("LIGHTGBM", lgb_res["wape"]))
    if hw_res["available"] and (hw_res["wape"] > 0 or hw_res["mae"] > 0):
        candidates.append(("HOLT_WINTERS", hw_res["wape"]))
    if n >= k:
        candidates.append(("SMA", sma_res["wape"]))
        candidates.append(("WMA", wma_res["wape"]))
    recommended = sorted(candidates, key=lambda x: x[1])[0][0] if candidates else "WMA"
    best_of = max(candidates, key=lambda x: x[1])[0] if candidates else "WMA"

    lim_parts = [
        "机器学习与统计模型均基于历史领料出库数据拟合，不能预知突发政策变化或客户取消大单；"
        "本结果仅为采购申请建议（Human-in-the-loop），需计划员确认并经非本人评审后方可生效。"
    ]
    if n < 24:
        lim_parts.append("当前历史月份不足 24 个月（未满 2 个完整年季节周期），季节模型结论仅供参考。")
    if insufficient_all:
        lim_parts.append(f"历史数据不足移动平均窗口 {k} 个月，已采用安全库存×1.2 兜底建议。")
    limitations = " ".join(lim_parts)

    return {
        "materialId": material_id,
        "forecastMonth": next_month,
        "windowMonths": k,
        "historyMonths": n,
        "monthlyUsage": [{"month": m, "qty": round(float(v), 2)} for m, v in zip(months, values)],
        "lightgbm": lgb_res,
        "holtWinters": hw_res,
        "sma": sma_res,
        "wma": wma_res,
        "recommendedModel": recommended,
        "featureImportance": feature_importance,
        "degradedByInsufficientData": insufficient_all,
        "limitations": limitations,
        "totalElapsedMs": int(round((time.time() - t_start) * 1000)),
    }
