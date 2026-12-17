<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useAuth } from '@/lib/auth'
import { errorMessage, hospitalApi, type Cadre, type Service } from '@/lib/hospital'
import ServiceDetailsForm from '@/components/ServiceDetailsForm.vue'
import ShiftTypesEditor from '@/components/ShiftTypesEditor.vue'
import ServiceAgents from '@/components/ServiceAgents.vue'
import CycleEditor from '@/components/CycleEditor.vue'
import AppIcon from '@/components/AppIcon.vue'

// One service: its details (admins edit, its cadres read), its shift types and
// staffing, its agents and its work cycle (admins and its cadres manage them).

const route = useRoute()
const router = useRouter()
const { profile } = useAuth()
// @rule R-ACCESS-003 only admins edit the details; @rule R-ACCESS-006 only admins pick cadres
const isAdmin = computed(() => profile.value?.role === 'admin')

const id = computed(() => (route.name === 'service' ? String(route.params.id) : null))
const service = ref<Service | null>(null)
const cadres = ref<Cadre[] | null>(null)
const error = ref('')
const loading = ref(false)

type Tab = 'details' | 'shifts' | 'agents' | 'cycle'
const tabs: { key: Tab; label: string }[] = [
  { key: 'details', label: 'Informations' },
  { key: 'shifts', label: 'Postes et effectifs' },
  { key: 'agents', label: 'Agents' },
  { key: 'cycle', label: 'Cycle de travail' },
]
const tab = ref<Tab>('details')

watch(
  id,
  async (current) => {
    error.value = ''
    service.value = null
    tab.value = (route.query.tab as Tab) || 'details'
    loading.value = !!current
    try {
      const [s, c] = await Promise.all([
        current ? hospitalApi.service(current) : Promise.resolve(null),
        isAdmin.value ? hospitalApi.cadres() : Promise.resolve(null),
      ])
      service.value = s
      cadres.value = c
    } catch (e) {
      error.value = errorMessage(e)
    } finally {
      loading.value = false
    }
  },
  { immediate: true },
)

watch(tab, (t) => {
  if (id.value) void router.replace({ query: t === 'details' ? {} : { tab: t } })
})

async function saved(s: Service) {
  if (!id.value) {
    await router.replace({ name: 'service', params: { id: s.id }, query: { tab: 'shifts' } })
    return
  }
  service.value = s
}

async function deleted() {
  await router.replace({ name: 'establishment' })
}
</script>

<template>
  <div class="page">
    <RouterLink :to="{ name: isAdmin ? 'establishment' : 'services' }" class="back">
      <AppIcon name="chevron" :size="16" class="flip" /> {{ isAdmin ? 'Configuration de l’établissement' : 'Services' }}
    </RouterLink>

    <section class="page-head">
      <div>
        <h2 v-if="!id">Nouveau service</h2>
        <h2 v-else-if="service">
          {{ service.name }} <span class="badge">{{ service.code }}</span>
        </h2>
        <h2 v-else>Service</h2>
        <p v-if="!id">Renseignez ses informations ; vous définirez ensuite ses postes et ses agents.</p>
        <p v-else-if="service">Période de nuit {{ service.nightPeriod.replace('-', ' – ') }}</p>
      </div>
    </section>

    <p v-if="error" class="alert alert-danger">{{ error }}</p>
    <p v-else-if="loading" class="muted">Chargement…</p>

    <ServiceDetailsForm
      v-else-if="!id"
      :service="null"
      :readonly="!isAdmin"
      :cadres="cadres"
      :user-id="profile?.id ?? null"
      @saved="saved"
    />

    <template v-else-if="service">
      <nav class="tabs" aria-label="Sections du service">
        <button
          v-for="t in tabs"
          :key="t.key"
          type="button"
          class="tab"
          :class="{ active: tab === t.key }"
          :aria-current="tab === t.key ? 'page' : undefined"
          @click="tab = t.key"
        >
          {{ t.label }}
        </button>
      </nav>

      <ServiceDetailsForm
        v-if="tab === 'details'"
        :service="service"
        :readonly="!isAdmin"
        :cadres="cadres"
        :user-id="profile?.id ?? null"
        @saved="saved"
        @deleted="deleted"
      />
      <ShiftTypesEditor v-else-if="tab === 'shifts'" :service-id="service.id" />
      <ServiceAgents v-else-if="tab === 'agents'" :service-id="service.id" />
      <CycleEditor v-else :service-id="service.id" />
    </template>
  </div>
</template>

<style scoped>
.back {
  display: inline-flex;
  align-items: center;
  gap: var(--space-1);
  justify-self: start;
  margin-bottom: calc(-1 * var(--space-3));
  font-size: var(--text-sm);
  font-weight: var(--weight-medium);
  color: var(--text-secondary);
  text-decoration: none;
}

.back:hover {
  color: var(--text-primary);
}

.flip {
  transform: rotate(180deg);
}

h2 .badge {
  vertical-align: middle;
}
</style>
