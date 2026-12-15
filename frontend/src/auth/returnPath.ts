/** Only restore application documents on this origin. Never redirect to an API or callback. */
export function returnPath(value: string | null, origin: string): string {
  if (!value || !value.startsWith('/') || value.startsWith('//')) return '/'
  try {
    const url = new URL(value, origin)
    if (url.origin === origin && /^\/(?:w\/|app\/|admin\/workers$|capabilities$)/.test(url.pathname)) {
      return url.pathname + url.search + url.hash
    }
  } catch { /* discard malformed return locations */ }
  return '/'
}
