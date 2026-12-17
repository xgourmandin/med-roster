<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { corpsShortLabels, errorMessage, hospitalApi, type Agent, type Service } from '@/lib/hospital'

// Puts an agent already registered, found by e-mail, in a service (F-002,
// R-AGENT-005). The service is fixed by `serviceId` or picked among `services`.
// The e-mail field suggests the agents the user could add there (R-AGENT-012);
// the API decides whether the agent may move (R-AGENT-009, R-AGENT-010).

const props = defineProps<{ serviceId?: string; services?: Service[] }>()

const emit = defineEmits<{
  close: []
  saved: [message: string]
}>()

const email = ref('')
const targetService = ref<string>(props.services?.length === 1 ? props.services[0]!.id : '')
const error = ref('')
const saving = ref(false)
const serviceId = computed(() => props.serviceId ?? targetService.value)

// --- Suggestions ---------------------------------------------------------------

const suggestions = ref<Agent[]>([])
const suggestionsError = ref('')
const serviceNames = ref<Record<string, string>>({})
const listOpen = ref(false)
const active = ref(-1)

watch(
  serviceId,
  async (id) => {
    suggestions.value = []
    suggestionsError.value = ''
    if (!id) return
    try {
      suggestions.value = await hospitalApi.agentSuggestions(id)
      // Names of the agents' current services (only an admin gets agents of other services).
      if (suggestions.value.some((a) => a.serviceId)) {
        const list = props.services?.length ? props.services : await hospitalApi.services()
        serviceNames.value = Object.fromEntries(list.map((s) => [s.id, s.name]))
      }
    } catch (e) {
      // Suggestions are a convenience: typing the e-mail still works without them.
      suggestionsError.value = errorMessage(e)
    }
  },
  { immediate: true },
)

function normalise(text: string): string {
  return text.normalize('NFD').replace(/\p{Diacritic}/gu, '').toLowerCase()
}

const matches = computed(() => {
  const q = normalise(email.value.trim())
  return suggestions.value
    .filter((a) => !q || normalise(`${a.firstName} ${a.lastName} ${a.lastName} ${a.firstName} ${a.email}`).includes(q))
})

watch(matches, () => (active.value = -1))

function pick(a: Agent) {
  email.value = a.email
  listOpen.value = false
}

function onKey(e: KeyboardEvent) {
  if (!listOpen.value || matches.value.length === 0) {
    if (e.key === 'ArrowDown') listOpen.value = true
    return
  }
  if (e.key === 'ArrowDown') {
    e.preventDefault()
    active.value = (active.value + 1) % matches.value.length
  } else if (e.key === 'ArrowUp') {
    e.preventDefault()
    active.value = (active.value - 1 + matches.value.length) % matches.value.length
  } else if (e.key === 'Enter' && active.value >= 0) {
    e.preventDefault()
    pick(matches.value[active.value]!)
  } else if (e.key === 'Escape') {
    e.stopPropagation()
    listOpen.value = false
  }
}

function where(a: Agent): string {
  return a.serviceId ? (serviceNames.value[a.serviceId] ?? 'Autre service') : 'Sans service'
}

// --- Adding --------------------------------------------------------------------

async function add() {
  error.value = ''
  saving.value = true
  try {
    const result = await hospitalApi.addExistingAgent(serviceId.value, email.value.trim())
    const who = `${result.agent.firstName} ${result.agent.lastName}`
    const where = props.services?.find((s) => s.id === serviceId.value)?.name ?? 'le service'
    emit('saved', result.changed ? `${who} a rejoint ${where}.` : `${who} fait déjà partie de ${where}.`)
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <div class="dialog-backdrop" @click.self="emit('close')">
    <form class="dialog card" role="dialog" aria-labelledby="existing-title" @submit.prevent="add">
      <header class="card-head">
        <div>
          <h3 id="existing-title">Ajouter un agent existant</h3>
          <p>Un agent déjà enregistré, par exemple resté sans service après la suppression du sien.</p>
        </div>
      </header>
      <div class="card-body body">
        <div v-if="!props.serviceId" class="field">
          <label for="ex-service" class="required">Service</label>
          <select id="ex-service" v-model="targetService" class="input">
            <option value="" disabled>Choisir…</option>
            <option v-for="s in services" :key="s.id" :value="s.id">{{ s.name }} ({{ s.code }})</option>
          </select>
        </div>
        <div class="field combo">
          <label for="ex-email" class="required">Adresse e-mail de l’agent</label>
          <input
            id="ex-email"
            v-model="email"
            type="text"
            inputmode="email"
            class="input"
            name="medroster-agent-lookup"
            autocomplete="off"
            spellcheck="false"
            role="combobox"
            aria-autocomplete="list"
            aria-controls="ex-suggestions"
            :aria-expanded="listOpen && matches.length > 0"
            :aria-activedescendant="active >= 0 ? `ex-s-${active}` : undefined"
            placeholder="Nom ou adresse e-mail"
            @focus="listOpen = true"
            @input="listOpen = true"
            @blur="listOpen = false"
            @keydown="onKey"
          />
          <ul v-if="listOpen && matches.length" id="ex-suggestions" class="suggestions card" role="listbox">
            <li
              v-for="(a, i) in matches"
              :id="`ex-s-${i}`"
              :key="a.id"
              role="option"
              :aria-selected="i === active"
              :class="{ active: i === active }"
              @mousedown.prevent="pick(a)"
              @mouseenter="active = i"
            >
              <span class="who">
                {{ a.firstName }} {{ a.lastName }}
                <span v-if="a.corps" class="badge badge-primary">{{ corpsShortLabels[a.corps] }}</span>
              </span>
              <span class="meta">{{ a.email }} · <span :class="{ free: !a.serviceId }">{{ where(a) }}</span></span>
            </li>
          </ul>
          <p v-if="suggestionsError" class="hint">Suggestions indisponibles : {{ suggestionsError }}</p>
          <p v-else-if="!serviceId" class="hint">Choisissez d’abord le service : les agents proposés en dépendent.</p>
          <p v-else-if="suggestions.length === 0" class="hint">Aucun agent à proposer pour ce service.</p>
          <p v-else-if="email.trim() && matches.length === 0" class="hint">
            Aucun agent proposé ne correspond. Les agents déjà dans ce service ne sont pas proposés.
          </p>
        </div>
        <p v-if="error" class="alert alert-danger">{{ error }}</p>
      </div>
      <footer class="card-foot">
        <button class="btn btn-secondary" type="button" @click="emit('close')">Annuler</button>
        <button class="btn btn-primary" type="submit" :disabled="saving || !email.trim() || !serviceId">Ajouter</button>
      </footer>
    </form>
  </div>
</template>

<style scoped>
.body {
  display: grid;
  gap: var(--space-4);
}

.combo {
  position: relative;
}

/* In the flow, not floating: a floating list would be clipped by the dialog's scroll box. */
.suggestions {
  max-height: 240px;
  margin: 0;
  padding: var(--space-1);
  overflow-y: auto;
  list-style: none;
  box-shadow: var(--shadow-sm);
}

.suggestions li {
  display: grid;
  gap: 2px;
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius-md);
  cursor: pointer;
}

.suggestions li.active {
  background: var(--color-primary-50);
}

.who {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  font-size: var(--text-sm);
  font-weight: var(--weight-medium);
}

.meta {
  font-size: var(--text-xs);
  color: var(--text-secondary);
}

.free {
  color: var(--color-success-600);
}
</style>
