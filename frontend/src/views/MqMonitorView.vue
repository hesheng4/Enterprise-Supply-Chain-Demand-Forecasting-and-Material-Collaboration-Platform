<template>
  <div class="page-wrap">
    <div class="page-header">
      <div>
        <h2 class="page-title">RocketMQ 跨微服务同步与可靠性监控台</h2>
        <p class="page-sub">数据由 system-service 聚合 4 个业务库各自的 mq_outbox / mq_consume_log（经内部 OpenFeign 拉取），每 5 秒自动刷新。</p>
      </div>
      <div class="toolbar" style="margin:0;">
        <el-switch v-model="autoRefresh" active-text="5秒自动刷新" style="margin-right:10px" />
        <el-button type="primary" plain @click="load">立即刷新</el-button>
      </div>
    </div>

    <div class="card-grid">
      <div class="stat-card">
        <div class="stat-label">RocketMQ Broker 状态（127.0.0.1:10911）</div>
        <div class="stat-value" :style="{ color: data.brokerStatus === 'UP' ? '#16a34a' : '#dc2626', fontSize: '26px' }">
          {{ data.brokerStatus === 'UP' ? '● 在线 UP' : '▲ 离线 DOWN' }}
        </div>
        <div class="stat-label">NameServer {{ data.nameServer }} ｜ v{{ data.brokerVersion }}</div>
      </div>
      <div class="stat-card">
        <div class="stat-label">全库 Outbox 待投递（NEW）</div>
        <div class="stat-value" :style="{ color: (data.outboxStats?.NEW || 0) > 0 ? '#d97706' : '#2563eb' }">{{ data.outboxStats?.NEW ?? 0 }}</div>
        <div class="stat-label">各服务 Relay 每 2 秒自动补发</div>
      </div>
      <div class="stat-card">
        <div class="stat-label">已投递成功（SENT）</div>
        <div class="stat-value" style="color:#16a34a">{{ data.outboxStats?.SENT ?? 0 }}</div>
        <div class="stat-label">失败/重试中（FAIL）：{{ data.outboxStats?.FAIL ?? 0 }}</div>
      </div>
    </div>

    <el-card shadow="never" style="margin-bottom:14px;">
      <template #header><b>现场演示操作（调用真实后端 RocketMQ 发送消息）</b></template>
      <div style="display:flex; flex-wrap:wrap; gap:10px; align-items:center;">
        <el-button type="warning" @click="inject('DUPLICATE')">注入重复消息（测消费幂等）</el-button>
        <el-button type="warning" plain @click="inject('OUT_OF_ORDER')">注入乱序/迟到消息（测业务幂等键）</el-button>
        <span class="muted">选择一个最近的 Outbox 行，右侧可单行手动重投或参考它注入测试消息：</span>
        <el-input-number v-model="targetOutboxId" :min="1" size="small" style="width:130px" placeholder="Outbox ID" />
        <el-button size="small" type="primary" plain @click="manualRedeliver">手动重投该 ID</el-button>
      </div>
      <div v-if="demoMsg" style="margin-top:10px; font-size:13px; color:#1d4ed8;">{{ demoMsg }}</div>
      <el-collapse style="margin-top:12px;">
        <el-collapse-item title="王牌跨服务故障演练步骤（Broker 宕机异步入库积压与恢复追平）" name="1">
          <ol style="line-height:1.9; margin:6px 0 6px 18px; font-size:13px;">
            <li>打开终端模拟 Broker 宕机：杀掉 RocketMQ Broker 的 Java 进程（任务管理器找到 10911 端口对应的 java.exe 结束；Docker 环境则为 <code>docker stop sc-rmq-broker</code>）。</li>
            <li>切到「李娜（采购员）」→「交付跟踪与签收」→ 对一张在途 ASN 做签收。观察返回成功（本地事务已提交）但 <b>stockSyncMode=ASYNC_MQ</b>，库存暂未入账。</li>
            <li>回到本页面点「立即刷新」→ 看到 <b>待投递 NEW 数量增加</b>，Outbox 里出现 <code>SC_STOCK_EVENT:inbound</code> 积压行。</li>
            <li>重新启动 Broker → 2 秒内 Outbox Relay 自动补发 → 再查「库存台账」可见库存自动加上、OPEN 预警自动关闭，NEW 积压清零！</li>
          </ol>
        </el-collapse-item>
      </el-collapse>
    </el-card>

    <el-card shadow="never" style="margin-bottom:14px;">
      <template #header><b>Topic 与核心消费者组（Tag 过滤契约）</b></template>
      <div style="margin-bottom:10px;">
        <el-tag v-for="t in data.topics || []" :key="t" style="margin:3px 5px 3px 0;" type="warning" effect="plain">{{ t }}</el-tag>
      </div>
      <el-table :data="data.consumerGroups || []" size="small" border>
        <el-table-column prop="group" label="消费者组 consumerGroup" width="200"><template #default="{ row }"><b class="mono">{{ row.group }}</b></template></el-table-column>
        <el-table-column prop="service" label="所属微服务" width="170" />
        <el-table-column prop="topic" label="订阅 Topic" width="170" />
        <el-table-column prop="tagFilter" label="Tag selectorExpression" min-width="200"><template #default="{ row }"><span class="mono">{{ row.tagFilter }}</span></template></el-table-column>
      </el-table>
    </el-card>

    <el-row :gutter="14">
      <el-col :span="13">
        <el-card shadow="never">
          <template #header><b>各微服务 mq_outbox 最近记录（4 库合并）</b></template>
          <el-table :data="data.recentOutbox || []" size="small" border stripe>
            <el-table-column prop="id" label="ID" width="65" />
            <el-table-column prop="sourceService" label="来源服务" width="125" />
            <el-table-column prop="routingKey" label="TOPIC:TAG" min-width="185"><template #default="{ row }"><span class="mono" style="font-size:11px">{{ row.routingKey }}</span></template></el-table-column>
            <el-table-column label="状态" width="85">
              <template #default="{ row }"><el-tag size="small" :type="row.status === 'SENT' ? 'success' : 'warning'">{{ row.status }}</el-tag></template>
            </el-table-column>
          </el-table>
        </el-card>
      </el-col>
      <el-col :span="11">
        <el-card shadow="never">
          <template #header><b>mq_consume_log 幂等消费记录</b></template>
          <el-table :data="data.recentConsumeLogs || []" size="small" border stripe>
            <el-table-column prop="consumerGroup" label="消费组" width="155"><template #default="{ row }"><b style="font-size:12px">{{ row.consumerGroup }}</b></template></el-table-column>
            <el-table-column prop="sourceService" label="消费库" width="125" />
            <el-table-column prop="eventId" label="eventId(前10位)" min-width="120"><template #default="{ row }"><span class="mono">{{ String(row.eventId || '').slice(0, 10) }}…</span></template></el-table-column>
          </el-table>
        </el-card>
      </el-col>
    </el-row>
  </div>
</template>

<script setup>
import { ref, onMounted, onUnmounted, watch } from 'vue'
import { ElMessage } from 'element-plus'
import request from '../api/request'

const data = ref({})
const autoRefresh = ref(true)
const targetOutboxId = ref(null)
const demoMsg = ref('')
let timer = null

async function load() {
  try {
    const r = await request.get('/demo/mq-status', { silent: true })
    data.value = r.data
    if (!targetOutboxId.value && data.value.recentOutbox?.length) {
      const procRow = data.value.recentOutbox.find(x => x.sourceService === 'procurement-service' && x.status === 'SENT') || data.value.recentOutbox[0]
      targetOutboxId.value = procRow?.id
    }
  } catch (e) {}
}

function defaultSource() {
  const row = (data.value.recentOutbox || []).find(x => x.id === targetOutboxId.value)
  const svc = row?.sourceService || 'procurement-service'
  if (svc.includes('procurement')) return 'procurement'
  if (svc.includes('demand')) return 'demand'
  if (svc.includes('inventory')) return 'inventory'
  return 'procurement'
}

async function manualRedeliver() {
  try {
    const r = await request.post(`/demo/mq/redeliver/${targetOutboxId.value}`, {}, { params: { sourceService: defaultSource() } })
    demoMsg.value = '手动重投返回：' + JSON.stringify(r.data)
    setTimeout(load, 1200)
  } catch (e) {}
}

async function inject(mode) {
  let useId = targetOutboxId.value
  if (mode === 'OUT_OF_ORDER') {
    // 自动优先选库存入库/变动类 Outbox 行以演示业务幂等键防重
    const stockRow = (data.value.recentOutbox || []).find(x => String(x.routingKey || '').includes(':inbound') || String(x.routingKey || '').includes(':changed'))
    if (stockRow) { useId = stockRow.id; targetOutboxId.value = useId }
  }
  if (!useId) { ElMessage.warning('请先选择一条 Outbox 记录 ID'); return }
  try {
    const row = (data.value.recentOutbox || []).find(x => x.id === useId)
    let svc = defaultSource()
    if (row && row.sourceService) svc = row.sourceService
    const r = await request.post('/demo/mq/inject', { mode, sourceOutboxId: useId, sourceService: svc })
    demoMsg.value = `注入结果：${r.message} → ${JSON.stringify(r.data)}`
    ElMessage.success('已注入测试消息，稍候刷新查看消费组幂等记录')
    setTimeout(load, 2000)
  } catch (e) {}
}

watch(autoRefresh, v => {
  if (v) timer = setInterval(load, 5000)
  else clearInterval(timer)
})

onMounted(() => {
  load()
  timer = setInterval(() => { if (autoRefresh.value) load() }, 5000)
})
onUnmounted(() => clearInterval(timer))
</script>
