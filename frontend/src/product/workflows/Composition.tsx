import { useEffect, useState } from 'react'
import { request, type Graph } from './graph'

type Step = Graph['nodes'][number]
type Port = {
  acceptsDefault?: boolean
  name: string
  type: string
  source: 'INPUT' | 'RESULT'
}
type Action = {
  kind: string
  label: string
  inputs: Port[]
  output: string
  maximum: number
}
type Profile = {
  schema: string
  maximumNodes: number
  minimumSeconds: number
  maximumSeconds: number
  actions: Action[]
}

export function node(kind: string, name: string): Step {
  const id = crypto.randomUUID()
  return {
    nodeId: id,
    nodeType: kind,
    name,
    configSchemaRef: 'workflow.node.v2',
    configValues: { id, kind },
    inputDeclarations: [],
    outputDeclarations: [],
    errorPolicy: 'FAIL',
  }
}

export function ordered(): Graph {
  return {
    name: '',
    description: 'creative.v2/' + crypto.randomUUID(),
    trigger: { triggerType: 'MANUAL' },
    nodes: [node('SEQUENCE', 'Ordered steps')],
    parameters: [],
    edges: [],
  }
}

export const composed = (g?: Graph) =>
  !!g &&
  (g.parameters.some((p) => p.schemaRef === 'creative.v2') ||
    (g.parameters.length === 0 && g.description?.startsWith('creative.v2/')))

function children(g: Graph) {
  return [...g.edges]
    .sort((a, b) => a.sortOrder - b.sortOrder)
    .map((e) => g.nodes.find((n) => n.nodeId === e.targetNodeId)!)
}

export function editable(g: Graph) {
  const root = g.nodes.find((n) => n.nodeType === 'SEQUENCE')
  return (
    root &&
    g.edges.every((e) => e.sourceNodeId === root.nodeId) &&
    g.nodes.filter((n) => n.nodeType === 'SEQUENCE').length === 1
  )
}

export function checkSteps(g: Graph): [string, string] | undefined {
  if (!g.name.trim()) return ['name', 'Name this workflow']
  if (g.nodes.length < 2)
    return ['name', 'Add a typed read and connect its output']
  const seen = new Set<string>()
  for (const n of children(g)) {
    if (!n.name.trim()) return [n.nodeId, 'Name each step']
    for (const ref of Object.values(n.configValues.bindings ?? {})) {
      if (ref.source === 'RESULT' && !seen.has(ref.key))
        return [n.nodeId, 'Connect an earlier result to ' + n.name]
    }
    seen.add(n.nodeId)
  }
}

export function Composition({
  graph,
  flows,
  edit,
  writable,
}: {
  graph: Graph
  flows: string
  edit: (v: Partial<Graph>) => void
  writable: boolean
}) {
  const [profile, setProfile] = useState<Profile>()
  const [failed, fail] = useState(false)
  useEffect(() => {
    let active = true
    request<Profile>(flows + '/profile')
      .then((value) => {
        if (value.schema !== 'creative.v2') throw Error('Unsupported profile')
        if (active) setProfile(value)
      })
      .catch(() => {
        if (active) fail(true)
      })
    return () => {
      active = false
    }
  }, [flows])
  if (!profile)
    return (
      <p role="status">
        {failed
          ? 'Creative actions unavailable. Check project access.'
          : 'Reading creative actions…'}
      </p>
    )
  const root = graph.nodes.find((x) => x.nodeType === 'SEQUENCE')!
  const steps = children(graph)
  const action = (n: Step) =>
    profile.actions.find((x) => x.kind === n.nodeType)!
  const defaultFor = (n: Step, p: Port) =>
    p.acceptsDefault
      ? (graph.parameters.find(
          (x) => x.parameterId === n.configValues.bindings?.[p.name]?.key,
        )?.defaultValueRef ?? null)
      : null
  function replace(list: Step[]) {
    const parameters = list.flatMap((n) =>
      action(n)
        .inputs.filter((p) => p.source === 'INPUT')
        .map((p) => ({
          parameterId: n.configValues.bindings![p.name].key,
          name: n.name,
          type: p.type,
          schemaRef: profile!.schema,
          required: defaultFor(n, p) === null,
          defaultValueRef: defaultFor(n, p),
        })),
    )
    edit({
      nodes: [root, ...list],
      parameters,
      edges: list.map((n, sortOrder) => ({
        sourceNodeId: root.nodeId,
        targetNodeId: n.nodeId,
        sortOrder,
        conditionRef: '',
        edgeId: 'edge-' + n.nodeId,
      })),
    })
  }
  function add(a: Action) {
    const n = node(a.kind, a.label)
    if (a.kind === 'WAIT')
      n.configValues.waitSpec = { kind: 'APPROVAL', timeoutMillis: 600000 }
    n.configValues.bindings = Object.fromEntries(
      a.inputs.map((p) => {
        const eligible = steps.filter((s) => action(s).output === p.type)
        const key =
          p.source === 'INPUT'
            ? crypto.randomUUID()
            : eligible.length === 1
              ? eligible[0].nodeId
              : ''
        return [p.name, { source: p.source, key }]
      }),
    )
    replace([...steps, n])
  }
  return (
    <fieldset disabled={!writable} aria-label="Ordered composition">
      <p>
        Read local evidence or inspect a pinned occurrence. Only reviewed
        choices can prepare a proposal.
      </p>
      <nav>
        {profile.actions
          .filter((a) => a.kind !== 'SEQUENCE')
          .map((a) => (
            <button
              key={a.kind}
              disabled={
                graph.nodes.length >= profile.maximumNodes ||
                steps.filter((n) => n.nodeType === a.kind).length >= a.maximum
              }
              onClick={() => add(a)}
            >
              + {a.label}
            </button>
          ))}
      </nav>
      <ol>
        {steps.map((n, index) => {
          const a = action(n)
          const update = (after: Step) =>
            replace(steps.map((x) => (x === n ? after : x)))
          const config = n.configValues
          return (
            <li key={n.nodeId}>
              <strong>
                {a.label} → {a.output}
              </strong>
              <label>
                Step {index + 1} name
                <input
                  id={'wf-' + n.nodeId}
                  value={n.name}
                  maxLength={80}
                  onChange={(e) => update({ ...n, name: e.target.value })}
                />
              </label>
              {a.inputs
                .filter((p) => p.acceptsDefault)
                .map((p) => (
                  <label key={p.name}>
                    Optional default for {p.name} (leave blank to require a
                    value)
                    <input
                      maxLength={80}
                      value={defaultFor(n, p) ?? ''}
                      onChange={(ev) => {
                        const fallback = ev.target.value
                        edit({
                          parameters: graph.parameters.map((x) =>
                            x.parameterId === config.bindings?.[p.name]?.key
                              ? {
                                  ...x,
                                  defaultValueRef: fallback || null,
                                  required: !fallback,
                                }
                              : x,
                          ),
                        })
                      }}
                    />
                  </label>
                ))}
              {a.inputs
                .filter((p) => p.source === 'RESULT')
                .map((p) => (
                  <label key={p.name}>
                    {p.type} for step {index + 1}
                    <select
                      value={config.bindings?.[p.name]?.key ?? ''}
                      onChange={(e) =>
                        update({
                          ...n,
                          configValues: {
                            ...config,
                            bindings: {
                              ...config.bindings,
                              [p.name]: {
                                source: 'RESULT',
                                key: e.target.value,
                              },
                            },
                          },
                        })
                      }
                    >
                      <option value="">Choose an earlier result</option>
                      {steps
                        .slice(0, index)
                        .filter((x) => action(x).output === p.type)
                        .map((x) => (
                          <option key={x.nodeId} value={x.nodeId}>
                            {steps.indexOf(x) + 1} · {x.name}
                          </option>
                        ))}
                    </select>
                  </label>
                ))}
              {config.waitSpec && (
                <label>
                  Review deadline (seconds)
                  <input
                    type="number"
                    min={profile.minimumSeconds}
                    max={profile.maximumSeconds}
                    value={config.waitSpec.timeoutMillis / 1000}
                    onChange={(e) =>
                      update({
                        ...n,
                        configValues: {
                          ...config,
                          waitSpec: {
                            kind: 'APPROVAL',
                            timeoutMillis: Number(e.target.value) * 1000,
                          },
                        },
                      })
                    }
                  />
                </label>
              )}
              <button
                disabled={!index}
                onClick={() =>
                  replace([
                    ...steps.slice(0, index - 1),
                    n,
                    steps[index - 1],
                    ...steps.slice(index + 1),
                  ])
                }
              >
                Move earlier
              </button>
              <button onClick={() => replace(steps.filter((x) => x !== n))}>
                Remove step
              </button>
            </li>
          )
        })}
      </ol>
    </fieldset>
  )
}
