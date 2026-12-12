import {
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
} from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { Composer } from './Composer'
import { palette } from './graph'
vi.mock('./Process', () => ({ Process: () => null }))
const http = vi.hoisted(() => vi.fn())
vi.mock('../../api/app/versionless-api', () => ({
  versionlessApi: { request: http },
}))
vi.mock('../../api/oidc-transport', () => ({
  sessionBoundRequest: (f: () => Promise<{ data: unknown }>) =>
    f().then((r) => r.data),
}))
vi.mock('../../foundation/projectContext', () => ({
  useProjectContext: () => null,
}))
const click = (name: string) => fireEvent.click(screen.getByText(name))
const setup = async () => {
  http.mockResolvedValueOnce({ data: [] })
  render(<Composer tenant="t" project="p" workspace="w" />)
  await screen.findByText(/No workflows yet/)
  fireEvent.change(screen.getByLabelText('Workflow name'), {
    target: { value: 'Draft' },
  })
  for (const [, , name] of palette) click('+ ' + name)
  click('Connect compatible ports')
  click('Disconnect review → gate')
  click('Check connections')
  expect(screen.getByRole('status', { name: 'Editor' }).textContent).toContain(
    'Connect review',
  )
  click('Undo local edit')
}
afterEach(() => {
  cleanup()
  http.mockReset()
})
it('recovers an accepted creation without repeating a lost POST', async () => {
  await setup()
  http.mockRejectedValueOnce(new Error('response lost'))
  click('Save draft')
  await screen.findByText(/Local work kept/)
  const definition = {
    ...http.mock.calls[1][0].data,
    definitionId: 'one',
    versionNumber: 1,
    optimisticVersion: 1,
    status: 'DRAFT',
  }
  expect(definition.nodes).toHaveLength(8)
  expect(definition.edges).toHaveLength(7)
  expect(
    definition.nodes.find((n: { nodeId: string }) => n.nodeId === 'draft')
      .configValues.bindings.mark.key,
  ).toBe('evidence')
  expect((screen.getByText('Save draft') as HTMLButtonElement).disabled).toBe(
    true,
  )
  http
    .mockResolvedValueOnce({ data: [definition] })
    .mockResolvedValueOnce({
      data: { definition, editableProfile: true, planDigest: 'abc' },
    })
    .mockResolvedValueOnce({ data: { revision: 0, positions: {} } })
  click('Reconcile')
  await screen.findByText(/Opened v1/)
  expect(http.mock.calls.filter(([arg]) => arg.method === 'POST')).toHaveLength(
    1,
  )
})
it('retains the acknowledgement on refresh failure and the local losing edit on conflict', async () => {
  await setup()
  http
    .mockImplementationOnce(({ data }) =>
      Promise.resolve({
        data: {
          ...data,
          definitionId: 'one',
          versionNumber: 1,
          optimisticVersion: 4,
          status: 'DRAFT',
        },
      }),
    )
    .mockRejectedValueOnce(Error('refresh'))
  click('Save draft')
  await screen.findByText(/Local work kept/)
  expect(screen.getByText(/token 4/)).toBeTruthy()
  fireEvent.change(screen.getByLabelText('Workflow name'), {
    target: { value: 'Losing edit' },
  })
  http.mockRejectedValueOnce({
    response: { status: 409, data: { detail: 'Stale token' } },
  })
  click('Save draft')
  await waitFor(() =>
    expect(
      screen.getByRole('status', { name: 'Editor' }).textContent,
    ).toContain('Stale token'),
  )
  expect(screen.getByDisplayValue('Losing edit')).toBeTruthy()
  expect(http.mock.calls[3][0].data.optimisticVersion).toBe(4)
})
