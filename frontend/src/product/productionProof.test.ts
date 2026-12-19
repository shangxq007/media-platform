// @vitest-environment node
import { expect, it } from "vitest";
import { checkOutput, verifyBytes } from "./productionProof";
import {
  ProductionOutput,
  ProductionVersion,
  BriefSelection,
  ArticleSelection,
} from "../contracts/revision.generated";
const pin = {
  assetId: "c408807f-700c-4a7e-9f5b-fca45dd03ac8",
  version: 1,
  contentDigest: "a".repeat(64),
};
const version = ProductionVersion.parse({
  pin,
  draft: {
    title: "plan",
    approval: "A",
    brief: pin,
    article: [pin],
    board: [],
    film: [{ revisionId: "r", digest: "d" }],
    endMillis: 6500,
  },
});
const output = ProductionOutput.parse({
  tenant: "t",
  project: "p",
  approval: pin,
  slot: "MP4",
  specification: "default:320x240:24/1:0-6500",
  revision: "r",
  digest: "d",
  operation: "operation",
  job: "job",
  status: "READY",
  artifact: "a",
  delivery: "del",
  bytes: 3,
  sha256: "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
});
const delivery = {
  projectId: "p",
  timelineRevisionId: "r",
  sourceRenderJobId: "job",
  artifactId: "a",
  deliveryId: "del",
  status: "READY" as const,
  resultPath: "/api/projects/p",
  createdAt: "now",
};
it("checks the authorized job, scope, revision and artifact before download", () => {
  checkOutput(output, "t", "p", version, "MP4", delivery);
  for (const key of [
    "projectId",
    "timelineRevisionId",
    "sourceRenderJobId",
    "artifactId",
    "deliveryId",
  ]) {
    expect(() =>
      checkOutput(output, "t", "p", version, "MP4", {
        ...delivery,
        [key]: "wrong",
      }),
    ).toThrow();
  }
  for (const bad of [
    { sha256: "" },
    { bytes: 0 },
    { revision: "wrong" },
    { project: "q" },
    { artifact: "" },
    { approval: { ...pin, version: 2 } },
  ]) {
    expect(() =>
      checkOutput(
        ProductionOutput.parse({ ...output, ...bad }),
        "t",
        "p",
        version,
        "MP4",
      ),
    ).toThrow();
  }
});
it("rejects empty, broken, wrong type, substituted and truncated bytes", async () => {
  const file = (s: string, type = "video/mp4") => new Blob([s], { type });
  await verifyBytes(output, file("abc"));
  for (const blob of [
    file(""),
    file("broken"),
    file("ab"),
    file("abd"),
    file("abc", "text/html"),
  ]) {
    await expect(verifyBytes(output, blob)).rejects.toThrow();
  }
});
it("keeps identical wire primitives distinct in commands", () => {
  const brief = BriefSelection.parse(pin);
  const article = ArticleSelection.parse(pin);
  // @ts-expect-error An article cannot replace the brief.
  const invalid: typeof brief = article;
  expect(invalid).toEqual(pin);
});
