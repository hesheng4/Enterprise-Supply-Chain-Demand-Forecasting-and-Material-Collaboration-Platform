package com.sc.procurement.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.sc.procurement.entity.DeliveryItem;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface DeliveryItemMapper extends BaseMapper<DeliveryItem> {
    @Select("SELECT IFNULL(SUM(ship_qty), 0) FROM delivery_item WHERE po_item_id = #{poItemId}")
    java.math.BigDecimal sumShipQty(@Param("poItemId") Long poItemId);
}
