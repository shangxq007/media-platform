import {
  act,
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
} from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { Composer } from './Composer'
import { palette, sameContent, type Graph, type Definition } from './graph'
vi.mock('./Process', () => ({ Process: () => null }))
const http = vi.hoisted(() => vi.fn())
vi.mock('../../api/app/versionless-api', () => ({
  versionlessApi: { request: http },
}))
vi.mock('../../api/oidc-transport', () => ({
  sessionBoundRequest: (f: () => Promise<{ data: unknown }>) =>
    f().then((r) => r.data),
}))
vi.mock('../../foundation/projectContext', () => ({
  useProjectContext: () => null,
}))
const click = (name: string) => fireEvent.click(screen.getByText(name))
const setup = async () => {
  http.mockResolvedValueOnce({ data: [] })
  render(<Composer tenant="t" project="p" workspace="w" />)
  await screen.findByText(/No workflows yet/)
  fireEvent.change(screen.getByLabelText('Workflow name'), {
    target: { value: 'Draft' },
  })
  for (const [, , name] of palette) click('+ ' + name)
  click('Connect compatible ports')
  click('Disconnect review → gate')
  click('Check connections')
  expect(screen.getByRole('status', { name: 'Editor' }).textContent).toContain(
    'Connect review',
  )
  click('Undo local edit')
}
afterEach(() => {
  cleanup()
  http.mockReset()
})
it('recovers an accepted creation without repeating a lost POST', async () => {
  await setup()
  http.mockRejectedValueOnce(new Error('response lost'))
  click('Save draft')
  await screen.findByText(/Local work kept/)
  const definition = {
    ...http.mock.calls[1][0].data,
    definitionId: 'one',
    tenantId: 't',
    createdBy: 'member',
    versionNumber: 1,
    optimisticVersion: 1,
    status: 'DRAFT',
  }
  expect(definition.nodes).toHaveLength(8)
  expect(definition.edges).toHaveLength(7)
  expect(
    definition.nodes.find((n: { nodeId: string }) => n.nodeId === 'draft')
      .configValues.bindings.mark.key,
  ).toBe('evidence')
  expect((screen.getByText('Save draft') as HTMLButtonElement).disabled).toBe(
    true,
  )
  http
    .mockResolvedValueOnce({ data: [definition] })
    .mockResolvedValueOnce({ data: { tenantId: 't', actorId: 'member' } })
    .mockResolvedValueOnce({
      data: { definition, editableProfile: true, planDigest: 'abc' },
    })
    .mockResolvedValueOnce({ data: { revision: 0, positions: {} } })
  click('Reconcile')
  await screen.findByText(/Opened v1/)
  expect(http.mock.calls.filter(([arg]) => arg.method === 'POST')).toHaveLength(
    1,
  )
})
it('retains the acknowledgement on refresh failure and the local losing edit on conflict', async () => {
  await setup()
  http
    .mockImplementationOnce(({ data }) =>
      Promise.resolve({
        data: {
          ...data,
          definitionId: 'one',
          versionNumber: 1,
          optimisticVersion: 4,
          status: 'DRAFT',
        },
      }),
    )
    .mockRejectedValueOnce(Error('refresh'))
  click('Save draft')
  await screen.findByText(/Local work kept/)
  expect(screen.getByText(/token 4/)).toBeTruthy()
  fireEvent.change(screen.getByLabelText('Workflow name'), {
    target: { value: 'Losing edit' },
  })
  http.mockRejectedValueOnce({
    response: { status: 409, data: { detail: 'Stale token' } },
  })
  click('Save draft')
  await waitFor(() =>
    expect(
      screen.getByRole('status', { name: 'Editor' }).textContent,
    ).toContain('Stale token'),
  )
  expect(screen.getByDisplayValue('Losing edit')).toBeTruthy()
  expect(http.mock.calls[3][0].data.optimisticVersion).toBe(4)
})
const received = {
  projectId: 'p',
  definitionId: 'template',
  versionNumber: 1,
  name: 'Installed',
  status: 'DRAFT',
  nodes: [],
  edges: [],
  parameters: [],
}
async function readHistory() {
  const instance = {
    instanceId: 'mine',
    generation: 2,
    definitionId: 'template',
    file: { pin: { assetId: 'source', version: 2 } },
    font: { family: 'Private' },
  }
  http.mockImplementation(async ({ url }) => ({
    data: url.endsWith('/template/1')
      ? { definition: received, editableProfile: true }
      : url.endsWith('/layout')
        ? { revision: 0, positions: {} }
        : url.endsWith('/mine/2')
          ? { instance, draft: received }
          : [],
  }))
  render(<Composer tenant="t" project="p" workspace="w" />)
  await screen.findByText(/No workflows yet/)
  click('Portable templates & instances')
  http
    .mockResolvedValueOnce({ data: [] })
    .mockResolvedValueOnce({ data: [instance] })
  click('Refresh library')
  await screen.findByText('Library refreshed')
  let reply!: () => void
  http.mockImplementationOnce(
    () =>
      new Promise((resolve) => {
        reply = () => resolve({ data: { instance, draft: received } })
      }),
  )
  click('Read my installation receipt')
  return reply
}
const localName = () =>
  screen.getByLabelText('Workflow name') as HTMLInputElement
const typeName = (value: string) =>
  fireEvent.change(localName(), { target: { value } })
it('keeps edits and Undo when an earlier installation receipt arrives', async () => {
  const reply = await readHistory()
  typeName('Unsaved')
  reply()
  await screen.findByText(/Recovered draft/)
  expect(localName().value).toBe('Unsaved')
  expect(http.mock.calls.some(([a]) => a.url.includes('template/1'))).toBe(
    false,
  )
  expect(http.mock.calls.every(([a]) => a.method === 'GET')).toBe(true)
  click('Undo local edit')
  expect(localName().value).toBe('')
})
it.each(['definition', 'layout'])(
  'invalidates an explicit receipt open through the delayed %s even after Undo',
  async (slow) => {
    const reply = await readHistory()
    reply()
    await screen.findByText(/Recovered draft/)
    let finish!: () => void
    const target = { definition: received, editableProfile: true }
    const canvas = { revision: 0, positions: {} }
    http.mockImplementation(({ url }) => {
      const layout = url.endsWith('/layout')
      const data = layout ? canvas : target
      return layout === (slow === 'layout')
        ? new Promise((resolve) => {
            finish = () => resolve({ data })
          })
        : Promise.resolve({ data })
    })
    click('Open recovered version')
    typeName('New')
    click('Undo local edit')
    await act(async () => finish())
    expect(localName().value).toBe('')
    expect(screen.getByText('Open recovered version')).toBeTruthy()
  },
)
it('does not forget the receipt on decline or permission loss', async () => {
  const reply = await readHistory()
  reply()
  await screen.findByText(/Recovered draft/)
  typeName('Local')
  const confirm = vi
    .spyOn(window, 'confirm')
    .mockReturnValueOnce(false)
    .mockReturnValueOnce(true)
  try {
    const n = http.mock.calls.length
    click('Open recovered version')
    expect(http.mock.calls).toHaveLength(n)
    http.mockRejectedValueOnce({ response: { status: 403 } })
    click('Open recovered version')
    await screen.findByText(/Access denied/)
    expect(localName().value).toBe('Local')
    expect(screen.getByText('Open recovered version')).toBeTruthy()
    expect(confirm).toHaveBeenCalledTimes(2)
  } finally {
    confirm.mockRestore()
  }
})

it('builds distinct live input roles and restores their keys on redo', async () => {
  http.mockResolvedValueOnce({ data: [] })
  render(<Composer tenant="t" project="p" workspace="w" />)
  await screen.findByText(/No workflows yet/)
  http.mockResolvedValueOnce({
    data: {
      schema: 'creative.v2',
      maximumNodes: 30,
      actions: [
        {
          kind: 'READ_MARK',
          label: 'Observe',
          inputs: [{ name: 'source', type: 'SourceMark', source: 'INPUT' }],
          output: 'Evidence',
          maximum: 10,
        },
        {
          kind: 'RETURN_MARK',
          label: 'Display',
          inputs: [{ name: 'evidence', type: 'Evidence', source: 'RESULT' }],
          output: 'Observation',
          maximum: 10,
        },
      ],
    },
  })
  click('New composition')
  await screen.findByText('+ Observe')
  fireEvent.change(screen.getByLabelText('Workflow name'), {
    target: { value: 'Distinct' },
  })
  click('+ Observe')
  click('+ Display')
  click('+ Observe')
  click('+ Display')
  const choose = screen.getByLabelText(
    'Evidence for step 4',
  ) as HTMLSelectElement
  const source = choose.options[2].value
  fireEvent.change(choose, { target: { value: source } })
  click('Undo local edit')
  expect(choose.value).toBe('')
  click('Redo local edit')
  expect(choose.value).toBe(source)
  http.mockRejectedValueOnce(Error('No connection'))
  click('Save draft')
  await waitFor(() => expect(http.mock.calls.length).toEqual(3))
  const body = http.mock.calls[2][0].data
  expect(body.nodes.length).toBe(5)
  expect(body.nodes[4].configValues.bindings.evidence.key).toBe(
    body.nodes[3].nodeId,
  )
  expect(
    body.parameters.map((x: { parameterId: string }) => x.parameterId),
  ).toEqual([
    body.nodes[1].configValues.bindings.source.key,
    body.nodes[3].configValues.bindings.source.key,
  ])
  expect(body.parameters[0].parameterId).not.toEqual(
    body.parameters[1].parameterId,
  )
})

it('retains edits when a peer changes the draft between reconciliation reads', async () => {
  await setup()
  http.mockRejectedValueOnce(Error('reply lost'))
  click('Save draft')
  await screen.findByText(/Local work kept/)
  const saved = {
    ...http.mock.calls[1][0].data,
    projectId: 'p',
    definitionId: 'one',
    tenantId: 't',
    createdBy: 'member',
    versionNumber: 1,
    optimisticVersion: 1,
    status: 'DRAFT',
  }
  const other = { ...saved, name: 'Another editor', optimisticVersion: 2 }
  http
    .mockResolvedValueOnce({ data: [saved] })
    .mockResolvedValueOnce({ data: { tenantId: 't', actorId: 'member' } })
    .mockResolvedValueOnce({
      data: { definition: other, editableProfile: true, planDigest: '' },
    })
    .mockResolvedValueOnce({ data: { revision: 0, positions: {} } })
  click('Reconcile')
  await screen.findByText(/Competing save/)
  expect(screen.getByDisplayValue('Draft')).toBeTruthy()
  expect(http.mock.calls.filter(([arg]) => arg.method === 'POST')).toHaveLength(
    1,
  )
})

async function lostCreation(): Promise<Definition> {
  await setup()
  fireEvent.click(document.getElementById('wf-flow')!)
  click('→')
  http.mockRejectedValueOnce(Error('reply lost'))
  click('Save draft')
  await screen.findByText(/Local work kept/)
  return {
    ...http.mock.calls[1][0].data,
    tenantId: 't',
    createdBy: 'member',
    definitionId: 'one',
    versionNumber: 1,
    optimisticVersion: 1,
    status: 'DRAFT',
    trigger: {
      triggerType: 'MANUAL',
      referenceId: null,
      referenceVersion: null,
    },
  }
}

const enabled = (label: string) => !screen.getByText(label).matches(':disabled')
const identity = { data: { tenantId: 't', actorId: 'member' } }
it('recovers only a unique own draft and saves moved coordinates explicitly, once', async () => {
  const saved = await lostCreation()
  const submitted: Graph = saved
  const definition = { ...saved, edges: [...submitted.edges].reverse() }
  expect(sameContent(submitted, definition)).toBe(true)
  expect(
    sameContent(submitted, {
      ...definition,
      edges: definition.edges.map((e, i) =>
        i === 0 ? { ...e, sortOrder: e.sortOrder + 1 } : e,
      ),
    }),
  ).toBe(false)
  expect(
    sameContent(submitted, {
      ...definition,
      nodes: [...submitted.nodes].reverse(),
    }),
  ).toBe(false)
  for (const rows of [
    [],
    [definition, { ...definition, definitionId: 'two' }],
  ]) {
    http.mockResolvedValueOnce({ data: rows })
    click('Reconcile')
    await screen.findByText(/No matching|Ambiguous/)
    expect(enabled('Save draft')).toBe(false)
    expect(enabled('Save layout')).toBe(false)
  }
  http
    .mockResolvedValueOnce({ data: [definition] })
    .mockResolvedValueOnce({ data: { tenantId: 't', actorId: 'other' } })
  click('Reconcile')
  await screen.findByText(/Competing save/)
  expect(screen.getByText('New draft')).toBeTruthy()
  const snap = { data: { definition, editableProfile: true } }
  const zero = { data: { revision: 0, positions: {} } }
  http
    .mockResolvedValueOnce({ data: [definition] })
    .mockResolvedValueOnce(identity)
    .mockResolvedValueOnce(snap)
    .mockResolvedValueOnce(zero)
  click('Reconcile')
  await screen.findByText(/Opened v1/)
  expect(enabled('Save layout')).toBe(true)
  expect(screen.getByText('Unsaved local layout')).toBeTruthy()
  const positions = { flow: { x: 40, y: 25 } }
  http.mockRejectedValueOnce(Error('layout reply lost'))
  click('Save layout')
  await screen.findByText(/Local work kept/)
  expect(enabled('Save layout')).toBe(false)
  http
    .mockResolvedValueOnce({ data: [definition] })
    .mockResolvedValueOnce({ data: definition })
    .mockResolvedValueOnce(snap)
    .mockResolvedValueOnce({ data: { revision: 1, positions } })
  click('Reconcile')
  await screen.findByText(/Opened v1/)
  expect(screen.queryByText('Unsaved local layout')).toBeNull()
  expect(http.mock.calls.filter(([arg]) => arg.method === 'POST')).toHaveLength(
    1,
  )
  expect(
    http.mock.calls
      .filter(([arg]) => arg.method === 'PUT')
      .map(([arg]) => arg.data),
  ).toEqual([{ revision: 0, positions }])
})

it('expires a delayed reconciliation across edit and Undo and refuses to overwrite peer positions', async () => {
  const definition = await lostCreation()
  let complete!: (data: unknown) => void
  http.mockReturnValueOnce(
    new Promise((resolve) => {
      complete = resolve
    }),
  )
  click('Reconcile')
  fireEvent.change(screen.getByLabelText('Workflow name'), {
    target: { value: 'new edit' },
  })
  click('Undo local edit')
  await act(async () => complete({ data: [definition] }))
  expect(screen.getByText('New draft')).toBeTruthy()
  expect(enabled('Redo local edit')).toBe(true)
  http
    .mockResolvedValueOnce({ data: [definition] })
    .mockResolvedValueOnce(identity)
    .mockResolvedValueOnce({ data: { definition, editableProfile: true } })
    .mockResolvedValueOnce({
      data: { revision: 1, positions: { flow: { x: 60, y: 25 } } },
    })
  click('Reconcile')
  await screen.findByText(/Layout conflict/)
  expect(enabled('Save layout')).toBe(false)
  expect(enabled('Redo local edit')).toBe(true)
  expect(http.mock.calls.some(([arg]) => arg.method === 'PUT')).toBe(false)
})

it.each([
  ['back to the previous position', '←', 40, true],
  ['another move', '→', 80, true],
  ['no further edit', '', 60, false],
  ['no commit', '←', 40, false],
  ['competing revision', '←', 40, false],
] as const)('reconciles a lost layout reply with %s', async (mode, move, x, dirty) => {
  const definition = await lostCreation()
  const snap = { data: { definition, editableProfile: true } }
  const layout = (revision: number, left: number) => ({
    revision, positions: { flow: { x: left, y: 25 } },
  })
  http
    .mockResolvedValueOnce({ data: [definition] })
    .mockResolvedValueOnce(identity)
    .mockResolvedValueOnce(snap)
    .mockResolvedValueOnce({ data: { revision: 0, positions: {} } })
  click('Reconcile')
  await screen.findByText(/Opened v1/)
  http.mockResolvedValueOnce({ data: layout(1, 40) })
  click('Save layout')
  await screen.findByText(/Layout saved/)
  click('→')
  http.mockRejectedValueOnce(Error('no reply'))
  click('Save layout')
  await screen.findByText(/Local work kept/)
  if (move) click(move)
  const confirm = vi.spyOn(window, 'confirm').mockReturnValue(false)
  click('Discard and reload')
  click('Duplicate')
  expect(confirm).toHaveBeenCalledTimes(2)
  confirm.mockRestore()
  const conflict = mode === 'competing revision'
  const stored = mode === 'no commit' ? layout(1, 40) : layout(conflict ? 3 : 2, 60)
  for (let i = 0; i < 2; i++) {
    http
      .mockResolvedValueOnce({ data: [definition] })
      .mockResolvedValueOnce({ data: definition })
      .mockResolvedValueOnce(snap)
      .mockResolvedValueOnce({ data: stored })
    click('Reconcile')
    await screen.findByText(conflict ? /Layout conflict/ : /Opened v1/)
    expect(enabled('Save layout')).toBe(dirty)
    expect(document.querySelector<HTMLElement>('.wf-node')?.style.left).toBe(x + 'px')
  }
  const writes = () => http.mock.calls.filter(([arg]) => arg.method === 'PUT').map(([arg]) => arg.data)
  expect(writes()).toEqual([layout(0, 40), layout(1, 60)])
  if (dirty) {
    http.mockResolvedValueOnce({ data: layout(3, x) })
    click('Save layout')
    await screen.findByText(/Layout saved/)
    expect(writes()).toEqual([layout(0, 40), layout(1, 60), layout(2, x)])
    expect(enabled('Save layout')).toBe(false)
  }
})
