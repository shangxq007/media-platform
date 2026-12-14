import axios from 'axios'
import { z } from 'zod'
import { afterEach, expect, it, vi } from 'vitest'

vi.mock('../auth/oidcConfig', () => ({ isOidcEnabled: () => false }))
import api from './index'
import { MeEntitlementAPI } from './me'
import { SharedResourcesAdminAPI } from './admin/shared-resources-admin'
import { DEV_AUTH_TOKEN_PROXY_PATH } from './dev/dev-auth'
import { versionlessApi } from './app/versionless-api'
import { apiRequest } from './core/api-client'

const adapters = [api.defaults.adapter, versionlessApi.defaults.adapter]
afterEach(() => {
  api.defaults.adapter = adapters[0]; versionlessApi.defaults.adapter = adapters[1]
  delete api.defaults.headers.common.Authorization
  localStorage.clear(); sessionStorage.clear(); vi.restoreAllMocks()
})

it('bootstraps the explicit dev token once and binds it to both clients, preserving 401 errors', async () => {
  const bootstrap = vi.spyOn(axios, 'post').mockResolvedValue({ data: { accessToken: 'dev-test-token' } })
  vi.spyOn(console, 'error').mockImplementation(() => {})
  for (const client of [api, versionlessApi]) {
    client.defaults.adapter = async config => {
      expect(config.headers.Authorization).toBe('Bearer dev-test-token')
      return { status: 200, statusText: 'OK', headers: {}, config, data: { usable: true } }
    }
    expect((await client.get('/dev-request')).data).toEqual({ usable: true })
    const error = new axios.AxiosError('Dev unauthorized')
    client.defaults.adapter = async config => {
      error.config = config
      error.response = { status: 401, statusText: 'Unauthorized', headers: {}, config, data: {} }
      throw error
    }
    await expect(client.get('/dev-failure')).rejects.toBe(error)
  }
  expect(bootstrap).toHaveBeenCalledOnce()
  // AUTH-DEV-AUTH-CALLER-ADAPT-001: dev bootstrap goes through the vite dev-server proxy,
  // which injects X-Dev-Auth-Secret; the browser bundle never carries the secret.
  expect(bootstrap).toHaveBeenCalledWith(DEV_AUTH_TOKEN_PROXY_PATH, { userId: 'user-1' })
  expect(localStorage.getItem('dev_access_token')).toBe('dev-test-token')
  expect(sessionStorage.getItem('oidc_post_login_redirect')).toBeNull()
})

it('preserves the fetch client explicit headers, path, body and non-OIDC error contract', async () => {
  const network = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response('{}', { status: 401 }))
  const controller = new AbortController()
  expect(await apiRequest({ baseUrl: '/api', headers: { Authorization: 'Bearer explicit-dev' } }, '/request', z.unknown(), {
    method: 'POST', body: { value: 1 }, headers: { 'X-Request': 'test' }, signal: controller.signal,
  })).toEqual({ success: false, error: { status: 401, message: 'HTTP 401' } })
  expect(network).toHaveBeenCalledWith('/api/request', {
    method: 'POST', body: '{"value":1}', signal: controller.signal,
    headers: { 'Content-Type': 'application/json', Authorization: 'Bearer explicit-dev', 'X-Request': 'test' },
  })
  expect(sessionStorage.getItem('oidc_post_login_redirect')).toBeNull()
})

it('propagates a refused share from both callers without retry or administrative fallback', async () => {
  vi.spyOn(axios, 'post').mockResolvedValue({ data: { accessToken: 'dev-test-token' } })
  const paths: string[] = []
  versionlessApi.defaults.adapter = async config => {
    paths.push(versionlessApi.getUri(config))
    throw new axios.AxiosError('Denied', 'ERR_BAD_REQUEST', config, undefined,
      { status: 403, statusText: 'Forbidden', data: {}, headers: {}, config })
  }
  const body = { resourceId: 'p', sharedWithUserId: 'r' }
  await expect(MeEntitlementAPI.grantSharedResource(body)).rejects.toBeDefined()
  await expect(SharedResourcesAdminAPI.grantSharedResource({ ...body, tenantId: 't' })).rejects.toBeDefined()
  expect(paths).toEqual(['/api/me/shared-resources/grants', '/api/me/shared-resources/grants'])
})

it('leaves unknown sharing outcomes with the caller without retrying', async () => {
  vi.spyOn(axios, 'post').mockResolvedValue({ data: { accessToken: 'dev-test-token' } })
  let attempts = 0
  versionlessApi.defaults.adapter = async () => {
    attempts++
    throw new axios.AxiosError('No reply', 'ECONNABORTED')
  }
  const body = { resourceId: 'p', sharedWithUserId: 'r', permission: 'READ' as const }
  for (const client of [MeEntitlementAPI, SharedResourcesAdminAPI]) {
    await expect(client.grantSharedResource(body)).rejects.toMatchObject({ code: 'ECONNABORTED' })
  }
  expect(attempts).toBe(2)
})

it('uses the installed sharing routes, preserving ordinary omissions and explicit history', async () => {
  vi.spyOn(axios, 'post').mockResolvedValue({ data: { accessToken: 'dev-test-token' } })
  const calls: string[] = []
  const bodies: unknown[] = []
  for (const client of [api, versionlessApi]) {
    client.defaults.adapter = async config => {
      calls.push(config.method + ' ' + client.getUri(config))
      if (config.data) bodies.push(JSON.parse(config.data))
      return { status: 200, statusText: 'OK', headers: {}, config, data: {} }
    }
  }
  const body = { resourceId: 'p', sharedWithUserId: 'r' }
  await MeEntitlementAPI.getSharedResources()
  await MeEntitlementAPI.grantSharedResource(body)
  await SharedResourcesAdminAPI.grantSharedResource({ ...body, tenantId: 't' })
  await SharedResourcesAdminAPI.listGrants()
  await SharedResourcesAdminAPI.listGrants('t', true)
  await SharedResourcesAdminAPI.revokeGrant('record')
  expect(bodies).toEqual([body, { ...body, tenantId: 't' }])
  expect(calls).toEqual([
    'get /api/me/shared-resources',
    'post /api/me/shared-resources/grants',
    'post /api/me/shared-resources/grants',
    'get /api/admin/shared-resources/grants?includeRevoked=false',
    'get /api/admin/shared-resources/grants?tenantId=t&includeRevoked=true',
    'delete /api/admin/shared-resources/grants/record',
  ])
})
