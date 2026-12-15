import axios from 'axios'
import { versionlessApi } from './app/versionless-api'
import type { Project, UserBehaviorEvent, ErrorResponse, EffectPack, MyCapabilities } from '@/types'
import { getErrorMessage } from '@/utils/i18n'
import { isOidcEnabled } from '@/auth/oidcConfig'
import { sessionBoundRequest, bindOidcRequest, expectOidcRequestBinding, handleOidcResponseError } from './oidc-transport'
import { getOidcRequestBinding, subscribeOidcSessionRetirement } from '@/auth/oidcClient'
import { DEV_AUTH_TOKEN_PROXY_PATH } from './dev/dev-auth'

const api = axios.create({
  baseURL: '/api/v1',
  headers: { 'Content-Type': 'application/json' }
})

let devAuthBootstrap: Promise<void> | null = null

/** Attach dev JWT when backend runs with app.security.enabled=true and profile dev. */
export async function bootstrapDevAuth(): Promise<void> {
  if (isOidcEnabled()) return
  if (!devAuthBootstrap) {
    devAuthBootstrap = (async () => {
      const cached = localStorage.getItem('dev_access_token')
      if (cached) {
        api.defaults.headers.common.Authorization = `Bearer ${cached}`
        return
      }
      try {
        // Dev-only: go through the vite dev-server proxy, which injects X-Dev-Auth-Secret.
        // The browser never sees the secret (see src/api/dev/dev-auth.ts and vite.config.ts).
        const { data } = await axios.post(DEV_AUTH_TOKEN_PROXY_PATH, { userId: 'user-1' })
        if (data?.accessToken) {
          localStorage.setItem('dev_access_token', data.accessToken)
          api.defaults.headers.common.Authorization = `Bearer ${data.accessToken}`
        }
      } catch {
        /* security disabled or dev endpoint unavailable */
      }
    })()
  }
  await devAuthBootstrap
}

api.interceptors.request.use(async config => {
  if (isOidcEnabled()) {
    await bindOidcRequest(config)
  } else if (import.meta.env.DEV) {
    await bootstrapDevAuth()
    // Axios materializes request headers before interceptors run. Bind the
    // token to this in-flight config as well as the defaults used by later
    // requests, so a direct product deep link cannot race dev bootstrap.
    const token = localStorage.getItem('dev_access_token')
    if (token && !config.headers.Authorization) {
      config.headers.Authorization = `Bearer ${token}`
    }
  }
  return config
})

api.interceptors.response.use(
  resp => resp,
  async err => {
    const errorData = err.response?.data as ErrorResponse | undefined
    if (errorData?.errorCode) {
      errorData.message = getErrorMessage(errorData.errorCode)
    }
    await handleOidcResponseError(err)
    console.error('API error:', err.response?.status, errorData || err.message)
    return Promise.reject(err)
  }
)

type ProjectSelectionScope = Readonly<{ tenantId: string; workspaceId: string }>
type SelectableProject = Omit<Project, 'description'> & { workspaceId: string; description?: string | null }

function requireProjectScope(scope: ProjectSelectionScope) {
  if (!scope?.tenantId?.trim() || !scope.workspaceId?.trim()) throw new Error('Select a workspace first')
}

function matchesProject(project: SelectableProject, tenant: string, workspace: string) {
  return project?.tenantId === tenant && project.workspaceId === workspace && Boolean(project.id)
}

export const ProjectAPI = {
  async list(scope: ProjectSelectionScope, signal?: AbortSignal): Promise<SelectableProject[]> {
    requireProjectScope(scope)
    const { tenantId, workspaceId } = scope
    const projects = await sessionBoundRequest<SelectableProject[]>(config =>
      versionlessApi.get(`/identity/tenants/${encodeURIComponent(tenantId)}/projects`, {
        ...config, params: { workspaceId },
      }), signal)
    if (!Array.isArray(projects) || projects.some(project => !matchesProject(project, tenantId, workspaceId))) {
      throw new Error('Project list does not match the active workspace')
    }
    return projects
  },
  async get(id: string, scope: ProjectSelectionScope, signal?: AbortSignal): Promise<SelectableProject> {
    requireProjectScope(scope)
    const { tenantId, workspaceId } = scope
    const project = await sessionBoundRequest<SelectableProject>(config =>
      versionlessApi.get(`/identity/projects/${encodeURIComponent(id)}`, { ...config, params: { workspaceId } }), signal)
    if (!matchesProject(project, tenantId, workspaceId) || project.id !== id) {
      throw new Error('Project does not match the active workspace')
    }
    return project
  },
  async create(name: string, description?: string): Promise<Project> {
    const { data } = await api.post('/projects', { name, description })
    return data
  }
}

export { DeliveryAPI } from './delivery'
export type { Delivery, CreateDelivery } from './delivery'


export { TimelineSyncAPI } from './timelineSync'
export { TimelineRevisionAPI } from './timelineRevision'
export type {
  TimelineSyncPushResponse,
  TimelineSyncPullResponse,
  TimelineSyncSyncResponse
} from './timelineSync'

export const AnalyticsAPI = {
  async trackEvent(userId: string, eventType: string, action?: string, resourceType?: string, metadata?: Record<string, string>): Promise<UserBehaviorEvent> {
    const { data } = await api.post('/analytics/events', {
      userId, eventType, action, resourceType, metadata
    })
    return data
  },
  async getProfile(userId: string) {
    const { data } = await api.get(`/analytics/profiles/${userId}`)
    return data
  },
  async getHabits(userId: string) {
    const { data } = await api.get(`/analytics/habits/${userId}`)
    return data
  }
}

// -------------------------------------------------------------------------
// Prompt 44: Cost, Entitlement, Anomaly API clients
// -------------------------------------------------------------------------

export const EffectPackAPI = {
  async list(): Promise<EffectPack[]> {
    const { data } = await versionlessApi.get('/effect-packs')
    return data
  },
  async get(packId: string, version: string): Promise<EffectPack> {
    const { data } = await api.get(`/effect-packs/${packId}/versions/${version}`)
    return data
  },
  async create(pack: EffectPack): Promise<EffectPack> {
    const { data } = await api.post('/effect-packs', pack)
    return data
  },
  async update(packId: string, version: string, pack: EffectPack): Promise<EffectPack> {
    const { data } = await api.put(`/effect-packs/${packId}/versions/${version}`, {
      name: pack.name,
      description: pack.description,
      author: pack.author,
      compatibility: pack.compatibility,
      allowedTiers: pack.allowedTiers,
      effects: pack.effects
    })
    return data
  },
  async remove(packId: string, version: string): Promise<void> {
    await api.delete(`/effect-packs/${packId}/versions/${version}`)
  }
}

export const EntitlementAPI = {
  async getCapabilities(): Promise<MyCapabilities> {
    return sessionBoundRequest(config => versionlessApi.get('/entitlements/me/capabilities', config))
  },
  async validateExport(
    preset: string,
    outputFormat: string,
    estimatedDurationSeconds?: number,
    options?: { effectKeys?: string[]; timelineJson?: string }
  ) {
    const { data } = await api.post('/render/export/validate', {
      preset,
      outputFormat,
      estimatedDurationSeconds,
      effectKeys: options?.effectKeys,
      timelineJson: options?.timelineJson,
    })
    return data
  }
}

export const CostAPI = {
  async getBudgetStatus(tenantId: string) {
    const { data } = await api.get(`/billing/tenants/${tenantId}/budget`)
    return data
  },
  async estimateCost(providerKey: string, preset: string, outputFormat: string, durationSeconds: number) {
    const { data } = await api.post('/billing/cost/estimate', {
      providerKey, preset, outputFormat, durationSeconds
    })
    return data
  }
}

export const UsageAlertAPI = {
  async getAlerts(tenantId: string, userId: string) {
    const { data } = await api.get(`/audit/usage-alerts`, {
      params: { tenantId, userId }
    })
    return data
  },
  async getRiskProfile(tenantId: string, userId: string) {
    const { data } = await api.get(`/audit/risk-profile`, {
      params: { tenantId, userId }
    })
    return data
  }
}

export { PromptAPI } from './prompt'
export { PublicationReadAPI } from './publish'
export type {
  PublicationAccountDto,
  PublicationDetailRequest,
  PublicationListRequest,
  PublicationPostDto,
  PublicationPostListDto,
} from './publish'

// Canonical typed application boundary backed by the private shared transport.
export { platformClient } from '../foundation/platformClient'
export type {
  PlatformClient,
  PublicationReadSource,
  ProjectSummary as PlatformProjectSummary,
  WorkspaceHomeProjection,
  WorkspaceSummary,
} from '../foundation/platformClient'

export default api

export { FormalRenderAPI } from './formal-render'
export type { RenderIntent, IncrementalIntent, ClipEdit, RenderResult } from './formal-render'
