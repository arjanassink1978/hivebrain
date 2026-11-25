package io.techchamps.hivebrain.run;

import com.fasterxml.jackson.databind.JsonNode;
import io.techchamps.hivebrain.run.RunModels.Artifact;
import io.techchamps.hivebrain.run.RunModels.ArtifactSummary;
import io.techchamps.hivebrain.run.RunModels.Event;
import io.techchamps.hivebrain.run.RunModels.OpenWork;
import io.techchamps.hivebrain.run.RunModels.Run;
import io.techchamps.hivebrain.run.RunModels.RunDetail;
import io.techchamps.hivebrain.run.RunModels.RunStatus;
import io.techchamps.hivebrain.run.RunModels.Step;
import io.techchamps.hivebrain.run.RunModels.StepStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api")
public class RunController {

    public record StartRunRequest(@NotBlank String title, String description) {
    }

    public record StartStepRequest(@NotBlank String phase, @NotBlank String agent) {
    }

    public record UpdateStepRequest(@NotNull StepStatus status, JsonNode gateOutcome, JsonNode approval, JsonNode commits) {
    }

    public record AddEventRequest(
            @NotBlank String type,
            UUID stepId,
            JsonNode payload,
            @Min(0) int inputTokens,
            @Min(0) int outputTokens,
            BigDecimal costUsd) {
    }

    public record FinishRunRequest(@NotNull RunStatus status) {
    }

    public record AddArtifactRequest(
            UUID stepId,
            String phase,
            @NotBlank String type,
            @NotBlank String name,
            String contentType,
            @NotBlank String content) {
    }

    private final RunService runs;
    private final ArtifactService artifacts;

    public RunController(RunService runs, ArtifactService artifacts) {
        this.runs = runs;
        this.artifacts = artifacts;
    }

    @PostMapping("/projects/{projectId}/runs")
    @ResponseStatus(HttpStatus.CREATED)
    public Run start(@PathVariable UUID projectId, @Valid @RequestBody StartRunRequest request) {
        return runs.start(projectId, request.title().trim(), request.description());
    }

    @GetMapping("/projects/{projectId}/runs")
    public List<Run> list(
            @PathVariable UUID projectId,
            @RequestParam(required = false) RunStatus status,
            @RequestParam(defaultValue = "20") int limit) {
        return runs.listForProject(projectId, status, limit);
    }

    /** Runs over alle projecten, bijvoorbeeld om te zien wat een collega startte. */
    @GetMapping("/runs")
    public List<Run> listAll(
            @RequestParam(required = false) UUID projectId,
            @RequestParam(required = false) RunStatus status,
            @RequestParam(required = false) String createdBy,
            @RequestParam(defaultValue = "20") int limit) {
        return runs.list(projectId, status, createdBy, limit);
    }

    /** Het openstaande werk: lopende runs met hun open stap, voor wie iets wil oppakken of goedkeuren. */
    @GetMapping("/work")
    public List<OpenWork> openWork(@RequestParam(defaultValue = "50") int limit) {
        return runs.openWork(limit);
    }

    @PostMapping("/runs/{runId}/artifacts")
    @ResponseStatus(HttpStatus.CREATED)
    public Artifact addArtifact(@PathVariable UUID runId, @Valid @RequestBody AddArtifactRequest request) {
        return artifacts.add(runId, request.stepId(), request.phase(), request.type(), request.name(),
                request.contentType(), request.content());
    }

    @GetMapping("/runs/{runId}/artifacts")
    public List<ArtifactSummary> listArtifacts(@PathVariable UUID runId, @RequestParam(required = false) String name) {
        return artifacts.list(runId, name);
    }

    @GetMapping("/artifacts/{artifactId}")
    public Artifact getArtifact(@PathVariable UUID artifactId) {
        return artifacts.get(artifactId);
    }

    @GetMapping("/runs/{runId}")
    public RunDetail detail(@PathVariable UUID runId) {
        return runs.detail(runId);
    }

    @PostMapping("/runs/{runId}/steps")
    @ResponseStatus(HttpStatus.CREATED)
    public Step startStep(@PathVariable UUID runId, @Valid @RequestBody StartStepRequest request) {
        return runs.startStep(runId, request.phase(), request.agent());
    }

    @PatchMapping("/steps/{stepId}")
    public Step updateStep(@PathVariable UUID stepId, @Valid @RequestBody UpdateStepRequest request) {
        return runs.updateStep(stepId, request.status(), request.gateOutcome(), request.approval(), request.commits());
    }

    @PostMapping("/runs/{runId}/events")
    @ResponseStatus(HttpStatus.CREATED)
    public Event addEvent(@PathVariable UUID runId, @Valid @RequestBody AddEventRequest request) {
        return runs.addEvent(runId, request.stepId(), request.type(), request.payload(),
                request.inputTokens(), request.outputTokens(), request.costUsd());
    }

    @PostMapping("/runs/{runId}/finish")
    public Run finish(@PathVariable UUID runId, @Valid @RequestBody FinishRunRequest request) {
        return runs.finish(runId, request.status());
    }
}
