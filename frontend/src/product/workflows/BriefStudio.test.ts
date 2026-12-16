import { expect, it } from 'vitest'
import { briefGraph, compareParagraphs } from './BriefStudio'

it('routes the same typed read to both named observations without preparing a timeline write', () => {
  const graph = briefGraph('Morning', 'News', 'Film')
  expect(graph.parameters.map((p) => p.type)).toEqual(['SourceMark'])
  const [, read, ...outputs] = graph.nodes
  expect(read.configValues.bindings?.source.key).toBe(
    graph.parameters[0].parameterId,
  )
  expect(
    outputs.map((step) => [
      step.name,
      step.nodeType,
      step.configValues.bindings?.evidence.key,
    ]),
  ).toEqual([
    ['News', 'RETURN_MARK', read.nodeId],
    ['Film', 'RETURN_MARK', read.nodeId],
  ])
  expect(graph.edges.map((edge) => edge.targetNodeId)).toEqual(
    [read, ...outputs].map((n) => n.nodeId),
  )
})

it('keeps repeated occurrences aligned across interior and edge edits', () => {
  const head = ['a', 'same', 'peer', 'same', 'end']
  const draft = ['a', 'same', 'same', 'end']
  const diff = compareParagraphs(head, draft)
  expect(diff.filter((row) => row.kind !== 'Kept')).toEqual([
    { kind: 'Removed', from: 2, to: 2 },
  ])
  expect(compareParagraphs(draft, head)[2]).toEqual({ kind: 'Added', to: 2 })
  expect(
    compareParagraphs(head, head.slice(1).concat('tail')).map(
      (row) => row.kind,
    ),
  ).toEqual(['Removed', 'Kept', 'Kept', 'Kept', 'Kept', 'Added'])
})

it('can restore a peer append without replacing the preceding local edit', () => {
  expect(compareParagraphs(['one', 'two', 'peer'], ['one', 'mine'])).toEqual([
    { from: 0, to: 0, kind: 'Kept' },
    { from: 1, to: 1, kind: 'Changed' },
    { from: 2, to: 2, kind: 'Removed' },
  ])
})
