-- Local development users, loaded by `npx supabase db reset` (seed.sql_paths in
-- config.jsonc). Never used outside the local stack.
--
--   admin.demo@medroster.test / medroster-demo   role admin
--   cadre.demo@medroster.test / medroster-demo   role cadre_de_sante
--
-- Re-runnable: apply it to a running local database without a reset with
--   docker exec -i supabase_db_med-roster psql -U postgres < supabase/seed.sql

create extension if not exists pgcrypto with schema extensions;

with demo (id, email, role, display_name) as (
  values
    ('00000000-0000-4000-8000-00000000a001'::uuid, 'admin.demo@medroster.test', 'admin', 'Alice Admin'),
    ('00000000-0000-4000-8000-00000000c001'::uuid, 'cadre.demo@medroster.test', 'cadre_de_sante', 'Claire Cadre')
),
new_users as (
  insert into auth.users (
    instance_id, id, aud, role, email, encrypted_password, email_confirmed_at,
    raw_app_meta_data, raw_user_meta_data, created_at, updated_at,
    confirmation_token, recovery_token, email_change_token_new, email_change,
    email_change_token_current, phone_change, phone_change_token, reauthentication_token
  )
  select
    '00000000-0000-0000-0000-000000000000', id, 'authenticated', 'authenticated', email,
    extensions.crypt('medroster-demo', extensions.gen_salt('bf')), now(),
    '{"provider":"email","providers":["email"]}', jsonb_build_object('display_name', display_name), now(), now(),
    '', '', '', '', '', '', '', ''
  from demo
  on conflict (id) do nothing
  returning id, email
),
new_identities as (
  insert into auth.identities (id, user_id, provider_id, provider, identity_data, last_sign_in_at, created_at, updated_at)
  select gen_random_uuid(), id, id::text, 'email',
    jsonb_build_object('sub', id::text, 'email', email, 'email_verified', true), now(), now(), now()
  from new_users
  returning user_id
)
insert into public.app_users (id, role, display_name)
select d.id, d.role, d.display_name
from demo d
where d.id in (select user_id from new_identities)
on conflict (id) do nothing;
