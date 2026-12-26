import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { FormalRenderAPI } from '../../api/formal-render'
import { ConfirmedClipEdit } from './ConfirmedClipEdit'
import { contentHash, projectId, revisionId, timelineId } from './types'

const head = {
  projectId: projectId('project'), timelineId: timelineId('timeline'),
  revisionId: revisionId('revision'), contentHash: contentHash('A'.repeat(43) + '='),
}
const digest = '7'.repeat(64)
const confirm = () => screen.findByRole('button', { name: 'Confirm suggestion batch' })

function panel(expectedShotLabelVersion?: number, onConflict?: () => void) {
  const verifyBasis = vi.fn().mockResolvedValue(undefined)
  render(<ConfirmedClipEdit edit="suggestion batch" tenant="tenant" head={head} disabled={false}
    access={{ blocked: false, canStart: () => true, claim: () => true, release: vi.fn() }}
    onConflict={onConflict} inputIdentity="reviewed" readback={vi.fn().mockResolvedValue(head)} onAccepted={vi.fn()}
    draft={() => ({ step: { definitionId: 'timeline.delete', target: { clipId: 'clip' } }, ranges: ['Reviewed cut'] })}
    verifyBasis={verifyBasis} expectedShotLabelVersion={expectedShotLabelVersion}>Reviewed suggestions</ConfirmedClipEdit>)
  return verifyBasis
}

afterEach(() => { cleanup(); vi.restoreAllMocks() })

it('freezes the saved label version in Preview and Apply, including exact retry without a new label read', async () => {
  const preview = vi.spyOn(FormalRenderAPI, 'previewBatch').mockResolvedValue({ batchDigest: digest, steps: [] })
  const apply = vi.spyOn(FormalRenderAPI, 'commitBatch').mockRejectedValueOnce(new Error('Lost receipt')).mockResolvedValue(head)
  const verify = panel(1)
  fireEvent.click(screen.getByRole('button', { name: 'Preview suggestion batch' }))
  fireEvent.click(await confirm())
  const retry = await screen.findByRole('button', { name: 'Retry confirmed suggestion batch' })
  expect(preview.mock.calls[0][2]).toMatchObject({ expectedShotLabelVersion: 1, baseRevisionId: head.revisionId, baseContentHash: head.contentHash })
  expect(apply.mock.calls[0].slice(0, 5)).toEqual(['tenant', head.projectId, preview.mock.calls[0][2], head.revisionId, digest])
  expect(verify).toHaveBeenCalledTimes(3)
  fireEvent.click(retry)
  await waitFor(() => expect(apply).toHaveBeenCalledTimes(2))
  expect(apply.mock.calls[1].slice(0, 5)).toEqual(apply.mock.calls[0].slice(0, 5))
  expect(verify).toHaveBeenCalledTimes(3)
})

it('clears Confirm and asks for template replanning on the authoritative saved-label conflict', async () => {
  vi.spyOn(FormalRenderAPI, 'previewBatch').mockResolvedValue({ batchDigest: digest, steps: [] })
  vi.spyOn(FormalRenderAPI, 'commitBatch').mockRejectedValue({ response: { status: 409, data: { errorCode: 'SHOT_LABEL_VERSION_CHANGED' } } })
  panel(1)
  fireEvent.click(screen.getByRole('button', { name: 'Preview suggestion batch' }))
  fireEvent.click(await confirm())
  expect((await screen.findByRole('alert')).textContent).toContain('Saved shot labels changed. Plan the editorial template again and Preview.')
  expect(screen.queryByRole('button', { name: 'Confirm suggestion batch' })).toBeNull()
  expect(screen.queryByRole('button', { name: 'Retry confirmed suggestion batch' })).toBeNull()
})

it('reads the latest head after a conflict and never reuses the rejected confirmation', async () => {
  const saveDraft = vi.fn()
  vi.spyOn(FormalRenderAPI, 'previewBatch').mockResolvedValue({ batchDigest: digest, steps: [] })
  const apply = vi.spyOn(FormalRenderAPI, 'commitBatch').mockRejectedValue({ response: { status: 409 } })
  panel(undefined, saveDraft)
  fireEvent.click(screen.getByRole('button', { name: 'Preview suggestion batch' }))
  fireEvent.click(await confirm())
  expect((await screen.findByRole('alert')).textContent).toContain('Current HEAD is revision')
  expect(saveDraft).toHaveBeenCalledTimes(1)
  expect(apply).toHaveBeenCalledTimes(1)
  expect(screen.queryByRole('button', { name: 'Confirm suggestion batch' })).toBeNull()
  expect(screen.queryByRole('button', { name: 'Retry confirmed suggestion batch' })).toBeNull()
})

it.each(['timeline.trim','timeline.clip.picture-source.replace'])('checks exact %s receipts despite an identical result hash',async definitionId=>{
  const { versionlessApi }=await import('../../api/app/versionless-api')
  const post=vi.spyOn(versionlessApi,'post')
  const body={batchId:'reviewed',baseRevisionId:'base',baseContentHash:'original',
    operations:[{definitionId,target:{clipId:'clip'}}]} as Parameters<typeof FormalRenderAPI.commitBatch>[2]
  const receipt={status:'APPLIED',newRevisionId:'child',newContentHash:'approved',targetRefId:'main',
    baseRevisionId:'base',parentRevisionId:'base',batchId:'reviewed',batchDigest:digest}
  const send=()=>FormalRenderAPI.commitBatch('tenant','project',body,'base',digest,undefined,'approved')
  for(const changed of [{batchId:'unrelated'},{batchDigest:'6'.repeat(64)},{baseRevisionId:'different'},
    {targetRefId:'other'},{parentRevisionId:'advanced'},{newRevisionId:'base'},{newContentHash:'other'},{status:'NO_OP'}]){
    post.mockResolvedValueOnce({data:{...receipt,...changed}})
    await expect(send()).rejects.toThrow('BATCH_RECEIPT_SCOPE_MISMATCH')
  }
  post.mockResolvedValueOnce({data:receipt})
  await expect(send()).resolves.toEqual({revisionId:'child',contentHash:'approved'})
})

it.each(['picture update','range'])('isolates %s pending intent by session and branch and points to history',async edit=>{
  const auth=await import('../../auth/oidcClient')
  const current=vi.spyOn(auth,'getOidcSessionKey').mockResolvedValue('replacement-session')
  const rangeScope='subject-project'
  const body={operations:[{definitionId:edit==='range'?'timeline.trim':'timeline.clip.picture-source.replace'}],batchId:'reviewed'}
  const entry='range-request-v1:'+JSON.stringify(['original-session',rangeScope])
  sessionStorage.setItem(entry,JSON.stringify({tenant:'tenant',project:'project',digest,body,candidate:'candidate'}))
  const claim=vi.fn(()=>true)
  const page=(refId?:string)=>render(<ConfirmedClipEdit edit={edit} tenant="tenant" head={head} refId={refId} disabled={false}
    draft={null} rangeScope={rangeScope} rangeLabels={{unknown:'pending',verified:'done',preview:'preview',retry:'retry',cancel:'cancel',result:'result'}}
    access={{blocked:false,canStart:()=>true,claim,release:vi.fn()}} readback={vi.fn()} onAccepted={vi.fn()}
    inputIdentity="identity">Editor</ConfirmedClipEdit>)
  try{
    const other=page()
    await screen.findByText(/Check revision history/)
    expect(claim).not.toHaveBeenCalled()
    other.unmount()
    current.mockResolvedValue('original-session')
    const fork=page('another-branch')
    await screen.findByText(/Check revision history/)
    expect(claim).not.toHaveBeenCalled()
    fork.unmount()
    page()
    await screen.findByText('pending')
    expect(claim).toHaveBeenCalledTimes(1)
  }finally{sessionStorage.removeItem(entry)}
})
