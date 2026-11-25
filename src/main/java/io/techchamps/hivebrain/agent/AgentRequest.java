package io.techchamps.hivebrain.agent;

import java.nio.file.Path;
import java.util.Map;

/**
 * @param workDir      map van de lokale kloon waarin de agent werkt
 * @param systemPrompt rol en skill van de agent (instructies)
 * @param prompt       de taak, inclusief kennis als data
 * @param model        modelnaam of alias; null = standaard van de runtime
 * @param maxBudgetUsd kostenplafond voor deze aanroep; null = geen
 * @param listener     ontvangt live gebeurtenissen tijdens de aanroep; nooit null
 * @param env          extra omgevingsvariabelen voor de aanroep, bijvoorbeeld het adres van een lokaal model; nooit null
 */
public record AgentRequest(Path workDir, String systemPrompt, String prompt, String model, Double maxBudgetUsd,
                           AgentListener listener, Map<String, String> env) {

    public AgentRequest {
        listener = listener == null ? AgentListener.NONE : listener;
        env = env == null ? Map.of() : Map.copyOf(env);
    }

    public AgentRequest(Path workDir, String systemPrompt, String prompt, String model, Double maxBudgetUsd,
                        AgentListener listener) {
        this(workDir, systemPrompt, prompt, model, maxBudgetUsd, listener, null);
    }

    public AgentRequest(Path workDir, String systemPrompt, String prompt, String model, Double maxBudgetUsd) {
        this(workDir, systemPrompt, prompt, model, maxBudgetUsd, null, null);
    }
}
