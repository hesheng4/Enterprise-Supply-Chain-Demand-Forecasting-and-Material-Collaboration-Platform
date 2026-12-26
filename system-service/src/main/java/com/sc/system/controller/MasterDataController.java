package com.sc.system.controller;

import com.sc.common.core.Result;
import com.sc.common.web.audit.AuditLogSender;
import com.sc.common.web.annotation.RequireRole;
import com.sc.common.web.util.PageUtils;
import com.sc.system.service.MasterDataService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
public class MasterDataController {
    @Autowired
    private MasterDataService masterDataService;
    @Autowired
    private AuditLogSender auditLogSender;

    @GetMapping("/api/materials")
    @RequireRole({"PLANNER", "BUYER", "ADMIN"})
    public Result<Map<String, Object>> materials(@RequestParam(defaultValue = "1") int page,
                                                 @RequestParam(defaultValue = "10") int pageSize,
                                                 @RequestParam(required = false) String keyword,
                                                 @RequestParam(required = false) String category,
                                                 @RequestParam(required = false) Integer enabled) {
        return Result.ok(PageUtils.wrap(masterDataService.pageMaterials(page, pageSize, keyword, category, enabled)));
    }

    @PostMapping("/api/materials")
    @RequireRole({"PLANNER", "ADMIN"})
    public Result<Map<String, Object>> createMaterial(@RequestBody Map<String, Object> body) {
        Map<String, Object> data = masterDataService.saveMaterial(body, null);
        auditLogSender.send("新增物料", "新增物料 " + data.get("materialCode") + " " + data.get("materialName"));
        return Result.ok("物料已新增", data);
    }

    @PutMapping("/api/materials/{id}")
    @RequireRole({"PLANNER", "ADMIN"})
    public Result<Map<String, Object>> updateMaterial(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        Map<String, Object> data = masterDataService.saveMaterial(body, id);
        auditLogSender.send("修改物料参数", "修改物料 ID=" + id + "（已发 Outbox 预警重算消息）");
        return Result.ok("物料已更新", data);
    }

    @GetMapping("/api/suppliers")
    @RequireRole({"PLANNER", "BUYER", "ADMIN"})
    public Result<List<Map<String, Object>>> suppliers(@RequestParam(required = false) Integer status) {
        return Result.ok(masterDataService.listSuppliers(status));
    }

    @PostMapping("/api/suppliers")
    @RequireRole({"ADMIN"})
    public Result<Map<String, Object>> createSupplier(@RequestBody Map<String, Object> body) {
        Map<String, Object> data = masterDataService.saveSupplier(body, null);
        auditLogSender.send("新增供应商", "新增供应商 " + data.get("supplierName"));
        return Result.ok("供应商已新增", data);
    }

    @PutMapping("/api/suppliers/{id}")
    @RequireRole({"ADMIN"})
    public Result<Map<String, Object>> updateSupplier(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        Map<String, Object> data = masterDataService.saveSupplier(body, id);
        auditLogSender.send("修改供应商", "修改供应商 ID=" + id);
        return Result.ok("供应商已更新", data);
    }

    @GetMapping("/api/portal/materials")
    @RequireRole({"SUPPLIER"})
    public Result<Map<String, Object>> portalMaterials(@RequestParam(defaultValue = "1") int page,
                                                       @RequestParam(defaultValue = "50") int pageSize) {
        return Result.ok(PageUtils.wrap(masterDataService.portalMaterials(page, pageSize)));
    }
}
