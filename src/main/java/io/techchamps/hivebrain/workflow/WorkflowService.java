package io.techchamps.hivebrain.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.techchamps.hivebrain.git.GitRepo;
import io.techchamps.hivebrain.project.LocalRepositories;
import io.techchamps.hivebrain.project.Project;
import io.techchamps.hivebrain.project.ProjectService;
import io.techchamps.hivebrain.run.RunModels.Run;
import io.techchamps.hivebrain.run.RunModels.RunStatus;
import io.techchamps.hivebrain.run.RunModels.Step;
import io.techchamps.hivebrain.run.RunModels.StepStatus;
import io.techchamps.hivebrain.run.RunService;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;

/** Menselijke besluiten over een stap: goedkeuren, afkeuren, of een vastgelopen stap loslaten. */
@Service
public class WorkflowService {

    private final RunService runs;
    private final ProjectService projects;
    private final LocalRepositories localRepositories;
    private final WorkflowEngine engine;
    private final WorkflowProperties properties;
    private final ObjectMapper mapper;
    private final ExecutionPlanner planner;
    private final KnowledgeLearning learning;

    public WorkflowService(RunService runs, ProjectService projects, LocalRepositories localRepositories,
                           WorkflowEngine engine, WorkflowProperties properties, ObjectMapper mapper,
                           ExecutionPlanner planner, KnowledgeLearning learning) {
        this.runs = runs;
        this.projects = projects;
        this.localRepositories = localRepositories;
        this.engine = engine;
        this.properties = properties;
        this.mapper = mapper;
        this.planner = planner;
        this.learning = learning;
    }

    /** De eerste openstaande actie van een run; zie {@link #nextAll} bij parallelle fasen. */
    public NextAction next(UUID runId) {
        return nextAll(runId).getFirst();
    }

    /** Wat er per fase moet gebeuren: bij een parallel plan kunnen meerdere fasen tegelijk openstaan. */
    public List<NextAction> nextAll(UUID runId) {
        Run run = runs.getRun(runId);
        if (run.status() == RunStatus.COMPLETED) {
            return List.of(new NextAction(NextAction.Type.COMPLETE, null, 0, null, "De run is voltooid"));
        }
        Project project = projects.get(run.projectId());
        return engine.decideStage(runs.detail(runId).steps(), project.thresholds().maxAttempts(),
                Plan.fromJson(runs.plan(runId)));
    }

    /**
     * Bevestigt het voorgestelde plan, of kiest ervoor alles na elkaar te doen. Pas daarna start er iets parallel.
     */
    public Plan confirmPlan(UUID runId, boolean parallel, String comment) {
        Plan proposal = Plan.fromJson(runs.plan(runId));
        if (proposal == null || proposal.confirmed()) {
            throw new IllegalStateException("Deze run heeft geen voorstel dat bevestiging nodig heeft");
        }
        Plan chosen = parallel ? proposal.confirm()
                : Plan.sequential("Gekozen om na elkaar te werken (voorstel was " + proposal.describe() + ")");
        runs.setPlan(runId, chosen.toJson(mapper));
        ObjectNode payload = chosen.toJson(mapper).put("parallel", parallel);
        if (comment != null && !comment.isBlank()) {
            payload.put("comment", comment);
        }
        runs.addEvent(runId, null, "plan.confirmed", payload, 0, 0, java.math.BigDecimal.ZERO);
        return chosen;
    }

    /** Keurt een stap goed. Na de laatste fase wordt de run voltooid; optioneel wordt de branch gepusht. */
    public Step approve(UUID stepId, String comment) {
        Step step = requireWaiting(stepId);
        Step approved = runs.updateStep(stepId, StepStatus.APPROVED, null, decision(true, comment), null);
        learning.afterStep(approved, StepStatus.APPROVED);
        if (properties.pushOnApprove()) {
            push(runs.getRun(step.runId()), approved);
        }
        if (step.phase().equals(Phase.DESIGN.name()) && properties.parallelPlanning() && runs.plan(step.runId()) == null) {
            planner.propose(step.runId());   // een voorstel; parallel gaat pas door na confirm_plan
        }
        if (next(step.runId()).type() == NextAction.Type.COMPLETE) {
            runs.finish(step.runId(), RunStatus.COMPLETED);
        }
        return approved;
    }

    /** Keurt een stap af; de opmerking gaat als feedback mee naar de volgende poging. */
    public Step reject(UUID stepId, String comment) {
        return reject(stepId, comment, false);
    }

    /**
     * Keurt een stap af. Met {@code saveAsLesson} bewaart het brein de opmerking ook als les voor dit project; dat doet
     * het alleen als het teamlid dat zelf vroeg.
     */
    public Step reject(UUID stepId, String comment, boolean saveAsLesson) {
        requireWaiting(stepId);
        Step rejected = runs.updateStep(stepId, StepStatus.REJECTED, null, decision(false, comment), null);
        learning.afterStep(rejected, StepStatus.REJECTED);
        if (saveAsLesson) {
            learning.saveLesson(rejected, comment);
        }
        return rejected;
    }

    /** Laat een stap los die nooit klaar komt, bijvoorbeeld na het afsluiten van de installatie waarop hij draaide. */
    public Step abandon(UUID stepId, String reason) {
        Step step = runs.getStep(stepId);
        if (step.status() != StepStatus.RUNNING) {
            throw new IllegalStateException("Alleen een lopende stap kan worden losgelaten (status is " + step.status() + ")");
        }
        ObjectNode gate = mapper.createObjectNode().put("passed", false)
                .put("summary", "Stap losgelaten: " + (reason == null || reason.isBlank() ? "geen reden opgegeven" : reason));
        return runs.updateStep(stepId, StepStatus.FAILED, gate, null, null);
    }

    private Step requireWaiting(UUID stepId) {
        Step step = runs.getStep(stepId);
        if (step.status() != StepStatus.WAITING_FOR_APPROVAL) {
            throw new IllegalStateException("Stap " + stepId + " wacht niet op goedkeuring (status is " + step.status() + ")");
        }
        return step;
    }

    private ObjectNode decision(boolean approved, String comment) {
        ObjectNode node = mapper.createObjectNode().put("approved", approved);
        if (comment != null && !comment.isBlank()) {
            node.put("comment", comment);
        }
        return node;
    }

    private void push(Run run, Step step) {
        if (step.commits() == null) {
            return;
        }
        Project project = projects.get(run.projectId());
        for (Iterator<String> names = step.commits().fieldNames(); names.hasNext(); ) {
            String name = names.next();
            localRepositories.statusFor(project).stream()
                    .filter(r -> r.name().equals(name) && r.available()).findFirst()
                    .ifPresent(r -> new GitRepo(Path.of(r.localPath())).push(run.branch()));
        }
    }
}
