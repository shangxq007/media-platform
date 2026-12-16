import { versionlessApi } from '../../api/app/versionless-api'
import { sessionBoundRequest } from '../../api/oidc-transport'

export function request<T>(
  path: string,
  method = 'GET',
  data?: unknown,
  headers?: Record<string, string>,
) {
  return sessionBoundRequest<T>((config) =>
    versionlessApi.request<T>({ ...config, method, url: path, data, headers }),
  )
}
export type Scope = { tenant: string; project: string; workspace: string }
export const paths = ({ tenant, project }: Scope) => {
  const home = '/tenants/' + encodeURIComponent(tenant)
  const root = home + '/projects/' + encodeURIComponent(project)
  return {
    root,
    defs: home + '/workflow-definitions',
    flows: root + '/creative-workflows',
  }
}
type Source = { source: 'INPUT' | 'RESULT'; key: string }
type Config = {
  id: string
  kind: string
  bindings?: Record<string, Source>
  waitSpec?: { kind: string; timeoutMillis: number }
  predicate?: { comparison: string; left: Source; expectedJson: string }
}
type Step = {
  nodeId: string
  nodeType: string
  name: string
  configSchemaRef: string
  configValues: Config
  inputDeclarations: unknown[]
  outputDeclarations: unknown[]
  errorPolicy: string
}
type Edge = {
  edgeId: string
  sourceNodeId: string
  targetNodeId: string
  sortOrder: number
  conditionRef: string
}
type Parameter = {
  parameterId: string
  name: string
  type: string
  schemaRef: string
  required: boolean
  defaultValueRef: string | null
}
export type Graph = {
  name: string
  description: string
  nodes: Step[]
  edges: Edge[]
  parameters: Parameter[]
  trigger: { triggerType: string }
}
export type Definition = Graph & {
  tenantId: string
  createdBy: string
  definitionId: string
  versionNumber: number
  schemaVersion: number
  status: string
  projectId: string
  optimisticVersion: number
}
export type Snapshot = {
  definition: Definition
  planDigest?: string
  editableProfile: boolean
}
export type Point = { x: number; y: number }
export type Canvas = { revision: number; positions: Record<string, Point> }

const input = (key: string): Source => ({ source: 'INPUT', key })
const result = (key: string): Source => ({ source: 'RESULT', key })
const parameter = (
  parameterId: string,
  name: string,
  type: string,
  defaultValueRef: string | null = null,
): Parameter => ({
  parameterId,
  name,
  type,
  schemaRef: 'creative.v1',
  required: true,
  defaultValueRef,
})
export const blank = (): Graph => ({
  name: '',
  description: 'creative.v1/' + crypto.randomUUID(),
  nodes: [],
  edges: [],
  trigger: { triggerType: 'MANUAL' },
  parameters: [
    parameter('mark', 'Evidence', 'SourceMark'),
    parameter('target', 'Placement', 'CreativeTarget'),
    parameter('title', 'Proposal title', 'Text', 'Untitled edit'),
  ],
})

export const palette = [
  ['flow', 'SEQUENCE', 'Ordered steps', 20, 25],
  ['evidence', 'READ_MARK', 'Read mark', 20, 136],
  ['placement', 'READ_TARGET', 'Read target', 20, 247],
  ['decision', 'CHOICE', 'Match decision', 232, 136],
  ['review', 'SEQUENCE', 'Review path', 444, 25],
  ['gate', 'WAIT', 'Human approval', 444, 136],
  ['draft', 'PREPARE_PROPOSAL', 'Proposal output', 444, 247],
  ['index', 'RETURN_MARK', 'Evidence output', 232, 359],
] as const
export function makeStep(id: string): Step {
  const row = palette.find((r) => r[0] === id)
  if (!row) throw Error('Unsupported step')
  const [, kind, name] = row
  const config: Config = { id, kind }
  if (id === 'evidence') config.bindings = { mark: input('mark') }
  if (id === 'placement') config.bindings = { target: input('target') }
  if (id === 'index') config.bindings = { mark: result('evidence') }
  if (id === 'draft')
    config.bindings = {
      mark: result('evidence'),
      target: result('placement'),
      title: input('title'),
    }
  if (id === 'decision')
    config.predicate = {
      comparison: 'EQUAL',
      left: result('evidence.decision'),
      expectedJson: '"INTEREST"',
    }
  if (id === 'gate')
    config.waitSpec = { kind: 'APPROVAL', timeoutMillis: 600000 }
  return {
    nodeId: id,
    nodeType: kind,
    name,
    configSchemaRef: 'workflow.node.v2',
    configValues: config,
    inputDeclarations: [],
    outputDeclarations: [],
    errorPolicy: 'FAIL',
  }
}

export function ports(g: Graph, reverse = false): Edge[] {
  const exclude =
    g.nodes.find((n) => n.nodeId === 'decision')?.configValues.predicate
      ?.expectedJson === '"EXCLUDE"'
  const groups: Record<string, string[]> = {
    flow: reverse
      ? ['placement', 'evidence', 'decision']
      : ['evidence', 'placement', 'decision'],
    decision: exclude ? ['index', 'review'] : ['review', 'index'],
    review: ['gate', 'draft'],
  }
  return Object.entries(groups).flatMap(([sourceNodeId, list]) =>
    list.map((targetNodeId, sortOrder) => ({
      sourceNodeId,
      targetNodeId,
      sortOrder,
      conditionRef: '',
      edgeId: 'to-' + targetNodeId,
    })),
  )
}
export const reversed = (g: Graph) =>
  g.edges.some((e) => e.targetNodeId === 'placement' && e.sortOrder === 0)
export function check(g: Graph): [string, string] | undefined {
  if (!g.name.trim()) return ['name', 'Name this workflow']
  if (
    g.parameters.some((p) => !p.name.trim() || p.defaultValueRef?.trim() === '')
  )
    return ['name', 'Name each role and give the proposal a default title']
  for (const [id, , name] of palette) {
    const node = g.nodes.find((n) => n.nodeId === id)
    if (!node) return [id, 'Add ' + name]
    if (!node.name.trim()) return [id, 'Name ' + name]
    if (id === 'gate') {
      const seconds = (node.configValues.waitSpec?.timeoutMillis ?? 0) / 1000
      if (!Number.isInteger(seconds) || seconds < 1 || seconds > 86400)
        return [id, 'Choose 1–86400 whole seconds']
    }
  }
  for (const p of ports(g, reversed(g))) {
    if (
      !g.edges.some(
        (e) =>
          e.sourceNodeId === p.sourceNodeId &&
          e.targetNodeId === p.targetNodeId &&
          e.sortOrder === p.sortOrder,
      )
    )
      return [
        p.targetNodeId,
        'Connect ' + p.sourceNodeId + ' → ' + p.targetNodeId,
      ]
  }
}
export function documentOf(d: Graph): Graph {
  const { name, description, nodes, edges, parameters, trigger } = d
  return { name, description, nodes, edges, parameters, trigger }
}
// Edge execution order is explicit in sortOrder. JDBC can return the same
// edges in a different sequence. Keep all fields and every other array order.
export function sameContent(left: Graph, right: Graph) {
  function content(value: Graph) {
    const doc = documentOf(value)
    return JSON.stringify(
      {
        ...doc,
        edges: [...doc.edges].sort(
          (a, b) =>
            a.sortOrder - b.sortOrder ||
            (a.edgeId < b.edgeId ? -1 : a.edgeId > b.edgeId ? 1 : 0),
        ),
        trigger: { referenceId: null, referenceVersion: null, ...doc.trigger },
      },
      (_, item) =>
        item && typeof item === 'object' && !Array.isArray(item)
          ? Object.fromEntries(
              Object.keys(item)
                .sort()
                .map((key) => [key, item[key]]),
            )
          : item,
    )
  }
  return content(left) === content(right)
}

export function changes(a: Graph, b: Graph) {
  const diff: string[] = []
  if (a.name !== b.name) diff.push(a.name + ' → ' + b.name)
  for (const p of b.parameters) {
    const old = a.parameters.find((x) => x.parameterId === p.parameterId)
    if (old?.name !== p.name || old?.defaultValueRef !== p.defaultValueRef)
      diff.push(
        p.parameterId +
          ' · ' +
          (old?.name ?? '—') +
          ' ' +
          (old?.defaultValueRef ?? '') +
          ' → ' +
          p.name +
          ' ' +
          (p.defaultValueRef ?? ''),
      )
  }
  for (const n of b.nodes) {
    const prev = a.nodes.find((x) => x.nodeId === n.nodeId)
    if (!prev) diff.push('Added ' + n.name)
    else {
      if (n.name !== prev.name) diff.push(prev.name + ' → ' + n.name)
      const x = prev.configValues,
        y = n.configValues
      if (x.waitSpec?.timeoutMillis !== y.waitSpec?.timeoutMillis)
        diff.push(
          'Timeout ' +
            x.waitSpec?.timeoutMillis +
            ' → ' +
            y.waitSpec?.timeoutMillis +
            ' ms',
        )
      if (x.predicate?.expectedJson !== y.predicate?.expectedJson)
        diff.push(
          'Condition ' +
            x.predicate?.expectedJson +
            ' → ' +
            y.predicate?.expectedJson,
        )
      if (JSON.stringify(x.bindings) !== JSON.stringify(y.bindings))
        diff.push('Ports changed at ' + n.name)
    }
  }
  for (const n of a.nodes)
    if (!b.nodes.some((x) => x.nodeId === n.nodeId))
      diff.push('Removed ' + n.name)
  const edges = (g: Graph) =>
    g.edges
      .map(
        (e) =>
          e.sourceNodeId + ' ' + (e.sortOrder + 1) + ' → ' + e.targetNodeId,
      )
      .sort()
      .join(', ')
  if (edges(a) !== edges(b)) diff.push('Order · ' + edges(b))
  return diff
}

// A save receipt carries no reviewed plan. Only a catalog read may supply one.
export function unplannedDefinition(definition: Definition): Snapshot {
  return { definition, editableProfile: true }
}

export function publishedReference(snapshot: Snapshot) {
  const { definition, planDigest } = snapshot
  if (!planDigest) throw new Error('Refresh the workflow before binding inputs')
  return { definitionId: definition.definitionId, version: definition.versionNumber, planDigest }
}

export function workflowPlan(snapshot: Snapshot) {
  return { key: crypto.randomUUID(), ...publishedReference(snapshot), maxCalls: 0, maxCharge: 0 }
}

export function workflowControl(run: { workflowPlanDigest: string }, action: string, stepId?: string) {
  const { workflowPlanDigest: planDigest } = run
  if (!planDigest) throw new Error('Refresh the run before making a decision')
  return { action, planDigest, stepId, releaseId: crypto.randomUUID() }
}
