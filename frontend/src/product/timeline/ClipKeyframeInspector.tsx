import { useLayoutEffect, useState } from 'react'
import { Button, Input } from '../../components/design-system'
import type { SemanticBatch } from '../../contracts/semantic-batch.generated'
import { ConfirmedClipEdit, type ConfirmedEditProps } from './ConfirmedClipEdit'
import { atLocalFrame, clipContainsKey, keyframeEasingChanges, keyframeStep, keyId, keyLimit, keyProperties, keyPropertyLabel,
  localFrame, sampleKey, savedKeyRows, sortedKeys, type KeyProperty, type KeyRow } from './clip-keyframes'
import type { ProjectedClip } from './timeline-projection'
import { compare, formatRational, subtract, type Rational } from './trim'

const instructions: Record<KeyProperty, string> = {
  position: 'Keys replace the static position and use the canvas width and height. Two to sixteen keys, or remove them all to restore static position.',
  scale: 'A multiplier of 1 keeps the static scale. Both axes scale together. Two to sixteen keys, or remove them all to restore static scale.',
  opacity: 'The ramp replaces static opacity. Exactly two keys are required to save. A deleted key needs a replacement before you can confirm.',
}
const easingLabels = { LINEAR: 'Linear', SMOOTHSTEP: 'Smoothstep' } as const
const LONG_MAX = 9223372036854775807n
const segmentId = (left: KeyRow, right: KeyRow) => keyId(left) + ' → ' + keyId(right)
const representable = (time: Rational) => time.numerator <= LONG_MAX && time.denominator <= LONG_MAX

export function ClipKeyframeInspector({ clip, stillPhoto = false, playhead, editingFps, onPreview, ...props }: ConfirmedEditProps & {
  clip?: ProjectedClip
  stillPhoto?: boolean
  playhead: Rational
  editingFps: number
  onPreview: (batch: SemanticBatch | null) => void
}) {
  const [property, setProperty] = useState<KeyProperty>('position')
  const scope = JSON.stringify([props.head?.projectId, props.head?.revisionId, props.head?.contentHash, clip?.trackId, clip?.clipId, property])
  const [draftRows, setDraft] = useState<{ scope: string; rows: KeyRow[] } | null>(null)
  const [selection, setSelection] = useState<{ scope: string; key: string } | null>(null)
  const [interval, setInterval] = useState<{ scope: string; id: string } | null>(null)
  const [frame, setFrame] = useState<{ scope: string; key: string; fps: number; input: string } | null>(null)
  const [notice, setNotice] = useState('')
  const [issue, setIssue] = useState('')
  const rows = draftRows?.scope === scope ? draftRows.rows : clip ? savedKeyRows(clip, property) : []
  const row = selection?.scope === scope ? rows.find(key => keyId(key) === selection.key) : undefined
  const intervals = stillPhoto && property !== 'opacity' ? rows.slice(0, -1).map((left, i) => ({
    id: segmentId(left, rows[i + 1]), left, right: rows[i + 1],
  })) : []
  const selectedInterval = intervals.find(item => interval?.scope === scope && interval.id === item.id)
  const stage = clip && draftRows?.scope === scope ? keyframeStep(clip, property, rows) : null
  const proposed = stage?.step ?? null
  const available = !!clip && clipContainsKey(clip, playhead)
  const occupied = rows.find(key => compare(key.time, playhead) === 0)
  const selectedFrame = clip && row ? localFrame(clip, row.time, editingFps) : undefined
  const frameValue = row && frame?.scope === scope && frame.fps === editingFps && frame.key === keyId(row)
    ? frame.input : selectedFrame?.denominator === 1n ? String(selectedFrame.numerator) : ''

  useLayoutEffect(() => {
    setDraft(null); setSelection(null); setInterval(null); setFrame(null); setNotice(''); setIssue('')
  }, [scope])

  function select(key: KeyRow) {
    setSelection({ scope, key: keyId(key) }); setFrame(null); setIssue(''); setNotice('')
  }
  function change(rows: KeyRow[]) {
    setDraft({ scope, rows: sortedKeys(rows) }); setIssue(''); setNotice('')
  }
  function addAtCursor() {
    if (!clip || !available) return
    if (occupied) { select(occupied); setNotice('Selected the existing key at the playhead. Nothing was replaced.'); return }
    if (!representable(playhead) || rows.length >= keyLimit(property)) return
    const key = sampleKey(clip, property, rows, playhead)
    change([...rows, key]); select(key)
  }
  function move() {
    if (!clip || !row) return
    const next = atLocalFrame(clip, frameValue, editingFps)
    if (!next || !clipContainsKey(clip, next)) { setIssue('Enter a whole clip-local frame inside the clip. Its end is excluded.'); return }
    if (rows.some(key => key !== row && compare(key.time, next) === 0)) { setIssue('This frame already has a key. Neither key was changed.'); return }
    const moved = { ...row, time: next }
    change(rows.map(key => key === row ? moved : key)); select(moved)
  }
  const reset = () => { setDraft(null); setSelection(null); setInterval(null); setFrame(null); setIssue(''); setNotice('') }
  const displayKey = (key: KeyRow) => property === 'position' ? 'X ' + key.value + '% · Y ' + key.y + '%'
    : property === 'scale' ? key.value + '×' : key.value

  return <section aria-label="Clip keyframe inspector">
    <ConfirmedClipEdit {...props} edit={property} onPreview={onPreview} onDiscardDraft={reset}
      inputIdentity={JSON.stringify([scope, row && selection?.key, frame?.input, selectedInterval?.id, proposed])}
      draft={proposed && clip ? () => ({
        step: proposed,
        ranges: rows.length ? [clip.clipId + ' · ' + keyPropertyLabel[property],
          ...rows.map(key => formatRational(key.time) + ' s · ' + displayKey(key)),
          ...keyframeEasingChanges(clip, proposed).map(({ property, times, previous, next }) =>
            keyPropertyLabel[property] + ' · ' + times + ' · ' + easingLabels[previous] + ' → ' + easingLabels[next])]
          : [clip.clipId + ' · Restore the static ' + property + '.'],
      }) : null}>
      <label>Keyframe property <select aria-label="Keyframe property" value={property}
        onChange={e => setProperty(e.target.value as KeyProperty)}>
        {keyProperties.map(p => <option key={p} value={p}>{keyPropertyLabel[p]}</option>)}
      </select></label>
      {!clip ? <p>Select a video clip to edit keyframes.</p> : <>
        <p>{clip.clipId} · {keyPropertyLabel[property]}. {instructions[property]} {stillPhoto && property !== 'opacity' ? 'Choose easing for each interval. ' : 'Values interpolate linearly. '}Values hold before the first and after the last key.</p>
        <p data-keyframe-playhead={formatRational(playhead)}>Playhead {formatRational(playhead)} s
          {available ? ' · clip ' + formatRational(subtract(playhead, clip.start)) + ' s · frame '
            + formatRational(localFrame(clip, playhead, editingFps)).replace(/\/1$/, '') : ' · outside the selected clip'} at {editingFps} fps.</p>
        {available && !representable(playhead) && <p>Seek to an exact editing time before adding a key.</p>}
        {rows.length > 0 ? <ul aria-label="Keyframes">
          {rows.map(key => <li key={keyId(key)}><Button type="button" aria-pressed={key === row}
            onClick={() => select(key)}>{'Key at ' + formatRational(key.time) + ' s · clip ' + formatRational(subtract(key.time, clip.start))
            + ' s · ' + displayKey(key)}</Button></li>)}
        </ul> : <p>No keys in this property.</p>}
        {intervals.length > 0 && <fieldset>
          <legend>Interval easing</legend>
          <label>Keyframe interval <select aria-label="Keyframe interval" value={selectedInterval?.id ?? ''}
            onChange={e => setInterval({ scope, id: e.target.value })}>
            <option value="">Select an interval</option>
            {intervals.map(item => <option key={item.id} value={item.id}>{item.id} s</option>)}
          </select></label>
          {selectedInterval && <label>Interval easing <select aria-label="Interval easing"
            value={selectedInterval.left.easing ?? 'LINEAR'}
            onChange={e => change(rows.map(key => key === selectedInterval.left
              ? { ...key, easing: e.target.value === 'SMOOTHSTEP' ? 'SMOOTHSTEP' : undefined } : key))}>
            <option value="LINEAR">Linear</option><option value="SMOOTHSTEP">Smoothstep</option>
          </select></label>}
        </fieldset>}
        <Button type="button" onClick={addAtCursor}
          disabled={!available || (!occupied && (rows.length >= keyLimit(property) || !representable(playhead)))}>
          {occupied ? 'Select key at playhead' : 'Add key at playhead'}
        </Button>
        {row && <div aria-label="Selected key">
          {([['value', property === 'position' ? 'Key X (%)' : property === 'scale' ? 'Key scale multiplier' : 'Key opacity (0–1)'],
            ...(property === 'position' ? [['y', 'Key Y (%)']] : [])] as ['value' | 'y', string][]).map(([axis, label]) =>
            <label key={axis}>{label} <Input aria-label={label} value={row[axis] ?? ''}
              onChange={e => change(rows.map(key => key === row ? { ...key, [axis]: e.target.value } : key))} /></label>)}
          <label>Clip-local editing frame <Input aria-label="Clip-local editing frame" inputMode="numeric"
            placeholder={selectedFrame?.denominator !== 1n ? 'Off grid' : undefined} value={frameValue}
            onChange={e => { setFrame({ scope, key: keyId(row), fps: editingFps, input: e.target.value }); setIssue('') }} /></label>
          <Button type="button" onClick={move}>Move selected key</Button>
          <Button type="button" onClick={() => { change(rows.filter(key => key !== row)); setSelection(null); setFrame(null) }}>Delete selected key</Button>
        </div>}
        {notice && <p role="status">{notice}</p>}
        {issue && <p role="alert">{issue}</p>}
        {stage?.error && <p>{stage.error}</p>}
        {property !== 'opacity' && rows.length > 0 && <Button type="button" onClick={() => { change([]); setSelection(null); setFrame(null) }}>Clear all {property} keys</Button>}
        {draftRows?.scope === scope && <Button type="button" onClick={reset}>Discard keyframe draft</Button>}
      </>}
    </ConfirmedClipEdit>
  </section>
}
