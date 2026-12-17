<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import {
  corpsLabels,
  corpsShortLabels,
  cycleProblemLabels,
  errorMessage,
  hospitalApi,
  teamLabels,
  type Agent,
  type Corps,
  type Cycle,
  type CycleInput,
  type LineProblem,
  type ShiftType,
} from '@/lib/hospital'

// The service's work cycle (F-004), as classic rotating trames: the user picks
// the length in weeks and how many night-only rotations each corps has, the
// API computes the rotations that cover the staffing while following the
// working-time and rest rules, and checks the cycle right away. Any day can
// then be changed by hand; each change is checked again before saving. A
// cycle with problems can be saved, as a draft. The API decides every rule:
// this page only shows the cycle, sends changes, and explains what it found.

const props = defineProps<{ serviceId: string }>()

const corps: Corps[] = ['infirmiers', 'aides_soignants']
const dayNames = ['Lun', 'Mar', 'Mer', 'Jeu', 'Ven', 'Sam', 'Dim']
const weekOptions = Array.from({ length: 12 }, (_, i) => i + 1)

const shifts = ref<ShiftType[]>([])
const agents = ref<Agent[]>([])
/** The saved cycle, if any. */
const saved = ref<Cycle | null>(null)
/** The cycle on screen: the saved one, or one computed or edited and not saved yet. */
const cycle = ref<Cycle | null>(null)
const loadError = ref('')
const loaded = ref(false)

const settings = reactive({ weeks: 6, nightOnly: { infirmiers: 0, aides_soignants: 0 } as Record<Corps, number> })
const busy = ref<'' | 'compute' | 'check' | 'save' | 'delete'>('')
const actionError = ref('')
const confirmDelete = ref(false)

async function load() {
  try {
    const [s, a, c] = await Promise.all([
      hospitalApi.shiftTypes(props.serviceId),
      hospitalApi.agents(props.serviceId),
      hospitalApi.cycle(props.serviceId),
    ])
    shifts.value = s
    agents.value = a
    show(c, true)
  } catch (e) {
    loadError.value = errorMessage(e)
  } finally {
    loaded.value = true
  }
}
onMounted(load)

function show(c: Cycle | null, isSaved: boolean) {
  if (isSaved) saved.value = c
  cycle.value = c
  if (c) {
    settings.weeks = c.weeks
    for (const k of corps) settings.nightOnly[k] = c.nightOnlyRotations[k] ?? 0
  }
}

const unsaved = computed(() => !!cycle.value && (cycle.value.id === null || JSON.stringify(input(cycle.value)) !== JSON.stringify(saved.value && input(saved.value))))

function input(c: Cycle): CycleInput {
  return { weeks: c.weeks, nightOnlyRotations: c.nightOnlyRotations, rotations: c.rotations }
}

async function run(kind: typeof busy.value, step: () => Promise<void>) {
  busy.value = kind
  actionError.value = ''
  try {
    await step()
  } catch (e) {
    actionError.value = errorMessage(e)
  } finally {
    busy.value = ''
  }
}

// @rule R-CYCLE-018 the user picks the weeks; @rule R-CYCLE-024 and the night-only rotations per corps
const compute = () =>
  run('compute', async () => {
    const computed = await hospitalApi.computeCycle(props.serviceId, settings.weeks, { ...settings.nightOnly })
    show({ ...computed, id: saved.value?.id ?? null, assignments: saved.value?.assignments ?? [] }, false)
  })

// @rule R-CYCLE-015 any day can be changed by hand; @rule R-CYCLE-027 and the cycle is checked again at once
function changeDay(rotation: number, line: number, day: number, value: string) {
  const c = cycle.value
  if (!c) return
  const rotations = c.rotations.map((r, ri) =>
    ri !== rotation ? r : { ...r, lines: r.lines.map((l, li) => (li !== line ? l : l.map((d, di) => (di === day ? value || null : d)))) },
  )
  cycle.value = { ...c, rotations }
  void run('check', async () => {
    const checked = await hospitalApi.checkCycle(props.serviceId, { ...input(c), rotations })
    cycle.value = { ...checked, id: c.id, assignments: c.assignments }
  })
}

// @rule R-CYCLE-020 saved even with problems, as a draft
const save = () =>
  run('save', async () => {
    const c = cycle.value!
    const result = saved.value ? await hospitalApi.updateCycle(props.serviceId, input(c)) : await hospitalApi.createCycle(props.serviceId, input(c))
    show(result, true)
  })

const discard = () => show(saved.value, false)

const remove = () =>
  run('delete', async () => {
    await hospitalApi.deleteCycle(props.serviceId)
    confirmDelete.value = false
    show(null, true)
  })

// --- Display helpers -----------------------------------------------------------

const shiftById = computed(() => new Map(shifts.value.map((s) => [s.id, s])))

function shiftsFor(nightOnly: boolean): ShiftType[] {
  return nightOnly ? shifts.value.filter((s) => s.kind === 'night') : shifts.value
}

function cellStyle(id: string | null) {
  const s = id ? shiftById.value.get(id) : undefined
  return s?.color ? { background: `${s.color}33`, borderColor: s.color } : undefined
}

/** Problems on a given day of a given line, to mark the cell. */
const problemsByCell = computed(() => {
  const map = new Map<string, LineProblem[]>()
  for (const p of cycle.value?.problems ?? []) {
    if (p.line === null || p.day === null) continue
    const key = `${p.rotation}:${p.line}:${p.day - 1}`
    map.set(key, [...(map.get(key) ?? []), p])
  }
  return map
})

function cellTitle(r: number, l: number, d: number): string | undefined {
  const ps = problemsByCell.value.get(`${r}:${l}:${d}`)
  return ps?.map((p) => `${p.rule} : ${cycleProblemLabels[p.reason] ?? p.reason}`).join('\n')
}

function where(p: LineProblem): string {
  const parts = [`Rotation ${p.rotation + 1}`]
  if (p.line !== null) parts.push(`semaine ${p.line + 1}`)
  if (p.day !== null) parts.push(dayNames[p.day - 1] ?? '')
  return parts.join(', ')
}

function hours(line: (string | null)[]): number {
  return line.reduce((sum, id) => {
    const s = id ? shiftById.value.get(id) : undefined
    if (!s) return sum
    const clock = (t: string) => t.split(':').map(Number).reduce((h, m) => h * 60 + m, 0)
    let minutes = clock(s.endTime) - clock(s.startTime)
    if (minutes <= 0) minutes += 24 * 60
    return sum + minutes / 60
  }, 0)
}

// --- Agents --------------------------------------------------------------------

const assignmentOf = (agentId: string) => saved.value?.assignments.find((a) => a.agentId === agentId)
const assignError = ref('')

// @rule R-CYCLE-017 an agent only follows a rotation of their corps
function rotationsFor(agent: Agent) {
  return (saved.value?.rotations ?? []).map((r, i) => ({ r, i })).filter(({ r }) => r.corps === agent.corps)
}

async function assign(agent: Agent, value: string) {
  assignError.value = ''
  try {
    if (!value) {
      saved.value = await hospitalApi.unassignFromCycle(props.serviceId, agent.id)
    } else {
      const [rotation = 0, line = 0] = value.split(':').map(Number)
      saved.value = await hospitalApi.assignToCycle(props.serviceId, agent.id, rotation, line)
    }
    if (!unsaved.value) cycle.value = saved.value
  } catch (e) {
    assignError.value = `${agent.firstName} ${agent.lastName} : ${errorMessage(e)}`
  }
}
</script>

<template>
  <article class="card">
    <header class="card-head">
      <div>
        <h3>Cycle de travail</h3>
        <p>
          Des rotations de lignes d’une semaine : chaque semaine, l’agent passe à la ligne suivante de sa rotation. Le cycle est
          calculé pour couvrir les effectifs de chaque poste en respectant le temps de travail et les repos, puis modifiable à la main.
        </p>
      </div>
      <span v-if="saved" class="badge" :class="saved.status === 'valid' ? 'badge-success' : 'badge-warning'">
        {{ saved.status === 'valid' ? 'Cycle valide enregistré' : 'Brouillon enregistré' }}
      </span>
    </header>

    <p v-if="loadError" class="card-body"><span class="alert alert-danger">{{ loadError }}</span></p>
    <p v-else-if="!loaded" class="card-body muted">Chargement…</p>
    <template v-else>
      <form class="card-body settings" @submit.prevent="compute">
        <div class="field">
          <label for="cy-weeks">Durée du cycle</label>
          <select id="cy-weeks" v-model.number="settings.weeks" class="input">
            <option v-for="w in weekOptions" :key="w" :value="w">{{ w }} semaine{{ w > 1 ? 's' : '' }}</option>
          </select>
        </div>
        <div v-for="c in corps" :key="c" class="field">
          <label :for="`cy-night-${c}`">Rotations de nuit seule · {{ corpsShortLabels[c] }}</label>
          <input :id="`cy-night-${c}`" v-model.number="settings.nightOnly[c]" type="number" min="0" step="1" class="input small" />
        </div>
        <button class="btn btn-primary" type="submit" :disabled="!!busy || shifts.length === 0">
          {{ busy === 'compute' ? 'Calcul…' : cycle ? 'Recalculer' : 'Calculer le cycle' }}
        </button>
        <p v-if="shifts.length === 0" class="hint wide">Définissez d’abord les postes et les effectifs du service.</p>
        <p v-else-if="cycle && cycle.id && !unsaved" class="hint wide">Recalculer remplace les lignes à l’écran ; rien n’est enregistré avant « Enregistrer ».</p>
      </form>

      <p v-if="actionError" class="card-body"><span class="alert alert-danger">{{ actionError }}</span></p>

      <p v-if="!cycle" class="empty">Aucun cycle pour ce service. Choisissez une durée et calculez-le.</p>

      <template v-else>
        <section class="card-body status" aria-live="polite">
          <p v-if="busy === 'check'" class="muted">Vérification…</p>
          <p v-else-if="cycle.status === 'valid'" class="alert alert-success">
            Aucun problème : le cycle respecte les règles et couvre les effectifs, quelle que soit la ligne de départ des agents.
          </p>
          <div v-else class="alert alert-warning problems">
            <strong>
              {{ cycle.problems.length + cycle.coverageProblems.length }} problème(s) : le cycle peut être enregistré comme brouillon,
              mais pas servir à calculer un planning.
            </strong>
            <ul>
              <li v-for="(p, i) in cycle.problems" :key="`l${i}`">
                {{ where(p) }} — {{ cycleProblemLabels[p.reason] ?? p.reason }} <span class="muted">({{ p.rule }})</span>
              </li>
              <li v-for="(p, i) in cycle.coverageProblems" :key="`c${i}`">
                {{ dayNames[p.day - 1] }}, {{ shiftById.get(p.shiftTypeId)?.code ?? p.shiftTypeId }} — {{ corpsLabels[p.corps] }} :
                {{ p.actual }} au lieu de {{ p.expected }}
              </li>
            </ul>
          </div>
        </section>

        <section v-for="(r, ri) in cycle.rotations" :key="ri" class="rotation">
          <h4>
            Rotation {{ ri + 1 }} · {{ corpsLabels[r.corps] }}
            <span v-if="r.nightOnly" class="badge kind-night">Nuit seule</span>
          </h4>
          <div class="table-wrap">
            <table class="table compact trame">
              <thead>
                <tr>
                  <th scope="col">Semaine</th>
                  <th v-for="d in dayNames" :key="d" scope="col">{{ d }}</th>
                  <th scope="col" class="num">Heures</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="(line, li) in r.lines" :key="li">
                  <th scope="row">S{{ li + 1 }}</th>
                  <td v-for="(id, di) in line" :key="di" :class="{ problem: problemsByCell.has(`${ri}:${li}:${di}`) }" :title="cellTitle(ri, li, di)">
                    <select
                      class="cell"
                      :class="{ rest: !id }"
                      :style="cellStyle(id)"
                      :value="id ?? ''"
                      :aria-label="`Rotation ${ri + 1}, semaine ${li + 1}, ${dayNames[di]}`"
                      @change="changeDay(ri, li, di, ($event.target as HTMLSelectElement).value)"
                    >
                      <option value="">Repos</option>
                      <option v-for="s in shiftsFor(r.nightOnly)" :key="s.id" :value="s.id">{{ s.code }}</option>
                      <option v-if="id && !shiftById.has(id)" :value="id">?</option>
                    </select>
                  </td>
                  <td class="num">{{ hours(line) }} h</td>
                </tr>
              </tbody>
            </table>
          </div>
        </section>

        <footer class="card-foot">
          <button v-if="saved" class="btn btn-danger-ghost" type="button" :disabled="!!busy" @click="confirmDelete = true">Supprimer le cycle</button>
          <span class="spacer" />
          <button v-if="unsaved && saved" class="btn btn-secondary" type="button" :disabled="!!busy" @click="discard">Annuler les modifications</button>
          <button class="btn btn-primary" type="button" :disabled="!!busy || !unsaved" @click="save">
            {{ busy === 'save' ? 'Enregistrement…' : cycle.status === 'valid' ? 'Enregistrer' : 'Enregistrer comme brouillon' }}
          </button>
        </footer>
      </template>
    </template>
  </article>

  <article v-if="saved" class="card">
    <header class="card-head">
      <div>
        <h3>Agents du cycle</h3>
        <p>
          Chaque agent à temps plein suit une rotation de son corps, à partir d’une ligne. Un agent de l’équipe de nuit ne suit que des
          rotations de nuit.
        </p>
      </div>
    </header>
    <p v-if="unsaved" class="card-body hint">Les affectations portent sur le cycle enregistré, pas sur les modifications en cours.</p>
    <p v-if="assignError" class="card-body"><span class="alert alert-danger">{{ assignError }}</span></p>
    <p v-if="agents.length === 0" class="empty">Aucun agent dans ce service.</p>
    <div v-else class="table-wrap">
      <table class="table">
        <thead>
          <tr>
            <th scope="col">Agent</th>
            <th scope="col">Corps</th>
            <th scope="col">Équipe</th>
            <th scope="col">Rotation et ligne de départ</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="a in agents" :key="a.id">
            <td>{{ a.firstName }} {{ a.lastName }}</td>
            <td>{{ a.corps ? corpsShortLabels[a.corps] : '—' }}</td>
            <td>{{ a.team ? teamLabels[a.team] : '—' }}</td>
            <td>
              <span v-if="!a.fullTime" class="muted">Temps partiel : hors cycle</span>
              <select
                v-else
                class="input"
                :value="assignmentOf(a.id) ? `${assignmentOf(a.id)!.rotation}:${assignmentOf(a.id)!.startingLine}` : ''"
                :aria-label="`Rotation de ${a.firstName} ${a.lastName}`"
                @change="assign(a, ($event.target as HTMLSelectElement).value)"
              >
                <option value="">Aucune</option>
                <optgroup v-for="{ r, i } in rotationsFor(a)" :key="i" :label="`Rotation ${i + 1}${r.nightOnly ? ' (nuit)' : ''}`">
                  <option v-for="(_, l) in r.lines" :key="l" :value="`${i}:${l}`">Rotation {{ i + 1 }}, départ semaine {{ l + 1 }}</option>
                </optgroup>
              </select>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </article>

  <div v-if="confirmDelete" class="dialog-backdrop" @click.self="confirmDelete = false">
    <div class="dialog card" role="alertdialog" aria-labelledby="cy-rm-title">
      <header class="card-head">
        <div>
          <h3 id="cy-rm-title">Supprimer le cycle du service ?</h3>
          <p>Les plannings déjà calculés gardent leur cycle ; les affectations des agents sont supprimées.</p>
        </div>
      </header>
      <footer class="card-foot">
        <button class="btn btn-secondary" type="button" @click="confirmDelete = false">Annuler</button>
        <button class="btn btn-danger" type="button" :disabled="!!busy" @click="remove">Supprimer</button>
      </footer>
    </div>
  </div>
</template>

<style scoped>
.card-head > .badge {
  flex: none;
  white-space: nowrap;
}

.settings {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: var(--space-4);
}

.settings .field {
  width: 13rem;
}

.settings .wide {
  flex-basis: 100%;
  margin: 0;
}

.status {
  padding-top: 0;
}

.problems ul {
  margin: var(--space-2) 0 0;
  padding-left: var(--space-5);
  max-height: 14rem;
  overflow: auto;
}

.rotation {
  padding: 0 var(--space-5) var(--space-4);
}

.rotation h4 {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  margin: 0 0 var(--space-2);
  font-size: var(--text-sm);
}

.trame td,
.trame th {
  padding: var(--space-1) var(--space-2);
  text-align: center;
}

.trame td.problem {
  background: var(--color-danger-50);
  box-shadow: inset 0 0 0 2px var(--color-danger-600, #dc2626);
}

.cell {
  width: 4.5rem;
  padding: 2px 4px;
  border: 1px solid var(--border);
  border-radius: var(--radius-sm, 4px);
  background: var(--color-gray-0);
  font: inherit;
  font-size: var(--text-sm);
  text-align: center;
}

.cell.rest {
  color: var(--text-secondary);
  background: var(--color-gray-50);
}

.kind-night {
  background: #e0e7ff;
  color: #4338ca;
}

.badge-warning,
.alert-warning {
  background: var(--color-warning-50);
  color: var(--color-warning-600);
}

.alert-warning {
  border: 1px solid var(--color-warning-600);
}

.spacer {
  flex: 1;
}
</style>
