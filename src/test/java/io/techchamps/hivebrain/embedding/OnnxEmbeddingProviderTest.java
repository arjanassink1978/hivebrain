package io.techchamps.hivebrain.embedding;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/**
 * Test het echte embedding-model. Bij de eerste run wordt het model gedownload naar ~/.hivebrain/models;
 * daarna draait het volledig lokaal.
 */
@SpringBootTest(classes = EmbeddingConfig.class)
class OnnxEmbeddingProviderTest {

    @Autowired
    EmbeddingProvider provider;

    @Test
    void producesNormalizedVectorOfConfiguredSize() {
        float[] vector = provider.embed("RestAssured tests structureren met builders");

        assertThat(vector).hasSize(384);
        assertThat(norm(vector)).isCloseTo(1.0, within(1e-4));
        assertThat(provider.dimensions()).isEqualTo(384);
        assertThat(provider.modelId()).isEqualTo("paraphrase-multilingual-MiniLM-L12-v2-q8");
    }

    @Test
    void isDeterministic() {
        assertThat(provider.embed("zelfde tekst")).containsExactly(provider.embed("zelfde tekst"));
    }

    @Test
    void sameMeaningWithDifferentWordsIsCloserThanUnrelated() {
        float[] question = provider.embed("De auto moet naar de garage voor onderhoud");
        float[] paraphrase = provider.embed("Het voertuig wordt nagekeken door de monteur");
        float[] unrelated = provider.embed("Bloemkool met kaas gaat in de oven");

        double related = cosine(question, paraphrase);
        double other = cosine(question, unrelated);

        assertThat(related).isGreaterThan(other + 0.2);
    }

    @Test
    void understandsDutchAndEnglishTogether() {
        float[] english = provider.embed("Handle exceptions centrally and return problem details");
        float[] dutch = provider.embed("Foutafhandeling centraal regelen en een duidelijke foutmelding teruggeven");
        float[] unrelated = provider.embed("Het weer wordt morgen zonnig met een lichte wind");

        assertThat(cosine(english, dutch)).isGreaterThan(cosine(english, unrelated) + 0.2);
    }

    @Test
    void rejectsBlankText() {
        assertThatThrownBy(() -> provider.embed("   ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> provider.embed(null)).isInstanceOf(IllegalArgumentException.class);
    }

    private static double norm(float[] v) {
        return Math.sqrt(cosine(v, v));
    }

    private static double cosine(float[] a, float[] b) {
        double dot = 0;
        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * b[i];
        }
        return dot;
    }
}
