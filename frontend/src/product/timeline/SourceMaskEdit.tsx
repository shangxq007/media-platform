import { useState } from 'react'
import type { SemanticBatch } from '../../contracts/semantic-batch.generated'
import { ConfirmedClipEdit, type ConfirmedEditProps } from './ConfirmedClipEdit'
import type { ProjectedClip } from './timeline-projection'
import { compare, formatRational, parseRational, subtract, ZERO } from './trim'

export function SourceMaskEdit({ clip, ...props }: ConfirmedEditProps & {
  clip: ProjectedClip
  onPreview: (plan: SemanticBatch | null) => void
}) {
  const duration = subtract(clip.end, clip.start)
  const [first, setFirst] = useState(formatRational(clip.mask?.start ?? ZERO))
  const [last, setLast] = useState(formatRational(clip.mask?.end ?? duration))
  const [from, setFrom] = useState(clip.mask?.firstEdgeMicros ?? 1_000_000)
  const [to, setTo] = useState(clip.mask?.lastEdgeMicros ?? 1_000_000)
  const start = parseRational(first), end = parseRational(last)
  const valid = start && end && start.numerator >= 0n && compare(start, end) < 0 && compare(end, duration) <= 0
  return <details><summary>Animated source mask</summary>
    <ConfirmedClipEdit {...props} edit="source mask" inputIdentity={JSON.stringify([first, last, from, to])}
      previewDisabled={!valid} draft={valid ? () => ({
        step: { definitionId: 'timeline.clip.mask.set', target: { clipId: clip.clipId }, parameters: {
          firstTime: formatRational(start), firstEdgeMicros: from, lastTime: formatRational(end), lastEdgeMicros: to,
        } }, ranges: [clip.clipId + ' · right edge ' + from / 10000 + '% at ' + first + ' s → ' + to / 10000 + '% at ' + last + ' s'],
      }) : null}>
      <p>The edge moves linearly across the original picture. Pixels to its left remain visible. Times are relative to the clip start.</p>
      <label>First mask time (s) <input value={first} onChange={e => setFirst(e.target.value)} /></label>
      <label>First mask edge <input type="range" min={0} max={1000000} step={1} value={from}
        aria-valuetext={from / 10000 + '%'} onChange={e => setFrom(e.target.valueAsNumber)} />{from / 10000}%</label>
      <label>Last mask time (s) <input value={last} onChange={e => setLast(e.target.value)} /></label>
      <label>Last mask edge <input type="range" min={0} max={1000000} step={1} value={to}
        aria-valuetext={to / 10000 + '%'} onChange={e => setTo(e.target.valueAsNumber)} />{to / 10000}%</label>
      {!valid && <p role="status">Choose two increasing times between 0 and {formatRational(duration)} s.</p>}
    </ConfirmedClipEdit>
  </details>
}
