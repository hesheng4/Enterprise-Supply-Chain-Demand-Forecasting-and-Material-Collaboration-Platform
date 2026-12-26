package com.sc.common.web.mq.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("mq_outbox")
public class MqOutbox {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String eventId;
    private String routingKey;
    private String bizType;
    private Long bizId;
    private Integer bizVersion;
    private String payload;
    private String status;
    private Integer retryCount;
    private LocalDateTime nextRetryAt;
    private LocalDateTime createdAt;
    private LocalDateTime sentAt;
}
