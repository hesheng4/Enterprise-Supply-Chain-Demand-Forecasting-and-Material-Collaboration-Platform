<template>
  <div class="page-wrap">
    <div class="page-header">
      <div>
        <h2 class="page-title">{{ title }}</h2>
        <p class="page-sub">{{ sub }}</p>
      </div>
    </div>

    <!-- 计划员工作台 -->
    <template v-if="role === 'PLANNER'">
      <div class="card-grid">
        <div class="stat-card" style="cursor:pointer" @click="$router.push('/alerts?status=OPEN')">
          <div class="stat-label">未关闭缺料预警</div>
          <div class="stat-value" style="color:#dc2626">{{ openAlerts.length }}</div>
          <div class="stat-label">点击查看缺料预警中心 →</div>
        </div>
        <div class="stat-card" style="cursor:pointer" @click="$router.push('/demands?status=PENDING')">
          <div class="stat-label">待评审需求申请</div>
          <div class="stat-value">{{ pendingDemands.length }}</div>
          <div class="stat-label">含本人提交不可自审测试单 →</div>
        </div>
        <div class="stat-card" style="cursor:pointer" @click="$router.push('/forecast')">
          <div class="stat-label">机器学习需求预测</div>
          <div class="stat-value" style="color:#2563eb; font-size:22px">LightGBM</div>
          <div class="stat-label">四模型 WAPE 对比与特征重要性 →</div>
        </div>
      </div>
      <el-card shadow="never">
        <template #header><b>快捷业务入口</b></template>
        <el-space wrap>
          <el-button type="primary" @click="$router.push('/forecast')">查看机器学习预测</el-button>
          <el-button type="success" @click="$router.push('/demands')">新建/评审需求申请</el-button>
          <el-button type="warning" @click="$router.push('/alerts')">处理缺料预警</el-button>
          <el-button @click="$router.push('/inventory')">查看库存与领料出库</el-button>
          <el-button @click="$router.push('/mq-monitor')">进入 RocketMQ 演示台</el-button>
        </el-space>
      </el-card>
    </template>

    <!-- 采购员工作台 -->
    <template v-else-if="role === 'BUYER'">
      <div class="card-grid">
        <div class="stat-card" style="cursor:pointer" @click="$router.push('/demand-pool')">
          <div class="stat-label">待下单申请明细行</div>
          <div class="stat-value" style="color:#2563eb">{{ poolItemsCount }}</div>
          <div class="stat-label">进入待下单申请池核价下单 →</div>
        </div>
        <div class="stat-card" style="cursor:pointer" @click="$router.push('/orders?status=DISPUTED')">
          <div class="stat-label">交期异议待处理</div>
          <div class="stat-value" style="color:#ea580c">{{ disputedOrders }}</div>
          <div class="stat-label">处理供应商改期申请 →</div>
        </div>
        <div class="stat-card" style="cursor:pointer" @click="$router.push('/deliveries')">
          <div class="stat-label">在途待签收送货单</div>
          <div class="stat-value" style="color:#16a34a">{{ openDeliveries }}</div>
          <div class="stat-label">到货签收（异步入库） →</div>
        </div>
      </div>
    </template>

    <!-- 供应商工作台 -->
    <template v-else-if="role === 'SUPPLIER'">
      <el-alert type="success" :closable="false" show-icon style="margin-bottom:16px"
        :title="`${dash.supplierName || ''} · 供应商协同门户（数据强制隔离）`"
        description="您仅能查看属于本企业的采购订单与自身成交价格，内部参考价、其他供应商报价和评审意见在接口返回中根本不包含。" />
      <div class="card-grid">
        <div class="stat-card" style="cursor:pointer" @click="$router.push('/portal/orders')">
          <div class="stat-label">待确认订单</div>
          <div class="stat-value" style="color:#d97706">{{ dash.pendingConfirmCount || 0 }}</div>
          <div class="stat-label">点击确认交期或提交异议 →</div>
        </div>
        <div class="stat-card" style="cursor:pointer" @click="$router.push('/portal/orders')">
          <div class="stat-label">交期异议协商中</div>
          <div class="stat-value" style="color:#ea580c">{{ dash.disputedCount || 0 }}</div>
        </div>
        <div class="stat-card" style="cursor:pointer" @click="$router.push('/portal/deliveries')">
          <div class="stat-label">已确认待发货</div>
          <div class="stat-value" style="color:#16a34a">{{ dash.confirmedToShipCount || 0 }}</div>
          <div class="stat-label">前往创建 ASN 发货单 →</div>
        </div>
        <div class="stat-card" style="cursor:pointer" @click="$router.push('/portal/deliveries')">
          <div class="stat-label">在途运输 ASN</div>
          <div class="stat-value">{{ dash.inTransitAsnCount || 0 }}</div>
        </div>
      </div>
    </template>

    <!-- 管理员工作台 -->
    <template v-else>
      <div class="card-grid">
        <div class="stat-card"><div class="stat-label">系统账号总数</div><div class="stat-value">{{ dash.totalUsers || 0 }}</div></div>
        <div class="stat-card"><div class="stat-label">启用供应商</div><div class="stat-value">{{ dash.activeSuppliers || 0 }}</div></div>
        <div class="stat-card" style="cursor:pointer" @click="$router.push('/admin/audit')">
          <div class="stat-label">待审批价格导出（S01）</div>
          <div class="stat-value" style="color:#ea580c">{{ dash.pendingExportApprovals || 0 }}</div>
          <div class="stat-label">前往审批处理 →</div>
        </div>
        <div class="stat-card"><div class="stat-label">今日安全拦截次数</div><div class="stat-value" style="color:#dc2626">{{ dash.todaySecurityBlocks || 0 }}</div></div>
      </div>
      <el-card shadow="never">
        <template #header><b>今日操作记录</b></template>
        <div class="stat-value" style="font-size:26px">{{ dash.todayOpCount || 0 }}</div>
        <el-button type="primary" style="margin-top:10px;" @click="$router.push('/admin/audit')">查看操作日志与越权审计</el-button>
      </el-card>
    </template>
  </div>
</template>

<script setup>
import { ref, computed, onMounted } from 'vue'
import request from '../api/request'
import { userStore } from '../store/user'

const role = computed(() => userStore.userInfo?.role)
const openAlerts = ref([])
const pendingDemands = ref([])
const poolItemsCount = ref(0)
const disputedOrders = ref(0)
const openDeliveries = ref(0)
const dash = ref({})

const title = computed(() => ({ PLANNER: `计划工作台 · ${userStore.userInfo?.realName}`, BUYER: `采购工作台 · ${userStore.userInfo?.realName}`, SUPPLIER: '供应商协同工作台', ADMIN: '系统管理工作台' }[role.value] || '工作台'))
const sub = computed(() => '所有数据实时来自后端微服务（Spring Cloud Gateway :8080 → Nacos 路由服务）')

onMounted(async () => {
  try {
    if (role.value === 'PLANNER') {
      const [a, d] = await Promise.all([
        request.get('/alerts', { params: { status: 'OPEN', pageSize: 50 } }),
        request.get('/demands', { params: { status: 'PENDING', pageSize: 50 } })
      ])
      openAlerts.value = a.data.records || []
      pendingDemands.value = d.data.records || []
    } else if (role.value === 'BUYER') {
      const [pool, dis, del] = await Promise.all([
        request.get('/demands', { params: { status: 'APPROVED', remainingOnly: true, pageSize: 100 } }),
        request.get('/orders', { params: { status: 'DISPUTED', pageSize: 50 } }),
        request.get('/deliveries', { params: { status: 'SHIPPED', pageSize: 50 } })
      ])
      poolItemsCount.value = (pool.data.records || []).reduce((s, d) => s + (d.items?.length || 0), 0)
      disputedOrders.value = dis.data.total || 0
      openDeliveries.value = del.data.total || 0
    } else if (role.value === 'SUPPLIER') {
      dash.value = (await request.get('/portal/dashboard')).data
    } else {
      dash.value = (await request.get('/audit/summary')).data
    }
  } catch (e) {}
})
</script>
