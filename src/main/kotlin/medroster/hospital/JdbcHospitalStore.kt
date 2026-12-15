package medroster.hospital

import java.sql.Connection
import java.sql.Date
import java.sql.ResultSet
import java.time.YearMonth
import java.util.UUID
import javax.sql.DataSource

/**
 * Postgres store over the Supabase schema (supabase/migrations). The backend
 * connects with a role that bypasses row-level security: access is decided by
 * [AccessPolicy] in [HospitalAdmin].
 */
class JdbcHospitalStore(private val dataSource: DataSource) : HospitalStore {
    private val current = ThreadLocal<Connection?>()

    override fun <T> transaction(block: () -> T): T {
        if (current.get() != null) return block()
        dataSource.connection.use { c ->
            c.autoCommit = false
            current.set(c)
            try {
                val result = block()
                c.commit()
                return result
            } catch (e: Throwable) {
                c.rollback()
                throw e
            } finally {
                current.remove()
            }
        }
    }

    private fun <T> withConnection(block: (Connection) -> T): T =
        current.get()?.let(block) ?: dataSource.connection.use(block)

    private fun <T> query(sql: String, vararg params: Any?, map: (ResultSet) -> T): List<T> = withConnection { c ->
        c.prepareStatement(sql).use { st ->
            params.forEachIndexed { i, p -> st.setObject(i + 1, p) }
            st.executeQuery().use { rs -> buildList { while (rs.next()) add(map(rs)) } }
        }
    }

    private fun update(sql: String, vararg params: Any?): Int = withConnection { c ->
        c.prepareStatement(sql).use { st ->
            params.forEachIndexed { i, p -> st.setObject(i + 1, p) }
            st.executeUpdate()
        }
    }

    override fun user(id: String): User? {
        val uuid = runCatching { UUID.fromString(id) }.getOrNull() ?: return null
        return query("select id, role from public.app_users where id = ?", uuid) {
            User(it.getString("id"), Role.fromCode(it.getString("role")) ?: error("unknown role ${it.getString("role")}"))
        }.singleOrNull()
    }

    override fun hospitalConfiguration(): HospitalConfiguration =
        query("select establishment_id, art_l5_establishment, category from public.hospital_configuration where id = 1") {
            HospitalConfiguration(
                establishmentId = it.getString("establishment_id"),
                artL5Establishment = it.getBoolean("art_l5_establishment"),
                category = it.getString("category")?.let { c -> EstablishmentCategory.fromCode(c) },
            )
        }.single()

    override fun saveHospitalConfiguration(configuration: HospitalConfiguration) {
        update(
            "update public.hospital_configuration set art_l5_establishment = ?, category = ? where id = 1",
            configuration.artL5Establishment, configuration.category?.code,
        )
    }

    private val serviceColumns = """
        s.id, s.establishment_id, s.name, s.code, s.night_period, s.continuity_derogation,
        s.discontinuous_derogation, s.home_care, s.comite_social_opinion_date, s.comite_social_opinion_reference,
        s.daily_rest_11h_agreement, s.annualised, s.collective_agreement_date, s.collective_agreement_reference,
        s.chambre_de_veille, s.internat_all_year, s.oncall_service,
        coalesce((select array_agg(sc.user_id::text order by sc.user_id) from public.service_cadres sc where sc.service_id = s.id), '{}') as cadre_ids
    """.trimIndent()

    private fun record(rs: ResultSet, prefix: String): FormalRecord? {
        val date = rs.getDate("${prefix}_date") ?: return null
        return FormalRecord(date.toLocalDate(), rs.getString("${prefix}_reference"))
    }

    private fun service(rs: ResultSet): Service = Service(
        id = rs.getString("id"),
        establishmentId = rs.getString("establishment_id"),
        name = rs.getString("name"),
        code = rs.getString("code"),
        cadreIds = (rs.getArray("cadre_ids").array as Array<*>).map { it as String }.toSet(),
        nightPeriod = NightPeriod.parse(rs.getString("night_period")) ?: error("bad night period"),
        continuityDerogation = rs.getBoolean("continuity_derogation"),
        discontinuousDerogation = rs.getBoolean("discontinuous_derogation"),
        homeCare = rs.getBoolean("home_care"),
        comiteSocialOpinion = record(rs, "comite_social_opinion"),
        dailyRest11hAgreement = rs.getBoolean("daily_rest_11h_agreement"),
        annualised = rs.getBoolean("annualised"),
        collectiveAgreement = record(rs, "collective_agreement"),
        chambreDeVeille = rs.getBoolean("chambre_de_veille"),
        internatAllYear = rs.getBoolean("internat_all_year"),
        oncallService = rs.getString("oncall_service")?.let { OncallService.fromCode(it) },
    )

    override fun services(): List<Service> = query("select $serviceColumns from public.services s order by s.name", map = ::service)

    override fun service(id: String): Service? {
        val uuid = runCatching { UUID.fromString(id) }.getOrNull() ?: return null
        return query("select $serviceColumns from public.services s where s.id = ?", uuid, map = ::service).singleOrNull()
    }

    private fun serviceValues(s: Service): Array<Any?> = arrayOf(
        s.name, s.code, s.nightPeriod.label, s.continuityDerogation, s.discontinuousDerogation, s.homeCare,
        s.comiteSocialOpinion?.date?.let(Date::valueOf), s.comiteSocialOpinion?.reference,
        s.dailyRest11hAgreement, s.annualised,
        s.collectiveAgreement?.date?.let(Date::valueOf), s.collectiveAgreement?.reference,
        s.chambreDeVeille, s.internatAllYear, s.oncallService?.code,
    )

    private fun saveCadres(s: Service) {
        val id = UUID.fromString(s.id)
        update("delete from public.service_cadres where service_id = ?", id)
        s.cadreIds.forEach { update("insert into public.service_cadres (service_id, user_id) values (?, ?)", id, UUID.fromString(it)) }
    }

    override fun insertService(service: Service) = transaction {
        update(
            """insert into public.services (id, establishment_id, name, code, night_period, continuity_derogation,
               discontinuous_derogation, home_care, comite_social_opinion_date, comite_social_opinion_reference,
               daily_rest_11h_agreement, annualised, collective_agreement_date, collective_agreement_reference,
               chambre_de_veille, internat_all_year, oncall_service)
               values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            UUID.fromString(service.id), service.establishmentId, *serviceValues(service),
        )
        saveCadres(service)
    }

    override fun updateService(service: Service) = transaction {
        update(
            """update public.services set name = ?, code = ?, night_period = ?, continuity_derogation = ?,
               discontinuous_derogation = ?, home_care = ?, comite_social_opinion_date = ?, comite_social_opinion_reference = ?,
               daily_rest_11h_agreement = ?, annualised = ?, collective_agreement_date = ?, collective_agreement_reference = ?,
               chambre_de_veille = ?, internat_all_year = ?, oncall_service = ? where id = ?""",
            *serviceValues(service), UUID.fromString(service.id),
        )
        saveCadres(service)
    }

    override fun deleteService(id: String) {
        update("delete from public.services where id = ?", UUID.fromString(id))
    }

    private fun agent(rs: ResultSet) = Agent(
        id = rs.getString("id"),
        name = rs.getString("name"),
        team = rs.getString("team")?.let { Team.fromCode(it) },
        workPattern = rs.getString("work_pattern")?.let { WorkPattern.fromCode(it) },
        serviceId = rs.getString("service_id"),
    )

    override fun agents(): List<Agent> =
        query("select id, name, team, work_pattern, service_id from public.agents order by name", map = ::agent)

    override fun agentsOfService(serviceId: String): List<Agent> =
        query("select id, name, team, work_pattern, service_id from public.agents where service_id = ? order by name", UUID.fromString(serviceId), map = ::agent)

    override fun saveAgent(agent: Agent) {
        update(
            """insert into public.agents (id, name, team, work_pattern, service_id) values (?, ?, ?, ?, ?)
               on conflict (id) do update set name = excluded.name, team = excluded.team,
               work_pattern = excluded.work_pattern, service_id = excluded.service_id""",
            UUID.fromString(agent.id), agent.name, agent.team?.code, agent.workPattern?.code, agent.serviceId?.let(UUID::fromString),
        )
    }

    private fun roster(rs: ResultSet) = Roster(
        id = rs.getString("id"),
        serviceId = rs.getString("service_id"),
        period = YearMonth.from(rs.getDate("period").toLocalDate()),
        nightPeriod = NightPeriod.parse(rs.getString("night_period")) ?: error("bad night period"),
    )

    override fun rostersOfService(serviceId: String): List<Roster> =
        query("select id, service_id, period, night_period from public.rosters where service_id = ? order by period", UUID.fromString(serviceId), map = ::roster)

    override fun insertRoster(roster: Roster) {
        update(
            "insert into public.rosters (id, service_id, period, night_period) values (?, ?, ?, ?)",
            UUID.fromString(roster.id), UUID.fromString(roster.serviceId), Date.valueOf(roster.period.atDay(1)), roster.nightPeriod.label,
        )
    }

    override fun deleteRosters(ids: Collection<String>) {
        ids.forEach { update("delete from public.rosters where id = ?", UUID.fromString(it)) }
    }
}
