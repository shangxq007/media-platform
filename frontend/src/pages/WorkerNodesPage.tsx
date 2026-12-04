import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import api from '../api'
import { ProductAppShell } from '../components/app-shell/AppShell'

type Policy = { enabled: string[]; devices: string[]; slots: number; drain: boolean; cpuMillicores: number | null; memoryBytes: number | null; scratchBytes: number | null }
type Offer = { key: string; capability: string; version: string; implementation: string; verified: boolean; permitted: boolean; reason: string; dependencies: string[] }
type Facts = { offers: Offer[]; visibleDevices: string[]; cpu: number; memory: number; scratch: number; freeMemory: number; freeScratch: number; slots: number; drain: boolean; localMode: string; fallback: string; maxWidth: number | null; maxHeight: number | null }
type Node = { enrollment: { id: string; label: string; host: string; preset: string | null }; version: number; desired: Policy; acknowledged: number; generation: number; observedAt: string | null; online: boolean; running: number; hostRunning: number; hostSlots: number; inventory: Facts | null }
type Listing = { nodes: Node[]; canManage: boolean }
type Draft = { base: number; policy: Policy; requestId: string }
const gib = (bytes: number) => (bytes / 2 ** 30).toFixed(2) + ' GiB'

function state(node: Node) {
  if (!node.inventory) return 'Awaiting registration'
  if (!node.online) return 'Offline'
  if (node.desired.drain || node.inventory.drain) return node.running ? 'Draining' : 'Paused'
  if (!node.version) return 'Awaiting approval'
  if (node.version !== node.acknowledged) return 'Pending acknowledgement'
  if (!node.desired.enabled.length) return 'Disabled'
  if (!node.inventory.offers.some(o => node.desired.enabled.includes(o.key) && o.verified && o.permitted)) return 'Unsupported'
  if (node.running >= Math.min(node.desired.slots,node.inventory.slots) || node.hostRunning >= node.hostSlots) return 'Busy'
  return 'Available'
}
function NodeDetail({ node, canManage, path, refresh }: {node: Node; canManage: boolean; path: string; refresh: () => Promise<unknown>}) {
  const [draft,setDraft] = useState<Draft | null>(null)
  const [message,setMessage] = useState('')
  const [saving,setSaving] = useState(false)
  const policy = draft?.policy ?? node.desired
  const facts = node.inventory
  function change(patch: Partial<Policy>) {
    setDraft({base:draft?.base ?? node.version, policy:{...policy,...patch}, requestId:crypto.randomUUID()})
    setMessage('')
  }
  async function save() {
    if (!draft) return
    setSaving(true)
    try {
      await api.put(path+'/policy',{expectedVersion:draft.base,requestId:draft.requestId,policy:draft.policy})
      await refresh();setDraft(null);setMessage('Policy saved. The Worker acknowledges it on refresh.')
    } catch { setMessage('Save failed. Your draft is retained. Retry the same request or reload the saved version.') }
    finally { setSaving(false) }
  }
  return <section className="ff-panel" aria-label="Worker detail">
    <h2>{node.enrollment.label}</h2><p>{state(node)} · {node.enrollment.id} · Host {node.enrollment.host}</p>
    <p>Desired version {node.version} · Acknowledged {node.acknowledged} · Observation {node.generation} · {node.observedAt ?? 'Never observed'}</p>
    <p>Running jobs {node.running} · Shared host slots {node.hostRunning} / {node.hostSlots} · Preset {node.enrollment.preset ?? 'None'}</p>
    {facts && <p>Local limits {facts.cpu} mCPU · {gib(facts.memory)} memory ({gib(facts.freeMemory)} free) · {gib(facts.scratch)} scratch ({gib(facts.freeScratch)} free) · {facts.slots} slots · {facts.localMode} · {facts.maxWidth ?? 'Any admitted width'} × {facts.maxHeight ?? 'any admitted height'}</p>}
    <fieldset disabled={!canManage || saving}><legend>Workspace policy</legend>
      <table><thead><tr><th>Enable</th><th>Capability and version</th><th>Implementation</th><th>Effective status</th></tr></thead><tbody>
        {facts?.offers.map(o=><tr key={o.key}><td><input type="checkbox" aria-label={'Enable '+o.capability+' '+o.implementation} checked={policy.enabled.includes(o.key)}
          disabled={!policy.enabled.includes(o.key) && (!o.verified || !o.permitted)}
          onChange={ev=>change({enabled:ev.target.checked?[...policy.enabled,o.key]:policy.enabled.filter(k=>k!==o.key)})}/></td>
          <td>{o.capability} · {o.version}</td><td>{o.implementation}<br/>{o.dependencies.join(', ')}</td>
          <td>{!o.verified || !o.permitted?o.reason:!node.desired.enabled.includes(o.key)?'Not approved':state(node)}</td></tr>)}
      </tbody></table>
      <button type="button" onClick={()=>change({enabled:[]})}>Disable all capabilities</button>
      <label><input type="checkbox" checked={policy.drain} onChange={ev=>change({drain:ev.target.checked})}/> Pause new work</label>
      <label>Concurrent jobs <input type="number" min={1} value={policy.slots} onChange={ev=>change({slots:Number(ev.target.value)})}/></label>
      {(['cpuMillicores','memoryBytes','scratchBytes'] as const).map(k=><label key={k}>{({cpuMillicores:'CPU ceiling (mCPU)',memoryBytes:'Memory ceiling (bytes)',scratchBytes:'Scratch ceiling (bytes)'})[k]}
        <input type="number" min={1} placeholder="Use local limit" value={policy[k]??''} onChange={ev=>change({[k]:ev.target.value===''?null:Number(ev.target.value)})}/></label>)}
      {facts?.visibleDevices.map(device=><label key={device}><input type="checkbox" checked={policy.devices.includes(device)}
        onChange={ev=>change({devices:ev.target.checked?[...policy.devices,device]:policy.devices.filter(d=>d!==device)})}/>{device}</label>)}
      {!facts?.visibleDevices.length && <p>No disclosed accelerator devices.</p>}
      {draft && <p aria-live="polite">After save: {policy.enabled.length} approved entries, {policy.drain?'paused':'accepting eligible work'}, up to {Math.min(facts?.slots??0,policy.slots,node.hostSlots)} concurrent jobs. Local restrictions and runtime checks still apply.</p>}
      <button type="button" disabled={!draft||saving} onClick={()=>void save()}>Save policy</button>
    </fieldset>
    <button type="button" onClick={()=>{void refresh();setDraft(null);setMessage('')}}>Reload saved policy</button>
    <p role="status">{message}</p>
  </section>
}
export default function WorkerNodesPage() {
  const scopes=useQuery({queryKey:['worker-admin-workspaces'],queryFn:async()=>(await api.get<{id:string;name:string}[]>('/internal/worker-workspaces')).data})
  const [workspace,setWorkspace]=useState('')
  const [selected,setSelected]=useState('')
  const scope=workspace||scopes.data?.[0]?.id||''
  const path='/internal/workspaces/'+encodeURIComponent(scope)+'/worker-nodes'
  const listing=useQuery({queryKey:['worker-admin-nodes',scope],enabled:Boolean(scope),refetchInterval:3000,queryFn:async()=>(await api.get<Listing>(path)).data})
  const nodes=listing.data?.nodes??[]
  const node=nodes.find(n=>n.enrollment.id===selected)??nodes[0]
  return <ProductAppShell surfaceId="admin"><main className="ff-page"><h1>Workers</h1>
    {scopes.isLoading?<p>Loading workspaces…</p>:scopes.isError?<p role="alert">Workspace access unavailable.</p>:scopes.data?.length?
      <label>Workspace <select value={scope} onChange={ev=>{setWorkspace(ev.target.value);setSelected('')}}>{scopes.data.map(w=><option key={w.id} value={w.id}>{w.name}</option>)}</select></label>:<p>No workspace grants Worker inspection.</p>}
    {listing.isError?<p role="alert">Worker inventory unavailable.</p>:listing.isLoading&&scope?<p>Loading Workers…</p>:scope&&!nodes.length?<p>No enrolled Workers.</p>:null}
    <nav aria-label="Enrolled Workers">{nodes.map(n=><button key={n.enrollment.id} aria-pressed={n.enrollment.id===node?.enrollment.id} onClick={()=>setSelected(n.enrollment.id)}>{n.enrollment.label} · {state(n)}</button>)}</nav>
    {node && <NodeDetail key={scope+'/'+node.enrollment.id} node={node} canManage={Boolean(listing.data?.canManage)} path={path+'/'+encodeURIComponent(node.enrollment.id)} refresh={listing.refetch}/>}
  </main></ProductAppShell>
}

