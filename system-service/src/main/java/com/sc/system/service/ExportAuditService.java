package com.sc.system.service;

import com.alibaba.excel.EasyExcel;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sc.common.core.BizException;
import com.sc.common.core.Result;
import com.sc.common.core.UserContext;
import com.sc.common.web.audit.AuditLogSender;
import com.sc.system.entity.ExportAuditLog;
import com.sc.common.web.util.PageUtils;
import com.sc.system.entity.OperationLog;
import com.sc.system.entity.SysUser;
import com.sc.system.feign.DemandOpsClient;
import com.sc.system.feign.ExportSourceOps;
import com.sc.system.feign.InventoryOpsClient;
import com.sc.system.feign.ProcurementOpsClient;
import com.sc.system.mapper.ExportAuditLogMapper;
import com.sc.system.mapper.OperationLogMapper;
import com.sc.system.mapper.SysUserMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import java.io.File;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Service
public class ExportAuditService {
    @Autowired
    private ExportAuditLogMapper exportMapper;
    @Autowired
    private OperationLogMapper operationLogMapper;
    @Autowired
    private SysUserMapper userMapper;
    @Autowired
    private ProcurementOpsClient procurementOps;
    @Autowired
    private DemandOpsClient demandOps;
    @Autowired
    private InventoryOpsClient inventoryOps;
    @Autowired
    private AuditLogSender auditLogSender;

    @Value("${audit.export.dir:D:/supply-chain-data/exports}")
    private String exportDir;
    @Value("${audit.export.approve-all-price:false}")
    private boolean approveAllPrice;

    private static final Map<String, String> COL_CN = new LinkedHashMap<>();
    static {
        COL_CN.put("applyNo", "申请单号"); COL_CN.put("poNo", "采购单号"); COL_CN.put("asnNo", "送货单号");
        COL_CN.put("supplierName", "供应商"); COL_CN.put("materialCode", "物料编码"); COL_CN.put("materialName", "物料名称");
        COL_CN.put("unit", "单位"); COL_CN.put("quantity", "数量"); COL_CN.put("unitPrice", "单价(元)");
        COL_CN.put("amount", "金额(元)"); COL_CN.put("totalAmount", "总金额(元)"); COL_CN.put("expectedDate", "约定交期");
        COL_CN.put("shipDate", "发货日期"); COL_CN.put("shipQty", "发货数量"); COL_CN.put("receivedQty", "已签收数量");
        COL_CN.put("onHandQty", "现存量"); COL_CN.put("inTransitQty", "在途量"); COL_CN.put("safetyStock", "安全库存");
        COL_CN.put("status", "状态"); COL_CN.put("applyStatus", "申请状态"); COL_CN.put("reason", "申请事由");
        COL_CN.put("masked", "是否脱敏"); COL_CN.put("createdAt", "创建时间");
    }

    private ExportSourceOps pickSource(String exportType) {
        return switch (exportType) {
            case "PO", "DELIVERY" -> procurementOps;
            case "DEMAND" -> demandOps;
            case "INVENTORY" -> inventoryOps;
            default -> throw BizException.badRequest("exportType 只能是 PO/INVENTORY/DEMAND/DELIVERY");
        };
    }

    public Map<String, Object> createExport(Map<String, Object> body) {
        String type = String.valueOf(body.getOrDefault("exportType", ""));
        Set<String> allTypes = Set.of("PO", "INVENTORY", "DEMAND", "DELIVERY");
        if (!allTypes.contains(type)) throw BizException.badRequest("exportType 只能是 PO/INVENTORY/DEMAND/DELIVERY");
        var u = UserContext.require();
        if ("SUPPLIER".equals(u.getRole()) && !Set.of("PO", "DELIVERY").contains(type)) {
            throw BizException.forbidden("库存台账与需求汇总属于企业内部数据，供应商仅支持导出本企业 PO 或 DELIVERY");
        }
        boolean includeReconcile = Boolean.TRUE.equals(body.get("includeFullReconcile"));
        Object qObj = body.get("queryCondition");
        Map<String, Object> query = new HashMap<>();
        if (qObj instanceof Map<?, ?> m) {
            for (var e : m.entrySet()) query.put(String.valueOf(e.getKey()), e.getValue());
        }
        if ("SUPPLIER".equals(u.getRole())) query.put("supplierId", u.getSupplierId());

        Map<String, Object> req = new HashMap<>();
        req.put("exportType", type);
        req.put("callerRole", u.getRole());
        req.put("callerUserId", u.getUserId());
        req.put("callerSupplierId", u.getSupplierId());
        req.put("queryCondition", query);
        req.put("page", 1);
        req.put("pageSize", 10000);

        Map<String, Object> pageData;
        try {
            Result<Map<String, Object>> resp = pickSource(type).queryExport(req);
            if (resp == null || resp.getCode() != 0 || resp.getData() == null) {
                throw new BizException(503, 50301, "源数据微服务导出查询失败，请稍后重试");
            }
            pageData = resp.getData();
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(503, 50301, "源数据微服务暂不可用，导出未执行：" + e.getClass().getSimpleName());
        }

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> records = pageData.get("records") instanceof List<?> l
                ? (List<Map<String, Object>>) l : new ArrayList<>();
        long totalRows = pageData.get("total") instanceof Number n ? n.longValue() : records.size();

        String maskRule = switch (u.getRole()) {
            case "PLANNER" -> "PRICE_FULL_MASK";
            case "SUPPLIER" -> "OWNER_ONLY_NO_REF";
            default -> "PRICE_VISIBLE";
        };
        boolean needApprove = !"ADMIN".equals(u.getRole())
                && ((approveAllPrice && Set.of("PO", "DELIVERY", "INVENTORY").contains(type))
                    || ("PO".equals(type) && (includeReconcile || totalRows > 5000)));

        String exportNo = "EXP" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss")) + String.format("%04d", new Random().nextInt(10000));
        String fileName = exportNo + "_" + UUID.randomUUID().toString().substring(0, 6) + ".xlsx";
        File dir = new File(exportDir);
        if (!dir.exists() && !dir.mkdirs()) throw new BizException(500, 50000, "无法创建导出目录：" + exportDir);
        File file = new File(dir, fileName);

        // 写 Excel：表头中文 + 首行水印 + 数据（价格已在源服务脱敏）
        List<List<String>> head = new ArrayList<>();
        head.add(List.of("导出字段"));
        // 用 record keys 顺序生成表头
        Set<String> keys = new LinkedHashSet<>();
        if (!records.isEmpty()) keys.addAll(records.get(0).keySet());
        else keys.addAll(List.of("poNo", "materialCode", "materialName", "quantity", "unitPrice", "totalAmount", "status"));
        head = new ArrayList<>();
        for (String k : keys) head.add(List.of(COL_CN.getOrDefault(k, k)));
        List<List<Object>> rows = new ArrayList<>();
        List<Object> wm = new ArrayList<>();
        for (int i = 0; i < keys.size(); i++) {
            wm.add(i == 0 ? "【内部资料水印】" + exportNo + " 导出人：" + u.getRealName() + "（" + u.getRole() + "） 脱敏规则：" + maskRule : "");
        }
        rows.add(wm);
        for (Map<String, Object> rec : records) {
            List<Object> r = new ArrayList<>();
            for (String k : keys) {
                Object val = rec.get(k);
                r.add(val == null ? "" : val);
            }
            rows.add(r);
        }
        try {
            EasyExcel.write(file).head(head).sheet("供应链导出数据").doWrite(rows);
        } catch (Exception e) {
            throw new BizException(500, 50000, "生成 Excel 文件失败：" + e.getMessage());
        }
        String sha256 = sha256Hex(file);

        ExportAuditLog logRow = new ExportAuditLog();
        logRow.setExportNo(exportNo);
        logRow.setUserId(u.getUserId());
        logRow.setExportType(type);
        try {
            String qc = new ObjectMapper().writeValueAsString(query);
            logRow.setQueryCondition(qc.length() > 490 ? qc.substring(0, 490) : qc);
        } catch (Exception e) {
            logRow.setQueryCondition("{}");
        }
        logRow.setMaskRule(maskRule);
        logRow.setNeedApprove(needApprove ? 1 : 0);
        logRow.setStatus(needApprove ? "PENDING" : "READY");
        logRow.setFileName(fileName);
        logRow.setFileSha256(sha256);
        logRow.setRowCount(records.size());
        logRow.setDownloadedCount(0);
        logRow.setIp("127.0.0.1");
        logRow.setCreatedAt(LocalDateTime.now());
        exportMapper.insert(logRow);

        auditLogSender.send("创建数据导出", "导出编号 " + exportNo + " 类型 " + type + " 行数 " + records.size() + " 脱敏规则 " + maskRule + (needApprove ? "（待审批）" : ""));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", logRow.getId());
        data.put("exportNo", exportNo);
        data.put("status", logRow.getStatus());
        data.put("needApprove", needApprove);
        data.put("rowCount", records.size());
        data.put("fileSha256", sha256);
        data.put("maskRule", maskRule);
        return data;
    }

    public String createExportMessage(boolean needApprove) {
        return needApprove ? "该导出涉及大批量敏感价格数据，已提交管理员审批（S01）" : "导出成功，文件已生成";
    }

    public Page<Map<String, Object>> pageExports(int page, int pageSize, String status) {
        var u = UserContext.require();
        Page<ExportAuditLog> p = exportMapper.selectPage(new Page<>(Math.max(1, page), Math.min(100, Math.max(1, pageSize))),
                new LambdaQueryWrapper<ExportAuditLog>()
                        .eq(!"ADMIN".equals(u.getRole()), ExportAuditLog::getUserId, u.getUserId())
                        .eq(status != null && !status.isBlank(), ExportAuditLog::getStatus, status)
                        .orderByDesc(ExportAuditLog::getId));
        Map<Long, String> names = new HashMap<>();
        for (SysUser su : userMapper.selectList(null)) names.put(su.getId(), su.getRealName());
        Page<Map<String, Object>> out = new Page<>(p.getCurrent(), p.getSize(), p.getTotal());
        List<Map<String, Object>> list = new ArrayList<>();
        for (ExportAuditLog r : p.getRecords()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.getId());
            m.put("exportNo", r.getExportNo());
            m.put("userId", r.getUserId());
            m.put("userName", names.get(r.getUserId()));
            m.put("exportType", r.getExportType());
            m.put("maskRule", r.getMaskRule());
            m.put("needApprove", r.getNeedApprove() != null && r.getNeedApprove() == 1);
            m.put("status", r.getStatus());
            m.put("fileName", r.getFileName());
            m.put("fileSha256", r.getFileSha256());
            m.put("rowCount", r.getRowCount());
            m.put("downloadedCount", r.getDownloadedCount());
            m.put("createdAt", r.getCreatedAt());
            list.add(m);
        }
        out.setRecords(list);
        return out;
    }

    public ResponseEntity<Resource> download(Long id) {
        var u = UserContext.require();
        ExportAuditLog r = exportMapper.selectById(id);
        if (r == null) throw BizException.notFound("导出任务不存在：" + id);
        if (!r.getUserId().equals(u.getUserId()) && !"ADMIN".equals(u.getRole())) {
            auditLogSender.send("越权下载导出文件拦截", "尝试下载他人导出任务 id=" + id + " 单号 " + r.getExportNo());
            throw new BizException(403, 40302, "导出文件归属校验失败：只能下载本人创建的导出文件（或管理员），已记录日志");
        }
        if (!"READY".equals(r.getStatus())) {
            throw new BizException(403, 40303, "该导出文件当前状态不可下载（状态：" + r.getStatus() + "，需管理员审批通过）");
        }
        try {
            File base = new File(exportDir).getCanonicalFile();
            File f = new File(base, r.getFileName()).getCanonicalFile();
            if (!f.getPath().startsWith(base.getPath() + File.separator)) {
                throw new BizException(403, 40300, "非法文件路径");
            }
            if (!f.exists()) throw new BizException(404, 40401, "导出文件已被清理，请重新导出");
            String actualSha = sha256Hex(f);
            if (r.getFileSha256() != null && !actualSha.equals(r.getFileSha256())) {
                throw new BizException(409, 40900, "文件完整性校验失败（SHA-256 不一致），请勿下载");
            }
            r.setDownloadedCount((r.getDownloadedCount() == null ? 0 : r.getDownloadedCount()) + 1);
            exportMapper.updateById(r);
            auditLogSender.send("下载导出文件", "下载导出文件 " + r.getExportNo() + " 第 " + r.getDownloadedCount() + " 次");
            Resource res = new FileSystemResource(f);
            String encoded = URLEncoder.encode(r.getExportNo() + ".xlsx", StandardCharsets.UTF_8).replace("+", "%20");
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + encoded)
                    .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                    .body(res);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(500, 50000, "下载文件失败：" + e.getMessage());
        }
    }

    public Map<String, Object> approve(Long id, Map<String, Object> body) {
        ExportAuditLog r = exportMapper.selectById(id);
        if (r == null) throw BizException.notFound("导出任务不存在：" + id);
        if (!"PENDING".equals(r.getStatus())) throw new BizException(409, 40900, "只有 PENDING 状态的导出任务需要审批（当前状态：" + r.getStatus() + "）");
        Object dec = body.getOrDefault("decision", body.get("status"));
        boolean pass;
        if (body.get("approved") != null) pass = Boolean.parseBoolean(String.valueOf(body.get("approved")));
        else pass = "APPROVED".equalsIgnoreCase(String.valueOf(dec)) || "READY".equalsIgnoreCase(String.valueOf(dec)) || "通过".equals(String.valueOf(dec));
        r.setStatus(pass ? "READY" : "REJECTED");
        exportMapper.updateById(r);
        auditLogSender.send(pass ? "导出审批通过" : "导出审批驳回", "导出单号 " + r.getExportNo() + (body.get("reason") != null ? " 原因：" + body.get("reason") : ""));
        return Map.of("id", r.getId(), "status", r.getStatus());
    }

    public Map<String, Object> pageOperations(int page, int pageSize, String action, String role) {
        Page<OperationLog> p = operationLogMapper.selectPage(new Page<>(Math.max(1, page), Math.min(100, Math.max(1, pageSize))),
                new LambdaQueryWrapper<OperationLog>()
                        .like(action != null && !action.isBlank(), OperationLog::getAction, action)
                        .eq(role != null && !role.isBlank(), OperationLog::getRole, role)
                        .orderByDesc(OperationLog::getId));
        return PageUtils.wrap(p);
    }

    public Map<String, Object> summary() {
        LocalDateTime dayStart = LocalDate.now().atStartOfDay();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("totalUsers", userMapper.selectCount(null));
        m.put("activeSuppliers", supplierMapper.selectCount(new LambdaQueryWrapper<com.sc.system.entity.Supplier>().eq(com.sc.system.entity.Supplier::getStatus, 1)));
        m.put("todayOpCount", operationLogMapper.selectCount(new LambdaQueryWrapper<OperationLog>().ge(OperationLog::getCreatedAt, dayStart)));
        m.put("pendingExportApprovals", exportMapper.selectCount(new LambdaQueryWrapper<ExportAuditLog>().eq(ExportAuditLog::getStatus, "PENDING")));
        m.put("todaySecurityBlocks", operationLogMapper.selectCount(new LambdaQueryWrapper<OperationLog>()
                .ge(OperationLog::getCreatedAt, dayStart)
                .and(q -> q.like(OperationLog::getAction, "越权").or().like(OperationLog::getAction, "拦截"))));
        return m;
    }

    @Autowired
    private com.sc.system.mapper.SupplierMapper supplierMapper;

    public static String sha256Hex(File file) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] bytes = Files.readAllBytes(file.toPath());
            byte[] digest = md.digest(bytes);
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new BizException(500, 50000, "SHA-256 计算失败");
        }
    }
}
