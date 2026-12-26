import { useCallback, useEffect, useRef, useState } from 'react'
import { getOidcSessionKey, subscribeOidcSessionRetirement } from '../../auth/oidcClient'
import { timelineQueryGateway } from '../../api/app/timeline-query.gateway'
import { revisionId } from './types'
import type { RevisionEditReceipt } from './gateways'
import { FormalRenderAPI } from '../../api/formal-render'
import type { SemanticBatch } from '../../contracts/semantic-batch.generated'
import type { CanonicalHeadReference, EditorCommandAccess } from './gateways'

type Direction = 'Undo' | 'Redo'
const editKinds = ['dialogue range', 'delete', 'audio mix', 'effect', 'move', 'shared proposal', 'creative recipe', 'picture layer', 'source mask', 'match cut', 'trim', 'split', 'ripple delete', 'ripple insert', 'roll', 'slip', 'slide', 'opacity', 'position', 'scale', 'gain',
  'picture animation', 'spatial transform', 'audio fades', 'subtitle', 'subtitle animation', 'dissolve', 'wipe', 'push', 'audio crossfade', 'replace voiceover', 'picture update', 'shot rendition', 'transition replacement', 'transition duration', 'transition paste', 'transition removal', 'chapter-entry transition', 'cut suggestion', 'suggestion batch', 'rough cut', 'editorial template', 'portrait composition', 'animated reveal', 'constant rate', 'freeze frame', 'photo framing', 'photo easing', 'photo placement'] as const
type EditKind = typeof editKinds[number]
interface History {
  scope: string
  head: string
  hash: string
  verified: boolean
  revisions: readonly string[]
  edits: readonly EditKind[]
  cursor: number
}
interface Attempt {
  history: History
  direction: Direction
  cursor: number
  body: SemanticBatch
  digest: string
}

function readReplacementHistory(key: string, scope: string): History | null {
  try {
    const saved = JSON.parse(sessionStorage.getItem(key) ?? 'null')
    if (saved?.scope !== scope || typeof saved.head !== 'string' || typeof saved.hash !== 'string'
        || !Array.isArray(saved.revisions) || !Array.isArray(saved.edits)
        || saved.revisions.length !== saved.edits.length + 1 || !saved.revisions.every((id: unknown) => typeof id === 'string' && !!id)
        || !saved.edits.every((kind: EditKind) => editKinds.includes(kind)) || !saved.edits.length
        || !Number.isInteger(saved.cursor) || saved.cursor < 0 || saved.cursor >= saved.revisions.length) return null
    return saved
  } catch { return null }
}

function writeReplacementHistory(key: string, history: History | null) {
  try {
    if (history) sessionStorage.setItem(key, JSON.stringify(history))
    else sessionStorage.removeItem(key)
  } catch { /* Confirmed in-memory undo/redo still works without storage. */ }
}

function matchesHead(history: History, head: CanonicalHeadReference) {
  return history.head === head.revisionId && history.hash === head.contentHash
}

function receiptKind(trace: RevisionEditReceipt): EditKind | undefined {
  if (trace.batchId.startsWith('p-') && trace.creativeRecipe) return 'shared proposal'
  if (trace.creativeRecipe) return 'creative recipe'
  switch (trace.steps[0]?.definitionId) {
    case 'timeline.delete': return 'delete'
    case 'audio.gain.set': return 'audio mix'
    case 'timeline.clip.effect.set':
    case 'timeline.clip.effect.remove': return 'effect'
    case 'timeline.subtitle.cue.set':
    case 'timeline.subtitle.cue.remove': return 'subtitle'
    case 'timeline.clip.picture-channels.set': return 'picture animation'
    case 'timeline.clip.opacity.keyframes.set': return 'opacity'
    case 'timeline.clip.position.keyframes.set': return 'position'
    case 'timeline.clip.scale.keyframes.set': return 'scale'
    case 'timeline.move': return trace.steps.every(step => step.definitionId === 'timeline.move') ? 'move' : undefined
    case 'timeline.clip.relocate': return 'move'
    case 'timeline.clip.split': return 'split'
    case 'timeline.trim': return 'trim'
    case 'timeline.clip.picture-source.replace': return 'picture update'
    case 'timeline.clip.shot-rendition.replace': return 'shot rendition'
    case 'timeline.clip.voiceover.replace': return 'replace voiceover'
    case 'timeline.temporal.set-rate': return 'constant rate'
    case 'timeline.transition.audio-crossfade.create':
    case 'timeline.transition.audio-crossfade.update':
    case 'timeline.transition.audio-crossfade.delete': return 'audio crossfade'
  }
}

// Recover only the caller's contiguous editing history. A restore is a cursor move
// only when its exact source is an adjacent state in this verified chain.
async function recoverHistory(scope: string, head: CanonicalHeadReference, signal: AbortSignal): Promise<History | null> {
  const chain: { id:string; trace:RevisionEditReceipt }[] = []
  let id: string = head.revisionId
  while (chain.length < 24 && !signal.aborted) {
    const result = await timelineQueryGateway.getRevision(head.projectId, revisionId(id))
    if (!result.ok || !result.value.authoredByCaller) break
    const { revision, editReceipt: trace } = result.value
    if (!trace || revision.id !== id || revision.isMerge || trace.baseRevisionId !== revision.parentRevisionId
        || (!chain.length && trace.finalCandidateHash !== head.contentHash)
        || (!receiptKind(trace) && !trace.sourceRevisionId)) break
    chain.unshift({ id, trace })
    id = trace.baseRevisionId
  }
  const revisions = [id]
  const edits: EditKind[] = []
  let cursor = 0
  for (const item of chain) {
    if (item.trace.sourceRevisionId) {
      const target = revisions.indexOf(item.trace.sourceRevisionId)
      if (target < 0 || Math.abs(target - cursor) !== 1) {
        revisions.splice(0, revisions.length, item.id); edits.length = 0; cursor = 0
      } else cursor = target
    } else {
      revisions.splice(cursor + 1, revisions.length, item.id)
      edits.splice(cursor, edits.length, receiptKind(item.trace)!)
      cursor++
    }
  }
  return edits.length ? { scope, head:head.revisionId, hash:head.contentHash, verified:true, revisions, edits, cursor } : null
}

export function useTrimHistory(scope: string, head: CanonicalHeadReference | null, tenant: string | null | undefined,
  access: EditorCommandAccess, disabled: boolean, readback: () => Promise<CanonicalHeadReference | undefined>,
  refId?: string) {
  const [history, setHistory] = useState<History | null>(null)
  const latestHistory = useRef<History | null>(null)
  const updateHistory = useCallback((next: History | null) => {
    latestHistory.current = next
    setHistory(next)
  }, [])
  const [observed, setObserved] = useState<{ scope: string; head: CanonicalHeadReference } | null>(null)
  const [sessionKey, setSessionKey] = useState<string | null>(null)
  const liveSessionKey = useRef<string | null>(null)
  const historyScopeKey = sessionKey && tenant && !refId ? 'nle-replacement-history-v1:' + JSON.stringify([sessionKey, scope]) : null
  const [retry, setRetry] = useState<Attempt | null>(null)
  const [busy, setBusy] = useState(false)
  const [message, setMessage] = useState('')
  const [failed, setFailed] = useState(false)
  const inFlight = useRef<AbortController | null>(null)
  useEffect(() => () => inFlight.current?.abort(), [])
  const active = head && history?.verified && history.scope === scope && matchesHead(history, head)
    ? history : null

  useEffect(() => {
    let pending = true
    if (!refId) void getOidcSessionKey().then(key => {
      if (pending) {
        liveSessionKey.current = key
        setSessionKey(key)
      }
    })
    const unsubscribe = subscribeOidcSessionRetirement(() => {
      pending = false
      liveSessionKey.current = null
      setSessionKey(null); updateHistory(null); setObserved(null)
    })
    return () => { pending = false; unsubscribe() }
  }, [refId, updateHistory])

  useEffect(() => {
    // Only a successful authority read can adopt or retire a persisted receipt.
    // A newer in-memory acceptance must not be compared with an older observation.
    if (!historyScopeKey || liveSessionKey.current !== sessionKey || observed?.scope !== scope
        || latestHistory.current?.scope === scope) return
    const saved = readReplacementHistory(historyScopeKey, scope)
    if (saved && matchesHead(saved, observed.head)) {
      updateHistory({ ...saved, verified: true })
      return
    }
    if (saved) writeReplacementHistory(historyScopeKey, null)
    const request = new AbortController()
    void recoverHistory(scope, observed.head, request.signal).then(recovered => {
      if (!recovered || request.signal.aborted || latestHistory.current?.scope === scope || liveSessionKey.current !== sessionKey) return
      updateHistory(recovered)
    }).catch(() => { /* History remains available through the revision browser. */ })
    return () => request.abort()
  }, [historyScopeKey, observed, scope, sessionKey, updateHistory])

  function acceptHistory(next: History | null) {
    // The receipt is already authoritative for the write, not for the current HEAD.
    // Persist synchronously before the caller starts the fallible HEAD read.
    if (sessionKey && liveSessionKey.current !== sessionKey) return
    if (historyScopeKey) {
      writeReplacementHistory(historyScopeKey, next)
    }
    updateHistory(next)
  }

  function recordEdit(base: string, baseHash: string, accepted: { revisionId: string; contentHash: string }, kind: EditKind) {
    if (base === accepted.revisionId) return
    const previous = latestHistory.current
    const prior = previous?.scope === scope && previous.head === base && previous.hash === baseHash ? previous : null
    const revisions = prior ? prior.revisions.slice(0, prior.cursor + 1) : [base]
    const edits = prior ? prior.edits.slice(0, prior.cursor) : []
    acceptHistory({ scope, head: accepted.revisionId, hash: accepted.contentHash,
      verified: false, revisions: [...revisions, accepted.revisionId], edits: [...edits, kind], cursor: revisions.length })
    setMessage('')
  }

  function observeHead(current: CanonicalHeadReference) {
    // Only call on a successful authoritative read, never on a cached or failed projection.
    setObserved({ scope, head: current })
    const previous = latestHistory.current
    if (!previous || previous.scope !== scope) return
    if (!matchesHead(previous, current)) updateHistory(null)
    else if (!previous.verified) updateHistory({ ...previous, verified: true })
  }

  function can(direction: Direction) {
    return !!active && (direction === 'Undo' ? active.cursor > 0 : active.cursor < active.revisions.length - 1)
  }

  function kindFor(direction: Direction, attempt?: Attempt): EditKind {
    const stack = attempt?.history ?? active
    return (stack && stack.edits[stack.cursor - (direction === 'Undo' ? 1 : 0)]) || (refId ? 'replace voiceover' : 'trim')
  }

  async function execute(direction: Direction, attempt?: Attempt) {
    if (inFlight.current || !tenant || !head || (!attempt && (disabled || !can(direction)))
        || (attempt && attempt.history.scope !== scope) || !access.claim()) return
    const request = new AbortController()
    inFlight.current = request
    setBusy(true); setMessage(''); setFailed(false)
    let retain = false
    try {
      if (!attempt && active) {
        const cursor = active.cursor + (direction === 'Undo' ? -1 : 1)
        const body: SemanticBatch = {
          batchId: crypto.randomUUID(), baseRevisionId: head.revisionId, baseContentHash: head.contentHash,
          ...(refId ? { refId } : {}),
          operations: [{ definitionId: 'timeline.revision.restore', version: '1.0',
            parameters: { sourceRevisionId: active.revisions[cursor] } }],
        }
        const plan = await FormalRenderAPI.previewRestore(tenant, head.projectId, body, request.signal)
        if (request.signal.aborted) return
        if (plan.noOp) {
          acceptHistory(null)
          setMessage(direction + ' did not change the timeline.')
          return
        }
        attempt = { history: active, direction, cursor, body, digest: plan.batchDigest }
      }
      if (!attempt) return
      const accepted = await FormalRenderAPI.commitBatch(tenant, head.projectId, attempt.body,
        attempt.body.baseRevisionId, attempt.digest, request.signal)
      if (request.signal.aborted) return
      setRetry(null)
      const changed = accepted.revisionId !== attempt.body.baseRevisionId
      acceptHistory(changed ? { ...attempt.history, head: accepted.revisionId, hash: accepted.contentHash,
        verified: false, cursor: attempt.cursor } : null)
      // A failed read cannot turn an accepted receipt into an uncertain write.
      const current = await readback().catch(() => undefined)
      if (changed && current?.revisionId === accepted.revisionId && current.contentHash === accepted.contentHash) {
        setMessage(direction + ' applied at revision ' + accepted.revisionId + '.')
      } else {
        setMessage(direction + ' accepted at revision ' + accepted.revisionId + '. '
          + (current ? 'The current HEAD is ' + current.revisionId + '.' : 'Reload HEAD to refresh the editor.'))
      }
    } catch (error) {
      if (request.signal.aborted) return
      const status = (error as { response?: { status?: number } })?.response?.status
      setFailed(true)
      if (status === 409 || status === 412) {
        setRetry(null); acceptHistory(null)
        setMessage(direction + ' conflict (HTTP ' + status + '). The editing head changed. Reload HEAD to continue.')
      } else if (attempt && (status === undefined || status >= 500 || status === 429)) {
        retain = true
        setRetry(attempt)
        setMessage(direction + ' could not be confirmed. Retry sends the original confirmed request.')
      } else {
        setRetry(null)
        setMessage(direction + ' was not applied' + (status ? ' (HTTP ' + status + ').' : '. Preview unavailable.'))
      }
    } finally {
      inFlight.current = null
      if (!retain) access.release()
      setBusy(false)
    }
  }
  return { recordEdit, observeHead, retry, busy, message, failed, execute, can, kindFor }
}
