package com.sc.demand.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDate;
import java.time.LocalDateTime;
import lombok.Data;

@Data
@TableName("demand_apply")
public class DemandApply {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String applyNo;
    private Long applicantId;
    private String reason;
    private LocalDate expectedDate;
    private String status;
    private Integer version;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
