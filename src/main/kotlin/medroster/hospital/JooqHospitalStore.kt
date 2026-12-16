package medroster.hospital

import medroster.db.Tables.AGENTS
import medroster.db.Tables.APP_USERS
import medroster.db.Tables.HOSPITAL_CONFIGURATION
import medroster.db.Tables.ROSTER_AGENTS
import medroster.db.Tables.ROSTERS
import medroster.db.Tables.SERVICES
import medroster.db.Tables.SERVICE_CADRES
import medroster.db.tables.records.AgentsRecord
import medroster.db.tables.records.RostersRecord
import medroster.db.tables.records.ServicesRecord
import org.jooq.DSLContext
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import java.time.YearMonth
import java.util.UUID
import javax.sql.DataSource

/**
 * Postgres store over the Supabase schema (supabase/migrations), through jOOQ
 * classes generated from that schema (medroster.db, see build.gradle.kts). The
 * backend connects with a role that bypasses row-level security: access is
 * decided by [AccessPolicy] in [HospitalAdmin].
 */
class JooqHospitalStore(dataSource: DataSource) : HospitalStore {
    private val root: DSLContext = DSL.using(dataSource, SQLDialect.POSTGRES)
    private val current = ThreadLocal<DSLContext?>()

    /** The transaction's context when one is open, otherwise the pooled one. */
    private val db: DSLContext get() = current.get() ?: root

    override fun <T> transaction(block: () -> T): T {
        if (current.get() != null) return block()
        return root.transactionResult { cfg ->
            current.set(cfg.dsl())
            try {
                block()
            } finally {
                current.remove()
            }
        }
    }

    private fun uuid(id: String): UUID? = runCatching { UUID.fromString(id) }.getOrNull()

    override fun user(id: String): User? {
        val uuid = uuid(id) ?: return null
        return db.selectFrom(APP_USERS).where(APP_USERS.ID.eq(uuid)).fetchOne()?.let {
            User(it.id.toString(), Role.fromCode(it.role) ?: error("unknown role ${it.role}"), it.email)
        }
    }

    // @rule R-AGENT-006
    override fun insertUser(user: User) {
        db.newRecord(APP_USERS).apply {
            id = UUID.fromString(user.id)
            role = user.role.code
            email = user.email
        }.insert()
    }

    override fun hospitalConfiguration(): HospitalConfiguration =
        db.selectFrom(HOSPITAL_CONFIGURATION).where(HOSPITAL_CONFIGURATION.ID.eq(1)).fetchSingle().let {
            HospitalConfiguration(
                establishmentId = it.establishmentId,
                artL5Establishment = it.artL5Establishment,
                category = it.category?.let { c -> EstablishmentCategory.fromCode(c) },
            )
        }

    // @rule R-SERVICE-011
    override fun saveHospitalConfiguration(configuration: HospitalConfiguration) {
        db.update(HOSPITAL_CONFIGURATION)
            .set(HOSPITAL_CONFIGURATION.ART_L5_ESTABLISHMENT, configuration.artL5Establishment)
            .set(HOSPITAL_CONFIGURATION.CATEGORY, configuration.category?.code)
            .where(HOSPITAL_CONFIGURATION.ID.eq(1))
            .execute()
    }

    private fun cadresOf(serviceIds: Collection<UUID>): Map<UUID, Set<String>> =
        db.selectFrom(SERVICE_CADRES).where(SERVICE_CADRES.SERVICE_ID.`in`(serviceIds)).fetch()
            .groupBy({ it.serviceId }, { it.userId.toString() })
            .mapValues { it.value.toSet() }

    private fun record(date: java.time.LocalDate?, reference: String?): FormalRecord? =
        date?.let { FormalRecord(it, reference.orEmpty()) }

    // @rule R-SERVICE-001
    private fun ServicesRecord.toService(cadres: Set<String>) = Service(
        id = id.toString(),
        establishmentId = establishmentId,
        name = name,
        code = code,
        cadreIds = cadres,
        nightPeriod = NightPeriod.parse(nightPeriod) ?: error("bad night period $nightPeriod"),
        continuityDerogation = continuityDerogation,
        discontinuousDerogation = discontinuousDerogation,
        homeCare = homeCare,
        comiteSocialOpinion = record(comiteSocialOpinionDate, comiteSocialOpinionReference),
        dailyRest11hAgreement = dailyRest_11hAgreement,
        annualised = annualised,
        collectiveAgreement = record(collectiveAgreementDate, collectiveAgreementReference),
        chambreDeVeille = chambreDeVeille,
        internatAllYear = internatAllYear,
        oncallService = oncallService?.let { OncallService.fromCode(it) },
    )

    private fun services(rows: List<ServicesRecord>): List<Service> {
        val cadres = cadresOf(rows.map { it.id })
        return rows.map { it.toService(cadres[it.id].orEmpty()) }
    }

    override fun services(): List<Service> =
        services(db.selectFrom(SERVICES).orderBy(SERVICES.NAME).fetch())

    override fun service(id: String): Service? {
        val uuid = uuid(id) ?: return null
        return services(db.selectFrom(SERVICES).where(SERVICES.ID.eq(uuid)).fetch()).singleOrNull()
    }

    // @rule R-SERVICE-001
    private fun ServicesRecord.fill(s: Service): ServicesRecord = apply {
        name = s.name
        code = s.code
        nightPeriod = s.nightPeriod.label
        continuityDerogation = s.continuityDerogation
        discontinuousDerogation = s.discontinuousDerogation
        homeCare = s.homeCare
        comiteSocialOpinionDate = s.comiteSocialOpinion?.date
        comiteSocialOpinionReference = s.comiteSocialOpinion?.reference
        dailyRest_11hAgreement = s.dailyRest11hAgreement
        annualised = s.annualised
        collectiveAgreementDate = s.collectiveAgreement?.date
        collectiveAgreementReference = s.collectiveAgreement?.reference
        chambreDeVeille = s.chambreDeVeille
        internatAllYear = s.internatAllYear
        oncallService = s.oncallService?.code
    }

    // @rule R-ACCESS-004 a service has many cadres, a cadre many services
    private fun saveCadres(s: Service) {
        val id = UUID.fromString(s.id)
        db.deleteFrom(SERVICE_CADRES).where(SERVICE_CADRES.SERVICE_ID.eq(id)).execute()
        if (s.cadreIds.isEmpty()) return
        db.batchInsert(
            s.cadreIds.map { db.newRecord(SERVICE_CADRES).apply { serviceId = id; userId = UUID.fromString(it) } },
        ).execute()
    }

    // @rule R-SERVICE-008
    override fun insertService(service: Service) = transaction {
        db.newRecord(SERVICES).fill(service).apply {
            id = UUID.fromString(service.id)
            establishmentId = service.establishmentId
        }.insert()
        saveCadres(service)
    }

    override fun updateService(service: Service) = transaction {
        val record = db.newRecord(SERVICES).fill(service)
        db.update(SERVICES).set(record).where(SERVICES.ID.eq(UUID.fromString(service.id))).execute()
        saveCadres(service)
    }

    override fun deleteService(id: String) {
        db.deleteFrom(SERVICES).where(SERVICES.ID.eq(UUID.fromString(id))).execute()
    }

    // @rule R-AGENT-001
    private fun AgentsRecord.toAgent() = Agent(
        id = id.toString(),
        firstName = firstName,
        lastName = lastName,
        email = email,
        serviceId = serviceId?.toString(),
        team = team?.let { Team.fromCode(it) },
        workPattern = workPattern?.let { WorkPattern.fromCode(it) },
        corps = corps,
        fullTime = fullTime,
        status = agentStatus?.let { AgentStatus.fromCode(it) },
        timeCountedInDays = timeCountedInDays,
    )

    private val agentOrder get() = listOf(AGENTS.LAST_NAME, AGENTS.FIRST_NAME, AGENTS.EMAIL)

    override fun agents(): List<Agent> =
        db.selectFrom(AGENTS).orderBy(agentOrder).fetch().map { it.toAgent() }

    override fun agent(id: String): Agent? {
        val uuid = uuid(id) ?: return null
        return db.selectFrom(AGENTS).where(AGENTS.ID.eq(uuid)).fetchOne()?.toAgent()
    }

    override fun agentsOfService(serviceId: String): List<Agent> =
        db.selectFrom(AGENTS).where(AGENTS.SERVICE_ID.eq(UUID.fromString(serviceId))).orderBy(agentOrder).fetch().map { it.toAgent() }

    // @rule R-AGENT-001
    // @rule R-SERVICE-006 agents are kept (upserted), only their service changes
    override fun saveAgent(agent: Agent) {
        val record = db.newRecord(AGENTS).apply {
            id = UUID.fromString(agent.id)
            firstName = agent.firstName
            lastName = agent.lastName
            email = agent.email
            serviceId = agent.serviceId?.let(UUID::fromString)
            team = agent.team?.code
            workPattern = agent.workPattern?.code
            corps = agent.corps
            fullTime = agent.fullTime
            agentStatus = agent.status?.code
            timeCountedInDays = agent.timeCountedInDays
        }
        db.insertInto(AGENTS).set(record).onConflict(AGENTS.ID).doUpdate().set(record).execute()
    }

    private fun RostersRecord.toRoster(agentIds: Set<String>) = Roster(
        id = id.toString(),
        serviceId = serviceId.toString(),
        period = YearMonth.from(period),
        nightPeriod = NightPeriod.parse(nightPeriod) ?: error("bad night period $nightPeriod"),
        agentIds = agentIds,
    )

    override fun rostersOfService(serviceId: String): List<Roster> {
        val rows = db.selectFrom(ROSTERS).where(ROSTERS.SERVICE_ID.eq(UUID.fromString(serviceId))).orderBy(ROSTERS.PERIOD).fetch()
        val agents = db.selectFrom(ROSTER_AGENTS).where(ROSTER_AGENTS.ROSTER_ID.`in`(rows.map { it.id })).fetch()
            .groupBy({ it.rosterId }, { it.agentId.toString() })
        return rows.map { it.toRoster(agents[it.id].orEmpty().toSet()) }
    }

    // @rule R-SERVICE-007 a roster keeps the night period it was computed with
    // @rule R-AGENT-008 and the agents it was computed with
    override fun insertRoster(roster: Roster) = transaction {
        val rosterId = UUID.fromString(roster.id)
        db.newRecord(ROSTERS).apply {
            id = rosterId
            serviceId = UUID.fromString(roster.serviceId)
            period = roster.period.atDay(1)
            nightPeriod = roster.nightPeriod.label
        }.insert()
        if (roster.agentIds.isNotEmpty()) {
            db.batchInsert(roster.agentIds.map { a -> db.newRecord(ROSTER_AGENTS).apply { this.rosterId = rosterId; agentId = UUID.fromString(a) } }).execute()
        }
    }

    override fun deleteRosters(ids: Collection<String>) {
        if (ids.isEmpty()) return
        db.deleteFrom(ROSTERS).where(ROSTERS.ID.`in`(ids.map(UUID::fromString))).execute()
    }
}
