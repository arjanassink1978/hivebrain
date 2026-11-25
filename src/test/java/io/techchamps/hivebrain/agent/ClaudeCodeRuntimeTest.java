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

    @Test
    void streamStateForwardsLiveEventsAndKeepsTheFinalResult() {
        var events = new java.util.ArrayList<String>();
        var state = new ClaudeCodeRuntime.StreamState((type, data) -> events.add(type + " " + data));

        state.accept("{\"type\":\"system\",\"subtype\":\"init\",\"model\":\"claude-sonnet-5-5\",\"session_id\":\"s1\"}");
        state.accept("{\"type\":\"assistant\",\"message\":{\"id\":\"m1\",\"model\":\"claude-sonnet-5-5\","
                + "\"usage\":{\"input_tokens\":10,\"output_tokens\":5,\"cache_read_input_tokens\":7},"
                + "\"content\":[{\"type\":\"tool_use\",\"id\":\"t1\",\"name\":\"Read\",\"input\":{\"file_path\":\"/a/B.java\"}}]}}");
        state.accept("{\"type\":\"user\",\"message\":{\"content\":[{\"type\":\"tool_result\",\"tool_use_id\":\"t1\","
                + "\"is_error\":true,\"content\":[{\"type\":\"text\",\"text\":\"File not found\"}]}]}}");
        state.accept("waarschuwing die geen json is");
        state.accept("{\"type\":\"result\",\"is_error\":false,\"result\":\"klaar\",\"total_cost_usd\":0.5,"
                + "\"usage\":{\"input_tokens\":10,\"output_tokens\":5}}");

        assertThat(events).extracting(e -> e.split(" ")[0])
                .containsExactly("agent.init", "agent.usage", "agent.tool", "agent.action");
        assertThat(events.get(1)).contains("\"messageId\":\"m1\"").contains("\"cacheReadTokens\":7");
        assertThat(events.get(2)).contains("Read").contains("/a/B.java");
        assertThat(events.get(3)).contains("\"tool\":\"Read\"").contains("\"error\":true")
                .contains("File not found").contains("/a/B.java");
        AgentResult r = state.result(0);
        assertThat(r.success()).isTrue();
        assertThat(r.model()).isEqualTo("claude-sonnet-5-5");
        assertThat(r.costUsd()).isEqualTo(0.5);
    }

    @Test
    void streamWithoutResultFailsWithTheOtherOutput() {
        var state = new ClaudeCodeRuntime.StreamState(AgentListener.NONE);
        state.accept("Error: not logged in");

        assertThat(state.result(1).error()).contains("Geen resultaat").contains("not logged in");
    }
}
