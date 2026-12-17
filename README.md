# MedRoster

Hospital staff rostering app for the fonction publique hospitalière (Décret n° 2002-9).

## Stack

- Kotlin (JDK 25) + Ktor for the backend API
- Google OR-Tools CP-SAT (official Java binding) for roster generation
- Local Supabase (Postgres + Auth) in `supabase/`
- jOOQ for SQL, with classes generated from the Supabase schema into `src/generated/jooq` (committed)
- Web app in `web/`: Vue 3 + TypeScript (strict) + Vite, signing in with Supabase Auth through supabase-js
- Toolchain pinned with mise (`mise.toml`): Temurin 25, Gradle 9.9.4

## Getting started

```bash
mise install
npx supabase start        # local Postgres + Auth (Docker)
./gradlew test
./gradlew run             # http://localhost:8080/health
```

After adding a migration, apply it and regenerate the jOOQ classes:

```bash
npx supabase migration up
./gradlew jooqCodegen     # reads the local Supabase DB (127.0.0.1:54322)
```

## Web app

```bash
cd web
cp .env.example .env.local   # then paste the publishable key from `npx supabase status`
npm install
npm run dev                  # http://127.0.0.1:3000 (the Supabase Auth site_url)
```

The dev server proxies `/api` and `/health` to the Ktor API on port 8080, so run the backend
alongside it (`./gradlew run`, with `DATABASE_URL` set to use the local database). `npm run build`
type-checks and builds, `npm test` runs the unit tests.

Local demo users come from `supabase/seed.sql` (loaded by `npx supabase db reset`, or applied to a
running stack with `docker exec -i supabase_db_med-roster psql -U postgres < supabase/seed.sql`):
`admin.demo@medroster.test` and `cadre.demo@medroster.test`, password `medroster-demo`.

The look and feel is set by the design tokens in `web/src/styles/tokens.css` and the shared
classes in `web/src/styles/base.css`.

Integration tests against the local Supabase database are tagged `postgres` and left out of `./gradlew test`. Run them with:

```bash
./gradlew test -PincludeTags=postgres
```

Business rules live in `spec/` and follow the tai workflow described in `CLAUDE.md`.
