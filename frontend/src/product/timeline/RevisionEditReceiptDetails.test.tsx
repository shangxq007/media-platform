import { render, screen, within } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import type { CanonicalHeadReference, RevisionDetail } from './gateways'
import { receiptUndoSource, RevisionEditReceiptDetails } from './RevisionEditReceiptDetails'
import { contentHash, projectId, revisionId, timelineId } from './types'

const hash = 'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA='
const head = { projectId: projectId('project'), timelineId: timelineId('timeline'),
  revisionId: revisionId('accepted'), contentHash: contentHash(hash) }
const detail = { revision: { id: head.revisionId, revisionNumber: 2, parentRevisionId: revisionId('before'), source: 'OPERATION',
  message: null, labels: [], authorUserId: null, createdAt: '2026-01-01T00:00:00Z', isMerge: false },
  changeCount: 1, changeSummary: { supported: true, tracksAdded: 0, tracksRemoved: 0, tracksModified: 0,
    clipsAdded: 0, clipsRemoved: 0, clipsModified: 0, assetsAdded: 0, assetsRemoved: 0 },
  editReceipt: { batchId: 'http-command', batchDigest: 'a'.repeat(64), baseRevisionId: 'before', finalCandidateHash: hash,
    steps: [{ index: 0, definitionId: 'timeline.clip.move', version: '1.0' },
      { index: 1, definitionId: 'timeline.transition.cross-dissolve.create', version: '1.0',
        proposalBasis: { stepIndex: 1, source: 'TEMPLATE', labelOrigin: 'EXPLICIT',
          template: { id: 'custom', version: 3, digest: 'f'.repeat(64) } } }] },
} satisfies RevisionDetail

describe('server receipt details', () => {
  it('shows command, result and provenance on the recorded operation', () => {
    render(<RevisionEditReceiptDetails revisionId={detail.revision.id} receipt={detail.editReceipt} />)
    const panel = screen.getByRole('region', { name: 'Accepted edit receipt' })
    expect(within(panel).getByText('http-command')).toBeTruthy()
    expect(within(panel).getByText(hash)).toBeTruthy()
    const steps = within(panel).getAllByRole('listitem')
    expect(steps[0].textContent).toContain('timeline.clip.move')
    expect(steps[0].textContent).not.toContain('custom')
    expect(steps[1].textContent).toContain('custom · v3')
    expect(steps[1].textContent).toContain('timeline.transition.cross-dissolve.create')
  })

  it('allows undo only when the accepted revision and hash are still HEAD and its base is its parent', () => {
    expect(receiptUndoSource(detail, head)).toBe('before')
    const otherHeads: CanonicalHeadReference[] = [
      { ...head, revisionId: revisionId('later') }, { ...head, contentHash: contentHash('BAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=') },
    ]
    for (const current of otherHeads) expect(receiptUndoSource(detail, current)).toBeUndefined()
    expect(receiptUndoSource({ ...detail, revision: { ...detail.revision, parentRevisionId: revisionId('other') } }, head)).toBeUndefined()
    expect(receiptUndoSource({ ...detail, revision: { ...detail.revision, isMerge: true } }, head)).toBeUndefined()
    expect(receiptUndoSource({ ...detail, editReceipt: undefined }, head)).toBeUndefined()
  })
})
