import { act, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import * as service from '../../api/creative-proposals'
import type { CanonicalHeadReference } from './gateways'
import type { TimelineProjection } from './timeline-projection'
import { CreativeProposalPanel } from './CreativeProposalPanel'

afterEach(() => vi.restoreAllMocks())
it('keeps the manual draft when a delayed suggestion arrives after the selection returns to the same picture', async () => {
  const binding = { slot:'frame',clipId:'A',artifactId:'asset',contentDigest:'content',streamId:'stream' }
  const draft: service.ProposalDraft = { title:'Window',refId:'main',baseRevisionId:'head',baseContentHash:'hash',
    recipe:{ recipeId:'r',version:1,contentDigest:'digest',bindings:[binding] },adjustments:[] }
  const v = { proposalId:'p',version:1,contentDigest:'d',authorId:'u',origin:'MCP',draft }
  let resolve!: (value: { status:'SUGGESTED'; message:string; expectedVersion:number; proposalId:string; draft:service.ProposalDraft }) => void
  const save = vi.fn().mockRejectedValue(new Error('Version superseded'))
  const api: ReturnType<typeof service.proposalLibrary> = { ...service.proposalLibrary('tenant','project'),actor:async () => 'u',list:async () => [{ proposalId:'p',title:'Window',currentVersion:1,closed:false }],
    outcome:async () => ({ proposalId:'p',currentVersion:1,closed:false }),history:async () => [v],
    ask:() => new Promise(done => { resolve = done }),save }
  vi.spyOn(service,'proposalLibrary').mockReturnValue(api)
  const timeline = { tracks:[{ type:'VIDEO',clips:[{ ...binding,mediaStreamId:binding.streamId }] }] } as unknown as TimelineProjection
  render(<CreativeProposalPanel head={{ projectId:'project',revisionId:'head',contentHash:'hash' } as CanonicalHeadReference}
    tenant="tenant" timeline={timeline} access={{ blocked:false,canStart:()=>true,claim:()=>true,release:vi.fn() }}
    disabled={false} readback={vi.fn()} accepted={vi.fn()} drawCandidate={vi.fn()} />)
  fireEvent.click(screen.getByRole('button',{ name:'Shared proposals' }))
  await screen.findByRole('option',{ name:'Window · v1' })
  fireEvent.change(screen.getByLabelText('Project proposal'),{ target:{ value:'p' } })
  await screen.findByLabelText('Proposal version')
  fireEvent.change(screen.getByLabelText('Proposal conversation'),{ target:{ value:'Change the feather' } })
  fireEvent.click(screen.getByRole('button',{ name:'Suggest adjustment' }))
  for (const value of ['','A']) fireEvent.change(screen.getByLabelText('Proposal picture'),{ target:{ value } })
  fireEvent.change(screen.getByLabelText('Horizontal position (composition micros)'),{ target:{ value:'520000' } })
  fireEvent.click(screen.getByRole('button',{ name:'Stage position' }))
  await act(async () => resolve({ status:'SUGGESTED',message:'old response',expectedVersion:1,proposalId:'p',draft }))
  expect(screen.queryByRole('button',{ name:'Save AI suggestion as version' })).toBeNull()
  fireEvent.click(screen.getByRole('button',{ name:'Save proposal version' }))
  await screen.findByText('Version superseded')
  expect(save.mock.calls[0][0].adjustments).toEqual([{ clipId:'A',field:'POSITION_X_MICROS',value:520000 }])
  expect(screen.getByRole('button',{ name:'Remove adjustment' })).toBeTruthy()
})
