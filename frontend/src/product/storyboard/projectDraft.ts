import { useEffect, useState, type Dispatch, type SetStateAction } from 'react'

/** Keep a small project-scoped creator draft across panel unmounts and browser reloads. */
export function useProjectDraft<T>(key:string, initial:T, valid:(value:unknown)=>value is T):[T,Dispatch<SetStateAction<T>>] {
  const [value,setValue]=useState<T>(()=>{
    try{
      const saved=localStorage.getItem(key)
      if(saved){const parsed:unknown=JSON.parse(saved);if(valid(parsed))return parsed}
    }catch{/* Storage can be disabled; the in-memory draft remains usable. */}
    return initial
  })
  useEffect(()=>{
    try{localStorage.setItem(key,JSON.stringify(value))}catch{/* Keep editing available when storage is full. */}
  },[key,value])
  return [value,setValue]
}

export function isRecord(value:unknown):value is Record<string,unknown>{
  return typeof value==='object'&&value!==null&&!Array.isArray(value)
}

// Explicit saves need stronger guarantees than best-effort autosave. Never read a
// replacement key during a pending save, or retry a possibly completed write.
export async function saveProjectDraft(key: string, previous: string | null, value: string | null,
  active: () => boolean, confirm: () => Promise<boolean>, beforeWrite?: () => void): Promise<'unchanged' | 'saved' | 'conflict' | 'failed' | 'unknown' | 'retired'> {
  try {
    return await navigator.locks.request(key, async () => {
      // A peer may hold this lock across a revision or session change.
      if (!active() || !await confirm() || !active()) return 'retired' as const
      const stored = localStorage.getItem(key)
      if (!active()) return 'retired' as const
      if (stored === value) return previous === value ? 'unchanged' as const : 'saved' as const
      if (stored !== previous) return 'conflict' as const
      beforeWrite?.()
      if (!active()) return 'retired' as const
      try {
        if (value === null) localStorage.removeItem(key)
        else localStorage.setItem(key,value)
      } catch { /* A thrown write can still have reached storage. */ }
      try {
        // Losing the visit after the write must not read this key again or undo the write.
        if (!active()) return 'unknown' as const
        const result = localStorage.getItem(key)
        if (!active()) return 'unknown' as const
        if (result === value) return 'saved' as const
        if (result === previous) return 'failed' as const
        return 'conflict' as const
      } catch { return 'unknown' as const }
    })
  } catch { return 'failed' }
}
