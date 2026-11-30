/** Compare the authoritative Base64 SHA-256 over the original UTF-8 snapshot string. */
export async function verifySavedSnapshotContent(canonicalTimelineJson: string, contentHash: string): Promise<boolean> {
  const hash = await globalThis.crypto.subtle.digest('SHA-256', new TextEncoder().encode(canonicalTimelineJson))
  return btoa(String.fromCharCode(...new Uint8Array(hash))) === contentHash
}
