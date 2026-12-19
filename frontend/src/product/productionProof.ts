import type { z } from "zod";
import type * as wire from "../contracts/revision.generated";
import type { Delivery } from "../api/delivery";

export type Output = z.infer<typeof wire.ProductionOutput>;
type Version = z.infer<typeof wire.ProductionVersion>;
export function checkOutput(
  o: Output,
  tenant: string,
  project: string,
  version: Version,
  slot: Output["slot"],
  delivery?: Delivery,
) {
  const { pin, draft } = version;
  const film = draft.film[0],
    article = draft.article[0];
  const video = slot === "MP4";
  if (
    o.tenant !== tenant ||
    o.project !== project ||
    o.slot !== slot ||
    o.approval.assetId !== pin.assetId ||
    o.approval.version !== pin.version ||
    o.approval.contentDigest !== pin.contentDigest ||
    o.revision !==
      (video ? film.revisionId : article.assetId + ":" + article.version) ||
    o.digest !== (video ? film.digest : article.contentDigest) ||
    o.specification !==
      (video ? "default:320x240:24/1:0-" + draft.endMillis : "article.html.v1")
  )
    throw Error("selection");
  if (o.status !== "READY") return;
  if (
    !o.operation ||
    !o.artifact ||
    !o.delivery ||
    !Number.isSafeInteger(o.bytes) ||
    o.bytes <= 0 ||
    !/^[0-9a-f]{64}$/.test(o.sha256) ||
    (video ? !o.job : o.job !== "" || o.delivery !== o.operation)
  )
    throw Error("proof");
  if (
    delivery &&
    (delivery.status !== "READY" ||
      delivery.deliveryId !== o.delivery ||
      delivery.projectId !== project ||
      delivery.sourceRenderJobId !== o.job ||
      delivery.timelineRevisionId !== o.revision ||
      delivery.artifactId !== o.artifact)
  )
    throw Error("binding");
}

export async function verifyBytes(o: Output, blob: Blob) {
  if (
    o.status !== "READY" ||
    blob.size === 0 ||
    blob.size !== o.bytes ||
    blob.type.split(";")[0] !==
      (o.slot === "MP4" ? "video/mp4" : "application/octet-stream")
  )
    throw Error("representation");
  const sum = await crypto.subtle.digest("SHA-256", await blob.arrayBuffer());
  if (
    Array.from(new Uint8Array(sum), (b) =>
      b.toString(16).padStart(2, "0"),
    ).join("") !== o.sha256
  )
    throw Error("digest");
}
