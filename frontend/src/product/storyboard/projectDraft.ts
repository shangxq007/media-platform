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
