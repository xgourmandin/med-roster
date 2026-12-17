<script setup lang="ts">
import BrandMark from '@/components/BrandMark.vue'
</script>

<template>
  <main class="not-found">
    <BrandMark />
    <h1>Page introuvable</h1>
    <p>Cette adresse ne correspond à aucune page de MedRoster.</p>
    <RouterLink to="/" class="btn btn-primary">Retour à l'accueil</RouterLink>
  </main>
</template>

<style scoped>
.not-found {
  display: grid;
  place-content: center;
  justify-items: center;
  gap: var(--space-4);
  min-height: 100vh;
  padding: var(--space-8);
  text-align: center;
}

.not-found h1 {
  margin-top: var(--space-4);
  font-size: var(--text-2xl);
}

.not-found p {
  color: var(--text-secondary);
}

.btn {
  text-decoration: none;
}
</style>
