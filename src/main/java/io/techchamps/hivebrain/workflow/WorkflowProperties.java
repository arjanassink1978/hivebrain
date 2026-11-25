package io.techchamps.hivebrain.workflow;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Instellingen voor het uitvoeren van fasen op deze machine.
 *
 * @param executable       de Claude Code CLI
 * @param model            modelnaam of alias voor de agents; leeg = standaard van de CLI
 * @param maxBudgetUsd     kostenplafond per agent-aanroep; leeg = geen plafond
 * @param agentTimeoutMinutes tijdslimiet per agent-aanroep
 * @param buildTimeoutMinutes tijdslimiet per Maven-aanroep
 * @param pushOnApprove    push de runbranch naar de remote zodra een stap is goedgekeurd (standaard uit: een push
 *                         is zichtbaar voor anderen)
 */
@ConfigurationProperties("hivebrain.workflow")
public record WorkflowProperties(String executable, String model, Double maxBudgetUsd, Integer agentTimeoutMinutes,
                                 Integer buildTimeoutMinutes, Boolean pushOnApprove) {

    public WorkflowProperties {
        executable = executable == null || executable.isBlank() ? "claude" : executable;
        model = model == null || model.isBlank() ? null : model;
        agentTimeoutMinutes = agentTimeoutMinutes == null ? 30 : agentTimeoutMinutes;
        buildTimeoutMinutes = buildTimeoutMinutes == null ? 20 : buildTimeoutMinutes;
        pushOnApprove = pushOnApprove != null && pushOnApprove;
    }
}
