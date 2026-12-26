<template>
  <div class="page-wrap">
    <div class="page-header">
      <div>
        <h2 class="page-title">待下单申请池（采购员）</h2>
        <p class="page-sub">展示状态为「已通过」且仍有剩余可下单量的申请明细；下单本地事务建单后通过 RocketMQ 异步核销申请下单量。</p>
      </div>
      <el-button type="primary" plain @click="load">刷新剩余额度</el-button>
    </div>

    <el-alert v-if="lastOrderTip" type="success" :closable="false" show-icon style="margin-bottom:14px" :title="lastOrderTip" />

    <el-card shadow="never">
      <el-table :data="rows" v-loading="loading" border stripe>
        <el-table-column prop="applyNo" label="来源申请单号" width="155" />
        <el-table-column prop="applicantName" label="申请人" width="100" />
        <el-table-column prop="expectedDate" label="期望到货" width="110" />
        <el-table-column label="物料" min-width="200">
          <template #default="{ row }">
            <b>{{ row.material.materialCode }}</b> {{ row.material.materialName }}
            <div class="muted">{{ row.material.spec }}</div>
          </template>
        </el-table-column>
        <el-table-column label="已批准 / 已下单 / 剩余" width="210">
          <template #default="{ row }">
            已批 <b>{{ row.material.quantity }}</b> ｜ 已下 {{ row.material.orderedQty }} ｜
            <span style="color:#2563eb; font-weight:700">剩 {{ row.material.remainQty }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="130" fixed="right">
          <template #default="{ row }">
            <el-button size="small" type="primary" @click="openOrder(row)">核价下单</el-button>
          </template>
        </el-table-column>
      </el-table>
      <el-empty v-if="!loading && !rows.length" description="当前没有待下单的已通过申请明细" />
    </el-card>

    <el-dialog v-model="dialog" title="核价并生成采购订单（协同下单）" width="560px">
      <template v-if="current">
        <el-descriptions :column="1" border style="margin-bottom:14px">
          <el-descriptions-item label="来源申请">{{ current.applyNo }}（申请人：{{ current.applicantName }}）</el-descriptions-item>
          <el-descriptions-item label="物料">{{ current.material.materialCode }} {{ current.material.materialName }}</el-descriptions-item>
          <el-descriptions-item label="剩余可下单额度">{{ current.material.remainQty }}</el-descriptions-item>
        </el-descriptions>
        <el-form label-width="120px">
          <el-form-item label="供货供应商">
            <el-select v-model="poForm.supplierId" style="width:100%">
              <el-option v-for="s in suppliers" :key="s.id" :label="`${s.supplierName}（${s.supplierCode}）`" :value="s.id" />
            </el-select>
          </el-form-item>
          <el-form-item label="本次订购数量">
            <el-input-number v-model="poForm.quantity" :min="1" :max="Number(current.material.remainQty)" style="width:200px" />
            <span class="muted" style="margin-left:8px">上限 {{ current.material.remainQty }}</span>
          </el-form-item>
          <el-form-item label="核定含税单价(元)">
            <el-input-number v-model="poForm.unitPrice" :min="0.01" :precision="2" style="width:200px" />
          </el-form-item>
          <el-form-item label="约定交货日期">
            <el-date-picker v-model="poForm.expectedDate" type="date" value-format="YYYY-MM-DD" />
          </el-form-item>
          <el-form-item label="确认时限(小时)"><el-input-number v-model="poForm.confirmDeadlineHours" :min="1" :max="168" /></el-form-item>
        </el-form>
        <div style="background:#eff6ff; padding:12px 14px; border-radius:8px; font-size:14px;">
          订单总金额（后端 BigDecimal 重算）：<b style="color:#1d4ed8; font-size:20px">¥ {{ (poForm.quantity * poForm.unitPrice).toFixed(2) }}</b>
        </div>
      </template>
      <template #footer>
        <el-button @click="dialog = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="saveOrder">确认下单并发给供应商</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, reactive, onMounted, onUnmounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import request from '../api/request'

const loading = ref(false)
const saving = ref(false)
const raw = ref([])
const suppliers = ref([])
const dialog = ref(false)
const current = ref(null)
const lastOrderTip = ref('')
const poForm = reactive({ supplierId: null, quantity: 100, unitPrice: 100, expectedDate: '', confirmDeadlineHours: 48 })
const rows = ref([])
let timer = null

async function load() {
  loading.value = true
  try {
    const [d, s] = await Promise.all([
      request.get('/demands', { params: { status: 'APPROVED', remainingOnly: true, pageSize: 100 } }),
      request.get('/suppliers', { params: { status: 1 } })
    ])
    raw.value = d.data.records || []
    suppliers.value = s.data || []
    const flat = []
    for (const a of raw.value) {
      for (const it of a.items || []) flat.push({ ...a, material: it })
    }
    rows.value = flat
  } finally { loading.value = false }
}

function openOrder(row) {
  current.value = row
  poForm.quantity = Number(row.material.remainQty)
  poForm.supplierId = suppliers.value[0]?.id || null
  poForm.unitPrice = row.material.materialId === 1 ? 118 : (row.material.materialId === 2 ? 64 : 100)
  poForm.expectedDate = row.expectedDate > new Date().toISOString().slice(0, 10) ? row.expectedDate : new Date(Date.now() + 7 * 86400000).toISOString().slice(0, 10)
  poForm.confirmDeadlineHours = 48
  dialog.value = true
}

async function saveOrder() {
  saving.value = true
  try {
    const r = await request.post('/orders', {
      supplierId: poForm.supplierId,
      expectedDate: poForm.expectedDate,
      confirmDeadlineHours: poForm.confirmDeadlineHours,
      items: [{ demandItemId: current.value.material.id, quantity: poForm.quantity, unitPrice: poForm.unitPrice }]
    }, { silent: true })
    dialog.value = false
    const d = r.data
    lastOrderTip.value = `订单 ${d.poNo} 建单成功（本地事务已提交，状态 PENDING_CONFIRM），quotaSyncMode=${d.quotaSyncMode}；RocketMQ 正在异步通知 demand-service 核销申请额度……`
    ElMessage.success('下单成功！已通过 RocketMQ 发送额度核销事件')
    // 自动刷新两次，让用户亲眼看到 ordered_qty 从旧值变为核销后的值
    setTimeout(load, 1500)
    timer = setTimeout(load, 3500)
  } catch (err) {
    ElMessageBox.alert(err?.message || '下单失败', `下单预校验拦截 code=${err?.code ?? '-'}`, { type: 'warning' })
  } finally { saving.value = false }
}

onMounted(load)
onUnmounted(() => { if (timer) clearTimeout(timer) })
</script>
