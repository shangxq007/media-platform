import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { assetGateway } from '../../api/app/asset.gateway'
import { PictureUpdate } from './PictureUpdate'
import { contentHash, projectId, revisionId, timelineId, exactMediaTime, mediaStreamId } from './types'
import type { AssetSourcePin } from './gateways'
import { IDENTITY_VIDEO_TRANSFORM, type ProjectedTrack } from './timeline-projection'
import { parseRational } from './trim'

const src = (artifactId: string, letter: string) => ({
  name:'Harbour', artifactId, contentDigest:letter.repeat(64),
  streams:[{kind:'VIDEO',streamId:'v',duration:'3/1',stillImageAspect:1}],
}) as unknown as AssetSourcePin
const current = src('original','a'), replacement = src('new','b')
function editor(other = replacement, collision = false, revision = 'first') {
  const tracks = [{type:'VIDEO',name:'Harbour track',clips:[0,1].map(i=>({
    artifactId:current.artifactId, contentDigest:current.contentDigest,
    clipId:collision?'same':'clip'+i, mediaStreamId:'v',
    start:parseRational(i?'3/2':'0'), end:parseRational(i?'3':'3/2'),
    sourceStart:parseRational('0'), rate:parseRational('1'), direction:'FORWARD',
    transform:IDENTITY_VIDEO_TRANSFORM,
  }))}] as unknown as ProjectedTrack[]
  return <PictureUpdate disabled={false} tenant="tenant" tracks={tracks} aspect={1}
    selected={current} sources={[current,other]} actorScope="actor"
    head={{projectId:projectId('p'),timelineId:timelineId('t'),revisionId:revisionId(revision),contentHash:contentHash('A'.repeat(43)+'=')}}
    access={{ blocked:false, canStart:()=>true,claim:()=>true,release:vi.fn() }}
    readback={vi.fn()} onAccepted={vi.fn()}/>
}
function choose() {
  fireEvent.change(screen.getByLabelText('Occurrence to update'),{target:{value:'clip1'}})
  fireEvent.change(screen.getByLabelText('Compare version'),{target:{value:'new'}})
}
afterEach(()=>{cleanup();vi.restoreAllMocks()})

it('labels repeated pictures without mixing display order and command identity',()=>{
  const {rerender}=render(editor())
  expect((screen.getByRole('option',{name:/Placement 2 of 2.*3\/2 s.*1\.500/}) as HTMLOptionElement).value).toBe('clip1')
  rerender(editor(replacement,true))
  expect(screen.getByRole('alert').textContent).toMatch(/Ambiguous/)
})
it('refuses identical content and never reads the candidate by name alone',()=>{
  const read=vi.spyOn(assetGateway,'readSourceContent')
  render(editor(src('new','a')))
  choose()
  expect(screen.getByText(/Same content/)).toBeTruthy()
  expect(read).not.toHaveBeenCalled()
})
it('drops a stale pair when its pin changes or the revision advances',()=>{
  vi.spyOn(assetGateway,'readSourceContent').mockImplementation(()=>new Promise(()=>{}))
  const {rerender}=render(editor())
  choose()
  expect(screen.getByText(/Checking pictures/)).toBeTruthy()
  rerender(editor(src('new','c')))
  expect(screen.getByRole('alert').textContent).toMatch(/Reselect/)
  rerender(editor(replacement,false,'second'))
  expect((screen.getByLabelText('Occurrence to update') as HTMLSelectElement).value).toBe('')
  expect(screen.queryByText(/Review this pair/)).toBeNull()
})
it('immediately hides the comparison on a current permission denial',async()=>{
  vi.spyOn(assetGateway,'readSourceContent').mockResolvedValue({ok:false,code:'AUTHORIZATION_DENIED',message:'',details:[],retryable:false})
  render(editor())
  choose()
  await waitFor(()=>expect(screen.getByRole('alert').textContent).toMatch(/Access lost/))
  expect(screen.queryByText(/Harbour/)).toBeNull()
})

it('ignores a stale denial after switching candidates and aborts requests on close',async()=>{
  const denied = {ok:false as const,code:'AUTHORIZATION_DENIED' as const,message:'',details:[],retryable:false}
  let release!: () => void
  const read=vi.spyOn(assetGateway,'readSourceContent')
    .mockImplementationOnce(()=>new Promise(resolve=>{release=()=>resolve(denied)}))
    .mockImplementation(()=>new Promise(()=>{}))
  const {unmount}=render(editor())
  choose()
  fireEvent.change(screen.getByLabelText('Compare version'),{target:{value:''}})
  expect(read.mock.calls[0][3]?.aborted).toBe(true)
  release()
  await Promise.resolve()
  expect(screen.queryByText(/Access lost/)).toBeNull()
  choose()
  unmount()
  expect(read.mock.calls.every(args=>args[3]?.aborted)).toBe(true)
})

it('releases an unresponsive comparison and keeps the version selector available', async()=>{
  vi.useFakeTimers()
  try {
    const read=vi.spyOn(assetGateway,'readSourceContent').mockImplementation(()=>new Promise(()=>{}))
    render(editor())
    choose()
    await act(async()=>{vi.advanceTimersByTime(15001)})
    expect(screen.getByRole('alert').textContent).toMatch(/unavailable/)
    expect(read.mock.calls.every(args=>args[3]?.aborted)).toBe(true)
    expect(screen.getByLabelText('Compare version')).toBeTruthy()
  } finally { vi.useRealTimers() }
})

it('rejects a short or ambiguous stream without a media request and keeps discard available',()=>{
  const read=vi.spyOn(assetGateway,'readSourceContent')
  const video=replacement.streams[0]
  const {rerender}=render(editor({...replacement,streams:[{...video,duration:exactMediaTime('1/2')}]}))
  choose()
  expect(screen.getByRole('alert').textContent).toMatch(/insufficient/)
  rerender(editor({...replacement,streams:[video,{...video,streamId:mediaStreamId('v2')}]}))
  expect(screen.getByRole('alert').textContent).toMatch(/one picture stream/)
  expect(screen.queryByText(/Review this pair/)).toBeNull()
  fireEvent.click(screen.getByText('Discard picture choice'))
  expect(read).not.toHaveBeenCalled()
  expect((screen.getByLabelText('Compare version') as HTMLSelectElement).value).toBe('')
})

it('rejects a missing video stream and an audio-only source',()=>{
  const read=vi.spyOn(assetGateway,'readSourceContent')
  const {rerender}=render(editor({...replacement,streams:[]}))
  fireEvent.change(screen.getByLabelText('Occurrence to update'),{target:{value:'clip1'}})
  expect(screen.getByText(/No alternatives/)).toBeTruthy()
  rerender(editor({...replacement,streams:[{...replacement.streams[0],kind:'AUDIO'}]}))
  expect(screen.getByText(/No alternatives/)).toBeTruthy()
  expect(read).not.toHaveBeenCalled()
})

it('retires the protected pair on thumbnail denial, ignoring an older gallery',async()=>{
  const denied={ok:false as const,code:'AUTHORIZATION_DENIED' as const,message:'',details:[],retryable:false}
  const callbacks:Array<()=>void>=[]
  vi.spyOn(assetGateway,'readSourceContent').mockImplementation(()=>new Promise(resolve=>{
    callbacks.push(()=>resolve(denied))
  }))
  render(editor())
  fireEvent.change(screen.getByLabelText('Occurrence to update'),{target:{value:'clip1'}})
  const list=screen.getByText('Compare project stills').closest('details')!
  list.open=true
  fireEvent(list,new Event('toggle'))
  await waitFor(()=>expect(callbacks).toHaveLength(1))
  fireEvent.change(screen.getByLabelText('Compare version'),{target:{value:'new'}})
  await waitFor(()=>expect(callbacks).toHaveLength(4))
  await act(async()=>callbacks[0]())
  expect(screen.queryByText(/Access lost/)).toBeNull()
  expect(screen.getByText(/Checking pictures/)).toBeTruthy()
  await act(async()=>callbacks[1]())
  expect(screen.getByRole('alert').textContent).toMatch(/Access lost/)
  expect(screen.queryByText(/Harbour/)).toBeNull()
})
