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
