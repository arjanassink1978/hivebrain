package io.techchamps.hivebrain.workflow;

import io.techchamps.hivebrain.run.RunModels.Step;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api")
public class WorkflowController {

    public record ExecuteRequest(String repository) {
    }

    public record DecisionRequest(String comment) {
    }

    private final PhaseExecutor executor;
    private final WorkflowService workflow;

    public WorkflowController(PhaseExecutor executor, WorkflowService workflow) {
        this.executor = executor;
        this.workflow = workflow;
    }

    /** Wat er als volgende met de run moet gebeuren. */
    @GetMapping("/runs/{runId}/next")
    public NextAction next(@PathVariable UUID runId) {
        return workflow.next(runId);
    }

    /** Start de volgende fase op deze machine; de agent draait op de achtergrond. Volg de stap via GET /api/runs/{id}. */
    @PostMapping("/runs/{runId}/execute")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Step execute(@PathVariable UUID runId, @RequestBody(required = false) ExecuteRequest request) {
        return executor.start(runId, request == null ? null : request.repository());
    }

    @PostMapping("/steps/{stepId}/approve")
    public Step approve(@PathVariable UUID stepId, @RequestBody(required = false) DecisionRequest request) {
        return workflow.approve(stepId, request == null ? null : request.comment());
    }

    @PostMapping("/steps/{stepId}/reject")
    public Step reject(@PathVariable UUID stepId, @RequestBody(required = false) DecisionRequest request) {
        return workflow.reject(stepId, request == null ? null : request.comment());
    }

    @PostMapping("/steps/{stepId}/abandon")
    public Step abandon(@PathVariable UUID stepId, @RequestBody(required = false) DecisionRequest request) {
        return workflow.abandon(stepId, request == null ? null : request.comment());
    }
}
