import { reactive } from 'vue'

const savedToken = sessionStorage.getItem('sc_token') || ''
const savedUser = JSON.parse(sessionStorage.getItem('sc_user') || 'null')

export const userStore = reactive({
  token: savedToken,
  userInfo: savedUser,
  setSession(token, userInfo) {
    this.token = token
    this.userInfo = userInfo
    sessionStorage.setItem('sc_token', token)
    sessionStorage.setItem('sc_user', JSON.stringify(userInfo))
  },
  clear() {
    this.token = ''
    this.userInfo = null
    sessionStorage.removeItem('sc_token')
    sessionStorage.removeItem('sc_user')
  }
})

export const ROLE_NAMES = {
  PLANNER: '计划员',
  BUYER: '采购员',
  SUPPLIER: '供应商',
  ADMIN: '管理员'
}
