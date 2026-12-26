package com.sc.common.web.util;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class PageUtils {
    public static <T> Map<String, Object> wrap(Page<T> p) {
        return of(p.getTotal(), (int) p.getCurrent(), (int) p.getSize(), p.getRecords());
    }

    public static Map<String, Object> of(long total, int page, int pageSize, List<?> records) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("total", total);
        m.put("page", page);
        m.put("pageSize", pageSize);
        m.put("records", records);
        return m;
    }
}
