import { afterEach, describe, expect, it, vi } from 'vitest'
import { saveProjectDraft } from '../storyboard/projectDraft'
import { arrange, interview, pick, slices } from './dialogue-selects'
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
      {first:356000,out:0,length:96000},{first:94000,out:96000,length:78000},{first:242000,out:174000,length:62000},
    ])
  })
  it('rounds fractional sample clocks once at each shared output boundary',()=>{
    const {segments,total}=fixture(30000n,1001n).run()!
    expect(formatRational(total)).toBe('59059/15000')
    expect(slices(segments,ZERO,48000).map(s=>s.out+s.length)).toEqual([76877,139340,188989])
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
    const getItem=vi.fn(()=>value)
    const setItem=vi.fn((_:string,x:string)=>{value=x})
    vi.stubGlobal('navigator',{locks:{request:(_:string,f:()=>unknown)=>f()}})
    vi.stubGlobal('localStorage',{getItem,setItem})
    return {getItem,setItem}
  }
  const save=(active=true)=>saveProjectDraft('key','old','new',()=>active)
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
