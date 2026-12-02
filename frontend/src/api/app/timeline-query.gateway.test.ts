import { describe, expect, it } from 'vitest'
import { createTimelineQueryGateway } from './timeline-query.gateway'
import type { VersionlessTransport } from './versionless-api'
import { projectId, revisionId } from '../../product/timeline/types'

const revisionResponse = (id: string) => ({
  id,
  revisionNumber: 1,
  parentRevisionId: null,
  source: 'OPERATION',
  message: null,
  labels: [],
  authorUserId: null,
  createdAt: '2026-01-01T00:00:00Z',
  isMerge: false,
})

const summary = {
  supported: true,
  tracksAdded: 0,
  tracksRemoved: 0,
  tracksModified: 0,
  clipsAdded: 0,
  clipsRemoved: 0,
  clipsModified: 0,
  assetsAdded: 0,
  assetsRemoved: 0,
}

const TIMELINE_DIGEST = 'eG8ZsqM+61OsmW3OP9947mvQOtgmJetUT0BqxQd5m38='

describe('canonical Timeline query mapping', () => {
  it('uses the nested Timeline semantic digest as the editing-base hash instead of the revision digest', async () => {
    const calls: string[] = []
    const transport: VersionlessTransport = {
      get: async path => {
        calls.push(path)
        return { data: { revisionId: 'revision-R1', revision: {
          revisionId: 'revision-R1', productId: 'project-1', contentDigest: 'a'.repeat(64),
          semanticContext: { timelineContentDigest: TIMELINE_DIGEST },
        } } }
      },
      post: async () => ({ data: {} }),
    }
    const result = await createTimelineQueryGateway(transport).getHead(projectId('project-1'))
    expect(result).toEqual({ ok: true, value: {
      projectId: 'project-1', timelineId: 'project-1', revisionId: 'revision-R1', contentHash: TIMELINE_DIGEST,
    } })
    expect(calls).toEqual(['/timeline-git/products/project-1/revisions/current'])
  })

  it('fails closed when the Timeline semantic digest is absent', async () => {
    const transport: VersionlessTransport = {
      get: async () => ({ data: { revisionId: 'revision-R1', revision: {
        revisionId: 'revision-R1', productId: 'project-1', contentDigest: 'a'.repeat(64),
      } } }),
      post: async () => ({ data: {} }),
    }
    const result = await createTimelineQueryGateway(transport).getHead(projectId('project-1'))
    expect(result.ok).toBe(false)
    if (!result.ok) expect(result.code).toBe('VALIDATION')
  })

  it('fails closed when response identities disagree', async () => {
    const transport: VersionlessTransport = {
      get: async () => ({ data: { revisionId: 'revision-R1', revision: {
        revisionId: 'revision-R2', productId: 'project-1',
        semanticContext: { timelineContentDigest: TIMELINE_DIGEST },
      } } }),
      post: async () => ({ data: {} }),
    }
    const result = await createTimelineQueryGateway(transport).getHead(projectId('project-1'))
    expect(result.ok).toBe(false)
    if (!result.ok) expect(result.code).toBe('VALIDATION')
  })

  it.each([
    ['hex', 'a'.repeat(64)],
    ['unpadded', TIMELINE_DIGEST.slice(0, -1)],
    ['noncanonical pad bits', TIMELINE_DIGEST.slice(0, -2) + '9='],
    ['extra data', TIMELINE_DIGEST + 'A'],
    ['invalid alphabet', TIMELINE_DIGEST.slice(0, -2) + '-='],
    ['wrong decoded length', 'AAAA='],
  ])('rejects %s Timeline digest', async (_label, digest) => {
    const transport: VersionlessTransport = {
      get: async () => ({ data: { revisionId: 'revision-R1', revision: {
        revisionId: 'revision-R1', productId: 'project-1',
        semanticContext: { timelineContentDigest: digest },
      } } }),
      post: async () => ({ data: {} }),
    }
    const result = await createTimelineQueryGateway(transport).getHead(projectId('project-1'))
    expect(result.ok).toBe(false)
    if (!result.ok) expect(result.code).toBe('VALIDATION')
  })

  it('rejects detail for a revision other than the exact requested ID', async () => {
    const transport: VersionlessTransport = {
      get: async () => ({ data: { revision: revisionResponse('revision-R2'), changeSummary: summary, patchOpCount: 0 } }),
      post: async () => ({ data: {} }),
    }
    const result = await createTimelineQueryGateway(transport).getRevision(projectId('project-1'), revisionId('revision-R1'))
    expect(result.ok).toBe(false)
    if (!result.ok) expect(result.code).toBe('VALIDATION')
  })

  it.each([
    ['swapped', 'revision-R2', 'revision-R1'],
    ['mismatched from', 'revision-R9', 'revision-R2'],
    ['mismatched to', 'revision-R1', 'revision-R9'],
  ])('rejects %s comparison identities', async (_label, responseFrom, responseTo) => {
    const transport: VersionlessTransport = {
      get: async () => ({ data: {
        fromRevision: revisionResponse(responseFrom),
        toRevision: revisionResponse(responseTo),
        summary,
        entityChanges: [],
      } }),
      post: async () => ({ data: {} }),
    }
    const result = await createTimelineQueryGateway(transport).compare(
      projectId('project-1'),
      revisionId('revision-R1'),
      revisionId('revision-R2'),
    )
    expect(result.ok).toBe(false)
    if (!result.ok) expect(result.code).toBe('VALIDATION')
  })
})

const readbackReceipt = {
  formatVersion: 'operation-batch-provenance-v4', batchId: 'external-command', batchDigest: 'a'.repeat(64),
  baseRevisionId: 'revision-R0', finalCandidateHash: TIMELINE_DIGEST,
  steps: [
    { index: 0, definitionId: 'timeline.clip.move', version: '1.0' },
    { index: 1, definitionId: 'timeline.transition.cross-dissolve.create', version: '1.0', proposalBasis: {
      stepIndex: 1, source: 'TEMPLATE', labelOrigin: 'EXPLICIT',
      template: { id: 'external-template', version: 4, digest: 'b'.repeat(64) },
    } },
  ],
}
const readDetail = (operationProvenance: unknown) => createTimelineQueryGateway({
  get: async () => ({ data: { revision: { ...revisionResponse('revision-R1'), parentRevisionId: 'revision-R0' },
    changeSummary: summary, patchOpCount: 2, operationProvenance } }),
  post: async () => ({ data: {} }),
}).getRevision(projectId('project-1'), revisionId('revision-R1'))

it('projects the exact server receipt and preserves each ordered step’s recorded basis', async () => {
  const response = await readDetail(readbackReceipt)
  expect(response.ok && response.value.editReceipt).toEqual(readbackReceipt)
})

it.each([
  undefined,
  { ...readbackReceipt, formatVersion: 'operation-batch-provenance-v1' },
  { ...readbackReceipt, finalCandidateHash: 'not-a-timeline-content-hash' },
  { ...readbackReceipt, steps: [...readbackReceipt.steps].reverse() },
])('keeps legacy or unrecognized revision details readable without projecting an edit receipt', async provenance => {
  const response = await readDetail(provenance)
  expect(response.ok).toBe(true)
  expect(response.ok && response.value.editReceipt).toBeUndefined()
})

it('keeps the detected split’s exact frame coordinates on its own receipt step', async () => {
  const framePair = {
    format: 'cut-frame-pair.v1', artifactId: 'source', contentDigest: 'f'.repeat(64), streamId: 'source:s0',
    sourceStart: '0/1', sourceEnd: '2/1', playbackOrigin: '1/12', timeBase: '1/9007199254740992',
    beforePts: '9007199254740992', afterPts: '9007199254740993', boundaryPts: '9007199254740993',
  }
  const receipt = { ...readbackReceipt, steps: [...readbackReceipt.steps, {
    index: 2, definitionId: 'timeline.clip.split', version: '1.0',
    proposalBasis: { stepIndex: 2, source: 'DETECTED_SPLIT', labelOrigin: 'NOT_APPLICABLE',
      observationDigest: 'c'.repeat(64), framePair },
  }] }
  const response = await readDetail(receipt)
  expect(response.ok && response.value.editReceipt).toEqual(receipt)
})
