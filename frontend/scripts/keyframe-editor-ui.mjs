// Drive the mounted application's shared clip inspector, never the writer or a synthetic DOM click.
export const keyframePanel = page => page.getByRole('region', { name: 'Clip keyframe inspector', exact: true })

export async function chooseKeyframeClip(page, clipId, property) {
  await page.getByLabel('Clip', { exact: true }).selectOption(clipId)
  await keyframePanel(page).getByLabel('Keyframe property', { exact: true }).selectOption(property)
}

export async function seekKeyframeCursor(page, time) {
  const input = page.getByLabel('Exact preview time (seconds)', { exact: true })
  if (!await input.isVisible()) await page.getByText('Precise seek', { exact: true }).click()
  await input.fill(time)
  await page.getByRole('button', { name: 'Seek exact time', exact: true }).click()
  await keyframePanel(page).locator('[data-keyframe-playhead="' + time + '"]').waitFor()
}

export async function selectOrAddKey(page, time) {
  await seekKeyframeCursor(page, time)
  await keyframePanel(page).getByRole('button', { name: /^(Add|Select) key at playhead$/ }).click()
}
