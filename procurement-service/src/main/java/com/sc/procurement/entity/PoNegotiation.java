package com.sc.procurement.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDate;
import java.time.LocalDateTime;
import lombok.Data;

@Data
@TableName("po_negotiation")
public class PoNegotiation {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long poId;
    private LocalDate oldDate;
    private LocalDate proposedDate;
    private String reason;
    private String status;
    private String reply;
    private LocalDateTime createdAt;
    private LocalDateTime handledAt;
}
