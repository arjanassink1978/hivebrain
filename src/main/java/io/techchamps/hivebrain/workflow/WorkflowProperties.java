package io.techchamps.hivebrain.workflow;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * Instellingen voor het uitvoeren van fasen op deze machine.
 *
 * @param executable       de Claude Code CLI
 * @param model            pint één model voor alle agents; leeg = Hivebrain kiest zelf per taak (zie {@link ModelRouter})
 * @param maxBudgetUsd     kostenplafond per agent-aanroep; leeg = geen plafond
 * @param agentTimeoutMinutes tijdslimiet per agent-aanroep
 * @param buildTimeoutMinutes tijdslimiet per Maven-aanroep
 * @param pushAfterPhase    push de runbranch naar de remote zodra een stap is goedgekeurd (standaard uit: een push
 *                         is zichtbaar voor anderen)
 * @param parallelPlanning laat Hivebrain na het ontwerp een parallel uitvoeringsplan voorstellen (standaard aan)
 * @param models           welke modellen Hivebrain kan kiezen
 */
@ConfigurationProperties("hivebrain.workflow")
public record WorkflowProperties(String executable, String model, Double maxBudgetUsd, Integer agentTimeoutMinutes,
                                 Integer buildTimeoutMinutes, Boolean pushAfterPhase, Boolean parallelPlanning,
                                 Models models) {

    /**
     * De modellen per niveau. {@code cheap} voor eenvoudig werk, {@code standard} voor de meeste taken, {@code strong}
     * als het met een lager niveau niet lukte. Optioneel een {@code local} model dat als eerste wordt geprobeerd.
     */
    public record Models(String cheap, String standard, String strong, Local local) {
        public Models {
            cheap = blank(cheap) ? "haiku" : cheap;
            standard = blank(standard) ? "sonnet" : standard;
            strong = blank(strong) ? "opus" : strong;
        }
    }

    /**
     * Een lokaal model, bereikbaar via een Anthropic-compatibele endpoint (bijvoorbeeld een LiteLLM- of Ollama-proxy). De
     * Claude Code CLI krijgt dan {@code ANTHROPIC_BASE_URL}. Het wordt alleen gebruikt voor de genoemde fasen en alleen
     * bij de eerste poging; mislukt het, dan gaat Hivebrain naar een model in de cloud.
     *
     * @param model     modelnaam zoals de endpoint die kent
     * @param baseUrl   adres van de endpoint
     * @param authToken optioneel token voor de endpoint
     * @param phases    fasen waarvoor het lokale model mag worden gebruikt; leeg = UNIT, COMPONENT en PLAN
     */
    public record Local(String model, String baseUrl, String authToken, List<String> phases) {
        public Local {
            phases = phases == null || phases.isEmpty() ? List.of("UNIT", "COMPONENT", "PLAN") : List.copyOf(phases);
        }

        public boolean configured() {
            return !blank(model) && !blank(baseUrl);
        }
    }

    public WorkflowProperties {
        executable = blank(executable) ? "claude" : executable;
        model = blank(model) ? null : model;
        agentTimeoutMinutes = agentTimeoutMinutes == null ? 30 : agentTimeoutMinutes;
        buildTimeoutMinutes = buildTimeoutMinutes == null ? 20 : buildTimeoutMinutes;
        pushAfterPhase = pushAfterPhase == null || pushAfterPhase;
        parallelPlanning = parallelPlanning == null || parallelPlanning;
        models = models == null ? new Models(null, null, null, null) : models;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
