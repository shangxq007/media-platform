import { useLayoutEffect, useRef, useState } from "react";
import { articleApi } from "../api/articles";
import { DeliveryAPI } from "../api/delivery";
import { failureStatus, type productionSets } from "../api/creative-revisions";
import { checkOutput, pinKey, verifyBytes, type Output, type Version } from "./productionProof";

function download(blob: Blob, name: string) {
  const link = document.createElement("a");
  link.href = URL.createObjectURL(blob);
  link.download = name;
  link.click();
  setTimeout(() => URL.revokeObjectURL(link.href), 1000);
}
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
function actionFor(output: Output) {
  switch (output.status) {
    case "FAILED":
    case "CANCELLED":
    case "REJECTED":
      return { action: "RETRY", label: "重试失败的 " } as const;
    case "READY":
      return { action: "STATUS", label: "下载 " } as const;
    case "NEW":
      return { action: "PREPARE", label: "生成 " } as const;
    case "RESERVED":
    case "COMPLETED":
      return { action: "PREPARE", label: "继续准备 " } as const;
    default:
      return undefined;
  }
}

export function ProductionExports({
  api, tenant, project, version, onDenied,
}: {
  api: ReturnType<typeof productionSets>;
  tenant: string;
  project: string;
  version: Version;
  onDenied: (error: unknown) => boolean;
}) {
  const request = useRef({ HTML: 0, MP4: 0, manifest: 0 });
  const [items, setItems] = useState<Record<Slot, Item>>({ HTML: {}, MP4: {} });
  const [checking, setChecking] = useState(false);
  const [message, setMessage] = useState("");
  const invalidate = () => {
    for (const slot of slots) request.current[slot]++;
    request.current.manifest++;
  };
  async function read(slot: Slot, previous?: Output) {
    const action = previous ? actionFor(previous)?.action : "STATUS";
    if (!action) throw Error("Unavailable output action");
    const o = await api.output({
      approval: version.pin,
      slot,
      action,
      observed: previous && action !== "STATUS" ? previous.operation : "",
    });
    checkOutput(o, tenant, project, version, slot);
    if (previous?.operation && action !== "RETRY" && previous.operation !== o.operation)
      throw Error("changed");
    return o;
  }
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
    if (!onDenied(error)) return false;
    invalidate();
    return true;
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
      const o = await read(slot, previous);
      if (!current()) return;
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
      const confirmed = await read(slot);
      if (!current()) return;
      if (!same(o, confirmed)) throw Error("changed");
      download(blob, pinKey(version.pin) + "." + slot.toLowerCase());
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
  function refreshAll() {
    for (const slot of slots) void load(slot);
  }
  useLayoutEffect(() => {
    refreshAll();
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
        const o = await read(slot);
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
        const next = o && actionFor(o);
        return (
          <div key={slot}>
            <strong>{slot}</strong> ·{" "}
            {busy
              ? "核对中…"
              : next?.action === "RETRY"
                ? "任务已终止"
                : (o?.status ?? "状态未知")}{" "}
            <button onClick={() => void load(slot)}>刷新 {slot}</button>{" "}
            {o && next && (
              <button onClick={() => void load(slot, o)}>
                {next.label + slot}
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
      <button onClick={refreshAll}>刷新交付状态</button>{" "}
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
