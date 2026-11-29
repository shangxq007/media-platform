import { describe, expect, it } from 'vitest'
import { readCutRoleBinding } from './template-cut-binding'

const template = {
  role: 'chapter-entry',
  transition: { definitionId: 'video.vertical-push', duration: '25/24', direction: 'DOWN', curve: 'SMOOTHSTEP' },
}
const pin = { tenantId: 'tenant', projectId: 'project-one', baseRevisionId: 'revision', baseContentHash: 'hash' }
const cut = { role: 'chapter-entry', projectId: 'project-one', trackId: 'video-one', outgoingClipId: 'out',
  incomingClipId: 'in', cutTime: '72/24' }

describe('reusable template cut role', () => {
  it('separates the project pin from the recipe and normalizes the exact cut time', () => {
    const first = readCutRoleBinding(template, { ...pin, bindings: [cut] })
    const second = readCutRoleBinding(template, { ...pin, projectId: 'project-two', baseRevisionId: 'other', bindings: [
      { ...cut, projectId: 'project-two', trackId: 'video-two', outgoingClipId: 'a', incomingClipId: 'b', cutTime: '2/1' },
    ] })
    expect(first.scope).toEqual(pin)
    expect(first.resolvedRole).toEqual({ ...cut, cutTime: '3/1' })
    expect(second.recipe).toEqual(first.recipe)
    expect(second.resolvedRole).toMatchObject({ trackId: 'video-two', projectId: 'project-two', cutTime: '2/1' })
    expect(readCutRoleBinding(template, { ...pin, bindings: [{ ...cut, cutTime: '3' }] })).toEqual(first)
  })

  it('names the requested role when a selection is missing, ambiguous, or belongs to another project', () => {
    const bind = (bindings: unknown[]) => readCutRoleBinding(template, { ...pin, bindings })
    expect(() => bind([{ ...cut, role: 'chapter-exit' }])).toThrow(/chapter-entry.*missing/)
    expect(() => bind([cut, { ...cut, trackId: 'other' }])).toThrow(/chapter-entry.*ambiguous/)
    expect(() => bind([{ ...cut, projectId: 'project-two' }])).toThrow(/chapter-entry.*another project/)
    expect(() => bind([{ ...cut, cutTime: 3 }])).toThrow(/chapter-entry.*exact cut time/)
  })

  it('rejects project or cut fields in the reusable template', () => {
    const input = { ...pin, bindings: [cut] }
    expect(() => readCutRoleBinding({ ...template, projectId: pin.projectId }, input)).toThrow(/chapter-entry.*only/)
    expect(() => readCutRoleBinding({ ...template, transition: { ...template.transition, cutTime: '3/1' } }, input))
      .toThrow(/chapter-entry.*only/)
  })
})
