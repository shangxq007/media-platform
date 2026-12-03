import { act, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { DEFAULT_COMPOSITION_ASPECT } from '../../contracts/app/composition-aspect'
import * as planner from '../../api/editorial-template'
import type { CanonicalHeadReference } from './gateways'
import { EditorialTemplatePanel } from './EditorialTemplatePanel'

const pin = { projectId: 'project', baseRevisionId: 'revision', baseContentHash: 'hash' }
const timeline = { tracks: [], clips: [], transitions: [], audioRoutes: [], compositionAspectRatio: DEFAULT_COMPOSITION_ASPECT }
function result(input: planner.TemplatePlanInput, duration: string): planner.EditorialPlan {
  const t = input.template
  return {
    basis: { ...pin, templateId: t.id, templateVersion: t.version, templateDigest: 'a'.repeat(64),
      recipe: t.recipe, vocabularyId: t.vocabulary.id, vocabularyVersion: t.vocabulary.version, savedLabelVersion: 2 },
    roles: [], shots: [], cuts: [], duration, targetDuration: input.targetDuration ?? null, shortfall: '0',
    operations: [{ definitionId: 'timeline.delete', target: { clipIds: ['clip'] } }], issues: [], exclusions: [],
  }
}
function mount() {
  const onStageCuts = vi.fn()
  render(<EditorialTemplatePanel pin={pin} timeline={timeline} onStageCuts={onStageCuts}
    head={{ projectId: pin.projectId, revisionId: pin.baseRevisionId, contentHash: pin.baseContentHash } as CanonicalHeadReference}
    tenant="tenant" disabled={false} readback={async () => undefined} onAccepted={vi.fn()}
    access={{ blocked: false, canStart: () => true, claim: () => true, release: vi.fn() }} />)
  fireEvent.click(screen.getByRole('button', { name: 'Open editorial templates' }))
  const list = screen.getByRole('combobox', { name: 'Editorial template' }) as HTMLSelectElement
  if (!list.value) {
    expect(screen.queryByRole('button', { name: 'Plan editorial template' })).toBeNull()
    fireEvent.change(list, { target: { value: list.options[1].value } })
  }
  return onStageCuts
}
afterEach(() => vi.restoreAllMocks())

it('uses the selected versioned definition and structured duration, and stages only after Plan', async () => {
  const browser = vi.spyOn(planner, 'planEditorialTemplate').mockImplementation(async (_pin, input) => result(input, '61/1'))
  mount()
  fireEvent.change(screen.getByLabelText('Target duration (seconds)'), { target: { value: '61' } })
  fireEvent.click(screen.getByRole('button', { name: 'Plan editorial template' }))
  await screen.findByText('Planned 61/1 s · Shortfall 0 s')
  expect(browser.mock.calls[0][0]).toEqual(pin)
  expect(browser.mock.calls[0][1]).toMatchObject({ targetDuration: '61', template: { version: 1, vocabulary: { version: 1 } } })
  expect((screen.getByRole('button', { name: 'Preview editorial template' }) as HTMLButtonElement).disabled).toBe(true)
  fireEvent.click(screen.getByRole('button', { name: 'Stage template operations' }))
  expect((screen.getByRole('button', { name: 'Preview editorial template' }) as HTMLButtonElement).disabled).toBe(false)
})

it('retires a late plan when the same template is closed and opened again', async () => {
  let retire!: () => void
  const browser = vi.spyOn(planner, 'planEditorialTemplate')
    .mockImplementationOnce((_pin, input) => new Promise(resolve => { retire = () => resolve(result(input, '10/1')) }))
    .mockImplementationOnce(async (_pin, input) => result(input, '11/1'))
  mount()
  fireEvent.click(screen.getByRole('button', { name: 'Plan editorial template' }))
  fireEvent.click(screen.getByRole('button', { name: 'Close editorial templates' }))
  fireEvent.click(screen.getByRole('button', { name: 'Open editorial templates' }))
  fireEvent.click(screen.getByRole('button', { name: 'Plan editorial template' }))
  await screen.findByText('Planned 11/1 s · Shortfall 0 s')
  await act(async () => retire())
  await waitFor(() => expect(screen.queryByText('Planned 10/1 s · Shortfall 0 s')).toBeNull())
  expect(browser.mock.calls[0][2].aborted).toBe(true)
})


it('forwards checked-on-the-server cut proposals to the shared draft without opening a private confirmation', async () => {
  const step = { definitionId: 'timeline.transition.cross-dissolve.create' as const, target: { clipId: 'a' },
    parameters: { transitionId: 't', incomingClipId: 'b', duration: '1/2' } }
  vi.spyOn(planner, 'planEditorialTemplate').mockImplementation(async (_pin, input) => ({
    ...result(input, ''), duration: null, cuts: [{ from: 'INTERVIEW', to: 'GARDEN_WIDE', trackId: 'v',
      outgoingClipId: 'a', incomingClipId: 'b', cutTime: '3/1', outcome: 'SUGGEST',
      reason: 'A dissolve is proposed.', transition: { definitionId: 'video.cross-dissolve', duration: '1/2' } }],
    operations: [step],
  }))
  const stage = mount()
  fireEvent.change(screen.getByLabelText('Editorial template'), { target: { value: JSON.stringify(['garden-expo-cut-recap', 1]) } })
  fireEvent.click(screen.getByRole('button', { name: 'Plan editorial template' }))
  const button = await screen.findByRole('button', { name: 'Stage template operations' })
  fireEvent.click(button)
  fireEvent.click(button)
  expect(stage).toHaveBeenCalledTimes(2)
  expect(stage.mock.calls[1]).toEqual(stage.mock.calls[0])
  expect(stage).toHaveBeenCalledWith([expect.objectContaining({ trackId: 'v', cutTime: '3/1', step,
    basis: expect.objectContaining({ source: 'TEMPLATE', labelOrigin: 'SAVED', savedLabelVersion: 2,
      template: { id: 'garden-expo-cut-recap', version: 1, digest: 'a'.repeat(64) } }) })])
  expect(screen.queryByRole('button', { name: 'Preview editorial template' })).toBeNull()
})

it('uses only the server candidate list and keeps a blocked explicit pin visible but unselectable', async () => {
  const a = { trackId: 'reel', clipId: 'a', sourceIn: '0/1', sourceOut: '2/1' }
  const b = { trackId: 'reel', clipId: 'b', sourceIn: '1/1', sourceOut: '6/1' }
  const gap = 'Requested Sound source [6/1, 12/1) s · reel / c · audio:s1 · Missing source audio [3752/375, 12/1) s.'
  const role = { id: 'Lead', candidates: [b], selected: b }
  const plan = vi.spyOn(planner, 'planEditorialTemplate')
    .mockImplementationOnce(async (_pin, input) => ({ ...result(input, '8/1'), roles: [role] }))
    .mockImplementationOnce(async (_pin, input) => ({ ...result(input, '8/1'),
      roles: [{ ...role, selected: a }], exclusions: [gap], issues: [gap], operations: [] }))
    .mockImplementationOnce(async (_pin, input) => ({ ...result(input, '8/1'), roles: [role] }))
  mount()
  fireEvent.click(screen.getByRole('button', { name: 'Plan editorial template' }))
  const first = await screen.findByRole('combobox', { name: 'Choose Lead shot' }) as HTMLSelectElement
  const available = (select: HTMLSelectElement) => Array.from(select.options).filter(option => !option.disabled).map(option => option.text)
  expect(available(first)).toEqual(['reel / b · [1/1, 6/1) s'])
  expect(first.selectedOptions[0].text).toContain('reel / b')
  expect(screen.queryByRole('list', { name: 'Excluded sources' })).toBeNull()

  fireEvent.click(screen.getByRole('button', { name: 'Plan editorial template' }))
  await screen.findByRole('list', { name: 'Excluded sources' })
  const blocked = screen.getByRole('combobox', { name: 'Choose Lead shot' }) as HTMLSelectElement
  expect(blocked.selectedOptions[0].text).toBe('reel / a · Unavailable in this plan')
  expect(blocked.selectedOptions[0].disabled).toBe(true)
  expect(available(blocked)).toEqual(['reel / b · [1/1, 6/1) s'])
  expect((screen.getByRole('button', { name: 'Stage template operations' }) as HTMLButtonElement).disabled).toBe(true)
  fireEvent.change(blocked, { target: { value: Array.from(blocked.options).find(option => !option.disabled)!.value } })
  await waitFor(() => expect(plan.mock.calls[2][1].choices).toEqual({ Lead: { trackId: 'reel', clipId: 'b' } }))
})
