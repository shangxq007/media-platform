import { act, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import * as service from '../../api/creative-recipes'
import * as integrity from './snapshot-integrity'
import type { CanonicalHeadReference } from './gateways'
import type { TimelineProjection } from './timeline-projection'
import { CreativeRecipePanel } from './CreativeRecipePanel'

afterEach(() => vi.restoreAllMocks())
it.each([false, true])('retires a delayed A → B → A preview and reads the current head after confirmation (replayed=%s)', async replayed => {
  const version: service.RecipeVersion = { recipeId:'r',version:1,ownerProjectId:'source',name:'Window',archived:false,contentDigest:'a'.repeat(64),
    definition:{ slots:[{ name:'Frame',type:'picture-placement',authoredDuration:'2/1',edits:[{primitive:'LAYER',definitionId:'timeline.clip.picture-layer.set',version:'1.0',parameters:{blend:'SCREEN'}}] }] } }
  const waits: (() => void)[] = []
  function preview(_r: service.RecipeVersion, body: service.RecipeRequest): Promise<service.RecipeReview> {
    return new Promise(resolve => waits.push(() => resolve({ recipe: version, expansion: { bindings:body.bindings.map(placement => ({placement,start:'0/1',duration:'2/1'})),
      operations:[{definitionId:'timeline.clip.picture-layer.set',version:'1.0',target:{clipId:body.bindings[0].clipId},parameters:{blend:'SCREEN'}}] },
      preview:{ ...body,batchDigest:body.batchId,finalCandidateHash:'hash',noOp:false,canonicalTimelineJson:'{}' } })))
  }
  const api = { list:vi.fn(async () => [version]), capabilities:vi.fn(async () => ({ slot:'Picture',clock:'Local seconds',formalOutput:'Revision render',definitions:[] })),
    preview:vi.fn(preview),apply:vi.fn(async (_r: service.RecipeVersion,b: service.RecipeRequest,digest: string) => ({
      batchId:b.batchId,batchDigest:digest,baseRevisionId:'base',newRevisionId:'result',newContentHash:'hash',replayed })), save:vi.fn(),grant:vi.fn(),archive:vi.fn() }
  vi.spyOn(service,'recipeLibrary').mockReturnValue(api)
  vi.spyOn(integrity,'verifySavedSnapshotContent').mockResolvedValue(true)
  const accepted=vi.fn(), draw=vi.fn(), readback=vi.fn(async()=>undefined)
  const clips=['A','B'].map(clipId => ({clipId,trackId:'t',start:{numerator:0n,denominator:1n},end:{numerator:2n,denominator:1n},artifactId:'asset-'+clipId,
    contentDigest:'b'.repeat(64),mediaStreamId:'s'}))
  render(<CreativeRecipePanel head={{projectId:'p',revisionId:'base',contentHash:'baseHash'} as CanonicalHeadReference} tenant="tenant"
    timeline={{ tracks:[{type:'VIDEO',clips}] } as unknown as TimelineProjection} disabled={false}
    access={{blocked:false,canStart:()=>true,claim:()=>true,release:vi.fn()}} drawCandidate={draw} accepted={accepted} readback={readback} />)
  fireEvent.click(screen.getByRole('button',{name:'Creative recipes'}))
  await screen.findByRole('option',{name:'Window · v1'})
  fireEvent.change(screen.getByLabelText('Recipe version'),{target:{value:'r/1'}})
  const bind=screen.getByLabelText('Frame destination')
  const choose=(id:string)=>fireEvent.change(bind,{target:{value:id}})
  choose('A'); fireEvent.click(screen.getByRole('button',{name:'Preview recipe'}))
  choose('B'); choose('A')
  await act(async()=>waits[0]())
  expect(screen.queryByRole('button',{name:'Confirm recipe'})).toBeNull()
  fireEvent.click(screen.getByRole('button',{name:'Preview recipe'}))
  await act(async()=>waits[1]())
  fireEvent.click(screen.getByRole('button',{name:'Confirm recipe'}))
  await screen.findByText((replayed ? 'Recovered' : 'Accepted') + ' revision result')
  expect(api.apply.mock.calls[0][1]).toEqual(api.preview.mock.calls[1][1])
  expect(accepted).toHaveBeenCalledTimes(replayed ? 0 : 1)
  expect(readback).toHaveBeenCalledOnce()
})
