import { readFile } from 'node:fs/promises'
import { runGardenExpoRecap } from '../src/product/timeline/garden-expo-recap'

const args = process.argv.slice(2)
const usage = 'Usage: node garden-expo-recap.mjs TENANT PIN.json SNAPSHOT.json SAVED_LABELS.json [CHOICES.json]'
try {
  if (args[0] === '--help') console.log(usage)
  else {
    if (args.length < 4 || args.length > 5) throw new Error(usage)
    const [tenant, ...inputs] = args
    const [pin, snapshot, labels, choices] = await Promise.all(inputs.map(async path => JSON.parse(await readFile(path, 'utf8'))))
    console.log(JSON.stringify(await runGardenExpoRecap(tenant, pin, snapshot, labels, choices), null, 2))
  }
} catch (error) {
  console.error(error instanceof Error ? error.message : 'Could not plan Garden Expo recap.')
  process.exitCode = 1
}
