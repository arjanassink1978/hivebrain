package io.techchamps.hivebrain.embedding;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Bewaakt dat alle installaties van het gedeelde brein hetzelfde embedding-model gebruiken.
 *
 * <p>Zoeken vergelijkt alleen vectoren van hetzelfde model. Gebruikt een teamlid een ander model dan de rest, dan
 * zou hij de kennis van de anderen stilletjes niet meer vinden. Daarom legt het brein het model vast bij het eerste
 * gebruik en weigert elke installatie met een ander model op te starten, met een duidelijke melding.
 */
@Component
public class EmbeddingModelGuard implements ApplicationRunner {

    static final String SETTING = "embedding_model";
    private static final Logger log = LoggerFactory.getLogger(EmbeddingModelGuard.class);

    private final JdbcClient jdbc;
    private final EmbeddingProvider embeddings;

    public EmbeddingModelGuard(JdbcClient jdbc, EmbeddingProvider embeddings) {
        this.jdbc = jdbc;
        this.embeddings = embeddings;
    }

    @Override
    public void run(ApplicationArguments args) {
        verify();
    }

    /** Legt het model vast als het brein nog geen model heeft; faalt als het brein een ander model gebruikt. */
    public void verify() {
        String model = embeddings.modelId();

        // Bestaat er al kennis met een ander model terwijl het brein nog niets heeft vastgelegd, dan is dat model
        // eigenlijk al in gebruik. Leg dat dan niet stilletjes om.
        List<String> existing = jdbc.sql("SELECT DISTINCT embedding_model FROM knowledge_items LIMIT 2")
                .query(String.class).list();
        boolean recorded = jdbc.sql("SELECT count(*) FROM brain_settings WHERE key = :key")
                .param("key", SETTING).query(Integer.class).single() > 0;
        if (!recorded && !existing.isEmpty() && !(existing.size() == 1 && existing.getFirst().equals(model))) {
            throw mismatch(existing.getFirst(), model);
        }

        // Atomisch: twee installaties die tegelijk starten leggen niet allebei hun eigen model vast.
        jdbc.sql("INSERT INTO brain_settings (key, value) VALUES (:key, :value) ON CONFLICT (key) DO NOTHING")
                .param("key", SETTING).param("value", model).update();
        String active = jdbc.sql("SELECT value FROM brain_settings WHERE key = :key")
                .param("key", SETTING).query(String.class).single();
        if (!active.equals(model)) {
            throw mismatch(active, model);
        }
        log.info("Embedding-model van het brein: {}", active);
    }

    private static IllegalStateException mismatch(String brain, String local) {
        return new IllegalStateException("Het brein gebruikt embedding-model '" + brain + "', maar deze installatie "
                + "gebruikt '" + local + "'. Gebruik hetzelfde model (hivebrain.embedding.model-id), of migreer eerst "
                + "alle kennis naar het nieuwe model; anders vind je de kennis van de anderen niet meer.");
    }
}
