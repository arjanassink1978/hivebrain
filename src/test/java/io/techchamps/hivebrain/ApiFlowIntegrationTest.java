package io.techchamps.hivebrain;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** De hele fase-1 flow via de REST API, zoals een agent of UI hem zou gebruiken. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class ApiFlowIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    DatabaseReset reset;

    @BeforeEach
    void setUp() {
        reset.run();
    }

    @Test
    void runIsLoggedAndKnowledgeIsFoundThroughTheApi() throws Exception {
        String projectId = create("/api/projects",
                "{\"name\":\"webshop\",\"repositories\":[{\"name\":\"api\",\"remoteUrl\":\"git@github.com:acme/api.git\"}]}");
        String runId = create("/api/projects/" + projectId + "/runs",
                "{\"title\":\"Orders endpoint\",\"description\":\"GET /orders\"}");
        String stepId = create("/api/runs/" + runId + "/steps", "{\"phase\":\"CODE\",\"agent\":\"developer\"}");

        mvc.perform(post("/api/runs/" + runId + "/events").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"llm.call\",\"stepId\":\"" + stepId + "\",\"payload\":{\"model\":\"claude\"},"
                                + "\"inputTokens\":100,\"outputTokens\":50,\"costUsd\":0.01}"))
                .andExpect(status().isCreated());
        mvc.perform(patch("/api/steps/" + stepId).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"APPROVED\",\"approval\":{\"by\":\"arjan\",\"approved\":true}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"));
        mvc.perform(post("/api/runs/" + runId + "/finish").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"COMPLETED\"}"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/runs/" + runId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.run.status").value("COMPLETED"))
                .andExpect(jsonPath("$.steps.length()").value(1))
                .andExpect(jsonPath("$.events.length()").value(5))
                .andExpect(jsonPath("$.totals.inputTokens").value(100));

        mvc.perform(post("/api/knowledge").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scope\":\"GLOBAL\",\"phase\":\"CODE\","
                                + "\"type\":\"convention\",\"title\":\"Foutafhandeling\","
                                + "\"content\":\"Gooi domeinexcepties en vertaal ze centraal naar problem details\","
                                + "\"sourceRunId\":\"" + runId + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("candidate"));

        mvc.perform(get("/api/knowledge/search").param("q", "excepties problem details"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].item.title").value("Foutafhandeling"));
    }

    @Test
    void projectKnowledgeIsOnlyReturnedForThatProject() throws Exception {
        String projectA = create("/api/projects", "{\"name\":\"a\"}");
        String projectB = create("/api/projects", "{\"name\":\"b\"}");
        create("/api/knowledge", "{\"projectId\":\"" + projectA + "\",\"scope\":\"PROJECT\",\"type\":\"convention\","
                + "\"title\":\"Pakketstructuur\",\"content\":\"Gebruik controller service repository lagen\"}");

        mvc.perform(get("/api/knowledge/search").param("projectId", projectA).param("q", "pakketstructuur lagen"))
                .andExpect(jsonPath("$.length()").value(1));
        mvc.perform(get("/api/knowledge/search").param("projectId", projectB).param("q", "pakketstructuur lagen"))
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void artifactsRunListingAndKnowledgeManagementWorkThroughTheApi() throws Exception {
        String projectId = create("/api/projects", "{\"name\":\"shop\"}");
        String runId = create("/api/projects/" + projectId + "/runs", "{\"title\":\"Run\"}");

        String artifactId = create("/api/runs/" + runId + "/artifacts",
                "{\"phase\":\"DESIGN\",\"type\":\"design\",\"name\":\"ontwerp\",\"content\":\"# Ontwerp\"}");
        mvc.perform(get("/api/artifacts/" + artifactId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value("# Ontwerp"))
                .andExpect(jsonPath("$.version").value(1));
        mvc.perform(get("/api/runs/" + runId + "/artifacts"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].content").doesNotExist())
                .andExpect(jsonPath("$[0].sizeBytes").value(9));
        mvc.perform(get("/api/projects/" + projectId + "/runs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(runId));

        String knowledgeId = create("/api/knowledge", "{\"scope\":\"GLOBAL\","
                + "\"type\":\"convention\",\"title\":\"Titel\",\"content\":\"Inhoud van de regel\"}");
        mvc.perform(patch("/api/knowledge/" + knowledgeId + "/status").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"active\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("active"));
        mvc.perform(get("/api/knowledge").param("status", "active"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));
        mvc.perform(patch("/api/knowledge/" + knowledgeId + "/status").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"onzin\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(delete("/api/knowledge/" + knowledgeId)).andExpect(status().isNoContent());
        mvc.perform(get("/api/knowledge/" + knowledgeId)).andExpect(status().isNotFound());
    }

    @Test
    void teamMembersCanSeeWhatToPickUpAndWhichRepositoriesAreAvailableLocally() throws Exception {
        String projectId = create("/api/projects",
                "{\"name\":\"overdracht\",\"repositories\":[{\"name\":\"api\",\"remoteUrl\":\"git@github.com:acme/api.git\"}]}");
        String runId = create("/api/projects/" + projectId + "/runs", "{\"title\":\"Orders endpoint\"}");
        String stepId = create("/api/runs/" + runId + "/steps", "{\"phase\":\"CODE\",\"agent\":\"developer\"}");
        mvc.perform(patch("/api/steps/" + stepId).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"WAITING_FOR_APPROVAL\",\"commits\":{\"api\":\"abc123\"}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.commits.api").value("abc123"));

        // Een tweede fase kan pas starten als de eerste is goedgekeurd.
        mvc.perform(post("/api/runs/" + runId + "/steps").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phase\":\"UNIT\",\"agent\":\"unit-test-agent\"}"))
                .andExpect(status().isConflict());

        mvc.perform(get("/api/work"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].run.id").value(runId))
                .andExpect(jsonPath("$[0].run.branch").value(org.hamcrest.Matchers.startsWith("hivebrain/")))
                .andExpect(jsonPath("$[0].openStep.status").value("WAITING_FOR_APPROVAL"));
        mvc.perform(get("/api/runs").param("status", "RUNNING"))
                .andExpect(jsonPath("$.length()").value(1));

        mvc.perform(get("/api/projects/" + projectId + "/local-repositories"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("api"))
                .andExpect(jsonPath("$[0].remoteUrl").value("git@github.com:acme/api.git"))
                .andExpect(jsonPath("$[0].available").value(false));
    }

    @Test
    void publishesTheOpenApiDescription() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/runs/{runId}/artifacts']").exists())
                .andExpect(jsonPath("$.paths['/api/knowledge/search']").exists())
                .andExpect(jsonPath("$.paths['/api/teams']").doesNotExist());
    }

    @Test
    void reportsClientErrorsAsProblemDetails() throws Exception {
        mvc.perform(get("/api/runs/" + UUID.randomUUID()))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/projects").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/knowledge/search").param("q", "  "))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/knowledge").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scope\":\"PROJECT\",\"type\":\"convention\",\"title\":\"t\",\"content\":\"c\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void refusesDuplicateProjectNames() throws Exception {
        String body = "{\"name\":\"uniek\"}";

        mvc.perform(post("/api/projects").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/projects").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict());
    }

    /** POST een JSON-body, verwacht 201 en geef het id uit het antwoord terug. */
    private String create(String url, String json) throws Exception {
        MvcResult result = mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isCreated())
                .andReturn();
        return mapper.readTree(result.getResponse().getContentAsString()).get("id").asText();
    }
}
