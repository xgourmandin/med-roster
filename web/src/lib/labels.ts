import type { Role } from './auth'

export const roleLabels: Record<Role, string> = {
  admin: 'Administrateur',
  cadre_de_sante: 'Cadre de santé',
  agent: 'Agent',
}

/** Up to two initials for the avatar, from a display name or an e-mail address. */
export function initials(name: string): string {
  const words = name.split('@')[0]!.split(/[\s._-]+/).filter(Boolean)
  return words
    .slice(0, 2)
    .map((w) => w[0]!.toUpperCase())
    .join('')
}
