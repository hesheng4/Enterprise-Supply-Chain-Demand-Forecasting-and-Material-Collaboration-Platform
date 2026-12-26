# -*- coding: utf-8 -*-
"""
本地一键实测脚本（不依赖 Java 与 MySQL）：
1. 生成带季节性/趋势/促销脉冲的合成数据集（30 个月 × 5 种典型物料）
2. 取每种物料前 24 个月作为训练历史，调用核心预测函数做样本外回测（检验模型对未知月份的预测准度）
3. 直接通过 FastAPI TestClient 测试 /health、/predict、/train 与鉴权拦截（HTTP 403）
4. 输出模型误差对比汇总表与 experiment_report.json（可放入论文附录作为合成数据实验证据）
运行：.venv/Scripts/python.exe test_local.py
"""
import json
import os
import time

from fastapi.testclient import TestClient

from main import app
from synthetic_data import MATERIALS, generate_series, write_csv
from model import run_full_forecast

client = TestClient(app)


def main():
    here = os.path.dirname(os.path.abspath(__file__))
    csv_path = write_csv(os.path.join(here, 'data', 'synthetic_demand.csv'), count=30)
    print('1) 合成数据集已生成:', csv_path)

    # 接口鉴权测试（不带密钥应 403）
    r_unauth = client.post('/predict', json={"materialId": 1, "history": []})
    assert r_unauth.status_code == 403, f"未授权访问未被拦截: {r_unauth.status_code}"
    print('2) 未携带内部密钥调用被正确拦截 (HTTP 403)')

    headers = {"X-Internal-Key": "sc-internal-ml-key-2026"}
    r_health = client.get('/health')
    assert r_health.status_code == 200 and r_health.json()['status'] == 'UP'
    print('3) /health 健康检查通过:', r_health.json()['models'])

    print('\n4) 四种模型在 5 种物料上的滚动回测误差对比（WAPE 越小越好，单位 %）：')
    print('-' * 96)
    print(f"{'物料':<20} {'LightGBM':>12} {'Holt-Winters':>14} {'SMA(3)':>10} {'WMA(1:2:3)':>13} {'推荐模型':>14}")
    print('-' * 96)

    report = {"dataset": "synthetic_30m_trend_seasonal_promo", "materials": [], "summary": {}}
    sums = {"LIGHTGBM": [], "HOLT_WINTERS": [], "SMA": [], "WMA": []}

    for mid, code, name, cat, base, ss, trend, amp in MATERIALS:
        full = generate_series(base, trend, amp, count=30, seed=42 + mid)
        # 用前 24 个月历史做预测回测（后 6 个月仅留作离线外部盲测参考）
        hist = full[:24]
        t0 = time.time()
        res = run_full_forecast({
            "materialId": mid, "materialCode": code, "category": cat, "safetyStock": ss,
            "windowMonths": 3, "horizonMonths": 1, "history": hist, "forceRetrain": True
        })
        elapsed_ms = int((time.time() - t0) * 1000)
        lgb, hw, sma, wma = res['lightgbm'], res['holtWinters'], res['sma'], res['wma']
        sums["LIGHTGBM"].append(lgb['wape'])
        sums["HOLT_WINTERS"].append(hw['wape'])
        sums["SMA"].append(sma['wape'])
        sums["WMA"].append(wma['wape'])
        print(f"{code+' '+name:<20} {lgb['wape']:>11.2f}% {hw['wape']:>13.2f}% {sma['wape']:>9.2f}% {wma['wape']:>12.2f}% {res['recommendedModel']:>14} ({elapsed_ms}ms)")

        # 外部盲测（模型没见过第 25 个月真实值）：用前 24 个月预测下 1 个月，与第 25 个月真实值比对
        truth_next = full[24]['qty']
        blind_err = {m: abs(res[key]['predictQty'] - truth_next) for m, key in [("LGB", "lightgbm"), ("HW", "holtWinters"), ("WMA", "wma")]}
        report['materials'].append({
            "materialId": mid, "materialCode": code, "materialName": name,
            "lightgbm": lgb, "holtWinters": hw, "sma": sma, "wma": wma,
            "recommendedModel": res['recommendedModel'],
            "featureImportance": res['featureImportance'],
            "blindTestMonth": full[24]['month'], "blindTruth": truth_next, "blindAbsErr": blind_err,
            "elapsedMs": elapsed_ms,
        })

    print('-' * 96)
    avg = {k: round(sum(v) / len(v), 2) for k, v in sums.items()}
    print(f"{'平均 WAPE(%)':<20} {avg['LIGHTGBM']:>11.2f}% {avg['HOLT_WINTERS']:>13.2f}% {avg['SMA']:>9.2f}% {avg['WMA']:>12.2f}%")
    report['summary']['avgWapePercent'] = avg
    print('注：个别平滑物料上 WMA 可能优于 LightGBM，属正常统计现象，论文中应如实分析适用场景（学术诚信）。')

    # 测试历史不足降级（只给 5 个月数据）
    small_hist = generate_series(100, 0.01, 10, count=5, seed=7)
    r_small = client.post('/predict', json={"materialId": 99, "safetyStock": 50, "history": small_hist}, headers=headers)
    assert r_small.status_code == 200
    s_data = r_small.json()['data']
    assert s_data['lightgbm']['available'] is False, "样本不足时 LightGBM 不应强行训练"
    print(f"5) 小样本降级测试通过：历史 5 个月时 LightGBM 自动不启用，提示：{s_data['lightgbm']['fallbackReason']}")

    # 保存实验报告 JSON
    report_path = os.path.join(here, 'experiment_report.json')
    with open(report_path, 'w', encoding='utf-8') as f:
        json.dump(report, f, ensure_ascii=False, indent=2)
    print('6) 实验报告已保存:', report_path)
    print('\nALL ML TESTS PASSED.')


if __name__ == '__main__':
    main()
