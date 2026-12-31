import { StrictMode } from 'react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { RouterProvider, createMemoryHistory, createRouter } from '@tanstack/react-router'
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { platformClient } from '../foundation/platformClient'
import api, { platformClient as exportedPlatformClient } from '../api'
import { surfaceRegistry } from '../foundation/surfaceRegistry'
import { PublicationSourceProvider } from '../product/publication/PublicationWorkspace'
import { fixtureAccount, fixtureList, fixturePost, source } from '../product/publication/testing'
import { implementedRouteInventory, legacyRouteInventory, routeTree } from './routeTree'
import { assetGateway } from '../api/app/asset.gateway'
import * as timelineReads from '../api/app/timeline-query.gateway'
import { contentHash, projectId, revisionId, timelineId } from '../product/timeline/types'
import { renderReadSource } from '../api/render-jobs'

const oidcRetirement = vi.hoisted(() => ({ listeners: new Set<() => void>() }))
vi.mock('../auth/oidcClient', async importOriginal => ({
  ...await importOriginal<typeof import('../auth/oidcClient')>(),
  subscribeOidcSessionRetirement: (listener: () => void) => {
    oidcRetirement.listeners.add(listener)
    return () => oidcRetirement.listeners.delete(listener)
  },
}))

describe('runtime route registration and deep-link restoration', () => {
  afterEach(() => {
    cleanup()
    oidcRetirement.listeners.clear()
    vi.restoreAllMocks()
  })

  it('registers every implemented page and preserved legacy link exactly once', () => {
    expect(new Set(implementedRouteInventory).size).toBe(implementedRouteInventory.length)
    expect(new Set(legacyRouteInventory).size).toBe(legacyRouteInventory.length)
    expect(implementedRouteInventory).not.toContain('/admin/billing')
    expect(implementedRouteInventory).toContain('/admin/usage')
    expect(implementedRouteInventory).toContain('/admin/quota')
    for (const surface of surfaceRegistry) expect(implementedRouteInventory).toContain(surface.routeTemplate as typeof implementedRouteInventory[number])
    const registered = (routeTree.children ?? []).map(child => (child.options as { path?: string }).path)
    for (const path of [...implementedRouteInventory, ...legacyRouteInventory]) expect(registered).toContain(path)
  })

  it('redirects the legacy Render entry to authorized discovery without choosing a Project', async () => {
    vi.spyOn(renderReadSource, 'tenant').mockResolvedValue('render-tenant')
    vi.spyOn(renderReadSource, 'projects').mockResolvedValue([])
    const jobs = vi.spyOn(renderReadSource, 'jobs')
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })
    const router = createRouter({ routeTree, history: createMemoryHistory({ initialEntries: ['/render-jobs'] }), context: { queryClient } })
    render(<QueryClientProvider client={queryClient}><RouterProvider router={router} /></QueryClientProvider>)
    await screen.findByText('Select an authorized project with a Timeline revision.')
    expect(router.state.location.pathname).toBe('/operations/renders')
    expect(jobs).not.toHaveBeenCalled()
  })

  it('restores Workspace, Project, and surface identity from a creative deep link and fails unauthorized commands closed', async () => {
    vi.spyOn(platformClient.workspace, 'getHome').mockResolvedValue({
      workspace: { id: 'workspace-1', name: 'Editorial' }, tenantId: 'tenant-1',
      recentProjects: [{ id: 'project-1', name: 'Launch film' }],
    })
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })
    const history = createMemoryHistory({ initialEntries: ['/w/workspace-1/projects/project-1/canvas'] })
    const router = createRouter({ routeTree, history, context: { queryClient } })
    render(<QueryClientProvider client={queryClient}><RouterProvider router={router} /></QueryClientProvider>)
    await waitFor(() => expect(screen.getByRole('heading', { name: 'Infinite canvas' })).toBeTruthy())
    expect(await within(screen.getByRole('navigation', { name: 'Breadcrumb' })).findByText('Launch film')).toBeTruthy()
    expect(screen.getByText(/server cannot yet verify the Workspace-to-Project relationship/i)).toBeTruthy()
    expect((screen.getByRole('button', { name: 'Create semantic relationship' }) as HTMLButtonElement).disabled).toBe(true)
    const canvas = screen.getByRole('region', { name: 'Infinite canvas workspace' })
    fireEvent.keyDown(canvas, { key: 'ArrowLeft' })
    const canvasStatus = screen.getByText((_content, element) => element?.classList.contains('ff-canvas-status') ?? false)
    expect(canvasStatus.textContent).toContain('Viewport: 24, 0')
  })

  it('remounts the ProjectFrame subtree when same-route Workspace or Project parameters change', async () => {
    vi.spyOn(platformClient.workspace, 'getHome').mockResolvedValue({
      workspace: { id: 'workspace-1', name: 'Editorial' }, tenantId: 'tenant-1',
      recentProjects: [{ id: 'project-1', name: 'First film' }, { id: 'project-2', name: 'Second film' }],
    })
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })
    const history = createMemoryHistory({ initialEntries: ['/w/workspace-1/projects/project-1/canvas'] })
    const router = createRouter({ routeTree, history, context: { queryClient } })
    render(<QueryClientProvider client={queryClient}><RouterProvider router={router} /></QueryClientProvider>)
    const canvas = await screen.findByRole('region', { name: 'Infinite canvas workspace' })
    fireEvent.keyDown(canvas, { key: 'ArrowLeft' })
    expect(screen.getByText((_content, element) => element?.classList.contains('ff-canvas-status') ?? false).textContent).toContain('Viewport: 24, 0')

    await act(async () => {
      await router.navigate({
        to: '/w/$workspaceId/projects/$projectId/canvas',
        params: { workspaceId: 'workspace-1', projectId: 'project-2' },
      })
    })
    expect((await screen.findAllByText('Second film')).length).toBeGreaterThan(0)
    expect(screen.getByText((_content, element) => element?.classList.contains('ff-canvas-status') ?? false).textContent).toContain('Viewport: 0, 0')
    expect(screen.getByText('project-2')).toBeTruthy()
  })

  function openEditor() {
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })
    const history = createMemoryHistory({ initialEntries: ['/w/workspace-1/projects/project-1/edit'] })
    const router = createRouter({ routeTree, history, context: { queryClient } })
    vi.spyOn(timelineReads, 'listEditingBranches').mockResolvedValue(['main'])
    vi.spyOn(assetGateway, 'listSourcePins').mockResolvedValue({ ok: true, value: [] })
    render(<QueryClientProvider client={queryClient}><RouterProvider router={router} /></QueryClientProvider>)
    return router
  }

  function branchHead(project: string, revision: string) {
    return { ok: true, value: { head: {
      projectId: projectId(project), timelineId: timelineId(project),
      revisionId: revisionId(revision), contentHash: contentHash('A'.repeat(43) + '='),
    }, history: [] } } as const
  }

  it('reaches the post-H7 edit route and loads explicit canonical HEAD authority', async () => {
    // The scoped request starts inside the actual lazy route, after the session has mounted.
    // Synchronize on it under the ordinary test deadline, then retain the default DOM deadline.
    let release!: (scope: { tenantId: string; name: string }) => void
    const scope = new Promise<{ tenantId: string; name: string }>(resolve => { release = resolve })
    let requested!: () => void
    const mounted = new Promise<void>(resolve => { requested = resolve })
    const context = vi.spyOn(platformClient.project, 'getContext').mockImplementation(() => {
      requested()
      return scope
    })
    const readBranch = vi.spyOn(timelineReads, 'readEditingBranch').mockResolvedValue(branchHead('project-1', 'revision-R0'))
    openEditor()
    await mounted
    expect(context).toHaveBeenCalledWith('workspace-1', 'project-1', expect.any(AbortSignal))
    expect(readBranch).not.toHaveBeenCalled()
    await act(async () => release({ tenantId: 'tenant-1', name: 'Launch film' }))
    expect(await screen.findByRole('heading', { name: 'Timeline editor' })).toBeTruthy()
    expect(await screen.findByText('revision-R0')).toBeTruthy()
    expect(readBranch).toHaveBeenCalledWith('project-1', 'main')
    expect(readBranch).toHaveBeenCalledTimes(1)
    expect(await screen.findByRole('heading', { name: 'Source media' })).toBeTruthy()
    expect((screen.getByRole('button', { name: 'Upload source' }) as HTMLButtonElement).disabled).toBe(true)
  })

  it('ignores previous editor HEAD replies after A → B → A, reload and session retirement', async () => {
    vi.spyOn(platformClient.project, 'getContext').mockResolvedValue({ tenantId: 'tenant-1', name: 'Film' })
    const pending: Array<(revision: string) => void> = []
    const read = vi.spyOn(timelineReads, 'readEditingBranch').mockImplementation(project =>
      new Promise(resolve => { pending.push(revision => resolve(branchHead(project, revision))) }))
    const router = openEditor()
    await act(async () => { await vi.dynamicImportSettled() })
    await waitFor(() => expect(read).toHaveBeenCalledWith('project-1', 'main'))
    for (const id of ['project-2', 'project-1']) {
      await act(async () => {
        await router.navigate({ to: '/w/$workspaceId/projects/$projectId/edit',
          params: { workspaceId: 'workspace-1', projectId: id } })
      })
      await waitFor(() => expect(read).toHaveBeenLastCalledWith(id, 'main'))
    }
    expect(pending).toHaveLength(3)
    await act(async () => { pending[2]('current'); pending[0]('stale-a'); pending[1]('stale-b') })
    expect(await screen.findByText('current')).toBeTruthy()
    expect(screen.queryByText(/stale-[ab]/)).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: 'Reload HEAD' }))
    await waitFor(() => expect(pending).toHaveLength(4))
    act(() => { for (const retire of oidcRetirement.listeners) retire() })
    await act(async () => pending[3]('stale-reload'))
    expect(screen.queryByText('current')).toBeNull()
    expect(screen.queryByText('stale-reload')).toBeNull()
    expect(screen.queryByRole('button', { name: 'Reload HEAD' })).toBeNull()
  })

  it('withholds editor reads when project verification fails and recovers on fresh entry', async () => {
    vi.spyOn(platformClient.project, 'getContext').mockRejectedValueOnce(new Error('offline'))
      .mockResolvedValue({ tenantId: 'tenant-1', name: 'Film' })
    const read = vi.spyOn(timelineReads, 'readEditingBranch').mockResolvedValue(branchHead('project-1', 'recovered'))
    openEditor()
    await act(async () => { await vi.dynamicImportSettled() })
    expect(await screen.findByText('Editor unavailable for this project.')).toBeTruthy()
    expect(read).not.toHaveBeenCalled()
    cleanup()
    vi.mocked(timelineReads.listEditingBranches).mockRestore()
    vi.mocked(assetGateway.listSourcePins).mockRestore()
    openEditor()
    expect(await screen.findByText('recovered')).toBeTruthy()
  })

  it('renders the Workspace to Projects entry without synthesizing a Project selection', async () => {
    vi.spyOn(platformClient.workspace, 'getHome').mockResolvedValue({
      workspace: { id: 'workspace-1', name: 'Editorial' }, tenantId: 'tenant-1',
      recentProjects: [{ id: 'project-1', name: 'Launch film' }],
    })
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })
    const history = createMemoryHistory({ initialEntries: ['/w/workspace-1/home'] })
    const router = createRouter({ routeTree, history, context: { queryClient } })
    render(<QueryClientProvider client={queryClient}><RouterProvider router={router} /></QueryClientProvider>)
    await waitFor(() => expect(screen.getByRole('heading', { name: 'Editorial' })).toBeTruthy())
    expect(screen.getByText('Launch film')).toBeTruthy()
    expect(screen.getByRole('link', { name: 'View project list' }).getAttribute('href')).toBe('/w/workspace-1/projects')
    expect((screen.getByRole('button', { name: 'Open' }) as HTMLButtonElement).disabled).toBe(true)
  })

  it('handles Workspace API errors without inventing an empty state', async () => {
    vi.spyOn(platformClient.workspace, 'getHome').mockRejectedValue(new Error('offline'))
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })
    const history = createMemoryHistory({ initialEntries: ['/w/workspace-1/home'] })
    const router = createRouter({ routeTree, history, context: { queryClient } })
    render(<QueryClientProvider client={queryClient}><RouterProvider router={router} /></QueryClientProvider>)
    await waitFor(() => expect(screen.getByRole('heading', { name: 'Workspace unavailable' })).toBeTruthy())
  })

  it('exposes the canonical typed platform client through the shared transport module', () => {
    expect(api.defaults.baseURL).toBe('/api/v1')
    expect(exportedPlatformClient).toBe(platformClient)
  })

  it('uses the authenticated Publication source, permits explicit fixture verification, and retires the active source on OIDC session retirement', async () => {
    const account = fixtureAccount({ projectId: 'project-1' })
    const post = fixturePost({ projectId: 'project-1' })
    vi.spyOn(platformClient.publication, 'getAccounts').mockResolvedValue([account])
    vi.spyOn(platformClient.publication, 'getPosts').mockResolvedValue(fixtureList({ items: [post] }))
    vi.spyOn(platformClient.publication, 'getPost').mockResolvedValue(post)
    vi.spyOn(platformClient.workspace, 'getHome').mockResolvedValue({
      workspace: { id: 'workspace-1', name: 'Editorial' }, tenantId: 'tenant-1', recentProjects: [],
    })
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: Infinity } } })
    const router = createRouter({
      routeTree,
      history: createMemoryHistory({ initialEntries: ['/w/workspace-1/projects/project-1/publication'] }),
      context: { queryClient },
    })
    const view = render(<StrictMode><QueryClientProvider client={queryClient}><RouterProvider router={router} /></QueryClientProvider></StrictMode>)

    await screen.findByRole('button', { name: 'Opening story' })
    expect(platformClient.publication.getAccounts).toHaveBeenCalledWith('project-1', expect.any(AbortSignal))
    expect(platformClient.publication.getPosts).toHaveBeenCalledWith(expect.objectContaining({
      projectId: 'project-1', connectedAccountId: 'a', bindingVersion: 4,
    }), expect.any(AbortSignal))
    expect(screen.getByRole('navigation', { name: 'Project surface switcher' }).querySelector('[aria-current="page"]')?.getAttribute('href')).toBe('/w/workspace-1/projects/project-1/publication')

    const injected = source({ accounts: [account], list: fixtureList({ items: [post] }), detail: post })
    view.rerender(<StrictMode><QueryClientProvider client={queryClient}><PublicationSourceProvider source={injected}><RouterProvider router={router} /></PublicationSourceProvider></QueryClientProvider></StrictMode>)
    const row = await screen.findByRole('button', { name: 'Opening story' })
    await waitFor(() => expect(injected.getPosts).toHaveBeenCalled())
    fireEvent.click(row)
    await screen.findByRole('dialog')
    const readsBeforeRetirement = injected.getPosts.mock.calls.length

    act(() => {
      for (const listener of oidcRetirement.listeners) listener()
    })
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(screen.queryByRole('button', { name: 'Opening story' })).toBeNull()
    expect(injected.getPosts).toHaveBeenCalledTimes(readsBeforeRetirement)
  })
})
