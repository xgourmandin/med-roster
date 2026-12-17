import type { RouteLocationNormalized, RouteLocationRaw } from 'vue-router'

/**
 * Where a navigation must go instead, or true to let it through: pages are
 * private unless their route says `meta.public`, and a signed-in user has no
 * reason to see the login page.
 */
export function authRedirect(to: RouteLocationNormalized, signedIn: boolean): true | RouteLocationRaw {
  if (to.meta.public) {
    if (signedIn && to.name === 'login') return safeRedirect(to.query.redirect)
    return true
  }
  if (!signedIn) return { name: 'login', query: to.fullPath === '/' ? {} : { redirect: to.fullPath } }
  return true
}

/** Only same-app paths, so a crafted ?redirect= cannot send the user to another site. */
export function safeRedirect(target: unknown): string {
  return typeof target === 'string' && target.startsWith('/') && !target.startsWith('//') ? target : '/'
}
