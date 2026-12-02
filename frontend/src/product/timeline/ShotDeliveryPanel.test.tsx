import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { versionlessApi } from '../../api/app/versionless-api'
import { ShotDeliveryPanel } from './ShotDeliveryPanel'
import { contentHash, projectId, revisionId, timelineId } from './types'

afterEach(() => { cleanup(); vi.restoreAllMocks() })

it('retains the admission receipt after retry and a forbidden delivery refresh', async () => {
  const head = {
    projectId: projectId('project'), timelineId: timelineId('timeline'),
    revisionId: revisionId('revision'), contentHash: contentHash('A'.repeat(43) + '='),
  }
  const receipt = { runId: 'f5edae2b-9e94-4e99-a506-f69c1978a2cc', admission: 'ACCEPTED' }
  const get = vi.spyOn(versionlessApi, 'get').mockRejectedValue({ response: { status: 403 } })
  const post = vi.spyOn(versionlessApi, 'post').mockRejectedValueOnce(new Error('Connection lost'))
    .mockResolvedValue({ data: receipt })
  render(<ShotDeliveryPanel project={head.projectId} head={head} tenant="tenant" placement="placement" tracks={[]}
    disabled={false} access={{ blocked: false, canStart: () => true, claim: () => true, release: vi.fn() }}
    readback={vi.fn()} onAccepted={vi.fn()} />)
  await screen.findByText('Could not load project deliveries.')
  fireEvent.change(screen.getByLabelText('Production pass'), { target: { value: 'FINAL' } })
  const button = screen.getByRole('button', { name: 'Produce picture for placement' })
  fireEvent.click(button)
  await screen.findByText(/Production request could not be verified/)
  fireEvent.click(button)
  expect(await screen.findByText('Production request accepted. Run ' + receipt.runId + '.')).toBeTruthy()
  await waitFor(() => expect(get).toHaveBeenCalledTimes(2))
  expect(await screen.findByText('Could not load project deliveries.')).toBeTruthy()
  expect(screen.getByText(new RegExp(receipt.runId))).toBeTruthy()
  expect(post.mock.calls).toHaveLength(2)
  expect(post.mock.calls[1]).toEqual(post.mock.calls[0])
})
