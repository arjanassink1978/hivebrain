package io.techchamps.hivebrain.run;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.techchamps.hivebrain.common.NotFoundException;
import io.techchamps.hivebrain.common.Rows;
import io.techchamps.hivebrain.project.Project;
import io.techchamps.hivebrain.project.ProjectService;
import io.techchamps.hivebrain.run.RunModels.Event;
import io.techchamps.hivebrain.run.RunModels.Run;
import io.techchamps.hivebrain.run.RunModels.RunDetail;
import io.techchamps.hivebrain.run.RunModels.RunStatus;
import io.techchamps.hivebrain.run.RunModels.Step;
import io.techchamps.hivebrain.run.RunModels.StepStatus;
import io.techchamps.hivebrain.run.RunModels.Totals;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@Service
public class RunService {

    private static final String RUN_COLUMNS =
            "id, team_id, project_id, title, description, status, current_phase, started_at, finished_at";
    private static final String STEP_COLUMNS =
            "id, run_id, phase, agent, attempt, status, gate_outcome, approval, started_at, finished_at";
    private static final String EVENT_COLUMNS =
            "id, run_id, step_id, occurred_at, type, payload, input_tokens, output_tokens, cost_usd";

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final ProjectService projects;

    public RunService(JdbcClient jdbc, ObjectMapper mapper, ProjectService projects) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.projects = projects;
    }

    @Transactional
    public Run start(UUID projectId, String title, String description) {
        Project project = projects.get(projectId);
        Run run = jdbc.sql("INSERT INTO workflow_runs (team_id, project_id, title, description) "
                        + "VALUES (:team, :project, :title, :description) RETURNING " + RUN_COLUMNS)
                .param("team", project.teamId())
                .param("project", projectId)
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
        int max = Math.max(1, Math.min(limit, 100));
        return jdbc.sql("SELECT " + RUN_COLUMNS + " FROM workflow_runs WHERE project_id = :project "
                        + "AND (CAST(:status AS text) IS NULL OR status = CAST(:status AS text)) "
                        + "ORDER BY started_at DESC, id LIMIT :limit")
                .param("project", projectId)
                .param("status", status == null ? null : status.name())
                .param("limit", max)
                .query(runMapper())
                .list();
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
        Run run = requireRunning(runId);
        int attempt = jdbc.sql("SELECT count(*) FROM workflow_steps WHERE run_id = :run AND phase = :phase")
                .param("run", runId)
                .param("phase", phase)
                .query(Integer.class)
                .single() + 1;
        Step step = jdbc.sql("INSERT INTO workflow_steps (run_id, phase, agent, attempt) "
                        + "VALUES (:run, :phase, :agent, :attempt) RETURNING " + STEP_COLUMNS)
                .param("run", runId)
                .param("phase", phase)
                .param("agent", agent)
                .param("attempt", attempt)
                .query(stepMapper())
                .single();
        jdbc.sql("UPDATE workflow_runs SET current_phase = :phase WHERE id = :run")
                .param("phase", phase)
                .param("run", run.id())
                .update();
        ObjectNode payload = mapper.createObjectNode().put("phase", phase).put("agent", agent).put("attempt", attempt);
        logEvent(runId, step.id(), "step.started", payload, 0, 0, BigDecimal.ZERO);
        return step;
    }

    @Transactional
    public Step updateStep(UUID stepId, StepStatus status, JsonNode gateOutcome, JsonNode approval) {
        Step current = getStep(stepId);
        Step updated = jdbc.sql("UPDATE workflow_steps SET status = :status, "
                        + "gate_outcome = coalesce(:gate::jsonb, gate_outcome), "
                        + "approval = coalesce(:approval::jsonb, approval), "
                        + "finished_at = CASE WHEN :terminal THEN now() ELSE finished_at END "
                        + "WHERE id = :id RETURNING " + STEP_COLUMNS)
                .param("status", status.name())
                .param("gate", gateOutcome == null ? null : Rows.toJson(mapper, gateOutcome))
                .param("approval", approval == null ? null : Rows.toJson(mapper, approval))
                .param("terminal", status.isTerminal())
                .param("id", stepId)
                .query(stepMapper())
                .single();
        ObjectNode payload = mapper.createObjectNode().put("status", status.name());
        if (gateOutcome != null) {
            payload.set("gateOutcome", gateOutcome);
        }
        if (approval != null) {
            payload.set("approval", approval);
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

    private Run requireRunning(UUID runId) {
        Run run = getRun(runId);
        if (run.status().isTerminal()) {
            throw new IllegalStateException("Run " + runId + " is al afgesloten (" + run.status() + ")");
        }
        return run;
    }

    private Event logEvent(UUID runId, UUID stepId, String type, JsonNode payload,
                           int inputTokens, int outputTokens, BigDecimal costUsd) {
        return jdbc.sql("INSERT INTO run_events (run_id, step_id, type, payload, input_tokens, output_tokens, cost_usd) "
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
    }

    private RowMapper<Run> runMapper() {
        return (rs, i) -> new Run(
                Rows.uuid(rs, "id"), Rows.uuid(rs, "team_id"), Rows.uuid(rs, "project_id"),
                rs.getString("title"), rs.getString("description"),
                RunStatus.valueOf(rs.getString("status")), rs.getString("current_phase"),
                Rows.instant(rs, "started_at"), Rows.instant(rs, "finished_at"));
    }

    private RowMapper<Step> stepMapper() {
        return (rs, i) -> new Step(
                Rows.uuid(rs, "id"), Rows.uuid(rs, "run_id"), rs.getString("phase"), rs.getString("agent"),
                rs.getInt("attempt"), StepStatus.valueOf(rs.getString("status")),
                Rows.json(mapper, rs, "gate_outcome"), Rows.json(mapper, rs, "approval"),
                Rows.instant(rs, "started_at"), Rows.instant(rs, "finished_at"));
    }

    private RowMapper<Event> eventMapper() {
        return (rs, i) -> new Event(
                rs.getLong("id"), Rows.uuid(rs, "run_id"), Rows.uuid(rs, "step_id"),
                Rows.instant(rs, "occurred_at"), rs.getString("type"), Rows.json(mapper, rs, "payload"),
                rs.getInt("input_tokens"), rs.getInt("output_tokens"), rs.getBigDecimal("cost_usd"));
    }
}
