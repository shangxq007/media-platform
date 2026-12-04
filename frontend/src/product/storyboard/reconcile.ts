import type { BoardDraft } from '../../api/storyboards'

// Reapply only authored differences. Concurrent changes to the same field or order require a choice.
export function reconcileBoard(base: BoardDraft, local: BoardDraft, latest: BoardDraft, choices: Record<string,'local'|'latest'>) {
  const conflicts: string[]=[]
  const same=(a:unknown,b:unknown)=>JSON.stringify(a)===JSON.stringify(b)
  function merge(b:unknown,l:unknown,r:unknown,key:string):unknown {
    if(same(b,l)) return r
    if(same(b,r) || same(l,r)) return l
    const object=(v:unknown):v is Record<string,unknown>=>v!==null && typeof v==='object' && !Array.isArray(v)
    if(object(b) && object(l) && object(r)) {
      return Object.fromEntries([...new Set([...Object.keys(b),...Object.keys(l),...Object.keys(r)])]
        .map(k=>[k,merge(b[k],l[k],r[k],key+'.'+k)]))
    }
    if(Array.isArray(b) && Array.isArray(l) && Array.isArray(r) && ['.scenes','.cards','.shots','.candidates','.environments','.panels'].some(s=>key.endsWith(s))) {
      const id=(item:Record<string,string>)=>key==='.shots'?item.shotId:item.id
      const ids=[...new Set([...b,...l,...r].map(id))]
      const values=new Map(ids.map(k=>[k,merge(b.find(x=>id(x)===k),l.find(x=>id(x)===k),r.find(x=>id(x)===k),key+'.'+k)]))
      const kept=(items:Record<string,string>[])=>items.map(id).filter(k=>values.get(k)!==undefined)
      const shared=kept(b).filter(k=>l.some(v=>id(v)===k)&&r.some(v=>id(v)===k))
      const order=merge(shared,kept(l).filter(k=>shared.includes(k)),kept(r).filter(k=>shared.includes(k)),key+'.order') as string[]
      for(const items of [r,l,b]){
        const keys=kept(items)
        for(const [i,k] of keys.entries())if(!order.includes(k)){
          const next=keys.slice(i+1).find(v=>order.includes(v))
          order.splice(next?order.indexOf(next):order.length,0,k)
        }
      }
      return order.map(k=>values.get(k))
    }
    conflicts.push(key)
    return choices[key]==='local'?l:r
  }
  const draft=merge(base,local,latest,'') as BoardDraft
  return {draft,conflicts}
}
