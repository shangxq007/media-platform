import type { PromptTemplate, PromptTemplateVersion } from '../types'
import api from './versioned-client'
import { versionlessApi } from './app/versionless-api'

// Match the explicit Web/MCP name and Web category character set without altering the input.
function hasTemplateText(value: unknown): value is string {
  return typeof value === 'string' && Array.from(value).some(ch => {
    const cp = ch.charCodeAt(0)
    return !((cp >= 9 && cp <= 13) || (cp >= 0x1c && cp <= 0x20) ||
      (cp >= 0x2000 && cp <= 0x200a) ||
      [0xa0, 0x1680, 0x2028, 0x2029, 0x202f, 0x205f, 0x3000, 0xfeff].includes(cp))
  })
}

function condition(revision: string) {
  if (typeof revision !== 'string' || !/^[0-9a-f]{64}$/.test(revision)) {
    throw new TypeError('缺少有效的模板修订，请读取模板并核对草稿后再提交')
  }
  return { headers: { 'X-Template-Revision': revision } }
}

export interface TemplateView {
  template: PromptTemplate
  revision: string
  body: string | null
}

export const PromptAPI = {
  async listTemplates(status?: string) {
    const params = status ? { status } : {}
    const { data } = await versionlessApi.get<PromptTemplate[]>('/prompts/templates', { params })
    return data
  },

  async getTemplate(templateId: string) {
    const { data } = await versionlessApi.get<PromptTemplate>(`/prompts/templates/${templateId}`)
    return data
  },

  async readForEdit(templateId: string): Promise<TemplateView> {
    const { data: template, headers } = await versionlessApi.get<PromptTemplate>(`/prompts/templates/${templateId}`)
    const revision = headers['x-template-revision']
    condition(revision)
    if (template.templateId !== templateId) throw new Error('读取的模板不匹配')
    const head = template.currentPromptVersion
    if (head === null) return { template, revision, body: null }
    // History is immutable. Never attach a later default body to this revision.
    const { data: version } = await versionlessApi.get<PromptTemplateVersion>(
      `/prompts/templates/${templateId}/versions/${encodeURIComponent(head)}`,
    )
    if (version.templateId !== templateId || version.promptVersion !== head) throw new Error('正文版本不匹配')
    return { template, revision, body: version.templateBody }
  },

  async createTemplate(template: {
    name: string
    description?: string
    category: string
    tags?: string[]
    owner?: string
    schemaVersion?: string
  }) {
    if (!hasTemplateText(template.name) || !hasTemplateText(template.category)) {
      throw new TypeError('请输入模板名称和分类')
    }
    const { data } = await versionlessApi.post<PromptTemplate>('/prompts/templates', template)
    return data
  },

  async updateTemplate(templateId: string, updates: {
    name?: string
    description?: string
    category?: string
    tags?: string[]
  }, revision: string) {
    const { data } = await versionlessApi.put<PromptTemplate>(`/prompts/templates/${templateId}`, updates, condition(revision))
    return data
  },

  async getVersions(templateId: string) {
    const { data } = await versionlessApi.get(`/prompts/templates/${templateId}/versions`)
    return data
  },

  async createVersion(templateId: string, version: {
    templateBody: string
    variableSchemaJson?: string
    changelog?: string
    createdBy?: string
  }, revision: string) {
    const { data } = await versionlessApi.post(`/prompts/templates/${templateId}/versions`, version, condition(revision))
    return data
  },

  async rollback(templateId: string, targetVersion: string, revision: string) {
    const { data } = await versionlessApi.post(`/prompts/templates/${templateId}/rollback`, { targetVersion }, condition(revision))
    return data
  },

  async deprecateTemplate(templateId: string, revision: string) {
    const { data } = await versionlessApi.post(`/prompts/templates/${templateId}/deprecate`, undefined, condition(revision))
    return data
  },

  async render(templateId: string, request: {
    promptVersion?: string
    variables?: Record<string, unknown>
    dryRun?: boolean
  }) {
    const { data } = await versionlessApi.post(`/prompts/templates/${templateId}/render`, request)
    return data
  },

  async validate(templateId: string) {
    const { data } = await versionlessApi.post(`/prompts/templates/${templateId}/validate`)
    return data
  },

  async analyzeRisk(request: {
    content: string
    variables?: Record<string, unknown>
    tenantId?: string
    userId?: string
    environment?: string
    category?: string
  }) {
    const { data } = await api.post('/prompts/risk/analyze', request)
    return data
  },

  async startExecution(request: {
    templateId: string
    promptVersion?: string
    tenantId?: string
    userId?: string
    modelProvider?: string
    modelName?: string
    inputVariables?: Record<string, unknown>
    relatedPromptFile?: string
    relatedManifestEntry?: string
  }) {
    const { data } = await api.post('/prompts/executions', request)
    return data
  },

  async listExecutions(templateId?: string) {
    const params = templateId ? { templateId } : {}
    const { data } = await api.get('/prompts/executions', { params })
    return data
  },

  async getExecution(executionId: string) {
    const { data } = await api.get(`/prompts/executions/${executionId}`)
    return data
  },

  async evaluateExecution(executionId: string, evaluation: {
    evaluatorUserId: string
    acceptanceCriteriaMet: boolean
    documentationUpdated: boolean
    manifestUpdated: boolean
    testsPass: boolean
    hasHighRiskChanges: boolean
    hasHumanReviewItems: boolean
    hasScopeCreep: boolean
    hasFalseClaims: boolean
  }) {
    const { data } = await api.post(`/prompts/executions/${executionId}/evaluate`, evaluation)
    return data
  },

  async completeExecution(executionId: string, outputSummary: string) {
    const { data } = await api.post(`/prompts/executions/${executionId}/complete`, { outputSummary })
    return data
  },

  async failExecution(executionId: string, errorCode: string, errorDetails?: string) {
    const { data } = await api.post(`/prompts/executions/${executionId}/fail`, { errorCode, errorDetails })
    return data
  },

  async archiveTemplate(templateId: string, revision: string) {
    const { data } = await versionlessApi.post(`/prompts/templates/${templateId}/archive`, undefined, condition(revision))
    return data
  },

  async scanFiles(fileContents: string[], fileNames: string[]) {
    const { data } = await versionlessApi.post('/prompts/files/scan', { fileContents, fileNames })
    return data
  },

  async importFile(content: string, fileName: string, owner: string) {
    const { data } = await versionlessApi.post('/prompts/files/import', { content, fileName, owner })
    return data
  },

  async validateManifest(manifest: Record<string, unknown>) {
    const { data } = await api.post('/prompts/manifest/validate', manifest)
    return data
  }
}
