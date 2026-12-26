package com.sc.demand.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.sc.demand.entity.DemandItem;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;
import java.math.BigDecimal;

@Mapper
public interface DemandItemMapper extends BaseMapper<DemandItem> {

    @Update("UPDATE demand_item SET ordered_qty = ordered_qty + #{delta} WHERE id = #{id} AND ordered_qty + #{delta} <= quantity")
    int occupyQuota(@Param("id") Long id, @Param("delta") BigDecimal delta);

    @Update("UPDATE demand_item SET ordered_qty = GREATEST(ordered_qty - #{delta}, 0) WHERE id = #{id}")
    int releaseQuota(@Param("id") Long id, @Param("delta") BigDecimal delta);
}
