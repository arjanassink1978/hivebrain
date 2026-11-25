package io.techchamps.hivebrain.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.techchamps.hivebrain.agent.AgentListener;
import io.techchamps.hivebrain.agent.AgentRequest;
import io.techchamps.hivebrain.agent.AgentResult;
import io.techchamps.hivebrain.agent.AgentRuntime;
import io.techchamps.hivebrain.agent.PromptBuilder;
import io.techchamps.hivebrain.agent.SkillLoader;
import io.techchamps.hivebrain.build.MavenRunner;
import io.techchamps.hivebrain.build.NpmRunner;
import io.techchamps.hivebrain.flow.FlowBus;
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
import java.util.ArrayList;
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
    private final NpmRunner npm;
    private final WorkflowEngine engine;
    private final WorkflowProperties properties;
    private final ObjectMapper mapper;
    private final FlowBus flow;
    private final ModelRouter router;
    private final KnowledgeLearning learning;
    private final ExecutorService background = Executors.newVirtualThreadPerTaskExecutor();

    public PhaseExecutor(RunService runs, ArtifactService artifacts, ProjectService projects,
                         LocalRepositories localRepositories, KnowledgeService knowledge, AgentRuntime agent,
                         SkillLoader skills, MavenRunner maven, NpmRunner npm, WorkflowEngine engine,
                         WorkflowProperties properties, ObjectMapper mapper, FlowBus flow, ModelRouter router,
                         KnowledgeLearning learning) {
        this.runs = runs;
        this.artifacts = artifacts;
        this.projects = projects;
        this.localRepositories = localRepositories;
        this.knowledge = knowledge;
        this.agent = agent;
        this.skills = skills;
        this.maven = maven;
        this.npm = npm;
        this.engine = engine;
        this.properties = properties;
        this.mapper = mapper;
        this.flow = flow;
        this.router = router;
        this.learning = learning;
    }

    /** Alles wat een uitvoering nodig heeft, vastgelegd op het moment dat de stap is geclaimd. */
    private record Job(Step step, Run run, Project project, String repository, Path dir, Path home, Step previous,
                       List<Target> targets) {
        Job(Step step, Run run, Project project, String repository, Path dir, Path home, Step previous) {
            this(step, run, project, repository, dir, home, previous, List.of(new Target(repository, dir)));
        }

        /** Dezelfde taak in een andere werkmap (een eigen worktree voor een parallelle fase). */
        Job withDir(Path other) {
            return new Job(step, run, project, repository, other, home, previous, targets);
        }

        /** Dezelfde taak in een van de repositories van de run. */
        Job withTarget(Target target) {
            return new Job(step, run, project, target.name(), target.dir(), target.dir(), previous, targets);
        }

        boolean multiRepository() {
            return targets.size() > 1;
        }
    }

    /** Een repository waarin een run werkt, met de map op deze machine. */
    private record Target(String name, Path dir) {
    }

    /** Claimt de volgende stap en voert hem op de achtergrond uit. Geeft de lopende stap meteen terug. */
    public Step start(UUID runId, String repository) {
        return start(runId, repository, null);
    }

    /** Als {@link #start(UUID, String)}, maar de agent werkt in {@code dir} in plaats van het geconfigureerde pad. */
    public Step start(UUID runId, String repository, Path dir) {
        return startAll(runId, repository, dir).getFirst();
    }

    /**
     * Start alle fasen die nu aan de beurt zijn. Volgens een bevestigd parallel plan zijn dat er meerdere; ze draaien dan
     * tegelijk, elk in een eigen worktree, en worden daarna samengevoegd en gecontroleerd.
     */
    public List<Step> startAll(UUID runId, String repository, Path dir) {
        List<Job> jobs = claimAll(runId, repository, dir);
        background.submit(() -> run(jobs));
        return jobs.stream().map(Job::step).toList();
    }

    /** Claimt de volgende stap en wacht tot hij klaar is. Voor tests en scripts. */
    public Step startAndWait(UUID runId, String repository) {
        List<Job> jobs = claimAll(runId, repository, null);
        run(jobs);
        return runs.getStep(jobs.getFirst().step().id());
    }

    /** Alle stappen die {@link #startAndWait} startte, na afloop; voor parallelle fasen. */
    public List<Step> startAllAndWait(UUID runId, String repository) {
        List<Job> jobs = claimAll(runId, repository, null);
        run(jobs);
        return jobs.stream().map(j -> runs.getStep(j.step().id())).toList();
    }

    private void run(List<Job> jobs) {
        if (jobs.size() == 1) {
            perform(jobs.getFirst());
        } else {
            performParallel(jobs);
        }
    }

    private List<Job> claimAll(UUID runId, String repository, Path explicitDir) {
        Run run = runs.getRun(runId);
        Project project = projects.get(run.projectId());
        List<NextAction> actions = engine.decideStage(runs.detail(runId).steps(), project.thresholds().maxAttempts(),
                Plan.fromJson(runs.plan(runId)));
        List<NextAction> startable = actions.stream().filter(NextAction::canExecute).toList();
        if (startable.isEmpty()) {
            throw new IllegalStateException("Er is nu niets uit te voeren voor run " + runId + ": "
                    + String.join("; ", actions.stream().map(NextAction::message).toList()));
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
        List<Target> targets = resolveTargets(Plan.fromJson(runs.plan(runId)), project, repoName, dir);
        targets.forEach(t -> new GitRepo(t.dir()).checkoutOrCreate(run.branch()));
        boolean concurrent = actions.size() > 1;   // naast deze fase staat een andere fase van het plan open
        List<Job> jobs = new ArrayList<>();
        for (NextAction action : startable) {
            Step step = runs.startStep(runId, action.phase().name(), action.phase().agent(), concurrent);
            jobs.add(new Job(step, run, project, repoName, dir, dir, action.previous(), targets));
        }
        return jobs;
    }

    /**
     * De repositories waarin deze run werkt. Een gewone run werkt in de repository waarin hij is gestart; een run over
     * meerdere repositories (zie het plan) ook in de andere. Die staan in de geconfigureerde map, of naast de repository
     * waarin je werkt.
     */
    private List<Target> resolveTargets(Plan plan, Project project, String repoName, Path dir) {
        if (plan == null || plan.repositories().size() < 2) {
            return List.of(new Target(repoName, dir));
        }
        List<LocalRepositories.Status> local = localRepositories.statusFor(project);
        List<Target> targets = new ArrayList<>();
        for (String name : plan.repositories()) {
            if (name.equals(repoName)) {
                targets.add(new Target(name, dir));
                continue;
            }
            Path found = local.stream().filter(r -> r.name().equals(name) && r.available())
                    .map(r -> Path.of(r.localPath())).findFirst().orElse(null);
            if (found == null && dir.getParent() != null && java.nio.file.Files.exists(dir.getParent().resolve(name).resolve(".git"))) {
                found = dir.getParent().resolve(name);
            }
            if (found == null) {
                throw new IllegalStateException("Repository " + name + " is hier niet beschikbaar: geen map "
                        + "ingesteld (hivebrain.repositories." + name + ") en niet naast " + dir);
            }
            targets.add(new Target(name, found));
        }
        return List.copyOf(targets);
    }

    /** De repositories waarin een fase draait: het ontwerp in de hoofdrepository, de rest overal waar de fase bij hoort. */
    private List<Target> applicable(Phase phase, Job job) {
        if (!job.multiRepository()) {
            return List.of(new Target(job.repository(), job.dir()));
        }
        if (phase == Phase.DESIGN) {
            return List.of(job.targets().getFirst());
        }
        return job.targets().stream()
                .filter(t -> RepositoryKind.detect(t.dir()).pipeline().contains(phase)).toList();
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
            List<Target> targets = applicable(phase, job);
            java.util.Map<String, String> bases = new java.util.HashMap<>();
            targets.forEach(t -> bases.put(t.name(), new GitRepo(t.dir()).head()));
            Outcome outcome = workAll(phase, job, targets);
            ObjectNode commits = mapper.createObjectNode();
            if (phase != Phase.DESIGN) {
                for (Target t : targets) {
                    commits.put(t.name(), new GitRepo(t.dir()).commitAll(
                            "hivebrain: " + phase + " (poging " + job.step().attempt() + ") voor " + job.run().title()));
                    reportResult(phase, job.withTarget(t), t.dir(), bases.get(t.name()));
                }
                if (outcome.passed()) {
                    push(job, targets);
                }
            }
            outcome.details().put("passed", outcome.passed()).put("summary", outcome.summary());
            Step done = runs.updateStep(job.step().id(),
                    outcome.passed() ? StepStatus.WAITING_FOR_APPROVAL : StepStatus.FAILED,
                    outcome.details(), null, commits.isEmpty() ? null : commits);
            if (!outcome.passed()) {
                learning.afterStep(done, StepStatus.FAILED);
            } else {
                learning.proposeFromRecovery(done, job.previous());
            }
        } catch (RuntimeException e) {
            log.warn("Fase {} van run {} mislukte", phase, job.run().id(), e);
            ObjectNode details = mapper.createObjectNode().put("passed", false)
                    .put("summary", "Uitvoering mislukte: " + e.getMessage());
            learning.afterStep(runs.updateStep(job.step().id(), StepStatus.FAILED, details, null, null), StepStatus.FAILED);
        }
    }

    /** Een parallelle fase: eigen worktree en branch, tot de agent klaar is en de branch is samengevoegd. */
    private static final class Lane {
        final Job job;
        Job inWorktree;
        Path worktree;
        String base;
        String branch;
        Outcome failure;

        Lane(Job job) {
            this.job = job;
        }

        Phase phase() {
            return Phase.parse(job.step().phase()).orElseThrow();
        }
    }

    /**
     * Laat de agents van de fasen tegelijk werken, elk in een eigen worktree. Daarna worden de branches samengevoegd op de
     * runbranch (bij een conflict draait die fase later opnieuw, alleen) en draaien de gates op het geheel.
     */
    private void performParallel(List<Job> jobs) {
        GitRepo main = new GitRepo(jobs.getFirst().home());
        String branch = jobs.getFirst().run().branch();
        List<Lane> lanes = jobs.stream().map(Lane::new).toList();
        try {
            for (Lane lane : lanes) {
                try {
                    lane.worktree = java.nio.file.Files.createTempDirectory("hivebrain-" + lane.phase().name().toLowerCase() + "-");
                    lane.branch = branch + "-" + lane.phase().name().toLowerCase();
                    main.addWorktree(lane.worktree, lane.branch, branch);
                    lane.inWorktree = lane.job.withDir(lane.worktree);
                    lane.base = new GitRepo(lane.worktree).head();
                } catch (java.io.IOException | RuntimeException e) {
                    lane.failure = Outcome.of(false, "Kon geen eigen werkmap maken voor " + lane.phase() + ": " + e.getMessage(),
                            mapper.createObjectNode());
                }
            }
            lanes.stream().filter(l -> l.failure == null)
                    .map(l -> java.util.concurrent.CompletableFuture.runAsync(() -> agentInLane(l), background))
                    .toList().forEach(java.util.concurrent.CompletableFuture::join);
            for (Lane lane : lanes) {
                if (lane.failure == null && !main.merge(lane.branch, "hivebrain: " + lane.phase() + " samengevoegd voor "
                        + lane.job.run().title())) {
                    lane.failure = Outcome.of(false, "Samenvoegen van " + lane.phase() + " gaf een conflict met een andere "
                            + "parallelle fase. Deze fase draait opnieuw, nu op het samengevoegde resultaat.",
                            mapper.createObjectNode());
                }
            }
        } finally {
            for (Lane lane : lanes) {
                cleanup(main, lane);
            }
        }
        for (Lane lane : lanes) {
            Outcome outcome;
            try {
                outcome = lane.failure != null ? lane.failure : gatePart(lane.phase(), lane.job);
            } catch (RuntimeException e) {
                log.warn("Gate van fase {} van run {} mislukte", lane.phase(), lane.job.run().id(), e);
                outcome = Outcome.of(false, "Controle mislukte: " + e.getMessage(), mapper.createObjectNode());
            }
            ObjectNode commits = mapper.createObjectNode();
            if (lane.failure == null) {
                commits.put(lane.job.repository(), main.head());
            }
            outcome.details().put("passed", outcome.passed()).put("summary", outcome.summary()).put("parallel", true);
            Step laneDone = runs.updateStep(lane.job.step().id(),
                    outcome.passed() ? StepStatus.WAITING_FOR_APPROVAL : StepStatus.FAILED,
                    outcome.details(), null, commits.isEmpty() ? null : commits);
            if (!outcome.passed()) {
                learning.afterStep(laneDone, StepStatus.FAILED);
            } else {
                learning.proposeFromRecovery(laneDone, lane.job.previous());
            }
        }
    }

    private void agentInLane(Lane lane) {
        try {
            Outcome failed = agentPart(lane.phase(), lane.inWorktree);
            if (failed != null) {
                lane.failure = failed;
                return;
            }
            new GitRepo(lane.worktree).commitAll("hivebrain: " + lane.phase() + " (poging " + lane.job.step().attempt()
                    + ") voor " + lane.job.run().title());
            if (lane.base != null) {
                reportResult(lane.phase(), lane.job, lane.worktree, lane.base);
            }
        } catch (RuntimeException e) {
            log.warn("Fase {} van run {} mislukte", lane.phase(), lane.job.run().id(), e);
            lane.failure = Outcome.of(false, "Uitvoering mislukte: " + e.getMessage(), mapper.createObjectNode());
        }
    }

    private void cleanup(GitRepo main, Lane lane) {
        try {
            if (lane.worktree != null) {
                main.removeWorktree(lane.worktree);
            }
        } catch (RuntimeException e) {
            log.warn("Kon worktree {} niet opruimen", lane.worktree, e);
        }
        try {
            if (lane.branch != null) {
                main.deleteBranch(lane.branch);
            }
        } catch (RuntimeException e) {
            log.warn("Kon branch {} niet verwijderen", lane.branch, e);
        }
    }

    private record Outcome(boolean passed, String summary, ObjectNode details) {
        static Outcome of(boolean passed, String summary, ObjectNode details) {
            return new Outcome(passed, summary, details);
        }
    }

    /**
     * Pusht de runbranch van elke repository naar de remote, zodat een collega de run vanaf een andere machine kan
     * voortzetten. Een mislukte push stopt de fase niet, maar komt wel als gebeurtenis in de run.
     */
    private void push(Job job, List<Target> targets) {
        if (!properties.pushAfterPhase()) {
            return;
        }
        for (Target t : targets) {
            GitRepo git = new GitRepo(t.dir());
            ObjectNode payload = mapper.createObjectNode().put("repository", t.name()).put("branch", job.run().branch());
            try {
                if (!git.hasRemote()) {
                    continue;
                }
                git.push(job.run().branch());
                runs.addEvent(job.run().id(), job.step().id(), "git.pushed", payload, 0, 0, java.math.BigDecimal.ZERO);
            } catch (RuntimeException e) {
                log.warn("Push van {} voor run {} mislukte", t.name(), job.run().id(), e);
                payload.put("error", String.valueOf(e.getMessage()));
                runs.addEvent(job.run().id(), job.step().id(), "git.push_failed", payload, 0, 0, java.math.BigDecimal.ZERO);
            }
        }
    }

    /** Voert de fase uit in elke repository waar hij bij hoort; hij slaagt als dat overal lukt. */
    private Outcome workAll(Phase phase, Job job, List<Target> targets) {
        if (targets.isEmpty()) {
            return Outcome.of(true, "Niet van toepassing: geen van de repositories heeft deze fase", mapper.createObjectNode());
        }
        if (targets.size() == 1) {
            return work(phase, job.withTarget(targets.getFirst()));
        }
        ObjectNode details = mapper.createObjectNode();
        ObjectNode perRepository = mapper.createObjectNode();
        StringBuilder summary = new StringBuilder();
        boolean passed = true;
        boolean first = true;
        for (Target t : targets) {
            Outcome o = work(phase, job.withTarget(t));
            if (first) {
                details.setAll(o.details());
                first = false;
            }
            perRepository.set(t.name(), o.details().deepCopy().put("passed", o.passed()).put("summary", o.summary()));
            summary.append('[').append(t.name()).append("] ").append(o.summary()).append('\n');
            if (!o.passed()) {
                passed = false;
                break;
            }
        }
        details.set("repositories", perRepository);
        return Outcome.of(passed, summary.toString().strip(), details);
    }

    private Outcome work(Phase phase, Job job) {
        ObjectNode details = mapper.createObjectNode();
        double minCoverage = job.project().thresholds().lineCoverage();
        switch (phase) {
            case DESIGN -> {
                AgentResult r = callAgent(phase, job, task(phase, job), feedback(job));
                if (!r.success() || r.output().isBlank()) {
                    return failedAgent(r, details);
                }
                artifacts.add(job.run().id(), job.step().id(), phase.name(), "design", "ontwerp", "text/markdown", r.output());
                return Outcome.of(true, "Ontwerp opgeleverd (zie artefact ontwerp)", details);
            }
            case CODE, UNIT, COMPONENT, API_FLOW -> {
                Outcome failed = agentPart(phase, job);
                return failed != null ? failed : gatePart(phase, job);
            }
            case MUTATION -> {
                return mutationLoop(phase, job, details);
            }
            default -> throw new IllegalStateException("Fase " + phase + " kan niet worden uitgevoerd");
        }
    }

    /** Het agent-deel van een fase in de werkmap van de taak. Geeft een mislukte uitkomst, of null als de agent slaagde. */
    private Outcome agentPart(Phase phase, Job job) {
        AgentResult r = callAgent(phase, job, task(phase, job), feedback(job));
        return r.success() ? null : failedAgent(r, mapper.createObjectNode());
    }

    /** De gate van een fase: controleert het resultaat in de hoofdmap van de repository. */
    private Outcome gatePart(Phase phase, Job job) {
        if (RepositoryKind.detect(job.dir()) == RepositoryKind.FRONTEND) {
            return frontendGate(phase, job);
        }
        ObjectNode details = mapper.createObjectNode();
        double minCoverage = job.project().thresholds().lineCoverage();
        switch (phase) {
            case CODE -> {
                var build = gate(phase, job, "mvn compile", () -> maven.compile(job.dir()), r -> r.success(), r -> r.output());
                details.put("compiles", build.success());
                return build.success()
                        ? Outcome.of(true, "Code compileert", details)
                        : Outcome.of(false, "Code compileert niet:\n" + build.output(), details);
            }
            case UNIT -> {
                var coverage = gate(phase, job, "mvn test + JaCoCo", () -> maven.coverage(job.dir()), r -> r.testsPassed(), r -> r.output());
                details.put("testsPassed", coverage.testsPassed()).put("lineCoverage", coverage.lineCoverage())
                        .put("threshold", minCoverage);
                if (!coverage.testsPassed()) {
                    return Outcome.of(false, "Tests falen:\n" + coverage.output(), details);
                }
                boolean ok = coverage.lineCoverage() >= minCoverage;
                return Outcome.of(ok, String.format("Line coverage %.1f%% (drempel %.0f%%)", coverage.lineCoverage(), minCoverage), details);
            }
            case COMPONENT, API_FLOW -> {
                var build = gate(phase, job, "mvn test", () -> maven.test(job.dir()), r -> r.success(), r -> r.output());
                details.put("testsPassed", build.success());
                return build.success()
                        ? Outcome.of(true, "Tests slagen", details)
                        : Outcome.of(false, "Tests falen:\n" + build.output(), details);
            }
            default -> throw new IllegalStateException("Fase " + phase + " heeft geen aparte gate");
        }
    }

    /** De controles voor een frontend-repository: bouwen voor de code, de tests voor de testfase. */
    private Outcome frontendGate(Phase phase, Job job) {
        ObjectNode details = mapper.createObjectNode();
        switch (phase) {
            case CODE -> {
                var build = gate(phase, job, "npm run build", () -> npm.build(job.dir()), r -> r.success(), r -> r.output());
                details.put("compiles", build.success());
                return build.success()
                        ? Outcome.of(true, "Frontend bouwt (type-controle en build slagen)", details)
                        : Outcome.of(false, "Frontend bouwt niet:\n" + build.output(), details);
            }
            case UNIT -> {
                var tests = gate(phase, job, "npm test", () -> npm.test(job.dir()), r -> r.success(), r -> r.output());
                details.put("testsPassed", tests.success());
                return tests.success()
                        ? Outcome.of(true, "Tests slagen", details)
                        : Outcome.of(false, "Tests falen:\n" + tests.output(), details);
            }
            default -> throw new IllegalStateException("Fase " + phase + " bestaat niet voor een frontend-repository");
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
                report = gate(phase, job, "PIT mutation testing (iteratie " + iteration + ")", () -> maven.mutation(job.dir()),
                        m -> true, m -> String.format("score %.1f%%, %d van %d mutanten gedood", m.score(), m.detected(), m.total()));
            } catch (IllegalStateException e) {
                return Outcome.of(false, e.getMessage(), details);
            }
            runs.addEvent(job.run().id(), job.step().id(), "mutation.iteration", mapper.createObjectNode()
                    .put("phase", phase.name()).put("iteration", iteration).put("score", report.score())
                    .put("threshold", threshold).put("detected", report.detected()).put("total", report.total())
                    .put("survivors", report.survivors().size()).put("survivorList", cap(report.survivorsAsText())),
                    0, 0, BigDecimal.ZERO);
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
            AgentResult r = callAgent(phase, job, task(phase, job), gaps, iteration);
            if (!r.success()) {
                return failedAgent(r, details);
            }
            var tests = gate(phase, job, "mvn test (na aanpassing)", () -> maven.test(job.dir()), b -> b.success(), b -> b.output());
            if (!tests.success()) {
                return Outcome.of(false, "Tests falen na de laatste aanpassing:\n" + tests.output(), details);
            }
        }
        return Outcome.of(false, String.format("Mutation score %.1f%% blijft onder de drempel van %.0f%% na %d iteraties",
                report.score(), threshold, maxIterations), details);
    }

    /**
     * Draait een controle (Maven) en laat live zien wat er gebeurt: start, de uitvoerregels (gebundeld per seconde) en
     * daarna het resultaat, dat ook in de run wordt bewaard.
     */
    private <T> T gate(Phase phase, Job job, String label, java.util.function.Supplier<T> action,
                       java.util.function.Predicate<T> success, java.util.function.Function<T, String> output) {
        runs.addEvent(job.run().id(), job.step().id(), "gate.started",
                mapper.createObjectNode().put("phase", phase.name()).put("label", label), 0, 0, BigDecimal.ZERO);
        StringBuilder pending = new StringBuilder();
        long[] last = {0};
        Runnable flush = () -> {
            if (!pending.isEmpty()) {
                runs.addEvent(job.run().id(), job.step().id(), "gate.output",
                        mapper.createObjectNode().put("phase", phase.name()).put("label", label).put("lines", pending.toString()),
                        0, 0, BigDecimal.ZERO);
                pending.setLength(0);
            }
            last[0] = System.currentTimeMillis();
        };
        java.util.function.Consumer<String> listener = line -> {
            if (pending.length() < 4000) {
                pending.append(line.length() > 300 ? line.substring(0, 300) : line).append('\n');
            }
            if (System.currentTimeMillis() - last[0] >= 1000) {
                flush.run();
            }
        };
        maven.listen(listener);
        npm.listen(listener);
        try {
            T result = action.get();
            flush.run();
            runs.addEvent(job.run().id(), job.step().id(), "gate.result", mapper.createObjectNode()
                    .put("phase", phase.name()).put("label", label).put("success", success.test(result))
                    .put("output", cap(output.apply(result))), 0, 0, BigDecimal.ZERO);
            return result;
        } finally {
            maven.stopListening();
            npm.stopListening();
        }
    }

    private Outcome failedAgent(AgentResult r, ObjectNode details) {
        return Outcome.of(false, "Agent mislukte: " + (r.error() == null ? "geen uitvoer" : r.error()), details);
    }

    /** Roept de agent aan met skill, taak, feedback en kennis, en logt tokens en kosten in de run. */
    private AgentResult callAgent(Phase phase, Job job, String task, String feedback) {
        return callAgent(phase, job, task, feedback, 1);
    }

    private AgentResult callAgent(Phase phase, Job job, String task, String feedback, int iteration) {
        ModelRouter.Choice choice = router.choose(phase.name(), job.step().attempt(), iteration);
        List<SearchHit> hits = knowledge.search(job.project().id(), job.run().title() + " " + phase, phase.name(), null, KNOWLEDGE_LIMIT, true);
        String prompt = PromptBuilder.build(task, feedback, hits);
        AgentListener live = (type, data) -> {
            data.put("phase", phase.name()).put("agent", phase.agent());
            // Alles wat de agent doet bewaren we in het brein, ook de tussenstappen (tool-start, tokens per beurt). Zo kan
            // de flow de run later exact terugspelen; vastleggen publiceert het ook meteen live.
            String stored = "agent.text".equals(type) ? "agent.message" : type;
            runs.addEvent(job.run().id(), job.step().id(), stored, data, 0, 0, BigDecimal.ZERO);
        };
        // Wat Hivebrain de agent meegeeft, zodat de visualisatie de opdracht en de feedback kan tonen.
        runs.addEvent(job.run().id(), job.step().id(), "agent.prompt", mapper.createObjectNode()
                .put("phase", phase.name()).put("agent", phase.agent()).put("attempt", job.step().attempt())
                .put("iteration", iteration).put("task", cap(task)).put("feedback", feedback == null ? null : cap(feedback))
                .put("knowledgeItems", hits.size()).put("prompt", cap(prompt))
                .<ObjectNode>set("knowledge", knowledgeUsed(hits))
                .set("inputs", handoff(job, phase)), 0, 0, BigDecimal.ZERO);
        live.onEvent("agent.started", mapper.createObjectNode().put("requestedModel", choice.model())
                .put("modelTier", choice.tier()).put("modelReason", choice.reason()).put("workDir", job.home().toString()));
        AgentResult result = agent.run(new AgentRequest(job.dir(), skills.load(RepositoryKind.detect(job.dir()).skill(phase)), prompt,
                choice.model(), properties.maxBudgetUsd(), live, choice.env()));
        ObjectNode payload = mapper.createObjectNode().put("phase", phase.name()).put("agent", phase.agent())
                .put("success", result.success()).put("knowledgeItems", hits.size())
                .put("workDir", job.home().toString()).put("modelTier", choice.tier()).put("modelReason", choice.reason());
        if (result.model() != null) {
            payload.put("model", result.model());
        }
        if (result.output() != null && !result.output().isBlank()) {
            payload.put("output", cap(result.output()));   // wat de agent aan Hivebrain teruggeeft
        }
        if (result.error() != null) {
            payload.put("error", result.error());
        }
        runs.addEvent(job.run().id(), job.step().id(), "agent.call", payload,
                (int) result.inputTokens(), (int) result.outputTokens(), BigDecimal.valueOf(result.costUsd()));
        return result;
    }

    private static final java.util.regex.Pattern TEST_METHOD = java.util.regex.Pattern.compile(
            "@(?:Test|ParameterizedTest|RepeatedTest)\\b[^\\n]*\\n(?:\\s*@[^\\n]*\\n)*\\s*(?:public |protected |private )?(?:static )?void\\s+(\\w+)");

    /** Welke kennis de agent meekreeg: id en titel, zodat de uitkomst later aan die kennis terug te koppelen is. */
    private com.fasterxml.jackson.databind.node.ArrayNode knowledgeUsed(List<SearchHit> hits) {
        var list = mapper.createArrayNode();
        hits.forEach(h -> list.add(mapper.createObjectNode().put("id", h.item().id().toString()).put("title", h.item().title())));
        return list;
    }

    /** Testnamen in een JS/TS-testbestand: it("...") of test("..."), ook met backticks of enkele quotes. */
    private static final java.util.regex.Pattern JS_TEST = java.util.regex.Pattern.compile(
            "\\b(?:it|test)(?:\\.\\w+)?\\s*\\(\\s*[\"'`]([^\"'`]+)[\"'`]");

    /** Wat eerdere fasen (en hun agents) aan deze agent doorgeven, via het ontwerp en de branch. */
    private com.fasterxml.jackson.databind.node.ArrayNode handoff(Job job, Phase phase) {
        var list = mapper.createArrayNode();
        try {
            runs.detail(job.run().id()).steps().stream()
                    .filter(st -> st.status() == io.techchamps.hivebrain.run.RunModels.StepStatus.APPROVED && !st.phase().equals(phase.name()))
                    .map(st -> st.agent() + " (" + st.phase() + ")").distinct().forEach(list::add);
        } catch (RuntimeException e) {
            log.debug("Kon de doorgegeven fases niet bepalen", e);
        }
        return list;
    }

    /** Legt vast welke bestanden (en tests) een fase heeft gemaakt of aangepast; de flow toont dat per fase. */
    private void reportResult(Phase phase, Job job, Path dir, String base) {
        try {
            GitRepo repo = new GitRepo(dir);
            String head = repo.head();
            var files = mapper.createArrayNode();
            int tests = 0;
            String diff = repo.git("diff", "--name-status", base, head);
            for (String line : diff.split("\n")) {
                String[] parts = line.split("\t");
                if (parts.length < 2) {
                    continue;
                }
                String path = parts[parts.length - 1];
                boolean isTest = path.contains("src/test/") || path.matches(".*Tests?\\.java")
                        || path.matches(".*\\.(test|spec)\\.[jt]sx?") || path.contains("__tests__/");
                var file = mapper.createObjectNode().put("path", path).put("status", parts[0].substring(0, 1)).put("test", isTest);
                var names = file.putArray("tests");
                if (isTest && !parts[0].startsWith("D") && (path.endsWith(".java") || path.matches(".*\\.[jt]sx?"))) {
                    var m = (path.endsWith(".java") ? TEST_METHOD : JS_TEST).matcher(java.nio.file.Files.readString(dir.resolve(path)));
                    while (m.find()) {
                        names.add(m.group(1));
                        tests++;
                    }
                }
                files.add(file);
            }
            runs.addEvent(job.run().id(), job.step().id(), "phase.result", mapper.createObjectNode()
                    .put("phase", phase.name()).put("testCount", tests).put("fileCount", files.size()).set("files", files),
                    0, 0, BigDecimal.ZERO);
        } catch (java.io.IOException | RuntimeException e) {
            log.debug("Kon het resultaat van fase {} niet vastleggen", phase, e);
        }
    }

    private static final int MAX_TEXT = 20_000;

    private static String cap(String text) {
        return text.length() <= MAX_TEXT ? text : text.substring(0, MAX_TEXT) + "\n... (ingekort, " + text.length() + " tekens)";
    }

    private String task(Phase phase, Job job) {
        StringBuilder sb = new StringBuilder("Feature: ").append(job.run().title());
        if (job.run().description() != null && !job.run().description().isBlank()) {
            sb.append("\n").append(job.run().description());
        }
        sb.append("\nBranch: ").append(job.run().branch());
        if (job.multiRepository()) {
            sb.append("\n\nDeze feature loopt over meerdere repositories van het project:");
            job.targets().forEach(t -> sb.append("\n- ").append(t.name()).append(" (")
                    .append(RepositoryKind.detect(t.dir()).name().toLowerCase()).append("): ").append(t.dir()));
            if (phase != Phase.DESIGN) {
                sb.append("\nJe werkt nu in repository ").append(job.repository())
                        .append(". Doe alleen de wijzigingen die daar horen; de andere repositories krijgen hun eigen stap, ")
                        .append("volgens het ontwerp en het afgesproken contract.");
            }
        }
        switch (phase) {
            case DESIGN -> sb.append(job.multiRepository()
                    ? "\n\nWerk het functioneel ontwerp uit en geef het als markdown terug. Beschrijf per repository wat er "
                    + "verandert en leg het contract tussen de repositories vast (endpoint, methode, headers, statuscodes, "
                    + "foutgedrag), zodat elke kant er zonder de andere op kan bouwen."
                    : "\n\nWerk het functioneel ontwerp uit en geef het als markdown terug.");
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
