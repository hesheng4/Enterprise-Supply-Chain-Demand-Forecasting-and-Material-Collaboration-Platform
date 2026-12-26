package com.sc.demand.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import lombok.Data;

@Data
@TableName("forecast_record")
public class ForecastRecord {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long materialId;
    private String modelName;
    private Integer windowMonths;
    private String forecastMonth;
    private BigDecimal predictQty;
    private BigDecimal mae;
    private BigDecimal rmse;
    private BigDecimal wape;
    private String modelVersion;
    private Long createdBy;
    private LocalDateTime createdAt;
}
