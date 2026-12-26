package com.sc.procurement.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.sc.procurement.entity.PurchaseOrder;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface PurchaseOrderMapper extends BaseMapper<PurchaseOrder> {
    @Select("SELECT * FROM purchase_order WHERE id = #{id} FOR UPDATE")
    PurchaseOrder selectForUpdate(@Param("id") Long id);
}
