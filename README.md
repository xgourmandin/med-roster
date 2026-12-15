# MedRoster

Hospital staff rostering app for the fonction publique hospitalière (Décret n° 2002-9).

## Stack

- Kotlin (JDK 25) + Ktor for the backend API
- Google OR-Tools CP-SAT (official Java binding) for roster generation
- Local Supabase (Postgres + Auth) in `supabase/`
- jOOQ for SQL, with classes generated from the Supabase schema into `src/generated/jooq` (committed)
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

Integration tests against the local Supabase database are tagged `postgres` and left out of `./gradlew test`. Run them with:

```bash
./gradlew test -PincludeTags=postgres
```

Business rules live in `spec/` and follow the tai workflow described in `CLAUDE.md`.
