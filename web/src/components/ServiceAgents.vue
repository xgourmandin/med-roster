<script setup lang="ts">
import { onMounted, ref } from 'vue'
import {
  corpsLabels,
  corpsShortLabels,
  errorMessage,
  hospitalApi,
  statusLabels,
  teamLabels,
  workPatternLabels,
  type Agent,
} from '@/lib/hospital'
import AgentFormDialog from '@/components/AgentFormDialog.vue'
import AddExistingAgentDialog from '@/components/AddExistingAgentDialog.vue'

// The agents of a service, managed by admins and the service's cadres de santé
// (R-ACCESS-002, R-ACCESS-007): a new agent (who gets a sign-in account), or an
// existing agent found by e-mail. The API applies the rules on who may move
// whom and which facts are mandatory.

const props = defineProps<{ serviceId: string }>()

const agents = ref<Agent[] | null>(null)
const loadError = ref('')
const notice = ref('')

async function load() {
  try {
    agents.value = (await hospitalApi.agents(props.serviceId)).sort(
      (a, b) => a.lastName.localeCompare(b.lastName, 'fr') || a.firstName.localeCompare(b.firstName, 'fr'),
    )
  } catch (e) {
    loadError.value = errorMessage(e)
  }
}
onMounted(load)

const editing = ref<Agent | null>(null)
const formOpen = ref(false)
const adding = ref(false)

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
  <article class="card">
    <header class="card-head">
      <div>
        <h3>Agents du service</h3>
        <p>Les agents dont les plannings seront calculés, avec leur corps, leur équipe et leur rythme.</p>
      </div>
      <div class="head-actions">
        <button class="btn btn-secondary" type="button" @click="adding = true">Ajouter un agent existant</button>
        <button class="btn btn-primary" type="button" @click="edit(null)">Nouvel agent</button>
      </div>
    </header>

    <p v-if="notice" class="card-body"><span class="alert alert-success notice">{{ notice }}</span></p>
    <p v-if="loadError" class="card-body"><span class="alert alert-danger">{{ loadError }}</span></p>
    <p v-else-if="!agents" class="card-body muted">Chargement…</p>
    <p v-else-if="agents.length === 0" class="empty">Aucun agent dans ce service.</p>
    <div v-else class="table-wrap">
      <table class="table">
        <thead>
          <tr>
            <th scope="col">Agent</th>
            <th scope="col">Corps</th>
            <th scope="col">Équipe</th>
            <th scope="col">Rythme</th>
            <th scope="col">Temps de travail</th>
            <th scope="col"><span class="sr-only">Actions</span></th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="a in agents" :key="a.id">
            <td>
              <span class="who">{{ a.firstName }} {{ a.lastName }}</span>
              <span class="email">{{ a.email }}</span>
            </td>
            <td>
              <span v-if="a.corps" class="badge badge-primary" :title="corpsLabels[a.corps]">{{ corpsShortLabels[a.corps] }}</span>
            </td>
            <td><span :class="{ muted: !a.team }">{{ a.team ? teamLabels[a.team] : 'Non renseignée' }}</span></td>
            <td>
              <span :class="{ muted: !a.workPattern }">{{ a.workPattern ? workPatternLabels[a.workPattern] : 'Non renseigné' }}</span>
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
    </div>
  </article>

  <AgentFormDialog v-if="formOpen" :agent="editing" :service-id="serviceId" @close="formOpen = false" @saved="saved" />
  <AddExistingAgentDialog v-if="adding" :service-id="serviceId" @close="adding = false" @saved="saved" />
</template>

<style scoped>
.head-actions {
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: var(--space-2);
}

.notice {
  display: block;
}

.who {
  display: block;
  font-weight: var(--weight-medium);
}

.email {
  font-size: var(--text-xs);
  color: var(--text-secondary);
}
</style>
