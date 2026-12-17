import type { Agent } from '@/types'

/**
 * Resolve the one assistant exposed by the simplified product UI.
 *
 * Legacy rows deliberately remain in storage because conversations,
 * schedules, and workflows may still reference them. New UI surfaces always
 * prefer the seeded assistant, then the historical `default` tag, and finally
 * the first row for custom/older installations.
 */
export function pickDefaultAgent(agents: Agent[]): Agent | null {
  return agents.find(agent => String(agent.id) === '1000000001')
    || agents.find(agent => (agent.tags || '').split(',').map(tag => tag.trim()).includes('default'))
    || agents[0]
    || null
}

export function onlyDefaultAgent(agents: Agent[]): Agent[] {
  const agent = pickDefaultAgent(agents)
  return agent ? [agent] : []
}
