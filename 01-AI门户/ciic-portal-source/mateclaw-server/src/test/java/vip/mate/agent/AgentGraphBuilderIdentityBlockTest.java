package vip.mate.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Ensure the shared self-introduction guidance uses the agent's own identity
 * instead of reintroducing the upstream platform's branding.
 */
class AgentGraphBuilderIdentityBlockTest {

    @Test
    @DisplayName("identity block defers to the agent identity without upstream branding")
    void identityBlockUsesAgentSpecificRole() {
        String block = AgentGraphBuilder.ABOUT_YOU_BLOCK;

        assertTrue(block.contains("## About You"), "missing heading: " + block);
        assertTrue(block.contains("agent-specific instructions"), "must use agent identity: " + block);
        assertFalse(block.contains("MateClaw"), "must not force upstream branding: " + block);
        assertFalse(block.contains("Spring AI Alibaba"), "must not force the tech stack: " + block);
    }
}
