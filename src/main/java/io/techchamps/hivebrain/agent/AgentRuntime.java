package io.techchamps.hivebrain.agent;

/**
 * Abstractie om een taalmodel-agent uit te voeren. Nu alleen Claude Code (CLI); een ander model of een lokaal model
 * past hierachter zonder dat de rest van Hivebrain verandert.
 */
public interface AgentRuntime {

    AgentResult run(AgentRequest request);
}
