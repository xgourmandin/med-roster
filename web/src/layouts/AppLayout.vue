<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { signOut, useAuth } from '@/lib/auth'
import { initials, roleLabels } from '@/lib/labels'
import AppIcon, { type IconName } from '@/components/AppIcon.vue'
import BrandMark from '@/components/BrandMark.vue'

interface NavItem {
  label: string
  icon: IconName
  to?: string
  /** Active on its own page only, not on the pages below it. */
  exact?: boolean
}

const route = useRoute()
const router = useRouter()
const { profile, email, displayName } = useAuth()

// Entries without a page yet show where features will land.
// @rule R-ACCESS-005 agents cannot see services, so no Services entry for them
const nav = computed<NavItem[]>(() => [
  { label: 'Tableau de bord', icon: 'dashboard', to: '/', exact: true },
  // @rule R-ACCESS-002 agents are managed by admins and cadres de santé
  ...(profile.value && profile.value.role !== 'agent'
    ? [
        { label: 'Services', icon: 'services', to: '/services' } as NavItem,
        { label: 'Agents', icon: 'agents', to: '/agents' } as NavItem,
      ]
    : []),
  { label: 'Plannings', icon: 'calendar' },
])
// @rule R-SERVICE-011 @rule R-ACCESS-001 only an admin configures the establishment
const secondaryNav = computed<NavItem[]>(() =>
  profile.value?.role === 'admin' ? [{ label: 'Configuration', icon: 'settings', to: '/etablissement' }] : [],
)

const sidebarOpen = ref(false)
const menuOpen = ref(false)
watch(
  () => route.fullPath,
  () => {
    sidebarOpen.value = false
    menuOpen.value = false
  },
)

const roleLabel = computed(() => (profile.value ? roleLabels[profile.value.role] : ''))
const avatar = computed(() => initials(displayName.value))

async function logout() {
  await signOut()
  await router.replace({ name: 'login' })
}
</script>

<template>
  <div class="shell" :class="{ 'sidebar-open': sidebarOpen }">
    <aside class="sidebar" aria-label="Navigation principale">
      <div class="sidebar-head">
        <RouterLink to="/" class="brand-link"><BrandMark /></RouterLink>
        <button class="btn btn-ghost icon-btn close" type="button" @click="sidebarOpen = false">
          <AppIcon name="close" /><span class="sr-only">Fermer le menu</span>
        </button>
      </div>

      <nav class="nav">
        <p class="nav-section">Pilotage</p>
        <template v-for="item in nav" :key="item.label">
          <RouterLink
            v-if="item.to"
            :to="item.to"
            class="nav-item"
            :exact-active-class="item.exact ? 'active' : ''"
            :active-class="item.exact ? '' : 'active'"
          >
            <AppIcon :name="item.icon" /> {{ item.label }}
          </RouterLink>
          <span v-else class="nav-item disabled" aria-disabled="true">
            <AppIcon :name="item.icon" /> {{ item.label }} <span class="badge soon">Bientôt</span>
          </span>
        </template>

        <template v-if="secondaryNav.length">
          <p class="nav-section">Établissement</p>
          <RouterLink v-for="item in secondaryNav" :key="item.label" :to="item.to!" class="nav-item" active-class="active">
            <AppIcon :name="item.icon" /> {{ item.label }}
          </RouterLink>
        </template>
      </nav>
    </aside>

    <div class="backdrop" @click="sidebarOpen = false" />

    <div class="main">
      <header class="topbar">
        <button class="btn btn-ghost icon-btn burger" type="button" @click="sidebarOpen = true">
          <AppIcon name="menu" /><span class="sr-only">Ouvrir le menu</span>
        </button>
        <h1 class="page-title">{{ route.meta.title }}</h1>

        <div class="user-menu">
          <button
            class="user-trigger"
            type="button"
            :aria-expanded="menuOpen"
            aria-haspopup="menu"
            @click="menuOpen = !menuOpen"
          >
            <span class="avatar small">{{ avatar }}</span>
            <span class="trigger-name">{{ displayName }}</span>
          </button>
          <div v-if="menuOpen" class="menu card" role="menu">
            <div class="menu-head">
              <span class="who-name">{{ displayName }}</span>
              <span class="menu-email">{{ email }}</span>
              <span v-if="roleLabel" class="badge badge-primary">{{ roleLabel }}</span>
            </div>
            <button class="menu-item" type="button" role="menuitem" @click="logout">
              <AppIcon name="logout" :size="18" /> Se déconnecter
            </button>
          </div>
        </div>
      </header>

      <main class="content">
        <RouterView />
      </main>
    </div>
  </div>
</template>

<style scoped>
.shell {
  display: grid;
  grid-template-columns: var(--sidebar-width) minmax(0, 1fr);
  min-height: 100vh;
}

/* Sidebar */

.sidebar {
  position: sticky;
  top: 0;
  display: flex;
  flex-direction: column;
  height: 100vh;
  background: var(--bg-sidebar);
  border-right: 1px solid var(--border);
}

.sidebar-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  height: var(--topbar-height);
  padding: 0 var(--space-5);
}

.brand-link {
  text-decoration: none;
}

.nav {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: 2px;
  padding: var(--space-2) var(--space-3);
  overflow-y: auto;
}

.nav-section {
  margin: var(--space-5) var(--space-3) var(--space-2);
  font-size: var(--text-xs);
  font-weight: var(--weight-semibold);
  letter-spacing: 0.06em;
  text-transform: uppercase;
  color: var(--text-muted);
}

.nav-section:first-child {
  margin-top: var(--space-2);
}

.nav-item {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  height: 40px;
  padding: 0 var(--space-3);
  border-radius: var(--radius-md);
  font-size: var(--text-sm);
  font-weight: var(--weight-medium);
  color: var(--text-secondary);
  text-decoration: none;
  transition:
    background var(--transition),
    color var(--transition);
}

.nav-item:hover:not(.disabled) {
  background: var(--bg-subtle);
  color: var(--text-primary);
}

.nav-item.active {
  background: var(--color-primary-50);
  color: var(--color-primary-700);
}

.nav-item.disabled {
  color: var(--text-muted);
  cursor: default;
}

.soon {
  margin-left: auto;
  font-size: 0.6875rem;
}

.avatar {
  display: grid;
  flex: none;
  place-items: center;
  width: 36px;
  height: 36px;
  border-radius: var(--radius-full);
  background: var(--color-primary-100);
  color: var(--color-primary-800);
  font-size: var(--text-sm);
  font-weight: var(--weight-semibold);
}

.avatar.small {
  width: 32px;
  height: 32px;
  font-size: var(--text-xs);
}

.who-name {
  overflow: hidden;
  font-size: var(--text-sm);
  font-weight: var(--weight-semibold);
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* Top bar */

.main {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.topbar {
  position: sticky;
  top: 0;
  z-index: 10;
  display: flex;
  align-items: center;
  gap: var(--space-3);
  height: var(--topbar-height);
  padding: 0 var(--space-8);
  background: color-mix(in srgb, var(--bg-app) 85%, transparent);
  backdrop-filter: blur(8px);
  border-bottom: 1px solid var(--border);
}

.page-title {
  font-size: var(--text-lg);
}

.icon-btn {
  width: 40px;
  padding: 0;
}

.burger,
.close {
  display: none;
}

.user-menu {
  position: relative;
  margin-left: auto;
}

.user-trigger {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  padding: var(--space-1) var(--space-3) var(--space-1) var(--space-1);
  border: 1px solid var(--border);
  border-radius: var(--radius-full);
  background: var(--bg-surface);
  font: inherit;
  font-size: var(--text-sm);
  font-weight: var(--weight-medium);
  color: var(--text-primary);
  cursor: pointer;
}

.user-trigger:hover {
  border-color: var(--border-strong);
}

.menu {
  position: absolute;
  top: calc(100% + var(--space-2));
  right: 0;
  width: 260px;
  padding: var(--space-2);
  box-shadow: var(--shadow-lg);
}

.menu-head {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--space-1);
  padding: var(--space-3);
  border-bottom: 1px solid var(--border);
  margin-bottom: var(--space-2);
}

.menu-email {
  font-size: var(--text-xs);
  color: var(--text-secondary);
}

.menu-item {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  width: 100%;
  padding: var(--space-2) var(--space-3);
  border: 0;
  border-radius: var(--radius-sm);
  background: transparent;
  font: inherit;
  font-size: var(--text-sm);
  color: var(--text-primary);
  cursor: pointer;
}

.menu-item:hover {
  background: var(--bg-subtle);
}

.content {
  width: 100%;
  max-width: var(--content-max-width);
  padding: var(--space-8);
}

.backdrop {
  display: none;
}

/* Narrow screens: the sidebar becomes a drawer. */

@media (max-width: 960px) {
  .shell {
    grid-template-columns: minmax(0, 1fr);
  }

  .sidebar {
    position: fixed;
    inset: 0 auto 0 0;
    z-index: 30;
    width: var(--sidebar-width);
    transform: translateX(-100%);
    transition: transform var(--transition);
  }

  .sidebar-open .sidebar {
    transform: none;
    box-shadow: var(--shadow-lg);
  }

  .sidebar-open .backdrop {
    position: fixed;
    inset: 0;
    z-index: 20;
    display: block;
    background: rgb(15 23 42 / 0.4);
  }

  .burger,
  .close {
    display: inline-flex;
  }

  .topbar,
  .content {
    padding-left: var(--space-4);
    padding-right: var(--space-4);
  }

  .trigger-name {
    display: none;
  }

  .user-trigger {
    padding-right: var(--space-1);
  }
}
</style>
