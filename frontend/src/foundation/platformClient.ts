import { useWorkspaceBinding } from './workspaceSession'
import { useQuery, useQueryClient } from '@tanstack/react-query'
import { z } from 'zod'
import api from '../api/versioned-client'
import { isAxiosError } from 'axios'
import { sessionBoundRequest } from '../api/oidc-transport'
import { PublicationReadAPI, type PublicationAccountDto, type PublicationDetailRequest, type PublicationListRequest, type PublicationPostDto, type PublicationPostListDto } from '../api/publish'
import type { EffectiveAccessCatalog } from './effectiveAccess'
import { unknownAccess } from './effectiveAccess'

const ProjectSummarySchema = z.object({
  id: z.string().min(1),
  tenantId: z.string().min(1),
  workspaceId: z.string().min(1),
  name: z.string().min(1),
  description: z.string().nullish(),
  status: z.string().optional(),
  createdAt: z.string().nullish(),
})

const DashboardSchema = z.object({
  tenantId: z.string().min(1),
  scope: z.literal('WORKSPACE'),
  workspace: z.object({
    id: z.string().min(1),
    name: z.string().min(1),
    status: z.literal('ACTIVE'),
    role: z.string().optional(),
  }),
  recentProjects: z.array(ProjectSummarySchema).max(5),
  timestamp: z.string().optional(),
})

export interface WorkspaceSummary {
  readonly id: string
  readonly name: string
  readonly status?: string
}

export interface ProjectSummary {
  readonly id: string
  readonly tenantId?: string | null
  readonly name: string
  readonly description?: string | null
  readonly status?: string
  readonly createdAt?: string | null
}

export interface WorkspaceHomeProjection {
  readonly workspace: WorkspaceSummary
  readonly tenantId: string | null
  readonly recentProjects: readonly ProjectSummary[]
  readonly projectedAt?: string
}

export interface PlatformClient {
  readonly workspace: {
    getHome(workspaceId: string, signal?: AbortSignal): Promise<WorkspaceHomeProjection>
  }
  readonly project: {
    getContext(workspaceId: string, projectId: string, signal?: AbortSignal): Promise<{ tenantId: string; name: string }>
  }
  readonly effectiveAccess: {
    getCatalog(keys: readonly string[]): Promise<EffectiveAccessCatalog>
  }
  readonly publication: PublicationReadSource
}

export interface PublicationReadSource {
  readonly origin: 'platform-authenticated' | 'fixture-verification'
  readonly owner: object
  getAccounts(projectId: string, signal: AbortSignal): Promise<PublicationAccountDto[]>
  getPosts(request: PublicationListRequest, signal: AbortSignal): Promise<PublicationPostListDto>
  getPost(request: PublicationDetailRequest, signal: AbortSignal): Promise<PublicationPostDto>
}

const publicationOwner = {}

export const platformClient: PlatformClient = {
  workspace: {
    async getHome(workspaceId, signal) {
      const data = await sessionBoundRequest(config =>
        api.get('/api/me/dashboard', { baseURL: '', params: { workspaceId }, ...config }), signal)
      const parsed = DashboardSchema.parse(data)
      if (parsed.workspace.id !== workspaceId || parsed.recentProjects.some(project =>
        project.workspaceId !== workspaceId || project.tenantId !== parsed.tenantId)) {
        const mismatch = new Error('The requested Workspace is not available in the authenticated dashboard projection.')
        mismatch.name = 'WORKSPACE_SCOPE_NOT_AVAILABLE'
        throw mismatch
      }
      return {
        workspace: {
          id: parsed.workspace.id,
          name: parsed.workspace.name,
          status: parsed.workspace.status,
        },
        tenantId: parsed.tenantId,
        recentProjects: parsed.recentProjects,
        projectedAt: parsed.timestamp,
      }
    },
  },
  project: {
    async getContext(workspaceId, projectId, signal) {
      const id = encodeURIComponent
      const [workspaceResponse, projectResponse] = await Promise.all([
        api.get(`/api/workspaces/${id(workspaceId)}`, { baseURL: '', signal }),
        api.get(`/api/identity/projects/${id(projectId)}`, { baseURL: '', signal }),
      ])
      const workspace = z.object({ id: z.string().min(1), tenantId: z.string().min(1) }).parse(workspaceResponse.data)
      const project = z.object({ id: z.string().min(1), tenantId: z.string().min(1),
        workspaceId: z.string().min(1), name: z.string().min(1), status: z.literal('ACTIVE') }).parse(projectResponse.data)
      if (workspace.id !== workspaceId || project.id !== projectId || project.workspaceId !== workspaceId
        || project.tenantId !== workspace.tenantId) {
        const mismatch = new Error('Authenticated Workspace and Project scope do not match the route.')
        mismatch.name = 'WORKSPACE_SCOPE_NOT_AVAILABLE'
        throw mismatch
      }
      return { tenantId: workspace.tenantId, name: project.name }
    },
  },
  effectiveAccess: {
    async getCatalog(keys) {
      // FB-GAP-002: there is no accepted five-factor effective-access catalog.
      // The isolated adapter is deliberately fail-closed in every environment.
      return Object.fromEntries(keys.map(key => [key, unknownAccess(key)]))
    },
  },
  publication: {
    origin: 'platform-authenticated',
    owner: publicationOwner,
    getAccounts: (projectId, signal) => PublicationReadAPI.getAccounts(projectId, signal),
    getPosts: (request, signal) => PublicationReadAPI.getPosts(request, signal),
    getPost: (request, signal) => PublicationReadAPI.getPost(request, signal),
  },
}

export const platformQueryKeys = {
  workspaceHome: (workspaceId: string) => ['platform', 'workspace', workspaceId, 'home'] as const,
  effectiveAccess: (keys: readonly string[]) => ['platform', 'effective-access', ...[...keys].sort()] as const,
}

export function isWorkspaceAccessFailure(error: unknown) {
  const failure = error as { name?: string; response?: { status?: number } }
  return failure?.name === 'WORKSPACE_SCOPE_NOT_AVAILABLE' || [401, 403, 404].includes(failure?.response?.status ?? 0)
}

// Only an actual transport failure may retain an already verified view.
// Parsing, session and validation errors can also lack an HTTP response.
function isOfflineRead(error: unknown) {
  return isAxiosError(error) && error.code === 'ERR_NETWORK' && !!error.request
    && !error.response && error.request.status === 0
}

export function useWorkspaceHome(workspaceId: string, enabled = true) {
  const { binding, retired } = useWorkspaceBinding()
  const client = useQueryClient()
  const available = !retired && binding.workspaceId === workspaceId
  const query = useQuery({
    queryKey: [...platformQueryKeys.workspaceHome(workspaceId), binding.id],
    queryFn: async ({ signal, queryKey }) => {
      try {
        const data = await platformClient.workspace.getHome(workspaceId, signal)
        if (signal.aborted || binding.getSnapshot()) throw new Error('Workspace request retired')
        if (!data.tenantId || (binding.verifiedTenant && data.tenantId !== binding.verifiedTenant)) {
          const mismatch = new Error('Workspace tenant changed')
          mismatch.name = 'WORKSPACE_SCOPE_NOT_AVAILABLE'
          throw mismatch
        }
        binding.verifiedTenant = data.tenantId
        return data
      } catch (error) {
        if (!signal.aborted && !binding.getSnapshot()) {
          if (isWorkspaceAccessFailure(error)) binding.retire()
          else if (!isOfflineRead(error)) {
            // Invalidate the actual binding's value before React Query records
            // the failure. A later offline retry must have nothing to restore.
            binding.browsing = { ...binding.browsing, selectedId: null }
            client.setQueryData(queryKey, null)
          }
        }
        throw error
      }
    },
    enabled: enabled && Boolean(workspaceId) && available,
    retry: false,
    staleTime: 0,
    gcTime: 0,
  })
  const verified = available && (!query.error || isOfflineRead(query.error))
  return { ...query, data: verified ? query.data ?? undefined : undefined,
    unavailable: !available || isWorkspaceAccessFailure(query.error) }
}

export function useEffectiveAccessCatalog(keys: readonly string[]) {
  return useQuery({
    queryKey: platformQueryKeys.effectiveAccess(keys),
    queryFn: () => platformClient.effectiveAccess.getCatalog(keys),
    staleTime: 0,
  })
}
