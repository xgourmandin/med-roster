<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import {
  corpsLabels,
  corpsShortLabels,
  errorMessage,
  hospitalApi,
  type Corps,
  type ShiftType,
  type ShiftTypeInput,
} from '@/lib/hospital'

// The service's shift types and the number of agents of each corps needed on
// each, on weekdays and at weekends. Admins and the service's cadres de santé
// configure them (R-ACCESS-008); the API checks times, overlaps and limits.

const props = defineProps<{ serviceId: string }>()

const corps: Corps[] = ['infirmiers', 'aides_soignants']
const dayKinds = [
  { key: 'weekday', label: 'Semaine' },
  { key: 'weekend', label: 'Week-end' },
] as const

const shifts = ref<ShiftType[] | null>(null)
const loadError = ref('')

async function load() {
  try {
    shifts.value = await hospitalApi.shiftTypes(props.serviceId)
  } catch (e) {
    loadError.value = errorMessage(e)
  }
}
onMounted(load)

function need(s: ShiftType, day: 'weekday' | 'weekend', c: Corps): number {
  return s.staffing[day][c] ?? 0
}

// --- Add / edit dialog ---------------------------------------------------------

type Staffing = Record<'weekday' | 'weekend', Record<Corps, number | null>>

const editing = ref<ShiftType | null>(null)
const open = ref(false)
const form = reactive({ name: '', code: '', color: '', startTime: '', endTime: '' })
const staffing = reactive<Staffing>({
  weekday: { infirmiers: null, aides_soignants: null },
  weekend: { infirmiers: null, aides_soignants: null },
})
const saving = ref(false)
const formError = ref('')

function edit(s: ShiftType | null) {
  editing.value = s
  Object.assign(form, {
    name: s?.name ?? '',
    code: s?.code ?? '',
    color: s?.color ?? '',
    startTime: s?.startTime ?? '',
    endTime: s?.endTime ?? '',
  })
  for (const d of dayKinds) {
    for (const c of corps) staffing[d.key][c] = s?.staffing[d.key][c] ?? null
  }
  formError.value = ''
  open.value = true
}

/** A cleared number input gives '': send it as empty. */
function needs(row: Record<Corps, number | null>): Record<Corps, number | null> {
  const out = {} as Record<Corps, number | null>
  for (const c of corps) out[c] = typeof row[c] === 'number' ? row[c] : null
  return out
}

async function save() {
  saving.value = true
  formError.value = ''
  // An empty need is sent as empty: the API counts it as 0 (R-SHIFT-011), and
  // an empty colour gets one not used yet in the service (R-SHIFT-014).
  const input: ShiftTypeInput = {
    name: form.name.trim(),
    code: form.code.trim(),
    color: form.color || null,
    startTime: form.startTime,
    endTime: form.endTime,
    staffing: { weekday: needs(staffing.weekday), weekend: needs(staffing.weekend) },
  }
  try {
    if (editing.value) await hospitalApi.updateShiftType(props.serviceId, editing.value.id, input)
    else await hospitalApi.addShiftType(props.serviceId, input)
    open.value = false
    await load()
  } catch (e) {
    formError.value = errorMessage(e)
  } finally {
    saving.value = false
  }
}

const removing = ref<ShiftType | null>(null)
const removeError = ref('')

async function remove() {
  if (!removing.value) return
  removeError.value = ''
  try {
    shifts.value = await hospitalApi.deleteShiftType(props.serviceId, removing.value.id)
    removing.value = null
  } catch (e) {
    removeError.value = errorMessage(e)
  }
}

function crossesMidnight(s: { startTime: string; endTime: string }) {
  return !!s.startTime && !!s.endTime && s.endTime <= s.startTime
}
</script>

<template>
  <article class="card">
    <header class="card-head">
      <div>
        <h3>Postes et besoins en effectifs</h3>
        <p>Les postes que les agents du service peuvent travailler, et le nombre d’agents requis par corps.</p>
      </div>
      <button class="btn btn-primary" type="button" @click="edit(null)">Nouveau poste</button>
    </header>

    <p v-if="loadError" class="card-body"><span class="alert alert-danger">{{ loadError }}</span></p>
    <p v-else-if="!shifts" class="card-body muted">Chargement…</p>
    <p v-else-if="shifts.length === 0" class="empty">Aucun poste défini pour ce service.</p>
    <div v-else class="table-wrap">
      <table class="table">
        <thead>
          <tr>
            <th scope="col" rowspan="2">Poste</th>
            <th scope="col" rowspan="2">Horaires</th>
            <th scope="col" rowspan="2">Type</th>
            <th v-for="d in dayKinds" :key="d.key" scope="colgroup" colspan="2" class="group">{{ d.label }}</th>
            <th scope="col" rowspan="2"><span class="sr-only">Actions</span></th>
          </tr>
          <tr>
            <template v-for="d in dayKinds" :key="d.key">
              <th v-for="c in corps" :key="c" scope="col" class="num" :title="corpsLabels[c]">{{ corpsShortLabels[c] }}</th>
            </template>
          </tr>
        </thead>
        <tbody>
          <tr v-for="s in shifts" :key="s.id">
            <td>
              <span class="shift-name">
                <span class="swatch" :style="{ background: s.color ?? undefined }" />
                <strong>{{ s.name }}</strong>
                <span class="badge">{{ s.code }}</span>
              </span>
            </td>
            <td class="hours">
              {{ s.startTime }} – {{ s.endTime }}
              <span v-if="crossesMidnight(s)" class="muted">(+1 j)</span>
            </td>
            <td>
              <span v-if="s.kind" class="badge" :class="s.kind === 'night' ? 'kind-night' : 'kind-day'">
                {{ s.kind === 'night' ? 'Nuit' : 'Jour' }}
              </span>
            </td>
            <template v-for="d in dayKinds" :key="d.key">
              <td v-for="c in corps" :key="c" class="num" :class="{ muted: need(s, d.key, c) === 0 }">
                {{ need(s, d.key, c) }}
              </td>
            </template>
            <td class="num actions">
              <button class="btn btn-ghost btn-sm" type="button" @click="edit(s)">Modifier</button>
              <button class="btn btn-danger-ghost btn-sm" type="button" @click="removing = s">Supprimer</button>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </article>

  <div v-if="open" class="dialog-backdrop" @click.self="open = false">
    <form class="dialog card" role="dialog" aria-labelledby="shift-title" @submit.prevent="save">
      <header class="card-head">
        <div>
          <h3 id="shift-title">{{ editing ? `Modifier le poste ${editing.name}` : 'Nouveau poste' }}</h3>
          <p>Une fin avant le début désigne le lendemain. Jour ou nuit découle de la période de nuit du service.</p>
        </div>
      </header>
      <div class="card-body body">
        <div class="form-grid two">
          <div class="field">
            <label for="sh-name" class="required">Nom</label>
            <input id="sh-name" v-model="form.name" class="input" placeholder="Matin" />
          </div>
          <div class="field">
            <label for="sh-code" class="required">Code</label>
            <input id="sh-code" v-model="form.code" class="input" placeholder="M" />
          </div>
          <div class="field">
            <label for="sh-start" class="required">Début</label>
            <input id="sh-start" v-model="form.startTime" type="time" class="input" />
          </div>
          <div class="field">
            <label for="sh-end" class="required">Fin</label>
            <input id="sh-end" v-model="form.endTime" type="time" class="input" />
            <span v-if="crossesMidnight(form)" class="hint">Se termine le lendemain.</span>
          </div>
          <div class="field wide">
            <label for="sh-color">Couleur</label>
            <div class="color-row">
              <template v-if="form.color">
                <input id="sh-color" v-model="form.color" type="color" class="color" />
                <button class="btn btn-ghost btn-sm" type="button" @click="form.color = ''">Automatique</button>
              </template>
              <template v-else>
                <button
                  id="sh-color"
                  class="color auto"
                  type="button"
                  title="Choisir une couleur"
                  @click="form.color = '#0f766e'"
                >
                  <span class="sr-only">Choisir une couleur</span>
                </button>
                <span class="hint">Automatique</span>
              </template>
            </div>
            <span v-if="!form.color" class="hint">Cliquez le carré pour choisir ; sinon une couleur pas encore utilisée dans le service.</span>
          </div>
        </div>

        <fieldset class="staffing">
          <legend>Agents requis sur ce poste</legend>
          <table class="table compact">
            <thead>
              <tr>
                <th scope="col">Corps</th>
                <th v-for="d in dayKinds" :key="d.key" scope="col">{{ d.label }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="c in corps" :key="c">
                <td>{{ corpsLabels[c] }}</td>
                <td v-for="d in dayKinds" :key="d.key">
                  <input
                    v-model.number="staffing[d.key][c]"
                    type="number"
                    min="0"
                    step="1"
                    class="input small need"
                    placeholder="0"
                    :aria-label="`${corpsLabels[c]}, ${d.label}`"
                  />
                </td>
              </tr>
            </tbody>
          </table>
          <p class="hint">Une case vide vaut 0.</p>
        </fieldset>

        <p v-if="formError" class="alert alert-danger">{{ formError }}</p>
      </div>
      <footer class="card-foot">
        <button class="btn btn-secondary" type="button" @click="open = false">Annuler</button>
        <button class="btn btn-primary" type="submit" :disabled="saving">
          {{ saving ? 'Enregistrement…' : 'Enregistrer' }}
        </button>
      </footer>
    </form>
  </div>

  <div v-if="removing" class="dialog-backdrop" @click.self="removing = null">
    <div class="dialog card" role="alertdialog" aria-labelledby="rm-title">
      <header class="card-head">
        <div>
          <h3 id="rm-title">Supprimer le poste « {{ removing.name }} » ?</h3>
          <p>Les plannings déjà calculés ne changent pas ; le poste disparaît des prochains plannings.</p>
        </div>
      </header>
      <p v-if="removeError" class="card-body"><span class="alert alert-danger">{{ removeError }}</span></p>
      <footer class="card-foot">
        <button class="btn btn-secondary" type="button" @click="removing = null">Annuler</button>
        <button class="btn btn-danger" type="button" @click="remove">Supprimer</button>
      </footer>
    </div>
  </div>
</template>

<style scoped>
.group {
  text-align: center !important;
  border-left: 1px solid var(--border);
}

.shift-name {
  display: inline-flex;
  align-items: center;
  gap: var(--space-2);
  white-space: nowrap;
}

.swatch {
  flex: none;
  width: 12px;
  height: 12px;
  border-radius: var(--radius-full);
  background: var(--border-strong);
}

.hours {
  white-space: nowrap;
  font-variant-numeric: tabular-nums;
}

.kind-day {
  background: #fef3c7;
  color: #b45309;
}

.kind-night {
  background: #e0e7ff;
  color: #4338ca;
}

.actions {
  white-space: nowrap;
}

.body {
  display: grid;
  gap: var(--space-5);
}

.form-grid.two {
  grid-template-columns: repeat(2, minmax(0, 1fr));
}

.wide {
  grid-column: 1 / -1;
}

.color-row {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  height: 42px;
}

.color {
  flex: none;
  width: 48px;
  height: 36px;
  padding: 2px;
  border: 1px solid var(--border-strong);
  border-radius: var(--radius-md);
  background: var(--bg-surface);
  cursor: pointer;
}

/* No colour chosen yet: an empty, striped swatch; clicking it picks one. */
.color.auto {
  border-style: dashed;
  background: repeating-linear-gradient(-45deg, var(--bg-subtle) 0 6px, var(--bg-surface) 6px 12px);
}

.color.auto:hover {
  border-color: var(--color-primary-600);
}

.staffing {
  display: grid;
  gap: var(--space-2);
  min-width: 0;
  margin: 0;
  padding: 0;
  border: 0;
}

.staffing legend {
  margin-bottom: var(--space-2);
  font-size: var(--text-sm);
  font-weight: var(--weight-semibold);
}

.compact th:first-child,
.compact td:first-child {
  padding-left: 0;
}

.compact thead th {
  background: transparent;
  border-top: 0;
}

.need {
  width: 80px;
}
</style>
