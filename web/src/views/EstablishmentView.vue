<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useAuth } from '@/lib/auth'
import {
  categoryLabels,
  errorMessage,
  hospitalApi,
  type EstablishmentCategory,
  type Hospital,
} from '@/lib/hospital'
import ServicesTable from '@/components/ServicesTable.vue'

// The hospital configuration: the single establishment's own facts, then its
// services. Only an admin configures the hospital (R-ACCESS-001, R-SERVICE-011);
// the API refuses anyone else.

const { profile } = useAuth()
// @rule R-SERVICE-011 the establishment's facts are an admin's
const isAdmin = computed(() => profile.value?.role === 'admin')

const hospital = ref<Hospital | null>(null)
const artL5 = ref(true)
const category = ref<EstablishmentCategory | ''>('')
const loadError = ref('')
const saving = ref(false)
const saveError = ref('')
const saved = ref(false)

const dirty = computed(
  () =>
    hospital.value !== null &&
    (artL5.value !== hospital.value.artL5Establishment || (category.value || null) !== hospital.value.category),
)

function show(h: Hospital) {
  hospital.value = h
  artL5.value = h.artL5Establishment
  category.value = h.category ?? ''
}

onMounted(async () => {
  if (!isAdmin.value) return
  try {
    show(await hospitalApi.hospital())
  } catch (e) {
    loadError.value = errorMessage(e)
  }
})

async function save() {
  saving.value = true
  saveError.value = ''
  saved.value = false
  try {
    show(await hospitalApi.saveHospital({ artL5Establishment: artL5.value, category: category.value || null }))
    saved.value = true
  } catch (e) {
    saveError.value = errorMessage(e)
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <div class="page">
    <section class="page-head">
      <div>
        <h2>Configuration de l’établissement</h2>
        <p>Les caractéristiques de l’établissement et ses services, utilisées pour calculer les plannings.</p>
      </div>
    </section>

    <p v-if="!isAdmin" class="alert alert-info">
      Seul un administrateur configure l’établissement. Vous pouvez consulter vos services depuis le menu Services.
    </p>

    <template v-else>
      <article class="card">
        <header class="card-head">
          <div>
            <h3>Établissement</h3>
            <p>L’application gère un seul établissement : tous les services lui appartiennent.</p>
          </div>
        </header>
        <div class="card-body">
          <p v-if="loadError" class="alert alert-danger">{{ loadError }}</p>
          <p v-else-if="!hospital" class="muted">Chargement…</p>
          <form v-else id="establishment-form" class="form-grid" @submit.prevent="save">
            <div class="field">
              <span class="field-label">Statut</span>
              <label class="check-row boxed">
                <input v-model="artL5" type="checkbox" />
                <span>Établissement mentionné à l’article L. 5 du CGFP</span>
              </label>
              <span class="hint">Fonction publique hospitalière (décret n° 2002-9).</span>
            </div>
            <div class="field">
              <label for="category">Catégorie</label>
              <select id="category" v-model="category" class="input">
                <option value="">Aucune de ces catégories</option>
                <option v-for="(label, code) in categoryLabels" :key="code" :value="code">{{ label }}</option>
              </select>
              <span class="hint">Les établissements L. 5, 4° à 6° ont des règles propres (internat, chambre de veille).</span>
            </div>
          </form>
        </div>
        <footer v-if="hospital" class="card-foot">
          <span v-if="saveError" class="alert alert-danger">{{ saveError }}</span>
          <span v-else-if="saved && !dirty" class="badge badge-success">Enregistré</span>
          <button class="btn btn-primary" type="submit" form="establishment-form" :disabled="saving || !dirty">
            {{ saving ? 'Enregistrement…' : 'Enregistrer' }}
          </button>
        </footer>
      </article>

      <ServicesTable />
    </template>
  </div>
</template>

<style scoped>
.field-label {
  font-size: var(--text-sm);
  font-weight: var(--weight-medium);
}

/* Same height and frame as the select beside it, so both columns line up. */
.check-row.boxed {
  align-items: center;
  height: 42px;
  padding: 0 var(--space-3);
  border: 1px solid var(--border);
  border-radius: var(--radius-md);
}

.check-row.boxed input {
  margin: 0;
}
</style>
