package io.techchamps.hivebrain.project;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api")
public class ProjectController {

    public record CreateProjectRequest(@NotBlank String name, List<Project.RepositoryRef> repositories) {
    }

    private final ProjectService projects;

    public ProjectController(ProjectService projects) {
        this.projects = projects;
    }

    @PostMapping("/teams/{teamId}/projects")
    @ResponseStatus(HttpStatus.CREATED)
    public Project create(@PathVariable UUID teamId, @Valid @RequestBody CreateProjectRequest request) {
        return projects.create(teamId, request.name().trim(), request.repositories());
    }

    @GetMapping("/teams/{teamId}/projects")
    public List<Project> list(@PathVariable UUID teamId) {
        return projects.listForTeam(teamId);
    }

    @GetMapping("/projects/{id}")
    public Project get(@PathVariable UUID id) {
        return projects.get(id);
    }
}
