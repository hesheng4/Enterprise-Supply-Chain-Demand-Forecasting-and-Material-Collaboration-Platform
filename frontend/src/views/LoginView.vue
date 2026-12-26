<template>
  <div class="login-bg">
    <div class="login-panel">
      <div style="display:flex; flex-direction:column; justify-content:center;">
        <div style="display:inline-flex; align-items:center; gap:10px;">
          <div style="width:44px;height:44px;border-radius:11px;background:#2563eb;color:#fff;font-weight:800;font-size:23px;display:flex;align-items:center;justify-content:center;">链</div>
          <h1 style="font-size:22px; margin:0;">企业供应链需求预测与物料协同平台</h1>
        </div>
        <p style="color:var(--sc-muted); margin-top:14px; line-height:1.7; font-size:14px;">
          基于 Spring Cloud 微服务（Nacos + Gateway + OpenFeign + Resilience4j）与 RocketMQ 可靠消息协同构建，集成 LightGBM 机器学习预测微服务。
        </p>
        <div style="margin-top:18px;">
          <div v-for="f in features" :key="f" style="display:flex; align-items:center; gap:8px; margin:9px 0; font-size:13px; color:#374151;">
            <el-icon color="#16a34a"><CircleCheckFilled /></el-icon><span>{{ f }}</span>
          </div>
        </div>
        <el-alert style="margin-top:18px;" type="info" :closable="false" show-icon
          title="安全与合规特性开箱可验"
          description="角色权限拦截、供应商跨企业隔离（IDOR）、计划员价格脱敏（***）、不可自审（40901）、乐观锁（40902）、幂等防重、超发超收与负库存拦截均在后端强制执行。" />
      </div>

      <div>
        <h3 style="margin:0 0 4px; font-size:17px;">演示账号一键登录</h3>
        <p class="muted" style="margin-bottom:12px;">点击下方任意身份直接登录（密码统一为 123456），右上角可随时切换角色验证权限隔离。</p>
        <div style="display:grid; grid-template-columns: 1fr 1fr; gap:8px;">
          <div v-for="a in accounts" :key="a.username" class="account-chip" :class="{ active: form.username === a.username }" @click="quickLogin(a)">
            <div style="font-weight:600;">{{ a.label }}</div>
            <div class="muted" style="margin-top:2px;">{{ a.desc }}</div>
          </div>
        </div>

        <el-divider style="margin:16px 0;">或手动输入账号密码</el-divider>
        <el-form :model="form" label-position="top" @submit.prevent="manualLogin">
          <el-form-item label="用户名">
            <el-input v-model="form.username" size="large" placeholder="请输入用户名" />
          </el-form-item>
          <el-form-item label="密码">
            <el-input v-model="form.password" size="large" type="password" show-password placeholder="默认 123456" @keyup.enter="manualLogin" />
          </el-form-item>
          <el-button type="primary" size="large" style="width:100%;" :loading="loading" @click="manualLogin">登 录 平 台</el-button>
        </el-form>
      </div>
    </div>
  </div>
</template>

<script setup>
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import request from '../api/request'
import { userStore } from '../store/user'

const router = useRouter()
const loading = ref(false)
const form = reactive({ username: 'zhangwei', password: '123456' })

const accounts = [
  { username: 'zhangwei', label: '张伟（计划员）', desc: '可建申请/预测，不可自审' },
  { username: 'liufang', label: '刘芳（计划员）', desc: '可评审他人申请' },
  { username: 'lina', label: '李娜（采购员）', desc: '核价下单/处理异议/签收' },
  { username: 'supplierA', label: '王经理（供应商A）', desc: '仅见本企业订单与报价' },
  { username: 'supplierB', label: '赵经理（供应商B）', desc: '越权隔离对照组' },
  { username: 'admin', label: '系统管理员', desc: '用户/导出审批/审计' }
]

const features = [
  'Spring Cloud Gateway 统一入口，微服务双重 JWT 验签与 Feign 身份透传',
  'RocketMQ + Outbox 异步核销额度 / 异步入库，Broker 宕机不丢单',
  'LightGBM + Holt-Winters + SMA/WMA 四模型对比与 Resilience4j 熔断降级',
  'EasyExcel 敏感价格导出脱敏、S01 审批下载与 SHA-256 完整性审计'
]

async function doLogin() {
  loading.value = true
  try {
    const r = await request.post('/auth/login', { ...form })
    userStore.setSession(r.data.token, r.data.userInfo)
    ElMessage.success(`欢迎，${r.data.userInfo.realName}！`)
    router.push('/dashboard')
  } catch (e) {
    // 错误提示已在拦截器给出
  } finally {
    loading.value = false
  }
}

function quickLogin(a) {
  form.username = a.username
  form.password = '123456'
  doLogin()
}

function manualLogin() {
  doLogin()
}
</script>
