import { createRouter, createWebHashHistory } from 'vue-router'
import { userStore } from '../store/user'

const routes = [
  { path: '/login', component: () => import('../views/LoginView.vue') },
  {
    path: '/',
    component: () => import('../layout/MainLayout.vue'),
    redirect: '/dashboard',
    children: [
      { path: 'dashboard', component: () => import('../views/DashboardView.vue') },
      { path: 'materials', component: () => import('../views/MaterialsView.vue'), meta: { roles: ['PLANNER', 'BUYER', 'ADMIN'] } },
      { path: 'demands', component: () => import('../views/DemandsView.vue'), meta: { roles: ['PLANNER', 'BUYER', 'ADMIN'] } },
      { path: 'demand-pool', component: () => import('../views/DemandPoolView.vue'), meta: { roles: ['BUYER'] } },
      { path: 'forecast', component: () => import('../views/ForecastView.vue'), meta: { roles: ['PLANNER', 'BUYER', 'ADMIN'] } },
      { path: 'inventory', component: () => import('../views/InventoryView.vue'), meta: { roles: ['PLANNER', 'BUYER', 'ADMIN'] } },
      { path: 'alerts', component: () => import('../views/AlertsView.vue'), meta: { roles: ['PLANNER', 'BUYER', 'ADMIN'] } },
      { path: 'orders', component: () => import('../views/OrdersView.vue'), meta: { roles: ['BUYER', 'ADMIN', 'PLANNER'] } },
      { path: 'deliveries', component: () => import('../views/DeliveriesView.vue'), meta: { roles: ['PLANNER', 'BUYER', 'ADMIN'] } },
      { path: 'portal/orders', component: () => import('../views/PortalOrdersView.vue'), meta: { roles: ['SUPPLIER'] } },
      { path: 'portal/deliveries', component: () => import('../views/PortalDeliveriesView.vue'), meta: { roles: ['SUPPLIER'] } },
      { path: 'exports', component: () => import('../views/ExportsView.vue') },
      { path: 'admin/audit', component: () => import('../views/AuditAdminView.vue'), meta: { roles: ['ADMIN'] } },
      { path: 'mq-monitor', component: () => import('../views/MqMonitorView.vue') }
    ]
  }
]

const router = createRouter({ history: createWebHashHistory(), routes })

router.beforeEach(to => {
  if (to.path === '/login') return true
  if (!userStore.token) return { path: '/login' }
  const allowed = to.meta?.roles
  if (allowed && !allowed.includes(userStore.userInfo?.role)) {
    return { path: '/dashboard' }
  }
  return true
})

export default router
