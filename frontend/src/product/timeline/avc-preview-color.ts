/**
 * Chromium discards an AVC color description if a field is unspecified,
 * including the signaled range. Complete partially tagged SDR AVC for preview
 * only. The authenticated source blob and every media sample stay unchanged.
 */
const boxLimit = 4 * 1024 * 1024
const container = 'moov'
const unspecified = 2
const bt709Primaries = 1
const srgbTransfer = 13

type Box = { name: string; data: number; end: number }
const fourcc = (bytes: Uint8Array, i: number) => String.fromCharCode(...bytes.subarray(i, i + 4))

function boxAt(bytes: Uint8Array, from: number, end: number): Box | null {
  if (from + 8 > bytes.length) return null
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength)
  const size = view.getUint32(from)
  if (size === 1 && from + 16 > bytes.length) return null
  const length = size === 0 ? end - from : size === 1 ? Number(view.getBigUint64(from + 8)) : size
  const header = size === 1 ? 16 : 8
  if (!Number.isSafeInteger(length) || length < header || length > end - from) return null
  return { name: fourcc(bytes, from + 4), data: from + header, end: from + length }
}

function* children(bytes: Uint8Array, data: number, end: number) {
  for (let i = data; i < end;) {
    const box = boxAt(bytes, i, end)
    if (!box) return
    yield box
    i = box.end
  }
}

function child(bytes: Uint8Array, root: Box, name: string) {
  return [...children(bytes, root.data, root.end)].find(box => box.name === name)
}

/** Returns a same-length SPS, or no change. No coded fields or slice data are touched. */
function completeSps(nal: Uint8Array): Uint8Array | null {
  if ((nal[0] & 31) !== 7 || nal.length < 4 || nal.length > 4096) return null
  // Remove and later recreate emulation-prevention bytes.
  const rbsp: number[] = []
  let zeros = 0
  for (const b of nal.subarray(1)) {
    if (zeros === 2 && b === 3) { zeros = 0; continue }
    rbsp.push(b)
    zeros = b === 0 ? zeros + 1 : 0
  }
  let i = 0
  const read = (n = 1) => {
    if (i + n > rbsp.length * 8) throw new RangeError('Incomplete AVC SPS')
    let out = 0
    while (n--) {
      out = out * 2 + ((rbsp[i >> 3] >> (7 - (i & 7))) & 1)
      i++
    }
    return out
  }
  function ue() {
    let zeroes = 0
    while (!read()) if (++zeroes > 24) throw new RangeError('Invalid AVC field')
    return 2 ** zeroes - 1 + read(zeroes)
  }
  try {
    const profile = read(8)
    read(16)
    ue()
    if ([44, 83, 86, 100, 110, 118, 122, 128, 134, 135, 138, 139, 244].includes(profile)) {
      const chroma = ue()
      if (chroma === 3) read()
      if (chroma > 3 || ue() !== 0 || ue() !== 0) return null
      read()
      if (read()) {
        for (let j = 0; j < (chroma === 3 ? 12 : 8); j++) {
          if (!read()) continue
          let last = 8, next = 8
          for (let k = 0; k < (j < 6 ? 16 : 64); k++) {
            if (next) {
              const code = ue()
              const delta = code % 2 ? (code + 1) / 2 : -code / 2
              next = (last + delta + 256) & 255
            }
            if (next) last = next
          }
        }
      }
    } else if (![66, 77, 88].includes(profile)) return null
    ue()
    const poc = ue()
    if (poc === 0) ue()
    else if (poc === 1) {
      read(); ue(); ue()
      const count = ue()
      if (count > 255) return null
      for (let j = 0; j < count; j++) ue()
    } else if (poc !== 2) return null
    ue(); read(); ue(); ue()
    if (!read()) read() // frame_mbs_only_flag / mb_adaptive_frame_field_flag
    read()
    if (read()) { ue(); ue(); ue(); ue() } // frame_crop offsets
    if (!read()) return null // no VUI
    if (read() && read(8) === 255) read(32) // aspect ratio
    if (read()) read() // overscan
    if (!read()) return null // no video signal type
    read(3)
    if (!read() || !read()) return null // only explicitly full-range with color description
    const at = i
    const primaries = read(8), transfer = read(8), matrix = read(8)
    if (![1, 5, 6].includes(matrix) || ![unspecified, 1, 5, 6].includes(primaries)
      || ![unspecified, 1, 6, 13].includes(transfer) || (primaries !== unspecified && transfer !== unspecified)) return null
    function write(offset: number, value: number) {
      for (let bit = 0; bit < 8; bit++) {
        const position = offset + bit
        const mask = 1 << (7 - (position & 7))
        rbsp[position >> 3] = (rbsp[position >> 3] & ~mask) | ((value >> (7 - bit) & 1) ? mask : 0)
      }
    }
    if (primaries === unspecified) write(at, bt709Primaries)
    if (transfer === unspecified) write(at + 8, srgbTransfer)
    const rewritten = [nal[0]]
    zeros = 0
    for (const b of rbsp) {
      if (zeros === 2 && b <= 3) { rewritten.push(3); zeros = 0 }
      rewritten.push(b)
      zeros = b === 0 ? zeros + 1 : 0
    }
    // Refuse any change that could shift a sample table or file offset.
    return rewritten.length === nal.length ? Uint8Array.from(rewritten) : null
  } catch (error) {
    if (!(error instanceof RangeError)) throw error
    return null
  }
}

function completeAvcConfig(bytes: Uint8Array, config: Box) {
  if (config.data + 6 > config.end || bytes[config.data] !== 1) return false
  const count = bytes[config.data + 5] & 31
  const replacements: Array<{ offset: number; nal: Uint8Array }> = []
  for (let n = 0, i = config.data + 6; n < count; n++) {
    if (i + 2 > config.end) return false
    const length = 256 * bytes[i] + bytes[i + 1]
    i += 2
    if (length === 0 || i + length > config.end) return false
    const result = completeSps(bytes.subarray(i, i + length))
    if (result) replacements.push({ offset: i, nal: result })
    i += length
  }
  for (const replacement of replacements) bytes.set(replacement.nal, replacement.offset)
  return replacements.length > 0
}

// A bounded moov-only copy. Existing container nclx declarations take priority.
// Only avc1 is covered, not streams with in-band SPS or fragmented MP4.
function completeMovie(bytes: Uint8Array) {
  const moov = boxAt(bytes, 0, bytes.length)
  if (moov?.name !== container || moov.end !== bytes.length || child(bytes, moov, 'mvex')) return false
  let changed = false
  for (const track of children(bytes, moov.data, moov.end)) {
    if (track.name !== 'trak') continue
    const mdia = child(bytes, track, 'mdia')
    const minf = mdia && child(bytes, mdia, 'minf')
    const stbl = minf && child(bytes, minf, 'stbl')
    const stsd = stbl && child(bytes, stbl, 'stsd')
    if (!stsd) continue
    for (const sample of children(bytes, stsd.data + 8, stsd.end)) {
      if (sample.name !== 'avc1') continue
      const fields = [...children(bytes, sample.data + 78, sample.end)]
      const config = fields.find(box => box.name === 'avcC')
      const explicit = fields.some(box => box.name === 'colr' && ['nclc', 'nclx'].includes(fourcc(bytes, box.data)))
      if (config && !explicit) changed = completeAvcConfig(bytes, config) || changed
    }
  }
  return changed
}

export async function avcPreviewBlob(blob: Blob): Promise<Blob> {
  if (blob.type !== 'video/mp4') return blob
  for (let i = 0, scanned = 0; i < blob.size && scanned < 128; scanned++) {
    const header = new Uint8Array(await blob.slice(i, i + 16).arrayBuffer())
    const box = boxAt(header, 0, blob.size - i)
    if (!box) return blob
    if (box.name === container) {
      if (box.end > boxLimit) return blob
      const copy = new Uint8Array(await blob.slice(i, i + box.end).arrayBuffer())
      if (!completeMovie(copy)) return blob
      return new Blob([blob.slice(0, i), copy, blob.slice(i + box.end)], { type: blob.type })
    }
    i += box.end
  }
  return blob
}
