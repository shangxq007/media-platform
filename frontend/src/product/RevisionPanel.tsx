import { subscribeOidcSessionRetirement } from '../auth/oidcClient'
import {
  selector,
  ParagraphEdit,
  nameLimit,
  textLimit,
  type Preview,
  operation,
  type Operation,
  projectId,
  tenantId,
} from '../contracts/revision.generated'
import { FormalRenderAPI } from '../api/formal-render'
import { storyboardLibrary, type Trace } from '../api/storyboards'
import { useEffect, useRef, useState } from 'react'
import { articleApi } from '../api/articles'
import {
  creativeRevisions,
  workspaceId,
  storyboardPath,
  failureStatus,
  type Decision,
  type RevisionPoint,
  type RevisionView,
  type Target,
} from '../api/creative-revisions'
import './revisions.css'

type Props = {
  tenant: string
  project: string
  target: Target
  article?: string
  workspace?: string
  disabled?: boolean
  onSave?: () => void
}
const id = (p: RevisionPoint) =>
  'v' +
  p.pin.version +
  ' · ' +
  p.title +
  ' · ' +
  p.pin.contentDigest.slice(0, 10)
const captions = {
  PROPOSE: '建立候选',
  ADOPT: '采纳',
  REJECT: '否决',
  RESTORE: '恢复',
  LABELS: '更新图片标签',
  CONNECT: '引用段落',
}
type Plan =
  | { action: 'PROPOSE'; name: string; text: string; slot: string }
  | { action: 'RESTORE' }
  | { action: 'ADOPT' | 'REJECT'; candidate: string }
  | { action: 'CONNECT'; connection: NonNullable<Decision['connection']> }
  | { action: 'LABELS'; labels: number }

// Select the source and head from the same narrowed history. No scalar pin conversion in the editor.
function command(view: RevisionView, selected: number, plan: Plan): Decision {
  const sequence = view.decisions.length
  if (view.domain === 'ARTICLE') {
    const context = {
      domain: view.domain,
      expected: view.history[view.history.length - 1].pin,
      sequence,
    }
    const source = view.history[selected - 1].pin
    switch (plan.action) {
      case 'CONNECT':
        throw Error()
      case 'PROPOSE':
        return {
          ...context,
          action: plan.action,
          source,
          edit: {
            name: plan.name,
            text: plan.text,
            paragraph: Number(plan.slot),
          },
        }
      case 'RESTORE':
        return { ...context, ...plan, source }
      default:
        return { ...context, ...plan }
    }
  }
  const context = {
    domain: view.domain,
    expected: view.history[view.history.length - 1].pin,
    sequence,
  }
  const source = view.history[selected - 1].pin
  switch (plan.action) {
    case 'LABELS':
      throw Error()
    case 'PROPOSE':
      return {
        ...context,
        action: plan.action,
        source,
        edit: { name: plan.name, text: plan.text, card: plan.slot },
      }
    case 'RESTORE':
      return { ...context, ...plan, source }
    default:
      return { ...context, ...plan }
  }
}
const labels: Record<string, string> = {
  script: '剧本',
  title: '标题',
  cards: '卡片',
  plannedDuration: '计划时长',
  order: '顺序',
  shotId: '镜头分配',
  panels: '画面',
  shots: '镜头',
  scenes: '场景',
  notes: '备注',
  camera: '摄影机',
  paragraphs: '段落',
  action: '动作',
  image: '插图',
  candidates: '素材候选',
  sceneId: '所属场景',
}
function Changes({ before, after }: Pick<Preview, 'before' | 'after'>) {
  const left = new Map(before.map((x) => [x.path, x.value]))
  const right = new Map(after.map((x) => [x.path, x.value]))
  const keys = Array.from(new Set([...left.keys(), ...right.keys()])).filter(
    (k) => left.get(k) !== right.get(k),
  )
  const show = (x?: string) =>
    x === undefined
      ? '不存在'
      : x === 'null'
        ? '未设置'
        : x === '""'
          ? '空文本'
          : x
  return keys.length ? (
    <table>
      <thead>
        <tr>
          <th>差异</th>
          <th>当前</th>
          <th>所选结果</th>
        </tr>
      </thead>
      <tbody>
        {keys.map((k) => (
          <tr key={k}>
            <th>
              {k
                .split('/')
                .slice(1)
                .map((x) => labels[x] ?? x)
                .join(' › ')}
            </th>
            <td>{show(left.get(k))}</td>
            <td>{show(right.get(k))}</td>
          </tr>
        ))}
      </tbody>
    </table>
  ) : (
    <p>完整内容一致</p>
  )
}
type Outcome =
  | { kind: 'pending'; job: Job }
  | { kind: 'closed' }
  | { kind: 'saved'; actor: string; detail?: string }
type Job = { key: Operation; body?: Decision; binding?: string }
const recovery = new Map<string, Job>()
function same(a: RevisionPoint['pin'], b: RevisionPoint['pin']) {
  return (
    a.assetId === b.assetId &&
    a.version === b.version &&
    a.contentDigest === b.contentDigest
  )
}
function placementSource(
  view: RevisionView,
  editions: RevisionPoint[],
  placement: Trace['pictures'][number],
) {
  const use = placement.adoption
  if (!use) return '无法确认'
  const point = view.history[use.board.version - 1]
  if (
    !point ||
    point.pin.assetId !== use.board.boardId ||
    point.pin.contentDigest !== use.board.contentDigest
  )
    return '未核实的固定版本'
  const edge = origin(view, point.pin, use.occurrenceId)?.intent.connection
  if (!edge || !editions.some((a) => same(a.pin, edge.article)))
    return '段落来源无法证明'
  return (
    '来自图文 v' +
    edge.article.version +
    ' 第 ' +
    (edge.paragraph + 1) +
    ' 段 → 卡片 ' +
    use.occurrenceId
  )
}
function origin(view: RevisionView, pin: RevisionPoint['pin'], card: string) {
  for (let i = 0; i < view.history.length; i++) {
    const event = view.decisions.find(
      (r) =>
        same(r.result, pin) &&
        ['ADOPT', 'RESTORE', 'CONNECT'].includes(r.intent.action),
    )
    if (!event) return
    const intent = event.intent
    if (intent.connection) {
      if (intent.connection.card === card) return event
      pin = intent.expected
    } else if (intent.action === 'RESTORE' && intent.source) pin = intent.source
    else {
      const proposal = view.decisions.find(
        (x) => x.decision === intent.candidate,
      )?.intent
      if (!proposal?.source || proposal.edit?.card === card) return
      pin = proposal.source
    }
  }
}
export function RevisionPanel(props: Props) {
  return (
    <Desk
      key={JSON.stringify([
        props.tenant,
        props.project,
        props.target.domain,
        props.target.id,
        props.article,
        props.workspace,
      ])}
      {...props}
    />
  )
}
function Desk({
  tenant,
  project,
  target,
  article,
  workspace,
  disabled,
  onSave,
}: Props) {
  const api = creativeRevisions(
    tenantId.parse(tenant),
    projectId.parse(project),
  )
  const [view, setView] = useState<RevisionView>(),
    [editions, setEditions] = useState<
      Extract<RevisionView, { domain: 'ARTICLE' }>['history']
    >([]),
    [trace, setTrace] = useState<Trace>()
  const upstream = editions.slice(-1)[0]
  const [selected, select] = useState(1),
    [slot, setSlot] = useState(''),
    [paragraph, setParagraph] = useState(0)
  const [name, setName] = useState(''),
    [text, setText] = useState(''),
    [resolution, resolve] = useState<'' | 'KEEP_AND_APPEND' | 'REPLACE'>('')
  const [notice, say] = useState(''),
    [busy, setBusy] = useState(false),
    [outcome, setOutcome] = useState<Outcome>()
  const [confirm, setConfirm] = useState<Decision>()
  const [preview, setPreview] = useState<Preview>()
  const pending = outcome?.kind === 'pending' ? outcome.job : undefined
  const validDraft =
    ParagraphEdit.shape.name.safeParse(name).success &&
    ParagraphEdit.shape.text.safeParse(text).success
  const active = useRef(true)
  function revoke(retired = false) {
    if (view) recovery.delete(keyFor(view))
    setView(undefined)
    setEditions([])
    setTrace(undefined)
    setConfirm(undefined)
    setPreview(undefined)
    setName('')
    setText('')
    setSlot('')
    resolve('')
    setParagraph(0)
    setOutcome((last) => {
      if (retired || last?.kind !== 'saved') return undefined
      return { kind: 'saved', actor: last.actor }
    })
    say('读取权限已失效，已清除内容。')
  }
  useEffect(() => {
    active.current = true
    const off = subscribeOidcSessionRetirement(() => {
      recovery.clear()
      active.current = false
      revoke(true)
    })
    return () => {
      active.current = false
      off()
    }
  }, [])
  const working = useRef(false)
  const isArticle = target.domain === 'ARTICLE',
    heading = isArticle ? '图文' : '分镜'
  const head = view?.history.slice(-1)[0],
    source = view?.history[selected - 1]
  const keyFor = (v: RevisionView) =>
    JSON.stringify([
      'revision.v1',
      tenant,
      project,
      v.actor,
      target.domain,
      target.id,
    ])
  async function run(fn: () => Promise<void>) {
    if (working.current) return
    working.current = true
    setBusy(true)
    say('')
    try {
      await fn()
    } catch (error) {
      const status = failureStatus(error)
      if (status === 401 || status === 403) revoke()
      else if (status === 409) {
        setConfirm(undefined)
        say('版本或决定已变化，草稿已保留。请重新比较并确认。')
      } else say('读取失败，已保留草稿。请重新读取。')
    } finally {
      working.current = false
      setBusy(false)
    }
  }
  async function read(n = selected) {
    const data = await api.read(selector.parse(target), n)
    const linked = article
      ? await api.read(selector.parse({ domain: 'ARTICLE', id: article }))
      : undefined
    if (!active.current) return
    if (
      (view && view.actor !== data.actor) ||
      (linked && (linked.actor !== data.actor || linked.domain !== 'ARTICLE'))
    ) {
      revoke(true)
      return
    }
    setEditions(linked?.history ?? [])
    setTrace(undefined)
    if (linked) {
      try {
        const cut = await FormalRenderAPI.head(project)
        const uses = await storyboardLibrary(tenant, project).trace(
          cut.revisionId,
        )
        if (uses.projectId === project && uses.revisionId === cut.revisionId)
          setTrace(uses)
      } catch (error) {
        if ([401, 403].includes(failureStatus(error))) throw error
        /* An article connection never requires a Timeline. */
      }
    }
    if (!active.current) return
    setView(data)
    select(n)
    setConfirm(undefined)
    resolve('')
    const key = operation.safeParse(sessionStorage.getItem(keyFor(data)))
    const saved = recovery.get(keyFor(data))
    setOutcome((last) => {
      if (key.success)
        return {
          kind: 'pending',
          job: saved?.key === key.data ? saved : { key: key.data },
        }
      if (
        last?.kind === 'closed' ||
        (last?.kind === 'saved' && last.actor === data.actor)
      )
        return last
      return undefined
    })
  }
  function stage(plan: Plan) {
    if (!head || !view) return
    if (pending) {
      say('请先核对或结束待定操作，草稿会保留。')
      return
    }
    const body = command(view, selected, plan)
    void run(async () => {
      setConfirm(undefined)
      const review = await api.preview(body)
      if (active.current) {
        setPreview(review)
        setConfirm(body)
      }
    })
  }
  async function commit(
    job: Job,
    mode: 'send' | 'lookup' | 'resolve' = 'send',
  ) {
    if (!view) return
    const storage = keyFor(view)
    const retry = !!pending
    if (mode === 'send' && !retry && sessionStorage.getItem(storage)) {
      await read()
      say('有待定操作，请先核对。')
      return
    }
    if (mode === 'send') {
      try {
        sessionStorage.setItem(storage, job.key)
      } catch {
        say('无法记录操作编号，尚未发送。')
        return
      }
      if (recovery.size >= 16) recovery.delete(Array.from(recovery.keys())[0])
      recovery.set(storage, job)
      setOutcome({ kind: 'pending', job })
    }
    const current = () =>
      active.current && sessionStorage.getItem(storage) === job.key
    function clear(result?: Outcome) {
      sessionStorage.removeItem(storage)
      recovery.delete(storage)
      setOutcome(result)
      setConfirm(undefined)
      setPreview(undefined)
    }
    try {
      const resolution =
        mode === 'resolve'
          ? await api.resolve(job.key, selector.parse(target))
          : undefined
      if (!current()) return
      if (resolution?.closed) {
        clear({ kind: 'closed' })
        await refreshConfirmed('上次操作已结束，未保存')
        return
      }
      const result = resolution
        ? resolution.receipt
        : mode === 'lookup' || !job.body || !job.binding
          ? await api.lookup(job.key)
          : await api.send(job.key, job.body, job.binding)
      if (!current()) return
      if (
        result.result.assetId !== target.id ||
        result.intent.expected.assetId !== target.id ||
        result.intent.domain !== target.domain
      )
        throw Error()
      clear({
        kind: 'saved',
        actor: view.actor,
        detail: `原始回执 · ${captions[result.intent.action]} · v${result.result.version} · ${result.decision}`,
      })
      if (!retry && result.intent.action === 'PROPOSE') {
        setName('')
        setText('')
      }
    } catch (error) {
      if (!current()) return
      const code = failureStatus(error)
      if (code === 403 || code === 401) {
        if (!retry && mode === 'send') clear()
        revoke()
        return
      }
      if (!retry && mode === 'send' && [400, 404, 409].includes(code)) {
        clear()
        if (code === 409) await read()
        say(
          code === 409
            ? '版本或决定已变化，草稿已保留。请重新比较并确认。'
            : '操作被拒绝，未保存。请核对选择。',
        )
      } else
        say(
          mode === 'lookup' && code === 404
            ? '暂未找到已提交回执，结果仍未知。'
            : '结果未知，请核对原始回执或重试原请求。',
        )
      return
    }
    onSave?.()
    await refreshConfirmed('保存已确认')
  }
  async function refreshConfirmed(message: string) {
    try {
      await read()
    } catch (error) {
      if ([401, 403].includes(failureStatus(error))) revoke()
      else say(message + '，刷新失败。请只重新读取历史。')
    }
  }
  async function download(point: RevisionPoint) {
    const articles = articleApi(tenant, project),
      key = crypto.randomUUID()
    await articles.export(key, point.pin)
    const blob = await articles.download(key)
    const a = document.createElement('a')
    a.href = URL.createObjectURL(blob)
    a.download = 'article-v' + point.pin.version + '.html'
    a.click()
    setTimeout(() => URL.revokeObjectURL(a.href), 30000)
  }
  const note = head?.shots.find((x) => x.card === slot)
  return (
    <details className="revision-desk">
      <summary>{heading}版本与候选</summary>
      <button
        type="button"
        disabled={busy}
        onClick={() => void run(() => read())}
      >
        读取{heading}历史
      </button>
      {outcome?.kind === 'closed' && (
        <p>上次操作已结束，未保存。请重新比较后再保存草稿。</p>
      )}
      {outcome?.kind === 'saved' && <p>{outcome.detail ?? '已确认保存'}</p>}
      {notice && <p role="status">{notice}</p>}
      {pending?.body && (
        <button disabled={busy} onClick={() => void run(() => commit(pending))}>
          重试原请求
        </button>
      )}
      {pending && (
        <button
          disabled={busy}
          onClick={() => void run(() => commit(pending, 'lookup'))}
        >
          核对原始回执
        </button>
      )}
      {pending && (
        <div role="status">
          上次保存结果待定。可以继续编辑草稿，核对后再保存。结束待定操作会取回已保存的回执，或阻止尚未提交的请求。
          <button
            disabled={busy || disabled}
            onClick={() => void run(() => commit(pending, 'resolve'))}
          >
            核对并结束待定操作
          </button>
        </div>
      )}
      {head && view && source && (
        <fieldset
          onChange={() => setConfirm(undefined)}
          disabled={busy || disabled}
        >
          <legend>当前 {id(head)}</legend>
          <label>
            比较版本
            <select
              value={selected}
              onChange={(e) => {
                const n = Number(e.target.value)
                setSlot('')
                void run(() => read(n))
              }}
            >
              {view.history.map((x) => (
                <option key={x.pin.version} value={x.pin.version}>
                  {id(x)}
                </option>
              ))}
            </select>
          </label>
          <p>
            共同祖先 v{view.commonBase.version} · 所选摘要{' '}
            {source.pin.contentDigest}
          </p>
          <Changes before={head.fields} after={source.fields} />
          {isArticle && (
            <button onClick={() => void run(() => download(source))}>
              下载所选 HTML
            </button>
          )}
          {selected !== head.pin.version && (
            <button onClick={() => stage({ action: 'RESTORE' })}>
              恢复所选版本
            </button>
          )}
          <h4>从 v{selected} 建立候选</h4>
          <label>
            候选名称
            <input value={name} onChange={(e) => setName(e.target.value)} />
          </label>
          <label>
            {isArticle ? '段落' : '镜头卡片'}
            <select
              value={slot}
              onChange={(e) => {
                setSlot(e.target.value)
                resolve('')
                setConfirm(undefined)
              }}
            >
              <option value="">请选择</option>
              {isArticle
                ? source.paragraphs.map((p, i) => (
                    <option key={i} value={i}>
                      {i + 1} · {p.slice(0, 42)}
                    </option>
                  ))
                : source.shots.map((s) => (
                    <option key={s.card} value={s.card}>
                      {s.shot ?? '未分配镜头'} · {s.notes.slice(0, 42)}
                    </option>
                  ))}
            </select>
          </label>
          <label>
            候选正文
            <textarea value={text} onChange={(e) => setText(e.target.value)} />
          </label>
          <small>
            名称 {Array.from(name).length}/{nameLimit} · 正文{' '}
            {Array.from(text).length}/{textLimit}
            {!validDraft && ' · 请填写非空名称和正文，且不要超过字数限制。'}
          </small>
          <button
            disabled={!slot || !validDraft}
            onClick={() =>
              stage({
                action: 'PROPOSE',
                name,
                text,
                slot,
              })
            }
          >
            保存命名候选
          </button>
          {view.decisions.map((r) => {
            const d = r.intent,
              origin = d.source && view.history[d.source.version - 1],
              done = view.decisions.find(
                (x) => x.intent.candidate === r.decision,
              )
            return origin && d.edit ? (
              <article key={r.decision}>
                <strong>
                  {d.edit.name} · 来自 v{origin.pin.version}
                </strong>
                <p>拟修改为「{d.edit.text}」，采纳前将显示完整比较。</p>
                {done ? (
                  <p>
                    已{captions[done.intent.action]} · v{done.result.version}
                  </p>
                ) : (
                  <>
                    <button
                      onClick={() =>
                        stage({ action: 'ADOPT', candidate: r.decision })
                      }
                    >
                      采纳此候选
                    </button>
                    <button
                      onClick={() =>
                        stage({ action: 'REJECT', candidate: r.decision })
                      }
                    >
                      否决此候选
                    </button>
                  </>
                )}
              </article>
            ) : (
              <p key={r.decision}>
                {captions[d.action]} · v{d.expected.version} → v
                {r.result.version} {d.source && '来自 v' + d.source.version}
                {d.connection &&
                  ' · 图文 v' +
                    d.connection.article.version +
                    ' 段落 ' +
                    (d.connection.paragraph + 1) +
                    ' → ' +
                    d.connection.card +
                    ' · ' +
                    (d.connection.resolution === 'REPLACE'
                      ? '替换'
                      : '保留并追加')}
              </p>
            )
          })}
          {head.image && (
            <section>
              <h4>插图影响 · {head.image.artifactId}</h4>
              <p>
                全文共用图注 · v{head.image.labelVersion}{' '}
                {head.labels.join('、')} → v{view.latestLabels}{' '}
                {view.availableLabels.join('、')}。不改变正文和已有下载。
              </p>
              {head.image.labelVersion < view.latestLabels && (
                <button
                  onClick={() =>
                    stage({ action: 'LABELS', labels: view.latestLabels })
                  }
                >
                  仅更新图文标签
                </button>
              )}
            </section>
          )}
          {upstream && (
            <section>
              <h4>
                已确认的引用 ·{' '}
                {trace ? '剪辑 ' + trace.revisionId : '未取得剪辑证据'}
              </h4>
              {head.shots.map((shot) => {
                const effective = origin(view, head.pin, shot.card)
                const link =
                  effective ??
                  view.decisions
                    .slice()
                    .reverse()
                    .find((r) => r.intent.connection?.card === shot.card)
                const edge = link?.intent.connection
                const before =
                  edge &&
                  editions.find(
                    (x) =>
                      x.pin.assetId === edge.article.assetId &&
                      x.pin.version === edge.article.version &&
                      x.pin.contentDigest === edge.article.contentDigest,
                  )
                const uses = trace?.pictures.filter(
                  (x) =>
                    x.adoption?.board.boardId === target.id &&
                    x.adoption.occurrenceId === shot.card,
                )
                return (
                  <article key={shot.card}>
                    <strong>
                      {shot.shot ?? '未分配镜头'} · 当前备注「{shot.notes}」
                    </strong>
                    {edge && before ? (
                      <p>
                        {effective
                          ? '有效引用'
                          : '历史引用，当前关系无法证明，请重新关联'}{' '}
                        · 分镜 v{link?.result.version} 取自图文 v
                        {before.pin.version} 段落 {edge.paragraph + 1}「
                        {before.paragraphs[edge.paragraph]}」。同位置当前值「
                        {upstream.paragraphs[edge.paragraph] ?? '已删除'}
                        」。段落可能重排，请核对后重新选择。
                      </p>
                    ) : (
                      <p>同一简报，尚无已核实的段落引用。</p>
                    )}
                    {uses?.map((x) => (
                      <p key={x.clipId}>
                        {x.adoption?.board.version === head.pin.version &&
                        x.adoption.board.contentDigest ===
                          head.pin.contentDigest
                          ? '当前分镜'
                          : '历史固定版本'}{' '}
                        · 片段 {x.trackId} / {x.clipId} · {x.membership} ·{' '}
                        {x.lineage} · 采用分镜 v{x.adoption?.board.version}
                        ，位置 {x.placement.start} 至 {x.placement.end}。
                        {placementSource(view, editions, x)} ·{' '}
                        {x.impact?.changes.join('、')}
                      </p>
                    ))}
                  </article>
                )
              })}
              {workspace && (
                <a
                  href={storyboardPath(
                    workspaceId.parse(workspace),
                    projectId.parse(project),
                    head.pin,
                    note?.shot ?? head.shots.find((s) => s.shot)?.shot ?? '',
                  )}
                >
                  打开分镜 v{head.pin.version}，选择剪辑位置并审阅提案
                </a>
              )}
              <h4>同一简报 · 引用图文 v{upstream.pin.version}</h4>
              <p>
                选择上方镜头卡片。只更新所选卡片备注，剪辑和已导出影片保持原版本。
              </p>
              <label>
                引用段落
                <select
                  value={paragraph}
                  onChange={(e) => {
                    setParagraph(Number(e.target.value))
                    resolve('')
                  }}
                >
                  {upstream.paragraphs.map((p, i) => (
                    <option key={i} value={i}>
                      {i + 1} · {p.slice(0, 42)}
                    </option>
                  ))}
                </select>
              </label>
              {note && (
                <>
                  <p>
                    当前备注「{note.notes}」 · 来稿「
                    {upstream.paragraphs[paragraph]}」
                  </p>
                  <select
                    aria-label="处理手工差异"
                    value={resolution}
                    onChange={(e) =>
                      resolve(e.target.value as typeof resolution)
                    }
                  >
                    <option value="">明确选择处理方式</option>
                    <option value="KEEP_AND_APPEND">保留并追加</option>
                    <option value="REPLACE">替换备注</option>
                  </select>
                  <button
                    disabled={!resolution || !upstream.paragraphs[paragraph]}
                    onClick={() =>
                      resolution &&
                      stage({
                        action: 'CONNECT',
                        connection: {
                          article: upstream.pin,
                          paragraph,
                          card: note.card,
                          resolution,
                        },
                      })
                    }
                  >
                    更新选中镜头
                  </button>
                </>
              )}
            </section>
          )}
          {!pending && confirm && preview && (
            <aside>
              <p>
                确认{captions[confirm.action]} · 目标 v
                {confirm.expected.version}{' '}
                {confirm.source && ' · 来源 v' + confirm.source.version}
                {confirm.edit &&
                  ' · ' + confirm.edit.name + ' · ' + confirm.edit.text}
                {confirm.candidate &&
                  ' · ' +
                    view.decisions.find((e) => e.decision === confirm.candidate)
                      ?.intent.edit?.name}
                {confirm.connection &&
                  ' · ' +
                    confirm.connection.card +
                    ' · ' +
                    (confirm.connection.resolution === 'REPLACE'
                      ? '替换'
                      : '保留并追加') +
                    ' · ' +
                    upstream?.paragraphs[confirm.connection.paragraph]}
              </p>
              <p>已核对来源 v{preview.source.version}</p>
              <Changes before={preview.before} after={preview.after} />
              {['ADOPT', 'RESTORE'].includes(confirm.action) && (
                <p>将整版替换并新增版本，请核对全部差异。</p>
              )}
              <button
                onClick={() =>
                  void run(() =>
                    commit({
                      key: operation.parse(crypto.randomUUID()),
                      body: confirm,
                      binding: preview.binding,
                    }),
                  )
                }
              >
                确认{captions[confirm.action]}
              </button>
              <button onClick={() => setConfirm(undefined)}>取消确认</button>
            </aside>
          )}
        </fieldset>
      )}
    </details>
  )
}
