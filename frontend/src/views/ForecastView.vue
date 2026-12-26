<template>
  <div class="page-wrap">
    <div class="page-header">
      <div>
        <h2 class="page-title">需求预测（LightGBM 机器学习 + 多模型对比）</h2>
        <p class="page-sub">demand-service 拉取 inventory-service 月度出库序列 → OpenFeign 调用 Python FastAPI LightGBM 微服务 → Resilience4j 5s 超时熔断保护。</p>
      </div>
      <div class="toolbar" style="margin:0;">
        <el-select v-model="materialId" style="width:230px" @change="loadAnalysis">
          <el-option v-for="m in materials" :key="m.id" :label="`${m.materialCode} ${m.materialName}`" :value="m.id" />
        </el-select>
        <el-input-number v-model="windowMonths" :min="2" :max="12" style="width:120px" @change="loadAnalysis" title="移动平均窗口 k" />
        <el-button type="primary" plain :loading="loading" @click="loadAnalysis">刷新分析</el-button>
        <el-button v-if="isPlannerOrAdmin" type="primary" :loading="savingRun" @click="runForecast">重新执行预测并留档</el-button>
      </div>
    </div>

    <el-alert v-if="vo?.degraded" type="warning" show-icon :closable="false" style="margin-bottom:16px"
      title="Resilience4j 熔断降级已触发（HTTP 200 正常返回，业务不中断）"
      :description="(vo.degradeReason || '') + '。当前仅展示本地 SMA/WMA 兜底建议；重启 Python ML 服务后约 15 秒半开窗口自动恢复。'" />

    <el-alert v-else type="success" show-icon :closable="false" style="margin-bottom:16px"
      title="机器学习微服务在线（forecast-service :8000）"
      description="LightGBM 使用 7 维特征（lag1/2/3、3月滚动均值、月份 sin/cos 周期、趋势序号），滚动样本外 Walk-forward 回测指标 MAE / RMSE / WAPE（严防数据泄漏，WAPE 防零需求除零）。" />

    <div class="card-grid" style="grid-template-columns: repeat(4, 1fr);" v-if="vo">
      <div v-for="m in modelCards" :key="m.key" class="model-card" :class="{ rec: vo.recommendedModel === m.code && m.data?.available, unavail: !m.data?.available }">
        <div class="model-title">
          <span>{{ m.title }}</span>
          <el-tag v-if="vo.recommendedModel === m.code && m.data?.available" type="success" size="small" effect="dark">推荐模型</el-tag>
          <el-tag v-else-if="!m.data?.available" type="info" size="small">降级/不可用</el-tag>
        </div>
        <template v-if="m.data?.available">
          <div class="model-qty">{{ m.data.predictQty }} <small style="font-size:14px; font-weight:500; color:#6b7280">{{ vo.unit }}</small></div>
          <div class="model-metrics">
            回测 WAPE：<b style="color:#111827">{{ m.data.wape ?? '-' }}%</b><br/>
            MAE：{{ m.data.mae ?? '-' }} ｜ RMSE：{{ m.data.rmse ?? '-' }}<br/>
            版本：<span class="mono">{{ m.data.modelVersion }}</span>
          </div>
          <div v-if="m.data.fallbackReason" class="muted" style="margin-top:6px; color:#d97706;">{{ m.data.fallbackReason }}</div>
        </template>
        <template v-else>
          <div style="font-size:20px; font-weight:700; color:#9ca3af; margin:18px 0 10px;">不可用</div>
          <div class="muted" style="line-height:1.6; min-height:56px;">{{ m.data?.fallbackReason || '已跳过' }}</div>
        </template>
        <el-button v-if="isPlanner" style="width:100%; margin-top:12px;" size="small" :type="vo.recommendedModel === m.code ? 'primary' : 'default'" plain
          :disabled="!m.data?.available" @click="adopt(m)">
          采纳为申请草稿
        </el-button>
      </div>
    </div>

    <el-row :gutter="16" v-if="vo">
      <el-col :span="15">
        <el-card shadow="never">
          <template #header>
            <div style="display:flex; justify-content:space-between; align-items:center;">
              <b>历史月度领料出库序列 vs 下月预测（{{ vo.forecastMonth }}）</b>
              <span class="muted">预测窗口：近 {{ vo.windowMonths }} 月滑动基线</span>
            </div>
          </template>
          <svg :viewBox="`0 0 ${chartW} ${chartH}`" style="width:100%; height:auto; display:block;">
            <line v-for="g in gridLines" :key="g.y" x1="54" :x2="chartW - 20" :y1="g.y" :y2="g.y" stroke="#f1f5f9" />
            <text v-for="g in gridLines" :key="'t'+g.y" x="46" :y="g.y + 4" text-anchor="end" font-size="11" fill="#64748b">{{ g.label }}</text>
            <!-- 历史折线 -->
            <polyline :points="linePoints" fill="none" stroke="#2563eb" stroke-width="2.6" />
            <circle v-for="(p, i) in pts" :key="i" :cx="p.x" :cy="p.y" r="3.5" fill="#fff" stroke="#2563eb" stroke-width="2" />
            <!-- 预测参考虚线 -->
            <line v-if="recQty" :x1="pts[pts.length-1]?.x" :x2="nextX" :y1="yOf(recQty)" :y2="yOf(recQty)" stroke="#16a34a" stroke-width="2" stroke-dasharray="5 4" />
            <circle v-if="recQty" :cx="nextX" :cy="yOf(recQty)" r="6" fill="#16a34a" />
            <text v-if="recQty" :x="nextX - 4" :y="yOf(recQty) - 12" text-anchor="end" font-size="12" font-weight="700" fill="#15803d">{{ vo.recommendedModel }}: {{ recQty }}</text>
            <!-- 横轴标签（稀疏显示） -->
            <text v-for="(p, i) in pts" :key="'l'+i" v-show="i % 3 === 0 || i === pts.length - 1" :x="p.x" :y="chartH - 14" text-anchor="middle" font-size="10.5" fill="#64748b">{{ (vo.monthlyUsage[i]?.month || '').slice(5) }}月</text>
          </svg>
          <div style="font-size:12px; color:#64748b; display:flex; gap:20px; margin-top:4px;">
            <span><i style="display:inline-block;width:16px;height:3px;background:#2563eb;vertical-align:middle;margin-right:4px;"></i>历史真实领料出库</span>
            <span><i style="display:inline-block;width:16px;height:3px;background:#16a34a;vertical-align:middle;margin-right:4px;"></i>推荐模型预测值（{{ vo.forecastMonth }}）</span>
          </div>
        </el-card>
      </el-col>
      <el-col :span="9">
        <el-card shadow="never" style="height:100%;">
          <template #header><b>LightGBM 特征重要性 Top5（可解释性）</b></template>
          <template v-if="vo.featureImportance?.length">
            <div v-for="f in vo.featureImportance" :key="f.feature" class="imp-row">
              <span style="width:150px; font-size:12px;">{{ f.label || f.feature }}</span>
              <div class="imp-bar"><div class="imp-fill" :style="{ width: Math.min(100, f.importance) + '%' }"></div></div>
              <b style="width:54px; text-align:right;">{{ f.importance }}%</b>
            </div>
          </template>
          <el-empty v-else description="降级模式下无机器学习特征重要性" :image-size="60" />
          <el-divider style="margin:12px 0;" />
          <div style="font-size:12px; color:#64748b; line-height:1.7;">{{ vo.limitations }}</div>
        </el-card>
      </el-col>
    </el-row>

    <el-card shadow="never" style="margin-top:16px;">
      <template #header><b>预测留档记录（db_demand.forecast_record 实时查询）</b></template>
      <el-table :data="records" size="small" border stripe>
        <el-table-column prop="id" label="ID" width="70" />
        <el-table-column label="模型" width="140">
          <template #default="{ row }"><b>{{ row.modelName }}</b></template>
        </el-table-column>
        <el-table-column prop="forecastMonth" label="预测目标月" width="105" />
        <el-table-column prop="predictQty" label="预测数量" width="110" />
        <el-table-column prop="wape" label="回测 WAPE(%)" width="120" />
        <el-table-column label="模型版本" min-width="160">
          <template #default="{ row }">
            <span class="mono">{{ row.modelVersion }}</span>
            <el-tag v-if="row.modelVersion === 'fallback'" type="warning" size="small" style="margin-left:6px">降级留档</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="createdAt" label="留档时间" width="180">
          <template #default="{ row }">{{ String(row.createdAt || '').replace('T', ' ') }}</template>
        </el-table-column>
      </el-table>
    </el-card>

    <!-- 采纳生成草稿弹窗 -->
    <el-dialog v-model="adoptDialog" title="采纳预测建议 → 生成需求申请草稿（Human-in-the-loop）" width="480px">
      <el-form label-width="100px">
        <el-form-item label="预测参考值">{{ adoptObj?.predictQty }} {{ vo?.unit }}</el-form-item>
        <el-form-item label="申请数量">
          <el-input-number v-model="adoptQty" :min="1" style="width:200px" />
          <div class="muted">可人工调整后提交（系统绝不自动审批或下单）</div>
        </el-form-item>
        <el-form-item label="期望到货日">
          <el-date-picker v-model="adoptDate" type="date" value-format="YYYY-MM-DD" />
        </el-form-item>
        <el-form-item label="申请事由">
          <el-input v-model="adoptReason" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="adoptDialog = false">取消</el-button>
        <el-button type="primary" :loading="adoptSaving" @click="submitAdopt">生成 DRAFT 草稿</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import request from '../api/request'
import { userStore } from '../store/user'

const router = useRouter()
const materials = ref([])
const materialId = ref(1)
const windowMonths = ref(3)
const vo = ref(null)
const records = ref([])
const loading = ref(false)
const savingRun = ref(false)
const lastRunRecordId = ref(null)

const adoptDialog = ref(false)
const adoptObj = ref(null)
const adoptQty = ref(100)
const adoptDate = ref('')
const adoptReason = ref('')
const adoptSaving = ref(false)

const isPlanner = computed(() => userStore.userInfo?.role === 'PLANNER')
const isPlannerOrAdmin = computed(() => ['PLANNER', 'ADMIN'].includes(userStore.userInfo?.role))

const modelCards = computed(() => {
  const v = vo.value
  if (!v) return []
  return [
    { key: 'lightgbm', code: 'LIGHTGBM', title: 'LightGBM（机器学习主模型）', data: v.lightgbm },
    { key: 'holtWinters', code: 'HOLT_WINTERS', title: 'Holt-Winters（季节平滑）', data: v.holtWinters },
    { key: 'sma', code: 'SMA', title: 'SMA 简单移动平均', data: v.sma },
    { key: 'wma', code: 'WMA', title: 'WMA 加权移动平均', data: v.wma }
  ]
})

const chartW = 760
const chartH = 280
const recObj = computed(() => {
  const v = vo.value
  if (!v) return null
  return ({ LIGHTGBM: v.lightgbm, HOLT_WINTERS: v.holtWinters, SMA: v.sma, WMA: v.wma })[v.recommendedModel] || v.wma
})
const recQty = computed(() => recObj.value?.available ? Number(recObj.value.predictQty) : null)
const maxVal = computed(() => {
  if (!vo.value) return 100
  const arr = (vo.value.monthlyUsage || []).map(x => Number(x.qty))
  if (recQty.value) arr.push(recQty.value)
  return Math.max(...arr, 10) * 1.15
})
function yOf(val) { return chartH - 42 - (Number(val) / maxVal.value) * (chartH - 70) }
const pts = computed(() => {
  if (!vo.value) return []
  const list = vo.value.monthlyUsage || []
  if (!list.length) return []
  return list.map((m, i) => ({ x: 64 + i * ((chartW - 110) / Math.max(list.length, 1)), y: yOf(m.qty) }))
})
const nextX = computed(() => pts.value.length ? pts.value[pts.value.length - 1].x + (chartW - 110) / Math.max(pts.value.length, 1) : 680)
const linePoints = computed(() => pts.value.map(p => `${p.x.toFixed(1)},${p.y.toFixed(1)}`).join(' '))
const gridLines = computed(() => [0, 0.25, 0.5, 0.75, 1].map(r => ({ y: yOf(maxVal.value / 1.15 * r), label: Math.round(maxVal.value / 1.15 * r) })))

async function loadAnalysis() {
  loading.value = true
  try {
    const r = await request.get(`/forecasts/${materialId.value}/analysis`, { params: { windowMonths: windowMonths.value, forceRetrain: false } })
    vo.value = r.data
  } finally { loading.value = false }
  loadRecords()
}

async function loadRecords() {
  try {
    const r = await request.get('/forecasts/records', { params: { materialId: materialId.value, limit: 15 } })
    records.value = r.data || []
  } catch (e) {}
}

async function runForecast() {
  savingRun.value = true
  try {
    const r = await request.post(`/forecasts/${materialId.value}/run`, { windowMonths: windowMonths.value, forceRetrain: true })
    const first = r.data.records?.[0]
    lastRunRecordId.value = first?.id || null
    ElMessage.success(r.message || '预测已留档')
    await loadAnalysis()
  } finally { savingRun.value = false }
}

function adopt(m) {
  adoptObj.value = m.data
  adoptQty.value = Math.max(1, Math.round(Number(m.data.predictQty)))
  const d = new Date(Date.now() + 14 * 86400000).toISOString().slice(0, 10)
  adoptDate.value = d
  adoptReason.value = `采纳 ${m.code} 模型预测补货建议（${vo.value.forecastMonth} 预测 ${m.data.predictQty} ${vo.value.unit}）`
  adoptDialog.value = true
}

async function submitAdopt() {
  adoptSaving.value = true
  try {
    const r = await request.post('/demands', {
      reason: adoptReason.value,
      expectedDate: adoptDate.value,
      forecastRecordId: lastRunRecordId.value || undefined,
      submitNow: false,
      items: [{ materialId: materialId.value, quantity: adoptQty.value }]
    })
    ElMessage.success(`草稿 ${r.data.applyNo} 已生成（状态 DRAFT）！即将跳转到需求申请页`)
    adoptDialog.value = false
    setTimeout(() => router.push('/demands'), 700)
  } finally { adoptSaving.value = false }
}

onMounted(async () => {
  const m = await request.get('/materials', { params: { enabled: 1, pageSize: 100 } })
  materials.value = m.data.records || []
  if (materials.value.length) materialId.value = materials.value[0].id
  loadAnalysis()
})
</script>
