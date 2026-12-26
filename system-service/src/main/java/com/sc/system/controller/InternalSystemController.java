package com.sc.system.controller;

import com.sc.common.core.BizException;
import com.sc.common.core.Result;
import com.sc.system.entity.Supplier;
import com.sc.system.mapper.SupplierMapper;
import com.sc.system.service.MasterDataService;
import com.sc.system.service.UserService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

@RestController
public class InternalSystemController {
    @Autowired
    private MasterDataService masterDataService;
    @Autowired
    private UserService userService;
    @Autowired
    private SupplierMapper supplierMapper;

    @GetMapping("/internal/materials/all")
    public Result<List<Map<String, Object>>> allMaterials() {
        List<Long> ids = new ArrayList<>();
        for (var m : masterDataService.materialMap().keySet()) ids.add(m);
        return Result.ok(masterDataService.batchMaterials(ids));
    }

    @GetMapping("/internal/materials/batch")
    public Result<List<Map<String, Object>>> batchMaterials(@RequestParam(required = false) List<Long> ids) {
        return Result.ok(masterDataService.batchMaterials(ids));
    }

    @GetMapping("/internal/suppliers/{id}")
    public Result<Map<String, Object>> supplierById(@PathVariable Long id) {
        Supplier s = supplierMapper.selectById(id);
        if (s == null) throw BizException.notFound("供应商不存在：" + id);
        Map<String, Object> m = masterDataService.toSupplierVO(s);
        m.put("code", m.get("supplierCode"));
        m.put("name", m.get("supplierName"));
        return Result.ok(m);
    }

    @PostMapping("/internal/suppliers/batch")
    public Result<List<Map<String, Object>>> batchSuppliers(@RequestBody Map<String, Object> body) {
        List<Long> ids = new ArrayList<>();
        Object raw = body.get("ids");
        if (raw instanceof List<?> l) for (Object o : l) ids.add(Long.valueOf(String.valueOf(o)));
        return Result.ok(masterDataService.batchSuppliers(ids));
    }

    @PostMapping("/internal/users/brief")
    public Result<List<Map<String, Object>>> userBriefs(@RequestBody Map<String, Object> body) {
        List<Long> ids = new ArrayList<>();
        Object raw = body.get("ids");
        if (raw instanceof List<?> l) for (Object o : l) ids.add(Long.valueOf(String.valueOf(o)));
        return Result.ok(userService.briefByIds(ids));
    }

    @GetMapping("/internal/users/{id}")
    public Result<Map<String, Object>> userById(@PathVariable Long id) {
        List<Map<String, Object>> list = userService.briefByIds(List.of(id));
        return Result.ok(list.isEmpty() ? null : list.get(0));
    }
}
