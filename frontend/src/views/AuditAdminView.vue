<template>
  <div class="page-wrap">
    <div class="page-header">
      <div>
        <h2 class="page-title">系统审计、导出审批与账号管理（管理员）</h2>
        <p class="page-sub">S01 敏感价格导出审批、越权拦截日志追踪、用户启停与角色分配（全部写入 operation_log 可追溯）。</p>
      </div>
      <el-button @click="loadAll">刷新全部</el-button>
    </div>

    <el-tabs v-model="tab">
      <el-tab-pane label="S01 导出审批" name="approve">
        <el-card shadow="never">
          <el-table :data="pendingExports" border stripe>
            <el-table-column prop="exportNo" label="导出单号" width="185" />
            <el-table-column prop="userName" label="申请人" width="100" />
            <el-table-column prop="exportType" label="导出类型" width="100" />
            <el-table-column prop="rowCount" label="行数" width="85" />
            <el-table-column prop="maskRule" label="脱敏规则" width="175" />
            <el-table-column label="操作" width="170">
              <template #default="{ row }">
                <el-button size="small" type="success" @click="approve(row, 'APPROVED')">批准放行</el-button>
                <el-button size="small" type="danger" plain @click="approve(row, 'REJECTED')">驳回</el-button>
              </template>
            </el-table-column>
          </el-table>
          <el-empty v-if="!pendingExports.length" description="当前没有待审批的导出任务（可用开关 audit.export.approve-all-price 开启全部含价审批）" :image-size="70" />
        </el-card>
      </el-tab-pane>

      <el-tab-pane label="操作与越权审计日志" name="logs">
        <el-card shadow="never">
          <div class="toolbar">
            <el-input v-model="actionFilter" placeholder="按动作筛选，如：越权 / 评审 / 导出" clearable style="width:260px" @keyup.enter="loadLogs" />
            <el-button type="primary" @click="loadLogs">查询日志</el-button>
          </div>
          <el-table :data="logs" border stripe size="small">
            <el-table-column prop="id" label="ID" width="65" />
            <el-table-column label="用户（角色）" width="200">
              <template #default="{ row }">
                <b>{{ row.userName }}</b> <el-tag size="small" effect="plain">{{ row.role }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="动作" width="185">
              <template #default="{ row }">
                <el-tag size="small" :type="isSecurity(row.action) ? 'danger' : 'info'" effect="light">{{ row.action }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="detail" label="详情" min-width="300" show-overflow-tooltip />
            <el-table-column prop="traceId" label="TraceId" width="100"><template #default="{ row }"><span class="mono">{{ row.traceId || '-' }}</span></template></el-table-column>
            <el-table-column label="时间" width="165"><template #default="{ row }">{{ String(row.createdAt || '').replace('T', ' ') }}</template></el-table-column>
          </el-table>
          <el-pagination style="margin-top:12px; justify-content:flex-end" layout="total, prev, pager, next" :total="logTotal" :page-size="10" v-model:current-page="logPage" @current-change="loadLogs" />
        </el-card>
      </el-tab-pane>

      <el-tab-pane label="用户与供应商账号" name="users">
        <el-card shadow="never">
          <div class="toolbar"><el-button type="primary" @click="openUserDialog">+ 新建账号</el-button></div>
          <el-table :data="users" border stripe size="small">
            <el-table-column prop="id" label="ID" width="60" />
            <el-table-column prop="username" label="用户名" width="130" />
            <el-table-column prop="realName" label="姓名/联系人" width="160" />
            <el-table-column prop="role" label="角色" width="110" />
            <el-table-column prop="supplierName" label="所属供应商" min-width="170"><template #default="{ row }">{{ row.supplierName || '-' }}</template></el-table-column>
            <el-table-column label="状态" width="90"><template #default="{ row }"><el-tag size="small" :type="row.status === 1 ? 'success' : 'info'">{{ row.status === 1 ? '启用' : '停用' }}</el-tag></template></el-table-column>
            <el-table-column label="操作" width="110">
              <template #default="{ row }">
                <el-button size="small" link :type="row.status === 1 ? 'danger' : 'success'" @click="toggleStatus(row)">{{ row.status === 1 ? '停用' : '启用' }}</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-card>
      </el-tab-pane>
    </el-tabs>

    <el-dialog v-model="userDialog" title="新建系统账号" width="460px">
      <el-form label-width="95px">
        <el-form-item label="用户名"><el-input v-model="userForm.username" /></el-form-item>
        <el-form-item label="姓名"><el-input v-model="userForm.realName" /></el-form-item>
        <el-form-item label="角色">
          <el-select v-model="userForm.role" style="width:100%">
            <el-option label="计划员 PLANNER" value="PLANNER" /><el-option label="采购员 BUYER" value="BUYER" />
            <el-option label="供应商 SUPPLIER" value="SUPPLIER" /><el-option label="管理员 ADMIN" value="ADMIN" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="userForm.role === 'SUPPLIER'" label="所属供应商">
          <el-select v-model="userForm.supplierId" style="width:100%">
            <el-option v-for="s in suppliers" :key="s.id" :label="s.supplierName" :value="s.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="初始密码"><el-input v-model="userForm.password" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="userDialog = false">取消</el-button>
        <el-button type="primary" @click="saveUser">创建</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, reactive, onMounted } from 'vue'
import { ElMessage } from 'element-plus'
import request from '../api/request'

const tab = ref('approve')
const pendingExports = ref([])
const logs = ref([])
const logTotal = ref(0)
const logPage = ref(1)
const actionFilter = ref('')
const users = ref([])
const suppliers = ref([])
const userDialog = ref(false)
const userForm = reactive({ username: '', realName: '', role: 'PLANNER', supplierId: null, password: '123456' })

function isSecurity(a) { return a && (a.includes('越权') || a.includes('拦截')) }

async function loadAll() {
  try {
    const p = await request.get('/exports', { params: { status: 'PENDING', pageSize: 50 } })
    pendingExports.value = p.data.records || []
  } catch (e) {}
  loadLogs()
  const u = await request.get('/users', { params: { pageSize: 100 } })
  users.value = u.data.records || []
  const s = await request.get('/suppliers')
  suppliers.value = s.data || []
}

async function loadLogs() {
  const r = await request.get('/audit/operations', { params: { page: logPage.value, pageSize: 10, action: actionFilter.value || undefined } })
  logs.value = r.data.records || []
  logTotal.value = r.data.total || 0
}

async function approve(row, decision) {
  await request.post(`/exports/${row.id}/approve`, { decision })
  ElMessage.success(`已${decision === 'APPROVED' ? '批准' : '驳回'}导出 ${row.exportNo}`)
  loadAll()
}

async function toggleStatus(row) {
  await request.put(`/users/${row.id}/status`, { status: row.status === 1 ? 0 : 1 })
  ElMessage.success('账号状态已更新')
  loadAll()
}

function openUserDialog() {
  Object.assign(userForm, { username: '', realName: '', role: 'PLANNER', supplierId: suppliers.value[0]?.id || null, password: '123456' })
  userDialog.value = true
}

async function saveUser() {
  await request.post('/users', { ...userForm })
  ElMessage.success('账号已创建（BCrypt 加密存储密码）')
  userDialog.value = false
  loadAll()
}

onMounted(loadAll)
</script>
