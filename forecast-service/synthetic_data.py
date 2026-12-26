# -*- coding: utf-8 -*-
"""
合成月度消耗数据生成器（论文实验可复现，固定随机种子 seed=42）
用途：在还没有导入真实业务流水数据时，为 LightGBM / Holt-Winters / SMA / WMA 对比实验生成带业务规律的 24~36 个月历史数据。
生成规律（论文“实验数据集说明”小节可如实引用）：
  Y_t = 基础消耗 * (1 + 月度趋势) + 年季节振幅 * sin(2π*(月份 + 相位)/12) + 促销脉冲(每年 3、6、11 月大促备货) + 高斯随机噪声
"""
import csv
import os
import random
import math


MATERIALS = [
    # (materialId, code, name, category, base_qty, safety_stock, trend_per_month, seasonal_amp)
    (1, "M-1001", "铝合金外壳", "结构件", 320, 100, 0.012, 55),
    (2, "M-1002", "精密轴承 6204", "传动件", 480, 200, 0.008, 60),
    (3, "M-1003", "伺服电机驱动器", "电气件", 45, 20, 0.015, 8),
    (4, "M-1004", "不锈钢内六角螺丝 M6", "标准件", 1200, 400, 0.004, 150),
    (5, "M-1005", "绝缘PCB基板", "电子料", 260, 80, -0.003, 40),
]


def generate_months(count):
    months = []
    y, m = 2024, 1  # 从 2024-01 起连续生成 count 个月
    for _ in range(count):
        months.append(f"{y:04d}-{m:02d}")
        m += 1
        if m > 12:
            y += 1
            m = 1
    return months


def generate_series(base_qty, trend_per_month, seasonal_amp, count=30, noise_ratio=0.10, seed=42):
    rng = random.Random(seed)
    months = generate_months(count)
    result = []
    for t, mstr in enumerate(months):
        month_num = int(mstr.split('-')[1])
        trend = base_qty * trend_per_month * t
        seasonal = seasonal_amp * math.sin(2 * math.pi * (month_num + 2) / 12.0)
        # 每年 3、6、11 月产线备货高峰脉冲
        promo = base_qty * 0.18 if month_num in (3, 6, 11) else 0.0
        noise = rng.gauss(0, base_qty * noise_ratio)
        qty = max(5.0, round(base_qty + trend + seasonal + promo + noise, 1))
        result.append({"month": mstr, "qty": qty})
    return result


def write_csv(path, count=30):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, 'w', encoding='utf-8-sig', newline='') as f:
        w = csv.writer(f)
        w.writerow(['material_id', 'material_code', 'material_name', 'month', 'qty'])
        for mid, code, name, cat, base, ss, trend, amp in MATERIALS:
            s = generate_series(base, trend, amp, count=count, seed=42 + mid)
            for row in s:
                w.writerow([mid, code, name, row['month'], row['qty']])
    return path


if __name__ == '__main__':
    out = os.path.join(os.path.dirname(__file__), 'data', 'synthetic_demand.csv')
    p = write_csv(out)
    print('Synthetic dataset written:', p)
