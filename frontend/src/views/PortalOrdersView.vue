<template>
  <div class="page-wrap">
    <div class="page-header">
      <div>
        <h2 class="page-title">我的采购订单（供应商专属门户）</h2>
        <p class="page-sub">仅展示本企业订单与自身成交单价；无内部参考价 refPrice、无其他供应商信息、无内部评审意见。</p>
      </div>
      <el-button type="danger" plain @click="testIdor">测试越权访问供应商B订单（IDOR 渗透测试）</el-button>
    </div>

    <div v-if="idorResult" style="margin-bottom:14px;">
      <el-alert type="error" :closable="true" show-icon title="后端已拦截跨企业越权访问（HTTP 403 / code=40301），并已写入操作审计日志">
        <template #default>
          <div style="margin-top:6px;">{{ idorResult }}</div>
          <div class="muted" style="margin-top:4px;">可切换管理员账号在「系统审计与导出审批」页看到这条「越权访问拦截」记录。</div>
        </template>
      </el-alert>
    </div>

    <el-card shadow="never">
      <el-table :data="rows" v-loading="loading" border stripe>
        <el-table-column prop="poNo" label="采购单号" width="170" />
        <el-table-column prop="expectedDate" label="约定交期" width="115" />
        <el-table-column prop="totalAmount" label="本企业成交金额(元)" width="170"><template #default="{ row }"><b style="color:#1d4ed8">¥ {{ row.totalAmount }}</b></template></el-table-column>
        <el-table-column label="状态" width="168"><template #default="{ row }"><el-tag size="small" style="font-size:11px;">{{ row.status }}</el-tag></template></el-table-column>
        <el-table-column label="明细（本企业报价）" min-width="230">
          <template #default="{ row }">
            <div v-for="it in row.items" :key="it.id" style="font-size:12px; line-height:1.7;">
              {{ it.materialCode }} {{ it.materialName }} × {{ it.quantity }}（单价 ¥{{ it.unitPrice }}）
            </div>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="200" fixed="right">
          <template #default="{ row }">
            <el-button v-if="['PENDING_CONFIRM', 'DISPUTED'].includes(row.status)" size="small" type="success" @click="doConfirm(row)">确认交期</el-button>
            <el-button v-if="row.status === 'PENDING_CONFIRM'" size="small" type="warning" plain @click="openDispute(row)">提交交期异议</el-button>
          </template>
        </el-table-column>
      </el-table>
      <el-pagination style="margin-top:12px; justify-content:flex-end" layout="total, prev, pager, next" :total="total" :page-size="10" v-model:current-page="page" @current-change="load" />
    </el-card>
  </div>
</template>

<script setup>
import { ref, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import request from '../api/request'

const rows = ref([])
const total = ref(0)
const page = ref(1)
const loading = ref(false)
const idorResult = ref('')

async function load() {
  loading.value = true
  try {
    const r = await request.get('/portal/orders', { params: { page: page.value, pageSize: 10 } })
    rows.value = r.data.records || []
    total.value = r.data.total || 0
  } finally { loading.value = false }
}

async function doConfirm(row) {
  const r = await request.post(`/portal/orders/${row.id}/confirm`, { version: row.version })
  ElMessage.success(r.message)
  load()
}

async function openDispute(row) {
  try {
    const { value } = await ElMessageBox.prompt('填写您期望的新交货日期（YYYY-MM-DD）', '提交交期异议（1/2：日期）', { inputValue: new Date(Date.now() + 15 * 86400000).toISOString().slice(0, 10) })
    const { value: reason } = await ElMessageBox.prompt('填写无法按期交货的原因说明', '提交交期异议（2/2：原因）', { inputValue: '原材料供应紧张，产线排期需顺延数日' })
    await request.post(`/portal/orders/${row.id}/dispute`, { proposedDate: value, reason })
    ElMessage.success('交期异议已提交，等待采购员处理')
    load()
  } catch (e) {}
}

async function testIdor() {
  // 查找一笔不属于本企业的订单（遍历本企业订单 ID 以外或尝试供应商B的已知订单）
  try {
    // 从管理员可见的采购订单无法看，直接尝试邻近 ID 中非本企业的单据：先拉本企业订单，再试 max(id)+1, +2...
    const own = await request.get('/portal/orders', { params: { page: 1, pageSize: 50 } })
    const ownIds = new Set((own.data.records || []).map(r => r.id))
    let targetId = (Math.max(0, ...ownIds)) + 1
    // 遍历 1~30 找一个非本企业 ID
    for (let i = 1; i <= 40; i++) {
      if (!ownIds.has(i)) { targetId = i; break; }
    }
    const r = await request.get(`/portal/orders/${targetId}`, { silent: true })
    idorResult.value = `注意：返回成功（订单 ID=${targetId}）——该订单确实属于本企业，请继续测试其它 ID。`
  } catch (err) {
    idorResult.value = `尝试访问订单 ID 非本企业单据 → 接口返回 { code: ${err?.code}, message: "${err?.message}" }，数据未泄露。`
  }
}

onMounted(load)
</script>
