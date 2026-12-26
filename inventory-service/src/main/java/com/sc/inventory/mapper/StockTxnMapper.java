package com.sc.inventory.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.sc.inventory.entity.StockTxn;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

@Mapper
public interface StockTxnMapper extends BaseMapper<StockTxn> {
    @Select("SELECT DATE_FORMAT(created_at, '%Y-%m') AS month, IFNULL(SUM(quantity), 0) AS qty FROM stock_txn WHERE material_id = #{materialId} AND change_type = 'OUT' GROUP BY DATE_FORMAT(created_at, '%Y-%m') ORDER BY month ASC")
    List<Map<String, Object>> monthlyOutByMonth(@Param("materialId") Long materialId);
}
