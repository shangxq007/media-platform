import { createHash } from 'node:crypto'
import { expect, it } from 'vitest'
import { transitionPolicySchema } from './cut-suggestion-generation'
import { generatedProposalBasis, prepareProposalBasis } from './proposal-basis'

const digest = (value: string) => createHash('sha256').update(value).digest('hex')
const policy = transitionPolicySchema.parse({ id: 'explicit', version: 3, rules: [{
  from: 'A', to: 'B', code: 'CHANGE', reason: 'A reviewed rule.',
  transition: { definitionId: 'video.cross-dissolve', duration: '2/4' },
}] })

it('retains the actual label origin and pins the normalized reviewed policy and observation bytes', async () => {
  const document = { schemaVersion: 'example', shots: ['a', 'b'] }
  const prepared = await prepareProposalBasis([
    { ...generatedProposalBasis({ kind: 'saved', version: 1 }, document, policy), stepIndex: 0 },
    { ...generatedProposalBasis({ kind: 'imported' }, document, policy), stepIndex: 2 },
    { ...generatedProposalBasis({ kind: 'draft' }, document, policy), stepIndex: 3 },
    { source: 'IMPORTED_PACKET', labelOrigin: 'UNKNOWN', observation: 'imported suggestion bytes', stepIndex: 4 },
  ])
  expect(prepared).toEqual([
    { source: 'GENERATED', labelOrigin: 'SAVED', savedLabelVersion: 1, stepIndex: 0,
      policy: { id: 'explicit', version: 3, digest: digest(JSON.stringify(policy)) } },
    { source: 'GENERATED', labelOrigin: 'IMPORTED', stepIndex: 2, observationDigest: digest(JSON.stringify(document)),
      policy: { id: 'explicit', version: 3, digest: digest(JSON.stringify(policy)) } },
    { source: 'GENERATED', labelOrigin: 'DRAFT', stepIndex: 3, observationDigest: digest(JSON.stringify(document)),
      policy: { id: 'explicit', version: 3, digest: digest(JSON.stringify(policy)) } },
    { source: 'IMPORTED_PACKET', labelOrigin: 'UNKNOWN', stepIndex: 4, observationDigest: digest('imported suggestion bytes') },
  ])
})
