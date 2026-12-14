import { afterEach, expect, it, vi } from 'vitest'
import { versionlessApi } from './app/versionless-api'
import { ImportMetadataAPI } from './import-metadata'
import { NavigationClient } from './navigation'
import { MeEntitlementAPI } from './me'
import { EffectPackAPI } from './index'

afterEach(() => { vi.restoreAllMocks() })

const reads = [
  () => ImportMetadataAPI.getSummary('t', 'p'),
  () => ImportMetadataAPI.getDetail('t', 'p'),
  () => ImportMetadataAPI.getSummaryByImportId('t', 'i'),
  () => ImportMetadataAPI.getDetailByImportId('t', 'i'),
]

it('treats only an authorized metadata miss as optional', async () => {
  const get = vi.spyOn(versionlessApi, 'get')
  for (const read of reads) {
    get.mockResolvedValueOnce({ data: { importId: 'i' } })
    await expect(read()).resolves.toMatchObject({ importId: 'i' })
    get.mockRejectedValueOnce({ isAxiosError: true, response: { status: 404, headers: { 'x-import-metadata': 'absent' } } })
    await expect(read()).resolves.toBeNull()
  }
})

it('does not hide routing, permission or transport failures as empty reads', async () => {
  const get = vi.spyOn(versionlessApi, 'get')
  for (const read of [...reads, NavigationClient.getNavigation, NavigationClient.getRoutes]) {
    for (const response of [undefined, { status: 403 }, { status: 404 }, { status: 500 }]) {
      const fault = { isAxiosError: true, response }
      get.mockRejectedValueOnce(fault)
      await expect(read()).rejects.toBe(fault)
    }
  }
})

it('uses registered reads and preserves empty responses', async () => {
  const get = vi.spyOn(versionlessApi, 'get').mockResolvedValue({ data: [] })
  await expect(NavigationClient.getRoutes()).resolves.toEqual([])
  await expect(EffectPackAPI.list()).resolves.toEqual([])
  await MeEntitlementAPI.getMyCapabilities()
  expect(get.mock.calls.map(([path]) => path)).toEqual(['/me/routes', '/effect-packs', '/entitlements/me/capabilities'])
})

it('requests a bounded inbox and keeps the returned list', async () => {
  const items = [{ id: 'msg' }]
  const get = vi.spyOn(versionlessApi, 'get').mockResolvedValue({ data: items })
  await expect(MeEntitlementAPI.getNotificationInbox(3)).resolves.toBe(items)
  expect(get).toHaveBeenCalledWith('/me/notifications/inbox', { params: { limit: 3 } })
})
