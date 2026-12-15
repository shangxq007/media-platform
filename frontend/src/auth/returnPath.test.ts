import { expect, it } from 'vitest'
import { returnPath } from './returnPath'

it('restores a workspace deep link without accepting a foreign document or an API', () => {
  const origin = 'https://local.test'
  const path = '/w/a/projects/p/edit?branch=x#clip'
  expect(returnPath(path, origin)).toBe(path)
  for (const input of [null, '//other.test', '/\\other.test', '/w/../api/projects', '/oauth/callback', '/w/..//other.test']) {
    expect(returnPath(input, origin)).toBe('/')
  }
})
