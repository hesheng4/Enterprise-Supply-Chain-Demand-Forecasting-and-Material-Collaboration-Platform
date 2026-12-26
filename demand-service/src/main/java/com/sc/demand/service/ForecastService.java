package com.sc.demand.service;

import com.sc.common.core.BizException;
import com.sc.common.core.Result;
import com.sc.common.core.UserContext;
import com.sc.demand.entity.ForecastRecord;
import com.sc.demand.feign.InventoryUsageClient;
import com.sc.demand.feign.MlForecastFeignClient;
import com.sc.demand.feign.SystemDictClient;
import com.sc.demand.mapper.ForecastRecordMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Service
public class ForecastService {
    private static final Logger log = LoggerFactory.getLogger(ForecastService.class);
    @Autowired
    private InventoryUsageClient inventoryUsageClient;
    @Autowired
    private SystemDictClient systemClient;
    @Autowired
    private MlForecastFeignClient mlForecastClient;
    @Autowired
    private ForecastRecordMapper forecastRecordMapper;

    @Value("${forecast.internal-api-key:sc-internal-ml-key-2026}")
    private String mlKey;

    private static final String[] FEATURES = {"lag_1", "lag_2", "lag_3", "roll_mean_3", "month_sin", "month_cos", "trend_idx"};

    @SuppressWarnings("unchecked")
    public Map<String, Object> analyze(Long materialId, int windowMonths, boolean forceRetrain) {
        int k = Math.min(12, Math.max(2, windowMonths));
        // 1. 查物料信息（system-service）
        Map<String, Object> mat = null;
        try {
            Result<List<Map<String, Object>>> mr = systemClient.batchMaterials(List.of(materialId));
            if (mr != null && mr.getData() != null && !mr.getData().isEmpty()) mat = mr.getData().get(0);
        } catch (Exception e) {
            throw new BizException(503, 50301, "物料主数据服务暂不可用，无法加载物料信息");
        }
        if (mat == null) throw BizException.notFound("物料不存在：ID " + materialId);

        // 2. 拉历史月度出库序列（inventory-service 真实 stock_txn 月度汇总）
        List<Map<String, Object>> monthlyUsage = new ArrayList<>();
        try {
            Result<List<Map<String, Object>>> hr = inventoryUsageClient.monthlyUsage(materialId, 30);
            if (hr != null && hr.getData() != null) {
                for (Map<String, Object> row : hr.getData()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("month", String.valueOf(row.get("month")));
                    m.put("qty", row.get("qty"));
                    monthlyUsage.add(m);
                }
            }
            monthlyUsage.sort((a, b) -> String.valueOf(a.get("month")).compareTo(String.valueOf(b.get("month"))));
        } catch (Exception e) {
            throw new BizException(503, 50301, "库存服务暂不可用，无法获取历史出库序列");
        }

        List<Double> hist = new ArrayList<>();
        for (Map<String, Object> m : monthlyUsage) hist.add(toD(m.get("qty")));
        BigDecimal safetyStock = mat.get("safetyStock") == null ? BigDecimal.valueOf(100) : new BigDecimal(String.valueOf(mat.get("safetyStock")));

        Map<String, Object> smaLocal = localBaseline(hist, k, true, safetyStock);
        Map<String, Object> wmaLocal = localBaseline(hist, k, false, safetyStock);

        // 3. 调用 Python ML 微服务（Feign + Resilience4j 5s 超时与熔断降级）
        Map<String, Object> mlData = null;
        String degradeReason = null;
        String forecastMonth = nextMonth(monthlyUsage.isEmpty() ? null : String.valueOf(monthlyUsage.get(monthlyUsage.size() - 1).get("month")));
        try {
            Map<String, Object> req = new HashMap<>();
            req.put("materialId", materialId);
            req.put("materialCode", mat.get("materialCode"));
            req.put("category", mat.get("category"));
            req.put("safetyStock", safetyStock);
            req.put("windowMonths", k);
            req.put("horizonMonths", 1);
            req.put("history", monthlyUsage);
            req.put("forceRetrain", forceRetrain);
            Result<Map<String, Object>> resp = mlForecastClient.predict(mlKey, req);
            if (resp != null && resp.getData() != null && !resp.getData().containsKey("__mlFallback") && resp.getCode() == 0) {
                mlData = resp.getData();
            } else {
                degradeReason = resp != null && resp.getData() != null && resp.getData().get("reason") != null
                        ? String.valueOf(resp.getData().get("reason")) : "ML 预测微服务响应异常";
            }
        } catch (Exception e) {
            degradeReason = "ML 预测微服务调用异常（" + e.getClass().getSimpleName() + "），已触发降级";
        }

        Map<String, Object> lightgbm;
        Map<String, Object> holtWinters;
        List<Map<String, Object>> featureImportance = new ArrayList<>();
        boolean mlAvailable = mlData != null;
        String limitations = "模型基于历史领料出库数据拟合，不能预知突发大单或供应中断；结果仅供采购建议，需人工确认并经非本人评审后生效（Human-in-the-loop）。";

        if (mlData != null) {
            lightgbm = cleanModelMap((Map<String, Object>) mlData.get("lightgbm"), false);
            holtWinters = cleanModelMap((Map<String, Object>) mlData.get("holtWinters"), true);
            if (mlData.get("forecastMonth") != null) forecastMonth = String.valueOf(mlData.get("forecastMonth"));
            Object fi = mlData.get("featureImportance");
            if (fi instanceof List<?> l) {
                for (Object o : l) {
                    if (o instanceof Map<?, ?> mm) {
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("feature", mm.get("feature"));
                        item.put("label", mm.get("label"));
                        item.put("importance", mm.get("importance"));
                        featureImportance.add(item);
                    }
                }
            }
            if (mlData.get("limitations") != null) limitations = String.valueOf(mlData.get("limitations"));
        } else {
            Map<String, Object> fbLgb = fallbackModel("ML 预测微服务不可用（连接超时/熔断），LightGBM 已跳过");
            lightgbm = fbLgb;
            holtWinters = fallbackModel("ML 预测微服务不可用，统计平滑模型同步跳过");
        }

        // 4. 选出可用且 WAPE 最小的推荐模型
        String recommended = pickRecommended(lightgbm, holtWinters, smaLocal, wmaLocal);
        boolean degraded = !mlAvailable;
        String finalDegradeReason = degraded
                ? (degradeReason != null ? degradeReason + "，当前展示本地移动平均兜底建议，不影响正常业务" : "已降级到本地移动平均建议") : null;

        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("materialId", materialId);
        vo.put("materialCode", mat.get("materialCode"));
        vo.put("materialName", mat.get("materialName"));
        vo.put("unit", mat.get("unit"));
        vo.put("windowMonths", k);
        vo.put("forecastMonth", forecastMonth);
        List<Map<String, Object>> displayHist = monthlyUsage.size() > 24 ? monthlyUsage.subList(monthlyUsage.size() - 24, monthlyUsage.size()) : monthlyUsage;
        vo.put("monthlyUsage", displayHist);
        vo.put("lightgbm", lightgbm);
        vo.put("holtWinters", holtWinters);
        vo.put("sma", smaLocal);
        vo.put("wma", wmaLocal);
        vo.put("recommendedModel", recommended);
        vo.put("mlAvailable", mlAvailable);
        vo.put("degraded", degraded);
        vo.put("degradeReason", finalDegradeReason);
        vo.put("featureImportance", featureImportance);
        vo.put("limitations", limitations);
        return vo;
    }

    private String pickRecommended(Map<String, Object>... models) {
        String[] names = {"LIGHTGBM", "HOLT_WINTERS", "SMA", "WMA"};
        String bestName = null;
        double bestWape = Double.MAX_VALUE;
        for (int i = 0; i < models.length; i++) {
            Map<String, Object> m = models[i];
            if (Boolean.TRUE.equals(m.get("available")) && m.get("predictQty") != null) {
                double w = m.get("wape") == null ? 50.0 : toD(m.get("wape"));
                if (bestName == null || w < bestWape) {
                    bestWape = w;
                    bestName = names[i];
                }
            }
        }
        if (bestName != null) return bestName;
        // 全部不可用时给最后一个安全兜底（前端禁用无 predictQty 卡片）
        return "WMA";
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> cleanModelMap(Map<String, Object> src, boolean hw) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (src == null) return fallbackModel("模型未返回数据");
        m.put("predictQty", src.get("predictQty"));
        m.put("mae", src.get("mae"));
        m.put("rmse", src.get("rmse"));
        m.put("wape", src.get("wape"));
        m.put("available", src.get("available") != null && (boolean) src.get("available"));
        m.put("modelVersion", src.get("modelVersion") == null ? (hw ? "hw_stat" : "lgb") : src.get("modelVersion"));
        if (!(boolean) m.get("available")) {
            m.put("predictQty", null); m.put("mae", null); m.put("rmse", null); m.put("wape", null);
            if (src.get("fallbackReason") != null) m.put("fallbackReason", src.get("fallbackReason"));
        } else if (hw) {
            m.put("note", src.get("note") == null ? "Holt-Winters 指数平滑" : src.get("note"));
        }
        return m;
    }

    private Map<String, Object> fallbackModel(String reason) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("predictQty", null); m.put("mae", null); m.put("rmse", null); m.put("wape", null);
        m.put("available", false); m.put("modelVersion", "fallback");
        m.put("fallbackReason", reason);
        return m;
    }

    private Map<String, Object> localBaseline(List<Double> hist, int k, boolean sma, BigDecimal safetyStock) {
        Map<String, Object> m = new LinkedHashMap<>();
        String version = sma ? "sma_baseline" : "wma_1_2_3";
        if (hist.size() >= k) {
            double pred = 0;
            if (sma) {
                for (int i = hist.size() - k; i < hist.size(); i++) pred += hist.get(i);
                pred /= k;
            } else {
                double weightSum = 0;
                for (int i = 0; i < k; i++) {
                    double w = i + 1;
                    pred += hist.get(hist.size() - k + i) * w;
                    weightSum += w;
                }
                pred /= weightSum;
            }
            List<Double> errs = new ArrayList<>();
            double sumReal = 0;
            for (int i = k; i < hist.size(); i++) {
                double p = 0;
                if (sma) {
                    for (int j = i - k; j < i; j++) p += hist.get(j);
                    p /= k;
                } else {
                    double ws = 0;
                    for (int j = 0; j < k; j++) { p += hist.get(i - k + j) * (j + 1); ws += (j + 1); }
                    p /= ws;
                }
                errs.add(Math.abs(hist.get(i) - p));
                sumReal += hist.get(i);
            }
            double mae = errs.isEmpty() ? 0 : errs.stream().mapToDouble(Double::doubleValue).average().orElse(0);
            double rmse = errs.isEmpty() ? 0 : Math.sqrt(errs.stream().mapToDouble(e -> e * e).average().orElse(0));
            double wape = errs.isEmpty() || sumReal == 0 ? 0 : errs.stream().mapToDouble(Double::doubleValue).sum() / sumReal * 100.0;
            m.put("predictQty", round2(pred));
            m.put("mae", round2(mae)); m.put("rmse", round2(rmse)); m.put("wape", round2(wape));
            m.put("available", true); m.put("modelVersion", version);
        } else {
            double fb = safetyStock.multiply(new BigDecimal("1.2")).doubleValue();
            m.put("predictQty", round2(fb));
            m.put("mae", null); m.put("rmse", null); m.put("wape", null);
            m.put("available", true); m.put("modelVersion", "safety_fallback");
            m.put("fallbackReason", "历史不足 " + k + " 个月，采用安全库存 × 1.2 兜底建议");
        }
        return m;
    }

    @Transactional
    public Map<String, Object> runAndSave(Long materialId, Map<String, Object> body) {
        int windowMonths = body.get("windowMonths") == null ? 3 : Integer.parseInt(String.valueOf(body.get("windowMonths")));
        boolean forceRetrain = body.get("forceRetrain") == null || Boolean.parseBoolean(String.valueOf(body.get("forceRetrain")));
        boolean saveAll = Boolean.TRUE.equals(body.get("saveAllModels"));
        Map<String, Object> vo = analyze(materialId, windowMonths, forceRetrain);
        String targetMonth = body.get("forecastMonth") != null ? String.valueOf(body.get("forecastMonth")) : String.valueOf(vo.get("forecastMonth"));
        boolean degraded = Boolean.TRUE.equals(vo.get("degraded"));

        List<Map<String, Object>> toSave = new ArrayList<>();
        if (saveAll) {
            toSave.add(modelEntry("LIGHTGBM", (Map<String, Object>) vo.get("lightgbm")));
            toSave.add(modelEntry("HOLT_WINTERS", (Map<String, Object>) vo.get("holtWinters")));
            toSave.add(modelEntry("SMA", (Map<String, Object>) vo.get("sma")));
            toSave.add(modelEntry("WMA", (Map<String, Object>) vo.get("wma")));
        } else {
            String rec = String.valueOf(vo.get("recommendedModel"));
            Object chosen = switch (rec) {
                case "LIGHTGBM" -> vo.get("lightgbm");
                case "HOLT_WINTERS" -> vo.get("holtWinters");
                case "SMA" -> vo.get("sma");
                default -> vo.get("wma");
            };
            toSave.add(modelEntry(rec, (Map<String, Object>) chosen));
        }

        List<Map<String, Object>> savedVOs = new ArrayList<>();
        for (Map<String, Object> entry : toSave) {
            if (entry.get("predictQty") == null) continue; // 不可用的模型不强行留档
            ForecastRecord r = new ForecastRecord();
            r.setMaterialId(materialId);
            r.setModelName(String.valueOf(entry.get("modelName")));
            r.setWindowMonths(windowMonths);
            r.setForecastMonth(targetMonth);
            r.setPredictQty(toBd(entry.get("predictQty")));
            r.setMae(toBd(entry.get("mae")));
            r.setRmse(toBd(entry.get("rmse")));
            r.setWape(toBd(entry.get("wape")));
            r.setModelVersion(degraded ? "fallback" : (entry.get("modelVersion") == null ? "baseline" : String.valueOf(entry.get("modelVersion"))).substring(0, Math.min(40, String.valueOf(entry.get("modelVersion") == null ? "baseline" : entry.get("modelVersion")).length())));
            r.setCreatedBy(UserContext.getUserId());
            r.setCreatedAt(LocalDateTime.now());
            forecastRecordMapper.insert(r);
            Map<String, Object> voRec = new LinkedHashMap<>();
            voRec.put("id", r.getId()); voRec.put("materialId", materialId);
            voRec.put("modelName", r.getModelName()); voRec.put("windowMonths", r.getWindowMonths());
            voRec.put("forecastMonth", r.getForecastMonth()); voRec.put("predictQty", r.getPredictQty());
            voRec.put("mae", r.getMae()); voRec.put("rmse", r.getRmse()); voRec.put("wape", r.getWape());
            voRec.put("modelVersion", r.getModelVersion()); voRec.put("createdBy", r.getCreatedBy());
            voRec.put("createdAt", r.getCreatedAt()); voRec.put("degraded", degraded);
            savedVOs.add(voRec);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", savedVOs);
        out.put("degraded", degraded);
        out.put("mlAvailable", vo.get("mlAvailable"));
        return out;
    }

    private Map<String, Object> modelEntry(String modelName, Map<String, Object> m) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("modelName", modelName);
        e.put("predictQty", m.get("predictQty")); e.put("mae", m.get("mae"));
        e.put("rmse", m.get("rmse")); e.put("wape", m.get("wape"));
        e.put("modelVersion", m.get("modelVersion"));
        return e;
    }

    public List<ForecastRecord> recentRecords(Long materialId, int limit) {
        return forecastRecordMapper.selectList(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<ForecastRecord>()
                .eq(materialId != null, ForecastRecord::getMaterialId, materialId)
                .orderByDesc(ForecastRecord::getId).last("LIMIT " + Math.min(50, Math.max(1, limit))));
    }

    private String nextMonth(String lastMonth) {
        try {
            YearMonth ym = lastMonth == null ? YearMonth.now() : YearMonth.parse(lastMonth);
            return ym.plusMonths(1).format(DateTimeFormatter.ofPattern("yyyy-MM"));
        } catch (Exception e) {
            return YearMonth.now().plusMonths(1).format(DateTimeFormatter.ofPattern("yyyy-MM"));
        }
    }

    private double toD(Object o) { return o == null ? 0.0 : Double.parseDouble(String.valueOf(o)); }
    private BigDecimal toBd(Object o) { return o == null ? BigDecimal.ZERO : new BigDecimal(String.valueOf(o)).setScale(2, RoundingMode.HALF_UP); }
    private double round2(double v) { return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP).doubleValue(); }
}
