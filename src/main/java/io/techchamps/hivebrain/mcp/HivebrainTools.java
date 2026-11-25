package io.techchamps.hivebrain.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.KnowledgeItem;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.NewKnowledge;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.Scope;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.SearchHit;
import io.techchamps.hivebrain.knowledge.KnowledgeService;
import io.techchamps.hivebrain.project.Project;
import io.techchamps.hivebrain.project.ProjectService;
import io.techchamps.hivebrain.run.ArtifactService;
import io.techchamps.hivebrain.run.RunModels.ArtifactSummary;
import io.techchamps.hivebrain.run.RunModels.Run;
import io.techchamps.hivebrain.run.RunModels.RunDetail;
import io.techchamps.hivebrain.run.RunModels.RunStatus;
import io.techchamps.hivebrain.run.RunModels.Step;
import io.techchamps.hivebrain.run.RunModels.StepStatus;
import io.techchamps.hivebrain.run.RunService;
import io.techchamps.hivebrain.workflow.NextAction;
import io.techchamps.hivebrain.workflow.PhaseExecutor;
import io.techchamps.hivebrain.workflow.Plan;
import io.techchamps.hivebrain.workflow.RepositoryKind;
import io.techchamps.hivebrain.workflow.WorkflowService;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import static io.techchamps.hivebrain.mcp.McpTool.schema;

/**
 * De tools waarmee je vanuit je repository, in Claude Code of Copilot, met de orchestrator praat. Ze zijn een dunne
 * laag over dezelfde services als de REST-API. Tools die bij een repository horen krijgen het pad van de huidige
 * werkmap; het project volgt uit de git-remote van die map.
 */
@Component
public class HivebrainTools {

    private static final String PATH_HELP = "Absoluut pad van de huidige werkmap (de repository waarin je werkt)";

    private static final String PROJECT_HELP = "Naam van een project (zie list_projects); alternatief voor path";

    private final ObjectMapper mapper;
    private final ProjectService projects;
    private final RunService runs;
    private final ArtifactService artifacts;
    private final KnowledgeService knowledge;
    private final PhaseExecutor executor;
    private final WorkflowService workflow;
    private final ProjectResolver resolver;

    public HivebrainTools(ObjectMapper mapper, ProjectService projects, RunService runs, ArtifactService artifacts,
                          KnowledgeService knowledge, PhaseExecutor executor, WorkflowService workflow,
                          ProjectResolver resolver) {
        this.mapper = mapper;
        this.projects = projects;
        this.runs = runs;
        this.artifacts = artifacts;
        this.knowledge = knowledge;
        this.executor = executor;
        this.workflow = workflow;
        this.resolver = resolver;
    }

    public List<McpTool> all() {
        return List.of(
                new McpTool("start_feature",
                        "Start een nieuwe feature in de repository waarin je werkt. Maakt een run met een eigen branch en "
                                + "laat standaard meteen de eerste fase (ontwerp) uitvoeren door een agent. De agent werkt "
                                + "op de achtergrond; volg de voortgang met status.",
                        schema(mapper, new String[]{"path", "title"},
                                "path", "string", PATH_HELP,
                                "title", "string", "Korte titel van de feature",
                                "description", "string", "Uitleg of eisen van de feature",
                                "execute", "boolean", "Direct de eerste fase starten (standaard true)",
                                "repositories", "string", "Raakt de feature meer repositories van het project, geef dan hier "
                                        + "de namen van de andere, komma-gescheiden. Het is dan één run: elke fase draait in "
                                        + "alle repositories waar hij bij hoort, met één goedkeuring per fase."),
                        this::startFeature),
                new McpTool("status",
                        "Toon waar het werk staat: met runId één run, met project alle lopende runs van dat project "
                                + "(naam, ook vanuit een repository die er zelf niet bij hoort), met path die van het project van "
                                + "deze repository. Zonder project en met een onbekende repository volgt een overzicht van alle "
                                + "projecten. Meldt per run wat de volgende stap is en de uitkomst van de laatste gate.",
                        schema(mapper, new String[]{},
                                "path", "string", PATH_HELP,
                                "project", "string", "Naam van een project (optioneel), zie list_projects",
                                "runId", "string", "Id van een run (optioneel)"),
                        this::status),
                new McpTool("execute_next",
                        "Voer de volgende fase van een run uit in deze repository (ook als een collega de vorige fase deed). "
                                + "Kan pas als de vorige fase is goedgekeurd of een poging mislukte. De agent draait op de achtergrond.",
                        schema(mapper, new String[]{"runId", "path"},
                                "runId", "string", "Id van de run",
                                "path", "string", PATH_HELP),
                        this::executeNext),
                new McpTool("confirm_plan",
                        "Hivebrain stelde na het ontwerp een uitvoeringsplan voor waarin fasen tegelijk draaien (bijvoorbeeld "
                                + "code en API-tests). Bevestig het met parallel true, of kies met parallel false om alles na "
                                + "elkaar te doen. Doe dit pas nadat de gebruiker het voorstel heeft gezien en heeft gekozen.",
                        schema(mapper, new String[]{"runId", "parallel"},
                                "runId", "string", "Id van de run",
                                "parallel", "boolean", "true = het voorstel uitvoeren, false = alles na elkaar",
                                "comment", "string", "Optionele opmerking"),
                        this::confirmPlan),
                new McpTool("approve",
                        "Keur de fase goed die op goedkeuring wacht (bij parallelle fasen allemaal tegelijk). Doe dit pas nadat de gebruiker het resultaat heeft "
                                + "gezien en akkoord is. Na de laatste fase wordt de run voltooid.",
                        schema(mapper, new String[]{"runId"},
                                "runId", "string", "Id van de run",
                                "comment", "string", "Optionele opmerking"),
                        a -> decide(a, Decision.APPROVE)),
                new McpTool("reject",
                        "Keur de fase af die op goedkeuring wacht. De opmerking gaat als feedback mee naar de volgende "
                                + "poging; geef dus aan wat er beter moet. Vraag de gebruiker eerst of die opmerking ook als les "
                                + "voor dit project bewaard moet worden, en zet dan saveAsLesson op true. Bewaar nooit een les "
                                + "zonder dat de gebruiker dat wil.",
                        schema(mapper, new String[]{"runId", "comment"},
                                "runId", "string", "Id van de run",
                                "comment", "string", "Wat er beter moet",
                                "saveAsLesson", "boolean", "Bewaar de opmerking ook als les voor dit project (standaard false)"),
                        a -> decide(a, Decision.REJECT)),
                new McpTool("abandon",
                        "Laat een lopende fase los die nooit klaar komt, bijvoorbeeld omdat de machine waarop hij draaide "
                                + "is uitgezet. Daarna kan de fase opnieuw.",
                        schema(mapper, new String[]{"runId"},
                                "runId", "string", "Id van de run",
                                "comment", "string", "Reden"),
                        a -> decide(a, Decision.ABANDON)),
                new McpTool("show_artifact",
                        "Toon een artefact van een run, bijvoorbeeld 'ontwerp' of 'mutation-rapport'. Zonder name volgt "
                                + "een overzicht van de beschikbare artefacten.",
                        schema(mapper, new String[]{"runId"},
                                "runId", "string", "Id van de run",
                                "name", "string", "Naam van het artefact (optioneel)"),
                        this::showArtifact),
                new McpTool("search_knowledge",
                        "Zoek in het gedeelde brein naar kennis (conventies, patronen, eerdere lessen) voor het project "
                                + "van deze repository.",
                        schema(mapper, new String[]{"query"},
                                "path", "string", PATH_HELP,
                                "project", "string", PROJECT_HELP,
                                "query", "string", "Waar je naar zoekt",
                                "phase", "string", "Beperk tot een fase, bijvoorbeeld CODE (optioneel)"),
                        this::searchKnowledge),
                new McpTool("list_knowledge",
                        "Toon de kennis van het project van deze repository (plus de globale kennis), zonder zoekvraag. Kies "
                                + "met status candidate de kandidaten die op een besluit wachten, met active wat agents meekrijgen, "
                                + "of met archived wat is weggezet. Zonder status zie je alles behalve gearchiveerd.",
                        schema(mapper, new String[]{},
                                "path", "string", PATH_HELP,
                                "project", "string", PROJECT_HELP,
                                "status", "string", "candidate, active of archived (optioneel)",
                                "phase", "string", "Beperk tot een fase, bijvoorbeeld CODE (optioneel)",
                                "type", "string", "Beperk tot een soort, bijvoorbeeld lesson (optioneel)"),
                        this::listKnowledge),
                new McpTool("add_knowledge",
                        "Leg kennis vast in het gedeelde brein, bijvoorbeeld een conventie of een les. Gebruik dit alleen op "
                                + "verzoek van de gebruiker: kennis die de gebruiker zelf laat vastleggen is meteen actief en gaat "
                                + "mee in de prompt van de agents. Zet candidate op true als de gebruiker het eerst wil laten "
                                + "beoordelen.",
                        schema(mapper, new String[]{"title", "content", "type"},
                                "path", "string", PATH_HELP,
                                "project", "string", PROJECT_HELP,
                                "title", "string", "Korte titel (max 200 tekens)",
                                "content", "string", "De kennis zelf (max 4000 tekens)",
                                "type", "string", "Soort, bijvoorbeeld convention, pattern of lesson",
                                "phase", "string", "Fase waar het bij hoort (optioneel)",
                                "global", "boolean", "Voor alle projecten in plaats van alleen dit project (standaard false)",
                                "candidate", "boolean", "Houd het eerst als kandidaat, tot een teamlid het activeert (standaard false)"),
                        this::addKnowledge),
                new McpTool("set_knowledge_status",
                        "Zet de status van een kennisitem: active (telt mee bij zoeken), candidate of archived. Gebruik dit "
                                + "alleen op verzoek van de gebruiker, bijvoorbeeld om een kandidaat te activeren.",
                        schema(mapper, new String[]{"id", "status"},
                                "id", "string", "Id van het kennisitem (zie search_knowledge)",
                                "status", "string", "active, candidate of archived"),
                        this::setKnowledgeStatus),
                new McpTool("abort_run",
                        "Breek een run af die niet meer doorgaat. Dit is niet terug te draaien; doe het alleen op verzoek "
                                + "van de gebruiker, bijvoorbeeld nadat een fase is geëscaleerd.",
                        schema(mapper, new String[]{"runId"}, "runId", "string", "Id van de run"),
                        this::abortRun),
                new McpTool("list_projects",
                        "Toon alle projecten in het brein met hun repositories.",
                        schema(mapper, new String[]{}),
                        a -> listProjects()),
                new McpTool("create_project",
                        "Maak een project in het brein: een groep repositories (naam en remote-URL) waaraan het team samen "
                                + "werkt. Daarna herkent Hivebrain die repositories vanuit hun map.",
                        createProjectSchema(),
                        this::createProject));
    }

    private ObjectNode createProjectSchema() {
        ObjectNode schema = schema(mapper, new String[]{"name", "repositories"},
                "name", "string", "Naam van het project");
        ObjectNode items = schema.with("properties").putObject("repositories")
                .put("type", "array").put("description", "De repositories van het project").putObject("items");
        items.put("type", "object");
        items.putObject("properties")
                .set("name", mapper.createObjectNode().put("type", "string").put("description", "Naam van de repository"));
        ((ObjectNode) items.get("properties")).set("remoteUrl",
                mapper.createObjectNode().put("type", "string").put("description", "Git remote-URL (origin)"));
        items.putArray("required").add("name").add("remoteUrl");
        return schema;
    }

    // ---- tools ----

    private String startFeature(JsonNode args) {
        var match = resolver.resolve(text(args, "path"));
        String title = required(args, "title");
        Run run = runs.start(match.project().id(), title, optional(args, "description"));
        RepositoryKind kind = RepositoryKind.detect(match.root());
        List<String> others = new java.util.ArrayList<>();
        String extra = optional(args, "repositories");
        if (extra != null) {
            for (String name : extra.split(",")) {
                String n = name.trim();
                if (n.isEmpty() || n.equals(match.repository()) || others.contains(n)) {
                    continue;
                }
                if (match.project().repositories().stream().noneMatch(r -> r.name().equals(n))) {
                    throw new IllegalArgumentException("Onbekende repository voor dit project: " + n + ". Bekend: "
                            + match.project().repositories().stream().map(Project.RepositoryRef::name).toList());
                }
                others.add(n);
            }
        }
        if (!others.isEmpty()) {
            List<String> all = new java.util.ArrayList<>();
            all.add(match.repository());
            all.addAll(others);
            runs.setPlan(run.id(), Plan.forRepositories(all).toJson(mapper));
        } else if (kind == RepositoryKind.FRONTEND) {
            runs.setPlan(run.id(), Plan.forKind(kind).toJson(mapper));   // een frontend heeft een eigen, kortere pipeline
        }
        StringBuilder sb = new StringBuilder("Run gestart voor project ").append(match.project().name())
                .append(" (repository ").append(match.repository()).append(").\n")
                .append("runId: ").append(run.id()).append("\nbranch: ").append(run.branch()).append('\n');
        if (args.path("execute").asBoolean(true)) {
            Step step = executor.start(run.id(), match.repository(), match.root());
            sb.append("Fase ").append(step.phase()).append(" is gestart op de achtergrond (agent ")
                    .append(step.agent()).append("). Vraag status om de uitkomst te zien.");
        } else {
            sb.append("Nog niets uitgevoerd; gebruik execute_next om de eerste fase te starten.");
        }
        return sb.toString();
    }

    private String status(JsonNode args) {
        String runId = optional(args, "runId");
        if (runId != null) {
            return describe(runs.getRun(uuid(runId)), true);
        }
        if (optional(args, "project") != null) {
            return projectStatus(projectFor(args));
        }
        Project project;
        try {
            project = resolver.resolve(text(args, "path")).project();
        } catch (IllegalArgumentException e) {
            if (projects.list().isEmpty()) {
                throw e;
            }
            StringBuilder sb = new StringBuilder("Deze repository hoort bij geen project; overzicht van alle projecten.\n\n");
            projects.list().forEach(p -> sb.append(projectStatus(p)).append('\n'));
            return sb.toString();
        }
        return projectStatus(project);
    }

    /** Project op naam (parameter project) of, zonder naam, via de repository (parameter path). */
    private Project projectFor(JsonNode args) {
        String name = optional(args, "project");
        if (name == null) {
            return resolver.resolve(text(args, "path")).project();
        }
        List<Project> all = projects.list();
        return all.stream().filter(p -> p.name().equalsIgnoreCase(name)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Onbekend project: " + name + ". Bekend: "
                        + all.stream().map(Project::name).toList()));
    }

    private String projectStatus(Project project) {
        List<Run> running = runs.listForProject(project.id(), RunStatus.RUNNING, 20);
        if (running.isEmpty()) {
            return "Project " + project.name() + ": geen lopende runs. Start er een met start_feature.";
        }
        StringBuilder sb = new StringBuilder("Project ").append(project.name()).append(": ")
                .append(running.size()).append(" lopende run(s)\n\n");
        running.forEach(r -> sb.append(describe(r, false)).append('\n'));
        return sb.toString();
    }

    private String executeNext(JsonNode args) {
        var match = resolver.resolve(text(args, "path"));
        Run run = runs.getRun(uuid(required(args, "runId")));
        if (!run.projectId().equals(match.project().id())) {
            throw new IllegalArgumentException("Deze run hoort bij een ander project dan de repository waarin je zit");
        }
        List<Step> started = executor.startAll(run.id(), match.repository(), match.root());
        if (started.size() == 1) {
            Step step = started.getFirst();
            return "Fase " + step.phase() + " (poging " + step.attempt() + ") is gestart op de achtergrond door agent "
                    + step.agent() + ". Vraag status om de uitkomst te zien.";
        }
        return "Parallel gestart op de achtergrond, elk in een eigen werkmap: "
                + String.join(", ", started.stream().map(s -> s.phase() + " (agent " + s.agent() + ")").toList())
                + ". Daarna worden ze samengevoegd en gecontroleerd. Vraag status om de uitkomst te zien.";
    }

    private enum Decision { APPROVE, REJECT, ABANDON }

    private String decide(JsonNode args, Decision decision) {
        UUID runId = uuid(required(args, "runId"));
        String comment = optional(args, "comment");
        RunDetail detail = runs.detail(runId);
        StepStatus wanted = decision == Decision.ABANDON ? StepStatus.RUNNING : StepStatus.WAITING_FOR_APPROVAL;
        List<Step> steps = detail.steps().stream().filter(s -> s.status() == wanted).toList();
        if (steps.isEmpty()) {
            throw new IllegalStateException(decision == Decision.ABANDON
                    ? "Deze run heeft geen lopende fase om los te laten"
                    : "Deze run heeft geen fase die op goedkeuring wacht. " + workflow.next(runId).message());
        }
        // Bij parallelle fasen gaat het besluit over de hele groep die nu wacht.
        for (Step step : steps) {
            switch (decision) {
                case APPROVE -> workflow.approve(step.id(), comment);
                case REJECT -> workflow.reject(step.id(), comment, args.path("saveAsLesson").asBoolean(false));
                case ABANDON -> workflow.abandon(step.id(), comment);
            }
        }
        String phases = String.join(", ", steps.stream().map(Step::phase).toList());
        return switch (decision) {
            case APPROVE -> "Fase " + phases + " goedgekeurd. " + nextMessage(runId);
            case REJECT -> "Fase " + phases + " afgekeurd" + (args.path("saveAsLesson").asBoolean(false)
                    ? " en de opmerking is bewaard als les voor dit project" : "") + ". " + nextMessage(runId);
            case ABANDON -> "Fase " + phases + " losgelaten. " + nextMessage(runId);
        };
    }

    private String confirmPlan(JsonNode args) {
        Plan plan = workflow.confirmPlan(uuid(required(args, "runId")), args.path("parallel").asBoolean(false),
                optional(args, "comment"));
        return (plan.parallel() ? "Plan bevestigd: " : "Alles gaat na elkaar: ") + plan.describe()
                + ". Gebruik execute_next om verder te gaan.";
    }

    /** De boodschap over wat er nu volgt, met bij een voorstel ook de vraag aan de gebruiker. */
    private String nextMessage(UUID runId) {
        return String.join(" ", workflow.nextAll(runId).stream().map(NextAction::message).toList());
    }

    private String showArtifact(JsonNode args) {
        UUID runId = uuid(required(args, "runId"));
        String name = optional(args, "name");
        List<ArtifactSummary> list = artifacts.list(runId, name);
        if (list.isEmpty()) {
            return name == null ? "Deze run heeft nog geen artefacten." : "Geen artefact met naam " + name + " in deze run.";
        }
        if (name == null) {
            StringBuilder sb = new StringBuilder("Artefacten:\n");
            list.forEach(a -> sb.append("- ").append(a.name()).append(" (versie ").append(a.version()).append(", fase ")
                    .append(a.phase()).append(")\n"));
            return sb.toString();
        }
        ArtifactSummary latest = list.stream().max(Comparator.comparingInt(ArtifactSummary::version)).orElseThrow();
        return artifacts.get(latest.id()).content();
    }

    private String searchKnowledge(JsonNode args) {
        List<SearchHit> hits = knowledge.search(projectFor(args).id(), required(args, "query"), optional(args, "phase"),
                null, 5);
        if (hits.isEmpty()) {
            return "Geen kennis gevonden.";
        }
        StringBuilder sb = new StringBuilder();
        for (SearchHit hit : hits) {
            KnowledgeItem item = hit.item();
            sb.append("- ").append(item.title()).append(" (id ").append(item.id()).append(") [").append(item.type()).append(", ").append(item.status())
                    .append("]: ").append(item.content().strip()).append('\n');
        }
        return sb.toString();
    }

    private String listKnowledge(JsonNode args) {
        String status = optional(args, "status");
        List<KnowledgeItem> items = knowledge.list(projectFor(args).id(), status, optional(args, "phase"),
                optional(args, "type"), 50);
        if (items.isEmpty()) {
            return status == null ? "Geen kennis gevonden." : "Geen kennis met status " + status + ".";
        }
        StringBuilder sb = new StringBuilder(items.size() + " kennisitem(s)"
                + (status == null ? "" : " met status " + status) + ":\n");
        for (KnowledgeItem item : items) {
            sb.append("- ").append(item.title()).append(" (id ").append(item.id()).append(")\n    ")
                    .append(item.type()).append(", ").append(item.status()).append(", ")
                    .append(item.scope().name().toLowerCase()).append(", fase ")
                    .append(item.phase() == null ? "alle" : item.phase())
                    .append(", zekerheid ").append(String.format(java.util.Locale.ROOT, "%.2f", item.confidence()))
                    .append(", ").append(item.usageCount()).append(" keer gebruikt\n    ")
                    .append(abbreviate(item.content())).append('\n');
        }
        return sb.toString();
    }

    private String addKnowledge(JsonNode args) {
        boolean global = args.path("global").asBoolean(false);
        Project project = global && optional(args, "project") == null && optional(args, "path") == null
                ? null : projectFor(args);
        KnowledgeItem item = knowledge.add(new NewKnowledge(global ? null : project.id(),
                global ? Scope.GLOBAL : Scope.PROJECT, optional(args, "phase"), required(args, "type"),
                required(args, "title"), required(args, "content"), null));
        // Wat de gebruiker zelf laat vastleggen heeft hij daarmee goedgekeurd; alleen op verzoek blijft het kandidaat.
        if (!args.path("candidate").asBoolean(false)) {
            item = knowledge.setStatus(item.id(), "active");
        }
        return "Kennis vastgelegd als " + item.status() + " (id " + item.id() + ").";
    }

    private String setKnowledgeStatus(JsonNode args) {
        KnowledgeItem item = knowledge.setStatus(uuid(required(args, "id")), required(args, "status"));
        return "Kennis \"" + item.title() + "\" heeft nu status " + item.status() + ".";
    }

    private String abortRun(JsonNode args) {
        Run run = runs.finish(uuid(required(args, "runId")), RunStatus.ABORTED);
        return "Run \"" + run.title() + "\" is afgebroken.";
    }

    private String listProjects() {
        List<Project> all = projects.list();
        if (all.isEmpty()) {
            return "Nog geen projecten. Maak er een met create_project.";
        }
        StringBuilder sb = new StringBuilder();
        for (Project p : all) {
            sb.append("- ").append(p.name()).append(": ");
            sb.append(String.join(", ", p.repositories().stream().map(r -> r.name() + " (" + r.remoteUrl() + ")").toList()));
            sb.append('\n');
        }
        return sb.toString();
    }

    private String createProject(JsonNode args) {
        List<Project.RepositoryRef> repos = new ArrayList<>();
        for (JsonNode r : args.path("repositories")) {
            repos.add(new Project.RepositoryRef(required(r, "name"), required(r, "remoteUrl")));
        }
        Project project = projects.create(required(args, "name"), repos);
        return "Project " + project.name() + " aangemaakt met " + repos.size() + " repository(s).";
    }

    // ---- hulpmiddelen ----

    private String describe(Run run, boolean withSteps) {
        List<NextAction> actions = workflow.nextAll(run.id());
        // Zolang een fase nog loopt is de run BUSY, ook als een parallelle fase al klaar is (hivebrain-wait leest dit).
        NextAction next = actions.stream().filter(a -> a.type() == NextAction.Type.BUSY).findFirst().orElse(actions.getFirst());
        StringBuilder sb = new StringBuilder("Run \"").append(run.title()).append("\"\n")
                .append("  runId: ").append(run.id()).append("\n  status: ").append(run.status())
                .append("\n  branch: ").append(run.branch()).append("\n  volgende: ").append(next.type()).append(" - ")
                .append(next.message()).append('\n');
        if (actions.size() > 1) {
            sb.append("  parallel: ").append(String.join(", ", actions.stream()
                    .map(a -> a.phase() + "=" + a.type()).toList())).append('\n');
        }
        Plan plan = Plan.fromJson(runs.plan(run.id()));
        if (plan != null) {
            sb.append("  plan: ").append(plan.describe()).append(plan.confirmed() ? "" : " (voorstel, wacht op bevestiging)").append('\n');
        }
        List<Step> steps = runs.detail(run.id()).steps();
        if (!steps.isEmpty()) {
            Step last = steps.getLast();
            sb.append("  laatste stap: ").append(last.phase()).append(" poging ").append(last.attempt()).append(", ")
                    .append(last.status());
            if (last.gateOutcome() != null && last.gateOutcome().hasNonNull("summary")) {
                sb.append(" - ").append(abbreviate(last.gateOutcome().get("summary").asText()));
            }
            sb.append('\n');
        }
        List<KnowledgeItem> proposals = knowledge.list(run.projectId(), "candidate", null, "lesson", 50).stream()
                .filter(k -> run.id().equals(k.sourceRunId())).toList();
        if (!proposals.isEmpty()) {
            sb.append("  voorgestelde lessen (wachten op jouw besluit, zie set_knowledge_status):\n");
            proposals.forEach(k -> sb.append("    - ").append(k.title()).append(" (id ").append(k.id()).append(")\n"));
        }
        if (withSteps) {
            steps.forEach(s -> sb.append("    ").append(s.phase()).append(" #").append(s.attempt()).append(" ")
                    .append(s.status()).append(" (").append(s.performedBy()).append(")\n"));
        }
        return sb.toString();
    }

    private static String abbreviate(String s) {
        String firstLines = s.length() > 600 ? s.substring(0, 600) + "..." : s;
        return firstLines.strip();
    }

    private static String text(JsonNode args, String name) {
        return args.path(name).asText(null);
    }

    private static String optional(JsonNode args, String name) {
        String v = args.path(name).asText(null);
        return v == null || v.isBlank() ? null : v;
    }

    private static String required(JsonNode args, String name) {
        String v = optional(args, name);
        if (v == null) {
            throw new IllegalArgumentException("Parameter " + name + " is verplicht");
        }
        return v;
    }

    private static UUID uuid(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Geen geldig id: " + value);
        }
    }
}
