package io.techchamps.hivebrain.knowledge;

import io.techchamps.hivebrain.knowledge.KnowledgeModels.KnowledgeItem;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.NewKnowledge;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.Scope;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.SearchHit;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/knowledge")
public class KnowledgeController {

    public record AddKnowledgeRequest(
            @NotNull UUID teamId,
            UUID projectId,
            @NotNull Scope scope,
            String phase,
            @NotBlank String type,
            @NotBlank String title,
            @NotBlank String content,
            UUID sourceRunId) {
    }

    public record UsageRequest(UUID runId, UUID stepId, boolean helpful) {
    }

    private final KnowledgeService knowledge;

    public KnowledgeController(KnowledgeService knowledge) {
        this.knowledge = knowledge;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public KnowledgeItem add(@Valid @RequestBody AddKnowledgeRequest request) {
        return knowledge.add(new NewKnowledge(request.teamId(), request.projectId(), request.scope(),
                request.phase(), request.type(), request.title().trim(), request.content(), request.sourceRunId()));
    }

    @GetMapping("/search")
    public List<SearchHit> search(
            @RequestParam UUID teamId,
            @RequestParam(required = false) UUID projectId,
            @RequestParam("q") String query,
            @RequestParam(required = false) String phase,
            @RequestParam(required = false) String type,
            @RequestParam(defaultValue = "5") int limit) {
        return knowledge.search(teamId, projectId, query, phase, type, limit);
    }

    @GetMapping("/{id}")
    public KnowledgeItem get(@PathVariable UUID id) {
        return knowledge.get(id);
    }

    @PostMapping("/{id}/usage")
    public KnowledgeItem recordUsage(@PathVariable UUID id, @RequestBody UsageRequest request) {
        return knowledge.recordUsage(id, request.runId(), request.stepId(), request.helpful());
    }
}
