import { useLayoutEffect, useRef, useState, type MutableRefObject } from 'react'
import { useTranslation } from '../../localization'
import { selectsCopy } from '../../localization/selectsCopy'
import { samples, slices, type Segment } from './dialogue-selects'
import type { Rational } from './trim'

export interface Listening {
  clipId: string
  context: AudioContext
  sound: AudioBuffer
  origin: Rational
  connect: (node: AudioBufferSourceNode) => () => void
  pauseTimeline: () => void
  cancel: MutableRefObject<(() => void) | null>
}

// Schedule one PCM buffer on the editor's clock. No HTML media seeks, timer-based
// joins or network fetches while crossing a cut. The slider never edits the draft.
export function useSelectsPlayer(audio: Listening | null, authorize: () => Promise<boolean>) {
  const { locale } = useTranslation()
  const copy = locale === 'zh-CN' ? selectsCopy.zh : selectsCopy.en
  const visit = useRef(0)
  const dragging = useRef<number | null>(null)
  const playing = useRef<{ node: AudioBufferSourceNode; release: () => void; offset: number; at: number } | null>(null)
  const [status,setStatus] = useState<'working'|'finished'|'interrupted'|'uncovered'|null>(null)
  const [track,setTrack] = useState<{ pcm: AudioBuffer; position: number } | null>(null)
  const [running,setRunning] = useState(false)
  function halt() {
    visit.current++
    const run = playing.current
    playing.current = null
    if (run) {
      run.node.onended = null
      run.node.stop()
      run.node.disconnect()
      run.release()
    }
    setRunning(false)
    setStatus(null)
    return run
  }
  function stop() {
    dragging.current = null
    halt()
    setTrack(null)
  }
  const cancel = audio?.cancel
  const context = audio?.context
  useLayoutEffect(() => {
    if (!cancel || !context) return
    cancel.current = stop
    const interrupt = () => { if (context.state !== 'running') stop() }
    context.addEventListener('statechange',interrupt)
    const hide = () => { if (document.hidden) stop() }
    document.addEventListener('visibilitychange',hide)
    return () => {
      stop()
      cancel.current = null
      context.removeEventListener('statechange',interrupt)
      document.removeEventListener('visibilitychange',hide)
    }
  },[cancel,context,audio?.sound])
  function start(pcm: AudioBuffer, position: number) {
    if (!audio) return
    const node = audio.context.createBufferSource()
    node.buffer = pcm
    const release = audio.connect(node)
    const at = audio.context.currentTime + 0.025
    playing.current = { node, release, offset: position, at }
    node.onended = () => {
      if (playing.current?.node !== node) return
      node.disconnect()
      release()
      playing.current = null
      setRunning(false)
      setTrack(null)
      setStatus('finished')
    }
    node.start(at,position / pcm.sampleRate)
    setTrack({ pcm,position })
    setStatus(null)
    setRunning(true)
  }
  // Keep the requested position while checking authority. Only the newest
  // gesture may start sound, even if earlier checks finish out of order.
  async function seek(position: number) {
    if (!track) return
    halt()
    const id = visit.current
    setTrack({ ...track,position })
    setRunning(running)
    if (dragging.current !== null) return
    setStatus('working')
    try {
      if (!await authorize() || visit.current !== id || document.hidden) return
      if (running) start(track.pcm,position)
      else setStatus(null)
    } catch {
      if (visit.current === id) { stop(); setStatus('interrupted') }
    }
  }
  async function listen(segments?: Segment[]) {
    if (!audio) return
    audio.pauseTimeline()
    stop()
    const id = visit.current
    const { context,sound,origin } = audio
    setStatus('working')
    try {
      await context.resume()
      if (visit.current !== id || !await authorize() || visit.current !== id || document.hidden) return
      if (!segments && track) return start(track.pcm,track.position)
      const windows = slices(segments!,origin,sound.sampleRate)
      const length = windows.reduce((n,w) => n + w.length,0)
      if (length > sound.length) throw RangeError()
      const pcm = context.createBuffer(sound.numberOfChannels,length,sound.sampleRate)
      for (const w of windows) {
        for (let ch=0; ch<pcm.numberOfChannels; ch++) {
          pcm.copyToChannel(samples(sound.getChannelData(ch),w),ch,w.out)
        }
      }
      start(pcm,0)
    } catch (error) {
      if (visit.current === id) { stop(); setStatus(error instanceof RangeError ? 'uncovered' : 'interrupted') }
    }
  }
  return { stop,listen,controls: <>
    {track && <>
      <button type="button" onClick={() => {
        const previous = halt()
        if (!previous) { if (!running) void listen(); return }
        const elapsed = Math.max(0,previous.node.context.currentTime - previous.at)
        setTrack({ ...track,position: Math.min(track.pcm.length-1,previous.offset+Math.round(elapsed*track.pcm.sampleRate)) })
      }}>{running ? copy.pause : copy.resume}</button>
      <input aria-label={copy.seek} style={{maxWidth:'100%'}} type="range" min={0} max={track.pcm.length-1}
        value={track.position}
        onPointerDown={e => {
          if (!e.isPrimary || e.button !== 0) return
          e.currentTarget.setPointerCapture(e.pointerId)
          dragging.current = e.pointerId
          halt()
          setRunning(running)
        }}
        onChange={e => void seek(e.currentTarget.valueAsNumber)}
        onPointerUp={e => {
          if (dragging.current !== e.pointerId) return
          dragging.current = null
          void seek(e.currentTarget.valueAsNumber)
        }}
        onLostPointerCapture={e => {
          if (dragging.current !== e.pointerId) return
          dragging.current = null
          halt()
        }}/>
    </>}
    {(track || status === 'working') && <button type="button" onClick={stop}>{copy.stop}</button>}
    <span role="status">{status && copy[status]}</span>
  </> }
}
