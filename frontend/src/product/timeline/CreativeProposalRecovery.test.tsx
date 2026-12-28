import { reconcileProposal, sameDraft } from './proposal-reconciliation'
import { LocalizationProvider } from '../../localization'
import { matchesConfirmation, matchesPlan, proposalActions } from './proposal-actions'
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import * as service from '../../api/creative-proposals'
import { CreativeProposalPanel } from './CreativeProposalPanel'
import type { TimelineProjection } from './timeline-projection'
import type { CanonicalHeadReference } from './gateways'

afterEach(() => { cleanup(); sessionStorage.clear(); vi.restoreAllMocks() })
const pin = (id: string) => ({ slot:id,clipId:id,artifactId:'asset-'+id,contentDigest:'bytes-'+id,streamId:'video' })
const head = {projectId:'project',revisionId:'head',contentHash:'basis'} as CanonicalHeadReference
const timeline = {tracks:[{type:'VIDEO',clips:['A','B'].map(id => ({...pin(id),mediaStreamId:'video',
  start:{numerator:0n,denominator:1n},end:{numerator:3n,denominator:1n}}))}]} as unknown as TimelineProjection
const common = {title:'Study',refId:'main',baseRevisionId:'head',baseContentHash:'basis',adjustments:[]} as const
const split: service.ProposalDraft = {...common,adjustments:[],split:{placement:{...pin('A'),slot:''},timelineTime:'3/2'}}
const position = (value:number) => ({clipId:'B',field:'POSITION_X_MICROS' as const,value})
const feather = (value:number) => ({clipId:'A',field:'MASK_FEATHER_KEY_MICROS' as const,keyTime:'37/29',value})
const picture: service.ProposalDraft = {...common,adjustments:[position(500000),feather(120000)],placements:[pin('A'),pin('B')]}
const version = (draft:service.ProposalDraft,n:number) => ({draft,version:n,proposalId:'p',origin:'HTTP',authorId:'peer',contentDigest:'v'+n,predecessor:n-1})
const button = (name:string) => screen.getByRole('button',{name}) as HTMLButtonElement
const change = (label:string,value:string) => fireEvent.change(screen.getByLabelText(label),{target:{value}})
const click = (name:string) => fireEvent.click(button(name))
async function mount(draft:service.ProposalDraft) {
  const db = [version(draft,1)]
  const list = vi.fn(async () => [{proposalId:'p',title:'Study',currentVersion:db[0].version,closed:false}])
  const history = vi.fn<ReturnType<typeof service.proposalLibrary>['history']>(async () => [...db])
  const save = vi.fn<ReturnType<typeof service.proposalLibrary>['save']>(async (d,origin,parent) => {
    if (db[0].version !== parent?.version) throw Object.assign(Error('Version superseded'),{response:{status:409}})
    const v={...version(d,db[0].version+1),origin}; db.unshift(v); return v
  })
  const ask = vi.fn<ReturnType<typeof service.proposalLibrary>['ask']>(async () => ({status:'SUGGESTED' as const,message:'Suggested feather',expectedVersion:1,proposalId:'p',draft:{...draft,adjustments:[position(500000),feather(210000)]}}))
  vi.spyOn(service,'proposalLibrary').mockReturnValue({...service.proposalLibrary('t','p'),actor:async () => 'u',list,history,save,ask,
    outcome:async()=>({proposalId:'p',currentVersion:db[0].version,closed:false})})
  const panel = (basis: CanonicalHeadReference, projection: TimelineProjection | null) =>
    <LocalizationProvider><CreativeProposalPanel head={basis} tenant="tenant" timeline={projection} disabled={!projection}
    access={{blocked:false,canStart:()=>true,claim:()=>true,release:vi.fn()}} accepted={vi.fn()} readback={vi.fn()} drawCandidate={vi.fn()}/></LocalizationProvider>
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
  const {db,save,ask}=await mount(picture)
  const manual=origin==='manual'
  if(manual){
    change('Proposal picture','B');change('Horizontal position (composition micros)','511111');change('Proposal conversation','adjust')
    expect(button('Suggest adjustment').disabled).toBe(true)
    change('Proposal picture','A');expect((screen.getByLabelText('Proposal picture') as HTMLSelectElement).value).toBe('B')
    click('Stage position')
  }else{
    change('Proposal conversation','adjust feather');click('Suggest adjustment');await screen.findByText('Suggested feather')
  }
  db.unshift(version({...picture,adjustments:manual?[position(500000),feather(190000)]:[position(533333),feather(170000)]},2))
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
  history.mockRejectedValueOnce(Error('history unavailable'))
  const submit = button('Save proposal version')
  await act(async()=>{submit.click();submit.click()})
  await screen.findByText('Saved proposal version 2. Refresh proposals to reload history.')
  expect(button('Review shared proposal').disabled).toBe(true)
  click('Refresh proposals');await waitFor(()=>expect(button('Review shared proposal').disabled).toBe(false))
  expect(save).toHaveBeenCalledTimes(1)
})
it('ignores late list and history responses after a newer refresh',async () => {
  const {history,db}=await mount(picture)
  let release!: (values: typeof db) => void
  history.mockImplementationOnce(()=>new Promise(resolve=>{release=resolve}))
  click('Refresh proposals'); const old=[...db];db.unshift(version({...picture,title:'Winner'},2))
  click('Refresh proposals');await waitFor(()=>expect((screen.getByLabelText('Proposal version') as HTMLSelectElement).value).toBe('2'))
  await act(async()=>release(old));expect((screen.getByLabelText('Proposal version') as HTMLSelectElement).value).toBe('2')
})

it('holds a pinned proposal across a refresh and only rebinds compatible placements explicitly', async () => {
  const {refresh,save}=await mount(picture)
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
  expect(save.mock.calls[0][0]).toMatchObject({baseRevisionId:'winner',baseContentHash:'new',placements:picture.placements,
    adjustments:[position(500000),feather(120000),{clipId:'A',value:12345}]})
})

it.each(['clip','prompt','project','revision'])('held %s',async kind=>{
 const {ask,save,refresh}=await mount(picture)
 let release!:()=>void
 const gate=new Promise<void>(r=>release=r)
 const reply=ask.getMockImplementation()!
 ask.mockImplementation(async(...args)=>{await gate;return reply(...args)})
 change('Proposal conversation','feather 21%')
 click('Suggest adjustment');click('Suggest adjustment')
 if(kind==='clip')change('Proposal picture','B')
 if(kind==='prompt')change('Proposal conversation','other')
 if(kind==='project')refresh({...head,projectId:'other' as typeof head.projectId},timeline)
 if(kind==='revision')refresh({...head,revisionId:'later' as typeof head.revisionId},timeline)
 await act(async()=>release())
 expect(ask).toHaveBeenCalledTimes(1)
 expect(screen.queryByRole('button',{name:'Save AI suggestion as version'})).toBeNull()
 expect(save).not.toHaveBeenCalled()
})

it('hides the proposal on loss of access until an authorized refresh',async()=>{
  const {ask,save}=await mount(picture)
  ask.mockRejectedValueOnce({response:{status:403}})
  change('Proposal conversation','21%')
  click('Suggest adjustment')
  await screen.findByRole('alert')
  expect(screen.queryByLabelText('Proposal version')).toBeNull()
  click('Refresh proposals')
  await screen.findByLabelText('Proposal version')
  expect(save).not.toHaveBeenCalled()
})

const receipt = { status:'APPLIED',batchId:'batch',batchDigest:'digest',baseRevisionId:'head',newRevisionId:'next',newContentHash:'after',replayed:false }
const intent = { kind:'confirm' as const,intent:'request',actor:'u',version:1,contentDigest:'v1',reviewDigest:'review',
  proposalId:'p',baseRevisionId:'head',baseContentHash:'basis',batchId:'batch',batchDigest:'digest',finalCandidateHash:'after',noOp:false }
const accepted = { proposalId:'p',currentVersion:1,acceptedVersion:1,acceptedBy:'u',closed:false,receipt }

it('requires the exact reviewed version, principal and command, including delayed receipts',()=>{
  const history=[version(split,1)]
  expect(matchesConfirmation(intent,'u',history,accepted)).toBe(true)
  for (const mismatch of [{proposalId:'other'},{acceptedVersion:2},{acceptedBy:'someone'},{receipt:null}])
    expect(matchesConfirmation(intent,'u',history,{...accepted,...mismatch})).toBe(false)
  for (const mismatch of [{batchId:'other'},{batchDigest:'other'},{baseRevisionId:'other'},{newContentHash:'other'},
    {newRevisionId:''},{newRevisionId:'head'},{status:'NO_OP'}])
    expect(matchesConfirmation(intent,'u',history,{...accepted,receipt:{...receipt,...mismatch}})).toBe(false)
  expect(matchesConfirmation(intent,'peer',history,accepted)).toBe(false)
  expect(matchesConfirmation(intent,'u',[{...history[0],contentDigest:'changed'}],accepted)).toBe(false)
  expect(matchesPlan({...intent,noOp:true},{...receipt,status:'NO_OP',newRevisionId:null})).toBe(true)
  expect(matchesPlan({...intent,noOp:true},receipt)).toBe(false)
})

it('retains tab-local claims on re-entry and never clears a successor or another principal',()=>{
  const local=proposalActions('tenant','project','u')
  local.reserve(intent)
  expect(()=>local.reserve(intent)).toThrow()
  for (const other of [proposalActions('t','project','u'),proposalActions('tenant','p','u'),proposalActions('tenant','project','x')]) {
    expect(other.read()).toEqual([])
    other.finish(intent)
  }
  expect(proposalActions('tenant','project','u').read()).toEqual([intent])
  local.finish(intent)
  local.reserve({...intent,intent:'later'})
  local.finish(intent)
  expect(local.read()[0].intent).toBe('later')
})

it('keeps an unacknowledged first save reserved across list refresh and remount',async()=>{
  const {save}=await mount(split)
  change('Project proposal','')
  change('Proposal picture','A')
  change('Split at timeline seconds (ticks/scale)','1/1')
  click('Stage split')
  save.mockRejectedValueOnce(Error('lost'))
  click('Save proposal version')
  await screen.findByText(/First save unresolved/)
  click('Refresh proposals')
  await screen.findByText(/First save unresolved/)
  expect(button('Save proposal version').disabled).toBe(true)
  expect(save).toHaveBeenCalledTimes(1)
  cleanup()
  vi.restoreAllMocks()
  await mount(split)
  expect(button('Review shared proposal').disabled).toBe(false)
  change('Project proposal','')
  await screen.findByText(/First save unresolved/)
})

it('reads historical splits, optional provenance and absent or measured zero usage separately',async()=>{
  const {versionlessApi}=await import('../../api/app/versionless-api')
  const api=service.proposalLibrary('tenant','project')
  const legacy=version(split,1)
  vi.spyOn(versionlessApi,'get').mockResolvedValueOnce({data:[legacy]})
  expect((await api.history('p'))[0].draft.split?.suggestion).toBeUndefined()
  const source={promptDigest:'1'.repeat(64),temperature:0,tokenLimit:1500,fromVersion:1,proposedTime:'3/2'}
  const suggestion={status:'SUGGESTED',message:'split',expectedVersion:1,proposalId:'p',
    draft:{...split,split:{...split.split,suggestion:source}}}
  const post=vi.spyOn(versionlessApi,'post')
  for (const inference of [{elapsedMillis:1},{elapsedMillis:2,inputTokens:0,outputTokens:0}]) {
    post.mockResolvedValueOnce({data:{...suggestion,inference}})
    const result=await api.ask('split','head','A',legacy)
    expect(result.draft?.split?.suggestion).toEqual(source)
    expect(result.inference).toStrictEqual(inference)
  }
  post.mockResolvedValueOnce({data:{...suggestion,inference:{elapsedMillis:1,inputTokens:-1}}})
  await expect(api.ask('split','head','A',legacy)).rejects.toThrow()
})

it.each(['MANUAL','PAGE_AI'] as const)('refuses a substituted first %s split', async origin => {
  const {save,ask}=await mount(split)
  change('Project proposal','')
  change('Proposal picture','A')
  if (origin==='MANUAL') {
    change('Split at timeline seconds (ticks/scale)','5/4')
    click('Stage split')
  } else {
    const suggestion={promptDigest:'a'.repeat(64),temperature:0 as const,tokenLimit:1500 as const,fromVersion:0,proposedTime:'1/1'}
    ask.mockResolvedValueOnce({status:'SUGGESTED',message:'Suggested',expectedVersion:0,
      draft:{...split,split:{...split.split!,timelineTime:'1/1',suggestion}}})
    change('Proposal conversation','split at one second')
    click('Suggest adjustment')
    await screen.findByText('Suggested')
  }
  save.mockImplementationOnce(async (draft,origin,...rest) => ({
    ...version({...draft,split:{...draft.split!,timelineTime:origin==='MANUAL'?'1/1':'3/2'}},1),
    proposalId:String(rest[1] ?? 'p'),authorId:'u',origin,predecessor:null,
  }))
  click(origin==='MANUAL'?'Save proposal version':'Save AI suggestion as version')
  await waitFor(()=>expect(save).toHaveBeenCalledTimes(1))
  await waitFor(()=>expect(button('Shared proposals').disabled).toBe(false))
  expect(screen.queryByText('Saved proposal version 1')).toBeNull()
  expect(screen.getByText(/First save unresolved/)).toBeTruthy()
})

it.each([false,true])('pins the direct revision before a conflicting outcome, remount=%s',async remount=>{
  const snapshots=await import('./snapshot-integrity')
  vi.spyOn(snapshots,'verifySavedSnapshotContent').mockResolvedValue(true)
  const {db}=await mount(split)
  const api=service.proposalLibrary('tenant','project')
  const result={...accepted,receipt:{...receipt,newRevisionId:'conflict'}}
  api.preview=vi.fn(async()=>({version:db[0],approvingActor:'u',reviewDigest:'review',baseTimelineJson:'{"tracks":[]}',
    preview:{...intent,canonicalTimelineJson:'{}'},defaults:[{definitionId:'timeline.clip.split',version:'1',parameters:{}}],
    effective:{changes:[],operations:[{definitionId:'timeline.clip.split',version:'1',target:{clipId:'A'},parameters:{splitTimelineTime:'3/2'}}]}}))
  api.confirm=vi.fn(async()=>receipt)
  api.outcome=vi.fn(async()=>remount?{proposalId:'p',currentVersion:1,closed:false}:result)
  click('Review shared proposal')
  fireEvent.click(await screen.findByRole('button',{name:'Confirm shared proposal'}))
  await waitFor(()=>expect(button('Shared proposals').disabled).toBe(false))
  expect(api.confirm).toHaveBeenCalledTimes(1)
  if(remount){
    cleanup();vi.restoreAllMocks()
    await mount(split)
    service.proposalLibrary('tenant','project').outcome=vi.fn(async()=>result)
    click('Refresh proposals')
  }
  await screen.findByText(/does not match this confirmation/)
  expect(screen.queryByText('conflict')).toBeNull()
  service.proposalLibrary('tenant','project').outcome=vi.fn(async()=>accepted)
  click('Refresh proposals')
  await screen.findByText('next')
  expect(proposalActions('tenant','project','u').read()).toEqual([])
})

it('requires consistent proposal version, branch and parent even when timeline HEAD advances',()=>{
  const history=[version(split,3)]
  const pin={...intent,version:3,contentDigest:'v3',revision:'next'}
  const outcome={...accepted,acceptedVersion:3,currentVersion:3,
    receipt:{...receipt,parentRevisionId:'head',targetRefId:'main'}}
  expect(matchesConfirmation(pin,'u',history,outcome)).toBe(true)
  expect(matchesConfirmation(pin,'u',history,{...outcome,currentVersion:4})).toBe(false)
  for (const mismatch of [{parentRevisionId:'other'},{targetRefId:'other'},{newRevisionId:'other'}])
    expect(matchesConfirmation(pin,'u',history,{...outcome,receipt:{...outcome.receipt,...mismatch}})).toBe(false)
})

it.each(['MANUAL','PAGE_AI'] as const)('verifies all %s creation fields on direct and historical replies',async origin=>{
  const {matchesCreation}=await import('./proposal-actions')
  const suggestion={promptDigest:'a'.repeat(64),temperature:0 as const,tokenLimit:1500 as const,fromVersion:0,proposedTime:'3/2'}
  const content={...split.split!,suggestion}
  const draft={...split,split:content}
  const pin={kind:'create' as const,origin,intent:'creation',fingerprint:await service.draftFingerprint(draft)}
  const v={...version(draft,1),proposalId:pin.intent,authorId:'u',origin,predecessor:null}
  expect(await matchesCreation(pin,'u',v)).toBe(true)
  expect(await matchesCreation(pin,'u',{...v,draft:{...draft,placements:null}})).toBe(true)
  for(const mismatch of [{version:2},{authorId:'peer'},{proposalId:'other'},{origin:'HTTP'}])
    expect(await matchesCreation(pin,'u',{...v,...mismatch})).toBe(false)
  for(const mismatch of [{title:'Other'},{baseRevisionId:'other'},{baseContentHash:'other'},
    {split:{...content,placement:{...content.placement,clipId:"B"}}},{split:{...content,suggestion:{...suggestion,fromVersion:1}}},
    {split:{...content,timelineTime:'1/1'}},{split:{...content,suggestion:undefined}}])
    expect(await matchesCreation(pin,'u',{...v,draft:{...draft,...mismatch}})).toBe(false)
})

it('treats an old local marker as unresolvable and never sends it to history',async()=>{
  proposalActions('tenant','project','u').reserve({kind:'create',origin:'MANUAL',intent:'legacy'})
  const {history}=await mount(split)
  change('Project proposal','')
  click('Refresh proposals')
  await screen.findByText(/no server key/)
  expect(history.mock.calls).toEqual([['p']])
})

it('does not post if the tab cannot persist the request',async()=>{
  const {save}=await mount(split)
  change('Project proposal','')
  change('Proposal picture','A')
  change('Split at timeline seconds (ticks/scale)','1/1')
  click('Stage split')
  vi.stubGlobal('sessionStorage',{getItem:()=>null,setItem:()=>{throw Error('Session storage unavailable')}})
  try {
    click('Save proposal version')
    await screen.findByText(/Session storage unavailable/)
  } finally { vi.unstubAllGlobals() }
  expect(save).not.toHaveBeenCalled()
})

it.each([false,true])('recovers immutable v1 under v2 without replacing newer edits, edited=%s',async edited=>{
  const {history,save,list}=await mount(split)
  change('Project proposal','')
  change('Proposal picture','A')
  const field='Split at timeline seconds (ticks/scale)'
  change(field,'1/1')
  click('Stage split')
  save.mockRejectedValueOnce(Error('lost'))
  click('Save proposal version')
  await screen.findByText(/First save unresolved/)
  const [draft,origin,,id]=save.mock.calls[0]
  expect(id).toBeTruthy()
  const original={...version(draft,1),proposalId:id!,origin,authorId:'u',predecessor:null}
  const advanced={...original,version:2,predecessor:1,draft:split}
  list.mockResolvedValue([{proposalId:id!,title:'Study',currentVersion:2,closed:false}])
  history.mockResolvedValue([advanced,original])
  if(edited)change(field,'5/4')
  click('Refresh proposals')
  await screen.findByText(edited?/newer draft/:/Latest saved version 2/)
  if(edited)expect((screen.getByLabelText(field) as HTMLInputElement).value).toBe('5/4')
  else expect(screen.getByText(/"timelineTime": "1\/1"/)).toBeTruthy()
  if(!edited)expect((screen.getByLabelText('Proposal version') as HTMLSelectElement).value).toBe('1')
  expect(save).toHaveBeenCalledTimes(1)
  expect(proposalActions('tenant','project','u').read()).toEqual([])
})

it('separates source identity from a boundary and rejects replaced bindings',async()=>{
  const {refresh}=await mount(split)
  const project = (changes:object) => ({tracks:[{type:'VIDEO',clips:[{
    ...timeline.tracks[0].clips[0],end:{numerator:3n,denominator:2n},...changes}]}]}) as unknown as TimelineProjection
  refresh(head,project({}))
  expect(screen.queryByText(/placement source changed/)).toBeNull()
  expect(button('Review shared proposal').disabled).toBe(true)
  for(const update of [{artifactId:'replacement'},{mediaStreamId:'other'},{contentDigest:'different'},{clipId:'other'}]){
    refresh(head,project(update))
    expect(screen.getByText(/placement source changed/)).toBeTruthy()
    expect(button('Review shared proposal').disabled).toBe(true)
  }
})

it('only retries the exact first intent after a scoped list and an inconclusive missing version',async()=>{
  const {history,save}=await mount(split)
  change('Project proposal','')
  change('Proposal picture','A')
  const field='Split at timeline seconds (ticks/scale)'
  change(field,'1/1')
  click('Stage split')
  save.mockRejectedValueOnce(Error('lost'))
  click('Save proposal version')
  const retry='Retry original first save'
  await screen.findByText(retry)
  history.mockRejectedValueOnce(Error('offline'))
  click(retry)
  await screen.findByText('offline')
  expect(save).toHaveBeenCalledTimes(1)
  history.mockRejectedValue({response:{status:404}})
  change(field,'5/4');click('Stage split')
  click(retry)
  await screen.findByText(/pending save differs/)
  expect(save).toHaveBeenCalledTimes(1)
  click('Discard pending changes')
  const [draft,origin,,id]=save.mock.calls[0]
  save.mockRejectedValueOnce(Error('second loss'))
  click(retry);click(retry)
  await screen.findByText('second loss')
  expect(save).toHaveBeenCalledTimes(2)
  expect(save.mock.calls[1]).toEqual([draft,origin,undefined,id,'u'])
  expect(proposalActions('tenant','project','u').read()[0].intent).toBe(id)
})

const refusal = (target: string) => ({response:{status:422,data:{
  errorCode:'STEP_PLAN_FAILED',stepIndex:0,detail:'private channel diagnosis',
  operation:{definitionId:'timeline.clip.split',version:'1.0',target},
}}})
const splitField = 'Split at timeline seconds (ticks/scale)'
function stageFirst() {
  change('Project proposal','')
  change('Proposal picture','A')
  change(splitField,'1/1')
  click('Stage split')
}
it.each(['A','other'])('returns keyboard focus after a split refusal for %s without clearing the draft',async target=>{
  const {save}=await mount(split)
  stageFirst()
  save.mockRejectedValueOnce(refusal(target))
  click('Save proposal version')
  const alert=await screen.findByRole('alert')
  expect(alert.textContent).toContain(target==='A'?'Cannot split clip “A”':'Proposal declined')
  expect(document.activeElement).toBe(alert)
  expect(screen.queryByText(/private channel diagnosis/)).toBeNull()
  expect(button('Save proposal version').disabled).toBe(false)
  expect((screen.getByLabelText(splitField) as HTMLInputElement).value).toBe('1/1')
  expect(proposalActions('tenant','project','u').read()).toEqual([])
  change('Proposal picture','B')
  expect(screen.queryByRole('alert')).toBeNull()
  expect(save).toHaveBeenCalledTimes(1)
})
it('warns only for the selected clip with keys and keeps server evaluation available',async()=>{
  const {refresh}=await mount(split)
  const projection=structuredClone(timeline)
  Object.assign(projection.tracks[0].clips[0],{pictureChannels:{MASK_FEATHER:[{value:45000}]}})
  refresh(head,projection)
  stageFirst()
  expect(screen.getByText(/mask feather keyframes/)).toBeTruthy()
  expect(button('Save proposal version').disabled).toBe(false)
  change('Proposal picture','B')
  expect(screen.queryByText(/mask feather keyframes/)).toBeNull()
})
it('does not close the original intent when a later split retry is refused',async()=>{
  const {save,history}=await mount(split)
  stageFirst()
  save.mockRejectedValueOnce(Error('loss')).mockRejectedValueOnce(refusal('A'))
  click('Save proposal version')
  await screen.findByText('Retry original first save')
  history.mockRejectedValue({response:{status:404}})
  click('Retry original first save')
  await screen.findByText(/original save is still unresolved/)
  change('Product UI language','zh-CN')
  expect(screen.getByRole('alert').textContent).toContain('上次保存结果仍待核对')
  expect(save).toHaveBeenCalledTimes(2)
  expect(save.mock.calls[0][3]).toEqual(save.mock.calls[1][3])
  expect(proposalActions('tenant','project','u').read()[0].intent).toBe(save.mock.calls[0][3])
})
it('ignores a late refusal on another timeline revision',async()=>{
  const {refresh,save}=await mount(split)
  let reject!:(err:unknown)=>void
  save.mockImplementationOnce(()=>new Promise((_,fail)=>{reject=fail}))
  stageFirst()
  click('Save proposal version')
  await waitFor(()=>expect(save).toHaveBeenCalledTimes(1))
  refresh({...head,revisionId:'later' as typeof head.revisionId},timeline)
  await act(async()=>reject(refusal('A')))
  expect(screen.queryByRole('alert')).toBeNull()
  expect(save).toHaveBeenCalledTimes(1)
})
it('uses the English product default with a Chinese browser',async()=>{
  const browser=vi.spyOn(navigator,'language','get').mockReturnValue('zh-CN')
  const {save}=await mount(split)
  stageFirst()
  save.mockRejectedValueOnce(refusal('A'))
  click('Save proposal version')
  expect((await screen.findByRole('alert')).textContent).toContain('Cannot split clip')
  browser.mockRestore()
})

it.each(['A','other'])('translates visible split refusal %s without replaying a save',async target=>{
  const {save}=await mount(split)
  stageFirst()
  save.mockRejectedValueOnce(refusal(target))
  click('Save proposal version')
  const alert=await screen.findByRole('alert')
  expect(alert.textContent).toContain(target==='A'?'Cannot split':'Proposal declined')
  change('Product UI language','zh-CN')
  expect(alert.textContent).toContain(target==='A'?'无法切分':'提案未通过')
  expect(document.activeElement).toBe(alert)
  expect((screen.getByLabelText("切分时间（秒，可输入分数）") as HTMLInputElement).value).toBe('1/1')
  change('提案画面片段','B')
  change('产品界面语言','en')
  expect(screen.queryByRole('alert')).toBeNull()
  expect(save).toHaveBeenCalledTimes(1)
})
it('localizes the delayed outcome in the current product language',async()=>{
  const {save}=await mount(split)
  change('Product UI language','zh-CN')
  let reject!:(err:unknown)=>void
  save.mockImplementationOnce(()=>new Promise((_,fail)=>{reject=fail}))
  change("项目提案",""); change("提案画面片段","A"); change("切分时间（秒，可输入分数）","1/1"); click("暂存切分")
  click('保存提案版本')
  await waitFor(()=>expect(save).toHaveBeenCalledTimes(1))
  const pending=proposalActions('tenant','project','u').read()
  change('产品界面语言','en')
  expect(proposalActions('tenant','project','u').read()).toEqual(pending)
  await act(async()=>reject(refusal('A')))
  expect((await screen.findByRole('alert')).textContent).toContain('Cannot split')
  expect(save).toHaveBeenCalledTimes(1)
})

it('returns to the retained cut without a second request across locale switches', async () => {
  const {save}=await mount(split)
  stageFirst()
  save.mockRejectedValueOnce(refusal('A'))
  click('Save proposal version')
  await screen.findByRole('alert')
  change('Product UI language','zh-CN')
  click('返回切分时间')
  const input=screen.getByLabelText('切分时间（秒，可输入分数）') as HTMLInputElement
  expect(document.activeElement).toBe(input)
  expect(input.value).toBe('1/1')
  expect(screen.getByRole('button',{name:'保存提案版本'})).toBeTruthy()
  expect(save).toHaveBeenCalledTimes(1)
})

it.each(['en','zh-CN'])('renders a complete %s denial after a pending suggestion loses access',async locale=>{
  vi.spyOn(navigator,'language','get').mockReturnValue(locale==='en'?'zh-CN':'en')
  const {ask,save}=await mount(picture)
  let deny!:(reason:unknown)=>void
  ask.mockImplementationOnce(()=>new Promise((_,reject)=>{deny=reject}))
  change('Proposal conversation','21%')
  click('Suggest adjustment')
  await waitFor(()=>expect(ask).toHaveBeenCalledTimes(1))
  if(locale==='zh-CN') change('Product UI language',locale)
  await act(async()=>deny({response:{status:403}}))
  expect((await screen.findByRole('alert')).textContent).toBe(locale==='en'
    ? 'Proposal access lost. Refresh after access is restored.'
    : '提案访问权限已失效。恢复权限后请刷新。')
  expect(document.querySelector('.ff-creative-proposals details')).toBeNull()
  expect(ask).toHaveBeenCalledTimes(1)
  expect(save).not.toHaveBeenCalled()
})

it.each(['en','zh-CN'])('renders the complete %s saved details and stale history instruction',async locale=>{
  vi.spyOn(navigator,'language','get').mockReturnValue(locale==='en'?'zh-CN':'en')
  const {history,save}=await mount(split)
  change('Proposal picture','B')
  click('Stage split')
  history.mockRejectedValueOnce(Error('history unavailable'))
  click('Save proposal version')
  await screen.findByText('Saved proposal version 2. Refresh proposals to reload history.')
  if(locale==='zh-CN') change('Product UI language',locale)
  const summary=screen.getByText(locale==='en'?'Version changes and source pins':'版本变更与来源快照',{selector:'details > summary'})
  fireEvent.click(summary)
  expect(summary.closest('details')?.open).toBe(true)
  expect(screen.getByText(locale==='en'
    ? 'Refresh proposals to inspect the current saved version.'
    : '请刷新提案以查看当前已保存的版本。',{selector:'.ff-creative-proposals p'})).toBeTruthy()
  expect(save).toHaveBeenCalledTimes(1)
})

it('does not transfer suggestion provenance when a human moves the split to another placement',async()=>{
  const suggestion={promptDigest:'a'.repeat(64),temperature:0 as const,tokenLimit:1500 as const,fromVersion:1,proposedTime:'3/2'}
  const {save}=await mount({...split,split:{...split.split!,suggestion}})
  change('Proposal picture','B')
  fireEvent.change(screen.getByLabelText(/Split at timeline seconds/),{target:{value:'5/4'}})
  click('Stage split')
  click('Save proposal version')
  await waitFor(()=>expect(save).toHaveBeenCalledOnce())
  const value=save.mock.calls[0][0].split
  expect(value?.placement.clipId).toBe('B')
  expect(value?.timelineTime).toBe('5/4')
  expect(value?.suggestion).toBeUndefined()
})


const leaveBlocked = () => !window.dispatchEvent(new Event('beforeunload',{cancelable:true}))
const laterHead = {...head,revisionId:'next',contentHash:'after'} as CanonicalHeadReference
const typeTime = (value:string) => change('Split at timeline seconds (ticks/scale)',value)
const stageTime = (value:string) => { typeTime(value); click('Stage split') }
const attribution = {promptDigest:'f'.repeat(64),temperature:0 as const,tokenLimit:1500 as const,fromVersion:1,proposedTime:'1500000/1000000'}
function savedCut(timelineTime:string):service.ProposalDraft {
  return {...split,split:{placement:split.split!.placement,timelineTime,suggestion:attribution}}
}
it.each(['receipt first','head first','head only','clip missing'])('clean navigation on %s',async order=>{
  const {refresh,save}=await mount(split)
  const api=service.proposalLibrary('tenant','project')
  const settle=async()=>{
    api.outcome=vi.fn(async()=>accepted)
    click('Refresh proposals');await screen.findByText('next')
  }
  if(order==='receipt first') await settle()
  refresh(laterHead,order==='clip missing'?{...timeline,tracks:[]}:timeline)
  if(order==='head first') await settle()
  expect(screen.queryByText('Discard pending changes')).toBeNull()
  expect(leaveBlocked()).toBe(false)
  if(order==='head only')expect(button('Review shared proposal').disabled).toBe(true)
  change('Project proposal','')
  expect(screen.queryByLabelText('Proposal version')).toBeNull()
  expect(save).not.toHaveBeenCalled()
})
it.each(['typed','staged','cleared','different'])('keeps %s edits when selection expires',async kind=>{
  const {refresh,save}=await mount(split)
  if(kind==='typed')typeTime('5/4')
  else if(kind==='staged')stageTime('5/4')
  else change('Proposal picture',kind==='different'?'B':'')
  refresh(laterHead,timeline)
  change('Project proposal','')
  expect(leaveBlocked()).toBe(true)
  expect(screen.getByLabelText('Proposal version')).toBeTruthy()
  expect(button('Save proposal version').disabled).toBe(true)
  click('Discard pending changes')
  expect(leaveBlocked()).toBe(false)
  expect(save).not.toHaveBeenCalled()
})
it.each([['1500000/1000000','5/4','3/2'],['5/4','3/2','5/4']])('returns to saved split %s through real staging',async(original,mid,end)=>{
  const {save}=await mount(savedCut(original))
  stageTime(mid)
  expect(leaveBlocked()).toBe(true)
  stageTime(end)
  expect(button('Save proposal version').disabled).toBe(true)
  expect(button('Review shared proposal').disabled).toBe(false)
  expect((screen.getByLabelText(/Split at timeline seconds/) as HTMLInputElement).value).toBe(original)
  expect(leaveBlocked()).toBe(false)
  expect(save).not.toHaveBeenCalled()
})
it.each(['1500000/1000000','5/4'])('merges the panel-shaped split without a false conflict at %s',async original=>{
  const base=savedCut(original), latest=savedCut('7/4')
  const {placement,suggestion}=base.split!
  const local={...base,split:{placement:{streamId:placement.streamId,slot:'',clipId:'A',artifactId:'asset-A',contentDigest:'bytes-A'},
    suggestion:{...suggestion!},timelineTime:original==='5/4'?original:'3/2'}}
  const merge=()=>reconcileProposal(base,local,latest,head,timeline.tracks[0].clips, {})
  expect(merge().conflicts).toEqual([])
  expect(merge().draft?.split).toEqual(latest.split)
  local.split.suggestion.promptDigest='e'.repeat(64)
  expect(merge().conflicts.map(c=>c.key)).toEqual(['split'])
  local.split.suggestion=attribution
  local.split.timelineTime='9/8'
  expect(merge().conflicts.map(c=>c.key)).toEqual(['split'])
})
it('guards only unsent instructions, retains focus and ignores a late reply',async()=>{
  const {ask}=await mount(split)
  const input=screen.getByLabelText('Proposal conversation') as HTMLTextAreaElement
  change('Proposal conversation','first')
  expect(button('Suggest adjustment').disabled).toBe(false)
  expect(leaveBlocked()).toBe(true)
  change('Project proposal','')
  expect(document.activeElement).toBe(input)
  expect(input.value).toBe('first')
  let reply!:()=>void
  ask.mockImplementationOnce(()=>new Promise(resolve=>{reply=()=>resolve({status:'CLARIFY',message:'late',expectedVersion:1,proposalId:'p'})}))
  click('Suggest adjustment');change('Proposal conversation','second')
  await act(async()=>reply())
  expect(input.value).toBe('second')
  expect(ask).toHaveBeenCalledOnce()
  click('Shared proposals')
  expect(screen.getByLabelText('Proposal conversation')).toBe(input)
  click('Discard pending changes')
  expect(leaveBlocked()).toBe(false)
  expect(input.value).toBe('')
})

it('distinguishes all business fields, nulls and ordered adjustments from object order',()=>{
  const a=savedCut('1500000/1000000')
  const b=savedCut('3/2')
  const foreign={...b}
  Reflect.set(foreign,'refId','other')
  expect(sameDraft(a,foreign)).toBe(false)
  const source=Object.fromEntries(Object.entries(attribution).reverse()) as typeof attribution
  expect(sameDraft(a,{...b,split:{...b.split!,suggestion:source}})).toBe(true)
  for(const change of [{title:'another'},{baseRevisionId:'other'},{baseContentHash:'other'},
    {placements:null},{additional:true},{adjustments:[position(5)]}]) expect(sameDraft(a,{...b,...change})).toBe(false)
  expect(sameDraft(a,{...b,placements:undefined})).toBe(true)
  const adjusted={...picture,adjustments:[position(1),feather(2)]}
  expect(sameDraft(adjusted,{...adjusted,adjustments:[...adjusted.adjustments].reverse()})).toBe(false)
  for(const change of [{fromVersion:2},{promptDigest:'b'.repeat(64)},{proposedTime:'1/1'}])
    expect(sameDraft(a,{...b,split:{...b.split!,suggestion:{...attribution,...change}}})).toBe(false)
})
it.each(['1500000/1000000','5/4'])('refreshes a newer cut after fully reverting %s without writing',async original=>{
  const {db,save}=await mount(savedCut(original))
  stageTime(original==='5/4'?'3/2':'5/4')
  stageTime(original==='5/4'?'5/4':'3/2')
  db.unshift(version(savedCut('7/4'),2))
  click('Refresh proposals')
  await waitFor(()=>expect((screen.getByLabelText(/Split at timeline seconds/) as HTMLInputElement).value).toBe('7/4'))
  expect(leaveBlocked()).toBe(false)
  expect(save).not.toHaveBeenCalled()
})

it.each(['cut','prompt','both'])('keeps a neutral exit guard during a denied read of %s',async mode=>{
  const {list,save}=await mount(split)
  if(mode!=='cut') change('Proposal conversation','private instruction')
  if(mode!=='prompt') change('Split at timeline seconds (ticks/scale)','5/4')
  list.mockRejectedValueOnce({response:{status:403}})
  click('Refresh proposals')
  await screen.findByRole('alert')
  expect(document.querySelector('.ff-creative-proposals textarea')).toBeNull()
  const warn=()=>!window.dispatchEvent(new Event('beforeunload',{cancelable:true}))
  expect(warn()).toBe(true)
  click('Refresh proposals')
  await screen.findByLabelText('Proposal version')
  if(mode!=='cut') expect(screen.getByDisplayValue('private instruction')).toBeTruthy()
  if(mode!=='prompt') expect(screen.getByDisplayValue('5/4')).toBeTruthy()
  click('Discard pending changes')
  expect(warn()).toBe(false)
  expect(save).not.toHaveBeenCalled()
})

it('keeps personal text selectable after another author advances the proposal',async()=>{
  const {db,save}=await mount(split)
  change('Proposal conversation','keep this note')
  db.unshift(version(split,2))
  click('Refresh proposals')
  await waitFor(()=>expect((screen.getByDisplayValue('keep this note') as HTMLTextAreaElement).readOnly).toBe(true))
  expect(document.activeElement).toBe(screen.getByDisplayValue('keep this note'))
  expect(screen.queryByRole('button',{name:'Suggest adjustment'})).toBeNull()
  expect(save).not.toHaveBeenCalled()
})
