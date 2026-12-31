import api from '../index'

export interface QuotaBucket {
  key?: string
  limit?: number
  used?: number
  remaining?: number
  unit?: string
}

export interface TenantUsage {
  tenantId?: string
  renderMinutes?: number
  storageGb?: number
  apiCalls?: number
  period?: string
}

export const QuotaBillingAPI = {
  async getQuota(tenantId: string): Promise<QuotaBucket[]> {
    const { data } = await api.get(`/tenants/${tenantId}/quota`)
    return data
  },
  async getUsage(tenantId: string): Promise<TenantUsage> {
    const { data } = await api.get(`/tenants/${tenantId}/usage`)
    return data
  },
  async resetQuota(tenantId: string): Promise<void> {
    await api.post(`/tenants/${tenantId}/quota/reset`)
  },
}
