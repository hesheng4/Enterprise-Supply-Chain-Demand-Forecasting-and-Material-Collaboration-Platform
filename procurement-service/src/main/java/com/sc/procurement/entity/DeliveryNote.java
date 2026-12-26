package com.sc.procurement.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDate;
import java.time.LocalDateTime;
import lombok.Data;

@Data
@TableName("delivery_note")
public class DeliveryNote {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String asnNo;
    private Long poId;
    private Long supplierId;
    private String logisticsNo;
    private LocalDate shipDate;
    private String status;
    private LocalDateTime createdAt;
}
