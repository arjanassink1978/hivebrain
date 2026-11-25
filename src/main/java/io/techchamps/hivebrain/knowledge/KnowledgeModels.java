package io.techchamps.hivebrain.knowledge;

import java.time.Instant;
import java.util.UUID;

/** Gegevensmodellen voor de kennisbank. */
public final class KnowledgeModels {

    private KnowledgeModels() {
    }

    /** Bereik van een kennisitem; bepaalt wie het te zien krijgt. */
    public enum Scope {
        PROJECT, TEAM, ORGANIZATION
    }

    public record KnowledgeItem(
            UUID id,
            UUID teamId,
            UUID projectId,
            Scope scope,
            String phase,
            String type,
            String title,
            String content,
            String embeddingModel,
            float confidence,
            int usageCount,
            int successCount,
            UUID sourceRunId,
            String status,
            Instant createdAt) {
    }

    /**
     * Zoekresultaat. {@code score} is de gecombineerde rangschikking van vector- en tekstzoeken,
     * gewogen met de zekerheid van het item. De ranks zijn null als de methode het item niet vond.
     */
    public record SearchHit(KnowledgeItem item, double score, Integer vectorRank, Integer textRank) {
    }

    public record NewKnowledge(
            UUID teamId,
            UUID projectId,
            Scope scope,
            String phase,
            String type,
            String title,
            String content,
            UUID sourceRunId) {
    }
}
