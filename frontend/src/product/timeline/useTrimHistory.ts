import { useCallback, useEffect, useRef, useState } from 'react'
import { getOidcSessionKey, subscribeOidcSessionRetirement } from '../../auth/oidcClient'
import { adoptedParent } from '../../api/creative-recipes'
import { FormalRenderAPI } from '../../api/formal-render'
import type { SemanticBatch } from '../../contracts/semantic-batch.generated'
import type { CanonicalHeadReference, EditorCommandAccess } from './gateways'

type Direction = 'Undo' | 'Redo'
const editKinds = ['shared proposal', 'creative recipe', 'picture layer', 'source mask', 'match cut', 'trim', 'split', 'ripple delete', 'ripple insert', 'roll', 'slip', 'slide', 'opacity', 'position', 'scale', 'gain',
  'picture animation', 'spatial transform', 'audio fades', 'subtitle', 'subtitle animation', 'dissolve', 'wipe', 'push', 'audio crossfade', 'replace voiceover', 'shot rendition', 'transition replacement', 'transition duration', 'transition paste', 'transition removal', 'chapter-entry transition', 'cut suggestion', 'suggestion batch', 'rough cut', 'editorial template', 'portrait composition', 'animated reveal', 'constant rate', 'freeze frame', 'photo framing', 'photo easing', 'photo placement'] as const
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

const canResumeHistory = (edits: readonly EditKind[]) => edits.includes('dissolve') || edits.includes('shared proposal') || edits.includes('creative recipe') || edits.includes('picture animation') || edits.includes('spatial transform') || edits.includes('picture layer') || edits.includes('source mask') || edits.includes('match cut') || edits.includes('transition replacement') || edits.includes('transition duration') || edits.includes('transition paste') || edits.includes('transition removal') || edits.includes('chapter-entry transition') || edits.includes('cut suggestion') || edits.includes('suggestion batch') || edits.includes('rough cut') || edits.includes('editorial template') || edits.includes('portrait composition') || edits.includes('animated reveal') || edits.includes('constant rate') || edits.includes('freeze frame') || edits.includes('photo framing') || edits.includes('photo easing') || edits.includes('subtitle animation')

function readReplacementHistory(key: string, scope: string): History | null {
  try {
    const saved = JSON.parse(sessionStorage.getItem(key) ?? 'null')
    if (saved?.scope !== scope || typeof saved.head !== 'string' || typeof saved.hash !== 'string'
        || !Array.isArray(saved.revisions) || !Array.isArray(saved.edits)
        || saved.revisions.length !== saved.edits.length + 1 || !saved.revisions.every((id: unknown) => typeof id === 'string' && !!id)
        || !saved.edits.every((kind: EditKind) => editKinds.includes(kind)) || !canResumeHistory(saved.edits)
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
    const { projectId, revisionId, contentHash } = observed.head
    const request = new AbortController()
    void adoptedParent(projectId, revisionId, contentHash, request.signal).then(parent => {
      if (!parent || request.signal.aborted || latestHistory.current?.scope === scope || liveSessionKey.current !== sessionKey) return
      updateHistory({ scope, head: revisionId, hash: contentHash, verified: true,
        revisions: [parent, revisionId], edits: ['creative recipe'], cursor: 1 })
    }).catch(() => { /* History remains available through the revision browser. */ })
    return () => request.abort()
  }, [historyScopeKey, observed, scope, sessionKey, updateHistory])

  function acceptHistory(next: History | null) {
    // The receipt is already authoritative for the write, not for the current HEAD.
    // Persist synchronously before the caller starts the fallible HEAD read.
    if (sessionKey && liveSessionKey.current !== sessionKey) return
    if (historyScopeKey) {
      writeReplacementHistory(historyScopeKey, next && canResumeHistory(next.edits) ? next : null)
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
