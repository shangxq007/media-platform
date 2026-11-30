import { createHash } from 'node:crypto'
import { describe, expect, it } from 'vitest'
import { verifySavedSnapshotContent } from './snapshot-integrity'

describe('saved suggestion snapshot integrity', () => {
  it('matches the exact UTF-8 string, including whitespace and non-ASCII text', async () => {
    const original = '{ "cue": "花園 🌿" }\n'
    const expected = createHash('sha256').update(original, 'utf8').digest('base64')
    expect(await verifySavedSnapshotContent(original, expected)).toBe(true)
    expect(await verifySavedSnapshotContent(original.trim(), expected)).toBe(false)
    expect(await verifySavedSnapshotContent(JSON.stringify(JSON.parse(original)), expected)).toBe(false)
    expect(await verifySavedSnapshotContent(original.replace('園', '圆'), expected)).toBe(false)
  })
})
