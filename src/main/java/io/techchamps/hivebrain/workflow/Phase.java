package io.techchamps.hivebrain.workflow;

import java.util.List;
import java.util.Optional;

/**
 * De fasen van de pijplijn, in volgorde. Elke fase heeft een agent en een skill. Ontwerp, component- en
 * API-flow tests komen in latere stappen aan deze lijst toe.
 */
public enum Phase {
    CODE("developer", "java-coding"),
    UNIT("unit-test-agent", "junit-unit-tests"),
    MUTATION("mutation-agent", "mutation-gap-analysis");

    private final String agent;
    private final String skill;

    Phase(String agent, String skill) {
        this.agent = agent;
        this.skill = skill;
    }

    public String agent() {
        return agent;
    }

    public String skill() {
        return skill;
    }

    /** De pijplijn van fase 2, in volgorde. */
    public static List<Phase> pipeline() {
        return List.of(values());
    }

    public Optional<Phase> next() {
        List<Phase> all = pipeline();
        int i = all.indexOf(this);
        return i + 1 < all.size() ? Optional.of(all.get(i + 1)) : Optional.empty();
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
