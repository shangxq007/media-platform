import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { createHash, webcrypto } from 'node:crypto'
import { afterEach, expect, it, vi } from 'vitest'
import * as frames from '../../api/shot-representative-frame'
import { MatchCutEdit } from './MatchCutEdit'
import { IDENTITY_VIDEO_EFFECT, IDENTITY_VIDEO_TRANSFORM, type ProjectedClip } from './timeline-projection'
import { contentHash, projectId, revisionId, timelineId } from './types'
import { parseRational } from './trim'

const t = (value: string) => parseRational(value)!
const left: ProjectedClip = { clipId: 'left', trackId: 'track', artifactId: 'asset', mediaStreamId: 'stream',
  contentDigest: 'a'.repeat(64), start: t('0'), end: t('1'), sourceStart: t('0'), sourceEnd: t('1'),
  rate: t('1'), direction: 'FORWARD', transform: IDENTITY_VIDEO_TRANSFORM, effect: IDENTITY_VIDEO_EFFECT }
const cut = { key: 'cut', trackId: 'track', trackName: 'Video', time: t('1'), left,
  right: { ...left, clipId: 'right', start: t('1'), end: t('2') } }
const head = { projectId: projectId('project'), timelineId: timelineId('timeline'), revisionId: revisionId('r1'),
  contentHash: contentHash('A'.repeat(43) + '=') }

afterEach(() => { cleanup(); vi.unstubAllGlobals(); vi.restoreAllMocks() })

it.each([['left', 'Outgoing'], ['right', 'Incoming']])('rejects swapped %s PNG bytes before publishing either image and recovers on Retry', async (side, name) => {
  vi.stubGlobal('crypto', { subtle: webcrypto.subtle })
  vi.stubGlobal('Image', class { decode() { return Promise.resolve() } })
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue(null)
  let corrupt = true
  const png = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9WEq390AAAAASUVORK5CYII='
  const altered = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAAAAAA6fptVAAAACklEQVR4nGNgAAAAAgABSK+kcQAAAABJRU5ErkJggg=='
  const pngSha256 = createHash('sha256').update(Buffer.from(png, 'base64')).digest('hex')
  vi.spyOn(frames, 'readShotRepresentativeFrame').mockImplementation(async (_pin, trackId, clipId, _signal, time) => ({
    png: corrupt && side === clipId ? altered : png, requestedSampleTime: time!, presentationTimestamp: time!,
    evidence: { projectId: head.projectId, revisionId: head.revisionId, contentHash: head.contentHash,
      trackId, clipId, mediaAssetId: 'asset', artifactId: 'asset', sourceDigest: left.contentDigest, streamId: 'stream',
      requestedSampleTime: time!, presentationTimestamp: time!, nativePts: clipId === 'left' ? '23' : '0', timeBase: '1/24',
      sourceStart: '0/1', sourceEnd: '1/1', pngSha256 },
  }))
  render(<MatchCutEdit cut={cut} fps={24} head={head} raster={{ width: 320, height: 240 }} tenant="tenant" disabled={false}
    access={{ blocked: false, claim: () => true, canStart: () => true, release: vi.fn() }}
    onPreview={vi.fn()} readback={vi.fn()} onAccepted={vi.fn()} />)
  fireEvent.click(screen.getByText('Align match cut'))
  expect((await screen.findByRole('alert')).textContent).toContain(name + ' frame PNG digest')
  expect(screen.queryByLabelText('Alignment overlay')).toBeNull()
  expect(screen.getByRole<HTMLButtonElement>('button', { name: 'Preview match cut' }).disabled).toBe(true)
  corrupt = false
  fireEvent.click(screen.getByRole('button', { name: 'Retry cut frames' }))
  expect(await screen.findByLabelText('Alignment overlay')).toBeDefined()
})

