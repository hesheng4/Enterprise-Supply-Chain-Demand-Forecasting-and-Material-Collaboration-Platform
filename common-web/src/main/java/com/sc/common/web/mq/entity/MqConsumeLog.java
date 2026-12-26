package com.sc.common.web.mq.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("mq_consume_log")
public class MqConsumeLog {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String eventId;
    private String consumerGroup;
    private Integer bizVersion;
    private LocalDateTime createdAt;
}
