// @vitest-environment node
import { describe, expect, it } from 'vitest'
import { avcPreviewBlob } from './avc-preview-color'

const concat = (...parts: Uint8Array[]) => Uint8Array.from(parts.flatMap(x => [...x]))
const bytes = (...numbers: number[]) => Uint8Array.from(numbers)
const txt = (s: string) => new TextEncoder().encode(s)
const box = (name: string, ...parts: Uint8Array[]) => {
  const payload = concat(...parts)
  const header = new Uint8Array(4)
  new DataView(header.buffer).setUint32(0, payload.length + 8)
  return concat(header, txt(name), payload)
}
function sps(full: boolean, primaries: number, transfer: number, matrix: number) {
  const octet = (n: number) => n.toString(2).padStart(8, '0')
  const ue0 = '1', ue2 = '011'
  const bits = '010000100000000000011110' + ue0 + ue0 + ue2 + ue0 + '0' + ue0 + ue0
    + '1101' + '001' + '101' + (full ? '1' : '0') + '1' + octet(primaries) + octet(transfer) + octet(matrix)
    + '00000001' // remaining VUI flags / rbsp stop bit
  const packed = bits.padEnd(Math.ceil(bits.length / 8) * 8, '0').match(/.{8}/g)!
  return bytes(0x67, ...packed.map(n => Number.parseInt(n, 2)))
}
function file(nal: Uint8Array, explicit = false, entry = 'avc1') {
  const config = box('avcC', bytes(1, 66, 0, 30, 255, 225, 0, nal.length), nal, bytes(0))
  const prof = box('colr', txt(explicit ? 'nclx' : 'prof'), bytes(11, 12, 13, 14, 15, 16, 17))
  const video = box(entry, new Uint8Array(78), config, prof)
  const index = box('stsd', bytes(0, 0, 0, 0, 0, 0, 0, 1), video)
  const moov = box('moov', box('trak', box('mdia', box('minf', box('stbl', index)))))
  return concat(box('ftyp', txt('isom0000')), moov, box('mdat', bytes(3, 8, 19, 200, 40)))
}
const mp4 = (data: Uint8Array) => new Blob([Uint8Array.from(data)], { type: 'video/mp4' })

describe('full-range AVC preview color metadata', () => {
  it('fills only missing fields and preserves the bytes, sample offsets and ICC box of the source', async () => {
    const sourceBytes = file(sps(true, 2, 2, 5))
    const source = mp4(sourceBytes)
    const derived = await avcPreviewBlob(source)
    expect(derived).not.toBe(source)
    expect(derived.size).toBe(source.size)
    expect(new Uint8Array(await derived.arrayBuffer())).toEqual(file(sps(true, 1, 13, 5)))
    expect(new Uint8Array(await source.arrayBuffer())).toEqual(sourceBytes)
    expect(await avcPreviewBlob(derived)).toBe(derived)
  })

  it('does not change SDR already specified, limited range, HDR, in-band SPS, or opaque color metadata', async () => {
    for (const src of [
      file(sps(true, 1, 13, 1)),
      file(sps(false, 2, 2, 5)),
      file(sps(true, 2, 16, 9)),
      file(sps(true, 2, 2, 5), true),
      file(sps(true, 2, 2, 5), false, 'avc3'),
      bytes(0, 8, 9),
    ]) {
      const blob = mp4(src)
      expect(await avcPreviewBlob(blob)).toBe(blob)
    }
    const photo = new Blob([bytes(255, 216, 255)], { type: 'image/jpeg' })
    expect(await avcPreviewBlob(photo)).toBe(photo)
  })
})
