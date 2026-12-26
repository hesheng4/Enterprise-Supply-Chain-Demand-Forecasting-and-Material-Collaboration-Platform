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
