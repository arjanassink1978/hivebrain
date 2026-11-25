package io.techchamps.hivebrain.workflow;

import java.util.List;
import java.util.Optional;

/**
 * De fasen, in volgorde. Elke fase heeft een agent en een skill (markdown in resources/skills).
 */
public enum Phase {
    DESIGN("designer", "functional-design", true),
    CODE("developer", "java-coding", true),
    UNIT("unit-test-agent", "junit-unit-tests", true),
    COMPONENT("component-test-agent", "component-tests", true),
    API_FLOW("api-flow-test-agent", "restassured-flow-tests", true),
    MUTATION("mutation-agent", "mutation-gap-analysis", true),
    /** Frontend e2e met Playwright; geen vaste stap, pas relevant voor projecten met een frontend. */
    FRONTEND_E2E("frontend-e2e-agent", "playwright-e2e", false);

    private final String agent;
    private final String skill;
    private final boolean inPipeline;

    Phase(String agent, String skill, boolean inPipeline) {
        this.agent = agent;
        this.skill = skill;
        this.inPipeline = inPipeline;
    }

    public String agent() {
        return agent;
    }

    public String skill() {
        return skill;
    }

    /** De standaardpipeline, in volgorde. Fasen die niet standaard meedoen (frontend e2e) staan er niet in. */
    public static List<Phase> pipeline() {
        return java.util.Arrays.stream(values()).filter(p -> p.inPipeline).toList();
    }

    /** De pipeline van een frontend-repository: ontwerp, code en tests; de rest hoort bij een Java-backend. */
    public static List<Phase> frontendPipeline() {
        return List.of(DESIGN, CODE, UNIT);
    }

    public Optional<Phase> next() {
        List<Phase> all = pipeline();
        int i = all.indexOf(this);
        return i >= 0 && i + 1 < all.size() ? Optional.of(all.get(i + 1)) : Optional.empty();
    }

    public static Optional<Phase> parse(String name) {
        if (name == null) {
            return Optional.empty();
        }
        for (Phase phase : values()) {
            if (phase.name().equalsIgnoreCase(name)) {
                return Optional.of(phase);
            }
        }
        return Optional.empty();
    }
}
