import { useEffect, useRef } from 'react'
import type { Motion, Sample, Setup } from '../../api/camera-assets'
import scene from '../../../../contracts/media/camera/depth-landmarks.v1.json'

export function CameraViews({motion,sample,setup}:{motion:Motion;sample:Sample;setup:Setup}) {
  const space=useRef<HTMLCanvasElement>(null), lens=useRef<HTMLCanvasElement>(null)
  useEffect(()=>{
    const a=space.current?.getContext('2d'), b=lens.current?.getContext('2d')
    if(!a||!b)return
    const {x,y,z}=sample.positionM, q=sample.orientation
    function turn(v:number[],inverse:boolean) {
      const d=inverse?-1:1, u=[d*q.x,d*q.y,d*q.z]
      const cross=(p:number[],r:number[])=>[p[1]*r[2]-p[2]*r[1],p[2]*r[0]-p[0]*r[2],p[0]*r[1]-p[1]*r[0]]
      const t=cross(u,v).map(n=>2*n),k=cross(u,t)
      return v.map((n,i)=>n+q.w*t[i]+k[i])
    }
    const width=480,height=270
    for(const ctx of [a,b]){ctx.fillStyle=scene.background;ctx.fillRect(0,0,width,height)}
    const world=(x:number,z:number)=>[width/2+28*x,238+16*z]
    function line(x1:number,z1:number,x2:number,z2:number,color:string) {
      if(!a)return
      const p=world(x1,z1),r=world(x2,z2)
      a.strokeStyle=color;a.beginPath();a.moveTo(p[0],p[1]);a.lineTo(r[0],r[1]);a.stroke()
    }
    for(let i=-8;i<9;i++)line(i,-14,i,1,'#304451')
    for(let i=-14;i<2;i++)line(-8,i,8,i,'#304451')
    for(const marker of scene.landmarks){
      const [sx,sy]=world(marker.positionM[0],marker.positionM[2])
      a.fillStyle=marker.color;a.beginPath();a.arc(sx,sy,4,0,2*Math.PI);a.fill()
    }
    const path=motion.translation.map(k=>k.value)
    path.slice(1).forEach((p,i)=>line(path[i].x,path[i].z,p.x,p.z,'#e9edf2'))
    const rays=[-1,1].map(sign=>turn([sign*setup.gateWidthMm/(2*sample.focalMm)*2,0,-2],false))
    for(const ray of rays)line(x,z,x+ray[0],z+ray[2],'#ffdb85')
    line(x+rays[0][0],z+rays[0][2],x+rays[1][0],z+rays[1][2],'#ffdb85')
    // Fit the exact active gate within the preview surface, preserving square pixels.
    const aspect=setup.gateWidthMm/setup.gateHeightMm
    const rw=Math.min(width,height*aspect), rh=rw/aspect
    b.fillStyle='#080d10';b.fillRect(0,0,width,height)
    b.save();b.beginPath();b.rect((width-rw)/2,(height-rh)/2,rw,rh);b.clip()
    b.fillStyle=scene.background;b.fillRect(0,0,width,height)
    const marks=scene.landmarks.map(marker=>({marker,p:turn([marker.positionM[0]-x,marker.positionM[1]-y,marker.positionM[2]-z],true)}))
    marks.sort((l,r)=>l.p[2]-r.p[2])
    for(const {p,marker} of marks) {
      const depth=-p[2];if(depth<=0.001)continue
      const fx=rw*sample.focalMm/setup.gateWidthMm,fy=rh*sample.focalMm/setup.gateHeightMm
      b.fillStyle=marker.color;b.beginPath();b.arc((width-1)/2+fx*p[0]/depth,(height-1)/2-fy*p[1]/depth,
        Math.min(4*width,fx*marker.radiusM/depth),0,2*Math.PI);b.fill()
    }
    b.restore()
  },[sample,setup,motion])
  return <div className="camera-views"><figure><canvas ref={space} width={480} height={270}/><figcaption>Top view · X right, −Z forward</figcaption></figure>
    <figure><canvas ref={lens} width={480} height={270}/><figcaption>Through camera · depth landmarks</figcaption></figure></div>
}
