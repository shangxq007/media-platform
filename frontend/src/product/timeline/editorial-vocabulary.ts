import { z } from 'zod'
import historical from '../../../../timeline-module/src/main/resources/editorial-vocabularies/garden-expo.v1.json'

export const editorialSymbol = z.string().regex(/^[A-Za-z0-9][A-Za-z0-9._-]{0,79}$/)
export const vocabularySchema = z.strictObject({
  id: editorialSymbol,
  version: z.number().int().positive().max(2147483647),
  roles: z.array(z.strictObject({
    id: editorialSymbol,
    description: z.string().max(320).refine(text => !/[\x00-\x1f\x7f-\x9f]/u.test(text)),
  })).min(1).max(195),
}).refine(value => new Set(value.roles.map(role => role.id)).size === value.roles.length, 'Editorial role IDs must be distinct')
export type EditorialVocabulary = z.infer<typeof vocabularySchema>

export const defaultVocabulary = vocabularySchema.parse(historical)
export const sameVocabulary = (a: EditorialVocabulary, b: EditorialVocabulary) =>
  a.id === b.id && a.version === b.version && a.roles.length === b.roles.length
  && a.roles.every((role, i) => role.id === b.roles[i].id && role.description === b.roles[i].description)
export const roleIds = (vocabulary: EditorialVocabulary) => vocabulary.roles.map(role => role.id)
