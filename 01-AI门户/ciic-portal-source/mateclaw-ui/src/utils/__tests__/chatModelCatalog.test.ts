import { describe, expect, it } from 'vitest'
import { chatCatalogProviders, catalogHasModel, type ChatModelCatalog } from '../chatModelCatalog'
import type { ModelConfig } from '@/types'
const model = { provider: 'company', modelName: 'chat-id', name: '管理员显示名称', enabled: true } as ModelConfig
const catalog: ChatModelCatalog = {
  providers: [{ id: 'company', name: '公司统一模型', protocol: 'openai-compatible',
    isCustom: true, isLocal: false, configured: true, available: true, enabled: true,
    liveness: 'LIVE', models: [{ id: 'chat-id', name: '管理员显示名称', supportsThinking: true }] }],
  models: [model], defaultModel: model,
}
describe('shared global chat catalog', () => {
  it('uses server names and capabilities instead of synthesizing account-specific provider groups', () => {
    const providers = chatCatalogProviders(catalog)
    expect(providers[0]?.name).toBe('公司统一模型')
    expect(providers[0]?.models[0]).toMatchObject({ id: 'chat-id', name: '管理员显示名称', supportsThinking: true })
    expect(providers[0]?.apiKey).toBeUndefined(); expect(providers[0]?.baseUrl).toBeUndefined()
  })
  it('preserves the real liveness status for every account', () => {
    const providers = chatCatalogProviders({ ...catalog, providers: [{ ...catalog.providers[0]!, available: false, liveness: 'COOLDOWN' }] })
    expect(providers[0]?.available).toBe(false); expect(providers[0]?.liveness).toBe('COOLDOWN')
  })
  it('does not repopulate an empty catalog from old built-in models', () => {
    expect(chatCatalogProviders({ providers: [], models: [], defaultModel: null })).toEqual([])
    expect(catalogHasModel([], 'company', 'chat-id')).toBe(false)
  })
  it('accepts a historical pin only while it is in the current global catalog', () => {
    expect(catalogHasModel(catalog.models, 'company', 'chat-id')).toBe(true)
    expect(catalogHasModel(catalog.models, 'other-account-provider', 'chat-id')).toBe(false)
    expect(catalogHasModel(catalog.models, 'company', 'disabled-model')).toBe(false)
    expect(catalogHasModel(catalog.models, undefined, undefined)).toBe(false)
  })
})
