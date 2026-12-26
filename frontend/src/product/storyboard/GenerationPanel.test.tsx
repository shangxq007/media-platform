import { act, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { GenerationPanel } from './GenerationPanel'

const {get,post}=vi.hoisted(()=>({get:vi.fn(),post:vi.fn()}))
vi.mock('../../api/app/versionless-api',()=>({versionlessApi:{get,post}}))
vi.mock('../../api/source-representations',()=>({mediaActor:async()=>'reader'}))
vi.mock('../../api/oidc-transport',()=>({sessionBoundRequest:(read:(config:object)=>Promise<unknown>)=>read({})}))
vi.mock('./BoardPreview',()=>({BoardImage:()=> <span>visible alternative</span>}))
vi.mock('./AssemblyPanel',()=>({message:()=> 'Unavailable'}))
vi.mock('../../localization',()=>({useTranslation:()=>({locale:'en'})}))
const motion={assetId:'fa208bef-0107-418c-af11-b909bf07b670',version:1,contentDigest:'a'.repeat(64)}
const props={motion,project:'pier',shotId:'boat',tenant:'t',duration:'1',images:[],occurrences:[],attachStill:vi.fn()}
function delivery(runId:string) {
  return {runId,status:'SUCCEEDED',proposed:{artifactId:runId,contentDigest:'b'.repeat(64),mediaStreamId:'video'},
    request:{generation:{admission:{resultId:runId,seed:1,request:{motion,modality:'IMAGE'}},
      effective:{},requestDigest:'digest',capabilityVersion:'1',profileDigest:'profile',maximumAttempts:1}}}
}
const tick=(ms=0)=>act(async()=>{await vi.advanceTimersByTimeAsync(ms)})
function serve(read:(path:string)=>Promise<unknown>){
  vi.useFakeTimers()
  get.mockImplementation((path:string)=>path.includes('/camera-assets/')?
    Promise.resolve({pin:motion,archived:false,definition:{shotMotion:{shotId:'boat'}}}):read(path))
}
afterEach(()=>{expect(post).not.toHaveBeenCalled();vi.clearAllMocks();vi.useRealTimers()})
it('keeps one slow poll, publishes a fast sibling, coalesces clicks and retires on denial',async()=>{
  let reply!:(data:object)=>void,round=0
  serve(async path=>{
    if(path.endsWith('/shot-deliveries')){
      if(++round===2)throw {response:{status:403}}
      return {deliveries:[delivery('slow'),delivery('fast')]}
    }
    return path.endsWith('/slow') ? new Promise(ok=>{reply=ok}) : {state:'PUBLISHED'}
  })
  const view=render(<GenerationPanel {...props}/>)
  await tick()
  expect(screen.getAllByText('visible alternative')).toHaveLength(1)
  await tick(10000)
  expect(round).toBe(1)
  for(let i=0;i<2;i++)fireEvent.click(screen.getByText('Refresh alternatives'))
  reply({state:'PUBLISHED'});await tick()
  expect(screen.queryByText('visible alternative')).toBeNull()
  await tick(6000)
  expect(round).toBe(2)
  view.unmount()
})
it('does not offer results for another shot sharing the motion or apply a late old rejection',async()=>{
  let deny!:(err:unknown)=>void
  serve(async path=>{
    if(path.includes('/old/'))return new Promise((_,reject)=>{deny=reject})
    return path.endsWith('/shot-deliveries')?{deliveries:[delivery('item')]}:{state:'PUBLISHED'}
  })
  const view=render(<GenerationPanel {...props} project="old"/>)
  await tick()
  view.rerender(<GenerationPanel {...props}/>);await tick()
  deny({response:{status:403}});await tick()
  expect(screen.getByText('visible alternative')).toBeDefined()
  view.rerender(<GenerationPanel {...props} shotId="other"/>);await tick()
  expect(screen.queryByText('visible alternative')).toBeNull()
  expect(screen.getByText('Shot association expired')).toBeDefined()
  view.unmount()
  const calls=get.mock.calls.length
  await tick(9000)
  expect(get).toHaveBeenCalledTimes(calls)
})
it('retains the same media element while revalidating, but makes it unselectable until verified',async()=>{
  let finish!:(data:object)=>void, reads=0
  serve(async path=>{
    if(path.endsWith('/shot-deliveries'))return {deliveries:[delivery('same')]}
    if(++reads===1)return {state:'PUBLISHED'}
    return new Promise(ok=>{finish=ok})
  })
  const view=render(<GenerationPanel {...props}/>)
  await tick()
  const first=screen.getByText('visible alternative')
  expect(screen.getByText('Select this generated alternative for occurrence')).toBeDefined()
  await tick(9000)
  expect(screen.getByText('visible alternative')).toBe(first)
  expect(screen.queryByText('Select this generated alternative for occurrence')).toBeNull()
  finish({state:'PUBLISHED'});await tick()
  expect(screen.getByText('visible alternative')).toBe(first)
  expect(screen.getByText('Select this generated alternative for occurrence')).toBeDefined()
  view.unmount()
})

it.each([401,403])('retires media immediately on cancellation denial %i and ignores an older success',async status=>{
  let release!:(data:object)=>void,reads=0
  serve(async path=>{
    if(!path.endsWith('/shot-deliveries'))return {state:'PUBLISHED'}
    if(++reads===2)return new Promise(ok=>{release=ok})
    return {deliveries:[delivery('image')]}
  })
  const UI=render(<GenerationPanel {...props}/>)
  await tick()
  await tick(3000)
  expect(screen.getByText('visible alternative')).toBeDefined()
  post.mockRejectedValueOnce({response:{status}})
  fireEvent.click(screen.getByText('Cancel or inspect cancellation'))
  await tick()
  expect(post).toHaveBeenCalledTimes(1)
  expect(post.mock.calls[0][0]).toMatch(/image\/cancel$/)
  post.mockClear()
  expect(screen.queryByText('visible alternative')).toBeNull()
  expect(screen.getByText(/Access denied/)).toBeDefined()
  release({deliveries:[delivery('late')]});await tick(10000)
  expect(reads).toBe(2)
  expect(screen.queryByText('visible alternative')).toBeNull()
  fireEvent.click(screen.getByText('Refresh alternatives'))
  await tick()
  expect(reads).toBe(3)
  expect(screen.getByText('visible alternative')).toBeDefined()
  UI.unmount()
})

it.each(['success','network','denial'])('leaves the newer round and its one queued refresh intact after stale %s',async outcome=>{
  let settleOld!:()=>void, settleNew!:()=>void, lists=0
  serve(async path=>{
    if(!path.endsWith('/shot-deliveries')) return {state:'PUBLISHED'}
    lists++
    if(lists===2) return new Promise((resolve,reject)=>{
      settleOld=()=>outcome==='success' ? resolve({deliveries:[delivery('obsolete')]})
        : reject(outcome==='denial' ? {response:{status:403}} : new Error('offline'))
    })
    if(lists===3) return new Promise(resolve=>{
      settleNew=()=>resolve({deliveries:[delivery('new')]})
    })
    return {deliveries:[delivery(lists===1?'first':'new')]}
  })
  const view=render(<GenerationPanel {...props}/>)
  await tick()
  await tick(3000)
  // Retire the pending list without unmounting the component.
  post.mockRejectedValueOnce({response:{status:403}})
  fireEvent.click(screen.getByText('Cancel or inspect cancellation'))
  await tick()
  expect(post).toHaveBeenCalledTimes(1)
  expect(post.mock.calls[0][0]).toMatch(/first\/cancel$/)
  post.mockClear()
  expect(screen.queryByText('visible alternative')).toBeNull()
  await tick(6000)
  expect(lists).toBe(2)
  const refresh=screen.getByText('Refresh alternatives')
  for(let i=0;i<12;i++) fireEvent.click(refresh)
  await tick()
  expect(lists).toBe(3)
  settleOld()
  await tick(3100)
  expect(lists).toBe(3)
  expect(screen.queryByText(/obsolete/)).toBeNull()
  settleNew()
  await tick()
  expect(lists).toBe(4)
  expect(screen.getByText('visible alternative')).toBeDefined()
  expect(screen.queryByText(/Access denied/)).toBeNull()
  view.unmount()
  await tick(10000)
  expect(lists).toBe(4)
})

it('waits for slow lists and status reads and recovers from a transient failure',async()=>{
  let lists=0
  const delay=(ms:number)=>new Promise(resolve=>setTimeout(resolve,ms))
  serve(async path=>{
    if(path.endsWith('/shot-deliveries')){
      lists++
      if(lists===1) return {deliveries:[]}
      if(lists===2) throw new Error('disconnected')
      await delay(3100)
      return {deliveries:[delivery('slow'),delivery('cancelled')]}
    }
    if(path.endsWith('/cancelled')) return {state:'CANCELLED'}
    await delay(10000)
    return {state:lists===3?'RUNNING':'PUBLISHED'}
  })
  const view=render(<GenerationPanel {...props}/>)
  await tick()
  expect(screen.getByText('No alternatives')).toBeDefined()
  await tick(3000)
  expect(screen.getByText(/Unavailable/)).toBeDefined()
  await tick(6100)
  expect(screen.getByText(/CANCELLED/)).toBeDefined()
  await tick(10000)
  expect(screen.getByText(/RUNNING/)).toBeDefined()
  expect(lists).toBe(3)
  await tick(15000)
  expect(screen.getByText('visible alternative')).toBeDefined()
  expect(lists).toBe(4)
  view.unmount()
})
