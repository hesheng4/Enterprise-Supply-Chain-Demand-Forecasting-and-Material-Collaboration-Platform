-- =====================================================================
-- 企业供应链需求预测与物料协同平台 · Spring Cloud 微服务版 MySQL 8 一键建库建表脚本
-- 自动生成自 tools/db_spec.py（4 个独立数据库，共 26 张物理表，对应 20 种表结构）
-- 分库原则：18 张业务与审计表各自归属唯一微服务库；mq_outbox / mq_consume_log 每库各一份。
-- 外键原则：同库外键保留物理 FOREIGN KEY（14 条）；跨服务引用为逻辑外键（32 - 14 = 18 条），仅建普通索引。
-- =====================================================================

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

-- =====================================================================
-- 需求与评审服务（demand-service，端口 8082）专属数据库：db_demand
-- 共 6 张物理表（含本服务独立的 mq_outbox 与 mq_consume_log）
-- 可单独在 MySQL 8 执行，也可作为 PowerDesigner Reverse Engineer 的单服务脚本导入
-- =====================================================================
CREATE DATABASE IF NOT EXISTS `db_demand` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE `db_demand`;

SET NAMES utf8mb4;
SET FOREIGN_KEY_CHECKS = 0;

-- [demand 1/6] 需求申请主表（demand_apply）
--   跨服务逻辑外键（不建物理 FK）：`demand_apply`.`applicant_id` -> `db_system`.`sys_user`.`id`
CREATE TABLE IF NOT EXISTS `demand_apply` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `apply_no` VARCHAR(32) NOT NULL COMMENT '申请单号（如 DA20261226001）',
  `applicant_id` BIGINT NOT NULL COMMENT '申请人ID（计划员）',
  `reason` VARCHAR(255) NOT NULL COMMENT '申请事由（如7月产线备料）',
  `expected_date` DATE NOT NULL COMMENT '期望到货日期',
  `status` VARCHAR(20) NOT NULL DEFAULT 'DRAFT' COMMENT '状态：DRAFT/PENDING/APPROVED/REJECTED/ORDERED/CLOSED',
  `version` INT NOT NULL DEFAULT 0 COMMENT '乐观锁版本号（每次修改+1，防并发覆盖）',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最后更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_apply_no` (`apply_no`),
  KEY `idx_apply_status_applicant` (`status`, `applicant_id`),
  KEY `idx_lfk_demand_app_applicant_id` (`applicant_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='[db_demand] 需求申请主表 — 存物料需求申请的‘单头’信息（单号、谁申请的、事由、期望日期、整单状态与版本号）。';

-- [demand 2/6] 需求申请明细表（demand_item）
--   跨服务逻辑外键（不建物理 FK）：`demand_item`.`material_id` -> `db_system`.`material`.`id`
CREATE TABLE IF NOT EXISTS `demand_item` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `apply_id` BIGINT NOT NULL COMMENT '所属需求申请主表ID',
  `material_id` BIGINT NOT NULL COMMENT '申请的物料ID',
  `quantity` DECIMAL(12,2) NOT NULL COMMENT '申请数量（>0）',
  `ordered_qty` DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '已转采购下单数量（默认0）',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_apply_material` (`apply_id`, `material_id`),
  KEY `idx_di_material` (`material_id`),
  CONSTRAINT `fk_demand_item_apply_id` FOREIGN KEY (`apply_id`) REFERENCES `demand_apply` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='[db_demand] 需求申请明细表 — 存一张申请单里申请了哪几种物料、各多少数量、已经转成采购订单多少数量。';

-- [demand 3/6] 需求评审记录表（review_record）
--   跨服务逻辑外键（不建物理 FK）：`review_record`.`reviewer_id` -> `db_system`.`sys_user`.`id`
CREATE TABLE IF NOT EXISTS `review_record` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `apply_id` BIGINT NOT NULL COMMENT '被评审的申请主表ID',
  `reviewer_id` BIGINT NOT NULL COMMENT '评审人ID（必须不等于申请人ID）',
  `decision` VARCHAR(20) NOT NULL COMMENT '评审结论：APPROVED通过/REJECTED驳回',
  `opinion` VARCHAR(255) NOT NULL COMMENT '评审意见（驳回时必填具体原因）',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '评审时间',
  PRIMARY KEY (`id`),
  KEY `idx_review_apply` (`apply_id`),
  KEY `idx_lfk_review_rec_reviewer_id` (`reviewer_id`),
  CONSTRAINT `fk_review_record_apply_id` FOREIGN KEY (`apply_id`) REFERENCES `demand_apply` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='[db_demand] 需求评审记录表 — 存每一次评审的结论和意见（历史留痕，驳回几次就有几条记录，永不覆盖）。';

-- [demand 4/6] 需求预测记录表（forecast_record）
--   跨服务逻辑外键（不建物理 FK）：`forecast_record`.`material_id` -> `db_system`.`material`.`id`
--   跨服务逻辑外键（不建物理 FK）：`forecast_record`.`created_by` -> `db_system`.`sys_user`.`id`
CREATE TABLE IF NOT EXISTS `forecast_record` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `material_id` BIGINT NOT NULL COMMENT '被预测的物料ID',
  `model_name` VARCHAR(32) NOT NULL COMMENT '算法名称：LIGHTGBM机器学习/HOLT_WINTERS季节平滑/SMA简单均值/WMA加权均值',
  `window_months` INT NOT NULL DEFAULT 3 COMMENT '滑动窗口月数 k（默认3）',
  `forecast_month` CHAR(7) NOT NULL COMMENT '预测目标月份（如 2027-01）',
  `predict_qty` DECIMAL(12,2) NOT NULL COMMENT '预测需求数量',
  `mae` DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '历史滚动回测 MAE',
  `rmse` DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '历史滚动回测 RMSE',
  `wape` DECIMAL(8,2) NOT NULL DEFAULT 0.00 COMMENT '滚动回测 WAPE(%)（避免 MAPE 遇零需求除零）',
  `model_version` VARCHAR(40) DEFAULT NULL COMMENT '模型训练版本号（如 lgb_20261226_v1 或降级标记 fallback）',
  `created_by` BIGINT DEFAULT NULL COMMENT '触发预测的操作人ID（定时任务自动触发可为空）',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '预测执行时间',
  PRIMARY KEY (`id`),
  KEY `idx_forecast_mat_month` (`material_id`, `forecast_month`),
  KEY `idx_lfk_forecast_r_created_by` (`created_by`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='[db_demand] 需求预测记录表 — 存每次跑预测模型算出的建议数量、模型版本与回测误差指标（LightGBM vs Holt-Winters vs SMA/WMA 对比留档）。';

-- [demand 5/6] Outbox可靠消息表（mq_outbox）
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
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='[db_demand] Outbox可靠消息表 — 和业务数据在同一个事务里写入的‘待发送消息清单’，保证断电或MQ宕机也不丢消息。';

-- [demand 6/6] MQ消费幂等记录表（mq_consume_log）
CREATE TABLE IF NOT EXISTS `mq_consume_log` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `event_id` VARCHAR(64) NOT NULL COMMENT '被消费的MQ事件ID（对应mq_outbox.event_id）',
  `consumer_group` VARCHAR(64) NOT NULL COMMENT 'RocketMQ消费者组名称（如 CG_INV_STOCK / CG_DEMAND_QUOTA）',
  `biz_version` INT NOT NULL DEFAULT 0 COMMENT '本次消费处理到的业务版本号（用于防乱序比对）',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '消费完成时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_consume_event_group` (`event_id`, `consumer_group`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='[db_demand] MQ消费幂等记录表 — 记录哪个消费者队列已经处理过哪条事件，靠唯一索引把重复消息挡在门外。';

SET FOREIGN_KEY_CHECKS = 1;

-- =====================================================================
-- 采购履约与交付服务（procurement-service，端口 8083）专属数据库：db_procurement
-- 共 8 张物理表（含本服务独立的 mq_outbox 与 mq_consume_log）
-- 可单独在 MySQL 8 执行，也可作为 PowerDesigner Reverse Engineer 的单服务脚本导入
-- =====================================================================
CREATE DATABASE IF NOT EXISTS `db_procurement` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE `db_procurement`;

SET NAMES utf8mb4;
SET FOREIGN_KEY_CHECKS = 0;

-- [procurement 1/8] 采购订单主表（purchase_order）
--   跨服务逻辑外键（不建物理 FK）：`purchase_order`.`supplier_id` -> `db_system`.`supplier`.`id`
--   跨服务逻辑外键（不建物理 FK）：`purchase_order`.`buyer_id` -> `db_system`.`sys_user`.`id`
CREATE TABLE IF NOT EXISTS `purchase_order` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `po_no` VARCHAR(32) NOT NULL COMMENT '采购订单号（如 PO20261226001）',
  `supplier_id` BIGINT NOT NULL COMMENT '供货供应商ID（数据隔离核心字段）',
  `buyer_id` BIGINT NOT NULL COMMENT '下单采购员ID',
  `total_amount` DECIMAL(14,2) NOT NULL DEFAULT 0.00 COMMENT '订单总金额【敏感，后端按明细重算】',
  `expected_date` DATE NOT NULL COMMENT '当前有效约定交期（经协商后可能变更）',
  `status` VARCHAR(24) NOT NULL DEFAULT 'PENDING_CONFIRM' COMMENT '状态：PENDING_CONFIRM/CONFIRMED/DISPUTED/PART_RECEIVED/COMPLETED/CANCELLED',
  `cancel_reason` VARCHAR(255) DEFAULT NULL COMMENT '取消原因（取消时填写）',
  `confirm_deadline` DATETIME DEFAULT NULL COMMENT '确认截止时间（S02超时未确认催办用）',
  `version` INT NOT NULL DEFAULT 0 COMMENT '乐观锁版本号（同时作为MQ消息的bizVersion）',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最后更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_po_no` (`po_no`),
  KEY `idx_po_supplier_status` (`supplier_id`, `status`),
  KEY `idx_po_confirm_deadline` (`status`, `confirm_deadline`),
  KEY `idx_lfk_purchase_o_buyer_id` (`buyer_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='[db_procurement] 采购订单主表 — 存采购订单的单头信息（供应商、采购员、总金额、有效交期、订单状态与版本号）。';

-- [procurement 2/8] 采购订单明细表（po_item）
--   跨服务逻辑外键（不建物理 FK）：`po_item`.`demand_item_id` -> `db_demand`.`demand_item`.`id`
--   跨服务逻辑外键（不建物理 FK）：`po_item`.`material_id` -> `db_system`.`material`.`id`
CREATE TABLE IF NOT EXISTS `po_item` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `po_id` BIGINT NOT NULL COMMENT '所属采购订单主表ID',
  `demand_item_id` BIGINT DEFAULT NULL COMMENT '来源需求申请明细ID（正常下单必填，紧急手工补单可空）',
  `material_id` BIGINT NOT NULL COMMENT '采购物料ID',
  `quantity` DECIMAL(12,2) NOT NULL COMMENT '订购数量（>0）',
  `unit_price` DECIMAL(12,2) NOT NULL COMMENT '含税单价【敏感字段】',
  `amount` DECIMAL(14,2) NOT NULL COMMENT '行金额 = quantity × unit_price',
  `received_qty` DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '累计已签收数量（用于快速判断订单完成度）',
  PRIMARY KEY (`id`),
  KEY `idx_poi_po` (`po_id`),
  KEY `idx_poi_material` (`material_id`),
  KEY `idx_poi_demand_item` (`demand_item_id`),
  CONSTRAINT `fk_po_item_po_id` FOREIGN KEY (`po_id`) REFERENCES `purchase_order` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='[db_procurement] 采购订单明细表 — 存一张采购单买了哪些物料、各买多少、含税单价多少、已经收货多少。';

-- [procurement 3/8] 交期异议协商表（po_negotiation）
CREATE TABLE IF NOT EXISTS `po_negotiation` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `po_id` BIGINT NOT NULL COMMENT '所属采购订单ID',
  `old_date` DATE NOT NULL COMMENT '提出异议时的原约定交期',
  `proposed_date` DATE NOT NULL COMMENT '供应商希望调整到的交期',
  `reason` VARCHAR(255) NOT NULL COMMENT '供应商异议原因',
  `status` VARCHAR(20) NOT NULL DEFAULT 'PENDING' COMMENT '状态：PENDING待处理/ACCEPTED已接受/REJECTED已拒绝',
  `reply` VARCHAR(255) DEFAULT NULL COMMENT '采购员回复说明',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '提出时间',
  `handled_at` DATETIME DEFAULT NULL COMMENT '采购处理时间',
  PRIMARY KEY (`id`),
  KEY `idx_neg_po_status` (`po_id`, `status`),
  CONSTRAINT `fk_po_negotiation_po_id` FOREIGN KEY (`po_id`) REFERENCES `purchase_order` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='[db_procurement] 交期异议协商表 — 记录供应商每次提出的交期异议与采购员的处理回复（协商过程白纸黑字留痕）。';

-- [procurement 4/8] 发货通知单主表（ASN）（delivery_note）
--   跨服务逻辑外键（不建物理 FK）：`delivery_note`.`supplier_id` -> `db_system`.`supplier`.`id`
CREATE TABLE IF NOT EXISTS `delivery_note` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `asn_no` VARCHAR(32) NOT NULL COMMENT '送货单号/ASN号（如 ASN20261226001）',
  `po_id` BIGINT NOT NULL COMMENT '对应采购订单ID',
  `supplier_id` BIGINT NOT NULL COMMENT '发货供应商ID（冗余字段，便于门户直接过滤）',
  `logistics_no` VARCHAR(64) NOT NULL COMMENT '物流快递单号',
  `ship_date` DATE NOT NULL COMMENT '发货日期',
  `status` VARCHAR(20) NOT NULL DEFAULT 'SHIPPED' COMMENT '状态：SHIPPED在途/PART_RECEIVED部分签收/RECEIVED全部签收',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_asn_no` (`asn_no`),
  KEY `idx_asn_supplier_status` (`supplier_id`, `status`),
  KEY `idx_asn_po` (`po_id`),
  CONSTRAINT `fk_delivery_note_po_id` FOREIGN KEY (`po_id`) REFERENCES `purchase_order` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='[db_procurement] 发货通知单主表（ASN） — 存供应商发货时填的送货单（对应哪张采购单、物流单号、发货日期、在途/签收状态）。';

-- [procurement 5/8] 发货通知明细表（delivery_item）
--   跨服务逻辑外键（不建物理 FK）：`delivery_item`.`material_id` -> `db_system`.`material`.`id`
CREATE TABLE IF NOT EXISTS `delivery_item` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `delivery_id` BIGINT NOT NULL COMMENT '所属送货单主表ID',
  `po_item_id` BIGINT NOT NULL COMMENT '对应的采购订单明细ID',
  `material_id` BIGINT NOT NULL COMMENT '发货物料ID（与订单明细物料一致）',
  `ship_qty` DECIMAL(12,2) NOT NULL COMMENT '本次发货数量（>0）',
  `received_qty` DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '本行累计已签收数量',
  PRIMARY KEY (`id`),
  KEY `idx_di_delivery` (`delivery_id`),
  KEY `idx_di_po_item` (`po_item_id`),
  KEY `idx_lfk_delivery_i_material_id` (`material_id`),
  CONSTRAINT `fk_delivery_item_delivery_id` FOREIGN KEY (`delivery_id`) REFERENCES `delivery_note` (`id`),
  CONSTRAINT `fk_delivery_item_po_item_id` FOREIGN KEY (`po_item_id`) REFERENCES `po_item` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='[db_procurement] 发货通知明细表 — 存一张送货单里每样物料发了多少、已经被客户签收了多少（控制部分签收与超收的基准）。';

-- [procurement 6/8] 到货签收记录表（receipt_record）
--   跨服务逻辑外键（不建物理 FK）：`receipt_record`.`material_id` -> `db_system`.`material`.`id`
--   跨服务逻辑外键（不建物理 FK）：`receipt_record`.`receiver_id` -> `db_system`.`sys_user`.`id`
CREATE TABLE IF NOT EXISTS `receipt_record` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `receipt_no` VARCHAR(32) NOT NULL COMMENT '签收批次号（同一次提交的多行共享一个批次号）',
  `request_id` VARCHAR(64) NOT NULL COMMENT '前端生成的UUID请求号（防手抖双击重复提交）',
  `delivery_id` BIGINT NOT NULL COMMENT '送货单ID',
  `delivery_item_id` BIGINT NOT NULL COMMENT '送货单行ID',
  `po_id` BIGINT NOT NULL COMMENT '采购订单ID（冗余便于对账）',
  `material_id` BIGINT NOT NULL COMMENT '物料ID（冗余便于汇总）',
  `received_qty` DECIMAL(12,2) NOT NULL COMMENT '本次实收数量',
  `receiver_id` BIGINT NOT NULL COMMENT '签收操作人ID',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '签收时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_receipt_req_item` (`request_id`, `delivery_item_id`),
  KEY `idx_rcpt_delivery` (`delivery_id`),
  KEY `idx_lfk_receipt_re_material_id` (`material_id`),
  KEY `idx_lfk_receipt_re_receiver_id` (`receiver_id`),
  CONSTRAINT `fk_receipt_record_delivery_id` FOREIGN KEY (`delivery_id`) REFERENCES `delivery_note` (`id`),
  CONSTRAINT `fk_receipt_record_delivery_item_id` FOREIGN KEY (`delivery_item_id`) REFERENCES `delivery_item` (`id`),
  CONSTRAINT `fk_receipt_record_po_id` FOREIGN KEY (`po_id`) REFERENCES `purchase_order` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='[db_procurement] 到货签收记录表 — 存每次签收的明细台账（哪张送货单的哪一行、本次实收几件、谁签的、幂等请求号）。';

-- [procurement 7/8] Outbox可靠消息表（mq_outbox）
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
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='[db_procurement] Outbox可靠消息表 — 和业务数据在同一个事务里写入的‘待发送消息清单’，保证断电或MQ宕机也不丢消息。';

-- [procurement 8/8] MQ消费幂等记录表（mq_consume_log）
CREATE TABLE IF NOT EXISTS `mq_consume_log` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `event_id` VARCHAR(64) NOT NULL COMMENT '被消费的MQ事件ID（对应mq_outbox.event_id）',
  `consumer_group` VARCHAR(64) NOT NULL COMMENT 'RocketMQ消费者组名称（如 CG_INV_STOCK / CG_DEMAND_QUOTA）',
  `biz_version` INT NOT NULL DEFAULT 0 COMMENT '本次消费处理到的业务版本号（用于防乱序比对）',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '消费完成时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_consume_event_group` (`event_id`, `consumer_group`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='[db_procurement] MQ消费幂等记录表 — 记录哪个消费者队列已经处理过哪条事件，靠唯一索引把重复消息挡在门外。';

SET FOREIGN_KEY_CHECKS = 1;

-- =====================================================================
-- 库存与缺料预警服务（inventory-service，端口 8084）专属数据库：db_inventory
-- 共 5 张物理表（含本服务独立的 mq_outbox 与 mq_consume_log）
-- 可单独在 MySQL 8 执行，也可作为 PowerDesigner Reverse Engineer 的单服务脚本导入
-- =====================================================================
CREATE DATABASE IF NOT EXISTS `db_inventory` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE `db_inventory`;

SET NAMES utf8mb4;
SET FOREIGN_KEY_CHECKS = 0;

-- [inventory 1/5] 库存余额表（stock_balance）
--   跨服务逻辑外键（不建物理 FK）：`stock_balance`.`material_id` -> `db_system`.`material`.`id`
CREATE TABLE IF NOT EXISTS `stock_balance` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `material_id` BIGINT NOT NULL COMMENT '物料ID（一种物料仅一行，唯一）',
  `on_hand_qty` DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '当前可用库存数量（>=0）',
  `version` INT NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
  `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最后变动时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_stock_material` (`material_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='[db_inventory] 库存余额表 — 存每种物料‘现在仓库里有多少件可用库存’（一种物料永远只有一行）。';

-- [inventory 2/5] 库存出入库流水表（stock_txn）
--   跨服务逻辑外键（不建物理 FK）：`stock_txn`.`material_id` -> `db_system`.`material`.`id`
--   跨服务逻辑外键（不建物理 FK）：`stock_txn`.`operator_id` -> `db_system`.`sys_user`.`id`
CREATE TABLE IF NOT EXISTS `stock_txn` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `txn_no` VARCHAR(32) NOT NULL COMMENT '库存流水号',
  `idempotency_key` VARCHAR(100) NOT NULL COMMENT '幂等键（防重复入库/重复扣减的最终防线）',
  `material_id` BIGINT NOT NULL COMMENT '物料ID',
  `change_type` VARCHAR(10) NOT NULL COMMENT '变动方向：IN入库 / OUT出库',
  `quantity` DECIMAL(12,2) NOT NULL COMMENT '变动数量（存正数，方向看change_type）',
  `after_qty` DECIMAL(12,2) NOT NULL COMMENT '本次变动后的库存余额快照（方便核对账本）',
  `biz_type` VARCHAR(32) NOT NULL COMMENT '业务来源：PO_RECEIPT采购入库/ISSUE_OUT领料出库/ADJUST调整',
  `biz_no` VARCHAR(32) DEFAULT NULL COMMENT '来源单据号（ASN号或领料单号）',
  `operator_id` BIGINT DEFAULT NULL COMMENT '操作人ID（系统触发时可为空）',
  `remark` VARCHAR(200) DEFAULT NULL COMMENT '备注或领料用途说明',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '入账时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_txn_no` (`txn_no`),
  UNIQUE KEY `uk_txn_idempotency` (`idempotency_key`),
  KEY `idx_txn_mat_time` (`material_id`, `created_at`),
  KEY `idx_lfk_stock_txn_operator_id` (`operator_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='[db_inventory] 库存出入库流水表 — 记录每一次库存增加或减少的来龙去脉（只增不改的账本，含幂等键与变动后快照）。';

-- [inventory 3/5] 物料缺料预警表（alert_event）
--   跨服务逻辑外键（不建物理 FK）：`alert_event`.`material_id` -> `db_system`.`material`.`id`
--   跨服务逻辑外键（不建物理 FK）：`alert_event`.`handler_id` -> `db_system`.`sys_user`.`id`
CREATE TABLE IF NOT EXISTS `alert_event` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `material_id` BIGINT NOT NULL COMMENT '预警物料ID',
  `alert_level` VARCHAR(10) NOT NULL COMMENT '预警级别：HIGH严重缺料 / NORMAL一般提醒',
  `on_hand_qty` DECIMAL(12,2) NOT NULL COMMENT '计算时当前库存快照',
  `in_transit_qty` DECIMAL(12,2) NOT NULL COMMENT '计算时在途采购量快照',
  `forecast_daily_qty` DECIMAL(12,2) NOT NULL COMMENT '计算时采用的预测日均消耗',
  `cover_days` DECIMAL(8,1) NOT NULL COMMENT '可支撑天数 = (库存+在途)/日均消耗',
  `suggested_qty` DECIMAL(12,2) NOT NULL COMMENT '建议补货数量（按MOQ向上取整）',
  `status` VARCHAR(20) NOT NULL DEFAULT 'OPEN' COMMENT '状态：OPEN待处理 / PROCESSING处置中 / CLOSED已关闭',
  `close_type` VARCHAR(20) DEFAULT NULL COMMENT '关闭方式：AUTO库存补足自动关闭 / RESOLVED处置解决 / IGNORE人工忽略',
  `close_reason` VARCHAR(255) DEFAULT NULL COMMENT '关闭原因或人工忽略说明（忽略必填）',
  `handler_id` BIGINT DEFAULT NULL COMMENT '最后处置人ID',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '首次触发时间',
  `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最近更新时间',
  PRIMARY KEY (`id`),
  KEY `idx_alert_mat_status` (`material_id`, `status`),
  KEY `idx_alert_status` (`status`),
  KEY `idx_lfk_alert_even_handler_id` (`handler_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='[db_inventory] 物料缺料预警表 — 存缺料预警卡片：什么物料缺、严重还是一般、当前数值快照、建议补多少、处理到哪一步了。';

-- [inventory 4/5] Outbox可靠消息表（mq_outbox）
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
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='[db_inventory] Outbox可靠消息表 — 和业务数据在同一个事务里写入的‘待发送消息清单’，保证断电或MQ宕机也不丢消息。';

-- [inventory 5/5] MQ消费幂等记录表（mq_consume_log）
CREATE TABLE IF NOT EXISTS `mq_consume_log` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `event_id` VARCHAR(64) NOT NULL COMMENT '被消费的MQ事件ID（对应mq_outbox.event_id）',
  `consumer_group` VARCHAR(64) NOT NULL COMMENT 'RocketMQ消费者组名称（如 CG_INV_STOCK / CG_DEMAND_QUOTA）',
  `biz_version` INT NOT NULL DEFAULT 0 COMMENT '本次消费处理到的业务版本号（用于防乱序比对）',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '消费完成时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_consume_event_group` (`event_id`, `consumer_group`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='[db_inventory] MQ消费幂等记录表 — 记录哪个消费者队列已经处理过哪条事件，靠唯一索引把重复消息挡在门外。';

SET FOREIGN_KEY_CHECKS = 1;

-- =====================================================================
-- 微服务数据库账号最小权限隔离建议（写进论文安全章节的加分项！）
-- CREATE USER IF NOT EXISTS 'svc_system'@'%' IDENTIFIED BY 'SvcSystem@123';
-- GRANT SELECT, INSERT, UPDATE, DELETE ON `db_system`.* TO 'svc_system'@'%';
-- CREATE USER IF NOT EXISTS 'svc_demand'@'%' IDENTIFIED BY 'SvcDemand@123';
-- GRANT SELECT, INSERT, UPDATE, DELETE ON `db_demand`.* TO 'svc_demand'@'%';
-- CREATE USER IF NOT EXISTS 'svc_procurement'@'%' IDENTIFIED BY 'SvcProc@123';
-- GRANT SELECT, INSERT, UPDATE, DELETE ON `db_procurement`.* TO 'svc_procurement'@'%';
-- CREATE USER IF NOT EXISTS 'svc_inventory'@'%' IDENTIFIED BY 'SvcInv@123';
-- GRANT SELECT, INSERT, UPDATE, DELETE ON `db_inventory`.* TO 'svc_inventory'@'%';
-- =====================================================================
