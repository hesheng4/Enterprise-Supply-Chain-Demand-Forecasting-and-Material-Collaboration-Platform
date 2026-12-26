package com.sc.inventory.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import lombok.Data;

@Data
@TableName("stock_balance")
public class StockBalance {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long materialId;
    private BigDecimal onHandQty;
    private Integer version;
    private LocalDateTime updatedAt;
}
