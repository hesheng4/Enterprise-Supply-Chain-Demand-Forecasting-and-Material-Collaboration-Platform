package com.sc.system.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

@Data
@TableName("export_audit_log")
public class ExportAuditLog {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String exportNo;
    private Long userId;
    private String exportType;
    private String queryCondition;
    private String maskRule;
    private Integer needApprove;
    private String status;
    private String fileName;
    private String fileSha256;
    private Integer rowCount;
    private Integer downloadedCount;
    private String ip;
    private LocalDateTime createdAt;
}
