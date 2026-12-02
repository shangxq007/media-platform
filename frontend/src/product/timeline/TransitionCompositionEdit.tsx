import { useCallback, useEffect, useState } from 'react'
import { FormalRenderAPI, type RevealPreset, type RevealSettings } from '../../api/formal-render'
import { Button, Input } from '../../components/design-system'
import type { SemanticBatch } from '../../contracts/semantic-batch.generated'
import { ConfirmedClipEdit, type ConfirmedEditProps } from './ConfirmedClipEdit'
import { verifySavedSnapshotContent } from './snapshot-integrity'
import type { SharedTransitionCut } from './timeline-projection'
import { compare, parseRational, subtract, ZERO } from './trim'

export function TransitionCompositionEdit({ cut, drawCandidate, ...props }: ConfirmedEditProps & {
  cut: SharedTransitionCut
  drawCandidate(value: { revisionId: string; canonicalTimelineJson: string; kind: 'reveal' } | null): void
}) {
  const project = props.head?.projectId
  const [open, setOpen] = useState(false)
  const [presets, setPresets] = useState<RevealPreset[]>([])
  const [presetId, selectPreset] = useState('')
  const [settings, setSettings] = useState<RevealSettings | null>(null)
  const [loadError, setLoadError] = useState(false)
  useEffect(() => {
    if (!open || !project) return
    const controller = new AbortController()
    setLoadError(false)
    void FormalRenderAPI.transitionCompositionRecipes(project, controller.signal).then(items => {
      if (controller.signal.aborted) return
      setPresets(items)
      selectPreset(items[0].id)
      setSettings(items[0].defaults)
    }).catch(() => { if (!controller.signal.aborted) setLoadError(true) })
    return () => controller.abort()
  }, [open, project])

  const onPreview = useCallback((body: SemanticBatch | null, canonicalTimelineJson?: string) => {
    drawCandidate(body && canonicalTimelineJson
      ? { revisionId: body.baseRevisionId, canonicalTimelineJson, kind: 'reveal' } : null)
  }, [drawCandidate])
  if (!open) return <Button disabled={props.disabled || props.access.blocked} onClick={() => setOpen(true)}>Compose animated reveal</Button>
  if (!settings) return <p role={loadError ? 'alert' : 'status'}>
    {loadError ? 'Transition presets could not be loaded.' : 'Loading transition presets…'}
    <Button onClick={() => setOpen(false)}>Close recipe browser</Button>
  </p>

  const duration = parseRational(settings.duration)
  const max = subtract(cut.right.end, cut.right.start)
  const inRange = (value: number, min: number, upper: number) => Number.isInteger(value) && value >= min && value <= upper
  const valid = !!duration && compare(duration, ZERO) > 0 && compare(duration, max) <= 0
    && compare(duration, { numerator: 4n, denominator: 1n }) <= 0
    && inRange(settings.featherWidthMicros, 0, 500_000)
    && inRange(settings.endScaleMicros, 1_000_000, 1_250_000)
    && inRange(settings.endOffsetXMicros, -250_000, 250_000)
    && inRange(settings.endOffsetYMicros, -250_000, 250_000)
  const fields = [
    ['featherWidthMicros', 'Reveal feather width (source millionths)', 0, 500_000],
    ['endScaleMicros', 'Incoming end scale (millionths)', 1_000_000, 1_250_000],
    ['endOffsetXMicros', 'Incoming end X offset (canvas millionths)', -250_000, 250_000],
    ['endOffsetYMicros', 'Incoming end Y offset (canvas millionths)', -250_000, 250_000],
  ] as const
  function close() { setOpen(false); setSettings(null) }
  return <ConfirmedClipEdit {...props} edit="animated reveal" inputIdentity={JSON.stringify([presetId, settings])}
    previewDisabled={!valid} onPreview={onPreview} onDiscardDraft={close}
    draft={props.head && valid ? async signal => {
      const { projectId, revisionId, contentHash } = props.head!
      const plan = await FormalRenderAPI.planTransitionComposition(projectId, revisionId, {
        presetId, baseContentHash: contentHash, batchId: crypto.randomUUID(),
        outgoingClipId: cut.left.clipId, incomingClipId: cut.right.clipId, settings,
      }, signal)
      if (!await verifySavedSnapshotContent(plan.canonicalTimelineJson, plan.candidateContentHash)) {
        throw new Error('Reveal preview did not match the server candidate content hash.')
      }
      return { steps: plan.batch.operations, ranges: [
        'Shared cut · ' + cut.left.clipId + ' → ' + cut.right.clipId + ' · ' + plan.settings.duration + ' s',
        'Mask and framing keys stay editable. Audio routing is unchanged.',
      ], pinnedCandidate: { batchId: plan.batch.batchId, digest: plan.batchDigest, contentHash: plan.candidateContentHash,
        canonicalSnapshot: plan.canonicalTimelineJson, message: plan.batch.message } }
    } : null}>
    <div className="ff-operation-fields">
    <label>Transition composition preset <select aria-label="Transition composition preset" className="ff-input" value={presetId} onChange={event => {
      const selected = presets.find(preset => preset.id === event.target.value)
      if (selected) { selectPreset(selected.id); setSettings(selected.defaults) }
    }}>
      {presets.map(preset => <option key={preset.id} value={preset.id}>{preset.label}</option>)}
    </select></label>
    <label>Reveal duration (seconds) <Input aria-label="Reveal duration (seconds)" value={settings.duration}
      onChange={event => setSettings({ ...settings, duration: event.target.value })} /></label>
    {fields.map(([field, label, min, max]) => <label key={field}>{label}
      <Input aria-label={label} type="number" min={min} max={max} step={1} value={Number.isNaN(settings[field]) ? '' : settings[field]}
        onChange={event => setSettings({ ...settings, [field]: event.target.valueAsNumber })} />
    </label>)}
    </div>
    <Button onClick={close}>Close recipe editor</Button>
    <p>Feather is measured before crop and scale. One hundred thousand millionths is 10% of the original picture width.</p>
    {!valid && <p role="status">Enter an exact reveal duration within the incoming clip, and use the displayed framing and feather limits.</p>}
  </ConfirmedClipEdit>
}
