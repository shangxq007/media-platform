import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { versionlessApi } from '../../api/app/versionless-api'
import { ShotDeliveryPanel } from './ShotDeliveryPanel'
import { IDENTITY_VIDEO_EFFECT, IDENTITY_VIDEO_TRANSFORM, type ProjectedClip } from './timeline-projection'
import { rational } from './trim'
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
  const [first, retry] = post.mock.calls
  expect(retry.slice(0, 2)).toEqual(first.slice(0, 2))
  expect(retry[2]?.headers).toEqual(first[2]?.headers)
  expect(first[2]?.headers?.["Idempotency-Key"]).toBeTruthy()
  expect(retry[2]?.signal).not.toBe(first[2]?.signal)
})

it('preserves an explicit source interval and prevents admission when a new outgoing transition needs more picture', async () => {
  const firstHead = {
    projectId: projectId('project'), timelineId: timelineId('timeline'),
    revisionId: revisionId('initial'), contentHash: contentHash('A'.repeat(43) + '='),
  }
  const clip: ProjectedClip = {
    clipId: 'placement', trackId: 'video', artifactId: 'source', mediaStreamId: 'source:s0', contentDigest: 'a'.repeat(64),
    start: rational(3n, 4n), end: rational(3n, 2n), sourceStart: rational(3n, 8n), sourceEnd: rational(9n, 8n),
    direction: 'FORWARD', rate: rational(1n, 1n), transform: IDENTITY_VIDEO_TRANSFORM, effect: IDENTITY_VIDEO_EFFECT,
  }
  const interval = { start: '3/8', end: '9/8' }
  vi.spyOn(versionlessApi, 'get').mockImplementation(async (url, config) => ({
    data: url.endsWith('/picture-requirement')
      ? config?.params.baseRevisionId === 'initial'
        ? { placement: interval, outgoingExtra: null, required: interval }
        : { placement: interval, outgoingExtra: { start: '9/8', end: '11/8' }, required: { start: '3/8', end: '11/8' } }
      : { deliveries: [], passes: [] },
  }))
  const post = vi.spyOn(versionlessApi, 'post')
  const panel = (head: typeof firstHead) => <ShotDeliveryPanel project={head.projectId} head={head} tenant="tenant"
    enhancementPlacement={clip} tracks={[]} disabled={false}
    access={{ blocked: false, canStart: () => true, claim: () => true, release: vi.fn() }}
    readback={vi.fn()} onAccepted={vi.fn()} />
  const view = render(panel(firstHead))
  await screen.findByLabelText('Source out (seconds)')
  fireEvent.change(screen.getByLabelText('Source out (seconds)'), { target: { value: '18/16' } })
  view.rerender(panel({ ...firstHead, revisionId: revisionId('next') }))
  await screen.findByText('Missing required picture [9/8, 11/8) s.')
  const field = screen.getByLabelText<HTMLInputElement>('Source out (seconds)')
  const button = screen.getByRole<HTMLButtonElement>('button', { name: 'Upscale picture 2×' })
  expect(field.value).toBe('18/16')
  expect(button.disabled).toBe(true)
  fireEvent.change(field, { target: { value: '11/8' } })
  expect(button.disabled).toBe(false)
  expect(post).not.toHaveBeenCalled()
})
