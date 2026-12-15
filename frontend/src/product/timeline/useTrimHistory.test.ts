import { act, cleanup, renderHook } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { getOidcSessionKey } from '../../auth/oidcClient'
import { FormalRenderAPI } from '../../api/formal-render'
import type { CanonicalHeadReference } from './gateways'
import { contentHash, projectId, revisionId, timelineId } from './types'
import { useTrimHistory } from './useTrimHistory'

vi.mock('../../auth/oidcClient', () => ({
  getOidcSessionKey: vi.fn(),
  subscribeOidcSessionRetirement: () => () => {},
}))

const scope = JSON.stringify(['workspace-1', 'tenant-1', 'project-1', 'main'])
const historyKey = 'nle-replacement-history-v1:' + JSON.stringify(['oidc-session-1', scope])
const base: CanonicalHeadReference = {
  projectId: projectId('project-1'), timelineId: timelineId('timeline-1'), revisionId: revisionId('previous'),
  contentHash: contentHash('A'.repeat(43) + '='),
}
const accepted = { ...base, revisionId: revisionId('accepted'), contentHash: contentHash('B'.repeat(42) + 'A=') }
const access = { blocked: false, canStart: () => true, claim: () => true, release: () => {} }

async function mount(initialHead: CanonicalHeadReference | null, viewScope = scope, refId?: string) {
  const readback = vi.fn(async () => undefined)
  const hook = renderHook(({ head }) => useTrimHistory(viewScope, head, 'tenant-1', access, false, readback, refId),
    { initialProps: { head: initialHead } })
  await act(async () => {}) // Resolve the OIDC continuity key as on a mounted tab.
  return hook
}

async function leavePendingReceipt(kind: 'shot rendition' | 'audio crossfade' | 'replace voiceover' | 'constant rate' | 'dissolve' | 'transition replacement' | 'transition paste' | 'transition removal' | 'chapter-entry transition' | 'cut suggestion' | 'photo framing' | 'photo easing' | 'subtitle animation' = 'transition replacement') {
  const hook = await mount(base)
  act(() => hook.result.current.observeHead(base))
  act(() => {
    hook.result.current.recordEdit(base.revisionId, base.contentHash, accepted, kind)
    const stored = sessionStorage.getItem(historyKey)
    expect(stored).not.toBeNull()
    expect(JSON.parse(stored!)).toMatchObject({ scope, head: accepted.revisionId, hash: accepted.contentHash,
      verified: false, revisions: [base.revisionId, accepted.revisionId], edits: [kind], cursor: 1 })
  })
  // A failed GET calls no observeHead, and a prior or cached projection is not proof.
  expect(hook.result.current.can('Undo')).toBe(false)
  hook.unmount()
}

describe('confirmed edit recovery across refresh', () => {
  beforeEach(() => {
    sessionStorage.clear()
    vi.mocked(getOidcSessionKey).mockResolvedValue('oidc-session-1')
  })
  afterEach(() => {
    cleanup()
    sessionStorage.clear()
    vi.restoreAllMocks()
  })

  it.each(['shot rendition', 'audio crossfade', 'replace voiceover', 'constant rate', 'dissolve', 'transition replacement', 'transition paste', 'transition removal', 'chapter-entry transition', 'cut suggestion', 'photo framing', 'photo easing', 'subtitle animation'] as const)('persists the pending %s receipt and activates it only after exact authoritative HEAD', async kind => {
    const write = vi.spyOn(FormalRenderAPI, 'commitBatch')
    const restore = vi.spyOn(FormalRenderAPI, 'previewRestore')
    await leavePendingReceipt(kind)
    const tab = await mount(null)
    tab.rerender({ head: accepted })
    expect(tab.result.current.can('Undo')).toBe(false)
    act(() => tab.result.current.observeHead(accepted))
    expect(tab.result.current.can('Undo')).toBe(true)
    expect(tab.result.current.kindFor('Undo')).toBe(kind)
    expect(tab.result.current.can('Redo')).toBe(false)
    expect(write).not.toHaveBeenCalled()
    expect(restore).not.toHaveBeenCalled()
  })

  it.each([
    ['newer revision', { ...accepted, revisionId: revisionId('newer') }],
    ['same ID with a different hash', { ...accepted, contentHash: base.contentHash }],
  ] as const)('retires a pending receipt after reading a %s', async (_case, other) => {
    await leavePendingReceipt()
    const tab = await mount(other)
    act(() => tab.result.current.observeHead(other))
    expect(tab.result.current.can('Undo')).toBe(false)
    expect(sessionStorage.getItem(historyKey)).toBeNull()
    tab.rerender({ head: accepted })
    act(() => tab.result.current.observeHead(accepted))
    expect(tab.result.current.can('Undo')).toBe(false)
  })

  it.each([
    ['other session', scope, undefined, 'oidc-session-2'],
    ['other workspace', JSON.stringify(['workspace-2', 'tenant-1', 'project-1', 'main']), undefined, 'oidc-session-1'],
    ['other tenant', JSON.stringify(['workspace-1', 'tenant-2', 'project-1', 'main']), undefined, 'oidc-session-1'],
    ['other project', JSON.stringify(['workspace-1', 'tenant-1', 'project-2', 'main']), undefined, 'oidc-session-1'],
    ['other branch', JSON.stringify(['workspace-1', 'tenant-1', 'project-1', 'alt']), 'alt', 'oidc-session-1'],
  ] as const)('does not adopt a replacement receipt from an %s', async (_case, viewScope, refId, session) => {
    await leavePendingReceipt()
    vi.mocked(getOidcSessionKey).mockResolvedValue(session)
    const tab = await mount(accepted, viewScope, refId)
    act(() => tab.result.current.observeHead(accepted))
    expect(tab.result.current.can('Undo')).toBe(false)
  })
})
