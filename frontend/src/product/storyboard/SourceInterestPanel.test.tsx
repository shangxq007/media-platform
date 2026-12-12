import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { SourceInterestPanel } from './SourceInterestPanel'
import type {AssetSourcePin} from '../timeline/gateways'

const post=vi.hoisted(()=>vi.fn())
vi.mock('./BoardPreview',()=>({BoardImage:()=>null}))
vi.mock('./AssemblyPanel',()=>({message:()=> 'Cannot verify observation'}))
vi.mock('../../api/oidc-transport',()=>({sessionBoundRequest:(f:()=>unknown)=>f()}))
vi.mock('../../api/app/versionless-api',()=>({versionlessApi:{
  delete:async()=>({}),post,get:async(url:string)=>url.endsWith('inspection')?
    {...source,observation:{commonOrigin:'0',nativeTimeBase:'1/1',samples:[0,1,2,3].map(n=>({pts:String(n),units:'1'}))}}:[entry]
}}))
const hash='a'.repeat(64)
const source={artifactId:'fixture',streamId:'video',contentDigest:hash}
const proof={query:'light',queryDigest:hash,indexDigest:hash,method:'multilingual-clip-cosine.v1',indexVersion:'multilingual-clip.frames.v2',
  decisionPolicy:'distinct-mmr.v2',textModelRevision:hash,ordinal:1,nativePts:'1',frameStart:'1/1',frameEnd:'2/1',rgbSha256:hash,cosine:0.4,confidenceZ:1}
const entry={pin:{assetId:crypto.randomUUID(),version:1,contentDigest:hash},mechanism:'MANUAL_BROWSE',matchedTerms:[],
  mark:{source,queryEvidence:proof,start:'1/1',end:'3/1',label:'Light',notes:'author text',decision:'INTEREST'}}
const button=(t:string)=>screen.getByText(t) as HTMLButtonElement
async function open(){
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
afterEach(()=>{cleanup();localStorage.clear();post.mockReset()})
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
