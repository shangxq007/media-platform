import { expect, it } from 'vitest'
import { briefGraph } from './BriefStudio'

it('routes the same typed read to both named observations without preparing a timeline write', () => {
  const graph = briefGraph('Morning', 'News', 'Film')
  expect(graph.parameters.map(p => p.type)).toEqual(['SourceMark'])
  const [,read,...outputs] = graph.nodes
  expect(read.configValues.bindings?.source.key).toBe(graph.parameters[0].parameterId)
  expect(outputs.map(step => [step.name,step.nodeType,step.configValues.bindings?.evidence.key])).toEqual([
    ['News','RETURN_MARK',read.nodeId],
    ['Film','RETURN_MARK',read.nodeId],
  ])
  expect(graph.edges.map(edge => edge.targetNodeId)).toEqual([read,...outputs].map(n => n.nodeId))
})
