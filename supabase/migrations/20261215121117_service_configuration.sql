-- F-001: hospital and service configuration.
-- The Kotlin backend (medroster.hospital) enforces the business rules; the
-- constraints and row-level security below repeat them so that direct access
-- through Supabase (PostgREST) cannot bypass them.

-- Application users: the role of each Supabase Auth user.
create table public.app_users (
  id uuid primary key references auth.users (id) on delete cascade,
  role text not null check (role in ('admin', 'cadre_de_sante', 'agent')),
  display_name text
);

-- @rule R-SERVICE-008 a single establishment
-- @rule R-SERVICE-011 the establishment's own facts live in the hospital configuration
create table public.hospital_configuration (
  id smallint primary key default 1 check (id = 1),
  establishment_id text not null default 'the_establishment' check (establishment_id = 'the_establishment'),
  art_l5_establishment boolean not null default true,
  category text check (category in ('L5_4', 'L5_5', 'L5_6'))
);
insert into public.hospital_configuration (id) values (1);

-- @rule R-SERVICE-001 the details later needed to compute rosters
create table public.services (
  id uuid primary key default gen_random_uuid(),
  -- @rule R-SERVICE-008
  establishment_id text not null default 'the_establishment' check (establishment_id = 'the_establishment'),
  -- @rule R-SERVICE-005 name and code unique in the establishment
  -- @rule R-SERVICE-009 name, code and night period mandatory
  name text not null unique check (btrim(name) <> ''),
  code text not null unique check (btrim(code) <> ''),
  -- @rule R-EFFECTIVE-007 only two night periods
  night_period text not null check (night_period in ('21:00-06:00', '22:00-07:00')),
  -- @rule R-SERVICE-009 optional settings default to off
  continuity_derogation boolean not null default false,
  discontinuous_derogation boolean not null default false,
  home_care boolean not null default false,
  comite_social_opinion_date date,
  comite_social_opinion_reference text,
  daily_rest_11h_agreement boolean not null default false,
  annualised boolean not null default false,
  collective_agreement_date date,
  collective_agreement_reference text,
  chambre_de_veille boolean not null default false,
  internat_all_year boolean not null default false,
  oncall_service text check (oncall_service in ('prelevement_transplantation')),
  -- @rule R-SERVICE-003 derogations need the comité social's opinion on record
  constraint derogation_needs_comite_social_opinion check (
    not (continuity_derogation or discontinuous_derogation)
    or (comite_social_opinion_date is not null and comite_social_opinion_reference is not null)
  ),
  -- @rule R-SERVICE-004 11 h rest agreement and annualisation need the collective agreement on record
  constraint agreement_settings_need_collective_agreement check (
    not (daily_rest_11h_agreement or annualised)
    or (collective_agreement_date is not null and collective_agreement_reference is not null)
  )
);

-- @rule R-ACCESS-004 cadres de santé and services are many-to-many
create table public.service_cadres (
  service_id uuid not null references public.services (id) on delete cascade,
  user_id uuid not null references public.app_users (id) on delete cascade,
  primary key (service_id, user_id)
);

-- @rule R-SERVICE-002 team and @rule R-SERVICE-010 work pattern belong to the agent
-- @rule R-SERVICE-006 agents outlive their service (set null)
create table public.agents (
  id uuid primary key default gen_random_uuid(),
  name text not null,
  team text check (team in ('jour', 'nuit', 'jour_et_nuit')),
  work_pattern text check (work_pattern in ('continu', 'discontinu')),
  service_id uuid references public.services (id) on delete set null
);

-- @rule R-SERVICE-006 rosters are deleted with their service
-- @rule R-SERVICE-007 a roster keeps the night period it was computed with
create table public.rosters (
  id uuid primary key default gen_random_uuid(),
  service_id uuid not null references public.services (id) on delete cascade,
  period date not null check (extract(day from period) = 1),
  night_period text not null check (night_period in ('21:00-06:00', '22:00-07:00')),
  unique (service_id, period)
);

-- Row-level security (direct Supabase access) -------------------------------

create function public.app_role() returns text
  language sql stable security definer set search_path = public
  as $$ select role from public.app_users where id = auth.uid() $$;

alter table public.app_users enable row level security;
alter table public.hospital_configuration enable row level security;
alter table public.services enable row level security;
alter table public.service_cadres enable row level security;
alter table public.agents enable row level security;
alter table public.rosters enable row level security;
-- agents and rosters: no policy yet (their features come later), so no direct access.

create policy "own row or admin" on public.app_users
  for select using (id = auth.uid() or public.app_role() = 'admin');

-- @rule R-SERVICE-011
create policy "admin reads hospital configuration" on public.hospital_configuration
  for select using (public.app_role() = 'admin');
create policy "admin updates hospital configuration" on public.hospital_configuration
  for update using (public.app_role() = 'admin') with check (public.app_role() = 'admin');

-- @rule R-ACCESS-005 admins see every service, a cadre only their own, others none
create policy "admin or own cadre reads services" on public.services
  for select using (
    public.app_role() = 'admin'
    or (public.app_role() = 'cadre_de_sante'
        and exists (select 1 from public.service_cadres sc where sc.service_id = services.id and sc.user_id = auth.uid()))
  );
-- @rule R-ACCESS-001 @rule R-ACCESS-003 only admins change services
create policy "admin writes services" on public.services
  for all using (public.app_role() = 'admin') with check (public.app_role() = 'admin');

-- @rule R-ACCESS-005
create policy "admin or own cadre reads service cadres" on public.service_cadres
  for select using (public.app_role() = 'admin' or user_id = auth.uid());
-- @rule R-ACCESS-006 only admins assign cadres
create policy "admin writes service cadres" on public.service_cadres
  for all using (public.app_role() = 'admin') with check (public.app_role() = 'admin');
