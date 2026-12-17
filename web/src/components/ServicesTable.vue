<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useAuth } from '@/lib/auth'
import { errorMessage, hospitalApi, type Service } from '@/lib/hospital'
import AppIcon from '@/components/AppIcon.vue'

// The services the user can see: every service for an admin, their own for a
// cadre de santé (the API filters, R-ACCESS-005). Only an admin creates one.

const { profile } = useAuth()
// @rule R-ACCESS-001 only admins create services
const isAdmin = computed(() => profile.value?.role === 'admin')

const services = ref<Service[] | null>(null)
const error = ref('')

onMounted(async () => {
  try {
    services.value = (await hospitalApi.services()).sort((a, b) => a.name.localeCompare(b.name, 'fr'))
  } catch (e) {
    error.value = errorMessage(e)
  }
})

function settings(s: Service): string[] {
  const on: string[] = []
  if (s.continuityDerogation) on.push('Dérogation continuité')
  if (s.discontinuousDerogation) on.push('Dérogation discontinu')
  if (s.dailyRest11hAgreement) on.push('Repos 11 h')
  if (s.annualised) on.push('Annualisé')
  if (s.chambreDeVeille) on.push('Chambre de veille')
  if (s.internatAllYear) on.push('Internat')
  if (s.oncallService) on.push('Astreinte spécifique')
  return on
}
</script>

<template>
  <article class="card">
    <header class="card-head">
      <div>
        <h3>{{ services ? `${services.length} service${services.length > 1 ? 's' : ''}` : 'Services' }}</h3>
        <p>{{ isAdmin ? 'Tous les services de l’établissement.' : 'Les services dont vous êtes responsable.' }}</p>
      </div>
      <RouterLink v-if="isAdmin" :to="{ name: 'service-new' }" class="btn btn-primary">Nouveau service</RouterLink>
    </header>

    <p v-if="error" class="card-body"><span class="alert alert-danger">{{ error }}</span></p>
    <p v-else-if="!services" class="card-body muted">Chargement…</p>
    <p v-else-if="services.length === 0" class="empty">
      {{ isAdmin ? 'Aucun service pour l’instant. Créez le premier.' : 'Aucun service ne vous est confié.' }}
    </p>
    <div v-else class="table-wrap">
      <table class="table">
        <thead>
          <tr>
            <th scope="col">Service</th>
            <th scope="col">Code</th>
            <th scope="col">Période de nuit</th>
            <th scope="col">Cadres</th>
            <th scope="col">Réglages actifs</th>
            <th scope="col"><span class="sr-only">Ouvrir</span></th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="s in services" :key="s.id">
            <td>
              <RouterLink :to="{ name: 'service', params: { id: s.id } }" class="name">{{ s.name }}</RouterLink>
            </td>
            <td><span class="badge">{{ s.code }}</span></td>
            <td>{{ s.nightPeriod.replace('-', ' – ') }}</td>
            <td>{{ s.cadreIds.length }}</td>
            <td>
              <span v-if="settings(s).length === 0" class="muted">Aucun</span>
              <span v-else class="tags">
                <span v-for="t in settings(s)" :key="t" class="badge badge-primary">{{ t }}</span>
              </span>
            </td>
            <td class="num">
              <RouterLink :to="{ name: 'service', params: { id: s.id } }" class="btn btn-ghost btn-sm">
                Configurer <AppIcon name="chevron" :size="16" />
              </RouterLink>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </article>
</template>

<style scoped>
.name {
  font-weight: var(--weight-semibold);
  color: var(--text-primary);
  text-decoration: none;
}

.name:hover {
  color: var(--color-primary-700);
}

.tags {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-1);
}

a.btn {
  text-decoration: none;
}
</style>
