package com.sc.procurement.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import lombok.Data;

@Data
@TableName("receipt_record")
public class ReceiptRecord {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String receiptNo;
    private String requestId;
    private Long deliveryId;
    private Long deliveryItemId;
    private Long poId;
    private Long materialId;
    private BigDecimal receivedQty;
    private Long receiverId;
    private LocalDateTime createdAt;
}
