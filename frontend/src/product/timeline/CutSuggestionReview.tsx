import { useState } from 'react'
import { Button } from '../../components/design-system'
import type { CanonicalHeadReference } from './gateways'
import { CUT_SUGGESTIONS_SCHEMA, readCutSuggestions, suggestionPinIssue, type CutSuggestion } from './cut-suggestions'

export function CutSuggestionReview({ head, disabled, onLocate, onClear }: {
  head: CanonicalHeadReference | null
  disabled: boolean
  onLocate: (suggestion: CutSuggestion) => void
  onClear: () => void
}) {
  const [open, setOpen] = useState(false)
  const [input, setInput] = useState('')
  const [suggestions, setSuggestions] = useState<CutSuggestion[]>([])
  const [selectedId, setSelectedId] = useState('')
  const [skipped, setSkipped] = useState<ReadonlySet<string>>(new Set())
  const [issue, setIssue] = useState('')
  const selected = suggestions.find(row => row.id === selectedId)
  const pinIssue = selected ? suggestionPinIssue(selected, head) : null
  const isSkipped = !!selected && skipped.has(selected.id)

  function load() {
    onClear()
    setIssue('')
    try {
      const next = readCutSuggestions(JSON.parse(input))
      setSuggestions(next)
      setSelectedId(next[0]?.id ?? '')
      setSkipped(new Set())
    } catch (error) {
      setSuggestions([])
      setSelectedId('')
      setSkipped(new Set())
      setIssue(error instanceof SyntaxError ? 'The suggestions are not valid JSON.'
        : error instanceof Error ? error.message : 'Could not load suggestions.')
    }
  }

  return <section aria-label="Cut suggestion review">
    <Button type="button" aria-expanded={open} disabled={disabled} onClick={() => {
      if (open) onClear()
      setOpen(!open)
    }}>{open ? 'Close cut suggestions' : 'Review cut suggestions'}</Button>
    {open && <>
      <p>Load a {CUT_SUGGESTIONS_SCHEMA} file’s JSON. Review and skip choices stay in this editor.</p>
      <label>Cut suggestions JSON <textarea value={input} disabled={disabled} rows={3} onChange={e => setInput(e.target.value)} /></label>
      <Button type="button" disabled={disabled || !input.trim()} onClick={load}>Load suggestions</Button>
      <label>Suggestion <select value={selectedId} disabled={disabled || !suggestions.length} onChange={e => {
        onClear(); setIssue(''); setSelectedId(e.target.value)
      }}>
        <option value="">Choose a suggestion</option>
        {suggestions.map(row => <option key={row.id} value={row.id}>{row.id}{skipped.has(row.id) ? ' · Skipped' : ''}</option>)}
      </select></label>
      {selected && <div aria-label="Selected suggestion">
        <p>Reason · {selected.reason}</p>
        <p>{selected.trackId} · {selected.outgoingClipId} → {selected.incomingClipId} at {selected.cutTime} s</p>
        <p>{[selected.transition.definitionId, 'direction' in selected.transition && selected.transition.direction,
          'curve' in selected.transition && selected.transition.curve, selected.transition.duration + ' s'].filter(Boolean).join(' · ')}</p>
        {pinIssue && <p role="status">{pinIssue}</p>}
        {isSkipped && <p role="status">Skipped in this editor.</p>}
        <Button type="button" disabled={disabled || isSkipped || !!pinIssue} onClick={() => {
          setIssue('')
          try { onLocate(selected) }
          catch (error) { setIssue(error instanceof Error ? error.message : 'Cut unavailable.') }
        }}>Locate cut</Button>
        <Button type="button" disabled={disabled} onClick={() => {
          onClear(); setIssue('')
          setSkipped(previous => {
            const next = new Set(previous)
            if (next.has(selected.id)) next.delete(selected.id)
            else next.add(selected.id)
            return next
          })
        }}>{isSkipped ? 'Review skipped suggestion' : 'Skip suggestion'}</Button>
      </div>}
      {issue && <p role="alert">{issue}</p>}
    </>}
  </section>
}
