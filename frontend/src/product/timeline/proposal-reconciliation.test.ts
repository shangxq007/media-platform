import { expect,it } from 'vitest'
import { reconcileProposal,splitTimeError } from './proposal-reconciliation'
import { parseRational } from './trim'
import type { ProjectedClip } from './timeline-projection'
import type { ProposalDraft } from '../../api/creative-proposals'

const pin = {slot:'main',clipId:'A',artifactId:'id',streamId:'video',contentDigest:'bytes'}
const clip = {...pin,mediaStreamId:'video',start:parseRational('0/1'),end:parseRational('3/1')} as unknown as ProjectedClip
const key = {clipId:'A',field:'MASK_FEATHER_KEY_MICROS' as const,keyTime:'37/29',value:120000}
const original: ProposalDraft = {title:'Study',refId:'main',baseRevisionId:'head',baseContentHash:'hash',
  recipe:{recipeId:'r',version:1,contentDigest:'digest',bindings:[pin]},adjustments:[key]}
const head = {revisionId:'head',contentHash:'hash'}
it('requires explicit selection for a deleted versus edited exact rational key',()=>{
  const local={...original,adjustments:[]}
  const latest={...original,title:'Peer title',adjustments:[{...key,keyTime:'74/58',value:190000}]}
  const unresolved=reconcileProposal(original,local,latest,head,[clip],{})
  expect(unresolved.draft).toBeUndefined();expect(unresolved.conflicts).toHaveLength(1)
  const id=unresolved.conflicts[0].key
  expect(reconcileProposal(original,local,latest,head,[clip],{[id]:'local'}).draft).toEqual({...latest,adjustments:[]})
  expect(reconcileProposal(original,local,latest,head,[clip],{[id]:'latest'}).draft).toEqual(latest)
})
it('retains the immutable basis, recipe version, source stream and exact key identity',()=>{
  for(const latest of [{...original,baseRevisionId:'new'},{...original,recipe:{...original.recipe!,version:2}},
    {...original,adjustments:[{...key,keyTime:'bad'}]},{...original,adjustments:[{...key,clipId:'absent'}]}]){
    expect(reconcileProposal(original,original,latest,head,[clip],{}).reason).toBeTruthy()
  }
  expect(reconcileProposal(original,original,original,head,[{...clip,mediaStreamId:'audio'}],{}).draft).toBeUndefined()
})
it('treats a split placement and its exact time as one choice',()=>{
  const base={...original,recipe:null,adjustments:[],split:{placement:pin,timelineTime:'1/1'}}
  const mine={...base,split:{placement:{...pin,clipId:'B'},timelineTime:'1/1'}}
  const winner={...base,split:{placement:pin,timelineTime:'3/2'}}
  const clips=[clip,{...clip,clipId:'B'}]
  expect(reconcileProposal(base,mine,winner,head,clips,{}).draft).toBeUndefined()
  expect(reconcileProposal(base,mine,winner,head,clips,{split:'local'}).draft?.split).toEqual(mine.split)
  for(const time of ['','-1/4','0/1','3/1','4/1','1/0']) expect(splitTimeError(clip,time)).toBeTruthy()
})
