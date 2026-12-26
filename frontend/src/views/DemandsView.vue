<template>
  <div class="page-wrap">
    <div class="page-header">
      <div>
        <h2 class="page-title">需求申请与评审</h2>
        <p class="page-sub">职责分离：申请人不能审批本人提交的申请（后端硬性校验抛 40901）；整单乐观锁 version 防并发冲突（40902）。</p>
      </div>
      <el-button v-if="isPlanner" type="primary" @click="openCreate">+ 新建需求申请</el-button>
    </div>

    <el-card shadow="never">
      <div class="toolbar">
        <el-radio-group v-model="status" @change="load">
          <el-radio-button value="">全部</el-radio-button>
          <el-radio-button value="DRAFT">草稿</el-radio-button>
          <el-radio-button value="PENDING">待评审</el-radio-button>
          <el-radio-button value="APPROVED">已通过</el-radio-button>
          <el-radio-button value="REJECTED">已驳回</el-radio-button>
          <el-radio-button value="ORDERED">已转采购</el-radio-button>
        </el-radio-group>
        <el-button @click="load">刷新</el-button>
      </div>

      <el-table :data="rows" v-loading="loading" border stripe>
        <el-table-column prop="applyNo" label="申请单号" width="150" />
        <el-table-column prop="applicantName" label="申请人" width="105" />
        <el-table-column prop="reason" label="申请事由" min-width="190" show-overflow-tooltip />
        <el-table-column label="物料明细" min-width="200">
          <template #default="{ row }">
            <div v-for="it in row.items" :key="it.id" style="font-size:12px; line-height:1.7;">
              <b>{{ it.materialCode }}</b> {{ it.materialName }}：申请 {{ it.quantity }} / 已下单 {{ it.orderedQty }}
            </div>
          </template>
        </el-table-column>
        <el-table-column prop="expectedDate" label="期望到货" width="110" />
        <el-table-column label="状态" width="105">
          <template #default="{ row }">
            <el-tag :type="tagType(row.status)" size="small">{{ statusLabel(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="230" fixed="right">
          <template #default="{ row }">
            <el-button size="small" link type="primary" @click="showDetail(row.id)">详情</el-button>
            <el-button v-if="isPlanner && isOwner(row) && ['DRAFT','REJECTED'].includes(row.status)" size="small" link type="success" @click="doSubmit(row)">提交评审</el-button>
            <el-button v-if="isPlanner && row.status === 'PENDING'" size="small" :type="isOwner(row) ? 'danger' : 'primary'" plain @click="openReview(row)">
              {{ isOwner(row) ? '评审(本人单测试)' : '评审' }}
            </el-button>
            <el-button v-if="isPlanner && isOwner(row) && ['PENDING','APPROVED'].includes(row.status)" size="small" link type="info" @click="doClose(row)">关闭</el-button>
          </template>
        </el-table-column>
      </el-table>
      <el-pagination style="margin-top:12px; justify-content:flex-end" layout="total, prev, pager, next" :total="total" :page-size="10" v-model:current-page="page" @current-change="load" />
    </el-card>

    <!-- 详情抽屉 -->
    <el-drawer v-model="detailDrawer" title="需求申请详情与评审留痕" size="620px">
      <template v-if="detail">
        <el-descriptions :column="2" border>
          <el-descriptions-item label="申请单号">{{ detail.applyNo }}</el-descriptions-item>
          <el-descriptions-item label="申请人">{{ detail.applicantName }}</el-descriptions-item>
          <el-descriptions-item label="状态"><el-tag size="small" :type="tagType(detail.status)">{{ statusLabel(detail.status) }}</el-tag></el-descriptions-item>
          <el-descriptions-item label="期望日期">{{ detail.expectedDate }}</el-descriptions-item>
          <el-descriptions-item label="事由" :span="2">{{ detail.reason }}</el-descriptions-item>
        </el-descriptions>
        <h4>申请明细</h4>
        <el-table :data="detail.items" size="small" border>
          <el-table-column prop="materialCode" label="编码" width="85" />
          <el-table-column prop="materialName" label="名称" />
          <el-table-column prop="quantity" label="申请数" width="85" />
          <el-table-column prop="orderedQty" label="已下单" width="85" />
          <el-table-column prop="remainQty" label="剩余可下" width="90" />
        </el-table>
        <h4 style="margin-top:20px;">评审记录</h4>
        <el-timeline v-if="detail.reviewRecords?.length">
          <el-timeline-item v-for="r in detail.reviewRecords" :key="r.id" :timestamp="String(r.createdAt || '').replace('T',' ')" :type="r.decision === 'APPROVED' ? 'success' : 'danger'">
            <b>{{ r.reviewerName }}</b> {{ r.decision === 'APPROVED' ? '通过' : '驳回' }}：{{ r.opinion }}
          </el-timeline-item>
        </el-timeline>
        <p v-else class="muted">暂无评审记录</p>
      </template>
    </el-drawer>

    <!-- 评审弹窗 -->
    <el-dialog v-model="reviewDialog" title="评审需求申请" width="480px">
      <el-alert v-if="reviewRow && reviewRow.applicantId === userStore.userInfo?.userId" type="error" :closable="false" show-icon style="margin-bottom:12px"
        title="职责分离提醒：这是您本人提交的申请" description="点击确定后后端将拒绝并返回 HTTP 409 / code=40901（可现场验证）。" />
      <el-form label-width="90px">
        <el-form-item label="评审结论">
          <el-radio-group v-model="reviewForm.decision">
            <el-radio value="APPROVED">审批通过</el-radio>
            <el-radio value="REJECTED">驳回修改</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="评审意见">
          <el-input v-model="reviewForm.opinion" type="textarea" rows="3" placeholder="驳回时必须填写原因" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="reviewDialog = false">取消</el-button>
        <el-button type="primary" @click="doReview">确定提交评审</el-button>
      </template>
    </el-dialog>

    <!-- 新建申请弹窗 -->
    <el-dialog v-model="createDialog" title="新建需求申请" width="680px">
      <el-form label-width="100px">
        <el-form-item label="申请事由"><el-input v-model="createForm.reason" placeholder="如：12月2号产线备料" /></el-form-item>
        <el-form-item label="期望到货日">
          <el-date-picker v-model="createForm.expectedDate" type="date" value-format="YYYY-MM-DD" />
        </el-form-item>
        <el-form-item label="直接提交评审"><el-switch v-model="createForm.submitNow" active-text="保存后立即提交评审" inactive-text="仅保存草稿" /></el-form-item>
        <el-form-item label="物料明细">
          <div style="width:100%;">
            <div v-for="(it, idx) in createForm.items" :key="idx" style="display:flex; gap:8px; margin-bottom:8px; align-items:center;">
              <el-select v-model="it.materialId" placeholder="选择物料" style="flex:1">
                <el-option v-for="m in materials" :key="m.id" :label="`${m.materialCode} ${m.materialName}（MOQ ${m.moq}）`" :value="m.id" />
              </el-select>
              <el-input-number v-model="it.quantity" :min="1" placeholder="数量" style="width:150px" />
              <el-button type="danger" plain size="small" @click="createForm.items.splice(idx, 1)" :disabled="createForm.items.length <= 1">删除</el-button>
            </div>
            <el-button size="small" plain type="primary" @click="createForm.items.push({ materialId: null, quantity: 100 })">+ 添加一行物料</el-button>
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createDialog = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="saveCreate">保存申请</el-button>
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
const saving = ref(false)
const rows = ref([])
const total = ref(0)
const page = ref(1)
const status = ref(route.query.status || '')
const detailDrawer = ref(false)
const detail = ref(null)
const reviewDialog = ref(false)
const reviewRow = ref(null)
const reviewForm = reactive({ decision: 'APPROVED', opinion: '同意按计划采购' })
const createDialog = ref(false)
const materials = ref([])
const createForm = reactive({ reason: '', expectedDate: '', submitNow: false, items: [{ materialId: null, quantity: 100 }] })

const isPlanner = computed(() => userStore.userInfo?.role === 'PLANNER')
function isOwner(row) { return row.applicantId === userStore.userInfo?.userId }
function statusLabel(s) { return ({ DRAFT: '草稿', PENDING: '待评审', APPROVED: '已通过', REJECTED: '已驳回', ORDERED: '已转采购', CLOSED: '已关闭' })[s] || s }
function tagType(s) { return ({ DRAFT: 'info', PENDING: 'warning', APPROVED: 'success', REJECTED: 'danger', ORDERED: 'primary', CLOSED: 'info' })[s] || 'info' }

async function load() {
  loading.value = true
  try {
    const r = await request.get('/demands', { params: { page: page.value, pageSize: 10, status: status.value || undefined } })
    rows.value = r.data.records
    total.value = r.data.total
  } finally { loading.value = false }
}

async function showDetail(id) {
  const r = await request.get(`/demands/${id}`)
  detail.value = r.data
  detailDrawer.value = true
}

async function doSubmit(row) {
  await request.post(`/demands/${row.id}/submit`)
  ElMessage.success('已提交评审，已写 Outbox 通知 RocketMQ')
  load()
}

function openReview(row) {
  reviewRow.value = row
  reviewForm.decision = 'APPROVED'
  reviewForm.opinion = '同意按计划采购'
  reviewDialog.value = true
}

async function doReview() {
  try {
    await request.post(`/demands/${reviewRow.value.id}/review`, { ...reviewForm, version: reviewRow.value.version }, { silent: true })
    ElMessage.success('评审已提交，RocketMQ 将异步通知采购申请池')
    reviewDialog.value = false
    load()
  } catch (err) {
    reviewDialog.value = false
    ElMessageBox.alert(err?.message || '评审失败', `后端业务拦截 · HTTP ${err?.code === 40901 || err?.code === 40902 ? 409 : ''} code=${err?.code ?? '-'}`, {
      type: err?.code === 40901 ? 'error' : 'warning',
      confirmButtonText: '知道了'
    }).then(() => load()).catch(() => load())
  }
}

async function doClose(row) {
  await request.post(`/demands/${row.id}/close`)
  ElMessage.success('申请已关闭')
  load()
}

function openCreate() {
  const d = new Date(Date.now() + 14 * 86400000).toISOString().slice(0, 10)
  Object.assign(createForm, { reason: '', expectedDate: d, submitNow: false, items: [{ materialId: materials.value[0]?.id || null, quantity: 100 }] })
  createDialog.value = true
}

async function saveCreate() {
  saving.value = true
  try {
    const r = await request.post('/demands', { ...createForm })
    ElMessage.success(`申请已保存：${r.data.applyNo}（${r.data.status}）`)
    createDialog.value = false
    load()
  } finally { saving.value = false }
}

onMounted(async () => {
  load()
  try {
    const m = await request.get('/materials', { params: { enabled: 1, pageSize: 100 } })
    materials.value = m.data.records || []
  } catch (e) {}
})
</script>
