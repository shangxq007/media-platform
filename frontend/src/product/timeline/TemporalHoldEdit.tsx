import { useCallback, useState } from 'react'
import { FormalRenderAPI } from '../../api/formal-render'
import { Input } from '../../components/design-system'
import type { SemanticBatch } from '../../contracts/semantic-batch.generated'
import { ConfirmedClipEdit, type ConfirmedEditProps } from './ConfirmedClipEdit'
import { verifySavedSnapshotContent } from './snapshot-integrity'
import type { ProjectedClip } from './timeline-projection'
import { compare, formatRational, parseRational, subtract, type Rational } from './trim'

export function TemporalHoldEdit({ clip, playhead, drawCandidate, ...props }: ConfirmedEditProps & {
  clip: ProjectedClip; playhead: Rational
  drawCandidate(candidate: { revisionId: string; canonicalTimelineJson: string; kind: 'hold' } | null): void
}) {
  const changing = !!clip.freezePosition
  const [at, setAt] = useState<string | null>(null)
  const [text, setText] = useState(changing ? formatRational(subtract(clip.end, clip.start)) : '3/2')
  const time = changing ? formatRational(clip.start) : at ?? formatRational(playhead)
  const exact = parseRational(time)
  const duration = parseRational(text)
  const valid = !!duration && duration.numerator > 0n && duration.numerator <= 60n * duration.denominator
    && (changing || !!exact && compare(exact, clip.start) > 0 && compare(exact, clip.end) < 0)
  const identity = JSON.stringify([clip.clipId, clip.trackId, time, text])
  const [frame, setFrame] = useState<{ key: string; png: string; sourcePosition: string } | null>(null)
  const [previewKey, setPreviewKey] = useState<string | null>(null)
  const previewed = frame?.key === identity && previewKey === identity ? frame : null
  const onPreview = useCallback((body: SemanticBatch | null, canonicalTimelineJson?: string) => {
    setPreviewKey(body ? identity : null)
    drawCandidate(body && canonicalTimelineJson
      ? { revisionId: body.baseRevisionId, canonicalTimelineJson, kind: 'hold' } : null)
  }, [drawCandidate, identity])
  return <ConfirmedClipEdit {...props} edit="freeze frame" inputIdentity={identity} onPreview={onPreview}
    previewDisabled={!valid} onDiscardDraft={() => { setFrame(null); setAt(null) }}
    draft={props.head && valid ? async signal => {
      if (!changing) setAt(time)
      const { projectId, revisionId, contentHash } = props.head!
      const result = await FormalRenderAPI.planHold(projectId, revisionId, {
        batchId: crypto.randomUUID(), baseContentHash: contentHash, trackId: clip.trackId, clipId: clip.clipId,
        at: changing ? formatRational(clip.start) : formatRational(exact!), duration: formatRational(duration!),
      }, signal)
      if (!await verifySavedSnapshotContent(result.canonicalTimelineJson, result.candidateContentHash)) {
        throw new Error('Freeze preview did not match the server candidate content hash.')
      }
      if (!signal.aborted) setFrame({key: identity, png: result.png, sourcePosition: result.sourcePosition})
      const moved = result.batch.operations.filter(step => step.definitionId === 'timeline.move')
      return { steps: result.batch.operations, ranges: [
        'Hold source presentation ' + result.sourcePosition + ' s for ' + formatRational(duration!) + ' s.',
        result.resumeClipId ? 'The selected source resumes at the cut when the hold ends.' : 'The saved source frame is unchanged.',
        ...moved.map(step => 'Move ' + ('clipId' in step.target ? step.target.clipId : 'selected placement')
          + ' to ' + step.parameters.delta + ' s on this picture track.'),
        'The hold is silent. Other tracks and subtitles keep their authored times.',
      ], pinnedCandidate: { batchId: result.batch.batchId, digest: result.batchDigest, contentHash: result.candidateContentHash,
        canonicalSnapshot: result.canonicalTimelineJson, message: result.batch.message } }
    } : null}>
    {!changing && <label>Freeze at timeline time (s) <Input value={time} onChange={event => setAt(event.target.value)} /></label>}
    <label>Hold duration (s) <Input value={text} onChange={event => setText(event.target.value)} /></label>
    {!changing && !valid && <p>Place the playhead inside the selected clip or enter an exact timeline time.</p>}
    {previewed && <figure><img width="240" alt="Selected source presentation for the hold"
      src={'data:image/png;base64,' + previewed.png} /><figcaption>Source presentation {previewed.sourcePosition} s</figcaption></figure>}
  </ConfirmedClipEdit>
}
