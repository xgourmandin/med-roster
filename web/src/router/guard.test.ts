import { describe, expect, it } from 'vitest'
import type { RouteLocationNormalized } from 'vue-router'
import { authRedirect, safeRedirect } from './guard'

function route(fullPath: string, extra: Partial<RouteLocationNormalized> = {}): RouteLocationNormalized {
  return { fullPath, path: fullPath, query: {}, meta: {}, name: undefined, ...extra } as RouteLocationNormalized
}

describe('authRedirect', () => {
  it('sends a signed-out user to the login page, remembering where they were going', () => {
    expect(authRedirect(route('/services?x=1'), false)).toEqual({ name: 'login', query: { redirect: '/services?x=1' } })
  })

  it('sends a signed-out user from the home page to a plain login page', () => {
    expect(authRedirect(route('/'), false)).toEqual({ name: 'login', query: {} })
  })

  it('lets a signed-in user through to private pages', () => {
    expect(authRedirect(route('/'), true)).toBe(true)
  })

  it('lets anyone see public pages', () => {
    expect(authRedirect(route('/login', { name: 'login', meta: { public: true } }), false)).toBe(true)
  })

  it('takes a signed-in user away from the login page, to the page they asked for', () => {
    const login = route('/login', { name: 'login', meta: { public: true }, query: { redirect: '/services' } })
    expect(authRedirect(login, true)).toBe('/services')
  })
})

describe('safeRedirect', () => {
  it.each([
    ['/services', '/services'],
    ['//evil.example', '/'],
    ['https://evil.example', '/'],
    [undefined, '/'],
    [['/a', '/b'], '/'],
  ])('%s -> %s', (input, expected) => {
    expect(safeRedirect(input)).toBe(expected)
  })
})
