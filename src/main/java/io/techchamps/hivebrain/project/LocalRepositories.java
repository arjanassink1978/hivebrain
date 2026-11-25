package io.techchamps.hivebrain.project;

import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Koppelt de repositories van een project aan de klonen op deze machine. Elk teamlid heeft zijn eigen klonen; de
 * orchestrator werkt alleen met repositories die hier beschikbaar zijn.
 */
@Service
public class LocalRepositories {

    /** De staat van een repository op deze machine. {@code problem} is leeg als hij beschikbaar is. */
    public record Status(String name, String remoteUrl, String localPath, boolean available, String problem) {
    }

    private final LocalRepositoryProperties properties;

    public LocalRepositories(LocalRepositoryProperties properties) {
        this.properties = properties;
    }

    public List<Status> statusFor(Project project) {
        return project.repositories().stream().map(this::status).toList();
    }

    private Status status(Project.RepositoryRef repository) {
        String configured = properties.repositories().get(repository.name());
        if (configured == null || configured.isBlank()) {
            return new Status(repository.name(), repository.remoteUrl(), null, false,
                    "Geen lokaal pad ingesteld; zet hivebrain.repositories." + repository.name());
        }
        Path path = Path.of(configured);
        if (!Files.isDirectory(path)) {
            return new Status(repository.name(), repository.remoteUrl(), configured, false,
                    "Map bestaat niet: " + configured);
        }
        // Een .git-map in een gewone kloon, een .git-bestand in een worktree of submodule.
        if (!Files.exists(path.resolve(".git"))) {
            return new Status(repository.name(), repository.remoteUrl(), configured, false,
                    "Dit is geen git-repository (geen .git)");
        }
        return new Status(repository.name(), repository.remoteUrl(), configured, true, null);
    }
}
