package com.sc.procurement.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import lombok.Data;

@Data
@TableName("purchase_order")
public class PurchaseOrder {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String poNo;
    private Long supplierId;
    private Long buyerId;
    private BigDecimal totalAmount;
    private LocalDate expectedDate;
    private String status;
    private String cancelReason;
    private LocalDateTime confirmDeadline;
    private Integer version;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
