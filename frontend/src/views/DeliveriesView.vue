<template>
  <div class="page-wrap">
    <div class="page-header">
      <div>
        <h2 class="page-title">交付跟踪与到货签收</h2>
        <p class="page-sub">到货签收在 procurement-service 本地事务推进单据并写 Outbox（SC_STOCK_EVENT:inbound），库存余额由 inventory-service 消费 RocketMQ 异步入库。</p>
      </div>
      <el-button @click="load">刷新送货单</el-button>
    </div>

    <el-alert v-if="lastReceiveInfo" type="info" :closable="true" show-icon style="margin-bottom:14px" @close="lastReceiveInfo = ''"
      :title="lastReceiveInfo" description="异步入库通常在 1~2 秒内完成；已自动安排延迟刷新列表与库存台账，可在「库存台账」页核对 on_hand_qty 增量。" />

    <el-card shadow="never">
      <el-table :data="rows" v-loading="loading" border stripe>
        <el-table-column prop="asnNo" label="ASN 单号" width="170" />
        <el-table-column prop="poNo" label="采购订单号" width="170" />
        <el-table-column prop="supplierName" label="供应商" min-width="170" show-overflow-tooltip />
        <el-table-column prop="shipDate" label="发货日期" width="105" />
        <el-table-column label="发货/签收进度" width="170">
          <template #default="{ row }">
            <div v-for="it in row.items" :key="it.id" style="font-size:12px">{{ it.materialCode }}：{{ it.receivedQty }} / {{ it.shipQty }}</div>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="115">
          <template #default="{ row }"><el-tag size="small" :type="row.status === 'RECEIVED' ? 'success' : 'primary'">{{ row.status === 'RECEIVED' ? '全部签收' : (row.status === 'PART_RECEIVED' ? '部分签收' : '在途运输') }}</el-tag></template>
        </el-table-column>
        <el-table-column label="操作" width="180" fixed="right">
          <template #default="{ row }">
            <el-button size="small" link type="primary" @click="showDetail(row.id)">详情</el-button>
            <el-button v-if="canReceive && row.status !== 'RECEIVED'" size="small" type="success" @click="openReceive(row)">到货签收</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-drawer v-model="drawer" title="送货单明细与签收批次记录" size="620px">
      <template v-if="detail">
        <el-descriptions :column="2" border>
          <el-descriptions-item label="ASN">{{ detail.asnNo }}</el-descriptions-item>
          <el-descriptions-item label="物流单号">{{ detail.logisticsNo }}</el-descriptions-item>
          <el-descriptions-item label="供应商">{{ detail.supplierName }}</el-descriptions-item>
          <el-descriptions-item label="状态">{{ detail.status }}</el-descriptions-item>
        </el-descriptions>
        <h4>明细行</h4>
        <el-table :data="detail.items" size="small" border>
          <el-table-column prop="materialCode" label="编码" width="85" />
          <el-table-column prop="materialName" label="物料" />
          <el-table-column prop="shipQty" label="发货数" width="85" />
          <el-table-column prop="receivedQty" label="已签收" width="85" />
          <el-table-column prop="remainQty" label="剩余可签" width="95" />
        </el-table>
        <h4 style="margin-top:18px;">历史签收流水</h4>
        <el-table :data="detail.receipts || []" size="small" border>
          <el-table-column prop="receiptNo" label="签收单号" width="180" />
          <el-table-column prop="materialId" label="物料ID" width="80" />
          <el-table-column prop="receivedQty" label="本次实收" width="95" />
          <el-table-column label="时间"><template #default="{ row }">{{ String(row.createdAt || '').replace('T', ' ') }}</template></el-table-column>
        </el-table>
      </template>
    </el-drawer>

    <el-dialog v-model="rcvDialog" title="到货签收（防超收 40921 + 幂等 40903 + 异步入库）" width="580px">
      <template v-if="rcvTarget">
        <div style="margin-bottom:10px; font-size:13px;"><b>{{ rcvTarget.asnNo }}</b> ｜ 供应商：{{ rcvTarget.supplierName }}</div>
        <div v-for="it in rcvInputs" :key="it.deliveryItemId" style="display:flex; align-items:center; gap:10px; margin-bottom:10px; padding:8px; background:#f8fafc; border-radius:6px;">
          <span style="flex:1; font-size:13px;">{{ it.label }}</span>
          <span class="muted">剩余 {{ it.remain }}</span>
          <el-input-number v-model="it.receivedQty" :min="0" style="width:130px" />
        </div>
        <div style="margin-top:12px;">
          <div class="muted">幂等键 requestId（弹窗内保持不变，便于现场测试双击重复拦截 40903）：</div>
          <el-input v-model="rcvReqId" size="small" style="margin-top:4px" />
        </div>
      </template>
      <template #footer>
        <el-button @click="rcvDialog = false">关闭</el-button>
        <el-button type="primary" :loading="receiving" @click="doReceive(false)">确认签收</el-button>
        <el-button type="warning" plain :loading="receiving" @click="doReceive(true)">再点一次测幂等(同 requestId)</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, computed, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import request from '../api/request'
import { userStore } from '../store/user'

const loading = ref(false)
const rows = ref([])
const drawer = ref(false)
const detail = ref(null)
const rcvDialog = ref(false)
const rcvTarget = ref(null)
const rcvInputs = ref([])
const rcvReqId = ref('')
const receiving = ref(false)
const lastReceiveInfo = ref('')

const canReceive = computed(() => ['BUYER', 'ADMIN'].includes(userStore.userInfo?.role))

async function load() {
  loading.value = true
  try {
    const r = await request.get('/deliveries', { params: { page: 1, pageSize: 50 } })
    rows.value = r.data.records || []
  } finally { loading.value = false }
}

async function showDetail(id) {
  const r = await request.get(`/deliveries/${id}`)
  detail.value = r.data
  drawer.value = true
}

function openReceive(row) {
  rcvTarget.value = row
  rcvInputs.value = row.items.map(it => ({
    deliveryItemId: it.id, remain: it.remainQty, receivedQty: Number(it.remainQty),
    label: `${it.materialCode} ${it.materialName}`
  }))
  rcvReqId.value = crypto.randomUUID ? crypto.randomUUID() : String(Date.now())
  rcvDialog.value = true
}

async function doReceive(keepOpen) {
  receiving.value = true
  try {
    const items = rcvInputs.value.filter(x => Number(x.receivedQty) > 0).map(x => ({ deliveryItemId: x.deliveryItemId, receivedQty: Number(x.receivedQty) }))
    const r = await request.post(`/deliveries/${rcvTarget.value.id}/receive`, { requestId: rcvReqId.value, items }, { silent: true })
    lastReceiveInfo.value = `${r.message}（stockSyncMode=${r.data.stockSyncMode}）`
    ElMessage.success(r.message)
    load()
    setTimeout(load, 2500)
    if (!keepOpen) rcvDialog.value = false
    else ElMessage.success('可继续点击测试同 requestId 的幂等拦截')
  } catch (err) {
    ElMessageBox.alert(`${err?.message || '签收失败'}\n\n（后端 JSON：{"code":${err?.code ?? '-'},"message":"..."}）`, `签收被后端拦截 · code=${err?.code ?? '-'}`, {
      type: 'warning', confirmButtonText: '知道了'
    })
  } finally { receiving.value = false }
}

onMounted(load)
</script>
