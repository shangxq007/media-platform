import { versionlessApi } from '../app/versionless-api'

export interface SharedResourceGrantRow {
  grantId: string
  id: string
  name: string
  type: string
  sharedWithUserId: string
  sharedBy: string
  permission: string
  grantStatus: string
  status: string
  createdAt: string
}

export const SharedResourcesAdminAPI = {
  /** HISTORY adds only permitted revoked rows. An empty list can be a valid result. */
  async listGrants(tenantId?: string, includeRevoked = false): Promise<SharedResourceGrantRow[]> {
    const { data } = await versionlessApi.get('/admin/shared-resources/grants', {
      params: { tenantId, includeRevoked },
    })
    return data
  },

  /** SHARE_AUDIT_UNAVAILABLE means rollback. On transport loss, recheck before retrying. */
  async revokeGrant(grantId: string): Promise<{ grantId: string; revoked: boolean; status: string }> {
    const { data } = await versionlessApi.delete(`/admin/shared-resources/grants/${grantId}`)
    return data
  },

  /** Ordinary sharing rules apply here too. tenantId only asserts the authenticated scope. */
  async grantSharedResource(body: {
    tenantId?: string
    resourceType?: string
    resourceId: string
    resourceName?: string
    sharedWithUserId: string
    /** Omission requests READ. Reconcile an unknown response before retrying. */
    permission?: 'READ'
    sharedByUserId?: string
  }): Promise<{ grantId: string; resourceId: string; sharedWithUserId: string; permission: string; status: string }> {
    const { data } = await versionlessApi.post('/me/shared-resources/grants', body)
    return data
  },
}
