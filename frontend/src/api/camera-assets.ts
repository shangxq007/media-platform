import { z } from 'zod'
import { cameraPin } from './storyboards'
import { sessionBoundRequest } from './oidc-transport'
import { versionlessApi } from './app/versionless-api'

const xyz=z.object({x:z.number(),y:z.number(),z:z.number()})
const rotation=xyz.extend({w:z.number()})
const setup=z.object({frameId:z.string(),scale:z.enum(['AUTHORED_METRIC','UNKNOWN_PHYSICAL_SCALE']),positionM:xyz,
  orientation:rotation,gateWidthMm:z.number(),gateHeightMm:z.number(),focalMm:z.number()})
const key=<T extends z.ZodTypeAny>(value:T)=>z.object({time:z.string(),value})
const motion=z.object({shotId:z.string(),setup:cameraPin,duration:z.string(),translation:key(xyz).array(),
  orientation:key(rotation).array(),focal:key(z.number()).array()})
const definition=z.object({title:z.string(),cameraSetup:setup.nullish(),shotMotion:motion.nullish()})
const summary=z.object({pin:cameraPin,kind:z.enum(['CAMERA_SETUP','SHOT_MOTION']),archived:z.boolean(),title:z.string()})
const asset=summary.omit({title:true}).extend({author:z.string(),definition})
const sample=z.object({time:z.string(),positionM:xyz,orientation:rotation,focalMm:z.number(),horizontalFovDeg:z.number(),verticalFovDeg:z.number()})
export type CameraPin=z.infer<typeof cameraPin>
export type CameraAsset=z.infer<typeof asset>
export type Setup=z.infer<typeof setup>
export type Motion=z.infer<typeof motion>
export type Sample=z.infer<typeof sample>
export type CameraSummary=z.infer<typeof summary>
export function cameraAssets(tenant:string, project:string) {
  const root='/tenants/'+encodeURIComponent(tenant)+'/projects/'+encodeURIComponent(project)
  const library=root+'/camera-assets'
  return {
    list:()=>sessionBoundRequest(c=>versionlessApi.get(library,c)).then(r=>summary.array().parse(r)),
    read:(id:string,v:number)=>sessionBoundRequest(c=>versionlessApi.get(library+'/'+encodeURIComponent(id)+'/versions/'+v,c)).then(r=>asset.parse(r)),
    save:(d:z.infer<typeof definition>,base?:CameraPin)=>sessionBoundRequest(c=>versionlessApi.post(library+(base?'/'+base.assetId+'/versions':''),d,
      base?{...c,headers:{'If-Match':'"'+base.version+'"'}}:c)).then(r=>asset.parse(r)),
    sample:(m:Motion,time:string,signal:AbortSignal)=>sessionBoundRequest(c=>versionlessApi.post(library+'/sample-draft',
      {definition:{title:'Preview',shotMotion:m},time},c),signal).then(r=>sample.parse(r)),
    produce:(pin:CameraPin,key:string)=>sessionBoundRequest(c=>versionlessApi.post(root+'/shot-deliveries/camera-preview',pin,
      {...c,headers:{'Idempotency-Key':key}})).then(r=>z.object({runId:z.string().uuid()}).parse(r)),
    deliveries:()=>sessionBoundRequest(c=>versionlessApi.get(root+'/shot-deliveries',c)).then(r=>z.object({deliveries:z.object({
      runId:z.string(),status:z.string(),proposed:z.object({artifactId:z.string(),contentDigest:z.string(),mediaStreamId:z.string()}).nullish(),
      request:z.object({cameraPreview:z.object({source:z.object({motionVersion:cameraPin}),surface:z.object({pin:cameraPin}).nullish()}).nullish()})}).array()}).parse(r).deliveries),
    movie:(id:string)=>sessionBoundRequest(c=>versionlessApi.get<Blob>(root+'/source-artifacts/'+encodeURIComponent(id)+'/content',{...c,responseType:'blob'})),
  }
}
