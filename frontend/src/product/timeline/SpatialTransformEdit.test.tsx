import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { SpatialTransformEdit, type SpatialDraft } from './SpatialTransformEdit'
import { centerPivot } from './spatial-geometry'
import { IDENTITY_VIDEO_EFFECT, IDENTITY_VIDEO_TRANSFORM, type ProjectedClip } from './timeline-projection'
import { rational } from './trim'
import { contentHash, projectId, revisionId, timelineId } from './types'

afterEach(cleanup)

function editor() {
  const zero = rational(0n, 1n), one = rational(1n, 1n)
  const clip: ProjectedClip = { clipId: 'incoming', trackId: 'picture', artifactId: 'source',
    contentDigest: 'digest', mediaStreamId: 'video', direction: 'FORWARD', rate: one,
    start: zero, end: one, sourceStart: zero, sourceEnd: one, effect: IDENTITY_VIDEO_EFFECT,
    transform: { ...IDENTITY_VIDEO_TRANSFORM, scaleX: 1, scaleY: 0.75, pivot: centerPivot } }
  const show = vi.fn<(draft: SpatialDraft | null) => void>()
  render(<SpatialTransformEdit clip={clip} aspect={1} cursor={zero} canvas={{ current: null }}
    inspect={vi.fn()} show={show} tenant="tenant" disabled={false} readback={vi.fn()} onAccepted={vi.fn()}
    head={{ projectId: projectId('project'), timelineId: timelineId('timeline'), revisionId: revisionId('head'),
      contentHash: contentHash('A'.repeat(43) + '=') }}
    access={{ blocked: false, canStart: () => true, claim: () => true, release: vi.fn() }} />)
  fireEvent.click(screen.getByText('Edit spatial transform'))
  const field = (axis: string) => screen.getByLabelText<HTMLInputElement>('Video scale ' + axis)
  const change = (axis: string, value: string) => fireEvent.change(field(axis), { target: { value } })
  const pair = () => ['X', 'Y'].map(axis => Number(field(axis).value))
  return { field, change, pair, show }
}

it.each(['0.00001', '0.000002'])('recovers starting proportions after rounding at %s', tiny => {
  const { change, pair, show } = editor()
  for (let cycle = 0; cycle < 3; cycle++) {
    change('X', tiny)
    change('X', '1')
    expect(pair()).toEqual([1, 0.75])
    change('Y', tiny)
    change('Y', '0.75')
    expect(show.mock.lastCall?.[0]?.transform).toMatchObject({ scaleX: 1, scaleY: 0.75 })
  }
})

it('keeps decimal text editable through zero, a trailing point and deletion', () => {
  const { field, change, pair } = editor()
  for (const value of ['', '0', '0.']) {
    change('X', value)
    expect(field('X').value).toBe(value)
    expect(screen.getByText<HTMLButtonElement>('Preview spatial transform').disabled).toBe(true)
  }
  change('X', '0.50')
  expect(field('X').value).toBe('0.50')
  expect(pair()).toEqual([0.5, 0.375])
  fireEvent.keyDown(field('X'), { key: 'Enter' })
  expect(field('X').value).toBe('0.5')
  expect(screen.getByText<HTMLButtonElement>('Preview spatial transform').disabled).toBe(false)
})

it('rebases only for a new proportion or a new draft', () => {
  const { change, pair } = editor()
  fireEvent.click(screen.getByLabelText('Lock aspect ratio'))
  change('Y', '0.3')
  fireEvent.click(screen.getByLabelText('Lock aspect ratio'))
  change('X', '0.000002')
  change('X', '0.5')
  expect(pair()).toEqual([0.5, 0.15])
  fireEvent.click(screen.getByText('Discard spatial draft'))
  fireEvent.click(screen.getByText('Edit spatial transform'))
  change('X', '0.5')
  expect(pair()).toEqual([0.5, 0.375])
  fireEvent.click(screen.getByText('Reset static transform'))
  change('X', '0.5')
  expect(pair()).toEqual([0.5, 0.5])
})
