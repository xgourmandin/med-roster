-- F-003: a service's shift types and the staffing each one requires.
-- The Kotlin backend (medroster.hospital.ShiftRules) enforces the business
-- rules; the constraints below repeat what the schema can hold.

-- @rule R-SHIFT-001 configured per service
-- @rule R-SHIFT-003 name, code, colour, start and end time
-- @rule R-SHIFT-006 a single continuous period
create table public.shift_types (
  id uuid primary key default gen_random_uuid(),
  service_id uuid not null references public.services (id) on delete cascade,
  -- order in which the service lists its shift types
  position integer not null,
  -- @rule R-SHIFT-014 name and code mandatory, colour always set
  name text not null check (btrim(name) <> ''),
  code text not null check (btrim(code) <> ''),
  color text not null check (btrim(color) <> ''),
  -- minutes after midnight; an end at or before the start is on the next day
  start_minute integer not null check (start_minute between 0 and 1439),
  end_minute integer not null check (end_minute between 0 and 1439)
);

-- @rule R-SHIFT-004 @rule R-SHIFT-015 name and code unique within the service, regardless of letter case
create unique index shift_types_service_name_ci_key on public.shift_types (service_id, lower(name));
create unique index shift_types_service_code_ci_key on public.shift_types (service_id, lower(code));

-- @rule R-SHIFT-002 a number of agents per shift type and per corps
-- @rule R-SHIFT-011 0 or more
-- @rule R-SHIFT-012 for weekdays and for weekends
create table public.shift_staffing (
  shift_type_id uuid not null references public.shift_types (id) on delete cascade,
  day_kind text not null check (day_kind in ('weekday', 'weekend')),
  corps text not null check (corps in ('infirmiers', 'aides_soignants')),
  required integer not null check (required >= 0),
  primary key (shift_type_id, day_kind, corps)
);

-- @rule R-SHIFT-013 a computed roster keeps the shift types it was computed with
create table public.roster_shift_types (
  roster_id uuid not null references public.rosters (id) on delete cascade,
  position integer not null,
  shift_type_id uuid not null,
  name text not null,
  code text not null,
  color text not null,
  start_minute integer not null,
  end_minute integer not null,
  -- {"weekday": {"infirmiers": 4, ...}, "weekend": {...}}
  staffing jsonb not null,
  primary key (roster_id, position)
);

alter table public.shift_types enable row level security;
alter table public.shift_staffing enable row level security;
alter table public.roster_shift_types enable row level security;

-- @rule R-ACCESS-008 admins, and the cadres de santé of the service, read and write its shift types
create function public.configures_shifts_of(service uuid) returns boolean
  language sql stable security definer set search_path = public as $$
    select public.app_role() = 'admin'
      or (public.app_role() = 'cadre_de_sante'
          and exists (select 1 from public.service_cadres sc where sc.service_id = service and sc.user_id = auth.uid()))
  $$;

create policy "admin or own cadre manages shift types" on public.shift_types
  for all using (public.configures_shifts_of(service_id)) with check (public.configures_shifts_of(service_id));

create policy "admin or own cadre manages shift staffing" on public.shift_staffing
  for all
  using (exists (select 1 from public.shift_types t where t.id = shift_type_id and public.configures_shifts_of(t.service_id)))
  with check (exists (select 1 from public.shift_types t where t.id = shift_type_id and public.configures_shifts_of(t.service_id)));
-- roster_shift_types: no policy (rosters have none yet), so no direct access.
