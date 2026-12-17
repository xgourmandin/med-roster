-- F-004: a service's work cycle (rotating trames) and the agents who follow it.
-- The Kotlin backend (medroster.hospital.CycleChecker, ServiceCycles) enforces
-- the business rules; the constraints below repeat what the schema can hold.

-- @rule R-CYCLE-004 a single cycle per service, with its own length in weeks
-- @rule R-CYCLE-001 1 to 12 weeks
-- @rule R-CYCLE-022 weeks and rotations (corps, night only, lines of 7 days)
create table public.service_cycles (
  id uuid primary key default gen_random_uuid(),
  service_id uuid not null unique references public.services (id) on delete cascade,
  weeks integer not null check (weeks between 1 and 12),
  -- @rule R-CYCLE-024 {"infirmiers": 1, "aides_soignants": 0}
  night_only_rotations jsonb not null default '{}'::jsonb,
  -- [{"corps": "infirmiers", "night_only": false, "lines": [[shift type id or null, x7], ...]}]
  rotations jsonb not null default '[]'::jsonb
);

-- @rule R-CYCLE-016 an agent follows one rotation of the cycle, from a starting line
create table public.cycle_assignments (
  agent_id uuid primary key references public.agents (id) on delete cascade,
  cycle_id uuid not null references public.service_cycles (id) on delete cascade,
  rotation integer not null check (rotation >= 0),
  starting_line integer not null check (starting_line >= 0)
);

-- @rule R-CYCLE-014 a computed roster keeps the cycle it was computed from
alter table public.rosters add column cycle jsonb;

alter table public.service_cycles enable row level security;
alter table public.cycle_assignments enable row level security;

-- @rule R-CYCLE-005 admins, and the cadres de santé of the service, read and write its cycle
create policy "admin or own cadre manages the cycle" on public.service_cycles
  for all using (public.configures_shifts_of(service_id)) with check (public.configures_shifts_of(service_id));

create policy "admin or own cadre manages cycle assignments" on public.cycle_assignments
  for all
  using (exists (select 1 from public.service_cycles c where c.id = cycle_id and public.configures_shifts_of(c.service_id)))
  with check (exists (select 1 from public.service_cycles c where c.id = cycle_id and public.configures_shifts_of(c.service_id)));
