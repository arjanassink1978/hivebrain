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
@RequestMapping("/api/projects")
public class ProjectController {

    public record CreateProjectRequest(@NotBlank String name, List<Project.RepositoryRef> repositories) {
    }

    private final ProjectService projects;
    private final LocalRepositories localRepositories;

    public ProjectController(ProjectService projects, LocalRepositories localRepositories) {
        this.projects = projects;
        this.localRepositories = localRepositories;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Project create(@Valid @RequestBody CreateProjectRequest request) {
        return projects.create(request.name().trim(), request.repositories());
    }

    @GetMapping
    public List<Project> list() {
        return projects.list();
    }

    @GetMapping("/{id}")
    public Project get(@PathVariable UUID id) {
        return projects.get(id);
    }

    /** Welke repositories van dit project op deze machine beschikbaar zijn. */
    @GetMapping("/{id}/local-repositories")
    public List<LocalRepositories.Status> localRepositories(@PathVariable UUID id) {
        return localRepositories.statusFor(projects.get(id));
    }
}
