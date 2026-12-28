import { useEffect, useState } from 'react'
import { request } from './graph'
import type { Detail } from './Process'

export function stage(d: Detail) {
  const { run, cancelRequested, pending } = d.handoff
  if (d.transfer) return 'Shared proposal · open in editor'
  if (run.steps.some((s) => s.approved === false))
    return 'Preparation rejected · review inputs'
  if (run.status === 'SUCCEEDED')
    return run.steps.some(
      (s) =>
        s.result_json &&
        JSON.parse(s.result_json).action === 'PREPARE_PROPOSAL',
    )
      ? 'Ready · save a proposal'
      : 'Completed · inspect evidence'
  if (run.status === 'FAILED')
    return (run.failureCode || 'Failed') + ' · correct inputs'
  if (run.status === 'CANCELLED') return 'Cancelled · review inputs'
  if (cancelRequested) return 'Cancellation requested · refresh'
  if (pending.length) return 'Approval needed · authorized reviewer'
  if (run.steps.some((s) => s.status === 'WAITING' && s.approved))
    return 'Approved · waiting for execution. Refresh or correct inputs in a linked run.'
  const current = run.steps.find(
    (s) => s.status === 'RUNNING' || s.status === 'WAITING',
  )
  return (
    run.status +
    ' · ' +
    (current?.step_id.split(':')[0] ?? 'preparing') +
    ' · refresh'
  )
}

export function RunShelf({
  ids,
  endpoint,
  active,
  select,
}: {
  ids: string[]
  endpoint: string
  active?: Detail
  select: (id: string) => void
}) {
  const [rows, setRows] = useState<Record<string, Detail>>({})
  useEffect(() => {
    let live = true
    setRows({})
    void Promise.all(
      ids.slice(0, 6).map(async (id) => {
        const d = await request<Detail>(
          endpoint + '/' + encodeURIComponent(id),
        ).catch(() => undefined)
        if (live && d?.handoff.run.id === id)
          setRows((old) => ({ ...old, [id]: d }))
      }),
    )
    return () => {
      live = false
    }
  }, [endpoint, ids])
  return (
    <nav aria-label="Recent project runs">
      {ids.slice(0, 6).map((id) => {
        const row = active?.handoff.run.id === id ? active : rows[id]
        return (
          row && (
            <button
              key={id}
              aria-pressed={row === active}
              onClick={() => select(id)}
            >
              <strong>
                {row.intent.title || row.snapshot.definition.name} · v
                {row.intent.version}
              </strong>
              <br />
              {row.intent.clipId} · {stage(row)}
            </button>
          )
        )
      })}
    </nav>
  )
}
