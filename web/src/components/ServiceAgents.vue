<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import {
  corpsLabels,
  corpsShortLabels,
  errorMessage,
  hospitalApi,
  statusLabels,
  teamLabels,
  workPatternLabels,
  type Agent,
  type AgentInput,
} from '@/lib/hospital'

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

// --- New or edited agent ----------------------------------------------------

function blank(): AgentInput {
  return {
    firstName: '',
    lastName: '',
    email: '',
    team: null,
    workPattern: null,
    corps: null,
    fullTime: true,
    status: null,
    timeCountedInDays: null,
  }
}

const editing = ref<Agent | null>(null)
const open = ref(false)
const form = reactive<AgentInput>(blank())
const saving = ref(false)
const formError = ref('')

function edit(a: Agent | null) {
  editing.value = a
  const { id: _id, serviceId: _s, ...input } = a ?? { id: '', serviceId: null, ...blank() }
  Object.assign(form, input)
  formError.value = ''
  open.value = true
}

async function save() {
  saving.value = true
  formError.value = ''
  const input: AgentInput = {
    ...form,
    firstName: form.firstName.trim(),
    lastName: form.lastName.trim(),
    email: form.email.trim(),
  }
  try {
    if (editing.value) {
      await hospitalApi.updateAgent(editing.value.id, input)
      notice.value = `${input.firstName} ${input.lastName} a été mis à jour.`
    } else {
      await hospitalApi.createAgent(props.serviceId, input)
      notice.value = `${input.firstName} ${input.lastName} a été ajouté au service ; un compte de connexion a été créé.`
    }
    open.value = false
    await load()
  } catch (e) {
    formError.value = errorMessage(e)
  } finally {
    saving.value = false
  }
}

// --- Existing agent, by e-mail ---------------------------------------------

const adding = ref(false)
const existingEmail = ref('')
const addError = ref('')

async function addExisting() {
  addError.value = ''
  try {
    const result = await hospitalApi.addExistingAgent(props.serviceId, existingEmail.value.trim())
    const who = `${result.agent.firstName} ${result.agent.lastName}`
    notice.value = result.changed ? `${who} a rejoint le service.` : `${who} fait déjà partie du service.`
    adding.value = false
    existingEmail.value = ''
    await load()
  } catch (e) {
    addError.value = errorMessage(e)
  }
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

  <div v-if="open" class="dialog-backdrop" @click.self="open = false">
    <form class="dialog card" role="dialog" aria-labelledby="agent-title" @submit.prevent="save">
      <header class="card-head">
        <div>
          <h3 id="agent-title">{{ editing ? `Modifier ${editing.firstName} ${editing.lastName}` : 'Nouvel agent' }}</h3>
          <p v-if="!editing">L’agent pourra se connecter avec son adresse e-mail.</p>
        </div>
      </header>
      <div class="card-body body">
        <div class="form-grid two">
          <div class="field">
            <label for="a-first" class="required">Prénom</label>
            <input id="a-first" v-model="form.firstName" class="input" autocomplete="off" />
          </div>
          <div class="field">
            <label for="a-last" class="required">Nom</label>
            <input id="a-last" v-model="form.lastName" class="input" autocomplete="off" />
          </div>
          <div class="field wide">
            <label for="a-email" class="required">Adresse e-mail</label>
            <input id="a-email" v-model="form.email" type="email" class="input" autocomplete="off" />
          </div>
          <div class="field">
            <label for="a-corps" class="required">Corps</label>
            <select id="a-corps" v-model="form.corps" class="input">
              <option :value="null" disabled>Choisir…</option>
              <option v-for="(label, code) in corpsLabels" :key="code" :value="code">{{ label }}</option>
            </select>
          </div>
          <div class="field">
            <label for="a-team">Équipe</label>
            <select id="a-team" v-model="form.team" class="input">
              <option :value="null">Non renseignée</option>
              <option v-for="(label, code) in teamLabels" :key="code" :value="code">{{ label }}</option>
            </select>
          </div>
          <div class="field">
            <label for="a-pattern">Rythme de travail</label>
            <select id="a-pattern" v-model="form.workPattern" class="input">
              <option :value="null">Non renseigné</option>
              <option v-for="(label, code) in workPatternLabels" :key="code" :value="code">{{ label }}</option>
            </select>
          </div>
          <div class="field">
            <label for="a-status">Situation particulière</label>
            <select id="a-status" v-model="form.status" class="input">
              <option :value="null">Aucune</option>
              <option v-for="(label, code) in statusLabels" :key="code" :value="code">{{ label }}</option>
            </select>
          </div>
          <div class="field">
            <label for="a-days">Temps décompté en jours</label>
            <select id="a-days" v-model="form.timeCountedInDays" class="input">
              <option :value="null">Non renseigné</option>
              <option :value="true">Oui</option>
              <option :value="false">Non</option>
            </select>
          </div>
          <label class="check-row full-time">
            <input v-model="form.fullTime" type="checkbox" />
            <span>Temps plein</span>
          </label>
        </div>
        <p v-if="formError" class="alert alert-danger">{{ formError }}</p>
      </div>
      <footer class="card-foot">
        <button class="btn btn-secondary" type="button" @click="open = false">Annuler</button>
        <button class="btn btn-primary" type="submit" :disabled="saving">
          {{ saving ? 'Enregistrement…' : editing ? 'Enregistrer' : 'Ajouter l’agent' }}
        </button>
      </footer>
    </form>
  </div>

  <div v-if="adding" class="dialog-backdrop" @click.self="adding = false">
    <form class="dialog card" role="dialog" aria-labelledby="existing-title" @submit.prevent="addExisting">
      <header class="card-head">
        <div>
          <h3 id="existing-title">Ajouter un agent existant</h3>
          <p>Un agent déjà enregistré, par exemple resté sans service après la suppression du sien.</p>
        </div>
      </header>
      <div class="card-body body">
        <div class="field">
          <label for="ex-email" class="required">Adresse e-mail de l’agent</label>
          <input id="ex-email" v-model="existingEmail" type="email" class="input" />
        </div>
        <p v-if="addError" class="alert alert-danger">{{ addError }}</p>
      </div>
      <footer class="card-foot">
        <button class="btn btn-secondary" type="button" @click="adding = false">Annuler</button>
        <button class="btn btn-primary" type="submit" :disabled="!existingEmail.trim()">Ajouter</button>
      </footer>
    </form>
  </div>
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

.body {
  display: grid;
  gap: var(--space-4);
}

.form-grid.two {
  grid-template-columns: repeat(2, minmax(0, 1fr));
}

.wide {
  grid-column: 1 / -1;
}

.full-time {
  align-self: end;
  padding-bottom: var(--space-3);
}
</style>
