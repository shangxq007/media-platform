import { BriefStudio } from './BriefStudio'
import {
  act,
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
} from '@testing-library/react'
import { afterEach, it, expect, vi } from 'vitest'
import { Process } from './Process'
import { Packages } from './Packages'
import type { Snapshot } from './graph'
const request = vi.hoisted(() => vi.fn())
vi.mock('./graph', async (original) => ({
  ...(await original<typeof import('./graph')>()),
  request,
}))
afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
  request.mockReset()
})
const scope = { tenant: 't', project: 'p', workspace: 'w' }
const click = (s: string) => fireEvent.click(screen.getByText(s))
const change = (s: string, value: string) =>
  fireEvent.change(screen.getByLabelText(s), { target: { value } })
const view = (v: number, id = 'flow', project = 'p') => (
  <Process
    scope={{ ...scope, project }}
    snapshot={
      v
        ? ({
            definition: {
              definitionId: id,
              versionNumber: v,
              status: 'PUBLISHED',
              parameters: [],
            },
            editableProfile: true,
            planDigest: 'plan' + v,
          } as unknown as Snapshot)
        : undefined
    }
  />
)
const impact = { boundDigest: 'digest', decision: 'INTEREST', steps: {} }
async function prepare(reply: () => Promise<typeof impact>) {
  request.mockImplementation(async (url: string) =>
    url.endsWith('/options')
      ? {
          context: {
            targets: [{ placement: { clipId: 'c' } }],
            recipes: [{ recipeId: 'r', version: 1, name: 'recipe' }],
          },
          marks: [{ pin: { assetId: 'm' }, mark: { label: 'test' } }],
          shots: [],
        }
      : url.endsWith('/impact')
        ? reply()
        : [],
  )
  const ui = render(view(1))
  click('Bind inputs')
  await screen.findByText('Bind project inputs')
  change('Mark', 'm')
  change('Placement', 'c')
  change('Animation recipe', 'r/1')
  click('Preview impact')
  return ui
}
it('keeps layout-only previews and drops them on another definition', async () => {
  const ui = await prepare(async () => impact)
  await screen.findByText('Start workflow')
  ui.rerender(view(1))
  expect(screen.getByText('Start workflow')).toBeTruthy()
  ui.rerender(view(1, 'another'))
  expect(screen.queryByText('Start workflow')).toBeNull()
})
it.each(['round trip', 'draft', 'project'])(
  'ignores delayed impact during %s',
  async (mode) => {
    let resolve!: (v: typeof impact) => void
    const ui = await prepare(
      () =>
        new Promise((r) => {
          resolve = r
        }),
    )
    ui.rerender(
      mode === 'project'
        ? view(1, 'flow', 'other')
        : view(mode === 'draft' ? 0 : 2),
    )
    ui.rerender(view(1))
    await act(async () => resolve(impact))
    expect(screen.queryByText('Start workflow')).toBeNull()
  },
)
it('refuses a changed impact at submission', async () => {
  let n = 0
  await prepare(async () => ({ ...impact, boundDigest: String(n++) }))
  await screen.findByText('Start workflow')
  click('Start workflow')
  await waitFor(() => expect(screen.queryByText('Start workflow')).toBeNull())
  expect(
    request.mock.calls.filter(([u, m]) => u.endsWith('/runs') && m === 'POST'),
  ).toHaveLength(0)
})
it.each(['Approve preparation', 'Reject'])(
  'retains the release after a lost %s',
  async (action) => {
    const run = {
      id: 'run',
      steps: [],
      status: 'RUNNING',
      workflowPlanDigest: 'digest',
    }
    request.mockImplementation(async (url: string) => {
      if (url.endsWith('control')) throw Error('Lost')
      if (url.endsWith('runs')) return ['run']
      return {
        handoff: { run, pending: ['gate'] },
        snapshot: { definition: { name: 'name', nodes: [], edges: [] } },
        intent: { mark: { version: 1 } },
      }
    })
    render(view(0))
    await screen.findByText('run')
    change('Run history', 'run')
    fireEvent.click(await screen.findByText(action))
    await screen.findByText('Lost')
    click(
      screen.queryByText('Retry same decision')
        ? 'Retry same decision'
        : action,
    )
    const releases = () =>
      request.mock.calls.filter(([u]) => u.endsWith('/control'))
    await waitFor(() => expect(releases()).toHaveLength(2))
    expect(releases()[1][2]).toEqual(releases()[0][2])
  },
)
async function choose() {
  vi.stubGlobal(
    'FontFace',
    class {
      async load() {
        return { status: 'loaded' }
      }
    },
  )
  const font = new File(['font'], 'local.ttf')
  const file = new File(['{}'], 'test.json')
  request.mockImplementation(async (url: string) => {
    if (url.endsWith('/inspect'))
      return {
        manifest: { digest: 'package' },
        recipeAvailable: true,
        missing: [],
      }
    if (url.endsWith('/install')) throw Error('Lost')
    return []
  })
  render(<Packages scope={scope} opened={() => {}} />)
  click('Portable templates & instances')
  change('Source project ID', 'a')
  const inspect = async () => {
    fireEvent.change(screen.getByLabelText('Template file'), {
      target: { files: [file] },
    })
    await screen.findByText('File loaded locally')
    click('Inspect dependencies')
    await screen.findByLabelText('Local replacement title font')
    fireEvent.click(screen.getByLabelText(/I have font rights/))
    fireEvent.click(screen.getByLabelText(/Local only/))
  }
  await inspect()
  fireEvent.change(screen.getByLabelText('Local replacement title font'), {
    target: { files: [font] },
  })
  return inspect
}
it('requires visible local font after replacement and renewed consent', async () => {
  const inspect = await choose()
  await inspect()
  expect(
    (screen.getByText('Install private draft') as HTMLButtonElement).disabled,
  ).toBe(true)
})
it('retains one installation identity across transport retries', async () => {
  await choose()
  click('Install private draft')
  await screen.findByText(/Lost ·/)
  click(
    screen.queryByText('Retry same installation')
      ? 'Retry same installation'
      : 'Install private draft',
  )
  const installs = () =>
    request.mock.calls.filter(([u]) => u.endsWith('/install'))
  await waitFor(() => expect(installs()).toHaveLength(2))
  expect(JSON.parse(installs()[1][2]).instanceId).toBe(
    JSON.parse(installs()[0][2]).instanceId,
  )
})

it('sends only declared evidence pins and expires an A to B to A preview', async () => {
  const pin = (assetId: string) => ({
    assetId,
    version: 2,
    contentDigest: 'c',
  })
  let finish!: () => void
  const reply = new Promise<typeof impact>((resolve) => {
    finish = () => resolve(impact)
  })
  request.mockImplementation(async (url: string) =>
    url.endsWith('/evidence')
      ? ['a', 'b'].map((id) => ({ pin: pin(id), mark: { label: id } }))
      : url.endsWith('/impact')
        ? reply
        : [],
  )
  render(
    <Process
      scope={scope}
      snapshot={
        {
          definition: {
            definitionId: 'mine',
            versionNumber: 3,
            status: 'PUBLISHED',
            parameters: [
              {
                schemaRef: 'creative.v2',
                parameterId: 'key',
                type: 'SourceMark',
                name: 'Independent',
              },
            ],
          },
          editableProfile: true,
          planDigest: 'hash',
        } as unknown as Snapshot
      }
    />,
  )
  click('Bind inputs')
  const role = 'Source 1 · Independent'
  await screen.findByLabelText(role)
  change(role, 'a/2/c')
  click('Preview impact')
  await waitFor(() =>
    expect(
      request.mock.calls.find(([u]) => u.endsWith('/impact')),
    ).toBeDefined(),
  )
  const body = request.mock.calls.find(([u]) => u.endsWith('/impact'))![2]
  expect(body.sources).toEqual({ key: pin('a') })
  for (const field of [
    'mark',
    'recipe',
    'shot',
    'revisionId',
    'title',
    'clipId',
    'contentHash',
  ])
    expect(body).not.toHaveProperty(field)
  change(role, 'b/2/c')
  change(role, 'a/2/c')
  await act(async () => finish())
  expect(screen.queryByText('Start workflow')).toBeNull()
})

it.each(['success', 'error'])(
  'ignores late history %s after refresh',
  async (mode) => {
    let release!: () => void
    request
      .mockImplementationOnce(
        () =>
          new Promise((resolve, reject) => {
            release = () =>
              mode === 'success' ? resolve(['old']) : reject(Error('old'))
          }),
      )
      .mockResolvedValueOnce(['new'])
    render(view(0))
    click('Refresh history')
    await screen.findByText('Updated history')
    await act(async () => release())
    expect(screen.getByText('Updated history')).toBeTruthy()
    expect(screen.getByText('new')).toBeTruthy()
    expect(screen.queryByText('old')).toBeNull()
  },
)

it('requires a fresh personal review after a draft edit and undo', async () => {
  let release!: () => void
  const old = {}
  request
    .mockResolvedValueOnce(['run'])
    .mockResolvedValueOnce({
      handoff: {
        run: { id: 'run', status: 'SUCCEEDED', steps: [] },
        pending: [],
      },
      intent: { sources: {} },
      snapshot: { definition: { nodes: [], parameters: [], edges: [] } },
      transfer: { proposalId: 'p', version: 1 },
    })
    .mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          release = () => resolve({ reviewDigest: 'old' })
        }),
    )
    .mockResolvedValueOnce({ reviewDigest: 'fresh' })
  const editor = (draft: object) => <Process scope={scope} draft={draft} />
  const { rerender } = render(editor(old))
  await screen.findByText('run')
  change('Run history', 'run')
  await screen.findByText('Preview as me')
  click('Preview as me')
  rerender(editor({}))
  rerender(editor(old))
  await act(async () => release())
  expect(screen.queryByText('Confirm timeline change')).toBeNull()
  click('Preview as me')
  await screen.findByText('Confirm timeline change')
  rerender(editor({}))
  expect(screen.queryByText('Confirm timeline change')).toBeNull()
})

vi.mock('../articles/ArticleStudio', () => ({ Picture: () => null }))
vi.mock('../../api/articles', async (original) => ({
  ...await original<typeof import('../../api/articles')>(),
  articleApi: () => ({ search: async () => ({ matches: [] }) }),
}))

it('retains the newer comparison pin while editing a refresh on an open brief', async () => {
  const key = 'harbour'
  const image = { artifactId: 'photo', digest: 'abc', labelVersion: 1 }
  const current = { ...image, labelVersion: 0 }
  const draft = { title: 'News', lines: ['Original'] }
  const pin = { assetId: key, version: 1 }
  const assignment = { key, image, facts: [], publication: pin, source: pin }
  const accepted = {
    choice: { operation: 'saved', selection: { draft }, verdict: 'ACCEPT' },
    article: { revision: pin },
  }
  const overview = {
    run: { assignment, brief: pin },
    status: 'SUCCEEDED',
    articles: [accepted],
    boards: [],
    currentImage: image,
    acceptedImage: image,
    currentLabels: 1,
    originalAvailable: 1,
    acceptedAvailable: 1,
  }
  request.mockImplementation(async (url, _method, body) => {
    if (url.endsWith('/briefs')) return [{ pin, title: 'News' }]
    if (url.endsWith('/' + key)) return overview
    if (url.includes('/review/')) return { actor: 'author' }
    if (url.endsWith('/preview'))
      return {
        image: current,
        availableLabels: 1,
        target: body.refreshFrom ? image : current,
        original: draft,
        edited: body.draft ?? draft,
        stage: {},
        accepted: draft,
        head: 2,
        acceptedVersion: 1,
      }
    return []
  })
  render(<BriefStudio scope={scope} />)
  click('One brief · illustrated article & storyboard')
  fireEvent.click(await screen.findByText('Load project library'))
  fireEvent.click(await screen.findByText(/Reopen News/))
  fireEvent.click(await screen.findByText('Prepare new article attempt'))
  const label = 'Refresh article labels to v1 only'
  fireEvent.click(await screen.findByLabelText(label))
  change('Paragraph 1', 'Edited')
  expect(screen.queryByText('Adopt article')).toBeNull()
  expect((screen.getByLabelText(label) as HTMLInputElement).checked).toBe(true)
  expect(
    screen.getByText(/Keep photo · abc · labels v0 · available v1/),
  ).toBeTruthy()
  request.mockClear()
  click('Review changes')
  await screen.findByText('Adopt article')
  expect(request).toHaveBeenCalledTimes(1)
  expect(request).toHaveBeenCalledWith(
    expect.stringMatching(/\/preview$/),
    'POST',
    expect.objectContaining({
      refreshFrom: current,
      draft: { ...draft, lines: ['Edited'], refreshLabels: 1 },
    }),
  )
})

import * as revisions from '../../contracts/revision.generated'

it('preserves unassigned occurrences and validates confirmation bindings at the wire boundary', () => {
  const card = crypto.randomUUID()
  const item = {card, action:'未分配镜头',notes:'保留文本',takes:[]}
  expect(revisions.ShotNote.parse({...item,shot:null}).card).toEqual(card)
  expect(revisions.ShotNote.safeParse(item).success).toBe(false)
  expect(revisions.ShotNote.safeParse({...item,card:'1'}).success).toBe(false)
  const expected = {assetId:crypto.randomUUID(),version:2,contentDigest:'a'.repeat(64)}
  const intent = {domain:'BOARD',expected,sequence:0,action:'RESTORE',source:{...expected,version:1}}
  expect(revisions.decideRevision.body.safeParse({intent}).success).toBe(false)
  expect(revisions.decideRevision.body.parse({intent,binding:'c'.repeat(64)}).intent.source?.version).toEqual(1)
  expect(revisions.revisionReceipt.errors[404].parse({code:'HTTP_404',status:404}).status).toEqual(404)
})

import { creativeRevisions, failureStatus } from '../../api/creative-revisions'
import { versionlessApi } from '../../api/app/versionless-api'
it('retains HTTP status after validation of revision refusal', async () => {
  const transport = vi.spyOn(versionlessApi, 'request')
  const {tenantId,projectId,operation}=revisions
  const desk=creativeRevisions(tenantId.parse('t'),projectId.parse('p'))
  try {
    for(const status of [403,404,409]){
      transport.mockRejectedValueOnce({response:{status,data:{status,code:'HTTP_'+status}}})
      expect(await desk.lookup(operation.parse(crypto.randomUUID())).catch(failureStatus)).toBe(status)
    }
  } finally {transport.mockRestore()}
})

it('rejects incompatible domains before preview and confirmation', () => {
  const pin = {assetId:crypto.randomUUID(),version:1,contentDigest:'a'.repeat(64)}
  const labels = {domain:'ARTICLE',expected:pin,sequence:0,action:'LABELS',labels:1}
  const connect = {domain:'BOARD',expected:pin,sequence:0,action:'CONNECT',
    connection:{article:pin,paragraph:0,card:crypto.randomUUID(),resolution:'REPLACE'}}
  for (const valid of [labels,connect]) expect(revisions.previewDecision.body.parse(valid)).toEqual(valid)
  for (const intent of [{},{...labels,domain:'BOARD'},{...connect,domain:'ARTICLE'},{...connect,expected:undefined}]) {
    expect(revisions.previewDecision.body.safeParse(intent).success).toBe(false)
    expect(revisions.decideRevision.body.safeParse({intent,binding:'c'.repeat(64)}).success).toBe(false)
  }
})

import { RevisionPanel } from '../RevisionPanel'
it('keeps an orphaned key on a receipt miss and preserves new draft work through explicit resolution', async () => {
  const id = crypto.randomUUID(), key = crypto.randomUUID()
  const storage = JSON.stringify(['revision.v1','t','p','author','ARTICLE',id])
  sessionStorage.setItem(storage,key)
  const pin = {assetId:id,version:1,contentDigest:'a'.repeat(64)}
  const view = {actor:'author',domain:'ARTICLE',commonBase:pin,decisions:[],latestLabels:1,availableLabels:[],
    history:[{pin,title:'Morning',paragraphs:['Water'],shots:[],labels:[],fields:[],
      image:{artifactId:'photo',digest:'a'.repeat(64),labelVersion:1}}]}
  const transport = vi.spyOn(versionlessApi,'request')
    .mockResolvedValueOnce({data:view})
    .mockRejectedValueOnce({response:{status:404,data:{status:404,code:'HTTP_404'}}})
    .mockResolvedValueOnce({data:{closed:true,receipt:null}})
    .mockResolvedValueOnce({data:view})
  try {
    render(<RevisionPanel tenant="t" project="p" target={{domain:'ARTICLE',id}}/>)
    click('图文版本与候选')
    click('读取图文历史')
    fireEvent.click(await screen.findByText('核对原始回执'))
    await screen.findByText(/结果仍未知/)
    expect(sessionStorage.getItem(storage)).toBe(key)
    change('候选正文','Later draft')
    click('核对并结束待定操作')
    await waitFor(() => expect(transport).toHaveBeenCalledTimes(4))
    expect(transport.mock.calls[2][0]).toMatchObject({method:'post',url:expect.stringContaining(key+'/resolve')})
    expect(sessionStorage.getItem(storage)).toBeNull()
    expect(screen.getByDisplayValue('Later draft')).toBeTruthy()
    await screen.findByText(/上次操作已结束，未保存/)
    transport.mockRejectedValueOnce({response:{status:403,data:{status:403,code:'HTTP_403'}}})
    click('读取图文历史')
    await screen.findByText(/读取权限已失效/)
    expect(screen.queryByText(/已确认保存/)).toBeNull()
    expect(screen.queryByDisplayValue('Later draft')).toBeNull()
    expect(transport).toHaveBeenCalledTimes(5)
  } finally {
    transport.mockRestore()
    sessionStorage.removeItem(storage)
  }
})

it('accepts both project refusal and platform permission denial without treating a proxy failure as either', () => {
  const forbidden = revisions.decideRevision.errors[403]
  const denied = {status:403,errorCode:'SECURITY-403-001',title:'Forbidden',detail:'Write denied',
    instance:'/api/tenants/t/projects/p/revisions/preview',type:'https://example.com/problems/SECURITY-403-001',
    timestamp:'2026-12-17T22:00:00+08:00',traceId:'trace'}
  expect(forbidden.parse(denied)).toEqual(denied)
  expect(forbidden.parse({status:403,code:'HTTP_403'}).status).toBe(403)
  expect(forbidden.safeParse({...denied,status:503}).success).toBe(false)
  expect(forbidden.safeParse('Proxy error').success).toBe(false)
})

it('requires proof of closure or a committed receipt and checks opaque timeline ids', () => {
  const resolution = revisions.resolveRevision.success
  for (const malformed of [{closed:false,receipt:null},{closed:true},{closed:'true',receipt:null},{closed:false,receipt:{}}])
    expect(resolution.safeParse(malformed).success).toBe(false)
  for (const revision of [undefined,'',' ','\t','　']) {
    const pin = {revision,digest:'test'}
    expect(revisions.rejectedSnapshot.params.safeParse({...pin,tenant:'t',project:'p'}).success).toBe(false)
    expect(revisions.rejectSnapshot.body.safeParse(pin).success).toBe(false)
  }
  const pin = {revision:' opaque ',digest:'test'}
  expect(revisions.rejectSnapshot.body.parse(pin)).toEqual(pin)
})

it('uses code points for both candidate fields without trimming or normalizing', () => {
  for (const shape of [revisions.ParagraphEdit.shape,revisions.OccurrenceEdit.shape]) {
    for (const [field,limit] of [[shape.name,80],[shape.text,4000]] as const) {
      for (const count of [41,limit-1,limit]) {
        const value = '图e\u0301' + '🌱'.repeat(count-3)
        expect(field.parse(value)).toBe(value)
      }
      expect(field.safeParse('🌱'.repeat(limit+1)).success).toBe(false)
      expect(field.safeParse('\t　').success).toBe(false)
    }
  }
})
