package io.techchamps.hivebrain.flow;

import io.techchamps.hivebrain.project.ProjectService;
import io.techchamps.hivebrain.run.ArtifactService;
import io.techchamps.hivebrain.run.RunModels.Artifact;
import io.techchamps.hivebrain.run.RunModels.ArtifactSummary;
import io.techchamps.hivebrain.run.RunModels.Run;
import io.techchamps.hivebrain.run.RunModels.RunDetail;
import io.techchamps.hivebrain.run.RunService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;

/** Backend van de live visualisatie op {@code /flow}: een momentopname plus een SSE-stroom van gebeurtenissen. */
@RestController
public class FlowController {

    private static final int RUNS = 10;

    private final FlowBus bus;
    private final RunService runs;
    private final ProjectService projects;
    private final IdeOpener ide;
    private final ArtifactService artifacts;

    public FlowController(FlowBus bus, RunService runs, ProjectService projects, IdeOpener ide, ArtifactService artifacts) {
        this.artifacts = artifacts;
        this.bus = bus;
        this.runs = runs;
        this.projects = projects;
        this.ide = ide;
    }

    @GetMapping("/flow")
    public org.springframework.web.servlet.view.RedirectView page() {
        return new org.springframework.web.servlet.view.RedirectView("/flow/index.html");
    }

    /** De recentste runs met stappen, gebeurtenissen en totalen: de basis waarop de live stroom voortbouwt. */
    @GetMapping("/api/flow/state")
    public List<Map<String, Object>> state() {
        return runs.list(null, null, null, RUNS).stream().map(this::describe).toList();
    }

    /** De artefacten van een run (ontwerp, mutation-rapport), zonder inhoud. */
    @GetMapping("/api/flow/runs/{runId}/artifacts")
    public List<ArtifactSummary> artifactsOf(@PathVariable java.util.UUID runId) {
        return artifacts.list(runId, null);
    }

    /** Eén artefact met inhoud, om in de flow te openen. */
    @GetMapping("/api/flow/artifacts/{id}")
    public Artifact artifact(@PathVariable java.util.UUID id) {
        return artifacts.get(id);
    }

    @GetMapping(value = "/api/flow/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream() {
        return bus.subscribe();
    }

    /** Opent een map of bestand in de IDE. Alleen vanaf deze machine. */
    @PostMapping("/api/flow/open")
    public ResponseEntity<Map<String, String>> open(@RequestBody Map<String, String> body, HttpServletRequest request) {
        if (!isLoopback(request.getRemoteAddr())) {
            return ResponseEntity.status(403).body(Map.of("error", "Alleen vanaf deze machine"));
        }
        try {
            return ResponseEntity.ok(Map.of("opened", body.getOrDefault("path", ""), "with", ide.open(body.get("path"))));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    private static boolean isLoopback(String address) {
        return "127.0.0.1".equals(address) || "0:0:0:0:0:0:0:1".equals(address) || "::1".equals(address);
    }

    private Map<String, Object> describe(Run run) {
        RunDetail detail = runs.detail(run.id());
        return Map.of(
                "project", projects.get(run.projectId()).name(),
                "run", run,
                "steps", detail.steps(),
                "events", detail.events(),
                "totals", detail.totals(),
                "artifacts", artifacts.list(run.id(), null));
    }
}
