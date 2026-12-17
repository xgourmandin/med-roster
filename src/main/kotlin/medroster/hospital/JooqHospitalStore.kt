package medroster.hospital

import medroster.db.Tables.AGENTS
import medroster.db.Tables.CYCLE_ASSIGNMENTS
import medroster.db.Tables.SERVICE_CYCLES
import medroster.db.Tables.APP_USERS
import medroster.db.Tables.HOSPITAL_CONFIGURATION
import medroster.db.Tables.ROSTER_AGENTS
import medroster.db.Tables.ROSTER_SHIFT_TYPES
import medroster.db.Tables.ROSTERS
import medroster.db.Tables.SERVICES
import medroster.db.Tables.SERVICE_CADRES
import medroster.db.Tables.SHIFT_STAFFING
import medroster.db.Tables.SHIFT_TYPES
import medroster.db.tables.records.AgentsRecord
import medroster.db.tables.records.RostersRecord
import medroster.db.tables.records.ServicesRecord
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jooq.DSLContext
import org.jooq.JSONB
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
            User(it.id.toString(), Role.fromCode(it.role) ?: error("unknown role ${it.role}"), it.email, it.displayName)
        }
    }

    override fun usersWithRole(role: Role): List<User> =
        db.selectFrom(APP_USERS).where(APP_USERS.ROLE.eq(role.code)).orderBy(APP_USERS.DISPLAY_NAME, APP_USERS.EMAIL).fetch().map {
            User(it.id.toString(), role, it.email, it.displayName)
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

    // --- Shift types (F-003) ---------------------------------------------------

    // @rule R-SHIFT-001
    // @rule R-SHIFT-002
    // @rule R-SHIFT-012
    override fun shiftTypesOfService(serviceId: String): List<ShiftType> {
        val service = uuid(serviceId) ?: return emptyList()
        val rows = db.selectFrom(SHIFT_TYPES).where(SHIFT_TYPES.SERVICE_ID.eq(service)).orderBy(SHIFT_TYPES.POSITION).fetch()
        val staffing = db.selectFrom(SHIFT_STAFFING).where(SHIFT_STAFFING.SHIFT_TYPE_ID.`in`(rows.map { it.id })).fetch()
            .groupBy { it.shiftTypeId }
        return rows.map { row ->
            val numbers = staffing[row.id].orEmpty()
            ShiftType(
                id = row.id.toString(),
                name = row.name,
                code = row.code,
                color = row.color,
                times = ShiftTimes(row.startMinute, row.endMinute),
                staffing = Staffing(
                    DayKind.entries.associateWith { day ->
                        AgentRules.CORPS.associateWith { corps ->
                            numbers.firstOrNull { it.dayKind == day.code && it.corps == corps }?.required ?: 0
                        }
                    },
                ),
            )
        }
    }

    // @rule R-SHIFT-001
    // @rule R-SHIFT-013 rosters keep their own copy, so replacing does not change them
    override fun replaceShiftTypes(serviceId: String, shiftTypes: List<ShiftType>) = transaction {
        val service = UUID.fromString(serviceId)
        db.deleteFrom(SHIFT_TYPES).where(SHIFT_TYPES.SERVICE_ID.eq(service)).execute()
        shiftTypes.forEachIndexed { i, t ->
            val shiftTypeId = UUID.fromString(t.id)
            db.newRecord(SHIFT_TYPES).apply {
                id = shiftTypeId
                this.serviceId = service
                position = i
                name = t.name
                code = t.code
                color = t.color
                startMinute = t.times.startMinute
                endMinute = t.times.endMinute
            }.insert()
            val numbers = t.staffing.byDay.flatMap { (day, byCorps) ->
                byCorps.map { (corps, n) ->
                    db.newRecord(SHIFT_STAFFING).apply {
                        this.shiftTypeId = shiftTypeId
                        dayKind = day.code
                        this.corps = corps
                        required = n
                    }
                }
            }
            if (numbers.isNotEmpty()) db.batchInsert(numbers).execute()
        }
    }

    private fun staffingJson(staffing: Staffing): JSONB = JSONB.valueOf(
        JsonObject(staffing.byDay.entries.associate { (day, byCorps) -> day.code to JsonObject(byCorps.mapValues { JsonPrimitive(it.value) }) }).toString(),
    )

    private fun staffingOf(json: JSONB): Staffing = Staffing(
        Json.parseToJsonElement(json.data()).jsonObject.entries.associate { (day, byCorps) ->
            (DayKind.fromCode(day) ?: error("bad day kind $day")) to byCorps.jsonObject.mapValues { it.value.jsonPrimitive.int }
        },
    )

    private fun RostersRecord.toRoster(agentIds: Set<String>, shiftTypes: List<ShiftType>) = Roster(
        id = id.toString(),
        serviceId = serviceId.toString(),
        period = YearMonth.from(period),
        nightPeriod = NightPeriod.parse(nightPeriod) ?: error("bad night period $nightPeriod"),
        agentIds = agentIds,
        shiftTypes = shiftTypes,
        cycle = cycle?.let { cycleOf(Json.parseToJsonElement(it.data()).jsonObject) },
    )

    // --- Cycles (F-004) ----------------------------------------------------------

    private fun rotationsJson(rotations: List<CycleRotation>): JsonArray = JsonArray(
        rotations.map { r ->
            JsonObject(
                mapOf(
                    "corps" to JsonPrimitive(r.corps),
                    "night_only" to JsonPrimitive(r.nightOnly),
                    "lines" to JsonArray(r.lines.map { line -> JsonArray(line.map { if (it == null) JsonNull else JsonPrimitive(it) }) }),
                ),
            )
        },
    )

    private fun rotationsOf(json: JsonElement): List<CycleRotation> = json.jsonArray.map { r ->
        val o = r.jsonObject
        CycleRotation(
            corps = o.getValue("corps").jsonPrimitive.content,
            nightOnly = o.getValue("night_only").jsonPrimitive.boolean,
            lines = o.getValue("lines").jsonArray.map { line -> line.jsonArray.map { it.jsonPrimitive.contentOrNull } },
        )
    }

    private fun nightOnlyJson(counts: Map<String, Int>): JsonObject = JsonObject(counts.mapValues { JsonPrimitive(it.value) })

    private fun nightOnlyOf(json: JsonElement): Map<String, Int> = json.jsonObject.mapValues { it.value.jsonPrimitive.int }

    /** A cycle as a roster keeps it. */
    private fun cycleJson(cycle: Cycle): JSONB = JSONB.valueOf(
        JsonObject(
            mapOf(
                "id" to JsonPrimitive(cycle.id),
                "service_id" to JsonPrimitive(cycle.serviceId),
                "weeks" to JsonPrimitive(cycle.weeks),
                "night_only_rotations" to nightOnlyJson(cycle.nightOnlyRotations),
                "rotations" to rotationsJson(cycle.rotations),
                "assignments" to JsonArray(
                    cycle.assignments.map { a ->
                        JsonObject(mapOf("agent_id" to JsonPrimitive(a.agentId), "rotation" to JsonPrimitive(a.rotation), "starting_line" to JsonPrimitive(a.startingLine)))
                    },
                ),
            ),
        ).toString(),
    )

    private fun cycleOf(o: JsonObject): Cycle = Cycle(
        id = o.getValue("id").jsonPrimitive.content,
        serviceId = o.getValue("service_id").jsonPrimitive.content,
        weeks = o.getValue("weeks").jsonPrimitive.int,
        nightOnlyRotations = nightOnlyOf(o.getValue("night_only_rotations")),
        rotations = rotationsOf(o.getValue("rotations")),
        assignments = o["assignments"]?.jsonArray.orEmpty().map { a ->
            val m = a.jsonObject
            CycleAssignment(m.getValue("agent_id").jsonPrimitive.content, m.getValue("rotation").jsonPrimitive.int, m.getValue("starting_line").jsonPrimitive.int)
        },
    )

    // @rule R-CYCLE-004 a single cycle per service
    override fun cycleOfService(serviceId: String): Cycle? {
        val service = uuid(serviceId) ?: return null
        val row = db.selectFrom(SERVICE_CYCLES).where(SERVICE_CYCLES.SERVICE_ID.eq(service)).fetchOne() ?: return null
        val assignments = db.selectFrom(CYCLE_ASSIGNMENTS).where(CYCLE_ASSIGNMENTS.CYCLE_ID.eq(row.id)).orderBy(CYCLE_ASSIGNMENTS.ROTATION, CYCLE_ASSIGNMENTS.STARTING_LINE).fetch()
        return Cycle(
            id = row.id.toString(),
            serviceId = serviceId,
            weeks = row.weeks,
            nightOnlyRotations = nightOnlyOf(Json.parseToJsonElement(row.nightOnlyRotations.data())),
            rotations = rotationsOf(Json.parseToJsonElement(row.rotations.data())),
            assignments = assignments.map { CycleAssignment(it.agentId.toString(), it.rotation, it.startingLine) },
        )
    }

    // @rule R-CYCLE-022 weeks, night-only counts and rotations (corps, night only, lines) saved; @rule R-CYCLE-004 one per service
    override fun saveCycle(cycle: Cycle) = transaction {
        val cycleId = UUID.fromString(cycle.id)
        val service = UUID.fromString(cycle.serviceId)
        db.insertInto(SERVICE_CYCLES)
            .set(SERVICE_CYCLES.ID, cycleId)
            .set(SERVICE_CYCLES.SERVICE_ID, service)
            .set(SERVICE_CYCLES.WEEKS, cycle.weeks)
            .set(SERVICE_CYCLES.NIGHT_ONLY_ROTATIONS, JSONB.valueOf(nightOnlyJson(cycle.nightOnlyRotations).toString()))
            .set(SERVICE_CYCLES.ROTATIONS, JSONB.valueOf(rotationsJson(cycle.rotations).toString()))
            .onConflict(SERVICE_CYCLES.SERVICE_ID).doUpdate()
            .set(SERVICE_CYCLES.WEEKS, cycle.weeks)
            .set(SERVICE_CYCLES.NIGHT_ONLY_ROTATIONS, JSONB.valueOf(nightOnlyJson(cycle.nightOnlyRotations).toString()))
            .set(SERVICE_CYCLES.ROTATIONS, JSONB.valueOf(rotationsJson(cycle.rotations).toString()))
            .execute()
        val storedId = db.select(SERVICE_CYCLES.ID).from(SERVICE_CYCLES).where(SERVICE_CYCLES.SERVICE_ID.eq(service)).fetchOne(SERVICE_CYCLES.ID)!!
        db.deleteFrom(CYCLE_ASSIGNMENTS).where(CYCLE_ASSIGNMENTS.CYCLE_ID.eq(storedId)).execute()
        cycle.assignments.forEach { a ->
            db.insertInto(CYCLE_ASSIGNMENTS)
                .set(CYCLE_ASSIGNMENTS.AGENT_ID, UUID.fromString(a.agentId))
                .set(CYCLE_ASSIGNMENTS.CYCLE_ID, storedId)
                .set(CYCLE_ASSIGNMENTS.ROTATION, a.rotation)
                .set(CYCLE_ASSIGNMENTS.STARTING_LINE, a.startingLine)
                .onConflict(CYCLE_ASSIGNMENTS.AGENT_ID).doUpdate()
                .set(CYCLE_ASSIGNMENTS.CYCLE_ID, storedId)
                .set(CYCLE_ASSIGNMENTS.ROTATION, a.rotation)
                .set(CYCLE_ASSIGNMENTS.STARTING_LINE, a.startingLine)
                .execute()
        }
    }

    // @rule R-CYCLE-014 rosters keep their own copy of the cycle
    override fun deleteCycle(serviceId: String) = transaction {
        uuid(serviceId)?.let { db.deleteFrom(SERVICE_CYCLES).where(SERVICE_CYCLES.SERVICE_ID.eq(it)).execute() }
        Unit
    }

    override fun rostersOfService(serviceId: String): List<Roster> {
        val rows = db.selectFrom(ROSTERS).where(ROSTERS.SERVICE_ID.eq(UUID.fromString(serviceId))).orderBy(ROSTERS.PERIOD).fetch()
        val ids = rows.map { it.id }
        val agents = db.selectFrom(ROSTER_AGENTS).where(ROSTER_AGENTS.ROSTER_ID.`in`(ids)).fetch()
            .groupBy({ it.rosterId }, { it.agentId.toString() })
        val shiftTypes = db.selectFrom(ROSTER_SHIFT_TYPES).where(ROSTER_SHIFT_TYPES.ROSTER_ID.`in`(ids))
            .orderBy(ROSTER_SHIFT_TYPES.POSITION).fetch()
            .groupBy({ it.rosterId }, {
                ShiftType(it.shiftTypeId.toString(), it.name, it.code, it.color, ShiftTimes(it.startMinute, it.endMinute), staffingOf(it.staffing))
            })
        return rows.map { it.toRoster(agents[it.id].orEmpty().toSet(), shiftTypes[it.id].orEmpty()) }
    }

    // @rule R-SERVICE-007 a roster keeps the night period it was computed with
    // @rule R-AGENT-008 and the agents it was computed with
    // @rule R-SHIFT-013 and the shift types it was computed with
    override fun insertRoster(roster: Roster) = transaction {
        val rosterId = UUID.fromString(roster.id)
        db.newRecord(ROSTERS).apply {
            id = rosterId
            serviceId = UUID.fromString(roster.serviceId)
            period = roster.period.atDay(1)
            nightPeriod = roster.nightPeriod.label
            cycle = roster.cycle?.let(::cycleJson)
        }.insert()
        if (roster.agentIds.isNotEmpty()) {
            db.batchInsert(roster.agentIds.map { a -> db.newRecord(ROSTER_AGENTS).apply { this.rosterId = rosterId; agentId = UUID.fromString(a) } }).execute()
        }
        if (roster.shiftTypes.isNotEmpty()) {
            db.batchInsert(
                roster.shiftTypes.mapIndexed { i, t ->
                    db.newRecord(ROSTER_SHIFT_TYPES).apply {
                        this.rosterId = rosterId
                        position = i
                        shiftTypeId = UUID.fromString(t.id)
                        name = t.name
                        code = t.code
                        color = t.color
                        startMinute = t.times.startMinute
                        endMinute = t.times.endMinute
                        staffing = staffingJson(t.staffing)
                    }
                },
            ).execute()
        }
    }

    override fun deleteRosters(ids: Collection<String>) {
        if (ids.isEmpty()) return
        db.deleteFrom(ROSTERS).where(ROSTERS.ID.`in`(ids.map(UUID::fromString))).execute()
    }
}
