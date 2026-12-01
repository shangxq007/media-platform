import { act, cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { gardenExpoRoughCut, type SourcePreflight } from '../../api/garden-expo-rough-cut'
import { RoughCutSourcePreflight } from './RoughCutSourcePreflight'
import { rational } from './trim'
import type { TimelineProjection } from './timeline-projection'

vi.mock('../../api/garden-expo-rough-cut', () => ({ gardenExpoRoughCut: { preflight: vi.fn() } }))

const pin = { projectId: 'project', baseRevisionId: 'r1', baseContentHash: 'pinned' }
const t = (value: number) => rational(BigInt(value), 1n)
const timeline = { tracks: [{ type: 'VIDEO', trackId: 'main', clips: ['a', 'b'].map(clipId => ({
  clipId, start: t(0), sourceStart: t(6), sourceEnd: t(27),
})) }] } as unknown as TimelineProjection

function response(clipId: string, baseRevisionId = 'r1'): SourcePreflight {
  const range = { sourceIn: '6/1', sourceOut: '27/1' }
  return { ...pin, baseRevisionId, trackId: 'main', clipId, role: 'INTERVIEW', savedRange: range, requestedRange: range,
    videoStreamId: clipId + ':0', audioStreamId: clipId + ':1', eligible: true, issue: null, usableIntervals: [range] }
}

afterEach(() => { cleanup(); vi.resetAllMocks() })

describe('rough-cut source preflight', () => {
  it('retires old clip and range reads, including the first visit back to the same clip', async () => {
    const reads: ((value: SourcePreflight) => void)[] = []
    const check = vi.mocked(gardenExpoRoughCut.preflight)
    check.mockImplementation(() => new Promise(resolve => reads.push(resolve)))
    render(<RoughCutSourcePreflight pin={pin} timeline={timeline} onLocate={vi.fn()} />)
    fireEvent.click(screen.getByRole('button', { name: 'Open source preflight' }))
    const clip = screen.getByLabelText('Preflight clip')
    fireEvent.change(clip, { target: { value: '["main","b"]' } })
    fireEvent.change(clip, { target: { value: '["main","a"]' } })
    expect(check.mock.calls.map(call => call[2].aborted)).toEqual([true, true, false])
    await act(async () => { reads[0](response('a')); reads[1](response('b')) })
    expect(screen.queryByText('Eligible for this use.')).toBeNull()
    await act(async () => { reads[2](response('a')) })
    expect(screen.getByText('Selected video stream a:0')).toBeTruthy()
    fireEvent.change(screen.getByLabelText('Preflight source out'), { target: { value: '21' } })
    expect(screen.queryByText('Selected video stream a:0')).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: 'Inspect range' }))
    expect(check.mock.lastCall?.[1]).toMatchObject({ clipId: 'a', sourceIn: '6/1', sourceOut: '21/1' })
    fireEvent.click(screen.getByRole('button', { name: 'Close source preflight' }))
    expect(check.mock.lastCall?.[2].aborted).toBe(true)
  })

  it('locates the current pinned clip without writing or changing its range', async () => {
    const check = vi.mocked(gardenExpoRoughCut.preflight).mockResolvedValue(response('a'))
    const locate = vi.fn()
    render(<RoughCutSourcePreflight pin={pin} timeline={timeline} onLocate={locate} />)
    fireEvent.click(screen.getByRole('button', { name: 'Open source preflight' }))
    await screen.findByText('Eligible for this use.')
    fireEvent.click(screen.getByRole('button', { name: 'Locate clip' }))
    expect(locate).toHaveBeenCalledWith(expect.objectContaining({ trackId: 'main', clipId: 'a', sourceStart: t(6), sourceEnd: t(27) }))
    expect(check).toHaveBeenCalledTimes(1)
  })
})
