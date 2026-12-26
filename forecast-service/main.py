# -*- coding: utf-8 -*-
"""
机器学习需求预测微服务（FastAPI）
定位：内部服务（只在服务器内网运行，端口 8000，不直接暴露给前端浏览器和供应商！）
Java 后端 demand-service 通过 OpenFeign 调用本服务：
  - GET  /health   健康检查（用于监控与答辩演示“微服务存活状态”）
  - POST /predict  执行 LightGBM + Holt-Winters + SMA + WMA 四模型预测与滚动回测对比
  - POST /train    预热/强制重训练指定物料模型并返回模型版本号与特征重要性

启动方式（在 forecast-service 目录下）：
  .venv/Scripts/python.exe -m uvicorn main:app --host 127.0.0.1 --port 8000 --workers 1
"""
import time
from typing import List, Optional

from fastapi import FastAPI, Header, HTTPException
from pydantic import BaseModel, Field

from model import run_full_forecast

app = FastAPI(title="供应链需求预测 ML 微服务", version="1.0.0")

# 内部共享调用密钥（防内网其他无关程序乱调训练接口；Java 端在配置文件中配置同一个值）
INTERNAL_API_KEY = "sc-internal-ml-key-2026"

START_TIME = time.time()


class HistoryItem(BaseModel):
    month: str = Field(..., description="月份 YYYY-MM", examples=["2026-01"])
    qty: float = Field(..., ge=0, description="当月真实领料出库消耗量", examples=[350.0])


class PredictRequest(BaseModel):
    materialId: int = Field(..., description="物料ID")
    materialCode: Optional[str] = Field(None, description="物料编码")
    category: Optional[str] = Field(None, description="物料分类")
    safetyStock: float = Field(100.0, ge=0, description="安全库存（历史不足兜底用）")
    windowMonths: int = Field(3, ge=2, le=12, description="移动平均滑动窗口月数 k")
    horizonMonths: int = Field(1, ge=1, le=3, description="预测未来几个月")
    history: List[HistoryItem] = Field(default_factory=list, description="历史月度消耗序列（按时间升序）")
    forceRetrain: bool = Field(True, description="是否强制重新训练（False 时优先使用历史指纹缓存）")


@app.get("/health")
def health():
    return {
        "status": "UP",
        "service": "forecast-ml-service",
        "models": ["LightGBM", "Holt-Winters", "SMA", "WMA"],
        "uptimeSeconds": int(time.time() - START_TIME),
    }


@app.post("/predict")
def predict(req: PredictRequest, x_internal_key: Optional[str] = Header(None)):
    if x_internal_key != INTERNAL_API_KEY:
        raise HTTPException(status_code=403, detail="内部预测服务鉴权失败：请求头 X-Internal-Key 不正确")
    payload = req.model_dump()
    data = run_full_forecast(payload)
    return {"code": 0, "message": "success", "data": data}


@app.post("/train")
def train(req: PredictRequest, x_internal_key: Optional[str] = Header(None)):
    if x_internal_key != INTERNAL_API_KEY:
        raise HTTPException(status_code=403, detail="内部预测服务鉴权失败：请求头 X-Internal-Key 不正确")
    payload = req.model_dump()
    payload["forceRetrain"] = True
    data = run_full_forecast(payload)
    lgb = data["lightgbm"]
    return {
        "code": 0,
        "message": "模型训练完成",
        "data": {
            "materialId": data["materialId"],
            "modelName": "LIGHTGBM",
            "modelVersion": lgb["modelVersion"],
            "trained": lgb["available"],
            "trainRows": max(0, data["historyMonths"] - 3),
            "reason": lgb.get("fallbackReason") if not lgb["available"] else "训练成功",
            "featureImportance": data["featureImportance"],
            "backtest": {"mae": lgb["mae"], "rmse": lgb["rmse"], "wape": lgb["wape"]},
        },
    }
