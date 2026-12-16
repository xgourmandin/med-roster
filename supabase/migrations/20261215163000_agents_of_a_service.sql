-- F-002: agents of a service.
-- The Kotlin backend (medroster.hospital) enforces the business rules; the
-- constraints below repeat what the schema can hold.

-- @rule R-AGENT-006 an agent signs in with their email; app_users keeps it for agents
alter table public.app_users add column email text;

-- Agents created before F-002 had no identity (only fixtures): they cannot be
-- kept without an email, so the table is emptied.
delete from public.agents;

-- @rule R-AGENT-001 who the agent is and the work dispositions rosters need
-- @rule R-AGENT-006 the agent is an application user: same id
alter table public.agents
  drop column name,
  add column first_name text not null check (btrim(first_name) <> ''),
  add column last_name text not null check (btrim(last_name) <> ''),
  add column email text not null check (btrim(email) <> ''),
  add column corps text,
  -- @rule R-AGENT-002 full time by default, other dispositions unset
  add column full_time boolean not null default true,
  add column agent_status text check (agent_status in ('mi_temps_therapeutique', 'temps_partiel_L612_3')),
  add column time_counted_in_days boolean,
  add constraint agents_user_fkey foreign key (id) references public.app_users (id) on delete cascade;
alter table public.agents alter column id drop default;

-- @rule R-AGENT-003 @rule R-AGENT-007 the email is unique among agents, regardless of letter case
create unique index agents_email_ci_key on public.agents (lower(email));

-- @rule R-AGENT-008 a computed roster keeps the agents it was computed with
create table public.roster_agents (
  roster_id uuid not null references public.rosters (id) on delete cascade,
  agent_id uuid not null references public.agents (id) on delete cascade,
  primary key (roster_id, agent_id)
);
alter table public.roster_agents enable row level security;
-- roster_agents: no policy (rosters have none yet), so no direct access.
