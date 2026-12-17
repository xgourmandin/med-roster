import { api, ApiError } from './api'

// Shapes and calls of the hospital configuration API (features F-001, F-002,
// F-003, F-004). The rules themselves are enforced by the API: the page only shows
// the fields, sends them, and explains the API's refusals.

export interface FormalRecord {
  date: string
  reference: string
}

export interface Hospital {
  establishmentId: string
  artL5Establishment: boolean
  category: EstablishmentCategory | null
}

export type EstablishmentCategory = 'L5_4' | 'L5_5' | 'L5_6'
export type NightPeriod = '21:00-06:00' | '22:00-07:00'

export interface Service {
  id: string
  establishmentId: string
  name: string
  code: string
  cadreIds: string[]
  nightPeriod: NightPeriod
  continuityDerogation: boolean
  discontinuousDerogation: boolean
  homeCare: boolean
  comiteSocialOpinion: FormalRecord | null
  dailyRest11hAgreement: boolean
  annualised: boolean
  collectiveAgreement: FormalRecord | null
  chambreDeVeille: boolean
  internatAllYear: boolean
  oncallService: string | null
}

export type ServiceInput = Omit<Service, 'id' | 'establishmentId'>

export interface Cadre {
  id: string
  displayName: string | null
  email: string | null
}

export type Corps = 'infirmiers' | 'aides_soignants'

export interface ShiftType {
  id: string
  name: string
  code: string
  color: string | null
  startTime: string
  endTime: string
  kind: 'day' | 'night' | null
  staffing: { weekday: Partial<Record<Corps, number | null>>; weekend: Partial<Record<Corps, number | null>> }
}

export type ShiftTypeInput = Omit<ShiftType, 'id' | 'kind'>

export type Team = 'jour' | 'nuit' | 'jour_et_nuit'
export type WorkPattern = 'continu' | 'discontinu'
export type AgentStatus = 'mi_temps_therapeutique' | 'temps_partiel_L612_3'

export interface Agent {
  id: string
  serviceId: string | null
  firstName: string
  lastName: string
  email: string
  team: Team | null
  workPattern: WorkPattern | null
  corps: Corps | null
  fullTime: boolean
  status: AgentStatus | null
  timeCountedInDays: boolean | null
}

export type AgentInput = Omit<Agent, 'id' | 'serviceId'>

export interface AgentAdded {
  agent: Agent
  created: boolean
  changed: boolean
}

/** A rotation of the service's cycle: one line per week, each 7 days (Monday first) of a shift type id or null for rest. */
export interface Rotation {
  corps: Corps
  nightOnly: boolean
  lines: (string | null)[][]
}

/** A rule a line breaks: rotation and line from 0, day 1 (Monday) to 7; line or day null for a whole rotation or week. */
export interface LineProblem {
  rotation: number
  line: number | null
  day: number | null
  rule: string
  reason: string
}

/** A weekday (1 = Monday) whose lines do not give a shift the staffing of a corps. */
export interface CoverageProblem {
  day: number
  shiftTypeId: string
  corps: Corps
  expected: number
  actual: number
}

export interface CycleAssignment {
  agentId: string
  rotation: number
  startingLine: number
}

/** The service's cycle, or a computed or edited one not saved yet (id null). */
export interface Cycle {
  id: string | null
  weeks: number
  nightOnlyRotations: Partial<Record<Corps, number>>
  rotations: Rotation[]
  assignments: CycleAssignment[]
  status: 'valid' | 'draft'
  problems: LineProblem[]
  coverageProblems: CoverageProblem[]
}

export type CycleInput = Pick<Cycle, 'weeks' | 'nightOnlyRotations' | 'rotations'>

const json = (body: unknown): RequestInit => ({ body: JSON.stringify(body) })

export const hospitalApi = {
  hospital: () => api<Hospital>('/api/hospital'),
  saveHospital: (h: Omit<Hospital, 'establishmentId'>) => api<Hospital>('/api/hospital', { method: 'PUT', ...json(h) }),
  cadres: () => api<Cadre[]>('/api/cadres'),

  services: () => api<Service[]>('/api/services'),
  service: (id: string) => api<Service>(`/api/services/${id}`),
  createService: (s: ServiceInput) => api<Service>('/api/services', { method: 'POST', ...json(s) }),
  updateService: (id: string, s: ServiceInput) => api<Service>(`/api/services/${id}`, { method: 'PATCH', ...json(s) }),
  /** Call only once the user confirmed in the deletion dialog. */
  // @rule R-SERVICE-006 the API needs the explicit confirmation
  deleteService: (id: string) => api<unknown>(`/api/services/${id}?confirm=true`, { method: 'DELETE' }),

  shiftTypes: (serviceId: string) => api<ShiftType[]>(`/api/services/${serviceId}/shift-types`),
  addShiftType: (serviceId: string, s: ShiftTypeInput) =>
    api<ShiftType>(`/api/services/${serviceId}/shift-types`, { method: 'POST', ...json(s) }),
  updateShiftType: (serviceId: string, id: string, s: ShiftTypeInput) =>
    api<ShiftType>(`/api/services/${serviceId}/shift-types/${id}`, { method: 'PATCH', ...json(s) }),
  deleteShiftType: (serviceId: string, id: string) =>
    api<ShiftType[]>(`/api/services/${serviceId}/shift-types/${id}`, { method: 'DELETE' }),

  agents: (serviceId: string) => api<Agent[]>(`/api/services/${serviceId}/agents`),
  createAgent: (serviceId: string, a: AgentInput) =>
    api<AgentAdded>(`/api/services/${serviceId}/agents`, { method: 'POST', ...json(a) }),
  /** The existing agents the user could add to the service (R-AGENT-012). */
  agentSuggestions: (serviceId: string) => api<Agent[]>(`/api/services/${serviceId}/agents/suggestions`),
  addExistingAgent: (serviceId: string, email: string) =>
    api<AgentAdded>(`/api/services/${serviceId}/agents/existing`, { method: 'POST', ...json({ email }) }),
  updateAgent: (id: string, a: AgentInput) => api<Agent>(`/api/agents/${id}`, { method: 'PATCH', ...json(a) }),

  cycle: (serviceId: string) => api<{ cycle: Cycle | null }>(`/api/services/${serviceId}/cycle`).then((r) => r.cycle),
  /** Computes a cycle and checks it; nothing is saved. */
  computeCycle: (serviceId: string, weeks: number, nightOnlyRotations: Partial<Record<Corps, number>>) =>
    api<Cycle>(`/api/services/${serviceId}/cycle/compute`, { method: 'POST', ...json({ weeks, nightOnlyRotations }) }),
  /** Checks a cycle as edited; nothing is saved. */
  checkCycle: (serviceId: string, c: CycleInput) => api<Cycle>(`/api/services/${serviceId}/cycle/check`, { method: 'POST', ...json(c) }),
  createCycle: (serviceId: string, c: CycleInput) => api<Cycle>(`/api/services/${serviceId}/cycle`, { method: 'POST', ...json(c) }),
  updateCycle: (serviceId: string, c: CycleInput) => api<Cycle>(`/api/services/${serviceId}/cycle`, { method: 'PUT', ...json(c) }),
  deleteCycle: (serviceId: string) => api<unknown>(`/api/services/${serviceId}/cycle`, { method: 'DELETE' }),
  assignToCycle: (serviceId: string, agentId: string, rotation: number, startingLine: number) =>
    api<{ cycle: Cycle | null }>(`/api/services/${serviceId}/cycle/assignments/${agentId}`, {
      method: 'PUT',
      ...json({ rotation, startingLine }),
    }).then((r) => r.cycle),
  unassignFromCycle: (serviceId: string, agentId: string) =>
    api<{ cycle: Cycle | null }>(`/api/services/${serviceId}/cycle/assignments/${agentId}`, { method: 'DELETE' }).then((r) => r.cycle),
}

// --- Labels ------------------------------------------------------------------

// @rule R-EFFECTIVE-007 only these two night periods
export const nightPeriods: NightPeriod[] = ['21:00-06:00', '22:00-07:00']

export const categoryLabels: Record<EstablishmentCategory, string> = {
  L5_4: 'L. 5, 4°',
  L5_5: 'L. 5, 5°',
  L5_6: 'L. 5, 6°',
}

export const oncallLabels: Record<string, string> = {
  prelevement_transplantation: 'Prélèvement et transplantation d’organes',
}

export const corpsLabels: Record<Corps, string> = {
  infirmiers: 'Infirmiers',
  aides_soignants: 'Aides-soignants',
}

export const corpsShortLabels: Record<Corps, string> = {
  infirmiers: 'IDE',
  aides_soignants: 'AS',
}

export const teamLabels: Record<Team, string> = {
  jour: 'Jour',
  nuit: 'Nuit',
  jour_et_nuit: 'Jour et nuit',
}

export const workPatternLabels: Record<WorkPattern, string> = {
  continu: 'Continu',
  discontinu: 'Discontinu',
}

export const statusLabels: Record<AgentStatus, string> = {
  mi_temps_therapeutique: 'Mi-temps thérapeutique',
  temps_partiel_L612_3: 'Temps partiel (art. L. 612-3)',
}

const errorMessages: Record<string, string> = {
  forbidden: 'Vous n’avez pas les droits pour cette action.',
  not_found: 'Élément introuvable : il a peut-être été supprimé.',
  // Services
  missing_name: 'Le nom est obligatoire.',
  missing_code: 'Le code est obligatoire.',
  no_cadre: 'Désignez au moins un cadre de santé responsable.',
  missing_night_period: 'La période de nuit est obligatoire.',
  invalid_night_period: 'Période de nuit invalide.',
  duplicate_name: 'Ce nom est déjà utilisé (sans tenir compte des majuscules).',
  duplicate_code: 'Ce code est déjà utilisé (sans tenir compte des majuscules).',
  derogation_without_comite_social_opinion:
    'Une dérogation ne peut être activée qu’avec l’avis du comité social enregistré (date et référence).',
  agreement_setting_without_collective_agreement:
    'Le repos quotidien de 11 h et l’annualisation exigent l’accord collectif enregistré (date et référence).',
  not_a_cadre_de_sante: 'Un des responsables désignés n’a pas le rôle cadre de santé.',
  confirmation_required: 'La suppression doit être confirmée.',
  // Shift types
  missing_times: 'Les heures de début et de fin sont obligatoires.',
  split_shift: 'Un poste ne peut pas être coupé en plusieurs périodes.',
  exceeds_daily_limit: 'La durée du poste dépasse la limite quotidienne applicable au service.',
  overlapping_shifts: 'Ce poste chevauche un autre poste du service.',
  invalid_corps: 'Corps inconnu.',
  negative_staffing: 'Un besoin en effectif ne peut pas être négatif.',
  // Agents
  missing_first_name: 'Le prénom est obligatoire.',
  missing_last_name: 'Le nom est obligatoire.',
  missing_email: 'L’adresse e-mail est obligatoire.',
  missing_corps: 'Le corps est obligatoire.',
  duplicate_email: 'Un agent utilise déjà cette adresse e-mail.',
  agent_in_another_service: 'Cet agent est déjà affecté à un autre service.',
  account_creation_failed: 'Le compte de connexion de l’agent n’a pas pu être créé.',
  // Cycle
  cycle_weeks_out_of_range: 'Un cycle dure de 1 à 12 semaines.',
  rotation_lines_differ_from_cycle_weeks: 'Chaque rotation doit avoir autant de lignes que le cycle a de semaines.',
  line_not_a_week: 'Chaque ligne compte 7 jours, du lundi au dimanche.',
  more_than_one_shift_in_a_day: 'Un jour de cycle porte un seul poste ou un repos.',
  negative_night_only_rotations: 'Le nombre de rotations de nuit ne peut pas être négatif.',
  service_already_has_a_cycle: 'Ce service a déjà un cycle.',
  service_is_annualised: 'Un service annualisé n’a pas de cycle de travail.',
  service_has_a_cycle: 'Ce service a un cycle de travail : supprimez-le avant de l’annualiser.',
  staffing_cannot_be_met:
    'Aucun cycle de cette durée ne couvre les effectifs demandés en respectant les règles de temps de travail et de repos. Essayez une autre durée (souvent 2 semaines ou plus).',
  service_has_no_cycle: 'Ce service n’a pas encore de cycle.',
  cycle_has_problems: 'Le cycle est un brouillon : corrigez ses problèmes avant de l’utiliser.',
  agent_not_in_service: 'Cet agent n’est pas dans le service.',
  no_such_line: 'Cette ligne n’existe pas dans la rotation.',
  part_time_not_handled: 'Les agents à temps partiel ne suivent pas de cycle pour l’instant.',
  rotation_of_another_corps: 'Cette rotation est celle d’un autre corps que celui de l’agent.',
  night_team_agent_on_day_rotation: 'Un agent de l’équipe de nuit ne suit que des rotations de nuit.',
}

/** What a problem found in a cycle means, by its reason. */
export const cycleProblemLabels: Record<string, string> = {
  unknown_shift_type: 'poste inconnu du service',
  day_shift_in_night_only_rotation: 'poste de jour dans une rotation de nuit',
  daily_rest_under_minimum: 'repos quotidien insuffisant',
  daily_rest_between_last_and_first_day: 'repos quotidien insuffisant entre la fin et le début du cycle',
  weekly_hours_over_44h: 'plus de 44 h dans la semaine',
  weekly_rest_under_36h: 'moins de 36 h de repos consécutif dans la semaine',
  rolling_7_days_over_48h: 'plus de 48 h sur 7 jours glissants',
  fewer_than_4_rest_days: 'moins de 4 jours de repos sur la quinzaine',
  no_consecutive_pair_with_sunday: 'pas de 2 jours de repos consécutifs dont un dimanche sur la quinzaine',
  average_over_39h: 'moyenne hebdomadaire au-delà de 39 h sur le cycle',
  day_and_night_shifts_alternate: 'alternance jour/nuit : une seule période de nuits et une seule de jours par tour de cycle',
  fewer_than_2_rest_days_after_nights: 'moins de 2 jours de repos entre les nuits et le jour suivant',
}

/** A sentence for an API refusal, falling back to its code. */
export function errorMessage(error: unknown): string {
  if (error instanceof ApiError && error.status === 401)
    return 'L’API ne reconnaît pas votre session. Reconnectez-vous ; si cela continue, redémarrez l’API.'
  if (error instanceof ApiError) return errorMessages[error.code] ?? `Erreur : ${error.code}`
  return 'L’API est injoignable. Vérifiez que le serveur est lancé.'
}

/** "Prénom Nom" or the e-mail, for a cadre de santé. */
export function cadreName(cadre: Cadre): string {
  return cadre.displayName || cadre.email || cadre.id
}
