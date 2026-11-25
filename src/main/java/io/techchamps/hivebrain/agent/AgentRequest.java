package io.techchamps.hivebrain.agent;

import java.nio.file.Path;

/**
 * @param workDir      map van de lokale kloon waarin de agent werkt
 * @param systemPrompt rol en skill van de agent (instructies)
 * @param prompt       de taak, inclusief kennis als data
 * @param model        modelnaam of alias; null = standaard van de runtime
 * @param maxBudgetUsd kostenplafond voor deze aanroep; null = geen
 */
public record AgentRequest(Path workDir, String systemPrompt, String prompt, String model, Double maxBudgetUsd) {
}
