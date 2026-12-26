# 企业供应链需求预测与物料协同平台 —— Spring Cloud 微服务完整实现 + V2.0 设计文档

> **当前状态**：**设计文档（V2.0）+ 全栈可运行工程均已交付，并在本机真实启动通过 152 项端到端与故障注入断言验证。**
> **已确认的 4 项硬性约束**：① **强制 Spring Cloud 微服务框架**（Q1）；② **MQ 点名 Apache RocketMQ**（Q2）；③ **预测算法必须上机器学习模型**（Q3，LightGBM FastAPI 微服务与 Java 联调通过）；④ **不需要外网/手机真机访问**（Q6，全部跑在本机/实验室局域网，网关端口 8080）。
> **架构原则**：只拆 4 个 Java 业务微服务 + 1 个网关 + 1 个 Python 预测微服务，配 Vue 3 正式前端；**不堆 Seata、K8s、Redis、MinIO、ELK、SkyWalking**，坚持讲人话、讲取舍。

---

## ★ 先看这里：完整工程已实现并在本机真实运行

这不是纯静态演示原型，而是**全部真实调用数据库、Nacos 与 RocketMQ 的生产级工程骨架**。当前本机正在运行的服务：

- **正式前端入口**：http://127.0.0.1:5173/#/login （`frontend/`，Vue 3 + Element Plus，全部接口经 Vite 代理走网关 `:8080`）
- **API 网关**：http://127.0.0.1:8080/api （Spring Cloud Gateway，Nacos 注册发现）
- **静态原型（仅早期评审对照用）**：双击 `prototype/index.html`（假数据纯前端，与正式 `frontend/` 工程区分开）

### 一键启动 / 查看状态 / 停止（Windows 原生便携模式，无需 Docker）

```bash
python tools/local_runtime.py status   # 查看 11 个组件端口/PID 与 Nacos 注册服务列表
python tools/local_runtime.py start    # 一键启动全部未运行组件（幂等跳过已运行的）并发布 Nacos 配置
python tools/local_runtime.py stop     # 安全停止本项目专用端口进程（绝不碰你 3306 的 MySQL80）

# 随时运行可重复、自清理的纯 HTTP 冒烟测试（35 项断言，全过返回退出码 0）
python tests/e2e/smoke_test.py
```

### 工程实现核心资产导航

| 类别 | 位置 | 说明 |
|---|---|---|
| **工程实现与运行指南（必读）** | **`docs/06-工程实现与运行指南.md`** | 模块/版本矩阵、一键运维、手工构建、账号权限、**12–15 分钟答辩现场点击演示剧本（五幕）**、实现期踩过的 8 个真实大坑与解决方案 |
| **端到端测试验证报告（152/152）** | **`docs/07-端到端测试验证报告.md`**<br>`docs/e2e-verification-results.json` | 真实杀 ML 进程、真实 `taskkill` RocketMQ Broker 宕机恢复、Nacos 热更新延迟消息、双层幂等注入、导出 SHA-256/水印/脱敏、真实浏览器 12 项检查的逐条实测记录 |
| **Spring Cloud 后端工程** | `pom.xml`（聚合父工程）<br>`common-core/`、`common-web/`<br>`gateway-service/`、`system-service/`、`demand-service/`、`procurement-service/`、`inventory-service/` | Maven 多模块聚合，Java 源码 **119 个文件 / 7,038 行**，5 个可执行 Spring Boot Fat Jar 全部打包成功并在运行。含 JWT 双重验签、RBAC 拦截、价格脱敏、Outbox 同事务投递、幂等消费、延迟消息催办、`quota_fail` 补偿、EasyExcel 审批导出 |
| **ML 预测微服务** | `forecast-service/` | FastAPI + LightGBM + Holt-Winters（实验平均 WAPE 9.91%），与 `demand-service` 完成在线预测、强制重训、宕机降级、熔断与恢复全流程联调 |
| **Vue 3 正式前端工程** | `frontend/`（`src/views/` 14 个业务视图） | 已 `vite build` 构建成功；14 张高清实机截图位于 **`docs/screenshots/frontend/`**（可直接贴进论文“系统实现”章节） |
| **一键运维与自动化测试** | `tools/local_runtime.py`<br>`tests/e2e/smoke_test.py`<br>`deploy/broker-local.conf` | 便携中间件（MySQL 独立实例 3307、Nacos 8848、RocketMQ 9876/10911）+ 微服务 + 前端全生命周期管理与回归测试脚本 |
| **正式设计 / 接口 / 部署手册（Word + PDF）** | `docs/` 下编号 **SCDF-SDD-001**、**SCDF-API-001**、**SCDF-SDM-001** 的 `.docx` / `.pdf`（明细见下方专节） | 按工程正式文档规范排版（封面、文档信息与修订记录、自动目录、页眉页脚与连续页码），内容 100% 对照本仓库真实源码、DDL、接口扫描与实测记录重制 |

### 正式工程文档专节（Word / PDF 排版版）

以下三份文档基于本仓库当前真实代码与配置重制，可直接用于毕业设计附件、归档或打印：

| 文档编号 | 文档名称 | Word 源文件 | PDF 阅读版 | 核心内容 |
|---|---|---|---|---|
| SCDF-SDD-001 | **系统设计文档** | [`.docx`](docs/企业供应链需求预测与物料协同平台系统设计文档（SCDF-SDD-001）.docx) | [`.pdf`](docs/企业供应链需求预测与物料协同平台系统设计文档（SCDF-SDD-001）.pdf) | 10 章 + 附录 A/B/C：Spring Cloud 微服务总体架构、4 业务服务 + ML 服务划分与职责边界、端到端业务流程与状态机、4 库 26 表全字段数据字典与 E-R 图、MQ Outbox 最终一致性/双层幂等/延迟催办、非功能与安全脱敏设计、55 个对外端点互斥分组汇总、42 条 `BR-*` 业务规则追溯矩阵、6 个演示账号、12 张架构/流程/实机截图插图 |
| SCDF-API-001 | **接口设计文档** | [`.docx`](docs/企业供应链需求预测与物料协同平台接口设计文档（SCDF-API-001）.docx) | [`.pdf`](docs/企业供应链需求预测与物料协同平台接口设计文档（SCDF-API-001）.pdf) | 8 章 + 附录 A/B：统一网关 `:8080` 与 `/api` 规范、`Result{code,message,data}` 与错误码、JWT + `@RequireRole` 鉴权矩阵、`PriceMaskUtil` 价格脱敏矩阵、**全量 55 个对外端点唯一编号清单**（15 个域前缀）、20 个核心接口逐字段参数表与请求/响应 JSON 样例、内部 `/internal/**` Feign 接口与 ML `/predict` `/train` `/health` 契约、RocketMQ Topic/Tag/消费组/Outbox 消息体与幂等契约 |
| SCDF-SDM-001 | **系统部署手册** | [`.docx`](docs/企业供应链需求预测与物料协同平台系统部署手册（SCDF-SDM-001）.docx) | [`.pdf`](docs/企业供应链需求预测与物料协同平台系统部署手册（SCDF-SDM-001）.pdf) | 前言 + 10 章 + 附录 A～E：11 个受管组件清单与全端口矩阵、原生便携一键部署（`tools/local_runtime.py`）与 Docker Compose 双方案、Nacos 5 份配置与**真实热刷新边界**（仅 `PurchaseProps` 支持 `@RefreshScope`）、Maven/前端/ML `.venv` 构建、绿色低碳运行与能耗采样脚本、S06 全量+binlog PITR 备份恢复演练、12 类真实故障排查表、4 大递进故障注入剧本与运维记录表模板 |

配套高清架构、业务流程、MQ 可靠性、部署拓扑与 API 请求生命周期插图源文件位于 `docs/diagrams/formal/`（PNG）。

### 实机验证核心数字摘要

- **端到端与故障注入断言合计 `152 / 152` 全部通过**（含后端业务/安全专项 104 项、业务幂等键注入 1 项、独立可重复冒烟 35 项、真实无头浏览器 12 项），浏览器全程 **0 未捕获 JS 异常、0 HTTP 5xx**。
- **安全与隔离**：JWT 未登录 `40101`、角色越权 `40300`、供应商跨企业 IDOR `40301` 并写审计、导出归属 `40302`、未审批下载 `40303`、计划员价格 `***` 脱敏在接口 JSON 和导出 Excel 内同时生效。
- **跨服务 MQ 协同**：下单后 RocketMQ 异步核销 `ordered_qty` 并将全下完申请改 `ORDERED`；取消订单异步回退额度恢复 `APPROVED`；签收后异步入库精确增加，重复 `requestId` 拦截 `40903`。
- **ML 韧性**：杀掉 ML 进程后接口仍 200 返回本地 SMA/WMA 建议、留档 `model_version=fallback`；连续失败触发 `CallNotPermittedException` 0.05s 快速熔断；重启 ML 约 15s 后半开试探自动闭合并恢复在线（Java 服务不重启）。
- **Broker 宕机韧性**：杀掉 Broker 后出库/签收/需求本地事务在 0.1~0.4s 照常提交，Outbox 积压零丢失且库存不提前变；重启 Broker 后自动补投清零、库存精确补入账一次。
- **延迟消息与热刷新**：Nacos 将延迟级别热改为 3（10 秒）后无需重启，`@RefreshScope` 生效，RocketMQ 延迟消息 11.5 秒触发 `S02超时未确认自动催办` 审计。

---

## 一、设计文档 3 分钟快速导览（论文“需求分析/概要设计”素材）

1. **想看系统干什么、功能怎么分级** → 看 `docs/01-需求分析表.md` 和 `docs/02-需求文档.md`（26 项需求编号 `M01~M15 / S01~S07 / C01~C04` 保持不变，内容已升级到微服务 + RocketMQ + ML）。
2. **想点一点界面看效果（零后端启动）** → 双击 `prototype/index.html`（无需联网）。右上角一键切换 **计划员 / 采购员 / 供应商A / 供应商B / 管理员**；重点体验【需求预测】四模型对比与 ML 降级、【交付跟踪与签收】、【RocketMQ 同步演示台】。静态页面截图在 `prototype/screenshots/`（**共 16 张高清 PNG**，可直接贴进开题/论文）。
3. **想看技术怎么搭、表怎么建、接口怎么调** → 依次看 `docs/03-架构说明.md`（微服务架构与启动保姆教程）、`docs/04-数据库设计.md`（配 `database/E-R图预览.html` 与 `database/er-diagram.drawio`）、`docs/05-接口文档.md`（对外 REST 接口 + 第 15 章内部 Feign/MQ/Python 契约）。
4. **想看已经能跑的机器学习代码与真实误差数据** → 打开 `forecast-service/`（Python FastAPI + LightGBM，`.venv` 依赖已在本机装好），真实实验结果在 `forecast-service/experiment_report.json`（本 README 第八节有摘要）。

---

## 二、关键结论状态与关键假设摘要

### 2.1 六个待确认问题（Q1~Q6）最新状态

| 编号 | 问题 | 状态 | 结论 / 当前默认方案 |
|---|---|---|---|
| **Q1** | 是否强制 Spring Cloud 微服务？ | ✅ **已确认** | **强制 Spring Cloud 微服务**：`Spring Boot 3.2.4 + Spring Cloud 2023.0.1 + Spring Cloud Alibaba 2023.0.1.0`；Nacos 2.3.2（注册+配置二合一）、Spring Cloud Gateway（:8080）、OpenFeign + Resilience4j。 |
| **Q2** | MQ 是否点名 RocketMQ？ | ✅ **已确认** | **Apache RocketMQ 4.9.6**，Java 客户端用 `rocketmq-spring-boot-starter:2.3.2` 并在父 POM 显式锁定底层 `rocketmq-client:5.3.1`（避免 SCA BOM 覆盖成 5.1.4 导致 `setNamespaceV2` 报错；本机原生运行 NameServer+Broker，也保留 Docker Compose 配置）。 |
| **Q3** | 预测必须上机器学习模型？ | ✅ **已确认** | **LightGBM 机器学习主模型** + Holt-Winters 季节平滑基线 + SMA/WMA 移动平均基线，独立 Python FastAPI 微服务（:8000）提供预测，Java 经 OpenFeign 调用并配 Resilience4j 降级。 |
| **Q4** | 敏感价格导出审批范围？ | ⏳ **仍待确认（默认方案已就绪）** | 默认：普通导出直接生成，**大批量（>5000 行）或勾选完整对账明细的 PO 价格导出需管理员审批**（S01）。若老师要求“所有含价导出都审批”，把 Nacos `system-service.yaml` 中 `audit.export.approve-all-price` 改为 `true` 即可。 |
| **Q5** | 本校毕业要求二级指标编号模板？ | ⏳ **仍待确认（默认方案已就绪）** | 先按工程教育认证 **12 条通用毕业要求** 映射（见 `docs/02-需求文档.md` 第 10 章），拿到学校模板后全局替换编号列即可。 |
| **Q6** | 是否需要外网/手机真机访问？ | ✅ **已确认** | **不需要**。所有服务跑本机，Python ML 只绑定 `127.0.0.1:8000`；导出文件存本机固定目录 `D:/supply-chain-data/exports/`，不买云服务器、不配内网穿透、不引 MinIO。 |

### 2.2 六条关键假设（H1~H6，详见 `docs/00-关键假设与待确认项.md`）

| 编号 | 一句话假设 | 通俗解释 |
|---|---|---|
| **H1 规模与部署** | 单机/单内网服务器部署，≤500 种物料、≤20 家供应商；MySQL 一个容器但分 **4 个独立 database**（`db_system`、`db_demand`、`db_procurement`、`db_inventory`） | 微服务看的是“独立进程 + 独立库 + 不跨库直连”，不要求买 4 台物理机 |
| **H2 人力与周期** | 1 人新手开发，基准 **16~18 周**（若学校死卡 16 周，压缩 S01 审批和 C 类选做、ML 聚焦 LightGBM vs WMA 对比即可按期） | 微服务和 ML 比单体多花约 2 周联调时间，排期诚实不注水 |
| **H3 运行环境** | Java 微服务统一用 **JDK 17**（本机虽装有 JDK 24，但 Nacos 2.3.2 / RocketMQ 在 JDK 17 最稳，IDEA 可直接下载 Temurin 17 共存）；Docker 跑 4 个中间件容器；Python 用 `.venv` 跑 ML | Docker 只跑难装的中间件，自己写的代码在 IDEA/终端里跑方便打断点 |
| **H4 技术基线** | Spring Boot 3.2.4 全家桶精确版本对齐；MyBatis-Plus 用 `mybatis-plus-spring-boot3-starter`；Nacos 配置用 `spring.config.import`（**不用 `bootstrap.yml`**） | 版本全部按官方兼容表核实，避开 Spring Boot 3 新手最常踩的依赖坑 |
| **H5 数据与 ML** | 合成数据带“趋势 + 季节波动 + 促销脉冲 + 噪声”（种子固定可复现）；7 维特征（lag1/2/3、滚动均值、月份 sin/cos、趋势序号）；滚动样本外回测 MAE/RMSE/WAPE | 纯随机数测不出模型好坏；数据生成规则和模型短板如实写进论文，遵守学术诚信 |
| **H6 跨服务一致性** | **不引 Seata**：本地事务写业务表 + 本库 `mq_outbox`（Outbox 模式）→ RocketMQ 投递 → 消费端在同一本地事务写 `mq_consume_log`（联合唯一键 `(event_id, consumer_group)`）+ 更新业务表；跨库只做逻辑外键 | 用最终一致性解决“下单扣申请额度”“签收入库”跨库问题，且能扛住 Broker 宕机演练 |

### 2.3 在强制微服务下依然“不做”的事（答辩讲取舍的加分项）
- **不引 Seata**（分布式事务）：改用本地事务 + Outbox + 幂等 + `quota_fail` 补偿消息；且刻意把“采购订单—ASN 发货—到货签收”放在**同一个 `procurement-service` 同一个库**，让防超发（`40920`）、防超收（`40921`）和订单进度更新仍是普通本地事务。
- **不单独搭 Config Server / Eureka**：Nacos 一个容器同时管注册发现和配置。
- **不引 Redis**：防负库存、防超量用数据库**条件 UPDATE**（`WHERE stock >= qty`）原子兜底；物料字典用 **Caffeine 本地缓存**。
- **不引 K8s、不把 Java 打进 Docker、不搭 ELK / SkyWalking / Sentinel 控制台**：Java 在 IDEA 直接 Run；链路追踪用 `traceId` 请求头/MQ 透传 + 日志检索即可。
- **不堆深度学习全家桶（LSTM/Transformer）**：月度样本只有二三十个点，小样本用梯度提升树 **LightGBM** 训练快、可解释（能出特征重要性）；LSTM 仅列为 Could have（C01）离线拓展。

---

## 三、最终汇总交付清单（六大交付物 + 配套工程）

### 3.1 六大核心交付物

| 序号 | 交付物 | 文件位置 | 打开方式与内容摘要 |
|---|---|---|---|
| 1 | **《需求文档》** | `docs/02-需求文档.md` | 角色权限矩阵、“M-1001 铝合金外壳”数字推演、状态机与 Mermaid 图、全部 `BR-xxx` 业务规则（含 `BR-FCT-01~07` ML 规则、`BR-PO-02` 跨服务核销、`BR-RCV-03` 异步入库）、RocketMQ 消息规范、伦理与包容性、12 条毕业要求映射、16~18 周排期（含 16 周压缩方案） |
| 2 | **需求分析表**（MoSCoW） | `docs/01-需求分析表.md`<br>`docs/需求分析表.csv` | 共 **26 项**：Must **15**（M01~M15）、Should **7**（S01~S07）、Could **4**（C01~C04），编号与 V1 完全兼容。CSV 为 UTF-8 BOM，Excel 双击不乱码；内容已同步为微服务、RocketMQ 与机器学习口径 |
| 3 | **HTML 原型图** | `prototype/index.html`（交互原型）<br>`prototype/screenshots/`（**16 张**静态 PNG）<br>`prototype/原型说明.md` | 单文件零依赖，Chrome/Edge 直接打开。覆盖 **20 个页面**、6 种演示身份、三级价格脱敏、供应商隔离、不可自审、防超发/超收/负库存、**LightGBM/Holt-Winters/SMA/WMA 四模型对比与 ML 宕机降级模拟**、**RocketMQ 停 Broker 异步入库延迟恢复与跨服务下单异步核销/`quota_fail` 补偿模拟**、接口 JSON 抓包弹窗。已通过无头浏览器 **24/24 项自动化断言测试** |
| 4 | **架构说明** | `docs/03-架构说明.md`<br>配图：`docs/diagrams/architecture-microservices.svg`、`.png` | 14 章：官方核准版本矩阵与 `pom.xml` BOM、服务拆分取舍（为什么 4 个业务微服务而不是 7 个）、四层解耦纪律、Nacos `application.yml` 完整模板与热更新、Gateway 路由顺序与 `AuthGlobalFilter` 完整代码、OpenFeign Token 透传、RocketMQ Topic+Tag/延迟级别/顺序消息与幂等 Java 代码、`quota_fail` 补偿、ML 设计与实测分析、五道安全防线、保姆级启动步骤、S04~S07 实验与答辩问答 |
| 5 | **E-R 图 + 数据库设计** | **Draw.io**：`database/er-diagram.drawio`<br>**PowerDesigner 导入**：`database/schema.sql`（一键 4 库）及 4 个单库脚本 `database/schema-db_*.sql`<br>**交互预览**：`database/E-R图预览.html`<br>**高清图**：`database/er-diagram.svg`、`database/er-diagram-full.png`<br>**数据字典**：`docs/04-数据库设计.md` | **按微服务分 4 库**：`db_system`（7 表）、`db_demand`（6 表）、`db_procurement`（8 表）、`db_inventory`（5 表），合计 **26 张物理表**（18 张业务/审计表 + 4 套 `mq_outbox`/`mq_consume_log` 共 8 张）。<br>共 **32 个跨表引用 = 14 条同库物理外键（FK，实线）+ 18 条跨库逻辑外键（LFK，橙色虚线，只建普通索引绝不建 `FOREIGN KEY`）**。<br>① Draw.io 直接打开 `.drawio` 编辑；② PowerDesigner → Reverse Engineer Database → Using script files，**按服务分别导入 4 个单库脚本** `schema-db_xxx.sql` 最干净（每服务生成一个独立 PDM，不会把跨库逻辑外键误生成物理外键；也可直接导 `schema.sql` 看全局）；③ 快速看图双击 `E-R图预览.html` 或看 `er-diagram-full.png` |
| 6 | **接口文档** | `docs/05-接口文档.md` | **对外 URL 与 V1 95% 不变，统一走网关 `http://localhost:8080/api`**。共 15 章：通用约定、**17 个错误码**（新增微服务离线 `50301`、网关超时 `50401`，并区分 ML 降级 200）、接口速查表 + **Gateway 路由对照表**、各业务模块接口参数与 JSON、第 7 章全新四模型预测与 ML 降级返回示例、异步下单/取消/异步入库返回说明、RocketMQ 监控接口、Axios 与 Controller 代码骨架；**第 15 章专门定义内部 `/internal/**` Feign 接口、RocketMQ 6 个 Topic/Tag/消费组信封契约、Python `/predict` 与 `/train` 真实请求/响应契约**。全文 **86 段 JSON 全部通过语法解析** |

### 3.2 新增的可运行配套工程与运维文件（本轮 V2 新增）

| 位置 | 里面有什么 | 怎么用 |
|---|---|---|
| `deploy/docker-compose.yml` | MySQL 8（`sc-mysql8`，开 binlog 支持 S06 时间点恢复，首启自动挂载 `database/schema.sql` 建 4 库 26 表）、Nacos 2.3.2（`sc-nacos`，`8848` + gRPC `9848`）、RocketMQ 4.9.6 NameServer（`sc-rmq-namesrv`）与 Broker（`sc-rmq-broker`） | 启动 Docker Desktop 后在 `deploy/` 下执行 `docker compose up -d`。已为 Nacos 和 RocketMQ 设置小内存 JVM 参数（`-Xmx512m` 等），16GB 内存电脑轻松带动 |
| `deploy/rocketmq/broker.conf` | Broker 配置（`brokerIP1 = 127.0.0.1`、自动建 Topic/消费组） | 已挂载进 Broker 容器；改动后需 `docker compose restart rmqbroker` |
| `deploy/nacos/*.yaml` | 5 份 Nacos 配置：`gateway-service.yaml`（路由，`/api/portal/materials` 顺序已排在 `/api/portal/**` 前）、`system-service.yaml`、`demand-service.yaml`（Resilience4j `mlForecastClient` 5s 超时/熔断参数）、`procurement-service.yaml`（延迟级别开关）、`inventory-service.yaml`（预警触发策略开关） | 在 Nacos 控制台 `http://localhost:8848/nacos` 新建配置：Data ID 填文件名（含 `.yaml`）、Group 填 `DEFAULT_GROUP`、格式选 `YAML`，粘贴发布 |
| `forecast-service/` | **已经写好并跑通的 Python 机器学习微服务**：`model.py`（LightGBM + Holt-Winters + SMA/WMA 训练、7 维无泄漏特征、Walk-forward 回测、WAPE/MAE/RMSE、特征重要性、模型缓存）、`main.py`（FastAPI：`/health`、`/predict`、`/train`，内部密钥校验）、`synthetic_data.py`（固定种子合成数据）、`test_local.py`（本地自测脚本）、`data/synthetic_demand.csv`、`experiment_report.json`（本机实测实验报告） | 本机 `.venv` 已建好并装齐依赖，直接进目录运行 `.venv\Scripts\python.exe -m uvicorn main:app --host 127.0.0.1 --port 8000` 即可启动；运行 `.venv\Scripts\python.exe test_local.py` 可复现实验指标 |
| `tools/db_spec.py` + `tools/build_db_artifacts.py` | 数据库结构**唯一数据源**与生成脚本（微服务分库版） | 以后想改字段只改 `tools/db_spec.py`，再执行 `python tools/build_db_artifacts.py`，会自动重新生成 `schema.sql`、4 个单库 SQL、Draw.io、SVG、交互预览页和 `docs/04-数据库设计.md`，并自动校验 FK 数量、表卡片重叠与 XML 合法性 |

### 3.3 历史归档文件说明（避免新老版本看混）

`docs/archive/` 和 `docs/diagrams/architecture-simple.*` 是**历史对照材料，不要作为本次编码依据**：
- `docs/archive/历史选题分析与原方案归档（微服务版-仅供参考）.md`（配 `docs/diagrams/diagram-1.html`、`diagram-2.html`、`diagram-3.html`）：项目最初从分享链接恢复的早期重型微服务设想（黑块问题已修复）。它的中间件堆砌比当前方案多，我们吸收其微服务与 RocketMQ 骨架、砍掉了过度设计部分形成当前 V2。
- `docs/archive/架构说明-单体简化版归档（V1-已被微服务版替代）.md`、`docs/archive/需求文档-单体简化版归档（V1-已被微服务版替代）.md`、`docs/diagrams/architecture-simple.svg`、`docs/diagrams/architecture-simple.png`：用户确认 Q1/Q2 之前的“Spring Boot 单体 + RabbitMQ”过渡方案。**确认强制 Spring Cloud 和 RocketMQ 后已全部被当前 V2 取代**，仅保留备查。

---

## 四、推荐学习与阅读顺序（新手 4 步走）

```text
第 0 步（半小时）明确已确认结论与剩余待确认项
  docs/00-关键假设与待确认项.md → 知道 Q1/Q2/Q3/Q6 已拍板、Q4/Q5 暂用默认方案

第 1 步（需求阶段）搞懂“谁用、干什么、先做啥后做啥”
  docs/01-需求分析表.md → docs/02-需求文档.md（先读 1~5 章推演，再读第 6 章 BR 规则）
        ↓  26 个需求编号 M01~M15 / S01~S07 / C01~C04 作为全项目追溯主键

第 2 步（原型阶段）把需求变成看得见的页面
  双击 prototype/index.html（按 prototype/原型说明.md 的剧本点一遍）
  → 参照 16 张静态截图确认页面布局 → 此时一行后端代码都不用写

第 3 步（技术设计）确定版本、库表、服务边界、接口与 MQ 契约
  docs/03-架构说明.md（定技术栈版本、四层解耦、Nacos/Gateway/Feign/RocketMQ 用法）
  → docs/04-数据库设计.md + database/E-R图预览.html（搞懂 4 库、14 物理 FK 与 18 逻辑 LFK）
  → docs/05-接口文档.md（第 1~14 章写 Controller 与前端联调，第 15 章写 Feign 与 MQ 监听器）

第 4 步（编码与毕设举证）照着骨架写代码、按清单收证据
  在 IDEA 建聚合父工程（gateway + system + demand + procurement + inventory + common）
  → Docker 起 4 个中间件 → 发布 5 份 Nacos yaml → 启 Python ML(:8000) → 启 5 个 Java 服务
  → 按 02 的第 8~11 章与 03 的第 13 章做压测(S04)、故障(S05)、备份恢复(S06)、能耗(S07)实验
```

---

## 五、真实系统从零启动顺序（摘要；详细排错见 `docs/03-架构说明.md` 第 12 章）

> 内存预算：Docker 中间件约 1.5~2.5GB + 5 个 Java 进程（每个设 `-Xms128m -Xmx512m`）约 1.8GB + Python ML 约 0.2GB ≈ **5~6GB**，16GB 内存电脑可全开。8GB 内存电脑可分步启动（先不启 `procurement` 也能演示需求与预测）。

1. **启动中间件**：打开 Docker Desktop → 在 `deploy/` 执行 `docker compose up -d` → 确认 `sc-mysql8`、`sc-nacos`、`sc-rmq-namesrv`、`sc-rmq-broker` 四个容器运行正常，RocketMQ 日志（`docker logs sc-rmq-broker`）出现 `boot success`。
2. **检查 4 个数据库**：首次启动 MySQL 会自动执行挂载的 `database/schema.sql` 建好 4 库 26 表；若 MySQL 数据卷之前已存在（Docker 不会重跑 init 脚本），手动执行一次：
   `docker exec -i sc-mysql8 mysql -uroot -proot123456 < database/schema.sql`（脚本用 `CREATE ... IF NOT EXISTS`，不会清空已有数据）。
3. **发布 Nacos 配置**：浏览器打开 `http://localhost:8848/nacos`（本机已关鉴权通常免登录直接进入，若弹窗输入 `nacos`/`nacos`）→ 按 `deploy/nacos/` 的 5 个文件名作为 Data ID、`DEFAULT_GROUP`、格式 `YAML` 依次发布。
4. **启动 Python ML 微服务**：在 `forecast-service/` 下运行：
   `.venv\Scripts\python.exe -m uvicorn main:app --host 127.0.0.1 --port 8000`
   浏览器访问 `http://127.0.0.1:8000/health` 返回 `"status": "UP"` 即成功。
5. **在 IDEA 启动 5 个 Java 服务（SDK 统一选 17）**：打开聚合父工程 `pom.xml` → Maven `clean install -DskipTests`（先把 `common` 装进本地仓库）→ 依次启动 `SystemApplication`(:8081) → `DemandApplication`(:8082)、`ProcurementApplication`(:8083)、`InventoryApplication`(:8084) → 最后启动 `GatewayApplication`(:8080)。在 Nacos【服务列表】应看到 5 个服务名全部在线。
6. **前端联调**：正式 Vue 工程在 `vite.config.js` 配 `/api → http://localhost:8080` 代理（配置片段见 `03` 第 12 章）；所有请求只发网关 8080。

---

## 六、10 步跨微服务演示小抄（开题/中期/毕设答辩都能用）

> 前 1~7 步可先用纯前端 `prototype/index.html` 预演（按 Ctrl+F5 强刷最新版）；接好真后端后在 Vue 前端或接口测试工具（Apifox/Postman 打 `http://localhost:8080/api`）上演示。

1. **机器学习预测与可解释性（M12）**：计划员登录 → 打开【需求预测】→ 看 LightGBM / Holt-Winters / SMA / WMA 四模型 WAPE 对比卡片、推荐徽章与 LightGBM 特征重要性 Top5（如 `month_cos` 月份季节特征占比最高）→ 点【采纳为申请草稿】生成 `DRAFT`（绝不自动审批，Human-in-the-loop）。
2. **职责分离“不可自审”（M04）**：张伟（计划员）提交自己建的申请 → 自己点【评审】→ 返回 **HTTP 409 / `40901`**；切换到刘芳（另一计划员）→ 评审通过成功。
3. **跨服务下单与异步核销额度（M07 / M15）**：切到采购员李娜 → 待下单申请池选一条 `APPROVED` 明细核价下单 → `procurement-service` 本地事务建 `PENDING_CONFIRM` 订单并写 Outbox，接口返回 `quotaSyncMode: "ASYNC_MQ"` → 1 秒内 `demand-service`（消费组 `CG_DEMAND_QUOTA`）消费 `SC_PO_EVENT:created`，申请明细 `ordered_qty` 自动累加、全部下完自动转 `ORDERED`。
4. **并发超额 `quota_fail` 补偿演示（微服务亮点）**：在原型 MQ 演示台暂停 RocketMQ（或压测脚本并发发两笔同明细超剩余额度订单）→ 恢复后先到先得，后到的订单额度扣减失败不无限重试，而是发 `SC_PO_EVENT:quota_fail` → `procurement-service`（`CG_PROCURE_COMP`）自动把未确认订单取消并写明补偿原因。在原型里这个流程可完整点出来且已被自动化测试验证。
5. **供应商确认、交期异议与防超发（M08）**：供应商A 确认交期或提交交期异议 → 采购员处理异议（`SC_PO_EVENT:negotiated` 触发预警重算）→ 供应商确认后在【发货通知管理】新建 ASN 故意超额发货 → **40920 超发拦截**。
6. **供应商数据隔离与三级价格脱敏（M02 / M13）**：供应商A 访问供应商B 的订单详情 → 展示 **403 无权限页 + `40301` + 审计日志**，抓包 JSON 中无 `refPrice`、无内部 `opinion`；同一订单详情接口，采购员看到 `"unitPrice":"118.00"`，计划员看到 `"unitPrice":"***", masked:true`（后端脱敏，不是页面打码）。
7. **验收防超收与防负库存（M09 / M10）**：采购员签收送货单（实收超剩余量触发 **40921**），签收成功后接口返回 `stockSyncMode: "ASYNC_MQ"`，库存服务消费 `SC_STOCK_EVENT:inbound` 异步入库并自动关闭已补足缺料预警；计划员做超额领料出库触发 **40910 防负库存**；同一 `requestId` 重复签收触发 **40903 幂等拦截**。
8. **王牌故障演练①：RocketMQ Broker 宕机不丢业务（S05）**：执行 `docker stop sc-rmq-broker`（原型中点【模拟 RocketMQ Broker 宕机】）→ 做一笔到货签收 → 签收本地事务**照常成功**、订单进度推进，但 `GET /api/inventory` 显示**库存暂未增加**，`mq_outbox` 出现 `NEW` 积压 → `docker start sc-rmq-broker` 恢复 → Relay 每 2 秒补发，库存自动补齐、预警自动重算。再点【模拟重复投递】可见第二条被 `(event_id, consumer_group)` 幂等拦截。
9. **王牌故障演练②：ML 预测微服务宕机降级（S05 / BR-FCT-06）**：`Ctrl+C` 停掉 Python uvicorn 进程（原型点预测页【模拟 ML 服务故障】）→ 刷新预测页 → 接口仍返回 **HTTP 200** 但 `degraded: true, mlAvailable: false`，页面弹出 Resilience4j 降级提示并展示本地 SMA/WMA 建议（约 5 秒超时触发，连续失败后熔断器打开快速失败）→ 重新启动 uvicorn，过 15 秒半开窗口后自动恢复 LightGBM。
10. **敏感导出审批、审计与配置热更新（S01 / Q4）**：普通导出直接下载 Excel 并记 SHA-256 与操作日志；触发 S01 条件或把 Nacos `audit.export.approve-all-price` 改 `true` 后导出进入 `PENDING` → 管理员在【系统审计】批准后才能下载（越权下载别人文件触发 `40302`）。在 Nacos 把 `procurement-service.yaml` 的 `purchase.confirm-remind-delay-level` 从 `16` 改成 `3`（30 分钟→10 秒），**不重启 Java 服务**即可现场演示 RocketMQ 延迟消息自动催办（S02）。

---

## 七、跨文档一致性保障（已做脚本自动校验）

- **唯一追溯链**：需求编号（`M01`~`M15` / `S01`~`S07` / `C01`~`C04`）↔ 业务规则 `BR-xxx` ↔ 原型页面与按钮 ↔ 接口路径与返回码 ↔ 4 个数据库的表与字段。
- **数据库同源生成**：`tools/db_spec.py` 一键生成全部 SQL 与 ER 产物，脚本自动断言：`26` 张物理表、`32` 条关系（`14` 条同库物理 `FOREIGN KEY` + `18` 条跨库逻辑外键普通索引）、Draw.io XML 含 `26` 个 table 节点与 `32` 条边且无卡片重叠。ER 图与微服务架构图均已用无头 Chrome 实际渲染并人工目视检查。
- **接口文档质量**：`05-接口文档.md` 的 **86 段 JSON 示例全部 `json.loads` 通过**；原型中出现的业务错误码在接口文档中 **100% 有定义**；`05` 第 15 章 Python 契约直接取自本机真实调用 `predict()`/`train()` 的输出。
- **原型实测**：`prototype/index.html` 脚本通过 `node --check` 语法校验，并通过无头 Chrome DevTools Protocol **24/24 项端到端断言**（覆盖 ML 在线/降级/恢复、Broker 停机异步入库积压与恢复补齐、幂等防重、异步下单核销与取消回退、并发超额 `quota_fail` 补偿自动取消、Topic+Tag 过滤防误投递、`40910` 与 `40301` 越权拦截，且全程 0 未捕获 JS 异常）。
- **配置与容器一致性**：`deploy/docker-compose.yml` 与 `deploy/nacos/*.yaml` 全部通过 `yaml.safe_load` 解析；JWT 密钥键统一为 `security.jwt.secret`；容器名 `sc-rmq-broker` 等与文档、原型演示文案完全一致；Resilience4j 熔断配置显式设置 `minimum-number-of-calls: 10` 确保小流量演示时熔断真实生效。
- **链接有效性**：全部 Markdown 相对链接与 `README.md` 引用的文件路径已做存在性校验（含 `docs/archive/` 归档文件的相对路径）。

---

## 八、机器学习本机实测结果速览（数据真实可复现，来自 `forecast-service/experiment_report.json`）

测试集由 `synthetic_data.py` 按固定随机种子生成 5 种物料各 30 个月带趋势/季节性/促销脉冲的月度领料消耗数据；所有模型统一做**滚动样本外回测（Walk-forward）**（预测第 `t` 个月只用 `values[:t]` 训练，严防数据泄漏），指标看 **WAPE**（避免零需求时 MAPE 除零）：

| 物料 | LightGBM WAPE | Holt-Winters WAPE | SMA WAPE | WMA WAPE | 本物料误差最小模型 |
|---|---|---|---|---|---|
| M-1001 铝合金外壳 | **9.04%** | 12.33% | 10.05% | 10.68% | LIGHTGBM |
| M-1002 精密轴承 6204 | 9.87% | **9.62%** | 11.46% | 12.14% | HOLT_WINTERS |
| M-1003 伺服电机驱动器 | 11.99% | **7.79%** | 11.76% | 10.23% | HOLT_WINTERS |
| M-1004 不锈钢内六角螺丝 M6 | **7.72%** | 7.95% | 10.62% | 10.80% | LIGHTGBM |
| M-1005 绝缘PCB基板 | **10.93%** | 18.44% | 18.29% | 18.30% | LIGHTGBM |
| **五种物料平均 WAPE** | **9.91%** | **11.23%** | **12.44%** | **12.43%** | LightGBM 平均最优（5 种中胜 3 种） |

**这组数据在论文里怎么写才高级（学术诚信加分点）**：
1. 如实写：**LightGBM 平均 WAPE 最低（9.91%），优于三种基线，但不是在每种物料上都赢**——M-1002 和 M-1003 上 Holt-Winters 误差更小（尤其是强季节规律、促销较少的物料）。这正是系统保留“四模型对比 + 按物料推荐最优模型（`recommendedModel`）”而不是死板只用 LightGBM 的科学依据！
2. 附特征重要性证据：M-1001 的 LightGBM 最重要特征是 `month_cos`（57.98%，季节周期项）与 `lag_1`（16.31%，上月消耗惯性），说明模型确实学到了人为设定的季节与惯性规律，而不是瞎猜。
3. 小样本保护已验证：输入仅 5 个月历史时，LightGBM 自动返回 `available: false` 并给出 `fallbackReason`，不会强行拟合噪声。
