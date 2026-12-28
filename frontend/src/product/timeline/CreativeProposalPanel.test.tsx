import { act, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import * as service from '../../api/creative-proposals'
import type { CanonicalHeadReference } from './gateways'
import type { TimelineProjection } from './timeline-projection'
import { CreativeProposalPanel } from './CreativeProposalPanel'

afterEach(() => vi.restoreAllMocks())
it('keeps the manual draft when a delayed suggestion arrives after the selection returns to the same picture', async () => {
  const binding = { slot:'frame',clipId:'A',artifactId:'asset',contentDigest:'content',streamId:'stream' }
  const draft: service.ProposalDraft = { title:'Window',refId:'main',baseRevisionId:'head',baseContentHash:'hash',
    placements:[binding],adjustments:[{clipId:'A',field:'POSITION_X_MICROS',value:200000}] }
  const v = { proposalId:'p',version:1,contentDigest:'d',authorId:'u',origin:'MCP',draft }
  let resolve!: (value: { status:'SUGGESTED'; message:string; expectedVersion:number; proposalId:string; draft:service.ProposalDraft }) => void
  const save = vi.fn().mockRejectedValue(new Error('Version superseded'))
  const api: ReturnType<typeof service.proposalLibrary> = { ...service.proposalLibrary('tenant','project'),actor:async () => 'u',list:async () => [{ proposalId:'p',title:'Window',currentVersion:1,closed:false }],
    outcome:async () => ({ proposalId:'p',currentVersion:1,closed:false }),history:async () => [v],
    ask:() => new Promise(done => { resolve = done }),save }
  vi.spyOn(service,'proposalLibrary').mockReturnValue(api)
  const timeline = { tracks:[{ type:'VIDEO',clips:[{ ...binding,mediaStreamId:binding.streamId }] }] } as unknown as TimelineProjection
  render(<CreativeProposalPanel head={{ projectId:'project',revisionId:'head',contentHash:'hash' } as CanonicalHeadReference}
    tenant="tenant" timeline={timeline} access={{ blocked:false,canStart:()=>true,claim:()=>true,release:vi.fn() }}
    disabled={false} readback={vi.fn()} accepted={vi.fn()} drawCandidate={vi.fn()} />)
  fireEvent.click(screen.getByRole('button',{ name:'Shared proposals' }))
  await screen.findByRole('option',{ name:'Window · v1' })
  fireEvent.change(screen.getByLabelText('Project proposal'),{ target:{ value:'p' } })
  await screen.findByLabelText('Proposal version')
  fireEvent.change(screen.getByLabelText('Proposal conversation'),{ target:{ value:'Change the feather' } })
  fireEvent.click(screen.getByRole('button',{ name:'Suggest adjustment' }))
  for (const value of ['','A']) fireEvent.change(screen.getByLabelText('Proposal picture'),{ target:{ value } })
  fireEvent.change(screen.getByLabelText('Horizontal position (composition micros)'),{ target:{ value:'520000' } })
  fireEvent.click(screen.getByRole('button',{ name:'Stage position' }))
  await act(async () => resolve({ status:'SUGGESTED',message:'old response',expectedVersion:1,proposalId:'p',draft }))
  expect(screen.queryByRole('button',{ name:'Save AI suggestion as version' })).toBeNull()
  fireEvent.click(screen.getByRole('button',{ name:'Save proposal version' }))
  await screen.findByText('Version superseded')
  expect(save.mock.calls[0][0].adjustments).toEqual([{ clipId:'A',field:'POSITION_X_MICROS',value:520000 }])
  expect(screen.getByRole('button',{ name:'Remove adjustment' })).toBeTruthy()
})

import { cutSeconds, cutText } from './proposal-reconciliation'
import { formatRational, parseRational } from './trim'

it('keeps non-decimal and clock positions exact and rejects values outside the wire range', () => {
  for (const time of ['1/3','1001/30000','4624874188174755/4503599627370496','1/9223372036854775807']) {
    expect(cutText(parseRational(time))).toBe(time)
    expect(cutSeconds(time)).toBe(time)
  }
  expect(['1/1','1500000/1000000','5/4','10/8','1/1000000','1/0','-',undefined].map(cutSeconds))
    .toEqual(['1','1.5','1.25','1.25','0.000001','—','—','—'])
  for (const [numerator,denominator] of [[0n,1n],[1n,0n],[-1n,1n],[1n,-1n],[2n**63n,1n],[1n,2n**63n]]) {
    expect(cutText({numerator,denominator})).toBeUndefined()
  }
})

const time = (n: number) => ({ numerator:BigInt(n),denominator:1n })
const placement = { clipId:'B',artifactId:'same',contentDigest:'sha',mediaStreamId:'v',direction:'FORWARD',
  start:time(4),end:time(8),sourceStart:time(1),sourceEnd:time(5),rate:time(1) }
const first = { ...placement, clipId:'A',start:time(0),end:time(4) }
async function setup(changes = {}, extra = {}, type = 'VIDEO', transitions: unknown[] = []) {
  const save = vi.fn()
  vi.spyOn(service,'proposalLibrary').mockReturnValue({ ...service.proposalLibrary('tenant','project'),
    actor:async () => 'u',list:async () => [],save })
  const timeline = { tracks:[{ type,clips:[{...first,...extra},{...placement,...changes}] }],transitions } as unknown as TimelineProjection
  const captureCut = vi.fn(() => parseRational('17/4'))
  const props = {head:{projectId:'project',revisionId:'r1',contentHash:'hash'} as CanonicalHeadReference,
    tenant:'tenant',timeline,access:{blocked:false,canStart:()=>true,claim:()=>true,release:vi.fn()},
    disabled:false, readback:vi.fn(), accepted:vi.fn(), drawCandidate:vi.fn(),
    transport:{ current:{captureCut,pause:vi.fn(),seek:vi.fn(),play:vi.fn()} }}
  const view = render(<CreativeProposalPanel {...props}/>)
  fireEvent.click(screen.getByRole('button',{name:'Shared proposals'}))
  const selector = await screen.findByLabelText('Proposal picture')
  const input = screen.getByLabelText<HTMLInputElement>(/Split at timeline seconds/)
  const button = screen.getByRole<HTMLButtonElement>('button',{name:'Use playhead as cut'})
  expect(button.disabled).toBe(true)
  fireEvent.change(selector,{target:{value:'B'}})
  const use = async () => { await act(async () => { fireEvent.click(button) }) }
  return {props,view,input,button,use,captureCut,save}
}
it.each(['4/1','8/1','39999/10000','80001/10000','40001/10000','79999/10000','0/1','1/0'])(
  'uses the strict project interval for the selected trimmed occurrence at %s',async point=>{
    const {input,button,use,captureCut,save} = await setup()
    captureCut.mockReturnValue(parseRational(point))
    await use()
    const valid = ['40001/10000','79999/10000'].includes(point)
    expect(input.value).toBe(valid ? point : '')
    expect(button.disabled).toBe(valid)
    expect(save).not.toHaveBeenCalled()
  })
it.each([
  ['reverse',{direction:'REVERSE'}],['rate',{rate:time(2)}],['freeze',{freezePosition:time(2)}],
  ['unknown duration',{sourceEnd:time(3)}],['missing stream',{mediaStreamId:''}],
  ['missing digest',{contentDigest:''}],['duplicate',{}, {...placement}],['overlap',{}, {end:time(6)}],
  ['audio',{}, {},'AUDIO'],['transition',{}, {},'VIDEO',[{incomingClipId:'B'}]],
] as [string,object,object?,string?,unknown[]?][])('declines %s',async (_,change,other,type,transitions)=>{
  const {input,use} = await setup(change,other,type,transitions)
  await use()
  expect(input.value).toBe('')
})
it('uses one project clock sample without trim offset and protects pending edits',async()=>{
  const {input,use,button,captureCut,save,view,props} = await setup()
  const prompt = screen.getByLabelText('Proposal conversation')
  fireEvent.change(prompt,{target:{value:'keep'}})
  await use()
  expect(captureCut).not.toHaveBeenCalled()
  fireEvent.change(prompt,{target:{value:''}})
  fireEvent.change(input,{target:{value:'42/'}})
  await use()
  expect(input.value).toBe('42/')
  fireEvent.change(input,{target:{value:''}})
  view.rerender(<CreativeProposalPanel {...props} disabled/>)
  await use()
  expect(captureCut).not.toHaveBeenCalled()
  view.rerender(<CreativeProposalPanel {...props}/>)
  captureCut.mockReturnValueOnce(null)
  await use()
  expect(input.value).toBe('')
  await use()
  expect(captureCut).toHaveBeenLastCalledWith('B','r1','hash')
  expect(input.value).toBe(formatRational(parseRational('17/4')!))
  captureCut.mockReturnValue(time(5))
  await use()
  expect(button.disabled).toBe(true)
  expect(input.value).toBe('17/4')
  expect(save).not.toHaveBeenCalled()
})

import { sameCutTime } from './proposal-reconciliation'

it('compares only valid exact split instants within the signed wire range',()=>{
  expect(sameCutTime('1500000/1000000','3/2')).toBe(true)
  expect(sameCutTime('1/3','2/6')).toBe(true)
  expect(sameCutTime('9223372036854775807/9223372036854775806','1/1')).toBe(false)
  for(const bad of ['','0/0','0/1','-1','1/-2','1/0','2/18446744073709551614','9223372036854775808/2','1.5']) {
    expect(sameCutTime(bad,bad)).toBe(false)
  }
})
it.each(['artifactId','contentDigest','mediaStreamId','trackId','revisionId','contentHash','timelineId','missing','duplicate'])(
  'requires explicit reselection when %s changes before staging',async field=>{
    const {props,input,button,view,use,captureCut,save}=await setup()
    const changed={...placement,[field]:'replaced'}
    const clips=field==='missing'?[first]:field==='duplicate'?[first,placement,placement]:[first,changed]
    const timeline={...props.timeline,tracks:[{type:'VIDEO',clips}]} as unknown as TimelineProjection
    const head=['contentHash','revisionId','timelineId'].includes(field)?{...props.head,[field]:'next'}:props.head
    view.rerender(<CreativeProposalPanel {...props} head={head} timeline={timeline}/>)
    const select=screen.getByLabelText<HTMLSelectElement>('Proposal picture')
    expect(select.value).toBe('')
    expect(button.disabled).toBe(true)
    await use()
    fireEvent.change(input,{target:{value:'9/2'}})
    expect(screen.getByRole<HTMLButtonElement>('button',{name:'Stage split'}).disabled).toBe(true)
    expect(captureCut).not.toHaveBeenCalled()
    view.rerender(<CreativeProposalPanel {...props}/>)
    expect(select.value).toBe('')
    expect(input.value).toBe('9/2')
    fireEvent.change(select,{target:{value:'B'}})
    fireEvent.change(input,{target:{value:''}})
    await use()
    expect(input.value).toBe('17/4')
    expect(save).not.toHaveBeenCalled()
})
it('ignores a capture that resolves after A to B to A and preserves a staged cut and typed prompt',async()=>{
  const {input,button,use,captureCut,save}=await setup()
  const selector=screen.getByLabelText('Proposal picture')
  await act(async()=>{
    fireEvent.click(button)
    for(const value of ['A','B'])fireEvent.change(selector,{target:{value}})
  })
  expect(captureCut).not.toHaveBeenCalled()
  await use()
  const prompt=screen.getByLabelText<HTMLTextAreaElement>('Proposal conversation')
  fireEvent.change(prompt,{target:{value:'Keep my edit'}})
  await use()
  expect(input.value).toBe('17/4')
  expect(prompt.value).toBe('Keep my edit')
  expect(captureCut).toHaveBeenCalledOnce()
  expect(save).not.toHaveBeenCalled()
})

it('stages a pinned picture adjustment without writing or selecting another placement',async()=>{
  const {save}=await setup()
  fireEvent.click(screen.getByRole('button',{name:'Adjust picture'}))
  expect(screen.getByLabelText('Bound pictures').textContent).toContain('B · same · v · sha')
  const submit=screen.getByRole<HTMLButtonElement>('button',{name:'Save proposal version'})
  expect(submit.disabled).toBe(true)
  fireEvent.change(screen.getByLabelText('Horizontal position (composition micros)'),{target:{value:'312500'}})
  fireEvent.click(screen.getByRole('button',{name:'Stage position'}))
  expect(submit.disabled).toBe(false)
  expect(screen.getByText(/B · POSITION_X_MICROS/).textContent).toContain('312500')
  expect(save).not.toHaveBeenCalled()
})

it('allows the first feather edit at an authored key on the selected picture, without applying it',async()=>{
  const keys=[{time:parseRational('0/1'),value:55000},{time:parseRational('37/29'),value:155000}]
  const {save}=await setup({pictureChannels:{MASK_FEATHER:keys}})
  fireEvent.click(screen.getByRole('button',{name:'Adjust picture'}))
  const knob=screen.getByRole<HTMLInputElement>('slider',{name:/Mask feather.*37\/29/})
  expect(knob.value).toBe('155000')
  fireEvent.change(knob,{target:{value:'188000'}})
  expect(screen.getByText(/B · MASK_FEATHER_KEY_MICROS 37\/29/).textContent).toContain('188000')
  expect(screen.getByRole<HTMLButtonElement>('button',{name:'Save proposal version'}).disabled).toBe(false)
  const zero=screen.getByRole('slider',{name:/Mask feather.*0\/1/})
  fireEvent.change(zero,{target:{value:'0'}})
  fireEvent.change(zero,{target:{value:'12000'}})
  expect(screen.getAllByText(/B · MASK_FEATHER_KEY_MICROS 0\/1/)).toHaveLength(1)
  expect(screen.getByText(/B · MASK_FEATHER_KEY_MICROS 0\/1/).textContent).toContain('12000')
  expect(keys[1].value).toBe(155000)
  expect(save).not.toHaveBeenCalled()
})
