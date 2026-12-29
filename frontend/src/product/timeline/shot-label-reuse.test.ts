import { describe, expect, it } from 'vitest'
import { planShotLabelReuse, selectShotLabelReuse } from './shot-label-reuse'
import { shotLabelKey, type ShotLabel } from './shot-labels'
import { projectSnapshotJson } from './timeline-projection'

const key = (track: string, clip: string) => shotLabelKey(track, clip)
const shot = (clipId: string, overrides: object = {}) => ({
  clipId, sourceKind: 'MEDIA_STREAM', artifactId: 'version',
  contentDigest: 'a'.repeat(64), mediaStreamId: 'video-0', startTime: '2/1', endTime: '4/1',
  trimStart: '1/3', trimEnd: '7/3', temporalMapping: { kind: 'CONSTANT_RATE', rate: { numerator: 1, denominator: 1 }, direction: 'FORWARD' },
  ...overrides,
})
const sourceKey = key('main', 'original')
const labels = new Map<string, ShotLabel>([[sourceKey, 'INTERVIEW']])
const video = (trackId: string, ...clips: ReturnType<typeof shot>[]) => ({ trackId, type: 'video', clips })
const doc = (...tracks: ReturnType<typeof video>[]) => projectSnapshotJson(JSON.stringify({ schemaVersion: 'timeline-2.0', tracks }))
const source = doc(video('main', shot('original')))
const match = (...tracks: ReturnType<typeof video>[]) => planShotLabelReuse(source, doc(...tracks), labels)

describe('shot label reuse against saved canonical clips', () => {
  it('matches a moved clip with different identity on the exact rational source interval', () => {
    const rows = match(video('other', shot('new', { startTime: '8/1', endTime: '10/1', trimStart: '2/6', trimEnd: '14/6' })))
    const target = key('other', 'new')
    expect(rows).toMatchObject([{ key: sourceKey, reason: 'unique', destinations: [{ clipId: 'new', trackId: 'other' }] }])
    expect(selectShotLabelReuse(rows, new Map([[sourceKey, target]]), new Map(), new Map()))
      .toEqual(new Map([[target, 'INTERVIEW']]))
  })

  it('rejects an unpinned clip before proposing label matches', () => {
    expect(() => match(video('main', shot('original', { artifactId: undefined })))).toThrow('Invalid clip artifact')
  })

  it.each([{ artifactId: 'another-version' }, { contentDigest: 'b'.repeat(64) }, { mediaStreamId: 'video-1' }])(
    'requires review if an original clip changes its canonical footage or stream (%j)', overrides => {
      const rows = match(video('main', shot('original', overrides)), video('other', shot('exact-elsewhere')))
      expect(rows).toMatchObject([{ reason: 'replaced', destinations: [{ clipId: 'original' }, { clipId: 'exact-elsewhere' }] }])
    })

  it('distinguishes a changed rational source interval and duplicates across tracks', () => {
    const trimmed = match(video('main', shot('original', { trimEnd: '84067193044249259/36028797018963968' })))
    expect(trimmed).toMatchObject([{ reason: 'trimmed' }])
    expect(match(video('main', shot('original')), video('inset', shot('duplicate'))))
      .toMatchObject([{ reason: 'duplicate', destinations: [{ trackId: 'main' }, { trackId: 'inset' }] }])
    expect(match(video('main', shot('unrelated', { artifactId: 'another' }))))
      .toMatchObject([{ reason: 'missing', destinations: [] }])
  })

  it('protects existing labels and explicit clears and rejects two claims on the same destination', () => {
    const rows = match(video('main', shot('original')))
    const other = key('other', 'local')
    const choice = new Map([[sourceKey, sourceKey]])
    const local = new Map<string, ShotLabel>([[other, 'OTHER']])
    expect(selectShotLabelReuse(rows, choice, local, local)).toEqual(new Map([[other, 'OTHER'], [sourceKey, 'INTERVIEW']]))
    const existing = new Map<string, ShotLabel>([[sourceKey, 'OTHER']])
    expect(selectShotLabelReuse(rows, choice, existing, new Map())).toBeNull()
    expect(selectShotLabelReuse(rows, choice, new Map(), existing)).toBeNull()
    expect(selectShotLabelReuse([...rows, { ...rows[0], key: other }], new Map([...choice, [other, sourceKey]]),
      new Map(), new Map())).toBeNull()
  })
})
