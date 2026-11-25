package io.techchamps.hivebrain.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.function.Function;

/** Een tool die een MCP-client (Claude Code, Copilot) kan aanroepen. */
public record McpTool(String name, String description, ObjectNode inputSchema, Function<JsonNode, String> handler) {

    /** Bouwt een JSON-schema voor de argumenten: paren van naam, type en beschrijving. */
    public static ObjectNode schema(ObjectMapper mapper, String[] required, String... properties) {
        ObjectNode schema = mapper.createObjectNode().put("type", "object");
        ObjectNode props = schema.putObject("properties");
        for (int i = 0; i + 2 < properties.length; i += 3) {
            props.putObject(properties[i]).put("type", properties[i + 1]).put("description", properties[i + 2]);
        }
        var req = schema.putArray("required");
        for (String r : required) {
            req.add(r);
        }
        return schema;
    }
}
