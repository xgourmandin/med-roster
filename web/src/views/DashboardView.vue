<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useAuth } from '@/lib/auth'
import AppIcon, { type IconName } from '@/components/AppIcon.vue'

// Placeholder page: it sets the layout and the look of cards, figures and a
// roster grid. Every figure below is sample data, nothing is read from the API
// except its health.

const { displayName } = useAuth()

const greeting = computed(() => (new Date().getHours() < 18 ? 'Bonjour' : 'Bonsoir'))
const today = new Intl.DateTimeFormat('fr-FR', { weekday: 'long', day: 'numeric', month: 'long', year: 'numeric' }).format(
  new Date(),
)

const apiStatus = ref<'checking' | 'up' | 'down'>('checking')
onMounted(async () => {
  try {
    const response = await fetch('/health')
    apiStatus.value = response.ok ? 'up' : 'down'
  } catch {
    apiStatus.value = 'down'
  }
})

interface Stat {
  label: string
  value: string
  hint: string
  icon: IconName
}

const stats: Stat[] = [
  { label: 'Services', value: '4', hint: 'configurés', icon: 'services' },
  { label: 'Agents', value: '58', hint: 'dont 6 sans service', icon: 'agents' },
  { label: 'Plannings', value: '3', hint: 'cycles en cours', icon: 'calendar' },
  { label: 'Alertes', value: '2', hint: 'à vérifier', icon: 'alert' },
]

type Shift = 'M' | 'S' | 'N' | 'J12' | 'R'
const shiftNames: Record<Shift, string> = { M: 'Matin', S: 'Soir', N: 'Nuit', J12: 'Jour 12 h', R: 'Repos' }
const days = ['Lun 14', 'Mar 15', 'Mer 16', 'Jeu 17', 'Ven 18', 'Sam 19', 'Dim 20']
const roster: { name: string; corps: string; week: Shift[] }[] = [
  { name: 'Camille Martin', corps: 'IDE', week: ['M', 'M', 'R', 'S', 'S', 'R', 'R'] },
  { name: 'Hugo Bernard', corps: 'IDE', week: ['N', 'N', 'R', 'R', 'M', 'M', 'R'] },
  { name: 'Léa Dubois', corps: 'AS', week: ['J12', 'R', 'J12', 'R', 'R', 'J12', 'J12'] },
  { name: 'Nina Petit', corps: 'AS', week: ['S', 'R', 'M', 'M', 'R', 'S', 'S'] },
  { name: 'Yanis Moreau', corps: 'IDE', week: ['R', 'S', 'S', 'N', 'N', 'R', 'R'] },
]

const nextSteps = [
  { title: 'Compléter la configuration des services', done: true },
  { title: 'Ajouter les agents de chaque service', done: true },
  { title: 'Définir les postes et les besoins en effectifs', done: false },
  { title: 'Générer le premier planning de cycle', done: false },
]
</script>

<template>
  <div class="dashboard">
    <section class="hero">
      <div>
        <p class="date">{{ today }}</p>
        <h2>{{ greeting }}, {{ displayName }}</h2>
        <p class="sub">Voici un aperçu de l'activité de votre établissement.</p>
      </div>
      <div class="hero-side">
        <span class="badge sample">Données d'exemple</span>
        <span
          class="badge"
          :class="{ 'badge-success': apiStatus === 'up', 'badge-danger': apiStatus === 'down' }"
          :title="apiStatus === 'down' ? 'Lancez ./gradlew run' : undefined"
        >
          <span class="dot" /> API
          {{ apiStatus === 'checking' ? '…' : apiStatus === 'up' ? 'disponible' : 'injoignable' }}
        </span>
      </div>
    </section>

    <section class="stats">
      <article v-for="stat in stats" :key="stat.label" class="card stat">
        <span class="stat-icon"><AppIcon :name="stat.icon" /></span>
        <div>
          <p class="stat-label">{{ stat.label }}</p>
          <p class="stat-value">{{ stat.value }}</p>
          <p class="stat-hint">{{ stat.hint }}</p>
        </div>
      </article>
    </section>

    <section class="grid">
      <article class="card roster">
        <header class="card-head">
          <div>
            <h3>Planning de la semaine</h3>
            <p>Service de médecine polyvalente · semaine 2 du cycle</p>
          </div>
          <button class="btn btn-secondary" type="button" disabled>Ouvrir le planning</button>
        </header>
        <div class="table-wrap">
          <table>
            <thead>
              <tr>
                <th scope="col">Agent</th>
                <th v-for="day in days" :key="day" scope="col">{{ day }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="agent in roster" :key="agent.name">
                <th scope="row">
                  <span class="agent">{{ agent.name }}</span>
                  <span class="corps">{{ agent.corps }}</span>
                </th>
                <td v-for="(shift, i) in agent.week" :key="i">
                  <span class="shift" :class="`shift-${shift}`" :title="shiftNames[shift]">{{ shift }}</span>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <footer class="legend">
          <span v-for="(name, code) in shiftNames" :key="code">
            <span class="shift mini" :class="`shift-${code}`">{{ code }}</span> {{ name }}
          </span>
        </footer>
      </article>

      <article class="card steps">
        <header class="card-head">
          <div>
            <h3>Prochaines étapes</h3>
            <p>Mise en route de l'établissement</p>
          </div>
        </header>
        <ol>
          <li v-for="step in nextSteps" :key="step.title" :class="{ done: step.done }">
            <span class="check"><AppIcon v-if="step.done" name="check" :size="14" /></span>
            {{ step.title }}
          </li>
        </ol>
      </article>
    </section>
  </div>
</template>

<style scoped>
.dashboard {
  display: grid;
  gap: var(--space-6);
}

.hero {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  justify-content: space-between;
  gap: var(--space-4);
}

.date {
  font-size: var(--text-sm);
  color: var(--text-secondary);
  text-transform: capitalize;
}

.hero h2 {
  margin: var(--space-1) 0;
  font-size: var(--text-2xl);
  letter-spacing: -0.02em;
}

.sub {
  color: var(--text-secondary);
}

.hero-side {
  display: flex;
  gap: var(--space-2);
}

.sample {
  background: var(--color-warning-50);
  color: var(--color-warning-600);
}

.dot {
  width: 6px;
  height: 6px;
  border-radius: var(--radius-full);
  background: currentColor;
}

/* Figures */

.stats {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(200px, 40%), 1fr));
  gap: var(--space-4);
}

.stat {
  display: flex;
  gap: var(--space-4);
  padding: var(--space-5);
}

.stat-icon {
  display: grid;
  flex: none;
  place-items: center;
  width: 44px;
  height: 44px;
  border-radius: var(--radius-md);
  background: var(--color-primary-50);
  color: var(--color-primary-700);
}

.stat-label {
  font-size: var(--text-sm);
  color: var(--text-secondary);
}

.stat-value {
  font-size: var(--text-2xl);
  font-weight: var(--weight-bold);
  letter-spacing: -0.02em;
}

.stat-hint {
  font-size: var(--text-xs);
  color: var(--text-muted);
}

/* Cards */

.grid {
  display: grid;
  grid-template-columns: minmax(0, 2.2fr) minmax(260px, 1fr);
  gap: var(--space-4);
  align-items: start;
}

.card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-4);
  padding: var(--space-5) var(--space-5) var(--space-4);
}

.card-head h3 {
  font-size: var(--text-base);
}

.card-head p {
  font-size: var(--text-sm);
  color: var(--text-secondary);
}

/* Roster grid */

.table-wrap {
  overflow-x: auto;
}

table {
  width: 100%;
  border-collapse: collapse;
  font-size: var(--text-sm);
}

thead th {
  padding: var(--space-2) var(--space-3);
  border-top: 1px solid var(--border);
  border-bottom: 1px solid var(--border);
  background: var(--color-gray-25);
  font-size: var(--text-xs);
  font-weight: var(--weight-semibold);
  color: var(--text-secondary);
  text-align: center;
  white-space: nowrap;
}

thead th:first-child,
tbody th {
  padding-left: var(--space-5);
  text-align: left;
}

tbody th,
tbody td {
  padding: var(--space-2) var(--space-3);
  border-bottom: 1px solid var(--border);
}

tbody tr:last-child th,
tbody tr:last-child td {
  border-bottom: 0;
}

tbody td {
  text-align: center;
}

.agent {
  display: block;
  font-weight: var(--weight-medium);
  white-space: nowrap;
}

.corps {
  font-size: var(--text-xs);
  font-weight: var(--weight-regular);
  color: var(--text-muted);
}

.shift {
  display: inline-grid;
  place-items: center;
  min-width: 44px;
  height: 28px;
  padding: 0 var(--space-2);
  border-radius: var(--radius-sm);
  font-size: var(--text-xs);
  font-weight: var(--weight-semibold);
}

.shift.mini {
  min-width: 32px;
  height: 22px;
}

.shift-M {
  background: #e0f2fe;
  color: #0369a1;
}

.shift-S {
  background: #fef3c7;
  color: #b45309;
}

.shift-N {
  background: #e0e7ff;
  color: #4338ca;
}

.shift-J12 {
  background: var(--color-primary-50);
  color: var(--color-primary-700);
}

.shift-R {
  background: var(--bg-subtle);
  color: var(--text-muted);
}

.legend {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-4);
  padding: var(--space-3) var(--space-5) var(--space-4);
  border-top: 1px solid var(--border);
  font-size: var(--text-xs);
  color: var(--text-secondary);
}

/* Next steps */

.steps ol {
  display: grid;
  gap: var(--space-3);
  margin: 0;
  padding: 0 var(--space-5) var(--space-5);
  list-style: none;
  font-size: var(--text-sm);
}

.steps li {
  display: flex;
  align-items: center;
  gap: var(--space-3);
}

.steps li.done {
  color: var(--text-secondary);
  text-decoration: line-through;
  text-decoration-color: var(--text-muted);
}

.check {
  display: grid;
  flex: none;
  place-items: center;
  width: 20px;
  height: 20px;
  border: 1.5px solid var(--border-strong);
  border-radius: var(--radius-full);
}

.done .check {
  border-color: var(--color-primary-600);
  background: var(--color-primary-600);
  color: var(--color-gray-0);
}

@media (max-width: 1100px) {
  .grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
