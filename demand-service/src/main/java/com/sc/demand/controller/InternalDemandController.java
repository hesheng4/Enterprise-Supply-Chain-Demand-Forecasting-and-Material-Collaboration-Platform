package com.sc.demand.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.sc.common.core.Result;
import com.sc.common.web.util.PageUtils;
import com.sc.demand.entity.DemandApply;
import com.sc.demand.entity.DemandItem;
import com.sc.demand.mapper.DemandApplyMapper;
import com.sc.demand.mapper.DemandItemMapper;
import com.sc.demand.service.DemandApplyService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.*;

@RestController
public class InternalDemandController {
    @Autowired
    private DemandApplyService demandApplyService;
    @Autowired
    private DemandItemMapper itemMapper;
    @Autowired
    private DemandApplyMapper applyMapper;

    @GetMapping("/internal/demands/items/approved-info")
    public Result<List<Map<String, Object>>> approvedInfo(@RequestParam(required = false) List<Long> ids) {
        return Result.ok(demandApplyService.approvedInfo(ids));
    }

    @PostMapping("/internal/exports/query")
    public Result<Map<String, Object>> queryExport(@RequestBody Map<String, Object> body) {
        Map<?, ?> qc = body.get("queryCondition") instanceof Map<?, ?> m ? m : Map.of();
        String status = qc.get("status") == null ? null : String.valueOf(qc.get("status"));
        List<DemandApply> list = applyMapper.selectList(new LambdaQueryWrapper<DemandApply>()
                .eq(status != null && !status.isBlank() && !"null".equals(status), DemandApply::getStatus, status)
                .orderByDesc(DemandApply::getId).last("LIMIT 10000"));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (DemandApply a : list) {
            List<DemandItem> items = itemMapper.selectList(new LambdaQueryWrapper<DemandItem>().eq(DemandItem::getApplyId, a.getId()));
            BigDecimal qtySum = BigDecimal.ZERO, ordSum = BigDecimal.ZERO;
            for (DemandItem it : items) { qtySum = qtySum.add(it.getQuantity()); ordSum = ordSum.add(it.getOrderedQty()); }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("applyNo", a.getApplyNo());
            r.put("reason", a.getReason());
            r.put("expectedDate", a.getExpectedDate());
            r.put("quantity", qtySum);
            r.put("orderedQty", ordSum);
            r.put("status", a.getStatus());
            r.put("createdAt", a.getCreatedAt() == null ? null : a.getCreatedAt().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
            rows.add(r);
        }
        return Result.ok(PageUtils.of(rows.size(), 1, 10000, rows));
    }
}
