<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import {
  corpsLabels,
  errorMessage,
  hospitalApi,
  statusLabels,
  teamLabels,
  workPatternLabels,
  type Agent,
  type AgentInput,
  type Service,
} from '@/lib/hospital'

// The dialog to create a new agent or change one (F-002). A new agent goes in
// a service: the one given by `serviceId`, or one picked among `services`. The
// API applies the rules on mandatory facts and on who may manage whom.

const props = defineProps<{
  /** The agent to change; null for a new agent. */
  agent: Agent | null
  /** The service a new agent goes in, when it is fixed (the service page). */
  serviceId?: string
  /** The services a new agent can go in, when the user picks one. */
  services?: Service[]
}>()

const emit = defineEmits<{
  close: []
  /** Saved, with a sentence saying what happened. */
  saved: [message: string]
}>()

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

// Only the agent's own fields: the caller may pass a richer row (the Agents
// page adds the service), which the API would refuse.
const form = reactive<AgentInput>(
  Object.fromEntries(
    (Object.keys(blank()) as (keyof AgentInput)[]).map((k) => [k, props.agent ? props.agent[k] : blank()[k]]),
  ) as unknown as AgentInput,
)
const pickService = computed(() => !props.agent && !props.serviceId)
const targetService = ref<string>(props.services?.length === 1 ? props.services[0]!.id : '')
const saving = ref(false)
const error = ref('')

async function save() {
  error.value = ''
  const serviceId = props.serviceId ?? targetService.value
  if (!props.agent && !serviceId) {
    error.value = 'Choisissez le service de l’agent.'
    return
  }
  saving.value = true
  const input: AgentInput = {
    ...form,
    firstName: form.firstName.trim(),
    lastName: form.lastName.trim(),
    email: form.email.trim(),
  }
  const who = `${input.firstName} ${input.lastName}`
  try {
    if (props.agent) {
      await hospitalApi.updateAgent(props.agent.id, input)
      emit('saved', `${who} a été mis à jour.`)
    } else {
      await hospitalApi.createAgent(serviceId, input)
      const where = props.services?.find((s) => s.id === serviceId)?.name
      emit('saved', `${who} a été ajouté ${where ? `au service ${where}` : 'au service'} ; un compte de connexion a été créé.`)
    }
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <div class="dialog-backdrop" @click.self="emit('close')">
    <form class="dialog card" role="dialog" aria-labelledby="agent-title" @submit.prevent="save">
      <header class="card-head">
        <div>
          <h3 id="agent-title">{{ agent ? `Modifier ${agent.firstName} ${agent.lastName}` : 'Nouvel agent' }}</h3>
          <p v-if="!agent">L’agent pourra se connecter avec son adresse e-mail.</p>
          <p v-else>L’adresse e-mail identifie l’agent et ne se modifie pas.</p>
        </div>
      </header>
      <div class="card-body body">
        <div class="form-grid two">
          <div v-if="pickService" class="field wide">
            <label for="a-service" class="required">Service</label>
            <select id="a-service" v-model="targetService" class="input">
              <option value="" disabled>Choisir…</option>
              <option v-for="s in services" :key="s.id" :value="s.id">{{ s.name }} ({{ s.code }})</option>
            </select>
          </div>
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
            <!-- @rule R-AGENT-003 the email identifies the agent: it is not edited -->
            <input id="a-email" v-model="form.email" type="email" class="input" autocomplete="off" :disabled="!!agent" />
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
        <p v-if="error" class="alert alert-danger">{{ error }}</p>
      </div>
      <footer class="card-foot">
        <button class="btn btn-secondary" type="button" @click="emit('close')">Annuler</button>
        <button class="btn btn-primary" type="submit" :disabled="saving">
          {{ saving ? 'Enregistrement…' : agent ? 'Enregistrer' : 'Ajouter l’agent' }}
        </button>
      </footer>
    </form>
  </div>
</template>

<style scoped>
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
