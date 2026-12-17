import { createClient } from '@supabase/supabase-js'

const url = import.meta.env.VITE_SUPABASE_URL
const key = import.meta.env.VITE_SUPABASE_ANON_KEY

if (!url || !key) {
  throw new Error('VITE_SUPABASE_URL and VITE_SUPABASE_ANON_KEY must be set (see web/.env.example)')
}

/** The browser's Supabase client: Auth, and later direct reads allowed by RLS. */
export const supabase = createClient(url, key)
