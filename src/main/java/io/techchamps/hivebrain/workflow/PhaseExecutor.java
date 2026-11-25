package io.techchamps.hivebrain.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.techchamps.hivebrain.agent.AgentRequest;
import io.techchamps.hivebrain.agent.AgentResult;
import io.techchamps.hivebrain.agent.AgentRuntime;
import io.techchamps.hivebrain.agent.PromptBuilder;
import io.techchamps.hivebrain.agent.SkillLoader;
import io.techchamps.hivebrain.build.MavenRunner;
import io.techchamps.hivebrain.build.MutationReport;
import io.techchamps.hivebrain.git.GitRepo;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.SearchHit;
import io.techchamps.hivebrain.knowledge.KnowledgeService;
import io.techchamps.hivebrain.project.LocalRepositories;
import io.techchamps.hivebrain.project.Project;
import io.techchamps.hivebrain.project.ProjectService;
import io.techchamps.hivebrain.run.ArtifactService;
import io.techchamps.hivebrain.run.RunModels.ArtifactSummary;
import io.techchamps.hivebrain.run.RunModels.Run;
import io.techchamps.hivebrain.run.RunModels.Step;
import io.techchamps.hivebrain.run.RunModels.StepStatus;
import io.techchamps.hivebrain.run.RunService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Voert één fase van een run uit op de lokale kloon: agent aanroepen, gate controleren, committen en de uitkomst in het
 * brein vastleggen. De stap eindigt in WAITING_FOR_APPROVAL (gate gehaald) of FAILED (gate gemist); een teamlid keurt
 * daarna goed of af (zie {@link WorkflowService}).
 */
@Service
public class PhaseExecutor {

    private static final Logger log = LoggerFactory.getLogger(PhaseExecutor.class);
    private static final int KNOWLEDGE_LIMIT = 5;

    private final RunService runs;
    private final ArtifactService artifacts;
    private final ProjectService projects;
    private final LocalRepositories localRepositories;
    private final KnowledgeService knowledge;
    private final AgentRuntime agent;
    private final SkillLoader skills;
    private final MavenRunner maven;
    private final WorkflowEngine engine;
    private final WorkflowProperties properties;
    private final ObjectMapper mapper;
    private final ExecutorService background = Executors.newVirtualThreadPerTaskExecutor();

    public PhaseExecutor(RunService runs, ArtifactService artifacts, ProjectService projects,
                         LocalRepositories localRepositories, KnowledgeService knowledge, AgentRuntime agent,
                         SkillLoader skills, MavenRunner maven, WorkflowEngine engine,
                         WorkflowProperties properties, ObjectMapper mapper) {
        this.runs = runs;
        this.artifacts = artifacts;
        this.projects = projects;
        this.localRepositories = localRepositories;
        this.knowledge = knowledge;
        this.agent = agent;
        this.skills = skills;
        this.maven = maven;
        this.engine = engine;
        this.properties = properties;
        this.mapper = mapper;
    }

    /** Alles wat een uitvoering nodig heeft, vastgelegd op het moment dat de stap is geclaimd. */
    private record Job(Step step, Run run, Project project, String repository, Path dir, Step previous) {
    }

    /** Claimt de volgende stap en voert hem op de achtergrond uit. Geeft de lopende stap meteen terug. */
    public Step start(UUID runId, String repository) {
        return start(runId, repository, null);
    }

    /** Als {@link #start(UUID, String)}, maar de agent werkt in {@code dir} in plaats van het geconfigureerde pad. */
    public Step start(UUID runId, String repository, Path dir) {
        Job job = claim(runId, repository, dir);
        background.submit(() -> perform(job));
        return job.step();
    }

    /** Claimt de volgende stap en wacht tot hij klaar is. Voor tests en scripts. */
    public Step startAndWait(UUID runId, String repository) {
        Job job = claim(runId, repository, null);
        perform(job);
        return runs.getStep(job.step().id());
    }

    private Job claim(UUID runId, String repository, Path explicitDir) {
        Run run = runs.getRun(runId);
        Project project = projects.get(run.projectId());
        NextAction action = engine.decide(runs.detail(runId).steps(), project.thresholds().maxAttempts());
        if (!action.canExecute()) {
            throw new IllegalStateException("Er is nu niets uit te voeren voor run " + runId + ": " + action.message());
        }
        String repoName;
        Path dir;
        if (explicitDir != null) {
            // De aanroeper zit al in de kloon (bijvoorbeeld via MCP); dan is geen configuratie nodig.
            repoName = repository;
            dir = explicitDir;
        } else {
            LocalRepositories.Status repo = pickRepository(project, repository);
            repoName = repo.name();
            dir = Path.of(repo.localPath());
        }
        new GitRepo(dir).checkoutOrCreate(run.branch());
        Step step = runs.startStep(runId, action.phase().name(), action.phase().agent());
        return new Job(step, run, project, repoName, dir, action.previous());
    }

    private LocalRepositories.Status pickRepository(Project project, String name) {
        List<LocalRepositories.Status> all = localRepositories.statusFor(project);
        LocalRepositories.Status repo;
        if (name == null || name.isBlank()) {
            if (all.size() != 1) {
                throw new IllegalArgumentException("Dit project heeft " + all.size()
                        + " repositories; geef aan in welke de agent werkt (repository)");
            }
            repo = all.getFirst();
        } else {
            repo = all.stream().filter(r -> r.name().equals(name)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Onbekende repository voor dit project: " + name));
        }
        if (!repo.available()) {
            throw new IllegalStateException("Repository " + repo.name() + " is hier niet beschikbaar: " + repo.problem());
        }
        return repo;
    }

    private void perform(Job job) {
        Phase phase = Phase.parse(job.step().phase()).orElseThrow();
        try {
            Outcome outcome = work(phase, job);
            ObjectNode commits = mapper.createObjectNode();
            if (phase != Phase.DESIGN) {
                commits.put(job.repository(), new GitRepo(job.dir()).commitAll(
                        "hivebrain: " + phase + " (poging " + job.step().attempt() + ") voor " + job.run().title()));
            }
            outcome.details().put("passed", outcome.passed()).put("summary", outcome.summary());
            runs.updateStep(job.step().id(),
                    outcome.passed() ? StepStatus.WAITING_FOR_APPROVAL : StepStatus.FAILED,
                    outcome.details(), null, commits.isEmpty() ? null : commits);
        } catch (RuntimeException e) {
            log.warn("Fase {} van run {} mislukte", phase, job.run().id(), e);
            ObjectNode details = mapper.createObjectNode().put("passed", false)
                    .put("summary", "Uitvoering mislukte: " + e.getMessage());
            runs.updateStep(job.step().id(), StepStatus.FAILED, details, null, null);
        }
    }

    private record Outcome(boolean passed, String summary, ObjectNode details) {
        static Outcome of(boolean passed, String summary, ObjectNode details) {
            return new Outcome(passed, summary, details);
        }
    }

    private Outcome work(Phase phase, Job job) {
        ObjectNode details = mapper.createObjectNode();
        double minCoverage = job.project().thresholds().lineCoverage();
        switch (phase) {
            case DESIGN -> {
                AgentResult r = callAgent(phase, job, task(phase, job), null);
                if (!r.success() || r.output().isBlank()) {
                    return failedAgent(r, details);
                }
                artifacts.add(job.run().id(), job.step().id(), phase.name(), "design", "ontwerp", "text/markdown", r.output());
                return Outcome.of(true, "Ontwerp opgeleverd (zie artefact ontwerp)", details);
            }
            case CODE -> {
                AgentResult r = callAgent(phase, job, task(phase, job), feedback(job));
                if (!r.success()) {
                    return failedAgent(r, details);
                }
                var build = maven.compile(job.dir());
                details.put("compiles", build.success());
                return build.success()
                        ? Outcome.of(true, "Code compileert", details)
                        : Outcome.of(false, "Code compileert niet:\n" + build.output(), details);
            }
            case UNIT -> {
                AgentResult r = callAgent(phase, job, task(phase, job), feedback(job));
                if (!r.success()) {
                    return failedAgent(r, details);
                }
                var coverage = maven.coverage(job.dir());
                details.put("testsPassed", coverage.testsPassed()).put("lineCoverage", coverage.lineCoverage())
                        .put("threshold", minCoverage);
                if (!coverage.testsPassed()) {
                    return Outcome.of(false, "Tests falen:\n" + coverage.output(), details);
                }
                boolean ok = coverage.lineCoverage() >= minCoverage;
                return Outcome.of(ok, String.format("Line coverage %.1f%% (drempel %.0f%%)", coverage.lineCoverage(), minCoverage), details);
            }
            case COMPONENT, API_FLOW -> {
                AgentResult r = callAgent(phase, job, task(phase, job), feedback(job));
                if (!r.success()) {
                    return failedAgent(r, details);
                }
                var build = maven.test(job.dir());
                details.put("testsPassed", build.success());
                return build.success()
                        ? Outcome.of(true, "Tests slagen", details)
                        : Outcome.of(false, "Tests falen:\n" + build.output(), details);
            }
            case MUTATION -> {
                return mutationLoop(phase, job, details);
            }
            default -> throw new IllegalStateException("Fase " + phase + " kan niet worden uitgevoerd");
        }
    }

    /** Draai PIT; zijn er te veel overlevers, laat de agent tests toevoegen en draai opnieuw, tot het maximum. */
    private Outcome mutationLoop(Phase phase, Job job, ObjectNode details) {
        double threshold = job.project().thresholds().mutationScore();
        int maxIterations = job.project().thresholds().maxAttempts();
        details.put("threshold", threshold);
        MutationReport report = null;
        for (int iteration = 1; iteration <= maxIterations; iteration++) {
            try {
                report = maven.mutation(job.dir());
            } catch (IllegalStateException e) {
                return Outcome.of(false, e.getMessage(), details);
            }
            details.put("iterations", iteration).put("mutationScore", report.score())
                    .put("survivors", report.survivors().size());
            artifacts.add(job.run().id(), job.step().id(), phase.name(), "mutation-report", "mutation-rapport",
                    "text/markdown", String.format("Iteratie %d: score %.1f%% (%d van %d mutanten gedood)%n%n%s",
                            iteration, report.score(), report.detected(), report.total(), report.survivorsAsText()));
            if (report.score() >= threshold) {
                return Outcome.of(true, String.format("Mutation score %.1f%% (drempel %.0f%%) na %d iteratie(s)",
                        report.score(), threshold, iteration), details);
            }
            if (iteration == maxIterations) {
                break;
            }
            String gaps = "De mutation score is " + String.format("%.1f", report.score()) + "% en moet minimaal "
                    + (int) threshold + "% zijn. Overlevende mutanten:\n" + report.survivorsAsText();
            AgentResult r = callAgent(phase, job, task(phase, job), gaps);
            if (!r.success()) {
                return failedAgent(r, details);
            }
            var tests = maven.test(job.dir());
            if (!tests.success()) {
                return Outcome.of(false, "Tests falen na de laatste aanpassing:\n" + tests.output(), details);
            }
        }
        return Outcome.of(false, String.format("Mutation score %.1f%% blijft onder de drempel van %.0f%% na %d iteraties",
                report.score(), threshold, maxIterations), details);
    }

    private Outcome failedAgent(AgentResult r, ObjectNode details) {
        return Outcome.of(false, "Agent mislukte: " + (r.error() == null ? "geen uitvoer" : r.error()), details);
    }

    /** Roept de agent aan met skill, taak, feedback en kennis, en logt tokens en kosten in de run. */
    private AgentResult callAgent(Phase phase, Job job, String task, String feedback) {
        List<SearchHit> hits = knowledge.search(job.project().id(), job.run().title() + " " + phase, phase.name(), null, KNOWLEDGE_LIMIT);
        String prompt = PromptBuilder.build(task, feedback, hits);
        AgentResult result = agent.run(new AgentRequest(job.dir(), skills.load(phase.skill()), prompt,
                properties.model(), properties.maxBudgetUsd()));
        ObjectNode payload = mapper.createObjectNode().put("phase", phase.name()).put("agent", phase.agent())
                .put("success", result.success()).put("knowledgeItems", hits.size());
        if (result.model() != null) {
            payload.put("model", result.model());
        }
        if (result.error() != null) {
            payload.put("error", result.error());
        }
        runs.addEvent(job.run().id(), job.step().id(), "agent.call", payload,
                (int) result.inputTokens(), (int) result.outputTokens(), BigDecimal.valueOf(result.costUsd()));
        return result;
    }

    private String task(Phase phase, Job job) {
        StringBuilder sb = new StringBuilder("Feature: ").append(job.run().title());
        if (job.run().description() != null && !job.run().description().isBlank()) {
            sb.append("\n").append(job.run().description());
        }
        sb.append("\nBranch: ").append(job.run().branch());
        switch (phase) {
            case DESIGN -> sb.append("\n\nWerk het functioneel ontwerp uit en geef het als markdown terug.");
            case CODE -> {
                sb.append("\n\nImplementeer de feature.");
                designArtifact(job).ifPresent(d -> sb.append("\n\n# Goedgekeurd ontwerp\n").append(d));
            }
            case UNIT -> sb.append("\n\nSchrijf unit tests voor de code van deze feature. Bekijk de wijzigingen op de branch met git.");
            case COMPONENT -> sb.append("\n\nSchrijf componenttests voor deze feature.");
            case API_FLOW -> sb.append("\n\nSchrijf API-flow tests met RestAssured voor deze feature.");
            case MUTATION -> sb.append("\n\nVerbeter de tests zodat overlevende mutanten worden gedood.");
            default -> {
            }
        }
        return sb.toString();
    }

    private java.util.Optional<String> designArtifact(Job job) {
        List<ArtifactSummary> list = artifacts.list(job.run().id(), "ontwerp");
        return list.stream().max(java.util.Comparator.comparingInt(ArtifactSummary::version))
                .map(a -> artifacts.get(a.id()).content());
    }

    /** Feedback uit de vorige poging van dezelfde fase: waarom hij faalde of afgekeurd werd. */
    private String feedback(Job job) {
        Step previous = job.previous();
        if (previous == null || !previous.phase().equals(job.step().phase())) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        if (previous.gateOutcome() != null && previous.gateOutcome().hasNonNull("summary")) {
            sb.append(previous.gateOutcome().get("summary").asText());
        }
        if (previous.approval() != null && previous.approval().hasNonNull("comment")) {
            sb.append("\nOpmerking van het teamlid: ").append(previous.approval().get("comment").asText());
        }
        return sb.isEmpty() ? null : sb.toString();
    }

    @PreDestroy
    void shutdown() {
        background.shutdown();
    }
}
