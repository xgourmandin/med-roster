<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import {
  cadreName,
  errorMessage,
  hospitalApi,
  nightPeriods,
  oncallLabels,
  type Cadre,
  type Service,
  type ServiceInput,
} from '@/lib/hospital'

// A service's details (R-SERVICE-001). Only an admin changes them; a cadre de
// santé sees them read-only (R-ACCESS-003). Required fields and the conditions
// on derogations and agreements are checked by the API, which explains refusals.

const props = defineProps<{
  service: Service | null
  readonly: boolean
  /** The cadres de santé an admin can pick from; null when the user cannot list them. */
  cadres: Cadre[] | null
  /** The signed-in user's id, to name them in a read-only list of cadres. */
  userId: string | null
}>()

const emit = defineEmits<{ saved: [service: Service]; deleted: [] }>()

function blank(): ServiceInput {
  return {
    name: '',
    code: '',
    cadreIds: [],
    nightPeriod: '21:00-06:00', // @rule R-EFFECTIVE-007 default night period
    continuityDerogation: false,
    discontinuousDerogation: false,
    homeCare: false,
    comiteSocialOpinion: null,
    dailyRest11hAgreement: false,
    annualised: false,
    collectiveAgreement: null,
    chambreDeVeille: false,
    internatAllYear: false,
    oncallService: null,
  }
}

const form = reactive<ServiceInput>(blank())
const opinion = reactive({ date: '', reference: '' })
const agreement = reactive({ date: '', reference: '' })

function load(s: Service | null) {
  const { id: _id, establishmentId: _e, ...input } = s ?? { id: '', establishmentId: '', ...blank() }
  Object.assign(form, JSON.parse(JSON.stringify(input)) as ServiceInput)
  Object.assign(opinion, input.comiteSocialOpinion ?? { date: '', reference: '' })
  Object.assign(agreement, input.collectiveAgreement ?? { date: '', reference: '' })
}
watch(() => props.service, load, { immediate: true })

const showOpinion = computed(
  () => form.continuityDerogation || form.discontinuousDerogation || !!opinion.date || !!opinion.reference,
)
const showAgreement = computed(
  () => form.dailyRest11hAgreement || form.annualised || !!agreement.date || !!agreement.reference,
)

/** A record is sent only when both its date and reference are filled in. */
function record(r: { date: string; reference: string }) {
  return r.date && r.reference.trim() ? { date: r.date, reference: r.reference.trim() } : null
}

const otherCadres = computed(() => props.service?.cadreIds.filter((id) => id !== props.userId).length ?? 0)
const isMine = computed(() => !!props.userId && !!props.service?.cadreIds.includes(props.userId))

const saving = ref(false)
const error = ref('')
const saved = ref(false)

async function save() {
  saving.value = true
  error.value = ''
  saved.value = false
  const input: ServiceInput = {
    ...form,
    name: form.name.trim(),
    code: form.code.trim(),
    comiteSocialOpinion: record(opinion),
    collectiveAgreement: record(agreement),
  }
  try {
    const result = props.service
      ? await hospitalApi.updateService(props.service.id, input)
      : await hospitalApi.createService(input)
    saved.value = true
    emit('saved', result)
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    saving.value = false
  }
}

// Deleting a service asks for an explicit confirmation (R-SERVICE-006).
const confirming = ref(false)
const deleting = ref(false)
const deleteError = ref('')

async function remove() {
  if (!props.service) return
  deleting.value = true
  deleteError.value = ''
  try {
    await hospitalApi.deleteService(props.service.id)
    confirming.value = false
    emit('deleted')
  } catch (e) {
    deleteError.value = errorMessage(e)
  } finally {
    deleting.value = false
  }
}
</script>

<template>
  <form class="card" @submit.prevent="save">
    <header class="card-head">
      <div>
        <h3>Informations du service</h3>
        <p v-if="readonly">Seul un administrateur peut modifier ces informations.</p>
        <p v-else>Les champs marqués d’un astérisque sont obligatoires ; un réglage laissé vide est désactivé.</p>
      </div>
    </header>

    <fieldset class="card-body section" :disabled="readonly">
      <legend class="sr-only">Identité</legend>
      <div class="form-grid">
        <div class="field">
          <label for="s-name" class="required">Nom</label>
          <input id="s-name" v-model="form.name" class="input" placeholder="Cardiologie" />
        </div>
        <div class="field">
          <label for="s-code" class="required">Code</label>
          <input id="s-code" v-model="form.code" class="input" placeholder="CARDIO" />
          <span class="hint">Le nom et le code sont uniques dans l’établissement.</span>
        </div>
        <div class="field">
          <label for="s-night" class="required">Période de nuit</label>
          <select id="s-night" v-model="form.nightPeriod" class="input">
            <option v-for="p in nightPeriods" :key="p" :value="p">{{ p.replace('-', ' – ') }}</option>
          </select>
          <span v-if="service" class="hint">Un changement s’applique aux prochains plannings calculés.</span>
        </div>
      </div>
    </fieldset>

    <fieldset class="card-body section" :disabled="readonly">
      <legend class="section-title required">Cadres de santé responsables</legend>
      <div v-if="cadres" class="cadres">
        <p v-if="cadres.length === 0" class="muted">Aucun utilisateur n’a le rôle cadre de santé.</p>
        <label v-for="c in cadres" :key="c.id" class="check-row cadre">
          <input v-model="form.cadreIds" type="checkbox" :value="c.id" />
          <span>
            {{ cadreName(c) }}
            <small v-if="c.displayName && c.email">{{ c.email }}</small>
          </span>
        </label>
      </div>
      <p v-else class="secondary">
        <template v-if="isMine">Vous</template>
        <template v-if="isMine && otherCadres"> et </template>
        <template v-if="otherCadres">{{ otherCadres }} autre{{ otherCadres > 1 ? 's' : '' }} cadre{{ otherCadres > 1 ? 's' : '' }}</template>
      </p>
    </fieldset>

    <fieldset class="card-body section" :disabled="readonly">
      <legend class="section-title">Dérogations (avis du comité social)</legend>
      <div class="checks">
        <label class="check-row">
          <input v-model="form.continuityDerogation" type="checkbox" />
          <span>Dérogation pour continuité du service public<small>Durée quotidienne du travail continu, amplitude limitée à 12 h.</small></span>
        </label>
        <label class="check-row">
          <input v-model="form.discontinuousDerogation" type="checkbox" />
          <span>Dérogation au travail discontinu en soins à domicile<small>Amplitude limitée à 12 h.</small></span>
        </label>
        <label class="check-row">
          <input v-model="form.homeCare" type="checkbox" />
          <span>Service de soins à domicile</span>
        </label>
      </div>
      <div v-if="showOpinion" class="form-grid record">
        <div class="field">
          <label for="s-op-date">Date de l’avis du comité social</label>
          <input id="s-op-date" v-model="opinion.date" type="date" class="input" />
        </div>
        <div class="field">
          <label for="s-op-ref">Référence de l’avis</label>
          <input id="s-op-ref" v-model="opinion.reference" class="input" placeholder="CSE-2026-14" />
        </div>
      </div>
    </fieldset>

    <fieldset class="card-body section" :disabled="readonly">
      <legend class="section-title">Accord collectif</legend>
      <div class="checks">
        <label class="check-row">
          <input v-model="form.dailyRest11hAgreement" type="checkbox" />
          <span>Repos quotidien porté à 11 h</span>
        </label>
        <label class="check-row">
          <input v-model="form.annualised" type="checkbox" />
          <span>Annualisation du temps de travail</span>
        </label>
      </div>
      <div v-if="showAgreement" class="form-grid record">
        <div class="field">
          <label for="s-ag-date">Date de l’accord collectif</label>
          <input id="s-ag-date" v-model="agreement.date" type="date" class="input" />
        </div>
        <div class="field">
          <label for="s-ag-ref">Référence de l’accord</label>
          <input id="s-ag-ref" v-model="agreement.reference" class="input" placeholder="ACC-2026-03" />
        </div>
      </div>
    </fieldset>

    <fieldset class="card-body section" :disabled="readonly">
      <legend class="section-title">Organisation</legend>
      <div class="checks">
        <label class="check-row">
          <input v-model="form.chambreDeVeille" type="checkbox" />
          <span>Surveillance de nuit en chambre de veille</span>
        </label>
        <label class="check-row">
          <input v-model="form.internatAllYear" type="checkbox" />
          <span>Fonctionnement en internat toute l’année</span>
        </label>
      </div>
      <div class="form-grid record">
        <div class="field">
          <label for="s-oncall">Type d’astreinte</label>
          <select id="s-oncall" v-model="form.oncallService" class="input">
            <option :value="null">Aucun type particulier</option>
            <option v-for="(label, code) in oncallLabels" :key="code" :value="code">{{ label }}</option>
          </select>
        </div>
      </div>
    </fieldset>

    <footer v-if="!readonly" class="card-foot">
      <button v-if="service" class="btn btn-danger-ghost delete" type="button" @click="confirming = true">
        Supprimer le service
      </button>
      <span v-if="error" class="alert alert-danger">{{ error }}</span>
      <span v-else-if="saved" class="badge badge-success">Enregistré</span>
      <button class="btn btn-primary" type="submit" :disabled="saving">
        {{ saving ? 'Enregistrement…' : service ? 'Enregistrer' : 'Créer le service' }}
      </button>
    </footer>
  </form>

  <div v-if="confirming && service" class="dialog-backdrop" @click.self="confirming = false">
    <div class="dialog card" role="alertdialog" aria-labelledby="del-title">
      <header class="card-head">
        <div>
          <h3 id="del-title">Supprimer « {{ service.name }} » ?</h3>
        </div>
      </header>
      <div class="card-body dialog-text">
        <p>Les plannings du service seront supprimés définitivement.</p>
        <p>Ses agents ne sont pas supprimés : ils restent sans service et pourront être affectés à un autre service.</p>
        <p v-if="deleteError" class="alert alert-danger">{{ deleteError }}</p>
      </div>
      <footer class="card-foot">
        <button class="btn btn-secondary" type="button" @click="confirming = false">Annuler</button>
        <button class="btn btn-danger" type="button" :disabled="deleting" @click="remove">
          {{ deleting ? 'Suppression…' : 'Supprimer définitivement' }}
        </button>
      </footer>
    </div>
  </div>
</template>

<style scoped>
fieldset {
  min-width: 0;
  margin: 0;
  border: 0;
}

.section + .section {
  padding-top: var(--space-5);
  border-top: 1px solid var(--border);
}

.section-title {
  float: left;
  width: 100%;
  margin-bottom: var(--space-3);
  padding: 0;
  font-size: var(--text-sm);
  font-weight: var(--weight-semibold);
}

.section-title.required::after {
  content: ' *';
  color: var(--color-danger-600);
}

.checks {
  display: grid;
  clear: both;
  gap: var(--space-3);
}

.cadres {
  display: grid;
  clear: both;
  grid-template-columns: repeat(auto-fill, minmax(220px, 1fr));
  gap: var(--space-2);
}

.cadre {
  padding: var(--space-2) var(--space-3);
  border: 1px solid var(--border);
  border-radius: var(--radius-md);
}

.record {
  margin-top: var(--space-4);
}

.delete {
  margin-right: auto;
}

.dialog-text {
  display: grid;
  gap: var(--space-3);
  font-size: var(--text-sm);
  color: var(--text-secondary);
}
</style>
