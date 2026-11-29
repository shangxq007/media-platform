// Preloaded only in test child processes. The real filesystem still opens and writes the files.
import fs from 'node:fs/promises'
import { syncBuiltinESMExports } from 'node:module'
import { once } from 'node:events'

const open = fs.open
fs.open = async function (path, flags, mode) {
  const handle = await open(path, flags, mode)
  if (flags !== 'wx' || path !== process.env.TEST_OUTPUT_FAULT_PATH) return handle
  const write = handle.writeFile.bind(handle)
  handle.writeFile = async (data, options) => {
    if (process.env.TEST_OUTPUT_FAULT_MODE === 'short-write') {
      const partial = data.slice(0, 19)
      await write(partial, options)
      process.stderr.write('Injected short write after ' + (await handle.stat()).size + ' bytes\n')
      throw Object.assign(new Error('ENOSPC: injected write failure'), { code: 'ENOSPC' })
    }
    const release = once(process, 'message')
    process.send('writing')
    try { await release }
    finally { process.disconnect() }
    await write(data, options)
  }
  return handle
}
syncBuiltinESMExports()
