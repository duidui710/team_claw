import { afterEach, describe, expect, it } from 'vitest'
import { createApp, nextTick } from 'vue'
import { createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import MessageBubble from '../MessageBubble.vue'
import type { Message } from '@/types'

const mountedApps: Array<ReturnType<typeof createApp>> = []

async function renderBubble(message: Message): Promise<HTMLElement> {
  const host = document.createElement('div')
  document.body.appendChild(host)

  const app = createApp(MessageBubble, { message })
  app.use(createPinia())
  app.use(createI18n({
    legacy: false,
    locale: 'zh-CN',
    messages: { 'zh-CN': {} },
    missingWarn: false,
    fallbackWarn: false,
  }))
  app.mount(host)
  mountedApps.push(app)
  await nextTick()
  return host
}

afterEach(() => {
  for (const app of mountedApps.splice(0)) app.unmount()
  document.body.innerHTML = ''
})

describe('MessageBubble content rendering', () => {
  it('renders a user message during component setup', async () => {
    const host = await renderBubble({
      id: 'user-1',
      conversationId: 'conv-1',
      role: 'user',
      content: '用户消息正文',
      contentParts: [{ type: 'text', text: '用户消息正文' }],
      status: 'completed',
    })

    expect(host.textContent).toContain('用户消息正文')
  })

  it('renders a normal assistant response during component setup', async () => {
    const host = await renderBubble({
      id: 'assistant-normal',
      conversationId: 'conv-1',
      role: 'assistant',
      content: '普通 AI 回复正文',
      contentParts: [{ type: 'text', text: '普通 AI 回复正文' }],
      status: 'completed',
    })

    expect(host.textContent).toContain('普通 AI 回复正文')
  })

  it('keeps the assistant answer while removing only the evidence warning', async () => {
    const host = await renderBubble({
      id: 'assistant-1',
      conversationId: 'conv-1',
      role: 'assistant',
      content: 'AI 回复正文\n\n[证据不足] 未确认引用',
      contentParts: [{ type: 'text', text: 'AI 回复正文\n\n[证据不足] 未确认引用' }],
      status: 'completed',
      metadata: { finishReason: 'evidence_insufficient' } as any,
    })

    expect(host.textContent).toContain('AI 回复正文')
    expect(host.textContent).not.toContain('[证据不足]')
  })
})
