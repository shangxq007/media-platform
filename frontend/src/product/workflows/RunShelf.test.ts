import { expect, it } from 'vitest'
import { stage } from './RunShelf'
import type { Detail } from './Process'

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
