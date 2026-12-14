import { act, cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, expect, it } from 'vitest'
import { createClip, createTrack } from '../model/timeline'
import { useTimelineStore } from '../store/timelineStore'
import { TimelineCanvas } from './TimelineCanvas'

const initial = useTimelineStore.getState()
afterEach(() => {
  cleanup()
  useTimelineStore.setState(initial, true)
})

it('renders an arriving track and adjacent clips without committing a selection', () => {
  const { track, layout } = createTrack('v', 'Video track', 'video')
  const first = createClip('one', 'v', 'First clip', 'video', 0, 3, 'asset-a')
  const second = createClip('two', 'v', 'Second clip', 'video', 3, 3, 'asset-b')
  const history = initial.commandHistory.totalExecuted
  render(<TimelineCanvas />)
  act(() => initial.setTimeline({
    trackOrder: ['v'], tracks: { v: { ...track, clipIds: ['one', 'two'] } },
    clips: { one: first, two: second }, layouts: { v: layout }, duration: 6,
  }))
  fireEvent.click(screen.getByText('First clip'))
  expect(useTimelineStore.getState().selectedClipId).toBe('one')
  fireEvent.click(screen.getByText('Second clip'))
  expect(useTimelineStore.getState().selectedClipId).toBe('two')
  const trim = screen.getByLabelText('Trim end of Second clip')
  for (const event of ['escape', 'pointercancel', 'blur', 'click']) {
    fireEvent.mouseDown(trim, { clientX: 100 })
    if (event !== 'click') fireEvent.mouseMove(window, { clientX: 80 })
    if (event === 'escape') fireEvent.keyDown(window, { key: 'Escape' })
    if (event === 'pointercancel') fireEvent.pointerCancel(window)
    if (event === 'blur') fireEvent.blur(window)
    fireEvent.mouseUp(window)
    expect(useTimelineStore.getState().timeline.clips.two.timing.end).toBe(6)
    expect(useTimelineStore.getState().commandHistory.totalExecuted).toBe(history)
  }
})
