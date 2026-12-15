import { FeatureFlagAPI } from './admin/feature-flags'
import api from './index'
import { TimelineRevisionAPI as revisions } from './timelineRevision'
import { WorkspaceEntitlementAPI as workspace } from './workspace'
import { AuditAPI } from './admin/audit'
import { afterEach, expect, it, vi } from 'vitest'
import { versionlessApi } from './app/versionless-api'
import { ImportMetadataAPI } from './import-metadata'
import { NavigationClient } from './navigation'
import { MeEntitlementAPI } from './me'
import { EffectPackAPI, ProjectAPI, EntitlementAPI } from './index'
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

it('binds identity, categories and revision views to registered reads with distinct keys', async () => {
  const get = vi.spyOn(versionlessApi, 'get').mockResolvedValue({ data: [] })
  await MeEntitlementAPI.getMyExports(3, 9)
  await MeEntitlementAPI.getNotificationSubscriptions()
  await AuditAPI.listAuditCategories()
  await revisions.list('p ?', { limit: 7, editSessionId: 's', authorUserId: 'u', source: 'edit' })
  await revisions.facets('p ?')
  await revisions.listEditSessions('p ?', 13)
  await revisions.revisionSnapshot('p ?', 'r#')
  const root = '/render/projects/p%20%3F/timeline/revisions'
  expect(get.mock.calls.map(([path]) => path)).toEqual([
    '/me/exports', '/me/notification-subscriptions', '/audit/admin/categories',
    root, root + '/facets', root + '/edit-sessions', root + '/r%23/snapshot',
  ])
  expect(get.mock.calls.every(([, config]) => !!config?.signal)).toBe(true)
  expect(get.mock.calls[0][1]?.params).toEqual({ page: 3, size: 9 })
  expect(get.mock.calls[3][1]?.params).toEqual({ limit: 7, editSessionId: 's', authorUserId: 'u', source: 'edit' })
  expect(get.mock.calls[5][1]?.params).toEqual({ limit: 13 })
})

it('recognizes only an authorized absence of a timeline head', async () => {
  const get = vi.spyOn(versionlessApi, 'get')
  for (const status of [401, 403, 404, 503]) {
    const failure = { isAxiosError: true, response: { status, headers: {} } }
    get.mockRejectedValueOnce(failure)
    await expect(revisions.head('p')).rejects.toBe(failure)
  }
  get.mockRejectedValueOnce({ isAxiosError: true, response: { status: 404, headers: { 'x-timeline-head-state': 'absent' } } })
  expect(await revisions.head('p')).toBeNull()
  get.mockResolvedValueOnce({ data: { id: 'r' } })
  expect(await revisions.head('p')).toEqual({ id: 'r' })
  expect(get.mock.calls.map(([path]) => path)).toEqual(Array(6).fill('/render/projects/p/timeline/revisions/head'))
})

it('constructs workspace mutations on the original client only, without transport', async () => {
  const post = vi.spyOn(api, 'post').mockResolvedValue({ data: {} })
  const put = vi.spyOn(api, 'put').mockResolvedValue({ data: {} })
  const remove = vi.spyOn(api, 'delete').mockResolvedValue({ data: {} })
  const role = { name: 'label', description: 'note', permissions: [] }
  await workspace.createRole('w', role)
  await workspace.updateRole('w', 'r', { name: 'changed' })
  await workspace.deleteRole('w', 'r')
  await workspace.grantMemberEntitlement('w', 'mem-a', 'k', 'until')
  await workspace.revokeMemberEntitlement('w', 'grant1')
  await workspace.grantGroupEntitlement('w', 'g', 'k', 'until')
  await workspace.revokeGroupEntitlement('w', 'grant2')
  await workspace.updateQuotaAllocation('w', 'k', 9)
  await workspace.previewDecision('w', 'mem-a', 'k')
  await workspace.debugAccessDecision('w', 'mem-a', 'k')
  const root = '/workspace/w/entitlements'
  const query = { memberId: 'mem-a', featureKey: 'k' }
  expect(post.mock.calls).toEqual([
    ['/workspace/w/roles', role],
    [root + '/grants/member', { ...query, expiresAt: 'until' }],
    [root + '/groups/grant', { groupId: 'g', featureKey: 'k', expiresAt: 'until' }],
    [root + '/preview', query], [root + '/debug', query],
  ])
  expect(put.mock.calls).toEqual([['/workspace/w/roles/r', { name: 'changed' }], [root + '/quota/k', { totalQuota: 9 }]])
  expect(remove.mock.calls).toEqual([['/workspace/w/roles/r'], [root + '/grants/grant1'], [root + '/groups/grant2']])
})

it('retains canonical snapshots and unpersisted notification defaults without synthesizing fields', async () => {
  const get = vi.spyOn(versionlessApi, 'get')
  const body = { revisionId: 'r', snapshotId: 's', canonicalTimelineJson: '{"tracks":[]}', schemaVersion: 'timeline-1.0' }
  get.mockResolvedValueOnce({ data: body })
  const snapshot = await revisions.revisionSnapshot('p', 'r')
  expect(snapshot.canonicalTimelineJson).toBe(body.canonicalTimelineJson)
  expect(snapshot.internalTimelineJson).toBeUndefined()
  const defaults = { subscriptionId: null, tenantId: null, createdAt: null, updatedAt: null, userId: 'a' }
  get.mockResolvedValueOnce({ data: [defaults] })
  expect(await MeEntitlementAPI.getNotificationSubscriptions()).toEqual([defaults])
  get.mockResolvedValueOnce({ data: { exports: [], note: 'EXPORTS_MODULE_STUB' } })
  expect((await MeEntitlementAPI.getMyExports()).note).toBe('EXPORTS_MODULE_STUB')
})

it('uses only the current session for all three capability readers', async () => {
  const body = { tenantId: 't', userId: 'a', entitlements: { subjectId: 'a' } }
  const get = vi.spyOn(versionlessApi, 'get').mockResolvedValue({ data: body })
  const legacy = vi.spyOn(api, 'get')
  for (const read of [MeEntitlementAPI.getMyCapabilities, EntitlementAPI.getCapabilities,
    () => FeatureFlagAPI.getCapabilities('untrusted', 'another')]) {
    expect(await read()).toBe(body)
  }
  expect(get.mock.calls).toHaveLength(3)
  for (const [path, options] of get.mock.calls) {
    expect(path).toBe('/entitlements/me/capabilities')
    expect(options?.headers).toBeUndefined()
  }
  expect(legacy).not.toHaveBeenCalled()
})

it('uses the published billing and policy reads without rewriting writes or retrying a denial', async () => {
  const get = vi.spyOn(versionlessApi, 'get').mockResolvedValue({ data: [] })
  const legacy = vi.spyOn(api, 'get')
  await MeEntitlementAPI.getBillingHistory(2, 5)
  expect(get.mock.calls[0][1]?.params).toEqual({ page: 2, size: 5 })
  await MeEntitlementAPI.getInvoices()
  await MeEntitlementAPI.getCreditBalance()
  await MeEntitlementAPI.getCurrentPlan()
  await MeEntitlementAPI.getActiveSubscriptions()
  await MeEntitlementAPI.getEffectiveQuota()
  await MeEntitlementAPI.getUpgradeOptions()
  await FeatureFlagAPI.getEntitlements('t')
  await FeatureFlagAPI.getPolicyGovernanceOverview()
  await FeatureFlagAPI.listFeatureFlags()
  expect(get.mock.calls.map(([path]) => path)).toEqual([
    '/billing/me/history', '/billing/me/invoices', '/billing/me/credits', '/billing/me/plan',
    '/billing/me/subscriptions', '/billing/me/effective-quota', '/billing/me/upgrades',
    '/tenants/t/entitlements', '/policy/governance/overview', '/admin/feature-flags',
  ])
  for (const status of [401, 403, 404]) {
    const error = { response: { status } }
    get.mockRejectedValueOnce(error)
    await expect(MeEntitlementAPI.getCreditBalance()).rejects.toBe(error)
  }
  expect(get).toHaveBeenCalledTimes(13)
  expect(legacy).not.toHaveBeenCalled()
})
