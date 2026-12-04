import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import * as service from '../../api/camera-assets'
import { CameraWorkbench } from './CameraWorkbench'
import type { CameraAsset } from '../../api/camera-assets'

vi.mock('./CameraViews',()=>({CameraViews:()=>null}))
const xyz={x:0,y:0,z:0}, orientation={...xyz,w:1}
const station:CameraAsset={kind:'CAMERA_SETUP',pin:{assetId:'setup',version:1,contentDigest:'a'},definition:{
  title:'Camera A',cameraSetup:{frameId:'stage',scale:'AUTHORED_METRIC',positionM:xyz,orientation,gateWidthMm:36,gateHeightMm:20.25,focalMm:35}},author:'owner',archived:false}
const motion:CameraAsset={...station,kind:'SHOT_MOTION',pin:{assetId:'motion',version:1,contentDigest:'b'},definition:{
  title:'Motion A',shotMotion:{shotId:'one',duration:'3/1',setup:station.pin,translation:[],orientation:[],focal:[]}}}
const sample={time:'0',positionM:xyz,orientation,focalMm:35,horizontalFovDeg:54,verticalFovDeg:32}
const rows=[station,motion].map(v=>({...v,title:v.definition.title}))
function fixture(){
  const api={list:vi.fn(async()=>rows),read:vi.fn(async(id:string)=>id==='setup'?station:motion),
    save:vi.fn<ReturnType<typeof service.cameraAssets>['save']>(),sample:vi.fn(async()=>sample),movie:vi.fn(),deliveries:vi.fn(),produce:vi.fn()}
  vi.spyOn(service,'cameraAssets').mockReturnValue(api)
  const protect=vi.fn()
  render(<CameraWorkbench tenant="tenant" project="project" shotId="one" binding={motion.pin} bind={vi.fn()} protect={protect}/>)
  return {api,protect}
}
const field=(name:string)=>screen.getByLabelText(name) as HTMLInputElement
const button=(name:string)=>screen.getByRole('button',{name,exact:true}) as HTMLButtonElement
const change=(name:string,value:string)=>fireEvent.change(field(name),{target:{value}})
afterEach(()=>{cleanup();vi.restoreAllMocks()})

it.each(['success','failure'])('ignores late detail %s after cancelling selection and editing the old motion',async outcome=>{
  const {api,protect}=fixture()
  await screen.findByLabelText('Sampled camera')
  let resolve!: (v:CameraAsset)=>void,reject!: (e:Error)=>void
  api.read.mockReturnValueOnce(new Promise((yes,no)=>{resolve=yes;reject=no}))
  change('Camera asset','setup')
  expect(field('Motion name').closest('fieldset')?.disabled).toBe(true)
  fireEvent.click(button('Cancel camera load'))
  change('Motion name','Retained')
  change('Key value','0.37, 0, 0')
  await act(async()=>{if(outcome==='success')resolve(station);else reject(Error('read failed'))})
  expect(field('Motion name').value).toBe('Retained')
  expect(field('Key value').value).toBe('0.37, 0, 0')
  expect(button('Save motion').disabled).toBe(true)
  expect(protect).toHaveBeenLastCalledWith(true)
  expect(api.produce).not.toHaveBeenCalled()
})
it('keeps independent drafts, a confirmed receipt and the original setup pin during a catalogue failure',async()=>{
  const {api}=fixture()
  await screen.findByLabelText('Sampled camera')
  change('Motion name','Move later');change('Setup name','New lens')
  const updated={...station,pin:{...station.pin,version:2,contentDigest:'c'},definition:{...station.definition,title:'New lens'}}
  api.save.mockResolvedValueOnce(updated)
  api.list.mockRejectedValueOnce(Error('offline'))
  fireEvent.click(button('Save setup'))
  await screen.findByText('Saved setup v2',{selector:'p[role="status"]'})
  expect(field('Motion name').value).toBe('Move later')
  expect(button('Save motion').disabled).toBe(false)
  change('Setup name','Still editing')
  fireEvent.click(button('Retry camera list'))
  await waitFor(()=>expect(screen.queryByText('Retry camera list')).toBeNull())
  expect(api.save).toHaveBeenCalledTimes(1)
  expect(field('Setup name').value).toBe('Still editing')
  fireEvent.click(button('Discard setup edits'))
  expect(field('Setup name').value).toBe('New lens')
  expect(field('Motion name').value).toBe('Move later')
  api.save.mockResolvedValueOnce({...motion,definition:{...motion.definition,title:'Move later'}})
  fireEvent.click(button('Save motion'))
  await waitFor(()=>expect(api.save).toHaveBeenLastCalledWith({title:'Move later',shotMotion:motion.definition.shotMotion},motion.pin))
})
