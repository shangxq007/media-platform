import { act, renderHook, waitFor } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { projectShotLabels } from '../../api/project-shot-labels'
import { shotLabelKey, shotLabelsPacket, type ShotLabel } from './shot-labels'
import { useProjectShotLabels } from './useProjectShotLabels'
import { rational } from './trim'
import { DEFAULT_COMPOSITION_ASPECT } from '../../contracts/app/composition-aspect'
import { IDENTITY_VIDEO_EFFECT, IDENTITY_VIDEO_TRANSFORM, type TimelineProjection } from './timeline-projection'

const pin = { projectId: 'project', baseRevisionId: 'r1', baseContentHash: 'hash' }
const timeline: TimelineProjection = { compositionAspectRatio: DEFAULT_COMPOSITION_ASPECT,
  clips: [], audioRoutes: [], transitions: [],
  tracks: [{ name: 'Video', type: 'VIDEO', trackId: 'video', clips: [
    { clipId: 'clip', trackId: 'video', artifactId: 'asset', mediaStreamId: 'source', contentDigest: '0'.repeat(64),
      start: rational(0n, 1n), end: rational(1n, 1n), sourceStart: rational(0n, 1n), sourceEnd: rational(1n, 1n),
      rate: rational(1n, 1n), direction: 'FORWARD', transform: IDENTITY_VIDEO_TRANSFORM, effect: IDENTITY_VIDEO_EFFECT },
  ] }] }
const key = shotLabelKey('video', 'clip')
const interview: ReadonlyMap<string, ShotLabel> = new Map([[key, 'INTERVIEW']])
const other: ReadonlyMap<string, ShotLabel> = new Map([[key, 'OTHER']])
const packet = (labels: ReadonlyMap<string, ShotLabel>, base = pin) => shotLabelsPacket(base, timeline, labels)
const hold = <T,>() => {
  let finish!: (value: T) => void
  const promise = new Promise<T>(resolve => { finish = resolve })
  return { promise, finish }
}

afterEach(() => vi.restoreAllMocks())

describe('revision-bound project shot labels', () => {
  it('cannot install a late load over a newer draft or another revision', async () => {
    const active = hold<{ version: number; document: ReturnType<typeof packet> }>()
    const load = vi.spyOn(projectShotLabels, 'load').mockReturnValue(active.promise)
    const install = vi.fn()
    const hook = renderHook(({ scope }) => useProjectShotLabels(pin, scope, timeline, other, install),
      { initialProps: { scope: 'r1' } })
    act(() => { void hook.result.current.load() })
    act(() => hook.result.current.invalidateLoad())
    await act(async () => { active.finish({ version: 1, document: packet(interview) }); await active.promise })
    expect(install).not.toHaveBeenCalled()
    expect(load.mock.calls[0][1]?.aborted).toBe(true)
    expect(hook.result.current.dirty).toBe(true)

    const again = hold<{ version: number; document: ReturnType<typeof packet> }>()
    load.mockReturnValue(again.promise)
    act(() => { void hook.result.current.load() })
    hook.rerender({ scope: 'r2' })
    await act(async () => { again.finish({ version: 1, document: packet(interview) }); await again.promise })
    expect(install).not.toHaveBeenCalled()
    expect(load.mock.calls[1][1]?.aborted).toBe(true)
  })

  it('retries the frozen save and keeps the draft when the authority reports conflict', async () => {
    const command = vi.spyOn(projectShotLabels, 'save')
      .mockRejectedValueOnce(new Error('response lost'))
      .mockResolvedValueOnce({ saved: { version: 2, document: packet(interview) }, conflict: true })
    const install = vi.fn()
    const hook = renderHook(() => useProjectShotLabels(pin, 'r1', timeline, other, install))
    await act(async () => hook.result.current.save())
    await waitFor(() => expect(hook.result.current.retry).toBe(true))
    await act(async () => hook.result.current.save())
    expect(command.mock.calls[1][0]).toBe(command.mock.calls[0][0])
    expect(command.mock.calls[0][0].document).toEqual(packet(other))
    expect(hook.result.current.conflict).toBe(true)
    expect(hook.result.current.dirty).toBe(true)
    expect(install).not.toHaveBeenCalled()
    act(() => hook.result.current.discard())
    expect(install).toHaveBeenCalledWith(interview)
  })
})
