import { PropertyRow } from '../../components/design-system'
import type { CanonicalHeadReference, RevisionDetail, RevisionEditReceipt } from './gateways'

export function receiptUndoSource(detail: RevisionDetail, head: CanonicalHeadReference) {
  const { revision, editReceipt } = detail
  if (!editReceipt || revision.isMerge || revision.id !== head.revisionId
      || editReceipt.finalCandidateHash !== head.contentHash || editReceipt.baseRevisionId !== revision.parentRevisionId
      || editReceipt.baseRevisionId === revision.id) return undefined
  return editReceipt.baseRevisionId
}

export function RevisionEditReceiptDetails({ revisionId, receipt }: { revisionId: string; receipt: RevisionEditReceipt }) {
  return <section aria-label="Accepted edit receipt">
    <h4>Accepted edit receipt</h4>
    <PropertyRow label="Command ID"><code>{receipt.batchId}</code></PropertyRow>
    <PropertyRow label="Accepted revision"><code>{revisionId}</code></PropertyRow>
    <PropertyRow label="Accepted content hash"><code>{receipt.finalCandidateHash}</code></PropertyRow>
    <PropertyRow label="Revision before the edit"><code>{receipt.baseRevisionId}</code></PropertyRow>
    <details><summary>Preview digest</summary><code>{receipt.batchDigest}</code></details>
    <h5>Operations in order</h5>
    <ol>{receipt.steps.map(({ index, definitionId, version, proposalBasis: basis }) => <li key={index}>
      <code>{definitionId}</code> · v{version}
      {basis && <div>
        <h6>Recorded proposal basis</h6>
        <PropertyRow label="Origin"><span>{basis.source} · {basis.labelOrigin}</span></PropertyRow>
        {basis.savedLabelVersion !== undefined && <PropertyRow label="Saved label version"><span>{basis.savedLabelVersion}</span></PropertyRow>}
        {basis.template && <PropertyRow label="Template"><span>{basis.template.id} · v{basis.template.version} · <code>{basis.template.digest}</code></span></PropertyRow>}
        {basis.policy && <PropertyRow label="Policy"><span>{basis.policy.id} · v{basis.policy.version} · <code>{basis.policy.digest}</code></span></PropertyRow>}
        {basis.observationDigest && <PropertyRow label="Observation digest"><code>{basis.observationDigest}</code></PropertyRow>}
      </div>}
    </li>)}</ol>
  </section>
}
