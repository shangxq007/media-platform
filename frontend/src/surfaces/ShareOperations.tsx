import { useEffect, useRef, useState } from 'react'
import { sharingFeedback, sharingSession, validOperationId, type ShareIntent, type ShareReceipt } from '../api/shareOperations'
import { Button, Input, Panel } from '../components/design-system'

export function ShareOperations() {
  const session = useRef<ReturnType<typeof sharingSession> | null>(null)
  const sequence = useRef(0)
  const [available, setAvailable] = useState(false)
  const [operation, setOperation] = useState('')
  const [locked, setLocked] = useState(false)
  const [receipt, setReceipt] = useState<ShareReceipt>()
  const [message, setMessage] = useState('')
  const [correctable, setCorrectable] = useState(false)
  const [busy, setBusy] = useState(false)
  const [mode, setMode] = useState<'project' | 'export' | 'withdraw'>('project')
  const [target, setTarget] = useState('')
  const [recipient, setRecipient] = useState('')

  function reset() {
    sequence.current++
    setCorrectable(false)
    setLocked(false)
    setOperation('')
    setTarget('')
    setRecipient('')
    setReceipt(undefined)
    setMessage('')
    setBusy(false)
  }

  useEffect(() => {
    const client = sharingSession(() => {
      reset()
      setAvailable(false)
    })
    session.current = client
    const initial = ++sequence.current
    void client.resume().then(id => {
      if (initial !== sequence.current) return
      setLocked(Boolean(id))
      setOperation(id ?? '')
      setAvailable(true)
    }).catch(() => { /* No verified session continuity. */ })
    return () => {
      sequence.current++
      client.close()
    }
  }, [])

  async function run(intent?: ShareIntent) {
    const client = session.current
    if (!client || busy) return
    if (!intent && !validOperationId(operation)) {
      setMessage('操作号格式不正确，请粘贴完整的原操作号后再核对。')
      return
    }
    setCorrectable(false)
    const serial = ++sequence.current
    setReceipt(undefined)
    setMessage('')
    setBusy(true)
    try {
      const next = intent ? client.submit(intent) : { key: operation, result: client.check(operation) }
      setLocked(true)
      setOperation(next.key)
      const result = await next.result
      if (serial === sequence.current) setReceipt(result)
    } catch (error) {
      if (serial === sequence.current) {
        const feedback = sharingFeedback(error, intent?.action)
        setMessage(feedback.message)
        setCorrectable(feedback.correctable)
      }
    } finally {
      if (serial === sequence.current) setBusy(false)
    }
  }

  if (!available) return null
  return <Panel title="我的共享操作">
    <p>仅限本人。提交后七天内可核对当时结果。过期或查无记录时，结果仍不确定。</p>
    <fieldset disabled={busy}>
      {!operation && <>
        <label>操作 <select value={mode} onChange={e => { setMode(e.target.value as typeof mode); setTarget('') }}>
          <option value="project">共享项目只读权限</option>
          <option value="export">共享导出只读权限</option>
          <option value="withdraw">撤回本人共享</option>
        </select></label>
        <label>{mode === 'withdraw' ? '关系号' : '资源编号'}
          <Input value={target} onChange={e => setTarget(e.target.value)} /></label>
        {mode !== 'withdraw' && <label>接收者编号
          <Input value={recipient} onChange={e => setRecipient(e.target.value)} /></label>}
        <Button disabled={!target.trim() || (mode !== 'withdraw' && !recipient.trim())}
          onClick={() => void run(mode === 'withdraw'
            ? { action: 'WITHDRAW', grantId: target.trim() }
            : { action: 'CREATE', resourceType: mode, resourceId: target.trim(), sharedWithUserId: recipient.trim() })}>
          {mode === 'withdraw' ? '确认撤回' : '确认共享'}
        </Button>
      </>}
      <label>操作号<Input value={operation} readOnly={locked}
        aria-invalid={Boolean(message && !validOperationId(operation))}
        onChange={e => { setMessage(''); setOperation(e.target.value.trim()) }} /></label>
      <Button disabled={!operation} onClick={() => void run()}>核对原操作</Button>
      {correctable && <Button onClick={() => {
        session.current?.clear()
        setOperation('')
        setLocked(false)
        setCorrectable(false)
        setMessage('请更正输入。再次确认将发起新的操作。')
      }}>更正本次输入</Button>}
      {operation && <Button onClick={() => { session.current?.clear(); reset() }}>清除本页记录</Button>}
    </fieldset>
    <div role="status" aria-live="polite">
      {busy ? '正在核对…' : message}
      {receipt && <p>{receipt.action === 'CREATE' ? '共享' : '撤回'}已于 {receipt.completedAt} 提交。
        关系号 <code>{receipt.grantId}</code>。回执不代表当前关系仍有效。</p>}
    </div>
    <small>刷新后可继续核对。关闭标签页或退出前请保存操作号。清除本页记录不会撤销共享。</small>
  </Panel>
}
