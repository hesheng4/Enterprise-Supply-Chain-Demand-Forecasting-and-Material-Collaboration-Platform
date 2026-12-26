<template>
  <div class="page-wrap">
    <div class="page-header">
      <div>
        <h2 class="page-title">库存台账与出入库流水</h2>
        <p class="page-sub">库存余额本地事务防负（条件 UPDATE 40910）、幂等键防重（requestId 40903）；采购签收入库由 RocketMQ 异步入库写入。</p>
      </div>
      <el-button @click="load">刷新台账</el-button>
    </div>

    <el-card shadow="never">
      <el-tabs v-model="tab">
        <el-tab-pane label="库存台账" name="stock">
          <div class="toolbar">
            <el-input v-model="keyword" placeholder="编码/名称搜索" clearable style="width:200px" @keyup.enter="loadStock" />
            <el-checkbox v-model="onlyShortage" @change="loadStock">只看缺料/预警物料</el-checkbox>
            <el-button type="primary" @click="loadStock">查询</el-button>
          </div>
          <el-table :data="stockRows" v-loading="stockLoading" border stripe>
            <el-table-column prop="materialCode" label="编码" width="90" />
            <el-table-column prop="materialName" label="物料名称" min-width="140" />
            <el-table-column prop="unit" label="单位" width="60" />
            <el-table-column prop="onHandQty" label="现存量" width="95"><template #default="{ row }"><b>{{ row.onHandQty }}</b></template></el-table-column>
            <el-table-column prop="inTransitQty" label="在途采购量" width="105" />
            <el-table-column prop="safetyStock" label="安全库存" width="95" />
            <el-table-column prop="forecastDailyQty" label="日均消耗 d" width="100" />
            <el-table-column prop="coverDays" label="可支撑天数" width="100" />
            <el-table-column label="水位状态" width="135">
              <template #default="{ row }">
                <el-tag :type="waterTag(row.waterStatus)" size="small">{{ waterLabel(row.waterStatus) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="参考价" width="115">
              <template #default="{ row }">
                <span v-if="row.refPrice === '***'" class="price-masked">¥ ***</span>
                <span v-else>¥ {{ row.refPrice }}</span>
              </template>
            </el-table-column>
            <el-table-column v-if="canIssue" label="操作" width="110" fixed="right">
              <template #default="{ row }">
                <el-button size="small" type="warning" plain @click="openIssue(row)">领料出库</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <el-tab-pane label="出入库流水（stock_txn）" name="txn">
          <div class="toolbar">
            <el-select v-model="changeType" placeholder="全部方向" clearable style="width:150px" @change="loadTxns">
              <el-option label="入库 IN" value="IN" /><el-option label="出库 OUT" value="OUT" />
            </el-select>
            <el-button @click="loadTxns">刷新流水</el-button>
          </div>
          <el-table :data="txnRows" border stripe size="small">
            <el-table-column prop="txnNo" label="流水号" width="190" />
            <el-table-column prop="materialName" label="物料" min-width="120" />
            <el-table-column label="方向" width="75">
              <template #default="{ row }"><el-tag :type="row.changeType === 'IN' ? 'success' : 'warning'" size="small">{{ row.changeType === 'IN' ? '入库' : '出库' }}</el-tag></template>
            </el-table-column>
            <el-table-column prop="quantity" label="数量" width="90" />
            <el-table-column prop="afterQty" label="变动后结存" width="105" />
            <el-table-column prop="bizType" label="业务类型" width="110" />
            <el-table-column prop="operatorName" label="操作方" width="130" show-overflow-tooltip />
            <el-table-column prop="remark" label="备注" min-width="220" show-overflow-tooltip />
            <el-table-column label="时间" width="165"><template #default="{ row }">{{ String(row.createdAt || '').replace('T',' ') }}</template></el-table-column>
          </el-table>
          <el-pagination style="margin-top:10px; justify-content:flex-end" layout="total, prev, pager, next" :total="txnTotal" :page-size="10" v-model:current-page="txnPage" @current-change="loadTxns" />
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <el-dialog v-model="issueDialog" title="生产领料出库（本库事务防负库存 + 幂等防重）" width="480px">
      <template v-if="issueRow">
        <el-descriptions :column="1" border style="margin-bottom:14px">
          <el-descriptions-item label="物料">{{ issueRow.materialCode }} {{ issueRow.materialName }}</el-descriptions-item>
          <el-descriptions-item label="当前可用库存"><b style="color:#1d4ed8">{{ issueRow.onHandQty }} {{ issueRow.unit }}</b></el-descriptions-item>
        </el-descriptions>
        <el-form label-width="105px">
          <el-form-item label="出库数量"><el-input-number v-model="issueForm.quantity" :min="1" style="width:180px" /></el-form-item>
          <el-form-item label="领料用途"><el-input v-model="issueForm.reason" placeholder="如：1号产线工单领料" /></el-form-item>
          <el-form-item label="幂等 requestId">
            <div style="width:100%">
              <el-input v-model="issueForm.requestId" size="small" />
              <div class="muted">同一弹窗内重复点确定/网络重试使用同一 requestId（后端第二次返回 40903 幂等拦截）</div>
            </div>
          </el-form-item>
        </el-form>
      </template>
      <template #footer>
        <el-button @click="issueDialog = false">关闭</el-button>
        <el-button type="primary" :loading="issuing" @click="doIssue">确认出库</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, reactive, computed, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import request from '../api/request'
import { userStore } from '../store/user'

const tab = ref('stock')
const stockRows = ref([])
const stockLoading = ref(false)
const keyword = ref('')
const onlyShortage = ref(false)
const txnRows = ref([])
const txnTotal = ref(0)
const txnPage = ref(1)
const changeType = ref('')
const issueDialog = ref(false)
const issueRow = ref(null)
const issuing = ref(false)
const issueForm = reactive({ quantity: 50, reason: '产线生产领料', requestId: '' })

const canIssue = computed(() => ['PLANNER', 'ADMIN'].includes(userStore.userInfo?.role))
function waterTag(s) { return ({ NORMAL: 'success', SHORTAGE_NORMAL: 'warning', SHORTAGE_HIGH: 'danger' })[s] || 'info' }
function waterLabel(s) { return ({ NORMAL: '✓ 正常', SHORTAGE_NORMAL: '⚠ 一般提醒', SHORTAGE_HIGH: '⚠ 严重缺料' })[s] || s }

async function loadStock() {
  stockLoading.value = true
  try {
    const r = await request.get('/inventory', { params: { page: 1, pageSize: 50, keyword: keyword.value, onlyShortage: onlyShortage.value } })
    stockRows.value = r.data.records || []
  } finally { stockLoading.value = false }
}
async function loadTxns() {
  const r = await request.get('/inventory/txns', { params: { page: txnPage.value, pageSize: 10, changeType: changeType.value || undefined } })
  txnRows.value = r.data.records || []
  txnTotal.value = r.data.total || 0
}
function load() { loadStock(); loadTxns() }

function openIssue(row) {
  issueRow.value = row
  issueForm.quantity = 50
  issueForm.reason = '1号产线日常生产领料'
  issueForm.requestId = (crypto.randomUUID ? crypto.randomUUID() : String(Date.now()) + Math.random().toString(36).slice(2))
  issueDialog.value = true
}

async function doIssue() {
  issuing.value = true
  try {
    const r = await request.post('/inventory/issue', { materialId: issueRow.value.materialId, ...issueForm }, { silent: true })
    ElMessage.success(`出库成功，结余 ${r.data.afterQty}，预警触发模式 ${r.data.alertTriggerMode}`)
    issueDialog.value = false
    setTimeout(loadStock, 1800)
    setTimeout(loadTxns, 1800)
  } catch (err) {
    ElMessageBox.alert(err?.message || '出库失败', `后端拦截 code=${err?.code ?? '-'}`, { type: 'warning' })
    loadStock()
  } finally { issuing.value = false }
}

onMounted(load)
</script>
