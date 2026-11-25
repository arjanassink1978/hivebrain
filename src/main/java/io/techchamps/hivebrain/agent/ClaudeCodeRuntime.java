package io.techchamps.hivebrain.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Voert een agent uit met de Claude Code CLI in headless modus ({@code claude -p}). De uitvoer is
 * {@code stream-json}: elke regel is een gebeurtenis die we live doorgeven aan de {@link AgentListener}; de laatste
 * regel ({@code type: result}) bevat de uitkomst, tokens en kosten.
 */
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
        List<String> cmd = new ArrayList<>(List.of(executable, "-p", request.prompt(),
                "--output-format", "stream-json", "--verbose",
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
        StreamState state = new StreamState(request.listener());
        try {
            ProcessBuilder builder = new ProcessBuilder(cmd)
                    .directory(request.workDir().toFile())
                    .redirectErrorStream(true);
            builder.environment().putAll(request.env());
            Process process = builder.start();
            process.getOutputStream().close();
            var reader = new CompletableFuture<Void>();
            Thread.startVirtualThread(() -> {
                try (var in = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = in.readLine()) != null) {
                        state.accept(line);
                    }
                    reader.complete(null);
                } catch (Exception e) {
                    reader.completeExceptionally(e);
                }
            });
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                return AgentResult.failure("Time-out na " + timeout.toSeconds() + " seconden");
            }
            reader.get(5, TimeUnit.SECONDS);
            return state.result(process.exitValue());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Onderbroken: " + executable, e);
        } catch (Exception e) {
            throw new IllegalStateException("Kon " + executable + " niet uitvoeren: " + e.getMessage(), e);
        }
    }

    /** Leest de JSON van het resultaat ({@code type: result}) of van {@code --output-format json}. */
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

    /** Verwerkt de regels van de stream: geeft ze door aan de listener en onthoudt model en eindresultaat. */
    static final class StreamState {

        private final AgentListener listener;
        private final StringBuilder otherOutput = new StringBuilder();
        private volatile String model;
        private volatile JsonNode result;
        private final java.util.Map<String, ObjectNode> pendingTools = new java.util.concurrent.ConcurrentHashMap<>();

        StreamState(AgentListener listener) {
            this.listener = listener;
        }

        void accept(String line) {
            JsonNode node;
            try {
                node = MAPPER.readTree(line);
            } catch (Exception e) {
                node = null;
            }
            if (node == null || !node.isObject()) {
                if (!line.isBlank() && otherOutput.length() < 4000) {
                    otherOutput.append(line).append('\n');
                }
                return;
            }
            try {
                switch (node.path("type").asText()) {
                    case "system" -> init(node);
                    case "assistant" -> assistant(node.path("message"));
                    case "user" -> toolResults(node.path("message"));
                    case "result" -> result = node;
                    default -> {
                    }
                }
            } catch (RuntimeException e) {
                // Een luisteraar mag de agent nooit laten mislukken.
            }
        }

        AgentResult result(int exitCode) {
            if (result == null) {
                return AgentResult.failure("Geen resultaat van claude (exit " + exitCode + "): "
                        + abbreviate(otherOutput.toString()));
            }
            AgentResult parsed = parse(exitCode, result.toString());
            return parsed.model() == null ? parsed.withModel(model) : parsed;
        }

        private void init(JsonNode node) {
            if (!"init".equals(node.path("subtype").asText())) {
                return;
            }
            model = node.path("model").asText(model);
            ObjectNode data = MAPPER.createObjectNode().put("model", model)
                    .put("sessionId", node.path("session_id").asText(""));
            listener.onEvent("agent.init", data);
        }

        private void assistant(JsonNode message) {
            String msgModel = message.path("model").asText(null);
            if (msgModel != null && !msgModel.isBlank()) {
                model = msgModel;
            }
            JsonNode usage = message.path("usage");
            if (usage.isObject()) {
                // Dezelfde beurt komt per content-blok opnieuw voorbij; messageId laat de ontvanger ontdubbelen.
                listener.onEvent("agent.usage", MAPPER.createObjectNode()
                        .put("messageId", message.path("id").asText(""))
                        .put("model", model)
                        .put("inputTokens", usage.path("input_tokens").asLong(0))
                        .put("outputTokens", usage.path("output_tokens").asLong(0))
                        .put("cacheReadTokens", usage.path("cache_read_input_tokens").asLong(0))
                        .put("cacheCreationTokens", usage.path("cache_creation_input_tokens").asLong(0)));
            }
            for (JsonNode block : message.path("content")) {
                switch (block.path("type").asText()) {
                    case "text" -> listener.onEvent("agent.text", MAPPER.createObjectNode()
                            .put("text", abbreviate(block.path("text").asText(""), 1500)));
                    case "tool_use" -> {
                        String tool = block.path("name").asText("");
                        String id = block.path("id").asText("");
                        pendingTools.put(id, MAPPER.createObjectNode().put("tool", tool)
                                .set("input", summarizeInput(tool, block.path("input"))));
                        listener.onEvent("agent.tool", MAPPER.createObjectNode().put("toolId", id).put("tool", tool)
                                .put("detail", toolDetail(block.path("input"))));
                    }
                    default -> {
                    }
                }
            }
        }

        /** Een tool-resultaat hoort bij een eerdere tool-aanroep: samen vormen ze één afgeronde actie. */
        private void toolResults(JsonNode message) {
            JsonNode content = message.path("content");
            if (!content.isArray()) {
                return;
            }
            for (JsonNode block : content) {
                if (!"tool_result".equals(block.path("type").asText())) {
                    continue;
                }
                String id = block.path("tool_use_id").asText("");
                ObjectNode call = pendingTools.remove(id);
                ObjectNode data = MAPPER.createObjectNode().put("toolId", id)
                        .put("tool", call == null ? "" : call.path("tool").asText(""))
                        .put("error", block.path("is_error").asBoolean(false))
                        .put("result", abbreviate(resultText(block.path("content")), 1200));
                data.set("input", call == null ? MAPPER.createObjectNode() : call.get("input"));
                listener.onEvent("agent.action", data);
            }
        }
    }

    private static String resultText(JsonNode content) {
        if (content.isTextual()) {
            return content.asText();
        }
        StringBuilder sb = new StringBuilder();
        for (JsonNode part : content) {
            if (part.hasNonNull("text")) {
                sb.append(part.get("text").asText()).append('\n');
            }
        }
        return sb.toString().strip();
    }

    /** Bewaart per tool de velden die laten zien wat de agent deed, ingekort zodat events klein blijven. */
    static ObjectNode summarizeInput(String tool, JsonNode input) {
        ObjectNode out = MAPPER.createObjectNode();
        if (!input.isObject()) {
            return out;
        }
        input.fields().forEachRemaining(e -> {
            JsonNode v = e.getValue();
            int max = switch (e.getKey()) {
                case "old_string", "new_string", "content" -> 1500;
                default -> 500;
            };
            out.put(e.getKey(), abbreviate(v.isValueNode() ? v.asText() : v.toString(), max));
        });
        if ("Write".equals(tool) && input.hasNonNull("content")) {
            out.put("bytes", input.get("content").asText().length());
        }
        return out;
    }

    private static String toolDetail(JsonNode input) {
        for (String key : List.of("file_path", "command", "pattern", "path", "url")) {
            if (input.hasNonNull(key)) {
                return abbreviate(input.get(key).asText(), 160);
            }
        }
        return "";
    }

    private static String abbreviate(String s) {
        return abbreviate(s, 500);
    }

    private static String abbreviate(String s, int max) {
        return s.length() > max ? s.substring(0, max) + "..." : s;
    }
}
