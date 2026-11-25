package io.techchamps.hivebrain.workflow;

import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * Kiest per taak het goedkoopste model dat de klus waarschijnlijk aankan. Simpel werk (tests schrijven, een plan
 * opstellen) begint op het goedkope niveau, ontwerp en code op het standaardniveau. De gates (compileren, tests,
 * coverage, mutation score) merken het als een model te licht was: elke volgende poging gaat een niveau omhoog.
 * Heeft de gebruiker een lokaal model ingesteld, dan gaat dat voor de eerste poging van de aangewezen fasen voor.
 * Pint de gebruiker zelf een model ({@code hivebrain.workflow.model}), dan gebruiken we alleen dat.
 */
@Component
public class ModelRouter {

    public enum Tier {
        LOCAL, CHEAP, STANDARD, STRONG;

        Tier up() {
            return this == STRONG ? STRONG : values()[Math.max(ordinal(), CHEAP.ordinal()) + 1];
        }
    }

    /**
     * @param model modelnaam voor de CLI; null = standaard van de CLI
     * @param tier  gekozen niveau
     * @param reason korte uitleg voor het logboek
     * @param env   extra omgevingsvariabelen voor de aanroep (alleen voor een lokaal model)
     */
    public record Choice(String model, String tier, String reason, Map<String, String> env) {
    }

    private final WorkflowProperties properties;

    public ModelRouter(WorkflowProperties properties) {
        this.properties = properties;
    }

    /**
     * @param phase     fase, of {@code PLAN} voor het opstellen van het uitvoeringsplan
     * @param attempt   poging van de fase (1 is de eerste)
     * @param iteration ronde binnen een poging (de mutation-lus kan de agent meerdere keren aanroepen); 1 is de eerste
     */
    public Choice choose(String phase, int attempt, int iteration) {
        if (properties.model() != null) {
            return new Choice(properties.model(), "PINNED", "vast model uit de configuratie", Map.of());
        }
        int escalations = Math.max(0, attempt - 1) + Math.max(0, iteration - 1);
        var local = properties.models().local();
        if (local != null && local.configured() && escalations == 0 && local.phases().contains(phase)) {
            Map<String, String> env = new java.util.HashMap<>();
            env.put("ANTHROPIC_BASE_URL", local.baseUrl());
            if (local.authToken() != null && !local.authToken().isBlank()) {
                env.put("ANTHROPIC_AUTH_TOKEN", local.authToken());
            }
            return new Choice(local.model(), Tier.LOCAL.name(), "lokaal model voor " + phase + ", eerste poging", Map.copyOf(env));
        }
        Tier tier = base(phase);
        String why = "basis voor " + phase;
        for (int i = 0; i < escalations; i++) {
            tier = tier.up();
        }
        if (escalations > 0) {
            why = "niveau omhoog na " + escalations + " eerdere mislukking(en) in " + phase;
        }
        var models = properties.models();
        String name = switch (tier) {
            case CHEAP -> models.cheap();
            case STANDARD -> models.standard();
            default -> models.strong();
        };
        return new Choice(name, tier.name(), why, Map.of());
    }

    /** Waar een fase op begint: eenvoudig werk goedkoop, werk dat redeneren vraagt op standaard. */
    static Tier base(String phase) {
        return switch (phase) {
            case "PLAN", "UNIT", "COMPONENT", "API_FLOW" -> Tier.CHEAP;
            default -> Tier.STANDARD;   // DESIGN, CODE, MUTATION, FRONTEND_E2E
        };
    }
}
