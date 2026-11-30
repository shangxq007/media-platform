// A small synthetic registry response for editor tests. Production always reads the project API.
import { readVideoTransitionCatalog } from '../../../api/app/transition-catalog'

const field = (required = true, allowedValues?: string[]) => ({ type: 'string', required, allowedValues })
function entry(id: string, label: string, directions?: string[], curves?: string[], fixedParameters = {}) {
  const stem = 'timeline.transition.' + id
  const operation = (action: string, target: string, parameters: object) => ({
    id: stem + '.' + action, lifecycle: 'ACTIVE', version: action !== 'create' && id === 'cross-dissolve' ? '2.0' : '1.0',
    target, parameters,
  })
  const settings = {
    duration: field(),
    ...(directions && { direction: field(true, directions) }),
    ...(curves && { curve: field(true, curves) }),
  }
  return { kind: 'TRANSITION', definitionId: 'video.' + id, format: '1.0', executionCheck: 'REVISION_FEASIBILITY',
    transition: { label, media: 'VIDEO', constraints: ['Exact source handles'], fixedParameters,
      defaults: { duration: '1/1', ...(directions && { direction: directions[0] }), ...(curves && { curve: curves[0] }) },
      create: operation('create', 'CLIP_SCOPE', { transitionId: field(), incomingClipId: field(), ...settings }),
      update: operation('update', 'TRANSITION', settings),
      delete: operation('delete', 'TRANSITION', {}),
    } }
}

const h = ['LEFT_TO_RIGHT', 'RIGHT_TO_LEFT']
const v = ['TOP_TO_BOTTOM', 'BOTTOM_TO_TOP']
const curves = ['LINEAR', 'SMOOTHSTEP']
export const sampleCatalog = readVideoTransitionCatalog([
  entry('cross-dissolve', 'Cross-dissolve', undefined, undefined, { curve: 'LINEAR' }),
  entry('wipe-left-to-right', 'Left-to-right wipe', undefined, undefined, { curve: 'LINEAR', direction: 'LEFT_TO_RIGHT' }),
  entry('horizontal-wipe', 'Horizontal wipe', h, undefined, { curve: 'LINEAR' }),
  entry('vertical-wipe', 'Vertical wipe', v, undefined, { curve: 'LINEAR' }),
  entry('wipe-easing', 'Wipe with easing', [...h, ...v], curves),
  entry('horizontal-push', 'Horizontal push', ['LEFT', 'RIGHT'], curves),
  entry('vertical-push', 'Vertical push', ['UP', 'DOWN'], curves),
])
