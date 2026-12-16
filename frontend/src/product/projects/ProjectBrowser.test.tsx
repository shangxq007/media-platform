import { StrictMode } from 'react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { RouterProvider, createMemoryHistory, createRouter } from '@tanstack/react-router'
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { routeTree } from '../../app/routeTree'
import api from '../../api'
import * as articles from '../../api/articles'
import { ArticleStudio } from '../articles/ArticleStudio'
import { assetGateway } from '../../api/app/asset.gateway'
import { platformClient, type WorkspaceHomeProjection } from '../../foundation/platformClient'

const retirement = vi.hoisted(() => ({ listeners: new Set<() => void>() }))
vi.mock('../../auth/oidcClient', async original => ({ ...await original<typeof import('../../auth/oidcClient')>(), subscribeOidcSessionRetirement: (listener: () => void) => { retirement.listeners.add(listener); return () => retirement.listeners.delete(listener) } }))
const home = (workspaceId = 'w'): WorkspaceHomeProjection => ({ workspace: { id: workspaceId, name: 'Workspace' }, tenantId: 'tenant-distinct', recentProjects: [
  { id: 'a', name: 'Alpha', description: 'Alpha description', status: 'ACTIVE', createdAt: '2026-01-01' },
  { id: 'b', name: 'Beta', status: 'ARCHIVED', createdAt: null },
] })
const transportHome = () => ({
  ...home(), scope: 'WORKSPACE', workspace: { ...home().workspace, status: 'ACTIVE' },
  recentProjects: home().recentProjects.map(p => ({ ...p, workspaceId: 'w', tenantId: 'tenant-distinct' })),
})
const offline = () => Object.assign(new Error('offline'), { isAxiosError: true, code: 'ERR_NETWORK', request: { status: 0 } })
function deferred<T>() { let resolve!: (value: T) => void; let reject!: (reason: unknown) => void; const promise = new Promise<T>((yes, no) => { resolve = yes; reject = no }); return { promise, resolve, reject } }
function mount() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  const router = createRouter({ routeTree, history: createMemoryHistory({ initialEntries: ['/w/w/projects'] }), context: { queryClient: client } })
  render(<StrictMode><QueryClientProvider client={client}><RouterProvider router={router} /></QueryClientProvider></StrictMode>)
  return { client, router }
}
afterEach(() => { cleanup(); retirement.listeners.clear(); vi.restoreAllMocks() })

describe('authenticated recent project browsing route', () => {
  it('uses getHome through the real shared transport; accepts nullable createdAt and rejects Workspace mismatch', async () => {
    const get = vi.spyOn(api, 'get').mockResolvedValue({ data: { ...transportHome(), timestamp: 'now' } })
    mount()
    await screen.findByRole('button', { name: 'Summary: Alpha' })
    expect(get).toHaveBeenCalledWith('/api/me/dashboard', expect.objectContaining({ baseURL: '', params: { workspaceId: 'w' }, signal: expect.any(AbortSignal) }))
    expect(screen.getByText(/up to 5/)).toBeTruthy()
    fireEvent.click(screen.getByRole('button', { name: 'Summary: Alpha' }))
    const dialog = within(screen.getByRole('dialog'))
    expect(dialog.getAllByRole('link').map(link => link.getAttribute('href'))).toEqual([
      '/w/w/projects/a/edit?work=article', '/w/w/projects/a/edit?work=video', '/w/w/projects/a/workflow',
    ])
    expect(dialog.queryByText(/entry is not yet available/)).toBeNull()
    expect(screen.getAllByRole('button', { name: 'Open project' }).every(button => (button as HTMLButtonElement).disabled)).toBe(true)
    await expect(platformClient.workspace.getHome('another')).rejects.toMatchObject({ name: 'WORKSPACE_SCOPE_NOT_AVAILABLE' })
  })
  it('composes filters, distinguishes no matches, and clears active conditions', async () => {
    vi.spyOn(platformClient.workspace, 'getHome').mockResolvedValue(home())
    mount(); await screen.findByRole('button', { name: 'Summary: Alpha' })
    fireEvent.change(screen.getByRole('searchbox'), { target: { value: 'beta' } })
    fireEvent.change(screen.getByLabelText('Status', { selector: 'select' }), { target: { value: 'ACTIVE' } })
    expect(screen.getByText('No matching recent projects')).toBeTruthy()
    fireEvent.click(screen.getByRole('button', { name: 'Clear filters' }))
    expect(screen.getAllByRole('button', { name: /^Summary:/ })).toHaveLength(2)
  })
  it('restores conditions, selection and clamped scroll after navigation away/back, with fresh data', async () => {
    const get = vi.spyOn(platformClient.workspace, 'getHome').mockResolvedValue(home())
    const { router } = mount(); await screen.findByRole('button', { name: 'Summary: Alpha' })
    fireEvent.change(screen.getByRole('searchbox'), { target: { value: 'alp' } })
    fireEvent.change(screen.getByLabelText('Status', { selector: 'select' }), { target: { value: 'ACTIVE' } })
    fireEvent.change(screen.getByLabelText('Sort recent projects'), { target: { value: 'name-desc' } })
    const launcher = screen.getByRole('button', { name: 'Summary: Alpha' }); launcher.focus(); fireEvent.click(launcher)
    const dialog = screen.getByRole('dialog'); expect(dialog.contains(document.activeElement)).toBe(true)
    fireEvent.keyDown(dialog, { key: 'Escape' }); expect(document.activeElement).toBe(launcher)
    const scroller = screen.getByRole('main')
    vi.spyOn(HTMLElement.prototype, 'scrollHeight', 'get').mockReturnValue(1000)
    vi.spyOn(HTMLElement.prototype, 'clientHeight', 'get').mockReturnValue(300)
    scroller.scrollTop = 450; fireEvent.scroll(scroller)
    await act(async () => { await router.navigate({ to: '/operations/overview' }) })
    await screen.findByRole('heading', { name: 'Operations overview' })
    await act(async () => { await router.navigate({ to: '/w/$workspaceId/projects', params: { workspaceId: 'w' } }) })
    await screen.findByRole('button', { name: 'Summary: Alpha' })
    expect((screen.getByRole('searchbox') as HTMLInputElement).value).toBe('alp')
    expect((screen.getByLabelText('Status', { selector: 'select' }) as HTMLSelectElement).value).toBe('ACTIVE')
    expect((screen.getByLabelText('Sort recent projects') as HTMLSelectElement).value).toBe('name-desc')
    expect(screen.getByText('Selected: Alpha')).toBeTruthy()
    expect(screen.getByRole('main').scrollTop).toBe(450)
    expect(get.mock.calls.length).toBeGreaterThan(1)
    vi.spyOn(HTMLElement.prototype, 'scrollHeight', 'get').mockReturnValue(350)
    fireEvent.click(screen.getByRole('button', { name: 'Refresh' }))
    await waitFor(() => expect(screen.getByRole('main').scrollTop).toBe(50))
  })
  it('shows initial failure and retry, then refresh failure without losing the last view', async () => {
    const get = vi.spyOn(platformClient.workspace, 'getHome').mockRejectedValue(offline())
    mount(); await screen.findByRole('button', { name: 'Retry' })
    expect(screen.queryByText('No recent projects')).toBeNull()
    get.mockResolvedValue(home())
    fireEvent.click(screen.getByRole('button', { name: 'Retry' })); await screen.findByRole('button', { name: 'Summary: Alpha' })
    get.mockRejectedValueOnce(offline())
    fireEvent.click(screen.getByRole('button', { name: 'Refresh' })); await screen.findByText(/Showing the last successful response/)
    expect(screen.getByRole('button', { name: 'Summary: Alpha' })).toBeTruthy()
  })
  it('hides the previous list and summary if the server cannot check discovery rights', async () => {
    const get = vi.spyOn(platformClient.workspace, 'getHome').mockResolvedValue(home())
    mount()
    fireEvent.click(await screen.findByRole('button', { name: 'Summary: Alpha' }))
    get.mockRejectedValueOnce({ response: { status: 500 } })
    fireEvent.click(screen.getByRole('button', { name: 'Refresh' }))
    await screen.findByRole('button', { name: 'Retry' })
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(screen.queryByText('Alpha')).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }))
    await screen.findByRole('button', { name: 'Summary: Alpha' })
  })
  it('retires superseded refreshes, keeps selection if present and removes summary when absent', async () => {
    const get = vi.spyOn(platformClient.workspace, 'getHome').mockResolvedValue(home())
    mount(); const launcher = await screen.findByRole('button', { name: 'Summary: Alpha' }); fireEvent.click(launcher)
    fireEvent.click(screen.getByRole('button', { name: 'Refresh' }))
    await waitFor(() => expect(screen.queryByText('Refreshing recent projects…')).toBeNull())
    expect(screen.getByRole('dialog')).toBeTruthy()
    const first = deferred<WorkspaceHomeProjection>(), second = deferred<WorkspaceHomeProjection>()
    get.mockReturnValueOnce(first.promise).mockReturnValueOnce(second.promise)
    fireEvent.click(screen.getByRole('button', { name: 'Refresh' })); await screen.findByText('Refreshing recent projects…')
    fireEvent.click(screen.getByRole('button', { name: 'Refresh' }))
    await act(async () => { second.resolve({ ...home(), recentProjects: [home().recentProjects[1]] }) })
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    await act(async () => { first.resolve(home()) })
    expect(screen.queryByRole('button', { name: 'Summary: Alpha' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'Clear selection' })).toBeNull()
    expect(document.activeElement).toBe(screen.getByRole('searchbox'))
  })
  it('clears data and summary on access invalidation and ignores a retired session request', async () => {
    const get = vi.spyOn(platformClient.workspace, 'getHome').mockResolvedValue(home())
    const { client } = mount(); fireEvent.click(await screen.findByRole('button', { name: 'Summary: Alpha' }))
    get.mockRejectedValueOnce({ response: { status: 403 } })
    fireEvent.click(screen.getByRole('button', { name: 'Refresh' }))
    await screen.findByText('Workspace access unavailable')
    expect(screen.queryByRole('dialog')).toBeNull(); expect(screen.queryByText('Alpha')).toBeNull()
    expect(client.getQueriesData({ queryKey: ['platform', 'workspace'] }).every(([, data]) => data === undefined)).toBe(true)
  })
  it('rejects an in-flight principal session result, including after leaving the Projects route', async () => {
    const pending = deferred<WorkspaceHomeProjection>()
    vi.spyOn(platformClient.workspace, 'getHome').mockReturnValue(pending.promise)
    const { router } = mount(); await screen.findByRole('searchbox')
    expect(screen.getByLabelText('Loading recent projects')).toBeTruthy()
    await act(async () => { await router.navigate({ to: '/operations/overview' }) })
    act(() => { retirement.listeners.forEach(listener => listener()) })
    await act(async () => { pending.resolve(home()); await router.navigate({ to: '/w/$workspaceId/projects', params: { workspaceId: 'w' } }) })
    await screen.findByText('Workspace access unavailable')
    expect(screen.queryByRole('button', { name: 'Summary: Alpha' })).toBeNull()
  })
  it('starts a fresh browsing binding on Workspace switch and drops the old pending result', async () => {
    const pending = deferred<WorkspaceHomeProjection>()
    const get = vi.spyOn(platformClient.workspace, 'getHome').mockResolvedValue(home())
    const { router } = mount(); await screen.findByRole('searchbox')
    await screen.findByRole('button', { name: 'Summary: Alpha' })
    fireEvent.change(screen.getByRole('searchbox'), { target: { value: 'private query' } })
    get.mockImplementation(id => id === 'w' ? pending.promise : Promise.resolve({ ...home(id), recentProjects: [] }))
    fireEvent.click(screen.getByRole('button', { name: 'Refresh' }))
    await act(async () => { await router.navigate({ to: '/w/$workspaceId/projects', params: { workspaceId: 'new' } }) })
    await screen.findByText('No recent projects')
    await act(async () => { pending.resolve(home()) })
    expect((screen.getByRole('searchbox') as HTMLInputElement).value).toBe('')
    expect(screen.queryByRole('button', { name: 'Summary: Alpha' })).toBeNull()
    expect(within(screen.getByRole('main')).queryByText('Alpha description')).toBeNull()
  })

  it.each(['schema', 'json', 'server', 'unknown'])('quarantines %s failure through offline retry and recovery', async kind => {
    const apiRead = vi.spyOn(api, 'get').mockResolvedValue({ data: transportHome() })
    const { client } = mount()
    fireEvent.click(await screen.findByRole('button', { name: 'Summary: Alpha' }))
    if (kind === 'schema') apiRead.mockResolvedValueOnce({ data: { ...transportHome(), recentProjects: {} } })
    else if (kind === 'json') apiRead.mockResolvedValueOnce({ data: '{"truncated":' })
    else apiRead.mockRejectedValueOnce(kind === 'server' ? { response: { status: 500 } } : new Error('failed'))
    fireEvent.click(screen.getByRole('button', { name: 'Refresh' }))
    await screen.findByRole('button', { name: 'Retry' })
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(JSON.stringify(client.getQueriesData({ queryKey: ['platform', 'workspace'] }))).not.toContain('Alpha')
    apiRead.mockRejectedValueOnce(offline())
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }))
    await waitFor(() => expect(client.isFetching()).toBe(0))
    expect(screen.queryByRole('button', { name: 'Summary: Alpha' })).toBeNull()
    expect(screen.queryByText(/last successful/)).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }))
    await screen.findByRole('button', { name: 'Summary: Alpha' })
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(screen.queryByRole('button', { name: 'Clear selection' })).toBeNull()
  })

  it('ignores a late success after a superseding denial of the current read', async () => {
    const read = vi.spyOn(platformClient.workspace, 'getHome').mockResolvedValue(home())
    mount()
    await screen.findByRole('button', { name: 'Summary: Alpha' })
    const pending = deferred<WorkspaceHomeProjection>()
    read.mockReturnValueOnce(pending.promise).mockRejectedValueOnce({ response: { status: 500 } })
    fireEvent.click(screen.getByRole('button', { name: 'Refresh' }))
    await screen.findByText('Refreshing recent projects…')
    fireEvent.click(screen.getByRole('button', { name: 'Refresh' }))
    await screen.findByRole('button', { name: 'Retry' })
    await act(async () => { pending.resolve(home()) })
    expect(screen.queryByRole('button', { name: 'Summary: Alpha' })).toBeNull()
  })

  it('requires reentry when the tenant changes at the same workspace URL', async () => {
    const read = vi.spyOn(platformClient.workspace, 'getHome').mockResolvedValue(home())
    mount()
    await screen.findByRole('button', { name: 'Summary: Alpha' })
    read.mockResolvedValueOnce({ ...home(), tenantId: 'different-tenant' })
    fireEvent.click(screen.getByRole('button', { name: 'Refresh' }))
    await screen.findByText('Workspace access unavailable')
    expect(screen.queryByRole('button', { name: 'Summary: Alpha' })).toBeNull()
  })
})

describe('project article revision recovery', () => {
  it.each(['open', 'uses retry'])('blocks stale adoption after %s and preserves a draft through incomplete reloads', async signal => {
    const client = articles.articleApi('t', 'p')
    vi.spyOn(articles, 'articleApi').mockReturnValue(client)
    vi.spyOn(assetGateway, 'readSourceContent').mockReturnValue(new Promise(() => {}))
    const pin = { assetId: 'article', version: 1, contentDigest: 'd'.repeat(64) }
    const photo = { id: 'a', digest: 'a'.repeat(64), version: 2, name: 'a.jpg', type: 'IMAGE', labels: ['second'] }
    const image = { artifactId: photo.id, digest: photo.digest, labelVersion: 2 }
    const document = { title: 'Old', image, paragraphs: ['Paragraph'] }
    const list = (...items: articles.Source[]): articles.Results =>
      ({ coverage: 'INDEXED', matches: items.map(source => ({ source, rank: 0 })) })
    const link = { article: pin, title: 'Old', labelVersion: 2, latest: 3, reason: 'IMAGE_LABELS_CHANGED' }
    vi.spyOn(client, 'history').mockResolvedValue([{ pin, title: 'Old' }])
    vi.spyOn(client, 'open').mockResolvedValue({ revision: pin, document, labels: photo.labels, currentLabelVersion: 3 })
    const uses = vi.spyOn(client, 'uses').mockResolvedValue([])
    const pending = deferred<articles.Use[]>()
    if (signal === 'open') uses.mockReturnValueOnce(pending.promise)
    else uses.mockRejectedValueOnce(offline()).mockResolvedValueOnce([link])
    const reload = deferred<articles.Results>()
    vi.spyOn(client, 'search').mockResolvedValueOnce(list(photo)).mockResolvedValueOnce(list())
      .mockReturnValueOnce(reload.promise).mockResolvedValue(list(photo))
    const click = async (name: string | RegExp) => {
      const button = await screen.findByRole('button', { name })
      await act(async () => { fireEvent.click(button) })
    }
    render(<ArticleStudio tenant="t" project="p" />)
    await click(/a[.]jpg/)
    await click(signal === 'open' ? /Open revision/ : 'Retry linked articles')
    if (signal === 'open') expect(screen.getByText(/second · v2/)).toBeTruthy()
    expect(screen.getByText('Current labels v3')).toBeTruthy()
    await click(/New article/)
    const use = screen.getByRole('button', { name: /Use this image/ })
    expect(use.hasAttribute('disabled')).toBe(true)
    fireEvent.change(screen.getByDisplayValue('second'), { target: { value: 'draft' } })
    const confirm = vi.spyOn(window, 'confirm').mockReturnValue(true)
    await click('Load current labels')
    expect(screen.getByDisplayValue('draft')).toBeTruthy()
    await click('Load current labels')
    if (signal === 'open') await act(async () => pending.resolve([{ ...link, latest: 4 }]))
    await act(async () => reload.resolve(list({ ...photo, labels: ['third'], version: signal === 'open' ? 3 : 2 })))
    expect(confirm).not.toHaveBeenCalled()
    expect(screen.getByText(signal === 'open' ? 'Current labels v4' : 'Current labels v3')).toBeTruthy()
    expect(screen.getByDisplayValue('draft')).toBeTruthy()
    expect(screen.getByRole('button', { name: 'Load current labels' })).toBeTruthy()
    expect(use.hasAttribute('disabled')).toBe(true)
  })

  it('attributes a late association to its original source and keeps the newer hint after an empty reply', async () => {
    const client = articles.articleApi('t', 'p')
    vi.spyOn(articles, 'articleApi').mockReturnValue(client)
    vi.spyOn(client, 'history').mockResolvedValue([])
    const a = { id: 'a', digest: 'a'.repeat(64), version: 2, name: 'a.jpg', type: 'IMAGE', labels: ['second'] }
    const b = { ...a, id: 'b', name: 'b.jpg' }
    vi.spyOn(client, 'search').mockResolvedValue({ coverage: 'INDEXED', matches: [a, b].map(source => ({ source, rank: 0 })) })
    const late = deferred<articles.Use[]>()
    vi.spyOn(client, 'uses').mockReturnValueOnce(late.promise).mockResolvedValue([])
    const click = async (name: RegExp) => {
      const button = await screen.findByRole('button', { name })
      await act(async () => { fireEvent.click(button) })
    }
    render(<ArticleStudio tenant="t" project="p" />)
    await click(/a[.]jpg/)
    await click(/b[.]jpg/)
    await act(async () => late.resolve([{
      article: { assetId: 'old', version: 1, contentDigest: 'f'.repeat(64) },
      title: 'Other', labelVersion: 2, latest: 3, reason: 'IMAGE_LABELS_CHANGED',
    }]))
    expect(screen.queryByText('Current labels v3')).toBeNull()
    expect(screen.getByRole('button', { name: /Use this image/ }).hasAttribute('disabled')).toBe(false)
    await click(/a[.]jpg/)
    expect(screen.getByText('Current labels v3')).toBeTruthy()
    expect(screen.getByDisplayValue('second')).toBeTruthy()
  })

  it('keeps a newer label head through video and empty searches without changing the draft or another project', async () => {
    const client = articles.articleApi('t', 'p')
    vi.spyOn(articles, 'articleApi').mockReturnValue(client)
    vi.spyOn(client, 'history').mockResolvedValue([])
    vi.spyOn(client, 'uses').mockResolvedValue([])
    const photo = { id: 'a', name: 'photo.jpg', digest: 'a'.repeat(64), type: 'IMAGE' }
    const v1 = { ...photo, version: 1, labels: ['first'] }
    const v2 = { ...photo, version: 2, labels: ['second'] }
    const v3 = { ...photo, version: 3, labels: ['latest'] }
    const matches = (...items: articles.Source[]): articles.Results =>
      ({ coverage: 'INDEXED', matches: items.map(source => ({ source, rank: 1 })) })
    const delayed = deferred<articles.Results>()
    const search = vi.spyOn(client, 'search').mockResolvedValue(matches(v1))
      .mockResolvedValueOnce(matches(v1)).mockReturnValueOnce(delayed.promise)
      .mockResolvedValueOnce(matches(v3)).mockResolvedValueOnce(matches()).mockResolvedValueOnce(matches())
    const label = vi.spyOn(client, 'label').mockResolvedValue(v2)
    const save = vi.spyOn(client, 'save')
    const view = render(<ArticleStudio tenant="t" project="p" />)
    await screen.findByRole('button', { name: /photo[.]jpg/ })
    const click = async (name: string | RegExp) => {
      const button = await screen.findByRole('button', { name })
      await waitFor(() => expect(button.closest('fieldset:disabled')).toBeNull())
      await act(async () => { fireEvent.click(button) })
    }
    const check = async (draft: string) => {
      await screen.findByText('Confirmed labels v2 · Current labels v3')
      expect(screen.getByRole('heading', { name: 'photo.jpg · v2' })).toBeTruthy()
      expect(screen.getByDisplayValue(draft)).toBeTruthy()
      expect(screen.getByRole('button', { name: 'Load current labels' })).toBeTruthy()
      expect(screen.getByRole('button', { name: /Use this image/ }).hasAttribute('disabled')).toBe(true)
    }
    await click(/photo[.]jpg/)
    fireEvent.change(screen.getByDisplayValue('first'), { target: { value: 'second' } })
    await click('Save labels')
    await screen.findByText('Confirmed labels v2 · Current labels v2')
    await click('Search sources')
    await check('second')
    await act(async () => delayed.resolve(matches(v2)))
    await check('second')
    fireEvent.change(screen.getByRole('combobox'), { target: { value: 'VIDEO' } })
    await click('Search sources')
    await screen.findByText('No matching sources')
    expect(search).toHaveBeenLastCalledWith('', 'VIDEO')
    await check('second')
    fireEvent.change(screen.getByDisplayValue('second'), { target: { value: 'draft' } })
    fireEvent.change(screen.getByRole('combobox'), { target: { value: '' } })
    fireEvent.change(screen.getByRole('searchbox'), { target: { value: 'absent' } })
    await click('Search sources')
    await waitFor(() => expect(screen.queryByText('Working…')).toBeNull())
    expect(search).toHaveBeenLastCalledWith('absent', '')
    expect(screen.getByText('No matching sources')).toBeTruthy()
    await check('draft')
    expect(label).toHaveBeenCalledTimes(1)
    expect(save).not.toHaveBeenCalled()
    await act(async () => { view.rerender(<ArticleStudio tenant="t" project="another" />) })
    await click(/photo[.]jpg/)
    expect(screen.getByDisplayValue('first')).toBeTruthy()
    expect(screen.queryByText('Load current labels')).toBeNull()
  })

  it('keeps a retry draft until the head is known and ignores late catalog versions across selections', async () => {
    const client = articles.articleApi('t', 'p')
    vi.spyOn(articles, 'articleApi').mockReturnValue(client)
    vi.spyOn(client, 'history').mockResolvedValue([])
    vi.spyOn(client, 'uses').mockResolvedValue([])
    const source = { id: 'a', name: 'a.jpg', digest: 'a'.repeat(64), labels: ['initial'], type: 'IMAGE', version: 1 }
    const other = { ...source, id: 'b', name: 'b.jpg', digest: 'b'.repeat(64) }
    const list: articles.Results = { coverage: 'INDEXED', matches: [source, other].map(item => ({ source: item, rank: 1 })) }
    const late = deferred<articles.Results>()
    vi.spyOn(client, 'search').mockResolvedValueOnce(list).mockReturnValueOnce(late.promise)
    const label = vi.spyOn(client, 'label').mockRejectedValueOnce(offline())
      .mockResolvedValue({ ...source, labels: ['latest'], version: 3 })
    render(<ArticleStudio tenant="t" project="p" />)
    const click = async (name: string | RegExp) => fireEvent.click(await screen.findByRole('button', { name }))
    await click(/a[.]jpg/)
    fireEvent.change(screen.getByDisplayValue('initial'), { target: { value: 'second' } })
    await click('Save labels')
    await screen.findByText(/Current labels unconfirmed/)
    expect(screen.getByDisplayValue('second')).toBeTruthy()
    expect(screen.getByRole('button', { name: /Use this image/ }).hasAttribute('disabled')).toBe(true)
    await click('Save labels')
    await screen.findByText('Confirmed labels v2 · Current labels v3')
    expect(label.mock.calls[0]).toEqual(label.mock.calls[1])
    expect(screen.getByDisplayValue('latest')).toBeTruthy()
    await click(/b[.]jpg/)
    fireEvent.change(screen.getByDisplayValue('initial'), { target: { value: 'draft' } })
    await act(async () => late.resolve(list))
    expect(screen.getByDisplayValue('draft')).toBeTruthy()
    expect(screen.getByRole('button', { name: /a[.]jpg.*v3/ })).toBeTruthy()
  })

  it('keeps structured values, separates reads and reconciles an uncertain save exactly once', async () => {
    const client = articles.articleApi('t', 'p')
    vi.spyOn(articles, 'articleApi').mockReturnValue(client)
    vi.spyOn(assetGateway, 'readSourceContent').mockReturnValue(new Promise(() => {}))
    const pin = { assetId: 'a', version: 1, contentDigest: 'd'.repeat(64) }
    const image = { artifactId: 'photo', digest: pin.contentDigest, labelVersion: 1 }
    const labels = ['一\n二', '结束']
    const source = { id: 'photo', digest: image.digest, name: 'pic.jpg', type: 'IMAGE', labels, version: 1 }
    const document = { title: 'First', paragraphs: ['第1行\n第2行', ' 下一段 '], image }
    const history = vi.spyOn(client, 'history').mockResolvedValue([{ pin, title: document.title }])
    vi.spyOn(client, 'open').mockResolvedValue({ revision: pin, document, labels, currentLabelVersion: 1 })
    vi.spyOn(client, 'search').mockRejectedValueOnce(offline()).mockResolvedValue({
      coverage: 'INDEXED', matches: [{ source, rank: 0.5 }],
    })
    vi.spyOn(client, 'uses').mockResolvedValue([])
    const label = vi.spyOn(client, 'label').mockResolvedValue({ ...source, version: 2 })
    const save = vi.spyOn(client, 'save').mockRejectedValueOnce(offline())
      .mockResolvedValue({ revision: { ...pin, version: 2 } })
    const click = async (name: string | RegExp) => {
      const button = await screen.findByRole('button', { name })
      await waitFor(() => expect(button.closest('fieldset:disabled')).toBeNull())
      fireEvent.click(button)
    }
    render(<ArticleStudio tenant="t" project="p" />)
    await click(/Open revision/)
    await screen.findByDisplayValue('First')
    await click('Retry search')
    await click(/pic.jpg/)
    await click('Save labels')
    expect(label).toHaveBeenCalledWith(source, labels)
    await waitFor(() => expect(screen.queryByText('Working…')).toBeNull())
    fireEvent.change(screen.getByDisplayValue('First'), { target: { value: 'Second' } })
    await click('Save revision')
    expect(save).toHaveBeenCalledWith(expect.any(String), 'a', 1, { ...document, title: 'Second' })
    history.mockRejectedValueOnce(offline())
    await click('Check save again')
    await screen.findByText('Saved revision v2')
    await click('Retry history')
    await waitFor(() => expect(screen.queryByText('Retry history')).toBeNull())
    expect(save.mock.calls).toHaveLength(2)
    expect(save.mock.calls[0]).toEqual(save.mock.calls[1])
  })
})
