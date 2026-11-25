package io.techchamps.hivebrain.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.techchamps.hivebrain.DatabaseReset;
import io.techchamps.hivebrain.TestcontainersConfig;
import io.techchamps.hivebrain.git.GitRepo;
import io.techchamps.hivebrain.workflow.FakeAgentRuntime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Praten met de orchestrator via MCP, zoals Claude Code of Copilot dat doet, vanuit een kloon van een repository. */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfig.class, McpIntegrationTest.Fakes.class})
class McpIntegrationTest {

    @TestConfiguration
    static class Fakes {
        @Bean
        @Primary
        FakeAgentRuntime fakeAgent() {
            return new FakeAgentRuntime();
        }
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired DatabaseReset reset;

    @TempDir Path repo;
    int nextId = 1;

    @BeforeEach
    void setUp() throws Exception {
        reset.run();
        GitRepo git = new GitRepo(repo);
        git.git("init", "-q", "-b", "main");
        git.git("remote", "add", "origin", "git@github.com:acme/orders.git");
        Files.writeString(repo.resolve("README.md"), "orders");
        git.commitAll("start");
    }

    @Test
    void completesTheMcpHandshakeAndListsTheTools() throws Exception {
        JsonNode init = rpc("initialize", "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},"
                + "\"clientInfo\":{\"name\":\"test\",\"version\":\"1\"}}").get("result");
        assertThat(init.get("protocolVersion").asText()).isEqualTo("2025-06-18");
        assertThat(init.get("serverInfo").get("name").asText()).isEqualTo("hivebrain");
        assertThat(init.get("capabilities").has("tools")).isTrue();

        mvc.perform(post("/mcp").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}"))
                .andExpect(status().isAccepted());

        JsonNode tools = rpc("tools/list", "{}").get("result").get("tools");
        assertThat(tools).extracting(t -> t.get("name").asText()).contains("start_feature", "status", "execute_next",
                "approve", "reject", "abandon", "show_artifact", "search_knowledge", "add_knowledge", "create_project",
                "set_knowledge_status", "list_knowledge", "abort_run");
        assertThat(tools).allSatisfy(t -> assertThat(t.get("inputSchema").get("type").asText()).isEqualTo("object"));

        assertThat(rpc("onzin", "{}").get("error").get("code").asInt()).isEqualTo(-32601);
        assertThat(rpc("initialize", "{\"protocolVersion\":\"1999-01-01\"}").get("result").get("protocolVersion").asText())
                .isEqualTo("2025-06-18");
    }

    @Test
    void refusesBrowserOriginsFromOtherHosts() throws Exception {
        String ping = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}";

        mvc.perform(post("/mcp").contentType(MediaType.APPLICATION_JSON).header("Origin", "https://evil.example").content(ping))
                .andExpect(status().isForbidden());
        mvc.perform(post("/mcp").contentType(MediaType.APPLICATION_JSON).header("Origin", "http://localhost:3000").content(ping))
                .andExpect(status().isOk());
        mvc.perform(get("/mcp")).andExpect(status().isMethodNotAllowed());
    }

    @Test
    void talkingToTheOrchestratorFromInsideARepository() throws Exception {
        // Een repository die bij geen project hoort, krijgt een duidelijke aanwijzing.
        Tool unknown = call("start_feature", args("path", repo.toString(), "title", "Iets"));
        assertThat(unknown.error()).isTrue();
        assertThat(unknown.text()).contains("hoort bij geen enkel project", "create_project");

        // Het project wordt aangemaakt met een andere notatie van dezelfde remote; de kloon wordt toch herkend.
        Tool created = call("create_project", "{\"name\":\"orders\",\"repositories\":[{\"name\":\"orders-api\","
                + "\"remoteUrl\":\"https://github.com/acme/orders.git\"}]}");
        assertThat(created.error()).isFalse();

        Tool started = call("start_feature", args("path", repo.toString(), "title", "Verzendkosten",
                "description", "Gratis verzending vanaf 50 euro"));
        assertThat(started.error()).as(started.text()).isFalse();
        assertThat(started.text()).contains("orders-api", "branch: hivebrain/", "Fase DESIGN is gestart");
        String runId = line(started.text(), "runId: ");

        // De designer draait op de achtergrond; daarna wacht de fase op goedkeuring.
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(call("status", args("runId", runId)).text()).contains("AWAIT_APPROVAL"));
        assertThat(call("status", args("path", repo.toString())).text()).contains("1 lopende run", runId);
        assertThat(call("show_artifact", args("runId", runId, "name", "ontwerp")).text()).contains("Verzendkosten");
        assertThat(call("show_artifact", args("runId", runId)).text()).contains("- ontwerp");

        // Goedkeuren opent de volgende fase; afkeuren zonder wachtende fase geeft een leesbare fout.
        Tool approved = call("approve", args("runId", runId, "comment", "prima"));
        assertThat(approved.text()).contains("DESIGN goedgekeurd", "CODE");
        Tool again = call("approve", args("runId", runId));
        assertThat(again.error()).isTrue();
        assertThat(again.text()).contains("geen fase die op goedkeuring wacht");

        // Een run kan worden afgebroken.
        String other = line(call("start_feature", args("path", repo.toString(), "title", "Tweede", "execute", "false")).text(), "runId: ");
        assertThat(call("abort_run", args("runId", other)).text()).contains("afgebroken");

        // De code-fase vanuit de kloon starten.
        assertThat(call("execute_next", args("runId", runId, "path", repo.toString())).text()).contains("Fase CODE");
        // De stap draait op de achtergrond (hier faalt hij snel: de kloon heeft geen pom); wacht tot hij klaar is
        // zodat de test niet opruimt terwijl hij nog loopt.
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(call("status", args("runId", runId)).text()).doesNotContain("BUSY"));
    }

    @Test
    void searchesAndAddsKnowledgeForTheProjectOfTheRepository() throws Exception {
        call("create_project", "{\"name\":\"orders\",\"repositories\":[{\"name\":\"orders-api\","
                + "\"remoteUrl\":\"git@github.com:acme/orders.git\"}]}");

        Tool added = call("add_knowledge", args("path", repo.toString(), "title", "Foutafhandeling",
                "content", "Vertaal domeinexcepties centraal naar problem details", "type", "convention"));
        assertThat(added.text()).contains("active");   // wat de gebruiker laat vastleggen is meteen actief

        Tool candidate = call("add_knowledge", "{\"path\":\"" + repo + "\",\"title\":\"Nog beoordelen\","
                + "\"content\":\"Een voorstel dat eerst bekeken moet worden\",\"type\":\"lesson\",\"candidate\":true}");
        assertThat(candidate.text()).contains("candidate");

        String candidates = call("list_knowledge", args("path", repo.toString(), "status", "candidate")).text();
        assertThat(candidates).contains("Nog beoordelen", "candidate").doesNotContain("Foutafhandeling");
        assertThat(call("list_knowledge", args("path", repo.toString(), "status", "active")).text())
                .contains("Foutafhandeling").doesNotContain("Nog beoordelen");
        assertThat(call("list_knowledge", args("path", repo.toString())).text()).contains("Foutafhandeling", "Nog beoordelen");
        assertThat(call("list_knowledge", args("path", repo.toString(), "status", "onzin")).error()).isTrue();

        assertThat(call("search_knowledge", args("path", repo.toString(), "query", "excepties problem details")).text())
                .contains("Foutafhandeling");
        var found = java.util.regex.Pattern.compile("\\(id ([0-9a-f-]{36})\\)")
                .matcher(call("search_knowledge", args("path", repo.toString(), "query", "excepties")).text());
        assertThat(found.find()).isTrue();
        String knowledgeId = found.group(1);
        assertThat(call("set_knowledge_status", args("id", knowledgeId, "status", "active")).text()).contains("active");
        assertThat(call("set_knowledge_status", args("id", knowledgeId, "status", "onzin")).error()).isTrue();
        assertThat(call("list_projects", "{}").text()).contains("orders", "orders-api");
        assertThat(call("approve", args("runId", "geen-uuid")).text()).contains("Geen geldig id");
        assertThat(call("nonexistent", "{}").error()).isTrue();
    }

    // ---- hulpmiddelen ----

    record Tool(String text, boolean error) {
    }

    private Tool call(String name, String arguments) throws Exception {
        JsonNode result = rpc("tools/call", "{\"name\":\"" + name + "\",\"arguments\":" + arguments + "}").get("result");
        return new Tool(result.get("content").get(0).get("text").asText(), result.get("isError").asBoolean());
    }

    private JsonNode rpc(String method, String params) throws Exception {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":" + nextId++ + ",\"method\":\"" + method + "\",\"params\":" + params + "}";
        String response = mvc.perform(post("/mcp").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return mapper.readTree(response);
    }

    private String args(String... pairs) {
        var node = mapper.createObjectNode();
        for (int i = 0; i < pairs.length; i += 2) {
            node.put(pairs[i], pairs[i + 1]);
        }
        return node.toString();
    }

    private static String line(String text, String prefix) {
        return text.lines().filter(l -> l.startsWith(prefix)).findFirst().orElseThrow().substring(prefix.length()).strip();
    }
}
