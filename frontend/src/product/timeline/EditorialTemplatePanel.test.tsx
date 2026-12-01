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
