import { useCallback, useState } from 'react'
import { FormalRenderAPI } from '../../api/formal-render'
import { Button, Input } from '../../components/design-system'
import type { SemanticBatch } from '../../contracts/semantic-batch.generated'
import { verifySavedSnapshotContent } from './snapshot-integrity'
import { ConfirmedClipEdit, type ConfirmedEditProps } from './ConfirmedClipEdit'

export function PortraitCompositionEdit({ clipId, drawCandidate, ...props }: ConfirmedEditProps & {
  clipId: string
  drawCandidate(value: {revisionId: string; canonicalTimelineJson: string} | null): void
}) {
  const [open, setOpen] = useState(false)
  const [blur, setBlur] = useState(8)
  const [x, setX] = useState(0)
  const [y, setY] = useState(0)
  const [scale, setScale] = useState(1)
  const onPreview = useCallback((body: SemanticBatch | null, canonicalTimelineJson?: string) => {
    drawCandidate(body && canonicalTimelineJson ? { revisionId: body.baseRevisionId, canonicalTimelineJson } : null)
  }, [drawCandidate])
  if (!open) return <Button disabled={props.disabled || props.access.blocked} onClick={() => setOpen(true)}>
    Compose portrait with blurred background
  </Button>
  const invalid = !Number.isInteger(blur) || blur < 0 || blur > 32 || !Number.isFinite(scale)
    || scale < 0.25 || scale > 2 || ![x, y].every(value => Number.isFinite(value) && Math.abs(value) <= 1)
  return <ConfirmedClipEdit {...props} edit="portrait composition" inputIdentity={JSON.stringify([clipId, blur, x, y, scale])}
    previewDisabled={invalid} onDiscardDraft={() => setOpen(false)} onPreview={onPreview}
    draft={props.head && !invalid ? async signal => {
      const { projectId, revisionId, contentHash } = props.head!
      const result = await FormalRenderAPI.planPortrait(projectId, revisionId, {
        batchId: crypto.randomUUID(), baseContentHash: contentHash, clipId, blurRadiusPixels: blur,
        foregroundOffsetXMicros: Math.round(x * 1_000_000), foregroundOffsetYMicros: Math.round(y * 1_000_000),
        foregroundScaleMicros: Math.round(scale * 1_000_000),
      }, signal)
      if (!await verifySavedSnapshotContent(result.canonicalTimelineJson, result.candidateContentHash)) {
        throw new Error('Portrait preview did not match the server candidate content hash.')
      }
      return { steps: result.batch.operations, ranges: [
        '9:16 composition. Sharp foreground and full-canvas background are editable separately.',
        'Background blur radius: ' + blur + ' source pixels. Original audio routing stays unchanged.',
      ], pinnedCandidate: { batchId: result.batch.batchId, digest: result.batchDigest, contentHash: result.candidateContentHash,
        canonicalSnapshot: result.canonicalTimelineJson, message: result.batch.message } }
    } : null}>
    <p>Preview an editable portrait layout on this clip. Zero blur leaves the background unfiltered.</p>
    <label>Background blur radius (source pixels) <Input aria-label="Portrait background blur radius" type="number"
      step={1} min={0} max={32} value={blur} onChange={event => setBlur(event.target.valueAsNumber)} /></label>
    <label>Foreground offset X (canvas fraction) <Input aria-label="Portrait foreground X" type="number"
      step={0.01} min={-1} max={1} value={x} onChange={event => setX(event.target.valueAsNumber)} /></label>
    <label>Foreground offset Y (canvas fraction) <Input aria-label="Portrait foreground Y" type="number"
      step={0.01} min={-1} max={1} value={y} onChange={event => setY(event.target.valueAsNumber)} /></label>
    <label>Foreground scale <Input aria-label="Portrait foreground scale" type="number"
      step={0.05} min={0.25} max={2} value={scale} onChange={event => setScale(event.target.valueAsNumber)} /></label>
  </ConfirmedClipEdit>
}
