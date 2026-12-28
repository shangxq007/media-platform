import { z } from 'zod'
import { RunShelf, stage } from './RunShelf'
import type { ProposalOutcome } from '../../api/creative-proposals'
import type { Definition } from './graph'
import { composed } from './Composition'
import { useEffect, useState, useLayoutEffect, useRef } from 'react'
import {
  workflowControl,
  workflowPlan,
  paths,
  request,
  type Scope,
  type Snapshot,
} from './graph'

export type Pin = { assetId: string; version: number; contentDigest: string }
type Shot = {
  board: { boardId: string; version: number }
  occurrenceId: string
  candidateId: string
  candidateVersion: string
}
type Options = {
  context?: {
    revisionId: string
    contentHash: string
    targets: {
      placement: {
        clipId: string
        streamId: string
        artifactId: string
        contentDigest: string
      }
      start: string
      end: string
    }[]
  }
  marks: {
    pin: Pin
    mark: {
      source?: { streamId: string; artifactId: string; contentDigest: string }
      label: string
      decision: string
      start: string
      end: string
    }
  }[]
  shots: { label: string; shot: Shot; clipId: string; mark: Pin }[]
}
const pinKey = (p: Pin) => [p.assetId, p.version, p.contentDigest].join('/')
type Transfer = { proposalId: string; version: number }
type Intent = {
  key: string
  definitionId: string
  version: number
  planDigest: string
  revisionId?: string
  contentHash?: string
  title?: string
  clipId?: string
  sources?: Record<string, Pin>
  mark?: Pin
  shot?: Shot
  origin?: string
  repeat: string
  maxCalls: number
  maxCharge: number
}
type Impact = {
  boundDigest: string
  steps: Record<string, string>
  decision: string
  preview?: unknown
}
type Step = {
  step_id: string
  status: string
  wait_kind?: string
  deadline_at?: string
  result_json?: string
  approved?: boolean
}
const runIdSchema = z.string().min(1).brand<'WorkflowRun'>()
const stepIdSchema = z.string().min(1).brand<'WorkflowStep'>()
const attempt = z.number().int().positive().brand<'Attempt'>()
const decisionIdentity = z.object({
  runId: runIdSchema,
  stepId: stepIdSchema,
  releaseId: z.string().min(1).brand<'Release'>(),
})
// The workflow authority supplies the plan digest. Validate and retain it verbatim.
function withPlan<T extends object>(identity: T, raw: unknown) {
  if (
    !raw ||
    typeof raw !== 'object' ||
    !('planDigest' in raw) ||
    typeof raw.planDigest !== 'string' ||
    !raw.planDigest
  )
    throw Error('Refresh the workflow plan')
  const { planDigest } = raw
  return { ...identity, planDigest }
}
const decisionReceipt = z.unknown().transform((raw) =>
  withPlan(
    decisionIdentity
      .extend({
        approved: z.boolean(),
        actorId: z.string().min(1),
      })
      .parse(raw),
    raw,
  ),
)
const releaseIntent = z.unknown().transform((raw) =>
  withPlan(
    decisionIdentity
      .extend({
        action: z.enum(['APPROVE', 'REJECT']),
      })
      .parse(raw),
    raw,
  ),
)
type Decision = z.infer<typeof decisionReceipt>
type Release = z.infer<typeof releaseIntent>
const executionOutput = z
  .object({
    attempt,
    action: z.string().min(1),
    digest: z.string().min(1),
    reusedFrom: runIdSchema.nullish(),
  })
  .passthrough()
function outputFor(run: Decision['runId'], step: Step) {
  if (!step.result_json) return
  try {
    const parsed = executionOutput.safeParse(JSON.parse(step.result_json))
    if (parsed.success)
      return {
        run,
        step: stepIdSchema.parse(step.step_id),
        result: parsed.data,
      }
  } catch {
    return
  }
}
export type Detail = {
  snapshot: Snapshot
  intent: Intent
  target: unknown
  evidence: unknown
  transfer?: Transfer
  handoff: {
    cancelRequested: boolean
    pending: string[]
    requestDigest: string
    run: {
      id: string
      status: string
      workflowPlanDigest: string
      failureCode?: string
      steps: Step[]
    }
  }
}
type Review = {
  reviewDigest: string
  effective: unknown
  preview: unknown
  approvingActor: string
}
function Inspect({ name, value }: { name: string; value: unknown }) {
  return (
    <details>
      <summary>{name}</summary>
      <pre>{JSON.stringify(value, null, 2)}</pre>
    </details>
  )
}
export function Process({
  scope,
  snapshot: editorSnapshot,
  library,
  draft,
}: {
  scope: Scope
  library?: Definition[]
  snapshot?: Snapshot
  draft?: object
}) {
  const { flows, root } = paths(scope)
  const endpoint = flows + '/runs'
  const snapshot = editorSnapshot
  const [applied, setApplied] = useState<ProposalOutcome>()
  const editor =
    '/w/' +
    encodeURIComponent(scope.workspace) +
    '/projects/' +
    encodeURIComponent(scope.project) +
    '/edit?work=video'
  const [ids, recent] = useState<string[]>([]),
    [detail, show] = useState<Detail>()
  const [status, say] = useState(
      'Select a published workflow or reopen a run.',
    ),
    [busy, lock] = useState(false)
  const [pins, bind] = useState<Record<string, string>>({})
  const [options, load] = useState<Options>(),
    [shot, pick] = useState('')
  const [title, name] = useState(''),
    [repeat, keep] = useState('ALL')
  const [prepared, plan] = useState<{
      intent: Intent
      impact: Impact
      generation: number
    }>(),
    [receipt, accepted] = useState('')
  const [uncertain, reconcile] = useState<Intent>()
  const [pending, remember] = useState<Release>()
  const [decision, decided] = useState<Decision>()
  const generation = useRef(0)
  const historyRequest = useRef(0)
  const previewRequest = useRef(0)
  const runRead = useRef(0)
  const [review, inspect] = useState<Review>(),
    [outcome, result] = useState<unknown>()
  const d = snapshot?.definition,
    run = detail?.handoff.run,
    h = detail?.handoff
  const origin = run?.id
  const active =
    run && ['RUNNING', 'ACCEPTED'].includes(run.status) && !h?.cancelRequested
  const paused = run?.steps.some(
    (s) => s.step_id === '@pause' && s.status === 'WAITING',
  )
  const proposal = detail?.transfer
  const url = root + '/creative-proposals/' + proposal?.proposalId
  const version = url + '/versions/' + proposal?.version
  const ready =
    d?.status === 'PUBLISHED' &&
    snapshot?.editableProfile &&
    snapshot.planDigest
  useLayoutEffect(() => {
    inspect(undefined)
    return () => {
      previewRequest.current++
    }
  }, [endpoint, draft, snapshot, version])
  // The editor can change while requests from this independent inspector are in flight.
  useLayoutEffect(() => {
    plan(undefined)
    return () => {
      generation.current++
    }
  }, [
    scope.tenant,
    scope.workspace,
    scope.project,
    d?.definitionId,
    d?.versionNumber,
    ready,
    origin,
    repeat,
    shot,
    title,
    options,
    pins,
  ])
  const typed = composed(d)
  const defaultTitle = typed
    ? d?.parameters.find((p) => p.type === 'Text' && !p.required)
        ?.defaultValueRef
    : undefined
  const needsTarget = d?.parameters.some((p) => p.type === 'ShotSelection')
  const reads = d?.parameters.filter((p) => p.type === 'SourceMark') ?? []
  useLayoutEffect(() => {
    load(undefined)
    bind({})
    pick('')
    plan(undefined)
  }, [d?.definitionId, d?.versionNumber, ready])
  const choice = shot ? options?.shots[Number(shot)] : undefined
  const selected = choice?.mark
  useEffect(() => {
    const turn = ++historyRequest.current
    request<string[]>(endpoint)
      .then((rows) => {
        if (turn === historyRequest.current) recent(rows)
      })
      .catch(() => {
        if (turn === historyRequest.current)
          say('Run history unavailable. Check workflow read access.')
      })
    return () => {
      historyRequest.current++
    }
  }, [endpoint])
  const mounted = !!library
  const storage = useRef('')
  useEffect(() => {
    if (!mounted) return
    let live = true
    const reopen = () => {
      const id = new URLSearchParams(location.search).get('run')
      if (id && /^[a-zA-Z0-9_-]{1,128}$/.test(id))
        void act(() => refresh(id, false))
      else {
        runRead.current++
        show(undefined)
        setApplied(undefined)
      }
    }
    window.addEventListener('popstate', reopen)
    void request<{ tenantId: string; actorId: string }>('/identity/session')
      .then((actor) => {
        if (!live || actor.tenantId !== scope.tenant || !actor.actorId) return
        storage.current = JSON.stringify([
          endpoint,
          scope.workspace,
          actor.actorId,
        ])
        reopen()
        const key = storage.current
        reconcile(
          JSON.parse(sessionStorage.getItem(key + 'start') || 'null') ??
            undefined,
        )
        remember(
          releaseIntent
            .nullish()
            .parse(
              JSON.parse(sessionStorage.getItem(key + 'decision') || 'null'),
            ) ?? undefined,
        )
      })
      .catch(() => {
        if (live) say('Check session and project history before starting.')
      })
    return () => {
      live = false
      storage.current = ''
      window.removeEventListener('popstate', reopen)
    }
  }, [mounted, endpoint, scope.workspace, scope.tenant])
  function cache(kind: string, item?: Intent | Release) {
    if (!storage.current) return
    const key = storage.current + kind
    if (item) sessionStorage.setItem(key, JSON.stringify(item))
    else sessionStorage.removeItem(key)
  }
  async function act(task: () => Promise<string>) {
    lock(true)
    try {
      say(await task())
    } catch (e) {
      const error = e as {
        response?: { data?: { detail?: string; message?: string } }
        message?: string
      }
      say(
        error.response?.data?.detail ??
          error.response?.data?.message ??
          error.message ??
          'Check rights and current pins. Reopen the receipt before retrying.',
      )
    } finally {
      lock(false)
    }
  }
  async function refresh(id: string, navigate = true) {
    previewRequest.current++
    inspect(undefined)
    const turn = ++runRead.current
    const value = await request<Detail>(endpoint + '/' + encodeURIComponent(id))
    if (turn !== runRead.current || value.handoff.run.id !== id)
      return 'Selection changed.'
    if (
      mounted &&
      navigate &&
      new URLSearchParams(location.search).get('run') !== id
    ) {
      const link = new URL(location.href)
      link.searchParams.set('run', id)
      history.pushState(history.state, '', link)
    }
    setApplied(undefined)
    if (id !== origin) {
      plan(undefined)
      keep('ALL')
    }
    show(value)
    result(undefined)
    if (mounted && value.transfer) {
      const read = await request<ProposalOutcome>(
        root + '/creative-proposals/' + value.transfer.proposalId + '/outcome',
      )
      if (turn === runRead.current) setApplied(read)
    }
    return 'Run ' + id + ' · ' + value.handoff.run.status
  }
  async function readDecision(
    id: Decision['runId'],
    step: Decision['stepId'],
    expected?: Release,
  ) {
    const value = decisionReceipt.parse(
      await request<unknown>(
        endpoint + '/' + id + '/decision?stepId=' + encodeURIComponent(step),
      ),
    )
    if (
      value.runId !== id ||
      value.stepId !== step ||
      (expected &&
        (value.releaseId !== expected.releaseId ||
          value.approved !== (expected.action === 'APPROVE') ||
          value.planDigest !== expected.planDigest))
    )
      throw Error('Conflicting decision. Reopen the run.')
    decided(value)
    if (expected) {
      remember(undefined)
      cache('decision')
    }
    return refresh(id)
  }
  async function send(release: Release) {
    const { runId, ...body } = release
    cache('decision', release)
    remember(release)
    try {
      await request(endpoint + '/' + runId + '/control', 'POST', body)
    } catch (e) {
      if (!mounted) throw e
      return readDecision(runId, body.stepId, release).catch(() => {
        throw e
      })
    }
    return readDecision(runId, body.stepId, release)
  }
  function control(action: string) {
    if (!run) return
    void act(async () => {
      if (action === 'APPROVE' || action === 'REJECT') {
        if (pending || !h?.pending[0]) return 'Reconcile the pending decision'
        const stepId = h.pending[0]
        return send(
          releaseIntent.parse({
            ...workflowControl(run, action, stepId),
            runId: run.id,
            stepId,
          }),
        )
      }
      await request(
        endpoint + '/' + run.id + '/control',
        'POST',
        workflowControl(run, action, h?.pending[0]),
      )
      return refresh(run.id)
    })
  }
  async function submit(intent: Intent, readOnly = false) {
    if (!readOnly) cache('start', intent)
    reconcile(intent)
    plan(undefined)
    const a = await request<{ id: string }>(
      endpoint + (readOnly ? '/receipt' : ''),
      'POST',
      intent,
    ).catch(async (e) => {
      if (!mounted || readOnly) throw e
      return request<{ id: string }>(
        endpoint + '/receipt',
        'POST',
        intent,
      ).catch(() => {
        throw e
      })
    })
    cache('start')
    accepted(a.id)
    reconcile(undefined)
    historyRequest.current++
    recent((rows) => [a.id, ...rows.filter((x) => x !== a.id)])
    return refresh(a.id)
  }
  async function predict() {
    const turn = generation.current
    plan(undefined)
    if (!options || !d || !snapshot) return 'Bind project inputs'
    if (!snapshot.planDigest) return 'Refresh the workflow plan'
    const requestPin = workflowPlan(snapshot)
    let intent: Intent
    if (typed) {
      const sources: Record<string, Pin> = {}
      for (const role of reads) {
        const item = options.marks.find(
          (x) => pinKey(x.pin) === pins[role.parameterId],
        )
        if (!item) return 'Bind each declared source'
        sources[role.parameterId] = item.pin
      }
      if (
        needsTarget &&
        (!choice || !options.context || (!title.trim() && !defaultTitle))
      )
        return 'Choose a registered occurrence and provide a title'
      intent = {
        ...requestPin,
        sources,
        repeat: 'ALL',
        ...(needsTarget && options.context && choice
          ? {
              revisionId: options.context.revisionId,
              contentHash: options.context.contentHash,
              shot: choice.shot,
              clipId: choice.clipId,
              title: title || undefined,
            }
          : {}),
      }
    } else {
      if (!options.context || !selected || !choice)
        return 'Choose a marked shot occurrence and candidate'
      const { revisionId, contentHash } = options.context
      intent = {
        ...requestPin,
        revisionId,
        contentHash,
        mark: selected,
        clipId: choice.clipId,
        title,
        shot: choice.shot,
        origin: repeat === 'ALL' ? undefined : origin,
        repeat,
      }
    }
    const impact = await request<Impact>(flows + '/impact', 'POST', intent)
    if (turn !== generation.current) return 'Selection changed. Preview again.'
    plan({ intent, impact, generation: turn })
    return 'Ready to start · ' + impact.decision
  }
  return (
    <section>
      <h2>Run & review</h2>
      <p role="status" aria-label="Run">
        {status}
      </p>
      <fieldset disabled={busy}>
        {library && (
          <>
            <a href="#private-library">Private workflow templates</a>
            <RunShelf
              ids={ids}
              endpoint={endpoint}
              active={detail}
              select={(id) => void act(() => refresh(id))}
            />
            {detail && (
              <p>
                <strong>{stage(detail)}</strong> · {detail.intent.title} ·{' '}
                {detail.intent.clipId}
              </p>
            )}
            {proposal && (
              <nav>
                <a
                  href={
                    editor +
                    '#proposal=' +
                    proposal.proposalId +
                    '&version=' +
                    proposal.version +
                    '&run=' +
                    origin
                  }
                >
                  Open in Editor R2 · v{proposal.version}
                </a>
                {applied && applied.currentVersion !== proposal.version && (
                  <a
                    href={
                      editor +
                      '#proposal=' +
                      proposal.proposalId +
                      '&version=' +
                      applied.currentVersion +
                      '&run=' +
                      origin
                    }
                  >
                    Open revised proposal v{applied.currentVersion}
                  </a>
                )}
                {applied?.receipt && (
                  <strong>
                    Adopted v{applied.acceptedVersion} ·{' '}
                    {applied.receipt.status} · revision{' '}
                    {applied.receipt.newRevisionId}
                  </strong>
                )}
              </nav>
            )}
          </>
        )}
        <nav>
          <button
            onClick={() =>
              void act(async () => {
                historyRequest.current++
                recent(await request<string[]>(endpoint))
                return 'Updated history'
              })
            }
          >
            Refresh history
          </button>
          <select
            aria-label="Run history"
            value={origin ?? ''}
            onChange={(e) => {
              const id = e.target.value
              if (id) void act(() => refresh(id))
            }}
          >
            <option value="">Reopen a run</option>
            {ids.map((id) => (
              <option key={id}>{id}</option>
            ))}
          </select>
          {origin && (
            <button onClick={() => void act(() => refresh(origin))}>
              Refresh run
            </button>
          )}
          {uncertain && (
            <>
              <button onClick={() => void act(() => submit(uncertain, true))}>
                Reconcile start
              </button>
              <span>
                Start {uncertain.key} · v{uncertain.version}
              </span>
              <button
                onClick={() => {
                  if (
                    window.confirm(
                      'Check history first. A new start may create a separate run.',
                    )
                  ) {
                    cache('start')
                    reconcile(undefined)
                  }
                }}
              >
                Dismiss start lookup
              </button>
            </>
          )}
          {pending && (
            <>
              <span>
                {pending.action} · {pending.runId} · {pending.releaseId}
              </span>
              <button
                onClick={() =>
                  void act(() =>
                    readDecision(pending.runId, pending.stepId, pending),
                  )
                }
              >
                Recover decision
              </button>
              <button onClick={() => void act(() => send(pending))}>
                Retry same decision
              </button>
              <button
                onClick={() => {
                  if (
                    window.confirm(
                      'Reopen the run to check for a committed decision.',
                    )
                  )
                    remember(undefined)
                }}
              >
                Dismiss decision lookup
              </button>
            </>
          )}
          {decision && decision.runId === origin && (
            <output>
              Decision receipt · {decision.approved ? 'APPROVE' : 'REJECT'} ·{' '}
              {decision.actorId} · {decision.releaseId} · {decision.stepId} ·{' '}
              {decision.planDigest}
            </output>
          )}
          {run?.steps
            .filter((s) => s.wait_kind === 'APPROVAL' && s.approved != null)
            .map((s) => (
              <button
                key={s.step_id}
                onClick={() =>
                  void act(() =>
                    readDecision(
                      runIdSchema.parse(run.id),
                      stepIdSchema.parse(s.step_id),
                    ),
                  )
                }
              >
                Read my decision
              </button>
            ))}
          {receipt && (
            <button onClick={() => void act(() => refresh(receipt))}>
              Read receipt {receipt}
            </button>
          )}
        </nav>
        {ready && (
          <>
              <button
                onClick={() =>
                  void act(async () => {
                    const turn = generation.current
                    const v: Options =
                      typed && !needsTarget
                        ? {
                            marks: await request<Options['marks']>(
                              flows + '/evidence',
                            ),
                            shots: [],
                          }
                        : await request<Options>(
                            flows + (typed ? '/placements' : '/options'),
                          )
                    if (turn !== generation.current)
                      return 'Selection changed. Bind again.'
                    bind({})
                    load(v)
                    plan(undefined)
                    pick('')
                    name(
                      d.parameters.find((x) => x.parameterId === 'title')
                        ?.defaultValueRef ?? '',
                    )
                    if ((!typed || needsTarget) && !v.shots.length)
                      return 'No matching candidate at this revision. Register a choice for a placed occurrence.'
                    return (!typed || reads.length > 0) && !v.marks.length
                      ? 'Create a source mark first'
                      : !typed && !v.context?.targets.length
                        ? 'Place an original video first'
                        : 'Bind project inputs'
                  })
                }
              >
                Bind inputs
              </button>
            {options && (
              <>
                {typed ? (
                  <div className="wf-grid" onChange={() => plan(undefined)}>
                    {reads.map((role, index) => (
                      <label key={role.parameterId}>
                        Source {index + 1} · {role.name}
                        <select
                          value={pins[role.parameterId] ?? ''}
                          onChange={(e) =>
                            bind({
                              ...pins,
                              [role.parameterId]: e.target.value,
                            })
                          }
                        >
                          <option value="">Choose a source</option>
                          {options.marks.map(({ pin, mark: m }) => (
                            <option key={pinKey(pin)} value={pinKey(pin)}>
                              {m.label} · {m.decision} · {m.start}–{m.end} · v
                              {pin.version} · {pin.assetId}
                            </option>
                          ))}
                        </select>
                      </label>
                    ))}
                    {needsTarget && (
                      <>
                        <label>
                          Occurrence and candidate
                          <select
                            value={shot}
                            onChange={(e) => pick(e.target.value)}
                          >
                            <option value="">Choose a placed occurrence</option>
                            {options.shots.map((x, i) => (
                              <option key={i} value={i}>
                                {x.label} · {x.clipId} · board v
                                {x.shot.board.version} ·{' '}
                                {x.shot.candidateVersion}
                              </option>
                            ))}
                          </select>
                        </label>
                        <label>
                          Proposal title
                          <input
                            value={title}
                            placeholder={
                              defaultTitle
                                ? 'Default · ' + defaultTitle
                                : undefined
                            }
                            maxLength={100}
                            onChange={(e) => name(e.target.value)}
                          />
                        </label>
                        {choice && (
                          <Inspect
                            name="Selected occurrence and evidence"
                            value={choice}
                          />
                        )}
                      </>
                    )}
                  </div>
                ) : (
                  options.context && (
                    <div className="wf-grid" onChange={() => plan(undefined)}>
                      <label>
                        Proposal title
                        <input
                          value={title}
                          onChange={(e) => name(e.target.value)}
                        />
                      </label>
                      <label>
                        Shot option
                        <select
                          value={shot}
                          onChange={(e) => pick(e.target.value)}
                        >
                          <option value="">Select a shot occurrence</option>
                          {options.shots.map((v, i) => (
                            <option key={i} value={i}>
                              {v.label} · {v.shot.occurrenceId} / {v.clipId}
                            </option>
                          ))}
                        </select>
                      </label>
                      {shot ? (
                        <Inspect
                          name="Occurrence and candidate pins"
                          value={choice}
                        />
                      ) : null}
                      )}
                      <label>
                        Rerun policy
                        <select
                          disabled={!origin}
                          value={repeat}
                          onChange={(e) => keep(e.target.value)}
                        >
                          <option value="ALL">Fresh run</option>
                          <option value="KEEP_MARK">Reuse mark only</option>
                          <option value="KEEP_TARGET">Reuse target only</option>
                          <option value="KEEP_BOTH">
                            Reuse unchanged reads
                          </option>
                        </select>
                      </label>
                    </div>
                  )
                )}
                <p>
                  Local only · external calls and charges blocked · compute time
                  unmetered · sound preserved
                </p>
                <button onClick={() => void act(predict)}>
                  Preview impact
                </button>
                {prepared && !uncertain && (
                  <>
                    <Inspect name="Bound request and impact" value={prepared} />
                    <p>
                      {Object.entries(prepared.impact.steps)
                        .map(([k, v]) => k + ' · ' + v)
                        .join(' / ')}
                    </p>
                    <button
                      onClick={() =>
                        void act(async () => {
                          const { intent, impact, generation: turn } = prepared
                          if (
                            turn !== generation.current ||
                            intent.definitionId !== d.definitionId ||
                            intent.version !== d.versionNumber ||
                            intent.planDigest !== ready
                          )
                            return 'Selection changed. Preview again.'
                          const current = await request<Impact>(
                            flows + '/impact',
                            'POST',
                            intent,
                          )
                          if (
                            turn !== generation.current ||
                            current.boundDigest !== impact.boundDigest ||
                            current.decision !== impact.decision ||
                            JSON.stringify(current.steps) !==
                              JSON.stringify(impact.steps)
                          ) {
                            plan(undefined)
                            return 'Selection or impact changed. Preview again.'
                          }
                          return submit(intent)
                        })
                      }
                    >
                      Start workflow
                    </button>
                  </>
                )}
              </>
            )}
          </>
        )}
        {detail && h && run && (
          <>
            <h3>
              Read only · {detail.snapshot.definition.name} v
              {h.run.workflowPlanDigest === detail.snapshot.planDigest
                ? detail.snapshot.definition.versionNumber
                : '?'}{' '}
              · {run.status}
            </h3>
            <p>
              {run.failureCode}{' '}
              {h.cancelRequested
                ? 'Cancellation requested'
                : paused
                  ? 'Paused at activity boundary'
                  : h.pending.length
                    ? 'Waiting for a person with approval rights'
                    : 'No pending review'}
            </p>
            <p>
              {detail.intent.sources ? (
                <>
                  Evidence ·{' '}
                  {Object.values(detail.intent.sources)
                    .map((x) => x.assetId + ' v' + x.version)
                    .join(' / ')}{' '}
                  {detail.intent.shot && (
                    <>
                      {' '}
                      ·{' '}
                      {detail.intent.title ??
                        detail.snapshot.definition.parameters.find(
                          (role) => role.type === 'Text',
                        )?.defaultValueRef}{' '}
                      · {detail.intent.clipId} ·{' '}
                      {detail.intent.shot.candidateVersion}
                    </>
                  )}
                </>
              ) : (
                <>
                  {detail.intent.title} · {detail.intent.clipId} · Mark v
                  {detail.intent.mark?.version} ·{' '}
                  Shot candidate
                </>
              )}
            </p>
            <ol className="wf-trace" aria-label="Pinned workflow connections">
              {detail.snapshot.definition.nodes.map((node) => {
                const step = run.steps.find((s) =>
                  s.step_id.startsWith(node.nodeId + ':'),
                )
                const next = detail.snapshot.definition.edges
                  .filter((e) => e.sourceNodeId === node.nodeId)
                  .sort((a, b) => a.sortOrder - b.sortOrder)
                return (
                  <li key={node.nodeId}>
                    <strong>{node.name}</strong>
                    {step && <span> · {step.status}</span>}
                    {next.map((edge, i) => (
                      <div key={edge.edgeId}>
                        {node.nodeType === 'CHOICE'
                          ? i === 0
                            ? 'Match'
                            : 'Otherwise'
                          : i + 1}{' '}
                        →{' '}
                        {
                          detail.snapshot.definition.nodes.find(
                            (n) => n.nodeId === edge.targetNodeId,
                          )?.name
                        }
                      </div>
                    ))}
                  </li>
                )
              })}
            </ol>
            <Inspect
              name="Pinned run graph and order"
              value={detail.snapshot}
            />
            <Inspect
              name="Original window, candidate and target"
              value={{
                evidence: detail.evidence,
                target: detail.target,
                intent: detail.intent,
                requestDigest: h.requestDigest,
              }}
            />
            {run.steps.map((s) => {
              const output = outputFor(runIdSchema.parse(run.id), s)
              return (
                <div key={s.step_id}>
                  <strong>{s.step_id.split(':')[0]}</strong> · {s.status}{' '}
                  {s.wait_kind} {s.deadline_at}{' '}
                  {s.approved === true
                    ? 'Approved'
                    : s.approved === false
                      ? 'Rejected'
                      : ''}
                  {s.result_json && !output && (
                    <p>无法核对步骤结果，请重新读取。</p>
                  )}
                  {output && (
                    <Inspect
                      name={
                        output.result.reusedFrom
                          ? 'Reused result'
                          : 'Executed result'
                      }
                      value={output}
                    />
                  )}
                </div>
              )
            })}
            {active && (
              <nav>
                <button onClick={() => control(paused ? 'RESUME' : 'PAUSE')}>
                  {paused ? 'Resume' : 'Pause'}
                </button>
                <button onClick={() => control('CANCEL')}>
                  Request cancel
                </button>
                {h.pending.length > 0 && !paused && !pending && (
                  <>
                    <button onClick={() => control('APPROVE')}>
                      Approve preparation
                    </button>
                    <button onClick={() => control('REJECT')}>Reject</button>
                  </>
                )}
              </nav>
            )}
            {run.status === 'SUCCEEDED' &&
              !proposal &&
              run.steps.some(
                (s) =>
                  outputFor(runIdSchema.parse(run.id), s)?.result.action ===
                  'PREPARE_PROPOSAL',
              ) && (
                <button
                  onClick={() =>
                    void act(async () => {
                      await request(
                        endpoint + '/' + run.id + '/handoff',
                        'POST',
                      ).catch(async (e) => {
                        if (
                          !mounted ||
                          !(await request<Detail>(endpoint + '/' + run.id))
                            .transfer
                        )
                          throw e
                      })
                      return refresh(run.id)
                    })
                  }
                >
                  Save shared proposal
                </button>
              )}
            {proposal && !library && (
              <>
                <Inspect name="Proposal receipt" value={proposal} />
                <nav>
                  <button
                    onClick={() =>
                      void act(async () => {
                        inspect(undefined)
                        const turn = ++previewRequest.current
                        const stale = 'Selection changed. Preview again.'
                        try {
                          const next = await request<Review>(
                            version + '/preview',
                            'POST',
                          )
                          if (turn !== previewRequest.current) return stale
                          inspect(next)
                        } catch (error) {
                          if (turn !== previewRequest.current) return stale
                          throw error
                        }
                        return 'Personal preview saved. Check each operation before confirming.'
                      })
                    }
                  >
                    Preview as me
                  </button>
                  <button
                    onClick={() =>
                      void act(async () => {
                        result(await request(url + '/outcome'))
                        return 'Read recorded outcome'
                      })
                    }
                  >
                    Read outcome
                  </button>
                </nav>
                {review && (
                  <>
                    <p>
                      Reviewer {review.approvingActor} · {review.reviewDigest}
                    </p>
                    <pre>{JSON.stringify(review.effective, null, 2)}</pre>
                    <Inspect name="Candidate preview" value={review.preview} />
                    <button
                      onClick={() =>
                        void act(async () => {
                          inspect(undefined)
                          result(
                            await request(
                              version + '/confirm',
                              'POST',
                              undefined,
                              { 'If-Match': '"' + review.reviewDigest + '"' },
                            ),
                          )
                          return 'Confirmed'
                        })
                      }
                    >
                      Confirm timeline change
                    </button>
                  </>
                )}
                {outcome != null && (
                  <Inspect name="Recorded outcome" value={outcome} />
                )}
              </>
            )}
          </>
        )}
        <p>
          <a
            href={
              '/w/' +
              encodeURIComponent(scope.workspace) +
              '/projects/' +
              encodeURIComponent(scope.project) +
              '/storyboard'
            }
          >
            Source browser & storyboard
          </a>{' '}
          ·{' '}
          <a
            href={
              '/w/' +
              encodeURIComponent(scope.workspace) +
              '/projects/' +
              encodeURIComponent(scope.project) +
              '/edit'
            }
          >
            Timeline & proposals
          </a>
        </p>
      </fieldset>
    </section>
  )
}
