import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { Button, Input } from '../../components/design-system'
import { proposalLibrary } from '../../api/creative-proposals'
import { recipeTemplates, primitives, recipeLibrary, type CaptureSlot, type RecipeRequest, type RecipeReview, type RecipeVersion } from '../../api/creative-recipes'
import type { EditorCommandAccess, CanonicalHeadReference } from './gateways'
import type { TimelineProjection } from './timeline-projection'
import { verifySavedSnapshotContent } from './snapshot-integrity'
import { formatRational } from './trim'

interface Props {
  head: CanonicalHeadReference; tenant: string; timeline: TimelineProjection; disabled: boolean; access: EditorCommandAccess
  drawCandidate: (value: { revisionId: string; canonicalTimelineJson: string; kind: 'recipe' } | null) => void
  accepted: (base: string, hash: string, receipt: { revisionId: string; contentHash: string }) => void
  readback: () => Promise<unknown>
}
interface DraftReview { request: RecipeRequest; result: RecipeReview; version: RecipeVersion }
const identity = (r: RecipeVersion) => r.recipeId + '/' + r.version
const blank = (): CaptureSlot => ({ slot: '', clipId: '', edits: [] })
function detail(error: unknown) {
  const failure = error as { response?: { data?: { detail?: string }; status?: number }; message?: string }
  return failure.response?.data?.detail || failure.message || 'Request failed'
}

export function CreativeRecipePanel({ head, tenant, timeline, access, disabled, accepted, readback, drawCandidate }: Props) {
  const api = useMemo(() => recipeLibrary(tenant, head.projectId), [tenant, head.projectId])
  const [open, setOpen] = useState(false)
  const [catalog, setCatalog] = useState<Awaited<ReturnType<typeof api.capabilities>>>()
  const [versions, setVersions] = useState<RecipeVersion[]>([])
  const [name, setName] = useState('')
  const [slots, setSlots] = useState<CaptureSlot[]>([blank()])
  const [packages, setPackages] = useState<Awaited<ReturnType<typeof recipeTemplates>>>([])
  const [packageDigest, choosePackage] = useState('')
  const [selected, setSelected] = useState('')
  const [choices, setChoices] = useState<Record<string,string>>({})
  const [destination, setDestination] = useState('')
  const [review, setReview] = useState<DraftReview>()
  const [busy, setBusy] = useState(false)
  const [message, setMessage] = useState('')
  const read = useRef<AbortController | null>(null)
  const sequence = useRef(0)
  const version = versions.find(v => identity(v) === selected)
  const matches = packages.filter(x => x.recipeId === version?.recipeId && x.version === version.version
    && x.digest === 'sha256:' + version.contentDigest)
  const chosen = matches.find(x => x.source.pin.contentDigest === packageDigest)
  const local = version?.ownerProjectId === head.projectId && !version.archived
  const clips = timeline.tracks.filter(t => t.type === 'VIDEO').flatMap(t => t.clips)
  const locked = disabled || access.blocked || busy
  useEffect(() => {
    if (!open) return
    const request = new AbortController()
    void recipeTemplates(tenant, head.projectId, request.signal)
      .then(rows => { if (!request.signal.aborted) setPackages(rows) })
      .catch(() => { if (!request.signal.aborted) setPackages([]) })
    void api.capabilities(request.signal).then(value => { if (!request.signal.aborted) setCatalog(value) }).catch(error => { if (!request.signal.aborted) setMessage(detail(error)) })
    void api.list(request.signal).then(rows => { if (!request.signal.aborted) setVersions(rows) })
      .catch(error => { if (!request.signal.aborted) setMessage(detail(error)) })
    return () => request.abort()
  }, [api, open, tenant, head.projectId])
  useLayoutEffect(() => () => { sequence.current++; read.current?.abort() }, [head.revisionId, head.contentHash, disabled, access.blocked])
  useLayoutEffect(() => {
    if (!review || !open || disabled || access.blocked) return
    drawCandidate({ revisionId: review.request.baseRevisionId, canonicalTimelineJson: review.result.preview.canonicalTimelineJson, kind: 'recipe' })
    return () => drawCandidate(null)
  }, [review, open, disabled, access.blocked, drawCandidate])
  useLayoutEffect(() => {
    if (disabled || access.blocked) setReview(undefined)
  }, [disabled, access.blocked])
  function retire() {
    sequence.current++; read.current?.abort(); setReview(undefined); setMessage('')
  }
  function updateSlot(index: number, value: Partial<CaptureSlot>) {
    retire(); setSlots(old => old.map((s,i) => i === index ? { ...s, ...value } : s))
  }
  async function manage(operation: () => Promise<unknown>) {
    if (!access.canStart() || busy) return
    retire(); setBusy(true)
    try { await operation(); setVersions(await api.list()) }
    catch (error) { setMessage(detail(error)) }
    finally { setBusy(false) }
  }
  async function save(prior?: RecipeVersion) {
    const saved = await api.save({ name, slots, expectedVersion: prior?.version ?? 0,
      baseRevisionId: head.revisionId, baseContentHash: head.contentHash }, prior)
    choosePackage(''); setSelected(identity(saved)); setChoices({}); setMessage('Saved ' + saved.name + ' v' + saved.version)
  }
  async function preview() {
    if (!version || version.archived || !access.canStart()) return
    retire()
    const request = new AbortController()
    const visit = sequence.current
    read.current = request
    try {
      const bindings = version.definition.slots.map(slot => {
        const clip = clips.find(c => c.clipId === choices[slot.name])
        if (!clip) throw new Error('Choose a picture for ' + slot.name)
        return { slot: slot.name, clipId: clip.clipId, artifactId: clip.artifactId, contentDigest: clip.contentDigest, streamId: clip.mediaStreamId }
      })
      const body = { batchId: crypto.randomUUID(), refId: 'main', baseRevisionId: head.revisionId,
        baseContentHash: head.contentHash, contentDigest: version.contentDigest, bindings }
      const result = await api.preview(version, body, request.signal)
      const matches = await verifySavedSnapshotContent(result.preview.canonicalTimelineJson, result.preview.finalCandidateHash)
      if (request.signal.aborted || sequence.current !== visit) return
      if (!matches) throw new Error('Preview content hash mismatch. Reopen the pinned revision.')
      if (identity(result.recipe) !== selected || result.recipe.contentDigest !== version.contentDigest
          || result.preview.batchId !== body.batchId || result.preview.baseRevisionId !== body.baseRevisionId
          || result.preview.baseContentHash !== body.baseContentHash || result.expansion.bindings.length !== bindings.length
          || !result.expansion.bindings.every(({ placement },i) => Object.entries(bindings[i]).every(([k,v]) => placement[k as keyof typeof placement] === v)))
        throw new Error('The server response does not match the reviewed version and placements.')
      setReview({ version, request: body, result })
    } catch (error) { if (!request.signal.aborted) setMessage(detail(error)) }
  }
  async function confirm() {
    if (!review || busy || !access.claim()) return
    setBusy(true)
    try {
      const { request, result } = review
      const receipt = await api.apply(review.version, request, result.preview.batchDigest)
      if (receipt.batchId !== request.batchId || receipt.batchDigest !== result.preview.batchDigest
          || receipt.baseRevisionId !== request.baseRevisionId || receipt.newContentHash !== result.preview.finalCandidateHash)
        throw new Error('Could not verify the edit receipt. Retry the reviewed request.')
      if (!receipt.replayed) accepted(request.baseRevisionId, request.baseContentHash, { revisionId: receipt.newRevisionId, contentHash: receipt.newContentHash })
      setReview(undefined); setMessage((receipt.replayed ? 'Recovered revision ' : 'Accepted revision ') + receipt.newRevisionId)
      await readback()
    } catch (error) {
      const status = (error as { response?: { status?: number } }).response?.status
      if (status && status >= 400 && status < 500 && status !== 429) setReview(undefined)
      setMessage(status ? detail(error) : 'Confirmation response unavailable. Retry the same confirmation or reopen project history to check the outcome.')
    } finally { setBusy(false); access.release() }
  }
  const options = clips.map(c => <option key={c.clipId} value={c.clipId}>{c.trackId} / {c.clipId} · [{formatRational(c.start)}, {formatRational(c.end)}) s</option>)
  return <section className="ff-nle-cut-detail" aria-label="Creative recipe library">
    <Button type="button" aria-expanded={open} onClick={() => { retire(); setOpen(v => !v) }}>Creative recipes</Button>
    {open && <fieldset disabled={locked} className="space-y-2">
      <label>Recipe version <select aria-label="Recipe version" value={selected} onChange={e => { retire(); choosePackage(''); setSelected(e.target.value); setChoices({}) }}>
        <option value="">Choose a version</option>{versions.map(v => <option key={identity(v)} value={identity(v)}>{v.name} · v{v.version}{v.archived ? ' · archived' : ''}</option>)}
      </select></label>
      {catalog && <details><summary>Picture editing capabilities</summary>
        <p>{catalog.slot} · {catalog.clock}</p>
        {catalog.definitions.map(definition => <details key={definition.id}><summary>{definition.id} · v{definition.version}</summary>
          <pre>{JSON.stringify(definition.parameters,null,2)}</pre></details>)}
        <p>{catalog.formalOutput}</p>
      </details>}
      {!versions.length && <p>No project recipes available.</p>}
      <details><summary>Save authored settings</summary>
        <label>Recipe name <Input value={name} maxLength={120} onChange={e => { retire(); setName(e.target.value) }} /></label>
        {slots.map((slot,i) => <fieldset key={i}><legend>Source slot {i+1}</legend>
          <label>Slot name <Input value={slot.slot} maxLength={48} onChange={e => updateSlot(i,{slot:e.target.value})} /></label>
          <label>Source placement <select aria-label="Source placement" value={slot.clipId} onChange={e => updateSlot(i,{clipId:e.target.value})}>
            <option value="">Choose a placement</option>{options}</select></label>
          {primitives.map(p => <label key={p}><input type="checkbox" checked={slot.edits.includes(p)} onChange={e =>
            updateSlot(i,{edits:primitives.filter(value => value === p ? e.target.checked : slot.edits.includes(value))})} />{p}</label>)}
          {slots.length > 1 && <Button type="button" onClick={() => { retire(); setSlots(rows => rows.filter((_,n) => n !== i)) }}>Remove slot</Button>}
        </fieldset>)}
        <Button type="button" disabled={slots.length >= 8} onClick={() => { retire(); setSlots(rows => [...rows,blank()]) }}>Add source slot</Button>
        <Button type="button" disabled={!name.trim()} onClick={() => void manage(() => save())}>Save new recipe</Button>
        {local && version && <Button type="button" disabled={!name.trim()} onClick={() => void manage(() => save(version))}>Publish new version</Button>}
      </details>
      {version && <>
        <p>{version.name} · v{version.version} · <code>{version.contentDigest}</code></p>
        {matches.length > 0 && <label>Workflow template <select aria-label="Workflow template" value={packageDigest}
          onChange={e => { retire(); choosePackage(e.target.value) }}>
          <option value="">Manual recipe only</option>
          {matches.map(({source}) => <option key={source.pin.contentDigest} value={source.pin.contentDigest}>
            {source.pin.assetId} · v{source.pin.version}</option>)}
        </select></label>}
        {chosen && <p>Workflow {chosen.source.workflowId} · v{chosen.source.workflowVersion} · {chosen.source.workflowDigest}
          <br />{chosen.actions?.join(' · ')}<br />Manual proposal only. No workflow started or approved.</p>}
        {version.definition.slots.map(slot => <div key={slot.name}>
          <label>{slot.name} destination <select aria-label={slot.name + ' destination'} value={choices[slot.name] ?? ''} onChange={e => {
            retire(); setChoices(old => ({ ...old, [slot.name]:e.target.value }))
          }}><option value="">Choose a placement</option>{options}</select></label>
          <p>{slot.edits.map(e => e.primitive.toLowerCase()).join(' → ')} · authored duration {slot.authoredDuration} s · preserve local key times</p>
        </div>)}
        <Button type="button" disabled={version.archived} onClick={() => void preview()}>Preview recipe</Button>
        {local && <details><summary>Manage recipe access</summary>
          <p>Access applies to every version of this recipe, including future versions. Archiving closes all versions to new adoptions. Existing edits stay in their projects.</p>
          <label>Destination project ID <Input value={destination} onChange={e => { retire(); setDestination(e.target.value) }} /></label>
          <Button type="button" disabled={!destination} onClick={() => void manage(() => api.grant(version,destination,true))}>Grant recipe use</Button>
          <Button type="button" disabled={!destination} onClick={() => void manage(() => api.grant(version,destination,false))}>Revoke recipe use</Button>
          <Button type="button" onClick={() => void manage(() => api.archive(version))}>Archive recipe</Button>
        </details>}
      </>}
      {review && <><ol aria-label="Reviewed recipe operations">{review.result.expansion.operations.map((op,i) => <li key={i}>{op.target.clipId} · {op.definitionId} v{op.version}
        <details><summary>Reviewed parameters</summary><pre>{JSON.stringify(op.parameters,null,2)}</pre></details></li>)}</ol>
        <p>Candidate content <code>{review.result.preview.finalCandidateHash}</code></p>
        <Button type="button" onClick={() => void manage(async () => {
          const r = review.request
          const saved = await proposalLibrary(tenant,head.projectId).save({ title:review.version.name,refId:'main',
            baseRevisionId:r.baseRevisionId,baseContentHash:r.baseContentHash,recipe:{ recipeId:review.version.recipeId,
              version:review.version.version,contentDigest:r.contentDigest,bindings:r.bindings, ...(chosen ? {template: chosen.source} : {}) },adjustments:[] },'MANUAL')
          setMessage('Saved shared proposal ' + saved.proposalId + ' v' + saved.version)
        })}>Save bound recipe as proposal</Button>
        {!chosen && <Button type="button" onClick={() => void confirm()}>Confirm recipe</Button>}</>}
      {message && <p role="status">{message}</p>}
    </fieldset>}
  </section>
}
