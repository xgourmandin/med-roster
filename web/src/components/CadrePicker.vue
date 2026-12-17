<script setup lang="ts">
import { computed, ref } from 'vue'
import { cadreName, type Cadre } from '@/lib/hospital'
import AppIcon from '@/components/AppIcon.vue'

// Picks a service's cadres de santé among many: the chosen ones as chips, and a
// search field that suggests the others by name or e-mail.

const props = defineProps<{ cadres: Cadre[]; disabled?: boolean; inputId?: string }>()
const selected = defineModel<string[]>({ required: true })

const query = ref('')
const open = ref(false)
const highlighted = ref(0)

const byId = computed(() => new Map(props.cadres.map((c) => [c.id, c])))
const chosen = computed(() => selected.value.map((id) => byId.value.get(id) ?? { id, displayName: null, email: null }))

function normalise(text: string) {
  return text.normalize('NFD').replace(/\p{Diacritic}/gu, '').toLowerCase()
}

const MAX_SUGGESTIONS = 8
const matches = computed(() => {
  const q = normalise(query.value.trim())
  return props.cadres
    .filter((c) => !selected.value.includes(c.id))
    .filter((c) => !q || normalise(`${c.displayName ?? ''} ${c.email ?? ''}`).includes(q))
    .sort((a, b) => cadreName(a).localeCompare(cadreName(b), 'fr'))
})
const suggestions = computed(() => matches.value.slice(0, MAX_SUGGESTIONS))

function add(cadre: Cadre) {
  selected.value = [...selected.value, cadre.id]
  query.value = ''
  highlighted.value = 0
}

function remove(id: string) {
  selected.value = selected.value.filter((s) => s !== id)
}

function onKey(event: KeyboardEvent) {
  if (event.key === 'ArrowDown') {
    open.value = true
    highlighted.value = Math.min(highlighted.value + 1, suggestions.value.length - 1)
  } else if (event.key === 'ArrowUp') {
    highlighted.value = Math.max(highlighted.value - 1, 0)
  } else if (event.key === 'Enter') {
    event.preventDefault()
    const pick = suggestions.value[highlighted.value]
    if (open.value && pick) add(pick)
  } else if (event.key === 'Escape') {
    open.value = false
  } else if (event.key === 'Backspace' && !query.value && selected.value.length) {
    remove(selected.value[selected.value.length - 1]!)
  }
}
</script>

<template>
  <div class="picker" :class="{ disabled }">
    <div class="box">
      <span v-for="c in chosen" :key="c.id" class="chip">
        {{ cadreName(c) }}
        <button v-if="!disabled" type="button" class="chip-remove" @click="remove(c.id)">
          <AppIcon name="close" :size="14" /><span class="sr-only">Retirer {{ cadreName(c) }}</span>
        </button>
      </span>
      <input
        v-if="!disabled"
        :id="inputId"
        v-model="query"
        class="search"
        type="text"
        role="combobox"
        autocomplete="off"
        :aria-expanded="open && suggestions.length > 0"
        aria-autocomplete="list"
        :placeholder="chosen.length ? 'Ajouter un cadre…' : 'Rechercher un cadre par nom ou e-mail…'"
        @focus="open = true"
        @input="(open = true), (highlighted = 0)"
        @blur="open = false"
        @keydown="onKey"
      />
    </div>
    <ul v-if="open && !disabled" class="list card" role="listbox">
      <li
        v-for="(c, i) in suggestions"
        :key="c.id"
        role="option"
        :aria-selected="i === highlighted"
        :class="{ active: i === highlighted }"
        @mousedown.prevent="add(c)"
        @mouseenter="highlighted = i"
      >
        <span class="name">{{ cadreName(c) }}</span>
        <span v-if="c.displayName && c.email" class="email">{{ c.email }}</span>
      </li>
      <li v-if="suggestions.length === 0" class="none">
        {{ cadres.length === 0 ? 'Aucun utilisateur n’a le rôle cadre de santé.' : 'Aucun autre cadre ne correspond.' }}
      </li>
      <li v-else-if="matches.length > suggestions.length" class="none">
        {{ matches.length - suggestions.length }} autre(s) : précisez la recherche.
      </li>
    </ul>
  </div>
</template>

<style scoped>
.picker {
  position: relative;
}

.box {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-2);
  min-height: 42px;
  padding: var(--space-1) var(--space-2);
  border: 1px solid var(--border-strong);
  border-radius: var(--radius-md);
  background: var(--bg-surface);
}

.box:focus-within {
  border-color: var(--color-primary-600);
  box-shadow: var(--focus-ring);
}

.disabled .box {
  background: var(--bg-subtle);
}

.chip {
  display: inline-flex;
  align-items: center;
  gap: var(--space-1);
  height: 28px;
  padding: 0 var(--space-1) 0 var(--space-3);
  border-radius: var(--radius-full);
  background: var(--color-primary-50);
  color: var(--color-primary-800);
  font-size: var(--text-sm);
  font-weight: var(--weight-medium);
}

.disabled .chip {
  padding-right: var(--space-3);
}

.chip-remove {
  display: grid;
  place-items: center;
  width: 22px;
  height: 22px;
  padding: 0;
  border: 0;
  border-radius: var(--radius-full);
  background: transparent;
  color: inherit;
  cursor: pointer;
}

.chip-remove:hover {
  background: var(--color-primary-100);
}

.search {
  flex: 1;
  min-width: 200px;
  height: 32px;
  border: 0;
  outline: none;
  background: transparent;
  font: inherit;
  color: var(--text-primary);
}

.search:focus {
  box-shadow: none;
}

.list {
  position: absolute;
  top: calc(100% + var(--space-1));
  left: 0;
  right: 0;
  z-index: 5;
  max-height: 280px;
  margin: 0;
  padding: var(--space-1);
  overflow-y: auto;
  list-style: none;
  box-shadow: var(--shadow-lg);
}

.list li {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: var(--space-3);
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius-sm);
  font-size: var(--text-sm);
  cursor: pointer;
}

.list li.active {
  background: var(--bg-subtle);
}

.list .email {
  font-size: var(--text-xs);
  color: var(--text-secondary);
}

.list li.none {
  color: var(--text-secondary);
  cursor: default;
}
</style>
