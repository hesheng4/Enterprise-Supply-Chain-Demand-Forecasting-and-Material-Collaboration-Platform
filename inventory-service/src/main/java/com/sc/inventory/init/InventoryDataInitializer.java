package com.sc.inventory.init;

import com.sc.inventory.entity.StockBalance;
import com.sc.inventory.entity.StockTxn;
import com.sc.inventory.mapper.StockBalanceMapper;
import com.sc.inventory.mapper.StockTxnMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.Random;

@Component
public class InventoryDataInitializer implements CommandLineRunner {
    private static final Logger log = LoggerFactory.getLogger(InventoryDataInitializer.class);
    @Autowired
    private StockBalanceMapper balanceMapper;
    @Autowired
    private StockTxnMapper txnMapper;

    // 与 synthetic_data.py 同规律的合成参数：base, safety, trend_per_month, seasonal_amp, phase, promoFactor
    private static final double[][] SPECS = {
            {320, 120, 0.012, 55, 1, 0.28},
            {480, 200, 0.008, 60, 2, 0.24},
            {45, 20, 0.015, 8, 1, 0.30},
            {1200, 400, 0.004, 150, 3, 0.22},
            {260, 80, -0.003, 40, 4, 0.26}
    };

    @Override
    @Transactional
    public void run(String... args) {
        if (txnMapper.selectCount(null) > 0 || balanceMapper.selectCount(null) > 0) return;
        YearMonth endMonth = YearMonth.now().minusMonths(1); // 最近完整月为上个月，共连续 30 个月历史
        DateTimeFormatter ymFmt = DateTimeFormatter.ofPattern("yyyy-MM");
        Random random = new Random(42);

        for (int mIdx = 0; mIdx < SPECS.length; mIdx++) {
            long materialId = mIdx + 1L;
            double base = SPECS[mIdx][0], trend = SPECS[mIdx][2], amp = SPECS[mIdx][3];
            double phase = SPECS[mIdx][4], promo = SPECS[mIdx][5];
            double balance = base * 2.5; // 初始账面库存充足
            for (int t = 0; t < 30; t++) {
                YearMonth ym = endMonth.minusMonths(29 - t);
                double sin = Math.sin(2 * Math.PI * (ym.getMonthValue() + phase) / 12.0);
                double pulse = (ym.getMonthValue() == 3 || ym.getMonthValue() == 6 || ym.getMonthValue() == 11) ? base * promo : 0;
                double noise = (random.nextGaussian() * amp * 0.35);
                double qty = Math.max(base * 0.3, base * (1 + trend * t) + amp * sin + pulse + noise);
                qty = BigDecimal.valueOf(qty).setScale(1, RoundingMode.HALF_UP).doubleValue();

                // 每 3 个月一次补货入库，保持账面余额在合理区间
                if (t % 3 == 0) {
                    double inQty = BigDecimal.valueOf(base * 2.8).setScale(1, RoundingMode.HALF_UP).doubleValue();
                    balance += inQty;
                    StockTxn in = new StockTxn();
                    in.setTxnNo("TXS" + materialId + "I" + String.format("%02d", t));
                    in.setIdempotencyKey("SEED_IN_" + materialId + "_" + ym.format(ymFmt));
                    in.setMaterialId(materialId); in.setChangeType("IN");
                    in.setQuantity(BigDecimal.valueOf(inQty)); in.setAfterQty(BigDecimal.valueOf(balance).setScale(1, RoundingMode.HALF_UP));
                    in.setBizType("PO_RECEIPT"); in.setBizNo("INIT-STOCK");
                    in.setRemark("历史期初及周期补货入库（合成演示数据）");
                    in.setCreatedAt(ym.atDay(2).atTime(9, 0));
                    txnMapper.insert(in);
                }
                double safety = SPECS[mIdx][1];
                if (balance - qty < safety * 0.8) {
                    double extraIn = BigDecimal.valueOf(base * 2.0).setScale(1, RoundingMode.HALF_UP).doubleValue();
                    balance += extraIn;
                    StockTxn extra = new StockTxn();
                    extra.setTxnNo("TXS" + materialId + "R" + String.format("%02d", t));
                    extra.setIdempotencyKey("SEED_REPLENISH_" + materialId + "_" + ym.format(ymFmt));
                    extra.setMaterialId(materialId); extra.setChangeType("IN");
                    extra.setQuantity(BigDecimal.valueOf(extraIn)); extra.setAfterQty(BigDecimal.valueOf(balance).setScale(1, RoundingMode.HALF_UP));
                    extra.setBizType("PO_RECEIPT"); extra.setBizNo("INIT-STOCK");
                    extra.setRemark("低水位保护性补货入库（合成演示数据）");
                    extra.setCreatedAt(ym.atDay(19).atTime(9, 0));
                    txnMapper.insert(extra);
                }
                balance -= qty;
                StockTxn out = new StockTxn();
                out.setTxnNo("TXS" + materialId + "O" + String.format("%02d", t));
                out.setIdempotencyKey("SEED_OUT_" + materialId + "_" + ym.format(ymFmt));
                out.setMaterialId(materialId); out.setChangeType("OUT");
                out.setQuantity(BigDecimal.valueOf(qty));
                out.setAfterQty(BigDecimal.valueOf(balance).setScale(1, RoundingMode.HALF_UP));
                out.setBizType("ISSUE_OUT"); out.setBizNo("MONTHLY-OUT");
                out.setOperatorId(2L);
                out.setRemark("历史月度领料出库汇总（合成演示数据，月份 " + ym.format(ymFmt) + "）");
                out.setCreatedAt(ym.atDay(20).atTime(10, 0));
                txnMapper.insert(out);
            }
            // 期末余额校准：M-1001 通过一笔演示期初出库调整到 90 以便开箱触发缺料预警，其余物料不低于 1.5 倍安全库存
            double target = mIdx == 0 ? 90.0 : Math.max(balance, SPECS[mIdx][1] * 1.5);
            double diff = BigDecimal.valueOf(target - balance).setScale(1, RoundingMode.HALF_UP).doubleValue();
            if (Math.abs(diff) >= 0.1) {
                StockTxn adj = new StockTxn();
                adj.setTxnNo("TXS" + materialId + "ADJ");
                adj.setIdempotencyKey("SEED_ADJ_" + materialId);
                adj.setMaterialId(materialId); adj.setChangeType(diff > 0 ? "IN" : "OUT");
                adj.setQuantity(BigDecimal.valueOf(Math.abs(diff)));
                balance += diff;
                adj.setAfterQty(BigDecimal.valueOf(balance).setScale(1, RoundingMode.HALF_UP));
                adj.setBizType("ADJUST"); adj.setBizNo("INIT-ADJUST");
                adj.setRemark(diff < 0 ? "期初演示库存校准（构造低水位预警场景）" : "期初演示库存校准");
                adj.setCreatedAt(LocalDateTime.now().minusDays(1));
                txnMapper.insert(adj);
            }
            double finalOnHand = BigDecimal.valueOf(balance).setScale(1, RoundingMode.HALF_UP).doubleValue();
            StockBalance sb = new StockBalance();
            sb.setMaterialId(materialId); sb.setOnHandQty(BigDecimal.valueOf(finalOnHand));
            sb.setVersion(1); sb.setUpdatedAt(LocalDateTime.now());
            balanceMapper.insert(sb);
        }
        log.info("已初始化 5 种物料共 30 个月的领料出库历史流水（含趋势/季节/促销脉冲）与期初库存余额");
    }
}
