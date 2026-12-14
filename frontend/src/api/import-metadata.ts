import { versionlessApi } from './app/versionless-api'
import { isAxiosError } from 'axios'

// Only the authorized lookup can attest that the optional record is absent.
// Routing failures (including an empty 404 from a gateway) must reach the caller.
function absent(error: unknown) {
  return isAxiosError(error) && error.response?.status === 404 &&
    error.response.headers?.['x-import-metadata'] === 'absent'
}

export interface ProjectImportedMetadataSummaryDto {
  importId: string
  sourceProjectId?: string
  sourceExportId?: string
  schemaVersion?: string
  timelinePresent: boolean
  timelineOtioPresent: boolean
  renderPlanPresent: boolean
  spatialPlanPresent: boolean
  exportProfilesPresent: boolean
  effectTaxonomyPresent: boolean
  appliedEffectsPresent: boolean
  assetMappingPresent: boolean
  assetsNeedUpload: boolean
  createdAt: string
}

export interface ImportAssetMappingEntry {
  targetAssetId: string | null
  status: string
}

export interface ProjectImportedMetadataDetailDto {
  summary: ProjectImportedMetadataSummaryDto
  timeline?: unknown
  timelineOtio?: unknown
  renderPlan?: unknown
  spatialPlan?: unknown
  exportProfiles?: unknown
  effectTaxonomy?: unknown
  appliedEffects?: unknown
  assetMapping?: Record<string, ImportAssetMappingEntry>
  warnings: string[]
}

export const ImportMetadataAPI = {
  async getSummary(
    tenantId: string,
    projectId: string
  ): Promise<ProjectImportedMetadataSummaryDto | null> {
    try {
      const { data } = await versionlessApi.get(
        `/identity/tenants/${tenantId}/projects/${projectId}/import-metadata`
      )
      return data
    } catch (e: unknown) {
      if (absent(e)) return null
      throw e
    }
  },

  async getDetail(
    tenantId: string,
    projectId: string
  ): Promise<ProjectImportedMetadataDetailDto | null> {
    try {
      const { data } = await versionlessApi.get(
        `/identity/tenants/${tenantId}/projects/${projectId}/import-metadata/detail`
      )
      return data
    } catch (e: unknown) {
      if (absent(e)) return null
      throw e
    }
  },

  async getSummaryByImportId(
    tenantId: string,
    importId: string
  ): Promise<ProjectImportedMetadataSummaryDto | null> {
    try {
      const { data } = await versionlessApi.get(
        `/identity/tenants/${tenantId}/project-imports/${importId}/metadata`
      )
      return data
    } catch (e: unknown) {
      if (absent(e)) return null
      throw e
    }
  },

  async getDetailByImportId(
    tenantId: string,
    importId: string
  ): Promise<ProjectImportedMetadataDetailDto | null> {
    try {
      const { data } = await versionlessApi.get(
        `/identity/tenants/${tenantId}/project-imports/${importId}/metadata/detail`
      )
      return data
    } catch (e: unknown) {
      if (absent(e)) return null
      throw e
    }
  }
}
