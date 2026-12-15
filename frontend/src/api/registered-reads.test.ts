import { AuditAPI } from './admin/audit'
import { afterEach, expect, it, vi } from 'vitest'
import { versionlessApi } from './app/versionless-api'
import { ImportMetadataAPI } from './import-metadata'
import { NavigationClient } from './navigation'
import { MeEntitlementAPI } from './me'
import { EffectPackAPI, ProjectAPI } from './index'
import { CommerceAPI } from './commerce'
import { NlqAPI, ReportAPI } from './analytics'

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

it('binds the editor and discards retired workspace results', async () => {
  const get = vi.spyOn(versionlessApi, 'get')
  const scope = { tenantId: 't', workspaceId: 'w' }
  const project = { id: 'p', ...scope }
  get.mockResolvedValueOnce({ data: [project] })
  await expect(ProjectAPI.list(scope)).resolves.toEqual([project])
  expect(get).toHaveBeenCalledWith('/identity/tenants/t/projects', expect.objectContaining({ params: { workspaceId: 'w' } }))
  get.mockResolvedValueOnce({ data: { ...project, workspaceId: 'other' } })
  await expect(ProjectAPI.get('p', scope)).rejects.toThrow('active workspace')
  const binding = new AbortController()
  let finish!: () => void
  get.mockImplementationOnce(() => new Promise(resolve => {
    finish = () => resolve({ data: [project] })
  }))
  const pending = ProjectAPI.list(scope, binding.signal)
  binding.abort()
  finish()
  await expect(pending).rejects.toMatchObject({ name: 'AbortError' })
  await expect(ProjectAPI.list({ ...scope, workspaceId: '' })).rejects.toThrow('Select a workspace')
  expect(get).toHaveBeenCalledTimes(3)
})

it('uses registered scoped lists and propagates read failures', async () => {
  const get = vi.spyOn(versionlessApi, 'get')
  get.mockResolvedValueOnce({ data: [] })
  await expect(CommerceAPI.listProducts('t')).resolves.toEqual([])
  expect(get).toHaveBeenCalledWith('/commerce/products', expect.objectContaining({ params: { tenantId: 't', market: 'GLOBAL' } }))
  for (const read of [() => NlqAPI.listDatasets('w'), () => ReportAPI.listReports('t', 'w'),
    () => CommerceAPI.listProducts('t'), () => ProjectAPI.list({ tenantId: 't', workspaceId: 'w' })]) {
    for (const status of [403, 404, 500, undefined]) {
      const error = { response: status ? { status } : undefined }
      get.mockRejectedValueOnce(error)
      await expect(read()).rejects.toBe(error)
    }
  }
})

it('uses the registered audit paths and retains attribution, categories and read errors', async () => {
  const entry = { actorType: 'USER', actorId: 'a', action: 'review', resourceType: 'video', category: null }
  const post = vi.spyOn(versionlessApi, 'post').mockResolvedValue({ data: { id: 'one' } })
  const get = vi.spyOn(versionlessApi, 'get').mockResolvedValue({ data: [] })
  await expect(AuditAPI.createRecord(entry)).resolves.toEqual({ id: 'one' })
  expect(post).toHaveBeenCalledWith('/audit/compliance/records', entry, expect.any(Object))
  await AuditAPI.listRecent()
  await AuditAPI.listByCategory('SANDBOX')
  await AuditAPI.listByResource('video', 'two')
  expect(get.mock.calls.map(([path]) => path)).toEqual([
    '/audit/compliance/records', '/audit/compliance/records/category/SANDBOX',
    '/audit/compliance/records/resource',
  ])
  expect(get.mock.calls[2][1]?.params).toEqual({ resourceType: 'video', resourceId: 'two' })
  const failure = { response: { status: 403 } }
  get.mockRejectedValueOnce(failure)
  await expect(AuditAPI.listRecent()).rejects.toBe(failure)
})

it('binds report changes to the registered paths and retains write failures', async () => {
  const input = { name: 'local', description: '', tenantId: 't', workspaceId: 'w', createdBy: 'a', visibility: 'PRIVATE' }
  const post = vi.spyOn(versionlessApi, 'post').mockResolvedValue({ data: { reportId: 'r' } })
  const put = vi.spyOn(versionlessApi, 'put').mockResolvedValue({ data: { reportId: 'r' } })
  await expect(ReportAPI.createReport(input)).resolves.toEqual({ reportId: 'r' })
  await ReportAPI.updateReport('r/x', { name: 'new' })
  await ReportAPI.archiveReport('r/x')
  expect(post).toHaveBeenCalledWith('/analytics/reports', input, expect.any(Object))
  expect(put).toHaveBeenCalledWith('/analytics/reports/r%2Fx', { name: 'new' }, expect.any(Object))
  expect(post).toHaveBeenCalledWith('/analytics/reports/r%2Fx/archive', undefined, expect.any(Object))
  const failure = { response: { status: 403 } }
  put.mockRejectedValueOnce(failure)
  await expect(ReportAPI.updateReport('r', input)).rejects.toBe(failure)
})
