package io.techchamps.hivebrain.agent;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PromptBuilderTest {

    @Test
    void includesTaskAndFeedbackAndOmitsEmptySections() {
        String prompt = PromptBuilder.build("Maak GET /orders", "Tests falen op regel 5", List.of());

        assertThat(prompt).contains("# Taak", "Maak GET /orders", "# Feedback", "regel 5")
                .doesNotContain("# Kennis");
        assertThat(PromptBuilder.build("x", null, null)).doesNotContain("# Feedback");
    }
}
