plugins {
    kotlin("jvm") version "2.5.0"
    kotlin("plugin.serialization") version "2.5.0"
    application
    id("org.jooq.jooq-codegen-gradle") version "3.21.10"
}

group = "medroster"
version = "0.1.0"

repositories { mavenCentral() }

val ktorVersion = "3.6.2"
val jooqVersion = "3.21.10"

dependencies {
    implementation("io.ktor:ktor-server-core-jvm:$ktorVersion")
    implementation("io.ktor:ktor-server-netty-jvm:$ktorVersion")
    implementation("io.ktor:ktor-server-content-negotiation-jvm:$ktorVersion")
    implementation("io.ktor:ktor-serialization-kotlinx-json-jvm:$ktorVersion")
    implementation("io.ktor:ktor-server-auth-jvm:$ktorVersion")
    implementation("io.ktor:ktor-server-status-pages-jvm:$ktorVersion")
    implementation("com.auth0:java-jwt:4.6.2")
    implementation("com.auth0:jwks-rsa:0.24.2")
    implementation("org.postgresql:postgresql:42.7.15")
    implementation("org.jooq:jooq:$jooqVersion")
    jooqCodegen("org.postgresql:postgresql:42.7.15")
    implementation("com.zaxxer:HikariCP:7.1.0")
    implementation("com.google.ortools:ortools-java:9.15.6755")
    implementation("ch.qos.logback:logback-classic:1.6.8")

    testImplementation(kotlin("test"))
    testImplementation("io.ktor:ktor-server-test-host-jvm:$ktorVersion")
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    // Generated tai tests (tests/spec/): Cucumber-JVM scenarios + kotest property tests.
    testImplementation(platform("io.cucumber:cucumber-bom:8.1.0"))
    testImplementation("io.cucumber:cucumber-java")
    testImplementation("io.cucumber:cucumber-junit-platform-engine")
    testImplementation("org.junit.platform:junit-platform-suite")
    testImplementation("io.kotest:kotest-property:6.2.7")
}

// jOOQ classes generated from the Supabase schema (public tables). Regenerate after a
// migration with `supabase migration up` then `./gradlew jooqCodegen`; the output is
// committed so a build does not need a running database.
val generatedJooq = "src/generated/jooq"

jooq {
    configuration {
        jdbc {
            driver = "org.postgresql.Driver"
            url = System.getenv("JOOQ_DB_URL") ?: "jdbc:postgresql://127.0.0.1:54322/postgres"
            user = System.getenv("JOOQ_DB_USER") ?: "postgres"
            password = System.getenv("JOOQ_DB_PASSWORD") ?: "postgres"
        }
        generator {
            name = "org.jooq.codegen.JavaGenerator"
            database {
                name = "org.jooq.meta.postgres.PostgresDatabase"
                inputSchema = "public"
                includes = "app_users|hospital_configuration|services|service_cadres|agents|rosters|roster_agents|shift_types|shift_staffing|roster_shift_types|service_cycles|cycle_assignments"
            }
            generate {
                isRoutines = false
                isDeprecated = false
                isGeneratedAnnotation = false
                isJavaTimeTypes = true
            }
            target {
                packageName = "medroster.db"
                directory = generatedJooq
            }
        }
    }
}

sourceSets { main { java.srcDir(generatedJooq) } }

kotlin {
    jvmToolchain(25)
    compilerOptions { allWarningsAsErrors.set(true) }
    sourceSets {
        // tests/ holds the tai adapter (TaiAdapter.kt); tests/spec/ the generated, locked tests.
        test { kotlin.srcDir("tests") }
    }
}

application {
    mainClass.set("medroster.ApplicationKt")
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}

tasks.test {
    // Tests tagged "postgres" need the local Supabase database: they only run when
    // asked for, e.g. `./gradlew test -PincludeTags=postgres` (tai test leaves them out).
    val includeTags = providers.gradleProperty("includeTags").orNull
    useJUnitPlatform {
        if (includeTags != null) includeTags(*includeTags.split(",").toTypedArray()) else excludeTags("postgres")
    }
    if (includeTags != null) {
        outputs.upToDateWhen { false }
        filter { excludeTestsMatching("tai.*") } // the tai suites carry no such tag
    }
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
