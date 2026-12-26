<template>
  <el-container style="height: 100vh">
    <el-aside width="228px" style="background:#0f172a; display:flex; flex-direction:column;">
      <div style="padding:18px 18px 14px; display:flex; align-items:center; gap:10px; border-bottom:1px solid rgba(255,255,255,0.08);">
        <div style="width:34px;height:34px;border-radius:9px;background:linear-gradient(135deg,#3b82f6,#2563eb);color:#fff;font-weight:800;display:flex;align-items:center;justify-content:center;font-size:18px;">链</div>
        <div>
          <div style="color:#fff; font-weight:700; font-size:14px; line-height:1.3;">供应链物料协同平台</div>
          <div style="color:#94a3b8; font-size:11px; margin-top:2px;">Spring Cloud + RocketMQ + LightGBM</div>
        </div>
      </div>
      <el-menu :default-active="activeMenu" router background-color="transparent" text-color="#cbd5e1" active-text-color="#ffffff" style="border-right:none; flex:1;">
        <el-menu-item v-for="m in menus" :key="m.path" :index="m.path" style="margin:3px 8px; border-radius:8px;">
          <el-icon><component :is="m.icon" /></el-icon>
          <span>{{ m.label }}</span>
        </el-menu-item>
      </el-menu>
      <div style="padding:12px 16px; color:#64748b; font-size:11px; border-top:1px solid rgba(255,255,255,0.06);">
        网关入口 :8080/api ｜ Nacos 注册发现<br/>数据隔离 · 价格脱敏 · 幂等可靠
      </div>
    </el-aside>

    <el-container>
      <el-header style="background:#fff; border-bottom:1px solid var(--sc-border); display:flex; align-items:center; justify-content:space-between; height:60px;">
        <div style="font-weight:600; font-size:15px;">{{ currentTitle }}</div>
        <div style="display:flex; align-items:center; gap:12px;">
          <el-tag type="primary" effect="light" size="small">当前角色：{{ roleLabel }}</el-tag>
          <span style="font-size:14px; font-weight:600;">{{ userStore.userInfo?.realName }}</span>
          <el-dropdown trigger="click" @command="switchAccount">
            <el-button size="small" type="primary" plain>
              切换演示身份<el-icon style="margin-left:4px;"><ArrowDown /></el-icon>
            </el-button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item v-for="a in demoAccounts" :key="a.username" :command="a.username" :disabled="userStore.userInfo?.username === a.username">
                  {{ a.label }}（{{ a.username }}）
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
          <el-button size="small" text type="danger" @click="logout">退出登录</el-button>
        </div>
      </el-header>
      <el-main style="padding:0; overflow-y:auto;">
        <router-view />
      </el-main>
    </el-container>
  </el-container>
</template>

<script setup>
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import request from '../api/request'
import { userStore, ROLE_NAMES } from '../store/user'

const route = useRoute()
const router = useRouter()
const switching = ref(false)

const demoAccounts = [
  { username: 'zhangwei', label: '张伟（计划员，申请人）' },
  { username: 'liufang', label: '刘芳（计划员，评审人）' },
  { username: 'lina', label: '李娜（采购员）' },
  { username: 'supplierA', label: '王经理（供应商A）' },
  { username: 'supplierB', label: '赵经理（供应商B）' },
  { username: 'admin', label: '系统管理员' }
]

const menuMap = {
  PLANNER: [
    { path: '/dashboard', label: '计划工作台', icon: 'Odometer' },
    { path: '/materials', label: '物料主数据', icon: 'Box' },
    { path: '/demands', label: '需求申请与评审', icon: 'DocumentAdd' },
    { path: '/forecast', label: '需求预测（机器学习）', icon: 'TrendCharts' },
    { path: '/inventory', label: '库存台账', icon: 'Warehouse' },
    { path: '/alerts', label: '缺料预警中心', icon: 'Warning' },
    { path: '/exports', label: '数据导出', icon: 'Download' },
    { path: '/mq-monitor', label: 'RocketMQ 同步演示台', icon: 'Connection' }
  ],
  BUYER: [
    { path: '/dashboard', label: '采购工作台', icon: 'Odometer' },
    { path: '/demand-pool', label: '待下单申请池', icon: 'ShoppingCartFull' },
    { path: '/orders', label: '采购订单管理', icon: 'Tickets' },
    { path: '/deliveries', label: '交付跟踪与签收', icon: 'Van' },
    { path: '/inventory', label: '库存台账查看', icon: 'Warehouse' },
    { path: '/demands', label: '申请进度查询', icon: 'Document' },
    { path: '/exports', label: '数据导出', icon: 'Download' },
    { path: '/mq-monitor', label: 'RocketMQ 同步演示台', icon: 'Connection' }
  ],
  SUPPLIER: [
    { path: '/dashboard', label: '供应商工作台', icon: 'Odometer' },
    { path: '/portal/orders', label: '我的采购订单', icon: 'Tickets' },
    { path: '/portal/deliveries', label: '发货通知管理（ASN）', icon: 'Van' },
    { path: '/exports', label: '导出本企业数据', icon: 'Download' },
    { path: '/mq-monitor', label: 'RocketMQ 演示台', icon: 'Connection' }
  ],
  ADMIN: [
    { path: '/dashboard', label: '管理工作台', icon: 'Odometer' },
    { path: '/admin/audit', label: '系统审计与导出审批', icon: 'Lock' },
    { path: '/materials', label: '物料与价格主数据', icon: 'Box' },
    { path: '/orders', label: '采购订单查看', icon: 'Tickets' },
    { path: '/exports', label: '数据导出', icon: 'Download' },
    { path: '/mq-monitor', label: 'RocketMQ 演示台', icon: 'Connection' }
  ]
}

const menus = computed(() => menuMap[userStore.userInfo?.role] || menuMap.PLANNER)
const activeMenu = computed(() => route.path)
const currentTitle = computed(() => menus.value.find(m => m.path === route.path)?.label || '工作台')
const roleLabel = computed(() => ROLE_NAMES[userStore.userInfo?.role] || '')

async function switchAccount(username) {
  if (switching.value) return
  switching.value = true
  try {
    const r = await request.post('/auth/login', { username, password: '123456' })
    userStore.setSession(r.data.token, r.data.userInfo)
    ElMessage.success(`已切换身份：${r.data.userInfo.realName}（${ROLE_NAMES[r.data.userInfo.role]}）`)
    await router.push('/dashboard')
  } finally {
    switching.value = false
  }
}

async function logout() {
  try { await request.post('/auth/logout') } catch (e) {}
  userStore.clear()
  router.push('/login')
}
</script>
