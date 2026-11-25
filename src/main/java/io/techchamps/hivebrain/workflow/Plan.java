package io.techchamps.hivebrain.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;

/**
 * In welke volgorde de fasen van een run draaien: stappen die na elkaar komen, met per stap een of meer fasen die
 * tegelijk mogen. Hivebrain stelt een plan voor; pas na bevestiging van een teamlid draait iets parallel.
 *
 * @param stages    fasen per stap; fasen in dezelfde stap draaien tegelijk
 * @param reason    waarom dit plan is voorgesteld
 * @param confirmed of een teamlid het plan heeft bevestigd
 * @param repositories de repositories waarin deze run werkt (de eerste is de hoofdrepository); leeg is een gewone run
 *                     in de repository waarin hij is gestart
 */
public record Plan(List<List<Phase>> stages, String reason, boolean confirmed, List<String> repositories) {

    public Plan {
        repositories = repositories == null ? List.of() : List.copyOf(repositories);
    }

    public Plan(List<List<Phase>> stages, String reason, boolean confirmed) {
        this(stages, reason, confirmed, List.of());
    }

    /** Eén run over meerdere repositories: alle fasen, elke fase draait in de repositories waar hij bij hoort. */
    public static Plan forRepositories(List<String> repositories) {
        return new Plan(Phase.pipeline().stream().map(List::of).toList(),
                "Eén run over " + String.join(", ", repositories) + ": elke fase draait in de repositories waar hij bij hoort",
                true, repositories);
    }

    /** De standaard: alle fasen na elkaar. Er valt niets te bevestigen. */
    public static Plan sequential(String reason) {
        return new Plan(Phase.pipeline().stream().map(List::of).toList(), reason, true);
    }

    /** Het vaste plan voor dit soort repository: alle fasen ervan na elkaar. Er valt niets te bevestigen. */
    public static Plan forKind(RepositoryKind kind) {
        String reason = kind == RepositoryKind.FRONTEND
                ? "Frontend-repository: ontwerp, code en tests, na elkaar"
                : "Alle fasen na elkaar";
        return new Plan(kind.pipeline().stream().map(List::of).toList(), reason, true);
    }

    /** De fasen van dit plan in volgorde, elke fase één keer. */
    public List<Phase> phases() {
        return stages.stream().flatMap(List::stream).distinct().toList();
    }

    /**
     * Een voorstel. Alleen deze combinaties kunnen parallel: code met API-tests (de tests volgen het ontwerp) en unit- met
     * componenttests (beide testen bestaande code). Ontwerp en mutation staan altijd op zichzelf.
     */
    public static Plan proposal(boolean codeAndApiTests, boolean unitAndComponentTests, String reason) {
        List<List<Phase>> stages = new ArrayList<>();
        stages.add(List.of(Phase.DESIGN));
        stages.add(codeAndApiTests ? List.of(Phase.CODE, Phase.API_FLOW) : List.of(Phase.CODE));
        if (unitAndComponentTests) {
            stages.add(List.of(Phase.UNIT, Phase.COMPONENT));
        } else {
            stages.add(List.of(Phase.UNIT));
            stages.add(List.of(Phase.COMPONENT));
        }
        if (!codeAndApiTests) {
            stages.add(List.of(Phase.API_FLOW));
        }
        stages.add(List.of(Phase.MUTATION));
        return new Plan(List.copyOf(stages), reason, false);
    }

    public Plan confirm() {
        return new Plan(stages, reason, true, repositories);
    }

    public boolean parallel() {
        return stages.stream().anyMatch(stage -> stage.size() > 1);
    }

    /** Bijvoorbeeld {@code DESIGN -> CODE | API_FLOW -> UNIT | COMPONENT -> MUTATION}. */
    public String describe() {
        return String.join(" -> ", stages.stream()
                .map(stage -> String.join(" | ", stage.stream().map(Phase::name).toList())).toList());
    }

    public ObjectNode toJson(ObjectMapper mapper) {
        ObjectNode node = mapper.createObjectNode().put("reason", reason).put("confirmed", confirmed);
        if (!repositories.isEmpty()) {
            ArrayNode repos = node.putArray("repositories");
            repositories.forEach(repos::add);
        }
        ArrayNode all = node.putArray("stages");
        stages.forEach(stage -> {
            ArrayNode names = all.addArray();
            stage.forEach(p -> names.add(p.name()));
        });
        return node;
    }

    public static Plan fromJson(JsonNode node) {
        if (node == null || !node.has("stages")) {
            return null;
        }
        List<List<Phase>> stages = new ArrayList<>();
        for (JsonNode stage : node.get("stages")) {
            List<Phase> phases = new ArrayList<>();
            stage.forEach(name -> Phase.parse(name.asText()).ifPresent(phases::add));
            stages.add(List.copyOf(phases));
        }
        List<String> repositories = new ArrayList<>();
        node.path("repositories").forEach(n -> repositories.add(n.asText()));
        return new Plan(List.copyOf(stages), node.path("reason").asText(""), node.path("confirmed").asBoolean(false), repositories);
    }
}
