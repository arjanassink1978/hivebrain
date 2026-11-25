package io.techchamps.hivebrain.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.List;
import java.util.Map;

/**
 * MCP-server (Model Context Protocol) over streamable HTTP op {@code /mcp}. Hiermee koppelen Claude Code en Copilot
 * aan Hivebrain: de client roept de tools aan, Hivebrain doet het werk. Alleen request/response-berichten; er zijn
 * geen server-initiated berichten.
 */
@RestController
public class McpController {

    static final List<String> SUPPORTED_VERSIONS = List.of("2025-06-18", "2025-03-26", "2024-11-05");

    private static final String INSTRUCTIONS = """
            Hivebrain orkestreert een pijplijn van agents (ontwerp, code, unit tests, component tests, API-flow tests, \
            mutation testing) voor een feature in de repository waarin de gebruiker werkt. Geef bij tools met een path \
            altijd de absolute map van de huidige werkmap mee. Een fase draait op de achtergrond: roep daarna status \
            aan om de uitkomst te zien. Na elke fase beslist de gebruiker: toon het resultaat (show_artifact, status) \
            en keur pas goed of af als de gebruiker daarom vraagt.""";

    private final ObjectMapper mapper;
    private final Map<String, McpTool> tools;

    public McpController(ObjectMapper mapper, HivebrainTools hivebrainTools) {
        this.mapper = mapper;
        this.tools = new java.util.LinkedHashMap<>();
        hivebrainTools.all().forEach(t -> tools.put(t.name(), t));
    }

    @PostMapping("/mcp")
    public ResponseEntity<JsonNode> handle(@RequestBody JsonNode message,
                                           @RequestHeader(value = "Origin", required = false) String origin) {
        // Beschermt tegen een webpagina die via DNS-rebinding de lokale server aanroept.
        if (origin != null && !isLocal(origin)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        if (!message.isObject()) {
            return ResponseEntity.ok(error(null, -32600, "Alleen losse JSON-RPC-berichten worden ondersteund"));
        }
        JsonNode id = message.get("id");
        String method = message.path("method").asText("");
        if (id == null || id.isNull()) {
            // Een notificatie (zoals notifications/initialized) krijgt geen antwoord.
            return ResponseEntity.accepted().build();
        }
        return ResponseEntity.ok(switch (method) {
            case "initialize" -> result(id, initialize(message.path("params")));
            case "ping" -> result(id, mapper.createObjectNode());
            case "tools/list" -> result(id, listTools());
            case "tools/call" -> result(id, callTool(message.path("params")));
            default -> error(id, -32601, "Onbekende methode: " + method);
        });
    }

    @GetMapping("/mcp")
    public ResponseEntity<Void> noStream() {
        // Geen server-initiated berichten; de spec staat 405 hier toe.
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).header("Allow", "POST").build();
    }

    private ObjectNode initialize(JsonNode params) {
        String requested = params.path("protocolVersion").asText("");
        ObjectNode result = mapper.createObjectNode()
                .put("protocolVersion", SUPPORTED_VERSIONS.contains(requested) ? requested : SUPPORTED_VERSIONS.getFirst());
        result.putObject("capabilities").putObject("tools").put("listChanged", false);
        result.putObject("serverInfo").put("name", "hivebrain").put("version", "0.2.0");
        result.put("instructions", INSTRUCTIONS);
        return result;
    }

    private ObjectNode listTools() {
        ObjectNode result = mapper.createObjectNode();
        ArrayNode list = result.putArray("tools");
        for (McpTool tool : tools.values()) {
            list.addObject().put("name", tool.name()).put("description", tool.description())
                    .set("inputSchema", tool.inputSchema());
        }
        return result;
    }

    private ObjectNode callTool(JsonNode params) {
        McpTool tool = tools.get(params.path("name").asText(""));
        if (tool == null) {
            return toolResult("Onbekende tool: " + params.path("name").asText(""), true);
        }
        JsonNode arguments = params.has("arguments") ? params.get("arguments") : mapper.createObjectNode();
        try {
            return toolResult(tool.handler().apply(arguments), false);
        } catch (RuntimeException e) {
            // Fouten van de tool zelf gaan als tekst terug, zodat het model ze kan lezen en kan bijsturen.
            return toolResult(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), true);
        }
    }

    private ObjectNode toolResult(String text, boolean isError) {
        ObjectNode result = mapper.createObjectNode();
        result.putArray("content").addObject().put("type", "text").put("text", text);
        result.put("isError", isError);
        return result;
    }

    private ObjectNode result(JsonNode id, JsonNode result) {
        ObjectNode response = mapper.createObjectNode().put("jsonrpc", "2.0");
        response.set("id", id);
        response.set("result", result);
        return response;
    }

    private ObjectNode error(JsonNode id, int code, String message) {
        ObjectNode response = mapper.createObjectNode().put("jsonrpc", "2.0");
        response.set("id", id == null ? mapper.nullNode() : id);
        response.putObject("error").put("code", code).put("message", message);
        return response;
    }

    private static boolean isLocal(String origin) {
        try {
            String host = URI.create(origin).getHost();
            return "localhost".equals(host) || "127.0.0.1".equals(host) || "[::1]".equals(host) || "::1".equals(host);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
