package io.techchamps.hivebrain.run;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.techchamps.hivebrain.common.NotFoundException;
import io.techchamps.hivebrain.common.Rows;
import io.techchamps.hivebrain.project.ProjectService;
import io.techchamps.hivebrain.run.RunModels.Event;
import io.techchamps.hivebrain.run.RunModels.OpenWork;
import io.techchamps.hivebrain.run.RunModels.Run;
import io.techchamps.hivebrain.run.RunModels.RunDetail;
import io.techchamps.hivebrain.run.RunModels.RunStatus;
import io.techchamps.hivebrain.run.RunModels.Step;
import io.techchamps.hivebrain.run.RunModels.StepStatus;
import io.techchamps.hivebrain.run.RunModels.Totals;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Service
public class RunService {

    private static final String RUN_COLUMNS =
            "id, project_id, title, description, status, current_phase, created_by, branch, started_at, finished_at";
    private static final String STEP_COLUMNS =
            "id, run_id, phase, agent, attempt, status, gate_outcome, approval, performed_by, commits, started_at, finished_at";
    private static final String EVENT_COLUMNS =
            "id, run_id, step_id, occurred_at, type, payload, input_tokens, output_tokens, cost_usd";

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final ProjectService projects;
    private final ApplicationEventPublisher publisher;
    private final String user;

    public RunService(JdbcClient jdbc, ObjectMapper mapper, ProjectService projects,
                      ApplicationEventPublisher publisher, @Value("${hivebrain.user}") String user) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.projects = projects;
        this.publisher = publisher;
        this.user = user;
    }

    @Transactional
    public Run start(UUID projectId, String title, String description) {
        projects.get(projectId);
        UUID id = UUID.randomUUID();
        Run run = jdbc.sql("INSERT INTO workflow_runs (id, project_id, title, description, created_by, branch) "
                        + "VALUES (:id, :project, :title, :description, :createdBy, :branch) RETURNING " + RUN_COLUMNS)
                .param("id", id)
                .param("branch", branchName(id, title))
                .param("project", projectId)
                .param("createdBy", user)
                .param("title", title)
                .param("description", description)
                .query(runMapper())
                .single();
        ObjectNode payload = mapper.createObjectNode().put("title", title);
        logEvent(run.id(), null, "run.started", payload, 0, 0, BigDecimal.ZERO);
        return run;
    }

    public Run getRun(UUID runId) {
        return jdbc.sql("SELECT " + RUN_COLUMNS + " FROM workflow_runs WHERE id = :id")
                .param("id", runId)
                .query(runMapper())
                .optional()
                .orElseThrow(() -> new NotFoundException("Run", runId));
    }

    /** De runs van een project, nieuwste eerst, optioneel gefilterd op status. */
    public List<Run> listForProject(UUID projectId, RunStatus status, int limit) {
        projects.get(projectId);
        return list(projectId, status, null, limit);
    }

    /** Runs over alle projecten, nieuwste eerst. Alle filters zijn optioneel. */
    public List<Run> list(UUID projectId, RunStatus status, String createdBy, int limit) {
        int max = Math.max(1, Math.min(limit, 100));
        return jdbc.sql("SELECT " + RUN_COLUMNS + " FROM workflow_runs "
                        + "WHERE (CAST(:project AS uuid) IS NULL OR project_id = CAST(:project AS uuid)) "
                        + "AND (CAST(:status AS text) IS NULL OR status = CAST(:status AS text)) "
                        + "AND (CAST(:createdBy AS text) IS NULL OR created_by = CAST(:createdBy AS text)) "
                        + "ORDER BY started_at DESC, id LIMIT :limit")
                .param("project", projectId)
                .param("status", status == null ? null : status.name())
                .param("createdBy", createdBy)
                .param("limit", max)
                .query(runMapper())
                .list();
    }

    /**
     * Het openstaande werk: alle lopende runs met hun open stap. Een teamlid ziet zo waar een fase wacht op
     * goedkeuring, wat er onderhanden is en bij welke runs de volgende fase kan beginnen.
     */
    public List<OpenWork> openWork(int limit) {
        List<Run> running = list(null, RunStatus.RUNNING, null, limit);
        if (running.isEmpty()) {
            return List.of();
        }
        List<Step> open = jdbc.sql("SELECT " + STEP_COLUMNS + " FROM workflow_steps WHERE run_id IN (:runs) "
                        + "AND status IN ('RUNNING', 'WAITING_FOR_APPROVAL')")
                .param("runs", running.stream().map(Run::id).toList())
                .query(stepMapper())
                .list();
        return running.stream()
                .map(run -> new OpenWork(run, open.stream().filter(s -> s.runId().equals(run.id())).findFirst().orElse(null)))
                .toList();
    }

    /** De mappen waarin agents hebben gewerkt (uit de agent-aanroepen); de visualisatie opent hier bestanden uit. */
    public List<String> workDirs() {
        return jdbc.sql("SELECT DISTINCT payload->>'workDir' FROM run_events "
                        + "WHERE type = 'agent.call' AND payload->>'workDir' IS NOT NULL")
                .query(String.class).list();
    }

    public RunDetail detail(UUID runId) {
        Run run = getRun(runId);
        List<Step> steps = jdbc.sql("SELECT " + STEP_COLUMNS + " FROM workflow_steps WHERE run_id = :run ORDER BY started_at, attempt")
                .param("run", runId)
                .query(stepMapper())
                .list();
        List<Event> events = jdbc.sql("SELECT " + EVENT_COLUMNS + " FROM run_events WHERE run_id = :run ORDER BY id")
                .param("run", runId)
                .query(eventMapper())
                .list();
        Totals totals = jdbc.sql("SELECT count(*) AS events, coalesce(sum(input_tokens), 0) AS input_tokens, "
                        + "coalesce(sum(output_tokens), 0) AS output_tokens, coalesce(sum(cost_usd), 0) AS cost_usd "
                        + "FROM run_events WHERE run_id = :run")
                .param("run", runId)
                .query((rs, i) -> new Totals(rs.getInt("events"), rs.getLong("input_tokens"),
                        rs.getLong("output_tokens"), rs.getBigDecimal("cost_usd")))
                .single();
        return new RunDetail(run, steps, events, totals);
    }

    @Transactional
    public Step startStep(UUID runId, String phase, String agent) {
        return startStep(runId, phase, agent, false);
    }

    /**
     * Start een stap. Met {@code concurrent} mag er een andere fase open staan (parallelle fasen uit het plan); zonder
     * mag er geen enkele stap open staan.
     */
    @Transactional
    public Step startStep(UUID runId, String phase, String agent, boolean concurrent) {
        Run run = requireRunning(runId);
        (concurrent ? findOpenStep(runId, phase) : findOpenStep(runId)).ifPresent(open -> {
            throw openStepConflict(runId, open);
        });
        int attempt = jdbc.sql("SELECT count(*) FROM workflow_steps WHERE run_id = :run AND phase = :phase")
                .param("run", runId)
                .param("phase", phase)
                .query(Integer.class)
                .single() + 1;
        Step step;
        try {
            step = jdbc.sql("INSERT INTO workflow_steps (run_id, phase, agent, attempt, performed_by) "
                            + "VALUES (:run, :phase, :agent, :attempt, :by) RETURNING " + STEP_COLUMNS)
                    .param("run", runId)
                    .param("phase", phase)
                    .param("agent", agent)
                    .param("attempt", attempt)
                    .param("by", user)
                    .query(stepMapper())
                    .single();
        } catch (DuplicateKeyException e) {
            // Twee teamleden die tegelijk beginnen: de unieke index laat er maar een door.
            throw new IllegalStateException("Een ander teamlid was je net voor: deze run heeft al een open stap");
        }
        jdbc.sql("UPDATE workflow_runs SET current_phase = :phase WHERE id = :run")
                .param("phase", phase)
                .param("run", run.id())
                .update();
        ObjectNode payload = mapper.createObjectNode().put("phase", phase).put("agent", agent).put("attempt", attempt);
        logEvent(runId, step.id(), "step.started", payload, 0, 0, BigDecimal.ZERO);
        return step;
    }

    @Transactional
    public Step updateStep(UUID stepId, StepStatus status, JsonNode gateOutcome, JsonNode approval, JsonNode commits) {
        Step current = getStep(stepId);
        if (current.status().isTerminal()) {
            throw new IllegalStateException("Stap " + stepId + " is al afgerond (" + current.status()
                    + ") en kan niet meer wijzigen; start een nieuwe poging");
        }
        if (commits != null && !commits.isObject()) {
            throw new IllegalArgumentException("commits moet een object zijn: repositorynaam naar commit");
        }
        JsonNode approvalWithWho = withWhoAndWhen(approval);
        Step updated = jdbc.sql("UPDATE workflow_steps SET status = :status, "
                        + "gate_outcome = coalesce(:gate::jsonb, gate_outcome), "
                        + "approval = coalesce(:approval::jsonb, approval), "
                        + "commits = commits || coalesce(:commits::jsonb, '{}'::jsonb), "
                        + "finished_at = CASE WHEN :terminal THEN now() ELSE finished_at END "
                        + "WHERE id = :id RETURNING " + STEP_COLUMNS)
                .param("status", status.name())
                .param("gate", gateOutcome == null ? null : Rows.toJson(mapper, gateOutcome))
                .param("approval", approvalWithWho == null ? null : Rows.toJson(mapper, approvalWithWho))
                .param("commits", commits == null ? null : Rows.toJson(mapper, commits))
                .param("terminal", status.isTerminal())
                .param("id", stepId)
                .query(stepMapper())
                .single();
        ObjectNode payload = mapper.createObjectNode().put("status", status.name());
        if (gateOutcome != null) {
            payload.set("gateOutcome", gateOutcome);
        }
        if (approvalWithWho != null) {
            payload.set("approval", approvalWithWho);
        }
        if (commits != null) {
            payload.set("commits", commits);
        }
        logEvent(current.runId(), stepId, "step." + status.name().toLowerCase(), payload, 0, 0, BigDecimal.ZERO);
        return updated;
    }

    @Transactional
    public Event addEvent(UUID runId, UUID stepId, String type, JsonNode payload,
                          int inputTokens, int outputTokens, BigDecimal costUsd) {
        getRun(runId);
        if (stepId != null && !getStep(stepId).runId().equals(runId)) {
            throw new IllegalArgumentException("Stap " + stepId + " hoort niet bij run " + runId);
        }
        return logEvent(runId, stepId, type, payload == null ? mapper.createObjectNode() : payload,
                inputTokens, outputTokens, costUsd == null ? BigDecimal.ZERO : costUsd);
    }

    @Transactional
    public Run finish(UUID runId, RunStatus status) {
        if (!status.isTerminal()) {
            throw new IllegalArgumentException("Een run kan alleen met een eindstatus worden afgesloten");
        }
        requireRunning(runId);
        if (status == RunStatus.COMPLETED) {
            findOpenStep(runId).ifPresent(open -> {
                throw new IllegalStateException("Run " + runId + " heeft nog een open stap (fase " + open.phase()
                        + ", " + open.status() + "); rond die eerst af voordat je de run voltooit");
            });
        }
        Run run = jdbc.sql("UPDATE workflow_runs SET status = :status, finished_at = now() WHERE id = :id RETURNING " + RUN_COLUMNS)
                .param("status", status.name())
                .param("id", runId)
                .query(runMapper())
                .single();
        logEvent(runId, null, "run.finished", mapper.createObjectNode().put("status", status.name()), 0, 0, BigDecimal.ZERO);
        return run;
    }

    public Step getStep(UUID stepId) {
        return jdbc.sql("SELECT " + STEP_COLUMNS + " FROM workflow_steps WHERE id = :id")
                .param("id", stepId)
                .query(stepMapper())
                .optional()
                .orElseThrow(() -> new NotFoundException("Stap", stepId));
    }

    private Optional<Step> findOpenStep(UUID runId) {
        return jdbc.sql("SELECT " + STEP_COLUMNS + " FROM workflow_steps WHERE run_id = :run "
                        + "AND status IN ('RUNNING', 'WAITING_FOR_APPROVAL')")
                .param("run", runId)
                .query(stepMapper())
                .list().stream().findFirst();
    }

    private Optional<Step> findOpenStep(UUID runId, String phase) {
        return jdbc.sql("SELECT " + STEP_COLUMNS + " FROM workflow_steps WHERE run_id = :run AND phase = :phase "
                        + "AND status IN ('RUNNING', 'WAITING_FOR_APPROVAL')")
                .param("run", runId)
                .param("phase", phase)
                .query(stepMapper())
                .optional();
    }

    /** Het uitvoeringsplan van de run, of null zolang er geen is. */
    public JsonNode plan(UUID runId) {
        String json = jdbc.sql("SELECT plan::text FROM workflow_runs WHERE id = :id").param("id", runId)
                .query(String.class).optional().orElse(null);
        try {
            return json == null ? null : mapper.readTree(json);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("Onleesbaar plan voor run " + runId, e);
        }
    }

    public void setPlan(UUID runId, JsonNode plan) {
        jdbc.sql("UPDATE workflow_runs SET plan = :plan::jsonb WHERE id = :id")
                .param("plan", Rows.toJson(mapper, plan)).param("id", runId).update();
    }

    private static IllegalStateException openStepConflict(UUID runId, Step open) {
        return new IllegalStateException("Run " + runId + " heeft al een open stap: fase " + open.phase() + " ("
                + open.status() + ", door " + open.performedBy() + "). Rond die eerst af voordat een volgende fase begint.");
    }

    /** Vult bij een goedkeuring aan wie het deed en wanneer, als de aanroeper dat niet zelf meegaf. */
    private JsonNode withWhoAndWhen(JsonNode approval) {
        if (approval == null || !approval.isObject()) {
            return approval;
        }
        ObjectNode copy = ((ObjectNode) approval).deepCopy();
        if (!copy.hasNonNull("by")) {
            copy.put("by", user);
        }
        if (!copy.hasNonNull("at")) {
            copy.put("at", Instant.now().toString());
        }
        return copy;
    }

    /** Naam van de branch waarop een run in de repositories werkt: hivebrain/{korte id}-{titel als slug}. */
    static String branchName(UUID id, String title) {
        String slug = Normalizer.normalize(title == null ? "" : title, Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-+|-+$", "");
        if (slug.length() > 40) {
            slug = slug.substring(0, 40).replaceAll("-+$", "");
        }
        return "hivebrain/" + id.toString().substring(0, 8) + "-" + (slug.isEmpty() ? "run" : slug);
    }

    private Run requireRunning(UUID runId) {
        Run run = getRun(runId);
        if (run.status().isTerminal()) {
            throw new IllegalStateException("Run " + runId + " is al afgesloten (" + run.status() + ")");
        }
        return run;
    }

    private Event logEvent(UUID runId, UUID stepId, String type, JsonNode payload,
                           int inputTokens, int outputTokens, BigDecimal costUsd) {
        Event event = jdbc.sql("INSERT INTO run_events (run_id, step_id, type, payload, input_tokens, output_tokens, cost_usd) "
                        + "VALUES (:run, :step, :type, :payload::jsonb, :in, :out, :cost) RETURNING " + EVENT_COLUMNS)
                .param("run", runId)
                .param("step", stepId)
                .param("type", type)
                .param("payload", Rows.toJson(mapper, payload))
                .param("in", inputTokens)
                .param("out", outputTokens)
                .param("cost", costUsd)
                .query(eventMapper())
                .single();
        publisher.publishEvent(new RunEventLogged(event));
        return event;
    }

    private RowMapper<Run> runMapper() {
        return (rs, i) -> new Run(
                Rows.uuid(rs, "id"), Rows.uuid(rs, "project_id"),
                rs.getString("title"), rs.getString("description"),
                RunStatus.valueOf(rs.getString("status")), rs.getString("current_phase"), rs.getString("created_by"),
                rs.getString("branch"), Rows.instant(rs, "started_at"), Rows.instant(rs, "finished_at"));
    }

    private RowMapper<Step> stepMapper() {
        return (rs, i) -> new Step(
                Rows.uuid(rs, "id"), Rows.uuid(rs, "run_id"), rs.getString("phase"), rs.getString("agent"),
                rs.getInt("attempt"), StepStatus.valueOf(rs.getString("status")),
                Rows.json(mapper, rs, "gate_outcome"), Rows.json(mapper, rs, "approval"),
                rs.getString("performed_by"), Rows.json(mapper, rs, "commits"),
                Rows.instant(rs, "started_at"), Rows.instant(rs, "finished_at"));
    }

    private RowMapper<Event> eventMapper() {
        return (rs, i) -> new Event(
                rs.getLong("id"), Rows.uuid(rs, "run_id"), Rows.uuid(rs, "step_id"),
                Rows.instant(rs, "occurred_at"), rs.getString("type"), Rows.json(mapper, rs, "payload"),
                rs.getInt("input_tokens"), rs.getInt("output_tokens"), rs.getBigDecimal("cost_usd"));
    }
}
