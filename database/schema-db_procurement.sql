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
