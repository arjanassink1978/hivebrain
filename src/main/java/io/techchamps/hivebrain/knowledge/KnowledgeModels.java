package io.techchamps.hivebrain.knowledge;

import java.time.Instant;
import java.util.UUID;

/** Gegevensmodellen voor de kennisbank. */
public final class KnowledgeModels {

    private KnowledgeModels() {
    }

    /** Bereik van een kennisitem: alleen binnen een project, of voor alle projecten. */
    public enum Scope {
        PROJECT, GLOBAL
    }

    public record KnowledgeItem(
            UUID id,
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

    /** Nieuwe kennis. Bij bereik GLOBAL is {@code projectId} leeg, bij PROJECT verplicht. */
    public record NewKnowledge(
            UUID projectId,
            Scope scope,
            String phase,
            String type,
            String title,
            String content,
            UUID sourceRunId) {
    }
}
