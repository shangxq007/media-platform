/**
 * Executable example. Bundle with `npm run --silent build:transition-template -- --outfile=<path>`.
 * Run the bundle with Node, `preview input.json plan.json`, then `apply plan.json`.
 */
import { createHash, randomUUID } from 'node:crypto'
import { readFile, writeFile } from 'node:fs/promises'
import { projectSnapshotJson } from '../src/product/timeline/timeline-projection'
import { planVideoTransitionBatch, readVideoTransitionRecipe } from '../src/product/timeline/transition-paste-plan'
import { readCutRoleBinding } from '../src/product/timeline/template-cut-binding'

const format = 'transition-template-plan-v1'
const usage = 'Usage: node transition-template.mjs preview INPUT.json PLAN.json | apply PLAN.json\n'
  + '       node transition-template.mjs role-preview TEMPLATE.json BINDINGS.json PLAN.json\n'
  + '       node transition-template.mjs role-apply TEMPLATE.json BINDINGS.json PLAN.json\n'
  + 'Set MEDIA_PLATFORM_API_ORIGIN and MEDIA_PLATFORM_ACCESS_TOKEN. Retry with the same saved plan and binding.'
const digest = value => typeof value === 'string' && /^[a-f0-9]{64}$/.test(value)

function field(value, name) {
  if (typeof value !== 'string' || !value.trim()) throw new Error(name + ' is required')
  return value
}

function identity(input) {
  return { tenantId: field(input?.tenantId, 'tenantId'), projectId: field(input?.projectId, 'projectId') }
}

function batchEndpoint({ tenantId, projectId }) {
  return '/api/tenants/' + encodeURIComponent(tenantId) + '/projects/' + encodeURIComponent(projectId)
    + '/timeline-operations/batch/v2'
}

function configuredOrigin() {
  const url = new URL(field(process.env.MEDIA_PLATFORM_API_ORIGIN, 'MEDIA_PLATFORM_API_ORIGIN'))
  const loopback = ['127.0.0.1', 'localhost', '[::1]'].includes(url.hostname)
  if (!(url.protocol === 'https:' || (url.protocol === 'http:' && loopback))
      || url.username || url.password || url.search || url.hash || url.pathname !== '/') {
    throw new Error('Use an HTTPS origin, or an HTTP loopback origin for local verification')
  }
  return url.origin
}

function transport(origin, token) {
  return async (path, request, ifMatch) => {
    const headers = { Authorization: 'Bearer ' + token, Accept: 'application/json' }
    if (request) headers['Content-Type'] = 'application/json'
    if (ifMatch) headers['If-Match'] = ifMatch
    const http = await fetch(origin + path, { method: request ? 'POST' : 'GET', headers,
      body: request ? JSON.stringify(request) : undefined, redirect: 'error', signal: AbortSignal.timeout(30_000) })
    const raw = await http.text()
    const response = http.headers.get('content-type')?.includes('json') ? JSON.parse(raw) : null
    return { path, status: http.status, request: request ?? null, ifMatch: ifMatch ?? null, response }
  }
}

function publish(event) {
  console.log(JSON.stringify(event))
  if (event.status < 200 || event.status >= 300) process.exitCode = 1
}

const loadJson = async file => JSON.parse(await readFile(file, 'utf8'))

async function main(args) {
  const [action, first, second, third] = args
  if (args.length === 1 && action === '--help') { console.log(usage); return }
  const roleMode = action === 'role-preview' || action === 'role-apply'
  const previewing = action === 'preview' || action === 'role-preview'
  if (!(roleMode ? args.length === 4 : (action === 'preview' && args.length === 3)
      || (action === 'apply' && args.length === 2))) throw new Error(usage)
  const origin = configuredOrigin()
  const token = field(process.env.MEDIA_PLATFORM_ACCESS_TOKEN, 'MEDIA_PLATFORM_ACCESS_TOKEN')
  if (!/^[A-Za-z0-9._~+/-]+=*$/.test(token)) throw new Error('MEDIA_PLATFORM_ACCESS_TOKEN must be a bearer token')
  const send = transport(origin, token)

  const claim = roleMode ? readCutRoleBinding(await loadJson(first), await loadJson(second)) : null
  const roleConfirmation = claim && {
    resolvedRole: claim.resolvedRole,
    bindingFingerprint: createHash('sha256').update(JSON.stringify(claim)).digest('hex'),
  }
  const input = roleMode && previewing ? claim.scope : await loadJson(roleMode ? third : first)
  const planFile = roleMode ? third : second
  const scope = identity(input)
  const endpoint = batchEndpoint(scope)
  const fail = message => { throw new Error(claim ? 'Role "' + claim.resolvedRole.role + '": ' + message : message) }
  const publishPinFailure = event => publish(claim ? { ...event, role: claim.resolvedRole.role } : event)

  if (previewing) {
    const baseRevisionId = field(input.baseRevisionId, 'baseRevisionId')
    const baseContentHash = field(input.baseContentHash, 'baseContentHash')
    const project = encodeURIComponent(scope.projectId), revision = encodeURIComponent(baseRevisionId)
    const pin = await send('/api/timeline-git/products/' + project + '/revisions/' + revision)
    if (pin.status !== 200) { publishPinFailure(pin); return }
    if (pin.response?.productId !== scope.projectId || pin.response?.revisionId !== baseRevisionId
        || pin.response?.timelineContentHash !== baseContentHash) fail('pinned revision identity or content hash did not match')
    const snapshot = await send('/api/render/projects/' + project + '/timeline/revisions/' + revision + '/snapshot')
    if (snapshot.status !== 200) { publishPinFailure(snapshot); return }
    if (snapshot.response?.revisionId !== baseRevisionId || typeof snapshot.response?.canonicalTimelineJson !== 'string') {
      fail('pinned snapshot identity did not match')
    }
    const base = projectSnapshotJson(snapshot.response.canonicalTimelineJson)
    let operations
    try {
      operations = planVideoTransitionBatch(base.tracks, base.transitions, claim?.recipe ?? readVideoTransitionRecipe(input.transition),
        claim ? [claim.resolvedRole] : input.targets, randomUUID)
    } catch (error) {
      fail(error instanceof Error ? error.message : 'could not plan the selected cut')
    }
    const request = { batchId: randomUUID(), baseRevisionId, baseContentHash, operations }
    const result = await send(endpoint + '/preview', request)
    if (result.status === 200) {
      const preview = result.response
      if (preview?.status !== 'PLANNED' || !digest(preview.batchDigest) || preview.batchId !== request.batchId
          || preview.baseRevisionId !== baseRevisionId || preview.baseContentHash !== baseContentHash) {
        throw new Error('Preview did not return the digest for this pinned request')
      }
      const plan = { format, apiOrigin: origin, ...scope, request, batchDigest: preview.batchDigest, ...(roleConfirmation ?? {}) }
      await writeFile(planFile, JSON.stringify(plan, null, 2) + '\n', { flag: 'wx', mode: 0o600 })
    }
    if (result.status !== 200 && result.status >= 200 && result.status < 300) {
      throw new Error('Preview returned an unexpected success status')
    }
    publish(roleConfirmation ? { ...result, ...roleConfirmation } : result)
  } else {
    if (input.format !== format || input.apiOrigin !== origin || !digest(input.batchDigest)
        || !Array.isArray(input.request?.operations) || input.request.operations.length === 0) {
      throw new Error('Apply requires a saved Preview plan for this origin')
    }
    if (!claim && (input.resolvedRole || input.bindingFingerprint)) {
      throw new Error('Use role-apply with the original template and binding for a role Preview')
    }
    if (claim && (input.bindingFingerprint !== roleConfirmation.bindingFingerprint
        || JSON.stringify(input.resolvedRole) !== JSON.stringify(roleConfirmation.resolvedRole)
        || scope.tenantId !== claim.scope.tenantId || scope.projectId !== claim.scope.projectId
        || input.request.baseRevisionId !== claim.scope.baseRevisionId
        || input.request.baseContentHash !== claim.scope.baseContentHash)) {
      fail('the binding, template or revision changed. Preview again before applying.')
    }
    const { request, batchDigest } = input
    const result = await send(endpoint + '/apply', request, '"' + batchDigest + '"')
    if (result.status === 200 || result.status === 201) {
      const receipt = result.response
      if (receipt?.batchId !== request.batchId || receipt.batchDigest !== batchDigest
          || receipt.baseRevisionId !== request.baseRevisionId || receipt.targetRefId !== 'main') {
        throw new Error('Apply receipt did not match the saved Preview plan')
      }
    }
    if (![200, 201].includes(result.status) && result.status >= 200 && result.status < 300) {
      throw new Error('Apply returned an unexpected success status')
    }
    publish(roleConfirmation ? { ...result, ...roleConfirmation } : result)
  }
}

try { await main(process.argv.slice(2)) }
catch (error) {
  console.error(error instanceof Error ? error.message : 'Transition template failed')
  process.exitCode = 1
}
