import { describe, expect, it } from 'vitest'
import type { Agent } from '@/types'
import { onlyDefaultAgent, pickDefaultAgent } from '@/utils/defaultAgent'

function agent(id: string | number, tags = ''): Agent {
  return {
    id,
    name: `Agent ${id}`,
    agentType: 'react',
    maxIterations: 20,
    enabled: true,
    tags,
  }
}

describe('default agent selection', () => {
  it('prefers the seeded default agent id', () => {
    expect(pickDefaultAgent([agent(2, 'default'), agent(1000000001)] )?.id).toBe(1000000001)
  })

  it('falls back to the default tag for custom installations', () => {
    expect(pickDefaultAgent([agent(2), agent(7, 'assistant, default')])?.id).toBe(7)
  })

  it('keeps older installations usable with the first row', () => {
    expect(onlyDefaultAgent([agent('legacy'), agent('other')]).map(item => item.id)).toEqual(['legacy'])
  })

  it('returns no visible agents for an empty installation', () => {
    expect(pickDefaultAgent([])).toBeNull()
    expect(onlyDefaultAgent([])).toEqual([])
  })
})
