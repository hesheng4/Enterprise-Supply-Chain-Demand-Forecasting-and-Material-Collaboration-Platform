<template>
  <div class="page-wrap">
    <div class="page-header">
      <div>
        <h2 class="page-title">缺料预警中心</h2>
        <p class="page-sub">净缺口 Gap = 日均消耗 d × 提前期 + 安全库存 − (现存 + 在途)；同一物料未关闭预警自动合并更新，补足后 AUTO 自动关闭。</p>
      </div>
      <el-button v-if="canHandle" type="primary" :loading="recalcing" @click="recalculate">立即全量重算水位</el-button>
    </div>

    <el-card shadow="never">
      <div class="toolbar">
        <el-select v-model="status" placeholder="全部状态" clearable style="width:150px" @change="load">
          <el-option label="待处理 OPEN" value="OPEN" /><el-option label="处理中 PROCESSING" value="PROCESSING" /><el-option label="已关闭 CLOSED" value="CLOSED" />
        </el-select>
        <el-select v-model="level" placeholder="全部等级" clearable style="width:150px" @change="load">
          <el-option label="严重 HIGH" value="HIGH" /><el-option label="一般 NORMAL" value="NORMAL" />
        </el-select>
        <el-button @click="load">刷新</el-button>
      </div>

      <el-table :data="rows" v-loading="loading" border stripe>
        <el-table-column label="等级" width="110">
          <template #default="{ row }">
            <el-tag :type="row.alertLevel === 'HIGH' ? 'danger' : 'warning'" effect="dark" size="small">
              {{ row.alertLevel === 'HIGH' ? '▲ 严重缺料' : '● 一般提醒' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="materialCode" label="编码" width="90" />
        <el-table-column prop="materialName" label="物料名称" min-width="135" />
        <el-table-column prop="onHandQty" label="现存" width="80" />
        <el-table-column prop="inTransitQty" label="在途" width="80" />
        <el-table-column prop="safetyStock" label="安全库存" width="85" />
        <el-table-column prop="coverDays" label="可撑天数" width="90" />
        <el-table-column prop="suggestedQty" label="建议补货量" width="105"><template #default="{ row }"><b style="color:#dc2626">{{ row.suggestedQty }}</b></template></el-table-column>
        <el-table-column label="状态" width="105">
          <template #default="{ row }">
            <el-tag size="small" :type="row.status === 'CLOSED' ? 'info' : (row.status === 'OPEN' ? 'danger' : 'primary')" effect="plain">{{ row.status }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="说明 / 备注" min-width="160">
          <template #default="{ row }"><span class="muted">{{ row.closeReason || row.closeType || '-' }}</span></template>
        </el-table-column>
        <el-table-column v-if="canHandle" label="处置" width="220" fixed="right">
          <template #default="{ row }">
            <template v-if="row.status !== 'CLOSED'">
              <el-button size="small" link type="warning" @click="doHandle(row, 'URGE')">催料</el-button>
              <el-button size="small" link type="primary" @click="doHandle(row, 'TO_DEMAND')">转补货草稿</el-button>
              <el-button size="small" link type="info" @click="ignore(row)">忽略</el-button>
            </template>
            <span v-else class="muted">已闭环</span>
          </template>
        </el-table-column>
      </el-table>
      <el-pagination style="margin-top:12px; justify-content:flex-end" layout="total, prev, pager, next" :total="total" :page-size="10" v-model:current-page="page" @current-change="load" />
    </el-card>
  </div>
</template>

<script setup>
import { ref, computed, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import request from '../api/request'
import { userStore } from '../store/user'

const route = useRoute()
const router = useRouter()
const loading = ref(false)
const recalcing = ref(false)
const rows = ref([])
const total = ref(0)
const page = ref(1)
const status = ref(route.query.status || '')
const level = ref('')
const canHandle = computed(() => ['PLANNER', 'ADMIN'].includes(userStore.userInfo?.role))

async function load() {
  loading.value = true
  try {
    const r = await request.get('/alerts', { params: { page: page.value, pageSize: 10, status: status.value || undefined, level: level.value || undefined } })
    rows.value = r.data.records || []
    total.value = r.data.total || 0
  } finally { loading.value = false }
}

async function recalculate() {
  recalcing.value = true
  try {
    const r = await request.post('/alerts/recalculate')
    ElMessage.success(r.message)
    load()
  } finally { recalcing.value = false }
}

async function doHandle(row, action) {
  try {
    const r = await request.post(`/alerts/${row.id}/handle`, { action, reason: action === 'URGE' ? '请尽快确认在途到货日期' : '' })
    if (action === 'TO_DEMAND') {
      ElMessageBox.confirm(`已生成补货申请草稿 ${r.data.draftApplyNo}（DRAFT，需经非本人计划员评审后才生效），是否前往需求申请页查看？`, '转补货草稿成功', { type: 'success' })
        .then(() => router.push('/demands')).catch(() => {})
    } else {
      ElMessage.success(r.message)
    }
    load()
  } catch (err) {
    ElMessageBox.alert(err?.message || '处置失败', `处置未成功 code=${err?.code ?? '-'}`, { type: 'warning' })
  }
}

async function ignore(row) {
  try {
    const { value } = await ElMessageBox.prompt('请输入忽略原因（至少 5 个字，将纳入误报率统计）', '忽略预警', { inputValue: '临时工艺调整，本批次不需补货' })
    await request.post(`/alerts/${row.id}/handle`, { action: 'IGNORE', reason: value })
    ElMessage.success('已忽略并关闭该预警')
    load()
  } catch (e) {}
}

onMounted(load)
</script>
