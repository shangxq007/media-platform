import { useEffect, useMemo, useState, useRef } from "react";
import type { z } from "zod";
import { articleApi, type Pin } from "../api/articles";
import { productionSets, failureStatus } from "../api/creative-revisions";
import { DeliveryAPI } from "../api/delivery";
import { subscribeOidcSessionRetirement } from "../auth/oidcClient";
import { verifyBytes, checkOutput } from "./productionProof";
import { Panel } from "../components/design-system";
import * as wire from "../contracts/revision.generated";
import { useProjectContext } from "../foundation/projectContext";

type Catalog = z.infer<typeof wire.ProductionCatalog>;
type Version = Catalog["history"][number];
type Draft = Version["draft"];
type Review = z.infer<typeof wire.ProductionReview>;
type Command = z.infer<typeof wire.ProductionCommand>;
type Scope = { tenant: string; project: string };
const identity = (pin: Pin) => pin.assetId + ":" + pin.version;
const filmId = (item: Draft["film"][number]) => item.revisionId;
const boardId = (item: Draft["board"][number]) =>
  item.boardId + ":" + item.version;

function Choice<T>({
  label,
  values,
  selected,
  change,
  id,
  display,
  historical = [],
  historyLabel,
}: {
  historical?: T[];
  historyLabel?: string;
  label: string;
  values: T[];
  selected?: T;
  change: (items: T[]) => void;
  id: (item: T) => string;
  display: (item: T) => string;
}) {
  const outside = selected && !values.some((item) => id(item) === id(selected));
  const known =
    selected && historical.some((item) => id(item) === id(selected));
  return (
    <label>
      {label}{" "}
      <select
        style={{ maxWidth: "100%" }}
        value={selected ? id(selected) : ""}
        onChange={(event) =>
          change(values.filter((item) => id(item) === event.target.value))
        }
      >
        <option value="">未关联 · 保留原作</option>
        {outside && (
          <option value={id(selected)} disabled>
            {known
              ? historyLabel + " · " + display(selected)
              : "已固定 · 当前不可用"}
          </option>
        )}
        {values.map((item) => (
          <option key={id(item)} value={id(item)}>
            {display(item)}
          </option>
        ))}
      </select>
    </label>
  );
}

function Inputs({ review }: { review: Review }) {
  const groups = new Map<string, string[]>();
  for (const row of review.inputs) {
    const key = row.source + " · " + row.digest;
    groups.set(key, [
      ...(groups.get(key) ?? []),
      row.field + " · " + row.detail,
    ]);
  }
  return (
    <section>
      <h3>核对引用</h3>
      <p>当前版本 · {review.heads.join(" / ")}</p>
      <p>
        只更新所选版本。共享素材不会自动替换，分镜改动请在编辑器中逐次采纳。
      </p>
      {[...groups].map(([source, uses]) => (
        <details open={uses.length > 1} key={source}>
          <summary>{uses.join(" / ")}</summary>
          <code>{source}</code>
        </details>
      ))}
    </section>
  );
}

export function ProductionWorkspace() {
  const [session, setSession] = useState(0);
  useEffect(
    () => subscribeOidcSessionRetirement(() => setSession((x) => x + 1)),
    [],
  );
  const scope = useProjectContext();
  if (scope.status !== "RESOLVED" || !scope.tenantId)
    return <p>等待项目授权</p>;
  return (
    <Collection
      key={JSON.stringify([scope.tenantId, scope.projectId, session])}
      tenant={scope.tenantId}
      project={scope.projectId}
    />
  );
}

function Collection({ tenant, project }: Scope) {
  const api = useMemo(() => productionSets(tenant, project), [tenant, project]);
  const storage = JSON.stringify(["production", tenant, project]);
  const [catalog, setCatalog] = useState<Catalog>();
  const [id, setId] = useState<string>("");
  const [draft, setDraft] = useState<Draft>();
  const [preview, setPreview] = useState<{
    command: Command;
    result: Review;
  }>();
  const [message, setMessage] = useState("");
  const [busy, setBusy] = useState(false);
  const [pending, setPending] = useState(sessionStorage.getItem(storage) ?? "");
  const [selected, setSelected] = useState<Version>();
  const [dirty, setDirty] = useState(false);
  const head = catalog?.history.find((item) => item.pin.assetId === id);
  function select(item?: Version) {
    setId(item?.pin.assetId ?? crypto.randomUUID());
    setSelected(item);
    setDraft(item?.draft);
    setPreview(undefined);
    setDirty(false);
    setMessage("");
  }
  function denied(error: unknown) {
    if (![401, 403].includes(failureStatus(error))) return false;
    setCatalog(undefined);
    select();
    setMessage("无权使用该项目的创作集合。");
    return true;
  }
  useEffect(() => {
    let active = true;
    api
      .catalog()
      .then((data) => {
        if (!active) return;
        setCatalog(data);
        select(
          data.history.find(
            (item) => item.pin.assetId === location.hash.slice(1),
          ) ?? data.history[0],
        );
      })
      .catch(() => {
        if (active) setMessage("无法读取创作集合，请核对项目编辑权限并刷新。");
      });
    return () => {
      active = false;
    };
  }, [api]);
  useEffect(() => {
    if (!dirty) return;
    function warn(event: BeforeUnloadEvent) {
      event.preventDefault();
      event.returnValue = true;
    }
    window.addEventListener("beforeunload", warn);
    return () => window.removeEventListener("beforeunload", warn);
  }, [dirty]);
  async function run(action: () => Promise<void>) {
    setBusy(true);
    setMessage("");
    try {
      await action();
    } catch (error) {
      if (denied(error)) return;
      if (failureStatus(error) === 409) {
        setPreview(undefined);
        setMessage("版本已变化，保留草稿。请重新核对并明确确认。");
        try {
          setCatalog(await api.catalog());
        } catch (e) {
          denied(e);
        }
      } else setMessage("请求未完成，请检查网络和输入。待核对操作请先查回执。");
    } finally {
      setBusy(false);
    }
  }
  async function saved(pin: Pin) {
    const data = await api.catalog();
    const version = data.history.find(
      (v) =>
        identity(v.pin) === identity(pin) &&
        v.pin.contentDigest === pin.contentDigest,
    );
    if (!version) throw new Error("Missing version");
    sessionStorage.removeItem(storage);
    setPending("");
    setCatalog(data);
    select(version);
    location.hash = pin.assetId;
    setMessage("已确认保存 · v" + pin.version);
  }
  async function confirm() {
    if (!preview) return;
    const { command, result } = preview;
    sessionStorage.setItem(storage, command.operation);
    setPending(command.operation);
    try {
      await saved(await api.confirm({ command, review: result.review }));
    } catch (error) {
      if ([400, 409].includes(failureStatus(error))) {
        sessionStorage.removeItem(storage);
        setPending("");
      }
      throw error;
    }
  }
  async function closePending() {
    if (!(await api.close(pending))) {
      await saved(await api.receipt(pending));
      return;
    }
    sessionStorage.removeItem(storage);
    setPending("");
    setPreview(undefined);
    setMessage("上次操作已结束，未保存。");
  }
  async function recover() {
    let pin: Pin;
    try {
      pin = await api.receipt(pending);
    } catch (error) {
      if (failureStatus(error) !== 404) throw error;
      if (preview?.command.operation === pending) {
        await confirm();
        return;
      }
      setMessage("尚无回执。请稍后再次核对，原操作可能仍在处理。");
      return;
    }
    await saved(pin);
  }
  const change = (patch: Partial<Draft>) => {
    if (!draft) return;
    setDraft({ ...draft, approval: "", ...patch });
    setPreview(undefined);
    setSelected(undefined);
    setDirty(true);
    setMessage("");
  };
  const article = draft?.article[0],
    board = draft?.board[0],
    film = draft?.film[0];
  return (
    <Panel title="创作集合">
      <div
        style={{
          overflowWrap: "anywhere",
          display: "grid",
          gap: 12,
          maxWidth: 960,
        }}
      >
        <nav>
          <a href="workflow">简报与模板</a> ·{" "}
          <a href="edit?work=article">图文编辑</a> ·{" "}
          <a href="storyboard">分镜编辑</a> · <a href="edit">时间线编辑</a>
        </nav>
        <p role="status">{busy ? "处理中…" : message}</p>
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
          <fieldset
            disabled={busy || !!pending}
            style={{ display: "grid", gap: 12, minWidth: 0 }}
          >
            <legend>选择作品和版本</legend>
            <select
              aria-label="集合历史"
              value={selected ? identity(selected.pin) : ""}
              onChange={(e) => {
                if (!dirty || window.confirm("放弃未保存的选择？"))
                  select(
                    catalog.history.find(
                      (v) => identity(v.pin) === e.target.value,
                    ),
                  );
              }}
            >
              <option value="">{dirty ? "正在编辑草稿" : "新建集合"}</option>
              {catalog.history.map((v) => (
                <option value={identity(v.pin)} key={identity(v.pin)}>
                  {v.draft.title} · v{v.pin.version} ·{" "}
                  {v.draft.approval || "草稿"}
                </option>
              ))}
            </select>
            {!catalog.briefs.length && <p>请先在简报与模板中启动一份简报。</p>}
            <label>
              关联简报{" "}
              <select
                value={draft ? identity(draft.brief) : ""}
                onChange={(e) => {
                  const entry = catalog.briefs.find(
                    (item) => identity(item.pin) === e.target.value,
                  );
                  if (!entry) return;
                  if (draft)
                    change({ brief: wire.BriefSelection.parse(entry.pin) });
                  else {
                    setDraft({
                      title: entry.title,
                      endMillis: 3000,
                      brief: wire.BriefSelection.parse(entry.pin),
                      approval: "",
                      article: [],
                      board: [],
                      film: [],
                    });
                    setDirty(true);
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
                  集合名称{" "}
                  <input
                    maxLength={120}
                    value={draft.title}
                    onChange={(e) => change({ title: e.target.value })}
                  />
                </label>
                <Choice
                  label="图文版本"
                  values={catalog.articles.map((e) =>
                    wire.ArticleSelection.parse(e.pin),
                  )}
                  selected={article}
                  id={(pin) => identity(pin)}
                  display={(pin) =>
                    catalog.articles.find(
                      (a) => identity(a.pin) === identity(pin),
                    )?.title +
                    " · " +
                    identity(pin)
                  }
                  change={(article) => change({ article })}
                />
                {article && (
                  <a
                    href={
                      "edit?work=article#article=" +
                      article.assetId +
                      "&version=" +
                      article.version
                    }
                  >
                    查看所选图文
                  </a>
                )}
                <Choice
                  label="分镜版本"
                  historical={catalog.archived}
                  historyLabel="已归档"
                  values={catalog.boards}
                  selected={board}
                  id={boardId}
                  display={boardId}
                  change={(board) => change({ board })}
                />
                {board && (
                  <a
                    href={
                      "storyboard#board=" +
                      board.boardId +
                      "&version=" +
                      board.version
                    }
                  >
                    查看所选分镜
                  </a>
                )}
                <Choice
                  label="时间线修订"
                  historical={catalog.historical}
                  historyLabel="已固定历史"
                  values={catalog.films}
                  selected={film}
                  id={filmId}
                  display={(f) =>
                    (f.revisionId === catalog.films[0]?.revisionId
                      ? "最新发现 · "
                      : "") + filmId(f)
                  }
                  change={(film) => change({ film })}
                />
                {film && (
                  <a
                    href={
                      "edit#revision=" + encodeURIComponent(film.revisionId)
                    }
                  >
                    查看所选时间线
                  </a>
                )}
                <label>
                  视频终点（毫秒，320×240，24 fps）
                  <input
                    type="number"
                    min={1}
                    max={2147483647}
                    value={draft.endMillis}
                    onChange={(e) =>
                      change({ endMillis: Number(e.target.value) })
                    }
                  />
                </label>
                <label>
                  交付集名称（留空保存草稿）{" "}
                  <input
                    maxLength={100}
                    value={draft.approval}
                    onChange={(e) => change({ approval: e.target.value })}
                  />
                </label>
                {selected && (
                  <button onClick={() => change({})}>恢复选择为新草稿</button>
                )}
                <button
                  disabled={
                    !Number.isSafeInteger(draft.endMillis) ||
                    draft.endMillis < 1 ||
                    draft.endMillis > 2147483647 ||
                    !draft.title.trim() ||
                    (!!draft.approval &&
                      (!article || !film || !draft.approval.trim()))
                  }
                  onClick={() =>
                    void run(async () => {
                      setPreview(undefined);
                      const command = {
                        id,
                        expected: head?.pin.version ?? 0,
                        operation: crypto.randomUUID(),
                        draft,
                      };
                      setPreview({
                        command,
                        result: await api.preview(command),
                      });
                    })
                  }
                >
                  核对选择
                </button>
                {preview && (
                  <>
                    <Inputs review={preview.result} />
                    <p>
                      集合当前 v{preview.command.expected} → v
                      {preview.command.expected + 1}
                    </p>
                    {head && (
                      <details>
                        <summary>比较上一次选择</summary>
                        <pre style={{ whiteSpace: "pre-wrap" }}>
                          {JSON.stringify(head.draft, null, 2)}
                        </pre>
                      </details>
                    )}
                    {dirty && (
                      <button onClick={() => void run(confirm)}>
                        {draft.approval ? "批准并冻结交付集" : "确认保存草稿"}
                      </button>
                    )}
                  </>
                )}
              </>
            )}
          </fieldset>
        )}
        {selected?.draft.approval && !pending && (
          <Exports
            key={identity(selected.pin)}
            tenant={tenant}
            project={project}
            version={selected}
            onDenied={denied}
          />
        )}
      </div>
    </Panel>
  );
}

function download(blob: Blob, name: string) {
  const link = document.createElement("a");
  link.href = URL.createObjectURL(blob);
  link.download = name;
  link.click();
  setTimeout(() => URL.revokeObjectURL(link.href), 1000);
}
type Output = z.infer<typeof wire.ProductionOutput>;
type Slot = Output["slot"];
const slots = ["HTML", "MP4"] as const;
function Exports({
  tenant,
  project,
  version,
  onDenied,
}: Scope & { version: Version; onDenied: (error: unknown) => boolean }) {
  const api = useMemo(() => productionSets(tenant, project), [tenant, project]);
  const active = useRef(0);
  const [results, setResults] = useState<Partial<Record<Slot, Output>>>({});
  const [verified, setVerified] = useState<Partial<Record<Slot, Output>>>({});
  const [errors, setErrors] = useState<Partial<Record<Slot, string>>>({});
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState("");
  const [refresh, setRefresh] = useState(0);
  useEffect(() => {
    const generation = ++active.current;
    setBusy(true);
    setMessage("正在查询已批准的交付记录…");
    Promise.all(
      slots.map(async (slot) => {
        const o = await api.output({
          approval: version.pin,
          slot,
          action: "STATUS",
          observed: "",
        });
        checkOutput(o, tenant, project, version, slot);
        return o;
      }),
    )
      .then(([HTML, MP4]) => {
        if (generation !== active.current) return;
        setResults({ HTML, MP4 });
        setMessage("已读取服务器记录。下载时将重新校验文件。");
      })
      .catch((error) => {
        if (generation !== active.current) return;
        setResults({});
        if (!onDenied(error)) setMessage("交付记录暂不可用，请刷新后再操作。");
      })
      .finally(() => {
        if (generation === active.current) setBusy(false);
      });
    return () => {
      active.current++;
    };
  }, [api, tenant, project, version, refresh, onDenied]);
  async function act(o: Output, retry: boolean) {
    const generation = active.current,
      slot = o.slot;
    setBusy(true);
    setMessage("正在核对 " + slot);
    try {
      const current = await api.output({
        approval: version.pin,
        slot,
        action: o.status === "READY" ? "STATUS" : retry ? "RETRY" : "PREPARE",
        observed: o.operation,
      });
      if (generation !== active.current) return;
      checkOutput(current, tenant, project, version, slot);
      if (!retry && o.operation && current.operation !== o.operation)
        throw Error();
      if (o.status !== "READY") {
        setResults((old) => ({ ...old, [slot]: current }));
        setMessage(
          current.status === "READY"
            ? "文件已就绪，请下载核验。"
            : "已记录请求。请刷新查看进度。",
        );
        return;
      }
      if (JSON.stringify(o) !== JSON.stringify(current)) throw Error();
      if (slot === "MP4") {
        const delivery = await DeliveryAPI.get(project, o.delivery);
        checkOutput(o, tenant, project, version, slot, delivery);
      }
      if (generation !== active.current) return;
      const blob =
        slot === "MP4"
          ? await DeliveryAPI.download(project, o.delivery)
          : await articleApi(tenant, project).download(o.delivery);
      await verifyBytes(o, blob);
      const confirmed = await api.output({
        approval: version.pin,
        slot,
        action: "STATUS",
        observed: o.operation,
      });
      if (generation !== active.current) return;
      if (JSON.stringify(o) !== JSON.stringify(confirmed)) throw Error();
      download(blob, identity(version.pin) + "." + slot.toLowerCase());
      setVerified((old) => ({ ...old, [slot]: o }));
      setErrors((old) => ({ ...old, [slot]: undefined }));
      setMessage(slot + " 已核验，已发起浏览器下载。请在下载目录确认。");
    } catch (error) {
      if (generation !== active.current || onDenied(error)) return;
      const failure = slot + " 请求或核验失败，未发起下载。请刷新核对原记录。";
      setErrors((old) => ({ ...old, [slot]: failure }));
      setMessage(failure);
    } finally {
      if (generation === active.current) setBusy(false);
    }
  }
  function manifest() {
    const files = Object.fromEntries(
      slots.map((slot) => [
        slot.toLowerCase(),
        {
          ...results[slot],
          verified:
            !!verified[slot] &&
            JSON.stringify(verified[slot]) === JSON.stringify(results[slot]),
          downloadInitiated: !!verified[slot],
          lastFailure: errors[slot],
        },
      ]),
    );
    const complete = Object.values(files).every(
      (f) => f.verified && !f.lastFailure,
    );
    download(
      new Blob(
        [JSON.stringify({ project, version, files, complete }, null, 2)],
        { type: "application/json" },
      ),
      "manifest.json",
    );
  }
  return (
    <fieldset disabled={busy}>
      <legend>已批准 · {version.draft.approval}</legend>
      <button onClick={() => setRefresh((n) => n + 1)}>刷新交付状态</button>
      {slots.map((slot) => {
        const o = results[slot];
        if (!o) return null;
        const retry = ["FAILED", "CANCELLED", "REJECTED"].includes(o.status);
        return (
          <p key={slot}>
            {slot} · {o.status} {o.job} {verified[slot] ? " · 本页已核验" : ""}
            {["NEW", "RESERVED", "COMPLETED", "READY"].includes(o.status) ||
            retry ? (
              <button onClick={() => void act(o, retry)}>
                {(retry
                  ? "重试失败的 "
                  : o.status === "READY"
                    ? "下载 "
                    : o.status === "NEW"
                      ? "生成 "
                      : "继续准备 ") + slot}
              </button>
            ) : null}
          </p>
        );
      })}
      <p role="status">{message}</p>
      <button disabled={!results.HTML || !results.MP4} onClick={manifest}>
        下载本次清单
      </button>
      <p>重新生成请另行命名并批准新版本。旧版文件保留。</p>
    </fieldset>
  );
}
