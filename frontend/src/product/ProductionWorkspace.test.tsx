import {
  act,
  cleanup,
  fireEvent,
  render,
  screen,
} from "@testing-library/react";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { ProductionWorkspace } from "./ProductionWorkspace";

const api = vi.hoisted(() => ({
  catalog: vi.fn(),
  output: vi.fn(),
  changes: vi.fn(),
  decide: vi.fn(),
  preview: vi.fn(),
  confirm: vi.fn(),
  receipt: vi.fn(),
  close: vi.fn(),
}));
vi.mock("../api/creative-revisions", () => ({
  productionSets: () => api,
  failureStatus: (error: { status: number }) => error.status,
}));
let project = "p";
vi.mock("../foundation/projectContext", () => ({
  useProjectContext: () => ({
    status: "RESOLVED",
    tenantId: "t",
    projectId: project,
  }),
}));
vi.mock("../auth/oidcClient", () => ({
  subscribeOidcSessionRetirement: () => () => {},
}));

const key = JSON.stringify(["production", "t", "p"]);
const version = (n: number) => {
  const pin = {
    assetId: "collection",
    version: n,
    contentDigest: String(n).repeat(64),
  };
  return {
    pin,
    draft: {
      title: "draft " + n,
      brief: pin,
      approval: "",
      article: [],
      board: [],
      film: [],
      endMillis: 1000,
    },
  };
};
const catalog = (n: number) => ({
  history: [version(n), version(1)],
  briefs: [],
  articles: [],
  boards: [],
  films: [],
  archived: [],
  historical: [],
});
function gate<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((r) => {
    resolve = r;
  });
  return {
    promise,
    release: (value: T) =>
      act(async () => {
        resolve(value);
      }),
  };
}
const title = () => screen.getByLabelText<HTMLInputElement>("集合名称");
const history = () => screen.getByLabelText<HTMLSelectElement>("集合历史");
const click = async (text: string | RegExp) => {
  const button = await screen.findByText(text);
  await act(async () => {
    fireEvent.click(button);
  });
};
const edit = () => fireEvent.change(title(), { target: { value: "new text" } });
const select = (n: number) =>
  fireEvent.change(history(), { target: { value: "collection:" + n } });
const dirty = () =>
  !window.dispatchEvent(new Event("beforeunload", { cancelable: true }));
async function applying() {
  const list = gate<ReturnType<typeof catalog>>();
  api.catalog
    .mockResolvedValueOnce(catalog(3))
    .mockReturnValueOnce(list.promise);
  render(<ProductionWorkspace />);
  await click("检查位置决定");
  await click("继续应用");
  await click("确认应用到新草稿");
  await vi.waitFor(() => expect(api.catalog).toHaveBeenCalledTimes(2));
  return list;
}
beforeEach(() => {
  project = "p";
  api.changes.mockResolvedValue({
    changes: [
      {
        location: "second",
        state: "DEFER",
        applicable: true,
        review: "review",
      },
    ],
  });
  api.decide.mockResolvedValue(version(4).pin);
  api.preview.mockResolvedValue({ review: "preview", inputs: [], heads: [] });
});
afterEach(() => {
  cleanup();
  sessionStorage.clear();
  vi.resetAllMocks();
  location.hash = "";
});

it("retains input and the leave warning across the post-APPLY catalog", async () => {
  const list = await applying();
  edit();
  await list.release(catalog(4));
  expect(title().value).toBe("new text");
  expect(dirty()).toBe(true);
  expect(history().value).toBe("");
  expect(location.hash).toBe("");
  expect(screen.queryByText(/已确认保存/)).toBeNull();
});
it.each([1, 3])(
  "respects a newer history intent even when returning to v%i",
  async (n) => {
    const list = await applying();
    select(1);
    if (n === 3) select(3);
    await list.release(catalog(4));
    expect(history().value).toBe("collection:" + n);
    expect(title().value).toBe("draft " + n);
    expect(location.hash).toBe("");
    expect(screen.queryByText(/已确认保存/)).toBeNull();
  },
);
it("a late APPLY cannot settle the successor's ordinary save or clear its preview", async () => {
  const list = await applying();
  edit();
  await click("核对选择");
  api.confirm.mockRejectedValueOnce({ status: 503 });
  await click("确认保存草稿");
  await screen.findByText(/请求未完成/);
  const op = api.confirm.mock.calls[0][0].command.operation;
  await list.release(catalog(4));
  expect(sessionStorage.getItem(key)).toBe(op);
  expect(screen.getByText("确认保存草稿")).toBeTruthy();
  expect(title().value).toBe("new text");
  api.receipt.mockResolvedValueOnce(version(5).pin);
  api.catalog.mockResolvedValueOnce(catalog(5));
  await click(/核对待定操作/);
  await screen.findByText("已确认保存 · v5");
  expect(sessionStorage.getItem(key)).toBeNull();
  expect(api.confirm).toHaveBeenCalledTimes(1);
});
it("an abandoned close cannot finish a successor's recovery", async () => {
  sessionStorage.setItem(key, "op");
  api.catalog.mockResolvedValue(catalog(3));
  const close = gate<boolean>(),
    receipt = gate<ReturnType<typeof version>["pin"]>();
  api.close.mockReturnValue(close.promise);
  api.receipt.mockReturnValue(receipt.promise);
  render(<ProductionWorkspace />);
  await click("核对并结束未送达操作");
  await click("停止等待");
  await click(/核对待定操作/);
  await close.release(true);
  expect(sessionStorage.getItem(key)).toBe("op");
  expect(screen.getByText("停止等待")).toBeTruthy();
  await receipt.release(version(3).pin);
  expect(sessionStorage.getItem(key)).toBeNull();
});
it("does not erase a replaced storage key on close", async () => {
  sessionStorage.setItem(key, "old");
  const close = gate<boolean>();
  api.catalog.mockResolvedValue(catalog(3));
  api.close.mockReturnValue(close.promise);
  render(<ProductionWorkspace />);
  await click("核对并结束未送达操作");
  sessionStorage.setItem(key, "successor");
  await close.release(true);
  expect(sessionStorage.getItem(key)).toBe("successor");
  expect(screen.getByText(/核对待定操作/)).toBeTruthy();
});
it("retires a previous project readback but honors a current denial", async () => {
  api.catalog.mockResolvedValueOnce(catalog(3));
  const list = gate<ReturnType<typeof catalog>>();
  api.catalog
    .mockReturnValueOnce(list.promise)
    .mockResolvedValueOnce(catalog(6))
    .mockRejectedValueOnce({ status: 403 });
  sessionStorage.setItem(key, "op");
  api.receipt.mockResolvedValue(version(4).pin);
  const view = render(<ProductionWorkspace />);
  await click(/核对待定操作/);
  await vi.waitFor(() => expect(api.catalog).toHaveBeenCalledTimes(2));
  project = "other";
  view.rerender(<ProductionWorkspace />);
  await screen.findByDisplayValue("draft 6");
  await list.release(catalog(4));
  expect(location.hash).toBe("");
  expect(title().value).toBe("draft 6");
  expect(sessionStorage.getItem(key)).toBe("op");
  await click("刷新集合历史");
  await screen.findByText(/无权使用/);
  expect(screen.queryByLabelText("集合名称")).toBeNull();
});
it("recovers an accepted draft by reading history without replaying APPLY", async () => {
  api.catalog
    .mockResolvedValueOnce(catalog(3))
    .mockRejectedValueOnce({ status: 503 })
    .mockResolvedValueOnce(catalog(4));
  render(<ProductionWorkspace />);
  await click("检查位置决定");
  await click("继续应用");
  await click("确认应用到新草稿");
  await screen.findByText(/无法确认结果/);
  expect(screen.queryByText(/已确认保存/)).toBeNull();
  edit();
  await click("刷新集合历史");
  await screen.findByText(/draft 4 ·/);
  expect(title().value).toBe("new text");
  expect(dirty()).toBe(true);
  expect(api.decide).toHaveBeenCalledTimes(1);
});
it("keeps the ordinary receipt when readback does not match the accepted digest", async () => {
  api.catalog
    .mockResolvedValueOnce(catalog(3))
    .mockResolvedValueOnce(catalog(4));
  api.confirm.mockResolvedValue({
    ...version(4).pin,
    contentDigest: "b".repeat(64),
  });
  render(<ProductionWorkspace />);
  await screen.findByDisplayValue("draft 3");
  edit();
  await click("核对选择");
  await click("确认保存草稿");
  expect(sessionStorage.getItem(key)).toBe(
    api.confirm.mock.calls[0][0].command.operation,
  );
  expect(title().value).toBe("new text");
  expect(screen.queryByText(/已确认保存/)).toBeNull();
});

it.each([
  ["NEW", "生成 MP4", "PREPARE"],
  ["RESERVED", "继续准备 MP4", "PREPARE"],
  ["COMPLETED", "继续准备 MP4", "PREPARE"],
  ["FAILED", "重试失败的 MP4", "RETRY"],
  ["CANCELLED", "重试失败的 MP4", "RETRY"],
  ["REJECTED", "重试失败的 MP4", "RETRY"],
])("binds the visible %s action to the observed operation", async (status, label, action) => {
  const view = catalog(3);
  const current = view.history[0];
  const article = { ...current.pin, assetId: "c408807f-700c-4a7e-9f5b-fca45dd03ac8" };
  const film = { revisionId: "timeline", digest: "b".repeat(64) };
  Object.assign(current.draft, { approval: "press", article: [article], film: [film] });
  api.catalog.mockResolvedValue(view);
  const observed = status === "NEW" ? "" : "original";
  api.output.mockImplementation(async ({ slot }: { slot: string }) => ({
    tenant: "t", project, approval: current.pin, slot,
    specification: slot === "MP4" ? "default:320x240:24/1:0-1000" : "article.html.v1",
    revision: slot === "MP4" ? film : article,
    status: slot === "MP4" ? status : "UNRECOGNIZED",
    operation: observed, delivery: "", job: "", bytes: 0, sha256: "", artifact: "",
  }));
  render(<ProductionWorkspace />);
  await screen.findByText(label);
  expect(screen.queryByRole("button", { name: /^(生成|继续准备|下载|重试失败的) HTML$/ })).toBeNull();
  await click(label);
  const writes = api.output.mock.calls.map(([body]) => body).filter((b) => b.action !== "STATUS");
  expect(writes).toEqual([{ approval: current.pin, slot: "MP4", action, observed }]);
});
