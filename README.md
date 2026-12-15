# MedRoster

Hospital staff rostering app for the fonction publique hospitalière (Décret n° 2002-9).

## Stack

- Kotlin (JDK 25) + Ktor for the backend API
- Google OR-Tools CP-SAT (official Java binding) for roster generation
- Local Supabase (Postgres + Auth) in `supabase/`
- Toolchain pinned with mise (`mise.toml`): Temurin 25, Gradle 9.9.4

## Getting started

```bash
mise install
npx supabase start        # local Postgres + Auth (Docker)
./gradlew test
./gradlew run             # http://localhost:8080/health
```

Business rules live in `spec/` and follow the tai workflow described in `CLAUDE.md`.
