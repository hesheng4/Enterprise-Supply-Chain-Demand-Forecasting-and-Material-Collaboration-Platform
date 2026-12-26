<template>
  <div class="page-wrap">
    <div class="page-header">
      <div>
        <h2 class="page-title">发货通知管理（ASN）与可供物料</h2>
        <p class="page-sub">仅已确认（CONFIRMED）或部分到货（PART_RECEIVED）的订单可发货；超发后端返回 40920 拦截。</p>
      </div>
      <el-button type="primary" @click="openCreate">+ 新建发货单（ASN）</el-button>
    </div>

    <el-tabs v-model="tab">
      <el-tab-pane label="本企业发货单" name="asn">
        <el-card shadow="never">
          <el-table :data="rows" border stripe>
            <el-table-column prop="asnNo" label="ASN 单号" width="170" />
            <el-table-column prop="poNo" label="采购订单号" width="170" />
            <el-table-column prop="logisticsNo" label="物流单号" width="145" />
            <el-table-column prop="shipDate" label="发货日期" width="110" />
            <el-table-column label="发货明细" min-width="220">
              <template #default="{ row }">
                <div v-for="it in row.items" :key="it.id" style="font-size:12px;">{{ it.materialCode }}：发 {{ it.shipQty }} / 已签 {{ it.receivedQty }}</div>
              </template>
            </el-table-column>
            <el-table-column prop="status" label="状态" width="110" />
          </el-table>
        </el-card>
      </el-tab-pane>
      <el-tab-pane label="可供物料参考（无参考价字段）" name="mat">
        <el-card shadow="never">
          <el-table :data="mats" border stripe>
            <el-table-column prop="materialCode" label="物料编码" width="130" />
            <el-table-column prop="materialName" label="物料名称" width="200" />
            <el-table-column prop="spec" label="规格型号" width="200" />
            <el-table-column prop="unit" label="单位" width="100" />
            <el-table-column prop="moq" label="参考起订量" />
            <el-table-column prop="leadTimeDays" label="参考提前期(天)" />
          </el-table>
        </el-card>
      </el-tab-pane>
    </el-tabs>

    <el-dialog v-model="dialog" title="创建发货通知单 ASN" width="560px">
      <el-form label-width="105px">
        <el-form-item label="选择订单">
          <el-select v-model="form.poId" style="width:100%" @change="onPoChange">
            <el-option v-for="p in confirmedPos" :key="p.id" :label="`${p.poNo}（${p.status}）`" :value="p.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="物流单号"><el-input v-model="form.logisticsNo" /></el-form-item>
        <el-form-item label="发货日期"><el-date-picker v-model="form.shipDate" type="date" value-format="YYYY-MM-DD" /></el-form-item>
        <el-form-item label="发货明细">
          <div style="width:100%">
            <div v-for="it in form.items" :key="it.poItemId" style="display:flex; align-items:center; gap:10px; margin-bottom:8px; background:#f8fafc; padding:8px; border-radius:6px;">
              <span style="flex:1; font-size:13px;">{{ it.label }}（订购 {{ it.orderQty }}）</span>
              <el-input-number v-model="it.shipQty" :min="1" style="width:135px" />
            </div>
            <div class="muted">提示：故意输入超过订购剩余数量的值，可现场演示后端 40920 超发拦截。</div>
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialog = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">提交发货单并发货</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, reactive, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import request from '../api/request'

const tab = ref('asn')
const rows = ref([])
const mats = ref([])
const confirmedPos = ref([])
const dialog = ref(false)
const saving = ref(false)
const form = reactive({ poId: null, logisticsNo: '', shipDate: '', items: [] })

async function load() {
  const r = await request.get('/portal/deliveries', { params: { page: 1, pageSize: 50 } })
  rows.value = r.data.records || []
}

async function openCreate() {
  const [c1, c2] = await Promise.all([
    request.get('/portal/orders', { params: { status: 'CONFIRMED', pageSize: 50 } }),
    request.get('/portal/orders', { params: { status: 'PART_RECEIVED', pageSize: 50 } })
  ])
  confirmedPos.value = [...(c1.data.records || []), ...(c2.data.records || [])]
  if (!confirmedPos.value.length) {
    ElMessageBox.alert('当前没有已确认的采购订单可发货。请先前往「我的采购订单」确认一笔待确认订单（或由采购员处理异议确认）。', '暂无可发货订单', { type: 'info' })
    return
  }
  form.poId = confirmedPos.value[0].id
  form.logisticsNo = 'SF' + Math.floor(1000000000 + Math.random() * 8999999999)
  form.shipDate = new Date().toISOString().slice(0, 10)
  onPoChange(form.poId)
  dialog.value = true
}

function onPoChange(poId) {
  const p = confirmedPos.value.find(x => x.id === poId)
  form.items = (p?.items || []).map(it => ({ poItemId: it.id, label: `${it.materialCode} ${it.materialName}`, orderQty: it.quantity, shipQty: Number(it.quantity) }))
}

async function save() {
  saving.value = true
  try {
    await request.post('/portal/deliveries', {
      poId: form.poId, logisticsNo: form.logisticsNo, shipDate: form.shipDate,
      items: form.items.filter(x => Number(x.shipQty) > 0).map(x => ({ poItemId: x.poItemId, shipQty: Number(x.shipQty) }))
    }, { silent: true })
    ElMessage.success('ASN 发货单已创建，并已通过 RocketMQ 通知库存服务更新在途供给')
    dialog.value = false
    load()
  } catch (err) {
    ElMessageBox.alert(err?.message || '发货失败', `发货校验拦截 · code=${err?.code ?? '-'}（如 40920 超发拦截）`, { type: 'warning' })
  } finally { saving.value = false }
}

onMounted(async () => {
  load()
  const m = await request.get('/portal/materials', { params: { page: 1, pageSize: 50 } })
  mats.value = m.data.records || []
})
</script>
