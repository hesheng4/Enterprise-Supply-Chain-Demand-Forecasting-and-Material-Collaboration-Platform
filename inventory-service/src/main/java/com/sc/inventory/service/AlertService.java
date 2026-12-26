package com.sc.inventory.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.sc.common.core.BizException;
import com.sc.common.core.PriceMaskUtil;
import com.sc.common.core.Result;
import com.sc.common.core.UserContext;
import com.sc.common.web.audit.AuditLogSender;
import com.sc.common.web.util.PageUtils;
import com.sc.inventory.entity.AlertEvent;
import com.sc.inventory.entity.StockBalance;
import com.sc.inventory.entity.StockTxn;
import com.sc.inventory.feign.DemandDraftClient;
import com.sc.inventory.feign.ProcurementStockClient;
import com.sc.inventory.feign.SystemClient;
import com.sc.inventory.mapper.AlertEventMapper;
import com.sc.inventory.mapper.StockBalanceMapper;
import com.sc.inventory.mapper.StockTxnMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

@Service
public class AlertService {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(AlertService.class);
    @Autowired
    private StockBalanceMapper balanceMapper;
    @Autowired
    private StockTxnMapper txnMapper;
    @Autowired
    private AlertEventMapper alertMapper;
    @Autowired
    private SystemClient systemClient;
    @Autowired
    private ProcurementStockClient procurementStockClient;
    @Autowired
    private DemandDraftClient demandDraftClient;
    @Autowired
    private AuditLogSender auditLogSender;

    @Value("${alert.moq-round-up:true}")
    private boolean moqRoundUp;

    public List<Map<String, Object>> allMaterials() {
        try {
            Result<List<Map<String, Object>>> r = systemClient.allMaterials();
            return r != null && r.getData() != null ? r.getData() : new ArrayList<>();
        } catch (Exception e) {
            throw new BizException(503, 50301, "物料主数据服务（system-service）不可用，无法查询库存/预警");
        }
    }

    public Map<Long, Map<String, Object>> materialDict() {
        Map<Long, Map<String, Object>> map = new HashMap<>();
        for (Map<String, Object> m : allMaterials()) map.put(Long.valueOf(String.valueOf(m.get("id"))), m);
        return map;
    }

    public Map<Long, BigDecimal> inTransitMap(Collection<Long> materialIds) {
        Map<Long, BigDecimal> map = new HashMap<>();
        if (materialIds == null || materialIds.isEmpty()) return map;
        try {
            Result<List<Map<String, Object>>> r = procurementStockClient.inTransit(materialIds.stream().toList());
            if (r != null && r.getData() != null) {
                for (Map<String, Object> m : r.getData()) {
                    map.put(Long.valueOf(String.valueOf(m.get("materialId"))), toBd(m.get("inTransitQty")));
                }
            }
        } catch (Exception e) {
            // 采购服务暂时离线时按 0 在途兜底展示，不阻断库存余额查看
            map.putAll(new HashMap<>());
        }
        return map;
    }

    public BigDecimal avgDailyConsumption(Long materialId) {
        List<Map<String, Object>> rows = txnMapper.monthlyOutByMonth(materialId);
        List<BigDecimal> last3 = new ArrayList<>();
        int from = Math.max(0, rows.size() - 3);
        for (int i = from; i < rows.size(); i++) last3.add(toBd(rows.get(i).get("qty")));
        if (last3.isEmpty()) return BigDecimal.ZERO;
        BigDecimal sum = last3.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        return sum.divide(BigDecimal.valueOf(last3.size() * 30.0), 4, RoundingMode.HALF_UP);
    }

    public PageVO calcMaterial(Map<String, Object> mat, Map<Long, BigDecimal> inTransitMap) {
        Long mid = Long.valueOf(String.valueOf(mat.get("id")));
        StockBalance sb = balanceMapper.selectOne(new LambdaQueryWrapper<StockBalance>().eq(StockBalance::getMaterialId, mid));
        BigDecimal onHand = sb == null ? BigDecimal.ZERO : sb.getOnHandQty();
        BigDecimal inTransit = inTransitMap.getOrDefault(mid, BigDecimal.ZERO);
        BigDecimal safety = toBd(mat.get("safetyStock"));
        BigDecimal moq = toBd(mat.get("moq"));
        BigDecimal d = avgDailyConsumption(mid);
        int lead = mat.get("leadTimeDays") == null ? 7 : Integer.parseInt(String.valueOf(mat.get("leadTimeDays")));

        BigDecimal supply = onHand.add(inTransit);
        BigDecimal totalNeed = d.multiply(BigDecimal.valueOf(lead)).add(safety);
        BigDecimal gap = totalNeed.subtract(supply);
        boolean triggered = d.compareTo(BigDecimal.ZERO) > 0 && gap.compareTo(BigDecimal.ZERO) > 0;
        if (d.compareTo(BigDecimal.ZERO) == 0) {
            // 冷门物料退化规则：仅按低于安全库存判断
            triggered = onHand.compareTo(safety) < 0;
        }
        boolean high = onHand.compareTo(safety.multiply(new BigDecimal("0.5"))) < 0
                || (d.compareTo(BigDecimal.ZERO) > 0 && supply.compareTo(d.multiply(BigDecimal.valueOf(lead))) < 0);

        BigDecimal coverDays = d.compareTo(BigDecimal.ZERO) == 0 ? BigDecimal.valueOf(999.9)
                : supply.divide(d, 1, RoundingMode.HALF_UP);

        BigDecimal suggested = BigDecimal.ZERO;
        if (triggered) {
            BigDecimal base = gap.max(moq);
            if (moqRoundUp && moq.compareTo(BigDecimal.ZERO) > 0) {
                BigDecimal multiples = base.divide(moq, 0, RoundingMode.CEILING);
                suggested = multiples.multiply(moq);
            } else {
                suggested = base.setScale(0, RoundingMode.CEILING);
            }
        }
        return new PageVO(onHand, inTransit, safety, d.setScale(2, RoundingMode.HALF_UP), coverDays, suggested, triggered, high, gap, mat.get("refPrice") == null ? null : toBd(mat.get("refPrice")));
    }

    public Map<String, Object> pageInventory(int page, int pageSize, String keyword, Boolean onlyShortage) {
        List<Map<String, Object>> mats = allMaterials();
        List<Long> ids = mats.stream().map(m -> Long.valueOf(String.valueOf(m.get("id")))).toList();
        Map<Long, BigDecimal> inTransit = inTransitMap(ids);
        String role = UserContext.getRole();
        boolean masked = PriceMaskUtil.refPrice(BigDecimal.ONE, role).equals("***");

        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> mat : mats) {
            if (keyword != null && !keyword.isBlank()) {
                String s = keyword.toLowerCase();
                if (!String.valueOf(mat.get("materialCode")).toLowerCase().contains(s)
                        && !String.valueOf(mat.get("materialName")).toLowerCase().contains(s)) continue;
            }
            PageVO c = calcMaterial(mat, inTransit);
            boolean isShort = c.triggered() || c.gap().compareTo(BigDecimal.ZERO) > 0;
            String ws = (c.triggered() && c.high()) ? "SHORTAGE_HIGH" : (isShort ? "SHORTAGE_NORMAL" : "NORMAL");
            if (Boolean.TRUE.equals(onlyShortage) && "NORMAL".equals(ws)) continue;
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("materialId", mat.get("id"));
            r.put("materialCode", mat.get("materialCode"));
            r.put("materialName", mat.get("materialName"));
            r.put("unit", mat.get("unit"));
            r.put("onHandQty", c.onHand());
            r.put("inTransitQty", c.inTransit());
            r.put("availableQty", c.onHand());
            r.put("safetyStock", c.safety());
            r.put("forecastDailyQty", c.daily());
            r.put("coverDays", c.coverDays());
            r.put("waterStatus", ws);
            Object rp = mat.get("refPrice");
            r.put("refPrice", c.refPrice() == null ? (role.equals("PLANNER") ? "***" : "0.00") : PriceMaskUtil.refPrice(c.refPrice(), role));
            rows.add(r);
        }
        int p = Math.max(1, page), ps = Math.min(100, Math.max(1, pageSize));
        int from = Math.min(rows.size(), (p - 1) * ps), to = Math.min(rows.size(), from + ps);
        Map<String, Object> out = PageUtils.of(rows.size(), p, ps, rows.subList(from, to));
        out.put("masked", masked);
        return out;
    }

    public String[] recalcAllTx() {
        Map<Long, Map<String, Object>> dict = materialDict();
        List<Long> ids = dict.keySet().stream().filter(id -> {
            Object en = dict.get(id).get("enabled");
            return en != null && Integer.parseInt(String.valueOf(en)) == 1;
        }).toList();
        return recalcForMaterialsTx(ids);
    }

    /** 纯数据库操作（不另开事务注解），供 MQ 幂等执行器在事务内调用，或单条操作时通过 TransactionTemplate 调用 */
    public String[] recalcForMaterialsTx(Collection<Long> materialIds) {
        Map<Long, Map<String, Object>> dict = materialDict();
        List<Long> ids = new ArrayList<>();
        for (Long mid : materialIds) {
            if (dict.containsKey(mid) && Integer.valueOf(1).equals(Integer.valueOf(String.valueOf(dict.get(mid).get("enabled"))))) {
                if (!ids.contains(mid)) ids.add(mid);
            }
        }
        Map<Long, BigDecimal> inTransit = inTransitMap(ids);
        int triggeredCount = 0, autoClosed = 0;
        LocalDateTime now = LocalDateTime.now();
        for (Long mid : ids) {
            Map<String, Object> mat = dict.get(mid);
            PageVO c = calcMaterial(mat, inTransit);
            AlertEvent open = alertMapper.selectOne(new LambdaQueryWrapper<AlertEvent>()
                    .eq(AlertEvent::getMaterialId, mid).in(AlertEvent::getStatus, List.of("OPEN", "PROCESSING"))
                    .orderByDesc(AlertEvent::getId).last("LIMIT 1"));
            if (c.triggered()) {
                triggeredCount++;
                if (open == null) {
                    AlertEvent a = new AlertEvent();
                    a.setMaterialId(mid);
                    fillSnapshot(a, c);
                    a.setStatus("OPEN");
                    a.setCreatedAt(now); a.setUpdatedAt(now);
                    alertMapper.insert(a);
                } else {
                    fillSnapshot(open, c);
                    open.setUpdatedAt(now);
                    alertMapper.updateById(open);
                }
            } else {
                if (open != null) {
                    open.setStatus("CLOSED");
                    open.setCloseType("AUTO");
                    open.setCloseReason("库存与在途补足，系统自动关闭");
                    open.setUpdatedAt(now);
                    alertMapper.updateById(open);
                    autoClosed++;
                }
            }
        }
        return new String[]{String.valueOf(ids.size()), String.valueOf(triggeredCount), String.valueOf(autoClosed)};
    }

    private void fillSnapshot(AlertEvent a, PageVO c) {
        a.setAlertLevel(c.high() ? "HIGH" : "NORMAL");
        a.setOnHandQty(c.onHand());
        a.setInTransitQty(c.inTransit());
        a.setForecastDailyQty(c.daily());
        a.setCoverDays(c.coverDays());
        a.setSuggestedQty(c.suggested());
    }

    public Map<String, Object> recalculateNow() {
        Map<Long, Map<String, Object>> dict = materialDict();
        List<Long> ids = dict.keySet().stream().filter(id -> Integer.valueOf(1).equals(Integer.valueOf(String.valueOf(dict.get(id).get("enabled"))))).toList();
        Map<Long, BigDecimal> inTransit = inTransitMap(ids);
        int triggered = 0, closed = 0, checked = 0;
        for (Long mid : ids) {
            PageVO c = calcMaterial(dict.get(mid), inTransit);
            AlertEvent open = alertMapper.selectOne(new LambdaQueryWrapper<AlertEvent>()
                    .eq(AlertEvent::getMaterialId, mid).in(AlertEvent::getStatus, List.of("OPEN", "PROCESSING"))
                    .orderByDesc(AlertEvent::getId).last("LIMIT 1"));
            checked++;
            if (c.triggered()) {
                triggered++;
                if (open == null) {
                    AlertEvent a = new AlertEvent();
                    a.setMaterialId(mid); fillSnapshot(a, c); a.setStatus("OPEN");
                    a.setCreatedAt(LocalDateTime.now()); a.setUpdatedAt(LocalDateTime.now());
                    alertMapper.insert(a);
                } else {
                    fillSnapshot(open, c); open.setUpdatedAt(LocalDateTime.now()); alertMapper.updateById(open);
                }
            } else if (open != null) {
                open.setStatus("CLOSED"); open.setCloseType("AUTO");
                open.setCloseReason("库存与在途补足，系统自动关闭"); open.setUpdatedAt(LocalDateTime.now());
                alertMapper.updateById(open); closed++;
            }
        }
        auditLogSender.send("手动全量重算缺料预警", "检查物料 " + checked + " 种，触发 " + triggered + " 条，自动关闭 " + closed + " 条");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("checkedMaterials", checked); m.put("triggeredCount", triggered); m.put("autoClosedCount", closed);
        return m;
    }

    public Map<String, Object> pageAlerts(int page, int pageSize, String status, String level) {
        List<AlertEvent> all = alertMapper.selectList(new LambdaQueryWrapper<AlertEvent>()
                .eq(status != null && !status.isBlank(), AlertEvent::getStatus, status)
                .eq(level != null && !level.isBlank(), AlertEvent::getAlertLevel, level));
        all.sort((a, b) -> {
            boolean ca = "CLOSED".equals(a.getStatus()), cb = "CLOSED".equals(b.getStatus());
            if (ca != cb) return ca ? 1 : -1;
            boolean ha = "HIGH".equals(a.getAlertLevel()), hb = "HIGH".equals(b.getAlertLevel());
            if (ha != hb) return ha ? -1 : 1;
            return String.valueOf(b.getUpdatedAt()).compareTo(String.valueOf(a.getUpdatedAt()));
        });
        Map<Long, Map<String, Object>> dict = materialDict();
        Map<Long, String> handlerNames = new HashMap<>();
        List<Long> hids = all.stream().map(AlertEvent::getHandlerId).filter(Objects::nonNull).distinct().toList();
        if (!hids.isEmpty()) {
            try {
                var r = systemClient.briefUsers(Map.of("ids", hids));
                if (r != null && r.getData() != null) for (Map<String, Object> m : r.getData()) handlerNames.put(Long.valueOf(String.valueOf(m.get("userId"))), String.valueOf(m.get("realName")));
            } catch (Exception ignored) {}
        }
        List<Map<String, Object>> vos = new ArrayList<>();
        for (AlertEvent a : all) {
            Map<String, Object> md = dict.get(a.getMaterialId());
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("id", a.getId()); v.put("materialId", a.getMaterialId());
            v.put("materialCode", md != null ? md.get("materialCode") : "M-" + a.getMaterialId());
            v.put("materialName", md != null ? md.get("materialName") : "物料#" + a.getMaterialId());
            v.put("unit", md != null ? md.get("unit") : "件");
            v.put("alertLevel", a.getAlertLevel());
            v.put("onHandQty", a.getOnHandQty()); v.put("inTransitQty", a.getInTransitQty());
            BigDecimal safety = md != null ? toBd(md.get("safetyStock")) : BigDecimal.ZERO;
            v.put("safetyStock", safety);
            v.put("forecastDailyQty", a.getForecastDailyQty()); v.put("coverDays", a.getCoverDays());
            v.put("suggestedQty", a.getSuggestedQty()); v.put("status", a.getStatus());
            v.put("closeType", a.getCloseType()); v.put("closeReason", a.getCloseReason());
            v.put("handlerName", a.getHandlerId() == null ? null : handlerNames.getOrDefault(a.getHandlerId(), "用户#" + a.getHandlerId()));
            v.put("createdAt", a.getCreatedAt()); v.put("updatedAt", a.getUpdatedAt());
            vos.add(v);
        }
        int p = Math.max(1, page), ps = Math.min(100, Math.max(1, pageSize));
        int from = Math.min(vos.size(), (p - 1) * ps), to = Math.min(vos.size(), from + ps);
        return PageUtils.of(vos.size(), p, ps, vos.subList(from, to));
    }

    public Map<String, Object> handleAlert(Long id, Map<String, Object> body) {
        AlertEvent a = alertMapper.selectById(id);
        if (a == null) throw BizException.notFound("预警记录不存在：" + id);
        String action = body.get("action") == null ? "" : String.valueOf(body.get("action")).toUpperCase();
        Long uid = UserContext.getUserId();
        Map<String, Object> out = new LinkedHashMap<>();
        if ("URGE".equals(action)) {
            a.setStatus("PROCESSING"); a.setHandlerId(uid); a.setUpdatedAt(LocalDateTime.now());
            alertMapper.updateById(a);
            auditLogSender.send("催料处理", "预警 #" + id + " 催料说明：" + body.getOrDefault("reason", "请加快在途交货"));
            out.put("id", id); out.put("status", "PROCESSING");
            return out;
        } else if ("TO_DEMAND".equals(action)) {
            Map<Long, Map<String, Object>> dict = materialDict();
            Map<String, Object> md = dict.get(a.getMaterialId());
            int lead = md != null && md.get("leadTimeDays") != null ? Integer.parseInt(String.valueOf(md.get("leadTimeDays"))) : 7;
            String materialName = md != null ? String.valueOf(md.get("materialName")) : String.valueOf(a.getMaterialId());
            Map<String, Object> item = new HashMap<>();
            item.put("materialId", a.getMaterialId());
            item.put("quantity", a.getSuggestedQty() == null || a.getSuggestedQty().compareTo(BigDecimal.ZERO) <= 0 ? BigDecimal.TEN : a.getSuggestedQty());
            Map<String, Object> req = new HashMap<>();
            req.put("reason", "缺料预警 #" + id + " 一键转补货草稿（物料 " + materialName + "）");
            req.put("expectedDate", LocalDate.now().plusDays(Math.max(lead, 1)).toString());
            req.put("submitNow", false);
            req.put("items", List.of(item));
            Result<Map<String, Object>> r;
            try {
                r = demandDraftClient.createDraft(req);
            } catch (Exception e) {
                log.error("预警转补货草稿：调用 demand-service /api/demands 异常，原因：", e);
                String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                throw new BizException(503, 50301, "调用需求服务创建补货草稿失败：" + (msg.length() > 180 ? msg.substring(0, 180) : msg));
            }
            if (r == null || r.getData() == null || r.getCode() != 0) {
                throw new BizException(409, 40900, "创建补货草稿未成功：" + (r == null ? "服务无响应" : r.getMessage()));
            }
            a.setStatus("PROCESSING"); a.setHandlerId(uid);
            a.setCloseReason("已转补货草稿 " + r.getData().get("applyNo") + "（ID=" + r.getData().get("id") + "）");
            a.setUpdatedAt(LocalDateTime.now());
            alertMapper.updateById(a);
            auditLogSender.send("预警转补货申请草稿", "预警 #" + id + " 生成申请草稿 " + r.getData().get("applyNo"));
            out.put("id", id); out.put("status", "PROCESSING");
            out.put("draftApplyId", r.getData().get("id")); out.put("draftApplyNo", r.getData().get("applyNo"));
            return out;
        } else if ("IGNORE".equals(action)) {
            String reason = body.get("reason") == null ? (body.get("ignoreReason") == null ? "" : String.valueOf(body.get("ignoreReason"))) : String.valueOf(body.get("reason"));
            if (reason.trim().length() < 5) throw BizException.badRequest("忽略预警必须填写忽略原因（至少 5 个字）");
            a.setStatus("CLOSED"); a.setCloseType("IGNORE"); a.setCloseReason(reason.trim());
            a.setHandlerId(uid); a.setUpdatedAt(LocalDateTime.now());
            alertMapper.updateById(a);
            auditLogSender.send("忽略缺料预警", "预警 #" + id + " 忽略原因：" + reason);
            out.put("id", id); out.put("status", "CLOSED"); out.put("closeType", "IGNORE");
            return out;
        } else {
            throw BizException.badRequest("action 只能是 URGE / TO_DEMAND / IGNORE");
        }
    }

    public record PageVO(BigDecimal onHand, BigDecimal inTransit, BigDecimal safety, BigDecimal daily,
                         BigDecimal coverDays, BigDecimal suggested, boolean triggered, boolean high, BigDecimal gap, BigDecimal refPrice) {}

    private BigDecimal toBd(Object o) { return o == null ? BigDecimal.ZERO : new BigDecimal(String.valueOf(o)); }
}
