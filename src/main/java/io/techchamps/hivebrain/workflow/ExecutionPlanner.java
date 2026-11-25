package io.techchamps.hivebrain.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.techchamps.hivebrain.agent.AgentRequest;
import io.techchamps.hivebrain.agent.AgentResult;
import io.techchamps.hivebrain.agent.AgentRuntime;
import io.techchamps.hivebrain.run.ArtifactService;
import io.techchamps.hivebrain.run.RunModels.ArtifactSummary;
import io.techchamps.hivebrain.run.RunModels.Step;
import io.techchamps.hivebrain.run.RunService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Optional;
import java.util.UUID;

/**
 * Bepaalt na het goedgekeurde ontwerp welke fasen tegelijk kunnen draaien. Een goedkoop model leest het ontwerp en geeft
 * een voorstel met reden. Het voorstel is bindend voor niemand: een teamlid bevestigt het (of kiest sequentieel), en bij
 * elke twijfel of fout draaien de fasen gewoon na elkaar.
 */
@Component
public class ExecutionPlanner {

    private static final Logger log = LoggerFactory.getLogger(ExecutionPlanner.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String SYSTEM = """
            Je plant het werk aan een feature voor een Java-project. Je krijgt het goedgekeurde ontwerp. Beslis welke fasen
            tegelijk mogen draaien, elk door een eigen agent in een eigen werkmap. Wees terughoudend: parallel werken
            levert samenvoegconflicten op als agents dezelfde bestanden raken.

            - parallelCodeAndApiTests: true alleen als het ontwerp de API duidelijk vastlegt (methode, pad, request en response)
              zodat API-tests te schrijven zijn zonder de code te zien, en de feature vooral nieuwe bestanden toevoegt in plaats van
              veel bestaande code te wijzigen.
            - parallelUnitAndComponentTests: true als de feature uit meerdere samenwerkende klassen bestaat, zodat unit- en
              componenttests aparte bestanden opleveren. Bij een triviale feature van een of twee klassen: false.

            Antwoord met alleen een JSON-object, zonder uitleg eromheen:
            {"parallelCodeAndApiTests": false, "parallelUnitAndComponentTests": false, "reason": "korte reden in het Nederlands"}
            """;

    private final AgentRuntime agent;
    private final RunService runs;
    private final ArtifactService artifacts;
    private final WorkflowProperties properties;
    private final ModelRouter router;
    private final ObjectMapper mapper;

    public ExecutionPlanner(AgentRuntime agent, RunService runs, ArtifactService artifacts,
                            WorkflowProperties properties, ModelRouter router, ObjectMapper mapper) {
        this.agent = agent;
        this.runs = runs;
        this.artifacts = artifacts;
        this.properties = properties;
        this.router = router;
        this.mapper = mapper;
    }

    /** Stelt het plan op en bewaart het. Is er iets te bevestigen, dan staat het als voorstel in de run. */
    public Plan propose(UUID runId) {
        Plan plan;
        Step design = runs.detail(runId).steps().stream().filter(s -> s.phase().equals(Phase.DESIGN.name()))
                .max(Comparator.comparing(Step::startedAt)).orElse(null);
        try {
            plan = ask(runId, design);
        } catch (RuntimeException | IOException e) {
            log.warn("Plannen van run {} mislukte", runId, e);
            plan = Plan.sequential("Het plannen mislukte; de fasen draaien na elkaar");
        }
        runs.setPlan(runId, plan.toJson(mapper));
        if (!plan.confirmed()) {
            String text = "Voorstel: " + plan.describe() + "\n\n" + plan.reason()
                    + "\n\nBevestig met confirm_plan, of kies sequentieel (parallel: false).";
            artifacts.add(runId, design == null ? null : design.id(), "PLAN", "plan", "uitvoeringsplan", "text/markdown", text);
            runs.addEvent(runId, design == null ? null : design.id(), "plan.proposed", plan.toJson(mapper), 0, 0, BigDecimal.ZERO);
        }
        return plan;
    }

    private Plan ask(UUID runId, Step design) throws IOException {
        String text = artifacts.list(runId, "ontwerp").stream().max(Comparator.comparingInt(ArtifactSummary::version))
                .map(a -> artifacts.get(a.id()).content()).orElse("");
        var choice = router.choose("PLAN", 1, 1);
        Path dir = Files.createTempDirectory("hivebrain-plan-");
        try {
            AgentResult result = agent.run(new AgentRequest(dir, SYSTEM, "# Goedgekeurd ontwerp\n" + text, choice.model(),
                    properties.maxBudgetUsd(), null, choice.env()));
            ObjectNode payload = mapper.createObjectNode().put("phase", "PLAN").put("agent", "planner")
                    .put("success", result.success()).put("modelTier", choice.tier()).put("modelReason", choice.reason());
            if (result.model() != null) {
                payload.put("model", result.model());
            }
            runs.addEvent(runId, design == null ? null : design.id(), "agent.call", payload,
                    (int) result.inputTokens(), (int) result.outputTokens(), BigDecimal.valueOf(result.costUsd()));
            Optional<Plan> parsed = result.success() ? parse(result.output()) : Optional.empty();
            Plan proposal = parsed.orElse(null);
            if (proposal == null) {
                return Plan.sequential("Geen bruikbaar voorstel van de planner; de fasen draaien na elkaar");
            }
            return proposal.parallel() ? proposal : Plan.sequential(proposal.reason());
        } finally {
            try (var files = Files.walk(dir)) {
                files.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    /** Leest het JSON-antwoord van de planner; leeg als het niet bruikbaar is. */
    static Optional<Plan> parse(String output) {
        if (output == null) {
            return Optional.empty();
        }
        int from = output.indexOf('{'), to = output.lastIndexOf('}');
        if (from < 0 || to <= from) {
            return Optional.empty();
        }
        try {
            JsonNode json = MAPPER.readTree(output.substring(from, to + 1));
            if (!json.has("parallelCodeAndApiTests") || !json.has("parallelUnitAndComponentTests")) {
                return Optional.empty();
            }
            return Optional.of(Plan.proposal(json.get("parallelCodeAndApiTests").asBoolean(false),
                    json.get("parallelUnitAndComponentTests").asBoolean(false), json.path("reason").asText("")));
        } catch (IOException e) {
            return Optional.empty();
        }
    }
}
