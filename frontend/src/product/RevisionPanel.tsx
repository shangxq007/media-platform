import { selector } from '../contracts/revision.generated'
import { FormalRenderAPI } from '../api/formal-render'
import { storyboardLibrary, type Trace } from '../api/storyboards'
import { useRef, useState } from 'react'
import { articleApi } from '../api/articles'
import {
  creativeRevisions,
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
type Plan = Pick<
  Decision,
  'action' | 'source' | 'edit' | 'candidate' | 'connection' | 'labels'
>
function Changes({
  head,
  other,
  edit,
}: {
  head: RevisionPoint
  other: RevisionPoint
  edit?: Decision['edit']
}) {
  const rows: [string, string, string][] = [['标题', head.title, other.title]]
  if (head.image && other.image) {
    rows.push([
      '插图与标签',
      head.image.artifactId +
        ' v' +
        head.image.labelVersion +
        ' ' +
        head.labels.join('、'),
      other.image.artifactId +
        ' v' +
        other.image.labelVersion +
        ' ' +
        other.labels.join('、'),
    ])
    for (
      let i = 0;
      i < Math.max(head.paragraphs.length, other.paragraphs.length);
      i++
    )
      rows.push([
        '段落 ' + (i + 1),
        head.paragraphs[i] ?? '',
        edit?.paragraph === i ? edit.text : (other.paragraphs[i] ?? ''),
      ])
  } else {
    const line = (
      point: RevisionPoint,
      key: string,
      patch?: Decision['edit'],
    ) => {
      const n = point.shots.findIndex((x) => x.card === key),
        shot = point.shots[n]
      return shot
        ? [
            n + 1,
            shot.shot,
            shot.action,
            patch?.card === key ? patch.text : shot.notes,
            ...shot.takes,
          ].join(' · ')
        : ''
    }
    for (const key of new Set(
      [...head.shots, ...other.shots].map((x) => x.card),
    ))
      rows.push([
        '镜头 ' + key.slice(0, 8),
        line(head, key),
        line(other, key, edit),
      ])
  }
  const changed = rows.filter(([, a, b]) => a !== b)
  return changed.length ? (
    <table>
      <thead>
        <tr>
          <th>差异</th>
          <th>当前</th>
          <th>所选结果</th>
        </tr>
      </thead>
      <tbody>
        {changed.map(([field, a, b]) => (
          <tr key={field}>
            <th>{field}</th>
            <td>{a || '—'}</td>
            <td>{b || '—'}</td>
          </tr>
        ))}
      </tbody>
    </table>
  ) : (
    <p>所列字段一致。完整版本以摘要为准。</p>
  )
}
export function RevisionPanel(props: Props) {
  return (
    <Desk
      key={JSON.stringify([
        props.tenant,
        props.project,
        props.target.domain,
        props.target.id,
      ])}
      {...props}
    />
  )
}
function Desk({ tenant, project, target, article, disabled, onSave }: Props) {
  const api = creativeRevisions(tenant, project)
  const [view, setView] = useState<RevisionView>(),
    [editions, setEditions] = useState<RevisionPoint[]>([]),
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
    [pending, setPending] = useState<{ key: string; body?: Decision }>()
  const [confirm, setConfirm] = useState<Decision>()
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
    } catch {
      say('未能确认，请重新读取。已保留草稿。')
    } finally {
      working.current = false
      setBusy(false)
    }
  }
  async function read(n = selected) {
    const data = await api.read(selector.parse(target), n)
    const linked = article
      ? (await api.read(selector.parse({ domain: 'ARTICLE', id: article })))
          .history
      : undefined
    setEditions(linked ?? [])
    setTrace(undefined)
    if (linked) {
      try {
        const cut = await FormalRenderAPI.head(project)
        const uses = await storyboardLibrary(tenant, project).trace(
          cut.revisionId,
        )
        if (uses.projectId === project && uses.revisionId === cut.revisionId)
          setTrace(uses)
      } catch {
        /* An article connection never requires a Timeline. */
      }
    }
    setView(data)
    select(n)
    setConfirm(undefined)
    resolve('')
    const key = sessionStorage.getItem(keyFor(data))
    if (key) setPending((old) => (old?.key === key ? old : { key }))
  }
  function stage(plan: Plan) {
    if (head && view)
      setConfirm({
        ...plan,
        expected: head.pin,
        sequence: view.decisions.length,
        domain: target.domain,
      })
  }
  async function commit(job: { key: string; body?: Decision }) {
    if (!view) return
    const storage = keyFor(view)
    sessionStorage.setItem(storage, job.key)
    setPending(job)
    try {
      const result = job.body
        ? await api.send(job.key, job.body)
        : await api.lookup(job.key)
      if (
        result.result.assetId !== target.id ||
        result.intent.domain !== target.domain
      )
        throw Error()
      sessionStorage.removeItem(storage)
      setPending(undefined)
      setConfirm(undefined)
      if (result.intent.action === 'PROPOSE') {
        setName('')
        setText('')
      }
      say(
        '原始回执 · ' +
          captions[result.intent.action] +
          ' · v' +
          result.result.version +
          ' · ' +
          result.decision,
      )
      onSave?.()
      await read()
    } catch (error) {
      const code = (error as { response?: { status: number } }).response?.status
      if (
        code === 409 ||
        code === 400 ||
        code === 403 ||
        (!job.body && code === 404)
      ) {
        sessionStorage.removeItem(storage)
        setPending(undefined)
        setConfirm(undefined)
        if (code === 409) await read()
        say(
          code === 409
            ? '版本或决定已变化，草稿已保留。请重新比较并确认。'
            : code === 404
              ? '暂未找到已提交回执，请核对历史。'
              : '操作被拒绝，请检查权限和选择。',
        )
      } else say('结果未知，请重试原请求。')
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
      {notice && <p role="status">{notice}</p>}
      {pending && (
        <button disabled={busy} onClick={() => void run(() => commit(pending))}>
          {pending.body ? '重试原请求' : '核对原始回执'}
        </button>
      )}
      {head && view && source && (
        <fieldset
          onChange={() => setConfirm(undefined)}
          disabled={busy || !!pending || disabled}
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
          <Changes head={head} other={source} />
          {isArticle && (
            <button onClick={() => void run(() => download(source))}>
              下载所选 HTML
            </button>
          )}
          {selected !== head.pin.version && (
            <button
              onClick={() => stage({ action: 'RESTORE', source: source.pin })}
            >
              恢复所选版本
            </button>
          )}
          <h4>从 v{selected} 建立候选</h4>
          <label>
            候选名称
            <input
              value={name}
              maxLength={80}
              onChange={(e) => setName(e.target.value)}
            />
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
                      {s.shot} · {s.notes.slice(0, 42)}
                    </option>
                  ))}
            </select>
          </label>
          <label>
            候选正文
            <textarea
              value={text}
              maxLength={4000}
              onChange={(e) => setText(e.target.value)}
            />
          </label>
          <button
            disabled={!slot || !name.trim() || !text.trim()}
            onClick={() =>
              stage({
                action: 'PROPOSE',
                source: source.pin,
                edit: {
                  name: name.trim(),
                  text,
                  ...(isArticle ? { paragraph: Number(slot) } : { card: slot }),
                },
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
                <Changes head={head} other={origin} edit={d.edit} />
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
                const link = view.decisions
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
                      {shot.shot} · 当前备注「{shot.notes}」
                    </strong>
                    {edge && before ? (
                      <p>
                        历史引用 · 分镜 v{link?.result.version} 取自图文 v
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
                        片段 {x.trackId} / {x.clipId} · {x.membership} ·{' '}
                        {x.lineage} · 采用分镜 v{x.adoption?.board.version}
                        ，位置 {x.placement.start} 至 {x.placement.end}。
                        {x.impact?.changes.join('、')}
                      </p>
                    ))}
                  </article>
                )
              })}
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
          {confirm && (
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
              {confirm.action === 'ADOPT' && (
                <p>将以候选完整内容新增版本，请核对全部差异。</p>
              )}
              <button
                onClick={() =>
                  void run(() =>
                    commit({ key: crypto.randomUUID(), body: confirm }),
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
