package com.sc.system.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import lombok.Data;

@Data
@TableName("material")
public class Material {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String materialCode;
    private String materialName;
    private String spec;
    private String unit;
    private String category;
    private BigDecimal safetyStock;
    private BigDecimal moq;
    private Integer leadTimeDays;
    private BigDecimal refPrice;
    private Long substituteId;
    private Integer enabled;
    private LocalDateTime createdAt;
}
