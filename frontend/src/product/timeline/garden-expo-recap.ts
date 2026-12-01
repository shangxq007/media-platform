import { z } from 'zod'
import templateBytes from './garden-expo-recap.template.json'
import { generateCutSuggestions, type CutDecision } from './cut-suggestion-generation'
import type { CutSuggestion } from './cut-suggestions'
import { readCutRoleBinding } from './template-cut-binding'
import { SHOT_LABELS, readShotLabels, videoShotClips, type ShotLabelsPin } from './shot-labels'
import { projectSnapshotJson, type TimelineProjection } from './timeline-projection'
import { verifySavedSnapshotContent } from './snapshot-integrity'
import { formatRational } from './trim'

const role = z.enum(['interview', 'garden-wide', 'chapter-opening'])
export type RecapRole = z.infer<typeof role>
export const gardenExpoRecap = z.strictObject({
  schema: z.literal('platform.garden-expo-recap.v1'),
  id: z.literal('garden-expo-recap'),
  version: z.literal(1),
  title: z.string().min(1),
  roles: z.array(z.strictObject({ id: role, label: z.enum(SHOT_LABELS) })),
  cuts: z.array(z.strictObject({ from: role, to: role })),
}).parse(templateBytes)

export type SavedRecapLabels = { version: number; document: unknown }
export type RecapChoices = Partial<Record<RecapRole, string>>
export type RecapBasis = ShotLabelsPin & { templateId: string; templateVersion: number; labelVersion: number }

export function planGardenExpoRecap(tenantId: string, pin: ShotLabelsPin, timeline: TimelineProjection,
  saved: SavedRecapLabels, choices: RecapChoices = {}) {
  if (!Number.isSafeInteger(saved.version) || saved.version < 0) throw new Error('A saved label-set version is required.')
  const labels = readShotLabels(saved.document, pin, timeline)
  if (saved.version === 0 && labels.size !== 0) throw new Error('Version zero cannot supply confirmed labels.')
  const basis: RecapBasis = { ...pin, templateId: gardenExpoRecap.id, templateVersion: gardenExpoRecap.version, labelVersion: saved.version }
  const clips = videoShotClips(timeline)
  const roles = gardenExpoRecap.roles.map(({ id, label }) => {
    const candidates = clips.filter(clip => labels.get(clip.key) === label).map(clip => ({
      key: clip.key, trackId: clip.trackId, clipId: clip.clipId, timelineStart: formatRational(clip.time), label,
    })).sort((a, b) => a.key < b.key ? -1 : a.key > b.key ? 1 : 0)
    const choice = choices[id]
    const selected = choice !== undefined ? candidates.find(clip => clip.key === choice) : candidates.length === 1 ? candidates[0] : undefined
    const status = selected ? 'RESOLVED' : choice !== undefined ? 'INVALID_CHOICE' : candidates.length ? 'AMBIGUOUS' : 'MISSING'
    return { id, label, status, candidates, selected: selected ?? null }
  })
  const { report, suggestions } = generateCutSuggestions(pin, timeline, saved.document)
  const proposed: CutSuggestion[] = []
  const decisions: CutDecision[] = []
  const cuts = gardenExpoRecap.cuts.map(({ from, to }) => {
    const left = roles.find(row => row.id === from)?.selected
    const right = roles.find(row => row.id === to)?.selected
    if (!left || !right) return { from, to, decision: null, reason: 'Resolve both roles to review this cut.' }
    const decision = report.decisions.find(d => d.trackId === left.trackId && d.trackId === right.trackId
      && d.outgoingClipId === left.clipId && d.incomingClipId === right.clipId)
    if (!decision) return { from, to, decision: null, reason: 'The selected shots do not share this cut on one track.' }
    decisions.push(decision)
    const suggestion = suggestions.suggestions.find(s => s.id === decision.suggestionId)
    if (suggestion) {
      const cutRole = from + ' → ' + to
      const binding = readCutRoleBinding({ role: cutRole, transition: suggestion.transition }, {
        ...pin, tenantId, bindings: [{ ...suggestion, role: cutRole }],
      })
      const { trackId, outgoingClipId, incomingClipId, cutTime } = binding.resolvedRole
      proposed.push({ ...suggestion, trackId, outgoingClipId, incomingClipId, cutTime, transition: binding.recipe })
    }
    return { from, to, decision, reason: decision.reason }
  })
  const key = JSON.stringify([basis, roles.map(row => row.selected?.key ?? row.status), proposed.map(row => row.id)])
  return { basis, roles, cuts, decisions, suggestions: proposed, key }
}

export type GardenExpoRecapPlan = ReturnType<typeof planGardenExpoRecap>

/** Callable workflow entry. Use a saved-label GET receipt and the exact pinned snapshot bytes. */
export async function runGardenExpoRecap(tenantId: string, pin: ShotLabelsPin, snapshot: { revisionId: string; canonicalTimelineJson: string },
  saved: SavedRecapLabels, choices?: RecapChoices) {
  if (!tenantId || !pin.projectId || snapshot.revisionId !== pin.baseRevisionId
      || !(await verifySavedSnapshotContent(snapshot.canonicalTimelineJson, pin.baseContentHash))) {
    throw new Error('The snapshot does not match the pinned project revision.')
  }
  return planGardenExpoRecap(tenantId, pin, projectSnapshotJson(snapshot.canonicalTimelineJson), saved, choices)
}
