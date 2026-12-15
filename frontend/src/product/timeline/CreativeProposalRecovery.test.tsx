import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import * as service from '../../api/creative-proposals'
import { CreativeProposalPanel } from './CreativeProposalPanel'
import type { TimelineProjection } from './timeline-projection'
import type { CanonicalHeadReference } from './gateways'

afterEach(() => { cleanup(); vi.restoreAllMocks() })
const pin = (id: string) => ({ slot:id,clipId:id,artifactId:'asset-'+id,contentDigest:'bytes-'+id,streamId:'video' })
const head = {projectId:'project',revisionId:'head',contentHash:'basis'} as CanonicalHeadReference
const timeline = {tracks:[{type:'VIDEO',clips:['A','B'].map(id => ({...pin(id),mediaStreamId:'video',
  start:{numerator:0n,denominator:1n},end:{numerator:3n,denominator:1n}}))}]} as unknown as TimelineProjection
const common = {title:'Study',refId:'main',baseRevisionId:'head',baseContentHash:'basis',adjustments:[]} as const
const split: service.ProposalDraft = {...common,adjustments:[],split:{placement:{...pin('A'),slot:''},timelineTime:'3/2'}}
const recipe: service.ProposalDraft = {...common,adjustments:[],recipe:{recipeId:'r',version:1,contentDigest:'recipe',bindings:[pin('A'),pin('B')]}}
const position = (value:number) => ({clipId:'B',field:'POSITION_X_MICROS' as const,value})
const feather = (value:number) => ({clipId:'A',field:'MASK_FEATHER_KEY_MICROS' as const,keyTime:'37/29',value})
const version = (draft:service.ProposalDraft,n:number) => ({draft,version:n,proposalId:'p',origin:'HTTP',authorId:'peer',contentDigest:'v'+n,predecessor:n-1})
const button = (name:string) => screen.getByRole('button',{name}) as HTMLButtonElement
const change = (label:string,value:string) => fireEvent.change(screen.getByLabelText(label),{target:{value}})
const click = (name:string) => fireEvent.click(button(name))
async function mount(draft:service.ProposalDraft) {
  const db = [version(draft,1)]
  const list = vi.fn(async () => [{proposalId:'p',title:'Study',currentVersion:db[0].version,closed:false}])
  const history = vi.fn(async () => [...db])
  const save = vi.fn<ReturnType<typeof service.proposalLibrary>['save']>(async (d,origin,parent) => {
    if (db[0].version !== parent?.version) throw Object.assign(Error('Version superseded'),{response:{status:409}})
    const v={...version(d,db[0].version+1),origin}; db.unshift(v); return v
  })
  const ask = vi.fn<ReturnType<typeof service.proposalLibrary>['ask']>(async () => ({status:'SUGGESTED',message:'Suggested feather',expectedVersion:1,proposalId:'p',draft:{...draft,adjustments:[feather(210000)]}}))
  vi.spyOn(service,'proposalLibrary').mockReturnValue({...service.proposalLibrary('t','p'),list,history,save,ask,
    outcome:async()=>({proposalId:'p',currentVersion:db[0].version,closed:false})})
  const panel = (basis: CanonicalHeadReference, projection: TimelineProjection | null) =>
    <CreativeProposalPanel head={basis} tenant="tenant" timeline={projection} disabled={!projection}
    access={{blocked:false,canStart:()=>true,claim:()=>true,release:vi.fn()}} accepted={vi.fn()} readback={vi.fn()} drawCandidate={vi.fn()}/>
  const view = render(panel(head,timeline))
  click('Shared proposals'); await screen.findByRole('option',{name:'Study · v1'})
  change('Project proposal','p'); await screen.findByLabelText('Proposal version')
  return {db,list,history,save,ask,refresh:(basis:CanonicalHeadReference,projection:TimelineProjection|null)=>view.rerender(panel(basis,projection))}
}
it('binds review and save to the visible split including blank, invalid and unstaged fields',async () => {
  const {save}=await mount(split)
  for (const target of ['B','','B']) {
    change('Proposal picture',target); expect(button('Review shared proposal').disabled).toBe(true)
  }
  change('Split at timeline seconds (ticks/scale)','9/1');expect(button('Stage split').disabled).toBe(true)
  change('Split at timeline seconds (ticks/scale)','3/2');click('Stage split')
  change('Split at timeline seconds (ticks/scale)','1/1');change('Proposal conversation','adjust time')
  expect(button('Save proposal version').disabled).toBe(true);expect(button('Suggest adjustment').disabled).toBe(true)
  click('Restore staged fields');click('Save proposal version')
  await waitFor(()=>expect(save).toHaveBeenCalledTimes(1))
  expect(save.mock.calls[0][0].split).toEqual({...split.split,placement:{...pin('B'),slot:''}})
})
it.each(['manual','page AI'])('recovers a rejected %s edit against the winner and guards navigation',async origin => {
  const {db,save,ask}=await mount(recipe)
  const manual=origin==='manual'
  if(manual){
    change('Proposal picture','B');change('Horizontal position (composition micros)','511111');change('Proposal conversation','adjust')
    expect(button('Suggest adjustment').disabled).toBe(true)
    change('Proposal picture','A');expect((screen.getByLabelText('Proposal picture') as HTMLSelectElement).value).toBe('B')
    click('Stage position')
  }else{
    change('Proposal conversation','adjust feather');click('Suggest adjustment');await screen.findByText('Suggested feather')
  }
  db.unshift(version({...recipe,adjustments:manual?[feather(190000)]:[position(533333),feather(170000)]},2))
  click(manual?'Save proposal version':'Save AI suggestion as version');await screen.findByText('Version superseded')
  click('Refresh proposals');await screen.findByText('Latest saved version 2')
  change('Project proposal','');expect((screen.getByLabelText('Project proposal') as HTMLSelectElement).value).toBe('p')
  if(!manual){expect(button('Save reconciled version').disabled).toBe(true);click('Use local value')}
  click('Save reconciled version');await waitFor(()=>expect(db[0].version).toBe(3))
  expect(db[0].predecessor).toBe(2);expect(db[0].origin).toBe(manual?'MANUAL':'PAGE_AI')
  expect(db[0].draft.adjustments).toEqual(expect.arrayContaining([position(manual?511111:533333),feather(manual?190000:210000)]))
  expect(ask).toHaveBeenCalledTimes(manual?0:1);expect(save).toHaveBeenCalledTimes(2)
})
it('retains the acknowledged write when history fails and reloads it without a second write',async () => {
  const {history,save}=await mount(split)
  change('Proposal picture','B');click('Stage split')
  history.mockRejectedValueOnce(Error('history unavailable'));click('Save proposal version')
  await screen.findByText('Saved proposal version 2. Refresh proposals to reload history.')
  expect(button('Review shared proposal').disabled).toBe(true)
  click('Refresh proposals');await waitFor(()=>expect(button('Review shared proposal').disabled).toBe(false))
  expect(save).toHaveBeenCalledTimes(1)
})
it('ignores late list and history responses after a newer refresh',async () => {
  const {history,db}=await mount(recipe)
  let release!: (values: typeof db) => void
  history.mockImplementationOnce(()=>new Promise(resolve=>{release=resolve}))
  click('Refresh proposals'); const old=[...db];db.unshift(version({...recipe,title:'Winner'},2))
  click('Refresh proposals');await waitFor(()=>expect((screen.getByLabelText('Proposal version') as HTMLSelectElement).value).toBe('2'))
  await act(async()=>release(old));expect((screen.getByLabelText('Proposal version') as HTMLSelectElement).value).toBe('2')
})

it('holds a pinned proposal across a refresh and only rebinds compatible placements explicitly', async () => {
  const {refresh,save}=await mount(recipe)
  change('Horizontal position (composition micros)','12345')
  click('Stage position')
  const winner={...head,revisionId:'winner',contentHash:'new'} as CanonicalHeadReference
  refresh(winner,null)
  expect(screen.getByText(/Waiting for a verified timeline/)).toBeTruthy()
  refresh(winner,{...timeline,tracks:[]})
  expect(button('Rebind draft to current timeline').disabled).toBe(true)
  refresh(winner,timeline)
  expect(screen.getByText('winner')).toBeTruthy()
  expect(button('Save proposal version').disabled).toBe(true)
  click('Rebind draft to current timeline')
  click('Save proposal version')
  await waitFor(()=>expect(save).toHaveBeenCalledTimes(1))
  expect(save.mock.calls[0][0]).toMatchObject({baseRevisionId:'winner',baseContentHash:'new',recipe:recipe.recipe,
    adjustments:[{clipId:'A',value:12345}]})
})
