import { useRef, useState, type PointerEvent } from 'react'
import { add, compare, formatRational, rational, subtract, toSeconds, type Rational } from './trim'
import { cutTrackLabel, type SharedTransitionCut } from './timeline-projection'
import { TIMELINE_PIXELS_PER_SECOND } from './snapping'

export interface TransitionDurationEdit {
  identity: string
  cut: SharedTransitionCut
  transitionId: string
  savedDuration: Rational
  draftDuration: Rational | null
  framesPerSecond: number
  propose: (duration: Rational | null) => void
}

/** Round an effective pointer move onto the frame grid without changing an untouched fraction. */
export function draggedTransitionDuration(cut: Rational, duration: Rational, pixels: number, fps: number, scale = TIMELINE_PIXELS_PER_SECOND): Rational {
  if (!Number.isSafeInteger(fps) || fps <= 0 || !Number.isFinite(pixels)) return duration
  const displacement = pixels / scale
  if (Math.abs(displacement * fps) < 0.5) return duration
  const rate = BigInt(fps)
  const shiftedEnd = add(add(cut, duration), rational(BigInt(Math.round(displacement * 1_000_000)), 1_000_000n))
  const nearest = shiftedEnd.numerator <= 0n ? 0n
    : (2n * shiftedEnd.numerator * rate + shiftedEnd.denominator) / (2n * shiftedEnd.denominator)
  const first = cut.numerator * rate / cut.denominator + 1n
  return subtract(rational(nearest < first ? first : nearest, rate), cut)
}

export function TransitionDurationHandle({ pixels = TIMELINE_PIXELS_PER_SECOND, edit, top }: { pixels?: number; edit: TransitionDurationEdit; top: number }) {
  const start = useRef<{ pointer: number; x: number; duration: Rational } | null>(null)
  const [moving, setMoving] = useState<Rational | null>(null)
  const current = edit.draftDuration ?? edit.savedDuration
  const proposed = moving ?? current
  const endpoint = add(edit.cut.time, proposed)
  const label = 'Transition end on ' + cutTrackLabel(edit.cut) + ': ' + edit.cut.left.clipId + ' to ' + edit.cut.right.clipId

  function finish(event: PointerEvent<HTMLButtonElement>) {
    const gesture = start.current
    if (!gesture || gesture.pointer !== event.pointerId) return
    start.current = null
    setMoving(null)
    const duration = draggedTransitionDuration(edit.cut.time, gesture.duration, event.clientX - gesture.x, edit.framesPerSecond, pixels)
    if (compare(duration, gesture.duration) !== 0) edit.propose(compare(duration, edit.savedDuration) === 0 ? null : duration)
  }

  function discard(event?: PointerEvent<HTMLButtonElement>) {
    const gesture = start.current
    if (event && (!gesture || gesture.pointer !== event.pointerId)) return
    start.current = null
    setMoving(null)
    if (!event) edit.propose(null)
  }

  function durationAt(distance: number) {
    return draggedTransitionDuration(edit.cut.time, current, distance, edit.framesPerSecond, pixels)
  }

  return <>
    <i aria-hidden="true" className="ff-nle-transition-span" style={{
      left: toSeconds(edit.cut.time) * pixels, top: top + 11,
      width: toSeconds(proposed) * pixels,
    }} />
    <button type="button" aria-label={label} title={label}
      className="ff-nle-transition-end" data-transition-end={edit.transitionId}
      style={{ left: toSeconds(endpoint) * pixels, top }}
      onPointerDown={event => {
        if (event.button !== 0 || !event.isPrimary || start.current) return
        event.currentTarget.focus()
        start.current = { pointer: event.pointerId, x: event.clientX, duration: current }
        event.currentTarget.setPointerCapture(event.pointerId)
        setMoving(current)
      }}
      onPointerMove={event => {
        const gesture = start.current
        if (gesture?.pointer === event.pointerId) {
          setMoving(draggedTransitionDuration(edit.cut.time, gesture.duration, event.clientX - gesture.x, edit.framesPerSecond, pixels))
        }
      }}
      onPointerUp={finish}
      onPointerCancel={discard}
      onLostPointerCapture={discard}
      onKeyDown={event => {
        if (event.key === 'Escape') { event.preventDefault(); event.stopPropagation(); discard(); return }
        if (event.key !== 'ArrowLeft' && event.key !== 'ArrowRight') return
        event.preventDefault(); event.stopPropagation()
        const duration = durationAt((event.key === 'ArrowLeft' ? -1 : 1) * pixels / edit.framesPerSecond)
        edit.propose(compare(duration, edit.savedDuration) === 0 ? null : duration)
      }}
    >↔</button>
    <output className="ff-nle-transition-length" style={{ top: top + 25 }}>
      {moving || edit.draftDuration ? 'Proposed' : 'Saved'} end {formatRational(endpoint)} s · {formatRational(proposed)} s at {edit.framesPerSecond} fps
    </output>
  </>
}
