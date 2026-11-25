package io.techchamps.hivebrain.embedding;

import io.techchamps.hivebrain.DatabaseReset;
import io.techchamps.hivebrain.TestcontainersConfig;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.NewKnowledge;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.Scope;
import io.techchamps.hivebrain.knowledge.KnowledgeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Alle installaties van het gedeelde brein moeten hetzelfde embedding-model gebruiken. */
@SpringBootTest
@Import(TestcontainersConfig.class)
class EmbeddingModelGuardIntegrationTest {

    @Autowired
    JdbcClient jdbc;
    @Autowired
    EmbeddingProvider embeddings;
    @Autowired
    KnowledgeService knowledge;
    @Autowired
    DatabaseReset reset;

    @BeforeEach
    void clean() {
        reset.run();
        jdbc.sql("DELETE FROM brain_settings").update();
    }

    @AfterEach
    void restore() {
        // Laat het brein achter zoals de applicatie het bij het opstarten vastlegt.
        reset.run();
        jdbc.sql("DELETE FROM brain_settings").update();
        new EmbeddingModelGuard(jdbc, embeddings).verify();
    }

    @Test
    void recordsTheModelOnFirstUse() {
        new EmbeddingModelGuard(jdbc, embeddings).verify();

        assertThat(recordedModel()).isEqualTo(embeddings.modelId());
    }

    @Test
    void acceptsTheSameModelAgain() {
        new EmbeddingModelGuard(jdbc, embeddings).verify();

        new EmbeddingModelGuard(jdbc, embeddings).verify();

        assertThat(recordedModel()).isEqualTo(embeddings.modelId());
    }

    @Test
    void refusesAnInstallationWithAnotherModel() {
        new EmbeddingModelGuard(jdbc, embeddings).verify();
        EmbeddingModelGuard other = new EmbeddingModelGuard(jdbc, new StubProvider("ander-model"));

        assertThatThrownBy(other::verify)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(embeddings.modelId())
                .hasMessageContaining("ander-model");
        assertThat(recordedModel()).isEqualTo(embeddings.modelId());
    }

    @Test
    void refusesAnotherModelWhenKnowledgeAlreadyExistsEvenIfNothingWasRecorded() {
        knowledge.add(new NewKnowledge(null, Scope.GLOBAL, "CODE", "convention", "Titel", "Inhoud", null));
        jdbc.sql("UPDATE knowledge_items SET embedding_model = 'oud-model'").update();
        jdbc.sql("DELETE FROM brain_settings").update();

        assertThatThrownBy(() -> new EmbeddingModelGuard(jdbc, embeddings).verify())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("oud-model");
        assertThat(recordedModel()).isNull();
    }

    private String recordedModel() {
        return jdbc.sql("SELECT value FROM brain_settings WHERE key = 'embedding_model'")
                .query(String.class).optional().orElse(null);
    }

    private record StubProvider(String modelId) implements EmbeddingProvider {
        @Override
        public float[] embed(String text) {
            return new float[384];
        }

        @Override
        public int dimensions() {
            return 384;
        }
    }
}
