# -*- coding: utf-8 -*-
"""
微服务版数据库唯一数据源（Single Source of Truth）V2
架构基线：Spring Cloud 微服务（4 个 Java 业务微服务，各自独立 database 库）+ RocketMQ + Python ML 预测微服务
修改本文件后运行 `python tools/build_db_artifacts.py`，自动生成：
  - database/schema.sql（一键创建 4 个 database 及全部物理表，同库保留物理外键，跨库仅建逻辑外键索引）
  - database/schema-db_system.sql / schema-db_demand.sql / schema-db_procurement.sql / schema-db_inventory.sql（4 个单库独立脚本，适合 PowerDesigner 分服务导入）
  - database/er-diagram.drawio（4 个微服务边界框 + 物理外键实线 / 跨服务逻辑引用橙色虚线，可直接编辑）
  - database/er-diagram.svg、database/er-diagram-full.png、database/E-R图预览.html
  - docs/04-数据库设计.md
"""

# 4 个微服务及其专属数据库（同一个 MySQL 8 实例中的 4 个独立 database）
SERVICES = {'system': {'title': '系统、主数据与审计服务',
            'service_name': 'system-service',
            'port': 8081,
            'database': 'db_system',
            'color': '#2563eb',
            'soft': '#eff6ff',
            'grid_col': 0,
            'grid_row': 0},
 'demand': {'title': '需求与评审服务',
            'service_name': 'demand-service',
            'port': 8082,
            'database': 'db_demand',
            'color': '#0d9488',
            'soft': '#f0fdfa',
            'grid_col': 1,
            'grid_row': 0},
 'procurement': {'title': '采购履约与交付服务',
                 'service_name': 'procurement-service',
                 'port': 8083,
                 'database': 'db_procurement',
                 'color': '#7c3aed',
                 'soft': '#f5f3ff',
                 'grid_col': 0,
                 'grid_row': 1},
 'inventory': {'title': '库存与缺料预警服务',
               'service_name': 'inventory-service',
               'port': 8084,
               'database': 'db_inventory',
               'color': '#16a34a',
               'soft': '#f0fdf4',
               'grid_col': 1,
               'grid_row': 1}}


def C(name, typ, comment, pk=False, nn=True, default=None, fk=None, unique=False, extra="", is_person_fk=False):
    return {
        "name": name, "type": typ, "comment": comment, "pk": pk, "nn": nn,
        "default": default, "fk": fk, "unique": unique, "extra": extra,
        "is_person_fk": is_person_fk,
    }


# 18 张核心业务与审计表（每张表只属于一个微服务库，service 字段即归属微服务 key）
BUSINESS_TABLES = [
    {
        "name": 'sys_user', "cn": '系统用户表', "service": 'system',
        "purpose": '存所有能登录系统的人的账号、加密密码、角色；供应商账号在这里绑定所属企业。',
        "cols": [
            C(name='id', typ='BIGINT', comment='主键ID', pk=True, extra='AUTO_INCREMENT'),
            C(name='username', typ='VARCHAR(50)', comment='登录账号，全局唯一', unique=True),
            C(name='password_hash', typ='VARCHAR(100)', comment='BCrypt加密后的密码哈希，绝不存明文'),
            C(name='real_name', typ='VARCHAR(50)', comment='真实姓名或显示名称'),
            C(name='role', typ='VARCHAR(20)', comment='角色：PLANNER计划员/BUYER采购员/SUPPLIER供应商/ADMIN管理员'),
            C(name='supplier_id', typ='BIGINT', comment='所属供应商ID（仅SUPPLIER角色必填，数据隔离根字段）', nn=False, fk='supplier.id'),
            C(name='status', typ='TINYINT', comment='账号状态：1启用 0停用', default='1'),
            C(name='created_at', typ='DATETIME', comment='创建时间', default='CURRENT_TIMESTAMP'),
        ],
        "uniques": [(['username'], 'uk_username', '登录账号不能重复')],
        "indexes": [(['supplier_id'], 'idx_user_supplier', '按供应商反查账号')],
        "note": "supplier_id 允许为 NULL 是因为内部员工（计划员/采购员/管理员）不属于任何外部供应商。后端代码强制校验：role='SUPPLIER' 时 supplier_id 不能为空。",
    },
    {
        "name": 'supplier', "cn": '供应商主数据表', "service": 'system',
        "purpose": '存供货厂家的基础档案（编码、名称、联系人、供货周期）。',
        "cols": [
            C(name='id', typ='BIGINT', comment='主键ID', pk=True, extra='AUTO_INCREMENT'),
            C(name='supplier_code', typ='VARCHAR(32)', comment='供应商编码（如 S-001）', unique=True),
            C(name='supplier_name', typ='VARCHAR(100)', comment='供应商全称'),
            C(name='contact_name', typ='VARCHAR(50)', comment='业务联系人', nn=False),
            C(name='contact_phone', typ='VARCHAR(30)', comment='联系电话', nn=False),
            C(name='lead_time_days', typ='INT', comment='默认供货提前期（天）', default='7'),
            C(name='status', typ='TINYINT', comment='状态：1合作中 0已停用', default='1'),
            C(name='created_at', typ='DATETIME', comment='创建时间', default='CURRENT_TIMESTAMP'),
        ],
        "uniques": [(['supplier_code'], 'uk_supplier_code', '供应商编码唯一')],
        "indexes": [],
        "note": '供应商停用用 status=0 软删除，不做 DELETE，保证历史采购订单仍能关联查询出供应商名称。',
    },
    {
        "name": 'material', "cn": '物料主数据表', "service": 'system',
        "purpose": '存每种物料的编码、单位、安全库存、最小起订量 MOQ、提前期、敏感参考单价与替代料。',
        "cols": [
            C(name='id', typ='BIGINT', comment='主键ID', pk=True, extra='AUTO_INCREMENT'),
            C(name='material_code', typ='VARCHAR(32)', comment='物料编码（如 M-1001）', unique=True),
            C(name='material_name', typ='VARCHAR(100)', comment='物料名称'),
            C(name='spec', typ='VARCHAR(100)', comment='规格型号', nn=False),
            C(name='unit', typ='VARCHAR(16)', comment='计量单位（件/套/盒/块等）'),
            C(name='category', typ='VARCHAR(50)', comment='物料分类（简单文本，如结构件/电子料）', nn=False),
            C(name='safety_stock', typ='DECIMAL(12,2)', comment='安全库存', default='0.00'),
            C(name='moq', typ='DECIMAL(12,2)', comment='最小起订量MOQ', default='1.00'),
            C(name='lead_time_days', typ='INT', comment='采购提前期（天）', default='7'),
            C(name='ref_price', typ='DECIMAL(12,2)', comment='参考单价【敏感字段，仅BUYER/ADMIN可见明文】', default='0.00'),
            C(name='substitute_id', typ='BIGINT', comment='替代物料ID（指向本表另一行，可空）', nn=False, fk='material.id'),
            C(name='enabled', typ='TINYINT', comment='是否启用：1启用 0停用', default='1'),
            C(name='created_at', typ='DATETIME', comment='创建时间', default='CURRENT_TIMESTAMP'),
        ],
        "uniques": [(['material_code'], 'uk_material_code', '物料编码全局唯一')],
        "indexes": [],
        "note": 'substitute_id 是自关联外键（Self-FK）：A 物料的替代品也是物料，直接引用 material 表自己，省得再建一张替代料关系表（一对一替代场景足够，符合 S03 的防过度设计取舍）。分类不做多级树表，只用一个普通文本字段 category。',
    },
    {
        "name": 'demand_apply', "cn": '需求申请主表', "service": 'demand',
        "purpose": '存物料需求申请的‘单头’信息（单号、谁申请的、事由、期望日期、整单状态与版本号）。',
        "cols": [
            C(name='id', typ='BIGINT', comment='主键ID', pk=True, extra='AUTO_INCREMENT'),
            C(name='apply_no', typ='VARCHAR(32)', comment='申请单号（如 DA20261226001）', unique=True),
            C(name='applicant_id', typ='BIGINT', comment='申请人ID（计划员）', fk='sys_user.id', is_person_fk=True),
            C(name='reason', typ='VARCHAR(255)', comment='申请事由（如7月产线备料）'),
            C(name='expected_date', typ='DATE', comment='期望到货日期'),
            C(name='status', typ='VARCHAR(20)', comment='状态：DRAFT/PENDING/APPROVED/REJECTED/ORDERED/CLOSED', default="'DRAFT'"),
            C(name='version', typ='INT', comment='乐观锁版本号（每次修改+1，防并发覆盖）', default='0'),
            C(name='created_at', typ='DATETIME', comment='创建时间', default='CURRENT_TIMESTAMP'),
            C(name='updated_at', typ='DATETIME', comment='最后更新时间', default='CURRENT_TIMESTAMP', extra='ON UPDATE CURRENT_TIMESTAMP'),
        ],
        "uniques": [(['apply_no'], 'uk_apply_no', '业务单号唯一')],
        "indexes": [(['status', 'applicant_id'], 'idx_apply_status_applicant', '覆盖按状态筛选与按申请人筛选的高频分页查询（压测 S04 加索引效果对比点）')],
        "note": '审批采用整单通过/整单驳回（不做到明细级部分审批），把状态机从 O(N) 个分支简化成 6 个固定状态，新手极少写错。version 字段配 MyBatis-Plus @Version 实现乐观锁。',
    },
    {
        "name": 'demand_item', "cn": '需求申请明细表', "service": 'demand',
        "purpose": '存一张申请单里申请了哪几种物料、各多少数量、已经转成采购订单多少数量。',
        "cols": [
            C(name='id', typ='BIGINT', comment='主键ID', pk=True, extra='AUTO_INCREMENT'),
            C(name='apply_id', typ='BIGINT', comment='所属需求申请主表ID', fk='demand_apply.id'),
            C(name='material_id', typ='BIGINT', comment='申请的物料ID', fk='material.id'),
            C(name='quantity', typ='DECIMAL(12,2)', comment='申请数量（>0）'),
            C(name='ordered_qty', typ='DECIMAL(12,2)', comment='已转采购下单数量（默认0）', default='0.00'),
        ],
        "uniques": [(['apply_id', 'material_id'], 'uk_apply_material', '同一张申请单内同一物料只允许出现一行（BR-DEM-01），由数据库唯一索引兜底')],
        "indexes": [(['material_id'], 'idx_di_material', '按物料统计未满足申请需求')],
        "note": '同时冗余存 apply_id 和 material_id 并设联合唯一键：既保证了同一单内物料不重复，又让编辑草稿时‘先删旧明细再插新明细’非常简单可靠。修改明细必须在父单为 DRAFT/REJECTED 状态时进行。',
    },
    {
        "name": 'review_record', "cn": '需求评审记录表', "service": 'demand',
        "purpose": '存每一次评审的结论和意见（历史留痕，驳回几次就有几条记录，永不覆盖）。',
        "cols": [
            C(name='id', typ='BIGINT', comment='主键ID', pk=True, extra='AUTO_INCREMENT'),
            C(name='apply_id', typ='BIGINT', comment='被评审的申请主表ID', fk='demand_apply.id'),
            C(name='reviewer_id', typ='BIGINT', comment='评审人ID（必须不等于申请人ID）', fk='sys_user.id', is_person_fk=True),
            C(name='decision', typ='VARCHAR(20)', comment='评审结论：APPROVED通过/REJECTED驳回'),
            C(name='opinion', typ='VARCHAR(255)', comment='评审意见（驳回时必填具体原因）'),
            C(name='created_at', typ='DATETIME', comment='评审时间', default='CURRENT_TIMESTAMP'),
        ],
        "uniques": [],
        "indexes": [(['apply_id'], 'idx_review_apply', '按申请单查询评审历史')],
        "note": '只增不改的流水型记录表，不做 UPDATE/DELETE。评审前不能自审（reviewer_id != applicant_id）在 Service 层强制校验。',
    },
    {
        "name": 'forecast_record', "cn": '需求预测记录表', "service": 'demand',
        "purpose": '存每次跑预测模型算出的建议数量、模型版本与回测误差指标（LightGBM vs Holt-Winters vs SMA/WMA 对比留档）。',
        "cols": [
            C(name='id', typ='BIGINT', comment='主键ID', pk=True, extra='AUTO_INCREMENT'),
            C(name='material_id', typ='BIGINT', comment='被预测的物料ID', fk='material.id'),
            C(name='model_name', typ='VARCHAR(32)', comment='算法名称：LIGHTGBM机器学习/HOLT_WINTERS季节平滑/SMA简单均值/WMA加权均值'),
            C(name='window_months', typ='INT', comment='滑动窗口月数 k（默认3）', default='3'),
            C(name='forecast_month', typ='CHAR(7)', comment='预测目标月份（如 2027-01）'),
            C(name='predict_qty', typ='DECIMAL(12,2)', comment='预测需求数量'),
            C(name='mae', typ='DECIMAL(12,2)', comment='历史滚动回测 MAE', default='0.00'),
            C(name='rmse', typ='DECIMAL(12,2)', comment='历史滚动回测 RMSE', default='0.00'),
            C(name='wape', typ='DECIMAL(8,2)', comment='滚动回测 WAPE(%)（避免 MAPE 遇零需求除零）', default='0.00'),
            C(name='model_version', typ='VARCHAR(40)', comment='模型训练版本号（如 lgb_20261226_v1 或降级标记 fallback）', nn=False),
            C(name='created_by', typ='BIGINT', comment='触发预测的操作人ID（定时任务自动触发可为空）', nn=False, fk='sys_user.id', is_person_fk=True),
            C(name='created_at', typ='DATETIME', comment='预测执行时间', default='CURRENT_TIMESTAMP'),
        ],
        "uniques": [],
        "indexes": [(['material_id', 'forecast_month'], 'idx_forecast_mat_month', '按物料查询最新预测或同月模型对比')],
        "note": '预测结果由 demand-service 调用 Python ML 微服务（LightGBM / Holt-Winters）或本地降级计算（SMA/WMA）后写入本表（归属 db_demand 库）。只作为建议存档，与正式申请/订单不建外键强绑定（允许人工修改或不采纳，Human-in-the-loop）。',
    },
    {
        "name": 'purchase_order', "cn": '采购订单主表', "service": 'procurement',
        "purpose": '存采购订单的单头信息（供应商、采购员、总金额、有效交期、订单状态与版本号）。',
        "cols": [
            C(name='id', typ='BIGINT', comment='主键ID', pk=True, extra='AUTO_INCREMENT'),
            C(name='po_no', typ='VARCHAR(32)', comment='采购订单号（如 PO20261226001）', unique=True),
            C(name='supplier_id', typ='BIGINT', comment='供货供应商ID（数据隔离核心字段）', fk='supplier.id'),
            C(name='buyer_id', typ='BIGINT', comment='下单采购员ID', fk='sys_user.id', is_person_fk=True),
            C(name='total_amount', typ='DECIMAL(14,2)', comment='订单总金额【敏感，后端按明细重算】', default='0.00'),
            C(name='expected_date', typ='DATE', comment='当前有效约定交期（经协商后可能变更）'),
            C(name='status', typ='VARCHAR(24)', comment='状态：PENDING_CONFIRM/CONFIRMED/DISPUTED/PART_RECEIVED/COMPLETED/CANCELLED', default="'PENDING_CONFIRM'"),
            C(name='cancel_reason', typ='VARCHAR(255)', comment='取消原因（取消时填写）', nn=False),
            C(name='confirm_deadline', typ='DATETIME', comment='确认截止时间（S02超时未确认催办用）', nn=False),
            C(name='version', typ='INT', comment='乐观锁版本号（同时作为MQ消息的bizVersion）', default='0'),
            C(name='created_at', typ='DATETIME', comment='创建时间', default='CURRENT_TIMESTAMP'),
            C(name='updated_at', typ='DATETIME', comment='最后更新时间', default='CURRENT_TIMESTAMP', extra='ON UPDATE CURRENT_TIMESTAMP'),
        ],
        "uniques": [(['po_no'], 'uk_po_no', '采购订单号唯一')],
        "indexes": [(['supplier_id', 'status'], 'idx_po_supplier_status', '供应商门户‘查本企业某状态订单’的最核心联合索引，最左前缀匹配 supplier_id'), (['status', 'confirm_deadline'], 'idx_po_confirm_deadline', '扫描超时未确认订单（S02 延迟催办兜底扫描）')],
        "note": 'supplier_id 单列也在联合索引 idx_po_supplier_status 的最左列中，因此无需重复建单列索引（索引不是越多越好，索引多了会拖慢写入！这是一个可以写进论文的索引取舍细节）。total_amount 由后端汇总明细计算，绝不信任前端传值。',
    },
    {
        "name": 'po_item', "cn": '采购订单明细表', "service": 'procurement',
        "purpose": '存一张采购单买了哪些物料、各买多少、含税单价多少、已经收货多少。',
        "cols": [
            C(name='id', typ='BIGINT', comment='主键ID', pk=True, extra='AUTO_INCREMENT'),
            C(name='po_id', typ='BIGINT', comment='所属采购订单主表ID', fk='purchase_order.id'),
            C(name='demand_item_id', typ='BIGINT', comment='来源需求申请明细ID（正常下单必填，紧急手工补单可空）', nn=False, fk='demand_item.id'),
            C(name='material_id', typ='BIGINT', comment='采购物料ID', fk='material.id'),
            C(name='quantity', typ='DECIMAL(12,2)', comment='订购数量（>0）'),
            C(name='unit_price', typ='DECIMAL(12,2)', comment='含税单价【敏感字段】'),
            C(name='amount', typ='DECIMAL(14,2)', comment='行金额 = quantity × unit_price'),
            C(name='received_qty', typ='DECIMAL(12,2)', comment='累计已签收数量（用于快速判断订单完成度）', default='0.00'),
        ],
        "uniques": [],
        "indexes": [(['po_id'], 'idx_poi_po', '按订单查明细（最高频查询）'), (['material_id'], 'idx_poi_material', '按物料汇总在途未交数量'), (['demand_item_id'], 'idx_poi_demand_item', '追溯申请转采购去向')],
        "note": 'received_qty 是适度冗余字段：存在订单明细上方便直接比较 quantity - received_qty 算剩余量，且在与 stock_balance、delivery_item 同一个本地事务里同步更新，保证一致性。下单来源需求明细用 demand_item_id 关联，实现‘需求→采购’可追溯。 【微服务分库说明】po_id 为本库外键；demand_item_id 与 material_id 分别指向 db_demand.demand_item 与 db_system.material，属跨微服务逻辑外键，不建物理 FOREIGN KEY，仅建普通索引，由接口校验与事件传递保证一致。',
    },
    {
        "name": 'po_negotiation', "cn": '交期异议协商表', "service": 'procurement',
        "purpose": '记录供应商每次提出的交期异议与采购员的处理回复（协商过程白纸黑字留痕）。',
        "cols": [
            C(name='id', typ='BIGINT', comment='主键ID', pk=True, extra='AUTO_INCREMENT'),
            C(name='po_id', typ='BIGINT', comment='所属采购订单ID', fk='purchase_order.id'),
            C(name='old_date', typ='DATE', comment='提出异议时的原约定交期'),
            C(name='proposed_date', typ='DATE', comment='供应商希望调整到的交期'),
            C(name='reason', typ='VARCHAR(255)', comment='供应商异议原因'),
            C(name='status', typ='VARCHAR(20)', comment='状态：PENDING待处理/ACCEPTED已接受/REJECTED已拒绝', default="'PENDING'"),
            C(name='reply', typ='VARCHAR(255)', comment='采购员回复说明', nn=False),
            C(name='created_at', typ='DATETIME', comment='提出时间', default='CURRENT_TIMESTAMP'),
            C(name='handled_at', typ='DATETIME', comment='采购处理时间', nn=False),
        ],
        "uniques": [],
        "indexes": [(['po_id', 'status'], 'idx_neg_po_status', '查询订单待处理异议')],
        "note": '把‘希望交期’与‘订单当前有效交期’分开存：协商期间 po_negotiation 存新建议，只有采购员接受后才会更新 purchase_order.expected_date，避免供应商单方面改主表交期。',
    },
    {
        "name": 'delivery_note', "cn": '发货通知单主表（ASN）', "service": 'procurement',
        "purpose": '存供应商发货时填的送货单（对应哪张采购单、物流单号、发货日期、在途/签收状态）。',
        "cols": [
            C(name='id', typ='BIGINT', comment='主键ID', pk=True, extra='AUTO_INCREMENT'),
            C(name='asn_no', typ='VARCHAR(32)', comment='送货单号/ASN号（如 ASN20261226001）', unique=True),
            C(name='po_id', typ='BIGINT', comment='对应采购订单ID', fk='purchase_order.id'),
            C(name='supplier_id', typ='BIGINT', comment='发货供应商ID（冗余字段，便于门户直接过滤）', fk='supplier.id'),
            C(name='logistics_no', typ='VARCHAR(64)', comment='物流快递单号'),
            C(name='ship_date', typ='DATE', comment='发货日期'),
            C(name='status', typ='VARCHAR(20)', comment='状态：SHIPPED在途/PART_RECEIVED部分签收/RECEIVED全部签收', default="'SHIPPED'"),
            C(name='created_at', typ='DATETIME', comment='创建时间', default='CURRENT_TIMESTAMP'),
        ],
        "uniques": [(['asn_no'], 'uk_asn_no', '送货单号唯一')],
        "indexes": [(['supplier_id', 'status'], 'idx_asn_supplier_status', '供应商查本企业送货单列表（隔离+状态过滤走索引）'), (['po_id'], 'idx_asn_po', '按采购订单查所有发货记录')],
        "note": 'supplier_id 通过 po_id 就能查到（存在 purchase_order 里），这里故意冗余存一份并加外键，好处是供应商门户所有查询都能直接 WHERE supplier_id=? 走本表索引、不用每次 JOIN purchase_order。创建送货单时由后端从 PO 复制该值，且同事务校验一致，保证两者永远相等。',
    },
    {
        "name": 'delivery_item', "cn": '发货通知明细表', "service": 'procurement',
        "purpose": '存一张送货单里每样物料发了多少、已经被客户签收了多少（控制部分签收与超收的基准）。',
        "cols": [
            C(name='id', typ='BIGINT', comment='主键ID', pk=True, extra='AUTO_INCREMENT'),
            C(name='delivery_id', typ='BIGINT', comment='所属送货单主表ID', fk='delivery_note.id'),
            C(name='po_item_id', typ='BIGINT', comment='对应的采购订单明细ID', fk='po_item.id'),
            C(name='material_id', typ='BIGINT', comment='发货物料ID（与订单明细物料一致）', fk='material.id'),
            C(name='ship_qty', typ='DECIMAL(12,2)', comment='本次发货数量（>0）'),
            C(name='received_qty', typ='DECIMAL(12,2)', comment='本行累计已签收数量', default='0.00'),
        ],
        "uniques": [],
        "indexes": [(['delivery_id'], 'idx_di_delivery', '按送货单查明细'), (['po_item_id'], 'idx_di_po_item', '汇总某订单行累计已发货数量（防超发）')],
        "note": '通过 po_item_id 关联订单明细，方便快速核算‘该订单行累计已发多少货’，防止同一订单发多张送货单导致总发货量超出订购量（BR-ASN-02）。',
    },
    {
        "name": 'receipt_record', "cn": '到货签收记录表', "service": 'procurement',
        "purpose": '存每次签收的明细台账（哪张送货单的哪一行、本次实收几件、谁签的、幂等请求号）。',
        "cols": [
            C(name='id', typ='BIGINT', comment='主键ID', pk=True, extra='AUTO_INCREMENT'),
            C(name='receipt_no', typ='VARCHAR(32)', comment='签收批次号（同一次提交的多行共享一个批次号）'),
            C(name='request_id', typ='VARCHAR(64)', comment='前端生成的UUID请求号（防手抖双击重复提交）'),
            C(name='delivery_id', typ='BIGINT', comment='送货单ID', fk='delivery_note.id'),
            C(name='delivery_item_id', typ='BIGINT', comment='送货单行ID', fk='delivery_item.id'),
            C(name='po_id', typ='BIGINT', comment='采购订单ID（冗余便于对账）', fk='purchase_order.id'),
            C(name='material_id', typ='BIGINT', comment='物料ID（冗余便于汇总）', fk='material.id'),
            C(name='received_qty', typ='DECIMAL(12,2)', comment='本次实收数量'),
            C(name='receiver_id', typ='BIGINT', comment='签收操作人ID', fk='sys_user.id', is_person_fk=True),
            C(name='created_at', typ='DATETIME', comment='签收时间', default='CURRENT_TIMESTAMP'),
        ],
        "uniques": [(['request_id', 'delivery_item_id'], 'uk_receipt_req_item', '同一幂等请求号在同一送货明细行上只能成功入库一次（BR-RCV-02）')],
        "indexes": [(['delivery_id'], 'idx_rcpt_delivery', '按送货单查签收历史')],
        "note": '注意为什么唯一键是 (request_id, delivery_item_id) 两列联合而不是 request_id 单列：因为一次提交一张送货单可能同时签收 3 种物料（共享同一个 requestId，但 delivery_item_id 不同），若给 request_id 单列加唯一约束就会把合法的 3 行明细误判为重复！这是新手极易踩的坑。',
    },
    {
        "name": 'stock_balance', "cn": '库存余额表', "service": 'inventory',
        "purpose": '存每种物料‘现在仓库里有多少件可用库存’（一种物料永远只有一行）。',
        "cols": [
            C(name='id', typ='BIGINT', comment='主键ID', pk=True, extra='AUTO_INCREMENT'),
            C(name='material_id', typ='BIGINT', comment='物料ID（一种物料仅一行，唯一）', fk='material.id', unique=True),
            C(name='on_hand_qty', typ='DECIMAL(12,2)', comment='当前可用库存数量（>=0）', default='0.00'),
            C(name='version', typ='INT', comment='乐观锁版本号', default='0'),
            C(name='updated_at', typ='DATETIME', comment='最后变动时间', default='CURRENT_TIMESTAMP', extra='ON UPDATE CURRENT_TIMESTAMP'),
        ],
        "uniques": [(['material_id'], 'uk_stock_material', '物料ID唯一约束：既是外键又确保库存表一种物料一行')],
        "indexes": [],
        "note": '归属 inventory-service（db_inventory 库），其他微服务严禁直连本表！采购签收后通过 RocketMQ 发送入库事件（Outbox 可靠投递），本服务消费后增加 on_hand_qty 并写 stock_txn，幂等键 RCV_requestId_deliveryItemId 唯一索引防消息重投重复加库存。故意不存 in_transit_qty（在途量）字段！在途量用 SQL 实时 SUM 已确认未取消订单的(quantity - received_qty)得到，避免多表维护两个冗余字段导致数字不一致（BR-STK-01）。扣减库存统一用带条件的 UPDATE ... WHERE on_hand_qty >= #{qty} 从数据库层面防负数。',
    },
    {
        "name": 'stock_txn', "cn": '库存出入库流水表', "service": 'inventory',
        "purpose": '记录每一次库存增加或减少的来龙去脉（只增不改的账本，含幂等键与变动后快照）。',
        "cols": [
            C(name='id', typ='BIGINT', comment='主键ID', pk=True, extra='AUTO_INCREMENT'),
            C(name='txn_no', typ='VARCHAR(32)', comment='库存流水号', unique=True),
            C(name='idempotency_key', typ='VARCHAR(100)', comment='幂等键（防重复入库/重复扣减的最终防线）', unique=True),
            C(name='material_id', typ='BIGINT', comment='物料ID', fk='material.id'),
            C(name='change_type', typ='VARCHAR(10)', comment='变动方向：IN入库 / OUT出库'),
            C(name='quantity', typ='DECIMAL(12,2)', comment='变动数量（存正数，方向看change_type）'),
            C(name='after_qty', typ='DECIMAL(12,2)', comment='本次变动后的库存余额快照（方便核对账本）'),
            C(name='biz_type', typ='VARCHAR(32)', comment='业务来源：PO_RECEIPT采购入库/ISSUE_OUT领料出库/ADJUST调整'),
            C(name='biz_no', typ='VARCHAR(32)', comment='来源单据号（ASN号或领料单号）', nn=False),
            C(name='operator_id', typ='BIGINT', comment='操作人ID（系统触发时可为空）', nn=False, fk='sys_user.id', is_person_fk=True),
            C(name='remark', typ='VARCHAR(200)', comment='备注或领料用途说明', nn=False),
            C(name='created_at', typ='DATETIME', comment='入账时间', default='CURRENT_TIMESTAMP'),
        ],
        "uniques": [(['txn_no'], 'uk_txn_no', '流水号唯一'), (['idempotency_key'], 'uk_txn_idempotency', '幂等键唯一索引：同一笔业务重复触发时数据库直接拒绝第二次写入')],
        "indexes": [(['material_id', 'created_at'], 'idx_txn_mat_time', '按物料统计历史月度领料出库量（预测算法直接依赖此索引加速）')],
        "note": "库存流水永不修改、永不删除（冲正用反向流水实现）。月结/期末对账时跑一条 SQL：SUM(IN)-SUM(OUT) 是否等于 stock_balance.on_hand_qty，作为毕设数据一致性实验的铁证。预测算法月度消耗 = 每月 change_type='OUT' 的 quantity 之和。",
    },
    {
        "name": 'alert_event', "cn": '物料缺料预警表', "service": 'inventory',
        "purpose": '存缺料预警卡片：什么物料缺、严重还是一般、当前数值快照、建议补多少、处理到哪一步了。',
        "cols": [
            C(name='id', typ='BIGINT', comment='主键ID', pk=True, extra='AUTO_INCREMENT'),
            C(name='material_id', typ='BIGINT', comment='预警物料ID', fk='material.id'),
            C(name='alert_level', typ='VARCHAR(10)', comment='预警级别：HIGH严重缺料 / NORMAL一般提醒'),
            C(name='on_hand_qty', typ='DECIMAL(12,2)', comment='计算时当前库存快照'),
            C(name='in_transit_qty', typ='DECIMAL(12,2)', comment='计算时在途采购量快照'),
            C(name='forecast_daily_qty', typ='DECIMAL(12,2)', comment='计算时采用的预测日均消耗'),
            C(name='cover_days', typ='DECIMAL(8,1)', comment='可支撑天数 = (库存+在途)/日均消耗'),
            C(name='suggested_qty', typ='DECIMAL(12,2)', comment='建议补货数量（按MOQ向上取整）'),
            C(name='status', typ='VARCHAR(20)', comment='状态：OPEN待处理 / PROCESSING处置中 / CLOSED已关闭', default="'OPEN'"),
            C(name='close_type', typ='VARCHAR(20)', comment='关闭方式：AUTO库存补足自动关闭 / RESOLVED处置解决 / IGNORE人工忽略', nn=False),
            C(name='close_reason', typ='VARCHAR(255)', comment='关闭原因或人工忽略说明（忽略必填）', nn=False),
            C(name='handler_id', typ='BIGINT', comment='最后处置人ID', nn=False, fk='sys_user.id', is_person_fk=True),
            C(name='created_at', typ='DATETIME', comment='首次触发时间', default='CURRENT_TIMESTAMP'),
            C(name='updated_at', typ='DATETIME', comment='最近更新时间', default='CURRENT_TIMESTAMP', extra='ON UPDATE CURRENT_TIMESTAMP'),
        ],
        "uniques": [],
        "indexes": [(['material_id', 'status'], 'idx_alert_mat_status', '查找某物料未关闭预警（防刷屏合并判断）'), (['status'], 'idx_alert_status', '预警中心按状态筛选列表')],
        "note": '保存计算瞬间的数值快照，方便事后解释‘为什么当时报警’。MySQL 不支持‘仅当 status!=CLOSED 时唯一’的部分唯一索引，因此防重复插行由 Service 在同一事务内‘先查该物料是否有 OPEN/PROCESSING 记录，有则更新无则插入’实现（BR-ALR-03）。 【微服务说明】本表在 db_inventory 库；缺料预警计算需要的物料参数（安全库存/提前期）通过 Feign 调 system-service 字典接口（带本地缓存）获取，在途采购量通过 Feign 调 procurement-service 获取，计算完成后在本库本地事务完成合并或自动关闭。',
    },
    {
        "name": 'export_audit_log', "cn": '数据导出审计表', "service": 'system',
        "purpose": '记录每一次导出任务的申请人、脱敏规则、行数、文件指纹、审批状态与下载次数。',
        "cols": [
            C(name='id', typ='BIGINT', comment='主键ID', pk=True, extra='AUTO_INCREMENT'),
            C(name='export_no', typ='VARCHAR(32)', comment='导出任务编号', unique=True),
            C(name='user_id', typ='BIGINT', comment='导出人用户ID', fk='sys_user.id', is_person_fk=True),
            C(name='export_type', typ='VARCHAR(20)', comment='导出类型：PO/INVENTORY/DEMAND/DELIVERY'),
            C(name='query_condition', typ='VARCHAR(500)', comment='导出时的筛选条件JSON快照', nn=False),
            C(name='mask_rule', typ='VARCHAR(64)', comment='应用的脱敏规则标识（如PRICE_FULL_MASK）'),
            C(name='need_approve', typ='TINYINT', comment='是否需要审批：0否 1是', default='0'),
            C(name='status', typ='VARCHAR(20)', comment='状态：PENDING待审批/READY可下载/REJECTED已驳回', default="'READY'"),
            C(name='file_name', typ='VARCHAR(128)', comment='服务端生成的导出文件名（不含目录分隔符）'),
            C(name='file_sha256', typ='VARCHAR(64)', comment='导出文件的SHA-256哈希指纹'),
            C(name='row_count', typ='INT', comment='导出的数据行数', default='0'),
            C(name='downloaded_count', typ='INT', comment='累计成功下载次数', default='0'),
            C(name='ip', typ='VARCHAR(45)', comment='客户端IP地址（45长度兼容IPv6）', nn=False),
            C(name='created_at', typ='DATETIME', comment='申请/生成时间', default='CURRENT_TIMESTAMP'),
        ],
        "uniques": [(['export_no'], 'uk_export_no', '导出任务编号唯一')],
        "indexes": [(['user_id', 'created_at'], 'idx_export_user_time', '普通用户分页查询‘我的导出记录’'), (['status'], 'idx_export_status', '管理员查询待审批导出列表')],
        "note": 'file_name 只存纯文件名不存完整路径，下载时后端代码把它拼到固定目录并做 normalize 防路径穿越检查。审计表在数据库层面建议对应用账号只授 INSERT/SELECT 权限（选做加分），不提供修改/删除接口。',
    },
    {
        "name": 'operation_log', "cn": '业务操作日志表', "service": 'system',
        "purpose": '统一记录关键动作（审批、核价下单、签收、出库、催料、忽略预警、越权拦截）的操作人与详情。',
        "cols": [
            C(name='id', typ='BIGINT', comment='主键ID', pk=True, extra='AUTO_INCREMENT'),
            C(name='user_id', typ='BIGINT', comment='操作人ID（系统/MQ自动任务可为空）', nn=False, fk='sys_user.id', is_person_fk=True),
            C(name='user_name', typ='VARCHAR(50)', comment='操作人姓名快照（即使用户以后改名也能看清当时是谁）'),
            C(name='role', typ='VARCHAR(20)', comment='操作时的角色'),
            C(name='action', typ='VARCHAR(64)', comment='操作动作名称（如需求评审通过/越权访问拦截）'),
            C(name='detail', typ='VARCHAR(500)', comment='操作详情（单号、数量、原因等）', nn=False),
            C(name='trace_id', typ='VARCHAR(32)', comment='请求链路ID（对应接口返回头 X-Trace-Id）', nn=False),
            C(name='ip', typ='VARCHAR(45)', comment='客户端IP', nn=False),
            C(name='created_at', typ='DATETIME', comment='发生时间', default='CURRENT_TIMESTAMP'),
        ],
        "uniques": [],
        "indexes": [(['created_at'], 'idx_oplog_time', '按时间倒序分页查询日志'), (['action'], 'idx_oplog_action', '按动作类型检索（如统计所有越权拦截）')],
        "note": '冗余 user_name 快照而只关联 user_id 外键：操作日志属于历史凭证，当时叫什么名就记什么名。记日志失败（如字段超长）在代码里 try-catch 降级处理，绝不能因为写日志失败导致正常业务回滚。',
    },
]


# 每个微服务库各自独立的消息可靠性表模板（不在不同库之间共享物理表！）
MQ_OUTBOX_TEMPLATE = {
        "name": 'mq_outbox', "cn": 'Outbox可靠消息表',
        "purpose": '和业务数据在同一个事务里写入的‘待发送消息清单’，保证断电或MQ宕机也不丢消息。',
        "cols": [
            C(name='id', typ='BIGINT', comment='主键ID', pk=True, extra='AUTO_INCREMENT'),
            C(name='event_id', typ='VARCHAR(64)', comment='消息唯一键（UUID），同一事件发多个消费组共享此键', unique=True),
            C(name='routing_key', typ='VARCHAR(64)', comment='RocketMQ主题与标签（存 TOPIC:TAG，如 SC_STOCK_EVENT:inbound）'),
            C(name='biz_type', typ='VARCHAR(32)', comment='业务对象类型（DEMAND/PO/STOCK/ASN）'),
            C(name='biz_id', typ='BIGINT', comment='业务对象主键ID'),
            C(name='biz_version', typ='INT', comment='业务版本号（消费者用来做防乱序比对）', default='0'),
            C(name='payload', typ='TEXT', comment='消息内容 JSON 字符串'),
            C(name='status', typ='VARCHAR(16)', comment='投递状态：NEW待投递 / SENT已投递 / FAIL失败超限', default="'NEW'"),
            C(name='retry_count', typ='INT', comment='已重试投递次数', default='0'),
            C(name='next_retry_at', typ='DATETIME', comment='下次计划重试时间（指数退避）', nn=False),
            C(name='created_at', typ='DATETIME', comment='写入时间', default='CURRENT_TIMESTAMP'),
            C(name='sent_at', typ='DATETIME', comment='成功投递到MQ的时间', nn=False),
        ],
        "uniques": [(['event_id'], 'uk_outbox_event', '事件ID全局唯一，天然防生产端重复生成事件')],
        "indexes": [(['status', 'next_retry_at'], 'idx_outbox_status_retry', 'Outbox Relay 定时任务高效扫描 NEW 且到期的待发送消息')],
        "note": "biz_id 不建外键（因为 biz_type 可能是多张不同的表，多态关联无法建单一物理外键），通过 biz_type + biz_id 逻辑定位业务单据。后台定时任务每 2 秒扫描 status='NEW' 且 next_retry_at 到期的记录投递到 RocketMQ（routing_key 存 TOPIC:TAG）。",
  }


MQ_CONSUME_LOG_TEMPLATE = {
        "name": 'mq_consume_log', "cn": 'MQ消费幂等记录表',
        "purpose": '记录哪个消费者队列已经处理过哪条事件，靠唯一索引把重复消息挡在门外。',
        "cols": [
            C(name='id', typ='BIGINT', comment='主键ID', pk=True, extra='AUTO_INCREMENT'),
            C(name='event_id', typ='VARCHAR(64)', comment='被消费的MQ事件ID（对应mq_outbox.event_id）'),
            C(name='consumer_group', typ='VARCHAR(64)', comment='RocketMQ消费者组名称（如 CG_INV_STOCK / CG_DEMAND_QUOTA）'),
            C(name='biz_version', typ='INT', comment='本次消费处理到的业务版本号（用于防乱序比对）', default='0'),
            C(name='created_at', typ='DATETIME', comment='消费完成时间', default='CURRENT_TIMESTAMP'),
        ],
        "uniques": [(['event_id', 'consumer_group'], 'uk_consume_event_group', '联合唯一索引：同一事件可以被不同队列各自消费一次，但同一队列绝不重复处理')],
        "indexes": [],
        "note": '联合唯一索引 (event_id, consumer_group)：同一事件可被不同消费组各自消费一次，但同一消费组绝不重复处理。本表与业务处理表在同一个微服务库中、同一个本地事务里写入（若分开写会导致占坑成功但业务回滚而丢消息！）。consumer_group 填 RocketMQ 消费者组名（如 CG_INVENTORY_STOCK）。防乱序结合业务 version 或 RocketMQ 顺序消息。',
  }


def get_all_tables():
    """
    展开生成 4 个微服务库的物理表实例列表（合计 26 张：18 张业务/审计表 + 4 库各 2 张消息表）。
    每个实例字段：
      - name: 表名（在所属 database 内唯一）
      - full_key: 全局唯一标识 "database.table"（供 ER 图节点 ID 与跨库外键判断使用）
      - database: 所属数据库名；service: 所属微服务 key
    """
    result = []
    for t in BUSINESS_TABLES:
        t = dict(t)
        db = SERVICES[t['service']]['database']
        t['database'] = db
        t['full_key'] = f"{db}.{t['name']}"
        result.append(t)
    for skey, s in SERVICES.items():
        for tpl in (MQ_OUTBOX_TEMPLATE, MQ_CONSUME_LOG_TEMPLATE):
            t = dict(tpl)
            t['service'] = skey
            t['database'] = s['database']
            t['full_key'] = f"{s['database']}.{t['name']}"
            result.append(t)
    return result
