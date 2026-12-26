import type { RefObject } from 'react'
import { useTranslation } from '../../localization'
import { coversPlan, rangePlan, rangeTime, span, supportsRange, type RangeCue, type RangeIntent } from './edit-suggestion-batch'
import { timelineDuration } from './timeline-preview'
import type { TimelineProjection } from './timeline-projection'
import type { PreviewTransport } from './TimelineMediaPreview'
import { formatRational as fmt, MIN_VISIBLE_DURATION, type Rational } from './trim'
import { ambiguousCanonicalSubtitleStyle, anchoredSubtitleRanges, editRangeFonts, setRangeFont, subtitleSelection, textareaText, type FontRun, type TextInputSpan } from './subtitle-font-runs'
import { useLayoutEffect, useEffect, useRef, useState } from 'react'
import { FormalRenderAPI, type SubtitleDecorationCatalog, type SubtitleFontCatalog } from '../../api/formal-render'
import { SUBTITLE_ANIMATION_SLIDE_Y_MICROS, type SemanticBatch, type SemanticStep } from '../../contracts/semantic-batch.generated'
import { ConfirmedClipEdit, type ConfirmedEditProps } from './ConfirmedClipEdit'
import { NO_SUBTITLE_ANIMATION, savedSubtitleFont, subtitleAnimationDurations, type SelectedTextFade, type SubtitleAnimation, type SubtitleCue, type SubtitleDecoration } from './subtitle-cues'
import { add, compare, formatRational, multiply, parseRational, rational, subtract } from './trim'

type Row = { id: string; time: string; x: string; y: string; opacity: string }
type Form = { scope: string; text: string; start: string; end: string; width: string; fontSize: string; fontProfile: string; fontRuns: FontRun[]; selectedTextFade?: SelectedTextFade; decoration?: SubtitleDecoration; keys: Row[]; remove: boolean }
const percent = (input: string, min: number, max: number) => {
  const exact = /^([+-]?)(\d+)(?:\.(\d{1,4}))?$/.exec(input.trim())
  if (!exact) return null
  const magnitude = BigInt(exact[2]) * 10000n + BigInt((exact[3] ?? '').padEnd(4, '0'))
  const signed = exact[1] === '-' ? -magnitude : magnitude
  return signed < BigInt(min) || signed > BigInt(max) ? null : Number(signed)
}
const integer = (value: string, min: number, max: number) => /^\d{1,3}$/.test(value) && +value >= min && +value <= max

type SubtitleEditProps = ConfirmedEditProps & {
  onDirty?: (dirty: boolean) => void
  cues: readonly SubtitleCue[]
  onPreview: (batch: SemanticBatch | null) => void
  refId?: string
  editingFps?: number
}

function useSubtitleDirty(report: SubtitleEditProps['onDirty'], dirty: boolean) {
  useLayoutEffect(() => {
    report?.(dirty)
    return () => report?.(false)
  }, [report, dirty])
}

export function SubtitleEdit(props: SubtitleEditProps) {
  return props.refId ? <NamedSubtitleTextEdit {...props} /> : <DefaultSubtitleEdit {...props} />
}

function NamedSubtitleTextEdit({ cues, onPreview, editingFps: _editingFps, ...props }: SubtitleEditProps) {
  const [selected, select] = useState('')
  const [draft, change] = useState<{ scope: string; text: string } | null>(null)
  const saved = cues.find(cue => cue.cueId === selected)
  const scope = JSON.stringify([props.head?.projectId, props.tenant, props.refId, props.head?.revisionId, props.head?.contentHash, selected])
  const input = draft?.scope === scope ? draft.text : textareaText(saved?.text ?? '')
  useSubtitleDirty(props.onDirty, input !== textareaText(saved?.text ?? ''))
  const styled = saved ? editRangeFonts(saved.text, input, saved.fontRuns ?? [], input.length, null, saved.selectedTextFade ?? undefined) : null
  // The range editor retains existing graphemes and moves surviving offsets.
  // Here splitting or dropping any part is a conflict, not an implicit style edit.
  const runs = saved?.fontRuns ?? []
  const fade = saved?.selectedTextFade
  const nextFade = styled?.selectedTextFade
  const anchored = anchoredSubtitleRanges(saved?.text ?? '', styled?.text ?? '')
  const conflict = !!styled && (runs.length !== styled.fontRuns.length
    || runs.some((run, i) => {
      const next = styled.fontRuns[i]
      return !anchored(run) || !next || run.fontProfile !== next.fontProfile || run.end - run.start !== next.end - next.start
    }) || (!!fade && (!anchored(fade) || !nextFade || fade.end - fade.start !== nextFade.end - nextFade.start)))
  const canonicalConflict = !!saved && !!styled && !conflict && ambiguousCanonicalSubtitleStyle(saved, styled.text)
  const ready = saved && styled && !conflict && !canonicalConflict && styled.text !== saved.text && styled.text.trim() && styled.text.length <= 384
  return <ConfirmedClipEdit {...props} edit="subtitle" inputIdentity={JSON.stringify([scope, input])} onPreview={onPreview}
    draft={ready ? () => ({
      step: { definitionId: 'timeline.subtitle.cue.set', parameters: {
        cueId: saved.cueId, text: styled.text, start: saved.start, end: saved.end, width: saved.width,
        fontSize: saved.fontSize, keys: saved.keys,
        ...(styled.fontRuns.length ? { fontRuns: styled.fontRuns } : {}),
        ...(nextFade ? { selectedTextFade: nextFade } : {}),
        ...(saved.decoration ? { decoration: saved.decoration } : {}),
      } },
      ranges: [`Preview the translated subtitle on [${saved.start}, ${saved.end}) seconds.`],
    }) : null}>
    <p>Change the text of an existing cue. Timing and styling stay with the cue.</p>
    <label>Subtitle cue <select aria-label="Subtitle cue" value={saved?.cueId ?? ''} onChange={event => { select(event.target.value); change(null) }}>
      <option value="">Choose an existing subtitle</option>
      {cues.map(cue => <option key={cue.cueId} value={cue.cueId}>{cue.text.split(/\r?\n/, 1)[0]} · {cue.start} s</option>)}
    </select></label>
    {saved && <label>Subtitle text <textarea aria-label="Subtitle text" maxLength={384} value={input}
      onChange={event => change({ scope, text: event.target.value })} /></label>}
    {conflict && <p role="alert">Translation would change an inline font range or selected-text fade. Keep that styled text intact.</p>}
    {canonicalConflict && <p role="alert">Translation cannot unambiguously preserve the saved canonical text style. Edit within one style or keep its boundary intact.</p>}
  </ConfirmedClipEdit>
}

function DefaultSubtitleEdit({ cues, onPreview, editingFps = 24, ...props }: SubtitleEditProps) {
  const [selected, select] = useState('')
  const [draft, update] = useState<Form | null>(null)
  const [textRange, setTextRange] = useState<{ scope: string; text: string; from: number; to: number } | null>(null)
  const [attempt, reload] = useState(0)
  const project = props.head?.projectId
  const catalogScope = project && props.tenant ? JSON.stringify([project, props.tenant, attempt]) : null
  const [catalogState, setCatalog] = useState<{ scope: string; fonts: SubtitleFontCatalog | null } | null>(null)
  useEffect(() => {
    if (!catalogScope || !project || !props.tenant) return
    const cancel = new AbortController()
    void FormalRenderAPI.listSubtitleFonts(props.tenant, project, cancel.signal).then(
      fonts => { if (!cancel.signal.aborted) setCatalog({ scope: catalogScope, fonts }) },
      () => { if (!cancel.signal.aborted) setCatalog({ scope: catalogScope, fonts: null }) },
    )
    return () => cancel.abort()
  }, [catalogScope, project, props.tenant])
  const catalog = catalogState?.scope === catalogScope ? catalogState.fonts : undefined
  const [decorationCatalogState, setDecorationCatalog] =
    useState<{ scope: string; assets: SubtitleDecorationCatalog | null } | null>(null)
  useEffect(() => {
    if (!catalogScope || !project || !props.tenant) return
    const cancel = new AbortController()
    void FormalRenderAPI.listSubtitleDecorations(props.tenant, project, cancel.signal).then(
      assets => { if (!cancel.signal.aborted) setDecorationCatalog({ scope: catalogScope, assets }) },
      () => { if (!cancel.signal.aborted) setDecorationCatalog({ scope: catalogScope, assets: null }) },
    )
    return () => cancel.abort()
  }, [catalogScope, project, props.tenant])
  const decorations = decorationCatalogState?.scope === catalogScope ? decorationCatalogState.assets : undefined
  const saved = cues.find(c => c.cueId === selected)
  const savedProfile = saved ? savedSubtitleFont(saved.fontProfile) : ''
  const scope = JSON.stringify([project, props.tenant, props.head?.revisionId, props.head?.contentHash, selected])
  const initialForm: Form = {
    scope, text: saved?.text ?? '', start: saved?.start ?? '', end: saved?.end ?? '',
    width: String(saved?.width ?? 240), fontSize: String(saved?.fontSize ?? 24), fontProfile: savedProfile, fontRuns: saved?.fontRuns ?? [], selectedTextFade: saved?.selectedTextFade ?? undefined,
    decoration: saved?.decoration ?? undefined, remove: false,
    keys: saved?.keys.map((k,i) => ({ id: String(i), time: k.time, x: String(k.xMicros / 10000),
      y: String(k.yMicros / 10000), opacity: String(k.opacityMicros / 10000) })) ?? [],
  }
  const form = draft?.scope === scope ? draft : initialForm
  const [animationDraft, setAnimationDraft] = useState<{
    scope: string; entrance: SubtitleAnimation['entrance']; exit: SubtitleAnimation['exit']
    entranceFrames?: string; exitFrames?: string
  } | null>(null)
  const animationScope = JSON.stringify([scope, editingFps])
  const pendingAnimation = animationDraft?.scope === animationScope ? animationDraft : null
  useSubtitleDirty(props.onDirty, !!pendingAnimation || JSON.stringify(form) !== JSON.stringify(initialForm))
  const savedAnimation = saved?.animation ?? NO_SUBTITLE_ANIMATION
  const edges = pendingAnimation ?? { scope: animationScope, entrance: savedAnimation.entrance, exit: savedAnimation.exit }
  const changeAnimation = (delta: Partial<typeof edges>) => setAnimationDraft({ ...edges, ...delta })
  const rate = BigInt(editingFps)
  const exactFrames = (field?: string) => {
    const time = parseRational(field)
    if (!time) return ''
    const frame = multiply(time, rational(rate, 1n))
    return frame.denominator === 1n ? String(frame.numerator) : formatRational(frame)
  }
  const duration = (frames: string | undefined, savedTime: string | undefined, fallback: number) => {
    if (frames === undefined && savedTime) return savedTime
    const input = frames ?? String(fallback)
    if (!/^[1-9][0-9]{0,9}$/.test(input)) return undefined
    return formatRational(rational(BigInt(input), rate))
  }
  const entranceDuration = duration(edges.entranceFrames, savedAnimation.entranceDuration, 6)
  const exitDuration = duration(edges.exitFrames, savedAnimation.exitDuration, 8)
  const animation: SubtitleAnimation = { format: NO_SUBTITLE_ANIMATION.format, entrance: edges.entrance, exit: edges.exit,
    ...(edges.entrance === 'NONE' ? {} : { entranceDuration }),
    ...(edges.exit === 'NONE' ? {} : { exitDuration }) }
  const textarea = useRef<HTMLTextAreaElement>(null)
  const pendingInput = useRef<(TextInputSpan & { scope: string; value: string }) | null>(null)
  const clearInput = () => { pendingInput.current = null }
  useEffect(() => {
    const target = textarea.current
    if (!target) return
    const capture = (event: InputEvent) => {
      pendingInput.current = {
        scope, start: target.selectionStart, end: target.selectionEnd, inputType: event.inputType, value: target.value,
      }
    }
    // React's synthesized beforeinput omits native edits such as paste and deletion.
    target.addEventListener('beforeinput', capture)
    return () => {
      pendingInput.current = null
      target.removeEventListener('beforeinput', capture)
    }
  }, [scope])
  const change = (values: Partial<Form>) => update({ ...form, ...values })
  const range = textRange && textRange.scope === scope && textRange.text === form.text
    ? subtitleSelection(form.text, textRange.from, textRange.to) : null
  const start = parseRational(form.start), end = parseRational(form.end)
  const interval = !!start && !!end && start.numerator >= 0n && compare(start, end) < 0
  const keys = form.keys.flatMap(row => {
    const time = parseRational(row.time)
    const xMicros = percent(row.x, -16000000, 16000000)
    const yMicros = percent(row.y, -16000000, 16000000)
    const opacityMicros = percent(row.opacity, 0, 1000000)
    return time && time.numerator >= 0n && xMicros != null && yMicros != null && opacityMicros != null
      ? [{ time, xMicros, yMicros, opacityMicros }] : []
  })
  const fade = form.selectedTextFade
  const fadeTime = parseRational(fade?.time), fadeLength = parseRational(fade?.duration)
  const validFade = !fade || (!!fadeTime && !!fadeLength && interval && fadeTime.numerator >= 0n
    && fadeLength.numerator > 0n && compare(add(fadeTime, fadeLength), subtract(end, start)) <= 0)
  const decoration = form.decoration
  const decorationStart = parseRational(decoration?.start), decorationEnd = parseRational(decoration?.end)
  const validDecoration = !decoration || (interval && !!decorationStart && !!decorationEnd
    && decorationStart.numerator >= 0n && compare(decorationStart, decorationEnd) < 0
    && compare(decorationEnd, subtract(end, start)) <= 0)
  const animationDurations = subtitleAnimationDurations(animation)
  const animationConflict = !!animationDurations && interval
    && compare(add(animationDurations.entrance, animationDurations.exit), subtract(end, start)) > 0
  const otherChanges = !!pendingAnimation && JSON.stringify(form) !== JSON.stringify(initialForm)
  const valid = interval && validFade && validDecoration && !!animationDurations && !animationConflict && !otherChanges && form.fontRuns.length <= 64 && form.text.trim().length > 0 && form.text.length <= 384
    && integer(form.width, 40, 304) && integer(form.fontSize, 12, 44)
    && keys.length === form.keys.length && keys.every((k, i) => compare(k.time, subtract(end, start)) < 0
      && (!i || compare(keys[i - 1].time, k.time) < 0))
  const remove = form.remove && !!saved
  const eligible = !!pendingAnimation || (!!catalog && (!form.fontProfile || form.fontProfile === savedProfile
    || catalog.some(font => font.id === form.fontProfile)))
  return <ConfirmedClipEdit {...props} edit="subtitle" inputIdentity={JSON.stringify([scope, attempt, form, animationScope, pendingAnimation])}
    onPreview={onPreview} onDiscardDraft={() => setAnimationDraft(null)}
    draft={remove || (valid && eligible) ? () => {
      const cueId = saved?.cueId ?? crypto.randomUUID()
      const step: SemanticStep = remove ? { definitionId: 'timeline.subtitle.cue.remove', parameters: { cueId } }
        : { definitionId: 'timeline.subtitle.cue.set', parameters: {
          cueId, text: form.text, width: Number(form.width), fontSize: Number(form.fontSize),
          start: formatRational(start!), end: formatRational(end!),
          ...(form.fontProfile && form.fontProfile !== savedProfile ? { fontProfile: form.fontProfile } : {}),
          ...(form.fontRuns.length || saved?.fontRuns?.length ? { fontRuns: form.fontRuns } : {}),
          ...(fade ? { selectedTextFade: { ...fade, time: formatRational(fadeTime!), duration: formatRational(fadeLength!) } }
            : saved?.selectedTextFade ? { selectedTextFade: null } : {}),
          ...(decoration ? { decoration: { ...decoration,
            start: formatRational(decorationStart!), end: formatRational(decorationEnd!) } }
            : saved?.decoration ? { decoration: null } : {}),
          keys: keys.map(key => ({ ...key, time: formatRational(key.time) })),
          ...(pendingAnimation ? { animation } : {}),
        } }
      return { step, ranges: [remove ? 'Remove the selected subtitle.' : `Subtitle [${formatRational(start!)}, ${formatRational(end!)}) s`] }
    } : null}>
    <label>Subtitle cue <select aria-label="Subtitle cue" value={saved?.cueId ?? ''} onChange={e => { select(e.target.value); update(null); setAnimationDraft(null) }}>
      <option value="">New subtitle</option>
      {cues.map(c => <option key={c.cueId} value={c.cueId}>{c.text.split(/\r?\n/, 1)[0]} · {c.start} s</option>)}
    </select></label>
    {saved && <label><input type="checkbox" checked={remove} onChange={e => change({ remove: e.target.checked })} />Remove saved subtitle</label>}
    {saved && <fieldset disabled={remove}>
      <legend>Entrance and exit animation</legend>
      <label>Subtitle entrance <select aria-label="Subtitle entrance" value={edges.entrance} onChange={e =>
        changeAnimation({ entrance: e.target.value as SubtitleAnimation['entrance'] })}>
        <option value="NONE">None</option>
        <option value="FADE_IN">Fade in</option>
        <option value="SLIDE_UP">Slide up into place</option>
      </select></label>
      {edges.entrance !== 'NONE' && <>
        <label>Entrance duration (editing frames) <input inputMode="numeric"
          value={edges.entranceFrames ?? (exactFrames(savedAnimation.entranceDuration) || '6')}
          onChange={e => changeAnimation({ entranceFrames: e.target.value })} /></label>
        <output aria-label="Exact entrance duration">{entranceDuration ? entranceDuration + ' s' : 'Invalid duration'}</output>
      </>}
      <label>Subtitle exit <select aria-label="Subtitle exit" value={edges.exit} onChange={e =>
        changeAnimation({ exit: e.target.value as SubtitleAnimation['exit'] })}>
        <option value="NONE">None</option>
        <option value="FADE_OUT">Fade out</option>
      </select></label>
      {edges.exit !== 'NONE' && <>
        <label>Exit duration (editing frames) <input inputMode="numeric"
          value={edges.exitFrames ?? (exactFrames(savedAnimation.exitDuration) || '8')}
          onChange={e => changeAnimation({ exitFrames: e.target.value })} /></label>
        <output aria-label="Exact exit duration">{exitDuration ? exitDuration + ' s' : 'Invalid duration'}</output>
      </>}
      {edges.entrance === 'SLIDE_UP' &&
        <p>Slide starts {SUBTITLE_ANIMATION_SLIDE_Y_MICROS / 10_000}% of the output height below the authored position.</p>}
      {!animationDurations && <p role="alert">Enter a positive whole number of editing frames for each active effect.</p>}
      {animationConflict && <p role="alert">Subtitle entrance and exit durations together exceed the cue interval.</p>}
      {otherChanges && <p role="alert">Save other subtitle changes separately before editing entrance or exit animation.</p>}
      {pendingAnimation && <button type="button" onClick={() => setAnimationDraft(null)}>Discard animation changes</button>}
    </fieldset>}
    <fieldset disabled={remove}>
      <label>Subtitle text <textarea aria-label="Subtitle text" maxLength={384} ref={textarea} value={textareaText(form.text)} onBlur={clearInput}
        onCompositionStart={clearInput} onCompositionEnd={clearInput}
        onSelect={e => setTextRange({ scope, text: form.text, from: e.currentTarget.selectionStart, to: e.currentTarget.selectionEnd })}
        onInput={e => {
          const pending = pendingInput.current
          clearInput()
          const { value, selectionEnd } = e.currentTarget
          const input = pending?.scope === scope && pending.value === textareaText(form.text) && pending.inputType === (e.nativeEvent as InputEvent).inputType
            ? pending : null
          setTextRange(null)
          const edited = editRangeFonts(form.text, value, form.fontRuns, selectionEnd, input, form.selectedTextFade)
          change({ ...edited, selectedTextFade: edited.selectedTextFade })
        }} /></label>
      {range && <label>Font for selected text <select aria-label="Font for selected text" value="" disabled={!catalog}
        onChange={e => change({ fontRuns: setRangeFont(form.fontRuns, range, e.target.value === 'inherit' ? '' : e.target.value) })}>
        <option value="" disabled>Choose font</option>
        <option value="inherit">Use cue font</option>
        {catalog?.map(font => <option key={font.id} value={font.id}>{font.label}</option>)}
      </select></label>}
      <button type="button" disabled={!range} onClick={() => range && change({
        selectedTextFade: { time: fade?.time ?? '0', duration: fade?.duration ?? '1/1', ...range },
      })}>Fade selected text</button>
      {fade && <fieldset>
        <legend>Selected-text fade</legend>
        <p>{Array.from(form.text).slice(fade.start, fade.end).join('')}</p>
        <label>Fade start (cue seconds) <input value={fade.time}
          onChange={e => change({ selectedTextFade: { ...fade, time: e.target.value } })} /></label>
        <label>Fade duration (seconds) <input value={fade.duration}
          onChange={e => change({ selectedTextFade: { ...fade, duration: e.target.value } })} /></label>
        <button type="button" onClick={() => change({ selectedTextFade: undefined })}>Remove selected-text fade</button>
        {interval && !validFade && <p role="alert">Use a nonnegative start and positive duration that fit inside the cue.</p>}
      </fieldset>}
      {textRange?.scope === scope && textRange.text === form.text && textRange.from !== textRange.to && !range &&
        <p role="alert">Select whole characters, including combining marks and emoji sequences.</p>}
      {form.fontRuns.length > 64 && <p role="alert">A subtitle supports up to 64 font ranges.</p>}
      {!!form.fontRuns.length && <ul aria-label="Selected text fonts">{form.fontRuns.map(run =>
        <li key={run.start}>{Array.from(form.text).slice(run.start, run.end).join('')} · {catalog?.find(f => f.id === run.fontProfile)?.label ?? run.fontProfile}</li>)}</ul>}
      {([['start', 'Subtitle start (timeline seconds)'], ['end', 'Subtitle end (timeline seconds)'],
        ['width', 'Subtitle width (at 320 px)'], ['fontSize', 'Subtitle font size (at 320 px)']] as const)
        .map(([key,label]) => <label key={key}>{label} <input value={form[key]} onChange={e => change({ [key]: e.target.value })} /></label>)}
      <label>Subtitle font <select aria-label="Subtitle font" value={form.fontProfile} disabled={!catalog}
        onChange={e => change({ fontProfile: e.target.value })}>
        {!saved && <option value="">Use project default</option>}
        {savedProfile && !catalog?.some(font => font.id === savedProfile)
          && <option value={savedProfile}>Keep saved font ({savedProfile})</option>}
        {catalog?.map(font => <option key={font.id} value={font.id}>{font.label}</option>)}
      </select></label>
      {catalog === undefined && catalogScope && <p role="status">Loading subtitle fonts…</p>}
      {catalog === null && <><p role="alert">Subtitle font catalog unavailable. No font was substituted.</p>
        <button type="button" onClick={() => reload(previous => previous + 1)}>Retry subtitle fonts</button></>}
      <fieldset>
        <legend>Subtitle decoration</legend>
        <label>Decoration <select aria-label="Decoration" value={decoration?.assetId ?? ''} disabled={!decorations} onChange={e => {
          const asset = decorations?.find(item => item.id === e.target.value)
          if (asset) change({ decoration: { assetId: asset.id, placement: asset.placement,
            enabled: true, start: '0', end: interval ? formatRational(subtract(end, start)) : '1/1' } })
        }}>
          <option value="" disabled>Choose a decoration</option>
          {decoration && !decorations?.some(asset => asset.id === decoration.assetId)
            && <option value={decoration.assetId}>{decoration.assetId}</option>}
          {decorations?.map(asset => <option key={asset.id} value={asset.id}>{asset.label}</option>)}
        </select></label>
        {decorations === null && <p role="status">Decoration catalog unavailable.</p>}
        {decoration && <>
          <p>Right of the subtitle box</p>
          <label><input type="checkbox" checked={decoration.enabled}
            onChange={e => change({ decoration: { ...decoration, enabled: e.target.checked } })} />Enable decoration</label>
          <label>Decoration start (cue seconds) <input value={decoration.start}
            onChange={e => change({ decoration: { ...decoration, start: e.target.value } })} /></label>
          <label>Decoration end (cue seconds) <input value={decoration.end}
            onChange={e => change({ decoration: { ...decoration, end: e.target.value } })} /></label>
          <button type="button" onClick={() => change({ decoration: undefined })}>Remove decoration</button>
          {interval && !validDecoration && <p role="alert">Set an increasing decoration interval inside the cue.</p>}
        </>}
      </fieldset>
      <label><input type="checkbox" checked={form.keys.length > 0}
        onChange={e => change({ keys: e.target.checked
          ? [{ id: 'first', time: '0', x: '10', y: '55', opacity: '100' },
            { id: 'last', time: '1', x: '25', y: '62.5', opacity: '60' }] : [] })} />Animate whole subtitle</label>
      {form.keys.map((row, index) => <div key={row.id}>
        {([['time', 'time (cue seconds)'], ['x', 'X (%)'], ['y', 'Y (%)'], ['opacity', 'opacity (%)']] as const)
          .map(([field,label]) => <label key={field}>Subtitle key {index + 1} {label}
            <input value={row[field]} onChange={e => change({ keys: form.keys.map(key =>
              key.id === row.id ? { ...key, [field]: e.target.value } : key) })} /></label>)}
        {form.keys.length > 2 && <button type="button" onClick={() => change({ keys: form.keys.filter(key => key.id !== row.id) })}>
          Remove subtitle key {index + 1}</button>}
      </div>)}
      {form.keys.length > 0 && form.keys.length < 16 && <button type="button" onClick={() => change({
        keys: [...form.keys, { id: crypto.randomUUID(), time: '', x: '25', y: '62.5', opacity: '60' }],
      })}>Add subtitle key</button>}
      {form.text && form.start && form.end && !valid && animationDurations && !animationConflict && !otherChanges && <p role="alert">Use increasing cue times and valid motion keys inside the cue.</p>}
    </fieldset>
  </ConfirmedClipEdit>
}


export interface RangeDraft {
  pin: string
  cue: RangeCue
  start: string
  end: string
  clip: string
  action: RangeIntent | ''
  visit: string
}

export function DialogueRange({ selection, change, scope, deny, fps, projection, locks, transport, ...edit }: ConfirmedEditProps & {
  deny: () => void
  scope: string
  selection: RangeDraft | null
  change: (draft: RangeDraft | null) => void
  fps: number
  projection: TimelineProjection | null
  locks: readonly string[]
  transport: RefObject<PreviewTransport | null>
}) {
  const { t } = useTranslation()
  const [notice, setNotice] = useState('')
  const field = useRef<HTMLInputElement>(null)
  const { start, end, action, clip, visit } = selection ?? { start: '', end: '', action: '', clip: '', visit: '' }
  const cue = selection?.cue
  const from = rangeTime(start), until = rangeTime(end)
  const valid = projection && from && until && compare(until, timelineDuration(projection)) <= 0 &&
    compare(subtract(until, from), MIN_VISIBLE_DURATION) >= 0
  const track = projection?.tracks.find(r => r.clips.some(c => c.clipId === clip))
  const target = track?.clips.find(c => c.clipId === clip)
  const supported = valid && target && supportsRange(projection, target, locks) &&
    compare(target.start, from) <= 0 && compare(target.end, until) >= 0
  const plan = supported && action ? rangePlan(target, from, until, action, visit) : null
  const frame = rational(1n, BigInt(fps))
  useLayoutEffect(() => {
    field.current?.focus({ preventScroll: true })
    field.current?.scrollIntoView({ block: 'nearest' })
  }, [!!selection])
  function update(patch: Partial<RangeDraft>) {
    if (!selection) return
    transport.current?.pause()
    setNotice('')
    change({ ...selection, ...patch, visit: crypto.randomUUID() })
  }
  function endpoint(name: 'start' | 'end', value: Rational | null) {
    const label = name === 'start' ? t('timeline.range.in') : t('timeline.range.out')
    const set = (v?: Rational) => { if (v) update({ [name]: fmt(v) }) }
    return <div className="flex flex-wrap items-center gap-2">
      <label>{label} <input ref={name === 'start' ? field : undefined} size={12} value={selection?.[name]}
        onChange={e => update({ [name]: e.target.value })} /></label>
      <button type="button" aria-label={label + ' −1f'} disabled={!value || compare(value, frame) < 0}
        onClick={() => value && set(subtract(value, frame))}>−1f</button>
      <button type="button" aria-label={label + ' +1f'} disabled={!value}
        onClick={() => value && set(add(value, frame))}>+1f</button>
      <button type="button" onClick={() => set(transport.current?.pause())}>{t('timeline.range.capture')} · {label}</button>
    </div>
  }
  function audition(loop: boolean) {
    if (!valid) return
    const result = transport.current?.auditionRange?.(from, until, loop)
    setNotice(result === 'playing' ? '' : result === 'silent' ? t('timeline.range.silent') : t('timeline.range.unavailable'))
  }
  const afterEnd = plan && target && action === 'keep' ? until
    : plan && target && action === 'gap' && until && compare(target.end, until) === 0 ? from : target?.end
  const duration = projection && afterEnd && projection.clips.reduce((last, c) =>
    c !== target && compare(c.end, last) > 0 ? c.end : last, afterEnd)
  return <div className="dialogue-range" style={{ minWidth: 0, overflowWrap: 'anywhere' }} onKeyDown={e => e.stopPropagation()}>
    <ConfirmedClipEdit {...edit} rangeDenied={deny} rangeScope={scope} edit={t('timeline.range.title')} confirmLabel={t('timeline.range.confirm')}
      rangeLabels={{ preview: t('timeline.range.preview'), retry: t('timeline.range.retry'), cancel: t('timeline.range.cancel'),
        result: t('timeline.range.result'), unknown: t('timeline.range.unknown'), verified: t('timeline.range.verified') }}
      validatePreview={(body, reply) => target && coversPlan(body, reply, target) ? undefined : t('timeline.range.mismatch')}
      inputIdentity={JSON.stringify([selection?.pin, visit, fps, locks, target?.contentDigest, target?.mediaStreamId])}
      draft={plan && target && duration && from && until && action ? () => {
        const attempt = rangePlan(target, from, until, action, crypto.randomUUID())!
        transport.current?.pause()
        return { steps: attempt.steps, ranges: [target.clipId + ' · ' + span(target.start, target.end) + ' → ' + plan.after.join(' + '),
          t('timeline.range.source') + ' ' + plan.source + ' · ' + target.mediaStreamId + ' · ' + target.contentDigest,
          t('timeline.range.timeline') + ' ' + fmt(timelineDuration(projection!)) + ' → ' + fmt(duration),
          edit.head!.revisionId + ' · ' + edit.head!.contentHash,
          ...(action === 'isolate' ? [t('timeline.range.middle') + ' ' + attempt.middle] : [])] }
      } : null}>
      {cue && <>
      <p>{t('timeline.range.temporary')}</p>
      <blockquote>{cue.text} · {span(cue.from, cue.until)}</blockquote>
      {endpoint('start', from)}
      {endpoint('end', until)}
      <div className="flex flex-wrap gap-2">
        <button type="button" onClick={() => update({ start: fmt(cue.from), end: fmt(cue.until) })}>{t('timeline.range.reset')}</button>
        <button type="button" disabled={!valid} onClick={() => audition(false)}>{t('timeline.range.once')}</button>
        <button type="button" disabled={!valid} onClick={() => audition(true)}>{t('timeline.range.loop')}</button>
        <button type="button" onClick={() => transport.current?.pause()}>{t('timeline.range.stop')}</button>
        <button type="button" onClick={() => { transport.current?.pause(); change(null) }}>{t('timeline.range.discard')}</button>
      </div>
      <p role="status">{valid ? t('timeline.range.duration') + ' ' + fmt(subtract(until, from)) + ' s · ' + fps + ' fps' : t('timeline.range.invalid')} {notice}</p>
      <label>{t('timeline.range.placement')} <select style={{ maxWidth: '100%' }} value={clip} onChange={e => update({ clip: e.target.value, action: '' })}>
        <option value="">{t('timeline.range.choose')}</option>
        {projection?.tracks.flatMap(r => r.clips.map(c => <option key={c.clipId} value={c.clipId}>
          {r.name} · {r.type} · {c.clipId} · {span(c.start, c.end)} · {c.artifactId}
        </option>))}
      </select></label>
      {clip && !supported && <p role="alert">{t('timeline.range.unsafe')}</p>}
      {supported && <p>{track?.type === 'VIDEO' ? t('timeline.range.video') : t('timeline.range.audio')}</p>}
      <label>{t('timeline.range.action')} <select disabled={!supported} style={{ maxWidth: '100%' }} value={action}
        onChange={e => update({ action: e.target.value as RangeIntent })}>
        <option value="">{t('timeline.range.choose')}</option>
        <option value="keep">{t('timeline.range.keep')}</option>
        <option value="gap">{t('timeline.range.gap')}</option>
        <option value="isolate">{t('timeline.range.isolate')}</option>
      </select></label>
      {supported && action && !plan && <p role="alert">{t('timeline.range.edge')}</p>}
      </>}
    </ConfirmedClipEdit>
  </div>
}
