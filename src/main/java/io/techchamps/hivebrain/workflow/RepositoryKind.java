package io.techchamps.hivebrain.workflow;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Wat voor repository een agent bewerkt. Dat bepaalt welke fasen er zijn, welke skill een agent krijgt en hoe de
 * controles draaien: Maven voor Java, npm voor een frontend.
 */
public enum RepositoryKind {
    JAVA,
    FRONTEND;

    /** Een pom.xml betekent Java, anders een package.json frontend; weet Hivebrain het niet, dan Java. */
    public static RepositoryKind detect(Path dir) {
        if (dir == null || Files.exists(dir.resolve("pom.xml"))) {
            return JAVA;
        }
        return Files.exists(dir.resolve("package.json")) ? FRONTEND : JAVA;
    }

    /** De fasen van een run in dit soort repository. */
    public List<Phase> pipeline() {
        return this == FRONTEND ? Phase.frontendPipeline() : Phase.pipeline();
    }

    /** De skill voor een fase; een frontend heeft eigen skills voor code en tests. */
    public String skill(Phase phase) {
        if (this == FRONTEND) {
            return switch (phase) {
                case CODE -> "frontend-coding";
                case UNIT -> "frontend-unit-tests";
                default -> phase.skill();
            };
        }
        return phase.skill();
    }
}
