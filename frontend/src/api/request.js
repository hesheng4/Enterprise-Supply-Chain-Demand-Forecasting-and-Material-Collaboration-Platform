import axios from 'axios'
import { ElMessage } from 'element-plus'
import { userStore } from '../store/user'

const request = axios.create({
  baseURL: '/api',
  timeout: 20000
})

request.interceptors.request.use(config => {
  if (userStore.token) {
    config.headers.Authorization = `Bearer ${userStore.token}`
  }
  return config
})

request.interceptors.response.use(
  response => {
    if (response.config.responseType === 'blob') return response
    const res = response.data
    if (res && res.code === 0) return res
    const err = res || { code: -1, message: '操作失败' }
    ElMessage.error(err.message || '操作失败')
    return Promise.reject(err)
  },
  async error => {
    const resp = error.response
    let data = resp?.data
    // 下载接口异常时后端返回的 JSON 可能被包成 blob，解析还原成 JSON 便于展示错误码
    if (data instanceof Blob && data.type && data.type.includes('application/json')) {
      try { data = JSON.parse(await data.text()) } catch (e) {}
    }
    const code = data?.code
    const msg = data?.message || error.message || '网络异常或网关未连接'
    if (resp?.status === 401 && !String(error.config?.url || '').includes('/auth/login')) {
      userStore.clear()
      if (!location.hash.includes('/login')) location.hash = '#/login'
    }
    // 业务规则冲突由页面选择弹窗精细展示时传 silent: true
    if (!error.config?.silent) {
      ElMessage({ type: resp?.status === 403 ? 'warning' : 'error', message: `[${code ?? resp?.status ?? '-'}] ${msg}`, duration: 4200 })
    }
    return Promise.reject(data || { code: resp?.status, message: msg })
  }
)

export async function downloadExportFile(id, fileName = 'export.xlsx') {
  try {
    const resp = await request.get(`/exports/${id}/download`, { responseType: 'blob', silent: true })
    const url = window.URL.createObjectURL(resp.data)
    const a = document.createElement('a')
    a.href = url
    a.download = fileName
    document.body.appendChild(a)
    a.click()
    a.remove()
    window.URL.revokeObjectURL(url)
    ElMessage.success('文件已下载（已通过归属、审批状态与 SHA-256 完整性校验）')
  } catch (err) {
    let info = err
    if (err instanceof Blob) {
      try { info = JSON.parse(await err.text()) } catch (e) {}
    } else if (err && err.message && !err.code && err.data) {
      info = err.data
    }
    ElMessage.error(`[${info?.code ?? '-'}] ${info?.message || '下载失败'}`)
    throw info
  }
}

export default request
