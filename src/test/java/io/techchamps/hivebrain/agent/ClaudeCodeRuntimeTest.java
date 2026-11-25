package io.techchamps.hivebrain.agent;

import org.junit.jupiter.api.Test;


import static org.assertj.core.api.Assertions.assertThat;

class ClaudeCodeRuntimeTest {

    @Test
    void parsesASuccessfulJsonResult() {
        String json = "{\"is_error\":false,\"result\":\"klaar\",\"total_cost_usd\":0.12,"
                + "\"usage\":{\"input_tokens\":100,\"output_tokens\":40}}";

        AgentResult r = ClaudeCodeRuntime.parse(0, json);

        assertThat(r.success()).isTrue();
        assertThat(r.output()).isEqualTo("klaar");
        assertThat(r.inputTokens()).isEqualTo(100);
        assertThat(r.outputTokens()).isEqualTo(40);
        assertThat(r.costUsd()).isEqualTo(0.12);
    }

    @Test
    void reportsErrorsAndGarbage() {
        assertThat(ClaudeCodeRuntime.parse(0, "{\"is_error\":true,\"result\":\"kapot\"}"))
                .extracting(AgentResult::success, AgentResult::error).containsExactly(false, "kapot");
        assertThat(ClaudeCodeRuntime.parse(1, "geen json").error()).contains("Onleesbare uitvoer");
    }

    @Test
    void skillsLoadFromTheClasspath() {
        SkillLoader loader = new SkillLoader();
        for (var phase : io.techchamps.hivebrain.workflow.Phase.values()) {
            assertThat(loader.load(phase.skill())).isNotBlank();
        }
    }
}
