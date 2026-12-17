import type { ModelConfig, ProviderInfo } from '@/types'

export interface ChatModelCatalog {
  providers: Array<Pick<ProviderInfo, 'id' | 'name' | 'protocol' | 'isCustom' | 'isLocal' | 'configured' | 'available' | 'enabled' | 'liveness' | 'cooldownRemainingMs' | 'models'>>
  models: ModelConfig[]
  defaultModel: ModelConfig | null
}
export function chatCatalogProviders(catalog: ChatModelCatalog): ProviderInfo[] {
  // Do not synthesize provider names or availability, and do not fall back to
  // unconfigured built-in rows. Admin and ordinary chat use the same payload.
  return catalog.providers.map(provider => ({
    ...provider, extraModels: [], supportModelDiscovery: false,
    supportConnectionCheck: false, freezeUrl: true, requireApiKey: false,
  }))
}
export function catalogHasModel(models: ModelConfig[], providerId?: string, modelName?: string): boolean {
  return !!providerId && !!modelName && models.some(model => model.provider === providerId && model.modelName === modelName)
}
