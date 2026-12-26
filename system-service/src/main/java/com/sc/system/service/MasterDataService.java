package com.sc.system.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.sc.common.core.BizException;
import com.sc.common.core.PriceMaskUtil;
import com.sc.common.core.UserContext;
import com.sc.common.web.mq.OutboxService;
import com.sc.system.entity.Material;
import com.sc.system.entity.Supplier;
import com.sc.system.mapper.MaterialMapper;
import com.sc.system.mapper.SupplierMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;

@Service
public class MasterDataService {
    @Autowired
    private MaterialMapper materialMapper;
    @Autowired
    private SupplierMapper supplierMapper;
    @Autowired
    private OutboxService outboxService;

    public Page<Map<String, Object>> pageMaterials(int page, int pageSize, String keyword, String category, Integer enabled) {
        Page<Material> p = materialMapper.selectPage(new Page<>(Math.max(1, page), Math.min(100, Math.max(1, pageSize))),
                new LambdaQueryWrapper<Material>()
                        .and(keyword != null && !keyword.isBlank(), q -> q.like(Material::getMaterialCode, keyword).or().like(Material::getMaterialName, keyword))
                        .eq(category != null && !category.isBlank(), Material::getCategory, category)
                        .eq(enabled != null, Material::getEnabled, enabled)
                        .orderByAsc(Material::getId));
        Map<Long, String> names = materialNameMap();
        String role = UserContext.getRole();
        Page<Map<String, Object>> out = new Page<>(p.getCurrent(), p.getSize(), p.getTotal());
        List<Map<String, Object>> list = new ArrayList<>();
        for (Material m : p.getRecords()) list.add(toMaterialVO(m, role, names));
        out.setRecords(list);
        return out;
    }

    public Map<String, Object> toMaterialVO(Material m, String role, Map<Long, String> nameMap) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", m.getId());
        map.put("materialCode", m.getMaterialCode());
        map.put("materialName", m.getMaterialName());
        map.put("spec", m.getSpec());
        map.put("unit", m.getUnit());
        map.put("category", m.getCategory());
        map.put("safetyStock", m.getSafetyStock());
        map.put("moq", m.getMoq());
        map.put("leadTimeDays", m.getLeadTimeDays());
        map.put("refPrice", PriceMaskUtil.refPrice(m.getRefPrice(), role));
        map.put("masked", !("BUYER".equals(role) || "ADMIN".equals(role)));
        map.put("substituteId", m.getSubstituteId());
        map.put("substituteName", m.getSubstituteId() == null ? null : nameMap.get(m.getSubstituteId()));
        map.put("enabled", m.getEnabled());
        return map;
    }

    public Map<Long, String> materialNameMap() {
        Map<Long, String> map = new HashMap<>();
        for (Material m : materialMapper.selectList(null)) map.put(m.getId(), m.getMaterialName());
        return map;
    }

    public Map<Long, Material> materialMap() {
        Map<Long, Material> map = new HashMap<>();
        for (Material m : materialMapper.selectList(null)) map.put(m.getId(), m);
        return map;
    }

    @Transactional
    public Map<String, Object> saveMaterial(Map<String, Object> body, Long idOrNull) {
        Material m = idOrNull == null ? new Material() : materialMapper.selectById(idOrNull);
        if (m == null) throw BizException.notFound("物料不存在：" + idOrNull);
        boolean isNew = idOrNull == null;
        if (isNew) {
            String code = str(body.get("materialCode"));
            if (code.isBlank()) throw BizException.badRequest("物料编码 materialCode 不能为空");
            Long cnt = materialMapper.selectCount(new LambdaQueryWrapper<Material>().eq(Material::getMaterialCode, code));
            if (cnt != null && cnt > 0) throw new BizException(409, 40900, "物料编码已存在：" + code);
            m.setMaterialCode(code);
            m.setCreatedAt(LocalDateTime.now());
            m.setEnabled(body.get("enabled") == null ? 1 : Integer.parseInt(str(body.get("enabled"))));
        }
        if (body.get("materialName") != null) m.setMaterialName(str(body.get("materialName")));
        if (m.getMaterialName() == null || m.getMaterialName().isBlank()) throw BizException.badRequest("物料名称 materialName 不能为空");
        if (body.get("spec") != null) m.setSpec(str(body.get("spec")));
        if (body.get("unit") != null) m.setUnit(str(body.get("unit")));
        if (m.getUnit() == null || m.getUnit().isBlank()) m.setUnit("件");
        if (body.get("category") != null) m.setCategory(str(body.get("category")));
        if (body.get("safetyStock") != null) m.setSafetyStock(new BigDecimal(str(body.get("safetyStock"))));
        if (m.getSafetyStock() == null) m.setSafetyStock(BigDecimal.ZERO);
        if (body.get("moq") != null) m.setMoq(new BigDecimal(str(body.get("moq"))));
        if (m.getMoq() == null) m.setMoq(BigDecimal.ONE);
        if (body.get("leadTimeDays") != null) m.setLeadTimeDays(Integer.valueOf(str(body.get("leadTimeDays"))));
        if (m.getLeadTimeDays() == null) m.setLeadTimeDays(7);
        if (body.get("refPrice") != null) m.setRefPrice(new BigDecimal(str(body.get("refPrice"))));
        if (m.getRefPrice() == null) m.setRefPrice(BigDecimal.ZERO);
        if (body.get("substituteId") != null) {
            String sid = str(body.get("substituteId"));
            m.setSubstituteId(sid.isBlank() || "null".equals(sid) ? null : Long.valueOf(sid));
        }
        if (body.get("enabled") != null && !isNew) m.setEnabled(Integer.valueOf(str(body.get("enabled"))));
        if (isNew) materialMapper.insert(m); else materialMapper.updateById(m);
        // 参数变更写本库 Outbox（SC_STOCK_EVENT:changed），由 inventory 预警组重算水位
        Map<String, Object> payload = new HashMap<>();
        payload.put("materialId", m.getId());
        payload.put("matId", m.getId());
        payload.put("changeReason", "MASTER_DATA_UPDATED");
        payload.put("safetyStock", m.getSafetyStock());
        outboxService.write("SC_STOCK_EVENT:changed", "MATERIAL", m.getId(), m.getEnabled(), payload);
        return toMaterialVO(m, UserContext.getRole(), materialNameMap());
    }

    public Page<Map<String, Object>> portalMaterials(int page, int pageSize) {
        Page<Material> p = materialMapper.selectPage(new Page<>(Math.max(1, page), Math.min(100, Math.max(1, pageSize))),
                new LambdaQueryWrapper<Material>().eq(Material::getEnabled, 1).orderByAsc(Material::getId));
        Page<Map<String, Object>> out = new Page<>(p.getCurrent(), p.getSize(), p.getTotal());
        List<Map<String, Object>> list = new ArrayList<>();
        for (Material m : p.getRecords()) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("materialCode", m.getMaterialCode());
            map.put("materialName", m.getMaterialName());
            map.put("spec", m.getSpec());
            map.put("unit", m.getUnit());
            map.put("leadTimeDays", m.getLeadTimeDays());
            map.put("moq", m.getMoq());
            list.add(map);
        }
        out.setRecords(list);
        return out;
    }

    public List<Map<String, Object>> batchMaterials(Collection<Long> ids) {
        List<Map<String, Object>> list = new ArrayList<>();
        if (ids == null || ids.isEmpty()) return list;
        for (Material m : materialMapper.selectBatchIds(new HashSet<>(ids))) {
            Map<String, Object> map = new HashMap<>();
            map.put("id", m.getId());
            map.put("code", m.getMaterialCode());
            map.put("materialCode", m.getMaterialCode());
            map.put("name", m.getMaterialName());
            map.put("materialName", m.getMaterialName());
            map.put("spec", m.getSpec());
            map.put("unit", m.getUnit());
            map.put("safetyStock", m.getSafetyStock());
            map.put("moq", m.getMoq());
            map.put("leadTimeDays", m.getLeadTimeDays());
            map.put("enabled", m.getEnabled());
            map.put("substituteId", m.getSubstituteId());
            list.add(map);
        }
        return list;
    }

    public List<Map<String, Object>> listSuppliers(Integer status) {
        List<Supplier> list = supplierMapper.selectList(new LambdaQueryWrapper<Supplier>()
                .eq(status != null, Supplier::getStatus, status).orderByAsc(Supplier::getId));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Supplier s : list) out.add(toSupplierVO(s));
        return out;
    }

    public Map<String, Object> toSupplierVO(Supplier s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", s.getId());
        m.put("supplierCode", s.getSupplierCode());
        m.put("supplierName", s.getSupplierName());
        m.put("contactName", s.getContactName());
        m.put("contactPhone", s.getContactPhone());
        m.put("leadTimeDays", s.getLeadTimeDays());
        m.put("status", s.getStatus());
        return m;
    }

    @Transactional
    public Map<String, Object> saveSupplier(Map<String, Object> body, Long idOrNull) {
        Supplier s = idOrNull == null ? new Supplier() : supplierMapper.selectById(idOrNull);
        if (s == null) throw BizException.notFound("供应商不存在：" + idOrNull);
        boolean isNew = idOrNull == null;
        if (isNew) {
            String code = str(body.get("supplierCode"));
            if (code.isBlank()) throw BizException.badRequest("供应商编码 supplierCode 不能为空");
            Long cnt = supplierMapper.selectCount(new LambdaQueryWrapper<Supplier>().eq(Supplier::getSupplierCode, code));
            if (cnt != null && cnt > 0) throw new BizException(409, 40900, "供应商编码已存在：" + code);
            s.setSupplierCode(code);
            s.setCreatedAt(LocalDateTime.now());
            s.setStatus(1);
        }
        if (body.get("supplierName") != null) s.setSupplierName(str(body.get("supplierName")));
        if (s.getSupplierName() == null || s.getSupplierName().isBlank()) throw BizException.badRequest("供应商名称 supplierName 不能为空");
        if (body.get("contactName") != null) s.setContactName(str(body.get("contactName")));
        if (body.get("contactPhone") != null) s.setContactPhone(str(body.get("contactPhone")));
        if (body.get("leadTimeDays") != null) s.setLeadTimeDays(Integer.valueOf(str(body.get("leadTimeDays"))));
        if (s.getLeadTimeDays() == null) s.setLeadTimeDays(7);
        if (body.get("status") != null) s.setStatus(Integer.valueOf(str(body.get("status"))));
        if (isNew) supplierMapper.insert(s); else supplierMapper.updateById(s);
        return toSupplierVO(s);
    }

    public Map<Long, String> supplierNameMap() {
        Map<Long, String> map = new HashMap<>();
        for (Supplier s : supplierMapper.selectList(null)) map.put(s.getId(), s.getSupplierName());
        return map;
    }

    public List<Map<String, Object>> batchSuppliers(Collection<Long> ids) {
        List<Map<String, Object>> list = new ArrayList<>();
        if (ids == null || ids.isEmpty()) return list;
        for (Supplier s : supplierMapper.selectBatchIds(new HashSet<>(ids))) {
            Map<String, Object> m = new HashMap<>();
            m.put("id", s.getId());
            m.put("supplierCode", s.getSupplierCode());
            m.put("supplierName", s.getSupplierName());
            m.put("leadTimeDays", s.getLeadTimeDays());
            m.put("status", s.getStatus());
            list.add(m);
        }
        return list;
    }

    private String str(Object o) { return o == null ? "" : String.valueOf(o); }
}
