package io.techchamps.hivebrain.agent;

/** Uitkomst van één agent-aanroep. */
public record AgentResult(boolean success, String output, String model, long inputTokens, long outputTokens,
                          double costUsd, String error) {

    public static AgentResult failure(String error) {
        return new AgentResult(false, "", null, 0, 0, 0, error);
    }

    public AgentResult withModel(String model) {
        return new AgentResult(success, output, model, inputTokens, outputTokens, costUsd, error);
    }
}
