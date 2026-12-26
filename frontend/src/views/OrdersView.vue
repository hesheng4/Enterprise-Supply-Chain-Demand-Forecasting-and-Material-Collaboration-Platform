<template>
  <div class="page-wrap">
    <div class="page-header">
      <div>
        <h2 class="page-title">{{ isBuyer ? '采购订单管理' : '采购订单查看（价格脱敏视角）' }}</h2>
        <p class="page-sub">订单、交期协商、ASN 与签收同属 procurement-service 同库强一致；取消待确认订单经 RocketMQ 异步回退申请下单额度。</p>
      </div>
      <el-button @click="load">刷新订单</el-button>
    </div>

    <el-card shadow="never">
      <div class="toolbar">
        <el-select v-model="status" placeholder="全部状态" clearable style="width:170px" @change="load">
          <el-option v-for="s in statusOptions" :key="s.v" :label="s.l" :value="s.v" />
        </el-select>
        <el-button @click="load">查询</el-button>
      </div>
      <el-table :data="rows" v-loading="loading" border stripe>
        <el-table-column prop="poNo" label="采购单号" width="170" />
        <el-table-column prop="supplierName" label="供应商" min-width="170" show-overflow-tooltip />
        <el-table-column prop="expectedDate" label="约定交期" width="110" />
        <el-table-column label="总金额" width="135">
          <template #default="{ row }">
            <span v-if="row.masked" class="price-masked">¥ {{ row.totalAmount }} 脱敏</span>
            <b v-else style="color:#1d4ed8">¥ {{ row.totalAmount }}</b>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="130">
          <template #default="{ row }"><el-tag size="small" :type="poTag(row.status)">{{ poLabel(row.status) }}</el-tag></template>
        </el-table-column>
        <el-table-column label="操作" width="240" fixed="right">
          <template #default="{ row }">
            <el-button size="small" link type="primary" @click="showDetail(row.id)">详情</el-button>
            <template v-if="isBuyer">
              <el-button v-if="row.status === 'PENDING_CONFIRM'" size="small" link type="danger" @click="openCancel(row)">取消订单</el-button>
              <el-button v-if="row.status === 'PENDING_CONFIRM'" size="small" link type="warning" @click="doRemind(row)">催确认</el-button>
            </template>
          </template>
        </el-table-column>
      </el-table>
      <el-pagination style="margin-top:12px; justify-content:flex-end" layout="total, prev, pager, next" :total="total" :page-size="10" v-model:current-page="page" @current-change="load" />
    </el-card>

    <el-drawer v-model="drawer" title="采购订单详情" size="720px">
      <template v-if="detail">
        <div v-if="detail.masked" style="margin-bottom:12px;">
          <el-alert type="info" :closable="false" title="当前计划员只读脱敏查看：所有单价与金额字段在 JSON 中均为字符串 ***" />
        </div>
        <el-descriptions :column="2" border>
          <el-descriptions-item label="采购单号">{{ detail.poNo }}</el-descriptions-item>
          <el-descriptions-item label="供应商">{{ detail.supplierName }}</el-descriptions-item>
          <el-descriptions-item label="采购员">{{ detail.buyerName }}</el-descriptions-item>
          <el-descriptions-item label="约定交期">{{ detail.expectedDate }}</el-descriptions-item>
          <el-descriptions-item label="总金额"><b>{{ detail.masked ? '¥ ***（已脱敏）' : '¥ ' + detail.totalAmount }}</b></el-descriptions-item>
          <el-descriptions-item label="状态">{{ poLabel(detail.status) }}</el-descriptions-item>
          <el-descriptions-item v-if="detail.cancelReason" label="取消原因" :span="2">{{ detail.cancelReason }}</el-descriptions-item>
        </el-descriptions>

        <h4>订单明细</h4>
        <el-table :data="detail.items" size="small" border>
          <el-table-column prop="materialCode" label="编码" width="85" />
          <el-table-column prop="materialName" label="名称" />
          <el-table-column prop="quantity" label="数量" width="80" />
          <el-table-column label="单价" width="100">
            <template #default="{ row }"><span v-if="row.unitPrice === '***'" class="price-masked">***</span><span v-else>{{ row.unitPrice }}</span></template>
          </el-table-column>
          <el-table-column prop="receivedQty" label="已签收" width="85" />
        </el-table>

        <h4 style="margin-top:18px;">交期异议与协商</h4>
        <div v-for="n in detail.negotiations" :key="n.id" style="border:1px solid var(--sc-border); border-radius:8px; padding:12px; margin-bottom:10px;">
          <div style="display:flex; justify-content:space-between; align-items:center;">
            <b>交期：{{ n.oldDate }} → 提议 {{ n.proposedDate }}</b>
            <el-tag size="small" :type="n.status === 'PENDING' ? 'warning' : (n.status === 'ACCEPTED' ? 'success' : 'info')">{{ n.status }}</el-tag>
          </div>
          <div style="margin-top:6px; font-size:13px;">供应商原因：{{ n.reason }}</div>
          <div v-if="n.reply" style="margin-top:6px; font-size:13px; color:#1d4ed8;">采购员回复：{{ n.reply }}</div>
          <div v-if="isBuyer && n.status === 'PENDING'" style="margin-top:10px;">
            <el-button size="small" type="success" @click="openHandleNeg(n, 'ACCEPTED')">接受改期</el-button>
            <el-button size="small" type="warning" plain @click="openHandleNeg(n, 'REJECTED')">拒绝改期</el-button>
          </div>
        </div>
        <p v-if="!detail.negotiations?.length" class="muted">暂无交期异议记录</p>

        <h4 style="margin-top:18px;">关联送货单（ASN）</h4>
        <el-table :data="detail.deliveries" size="small" border>
          <el-table-column prop="asnNo" label="ASN 单号" width="170" />
          <el-table-column prop="shipDate" label="发货日期" width="110" />
          <el-table-column prop="logisticsNo" label="物流单号" />
          <el-table-column prop="status" label="状态" width="105" />
        </el-table>
      </template>
    </el-drawer>

    <el-dialog v-model="cancelDialog" title="取消待确认订单（异步回退申请额度）" width="460px">
      <el-input v-model="cancelReason" type="textarea" rows="3" placeholder="请填写取消原因（至少 2 字）" />
      <template #footer>
        <el-button @click="cancelDialog = false">返回</el-button>
        <el-button type="danger" @click="doCancel">确认取消</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, reactive, computed, onMounted } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import request from '../api/request'
import { userStore } from '../store/user'

const route = useRoute()
const loading = ref(false)
const rows = ref([])
const total = ref(0)
const page = ref(1)
const status = ref(route.query.status || '')
const drawer = ref(false)
const detail = ref(null)
const cancelDialog = ref(false)
const cancelReason = ref('')
const cancelTarget = ref(null)
let negCtx = { id: null, negId: null, decision: 'ACCEPTED' }

const isBuyer = computed(() => userStore.userInfo?.role === 'BUYER')
const statusOptions = [
  { v: 'PENDING_CONFIRM', l: '待供应商确认' }, { v: 'CONFIRMED', l: '已确认' }, { v: 'DISPUTED', l: '交期异议中' },
  { v: 'PART_RECEIVED', l: '部分到货' }, { v: 'COMPLETED', l: '已完成' }, { v: 'CANCELLED', l: '已取消' }
]
function poLabel(s) { return statusOptions.find(x => x.v === s)?.l || s }
function poTag(s) { return ({ PENDING_CONFIRM: 'warning', CONFIRMED: 'success', DISPUTED: 'danger', PART_RECEIVED: 'primary', COMPLETED: 'success', CANCELLED: 'info' })[s] || 'info' }

async function load() {
  loading.value = true
  try {
    const r = await request.get('/orders', { params: { page: page.value, pageSize: 10, status: status.value || undefined } })
    rows.value = r.data.records || []
    total.value = r.data.total || 0
  } catch (e) {} finally { loading.value = false }
}

async function showDetail(id) {
  const r = await request.get(`/orders/${id}`)
  detail.value = r.data
  drawer.value = true
}

function openCancel(row) {
  cancelTarget.value = row
  cancelReason.value = '供应商排产调整，转其他渠道采购'
  cancelDialog.value = true
}

async function doCancel() {
  try {
    const r = await request.post(`/orders/${cancelTarget.value.id}/cancel`, { cancelReason: cancelReason.value, version: cancelTarget.value.version }, { silent: true })
    ElMessage.success(r.message)
    cancelDialog.value = false
    setTimeout(load, 1500)
    setTimeout(load, 3500)
  } catch (err) {
    cancelDialog.value = false
    ElMessageBox.alert(err?.message || '取消失败', `取消订单拦截 code=${err?.code}`, { type: 'warning' })
  }
}

async function doRemind(row) {
  const r = await request.post(`/orders/${row.id}/remind`, { message: '车间等待排产，请尽快确认交期' })
  ElMessage.success(r.message)
}

async function openHandleNeg(n, decision) {
  try {
    const { value } = await ElMessageBox.prompt('填写给供应商的处理回复（供应商可见，体现透明协商）', decision === 'ACCEPTED' ? '接受交期改期' : '拒绝交期改期',
      { inputValue: decision === 'ACCEPTED' ? '同意顺延至提议日期，请务必按期发货' : '产线开工在即，请按原交期安排发货' })
    const r = await request.post(`/orders/${detail.value.id}/negotiations/${n.id}/handle`, { decision, reply: value })
    ElMessage.success(r.message)
    showDetail(detail.value.id)
    load()
  } catch (e) {}
}

onMounted(load)
</script>
