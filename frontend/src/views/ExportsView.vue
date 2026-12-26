<template>
  <div class="page-wrap">
    <div class="page-header">
      <div>
        <h2 class="page-title">数据导出（敏感价格脱敏 + 审批审计）</h2>
        <p class="page-sub">导出的数据由各源微服务按调用者角色在源端脱敏后返回，EasyExcel 生成带水印文件并记录 SHA-256；价格导出可配置 S01 审批。</p>
      </div>
    </div>

    <el-card shadow="never" style="margin-bottom:16px;">
      <template #header><b>新建数据导出</b></template>
      <div class="toolbar" style="margin:0;">
        <el-select v-model="form.exportType" style="width:220px">
          <el-option v-for="t in allowedTypes" :key="t.v" :label="t.l" :value="t.v" />
        </el-select>
        <el-select v-model="statusFilter" placeholder="单据状态筛选（可选）" clearable style="width:200px">
          <el-option label="已确认 CONFIRMED" value="CONFIRMED" /><el-option label="待确认 PENDING_CONFIRM" value="PENDING_CONFIRM" /><el-option label="已通过 APPROVED" value="APPROVED" /><el-option label="已完成 COMPLETED" value="COMPLETED" />
        </el-select>
        <el-checkbox v-model="form.includeFullReconcile">包含完整汇总对账明细（触发 S01）</el-checkbox>
        <el-button type="primary" :loading="creating" @click="doExport">生成导出文件</el-button>
      </div>
      <div v-if="role === 'PLANNER'" class="muted" style="margin-top:8px;">当前计划员导出：Excel 内所有单价与金额单元格写入的就是 ***（后端脱敏，非颜色打码）。</div>
      <div v-if="role === 'SUPPLIER'" class="muted" style="margin-top:8px;">当前供应商导出：仅支持本企业 PO 或 DELIVERY，且强制过滤本企业 supplier_id。</div>
    </el-card>

    <el-card shadow="never">
      <template #header><b>导出任务列表</b></template>
      <el-table :data="rows" border stripe>
        <el-table-column prop="exportNo" label="导出单号" width="180" />
        <el-table-column prop="userName" label="导出人" width="90" />
        <el-table-column prop="exportType" label="类型" width="95" />
        <el-table-column prop="maskRule" label="脱敏规则" width="170"><template #default="{ row }"><span class="mono">{{ row.maskRule }}</span></template></el-table-column>
        <el-table-column prop="rowCount" label="行数" width="80" />
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag size="small" :type="row.status === 'READY' ? 'success' : (row.status === 'PENDING' ? 'warning' : 'danger')">{{ row.status }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="SHA-256（前12位）" width="135"><template #default="{ row }"><span class="mono">{{ (row.fileSha256 || '').slice(0,12) }}…</span></template></el-table-column>
        <el-table-column label="下载次数" width="85"><template #default="{ row }">{{ row.downloadedCount }}</template></el-table-column>
        <el-table-column label="操作" width="120">
          <template #default="{ row }">
            <el-button v-if="row.status === 'READY'" size="small" type="primary" link @click="download(row)">下载 Excel</el-button>
            <el-tooltip v-else content="需管理员审批通过后才能下载（40303）"><span class="muted">待审批/不可用</span></el-tooltip>
          </template>
        </el-table-column>
      </el-table>
      <el-pagination style="margin-top:12px; justify-content:flex-end" layout="total, prev, pager, next" :total="total" :page-size="10" v-model:current-page="page" @current-change="load" />
    </el-card>
  </div>
</template>

<script setup>
import { ref, reactive, computed, onMounted } from 'vue'
import { ElMessage } from 'element-plus'
import request, { downloadExportFile } from '../api/request'
import { userStore } from '../store/user'

const creating = ref(false)
const rows = ref([])
const total = ref(0)
const page = ref(1)
const statusFilter = ref('')
const form = reactive({ exportType: 'PO', includeFullReconcile: false })

const role = computed(() => userStore.userInfo?.role)
const allowedTypes = computed(() => {
  if (role.value === 'SUPPLIER') return [{ v: 'PO', l: '采购订单（本企业）' }, { v: 'DELIVERY', l: '送货单（本企业）' }]
  return [
    { v: 'PO', l: '采购订单（含价格）' }, { v: 'DELIVERY', l: '送货与签收单' },
    { v: 'INVENTORY', l: '库存台账' }, { v: 'DEMAND', l: '需求申请汇总' }
  ]
})

async function doExport() {
  creating.value = true
  try {
    const r = await request.post('/exports', {
      exportType: form.exportType,
      includeFullReconcile: form.includeFullReconcile,
      queryCondition: statusFilter.value ? { status: statusFilter.value } : {}
    })
    ElMessage({ type: r.data.needApprove ? 'warning' : 'success', message: r.message, duration: 4500 })
    load()
  } finally { creating.value = false }
}

async function load() {
  const r = await request.get('/exports', { params: { page: page.value, pageSize: 10 } })
  rows.value = r.data.records || []
  total.value = r.data.total || 0
}

function download(row) {
  downloadExportFile(row.id, `${row.exportNo}.xlsx`)
}

onMounted(load)
</script>
