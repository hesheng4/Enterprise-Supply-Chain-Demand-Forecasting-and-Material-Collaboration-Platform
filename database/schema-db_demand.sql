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
