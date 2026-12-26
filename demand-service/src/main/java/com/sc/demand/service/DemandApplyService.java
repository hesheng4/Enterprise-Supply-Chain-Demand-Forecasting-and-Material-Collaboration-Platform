package com.sc.demand.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.sc.common.core.BizException;
import com.sc.common.core.UserContext;
import com.sc.common.web.audit.AuditLogSender;
import com.sc.common.web.mq.OutboxService;
import com.sc.demand.entity.DemandApply;
import com.sc.demand.entity.DemandItem;
import com.sc.demand.entity.ReviewRecord;
import com.sc.demand.feign.SystemDictClient;
import com.sc.demand.mapper.DemandApplyMapper;
import com.sc.demand.mapper.DemandItemMapper;
import com.sc.demand.mapper.ReviewRecordMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Service
public class DemandApplyService {
    @Autowired
    private DemandApplyMapper applyMapper;
    @Autowired
    private DemandItemMapper itemMapper;
    @Autowired
    private ReviewRecordMapper reviewMapper;
    @Autowired
    private OutboxService outboxService;
    @Autowired
    private SystemDictClient systemClient;
    @Autowired
    private AuditLogSender auditLogSender;

    public Map<String, Object> pageDemands(int page, int pageSize, String status, Boolean remainingOnly) {
        List<DemandApply> list = applyMapper.selectList(new LambdaQueryWrapper<DemandApply>()
                .eq(status != null && !status.isBlank(), DemandApply::getStatus, status)
                .orderByDesc(DemandApply::getId));
        List<Map<String, Object>> all = buildListVO(list);
        if (Boolean.TRUE.equals(remainingOnly)) {
            List<Map<String, Object>> filtered = new ArrayList<>();
            for (Map<String, Object> m : all) {
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> items = (List<Map<String, Object>>) m.get("items");
                List<Map<String, Object>> rem = new ArrayList<>();
                for (Map<String, Object> it : items) {
                    BigDecimal q = toBd(it.get("quantity"));
                    BigDecimal o = toBd(it.get("orderedQty"));
                    if (q.subtract(o).compareTo(BigDecimal.ZERO) > 0) {
                        Map<String, Object> copy = new LinkedHashMap<>(it);
                        copy.put("remainQty", q.subtract(o));
                        rem.add(copy);
                    }
                }
                if (!rem.isEmpty() && "APPROVED".equals(m.get("status"))) {
                    Map<String, Object> copy = new LinkedHashMap<>(m);
                    copy.put("items", rem);
                    filtered.add(copy);
                }
            }
            all = filtered;
        }
        int p = Math.max(1, page), ps = Math.min(100, Math.max(1, pageSize));
        int from = Math.min(all.size(), (p - 1) * ps);
        int to = Math.min(all.size(), from + ps);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", all.size()); out.put("page", p); out.put("pageSize", ps);
        out.put("records", all.subList(from, to));
        return out;
    }

    public Map<String, Object> detail(Long id) {
        DemandApply a = applyMapper.selectById(id);
        if (a == null) throw BizException.notFound("申请单不存在");
        Map<String, Object> vo = toApplyVO(a);
        List<ReviewRecord> reviews = reviewMapper.selectList(new LambdaQueryWrapper<ReviewRecord>()
                .eq(ReviewRecord::getApplyId, id).orderByAsc(ReviewRecord::getId));
        Set<Long> uids = new HashSet<>();
        uids.add(a.getApplicantId());
        for (ReviewRecord r : reviews) uids.add(r.getReviewerId());
        Map<Long, String> names = userNames(uids);
        vo.put("applicantName", names.getOrDefault(a.getApplicantId(), "用户#" + a.getApplicantId()));
        List<Map<String, Object>> rr = new ArrayList<>();
        for (ReviewRecord r : reviews) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.getId());
            m.put("reviewerId", r.getReviewerId());
            m.put("reviewerName", names.getOrDefault(r.getReviewerId(), "用户#" + r.getReviewerId()));
            m.put("decision", r.getDecision());
            m.put("opinion", r.getOpinion());
            m.put("createdAt", r.getCreatedAt());
            rr.add(m);
        }
        vo.put("reviewRecords", rr);
        vo.put("updatedAt", a.getUpdatedAt());
        return vo;
    }

    public List<Map<String, Object>> buildListVO(List<DemandApply> applies) {
        Set<Long> uids = new HashSet<>();
        for (DemandApply a : applies) uids.add(a.getApplicantId());
        Map<Long, String> names = userNames(uids);
        List<Map<String, Object>> out = new ArrayList<>();
        for (DemandApply a : applies) {
            Map<String, Object> vo = toApplyVO(a);
            vo.put("applicantName", names.getOrDefault(a.getApplicantId(), "用户#" + a.getApplicantId()));
            out.add(vo);
        }
        return out;
    }

    private Map<String, Object> toApplyVO(DemandApply a) {
        List<DemandItem> items = itemMapper.selectList(new LambdaQueryWrapper<DemandItem>()
                .eq(DemandItem::getApplyId, a.getId()).orderByAsc(DemandItem::getId));
        Map<Long, Map<String, Object>> matMap = materialMapOf(items.stream().map(DemandItem::getMaterialId).toList());
        List<Map<String, Object>> itemVOs = new ArrayList<>();
        for (DemandItem it : items) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", it.getId());
            m.put("materialId", it.getMaterialId());
            Map<String, Object> md = matMap.get(it.getMaterialId());
            m.put("materialCode", md != null ? md.get("materialCode") : "M-" + it.getMaterialId());
            m.put("materialName", md != null ? md.get("materialName") : "物料#" + it.getMaterialId());
            m.put("unit", md != null ? md.get("unit") : "件");
            m.put("quantity", it.getQuantity());
            m.put("orderedQty", it.getOrderedQty());
            m.put("remainQty", it.getQuantity().subtract(it.getOrderedQty()));
            itemVOs.add(m);
        }
        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("id", a.getId());
        vo.put("applyNo", a.getApplyNo());
        vo.put("applicantId", a.getApplicantId());
        vo.put("reason", a.getReason());
        vo.put("expectedDate", a.getExpectedDate());
        vo.put("status", a.getStatus());
        vo.put("version", a.getVersion());
        vo.put("createdAt", a.getCreatedAt());
        vo.put("items", itemVOs);
        return vo;
    }

    @Transactional
    public Map<String, Object> create(Map<String, Object> body) {
        var u = UserContext.require();
        List<Map<String, Object>> validatedItems = validateItems(body.get("items"));
        String reason = body.get("reason") == null ? "" : String.valueOf(body.get("reason")).trim();
        if (reason.length() < 2) throw BizException.badRequest("申请事由 reason 至少 2 个字");
        LocalDate expectedDate = parseDate(body.get("expectedDate"));
        if (expectedDate.isBefore(LocalDate.now())) throw BizException.badRequest("期望到货日期不能早于今天");
        boolean submitNow = Boolean.TRUE.equals(body.get("submitNow"));

        DemandApply a = new DemandApply();
        a.setApplyNo("DA" + LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"))
                + String.format("%06d", System.currentTimeMillis() % 1000000L));
        a.setApplicantId(u.getUserId());
        a.setReason(reason);
        a.setExpectedDate(expectedDate);
        a.setStatus(submitNow ? "PENDING" : "DRAFT");
        a.setVersion(0);
        a.setCreatedAt(LocalDateTime.now());
        a.setUpdatedAt(LocalDateTime.now());
        applyMapper.insert(a);
        for (Map<String, Object> item : validatedItems) {
            DemandItem di = new DemandItem();
            di.setApplyId(a.getId());
            di.setMaterialId(Long.valueOf(String.valueOf(item.get("materialId"))));
            di.setQuantity(new BigDecimal(String.valueOf(item.get("quantity"))));
            di.setOrderedQty(BigDecimal.ZERO);
            itemMapper.insert(di);
        }
        if (submitNow) {
            writeEventOutbox("SC_DEMAND_EVENT:submitted", a, 1);
        }
        auditLogSender.send("创建需求申请", a.getApplyNo() + " 明细行数 " + validatedItems.size() + (submitNow ? "（直接提交评审）" : "（草稿）"));
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("id", a.getId()); res.put("applyNo", a.getApplyNo());
        res.put("status", a.getStatus()); res.put("version", a.getVersion());
        return res;
    }

    @Transactional
    public Map<String, Object> update(Long id, Map<String, Object> body) {
        DemandApply a = applyMapper.selectById(id);
        if (a == null) throw BizException.notFound("申请单不存在");
        if (!a.getApplicantId().equals(UserContext.getUserId())) throw BizException.forbidden("只能修改本人创建的申请草稿");
        if (!Set.of("DRAFT", "REJECTED").contains(a.getStatus())) throw new BizException(409, 40900, "仅草稿或被驳回状态可修改（当前状态：" + a.getStatus() + "）");
        List<Map<String, Object>> items = validateItems(body.get("items"));
        if (body.get("reason") != null && String.valueOf(body.get("reason")).trim().length() >= 2) a.setReason(String.valueOf(body.get("reason")));
        if (body.get("expectedDate") != null) {
            LocalDate ed = parseDate(body.get("expectedDate"));
            if (ed.isBefore(LocalDate.now())) throw BizException.badRequest("期望到货日期不能早于今天");
            a.setExpectedDate(ed);
        }
        itemMapper.delete(new LambdaQueryWrapper<DemandItem>().eq(DemandItem::getApplyId, id));
        for (Map<String, Object> item : items) {
            DemandItem di = new DemandItem();
            di.setApplyId(id);
            di.setMaterialId(Long.valueOf(String.valueOf(item.get("materialId"))));
            di.setQuantity(new BigDecimal(String.valueOf(item.get("quantity"))));
            di.setOrderedQty(BigDecimal.ZERO);
            itemMapper.insert(di);
        }
        a.setStatus("DRAFT");
        a.setVersion(a.getVersion() + 1);
        a.setUpdatedAt(LocalDateTime.now());
        applyMapper.updateById(a);
        return Map.of("id", a.getId(), "status", a.getStatus(), "version", a.getVersion());
    }

    @Transactional
    public Map<String, Object> submit(Long id) {
        DemandApply a = applyMapper.selectById(id);
        if (a == null) throw BizException.notFound("申请单不存在");
        if (!a.getApplicantId().equals(UserContext.getUserId())) throw BizException.forbidden("只能提交本人的申请草稿");
        if (!Set.of("DRAFT", "REJECTED").contains(a.getStatus())) throw new BizException(409, 40900, "当前状态不可提交评审（状态：" + a.getStatus() + "）");
        Long cnt = itemMapper.selectCount(new LambdaQueryWrapper<DemandItem>().eq(DemandItem::getApplyId, id));
        if (cnt == null || cnt == 0) throw BizException.badRequest("申请明细不能为空，不能提交评审");
        a.setStatus("PENDING");
        a.setVersion(a.getVersion() + 1);
        a.setUpdatedAt(LocalDateTime.now());
        applyMapper.updateById(a);
        writeEventOutbox("SC_DEMAND_EVENT:submitted", a, a.getVersion());
        auditLogSender.send("提交需求评审", a.getApplyNo() + " 提交评审");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", a.getId()); m.put("status", a.getStatus()); m.put("version", a.getVersion());
        return m;
    }

    @Transactional
    public Map<String, Object> review(Long id, Map<String, Object> body) {
        var u = UserContext.require();
        DemandApply a = applyMapper.selectById(id);
        if (a == null) throw BizException.notFound("申请单不存在");
        if (a.getApplicantId().equals(u.getUserId())) {
            throw new BizException(409, 40901, "职责分离限制：不能审批本人提交的需求申请");
        }
        if (body.get("version") != null && Integer.parseInt(String.valueOf(body.get("version"))) != a.getVersion()) {
            throw new BizException(409, 40902, "乐观锁冲突：该申请已被他人处理，请刷新后重试");
        }
        if (!"PENDING".equals(a.getStatus())) {
            throw new BizException(409, 40900, "只有待评审（PENDING）状态的申请可以评审，当前状态：" + a.getStatus());
        }
        String decRaw = body.get("decision") == null ? "" : String.valueOf(body.get("decision")).toUpperCase();
        boolean pass = Set.of("APPROVED", "APPROVE", "PASS", "通过").contains(decRaw);
        String opinion = body.get("opinion") == null ? "" : String.valueOf(body.get("opinion")).trim();
        if (!pass && opinion.isEmpty()) throw BizException.badRequest("驳回申请必须填写评审意见（原因）");
        String newStatus = pass ? "APPROVED" : "REJECTED";
        String decision = pass ? "APPROVED" : "REJECTED";

        int updated = applyMapper.update(null, new LambdaUpdateWrapper<DemandApply>()
                .eq(DemandApply::getId, id).eq(DemandApply::getStatus, "PENDING").eq(DemandApply::getVersion, a.getVersion())
                .set(DemandApply::getStatus, newStatus)
                .set(DemandApply::getVersion, a.getVersion() + 1)
                .set(DemandApply::getUpdatedAt, LocalDateTime.now()));
        if (updated == 0) throw new BizException(409, 40902, "乐观锁冲突：该申请已被他人处理，请刷新后重试");

        ReviewRecord rr = new ReviewRecord();
        rr.setApplyId(id);
        rr.setReviewerId(u.getUserId());
        rr.setDecision(decision);
        rr.setOpinion(opinion.isEmpty() ? (pass ? "同意，请按计划采购" : "") : opinion);
        rr.setCreatedAt(LocalDateTime.now());
        reviewMapper.insert(rr);

        writeEventOutbox(pass ? "SC_DEMAND_EVENT:approved" : "SC_DEMAND_EVENT:rejected", a, a.getVersion() + 1);
        auditLogSender.send(pass ? "需求评审通过" : "需求评审驳回", a.getApplyNo() + " 评审意见：" + rr.getOpinion());

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("id", id); res.put("status", newStatus); res.put("version", a.getVersion() + 1);
        res.put("reviewerName", u.getRealName());
        return res;
    }

    @Transactional
    public Map<String, Object> close(Long id) {
        DemandApply a = applyMapper.selectById(id);
        if (a == null) throw BizException.notFound("申请单不存在");
        if (!a.getApplicantId().equals(UserContext.getUserId()) && !"ADMIN".equals(UserContext.getRole())) {
            throw BizException.forbidden("只能关闭本人创建的申请单");
        }
        if ("CLOSED".equals(a.getStatus())) throw new BizException(409, 40900, "该申请已是关闭状态");
        a.setStatus("CLOSED");
        a.setVersion(a.getVersion() + 1);
        a.setUpdatedAt(LocalDateTime.now());
        applyMapper.updateById(a);
        auditLogSender.send("关闭需求申请", a.getApplyNo() + " 手动关闭");
        return Map.of("id", id, "status", "CLOSED", "version", a.getVersion());
    }

    private void writeEventOutbox(String topicTag, DemandApply a, int version) {
        List<DemandItem> items = itemMapper.selectList(new LambdaQueryWrapper<DemandItem>().eq(DemandItem::getApplyId, a.getId()));
        Map<String, Object> payload = new HashMap<>();
        payload.put("applyId", a.getId());
        payload.put("applyNo", a.getApplyNo());
        payload.put("applicantId", a.getApplicantId());
        payload.put("bizVersion", version);
        List<Long> matIds = new ArrayList<>();
        for (DemandItem di : items) matIds.add(di.getMaterialId());
        payload.put("materialIds", matIds);
        outboxService.write(topicTag, "DEMAND", a.getId(), version, payload);
    }

    private List<Map<String, Object>> validateItems(Object itemsObj) {
        if (!(itemsObj instanceof List<?> rawList) || rawList.isEmpty()) throw BizException.badRequest("明细数组 items 至少 1 行");
        List<Map<String, Object>> items = new ArrayList<>();
        Set<Long> matIds = new HashSet<>();
        for (Object o : rawList) {
            if (!(o instanceof Map<?, ?>)) throw BizException.badRequest("明细行格式不正确");
            Map<String, Object> row = new HashMap<>();
            for (var e : ((Map<?, ?>) o).entrySet()) row.put(String.valueOf(e.getKey()), e.getValue());
            if (row.get("materialId") == null) throw BizException.badRequest("明细 materialId 不能为空");
            Long mid = Long.valueOf(String.valueOf(row.get("materialId")));
            BigDecimal qty = new BigDecimal(String.valueOf(row.getOrDefault("quantity", "0")));
            if (qty.compareTo(BigDecimal.ZERO) <= 0) throw BizException.badRequest("明细申请数量必须大于 0");
            if (!matIds.add(mid)) throw BizException.badRequest("物料 " + mid + " 在明细中重复，请修改数量合并");
            row.put("materialId", mid);
            row.put("quantity", qty);
            items.add(row);
        }
        Map<Long, Map<String, Object>> matMap = materialMapOf(new ArrayList<>(matIds));
        for (Map<String, Object> it : items) {
            Long mid = (Long) it.get("materialId");
            Map<String, Object> md = matMap.get(mid);
            if (md == null) throw BizException.notFound("物料不存在：ID " + mid);
            if (!Integer.valueOf(1).equals(toInt(md.get("enabled")))) {
                throw new BizException(409, 40900, "物料 " + md.get("materialCode") + " 已停用，不允许新建申请");
            }
        }
        return items;
    }

    public Map<Long, Map<String, Object>> materialMapOf(List<Long> ids) {
        Map<Long, Map<String, Object>> map = new HashMap<>();
        if (ids == null || ids.isEmpty()) return map;
        try {
            var r = systemClient.batchMaterials(ids);
            if (r != null && r.getData() != null) {
                for (Map<String, Object> m : r.getData()) map.put(Long.valueOf(String.valueOf(m.get("id"))), m);
            }
        } catch (Exception e) {
            throw new BizException(503, 50301, "无法连接物料主数据服务（system-service）校验物料状态：" + e.getClass().getSimpleName());
        }
        return map;
    }

    public Map<Long, String> userNames(Collection<Long> ids) {
        Map<Long, String> map = new HashMap<>();
        List<Long> clean = ids.stream().filter(Objects::nonNull).distinct().toList();
        if (clean.isEmpty()) return map;
        try {
            var r = systemClient.briefUsers(Map.of("ids", clean));
            if (r != null && r.getData() != null) {
                for (Map<String, Object> m : r.getData()) map.put(Long.valueOf(String.valueOf(m.get("userId"))), String.valueOf(m.get("realName")));
            }
        } catch (Exception ignored) {
            // 姓名查询失败不阻断列表展示
        }
        return map;
    }

    public List<Map<String, Object>> approvedInfo(Collection<Long> itemIds) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (itemIds == null || itemIds.isEmpty()) return out;
        List<DemandItem> items = itemMapper.selectBatchIds(new HashSet<>(itemIds));
        Map<Long, DemandApply> applyMap = new HashMap<>();
        for (DemandItem it : items) {
            if (!applyMap.containsKey(it.getApplyId())) applyMap.put(it.getApplyId(), applyMapper.selectById(it.getApplyId()));
        }
        for (DemandItem it : items) {
            DemandApply a = applyMap.get(it.getApplyId());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("demandItemId", it.getId());
            m.put("applyId", it.getApplyId());
            m.put("applyNo", a == null ? null : a.getApplyNo());
            m.put("applyStatus", a == null ? null : a.getStatus());
            m.put("materialId", it.getMaterialId());
            m.put("quantity", it.getQuantity());
            m.put("orderedQty", it.getOrderedQty());
            m.put("remainQty", it.getQuantity().subtract(it.getOrderedQty()));
            m.put("expectedDate", a == null ? null : a.getExpectedDate());
            out.add(m);
        }
        return out;
    }

    private LocalDate parseDate(Object o) {
        if (o == null || String.valueOf(o).isBlank()) throw BizException.badRequest("expectedDate 不能为空");
        try { return LocalDate.parse(String.valueOf(o).substring(0, 10)); }
        catch (Exception e) { throw BizException.badRequest("日期格式必须为 YYYY-MM-DD"); }
    }

    private BigDecimal toBd(Object o) { return o == null ? BigDecimal.ZERO : new BigDecimal(String.valueOf(o)); }
    private Integer toInt(Object o) { return o == null ? null : Integer.valueOf(String.valueOf(o)); }
}
