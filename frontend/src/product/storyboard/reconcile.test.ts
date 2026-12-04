import { describe,expect,it } from 'vitest'
import type { BoardDraft } from '../../api/storyboards'
import { reconcileBoard } from './reconcile'
import { plannedTimes } from './BoardPreview'

const base:BoardDraft={title:'',script:'',candidates:[],shots:[],environments:[],scenes:[],cards:[
  {id:'one',notes:'First',plannedDuration:'5/2',panels:[{id:'pose',notes:'Turn',localTime:'5/2'}]},
  {id:'two',notes:'Again',plannedDuration:'1/2',panels:[]}]}
describe('storyboard editing',()=>{
  it('counts one duration for a continuous occurrence, including a panel at the conceptual end',()=>{
    expect(plannedTimes(base.cards)).toEqual([{start:'0/1',end:'5/2'},{start:'5/2',end:'3/1'}])
  })
  it('retains a concurrent panel edit on reorder and unrelated script edits',()=>{
    const local=structuredClone(base),remote=structuredClone(base)
    local.cards.reverse();local.script='Changed text';remote.cards[0].panels[0].notes='Turn left'
    const r=reconcileBoard(base,local,remote,{})
    expect(r.conflicts).toEqual([]);expect(r.draft.cards[1].panels[0].notes).toBe('Turn left')
    expect(r.draft.script).toBe('Changed text')
  })
  it('requires a choice on deletion against a concurrent edit and preserves a peer addition',()=>{
    const local=structuredClone(base),remote=structuredClone(base)
    local.cards.shift();remote.cards[0].notes='Keep this opening';remote.cards.push({id:'new',notes:'Closing',panels:[]})
    const {conflicts}=reconcileBoard(base,local,remote,{})
    expect(conflicts).toContain('.cards.one')
    expect(reconcileBoard(base,local,remote,{'.cards.one':'local'}).draft.cards.map(c=>c.id)).toEqual(['two','new'])
    expect(reconcileBoard(base,local,remote,{'.cards.one':'latest'}).draft.cards[0].notes).toBe('Keep this opening')
  })
})
