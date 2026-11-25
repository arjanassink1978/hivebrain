package io.techchamps.hivebrain.project;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record Project(
        UUID id,
        UUID teamId,
        String name,
        List<RepositoryRef> repositories,
        Thresholds thresholds,
        Instant createdAt) {

    /** Een gekoppelde repository. Voor nu een lokale klone op de runner. */
    public record RepositoryRef(String name, String path) {
    }

    /** Drempels voor de gates. Standaard: 80% mutation score, 80% line coverage, maximaal 3 pogingen. */
    public record Thresholds(int mutationScore, int lineCoverage, int maxAttempts) {
    }
}
