import { platformClient } from '../../foundation/platformClient'
import { composed } from './Composition'
import { useState, useRef, useLayoutEffect } from 'react'
import {
  paths,
  request,
  type Definition,
  type Scope,
  type Snapshot,
} from './graph'
import type { Pin, Recipe } from './Process'
type FilePin = {
  pin: Pin
  manifest: {
    contract: {
      format?: string
      dependencies: { identity: string; version: number; digest: string }[]
    }
    digest: string
  }
}
type Inspection = {
  manifest: FilePin['manifest']
  recipeAvailable: boolean
  missing: string[]
}
type Installed = { instance: Instance; draft: Definition }
type Lookup = {
  instanceId: string
  generation: number
  sourceProject: string
  digest: string
  fontDigest?: string
  turn: number
}
type Instance = {
  sourceProject: string
  instanceId: string
  generation: number
  file: FilePin
  definitionId: string
  font?: { digest: string; family: string }
}
const ref = (f: FilePin) => f.pin.assetId + '/' + f.pin.version
function download(f: FilePin) {
  const url = URL.createObjectURL(
    new Blob([JSON.stringify(f, null, 2)], { type: 'application/json' }),
  )
  const a = document.createElement('a')
  a.href = url
  a.download = 'workflow-' + f.pin.assetId + '-v' + f.pin.version + '.json'
  a.click()
  window.setTimeout(() => URL.revokeObjectURL(url), 3000)
}
async function binding(file: File) {
  if (file.size > 3000000) throw Error('Choose a font under 3 MB')
  const bytes = await file.arrayBuffer()
  const hash = new Uint8Array(await crypto.subtle.digest('SHA-256', bytes))
  const fontDigest = Array.from(hash, (x) =>
    x.toString(16).padStart(2, '0'),
  ).join('')
  const preview = await new FontFace('PrivateTitle', bytes).load()
  if (preview.status !== 'loaded') throw Error('Incompatible title font')
  const fontBase64 = await new Promise<string>((resolve, reject) => {
    const reader = new FileReader()
    reader.onerror = reject
    reader.onload = () => resolve(String(reader.result).split(',')[1])
    reader.readAsDataURL(file)
  })
  return { fontDigest, fontBase64 }
}
export function Packages({
  scope,
  snapshot,
  opened,
  openingDisabled,
}: {
  scope: Scope
  snapshot?: Snapshot
  opened: (
    d: Definition,
    current: () => boolean,
    verify: (loaded: Definition) => Promise<void>,
  ) => void
  openingDisabled?: boolean
}) {
  const { root, flows } = paths(scope),
    url = flows + '/packages'
  const [sources, setSources] = useState<{ id: string; name: string }[]>([])
  const [available, offer] = useState<FilePin[]>([])
  const [files, setFiles] = useState<FilePin[]>([]),
    [instances, setInstances] = useState<Instance[]>([])
  const [recipes, setRecipes] = useState<Recipe[]>([]),
    [selected, select] = useState(''),
    [dest, to] = useState('')
  const [source, from] = useState(''),
    [manifest, set] = useState(''),
    [font, supply] = useState<File>()
  const [inspection, show] = useState<Inspection>(),
    [instance, upgrade] = useState('')
  const [status, say] = useState(''),
    [busy, lock] = useState(false),
    [local, budget] = useState(false),
    [rights, accept] = useState(false)
  const [receipt, display] = useState<Installed>()
  const action = useRef(0)
  const [pending, remember] = useState<Lookup>()
  const [fileKey, resetFile] = useState(0)
  const epoch = useRef(0)
  useLayoutEffect(
    () => () => {
      epoch.current++
      action.current++
    },
    [url, scope.workspace],
  )
  function resetBinding() {
    epoch.current++
    resetFile(epoch.current)
    supply(undefined)
    accept(false)
    budget(false)
  }
  function resetInspection() {
    resetBinding()
    show(undefined)
    upgrade('')
  }
  async function acknowledge(saved: Installed, recovered: boolean) {
    resetInspection()
    remember(undefined)
    display(saved)
    const message =
      (recovered ? 'Recovered draft ' : 'Installed draft ') +
      saved.draft.definitionId
    try {
      await list()
      return message
    } catch {
      return message + ' · refresh library to see the saved receipt'
    }
  }
  async function readReceipt(
    id: string,
    generation: number,
    expected?: Lookup,
  ) {
    const saved = await request<Installed>(
      url + '/instances/' + id + '/' + generation,
    )
    const x = saved.instance
    if (
      x.instanceId !== id ||
      x.generation !== generation ||
      (expected &&
        (x.file.manifest.digest !== expected.digest ||
          x.sourceProject !== expected.sourceProject ||
          x.font?.digest !== expected.fontDigest))
    )
      throw Error('Conflicting installation. Check instance history.')
    if (
      saved.draft.definitionId !== x.definitionId ||
      saved.draft.projectId !== scope.project
    )
      throw Error('Unexpected draft identity')
    return saved
  }
  async function recover(id: string, generation: number, expected?: Lookup) {
    const saved = await readReceipt(id, generation, expected)
    if (!expected) {
      display(saved)
      return (
        'Recovered draft ' +
        saved.draft.definitionId +
        (pending ? ' · pending lookup kept' : '')
      )
    }
    return acknowledge(saved, true)
  }
  const d = snapshot?.definition
  const typed = composed(d)
  const needsFont =
    inspection?.manifest.contract?.format !== 'private-creative-package.v2'
  const latest = files
    .filter(
      (f) => f.manifest.contract.dependencies[0].identity === d?.definitionId,
    )
    .sort((a, b) => b.pin.version - a.pin.version)[0]
  const recipe = recipes.find((r) => r.recipeId + '/' + r.version === selected)
  const current = instances.filter(
    (x) =>
      !instances.some(
        (v) => v.instanceId === x.instanceId && v.generation > x.generation,
      ),
  )
  const prior = current.find((v) => v.instanceId === instance)
  async function act(f: () => Promise<string>) {
    action.current++
    lock(true)
    try {
      say(await f())
    } catch (e) {
      say(
        (e as Error).message +
          ' · check the file, font, version, project rights and recipe grant.',
      )
    } finally {
      lock(false)
    }
  }
  async function list() {
    const [all, installed, choices] = await Promise.all([
      request<FilePin[]>(url),
      request<Instance[]>(url + '/instances'),
      request<Recipe[]>(root + '/creative-recipes'),
    ])
    if (
      prior &&
      installed.some(
        (x) =>
          x.instanceId === prior.instanceId && x.generation > prior.generation,
      )
    ) {
      resetBinding()
      upgrade('')
    }
    setFiles(all)
    setInstances(installed)
    setRecipes(
      choices.filter((r) => !r.archived && r.ownerProjectId === scope.project),
    )
    return 'Library refreshed'
  }
  const selection = () =>
    '{"sourceProject":' + JSON.stringify(source) + ',"file":' + manifest + '}'
  return (
    <details id="private-library">
      <summary>Portable templates & instances</summary>
      <fieldset disabled={busy}>
        <button
          onClick={() =>
            void act(async () => {
              const home = await platformClient.workspace.getHome(
                scope.workspace,
              )
              setSources(
                home.recentProjects.filter((p) => p.id !== scope.project),
              )
              return 'Choose a recent project to import from, or share your recipe below.'
            })
          }
        >
          Find project templates
        </button>
        {sources.map((p) => (
          <button
            key={p.id}
            disabled={!!pending}
            onClick={() =>
              void act(async () => {
                resetInspection()
                from(p.id)
                to(p.id)
                set('')
                offer([])
                const list = await request<FilePin[]>(
                  paths({ ...scope, project: p.id }).flows + '/packages',
                )
                offer(list)
                return list.length
                  ? 'Inspect a template to bind its dependencies.'
                  : 'No templates here. Publish one in the source project.'
              })
            }
          >
            {p.name}
          </button>
        ))}
        {available.map((file) => (
          <button
            key={ref(file)}
            disabled={!!pending}
            onClick={() =>
              void act(async () => {
                resetInspection()
                set(JSON.stringify(file))
                const check = await request<Inspection>(
                  url + '/inspect',
                  'POST',
                  JSON.stringify({ sourceProject: source, file }),
                )
                show(check)
                return 'Bind local inputs · ' + check.missing.join(', ')
              })
            }
          >
            Inspect template v{file.pin.version} ·{' '}
            {file.pin.assetId.slice(0, 8)}
          </button>
        ))}
        <p role="status" aria-label="Templates">
          {status}
        </p>
        {receipt && (
          <p aria-label="Installation receipt">
            Instance {receipt.instance.instanceId} · generation{' '}
            {receipt.instance.generation} · saved {receipt.draft.definitionId} ·
            v{receipt.draft.versionNumber}
            <button
              disabled={openingDisabled || !!pending}
              onClick={() => {
                const turn = ++action.current
                opened(
                  receipt.draft,
                  () => turn === action.current,
                  async (loaded) => {
                    const { instanceId, generation } = receipt.instance
                    const { draft } = await readReceipt(instanceId, generation)
                    if (
                      draft.definitionId !== receipt.draft.definitionId ||
                      draft.versionNumber !== receipt.draft.versionNumber ||
                      draft.optimisticVersion !== loaded.optimisticVersion
                    )
                      throw Error('Unexpected receipt version')
                  },
                )
              }}
            >
              Open recovered version
            </button>
          </p>
        )}
        <button onClick={() => void act(list)}>Refresh library</button>
        {snapshot?.editableProfile && d?.status === 'PUBLISHED' && (
          <>
            <h3>Reference this published version</h3>
            {!typed && (
              <label>
                Owned animated recipe
                <select
                  value={selected}
                  onChange={(e) => select(e.target.value)}
                >
                  <option value="">Choose an animation</option>
                  {recipes.map((r) => (
                    <option
                      key={r.recipeId + '/' + r.version}
                      value={r.recipeId + '/' + r.version}
                    >
                      {r.name} v{r.version}
                    </option>
                  ))}
                </select>
              </label>
            )}
            <p>
              Private inspection, use and adaptation only. Exports include role
              labels and defaults. Do not include private text.
            </p>
            <button
              disabled={!typed && !recipe}
              onClick={() =>
                void act(async () => {
                  if (!typed && !recipe) return 'Select recipe'
                  const binding =
                    typed || !recipe
                      ? undefined
                      : {
                          recipeId: recipe.recipeId,
                          version: recipe.version,
                          contentDigest: recipe.contentDigest,
                        }
                  const file = await request<FilePin>(url, 'POST', {
                    definitionId: d.definitionId,
                    version: d.versionNumber,
                    recipe: binding,
                    templateId: latest?.pin.assetId ?? crypto.randomUUID(),
                    prior: latest?.pin.version ?? 0,
                  })
                  setFiles([...files, file])
                  return 'Template v' + file.pin.version + ' saved'
                })
              }
            >
              Publish template
            </button>
            {!typed && (
              <>
                <label>
                  Receiving project ID
                  <input value={dest} onChange={(e) => to(e.target.value)} />
                </label>
                <button
                  disabled={!recipe || !dest}
                  onClick={() =>
                    void act(async () => {
                      await request(
                        root +
                          '/creative-recipes/' +
                          encodeURIComponent(recipe!.recipeId) +
                          '/grants/' +
                          encodeURIComponent(dest),
                        'PUT',
                      )
                      return 'Recipe access granted for this project. Execution still requires local permission.'
                    })
                  }
                >
                  Share recipe with project
                </button>
              </>
            )}
          </>
        )}
        {files.map((f) => (
          <div key={ref(f)}>
            <button onClick={() => download(f)}>
              Download template v{f.pin.version}
            </button>{' '}
            {ref(f)} · {f.manifest.digest}
          </div>
        ))}
        {pending && (
          <div>
            <p>
              Check instance {pending.instanceId} · generation{' '}
              {pending.generation} · package {pending.digest} · font{' '}
              {pending.fontDigest}
            </p>
            <button
              onClick={() =>
                void act(() =>
                  recover(pending.instanceId, pending.generation, pending),
                )
              }
            >
              Recover installation
            </button>
            <button
              onClick={() => {
                if (
                  window.confirm(
                    'Check instance history first. A separate copy can create an additional draft.',
                  )
                ) {
                  remember(undefined)
                  resetInspection()
                }
              }}
            >
              Start another copy
            </button>
          </div>
        )}
        <h3>Inspect a private package</h3>
        <label>
          Source project ID
          <input
            value={source}
            onChange={(e) => {
              from(e.target.value)
              resetInspection()
            }}
          />
        </label>
        <label>
          Template file
          <input
            type="file"
            accept=".json"
            onChange={(e) => {
              const f = e.target.files?.[0]
              set('')
              resetInspection()
              const turn = epoch.current
              if (f)
                void act(async () => {
                  if (f.size > 80000) throw Error('Template file too large')
                  const raw = await f.text()
                  if (turn !== epoch.current) return 'Selection changed'
                  JSON.parse(raw)
                  set(raw)
                  return 'File loaded locally'
                })
            }}
          />
        </label>
        <button
          disabled={!manifest || !source}
          onClick={() =>
            void act(async () => {
              const checked = await request<Inspection>(
                url + '/inspect',
                'POST',
                selection(),
              )
              show(checked)
              await list()
              return 'Missing · ' + checked.missing.join(', ')
            })
          }
        >
          Inspect dependencies
        </button>
        {inspection && (
          <>
            <details>
              <summary>Template dependencies</summary>
              <pre>{JSON.stringify(inspection.manifest, null, 2)}</pre>
            </details>
            <label>
              Upgrade selection
              <select
                value={instance}
                onChange={(e) => {
                  resetBinding()
                  upgrade(e.target.value)
                }}
              >
                <option value="">New independent instance</option>
                {current.map((x) => (
                  <option key={x.instanceId} value={x.instanceId}>
                    {x.instanceId} · v{x.file.pin.version}
                  </option>
                ))}
              </select>
            </label>
            {prior && (
              <p>
                Only {prior.instanceId} · {prior.file.manifest.digest} →{' '}
                {inspection.manifest.digest}. The old draft and receipts remain
                available.
              </p>
            )}
            {needsFont && (
              <>
                <label>
                  Local replacement title font
                  <input
                    type="file"
                    key={fileKey}
                    accept=".ttf,.otf"
                    onChange={(e) => {
                      if (font) {
                        accept(false)
                        budget(false)
                      }
                      supply(e.target.files?.[0])
                    }}
                  />
                </label>
                <p>
                  Font checked locally and on the project server for Basic Latin
                  titles. Only its fingerprint and coverage are stored. No text
                  rendering.
                </p>
              </>
            )}
            <label>
              <input
                type="checkbox"
                checked={rights}
                onChange={(e) => accept(e.target.checked)}
              />{' '}
              {needsFont
                ? 'I have font rights and accept private use'
                : 'I accept private use'}
            </label>
            <label>
              <input
                type="checkbox"
                checked={local}
                onChange={(e) => budget(e.target.checked)}
              />{' '}
              Local only, no external calls or charges
            </label>
            <button
              disabled={
                (needsFont && !font) ||
                !rights ||
                !local ||
                !inspection.recipeAvailable ||
                Boolean(pending && pending.turn !== fileKey) ||
                Boolean(instance && !prior)
              }
              onClick={() =>
                void act(async () => {
                  if (needsFont && !font) return 'Font required'
                  const turn = epoch.current
                  const bytes =
                    needsFont && font
                      ? await binding(font)
                      : { fontDigest: undefined }
                  if (turn !== epoch.current) return 'Selection changed'
                  const lookup = pending ?? {
                    instanceId: prior?.instanceId ?? crypto.randomUUID(),
                    generation: (prior?.generation ?? 0) + 1,
                    sourceProject: source,
                    digest: inspection.manifest.digest,
                    fontDigest: bytes.fontDigest,
                    turn: fileKey,
                  }
                  if (
                    lookup.fontDigest !== bytes.fontDigest ||
                    lookup.digest !== inspection.manifest.digest ||
                    lookup.sourceProject !== source ||
                    (instance && lookup.instanceId !== instance) ||
                    lookup.generation !== (prior?.generation ?? 0) + 1 ||
                    lookup.turn !== fileKey
                  )
                    return 'Recover the previous installation first'
                  remember(lookup)
                  const install = {
                    instanceId: lookup.instanceId,
                    prior: lookup.generation - 1,
                    ...bytes,
                    localOnly: local,
                    acceptPrivateUse: rights,
                  }
                  const saved = await request<Installed>(
                    url + '/install',
                    'POST',
                    '{"selection":' +
                      selection() +
                      ',' +
                      JSON.stringify(install).slice(1),
                  )
                  if (turn !== epoch.current) return 'Check instance history'
                  return acknowledge(saved, false)
                })
              }
            >
              {pending ? 'Retry same installation' : 'Install private draft'}
            </button>
          </>
        )}
        <h3>Instance history</h3>
        {instances.map((x) => (
          <p key={x.instanceId + '/' + x.generation}>
            Instance {x.instanceId} · generation {x.generation} · template{' '}
            {ref(x.file)} → definition {x.definitionId} ·{' '}
            {x.font
              ? x.font.family + ' / ' + x.font.digest
              : 'Project inputs at run time'}
            <button
              onClick={() =>
                void act(() => recover(x.instanceId, x.generation))
              }
            >
              Read my installation receipt
            </button>
          </p>
        ))}
      </fieldset>
    </details>
  )
}
