import { useLayoutEffect, useRef, useState } from "react";
import type { z } from "zod";
import type { Pin } from "../api/articles";
import { failureStatus, type productionSets } from "../api/creative-revisions";
import type * as wire from "../contracts/revision.generated";

type Change = z.infer<typeof wire.ProductionChange>;
type Choice = z.infer<typeof wire.UpdateDecision>["choice"];
const decisionLabels = new Map<string, string>([
  ["OPEN", "待决定"],
  ["DEFER", "已延期"],
  ["DECLINE", "已拒绝"],
  ["APPLY", "已应用"],
  ["KEEP", "已保留"],
]);

export function ProductionUpdates({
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
          {decisionLabels.get(item.state) ?? "状态未知"}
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
