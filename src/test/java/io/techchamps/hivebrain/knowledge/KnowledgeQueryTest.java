package io.techchamps.hivebrain.knowledge;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class KnowledgeQueryTest {

    @Test
    void turnsWordsIntoOrQuery() {
        assertThat(KnowledgeService.toOrQuery("Mutation testing, unit-tests!"))
                .isEqualTo("mutation or testing or unit or tests");
    }

    @Test
    void dropsSyntaxCharactersSoUserInputCannotBreakTheQuery() {
        assertThat(KnowledgeService.toOrQuery("\"mutant\" -grens OR (test)")).isEqualTo("mutant or grens or test");
    }

    @Test
    void dropsDutchAndEnglishStopwords() {
        assertThat(KnowledgeService.toOrQuery("hoe houd ik tests onderhoudbaar met de page objects"))
                .isEqualTo("houd or tests or onderhoudbaar or page or objects");
        assertThat(KnowledgeService.toOrQuery("How to handle the exceptions")).isEqualTo("handle or exceptions");
    }

    @Test
    void yieldsEmptyQueryWhenOnlyStopwordsRemain() {
        assertThat(KnowledgeService.toOrQuery("hoe is het met de")).isEmpty();
    }

    @Test
    void limitsNumberOfTokens() {
        String many = String.join(" ", java.util.Collections.nCopies(100, "woord"));

        assertThat(KnowledgeService.toOrQuery(many).split(" or ")).hasSize(32);
    }

    @Test
    void formatsVectorLiteralForPgvector() {
        assertThat(KnowledgeService.toVectorLiteral(new float[]{0.5f, -1f, 0f})).isEqualTo("[0.5,-1.0,0.0]");
    }
}
