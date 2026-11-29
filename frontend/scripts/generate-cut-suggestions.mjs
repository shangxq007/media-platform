/** Offline example. Build with npm run build:cut-suggestions, then run with --help. */
import { createHash } from 'node:crypto'
import { readFile, writeFile } from 'node:fs/promises'
import { resolve } from 'node:path'
import { generateCutSuggestions } from '../src/product/timeline/cut-suggestion-generation'
import { projectSnapshotJson } from '../src/product/timeline/timeline-projection'

const usage = 'Usage: node generate-cut-suggestions.mjs REVISION.json SNAPSHOT.json SHOT_LABELS.json SUGGESTIONS.json REPORT.json'
const load = async file => JSON.parse(await readFile(file, 'utf8'))
const text = value => typeof value === 'string' && value.length > 0 && value.trim() === value

async function run(args) {
  if (args.length === 1 && args[0] === '--help') { console.log(usage); return }
  if (args.length !== 5) throw new Error(usage)
  const [revisionFile, snapshotFile, labelsFile, suggestionsFile, reportFile] = args
  if (new Set(args.map(file => resolve(file))).size !== args.length) {
    throw new Error('Provide separate files for the three inputs and both outputs')
  }

  const [revision, snapshot, labels] = await Promise.all([revisionFile, snapshotFile, labelsFile].map(load))
  const { productId: projectId, revisionId: baseRevisionId, timelineContentHash: baseContentHash } = revision ?? {}
  if (![projectId, baseRevisionId, baseContentHash].every(text)) {
    throw new Error('Revision metadata must include productId, revisionId and timelineContentHash')
  }
  if (snapshot?.revisionId !== baseRevisionId || typeof snapshot?.canonicalTimelineJson !== 'string') {
    throw new Error('Snapshot does not match the pinned revision')
  }
  // TimelineContentDigester computes base64 SHA-256 of the exact UTF-8 canonical bytes.
  if (createHash('sha256').update(snapshot.canonicalTimelineJson).digest('base64') !== baseContentHash) {
    throw new Error('Canonical snapshot bytes do not match the pinned content hash')
  }

  const { suggestions, report } = generateCutSuggestions({ projectId, baseRevisionId, baseContentHash },
    projectSnapshotJson(snapshot.canonicalTimelineJson), labels)
  const save = (file, value) => writeFile(file, JSON.stringify(value, null, 2) + '\n', { flag: 'wx', mode: 0o600 })
  await save(suggestionsFile, suggestions)
  await save(reportFile, report)
}

try { await run(process.argv.slice(2)) }
catch (error) {
  console.error(error instanceof Error ? error.message : 'Could not generate cut suggestions')
  process.exitCode = 1
}
