import { createElement } from "react"
import { fireEvent, render, waitFor } from "@testing-library/react"
import { DialogueSelects, type SelectionScope } from "./DialogueSelects"
import { afterEach, describe, expect, it, vi } from 'vitest'
import { saveProjectDraft } from '../storyboard/projectDraft'
import { arrange, interview, pick, sampleAt, samples, slices, sameSelection } from './dialogue-selects'
import { projectSnapshotJson } from './timeline-projection'
import { add, formatRational, rational, ZERO } from './trim'

function fixture(rate=24n,scale=1n,offset=0n) {
  const time = (frame:number) => rational(BigInt(frame)*scale,rate)
  const pin = (id:string) => ({
    clipId:id,artifactId:'film',contentDigest:'a'.repeat(64),mediaStreamId:id,mediaAssetId:'film',
    sourceKind:'MEDIA_STREAM',effects:[],startTime:'0',endTime:formatRational(time(300)),
    trimStart:String(offset),trimEnd:formatRational(add(time(300),rational(offset,1n))),
    temporalMapping:{kind:'CONSTANT_RATE',direction:'FORWARD',rate:{numerator:1,denominator:1}},
  })
  const timeline = projectSnapshotJson(JSON.stringify({schemaVersion:'timeline-1.0',
    tracks:['video','audio'].map(id=>({type:id,name:id,trackId:id,clips:[pin(id)]})),
    audioMix:{masterBus:{busId:'master'},routes:[{balance:{value:0},dspChain:[],gain:{linear:1},
      input:{clipId:'audio',trackId:'audio'},mute:{muted:false}}]}}))
  const cues = [[8,32],[48,84],[120,151],[180,228]].map(([a,b],i)=>({
    cueId:String(i),text:['same','same','B','C'][i],from:time(a),until:time(b),
  }))
  const entry = (i:number,a:number,b:number) => ({
    ...pick(cues[i]),start:formatRational(time(a)),end:formatRational(time(b)),
  })
  const order = [entry(3,178,226),entry(1,47,86),entry(2,121,152)]
  const run = (rows=order) => arrange(rows,cues,timeline.tracks[0].clips[0])
  return { run,entry,order,timeline,cues }
}

describe('saved subtitle selects',()=>{
  it('keeps the later occurrence and removes gaps without losing a source offset',()=>{
    const {run,timeline} = fixture(24n,1n,2n)
    expect(interview(timeline,[])?.voice.clipId).toBe('audio')
    expect(interview(timeline,['audio'])).toBeNull()
    expect(interview(timeline,['video'])).toBeNull()
    expect(interview({...timeline,tracks:[...timeline.tracks,timeline.tracks[1]]},[])).toBeNull()
    const {segments,total}=run()!
    expect(segments.map(s=>s.cue.cueId)).toEqual(['3','1','2'])
    expect(formatRational(total)).toBe('59/12')
    expect(slices(segments,rational(2n,1n),48000)).toEqual([
      {first:356000,limit:452000,out:0,length:96000},{first:94000,limit:172000,out:96000,length:78000},
      {first:242000,limit:304000,out:174000,length:62000},
    ])
  })
  it('rounds fractional sample clocks once at each shared output boundary',()=>{
    const {segments,total}=fixture(30000n,1001n).run()!
    expect(formatRational(total)).toBe('59059/15000')
    expect(slices(segments,ZERO,48000).map(s=>s.out+s.length)).toEqual([76877,139340,188989])
  })
  it('never borrows a sample from an adjacent half-open source at fractional rates',()=>{
    const {run,order,entry}=fixture(30000n,1001n)
    const ranges=slices(run([...order.slice(0,2),entry(2,86,152)])!.segments,ZERO,48000)
    const source=Float32Array.from({length:400000},(_,i)=>i)
    expect(ranges[1]).toEqual({out:76877,first:75276,length:62463,limit:137738})
    const previous = samples(source,ranges[1])
    expect(previous[previous.length - 1]).toBe(137737)
    expect(samples(source,ranges[2])[0]).toBe(137738)
    for (const w of ranges) expect(samples(source,w)).toHaveLength(w.length)
    expect(()=>samples(source.subarray(0,137737),ranges[1])).toThrow()
  })
  it.each([44100,48000])('keeps signed audio origins at %i Hz and refuses missing coverage',rate=>{
    const zero = { ...fixture().run()!.segments[0], at:ZERO, next:rational(1n,1n),source:ZERO,until:rational(1n,1n) }
    const input = Float32Array.from({length:rate+32},(_,i)=>i*i%97)
    for (const half of [-19,-4,-3,-2,-1,0,1,2,3,4,19]) {
      const origin = rational(BigInt(half),2n*BigInt(rate))
      expect(sampleAt(origin,rate)).toBe(Math.ceil(half/2) || 0)
      if (half > 0) {
        expect(()=>slices([zero],origin,rate)).toThrow(RangeError)
        continue
      }
      const [window] = slices([zero],origin,rate)
      const first = Math.ceil(-half/2)
      const out = samples(input,window)
      expect(out.buffer).toBe(input.buffer)
      expect([out.length,out[0],out[out.length - 1]]).toEqual([rate,input[first],input[first+rate-1]])
      expect(()=>samples(input.subarray(0,window.limit-1),window)).toThrow()
    }
  })
  it('allows touching edges, never overlapping or invalid intervals',()=>{
    const {entry,run,order}=fixture()
    expect(run([entry(2,90,151),entry(1,47,90),entry(3,151,226)])).toBeTruthy()
    for (const row of [entry(3,179,220),entry(1,86,86),entry(1,70,50),entry(1,-1,84),
      entry(1,47,301),entry(1,47,179),entry(1,178,226),{...order[1],id:'other'}]) {
      expect(run([order[0],row])).toBeNull()
    }
  })
})

describe('compare and save inside the project draft lock',()=>{
  afterEach(()=>vi.unstubAllGlobals())
  function store() {
    let value='old'
    const getItem=vi.fn<()=>string|null>(()=>value)
    const setItem=vi.fn((_:string,x:string)=>{value=x})
    vi.stubGlobal('navigator',{locks:{request:(_:string,f:()=>unknown)=>f()}})
    vi.stubGlobal('localStorage',{getItem,setItem})
    return {getItem,setItem}
  }
  const save=(active=true)=>saveProjectDraft('key','old','new',()=>active,async()=>true)
  it('checks the live scope after admission and before even reading draft storage',async()=>{
    const {getItem,setItem}=store()
    let granted=true
    vi.stubGlobal('navigator',{locks:{request:(_:string,f:()=>unknown)=>{granted=false; return f()}}})
    expect(await saveProjectDraft('key','old','new',()=>true,async()=>granted)).toBe('retired')
    expect(getItem).not.toHaveBeenCalled()
    expect(setItem).not.toHaveBeenCalled()
  })
  it('distinguishes an absent target from an empty document and a confirmed save',async()=>{
    const {getItem,setItem}=store()
    getItem.mockReturnValueOnce(null)
    expect(await saveProjectDraft('key',null,null,()=>true,async()=>true)).toBe('unchanged')
    expect(setItem).not.toHaveBeenCalled()
    getItem.mockReturnValueOnce('[]')
    expect(await saveProjectDraft('key','damaged',null,()=>true,async()=>true)).toBe('conflict')
  })
  it('requires current authority and a positive match before and after changing bytes',async()=>{
    const {getItem,setItem}=store()
    expect(await save(false)).toBe('retired')
    getItem.mockReturnValueOnce('changed')
    expect(await save()).toBe('conflict')
    expect(setItem).not.toHaveBeenCalled()
    setItem.mockImplementationOnce(()=>{throw Error('full')})
    expect(await save()).toBe('failed')
    getItem.mockReturnValueOnce('old').mockImplementationOnce(()=>{throw Error('lost')})
    expect(await save()).toBe('unknown')
    expect(await save()).toBe('saved')
    expect(setItem).toHaveBeenCalledTimes(2)
  })
})

const auth = vi.hoisted(()=>({read:vi.fn()}))
vi.mock('../../api/source-representations',()=>({mediaActor:async()=>'editor'}))
vi.mock('../../api/app/timeline-query.gateway',()=>({readEditingBranch:auth.read}))
vi.mock('../../localization',()=>({useTranslation:()=>({locale:'en'})}))

describe('returning to a pending selection',()=>{
  afterEach(()=>vi.unstubAllGlobals())
  const head = {ok:true,value:{head:{revisionId:'rev',contentHash:'hash'}}}
  async function visit(){
    const {timeline,cues}=fixture()
    const pending:SelectionScope['pending']={current:null}
    const owner={scope:'scope',tenant:'t',project:'p',revision:'rev',hash:'hash',fps:24,locks:[],
      pending, onChange:vi.fn(),deny:vi.fn()}
    const getItem=vi.fn(()=>null)
    vi.stubGlobal('localStorage',{getItem})
    auth.read.mockResolvedValue(head)
    const show=()=>createElement(DialogueSelects,{owner,timeline,lines:cues,match:cues[1],audio:{
      context:{addEventListener:vi.fn(),removeEventListener:vi.fn()} as unknown as AudioContext,sound:{} as AudioBuffer,clipId:'audio',origin:ZERO,connect:vi.fn(),pauseTimeline:vi.fn(),cancel:{current:null}}})
    const ui=render(show())
    fireEvent.click(await ui.findByText(/Add to selects/))
    expect(ui.getAllByRole('listitem')).toHaveLength(1)
    return {ui,show,owner,getItem,pending}
  }
  it('hides held rows on a clock mismatch even when storage cannot be read',async()=>{
    const {ui,show,owner,getItem,pending}=await visit()
    getItem.mockImplementation(()=>{throw Error()})
    owner.fps=25
    ui.rerender(show())
    await ui.findByText(/clock or saved revision differs/)
    expect(ui.queryAllByRole('listitem')).toHaveLength(0)
    expect(pending.current?.rows).toHaveLength(1)
    owner.fps=24
    ui.rerender(show())
    await ui.findByText(/Storage unavailable/)
    expect(ui.getAllByRole('listitem')).toHaveLength(1)
  })
  it.each(['lock','before-write','after-write'] as const)('retires the mounted visit at %s',async edge => {
    const {ui,pending}=await visit()
    const dispose=()=>ui.unmount()
    const read=vi.fn(()=>{
      if (edge==='before-write') dispose()
      return null
    })
    const write=vi.fn(dispose)
    vi.stubGlobal('localStorage',{getItem:read,setItem:write})
    const lock=vi.fn(async (_key:string,grant:()=>Promise<unknown>)=>{
      if (edge==='lock') dispose()
      return grant()
    })
    vi.stubGlobal('navigator',{locks:{request:lock}})
    fireEvent.click(ui.getByText('Save selects'))
    await waitFor(()=>expect(lock).toHaveBeenCalledOnce())
    await lock.mock.results[0].value
    expect(read).toHaveBeenCalledTimes(edge==='lock'?0:1)
    expect(write).toHaveBeenCalledTimes(edge==='after-write'?1:0)
    expect(pending.current).not.toBeNull()
  })
  it.each(['absent','old','foreign'] as const)('rechecks a lost removal response without another write (%s)',async outcome=>{
    const {ui,show,owner,pending}=await visit()
    pending.current=null
    const damage='{'
    const getItem=vi.fn<()=>string|null>().mockReturnValue(damage)
    const removeItem=vi.fn(),setItem=vi.fn()
    vi.stubGlobal('localStorage',{getItem,removeItem,setItem})
    vi.stubGlobal('confirm',()=>true)
    vi.stubGlobal('navigator',{locks:{request:(_:string,grant:()=>Promise<unknown>)=>grant()}})
    Object.assign(owner,{session:1})
    ui.rerender(show())
    const clear=await ui.findByText('Clear local selection')
    getItem.mockReturnValueOnce(damage).mockImplementationOnce(()=>{throw Error('lost')})
    fireEvent.click(clear)
    const check=await ui.findByText('Check saved copy')
    expect(owner.pending.current?.attempt?.target).toBeNull()
    getItem.mockImplementationOnce(()=>{throw Error('still unavailable')})
    fireEvent.click(check)
    await waitFor(()=>expect(getItem).toHaveBeenCalledTimes(4))
    getItem.mockReturnValueOnce(outcome==='absent'?null:outcome==='old'?damage:'[]')
    fireEvent.click(await ui.findByText('Check saved copy'))
    await ui.findByText(outcome==='absent'?/Find a saved line/:outcome==='old'?/cannot be read/:/Another tab/)
    expect(!!owner.pending.current).toBe(outcome==='foreign')
    expect(getItem).toHaveBeenCalledTimes(5)
    expect(removeItem).toHaveBeenCalledOnce()
    expect(setItem).not.toHaveBeenCalled()
  })

  it('excludes edits from the discard decision until the checked copy is ready',async()=>{
    const {ui,pending}=await visit()
    vi.stubGlobal('confirm',()=>true)
    let release!:()=>void
    auth.read.mockReturnValueOnce(new Promise(resolve=>{release=()=>resolve(head)}))
    fireEvent.click(ui.getByText('Discard edits'))
    expect(ui.getByRole('button',{name:'In 1 frame'}).closest('fieldset')?.disabled).toBe(true)
    await waitFor(()=>expect(release).toBeDefined())
    release()
    await waitFor(()=>expect(pending.current).toBeNull())
    expect(ui.queryAllByRole('listitem')).toHaveLength(0)
  })
})

describe('selection equivalence is distinct from saved bytes', () => {
  const a = { id:'same-2', original:'[2/1, 7/2)', start:'6/4', end:'14/4' }
  const b = { ...a,id:'same-1' }
  it('compares each exact boundary by value, preserving cue identity, version pin and order', () => {
    expect(sameSelection([a],[{ ...a,start:'3/2',end:'7/2' }])).toBe(true)
    expect(sameSelection([a],[{ ...a,start:'1.5',end:'3.50' }])).toBe(true)
    for (const bad of [b,{ ...a,start:'5/4' },{ ...a,original:'[3/2, 7/2)' },{ ...a,end:'7/0' }]) {
      expect(sameSelection([a],[bad])).toBe(false)
    }
    expect(sameSelection([a,b],[b,a])).toBe(false)
  })
  it('does not normalize a peer write or read a key again after retirement', async () => {
    const raw = JSON.stringify(a)
    const getItem = vi.fn(() => JSON.stringify({...a,start:'3/2'}))
    const setItem = vi.fn()
    vi.stubGlobal('localStorage',{getItem,setItem})
    vi.stubGlobal('navigator',{locks:{request:(_:string,f:()=>unknown)=>f()}})
    let active = true
    const attempt = () => saveProjectDraft('key',raw,'next',()=>active,async()=>true)
    try {
      expect(await attempt()).toBe('conflict')
      getItem.mockImplementationOnce(()=>{active=false;return raw})
      expect(await attempt()).toBe('retired')
      expect(setItem).not.toHaveBeenCalled()
      active = true
      getItem.mockReturnValue(raw)
      setItem.mockImplementation(()=>{active=false})
      expect(await attempt()).toBe('unknown')
      expect(setItem).toHaveBeenCalledTimes(1)
      expect(getItem).toHaveBeenCalledTimes(3)
    } finally { vi.unstubAllGlobals() }
  })
})
