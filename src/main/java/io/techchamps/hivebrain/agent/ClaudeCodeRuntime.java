package io.techchamps.hivebrain.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.techchamps.hivebrain.git.ProcessRunner;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** Voert een agent uit met de Claude Code CLI in headless modus ({@code claude -p}). */
public class ClaudeCodeRuntime implements AgentRuntime {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final String executable;
    private final Duration timeout;

    public ClaudeCodeRuntime(String executable, Duration timeout) {
        this.executable = executable;
        this.timeout = timeout;
    }

    @Override
    public AgentResult run(AgentRequest request) {
        List<String> cmd = new ArrayList<>(List.of(executable, "-p", request.prompt(), "--output-format", "json",
                "--permission-mode", "acceptEdits",
                "--allowedTools", "Read,Edit,Write,Glob,Grep,Bash(mvn:*),Bash(git status:*),Bash(git diff:*)"));
        if (request.systemPrompt() != null && !request.systemPrompt().isBlank()) {
            cmd.addAll(List.of("--append-system-prompt", request.systemPrompt()));
        }
        if (request.model() != null) {
            cmd.addAll(List.of("--model", request.model()));
        }
        if (request.maxBudgetUsd() != null) {
            cmd.addAll(List.of("--max-budget-usd", String.valueOf(request.maxBudgetUsd())));
        }
        var result = ProcessRunner.run(request.workDir(), timeout, cmd.toArray(String[]::new));
        return parse(result.exitCode(), result.output());
    }

    /** Leest de JSON-uitvoer van {@code claude -p --output-format json}. */
    static AgentResult parse(int exitCode, String output) {
        try {
            JsonNode json = MAPPER.readTree(output);
            boolean error = json.path("is_error").asBoolean(false) || exitCode != 0;
            JsonNode usage = json.path("usage");
            String text = json.path("result").asText("");
            return new AgentResult(!error, text, json.path("model").asText(null),
                    usage.path("input_tokens").asLong(0), usage.path("output_tokens").asLong(0),
                    json.path("total_cost_usd").asDouble(0), error ? (text.isBlank() ? "exit " + exitCode : text) : null);
        } catch (Exception e) {
            return AgentResult.failure("Onleesbare uitvoer van claude (exit " + exitCode + "): " + abbreviate(output));
        }
    }

    private static String abbreviate(String s) {
        return s.length() > 500 ? s.substring(0, 500) + "..." : s;
    }
}
