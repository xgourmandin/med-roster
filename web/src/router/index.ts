import { createRouter, createWebHistory } from 'vue-router'
import { isSignedIn } from '@/lib/auth'
import { authRedirect } from './guard'
import AppLayout from '@/layouts/AppLayout.vue'
import LoginView from '@/views/LoginView.vue'

declare module 'vue-router' {
  interface RouteMeta {
    /** Reachable without being signed in. */
    public?: boolean
    /** Page title shown in the top bar and the browser tab. */
    title?: string
  }
}

export const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/login', name: 'login', component: LoginView, meta: { public: true, title: 'Connexion' } },
    {
      path: '/',
      component: AppLayout,
      children: [
        {
          path: '',
          name: 'dashboard',
          component: () => import('@/views/DashboardView.vue'),
          meta: { title: 'Tableau de bord' },
        },
        {
          path: 'etablissement',
          name: 'establishment',
          component: () => import('@/views/EstablishmentView.vue'),
          meta: { title: 'Établissement' },
        },
        {
          path: 'services',
          name: 'services',
          component: () => import('@/views/ServicesView.vue'),
          meta: { title: 'Services' },
        },
        {
          path: 'services/nouveau',
          name: 'service-new',
          component: () => import('@/views/ServiceView.vue'),
          meta: { title: 'Nouveau service' },
        },
        {
          path: 'agents',
          name: 'agents',
          component: () => import('@/views/AgentsView.vue'),
          meta: { title: 'Agents' },
        },
        {
          path: 'services/:id',
          name: 'service',
          component: () => import('@/views/ServiceView.vue'),
          meta: { title: 'Service' },
        },
      ],
    },
    {
      path: '/:pathMatch(.*)*',
      name: 'not-found',
      component: () => import('@/views/NotFoundView.vue'),
      meta: { public: true, title: 'Page introuvable' },
    },
  ],
})

router.beforeEach((to) => authRedirect(to, isSignedIn()))

router.afterEach((to) => {
  document.title = to.meta.title ? `${to.meta.title} · MedRoster` : 'MedRoster'
})
