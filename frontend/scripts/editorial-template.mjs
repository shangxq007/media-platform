/** Read-only caller of the same authenticated Plan used by the editor. */
import { readFile } from 'node:fs/promises'

const usage = 'Usage: npm run plan:editorial-template -- API_ORIGIN PROJECT REVISION REQUEST.json'
try {
  const args = process.argv.slice(2)
  if (args.length === 1 && args[0] === '--help') console.log(usage)
  else {
    if (args.length !== 4) throw new Error(usage)
    const [address, project, revision, file] = args
    const origin = new URL(address)
    if ((origin.protocol !== 'https:' && !(origin.protocol === 'http:' && ['localhost', '127.0.0.1', '[::1]'].includes(origin.hostname)))
        || origin.username || origin.password || origin.search || origin.hash || origin.pathname !== '/') {
      throw new Error('Provide a trusted API origin without credentials or URL parameters.')
    }
    const token = process.env.MEDIA_PLATFORM_EDITORIAL_TOKEN
    if (!token) throw new Error('An authorized API bearer token is required.')
    const response = await fetch(new URL('/api/render/projects/' + encodeURIComponent(project)
      + '/timeline/revisions/' + encodeURIComponent(revision) + '/editorial-template-plan', origin), {
      method: 'POST', redirect: 'error', signal: AbortSignal.timeout(120000),
      headers: { Authorization: 'Bearer ' + token, 'Content-Type': 'application/json' },
      body: await readFile(file, 'utf8'),
    })
    if (!response.ok) throw new Error('Editorial template Plan was rejected with HTTP ' + response.status + '.')
    const plan = await response.json()
    if (plan.basis?.projectId !== project || plan.basis?.baseRevisionId !== revision) throw new Error('Plan pin mismatch.')
    process.stdout.write(JSON.stringify(plan, null, 2) + '\n')
  }
} catch (error) {
  console.error(error instanceof Error ? error.message : 'Editorial template planning is unavailable.')
  process.exitCode = 1
}
