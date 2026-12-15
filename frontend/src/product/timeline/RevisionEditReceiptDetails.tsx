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
    {receipt.creativeRecipe && <PropertyRow label="Creative recipe"><code>{receipt.creativeRecipe.recipeId}</code> · v{receipt.creativeRecipe.version}
      <details><summary>Content and binding pins</summary><code>{receipt.creativeRecipe.contentDigest}</code> <code>{receipt.creativeRecipe.bindingDigest}</code></details>
    </PropertyRow>}
    <h5>Operations in order</h5>
    <ol>{receipt.steps.map(({ index, definitionId, version, renditionChange, proposalBasis: basis }) => <li key={index}>
      <code>{definitionId}</code> · v{version}
      {renditionChange && <div>
        {renditionChange.pins.deliveryRunId && <>
          <PropertyRow label="Producing run"><code>{renditionChange.pins.deliveryRunId}</code></PropertyRow>
          <PropertyRow label="Delivery"><code>{renditionChange.pins.deliveryRunId}/picture</code></PropertyRow>
        </>}
        <PropertyRow label="Placement"><code>{renditionChange.placementId}</code></PropertyRow>
        <PropertyRow label="Shot version"><code>{renditionChange.pins.shotVersion}</code></PropertyRow>
        {renditionChange.pins.targetShotVersion && <PropertyRow label="Adopted shot version"><code>{renditionChange.pins.targetShotVersion}</code></PropertyRow>}
        <PropertyRow label="Previous picture"><code>{renditionChange.pins.fromArtifactId} · {renditionChange.pins.fromStreamId} · {renditionChange.pins.fromContentDigest}</code></PropertyRow>
        <PropertyRow label="Accepted picture"><code>{renditionChange.pins.artifactId} · {renditionChange.pins.mediaStreamId} · {renditionChange.pins.contentDigest}</code></PropertyRow>
      </div>}
      {basis && <div>
        <h6>Recorded proposal basis</h6>
        <PropertyRow label="Origin"><span>{basis.source} · {basis.labelOrigin}</span></PropertyRow>
        {basis.savedLabelVersion !== undefined && <PropertyRow label="Saved label version"><span>{basis.savedLabelVersion}</span></PropertyRow>}
        {basis.template && <PropertyRow label="Template"><span>{basis.template.id} · v{basis.template.version} · <code>{basis.template.digest}</code></span></PropertyRow>}
        {basis.policy && <PropertyRow label="Policy"><span>{basis.policy.id} · v{basis.policy.version} · <code>{basis.policy.digest}</code></span></PropertyRow>}
        {basis.observationDigest && <PropertyRow label="Observation digest"><code>{basis.observationDigest}</code></PropertyRow>}
        {definitionId === 'timeline.clip.split' && basis.source === 'DETECTED_SPLIT' && basis.framePair && <details>
          <summary>Reviewed frame pair</summary>
          <PropertyRow label="Before native PTS"><code>{basis.framePair.beforePts}</code></PropertyRow>
          <PropertyRow label="After native PTS"><code>{basis.framePair.afterPts}</code></PropertyRow>
          <PropertyRow label="Boundary PTS"><code>{basis.framePair.boundaryPts}</code></PropertyRow>
          <PropertyRow label="Stream time base"><code>{basis.framePair.timeBase} s</code></PropertyRow>
          <PropertyRow label="Playback origin"><code>{basis.framePair.playbackOrigin} s</code></PropertyRow>
          <PropertyRow label="Source start"><code>{basis.framePair.sourceStart} s</code></PropertyRow>
          <PropertyRow label="Source end"><code>{basis.framePair.sourceEnd} s</code></PropertyRow>
          <PropertyRow label="Artifact ID"><code>{basis.framePair.artifactId}</code></PropertyRow>
          <PropertyRow label="Content digest"><code>{basis.framePair.contentDigest}</code></PropertyRow>
          <PropertyRow label="Stream ID"><code>{basis.framePair.streamId}</code></PropertyRow>
          <PropertyRow label="Format"><code>{basis.framePair.format}</code></PropertyRow>
        </details>}
      </div>}
    </li>)}</ol>
  </section>
}
