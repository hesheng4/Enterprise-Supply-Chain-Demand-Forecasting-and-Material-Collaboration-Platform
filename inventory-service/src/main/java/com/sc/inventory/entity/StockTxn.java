package com.sc.inventory.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import lombok.Data;

@Data
@TableName("stock_txn")
public class StockTxn {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String txnNo;
    private String idempotencyKey;
    private Long materialId;
    private String changeType;
    private BigDecimal quantity;
    private BigDecimal afterQty;
    private String bizType;
    private String bizNo;
    private Long operatorId;
    private String remark;
    private LocalDateTime createdAt;
}
