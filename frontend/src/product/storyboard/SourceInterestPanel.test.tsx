import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { SourceInterestPanel } from './SourceInterestPanel'
import type {AssetSourcePin} from '../timeline/gateways'

import { webcrypto } from 'node:crypto'
const {search,inspect,save,marks}=vi.hoisted(()=>({search:vi.fn(),inspect:vi.fn(),save:vi.fn(),marks:vi.fn()}))
const session=vi.hoisted(()=>({enabled:false,owner:'a',retire:()=>{}}))
vi.mock('../../auth/oidcConfig',()=>({isOidcEnabled:()=>session.enabled}))
vi.mock('../../auth/oidcClient',()=>({
  getOidcSessionKey:async()=>session.owner,
  subscribeOidcSessionRetirement:(notify:()=>void)=>{session.retire=notify;return ()=>{session.retire=()=>{}}}
}))
const post=save
vi.mock('./BoardPreview',()=>({BoardImage:()=>null}))
vi.mock('./AssemblyPanel',()=>({message:()=> 'Cannot verify observation'}))
vi.mock('../../api/oidc-transport',()=>({sessionBoundRequest:(f:()=>unknown)=>f()}))
vi.mock('../../api/app/versionless-api',()=>({versionlessApi:{
  delete:async()=>({}),post:save,get:async(url:string)=>
    url.endsWith('source-search')?search():url.endsWith('inspection')?inspect():marks()??[entry]
}}))
const hash='a'.repeat(64)
const source={artifactId:'fixture',streamId:'video',contentDigest:hash}
const proof={query:'light',queryDigest:hash,indexDigest:hash,method:'multilingual-clip-cosine.v1',indexVersion:'multilingual-clip.frames.v2',
  decisionPolicy:'distinct-mmr.v2',textModelRevision:hash,ordinal:1,nativePts:'1',frameStart:'1/1',frameEnd:'2/1',rgbSha256:hash,cosine:0.4,confidenceZ:1}
const entry={pin:{assetId:crypto.randomUUID(),version:1,contentDigest:hash},mechanism:'MANUAL_BROWSE',matchedTerms:[],
  mark:{source,queryEvidence:proof,start:'1/1',end:'3/1',label:'Light',notes:'author text',decision:'INTEREST'}}
const button=(t:string)=>screen.getByText(t) as HTMLButtonElement
async function open(){
  inspect.mockResolvedValue({...source,observation:{commonOrigin:'0',nativeTimeBase:'1/1',samples:[0,1,2,3].map(n=>({pts:String(n),units:'1'}))}})
  render(<SourceInterestPanel tenant="tenant" project="fixture" targets={[]} assets={[{...source,name:'clip',streams:[{kind:'VIDEO',streamId:'video'}]} as unknown as AssetSourcePin]}/>)
  fireEvent.click(button('Source browser and interest marks'))
  fireEvent.click(await screen.findByText(/Light · INTEREST/))
  await screen.findByLabelText('Source frame')
  expect(screen.getByText(/Mark pins query/)).toBeTruthy()
}
function change(index:number,label:string){
  fireEvent.change(screen.getByLabelText('Source frame'),{target:{value:index}})
  fireEvent.click(button(label))
}
afterEach(()=>{cleanup();session.enabled=false;vi.restoreAllMocks();vi.unstubAllGlobals();vi.resetAllMocks();localStorage.clear()})
it('unlocks the same source editor after a successful removal',async()=>{
  await open()
  fireEvent.click(button('Remove saved mark'))
  await screen.findByText(/Removed source mark/)
  expect(screen.getByLabelText('Mark label').matches(':disabled')).toBe(false)
})
it('preserves evidence through a valid interval extension and exact boundary edits',async()=>{
  await open()
  post.mockResolvedValue({...entry.pin,version:2})
  change(0,'Mark in')
  change(3,'Mark through frame')
  change(1,'Mark in')
  change(1,'Mark through frame')
  fireEvent.click(button('Save source mark'))
  await waitFor(()=>expect(post).toHaveBeenCalledOnce())
  expect(post.mock.calls[0][1]).toEqual({prior:entry.pin,mark:{...entry.mark,end:'2/1'}})
})

it('blocks excluded evidence until explicit conversion and keeps the prior and notes',async()=>{
  await open()
  change(2,'Mark in')
  expect(button('Save source mark').disabled).toBe(true)
  expect(screen.getByText(/Selection excludes/)).toBeTruthy()
  change(0,'Mark in')
  change(0,'Mark through frame')
  expect(button('Save source mark').disabled).toBe(true)
  change(2,'Mark through frame')
  fireEvent.click(button('Convert to manual mark'))
  post.mockResolvedValue({...entry.pin,version:2})
  fireEvent.click(button('Save source mark'))
  await waitFor(()=>expect(post).toHaveBeenCalledOnce())
  expect(post.mock.calls[0][1].mark.queryEvidence).toBeUndefined()
  expect(post.mock.calls[0][1].mark.notes).toBe(entry.mark.notes)
  expect(post.mock.calls[0][1].prior).toEqual(entry.pin)
})
it('keeps the exact proof after stale or unavailable server verification, discard clears it',async()=>{
  await open()
  change(0,'Mark in')
  post.mockRejectedValue(new Error('No cached proof'))
  fireEvent.click(button('Save source mark'))
  await screen.findByText('Cannot verify observation')
  expect(screen.getByText(/Mark pins query/)).toBeTruthy()
  expect(post.mock.calls[0][1].mark.queryEvidence).toEqual(proof)
  fireEvent.click(button('Discard mark draft'))
  expect(screen.queryByText(/Mark pins query/)).toBeNull()
  expect(screen.queryByText(/Remove saved mark/)).toBeNull()
})

const props={tenant:'tenant',project:'fixture',targets:[],assets:[{...source,name:'clip',streams:[{kind:'VIDEO',streamId:'video'}]} as unknown as AssetSourcePin]}
const hit={source,start:'0',end:'1/24',nativePts:'0',timeBase:'1/24',commonOrigin:'0',rgbSha256:'b'.repeat(64),ordinal:0,cosine:0.4,confidenceZ:1,evidence:'WEAK'}
const result={availability:'LOW_CONFIDENCE',eventPresence:'UNCALIBRATED',queryDigest:'559aead08264d5795d3909718cdd05abd49572e84fe55590eef31a88a08fdffd',
  method:'multilingual-clip-cosine.v1',indexDigest:'c'.repeat(64),indexVersion:'multilingual-clip.frames.v2',decisionPolicy:'distinct-mmr.v2',textModelRevision:'d'.repeat(40),cached:true,matches:[hit]}
function submit(value:string){
  fireEvent.change(screen.getByLabelText('Search analyzed frames by prompt'),{target:{value}})
  fireEvent.click(screen.getByText('Find semantic matches'))
}
async function enter(){
  vi.stubGlobal('crypto',webcrypto)
  const view=render(<SourceInterestPanel {...props}/>)
  fireEvent.click(await screen.findByText('Source browser and interest marks'))
  search.mockResolvedValueOnce(result)
  submit('A')
  await screen.findByText(/Inspect PTS/)
  return view
}
it('retires A immediately while B is pending and after rejection',async()=>{
  await enter()
  let fail!:()=>void
  search.mockReturnValueOnce(new Promise((_,reject)=>{fail=()=>reject(new Error('unavailable'))}))
  submit('B')
  const during=screen.queryAllByText(/Inspect PTS/).length
  await act(async()=>fail())
  expect([during,screen.queryAllByText(/Inspect PTS/).length]).toEqual([0,0])
  expect(save).not.toHaveBeenCalled()
})

const observation={...source,observation:{nativeTimeBase:'1/24',commonOrigin:'0',samples:[{pts:'0',units:'1'}]}}
const input=()=>screen.getByLabelText<HTMLInputElement>('Search analyzed frames by prompt')
const rows=()=>screen.queryAllByText(/Inspect PTS/)
const find=()=>screen.findByText(/Inspect PTS/)
function delayed(){
  let resolve!:(value:unknown)=>void,reject!:(error:Error)=>void
  const promise=new Promise((a,b)=>{resolve=a;reject=b})
  return {promise,resolve,reject}
}
it('retires old generations even when the same prompt returns and requests ignore cancellation',async()=>{
  const view=await enter()
  const first=delayed(),second=delayed()
  search.mockReturnValueOnce(first.promise).mockReturnValueOnce(second.promise).mockResolvedValueOnce(result)
  submit('A');submit('B');submit('A')
  await find()
  await act(async()=>{first.resolve({...result,matches:[]});second.reject(new Error('late'))})
  expect(rows()).toHaveLength(1)
  expect(screen.queryByText(/Cannot verify these results/)).toBeNull()
  view.rerender(<SourceInterestPanel {...props} assets={[]}/>)
  expect(rows()).toHaveLength(0)
  view.rerender(<SourceInterestPanel {...props}/>)
  expect(rows()).toHaveLength(0)
  const last=delayed()
  search.mockReturnValueOnce(last.promise)
  submit('A');view.unmount()
  render(<SourceInterestPanel {...props} project="other"/>)
  await act(async()=>last.resolve(result))
  expect(rows()).toHaveLength(0)
})
it.each([401,403,404,500,503,'timeout','network'])('does not inherit ranking after %s',async status=>{
  await enter()
  search.mockRejectedValueOnce({response:{status},message:'private trace'})
  submit('A')
  await screen.findByText(/Cannot verify these results/)
  expect(rows()).toHaveLength(0)
  expect(screen.queryByText(/private trace/)).toBeNull()
})
it.each(['NO_MATCH','UNAUTHORIZED_QUERY','EMPTY','ANALYSIS_FAILED','ANALYSIS_UNCERTAIN','UNANALYSED','SOURCE_UNAVAILABLE','unknown'])(
  'ignores even a populated payload on %s',async availability=>{
    await enter()
    search.mockResolvedValueOnce({...result,availability})
    await act(async()=>submit('A'))
    expect(rows()).toHaveLength(0)
    expect(inspect).not.toHaveBeenCalled()
  })
it.each([{queryDigest:'f'.repeat(64)},{indexDigest:null},{decisionPolicy:'unknown'},{method:'other'},{textModelRevision:'?'},
  ...[{source:{...source,contentDigest:'new'}},{source:{...source,streamId:'x'}},{source:{...source,artifactId:'x'}},
    {nativePts:'7'},{ordinal:-1},{end:'0'},{timeBase:'1/0'},{evidence:'RELATIVE_PEAK'},{cosine:2}].map(x=>({matches:[{...hit,...x}]}))])(
  'refuses unverifiable or stale evidence %#',async change=>{
    await enter()
    search.mockResolvedValueOnce({...result,...change})
    submit('A')
    await screen.findByText(/Cannot verify these results/)
    expect(rows()).toHaveLength(0)
  })
it('drops late source inspection, rejects stale duration, and clears uncommitted evidence on edit',async()=>{
  await enter()
  const old=delayed()
  inspect.mockReturnValueOnce(old.promise)
  fireEvent.click(rows()[0])
  fireEvent.change(input(),{target:{value:''}})
  await act(async()=>old.resolve(observation))
  expect(screen.queryByLabelText('Source frame')).toBeNull()
  search.mockResolvedValue(result)
  inspect.mockResolvedValueOnce({...observation,observation:{...observation.observation,samples:[{pts:'0',units:'2'}]}})
  submit('A');fireEvent.click(await find())
  await screen.findByText(/Cannot verify these results/)
  expect(rows()).toHaveLength(0)
  inspect.mockResolvedValueOnce(observation)
  submit('A');fireEvent.click(await find())
  await screen.findByText(/Mark pins query/)
  fireEvent.change(screen.getByLabelText('Source notes'),{target:{value:'authored'}})
  fireEvent.change(input(),{target:{value:'B'}})
  expect(screen.queryByText(/Mark pins query/)).toBeNull()
  expect(screen.queryByLabelText('Source frame')).toBeNull()
  expect(screen.getByLabelText<HTMLInputElement>('Source notes').value).toBe('authored')
  expect(screen.getByText('Save source mark').matches(':disabled')).toBe(true)
  expect(save).not.toHaveBeenCalled()
})
it('accepts a verified relative peak, saves native bounds and retains unrelated legacy data',async()=>{
  const key='media-platform:source-interest:v2:tenant:fixture'
  const raw=JSON.stringify({lastSearch:result,notes:'private old note'})
  localStorage.setItem(key,raw)
  await enter()
  search.mockResolvedValueOnce({...result,availability:'RELATIVE_PEAKS',matches:[{...hit,confidenceZ:3,evidence:'RELATIVE_PEAK'}]})
  inspect.mockResolvedValue(observation)
  submit('A');fireEvent.click(await find())
  await screen.findByText(/Mark pins query/)
  save.mockResolvedValueOnce({assetId:crypto.randomUUID(),contentDigest:'8'.repeat(64),version:1})
  fireEvent.click(screen.getByText('Save source mark'))
  await screen.findByText(/Saved mark v1/)
  expect(save).toHaveBeenCalledOnce()
  expect(save.mock.calls[0][1].mark).toMatchObject({source,start:'0',end:'1/24',queryEvidence:{query:'A',nativePts:'0'}})
  expect(localStorage.getItem(key)).toBe(raw)
})

it('keeps only human input after save refusal and drops late inspection across account retirement',async()=>{
  const view=await enter()
  inspect.mockResolvedValueOnce(observation)
  fireEvent.click(await find())
  await screen.findByText(/Mark pins query/)
  fireEvent.change(screen.getByLabelText('Source notes'),{target:{value:'my range'}})
  save.mockRejectedValueOnce({response:{status:403}})
  fireEvent.click(screen.getByText('Save source mark'))
  await screen.findByText(/Cannot verify these results/)
  expect(rows()).toHaveLength(0)
  expect(screen.queryByText(/Mark pins query/)).toBeNull()
  expect(screen.getByLabelText<HTMLInputElement>('Source notes').value).toBe('my range')
  fireEvent.click(screen.getByText('Discard mark draft'))
  const later=delayed()
  search.mockResolvedValueOnce(result)
  inspect.mockReturnValueOnce(later.promise)
  submit('A')
  fireEvent.click(await find())
  view.unmount()
  render(<SourceInterestPanel {...props}/>)
  await act(async()=>later.resolve(observation))
  expect(rows()).toHaveLength(0)
  expect(screen.queryByText(/Mark pins query/)).toBeNull()
  expect(save).toHaveBeenCalledOnce()
})

it('retires the session with blocked storage without assigning a legacy draft to the new user',async()=>{
  const key='media-platform:source-interest:v2:tenant:fixture'
  localStorage.setItem(key,'{unfinished')
  session.enabled=true
  const storage=Object.getPrototypeOf(localStorage)
  vi.spyOn(storage,'setItem').mockImplementation(()=>{throw new Error('full')})
  const read=vi.spyOn(storage,'getItem').mockImplementation(()=>{throw new Error('private')})
  await enter()
  await act(async()=>{window.dispatchEvent(new StorageEvent('storage',{key:'user_id'}))})
  expect(rows()).toHaveLength(0)
  await screen.findByText('Source browser and interest marks')
  session.owner='other'
  act(()=>session.retire())
  expect(rows()).toHaveLength(0)
  await screen.findByText('Source browser and interest marks')
  expect(input().value).toBe('')
  read.mockRestore()
  expect(localStorage.getItem(key)).toBe('{unfinished')
  expect(search).toHaveBeenCalledOnce()
})

it('can update a newly saved manual range when the server returns explicit null evidence',async()=>{
  await enter()
  inspect.mockResolvedValue(observation)
  fireEvent.click(await find())
  await screen.findByText(/Mark pins query/)
  fireEvent.click(screen.getByText('Convert to manual mark'))
  const pin={assetId:crypto.randomUUID(),contentDigest:'f'.repeat(64),version:1}
  save.mockImplementationOnce(async(_path,{mark})=>{
    marks.mockReturnValue([{pin,mechanism:'MANUAL_BROWSE',matchedTerms:[],mark:{...mark,queryEvidence:null}}])
    return pin
  })
  fireEvent.click(screen.getByText('Save source mark'))
  await screen.findByText(/A · INTEREST/)
  fireEvent.change(screen.getByLabelText('Decision'),{target:{value:'EXCLUDE'}})
  save.mockResolvedValueOnce({...pin,version:2})
  fireEvent.click(screen.getByText('Save source mark'))
  await screen.findByText('Saved mark v2')
  expect(save.mock.calls[1][1]).toMatchObject({prior:pin,mark:{decision:'EXCLUDE'}})
})

it('retires semantic hits on inspection 403 after editing the independent mark filter', async () => {
  await enter()
  const check = delayed()
  inspect.mockReturnValueOnce(check.promise)
  fireEvent.click(await find())
  await waitFor(() => expect(inspect).toHaveBeenCalledTimes(1))
  const keyword = () => screen.getByLabelText<HTMLInputElement>('Find marked intervals by keyword')
  fireEvent.change(keyword(), { target: { value: 'flower' } })
  await act(async () => {
    check.reject(Object.assign(new Error('denied'), { response: { status: 403 } }))
    await check.promise.catch(() => undefined)
  })
  await waitFor(() => expect(rows()).toHaveLength(0))
  expect(keyword().value).toBe('flower')
  expect(input().value).toBe('A')
  expect(inspect).toHaveBeenCalledTimes(1)
  expect(save).not.toHaveBeenCalled()
  expect(screen.queryByText(/Mark pins query/)).toBeNull()
  expect(screen.queryByLabelText('Source frame')).toBeNull()
})

it.each(['denied','unavailable','late success'])('keeps note and authorized marks across a current %s',async resultKind=>{
  await enter()
  const pending=delayed()
  inspect.mockReturnValueOnce(pending.promise)
  const old=await find()
  fireEvent.click(old)
  await waitFor(()=>expect(inspect).toHaveBeenCalledOnce())
  fireEvent.change(screen.getByLabelText('Source notes'),{target:{value:'keep my writing'}})
  await act(async()=>{
    if(resultKind==='late success')pending.resolve(observation)
    else if(resultKind==='unavailable')pending.resolve({...observation,observation:null})
    else pending.reject(Object.assign(Error('internal data'),{response:{status:403}}))
    await pending.promise.catch(()=>undefined)
  })
  expect(screen.getByLabelText<HTMLTextAreaElement>('Source notes').value).toBe('keep my writing')
  expect(screen.queryByText(/internal data/)).toBeNull()
  expect(screen.getByText(/Light · INTEREST/)).toBeTruthy()
  expect(rows()).toHaveLength(resultKind==='late success'?1:0)
  expect(screen.queryByText(/Mark pins query/)).toBeNull()
  expect(screen.queryByLabelText('Source frame')).toBeNull()
  fireEvent.click(old)
  expect(inspect).toHaveBeenCalledOnce()
  expect(save).not.toHaveBeenCalled()
})

it.each(['same list','new search'])('does not retire the winner after a late refusal on %s',async ordering=>{
  await enter()
  const old=delayed()
  inspect.mockReturnValueOnce(old.promise).mockResolvedValueOnce(observation)
  fireEvent.click(await find())
  await waitFor(()=>expect(inspect).toHaveBeenCalledOnce())
  if(ordering==='new search'){
    fireEvent.change(input(),{target:{value:'B'}})
    search.mockResolvedValueOnce(result)
    submit('A')
  }
  fireEvent.click(await find())
  await screen.findByText(/Mark pins query/)
  await act(async()=>{
    old.reject(Object.assign(Error(),{response:{status:403}}))
    await old.promise.catch(()=>undefined)
  })
  expect(rows()).toHaveLength(1)
  expect(screen.getByText(/Mark pins query/)).toBeTruthy()
  expect(inspect).toHaveBeenCalledTimes(2)
  expect(save).not.toHaveBeenCalled()
})
