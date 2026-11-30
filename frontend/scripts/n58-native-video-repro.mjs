/** Reproduce the native Chrome part of N58-F1. The served page has no scripts. */
import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { createServer } from 'node:http'
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs'
import { basename, join } from 'node:path'
import { chromium } from 'playwright'

const [source, outputDir] = process.argv.slice(2)
assert(source && outputDir, 'Usage: node n58-native-video-repro.mjs TAGGED709_MP4 OUTPUT_DIRECTORY')
const media = readFileSync(source)
const width = 320, height = 240, frame = 12, fps = 24
const patch = { x: 264, y: 184, width: 32, height: 32 }
const requestTime = (frame + 0.25) / fps
const executablePath = process.env.N58_CHROME_BINARY ?? '/usr/bin/google-chrome'
const args = ['--no-sandbox', '--disable-dev-shm-usage']
const forceSrgb = process.env.N58_CHROME_DEFAULT_COLOR_PROFILE !== '1'
if (forceSrgb) args.push('--force-color-profile=srgb')
const html = '<!doctype html><meta charset="utf-8"><title>Native Chrome video</title>'
  + '<style>html,body{margin:0}video{display:block}</style>'
  + '<video id="source" src="/source.mp4" preload="auto" muted playsinline></video>'
const server = createServer((req, res) => {
  if (req.url === '/') {
    res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' }).end(html)
    return
  }
  if (req.url !== '/source.mp4') { res.writeHead(404).end(); return }
  const headers = { 'Content-Type': 'video/mp4', 'Accept-Ranges': 'bytes' }
  const range = /^bytes=(\d+)-(\d*)$/.exec(req.headers.range ?? '')
  if (range) {
    const start = Number(range[1]), end = range[2] ? Math.min(Number(range[2]), media.length - 1) : media.length - 1
    if (start > end || end >= media.length) {
      res.writeHead(416, { 'Content-Range': 'bytes */' + media.length }).end()
      return
    }
    res.writeHead(206, { ...headers, 'Content-Length': end - start + 1,
      'Content-Range': 'bytes ' + start + '-' + end + '/' + media.length }).end(media.subarray(start, end + 1))
    return
  }
  res.writeHead(200, { ...headers, 'Content-Length': media.length }).end(media)
})
await new Promise((resolve, reject) => server.once('error', reject).listen(0, '127.0.0.1', resolve))
mkdirSync(outputDir, { recursive: true })
let browser
try {
  browser = await chromium.launch({ executablePath, headless: true, args })
  const page = await browser.newPage({ viewport: { width, height }, deviceScaleFactor: 1 })
  await page.goto('http://127.0.0.1:' + server.address().port)
  await page.waitForFunction(() => document.querySelector('video').readyState >= 2)
  const presentation = await page.evaluate(async ({ frame, fps, requestTime }) => {
    const video = document.querySelector('video')
    const waitSeek = new Promise(resolve => video.addEventListener('seeked', resolve, { once: true }))
    const presented = new Promise(resolve => {
      const observe = (_, info) => Math.round(info.mediaTime * fps) === frame
        ? resolve({ mediaTime: info.mediaTime, presentedFrames: info.presentedFrames })
        : video.requestVideoFrameCallback(observe)
      video.requestVideoFrameCallback(observe)
    })
    video.currentTime = requestTime
    const [, metadata] = await Promise.race([
      Promise.all([waitSeek, presented]),
      new Promise((_, reject) => setTimeout(() => reject(new Error('Target frame was not presented')), 5000)),
    ])
    return { ...metadata, currentTime: video.currentTime, paused: video.paused,
      intrinsic: [video.videoWidth, video.videoHeight],
      devicePixelRatio, css: [video.clientWidth, video.clientHeight] }
  }, { frame, fps, requestTime })
  assert.deepEqual(presentation.intrinsic, [width, height])
  assert.deepEqual(presentation.css, [width, height])
  assert(presentation.paused && presentation.devicePixelRatio === 1)
  // Capture native presentation before creating or drawing a canvas.
  await page.locator('video').screenshot({ path: join(outputDir, 'native-video.png'), scale: 'css' })
  const direct = await page.evaluate(async ({ patch, width, height }) => {
    const video = document.querySelector('video')
    const canvas = document.createElement('canvas')
    canvas.width = width; canvas.height = height
    const ctx = canvas.getContext('2d', { colorSpace: 'srgb' })
    ctx.drawImage(video, 0, 0)
    const image = ctx.getImageData(patch.x, patch.y, patch.width, patch.height, { colorSpace: 'srgb' })
    const total = [0, 0, 0]
    for (let i = 0; i < image.data.length; i += 4) for (let c = 0; c < 3; c++) total[c] += image.data[i+c]
    const videoFrame = new VideoFrame(video, { timestamp: 0 })
    try {
      const planeData = new Uint8Array(videoFrame.allocationSize())
      const planes = await videoFrame.copyTo(planeData)
      const yuv = videoFrame.format === 'I420' ? planes.map(({ offset, stride }, n) => {
        const sub = n ? 2 : 1
        return planeData[offset + ((patch.y + 16) / sub) * stride + (patch.x + 16) / sub]
      }) : null
      return { rgb: total.map(sum => sum / (patch.width * patch.height)),
        png: canvas.toDataURL('image/png').split(',')[1], nativeFormat: videoFrame.format,
        nativeColorSpace: videoFrame.colorSpace.toJSON(), centerYuv: yuv,
        canvasContextColorSpace: ctx.getContextAttributes().colorSpace, readbackColorSpace: image.colorSpace,
        readbackType: image.data.constructor.name, captureTime: video.currentTime }
    } finally { videoFrame.close() }
  }, { patch, width, height })
  assert.equal(direct.captureTime, presentation.currentTime)
  assert.equal(direct.readbackColorSpace, 'srgb')
  const { png, ...canvas } = direct
  writeFileSync(join(outputDir, 'native-canvas.png'), Buffer.from(png, 'base64'))
  const record = { source: basename(source), sha256: createHash('sha256').update(media).digest('hex'),
    chrome: browser.version(), headless: true, browserArgs: args, frame, fps, patch,
    presentation, canvas, display: { file: 'native-video.png', capture: 'Chrome screenshot of intrinsic video before canvas readback',
      colorSpace: forceSrgb ? 'sRGB via --force-color-profile' : 'Chrome default output profile', range: '8-bit RGB 0–255' } }
  writeFileSync(join(outputDir, 'native.json'), JSON.stringify(record, null, 2)+'\n')
  console.log(JSON.stringify(record, null, 2))
} finally {
  await browser?.close()
  await new Promise(resolve => server.close(resolve))
}
