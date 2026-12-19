import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { SourceQuality } from './SourceQuality'

const { read, upload } = vi.hoisted(() => ({ read: vi.fn(), upload: vi.fn() }))
vi.mock('../../api/app/asset.gateway', () => ({
  assetGateway: { uploadSource: upload, readSourceContent: async () => ({ ok: false }) },
}))
vi.mock('../../api/source-representations', async importOriginal => ({
  ...await importOriginal<typeof import('../../api/source-representations')>(),
  inspectSource: async () => ({ sourcePlaybackStart: '0/1', observationHash: 'obs' }),
  mediaActor: async () => 'actor',
  discoverRepresentation: async () => ({
    state: 'COMPLETED', generation: 1, executionId: 'exec', artifactId: 'output',
    outputDigest: 'digest', byteLength: 1, observationHash: 'obs', verification: {},
  }),
  representationBytes: read,
}))

const pin = { tenant: 't', project: 'p', artifactId: 'source', streamId: 'video', contentDigest: 'original' }
const mount = () => render(<SourceQuality pin={pin} actor="actor" onImported={async () => {}} />)
const save = 'Save picture to library'
const retry = 'Retry original copy'
const denied = { ok: false, code: 'AUTHORIZATION_DENIED', retryable: false }

beforeEach(() => {
  vi.spyOn(HTMLMediaElement.prototype, 'pause').mockImplementation(() => {})
  read.mockResolvedValue(new Blob(['x']))
  upload.mockResolvedValue(denied)
})
afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
  sessionStorage.clear()
  vi.restoreAllMocks()
  vi.resetAllMocks()
})

it.each(['read', 'upload'])('ends a fresh copy after %s denial', async stage => {
  if (stage === 'read') read.mockRejectedValueOnce({ response: { status: 403 } })
  const panel = mount()
  fireEvent.click(await screen.findByText(save))
  await screen.findByText(stage === 'read' ? /Cannot read or verify/ : /Upload refused/)
  expect(upload).toHaveBeenCalledTimes(stage === 'read' ? 0 : 1)
  expect(screen.queryByText(retry)).toBeNull()
  panel.unmount()
  mount()
  expect(await screen.findByText(save)).toHaveProperty('disabled', false)
  expect(screen.queryByText(retry)).toBeNull()
})

it.each(['VALIDATION', 'NETWORK'])('retains %s uncertainty on later denial', async code => {
  upload.mockResolvedValueOnce({ ok: false, code, retryable: code === 'NETWORK' })
  const panel = mount()
  fireEvent.click(await screen.findByText(save))
  await screen.findByText(/Not confirmed/)
  if (code === 'NETWORK') {
    panel.unmount()
    mount()
  }
  fireEvent.click(await screen.findByText(retry))
  await screen.findByText(/Not confirmed/)
  expect(upload.mock.calls.map(args => args[3])).toEqual(['master-exec', 'master-exec'])
  expect(screen.getByText(retry)).toHaveProperty('disabled', false)
})

it('does not dispatch without a recoverable command', async () => {
  mount()
  const button = await screen.findByText(save)
  vi.stubGlobal('sessionStorage', { getItem: () => null, setItem: () => { throw new Error('quota') } })
  fireEvent.click(button)
  await screen.findByText(/Cannot record this operation/)
  expect(upload).not.toHaveBeenCalled()
  expect(screen.queryByText(retry)).toBeNull()
})
