<script setup lang="ts">
import { ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { signIn } from '@/lib/auth'
import { safeRedirect } from '@/router/guard'
import AppIcon from '@/components/AppIcon.vue'
import BrandMark from '@/components/BrandMark.vue'

const route = useRoute()
const router = useRouter()

const email = ref('')
const password = ref('')
const submitting = ref(false)
const error = ref<string | null>(null)

async function submit() {
  error.value = null
  submitting.value = true
  try {
    const failure = await signIn(email.value.trim(), password.value)
    if (failure === null) {
      await router.replace(safeRedirect(route.query.redirect))
      return
    }
    error.value =
      failure === 'invalid_credentials'
        ? 'Adresse e-mail ou mot de passe incorrect.'
        : `La connexion a échoué : ${failure}`
  } catch {
    error.value = 'Le service de connexion est injoignable. Réessayez dans un instant.'
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div class="login">
    <aside class="showcase">
      <BrandMark inverted />
      <div class="pitch">
        <h1>Des plannings justes, conformes et sereins.</h1>
        <p>
          MedRoster construit les plannings de vos équipes soignantes dans le respect des règles du temps de
          travail de la fonction publique hospitalière.
        </p>
      </div>
      <ul class="points">
        <li><AppIcon name="check" :size="18" /> Repos quotidiens et hebdomadaires respectés</li>
        <li><AppIcon name="check" :size="18" /> Besoins en effectifs par poste et par jour</li>
        <li><AppIcon name="check" :size="18" /> Cycles de travail de 1 à 12 semaines</li>
      </ul>
    </aside>

    <main class="panel">
      <form class="form" novalidate @submit.prevent="submit">
        <BrandMark class="mobile-brand" />
        <header>
          <h2>Connexion</h2>
          <p>Accédez à votre espace avec votre adresse e-mail professionnelle.</p>
        </header>

        <div v-if="error" class="alert alert-danger" role="alert">{{ error }}</div>

        <div class="field">
          <label for="email">Adresse e-mail</label>
          <div class="input-icon">
            <AppIcon name="mail" :size="18" />
            <input
              id="email"
              v-model="email"
              class="input"
              type="email"
              autocomplete="username"
              placeholder="prenom.nom@hopital.fr"
              required
              autofocus
            />
          </div>
        </div>

        <div class="field">
          <label for="password">Mot de passe</label>
          <div class="input-icon">
            <AppIcon name="lock" :size="18" />
            <input
              id="password"
              v-model="password"
              class="input"
              type="password"
              autocomplete="current-password"
              required
            />
          </div>
        </div>

        <button class="btn btn-primary submit" type="submit" :disabled="submitting || !email || !password">
          {{ submitting ? 'Connexion…' : 'Se connecter' }}
        </button>

        <p class="help">Pas encore de compte ? Les comptes sont créés par votre établissement.</p>
      </form>
    </main>
  </div>
</template>

<style scoped>
.login {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  min-height: 100vh;
}

.showcase {
  position: relative;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  gap: var(--space-10);
  padding: var(--space-12);
  color: var(--color-gray-0);
  background:
    radial-gradient(circle at 15% 85%, rgb(255 255 255 / 0.09) 0, transparent 40%),
    radial-gradient(circle at 90% 10%, rgb(255 255 255 / 0.08) 0, transparent 35%),
    linear-gradient(150deg, var(--color-primary-700), var(--color-primary-800) 60%, #0b3f3c);
  overflow: hidden;
}

.pitch {
  max-width: 30rem;
}

.pitch h1 {
  font-size: 2.25rem;
  letter-spacing: -0.02em;
  margin-bottom: var(--space-4);
}

.pitch p {
  font-size: var(--text-lg);
  color: var(--color-primary-100);
}

.points {
  display: grid;
  gap: var(--space-3);
  margin: 0;
  padding: 0;
  list-style: none;
  color: var(--color-primary-50);
}

.points li {
  display: flex;
  align-items: center;
  gap: var(--space-3);
}

.points svg {
  flex: none;
  padding: 3px;
  border-radius: var(--radius-full);
  background: rgb(255 255 255 / 0.15);
  box-sizing: content-box;
}

.panel {
  display: grid;
  place-items: center;
  padding: var(--space-8);
  background: var(--bg-surface);
}

.form {
  display: grid;
  gap: var(--space-5);
  width: 100%;
  max-width: 24rem;
}

.form header h2 {
  font-size: var(--text-2xl);
  letter-spacing: -0.01em;
  margin-bottom: var(--space-2);
}

.form header p {
  color: var(--text-secondary);
}

.input-icon {
  position: relative;
  display: flex;
}

.input-icon svg {
  position: absolute;
  top: 50%;
  left: var(--space-3);
  transform: translateY(-50%);
  color: var(--text-muted);
  pointer-events: none;
}

.input-icon .input {
  flex: 1;
  padding-left: 2.5rem;
}

.submit {
  height: 44px;
  margin-top: var(--space-1);
}

.help {
  font-size: var(--text-sm);
  color: var(--text-secondary);
  text-align: center;
}

.mobile-brand {
  display: none;
}

@media (max-width: 860px) {
  .login {
    grid-template-columns: 1fr;
  }

  .showcase {
    display: none;
  }

  .mobile-brand {
    display: inline-flex;
    margin-bottom: var(--space-4);
  }
}
</style>
