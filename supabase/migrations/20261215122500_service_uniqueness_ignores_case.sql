-- @rule R-SERVICE-005 @rule R-SERVICE-012 service name and code are unique regardless of letter case
alter table public.services drop constraint services_name_key;
alter table public.services drop constraint services_code_key;
create unique index services_name_ci_key on public.services (lower(name));
create unique index services_code_ci_key on public.services (lower(code));
