<script setup lang="ts">
withDefaults(defineProps<{ inverted?: boolean }>(), { inverted: false })
</script>

<template>
  <span class="brand" :class="{ inverted }">
    <svg class="mark" viewBox="0 0 32 32" aria-hidden="true">
      <rect width="32" height="32" rx="8" />
      <path d="M13 7h6v6h6v6h-6v6h-6v-6H7v-6h6z" />
    </svg>
    <span class="name">Med<strong>Roster</strong></span>
  </span>
</template>

<style scoped>
.brand {
  display: inline-flex;
  align-items: center;
  gap: var(--space-3);
  font-size: var(--text-lg);
  color: var(--text-primary);
  letter-spacing: -0.01em;
}

.mark {
  width: 32px;
  height: 32px;
}

.mark rect {
  fill: var(--color-primary-700);
}

.mark path {
  fill: var(--color-gray-0);
}

.name {
  font-weight: var(--weight-medium);
}

.name strong {
  font-weight: var(--weight-bold);
  color: var(--color-primary-700);
}

.inverted {
  color: var(--color-gray-0);
}

.inverted .mark rect {
  fill: var(--color-gray-0);
}

.inverted .mark path {
  fill: var(--color-primary-700);
}

.inverted .name strong {
  color: var(--color-primary-100);
}
</style>
