-- F-002: an agent's corps (their type) is mandatory and one of a fixed list.
-- The Kotlin backend (medroster.hospital.AgentRules) enforces the rule; the
-- constraint below repeats it in the schema. No agent exists outside local
-- fixtures, so none is left without a corps.

-- @rule R-AGENT-002 the corps is mandatory
-- @rule R-AGENT-011 nurse (infirmiers) or nursing assistant (aides_soignants)
alter table public.agents
  alter column corps set not null,
  add constraint agents_corps_check check (corps in ('infirmiers', 'aides_soignants'));
