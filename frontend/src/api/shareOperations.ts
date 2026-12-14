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
    if (scope === owner && keyFormat.test(key)) return key
    sessionStorage.removeItem(slot)
    return null
  }
  async function request(id: string, intent?: ShareIntent, replay = false): Promise<ShareReceipt> {
    const rev = ++revision
    if (!keyFormat.test(id)) throw Error('Invalid sharing operation ID')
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
        || !['CREATE', 'WITHDRAW'].includes(receipt.action) || !receipt.grantId || !receipt.completedAt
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
