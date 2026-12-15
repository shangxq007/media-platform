import api from './versioned-client'
import { versionlessApi } from './app/versionless-api'
import type {
  NavigationProfile,
  RouteVisibilityDecision,
  NavigationPreviewRequest,
  FrontendRouteDefinition,
  RouteDefinitionCreateRequest,
  RouteDefinitionUpdateRequest,
  NavigationPolicy
} from '@/types/routing'

export const NavigationClient = {
  async getNavigation(): Promise<NavigationProfile> {
    const { data } = await versionlessApi.get('/me/navigation')
    return data
  },

  async getRoutes(): Promise<RouteVisibilityDecision[]> {
    const { data } = await versionlessApi.get('/me/routes')
    return data
  },

  async previewNavigation(request: NavigationPreviewRequest): Promise<NavigationProfile> {
    const { data } = await api.post('/navigation/preview', request)
    return data
  }
}

export const RouteManagementClient = {
  async listRoutes(): Promise<FrontendRouteDefinition[]> {
    const { data } = await api.get('/admin/navigation/routes')
    return data
  },

  async createRoute(request: RouteDefinitionCreateRequest): Promise<FrontendRouteDefinition> {
    const { data } = await api.post('/admin/navigation/routes', request)
    return data
  },

  async updateRoute(routeKey: string, request: RouteDefinitionUpdateRequest): Promise<FrontendRouteDefinition> {
    const { data } = await api.put(`/admin/navigation/routes/${routeKey}`, request)
    return data
  },

  async disableRoute(routeKey: string): Promise<void> {
    await api.post(`/admin/navigation/routes/${routeKey}/disable`)
  },

  async enableRoute(routeKey: string): Promise<void> {
    await api.post(`/admin/navigation/routes/${routeKey}/enable`)
  },

  async previewNavigation(request: NavigationPreviewRequest): Promise<NavigationProfile> {
    const { data } = await api.post('/admin/navigation/preview', request)
    return data
  },

  async listPolicies(): Promise<NavigationPolicy[]> {
    const { data } = await api.get('/admin/navigation/policies')
    return data
  }
}
