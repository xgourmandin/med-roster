package medroster.hospital

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Persistence round trips of [JooqHospitalStore] against the local Supabase
 * Postgres (`npx supabase start`, migrations applied). Tagged "postgres": not
 * part of `./gradlew test` or `tai test`; run with `./gradlew test -PincludeTags=postgres`.
 *
 * Checks that what the store writes reads back the same, not business rules
 * (those are covered by the tai-generated tests). Every row it creates is
 * removed afterwards; service names and codes carry a random suffix.
 */
@Tag("postgres")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class JooqHospitalStoreIT {
    private val dataSource = HikariDataSource(
        HikariConfig().apply {
            jdbcUrl = System.getenv("TEST_DATABASE_URL") ?: "jdbc:postgresql://127.0.0.1:54322/postgres"
            username = System.getenv("TEST_DATABASE_USER") ?: "postgres"
            password = System.getenv("TEST_DATABASE_PASSWORD") ?: "postgres"
            maximumPoolSize = 2
        },
    )
    private val store = JooqHospitalStore(dataSource)
    private val hospital = HospitalAdmin(store)

    /** Sign-in accounts made directly in auth.users, standing in for Supabase Auth's admin API. */
    private val accounts = AgentAccounts { email, _, _ ->
        UUID.randomUUID().also {
            sql("insert into auth.users (id, aud, role, email) values (?, 'authenticated', 'authenticated', ?)", it, email)
            agentIds += it
        }.toString()
    }
    private val agentManagement = AgentManagement(store, accounts)
    private val suffix = UUID.randomUUID().toString().take(8)

    private val adminId = UUID.randomUUID()
    private val cadreId = UUID.randomUUID()
    private val otherCadreId = UUID.randomUUID()
    private lateinit var admin: User
    private val serviceIds = mutableListOf<String>()
    private val agentIds = mutableListOf<UUID>()
    private var savedConfiguration: HospitalConfiguration? = null

    private fun sql(statement: String, vararg params: Any?) = dataSource.connection.use { c ->
        c.prepareStatement(statement).use { st ->
            params.forEachIndexed { i, p -> st.setObject(i + 1, p) }
            st.executeUpdate()
        }
    }

    @BeforeAll
    fun users() {
        listOf(adminId to "admin", cadreId to "cadre_de_sante", otherCadreId to "cadre_de_sante").forEach { (id, role) ->
            sql("insert into auth.users (id, aud, role, email) values (?, 'authenticated', 'authenticated', ?)", id, "it-$id@medroster.test")
            sql("insert into public.app_users (id, role) values (?, ?)", id, role)
        }
        admin = store.user(adminId.toString())!!
        savedConfiguration = store.hospitalConfiguration()
    }

    @AfterAll
    fun cleanUp() {
        serviceIds.forEach { sql("delete from public.services where id = ?", UUID.fromString(it)) }
        agentIds.forEach { sql("delete from auth.users where id = ?", it) }
        listOf(adminId, cadreId, otherCadreId).forEach { sql("delete from auth.users where id = ?", it) }
        savedConfiguration?.let(store::saveHospitalConfiguration)
        dataSource.close()
    }

    private fun <T> done(outcome: Outcome<T>): T = assertIs<Outcome.Done<T>>(outcome).value

    private fun create(name: String, draft: ServiceDraft = ServiceDraft()): Service =
        done(
            hospital.createService(
                admin,
                draft.copy(
                    name = "$name $suffix",
                    code = "${name.take(4).uppercase()}-$suffix",
                    cadreIds = draft.cadreIds ?: setOf(cadreId.toString()),
                    nightPeriod = draft.nightPeriod ?: NightPeriod.DEFAULT,
                ),
            ),
        ).also { serviceIds += it.id }

    @Test
    fun `user role is read back`() {
        assertEquals(Role.ADMIN, admin.role)
        assertEquals(Role.CADRE_DE_SANTE, store.user(cadreId.toString())?.role)
        assertNull(store.user(UUID.randomUUID().toString()))
        assertNull(store.user("not-a-uuid"))
    }

    @Test
    fun `every service field round-trips`() {
        val created = create(
            "Reanimation",
            ServiceDraft(
                cadreIds = setOf(cadreId.toString(), otherCadreId.toString()),
                nightPeriod = NightPeriod.FROM_22_TO_07,
                continuityDerogation = true,
                discontinuousDerogation = true,
                homeCare = true,
                comiteSocialOpinion = FormalRecord(LocalDate.of(2026, 11, 2), "CSE-7"),
                dailyRest11hAgreement = true,
                annualised = true,
                collectiveAgreement = FormalRecord(LocalDate.of(2026, 10, 1), "ACC-1"),
                chambreDeVeille = true,
                internatAllYear = true,
                oncallService = OncallService.PRELEVEMENT_TRANSPLANTATION,
            ),
        )
        assertEquals(created, store.service(created.id))
        assertTrue(store.services().any { it == created })
    }

    @Test
    fun `an update clears optional fields and replaces cadres`() {
        val created = create(
            "Cardiologie",
            ServiceDraft(annualised = true, collectiveAgreement = FormalRecord(LocalDate.of(2026, 10, 1), "ACC-1")),
        )
        val updated = done(
            hospital.updateService(admin, created.id) {
                it.copy(annualised = false, collectiveAgreement = null, cadreIds = setOf(otherCadreId.toString()))
            },
        )
        val read = store.service(created.id)!!
        assertEquals(updated, read)
        assertNull(read.collectiveAgreement)
        assertEquals(setOf(otherCadreId.toString()), read.cadreIds)
    }

    @Test
    fun `the database refuses a duplicate name in another case`() {
        val first = create("Pneumologie")
        val duplicate = first.copy(id = UUID.randomUUID().toString(), name = first.name.uppercase(), code = "OTHER-$suffix")
        val error = runCatching { store.insertService(duplicate) }.exceptionOrNull()
        assertTrue(error != null && "services_name_ci_key" in error.toString(), "expected the lower(name) index to refuse, got $error")
        assertNull(store.service(duplicate.id))
    }

    @Test
    fun `a failed transaction writes nothing`() {
        val id = UUID.randomUUID().toString()
        val template = create("Urgences")
        val aborted = runCatching {
            store.transaction {
                store.insertService(template.copy(id = id, name = "Rollback $suffix", code = "RB-$suffix"))
                error("abort")
            }
        }
        assertTrue(aborted.isFailure)
        assertNull(store.service(id))
    }

    @Test
    fun `an agent round-trips with their user, and a roster keeps its agents`() {
        val service = create("Neurologie")
        val added = done(
            agentManagement.createAgent(
                admin,
                service.id,
                AgentDraft(
                    firstName = "Marie", lastName = "Durand", email = "marie.$suffix@medroster.test",
                    team = Team.NUIT, workPattern = WorkPattern.CONTINU, corps = "infirmiers",
                    fullTime = false, status = AgentStatus.TEMPS_PARTIEL_L612_3, timeCountedInDays = true,
                ),
            ),
        ).agent
        assertEquals(added, store.agent(added.id))
        assertEquals(User(added.id, Role.AGENT, added.email), store.user(added.id))
        val roster = hospital.recordComputedRoster(service.id, YearMonth.of(2026, 4))!!
        assertEquals(setOf(added.id), store.rostersOfService(service.id).single().agentIds)
        assertEquals(roster, store.rostersOfService(service.id).single())
    }

    @Test
    fun `deleting a service removes its rosters and keeps its agents unassigned`() {
        val service = create("Pediatrie")
        val agent = done(
            agentManagement.createAgent(admin, service.id, AgentDraft(firstName = "Agent", lastName = suffix, email = "agent.$suffix@medroster.test", team = Team.NUIT, corps = "aides_soignants")),
        ).agent
        val roster = hospital.recordComputedRoster(service.id, YearMonth.of(2026, 3))!!
        assertEquals(listOf(roster), store.rostersOfService(service.id))
        assertEquals(listOf(agent), store.agentsOfService(service.id))

        done(hospital.deleteService(admin, service.id, confirmed = true))

        assertNull(store.service(service.id))
        assertEquals(agent.copy(serviceId = null), store.agents().single { it.id == agent.id })
        assertTrue(store.rostersOfService(service.id).isEmpty())
    }

    @Test
    fun `shift types, their staffing and a roster's copy round-trip`() {
        val service = create("Maternite", ServiceDraft(continuityDerogation = true, comiteSocialOpinion = FormalRecord(LocalDate.of(2026, 5, 1), "CSE-9")))
        val shifts = ServiceShifts(store)
        val cadre = store.user(cadreId.toString())!!
        val saved = done(
            shifts.saveShiftTypes(
                cadre,
                service.id,
                listOf(
                    ShiftTypeDraft(name = "Jour", code = "J12", color = "#FFD54F", periods = listOf(ShiftTimes(7 * 60, 19 * 60)),
                        staffing = StaffingDraft(mapOf(DayKind.WEEKDAY to mapOf("infirmiers" to 4, "aides_soignants" to 4), DayKind.WEEKEND to mapOf("infirmiers" to 3)))),
                    ShiftTypeDraft(name = "Nuit", code = "N12", periods = listOf(ShiftTimes(19 * 60, 7 * 60))),
                ),
            ),
        )
        assertEquals(saved, store.shiftTypesOfService(service.id))

        val roster = hospital.recordComputedRoster(service.id, YearMonth.of(2027, 1))!!
        done(shifts.deleteShiftType(cadre, service.id, saved.last().id))
        assertEquals(listOf(saved.first()), store.shiftTypesOfService(service.id))
        assertEquals(saved, store.rostersOfService(service.id).single { it.id == roster.id }.shiftTypes)
    }

    @Test
    fun `a service's cycle, its assignments and a roster's copy round-trip`() {
        val service = create("Gériatrie", ServiceDraft(continuityDerogation = true, comiteSocialOpinion = FormalRecord(LocalDate.of(2026, 5, 1), "CSE-9")))
        val cadre = store.user(cadreId.toString())!!
        val shiftTypes = done(
            ServiceShifts(store).saveShiftTypes(
                cadre, service.id,
                listOf(
                    ShiftTypeDraft(name = "Jour", code = "J12", periods = listOf(ShiftTimes(7 * 60, 19 * 60))),
                    ShiftTypeDraft(name = "Nuit", code = "N12", periods = listOf(ShiftTimes(19 * 60, 7 * 60))),
                ),
            ),
        )
        val (j, n) = shiftTypes.map { it.id }
        val agent = done(
            agentManagement.createAgent(admin, service.id, AgentDraft(firstName = "Cycle", lastName = suffix, email = "cycle.$suffix@medroster.test", team = Team.NUIT, corps = "infirmiers")),
        ).agent
        val cycles = ServiceCycles(store, hospital)
        val week = { a: String?, b: String? -> listOf(listOf(a ?: REST), listOf(b ?: REST), listOf(REST), listOf(REST), listOf(REST), listOf(REST), listOf(REST)) }
        val draft = CycleDraft(
            weeks = 2,
            nightOnlyRotations = mapOf("infirmiers" to 1),
            rotations = listOf(
                RotationDraft("infirmiers", true, listOf(week(n, null), week(null, n))),
                RotationDraft("aides_soignants", false, listOf(week(j, null), week(null, j))),
            ),
        )
        val created = done(cycles.create(cadre, service.id, draft)).cycle
        done(cycles.assign(cadre, service.id, agent.id, 0, 1))
        val read = store.cycleOfService(service.id)!!
        assertEquals(created.copy(assignments = listOf(CycleAssignment(agent.id, 0, 1))), read)
        assertEquals(1, read.nightOnlyRotations["infirmiers"])

        val roster = hospital.recordComputedRoster(service.id, YearMonth.of(2027, 1))!!
        done(cycles.update(cadre, service.id, draft.copy(weeks = 1, rotations = emptyList())))
        assertEquals(read, store.rostersOfService(service.id).single { it.id == roster.id }.cycle)
        assertEquals(1, store.cycleOfService(service.id)!!.weeks)
        assertTrue(store.cycleOfService(service.id)!!.assignments.isEmpty())

        done(cycles.delete(cadre, service.id))
        assertNull(store.cycleOfService(service.id))
        assertEquals(read, store.rostersOfService(service.id).single { it.id == roster.id }.cycle)
    }

    @Test
    fun `hospital configuration round-trips`() {
        val wanted = store.hospitalConfiguration().copy(artL5Establishment = false, category = EstablishmentCategory.entries.last())
        store.saveHospitalConfiguration(wanted)
        assertEquals(wanted, store.hospitalConfiguration())
    }
}
