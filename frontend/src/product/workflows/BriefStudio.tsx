import { RevisionPanel } from '../RevisionPanel'
import { Picture } from '../articles/ArticleStudio'
import { useState, useEffect, useRef } from 'react'
import {
  articleApi,
  type Pin,
  type Source,
  type Entry,
} from '../../api/articles'
import type { PromptTemplate } from '../../types'
import { node, ordered } from './Composition'
import {
  publishedReference,
  paths,
  request,
  type Definition,
  type Scope,
  type Snapshot,
} from './graph'

type Output = 'ARTICLE' | 'BOARD'
type Stage = {
  name: string
  templateId: string
  version: string
  style: string
}
type Publication = {
  pin: Pin
  template: {
    article: Stage
    board: Stage
    definitionId: string
    version: number
  }
}
type Draft = {
  title: string
  lines: string[]
  refreshLabels?: number | null
  styleOverride: string | null
}
type Selection = {
  output: Output
  prior: number
  key: string
  draft: Draft
  reset?: boolean
  refreshFrom?: ImageUse | null
  head?: number
}
type Decision = {
  choice: {
    operation: string
    selection: Selection
    verdict: string
    digest: string
  }
  actor: string
  article?: { revision: Pin }
  board?: { boardId: string; version: number; contentDigest: string }
}
type Choice = Decision['choice']
type Recovery = { actor: string; choice?: Choice; receipt?: Decision }
type Proposal = {
  availableLabels: number
  head: number
  acceptedVersion: number
  accepted: Draft
  image: Run['assignment']['image']
  target: Run['assignment']['image']
  original: Draft
  edited: Draft
  stage: Stage
  resolved: string
  digest: string
}
type Run = {
  runId: string
  brief: Pin
  assignment: {
    key: string
    title: string
    facts: string[]
    publication: Pin
    image: { artifactId: string; digest: string; labelVersion: number }
    source: Pin
  }
}
type View = {
  run: Run
  status: string
  articles: Decision[]
  boards: Decision[]
  acceptedLabels: number
  acceptedImage: ImageUse
  currentImage: ImageUse
  originalAvailable: number
  acceptedAvailable: number
  videoAdvanced: boolean
  currentLabels: number
  sourceAdvanced: boolean
}
type Mark = {
  pin: Pin
  mark: { decision: string; label: string; start: string; end: string }
}
const initial = (name: string, style: string): Stage => ({
  name,
  style,
  templateId: '',
  version: '',
})

export function briefGraph(title: string, article: string, board: string) {
  const g = ordered()
  const root = g.nodes[0],
    source = node('READ_MARK', 'Ordered facts')
  source.configValues.bindings = {
    source: { source: 'INPUT', key: 'briefSource' },
  }
  const steps = [
    source,
    ...[article, board].map((name) => {
      const out = node('RETURN_MARK', name)
      out.configValues.bindings = {
        evidence: { source: 'RESULT' as const, key: source.nodeId },
      }
      return out
    }),
  ]
  return {
    ...g,
    name: title,
    nodes: [root, ...steps],
    parameters: [
      {
        parameterId: 'briefSource',
        name: source.name,
        type: 'SourceMark',
        schemaRef: 'creative.v2',
        required: true,
        defaultValueRef: null,
      },
    ],
    edges: steps.map((step, sortOrder) => ({
      sourceNodeId: root.nodeId,
      targetNodeId: step.nodeId,
      sortOrder,
      conditionRef: '',
      edgeId: 'edge-' + step.nodeId,
    })),
  }
}

function StageFields({
  label,
  stage,
  change,
  templates,
}: {
  label: string
  stage: Stage
  change: (s: Stage) => void
  templates: PromptTemplate[]
}) {
  return (
    <fieldset>
      <legend>{label}</legend>
      <label>
        Output name
        <input
          value={stage.name}
          onChange={(e) => change({ ...stage, name: e.target.value })}
        />
      </label>
      <label>
        Stage prompt
        <select
          value={stage.templateId}
          onChange={(e) =>
            change({
              ...stage,
              templateId: e.target.value,
              version:
                templates.find((t) => t.templateId === e.target.value)
                  ?.currentPromptVersion ?? '',
            })
          }
        >
          <option value="">Choose published content</option>
          {templates
            .filter((t) => t.currentPromptVersion)
            .map((t) => (
              <option value={t.templateId} key={t.templateId}>
                {t.name} · {t.currentPromptVersion}
              </option>
            ))}
        </select>
      </label>
      <label>
        Default style
        <input
          value={stage.style}
          onChange={(e) => change({ ...stage, style: e.target.value })}
        />
      </label>
    </fieldset>
  )
}

type ImageUse = Run['assignment']['image']
type Memory = Map<string, Choice>
const statusOf = (e: unknown) =>
  (e as { response?: { status?: number } })?.response?.status
const sameUse = (a: ImageUse | undefined, b: ImageUse) =>
  a?.artifactId === b.artifactId &&
  a.digest === b.digest &&
  a.labelVersion === b.labelVersion
function pinText(image: ImageUse) {
  return (
    image.artifactId + ' · ' + image.digest + ' · labels v' + image.labelVersion
  )
}

// Sequence alignment keeps duplicate occurrences separate. Every current and
// proposed paragraph appears exactly once. Nothing is merged automatically.
export function compareParagraphs(before: string[], after: string[]) {
  const n = before.length,
    m = after.length
  const costs = Array.from({ length: n + 1 }, () => new Uint16Array(m + 1))
  for (let i = n; i >= 0; i--)
    for (let j = m; j >= 0; j--) {
      costs[i][j] =
        i === n
          ? m - j
          : j === m
            ? n - i
            : before[i] === after[j]
              ? costs[i + 1][j + 1]
              : 1 +
                Math.min(costs[i + 1][j], costs[i][j + 1], costs[i + 1][j + 1])
    }
  const rows: {
    from?: number
    to: number
    kind: 'Removed' | 'Added' | 'Changed' | 'Kept'
  }[] = []
  let i = 0,
    j = 0
  while (i < n || j < m) {
    if (i < n && j < m && before[i] === after[j])
      rows.push({ from: i++, to: j++, kind: 'Kept' })
    // Prefer an in-place edit on ties so an appended paragraph stays insertable.
    else if (i < n && j < m && costs[i][j] === 1 + costs[i + 1][j + 1])
      rows.push({ from: i++, to: j++, kind: 'Changed' })
    else if (i < n && costs[i][j] === 1 + costs[i + 1][j])
      rows.push({ from: i++, to: j, kind: 'Removed' })
    else rows.push({ to: j++, kind: 'Added' })
  }
  return rows
}

export function BriefStudio({ scope }: { scope: Scope }) {
  const memory = useRef<Memory>(new Map())
  const [open, setOpen] = useState(false)
  return (
    <details open={open} onToggle={(e) => setOpen(e.currentTarget.open)}>
      <summary>One brief · illustrated article &amp; storyboard</summary>
      {open && (
        <Workspace
          memory={memory.current}
          key={JSON.stringify([scope.tenant, scope.workspace, scope.project])}
          scope={scope}
        />
      )}
    </details>
  )
}

function Workspace({ scope, memory }: { scope: Scope; memory: Memory }) {
  const { defs, flows } = paths(scope),
    url = flows + '/briefs'
  const api = articleApi(scope.tenant, scope.project)
  const [busy, setBusy] = useState(false),
    [message, say] = useState('Load the project library to begin.')
  const [images, setImages] = useState<Source[]>([]),
    [marks, setMarks] = useState<Mark[]>([])
  const [templates, setTemplates] = useState<PromptTemplate[]>([]),
    [pubs, setPubs] = useState<Publication[]>([])
  const [name, setName] = useState('Story package'),
    [article, setArticle] = useState(initial('Illustrated article', 'Concise')),
    [board, setBoard] = useState(initial('Shot plan', 'Slow push'))
  const [created, setCreated] = useState<Definition>()
  const [publication, pick] = useState(''),
    [title, setTitle] = useState(''),
    [facts, setFacts] = useState(''),
    [image, selectImage] = useState(''),
    [mark, selectMark] = useState('')
  const [runs, list] = useState<Entry[]>([]),
    [view, show] = useState<View>()
  // The comparison observes the article head, even if the overview predates a peer edit.
  // Only the selected image's availability is returned, including during an original reset.
  function observed(next: Proposal) {
    show((current) => {
      if (!current || current !== view) return current
      const available = (image: ImageUse, fallback: number) =>
        image.artifactId === next.target.artifactId &&
        image.digest === next.target.digest
          ? next.availableLabels
          : fallback
      return {
        ...current,
        currentImage: next.image,
        currentLabels: available(next.image, current.currentLabels),
        originalAvailable: available(
          current.run.assignment.image,
          current.originalAvailable,
        ),
        acceptedAvailable: available(
          current.acceptedImage,
          current.acceptedAvailable,
        ),
      }
    })
  }
  const [pending, recover] = useState('')
  const selected = pubs.find((p) => p.pin.assetId === publication)
  async function act(task: () => Promise<string>) {
    setBusy(true)
    try {
      say(await task())
    } catch (err) {
      const e = err as {
        response?: { data?: { detail?: string; message?: string } }
      }
      say(
        e.response?.data?.detail ??
          e.response?.data?.message ??
          'Check access, source versions and history before retrying.',
      )
    } finally {
      setBusy(false)
    }
  }
  async function load() {
    const [prompts, entries, media, video, history] = await Promise.all([
      request<PromptTemplate[]>('/prompts/templates'),
      request<Publication[]>(url + '/templates'),
      api.search('', 'IMAGE'),
      request<Mark[]>(flows + '/evidence'),
      request<Entry[]>(url),
    ])
    setTemplates(prompts)
    setPubs(entries)
    setImages(media.matches.map((m) => m.source))
    setMarks(video.filter((m) => m.mark.decision === 'INTEREST'))
    list(history)
    return 'Choose both stage defaults or reuse a template.'
  }
  async function publish() {
    if (!created) return 'Save a workflow first.'
    const base =
      defs + '/' + created.definitionId + '/versions/' + created.versionNumber
    let d = await request<Definition>(base)
    if (d.status === 'DRAFT') {
      await request(base + '/validate', 'POST', {
        optimisticVersion: d.optimisticVersion,
      })
      d = await request<Definition>(base)
    }
    if (d.status === 'VALIDATED')
      await request(base + '/publish', 'POST', {
        optimisticVersion: d.optimisticVersion,
      })
    const snap = await request<Snapshot>(
      flows + '/' + d.definitionId + '/' + d.versionNumber,
    )
    const pub = await request<Publication>(url + '/templates', 'POST', {
      ...publishedReference(snap),
      article,
      board,
    })
    setPubs((rows) => [
      pub,
      ...rows.filter((x) => x.pin.assetId !== pub.pin.assetId),
    ])
    pick(pub.pin.assetId)
    setCreated(undefined)
    return 'Published · choose project inputs.'
  }
  const readSequence = useRef(0)
  async function read(key: string) {
    const sequence = ++readSequence.current
    const next = await request<View>(url + '/' + key)
    if (sequence !== readSequence.current) return 'A newer brief was opened.'
    if (next.run.assignment.key !== key) throw Error()
    show(next)
    recover('')
    return next.status === 'SUCCEEDED'
      ? 'Ready for independent review'
      : 'Refresh to check preparation.'
  }
  async function launch() {
    const photo = images.find((i) => i.id === image),
      video = marks.find((m) => m.pin.assetId === mark)
    if (!photo || !video || !selected)
      return 'Choose one template, a project image and a video interest mark.'
    const key = crypto.randomUUID()
    recover(key)
    try {
      await request<Run>(url, 'POST', {
        key,
        publication: selected.pin,
        title,
        facts: facts.split('\n'),
        image: {
          artifactId: photo.id,
          digest: photo.digest,
          labelVersion: photo.version,
        },
        source: video.pin,
      })
    } catch (error) {
      const status = (error as { response?: { status?: number } }).response
        ?.status
      if (status && status < 500) {
        recover('')
        throw error
      }
      return read(key)
    }
    list(await request<Entry[]>(url))
    return read(key)
  }
  const run = view?.run,
    a = run?.assignment
  const pinned = pubs.find(
    (x) => x.pin.assetId === a?.publication.assetId,
  )?.template
  return (
    <fieldset disabled={busy}>
      <p role="status" aria-live="polite">
        {message}
      </p>
      <nav>
        <button onClick={() => void act(load)}>Load project library</button>
        {runs.map((r) => (
          <button
            key={r.pin.assetId}
            onClick={() => void act(() => read(r.pin.assetId))}
          >
            Reopen {r.title} · {r.pin.assetId.slice(0, 6)}
          </button>
        ))}
      </nav>
      <details>
        <summary>Configure two outputs</summary>
        <p>
          Choose two versioned catalog prompts using title, facts and style.
          Local preview only.
        </p>
        <div className="wf-grid">
          <label>
            Template name
            <input
              value={name}
              disabled={!!created}
              onChange={(e) => setName(e.target.value)}
            />
          </label>
          <StageFields
            label="Article stage"
            stage={article}
            change={setArticle}
            templates={templates}
          />
          <StageFields
            label="Storyboard stage"
            stage={board}
            change={setBoard}
            templates={templates}
          />
        </div>
        <button
          disabled={
            !!created ||
            !article.version ||
            !board.version ||
            article.templateId === board.templateId ||
            article.name === board.name
          }
          onClick={() =>
            void act(async () => {
              const d = await request<Definition>(defs, 'POST', {
                ...briefGraph(name, article.name, board.name),
                schemaVersion: 2,
                projectId: scope.project,
              })
              setCreated(d)
              return 'Draft saved · validate and publish.'
            })
          }
        >
          Save two-output workflow
        </button>
        <button
          disabled={
            !created ||
            created.nodes.find((n) => n.name === article.name) === undefined ||
            !created.nodes.some((n) => n.name === board.name)
          }
          onClick={() => void act(publish)}
        >
          Validate and publish template
        </button>
      </details>
      <div className="wf-grid">
        <label>
          Reusable brief
          <select value={publication} onChange={(e) => pick(e.target.value)}>
            <option value="">Choose template</option>
            {pubs.map((x) => (
              <option key={x.pin.assetId} value={x.pin.assetId}>
                {x.template.article.name} + {x.template.board.name} · v
                {x.template.version} · {x.pin.assetId.slice(0, 6)}
              </option>
            ))}
          </select>
        </label>
        <label>
          Brief title
          <input value={title} onChange={(e) => setTitle(e.target.value)} />
        </label>
        <label>
          Ordered facts · one per line
          <textarea
            rows={4}
            value={facts}
            onChange={(e) => setFacts(e.target.value)}
          />
        </label>
        <label>
          Project JPEG
          <select value={image} onChange={(e) => selectImage(e.target.value)}>
            <option value="">Choose image</option>
            {images.map((i) => (
              <option key={i.id} value={i.id}>
                {i.name} · labels v{i.version}
              </option>
            ))}
          </select>
        </label>
        <label>
          Video interest
          <select value={mark} onChange={(e) => selectMark(e.target.value)}>
            <option value="">Choose video</option>
            {marks.map((m) => (
              <option key={m.pin.assetId} value={m.pin.assetId}>
                {m.mark.label} · v{m.pin.version} [{m.mark.start}, {m.mark.end})
              </option>
            ))}
          </select>
        </label>
      </div>
      {pending ? (
        <button onClick={() => void act(() => read(pending))}>
          Check pending brief
        </button>
      ) : (
        <button
          disabled={
            !title ||
            !selected ||
            !image ||
            !mark ||
            facts.split('\n').length < 2
          }
          onClick={() => void act(launch)}
        >
          Prepare both outputs
        </button>
      )}
      {view && run && a && (
        <>
          <h3>
            {a.title} · brief v{run.brief.version} · {view.status}
          </h3>
          <p>
            Run {run.runId} · template v{a.publication.version} · image{' '}
            {a.image.artifactId} · labels v{a.image.labelVersion} · video mark{' '}
            {a.source.assetId} v{a.source.version}
          </p>
          <div className="brief-photo">
            <Picture
              tenant={scope.tenant}
              project={scope.project}
              image={a.image}
              alt="Pinned brief illustration"
            />
          </div>
          <ol>
            {a.facts.map((fact, i) => (
              <li key={i}>{fact}</li>
            ))}
          </ol>
          <button onClick={() => void act(() => read(a.key))}>
            Refresh brief
          </button>
          <p>
            Original · {pinText(a.image)} · available v{view.originalAvailable}
            <br />
            {view.articles.some((d) => d.article) && (
              <>
                Accepted · {pinText(view.acceptedImage)} · available v
                {view.acceptedAvailable}
                <br />
              </>
            )}
            Current · {pinText(view.currentImage)} · available v
            {view.currentLabels}
            <br />
            Storyboard uses video mark v{a.source.version}.{' '}
            {view.videoAdvanced &&
              'Video changed. Start a new brief to change the pinned footage.'}
          </p>
          {view.articles.filter(d=>d.article).slice(-1).map(d=><RevisionPanel key={d.article!.revision.assetId} {...scope} target={{domain:"ARTICLE",id:d.article!.revision.assetId}}/>)}
          {view.boards.filter(d=>d.board).slice(-1).map(d=><RevisionPanel key={d.board!.boardId} {...scope} target={{domain:"BOARD",id:d.board!.boardId}} article={view.articles.find(item=>item.article)?.article?.revision.assetId}/>)}
          {view.status === 'SUCCEEDED' && (
            <div className="wf-grid">
              {(['ARTICLE', 'BOARD'] as const).map((output) => {
                const history =
                  output === 'ARTICLE' ? view.articles : view.boards
                return (
                  <Review
                    key={a.key + output}
                    {...{ scope, history, output, url, act }}
                    stage={
                      output === 'ARTICLE' ? pinned?.article : pinned?.board
                    }
                    view={view}
                    observed={observed}
                    memory={memory}
                    assignment={a}
                    job={a.key}
                    reload={() => read(a.key)}
                  />
                )
              })}
            </div>
          )}
        </>
      )}
    </fieldset>
  )
}

type Operation = (task: () => Promise<string>) => Promise<void>
function Review({
  assignment,
  view,
  observed,
  memory,
  scope,
  stage,
  job,
  output,
  url,
  history,
  act,
  reload,
}: {
  scope: Scope
  assignment: Run['assignment']
  view: View
  observed: (proposal: Proposal) => void
  memory: Memory
  stage?: Stage
  job: string
  output: Output
  url: string
  history: Decision[]
  act: Operation
  reload: () => Promise<string>
}) {
  const [draft, edit] = useState<Draft>(),
    [comparison, setReview] = useState<{ run: Run; proposal: Proposal }>()
  const review = comparison?.run === view.run ? comparison.proposal : undefined
  const [pending, remember] = useState<Choice>()
  const [problem, message] = useState('')
  const [reset, setReset] = useState(false)
  const [confirmReset, askReset] = useState(false)
  const [slot, setSlot] = useState('')

  const [conflict, setConflict] = useState(false)
  const [prior, position] = useState(history.length)
  const active = useRef(false)
  const last = history[history.length - 1]
  const accepted = history
    .slice()
    .reverse()
    .find((d) => d.choice.verdict === 'ACCEPT')
  const lookup = url + '/' + job + '/review/' + output
  const slotFor = (actor: string) =>
    'brief-review:' +
    JSON.stringify([
      scope.tenant,
      scope.workspace,
      scope.project,
      actor,
      job,
      output,
    ])
  function update(next: Draft) {
    edit(next)
    setReview(undefined)
  }
  const [phase, setPhase] = useState<
    'checking' | 'editing' | 'prepare' | 'missing' | 'prepared' | 'final'
  >('checking')
  const [missing, setMissing] = useState('')
  const [refreshFrom, setRefreshFrom] = useState<ImageUse>()
  const [cancelled, setCancelled] = useState<{
    draft?: Draft
    source?: ImageUse
  }>()
  const recovering = phase !== 'editing'
  const basis = reset ? assignment.image : view.currentImage
  const latest = reset ? view.originalAvailable : view.currentLabels
  const labels = latest > basis.labelVersion ? latest : undefined
  const generation = useRef(0)
  async function check() {
    const sequence = ++generation.current
    const valid = () => active.current && generation.current === sequence
    setPhase('checking')
    remember(undefined)
    setMissing('')
    try {
      const { actor } = await request<Recovery>(lookup)
      if (!valid()) return
      const key = slotFor(actor)
      const token = sessionStorage.getItem(key)
      setSlot(key)
      if (!token) {
        setPhase('editing')
        return
      }
      // A bare operation from an earlier release was already prepared.
      const preparing = token.startsWith('p:')
      const operation = preparing ? token.slice(2) : token
      const current = () => valid() && sessionStorage.getItem(key) === token
      let found: Recovery
      try {
        found = await request<Recovery>(
          lookup + '?operation=' + encodeURIComponent(operation),
        )
      } catch (error) {
        if (!current()) return
        if (preparing && statusOf(error) === 404) {
          const local = memory.get(key)
          if (local?.operation === operation) {
            remember(local)
            setPhase('prepare')
            message(
              'Preparation uncertain. Your unsaved draft is still in this tab. No decision sent.',
            )
          } else {
            setMissing(token)
            setPhase('missing')
            message(
              'Preparation uncertain. No saved review found. Unsaved text is unavailable after reload. No decision sent. Check again or explicitly stop tracking this preparation.',
            )
          }
          return
        }
        throw error
      }
      if (!current() || found.actor !== actor) return
      const choice = found.choice
      if (
        !choice ||
        choice.operation !== operation ||
        choice.selection.key !== job ||
        choice.selection.output !== output
      )
        throw Error()
      if (found.receipt) {
        await reload()
        if (!current()) return
        sessionStorage.removeItem(key)
        memory.delete(key)
        setPhase('editing')
        edit(undefined)
        setReview(undefined)
        setReset(false)
        setCancelled(undefined)
        setRefreshFrom(undefined)
        message('Receipt verified · ' + choice.verdict + ' · ' + operation)
      } else {
        remember(choice)
        setPhase(preparing ? 'prepared' : 'final')
        message(
          preparing
            ? 'Review saved. No decision sent. Inspect the saved choice and continue explicitly.'
            : 'No receipt yet. Final outcome uncertain. Check again or retry the same decision.',
        )
      }
    } catch {
      if (valid())
        message('Unable to check the receipt. Verify access and check again.')
    }
  }
  useEffect(() => {
    active.current = true
    void check()
    return () => {
      active.current = false
      generation.current++
    }
  }, [lookup, scope.workspace])
  async function preview() {
    if (
      draft?.refreshLabels != null &&
      (!sameUse(refreshFrom, basis) || draft.refreshLabels !== labels)
    )
      return 'The requested source moved. Keep the pinned version or select the available labels.'
    const sequence = ++generation.current
    try {
      const next = await request<Proposal>(url + '/preview', 'POST', {
        key: job,
        output,
        prior: history.length,
        draft,
        reset,
        refreshFrom,
      })
      if (!active.current || sequence !== generation.current)
        return 'Comparison expired.'
      if (output === 'ARTICLE') {
        // A reset can reveal a different current image without its available labels.
        // Read that image's own version before allowing a return to the draft.
        if (reset && !sameUse(next.image, view.currentImage)) {
          setReview(undefined)
          await reload()
          return 'The current image changed. Compare again before deciding.'
        }
        observed(next)
      }
      position(history.length)
      setReview({ run: view.run, proposal: next })
      edit(next.edited)
      setConflict(false)
      message('')
      return 'Inspect the changes. No output has been adopted.'
    } catch (error) {
      if (!active.current || sequence !== generation.current)
        return 'Comparison expired.'
      if (statusOf(error) !== 409) throw error
      setReview(undefined)
      setConflict(true)
      await reload()
      return 'The head or source moved. Your draft is intact. Check the image and compare again.'
    }
  }
  async function submit(
    choice: Choice,
    mode: 'new' | 'prepare' | 'prepared' | 'final',
  ) {
    const { operation, selection } = choice
    const { actor } = await request<Recovery>(lookup)
    if (!active.current || slotFor(actor) !== slot)
      return 'Reopen this brief to check access.'
    const initial = 'p:' + operation
    let expected = mode === 'final' ? operation : initial
    try {
      if (mode === 'new') {
        if (sessionStorage.getItem(slot))
          return 'Reopen to check the outstanding review.'
        if (
          Object.keys(sessionStorage).filter((k) =>
            k.startsWith('brief-review:'),
          ).length >= 16
        )
          return 'Resolve an outstanding brief decision in this tab before starting another.'
        sessionStorage.setItem(slot, initial)
        memory.set(slot, choice)
      }
      if (sessionStorage.getItem(slot) !== expected)
        return 'Check the outstanding review.'
    } catch {
      return 'Cannot index this review in this tab. Nothing sent. Keep the draft and allow session storage.'
    }
    const current = () =>
      active.current && sessionStorage.getItem(slot) === expected
    ++generation.current
    setPhase('checking')
    remember(choice)
    try {
      if (mode === 'new' || mode === 'prepare') {
        await request(url + '/review', 'POST', choice)
        if (!current()) return 'Check the saved review before continuing.'
      }
      if (expected !== operation) {
        sessionStorage.setItem(slot, operation)
        expected = operation
      }
      if (!current()) return 'Reopen to verify the saved choice.'
      await request(url + '/decisions', 'POST', choice)
    } catch (error) {
      if (!current()) return 'Reopen to check your decision.'
      if ([400, 409, 422].includes(statusOf(error) ?? 0)) {
        sessionStorage.removeItem(slot)
        memory.delete(slot)
        remember(undefined)
        setReset(!!selection.reset)
        setRefreshFrom(selection.refreshFrom ?? undefined)
        update(selection.draft)
        setConflict(true)
        setPhase('editing')
        message(
          'Draft retained. Compare with the current version before deciding again.',
        )
        await reload()
        return 'Decision not applied. Review the current work.'
      }
    }
    if (current()) await check()
    return 'Check the branch receipt before editing again.'
  }
  async function decide(verdict: string) {
    if (!review || !draft || recovering || confirmReset) return 'Preview again'
    return submit(
      {
        operation: crypto.randomUUID(),
        verdict,
        digest: review.digest,
        selection: {
          key: job,
          output,
          prior,
          draft,
          reset,
          head: review.head,
          refreshFrom,
        },
      },
      'new',
    )
  }
  async function download(d: Decision) {
    const api = articleApi(scope.tenant, scope.project)
    const key = d.choice.operation
    const { delivery } = await api.export(key, d.article!.revision)
    const blob = await api.download(key)
    const hash = Array.from(
      new Uint8Array(
        await crypto.subtle.digest('SHA-256', await blob.arrayBuffer()),
      ),
      (x) => x.toString(16).padStart(2, '0'),
    ).join('')
    if (
      !delivery ||
      hash !== delivery.digest ||
      blob.size !== delivery.byteLength
    )
      throw Error()
    const link = document.createElement('a')
    link.href = URL.createObjectURL(blob)
    link.download = 'article-v' + d.article!.revision.version + '.html'
    link.click()
    window.setTimeout(() => URL.revokeObjectURL(link.href), 30000)
    return 'Verified HTML · ' + hash
  }
  const label = output === 'ARTICLE' ? 'article' : 'storyboard'
  return (
    <section aria-label={label + ' review'}>
      <h3>
        {stage?.name ?? output} · {last?.choice.verdict ?? 'Awaiting review'}
      </h3>
      <p>
        Accepted{' '}
        {accepted
          ? 'v' +
            (accepted.article?.revision.version ?? accepted.board?.version)
          : 'none'}{' '}
        · {history.length} decisions
      </p>
      {problem && <p role="status">{problem}</p>}
      {history.map((d, i) => (
        <div key={d.choice.operation}>
          <details>
            <summary>
              Attempt {i + 1} · {d.choice.verdict} · {d.actor}
            </summary>
            <p>
              {d.choice.selection.draft.title} ·{' '}
              {d.choice.selection.draft.lines.join(' / ')} · {d.choice.digest}
            </p>
            {d.choice.verdict === 'REJECT' && !pending && !recovering && (
              <button
                onClick={() => {
                  setReset(!!d.choice.selection.reset)
                  setRefreshFrom(d.choice.selection.refreshFrom ?? undefined)
                  update(d.choice.selection.draft)
                  message('Rejected draft restored for comparison only.')
                }}
              >
                Resume rejected draft {i + 1}
              </button>
            )}
          </details>
          {d.article && (
            <button onClick={() => void act(() => download(d))}>
              Download HTML v{d.article.revision.version}
            </button>
          )}
          {d.board && (
            <a
              href={
                '/w/' +
                encodeURIComponent(scope.workspace) +
                '/projects/' +
                encodeURIComponent(scope.project) +
                '/storyboard#board=' +
                d.board.boardId +
                '&version=' +
                d.board.version +
                '&shot=beat-1'
              }
            >
              Open shot plan v{d.board.version}
            </a>
          )}
        </div>
      ))}
      {pending || recovering ? (
        <>
          <button
            onClick={() =>
              void act(async () => {
                await check()
                return 'Receipt check complete.'
              })
            }
          >
            Check decision receipt
          </button>
          {pending && phase !== 'checking' && (
            <>
              <p>
                {pending.operation} · {pending.verdict} ·{' '}
                {pending.selection.draft.title} · head v{pending.selection.head}
              </p>
              <ol>
                {pending.selection.draft.lines.map((line, i) => (
                  <li key={i}>{line}</li>
                ))}
              </ol>
              <p>
                {pending.selection.draft.styleOverride ?? stage?.style} ·{' '}
                {pending.selection.reset ? 'Original brief' : 'Current work'} ·{' '}
                {pending.selection.draft.refreshLabels != null
                  ? 'Refresh labels to v' +
                    pending.selection.draft.refreshLabels
                  : 'Keep pins'}
              </p>
              <button
                onClick={() =>
                  void act(() =>
                    submit(
                      pending,
                      phase === 'prepare'
                        ? 'prepare'
                        : phase === 'prepared'
                          ? 'prepared'
                          : 'final',
                    ),
                  )
                }
              >
                {phase === 'prepare'
                  ? 'Retry unsaved review and decision'
                  : phase === 'prepared'
                    ? 'Continue saved decision'
                    : 'Retry same decision'}
              </button>
            </>
          )}
          {phase === 'missing' && (
            <button
              onClick={() =>
                void act(async () => {
                  const { actor } = await request<Recovery>(lookup)
                  if (
                    active.current &&
                    slotFor(actor) === slot &&
                    sessionStorage.getItem(slot) === missing
                  ) {
                    sessionStorage.removeItem(slot)
                    memory.delete(slot)
                    setPhase('editing')
                    message('Preparation tracking stopped. No decision sent.')
                  }
                  return 'Review the branch before starting a new attempt.'
                })
              }
            >
              Stop tracking unsent preparation
            </button>
          )}
        </>
      ) : (
        <>
          {accepted && !reset && !confirmReset && (
            <button onClick={() => askReset(true)}>
              Start again from original brief
            </button>
          )}
          {confirmReset && (
            <div role="alert">
              Replace draft title, ordered text, style and source pins with the
              original brief. Saved versions stay intact.
              <button onClick={() => askReset(false)}>Cancel reset</button>
              <button
                onClick={() => {
                  askReset(false)
                  setCancelled({ draft, source: refreshFrom })
                  setRefreshFrom(undefined)
                  setReset(true)
                  update({
                    title: assignment.title,
                    lines: assignment.facts,
                    styleOverride: null,
                    refreshLabels: null,
                  })
                }}
              >
                Use original draft
              </button>
            </div>
          )}
          {reset && (
            <p>
              Using original brief · review all replacements.
              {cancelled && (
                <button
                  onClick={() => {
                    edit(cancelled.draft)
                    setRefreshFrom(cancelled.source)
                    setReview(undefined)
                    setReset(false)
                    setCancelled(undefined)
                  }}
                >
                  Cancel original draft
                </button>
              )}
            </p>
          )}
          {draft && (
            <>
              <label>
                Output title
                <input
                  value={draft.title}
                  onChange={(e) => update({ ...draft, title: e.target.value })}
                />
              </label>
              {draft.lines.map((line, i) => (
                <label key={i}>
                  {output === 'BOARD'
                    ? i === 0
                      ? 'Wide establishing view'
                      : 'Detail view'
                    : 'Paragraph'}{' '}
                  {i + 1}
                  <textarea
                    value={line}
                    onChange={(e) =>
                      update({
                        ...draft,
                        lines: draft.lines.map((x, n) =>
                          i === n ? e.target.value : x,
                        ),
                      })
                    }
                  />
                </label>
              ))}
              {output === 'ARTICLE' && (
                <button
                  disabled={draft.lines.length >= 100}
                  onClick={() =>
                    update({ ...draft, lines: [...draft.lines, ''] })
                  }
                >
                  Add paragraph
                </button>
              )}
              <label>
                Style override
                <input
                  placeholder={stage?.style}
                  value={draft.styleOverride ?? ''}
                  onChange={(e) =>
                    update({ ...draft, styleOverride: e.target.value || null })
                  }
                />
              </label>
              {output === 'ARTICLE' && (
                <p>
                  Keep {pinText(basis)} · available v{latest}
                </p>
              )}
              {output === 'ARTICLE' && labels !== undefined && (
                <label>
                  <input
                    type="checkbox"
                    checked={
                      draft.refreshLabels === labels &&
                      sameUse(refreshFrom, basis)
                    }
                    onChange={(e) => {
                      setRefreshFrom(e.target.checked ? basis : undefined)
                      update({
                        ...draft,
                        refreshLabels: e.target.checked ? labels : null,
                      })
                    }}
                  />
                  Refresh article labels to v{labels} only
                </label>
              )}
              {draft.refreshLabels != null && (
                <button
                  onClick={() => {
                    setRefreshFrom(undefined)
                    update({ ...draft, refreshLabels: null })
                  }}
                >
                  Keep pinned labels
                </button>
              )}
              <button onClick={() => update({ ...draft, styleOverride: null })}>
                Restore default
              </button>
            </>
          )}
          <button onClick={() => void act(preview)}>
            {draft
              ? conflict
                ? 'Compare with current version'
                : 'Review changes'
              : last
                ? 'Prepare new ' + label + ' attempt'
                : 'Preview ' + label}
          </button>
          {review && draft && !confirmReset && (
            <>
              <p>
                Accepted v{review.acceptedVersion} · current head v{review.head}
                {review.head !== review.acceptedVersion &&
                  ' · Independently edited. Confirm only after comparing the current head.'}
              </p>
              {review.head !== review.acceptedVersion && (
                <p>
                  Previously accepted · {review.accepted.title} ·{' '}
                  {review.accepted.lines.join(' / ')}
                </p>
              )}
              <p>
                {output === 'ARTICLE' ? (
                  <>
                    {pinText(review.image)} → {pinText(review.target)}
                  </>
                ) : (
                  <>
                    Keep source {assignment.source.assetId} v
                    {assignment.source.version}
                  </>
                )}
              </p>
              <p>
                Style {review.original.styleOverride ?? review.stage.style} →{' '}
                {draft.styleOverride ?? review.stage.style}
              </p>
              <p>
                {review.stage.name} · {review.stage.version} ·{' '}
                {draft.refreshLabels != null
                  ? 'Labels v' + draft.refreshLabels
                  : 'Pinned sources'}{' '}
                · {draft.styleOverride ? 'Override' : 'Default'} · local
                suggestion only
              </p>
              <details>
                <summary>Resolved prompt</summary>
                <pre>{review.resolved}</pre>
              </details>
              <p>
                {review.original.title} → {draft.title}
              </p>
              <h4>
                Current → proposed · {review.original.lines.length} →{' '}
                {draft.lines.length}
              </h4>
              {compareParagraphs(review.original.lines, draft.lines).map(
                ({ kind, from, to }, index) => {
                  const previous =
                    from === undefined ? undefined : review.original.lines[from]
                  return (
                    <div key={index} className="brief-change">
                      <strong>
                        {kind} · {from === undefined ? '—' : from + 1} →{' '}
                        {kind === 'Removed' ? '—' : to + 1}
                      </strong>
                      {kind !== 'Kept' && previous !== undefined && (
                        <p>
                          <del>{previous}</del>
                        </p>
                      )}
                      {kind !== 'Removed' && <p>{draft.lines[to]}</p>}
                      {output === 'ARTICLE' &&
                        !reset &&
                        previous !== undefined &&
                        kind !== 'Kept' && (
                          <button
                            disabled={
                              kind === 'Removed' && draft.lines.length >= 100
                            }
                            onClick={() => {
                              const lines = draft.lines.slice()
                              lines.splice(
                                to,
                                kind === 'Removed' ? 0 : 1,
                                previous,
                              )
                              update({ ...draft, lines })
                            }}
                          >
                            Keep current paragraph {from! + 1}
                          </button>
                        )}
                    </div>
                  )
                },
              )}
              <button onClick={() => void act(() => decide('REJECT'))}>
                Reject {label}
              </button>
              <button onClick={() => void act(() => decide('ACCEPT'))}>
                Adopt {label}
              </button>
            </>
          )}
        </>
      )}
    </section>
  )
}
