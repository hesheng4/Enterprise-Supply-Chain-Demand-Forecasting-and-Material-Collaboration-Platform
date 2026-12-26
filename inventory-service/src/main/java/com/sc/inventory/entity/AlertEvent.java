package com.sc.inventory.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import lombok.Data;

@Data
@TableName("alert_event")
public class AlertEvent {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long materialId;
    private String alertLevel;
    private BigDecimal onHandQty;
    private BigDecimal inTransitQty;
    private BigDecimal forecastDailyQty;
    private BigDecimal coverDays;
    private BigDecimal suggestedQty;
    private String status;
    private String closeType;
    private String closeReason;
    private Long handlerId;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
