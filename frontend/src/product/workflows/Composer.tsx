import {
  Composition,
  ordered,
  composed,
  editable,
  checkSteps,
} from './Composition'
import { useEffect, useLayoutEffect, useState, useRef } from 'react'
import { useBlocker } from '@tanstack/react-router'
import { useProjectContext } from '../../foundation/projectContext'
import {
  unplannedDefinition,
  blank,
  changes,
  check,
  documentOf,
  makeStep,
  palette,
  paths,
  ports,
  request,
  reversed,
  sameContent,
  type Graph,
  type Scope,
  type Definition,
  type Snapshot,
  type Canvas,
} from './graph'
import './composer.css'
import { Packages } from './Packages'
import { Process } from './Process'
import { BriefStudio } from './BriefStudio'

export function ComposerPage() {
  const { tenantId, projectId, workspaceId, status } = useProjectContext()
  return tenantId && status === 'RESOLVED' ? (
    <Composer
      key={JSON.stringify([tenantId, workspaceId, projectId])}
      guardNavigation
      tenant={tenantId}
      project={projectId}
      workspace={workspaceId}
    />
  ) : (
    <p role="status">
      {status === 'LOADING' ? 'Loading project…' : 'Project access required'}
    </p>
  )
}
const same = (a: Canvas, b: Canvas) =>
  a.revision === b.revision &&
  Object.keys(a.positions).length === Object.keys(b.positions).length &&
  Object.entries(a.positions).every(
    ([k, p]) => p.x === b.positions[k]?.x && p.y === b.positions[k]?.y,
  )
const empty: Canvas = { revision: 0, positions: {} }
type LayoutSubmission = { path: string; token: number; sent: Canvas }
const matchesSubmission = (received: Canvas, sent: Canvas) =>
  same(received, { ...sent, revision: sent.revision + 1 })

function LayoutNavigationGuard() {
  useBlocker({
    shouldBlockFn: () => !window.confirm('Discard local layout and leave this workflow?'),
    enableBeforeUnload: true,
  })
  return null
}

export function Composer(scope: Scope & { guardNavigation?: boolean }) {
  const { defs, flows } = paths(scope)
  const listUrl = defs + '?projectId=' + encodeURIComponent(scope.project)
  const [items, list] = useState<Definition[]>([])
  const [snapshot, setSnapshot] = useState<Snapshot>()
  const d = snapshot?.definition
  const [g, set] = useState<Graph>(blank),
    [history, remember] = useState<Graph[]>([])
  const [selected, select] = useState('flow'),
    [zoom, scale] = useState(0.75)
  const [canvas, draw] = useState<Canvas>(empty),
    [view, layout] = useState<Canvas>(empty)
  const [compare, against] = useState<Definition>()
  const [notice, say] = useState('Loading workflows…'),
    [busy, lock] = useState(false)
  const [uncertain, recover] = useState(false)
  const pending = useRef<Graph | undefined>(undefined)
  const [pendingLayout, expectLayout] = useState<LayoutSubmission | 'conflict'>()
  const [checking, verifying] = useState(false)
  const epoch = useRef(0)
  // Even a round trip (including Undo) expires an earlier discard decision.
  const navigation = useRef(0)
  useLayoutEffect(
    () => () => {
      navigation.current++
    },
    [
      scope.tenant,
      scope.workspace,
      scope.project,
      snapshot,
      g,
      history,
      canvas,
      view,
      selected,
      uncertain,
      pendingLayout,
    ],
  )
  const [opening, changeSelection] = useState(false)
  const latest = items.find((x) => x.definitionId === d?.definitionId)
  const dirty = d
    ? !sameContent(g, d)
    : Boolean(g.name || g.nodes.length || history.length)
  const moved = !same(canvas, view)
  const path = (v: Definition) =>
    flows + '/' + encodeURIComponent(v.definitionId) + '/' + v.versionNumber
  const exact = (v: Definition) =>
    defs +
    '/' +
    encodeURIComponent(v.definitionId) +
    '/versions/' +
    v.versionNumber
  const typed = composed(g)
  const [future, redo] = useState<Graph[]>([])
  const advanced =
    d &&
    (!snapshot.editableProfile ||
      (typed
        ? !editable(g)
        : !d.nodes.every((n) =>
            palette.some(
              ([id, kind]) => id === n.nodeId && kind === n.nodeType,
            ),
          )))
  const writable = !advanced && (!d || d.status === 'DRAFT')
  const node = g.nodes.find((n) => n.nodeId === selected)
  const delta = changes(compare ?? d ?? g, g)
  const options = typed ? [] : ports(g, reversed(g))
  const key = (v: Definition) => v.definitionId + '/' + v.versionNumber
  const loadList = () => request<Definition[]>(listUrl)
  useEffect(() => {
    const turn = ++epoch.current
    const initial = navigation.current
    request<Definition[]>(listUrl)
      .then((rows) => {
        if (turn === epoch.current) {
          list(rows)
          if (initial !== navigation.current) return
          say(
            rows.length
              ? 'Choose a workflow or start from blank'
              : 'No workflows yet. Start with ordered steps.',
          )
        }
      })
      .catch(() => {
        if (turn === epoch.current && initial === navigation.current)
          say('Cannot list workflows. Check definition read access.')
      })
    return () => {
      epoch.current++
    }
  }, [listUrl])
  function edit(next: Partial<Graph>) {
    redo([])
    remember([...history.slice(-49), g])
    set({ ...g, ...next })
    say('Local changes · validate before publishing')
  }
  function updateNode(values: Partial<Graph['nodes'][number]>) {
    edit({ nodes: g.nodes.map((n) => (n === node ? { ...n, ...values } : n)) })
  }
  function apply(s?: Snapshot, c: Canvas = empty, graph = blank()) {
    pending.current = undefined
    expectLayout(undefined)
    setSnapshot(s)
    set(s ? documentOf(s.definition) : graph)
    redo([])
    remember([])
    draw(c)
    layout(c)
    recover(false)
    select('flow')
    against(undefined)
  }
  function confirmDiscard() {
    return (
      !(dirty || moved || uncertain || pendingLayout) ||
      window.confirm('Discard local changes and open another version?')
    )
  }
  async function run(task: (live: () => boolean) => Promise<void>) {
    navigation.current++
    const turn = ++epoch.current,
      live = () => turn === epoch.current
    verifying(false)
    lock(true)
    say('Checking project…')
    try {
      await task(live)
    } catch (error) {
      if (!live()) return
      const err = error as {
        response?: { status?: number; data?: { detail?: string } }
      }
      say(
        (err.response?.data?.detail ??
          (err.response?.status === 403
            ? 'Access denied'
            : 'Request or refresh failed')) +
          '. Local work kept. Reconcile with the saved version or save a copy.',
      )
    } finally {
      if (live()) lock(false)
    }
  }
  const readVersion = (v: Definition) =>
    Promise.all([
      request<Snapshot>(path(v)),
      request<Canvas>(path(v) + '/layout'),
    ])
  async function openReceipt(
    v: Definition,
    current: () => boolean,
    verify: (loaded: Definition) => Promise<void>,
  ) {
    if (busy || uncertain || !confirmDiscard()) return
    const turn = ++navigation.current
    const live = () => current() && navigation.current === turn
    try {
      // Leave the editor available while reading. Commit both results atomically.
      const [s, c] = await readVersion(v)
      if (!live()) return
      const loaded = s.definition
      if (key(loaded) !== key(v) || loaded.projectId !== scope.project)
        throw Error('Unexpected definition')
      // A saved receipt is not authorization to open it after access changes.
      await verify(loaded)
      if (!live()) return
      epoch.current++
      list((rows) =>
        rows.some(
          (x) =>
            x.definitionId === loaded.definitionId &&
            x.versionNumber > loaded.versionNumber,
        )
          ? rows
          : [
              loaded,
              ...rows.filter((x) => x.definitionId !== loaded.definitionId),
            ],
      )
      apply(s, c)
      say('Opened v' + loaded.versionNumber + ' · ' + loaded.status)
    } catch (error) {
      if (live())
        say(
          (error as { response?: { status?: number } }).response?.status === 403
            ? 'Access denied. Local work kept.'
            : 'Could not open this version. Local work kept.',
        )
    }
  }
  async function open(v: Definition, live: () => boolean) {
    changeSelection(true)
    try {
      const [s, c] = await readVersion(v)
      if (!live()) return
      if (
        key(v) !== key(s.definition) ||
        s.definition.projectId !== scope.project
      )
        throw Error('Unexpected definition')
      apply(s, c)
      say('Opened v' + s.definition.versionNumber + ' · ' + s.definition.status)
    } finally {
      if (live()) changeSelection(false)
    }
  }
  function validate() {
    const issue = typed ? checkSteps(g) : check(g)
    if (issue) {
      select(issue[0])
      say(issue[1])
      requestAnimationFrame(() =>
        document.getElementById('wf-' + issue[0])?.focus(),
      )
      return false
    }
    say('Connected · server checks all pins at admission')
    return true
  }
  async function commit(action: string, live: () => boolean) {
    if (action === 'save' && !validate()) return
    let receipt: Definition
    if (action === 'save') {
      if (!d) {
        // Graph edits are immutable. Never match a later edit as the submitted POST.
        pending.current = g
        recover(true)
      }
      receipt = d
        ? await request(exact(d), 'PUT', {
            ...g,
            optimisticVersion: d.optimisticVersion,
          })
        : await request(defs, 'POST', {
            ...g,
            schemaVersion: 2,
            projectId: scope.project,
          })
    } else {
      if (!d) return
      if (action === 'validate') {
        await request(exact(d) + '/validate', 'POST', {
          optimisticVersion: d.optimisticVersion,
        })
        receipt = await request(exact(d))
      } else if (action === 'derive')
        receipt = await request(
          defs + '/' + encodeURIComponent(d.definitionId) + '/versions',
          'POST',
          { sourceVersion: d.versionNumber },
        )
      else
        receipt = await request(exact(d) + '/' + action, 'POST', {
          optimisticVersion: d.optimisticVersion,
        })
    }
    if (!live()) return
    pending.current = undefined
    // Keep the acknowledgement even when the subsequent read fails.
    setSnapshot(unplannedDefinition(receipt))
    set(documentOf(receipt))
    redo([])
    remember([])
    recover(false)
    against(undefined)
    list((rows) => [
      receipt,
      ...rows.filter((x) => x.definitionId !== receipt.definitionId),
    ])
    if (action === 'derive') {
      layout(empty)
      draw(empty)
    }
    const s = await request<Snapshot>(path(receipt))
    if (
      live() &&
      s.definition.optimisticVersion === receipt.optimisticVersion
    ) {
      setSnapshot(s)
      set(documentOf(s.definition))
      say('Saved v' + receipt.versionNumber + ' · ' + receipt.status)
    } else if (live()) say('A newer version exists. Your receipt remains open.')
  }
  async function reconcile() {
    const turn = ++epoch.current
    const at = ++navigation.current
    const live = () => turn === epoch.current && navigation.current === at
    const submitted = pending.current
    verifying(true)
    try {
      const rows = await loadList()
      if (!live()) return
      list(rows)
      const matches = rows.filter(
        (x) => x.description === submitted?.description,
      )
      if (!d && (!submitted || matches.length !== 1)) {
        say(
          matches.length > 1
            ? 'Ambiguous creation. Local work kept.'
            : 'No matching receipt yet. Refresh before creating a separate copy.',
        )
        return
      }
      const saved = d ? await request<Definition>(exact(d)) : matches[0]
      if (!live()) return
      if (!d && submitted) {
        const actor = await request<{ tenantId: string; actorId: string }>(
          '/identity/session',
        )
        if (!live()) return
        if (
          !actor.actorId ||
          actor.tenantId !== scope.tenant ||
          saved.createdBy !== actor.actorId ||
          saved.status !== 'DRAFT' ||
          saved.versionNumber !== 1 ||
          saved.optimisticVersion !== 1 ||
          saved.schemaVersion !== 2 ||
          !sameContent(saved, submitted)
        ) {
          say('Competing save. No unique matching receipt. Local work kept.')
          return
        }
      }
      if (
        !saved.definitionId ||
        saved.tenantId !== scope.tenant ||
        saved.projectId !== scope.project ||
        (d && key(saved) !== key(d))
      )
        throw Error('Unexpected definition')
      const [s, c] = await readVersion(saved)
      if (!live()) return
      const current = s.definition
      if (
        key(current) !== key(saved) ||
        current.projectId !== scope.project ||
        current.tenantId !== scope.tenant ||
        current.createdBy !== saved.createdBy
      )
        throw Error('Unexpected scope')
      if (
        current.optimisticVersion !== saved.optimisticVersion ||
        current.status !== saved.status ||
        current.schemaVersion !== saved.schemaVersion ||
        !sameContent(current, saved) ||
        (pendingLayout &&
          pendingLayout !== 'conflict' &&
          (path(current) !== pendingLayout.path ||
            current.optimisticVersion !== pendingLayout.token)) ||
        (d && !sameContent(current, g))
      ) {
        against(current)
        say('Competing save. Compare below, keep a copy or discard and reload.')
        return
      }
      // Acknowledge the exact draft only. Keep selection, Undo/Redo and later edits.
      pending.current = undefined
      setSnapshot(s)
      recover(false)
      against(undefined)
      const acknowledged =
        pendingLayout &&
        pendingLayout !== 'conflict' &&
        matchesSubmission(c, pendingLayout.sent)
      if ((moved || pendingLayout) && !same(c, view) && !acknowledged) {
        // A peer revision cannot become our receipt on a later read.
        expectLayout(pendingLayout ?? 'conflict')
        say(
          'Layout conflict. Local layout kept. Discard and reload to use the saved layout.',
        )
        return
      }
      expectLayout(undefined)
      layout(c)
      // An edit back to the old view is still an edit relative to the PUT.
      // Reconcile only the revision. The live canvas is the user's intent.
      draw(moved || pendingLayout ? { ...canvas, revision: c.revision } : c)
      say('Opened v' + current.versionNumber + ' · ' + current.status)
    } catch {
      if (live())
        say('Cannot verify this version. Check read access. Local work kept.')
    } finally {
      if (turn === epoch.current) verifying(false)
    }
  }
  const coords = (id: string) => {
    const row = palette.find((x) => x[0] === id)
    return canvas.positions[id] ?? { x: row?.[3] ?? 0, y: row?.[4] ?? 0 }
  }
  function shift(dx: number, dy: number) {
    const p = coords(selected),
      limit = (v: number) => Math.min(4000, Math.max(0, v))
    draw({
      ...canvas,
      positions: {
        ...canvas.positions,
        [selected]: { x: limit(p.x + dx), y: limit(p.y + dy) },
      },
    })
  }
  const action = (name: string, title: string, disabled = false) => (
    <button
      disabled={disabled || !!pendingLayout}
      onClick={() => void run((live) => commit(name, live))}
    >
      {title}
    </button>
  )
  return (
    <section className="wf">
      {scope.guardNavigation && d && (moved || pendingLayout) && (
        <LayoutNavigationGuard />
      )}
      {scope.guardNavigation && <BriefStudio scope={scope} />}
      <Process
        scope={scope}
        library={scope.guardNavigation ? items : undefined}
        draft={g}
        snapshot={dirty || opening ? undefined : snapshot}
      />
      <header id="author-workflow">
        <div>
          <small>WORKFLOW / {scope.project}</small>
          <h1>Process composer</h1>
        </div>
        <div>
          <strong>
            {d ? 'v' + d.versionNumber + ' · ' + d.status : 'New draft'}
          </strong>
          <p role="status" aria-label="Editor">
            {checking ? 'Checking project…' : notice}
          </p>
        </div>
      </header>
      <fieldset disabled={busy}>
        <nav>
          <button
            onClick={() => {
              if (confirmDiscard()) {
                apply()
                say('Empty workflow')
              }
            }}
          >
            New workflow
          </button>
          <button
            onClick={() => {
              if (confirmDiscard()) {
                apply(undefined, empty, ordered())
                say('Add and connect project actions')
              }
            }}
          >
            New composition
          </button>
          <select
            aria-label="Open workflow"
            value={latest ? key(latest) : ''}
            onChange={(e) => {
              const v = items.find((x) => key(x) === e.target.value)
              if (v && confirmDiscard()) void run((live) => open(v, live))
            }}
          >
            <option value="">Project workflows ({items.length})</option>
            {items.map((x) => (
              <option key={key(x)} value={key(x)}>
                {x.name} · v{x.versionNumber}
              </option>
            ))}
          </select>
          <button disabled={checking} onClick={reconcile}>
            Reconcile
          </button>
          {(d || compare) && (
            <button
              onClick={() => {
                const v = compare ?? d
                if (v && confirmDiscard()) void run((live) => open(v, live))
              }}
            >
              Discard and reload
            </button>
          )}
          <button
            disabled={!g.nodes.length || !!advanced}
            onClick={() => {
              if (pendingLayout && !confirmDiscard()) return
              apply(undefined, empty, {
                ...g,
                description: typed
                  ? ordered().description
                  : blank().description,
                name: g.name + ' copy',
              })
              say('Independent unsaved copy')
            }}
          >
            Duplicate
          </button>
          {d && (
            <>
              <select
                aria-label="Version history"
                value={d.versionNumber}
                onChange={(e) => {
                  const versionNumber = Number(e.target.value)
                  if (confirmDiscard())
                    void run((live) => open({ ...d, versionNumber }, live))
                }}
              >
                {Array.from(
                  { length: latest?.versionNumber ?? d.versionNumber },
                  (_, i) => (
                    <option key={i} value={i + 1}>
                      Version {i + 1}
                    </option>
                  ),
                )}
              </select>
              {d.versionNumber > 1 && (
                <button
                  onClick={() =>
                    void run(async (live) => {
                      const v = await request<Definition>(
                        exact({ ...d, versionNumber: d.versionNumber - 1 }),
                      )
                      if (live()) {
                        against(v)
                        say('Comparing previous version')
                      }
                    })
                  }
                >
                  Compare previous
                </button>
              )}
            </>
          )}
        </nav>
        {advanced ? (
          <section>
            <h2>Read only · advanced structure or legacy schema</h2>
            <p>Editing could discard controls, pins or execution policies.</p>
            <pre>{JSON.stringify(d, null, 2)}</pre>
          </section>
        ) : (
          <>
            <nav>
              <input
                id="wf-name"
                aria-label="Workflow name"
                placeholder="Name your workflow"
                value={g.name}
                maxLength={80}
                disabled={!writable}
                onChange={(e) => edit({ name: e.target.value })}
              />
              <button
                disabled={!history.length}
                onClick={() => {
                  redo([...future, g])
                  set(history[history.length - 1])
                  remember(history.slice(0, -1))
                }}
              >
                Undo local edit
              </button>
              <button
                disabled={!future.length}
                onClick={() => {
                  remember([...history, g])
                  set(future[future.length - 1])
                  redo(future.slice(0, -1))
                }}
              >
                Redo local edit
              </button>
              <button onClick={validate}>Check connections</button>
              {writable && action('save', 'Save draft', !dirty || uncertain)}
              {d?.status === 'DRAFT' && action('validate', 'Validate', dirty)}
              {d?.status === 'VALIDATED' && action('publish', 'Publish', dirty)}
              {d?.status === 'PUBLISHED' && (
                <>
                  {action(
                    'derive',
                    'New version',
                    latest?.versionNumber !== d.versionNumber,
                  )}
                  {action('archive', 'Archive')}
                </>
              )}
            </nav>
            {typed ? (
              <>
                <Composition
                  graph={g}
                  flows={flows}
                  edit={edit}
                  writable={writable}
                />
                {snapshot?.planDigest && <p>Plan · {snapshot.planDigest}</p>}
                {delta.length > 0 && (
                  <details>
                    <summary>Changes</summary>
                    <ul>
                      {delta.map((x, i) => (
                        <li key={i}>{x}</li>
                      ))}
                    </ul>
                  </details>
                )}
              </>
            ) : (
              <div className="wf-grid">
                <aside>
                  <h3>Node palette</h3>
                  {palette.map(([id, , name]) => {
                    const exists = g.nodes.some((n) => n.nodeId === id)
                    return (
                      <button
                        key={id}
                        id={'wf-' + id}
                        aria-pressed={selected === id}
                        disabled={!exists && !writable}
                        onClick={() => {
                          select(id)
                          if (!exists)
                            edit({ nodes: [...g.nodes, makeStep(id)] })
                        }}
                      >
                        {exists ? '✓ ' : '+ '}
                        {name}
                      </button>
                    )
                  })}
                  <h3>Typed connections</h3>
                  {options.map((e) => {
                    const linked = g.edges.some(
                      (x) => x.targetNodeId === e.targetNodeId,
                    )
                    return (
                      <button
                        key={e.edgeId}
                        disabled={
                          !writable ||
                          ![e.sourceNodeId, e.targetNodeId].every((id) =>
                            g.nodes.some((n) => n.nodeId === id),
                          )
                        }
                        onClick={() =>
                          edit({
                            edges: linked
                              ? g.edges.filter(
                                  (x) => x.targetNodeId !== e.targetNodeId,
                                )
                              : [...g.edges, e],
                          })
                        }
                      >
                        {linked ? 'Disconnect' : 'Connect'} {e.sourceNodeId} →{' '}
                        {e.targetNodeId}
                      </button>
                    )
                  })}
                  <button
                    disabled={!writable || g.nodes.length !== 8}
                    onClick={() => edit({ edges: options })}
                  >
                    Connect compatible ports
                  </button>
                </aside>
                <div>
                  <nav>
                    <button onClick={() => scale(Math.max(0.5, zoom - 0.1))}>
                      −
                    </button>
                    {Math.round(zoom * 100)}%
                    <button onClick={() => scale(Math.min(2, zoom + 0.1))}>
                      +
                    </button>
                    <button
                      disabled={
                        !d ||
                        dirty ||
                        !moved ||
                        uncertain ||
                        !!pendingLayout ||
                        checking
                      }
                      onClick={() =>
                        void run(async (live) => {
                          if (!d) return
                          expectLayout({
                            path: path(d),
                            token: d.optimisticVersion,
                            sent: canvas,
                          })
                          const c = await request<Canvas>(
                            path(d) + '/layout',
                            'PUT',
                            canvas,
                          )
                          if (live()) {
                            if (!matchesSubmission(c, canvas))
                              throw Error('Unexpected layout receipt')
                            expectLayout(undefined)
                            draw(c)
                            layout(c)
                            say('Layout saved · plan unchanged')
                          }
                        })
                      }
                    >
                      Save layout
                    </button>
                    {pendingLayout && <small>Pending layout · reconcile before saving</small>}
                    {moved && <small>Unsaved local layout</small>}
                  </nav>
                  <div
                    className="wf-pan"
                    tabIndex={0}
                    aria-label="Canvas · scroll to pan"
                  >
                    {!g.nodes.length && (
                      <p>Add steps from the palette and connect their ports.</p>
                    )}
                    <div
                      style={{
                        width:
                          Math.max(
                            670,
                            ...g.nodes.map((n) => coords(n.nodeId).x + 190),
                          ) * zoom,
                        height:
                          Math.max(
                            470,
                            ...g.nodes.map((n) => coords(n.nodeId).y + 100),
                          ) * zoom,
                      }}
                    >
                      <div
                        style={{
                          transform: 'scale(' + zoom + ')',
                          transformOrigin: '0 0',
                        }}
                      >
                        <svg width="4200" height="4200" aria-hidden="true">
                          {g.edges.map((e) => {
                            const a = coords(e.sourceNodeId),
                              b = coords(e.targetNodeId)
                            return (
                              <path
                                key={e.edgeId}
                                stroke="#49af9c"
                                strokeWidth="2"
                                fill="none"
                                d={
                                  'M' +
                                  (a.x + 85) +
                                  ' ' +
                                  (a.y + 72) +
                                  ' V' +
                                  (a.y + 86) +
                                  ' H' +
                                  (b.x + 85) +
                                  ' V' +
                                  b.y
                                }
                              />
                            )
                          })}
                        </svg>
                        {g.nodes.map((n) => {
                          const e = g.edges.find(
                              (x) => x.targetNodeId === n.nodeId,
                            ),
                            p = coords(n.nodeId)
                          return (
                            <button
                              key={n.nodeId}
                              className="wf-node"
                              style={{ left: p.x, top: p.y }}
                              aria-pressed={selected === n.nodeId}
                              onClick={() => select(n.nodeId)}
                            >
                              <small>
                                {e
                                  ? e.sourceNodeId === 'decision'
                                    ? e.sortOrder
                                      ? 'ELSE'
                                      : 'MATCH'
                                    : e.sourceNodeId + ' / ' + (e.sortOrder + 1)
                                  : n.nodeId === 'flow'
                                    ? 'START'
                                    : 'UNLINKED'}
                              </small>
                              <strong>{n.name}</strong>
                              <small>{n.nodeType}</small>
                            </button>
                          )
                        })}
                      </div>
                    </div>
                  </div>
                  <p>
                    Approval permits draft preparation only. A person reviews
                    the proposal separately.
                  </p>
                  <details open={delta.length > 0}>
                    <summary>Semantic changes · {delta.length}</summary>
                    {delta.map((v, i) => (
                      <p key={i}>{v}</p>
                    ))}
                  </details>
                  {d && (
                    <small>
                      Definition {key(d)} · token {d.optimisticVersion} · plan{' '}
                      {snapshot.planDigest || 'refresh to verify'}
                    </small>
                  )}
                </div>
                <aside>
                  <h3>Inspector · {selected}</h3>
                  {node && (
                    <>
                      <label>
                        Step name
                        <input
                          disabled={!writable}
                          maxLength={80}
                          value={node.name}
                          onChange={(e) => updateNode({ name: e.target.value })}
                        />
                      </label>
                      <p>{node.nodeType} · v1</p>
                      {Object.entries(node.configValues.bindings ?? {}).map(
                        ([k, r]) => (
                          <p key={k}>
                            {r.source} {r.key} → {k}
                          </p>
                        ),
                      )}
                      {selected === 'flow' && (
                        <button
                          disabled={!writable}
                          onClick={() =>
                            edit({
                              edges: ports(g, !reversed(g)).filter((p) =>
                                g.edges.some(
                                  (e) => e.targetNodeId === p.targetNodeId,
                                ),
                              ),
                            })
                          }
                        >
                          Reverse read order
                        </button>
                      )}
                      {node.configValues.waitSpec && (
                        <label>
                          Approval timeout (s)
                          <input
                            type="number"
                            min={1}
                            max={86400}
                            disabled={!writable}
                            value={
                              node.configValues.waitSpec.timeoutMillis / 1000
                            }
                            onChange={(e) =>
                              updateNode({
                                configValues: {
                                  ...node.configValues,
                                  waitSpec: {
                                    kind: 'APPROVAL',
                                    timeoutMillis:
                                      Number(e.target.value) * 1000,
                                  },
                                },
                              })
                            }
                          />
                        </label>
                      )}
                      {node.configValues.predicate && (
                        <label>
                          Match evidence.decision
                          <select
                            disabled={!writable}
                            value={JSON.parse(
                              node.configValues.predicate.expectedJson,
                            )}
                            onChange={(e) => {
                              const next = {
                                ...g,
                                nodes: g.nodes.map((n) =>
                                  n === node
                                    ? {
                                        ...n,
                                        configValues: {
                                          ...n.configValues,
                                          predicate: {
                                            ...node.configValues.predicate!,
                                            expectedJson: JSON.stringify(
                                              e.target.value,
                                            ),
                                          },
                                        },
                                      }
                                    : n,
                                ),
                              }
                              edit({
                                ...next,
                                edges: ports(next, reversed(g)).filter((p) =>
                                  g.edges.some(
                                    (x) => x.targetNodeId === p.targetNodeId,
                                  ),
                                ),
                              })
                            }}
                          >
                            <option>INTEREST</option>
                            <option>EXCLUDE</option>
                          </select>
                        </label>
                      )}
                      <p>Layout only</p>
                      <nav>
                        {[
                          [-20, 0, '←'],
                          [20, 0, '→'],
                          [0, -20, '↑'],
                          [0, 20, '↓'],
                        ].map(([x, y, label]) => (
                          <button
                            key={label}
                            onClick={() => shift(Number(x), Number(y))}
                          >
                            {label}
                          </button>
                        ))}
                      </nav>
                      <button
                        disabled={!writable}
                        onClick={() => {
                          edit({
                            nodes: g.nodes.filter((n) => n !== node),
                            edges: g.edges.filter(
                              (e) =>
                                e.sourceNodeId !== selected &&
                                e.targetNodeId !== selected,
                            ),
                          })
                          const positions = { ...canvas.positions }
                          delete positions[selected]
                          draw({ ...canvas, positions })
                        }}
                      >
                        Remove step
                      </button>
                    </>
                  )}
                  <h3>Input roles</h3>
                  {g.parameters.map((p) => (
                    <label key={p.parameterId}>
                      {p.type} · {p.parameterId}
                      <input
                        disabled={!writable}
                        maxLength={80}
                        value={p.name}
                        onChange={(e) =>
                          edit({
                            parameters: g.parameters.map((x) =>
                              x === p ? { ...x, name: e.target.value } : x,
                            ),
                          })
                        }
                      />
                    </label>
                  ))}
                  <label>
                    Default proposal title
                    <input
                      disabled={!writable}
                      maxLength={100}
                      value={
                        g.parameters.find((p) => p.parameterId === 'title')
                          ?.defaultValueRef ?? ''
                      }
                      onChange={(e) =>
                        edit({
                          parameters: g.parameters.map((x) =>
                            x.parameterId === 'title'
                              ? { ...x, defaultValueRef: e.target.value }
                              : x,
                          ),
                        })
                      }
                    />
                  </label>
                  <p>
                    Interest → reviewed proposal
                    <br />
                    Exclusion → pinned evidence
                  </p>
                </aside>
              </div>
            )}
          </>
        )}
      </fieldset>
      <Packages
        scope={scope}
        snapshot={dirty ? undefined : snapshot}
        openingDisabled={busy || uncertain}
        opened={openReceipt}
      />
    </section>
  )
}
