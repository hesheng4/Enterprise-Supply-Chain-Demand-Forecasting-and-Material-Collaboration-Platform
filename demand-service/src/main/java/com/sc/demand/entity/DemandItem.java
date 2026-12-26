package com.sc.demand.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import lombok.Data;

@Data
@TableName("demand_item")
public class DemandItem {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long applyId;
    private Long materialId;
    private BigDecimal quantity;
    private BigDecimal orderedQty;
}
