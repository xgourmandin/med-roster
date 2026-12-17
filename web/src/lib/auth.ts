import { computed, ref } from 'vue'
import type { Session } from '@supabase/supabase-js'
import { supabase } from './supabase'

export type Role = 'admin' | 'cadre_de_sante' | 'agent'

/** The signed-in user's row in public.app_users (readable by its owner through RLS). */
export interface Profile {
  id: string
  role: Role
  display_name: string | null
}

const session = ref<Session | null>(null)
const profile = ref<Profile | null>(null)

async function loadProfile(userId: string | undefined): Promise<void> {
  if (!userId) {
    profile.value = null
    return
  }
  const { data } = await supabase
    .from('app_users')
    .select('id, role, display_name')
    .eq('id', userId)
    .maybeSingle<Profile>()
  profile.value = data
}

let initialised: Promise<void> | null = null

/** Reads the stored session once and follows later sign-ins, sign-outs and refreshes. */
export function initAuth(): Promise<void> {
  initialised ??= (async () => {
    const { data } = await supabase.auth.getSession()
    session.value = data.session
    await loadProfile(data.session?.user.id)
    supabase.auth.onAuthStateChange((event, next) => {
      session.value = next
      if (event === 'SIGNED_IN' || event === 'SIGNED_OUT' || event === 'USER_UPDATED') {
        // Supabase forbids awaiting other Supabase calls inside this callback.
        setTimeout(() => void loadProfile(next?.user.id), 0)
      }
    })
  })()
  return initialised
}

export async function signIn(email: string, password: string): Promise<string | null> {
  const { data, error } = await supabase.auth.signInWithPassword({ email, password })
  if (error) return error.code === 'invalid_credentials' ? 'invalid_credentials' : error.message
  session.value = data.session
  await loadProfile(data.user?.id)
  return null
}

export async function signOut(): Promise<void> {
  await supabase.auth.signOut()
  session.value = null
  profile.value = null
}

export function isSignedIn(): boolean {
  return session.value !== null
}

export function useAuth() {
  return {
    session,
    profile,
    email: computed(() => session.value?.user.email ?? ''),
    displayName: computed(() => profile.value?.display_name || session.value?.user.email || ''),
  }
}

/** The current access token, for the Authorization header of API calls. */
export function accessToken(): string | null {
  return session.value?.access_token ?? null
}
