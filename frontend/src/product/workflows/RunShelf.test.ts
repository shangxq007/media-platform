import { expect, it } from 'vitest'
import { eligible, stage, type Installation } from './RunShelf'
import type { Definition } from './graph'
import type { Detail } from './Process'

it('keeps typed packages and unapproved recipes out of the animation shortcut', () => {
  const definition = { definitionId: 'a', status: 'PUBLISHED' } as Definition
  const contract = {
    format: 'private-creative-package.v1',
    actions: ['WAIT', 'PREPARE_PROPOSAL'],
  }
  const instance = {
    definitionId: 'a',
    file: { manifest: { contract } },
    recipe: {},
    font: {},
  } as Installation
  expect(eligible(instance, definition)).toBe(true)
  expect(eligible({ ...instance, recipe: undefined }, definition)).toBeFalsy()
  contract.format = 'private-creative-package.v2'
  expect(eligible(instance, definition)).toBe(false)
})
it('does not report cancellation before the terminal projection', () => {
  const detail = {
    handoff: {
      run: { steps: [], status: 'RUNNING' },
      cancelRequested: true,
      pending: [],
    },
  } as unknown as Detail
  expect(stage(detail)).toMatch(/requested/)
  detail.handoff.run.status = 'CANCELLED'
  expect(stage(detail)).toMatch(/^Cancelled/)
})
