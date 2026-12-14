import { useRef, useState } from 'react'
import { PromptAPI, type TemplateView } from '../../api/prompt'

type Intent =
  | { action: '更新', fields: Parameters<typeof PromptAPI.updateTemplate>[1] }
  | { action: '追加正文', fields: Parameters<typeof PromptAPI.createVersion>[1] }
  | { action: '回滚', target: string }
  | { action: '归档' | '弃用' }

interface Props {
  original: TemplateView
  draft: Intent
}

function submit(id: string, draft: Intent, revision: string) {
  switch (draft.action) {
    case '更新': return PromptAPI.updateTemplate(id, draft.fields, revision)
    case '追加正文': return PromptAPI.createVersion(id, draft.fields, revision)
    case '回滚': return PromptAPI.rollback(id, draft.target, revision)
    case '归档': return PromptAPI.archiveTemplate(id, revision)
    case '弃用': return PromptAPI.deprecateTemplate(id, revision)
  }
}

function comparison(view: TemplateView) {
  const { name, description, category, tags, status, currentPromptVersion, updatedAt } = view.template
  return JSON.stringify({ name, description, category, tags, status, currentPromptVersion, updatedAt, body: view.body }, null, 2)
}

// The caller owns the draft. A new selection cannot inherit a delayed response or confirmation.
export function PromptEditReview(props: Props) {
  const { original, draft } = props
  return <Review key={JSON.stringify([original.template.templateId, original.revision, draft])} {...props} />
}

function Review({ original, draft }: Props) {
  const id = original.template.templateId
  const [comparisonView, setComparison] = useState<TemplateView>()
  const [phase, setPhase] = useState<'initial' | 'saving' | 'review' | 'cancelled' | 'denied' | 'unknown' | 'failed' | 'done'>('initial')
  const pending = useRef(false)

  async function confirm() {
    if (pending.current || (phase !== 'initial' && phase !== 'review')) return
    pending.current = true
    setPhase('saving')
    try {
      await submit(id, draft, (comparisonView ?? original).revision)
      setPhase('done')
    } catch (error) {
      const response = (error as { response?: { status: number, data?: { title?: string } } }).response
      if (response?.status === 409 && response.data?.title === 'PROMPT-409-002') {
        try {
          setComparison(await PromptAPI.readForEdit(id))
          setPhase('review')
        } catch {
          setPhase('failed')
        }
      } else if (response?.status === 403 || response?.status === 401) {
        setPhase('denied')
      } else {
        setPhase(!response || response.status >= 500 ? 'unknown' : 'failed')
      }
    } finally {
      pending.current = false
    }
  }

  const message = {
    initial: '请核对操作与草稿', saving: '正在提交或核对当前版本', review: '模板已变更。请比较内容并重新确认。',
    cancelled: '已取消提交，草稿保留。', denied: '当前无权编辑，草稿保留。',
    unknown: '结果未知，请查询模板和历史记录，勿重复提交。', failed: '无法完成操作，请重新读取并核对草稿。',
    done: '已提交，请读取最新版本。',
  }[phase]

  return <section aria-label="模板编辑确认">
    <p role="status">{message}</p>
    <h3>原始内容</h3><pre>{comparison(original)}</pre>
    {comparisonView && <><h3>当前已提交内容</h3><pre>{comparison(comparisonView)}</pre></>}
    <h3>本地草稿</h3><pre>{JSON.stringify(draft, null, 2)}</pre>
    {(phase === 'initial' || phase === 'review') && <>
      <button type="button" onClick={() => void confirm()}>{phase === 'review' ? '重新确认' : '确认'}{draft.action}</button>
      <button type="button" onClick={() => setPhase('cancelled')}>取消</button>
    </>}
    {phase === 'cancelled' && <button type="button" onClick={() => setPhase(comparisonView ? 'review' : 'initial')}>返回核对</button>}
  </section>
}
