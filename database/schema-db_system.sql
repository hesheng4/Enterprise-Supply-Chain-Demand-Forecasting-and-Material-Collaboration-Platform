-- =====================================================================
-- 系统、主数据与审计服务（system-service，端口 8081）专属数据库：db_system
-- 共 7 张物理表（含本服务独立的 mq_outbox 与 mq_consume_log）
-- 可单独在 MySQL 8 执行，也可作为 PowerDesigner Reverse Engineer 的单服务脚本导入
-- =====================================================================
CREATE DATABASE IF NOT EXISTS `db_system` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE `db_system`;

SET NAMES utf8mb4;
SET FOREIGN_KEY_CHECKS = 0;

-- [system 1/7] 供应商主数据表（supplier）
CREATE TABLE IF NOT EXISTS `supplier` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `supplier_code` VARCHAR(32) NOT NULL COMMENT '供应商编码（如 S-001）',
  `supplier_name` VARCHAR(100) NOT NULL COMMENT '供应商全称',
  `contact_name` VARCHAR(50) DEFAULT NULL COMMENT '业务联系人',
  `contact_phone` VARCHAR(30) DEFAULT NULL COMMENT '联系电话',
  `lead_time_days` INT NOT NULL DEFAULT 7 COMMENT '默认供货提前期（天）',
  `status` TINYINT NOT NULL DEFAULT 1 COMMENT '状态：1合作中 0已停用',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_supplier_code` (`supplier_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='[db_system] 供应商主数据表 — 存供货厂家的基础档案（编码、名称、联系人、供货周期）。';

-- [system 2/7] 系统用户表（sys_user）
CREATE TABLE IF NOT EXISTS `sys_user` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `username` VARCHAR(50) NOT NULL COMMENT '登录账号，全局唯一',
  `password_hash` VARCHAR(100) NOT NULL COMMENT 'BCrypt加密后的密码哈希，绝不存明文',
  `real_name` VARCHAR(50) NOT NULL COMMENT '真实姓名或显示名称',
  `role` VARCHAR(20) NOT NULL COMMENT '角色：PLANNER计划员/BUYER采购员/SUPPLIER供应商/ADMIN管理员',
  `supplier_id` BIGINT DEFAULT NULL COMMENT '所属供应商ID（仅SUPPLIER角色必填，数据隔离根字段）',
  `status` TINYINT NOT NULL DEFAULT 1 COMMENT '账号状态：1启用 0停用',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_username` (`username`),
  KEY `idx_user_supplier` (`supplier_id`),
  CONSTRAINT `fk_sys_user_supplier_id` FOREIGN KEY (`supplier_id`) REFERENCES `supplier` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='[db_system] 系统用户表 — 存所有能登录系统的人的账号、加密密码、角色；供应商账号在这里绑定所属企业。';

-- [system 3/7] 物料主数据表（material）
CREATE TABLE IF NOT EXISTS `material` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `material_code` VARCHAR(32) NOT NULL COMMENT '物料编码（如 M-1001）',
  `material_name` VARCHAR(100) NOT NULL COMMENT '物料名称',
  `spec` VARCHAR(100) DEFAULT NULL COMMENT '规格型号',
  `unit` VARCHAR(16) NOT NULL COMMENT '计量单位（件/套/盒/块等）',
  `category` VARCHAR(50) DEFAULT NULL COMMENT '物料分类（简单文本，如结构件/电子料）',
  `safety_stock` DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '安全库存',
  `moq` DECIMAL(12,2) NOT NULL DEFAULT 1.00 COMMENT '最小起订量MOQ',
  `lead_time_days` INT NOT NULL DEFAULT 7 COMMENT '采购提前期（天）',
  `ref_price` DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '参考单价【敏感字段，仅BUYER/ADMIN可见明文】',
  `substitute_id` BIGINT DEFAULT NULL COMMENT '替代物料ID（指向本表另一行，可空）',
  `enabled` TINYINT NOT NULL DEFAULT 1 COMMENT '是否启用：1启用 0停用',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_material_code` (`material_code`),
  CONSTRAINT `fk_material_substitute_id` FOREIGN KEY (`substitute_id`) REFERENCES `material` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='[db_system] 物料主数据表 — 存每种物料的编码、单位、安全库存、最小起订量 MOQ、提前期、敏感参考单价与替代料。';

-- [system 4/7] 数据导出审计表（export_audit_log）
CREATE TABLE IF NOT EXISTS `export_audit_log` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `export_no` VARCHAR(32) NOT NULL COMMENT '导出任务编号',
  `user_id` BIGINT NOT NULL COMMENT '导出人用户ID',
  `export_type` VARCHAR(20) NOT NULL COMMENT '导出类型：PO/INVENTORY/DEMAND/DELIVERY',
  `query_condition` VARCHAR(500) DEFAULT NULL COMMENT '导出时的筛选条件JSON快照',
  `mask_rule` VARCHAR(64) NOT NULL COMMENT '应用的脱敏规则标识（如PRICE_FULL_MASK）',
  `need_approve` TINYINT NOT NULL DEFAULT 0 COMMENT '是否需要审批：0否 1是',
  `status` VARCHAR(20) NOT NULL DEFAULT 'READY' COMMENT '状态：PENDING待审批/READY可下载/REJECTED已驳回',
  `file_name` VARCHAR(128) NOT NULL COMMENT '服务端生成的导出文件名（不含目录分隔符）',
  `file_sha256` VARCHAR(64) NOT NULL COMMENT '导出文件的SHA-256哈希指纹',
  `row_count` INT NOT NULL DEFAULT 0 COMMENT '导出的数据行数',
  `downloaded_count` INT NOT NULL DEFAULT 0 COMMENT '累计成功下载次数',
  `ip` VARCHAR(45) DEFAULT NULL COMMENT '客户端IP地址（45长度兼容IPv6）',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '申请/生成时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_export_no` (`export_no`),
  KEY `idx_export_user_time` (`user_id`, `created_at`),
  KEY `idx_export_status` (`status`),
  CONSTRAINT `fk_export_audit_log_user_id` FOREIGN KEY (`user_id`) REFERENCES `sys_user` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='[db_system] 数据导出审计表 — 记录每一次导出任务的申请人、脱敏规则、行数、文件指纹、审批状态与下载次数。';

-- [system 5/7] 业务操作日志表（operation_log）
CREATE TABLE IF NOT EXISTS `operation_log` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `user_id` BIGINT DEFAULT NULL COMMENT '操作人ID（系统/MQ自动任务可为空）',
  `user_name` VARCHAR(50) NOT NULL COMMENT '操作人姓名快照（即使用户以后改名也能看清当时是谁）',
  `role` VARCHAR(20) NOT NULL COMMENT '操作时的角色',
  `action` VARCHAR(64) NOT NULL COMMENT '操作动作名称（如需求评审通过/越权访问拦截）',
  `detail` VARCHAR(500) DEFAULT NULL COMMENT '操作详情（单号、数量、原因等）',
  `trace_id` VARCHAR(32) DEFAULT NULL COMMENT '请求链路ID（对应接口返回头 X-Trace-Id）',
  `ip` VARCHAR(45) DEFAULT NULL COMMENT '客户端IP',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '发生时间',
  PRIMARY KEY (`id`),
  KEY `idx_oplog_time` (`created_at`),
  KEY `idx_oplog_action` (`action`),
  CONSTRAINT `fk_operation_log_user_id` FOREIGN KEY (`user_id`) REFERENCES `sys_user` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='[db_system] 业务操作日志表 — 统一记录关键动作（审批、核价下单、签收、出库、催料、忽略预警、越权拦截）的操作人与详情。';

-- [system 6/7] Outbox可靠消息表（mq_outbox）
CREATE TABLE IF NOT EXISTS `mq_outbox` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `event_id` VARCHAR(64) NOT NULL COMMENT '消息唯一键（UUID），同一事件发多个消费组共享此键',
  `routing_key` VARCHAR(64) NOT NULL COMMENT 'RocketMQ主题与标签（存 TOPIC:TAG，如 SC_STOCK_EVENT:inbound）',
  `biz_type` VARCHAR(32) NOT NULL COMMENT '业务对象类型（DEMAND/PO/STOCK/ASN）',
  `biz_id` BIGINT NOT NULL COMMENT '业务对象主键ID',
  `biz_version` INT NOT NULL DEFAULT 0 COMMENT '业务版本号（消费者用来做防乱序比对）',
  `payload` TEXT NOT NULL COMMENT '消息内容 JSON 字符串',
  `status` VARCHAR(16) NOT NULL DEFAULT 'NEW' COMMENT '投递状态：NEW待投递 / SENT已投递 / FAIL失败超限',
  `retry_count` INT NOT NULL DEFAULT 0 COMMENT '已重试投递次数',
  `next_retry_at` DATETIME DEFAULT NULL COMMENT '下次计划重试时间（指数退避）',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '写入时间',
  `sent_at` DATETIME DEFAULT NULL COMMENT '成功投递到MQ的时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_outbox_event` (`event_id`),
  KEY `idx_outbox_status_retry` (`status`, `next_retry_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='[db_system] Outbox可靠消息表 — 和业务数据在同一个事务里写入的‘待发送消息清单’，保证断电或MQ宕机也不丢消息。';

-- [system 7/7] MQ消费幂等记录表（mq_consume_log）
CREATE TABLE IF NOT EXISTS `mq_consume_log` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `event_id` VARCHAR(64) NOT NULL COMMENT '被消费的MQ事件ID（对应mq_outbox.event_id）',
  `consumer_group` VARCHAR(64) NOT NULL COMMENT 'RocketMQ消费者组名称（如 CG_INV_STOCK / CG_DEMAND_QUOTA）',
  `biz_version` INT NOT NULL DEFAULT 0 COMMENT '本次消费处理到的业务版本号（用于防乱序比对）',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '消费完成时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_consume_event_group` (`event_id`, `consumer_group`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='[db_system] MQ消费幂等记录表 — 记录哪个消费者队列已经处理过哪条事件，靠唯一索引把重复消息挡在门外。';

SET FOREIGN_KEY_CHECKS = 1;
