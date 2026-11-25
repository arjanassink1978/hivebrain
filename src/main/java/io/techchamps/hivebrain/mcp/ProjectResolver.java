package io.techchamps.hivebrain.mcp;

import io.techchamps.hivebrain.git.ProcessRunner;
import io.techchamps.hivebrain.project.LocalRepositoryProperties;
import io.techchamps.hivebrain.project.Project;
import io.techchamps.hivebrain.project.ProjectService;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;

/**
 * Zoekt bij een map het project en de repository: eerst op de remote-URL van de kloon, anders op een lokaal pad uit
 * {@code hivebrain.repositories}. Zo hoeft een teamlid vanuit zijn repository geen id's te kennen.
 */
@Component
public class ProjectResolver {

    /** @param root de hoofdmap van de git-kloon */
    public record Match(Project project, String repository, Path root) {
    }

    private final ProjectService projects;
    private final LocalRepositoryProperties localPaths;

    public ProjectResolver(ProjectService projects, LocalRepositoryProperties localPaths) {
        this.projects = projects;
        this.localPaths = localPaths;
    }

    public Match resolve(String path) {
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException("Geef het pad van de repository (path); gebruik de huidige werkmap");
        }
        Path dir = Path.of(path);
        var top = ProcessRunner.run(dirOrFail(dir), Duration.ofSeconds(20), "git", "rev-parse", "--show-toplevel");
        if (!top.ok()) {
            throw new IllegalArgumentException(path + " is geen git-repository");
        }
        Path root = realPath(Path.of(top.output().strip()));
        var origin = ProcessRunner.run(root, Duration.ofSeconds(20), "git", "remote", "get-url", "origin");
        String remote = origin.ok() ? origin.output().strip() : null;

        for (Project project : projects.list()) {
            for (Project.RepositoryRef repo : project.repositories()) {
                boolean sameRemote = remote != null
                        && RemoteUrls.normalize(remote).equals(RemoteUrls.normalize(repo.remoteUrl()));
                String configured = localPaths.repositories().get(repo.name());
                boolean samePath = configured != null && realPath(Path.of(configured)).equals(root);
                if (sameRemote || samePath) {
                    return new Match(project, repo.name(), root);
                }
            }
        }
        throw new IllegalArgumentException("Deze repository (" + (remote == null ? root : remote)
                + ") hoort bij geen enkel project. Maak een project met create_project en neem deze remote-URL op"
                + " als repository.");
    }

    private static Path dirOrFail(Path dir) {
        if (!java.nio.file.Files.isDirectory(dir)) {
            throw new IllegalArgumentException("Map bestaat niet: " + dir);
        }
        return dir;
    }

    private static Path realPath(Path p) {
        try {
            return p.toRealPath();
        } catch (IOException e) {
            return p.toAbsolutePath().normalize();
        }
    }
}
