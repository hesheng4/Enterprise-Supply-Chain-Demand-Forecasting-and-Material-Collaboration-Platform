package com.sc.system.init;

import com.sc.system.entity.Material;
import com.sc.system.entity.Supplier;
import com.sc.system.entity.SysUser;
import com.sc.system.mapper.MaterialMapper;
import com.sc.system.mapper.SupplierMapper;
import com.sc.system.mapper.SysUserMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.CommandLineRunner;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Component
public class SystemDataInitializer implements CommandLineRunner {
    private static final Logger log = LoggerFactory.getLogger(SystemDataInitializer.class);
    @Autowired
    private SysUserMapper userMapper;
    @Autowired
    private SupplierMapper supplierMapper;
    @Autowired
    private MaterialMapper materialMapper;
    @Autowired
    private BCryptPasswordEncoder passwordEncoder;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void run(String... args) {
        if (supplierMapper.selectCount(null) == 0) {
            addSupplier(1L, "SUP-001", "华东精密五金有限公司", "王经理", "13800001001", 7);
            addSupplier(2L, "SUP-002", "南方精工传动科技公司", "赵经理", "13800001002", 10);
            addSupplier(3L, "SUP-003", "恒远电子材料有限公司", "陈经理", "13800001003", 12);
            log.info("已初始化 3 家演示供应商");
        }
        if (userMapper.selectCount(null) == 0) {
            String hash = passwordEncoder.encode("123456");
            addUser("admin", hash, "系统管理员", "ADMIN", null);
            addUser("zhangwei", hash, "张伟", "PLANNER", null);
            addUser("liufang", hash, "刘芳", "PLANNER", null);
            addUser("lina", hash, "李娜", "BUYER", null);
            addUser("supplierA", hash, "王经理（供应商A）", "SUPPLIER", 1L);
            addUser("supplierB", hash, "赵经理（供应商B）", "SUPPLIER", 2L);
            addUser("supplierC", hash, "陈经理（供应商C）", "SUPPLIER", 3L);
            log.info("已初始化 7 个演示账号（密码均为 123456）");
        }
        if (materialMapper.selectCount(null) == 0) {
            addMaterial(1L, "M-1001", "铝合金外壳", "AL6061 120x80x4", "件", "结构件", "120", "100", 7, "120.00", 1);
            addMaterial(2L, "M-1002", "精密轴承 6204", "20x47x14", "套", "传动件", "200", "200", 10, "65.00", 1);
            addMaterial(3L, "M-1003", "伺服电机驱动器", "750W 220V", "台", "电气件", "20", "10", 12, "1450.00", 1);
            addMaterial(4L, "M-1004", "不锈钢内六角螺丝 M6", "M6x20 304", "颗", "标准件", "400", "1000", 5, "0.50", 1);
            addMaterial(5L, "M-1005", "绝缘PCB基板", "FR-4 1.6mm", "块", "电子料", "80", "50", 9, "28.00", 1);
            addMaterial(6L, "M-1099", "停用旧型号垫片", "OLD-10", "个", "结构件", "50", "50", 5, "1.00", 0);
            log.info("已初始化 6 种演示物料（M-1099 为停用物料）");
        }
    }

    private void addUser(String username, String hash, String realName, String role, Long supplierId) {
        SysUser u = new SysUser();
        u.setUsername(username); u.setPasswordHash(hash); u.setRealName(realName);
        u.setRole(role); u.setSupplierId(supplierId); u.setStatus(1); u.setCreatedAt(LocalDateTime.now());
        userMapper.insert(u);
    }

    private void addSupplier(Long id, String code, String name, String contact, String phone, int lead) {
        Supplier s = new Supplier();
        s.setId(id); s.setSupplierCode(code); s.setSupplierName(name);
        s.setContactName(contact); s.setContactPhone(phone); s.setLeadTimeDays(lead);
        s.setStatus(1); s.setCreatedAt(LocalDateTime.now());
        supplierMapper.insert(s);
    }

    private void addMaterial(Long id, String code, String name, String spec, String unit, String cat,
                             String safe, String moq, int lead, String price, int enabled) {
        Material m = new Material();
        m.setId(id); m.setMaterialCode(code); m.setMaterialName(name); m.setSpec(spec);
        m.setUnit(unit); m.setCategory(cat); m.setSafetyStock(new BigDecimal(safe));
        m.setMoq(new BigDecimal(moq)); m.setLeadTimeDays(lead); m.setRefPrice(new BigDecimal(price));
        m.setEnabled(enabled); m.setCreatedAt(LocalDateTime.now());
        materialMapper.insert(m);
    }
}
