import { isAxiosError } from 'axios'
import { getOidcRequestBinding, getOidcSessionKey, subscribeOidcSessionRetirement } from '../auth/oidcClient'
import { expectOidcRequestBinding } from './oidc-transport'
import { versionlessApi } from './app/versionless-api'

export type ShareIntent =
  | { action: 'CREATE'; resourceType: 'project' | 'export'; resourceId: string; sharedWithUserId: string }
  | { action: 'WITHDRAW'; grantId: string }

export interface ShareReceipt {
  action: ShareIntent['action']
  result: 'COMMITTED'
  grantId: string
  completedAt: string
}

const slot = 'sharing.pending.v1'
const endpoint = '/me/shared-resources/'
const keyFormat = /^\d{13}-[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$/

export function validOperationId(key: string) {
  return keyFormat.test(key)
}

// Only an identified write response can explain this attempt. A lookup cannot
// establish whether a previous mutation was committed.
export function sharingFeedback(error: unknown, action?: ShareIntent['action']) {
  const unknown = { message: '暂时无法确认。请用原操作号重试核对，勿重复提交。', correctable: false }
  if (!action || !isAxiosError(error) || !error.response) return unknown
  const { config, status, data } = error.response
  const creating = action === 'CREATE'
  if (config?.method !== (creating ? 'post' : 'delete')) return unknown
  const url = config.url ?? ''
  if (creating ? url !== endpoint + 'grants' : !url.startsWith(endpoint + 'grants/')) return unknown
  if (status === 400 && ((data?.status === 400 && data.errorCode === 'COMMON-400-001')
      || (creating && data?.error === 'resourceId and sharedWithUserId are required'))) {
    return { message: '本次请求参数有误，请更正输入。此前操作的结果请按原号核对。', correctable: true }
  }
  if (status === 403 && data?.status === 403 && data.errorCode === 'COMMON-403-001') {
    return { message: '本次请求权限不足，请核对操作范围。此前操作的结果请按原号核对。', correctable: true }
  }
  if (status === 409 && data?.status === 409 && data.errorCode === 'COMMON-409-001') {
    return { message: '操作号与本次内容冲突或已超出可重试期限。请保留原号核对，勿重复提交。', correctable: false }
  }
  return unknown
}

// One explicitly acknowledged operation per tab. Keep no request, receipt,
// credential, subject or grant in browser storage.
export function sharingSession(retire: () => void) {
  let revision = 0
  let closed = false
  const clear = () => {
    revision++
    sessionStorage.removeItem(slot)
  }
  const unsubscribe = subscribeOidcSessionRetirement(() => {
    clear()
    retire()
  })
  async function identity() {
    const key = await getOidcSessionKey()
    if (!key) throw Error('Sharing session unavailable')
    const bytes = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(key))
    return Array.from(new Uint8Array(bytes), b => b.toString(16).padStart(2, '0')).join('')
  }
  function current(rev: number) {
    if (closed || rev !== revision) throw Error('Superseded sharing request')
  }
  function pending(owner: string) {
    const saved = sessionStorage.getItem(slot)
    if (!saved) return null
    const [scope, key] = saved.split('/')
    if (scope === owner && validOperationId(key)) return key
    sessionStorage.removeItem(slot)
    return null
  }
  async function request(id: string, intent?: ShareIntent, replay = false): Promise<ShareReceipt> {
    const rev = ++revision
    if (!validOperationId(id)) throw Error('Invalid sharing operation ID')
    const owner = await identity()
    const binding = await getOidcRequestBinding()
    if (binding.retired || !binding.accessToken || owner !== await identity()) throw Error('Session changed')
    current(rev)
    const previous = pending(owner)
    if ((replay && !previous) || (previous && previous !== id)) throw Error('Reconcile previous operation first')
    const config = { expectedOidcBinding: expectOidcRequestBinding(binding), headers: { 'Idempotency-Key': id } }
    let response
    if (intent) {
      sessionStorage.setItem(slot, owner + '/' + id)
      if (intent.action === 'CREATE') {
        const { resourceId, resourceType, sharedWithUserId } = intent
        response = await versionlessApi.post<ShareReceipt>(endpoint + 'grants',
          { resourceId, resourceType, sharedWithUserId, permission: 'READ' }, config)
      } else {
        response = await versionlessApi.delete<ShareReceipt>(endpoint + 'grants/' + encodeURIComponent(intent.grantId), config)
      }
    } else {
      response = await versionlessApi.get<ShareReceipt>(endpoint + 'operations/' + id,
        { expectedOidcBinding: config.expectedOidcBinding })
    }
    const receipt = response.data
    if (owner !== await identity() || receipt.result !== 'COMMITTED'
        || !['CREATE', 'WITHDRAW'].includes(receipt.action)
        || typeof receipt.grantId !== 'string' || !receipt.grantId.trim()
        || typeof receipt.completedAt !== 'string' || !Number.isFinite(Date.parse(receipt.completedAt))
        || (intent?.action === 'WITHDRAW' && receipt.grantId !== intent.grantId)
        || (intent && receipt.action !== intent.action)) throw Error('Unconfirmed sharing operation')
    current(rev)
    return receipt
  }
  return {
    async resume() {
      const rev = revision
      const owner = await identity()
      current(rev)
      return pending(owner)
    },
    submit(intent: ShareIntent) {
      const key = Date.now() + '-' + crypto.randomUUID()
      const original = { ...intent }
      return {
        key,
        result: request(key, original),
        // Optional wire replay for a retained command. Never guess whether
        // an unknown operation failed. Only a committed match can be replayed.
        async replay() {
          const known = await request(key)
          if (known.action !== original.action) throw Error('Operation changed')
          return request(key, original, true)
        },
      }
    },
    // A retry after ambiguity is a safe read, never a blind second mutation.
    check: (key: string) => request(key),
    clear,
    close() {
      closed = true
      unsubscribe()
    },
  }
}
