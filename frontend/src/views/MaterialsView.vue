<template>
  <div class="page-wrap">
    <div class="page-header">
      <div>
        <h2 class="page-title">物料主数据</h2>
        <p class="page-sub">物料安全库存、MOQ、采购提前期与内部参考价维护；修改参数会通过 Outbox 发 MQ 触发库存预警重算。</p>
      </div>
      <el-button v-if="canEdit" type="primary" @click="openEdit(null)">+ 新增物料</el-button>
    </div>

    <el-alert v-if="isPlanner" type="info" :closable="false" show-icon style="margin-bottom:14px"
      title="三级价格脱敏已生效（计划员 PLANNER 视角）"
      description="下方「内部参考价」在接口 JSON 中返回的就是字符串 ***（masked=true），并非网页前端遮挡；切换为采购员或管理员后同一接口会返回明文数值。" />

    <el-card shadow="never">
      <div class="toolbar">
        <el-input v-model="keyword" placeholder="按物料编码/名称搜索" clearable style="width:240px" @keyup.enter="load" />
        <el-button type="primary" @click="load">查询</el-button>
      </div>
      <el-table :data="rows" v-loading="loading" border stripe>
        <el-table-column prop="materialCode" label="物料编码" width="105" />
        <el-table-column prop="materialName" label="物料名称" min-width="155" />
        <el-table-column prop="spec" label="规格型号" min-width="130" />
        <el-table-column prop="unit" label="单位" width="65" />
        <el-table-column prop="safetyStock" label="安全库存" width="95" />
        <el-table-column prop="moq" label="MOQ" width="85" />
        <el-table-column prop="leadTimeDays" label="提前期(天)" width="95" />
        <el-table-column label="内部参考价" width="125">
          <template #default="{ row }">
            <span v-if="row.masked" class="price-masked">¥ {{ row.refPrice }} <small>脱敏</small></span>
            <b v-else style="color:#1d4ed8">¥ {{ row.refPrice }}</b>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="80">
          <template #default="{ row }">
            <el-tag :type="row.enabled === 1 ? 'success' : 'info'" size="small">{{ row.enabled === 1 ? '启用' : '停用' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column v-if="canEdit" label="操作" width="90" fixed="right">
          <template #default="{ row }">
            <el-button size="small" link type="primary" @click="openEdit(row)">编辑</el-button>
          </template>
        </el-table-column>
      </el-table>
      <el-pagination style="margin-top:12px; justify-content:flex-end" layout="total, prev, pager, next" :total="total" :page-size="pageSize" v-model:current-page="page" @current-change="load" />
    </el-card>

    <el-dialog v-model="dialog" :title="editForm.id ? '编辑物料参数' : '新增物料'" width="520px">
      <el-form label-width="110px">
        <el-form-item label="物料编码"><el-input v-model="editForm.materialCode" :disabled="!!editForm.id" /></el-form-item>
        <el-form-item label="物料名称"><el-input v-model="editForm.materialName" /></el-form-item>
        <el-form-item label="规格型号"><el-input v-model="editForm.spec" /></el-form-item>
        <el-form-item label="单位"><el-input v-model="editForm.unit" style="width:120px" /></el-form-item>
        <el-form-item label="安全库存"><el-input-number v-model="editForm.safetyStock" :min="0" /></el-form-item>
        <el-form-item label="最小起订量 MOQ"><el-input-number v-model="editForm.moq" :min="1" /></el-form-item>
        <el-form-item label="提前期(天)"><el-input-number v-model="editForm.leadTimeDays" :min="1" /></el-form-item>
        <el-form-item v-if="isAdminOrBuyer || !editForm.id" label="参考价(元)"><el-input-number v-model="editForm.refPrice" :min="0" :precision="2" /></el-form-item>
        <el-form-item label="启用状态">
          <el-switch v-model="editForm.enabledBool" active-text="启用" inactive-text="停用" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialog = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, reactive, computed, onMounted } from 'vue'
import { ElMessage } from 'element-plus'
import request from '../api/request'
import { userStore } from '../store/user'

const loading = ref(false)
const saving = ref(false)
const rows = ref([])
const total = ref(0)
const page = ref(1)
const pageSize = ref(10)
const keyword = ref('')
const dialog = ref(false)
const editForm = reactive({})

const isPlanner = computed(() => userStore.userInfo?.role === 'PLANNER')
const isAdminOrBuyer = computed(() => ['ADMIN', 'BUYER'].includes(userStore.userInfo?.role))
const canEdit = computed(() => ['PLANNER', 'ADMIN'].includes(userStore.userInfo?.role))

async function load() {
  loading.value = true
  try {
    const r = await request.get('/materials', { params: { page: page.value, pageSize: pageSize.value, keyword: keyword.value } })
    rows.value = r.data.records
    total.value = r.data.total
  } finally { loading.value = false }
}

function openEdit(row) {
  Object.keys(editForm).forEach(k => delete editForm[k])
  if (row) {
    Object.assign(editForm, row, { enabledBool: row.enabled === 1, refPrice: row.masked ? 0 : Number(row.refPrice) })
  } else {
    Object.assign(editForm, { materialCode: 'M-' + (2000 + Math.floor(Math.random() * 700)), materialName: '', spec: '', unit: '件', safetyStock: 100, moq: 50, leadTimeDays: 7, refPrice: 50, enabledBool: true })
  }
  dialog.value = true
}

async function save() {
  saving.value = true
  try {
    const body = { ...editForm, enabled: editForm.enabledBool ? 1 : 0 }
    delete body.masked
    if (editForm.id) await request.put(`/materials/${editForm.id}`, body)
    else await request.post('/materials', body)
    ElMessage.success('已保存并触发库存预警异步重算')
    dialog.value = false
    load()
  } finally { saving.value = false }
}

onMounted(load)
</script>
