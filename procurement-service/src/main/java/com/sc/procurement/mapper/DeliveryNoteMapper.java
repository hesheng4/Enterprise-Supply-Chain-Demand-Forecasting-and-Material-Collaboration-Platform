package com.sc.procurement.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.sc.procurement.entity.DeliveryNote;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface DeliveryNoteMapper extends BaseMapper<DeliveryNote> {
    @Select("SELECT * FROM delivery_note WHERE id = #{id} FOR UPDATE")
    DeliveryNote selectForUpdate(@Param("id") Long id);
}
