import { createApp } from 'vue'
import App from './App.vue'
import { router } from './router'
import { initAuth } from './lib/auth'
import './styles/tokens.css'
import './styles/base.css'

// Restore the Supabase session before the first navigation, so the router guard
// knows whether the user is signed in.
await initAuth()

createApp(App).use(router).mount('#app')
