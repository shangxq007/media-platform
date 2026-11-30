
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { createHash } from 'node:crypto'
import { join } from 'node:path'

export async function visibleExport(ctx, revisionId, from, to, label, fps = 24) {
  const { page, base, scope, project, headers, outputRoot } = ctx
  const panel = page.getByRole('region', { name: 'Render and delivery', exact: true })
  const current = panel.locator('[aria-label="Current RenderJob"]')
  const path = join(outputRoot, label + '.mp4')
  const rateLabel=await panel.getByLabel('Export frame rate (fps)',{exact:true}).count()?'Export frame rate (fps)':'Frame rate'
  for (const [field, value] of Object.entries({ 'Output start (ms)': from, 'Output end (ms)': to,
    [rateLabel]: fps, 'Output width': 320, 'Output height': 240 })) {
    await panel.getByLabel(field, { exact: true }).fill(String(value))
  }
  const wire = (url, method) => page.waitForResponse(r => r.url() === url && r.request().method() === method)
  const pending = wire(base + '/api/render-jobs', 'POST')
  await panel.getByRole('button', { name: 'Submit RenderJob', exact: true }).click()
  const submitted = await pending
  assert.equal(submitted.status(), 201, await submitted.text())
  const request = submitted.request().postDataJSON()
  assert.equal(request.revisionId, revisionId)
  assert.deepEqual(request.extent, { startMillis: from, endMillis: to, frameRateNumerator: fps,
    frameRateDenominator: 1, width: 320, height: 240 })
  const { renderJobId } = await submitted.json()
  await current.getByText(renderJobId, { exact: true }).waitFor()
  await current.getByText(revisionId, { exact: true }).waitFor()
  await current.getByText('COMPLETED', { exact: true }).waitFor({ timeout: 120000 })
  const lifecycle = await page.request.get(base + scope + '/render-jobs/' + renderJobId + '/lifecycle', { headers })
  assert.equal(lifecycle.status(), 200, await lifecycle.text())
  const job = await lifecycle.json()
  assert.deepEqual([job.timelineRevisionId, job.projectId, job.renderJobId, job.status],
    [revisionId, project, renderJobId, 'COMPLETED'])
  const deliveryUrl = base + '/api/projects/' + project + '/deliveries'
  const creating = wire(deliveryUrl, 'POST')
  await current.getByRole('button', { name: 'Create delivery', exact: true }).click()
  const delivered = await creating
  assert([200, 201].includes(delivered.status()), await delivered.text())
  const delivery = await delivered.json()
  const { deliveryId } = delivery
  assert.deepEqual([delivery.projectId, delivery.sourceRenderJobId, delivery.timelineRevisionId, delivery.artifactId, delivery.status],
    [project, renderJobId, revisionId, job.finalArtifactId, 'READY'])
  const http = wire(deliveryUrl + '/' + deliveryId + '/result', 'GET')
  const saved = page.waitForEvent('download')
  await panel.getByRole('button', { name: 'Download output video', exact: true }).click()
  const [download, result] = await Promise.all([saved, http])
  assert.equal(result.status(), 200)
  assert.equal(download.suggestedFilename(), 'render-output.mp4')
  await download.saveAs(path)
  assert.equal(await download.failure(), null)
  const bytes = readFileSync(path)
  assert.deepEqual(bytes, await result.body())
  await panel.screenshot({ path: join(outputRoot, 'visible-export-' + label + '.png') })
  return { path, request, job, delivery, visibleControls: true, renderHttp: submitted.status(),
    deliveryHttp: delivered.status(), downloadHttp: result.status(), transportBytesEqual: true,
    bytes: bytes.length, sha256: createHash('sha256').update(bytes).digest('hex') }
}

