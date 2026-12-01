import type { SemanticBatch } from '../../contracts/semantic-batch.generated'
import type { DecisionLabelInput } from './CutDecisionEvidence'
import type { TransitionPolicy } from './cut-suggestion-generation'

type WireBasis = NonNullable<SemanticBatch['proposalBasis']>[number]
type WireReference = NonNullable<WireBasis['policy']>

/** Bytes captured when the proposal is made, never a live label or policy lookup. */
export type ProposalBasis = Omit<WireBasis, 'stepIndex' | 'policy' | 'observationDigest'> & {
  policy?: Omit<WireReference, 'digest'> & { reviewedJson: string }
  observation?: string
}
export type StepProposalBasis = ProposalBasis & { stepIndex: number }

export function reviewedPolicy(policy: TransitionPolicy | undefined): ProposalBasis['policy'] {
  // The typed policy normalizes key order and exact rational durations, and preserves rule order.
  return policy && { id: policy.id, version: policy.version, reviewedJson: JSON.stringify(policy) }
}

export function generatedProposalBasis(input: DecisionLabelInput, document: unknown, policy: TransitionPolicy): ProposalBasis {
  return {
    source: 'GENERATED',
    labelOrigin: input.kind === 'saved' ? 'SAVED' : input.kind === 'imported' ? 'IMPORTED' : 'DRAFT',
    ...(input.kind === 'saved' ? { savedLabelVersion: input.version } : { observation: JSON.stringify(document) }),
    policy: reviewedPolicy(policy),
  }
}

async function sha256(value: string) {
  const bytes = new Uint8Array(await crypto.subtle.digest('SHA-256', new TextEncoder().encode(value)))
  return Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join('')
}

export async function prepareProposalBasis(bases: readonly StepProposalBasis[]): Promise<WireBasis[]> {
  // One reviewed policy or packet may account for many steps.
  const digests: Record<string, Promise<string>> = Object.create(null)
  const digest = (value: string) => (digests[value] ??= sha256(value))
  return Promise.all(bases.map(async ({ policy, observation, ...fields }) => ({
    ...fields,
    ...(policy ? { policy: { id: policy.id, version: policy.version, digest: await digest(policy.reviewedJson) } } : {}),
    ...(observation === undefined ? {} : { observationDigest: await digest(observation) }),
  })))
}
