package io.techchamps.hivebrain.workflow;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class KnowledgeLearningHeadlineTest {

    @Test
    void skipsAGenericHeadingLineAndTheMavenLevelPrefix() {
        String summary = "Tests falen:\n[ERROR] Tests run: 1, Failures: 1, Errors: 0\n[ERROR] more";

        assertThat(KnowledgeLearning.headline(summary)).isEqualTo("Tests run: 1, Failures: 1, Errors: 0");
    }

    @Test
    void keepsASingleLineAsItIs() {
        assertThat(KnowledgeLearning.headline("Code compileert niet")).isEqualTo("Code compileert niet");
        assertThat(KnowledgeLearning.headline("Line coverage 61,0% (drempel 80%)")).isEqualTo("Line coverage 61,0% (drempel 80%)");
    }

    @Test
    void keepsAHeadingWithColonWhenNothingFollows() {
        assertThat(KnowledgeLearning.headline("Tests falen:")).isEqualTo("Tests falen:");
    }

    @Test
    void skipsBlankLines() {
        assertThat(KnowledgeLearning.headline("Code compileert niet:\n\n  \n[ERROR] Foo.java:[3,5] cannot find symbol"))
                .isEqualTo("Foo.java:[3,5] cannot find symbol");
    }
}
