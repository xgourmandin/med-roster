<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useAuth } from '@/lib/auth'
import {
  corpsLabels,
  corpsShortLabels,
  errorMessage,
  hospitalApi,
  statusLabels,
  teamLabels,
  workPatternLabels,
  type Agent,
  type Corps,
  type Service,
  type Team,
} from '@/lib/hospital'
import AgentFormDialog from '@/components/AgentFormDialog.vue'
import AddExistingAgentDialog from '@/components/AddExistingAgentDialog.vue'
import AppIcon from '@/components/AppIcon.vue'

// The agents of every service the user manages: all services for an admin,
// their own for a cadre de santé (R-ACCESS-002, R-ACCESS-007). The list is
// built from each service's agents, so it holds the same agents as the
// services' Agents tabs; agents without a service are not listed.

const route = useRoute()
const router = useRouter()
const { profile } = useAuth()
const isAdmin = computed(() => profile.value?.role === 'admin')
// @rule R-ACCESS-002 only the people who manage agents see them
const isManager = computed(() => !!profile.value && profile.value.role !== 'agent')

interface Row extends Agent {
  service: Service
}

const services = ref<Service[] | null>(null)
const rows = ref<Row[] | null>(null)
const error = ref('')
const notice = ref('')

async function load() {
  error.value = ''
  try {
    const list = (await hospitalApi.services()).sort((a, b) => a.name.localeCompare(b.name, 'fr'))
    const agents = await Promise.all(list.map((s) => hospitalApi.agents(s.id)))
    services.value = list
    rows.value = list
      .flatMap((s, i) => agents[i]!.map((a) => ({ ...a, service: s })))
      .sort((a, b) => a.lastName.localeCompare(b.lastName, 'fr') || a.firstName.localeCompare(b.firstName, 'fr'))
  } catch (e) {
    error.value = errorMessage(e)
  }
}
// The profile may arrive after the page: load once it says the user manages agents.
watch(
  isManager,
  (manager) => {
    if (manager && !rows.value) void load()
  },
  { immediate: true },
)

// --- Filters (kept in the address, so a filtered list can be shared) ---------

const search = ref(String(route.query.q ?? ''))
const serviceFilter = ref(String(route.query.service ?? ''))
const corpsFilter = ref<Corps | ''>((route.query.corps as Corps) ?? '')
const teamFilter = ref<Team | 'none' | ''>((route.query.team as Team) ?? '')

watch([search, serviceFilter, corpsFilter, teamFilter], ([q, service, corps, team]) => {
  const query: Record<string, string> = {}
  if (q) query.q = q
  if (service) query.service = service
  if (corps) query.corps = corps
  if (team) query.team = team
  void router.replace({ query })
})

function normalise(text: string): string {
  return text.normalize('NFD').replace(/\p{Diacritic}/gu, '').toLowerCase()
}

const filtered = computed(() => {
  const q = normalise(search.value.trim())
  return (rows.value ?? []).filter(
    (a) =>
      (!q || normalise(`${a.firstName} ${a.lastName} ${a.lastName} ${a.firstName} ${a.email}`).includes(q)) &&
      (!serviceFilter.value || a.service.id === serviceFilter.value) &&
      (!corpsFilter.value || a.corps === corpsFilter.value) &&
      (!teamFilter.value || (teamFilter.value === 'none' ? !a.team : a.team === teamFilter.value)),
  )
})

const filtering = computed(() => !!(search.value || serviceFilter.value || corpsFilter.value || teamFilter.value))

function clearFilters() {
  search.value = ''
  serviceFilter.value = ''
  corpsFilter.value = ''
  teamFilter.value = ''
}

// --- Figures -----------------------------------------------------------------

const stats = computed(() => {
  const all = rows.value ?? []
  const count = (p: (a: Row) => boolean) => all.filter(p).length
  return [
    {
      label: 'Agents',
      value: all.length,
      hint: `${services.value?.length ?? 0} service${(services.value?.length ?? 0) > 1 ? 's' : ''}`,
      icon: 'agents' as const,
    },
    { label: corpsLabels.infirmiers, value: count((a) => a.corps === 'infirmiers'), hint: 'IDE', icon: 'check' as const },
    {
      label: corpsLabels.aides_soignants,
      value: count((a) => a.corps === 'aides_soignants'),
      hint: 'AS',
      icon: 'check' as const,
    },
    {
      label: 'Équipe à renseigner',
      value: count((a) => !a.team),
      hint: 'Jour, nuit ou les deux',
      icon: 'alert' as const,
    },
  ]
})

// --- Dialogs -----------------------------------------------------------------

const editing = ref<Agent | null>(null)
const formOpen = ref(false)
const adding = ref(false)

/** A new agent goes in the filtered service, when there is one. */
const dialogServices = computed(() =>
  serviceFilter.value ? (services.value ?? []).filter((s) => s.id === serviceFilter.value) : (services.value ?? []),
)

function edit(a: Agent | null) {
  editing.value = a
  formOpen.value = true
}

async function saved(message: string) {
  notice.value = message
  formOpen.value = false
  adding.value = false
  await load()
}
</script>

<template>
  <div class="page">
    <section class="page-head">
      <div>
        <h2>Agents</h2>
        <p>
          {{
            isAdmin
              ? 'Les agents de tous les services de l’établissement.'
              : 'Les agents des services dont vous êtes responsable.'
          }}
        </p>
      </div>
      <div v-if="isManager && services && services.length" class="head-actions">
        <button class="btn btn-secondary" type="button" @click="adding = true">Ajouter un agent existant</button>
        <button class="btn btn-primary" type="button" @click="edit(null)">Nouvel agent</button>
      </div>
    </section>

    <p v-if="!isManager" class="alert alert-info">
      Cette page est réservée aux administrateurs et aux cadres de santé.
    </p>
    <template v-else>
      <p v-if="notice" class="alert alert-success">{{ notice }}</p>
      <p v-if="error" class="alert alert-danger">{{ error }}</p>

      <section v-if="rows" class="stats">
        <article v-for="stat in stats" :key="stat.label" class="card stat">
          <span class="stat-icon"><AppIcon :name="stat.icon" /></span>
          <div>
            <p class="stat-label">{{ stat.label }}</p>
            <p class="stat-value">{{ stat.value }}</p>
            <p class="stat-hint">{{ stat.hint }}</p>
          </div>
        </article>
      </section>

      <article class="card">
        <header class="card-head filters">
          <div class="field search">
            <label for="f-q" class="sr-only">Rechercher</label>
            <input
              id="f-q"
              v-model="search"
              class="input"
              type="search"
              placeholder="Rechercher un nom ou une adresse e-mail"
              autocomplete="off"
            />
          </div>
          <div class="field">
            <label for="f-service" class="sr-only">Service</label>
            <select id="f-service" v-model="serviceFilter" class="input">
              <option value="">Tous les services</option>
              <option v-for="s in services" :key="s.id" :value="s.id">{{ s.name }}</option>
            </select>
          </div>
          <div class="field">
            <label for="f-corps" class="sr-only">Corps</label>
            <select id="f-corps" v-model="corpsFilter" class="input">
              <option value="">Tous les corps</option>
              <option v-for="(label, code) in corpsLabels" :key="code" :value="code">{{ label }}</option>
            </select>
          </div>
          <div class="field">
            <label for="f-team" class="sr-only">Équipe</label>
            <select id="f-team" v-model="teamFilter" class="input">
              <option value="">Toutes les équipes</option>
              <option v-for="(label, code) in teamLabels" :key="code" :value="code">{{ label }}</option>
              <option value="none">Non renseignée</option>
            </select>
          </div>
        </header>

        <p v-if="!rows && !error" class="card-body muted">Chargement…</p>
        <p v-else-if="services && services.length === 0" class="empty">
          {{
            isAdmin
              ? 'Aucun service pour l’instant : créez un service avant d’y ajouter des agents.'
              : 'Aucun service ne vous est confié.'
          }}
        </p>
        <p v-else-if="rows && rows.length === 0" class="empty">Aucun agent pour l’instant.</p>
        <div v-else-if="rows && filtered.length === 0" class="empty">
          Aucun agent ne correspond à ces filtres.
          <button class="btn btn-ghost btn-sm" type="button" @click="clearFilters">Effacer les filtres</button>
        </div>
        <div v-else-if="rows" class="table-wrap">
          <table class="table">
            <thead>
              <tr>
                <th scope="col">Agent</th>
                <th scope="col">Service</th>
                <th scope="col">Corps</th>
                <th scope="col">Équipe</th>
                <th scope="col">Rythme</th>
                <th scope="col">Temps de travail</th>
                <th scope="col"><span class="sr-only">Actions</span></th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="a in filtered" :key="a.id">
                <td>
                  <span class="who">{{ a.firstName }} {{ a.lastName }}</span>
                  <span class="email">{{ a.email }}</span>
                </td>
                <td>
                  <RouterLink :to="{ name: 'service', params: { id: a.service.id }, query: { tab: 'agents' } }" class="service">
                    {{ a.service.name }}
                  </RouterLink>
                </td>
                <td>
                  <span v-if="a.corps" class="badge badge-primary" :title="corpsLabels[a.corps]">{{
                    corpsShortLabels[a.corps]
                  }}</span>
                </td>
                <td><span :class="{ muted: !a.team }">{{ a.team ? teamLabels[a.team] : 'Non renseignée' }}</span></td>
                <td>
                  <span :class="{ muted: !a.workPattern }">{{
                    a.workPattern ? workPatternLabels[a.workPattern] : 'Non renseigné'
                  }}</span>
                </td>
                <td>
                  {{ a.fullTime ? 'Temps plein' : 'Temps partiel' }}
                  <span v-if="a.status" class="badge">{{ statusLabels[a.status] }}</span>
                </td>
                <td class="num">
                  <button class="btn btn-ghost btn-sm" type="button" @click="edit(a)">Modifier</button>
                </td>
              </tr>
            </tbody>
          </table>
          <p v-if="filtering" class="count">{{ filtered.length }} agent{{ filtered.length > 1 ? 's' : '' }} sur {{ rows.length }}</p>
        </div>
      </article>
    </template>

    <AgentFormDialog v-if="formOpen" :agent="editing" :services="dialogServices" @close="formOpen = false" @saved="saved" />
    <AddExistingAgentDialog v-if="adding" :services="dialogServices" @close="adding = false" @saved="saved" />
  </div>
</template>

<style scoped>
.head-actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
}

.filters {
  display: grid;
  grid-template-columns: minmax(220px, 2fr) repeat(3, minmax(160px, 1fr));
  align-items: center;
}

@media (max-width: 900px) {
  .filters {
    grid-template-columns: 1fr 1fr;
  }

  .search {
    grid-column: 1 / -1;
  }
}

.who {
  display: block;
  font-weight: var(--weight-medium);
}

.email {
  font-size: var(--text-xs);
  color: var(--text-secondary);
}

.service {
  color: var(--text-primary);
  text-decoration: none;
}

.service:hover {
  color: var(--color-primary-700);
}

.count {
  padding: var(--space-3) var(--space-5);
  border-top: 1px solid var(--border);
  font-size: var(--text-xs);
  color: var(--text-secondary);
}

.empty .btn {
  margin-left: var(--space-2);
}
</style>
