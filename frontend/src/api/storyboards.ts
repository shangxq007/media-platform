import { z } from 'zod'
import { sessionBoundRequest } from './oidc-transport'
import { versionlessApi } from './app/versionless-api'
const id=z.string().min(1)
const hash=z.string().regex(/^[0-9a-f]{64}$/)
const source=z.object({artifactId:id,contentDigest:hash,streamId:id})
const window=z.object({start:id,end:id})
const cameraPoint=z.object({x:z.number().int(),y:z.number().int(),z:z.number().int()})
const camera=z.object({format:z.literal('camera-shot.v1'),shotId:id,startMm:cameraPoint,endMm:cameraPoint,horizontalFovMillidegrees:z.number().int(),duration:id})
export const cameraPin=z.object({assetId:z.string().uuid(),version:z.number().int().positive(),contentDigest:hash})
const shot=z.object({shotId:id,subject:z.string(),action:z.string(),framing:z.string(),motion:z.string(),duration:id.nullish(),
  keywords:z.string().array(),references:source.array(),constraints:z.object({key:id,priority:z.enum(['REQUIRED','PREFERRED']),value:id}).array(),camera:camera.nullish(),motionVersion:cameraPin.optional()})
const observed=z.object({revisionId:id,revisionDigest:id,clipId:id})
const generationEvidence=z.object({admission:z.object({resultId:id,seed:z.number(),request:z.object({motion:cameraPin,modality:z.enum(['IMAGE','VIDEO'])}).passthrough()}),
  effective:z.any(),requestDigest:hash,capabilityVersion:id,profileDigest:hash,maximumAttempts:z.number().int()})
const candidateProduction=z.object({deliveryRunId:id.nullish(),renditionPass:id.nullish(),cameraVersion:hash.nullish(),generation:generationEvidence.nullish()}).nullish()
const candidate=z.object({id,shotId:id,intentVersion:hash,source,usable:window,label:z.string(),observedPlacement:observed.nullish(),production:candidateProduction,
  sourceMark:cameraPin.nullish(),occurrenceId:id.nullish()})
const environment=z.object({id,name:z.string(),description:z.string(),surfaceScene:cameraPin.nullish()})
const panel=z.object({id,notes:z.string(),reference:source.nullish(),localTime:id.nullish()})
const card=z.object({id,sceneId:id.nullish(),shotId:id.nullish(),notes:z.string(),plannedDuration:id.nullish(),reference:source.nullish(),environmentId:id.nullish(),
  panels:panel.array(),referenceProduction:candidateProduction})
const draft=z.object({title:z.string(),script:z.string(),environments:environment.array(),scenes:z.object({id,title:z.string(),text:z.string()}).array(),shots:shot.array(),candidates:candidate.array(),cards:card.array()})
const version=z.object({boardId:id,version:z.number().int(),author:id,contentDigest:hash,draft})
const summary=z.object({boardId:id,currentVersion:z.number().int(),title:z.string(),archived:z.boolean()})
const evidence=z.object({id,version:hash,source,usable:window,workflowRuns:id.array(),observedPlacement:observed.nullish(),cameraVersion:hash.nullish(),renditionPass:id.nullish(),sourceMark:cameraPin.nullish(),occurrenceId:id.nullish(),generation:generationEvidence.nullish()})
const resolved=z.object({format:z.literal('resolved-shot.v1'),manifestDigest:hash,boardId:id,boardVersion:z.number().int(),boardDigest:hash,shotId:id,intentVersion:hash,
  cameraVersion:hash.nullish(),intent:shot,narrativeScenes:z.object({id,title:z.string(),text:z.string()}).array(),occurrences:card.array(),environments:environment.array(),candidates:evidence.array(),requirements:z.object({key:id,value:id,priority:id,fidelity:id}).array()})
export const boardPin=z.object({boardId:id,version:z.number().int(),contentDigest:hash,mode:z.enum(['CURRENT','PINNED_HISTORY'])})
const binding=z.object({slot:z.string(),clipId:id,artifactId:id,contentDigest:id,streamId:id})
const queryEvidence=z.object({query:z.string(),queryDigest:hash,indexDigest:hash,method:id,indexVersion:id,decisionPolicy:id,textModelRevision:hash,ordinal:z.number().int(),nativePts:id,
  frameStart:id,frameEnd:id,rgbSha256:hash,cosine:z.number(),confidenceZ:z.number()})
export const boardAdoption=z.object({board:boardPin,trackId:id,timelineStart:id,audioTrackId:id.nullish(),omitted:id.array(),
  selections:z.object({occurrenceId:id,candidateId:id,candidateVersion:hash,trim:window,audioStreamId:id.nullish(),replace:binding.nullish()}).array()})
const use=z.object({revisionId:id,trackId:id,clipId:id,status:id,proposalId:id,proposalVersion:z.number(),board:boardPin,occurrenceId:id,shotId:id,
  intentVersion:hash,candidateId:id,candidateVersion:hash,sourceMark:cameraPin.nullish(),queryEvidence:queryEvidence.nullish(),generation:generationEvidence.nullish(),
  originalSource:window,currentSource:window,adoptionRevision:id,batchDigest:id,adoptedSource:source,adoptedClipId:id})
const impact=z.object({currentBoardVersion:z.number(),currentBoardDigest:hash,
  currentBinding:z.enum(['BOUND','UNASSIGNED','REMOVED']),currentShotId:id.nullish(),currentIntentVersion:hash.nullish(),latestAdoptedShotVersion:hash.nullish(),
  availableCandidates:z.object({id,version:hash,change:z.enum(['ARRIVED','REVISED','NEWLY_RELEVANT','RETAINED'])}).array(),changes:id.array(),additionalCandidates:id.array(),currentCandidateVersion:hash.nullish(),currentCandidateSource:source.nullish(),review:id,mediaFeasibility:id})
const positiveInteger=z.number().int().positive()
const traversal=z.discriminatedUnion('kind',[
  z.object({kind:z.literal('CONSTANT_RATE'),rate:z.object({numerator:positiveInteger,denominator:positiveInteger}).strict(),
    direction:z.enum(['FORWARD','REVERSE'])}).strict(),
  z.object({kind:z.literal('FREEZE'),sourcePosition:z.string().regex(/^(0|[1-9][0-9]*\/[1-9][0-9]*)$/)}).strict(),
])
const placementTrace=z.object({trackId:id,clipId:id,membership:id,lineage:id,artifactId:z.string().nullish(),sourceDigest:z.string().nullish(),streamId:id.nullish(),
  sourceRange:window,placement:window,laterAssociations:z.object({boardId:id,boardVersion:z.number(),boardDigest:hash,shotId:id,intentVersion:hash,candidateId:id,candidateVersion:hash,
    occurrenceId:id.nullish(),sourceMark:cameraPin.nullish(),queryEvidence:queryEvidence.nullish(),generation:generationEvidence.nullish()}).array(),mapping:traversal,adoption:use.nullish(),impact:impact.nullish()})
const trace=z.object({projectId:id,revisionId:id,revisionDigest:id,pictures:placementTrace.array()})
export type Trace=z.infer<typeof trace>
export type PlacementOrigin={adoption:BoardUse;impact:z.infer<typeof impact>}
export type BoardDraft=z.infer<typeof draft>
export type BoardVersion=z.infer<typeof version>
export type BoardSummary=z.infer<typeof summary>
export type ResolvedShot=z.infer<typeof resolved>
export type BoardAdoption=z.infer<typeof boardAdoption>
export type BoardUse=z.infer<typeof use>
export type Source=z.infer<typeof source>
export function storyboardLibrary(tenant:string,project:string) {
  const root='/tenants/'+encodeURIComponent(tenant)+'/projects/'+encodeURIComponent(project)+'/storyboards'
  const get=(url:string)=>sessionBoundRequest(c=>versionlessApi.get(root+url,c))
  const post=(url:string,data:unknown,match?:number)=>sessionBoundRequest(c=>versionlessApi.post(root+url,data,match===undefined?c:{...c,headers:{'If-Match':'"'+match+'"'}}))
  const path=(board:string,v:number)=>'/'+encodeURIComponent(board)+'/versions/'+v
  return {
    deliveries:()=>sessionBoundRequest(c=>versionlessApi.get('/tenants/'+encodeURIComponent(tenant)+'/projects/'+encodeURIComponent(project)+'/shot-deliveries',c))
      .then(v=>z.object({deliveries:z.object({runId:id,proposed:z.object({artifactId:id,contentDigest:hash,mediaStreamId:id}).transform(p=>({artifactId:p.artifactId,contentDigest:p.contentDigest,streamId:p.mediaStreamId})).nullish()}).array()}).parse(v).deliveries),
    list:()=>get('').then(v=>summary.array().parse(v)),
    read:(id:string,v:number)=>get(path(id,v)).then(v=>version.parse(v)),
    shot:(board:string,v:number,shot:string)=>get(path(board,v)+'/shots/'+encodeURIComponent(shot)).then(v=>resolved.parse(v)),
    archive:(board:BoardVersion)=>post('/'+encodeURIComponent(board.boardId)+'/archive',undefined,board.version).then(v=>summary.parse(v)),
    save:(d:BoardDraft,base?:BoardVersion)=>post(base?'/'+encodeURIComponent(base.boardId)+'/versions':'',d,base?.version).then(v=>version.parse(v)),
    trace:(revision:string)=>get('/trace/'+encodeURIComponent(revision)).then(v=>trace.parse(v)),
    uses:(revision:string)=>get('/uses/'+encodeURIComponent(revision)).then(v=>use.array().parse(v)),
  }
}
