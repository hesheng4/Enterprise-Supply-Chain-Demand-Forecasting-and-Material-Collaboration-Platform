package com.sc.system.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.sc.common.core.BizException;
import com.sc.common.core.JwtUtil;
import com.sc.common.core.Result;
import com.sc.common.core.UserContext;
import com.sc.system.entity.Supplier;
import com.sc.system.entity.SysUser;
import com.sc.system.mapper.SupplierMapper;
import com.sc.system.mapper.SysUserMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.*;

@Service
public class UserService {
    @Autowired
    private SysUserMapper userMapper;
    @Autowired
    private SupplierMapper supplierMapper;
    @Autowired
    private BCryptPasswordEncoder passwordEncoder;
    @Autowired
    private JwtUtil jwtUtil;
    @Value("${security.jwt.expire-hours:12}")
    private long expireHours;

    public Map<String, Object> login(String username, String rawPassword) {
        SysUser u = userMapper.selectOne(new LambdaQueryWrapper<SysUser>().eq(SysUser::getUsername, username));
        if (u == null || !passwordEncoder.matches(rawPassword == null ? "" : rawPassword, u.getPasswordHash())) {
            throw BizException.unauthorized("用户名或密码错误");
        }
        if (u.getStatus() != null && u.getStatus() == 0) {
            throw BizException.unauthorized("该账号已被停用，请联系管理员");
        }
        String token = jwtUtil.createToken(u.getId(), u.getUsername(), u.getRealName(), u.getRole(), u.getSupplierId());
        Map<String, Object> info = userBrief(u);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("token", token);
        data.put("tokenType", "Bearer");
        data.put("expiresInHours", expireHours);
        data.put("userInfo", info);
        return data;
    }

    public Map<String, Object> userBrief(SysUser u) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("userId", u.getId());
        m.put("username", u.getUsername());
        m.put("realName", u.getRealName());
        m.put("role", u.getRole());
        m.put("supplierId", u.getSupplierId());
        m.put("supplierName", supplierNameOf(u.getSupplierId()));
        m.put("status", u.getStatus());
        m.put("createdAt", u.getCreatedAt());
        return m;
    }

    public String supplierNameOf(Long supplierId) {
        if (supplierId == null) return null;
        Supplier s = supplierMapper.selectById(supplierId);
        return s == null ? null : s.getSupplierName();
    }

    public Map<String, Object> me() {
        var ctx = UserContext.require();
        SysUser u = userMapper.selectById(ctx.getUserId());
        if (u == null) throw BizException.unauthorized("登录账号不存在或已被删除");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("userId", u.getId());
        m.put("username", u.getUsername());
        m.put("realName", u.getRealName());
        m.put("role", u.getRole());
        m.put("supplierId", u.getSupplierId());
        m.put("supplierName", supplierNameOf(u.getSupplierId()));
        return m;
    }

    public Page<Map<String, Object>> pageUsers(int page, int pageSize, String role, String keyword) {
        Page<SysUser> p = new Page<>(Math.max(1, page), Math.min(100, Math.max(1, pageSize)));
        Page<SysUser> res = userMapper.selectPage(p, new LambdaQueryWrapper<SysUser>()
                .eq(role != null && !role.isBlank(), SysUser::getRole, role)
                .and(keyword != null && !keyword.isBlank(), q -> q.like(SysUser::getUsername, keyword).or().like(SysUser::getRealName, keyword))
                .orderByAsc(SysUser::getId));
        Page<Map<String, Object>> out = new Page<>(res.getCurrent(), res.getSize(), res.getTotal());
        List<Map<String, Object>> list = new ArrayList<>();
        for (SysUser u : res.getRecords()) list.add(userBrief(u));
        out.setRecords(list);
        return out;
    }

    public Map<String, Object> createUser(Map<String, Object> body) {
        String username = str(body.get("username"));
        String realName = str(body.get("realName"));
        String role = str(body.get("role"));
        String password = str(body.getOrDefault("password", "123456"));
        if (username.isBlank() || realName.isBlank() || role.isBlank()) throw BizException.badRequest("username、realName、role 不能为空");
        if (!Set.of("PLANNER", "BUYER", "SUPPLIER", "ADMIN").contains(role)) throw BizException.badRequest("role 只能是 PLANNER/BUYER/SUPPLIER/ADMIN");
        Long supplierId = body.get("supplierId") == null || str(body.get("supplierId")).isBlank() ? null : Long.valueOf(str(body.get("supplierId")));
        if ("SUPPLIER".equals(role) && supplierId == null) throw BizException.badRequest("供应商角色账号必须绑定 supplierId");
        Long cnt = userMapper.selectCount(new LambdaQueryWrapper<SysUser>().eq(SysUser::getUsername, username));
        if (cnt != null && cnt > 0) throw new BizException(409, 40900, "用户名已存在：" + username);
        SysUser u = new SysUser();
        u.setUsername(username);
        u.setRealName(realName);
        u.setRole(role);
        u.setSupplierId(supplierId);
        u.setPasswordHash(passwordEncoder.encode(password.isBlank() ? "123456" : password));
        u.setStatus(1);
        u.setCreatedAt(LocalDateTime.now());
        userMapper.insert(u);
        return userBrief(u);
    }

    public Map<String, Object> changeStatus(Long id, Integer status) {
        SysUser u = userMapper.selectById(id);
        if (u == null) throw BizException.notFound("用户不存在：" + id);
        if (status == null || (status != 0 && status != 1)) throw BizException.badRequest("status 只能是 0（停用）或 1（启用）");
        if (id.equals(UserContext.getUserId()) && status == 0) throw new BizException(409, 40900, "不能停用当前正在登录的本人账号");
        u.setStatus(status);
        userMapper.updateById(u);
        return Map.of("id", u.getId(), "status", u.getStatus());
    }

    public List<Map<String, Object>> briefByIds(Collection<Long> ids) {
        List<Map<String, Object>> list = new ArrayList<>();
        if (ids == null || ids.isEmpty()) return list;
        List<SysUser> users = userMapper.selectBatchIds(new HashSet<>(ids));
        for (SysUser u : users) {
            list.add(Map.of("userId", u.getId(), "username", u.getUsername(), "realName", u.getRealName(), "role", u.getRole()));
        }
        return list;
    }

    public Map<Long, String> nameMap() {
        Map<Long, String> map = new HashMap<>();
        for (SysUser u : userMapper.selectList(null)) map.put(u.getId(), u.getRealName());
        return map;
    }

    private String str(Object o) { return o == null ? "" : String.valueOf(o); }
}
