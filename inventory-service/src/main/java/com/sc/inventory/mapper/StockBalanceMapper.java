package com.sc.inventory.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.sc.inventory.entity.StockBalance;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.annotations.Insert;
import java.math.BigDecimal;

@Mapper
public interface StockBalanceMapper extends BaseMapper<StockBalance> {

    @Update("UPDATE stock_balance SET on_hand_qty = on_hand_qty - #{qty}, version = version + 1, updated_at = NOW() WHERE material_id = #{materialId} AND on_hand_qty >= #{qty}")
    int deductStock(@Param("materialId") Long materialId, @Param("qty") BigDecimal qty);

    @Insert("INSERT INTO stock_balance(material_id, on_hand_qty, version, updated_at) VALUES(#{materialId}, #{qty}, 1, NOW()) ON DUPLICATE KEY UPDATE on_hand_qty = on_hand_qty + VALUES(on_hand_qty), version = version + 1, updated_at = NOW()")
    int addStock(@Param("materialId") Long materialId, @Param("qty") BigDecimal qty);
}
