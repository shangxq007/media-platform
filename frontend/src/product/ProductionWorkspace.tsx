import { useEffect, useMemo, useState } from 'react'
import type { z } from 'zod'
import { articleApi, type Pin } from '../api/articles'
import { productionSets, failureStatus } from '../api/creative-revisions'
import { DeliveryAPI } from '../api/delivery'
import { FormalRenderAPI } from '../api/formal-render'
import { Panel } from '../components/design-system'
import type * as wire from '../contracts/revision.generated'
import { useProjectContext } from '../foundation/projectContext'

type Catalog = z.infer<typeof wire.ProductionCatalog>
type Version = Catalog['history'][number]
type Draft = Version['draft']
type Review = z.infer<typeof wire.ProductionReview>
type Command = z.infer<typeof wire.ProductionCommand>
type Scope = { tenant: string; project: string }
const identity = (pin: Pin) => pin.assetId + ':' + pin.version
const filmId = (item: Draft['film'][number]) => item.revisionId
const boardId = (item: Draft['board'][number]) => item.boardId + ':' + item.version

function Choice<T>({
  label,
  values,
  selected,
  change,
  id,
  display,
}: {
  label: string
  values: T[]
  selected?: T
  change: (items: T[]) => void
  id: (item: T) => string
  display: (item: T) => string
}) {
  return (
    <label>
      {label}{' '}
      <select
        style={{ maxWidth: '100%' }}
        value={selected ? id(selected) : ''}
        onChange={(event) => change(values.filter((item) => id(item) === event.target.value))}
      >
        <option value="">未关联 · 保留原作</option>
        {values.map((item) => (
          <option key={id(item)} value={id(item)}>
            {display(item)}
          </option>
        ))}
      </select>
    </label>
  )
}

function Inputs({ review }: { review: Review }) {
  const groups = new Map<string, string[]>()
  for (const row of review.inputs) {
    const key = row.source + ' · ' + row.digest
    groups.set(key, [...(groups.get(key) ?? []), row.field + ' · ' + row.detail])
  }
  return (
    <section>
      <h3>核对引用</h3>
      <p>当前版本 · {review.heads.join(' / ')}</p>
      <p>只更新所选版本。共享素材不会自动替换，分镜改动请在编辑器中逐次采纳。</p>
      {[...groups].map(([source, uses]) => (
        <details open={uses.length > 1} key={source}>
          <summary>{uses.join(' / ')}</summary>
          <code>{source}</code>
        </details>
      ))}
    </section>
  )
}

export function ProductionWorkspace() {
  const scope = useProjectContext()
  if (scope.status !== 'RESOLVED' || !scope.tenantId) return <p>等待项目授权</p>
  return (
    <Collection
      key={JSON.stringify([scope.tenantId, scope.projectId])}
      tenant={scope.tenantId}
      project={scope.projectId}
    />
  )
}

function Collection({ tenant, project }: Scope) {
  const api = useMemo(() => productionSets(tenant, project), [tenant, project])
  const storage = JSON.stringify(['production', tenant, project])
  const [catalog, setCatalog] = useState<Catalog>()
  const [id, setId] = useState<string>('')
  const [draft, setDraft] = useState<Draft>()
  const [preview, setPreview] = useState<{ command: Command; result: Review }>()
  const [message, setMessage] = useState('')
  const [busy, setBusy] = useState(false)
  const [pending, setPending] = useState(sessionStorage.getItem(storage) ?? '')
  const [selected, setSelected] = useState<Version>()
  const [dirty, setDirty] = useState(false)
  const head = catalog?.history.find((item) => item.pin.assetId === id)
  function select(item?: Version) {
    setId(item?.pin.assetId ?? crypto.randomUUID())
    setSelected(item)
    setDraft(item?.draft)
    setPreview(undefined)
    setDirty(false)
    setMessage('')
  }
  function denied(error: unknown) {
    if (![401, 403].includes(failureStatus(error))) return false
    setCatalog(undefined)
    select()
    setMessage('无权使用该项目的创作集合。')
    return true
  }
  useEffect(() => {
    let active = true
    api
      .catalog()
      .then((data) => {
        if (!active) return
        setCatalog(data)
        select(data.history.find((item) => item.pin.assetId === location.hash.slice(1)) ?? data.history[0])
      })
      .catch(() => {
        if (active) setMessage('无法读取创作集合，请核对项目编辑权限并刷新。')
      })
    return () => {
      active = false
    }
  }, [api])
  useEffect(() => {
    if (!dirty) return
    function warn(event: BeforeUnloadEvent) {
      event.preventDefault()
      event.returnValue = true
    }
    window.addEventListener('beforeunload', warn)
    return () => window.removeEventListener('beforeunload', warn)
  }, [dirty])
  async function run(action: () => Promise<void>) {
    setBusy(true)
    setMessage('')
    try {
      await action()
    } catch (error) {
      if (denied(error)) return
      if (failureStatus(error) === 409) {
        setPreview(undefined)
        setMessage('版本已变化，保留草稿。请重新核对并明确确认。')
        try {
          setCatalog(await api.catalog())
        } catch (e) {
          denied(e)
        }
      } else setMessage('请求未完成，请检查网络和输入。待核对操作请先查回执。')
    } finally {
      setBusy(false)
    }
  }
  async function saved(pin: Pin) {
    const data = await api.catalog()
    const version = data.history.find(
      (v) => identity(v.pin) === identity(pin) && v.pin.contentDigest === pin.contentDigest,
    )
    if (!version) throw new Error('Missing version')
    sessionStorage.removeItem(storage)
    setPending('')
    setCatalog(data)
    select(version)
    location.hash = pin.assetId
    setMessage('已确认保存 · v' + pin.version)
  }
  async function confirm() {
    if (!preview) return
    const { command, result } = preview
    sessionStorage.setItem(storage, command.operation)
    setPending(command.operation)
    try {
      await saved(await api.confirm({ command, review: result.review }))
    } catch (error) {
      if ([400, 409].includes(failureStatus(error))) {
        sessionStorage.removeItem(storage)
        setPending('')
      }
      throw error
    }
  }
  async function closePending() {
    if (!(await api.close(pending))) {
      await saved(await api.receipt(pending))
      return
    }
    sessionStorage.removeItem(storage)
    setPending('')
    setPreview(undefined)
    setMessage('上次操作已结束，未保存。')
  }
  async function recover() {
    let pin: Pin
    try {
      pin = await api.receipt(pending)
    } catch (error) {
      if (failureStatus(error) !== 404) throw error
      if (preview?.command.operation === pending) {
        await confirm()
        return
      }
      setMessage('尚无回执。请稍后再次核对，原操作可能仍在处理。')
      return
    }
    await saved(pin)
  }
  const change = (patch: Partial<Draft>) => {
    if (!draft) return
    setDraft({ ...draft, approval: '', ...patch })
    setPreview(undefined)
    setSelected(undefined)
    setDirty(true)
    setMessage('')
  }
  const article = draft?.article[0],
    board = draft?.board[0],
    film = draft?.film[0]
  return (
    <Panel title="创作集合">
      <div style={{ overflowWrap: 'anywhere', display: 'grid', gap: 12, maxWidth: 960 }}>
        <nav>
          <a href="workflow">简报与模板</a> · <a href="edit?work=article">图文编辑</a> ·{' '}
          <a href="storyboard">分镜编辑</a> · <a href="edit">时间线编辑</a>
        </nav>
        <p role="status">{busy ? '处理中…' : message}</p>
        {catalog && pending && (
          <button disabled={busy} onClick={() => void run(recover)}>
            核对待定操作 · 无回执时仅重试原请求
          </button>
        )}
        {catalog && pending && (
          <button disabled={busy} onClick={() => void run(closePending)}>
            核对并结束未送达操作
          </button>
        )}
        {catalog && (
          <fieldset disabled={busy || !!pending} style={{ display: 'grid', gap: 12, minWidth: 0 }}>
            <legend>选择作品和版本</legend>
            <select
              aria-label="集合历史"
              value={selected ? identity(selected.pin) : ''}
              onChange={(e) => {
                if (!dirty || window.confirm('放弃未保存的选择？'))
                  select(catalog.history.find((v) => identity(v.pin) === e.target.value))
              }}
            >
              <option value="">{dirty ? '正在编辑草稿' : '新建集合'}</option>
              {catalog.history.map((v) => (
                <option value={identity(v.pin)} key={identity(v.pin)}>
                  {v.draft.title} · v{v.pin.version} · {v.draft.approval || '草稿'}
                </option>
              ))}
            </select>
            {!catalog.briefs.length && <p>请先在简报与模板中启动一份简报。</p>}
            <label>
              关联简报{' '}
              <select
                value={draft ? identity(draft.brief) : ''}
                onChange={(e) => {
                  const entry = catalog.briefs.find((item) => identity(item.pin) === e.target.value)
                  if (!entry) return
                  if (draft) change({ brief: entry.pin })
                  else {
                    setDraft({
                      title: entry.title,
                      endMillis: 3000,
                      brief: entry.pin,
                      approval: '',
                      article: [],
                      board: [],
                      film: [],
                    })
                    setDirty(true)
                  }
                }}
              >
                <option disabled value="">
                  请选择
                </option>
                {catalog.briefs.map((b) => (
                  <option key={identity(b.pin)} value={identity(b.pin)}>
                    {b.title} · {identity(b.pin)}
                  </option>
                ))}
              </select>
            </label>
            {draft && (
              <>
                <label>
                  集合名称{' '}
                  <input
                    maxLength={120}
                    value={draft.title}
                    onChange={(e) => change({ title: e.target.value })}
                  />
                </label>
                <Choice
                  label="图文版本"
                  values={catalog.articles.map((e) => e.pin)}
                  selected={article}
                  id={identity}
                  display={(pin) =>
                    catalog.articles.find((a) => a.pin === pin)?.title + ' · ' + identity(pin)
                  }
                  change={(article) => change({ article })}
                />
                {article && (
                  <a href={'edit?work=article#article=' + article.assetId + '&version=' + article.version}>
                    查看所选图文
                  </a>
                )}
                <Choice
                  label="分镜版本"
                  values={catalog.boards}
                  selected={board}
                  id={boardId}
                  display={boardId}
                  change={(board) => change({ board })}
                />
                {board && (
                  <a href={'storyboard#board=' + board.boardId + '&version=' + board.version}>查看所选分镜</a>
                )}
                <Choice
                  label="时间线修订"
                  values={catalog.films}
                  selected={film}
                  id={filmId}
                  display={filmId}
                  change={(film) => change({ film })}
                />
                {film && <a href={'edit#revision=' + encodeURIComponent(film.revisionId)}>查看所选时间线</a>}
                <label>
                  视频终点（毫秒，320×240，24 fps）
                  <input
                    type="number"
                    min={1}
                    max={2147483647}
                    value={draft.endMillis}
                    onChange={(e) => change({ endMillis: Number(e.target.value) })}
                  />
                </label>
                <label>
                  交付集名称（留空保存草稿）{' '}
                  <input
                    maxLength={100}
                    value={draft.approval}
                    onChange={(e) => change({ approval: e.target.value })}
                  />
                </label>
                {selected && <button onClick={() => change({})}>恢复选择为新草稿</button>}
                <button
                  disabled={
                    !Number.isSafeInteger(draft.endMillis) ||
                    draft.endMillis < 1 ||
                    draft.endMillis > 2147483647 ||
                    !draft.title.trim() ||
                    (!!draft.approval && (!article || !film || !draft.approval.trim()))
                  }
                  onClick={() =>
                    void run(async () => {
                      setPreview(undefined)
                      const command = {
                        id,
                        expected: head?.pin.version ?? 0,
                        operation: crypto.randomUUID(),
                        draft,
                      }
                      setPreview({ command, result: await api.preview(command) })
                    })
                  }
                >
                  核对选择
                </button>
                {preview && (
                  <>
                    <Inputs review={preview.result} />
                    <p>
                      集合当前 v{preview.command.expected} → v{preview.command.expected + 1}
                    </p>
                    {head && (
                      <details>
                        <summary>比较上一次选择</summary>
                        <pre style={{ whiteSpace: 'pre-wrap' }}>{JSON.stringify(head.draft, null, 2)}</pre>
                      </details>
                    )}
                    {dirty && (
                      <button onClick={() => void run(confirm)}>
                        {draft.approval ? '批准并冻结交付集' : '确认保存草稿'}
                      </button>
                    )}
                  </>
                )}
              </>
            )}
          </fieldset>
        )}
        {selected?.draft.approval && !pending && (
          <Exports key={identity(selected.pin)} tenant={tenant} project={project} version={selected} />
        )}
      </div>
    </Panel>
  )
}

function download(blob: Blob, name: string) {
  const link = document.createElement('a')
  link.href = URL.createObjectURL(blob)
  link.download = name
  link.click()
  setTimeout(() => URL.revokeObjectURL(link.href), 1000)
}
type FileRecord = { artifact: string; bytes: number; sha256: string; delivery: string }
function Exports({ tenant, project, version }: Scope & { version: Version }) {
  const [files, setFiles] = useState<Partial<Record<'html' | 'mp4', FileRecord>>>({})
  const [busy, setBusy] = useState(false)
  const [status, setStatus] = useState('')
  const endMillis = version.draft.endMillis
  const scope = JSON.stringify([tenant, project, version.pin])
  function key(item: string) {
    const name = scope + item
    const value = sessionStorage.getItem(name) ?? crypto.randomUUID()
    sessionStorage.setItem(name, value)
    return value
  }
  async function write(
    type: 'html' | 'mp4',
    blob: Blob,
    artifact: string,
    delivery: string,
    expected?: string,
  ) {
    const bytes = await blob.arrayBuffer()
    const sha256 = Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', bytes)), (n) =>
      n.toString(16).padStart(2, '0'),
    ).join('')
    if (!blob.size || (expected && sha256 !== expected)) throw new Error('Invalid delivery')
    setFiles((old) => ({ ...old, [type]: { artifact, delivery, bytes: blob.size, sha256 } }))
    download(blob, identity(version.pin) + '.' + type)
    setStatus(type + ' 已下载')
  }
  async function exportFile(type: 'html' | 'mp4') {
    setBusy(true)
    setStatus('正在准备 ' + type)
    try {
      const current = await productionSets(tenant, project).catalog()
      if (
        !current.history.some(
          (v) =>
            identity(v.pin) === identity(version.pin) && v.pin.contentDigest === version.pin.contentDigest,
        )
      )
        throw new Error()
      if (type === 'html') {
        const api = articleApi(tenant, project),
          operation = key('html')
        const { delivery, revision } = await api.export(operation, version.draft.article[0])
        if (
          !delivery ||
          identity(revision) !== identity(version.draft.article[0]) ||
          revision.contentDigest !== version.draft.article[0].contentDigest
        )
          throw new Error()
        await write(type, await api.download(operation), delivery.artifactId, operation, delivery.digest)
        return
      }
      const film = version.draft.film[0]
      const intent = {
        revisionId: film.revisionId,
        extent: {
          startMillis: 0,
          endMillis,
          frameRateNumerator: 24,
          frameRateDenominator: 1,
          width: 320,
          height: 240,
        },
        outputFormat: 'MP4' as const,
        profile: 'default',
      }
      const admission = await FormalRenderAPI.feasibility(
        project,
        film.revisionId,
        film.digest,
        intent.extent,
        intent.profile,
      )
      if (!admission.feasible) {
        setStatus(admission.detail ?? admission.reason)
        return
      }
      const operation = JSON.stringify(intent)
      const jobKey = scope + 'renderJob'
      const renderJobId =
        sessionStorage.getItem(jobKey) ?? (await FormalRenderAPI.submit(intent, key(operation))).renderJobId
      sessionStorage.setItem(jobKey, renderJobId)
      const job = await FormalRenderAPI.lifecycle(tenant, project, renderJobId)
      if (job.timelineRevisionId !== film.revisionId) throw new Error()
      if (job.status !== 'COMPLETED' || !job.finalArtifactId) {
        if (['FAILED', 'CANCELLED', 'REJECTED'].includes(job.status)) {
          sessionStorage.removeItem(scope + operation)
          sessionStorage.removeItem(jobKey)
        }
        setStatus('视频任务 ' + renderJobId + ' · ' + job.status + ' · 再次点击查询或重试')
        return
      }
      const delivery = await DeliveryAPI.create(
        project,
        { sourceRenderJobId: renderJobId, artifactId: job.finalArtifactId },
        key(renderJobId),
      )
      if (delivery.artifactId !== job.finalArtifactId || delivery.timelineRevisionId !== film.revisionId)
        throw new Error()
      await write(
        type,
        await DeliveryAPI.download(project, delivery.deliveryId),
        delivery.artifactId,
        delivery.deliveryId,
      )
    } catch {
      setStatus(type + ' 未完成，请单独重试。')
    } finally {
      setBusy(false)
    }
  }
  return (
    <fieldset disabled={busy}>
      <legend>已批准 · {version.draft.approval}</legend>
      <button onClick={() => void exportFile('html')}>下载 HTML</button>
      <span>320×240 · 24 fps · {endMillis} ms</span>
      <button
        disabled={!Number.isSafeInteger(endMillis) || endMillis < 1}
        onClick={() => void exportFile('mp4')}
      >
        下载 MP4
      </button>
      <p role="status">{status}</p>
      <button
        disabled={!files.html && !files.mp4}
        onClick={() =>
          download(
            new Blob(
              [
                JSON.stringify(
                  { project, version, endMillis, files, complete: !!files.html && !!files.mp4 },
                  null,
                  2,
                ),
              ],
              { type: 'application/json' },
            ),
            'manifest.json',
          )
        }
      >
        下载本次清单
      </button>
    </fieldset>
  )
}
