<script setup lang="ts">
import { computed, ref } from 'vue'
import { errorMessage, hospitalApi, type Service } from '@/lib/hospital'

// Puts an agent already registered, found by e-mail, in a service (F-002,
// R-AGENT-005). The service is fixed by `serviceId` or picked among `services`.
// The API decides whether the agent may move (R-AGENT-009, R-AGENT-010).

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
        <div class="field">
          <label for="ex-email" class="required">Adresse e-mail de l’agent</label>
          <input id="ex-email" v-model="email" type="email" class="input" />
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
</style>
