import { webcrypto } from 'node:crypto'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { sharingFeedback, sharingSession, validOperationId } from './shareOperations'

const fake = vi.hoisted(() => ({
  owner: 'one',
  retire: () => {},
  post: vi.fn(), get: vi.fn(), delete: vi.fn(),
}))
vi.mock('../auth/oidcClient', () => ({
  getOidcSessionKey: async () => fake.owner,
  getOidcRequestBinding: async () => ({ accessToken: 'test' }),
  subscribeOidcSessionRetirement: (f: () => void) => { fake.retire = f; return () => {} },
}))
vi.mock('./oidc-transport', () => ({ expectOidcRequestBinding: () => ({}) }))
vi.mock('./app/versionless-api', () => ({ versionlessApi: fake }))

const body = { action: 'CREATE', resourceId: 'original', resourceType: 'project', sharedWithUserId: 'recipient' } as const
const data = { action: 'CREATE', grantId: 'relation', completedAt: '2026-12-14T00:00:00Z', result: 'COMMITTED' }
beforeEach(() => {
  vi.stubGlobal('crypto', webcrypto)
  fake.owner = 'one'
  sessionStorage.clear()
  vi.resetAllMocks()
})
afterEach(() => { vi.unstubAllGlobals(); sessionStorage.clear() })

it('recovers the original key after reload, without persisting commands or automatically retrying', async () => {
  const client = sharingSession(vi.fn())
  fake.post.mockRejectedValueOnce(new Error('lost'))
  const sent = client.submit(body)
  await expect(sent.result).rejects.toThrow()
  client.close()
  const next = sharingSession(vi.fn())
  expect(await next.resume()).toBe(sent.key)
  expect(JSON.stringify(sessionStorage)).not.toMatch(/original|recipient|test|relation/)
  fake.get.mockRejectedValueOnce(new Error('unavailable'))
  await expect(next.check(sent.key)).rejects.toThrow()
  await expect(next.submit(body).result).rejects.toThrow()
  expect(fake.post).toHaveBeenCalledTimes(1)
  fake.get.mockResolvedValueOnce({ data })
  expect(await next.check(sent.key)).toEqual(data)
  next.close()
})

it('rejects an earlier reply and retires pending state on a session shift', async () => {
  const retired = vi.fn()
  const client = sharingSession(retired)
  let finish!: () => void
  fake.post.mockImplementationOnce(() => new Promise(resolve => { finish = () => resolve({ data }) }))
  const sent = client.submit(body)
  await vi.waitFor(() => expect(fake.post).toHaveBeenCalled())
  fake.get.mockResolvedValueOnce({ data })
  expect(await client.check(sent.key)).toEqual(data)
  finish()
  await expect(sent.result).rejects.toThrow()
  fake.owner = 'two'
  expect(await client.resume()).toBeNull()
  fake.retire()
  expect(retired).toHaveBeenCalled()
  expect(sessionStorage.length).toBe(0)
  client.close()
})

it('replays only a confirmed intent with the exact original headers and body', async () => {
  const client = sharingSession(vi.fn())
  fake.post.mockResolvedValue({ data })
  const sent = client.submit(body)
  await sent.result
  fake.get.mockRejectedValueOnce(new Error('expired'))
  await expect(sent.replay()).rejects.toThrow()
  expect(fake.post).toHaveBeenCalledTimes(1)
  fake.get.mockResolvedValueOnce({ data })
  expect(await sent.replay()).toEqual(data)
  expect(fake.post.mock.calls[1]).toEqual(fake.post.mock.calls[0])
  client.close()
})

it('keeps an existing pending key intact when a manual lookup has invalid format', async () => {
  const client = sharingSession(vi.fn())
  fake.post.mockRejectedValueOnce(new Error('lost'))
  const sent = client.submit(body)
  await expect(sent.result).rejects.toThrow()
  expect(validOperationId(sent.key)).toBe(true)
  expect(validOperationId('broken')).toBe(false)
  await expect(client.check('broken')).rejects.toThrow()
  expect(fake.get).not.toHaveBeenCalled()
  expect(await client.resume()).toBe(sent.key)
  client.close()
})

it.each([400, 403, 409, 503])('only explains verified write errors, HTTP %i', status => {
  const data = { status, errorCode: 'COMMON-' + status + '-001' }
  const response = { status, data, config: { url: '/me/shared-resources/grants', method: 'post' } }
  const error = { isAxiosError: true, response }
  expect(sharingFeedback(error, 'CREATE').correctable).toBe(status === 400 || status === 403)
  expect(sharingFeedback(error, 'CREATE').message).toContain(
    status === 409 ? '冲突' : status === 403 ? '权限不足' : status === 400 ? '参数' : '无法确认')
  expect(sharingFeedback(error).message).toContain('无法确认')
  expect(sharingFeedback(error, 'WITHDRAW').message).toContain('无法确认')
  expect(sharingFeedback({ response }, 'CREATE').message).toContain('无法确认')
  response.config = { method: 'delete', url: '/me/shared-resources/grants/id' }
  expect(sharingFeedback(error, 'WITHDRAW').correctable).toBe(status === 400 || status === 403)
})
