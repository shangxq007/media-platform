import { afterEach, expect, it, vi } from 'vitest'
import { PromptAPI } from './prompt'
import { versionlessApi } from './app/versionless-api'

afterEach(() => { vi.restoreAllMocks() })

it('requires a nonblank Web category before sending a create request', async () => {
  const post = vi.spyOn(versionlessApi, 'post').mockResolvedValue({ data: {} })
  // @ts-expect-error The Web creation contract requires a category.
  await expect(PromptAPI.createTemplate({ name: 'demo' })).rejects.toThrow()
  await expect(PromptAPI.createTemplate({ name: 'demo', category: '   ' })).rejects.toThrow()
  await expect(PromptAPI.createTemplate({ name: '  ', category: 'test' })).rejects.toThrow()
  expect(post).not.toHaveBeenCalled()
})

it('keeps valid creation on the Web route and returns the authenticated result', async () => {
  const input = { name: 'demo', category: 'story' }
  const saved = { ...input, owner: 'editor', templateId: 'template-demo' }
  const post = vi.spyOn(versionlessApi, 'post').mockResolvedValue({ data: saved })
  await expect(PromptAPI.createTemplate(input)).resolves.toEqual(saved)
  expect(post).toHaveBeenCalledExactlyOnceWith('/prompts/templates', input)
})

it('uses the same Unicode blank boundary as both creation contracts and preserves meaningful text', async () => {
  const post = vi.spyOn(versionlessApi, 'post').mockResolvedValue({ data: {} })
  const blanks = [' ', '\u3000', '\u00a0', '\u2007', '\u202f', '\ufeff', '\u001c']
  for (const ch of [...blanks, blanks.join('')]) {
    for (const field of ['name', 'category']) {
      const value = { name: '花展', category: '剪辑', [field]: ch }
      await expect(PromptAPI.createTemplate(value)).rejects.toThrow(TypeError)
      expect(post).not.toHaveBeenCalled()
      const real = { ...value, [field]: ch + '字' + ch, tags: ['花展,开幕', ''] }
      await PromptAPI.createTemplate(real)
      expect(post).toHaveBeenCalledExactlyOnceWith('/prompts/templates', real)
      post.mockClear()
    }
  }
})

it('sends scan and import to the same unversioned prompt API as templates', async () => {
  const post = vi.spyOn(versionlessApi, 'post').mockResolvedValue({ data: {} })
  const fileName = 'local.md'
  const content = '---\nname: 前---后\ntags: ["花展,开幕","甲\u2028乙"]\n---\nHello'
  await PromptAPI.scanFiles([content], [fileName])
  await PromptAPI.importFile(content, fileName, 'editor')
  expect(post.mock.calls).toEqual([
    ['/prompts/files/scan', { fileContents: [content], fileNames: [fileName] }],
    ['/prompts/files/import', { content, fileName, owner: 'editor' }],
  ])
})
