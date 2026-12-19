import { useLayoutEffect, useEffect, useMemo, useState, useRef } from "react";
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

type Current = () => boolean;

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
  // The keyed Collection owns the form even after Updates unmounts.
  // A round trip to the same selection is still a different edit.
  const generation = useRef(0);
  function begin(): Current {
    const ticket = ++generation.current;
    return () => generation.current === ticket;
  }
  function select(item?: Version) {
    generation.current++;
    setBusy(false);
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
  useLayoutEffect(() => {
    const current = begin();
    api
      .catalog()
      .then((data) => {
        if (!current()) return;
        setCatalog(data);
        select(
          data.history.find(
            (item) => item.pin.assetId === location.hash.slice(1),
          ) ?? data.history[0],
        );
      })
      .catch((error) => {
        if (current() && !denied(error))
          setMessage("无法读取创作集合，请核对项目编辑权限并刷新。");
      });
    return () => {
      generation.current++;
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
  async function refresh(current: Current) {
    const data = await api.catalog();
    if (current()) setCatalog(data);
  }
  async function run(action: (current: Current) => Promise<void>) {
    const current = begin();
    setBusy(true);
    setMessage("");
    try {
      await action(current);
    } catch (error) {
      if (!current() || denied(error)) return;
      if (failureStatus(error) === 409) {
        setPreview(undefined);
        setMessage("版本已变化，保留草稿。请重新核对并明确确认。");
        try {
          await refresh(current);
        } catch (e) {
          if (current()) denied(e);
        }
      } else setMessage("请求未完成，请检查网络和输入。待核对操作请先查回执。");
    } finally {
      if (current()) setBusy(false);
    }
  }
  function ownsReceipt(operation: string) {
    const stored = sessionStorage.getItem(storage) ?? "";
    if (stored === operation) return true;
    setPending(stored);
    return false;
  }
  function settle(operation: string) {
    if (!ownsReceipt(operation)) return false;
    sessionStorage.removeItem(storage);
    setPending("");
    return true;
  }
  async function saved(current: Current, pin: Pin, operation?: string) {
    const data = await api.catalog();
    if (!current()) return;
    const version = data.history.find(
      (v) =>
        identity(v.pin) === identity(pin) &&
        v.pin.contentDigest === pin.contentDigest,
    );
    if (!version) throw new Error("Missing version");
    // APPLY has no ordinary confirmation receipt to consume.
    if (operation ? !settle(operation) : !ownsReceipt("")) return;
    setCatalog(data);
    select(version);
    location.hash = pin.assetId;
    setMessage("已确认保存 · v" + pin.version);
  }
  async function apply(review: string) {
    if (!selected || !ownsReceipt("")) return;
    const current = begin();
    setMessage("");
    try {
      const pin = await api.decide({
        base: selected.pin,
        review,
        choice: "APPLY",
      });
      if (current()) await saved(current, pin);
    } catch (error) {
      if (current()) throw error;
    }
  }
  async function confirm(current: Current) {
    if (!preview || !ownsReceipt(pending)) return;
    const { command, result } = preview;
    const operation = command.operation;
    sessionStorage.setItem(storage, operation);
    setPending(operation);
    let pin: Pin;
    try {
      pin = await api.confirm({ command, review: result.review });
    } catch (error) {
      if (!current() || !ownsReceipt(operation)) return;
      if ([400, 409].includes(failureStatus(error))) settle(operation);
      throw error;
    }
    if (current() && ownsReceipt(operation))
      await saved(current, pin, operation);
  }
  async function closePending(current: Current) {
    if (!ownsReceipt(pending)) return;
    const closed = await api.close(pending);
    if (!current() || !ownsReceipt(pending)) return;
    if (!closed) {
      const pin = await api.receipt(pending);
      if (current()) await saved(current, pin, pending);
      return;
    }
    if (!settle(pending)) return;
    setPreview(undefined);
    setMessage("上次操作已结束，未保存。");
  }
  async function recover(current: Current) {
    if (!ownsReceipt(pending)) return;
    let pin: Pin;
    try {
      pin = await api.receipt(pending);
    } catch (error) {
      if (!current() || !ownsReceipt(pending)) return;
      if (failureStatus(error) !== 404) throw error;
      if (preview?.command.operation === pending) {
        await confirm(current);
        return;
      }
      setMessage("尚无回执。请稍后再次核对，原操作可能仍在处理。");
      return;
    }
    if (current()) await saved(current, pin, pending);
  }
  const change = (patch: Partial<Draft>) => {
    if (!draft) return;
    generation.current++;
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
        {catalog &&
          (busy ? (
            <button
              onClick={() => {
                generation.current++;
                setBusy(false);
                setMessage(
                  "已停止等待。写入可能已受理，请先核对回执或刷新集合历史。",
                );
              }}
            >
              停止等待
            </button>
          ) : (
            <button onClick={() => void run(refresh)}>刷新集合历史</button>
          ))}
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
                    generation.current++;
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
                    void run(async (current) => {
                      setPreview(undefined);
                      const command = {
                        id,
                        expected: head?.pin.version ?? 0,
                        operation: crypto.randomUUID(),
                        draft,
                      };
                      const result = await api.preview(command);
                      if (current()) setPreview({ command, result });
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
        {selected && !pending && !busy && (
          <Updates
            key={"updates:" + identity(selected.pin)}
            api={api}
            base={selected.pin}
            apply={apply}
            onDenied={denied}
          />
        )}
        {selected?.draft.approval && !pending && (
          <Exports
            key={"exports:" + identity(selected.pin)}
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
type Evidence = { output: Output; verifiedAt: string };
type Item = {
  result?: Output;
  proof?: Evidence;
  busy?: boolean;
  error?: string;
  note?: string;
};
const same = (a: unknown, b: unknown) =>
  JSON.stringify(a) === JSON.stringify(b);
function Exports({
  tenant,
  project,
  version,
  onDenied,
}: Scope & { version: Version; onDenied: (error: unknown) => boolean }) {
  const api = useMemo(() => productionSets(tenant, project), [tenant, project]);
  const request = useRef({ HTML: 0, MP4: 0, manifest: 0 });
  const [items, setItems] = useState<Record<Slot, Item>>({ HTML: {}, MP4: {} });
  const [checking, setChecking] = useState(false);
  const [message, setMessage] = useState("");
  const invalidate = () => {
    const n = request.current;
    n.HTML++;
    n.MP4++;
    n.manifest++;
  };
  const status = async (slot: Slot) => {
    const o = await api.output({
      approval: version.pin,
      slot,
      action: "STATUS",
      observed: "",
    });
    checkOutput(o, tenant, project, version, slot);
    return o;
  };
  async function refused(error: unknown, current: () => boolean) {
    if (!current()) return true;
    if (failureStatus(error) === 403) {
      // An object can be forbidden even when the project is still available.
      try {
        await api.catalog();
        return !current();
      } catch {
        if (!current()) return true;
      }
    }
    if (onDenied(error)) {
      invalidate();
      return true;
    }
    return false;
  }
  async function load(slot: Slot, previous?: Output) {
    const id = ++request.current[slot];
    const current = () => id === request.current[slot];
    request.current.manifest++;
    setChecking(false);
    setMessage("");
    const update = (value: Item) =>
      setItems((old) => ({ ...old, [slot]: value }));
    const history = items[slot].proof;
    update({ proof: history, busy: true });
    try {
      const retry = previous && terminal(previous);
      const o =
        previous && previous.status !== "READY"
          ? await api.output({
              approval: version.pin,
              slot,
              action: retry ? "RETRY" : "PREPARE",
              observed: previous.operation,
            })
          : await status(slot);
      if (!current()) return;
      checkOutput(o, tenant, project, version, slot);
      if (previous?.operation && !retry && previous.operation !== o.operation)
        throw Error("changed");
      const proof = history && same(history.output, o) ? history : undefined;
      if (previous?.status !== "READY") {
        update({ result: o, proof });
        return;
      }
      if (!same(previous, o)) throw Error("changed");
      if (slot === "MP4") {
        const delivery = await DeliveryAPI.get(project, o.delivery);
        if (!current()) return;
        checkOutput(o, tenant, project, version, slot, delivery);
      }
      const blob =
        slot === "MP4"
          ? await DeliveryAPI.download(project, o.delivery)
          : await articleApi(tenant, project).download(o.delivery);
      if (!current()) return;
      await verifyBytes(o, blob);
      if (!current()) return;
      const confirmed = await status(slot);
      if (!current()) return;
      if (!same(o, confirmed)) throw Error("changed");
      download(blob, identity(version.pin) + "." + slot.toLowerCase());
      update({
        result: o,
        proof: { output: o, verifiedAt: new Date().toISOString() },
        note: "已核验并发起浏览器下载，请在下载目录确认。",
      });
    } catch (error) {
      if ((await refused(error, current)) || !current()) return;
      const code = failureStatus(error);
      const restricted = code === 403 || code === 404;
      const invalid =
        error instanceof Error &&
        ["ZodError", "ProofError"].includes(error.name);
      update({
        proof: restricted ? undefined : history,
        error: restricted
          ? "无权访问此项或文件已不可用。"
          : invalid
            ? "文件或凭据核验失败，未发起下载。请刷新核对原记录。"
            : code === 409
              ? "版本已变化，请重新读取。"
              : "请求未完成，当前状态未知。请单独刷新此项。",
      });
    }
  }
  function terminal(o: Output) {
    return ["FAILED", "CANCELLED", "REJECTED"].includes(o.status);
  }
  useLayoutEffect(() => {
    for (const slot of slots) void load(slot);
    return invalidate;
  }, [api, version]);
  async function manifest() {
    const id = ++request.current.manifest;
    const current = () => id === request.current.manifest;
    setChecking(true);
    setMessage("");
    try {
      const files: Record<string, unknown> = {};
      let complete = true;
      for (const slot of slots) {
        const o = await status(slot);
        if (!current()) return;
        const item = items[slot];
        if (!same(o, item.result)) throw Error("changed");
        const proof = item.proof;
        const verified =
          !!proof && same(proof.output, o) && o.status === "READY";
        if (!verified) complete = false;
        files[slot.toLowerCase()] = {
          ...o,
          verified,
          verifiedAt: verified ? proof.verifiedAt : undefined,
          downloadInitiated: verified,
        };
      }
      const latest = await api.catalog();
      if (!current()) return;
      const approved = latest.history.find((v) => same(v, version));
      if (!approved) throw Error("changed");
      const report = {
        project,
        version: approved,
        files,
        complete,
        clientCheckedAt: new Date().toISOString(),
      };
      download(
        new Blob([JSON.stringify(report, null, 2)], {
          type: "application/json",
        }),
        "manifest.json",
      );
      setMessage(
        complete ? "清单已核对。" : "清单未完成，仍有文件未在本页核验。",
      );
    } catch (error) {
      if ((await refused(error, current)) || !current()) return;
      setMessage("本次清单未生成。请刷新并核对权限与两项记录。");
    } finally {
      if (current()) setChecking(false);
    }
  }
  return (
    <fieldset>
      <legend>已批准 · {version.draft.approval}</legend>
      {slots.map((slot) => {
        const { busy, result: o, error, note, proof } = items[slot];
        const retry = o && terminal(o);
        return (
          <div key={slot}>
            <strong>{slot}</strong> ·{" "}
            {busy
              ? "核对中…"
              : retry
                ? "任务已终止"
                : (o?.status ?? "状态未知")}{" "}
            <button onClick={() => void load(slot)}>刷新 {slot}</button>{" "}
            {o &&
              (retry ||
                ["NEW", "RESERVED", "COMPLETED", "READY"].includes(
                  o.status,
                )) && (
                <button onClick={() => void load(slot, o)}>
                  {(retry
                    ? "重试失败的 "
                    : o.status === "READY"
                      ? "下载 "
                      : o.status === "NEW"
                        ? "生成 "
                        : "继续准备 ") + slot}
                </button>
              )}
            <div role="status">
              {error ?? note}
              {proof &&
                !note &&
                (o ? " 本页已核验" : " 先前已核验，当前待核对")}
            </div>
          </div>
        );
      })}
      <button
        onClick={() => {
          for (const slot of slots) void load(slot);
        }}
      >
        刷新交付状态
      </button>{" "}
      <button
        disabled={checking || slots.some((s) => !items[s].result)}
        onClick={() => void manifest()}
      >
        下载本次清单
      </button>
      <div role="status">{checking ? "正在复核权限与交付记录…" : message}</div>
      <small>
        单项不可用时请先刷新该项。重新生成请另行命名并批准新版本，旧版文件保留。
      </small>
    </fieldset>
  );
}

type Change = z.infer<typeof wire.ProductionChange>;
type Choice = z.infer<typeof wire.UpdateDecision>["choice"];
function Updates({
  api,
  base,
  apply,
  onDenied,
}: {
  api: ReturnType<typeof productionSets>;
  base: Pin;
  apply: (review: string) => Promise<void>;
  onDenied: (error: unknown) => boolean;
}) {
  const [options, setOptions] = useState<Change[]>();
  const [pending, setPending] = useState<Change>();
  const [message, setMessage] = useState("");
  const [busy, setBusy] = useState(false);
  const stamp = useRef(0);
  useLayoutEffect(
    () => () => {
      stamp.current++;
    },
    [],
  );
  async function review(item?: Change, choice?: Choice) {
    const id = ++stamp.current;
    setBusy(true);
    setMessage("");
    setPending(undefined);
    try {
      if (item && choice) {
        if (choice === "APPLY") {
          setOptions(undefined);
          await apply(item.review);
          return;
        }
        await api.decide({ base, review: item.review, choice });
        if (id !== stamp.current) return;
      }
      const data = await api.changes(base);
      if (id === stamp.current) setOptions(data.changes);
    } catch (error) {
      if (id !== stamp.current || onDenied(error)) return;
      setOptions(undefined);
      setMessage(
        failureStatus(error) === 409
          ? "版本或决定已变化。原选择保留，请重新检查。"
          : "无法确认结果，请刷新集合历史并核对新草稿。",
      );
    } finally {
      if (id === stamp.current) setBusy(false);
    }
  }
  return (
    <fieldset disabled={busy}>
      <legend>逐处更新</legend>
      <button onClick={() => void review()}>检查位置决定</button>
      <span role="status">
        {message ||
          (busy
            ? " 正在读取…"
            : options?.length === 0
              ? " 暂无可单独更新的位置。"
              : "")}
      </span>
      {!!options?.length && (
        <p>
          保留当前内容或拒绝本次提议均不改作品。稍后处理可再次打开。仅应用到最新集合的新草稿，仍需另行批准。
        </p>
      )}
      {options?.map((item) => (
        <section key={item.review} aria-label={item.location}>
          <strong>{item.location}</strong> ·{" "}
          {item.state === "OPEN"
            ? "待决定"
            : item.state === "DEFER"
              ? "已延期"
              : item.state === "DECLINE"
                ? "已拒绝"
                : item.state === "APPLY"
                  ? "已应用"
                  : "已保留"}
          <p>
            直接使用 · {item.before} → {item.after}
            <br />
            下游影响 · {item.impact}
          </p>
          {["OPEN", "DEFER"].includes(item.state) &&
            (pending === item ? (
              <>
                <button onClick={() => void review(item, "APPLY")}>
                  确认应用到新草稿
                </button>{" "}
                <button onClick={() => setPending(undefined)}>取消</button>
              </>
            ) : (
              <>
                <button onClick={() => void review(item, "KEEP")}>
                  保留当前
                </button>{" "}
                <button onClick={() => void review(item, "DECLINE")}>
                  拒绝本次提议
                </button>{" "}
                {item.state === "OPEN" && (
                  <button onClick={() => void review(item, "DEFER")}>
                    稍后处理
                  </button>
                )}{" "}
                {item.applicable && (
                  <button onClick={() => setPending(item)}>
                    {item.state === "DEFER" ? "继续应用" : "仅应用此处"}
                  </button>
                )}
              </>
            ))}
        </section>
      ))}
    </fieldset>
  );
}
