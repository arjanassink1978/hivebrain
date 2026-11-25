package io.techchamps.hivebrain.run;

import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Gegevensmodellen voor runs, stappen en events. */
public final class RunModels {

    private RunModels() {
    }

    public enum RunStatus {
        RUNNING, COMPLETED, FAILED, ABORTED;

        public boolean isTerminal() {
            return this != RUNNING;
        }
    }

    public enum StepStatus {
        RUNNING, WAITING_FOR_APPROVAL, APPROVED, REJECTED, FAILED;

        public boolean isTerminal() {
            return this == APPROVED || this == REJECTED || this == FAILED;
        }
    }

    public record Run(
            UUID id,
            UUID projectId,
            String title,
            String description,
            RunStatus status,
            String currentPhase,
            String createdBy,
            String branch,
            Instant startedAt,
            Instant finishedAt) {
    }

    public record Step(
            UUID id,
            UUID runId,
            String phase,
            String agent,
            int attempt,
            StepStatus status,
            JsonNode gateOutcome,
            JsonNode approval,
            String performedBy,
            JsonNode commits,
            Instant startedAt,
            Instant finishedAt) {
    }

    /** Een lopende run met zijn open stap, als die er is. Zonder open stap kan de volgende fase beginnen. */
    public record OpenWork(Run run, Step openStep) {
    }

    public record Event(
            long id,
            UUID runId,
            UUID stepId,
            Instant occurredAt,
            String type,
            JsonNode payload,
            int inputTokens,
            int outputTokens,
            BigDecimal costUsd) {
    }

    public record Totals(int events, long inputTokens, long outputTokens, BigDecimal costUsd) {
    }

    /** Een artefact met inhoud. Elke wijziging onder dezelfde naam in een run krijgt een nieuw versienummer. */
    public record Artifact(
            UUID id,
            UUID runId,
            UUID stepId,
            String phase,
            String type,
            String name,
            int version,
            String contentType,
            String content,
            Instant createdAt) {
    }

    /** Een artefact zonder inhoud, voor overzichten. */
    public record ArtifactSummary(
            UUID id,
            UUID runId,
            UUID stepId,
            String phase,
            String type,
            String name,
            int version,
            String contentType,
            long sizeBytes,
            Instant createdAt) {
    }

    public record RunDetail(Run run, List<Step> steps, List<Event> events, Totals totals) {
    }
}
