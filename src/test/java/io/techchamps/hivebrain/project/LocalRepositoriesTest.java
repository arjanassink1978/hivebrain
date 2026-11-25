package io.techchamps.hivebrain.project;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class LocalRepositoriesTest {

    @TempDir
    Path tmp;

    @Test
    void reportsWhichRepositoriesOfTheProjectAreAvailableOnThisMachine() throws IOException {
        Path clone = Files.createDirectories(tmp.resolve("api"));
        Files.createDirectories(clone.resolve(".git"));
        Path worktree = Files.createDirectories(tmp.resolve("web"));
        Files.writeString(worktree.resolve(".git"), "gitdir: /elders");
        Path notGit = Files.createDirectories(tmp.resolve("docs"));
        LocalRepositories local = new LocalRepositories(new LocalRepositoryProperties(Map.of(
                "api", clone.toString(),
                "web", worktree.toString(),
                "docs", notGit.toString(),
                "weg", tmp.resolve("bestaat-niet").toString())));
        Project project = project(
                new Project.RepositoryRef("api", "git@github.com:acme/api.git"),
                new Project.RepositoryRef("web", "git@github.com:acme/web.git"),
                new Project.RepositoryRef("docs", "git@github.com:acme/docs.git"),
                new Project.RepositoryRef("weg", "git@github.com:acme/weg.git"),
                new Project.RepositoryRef("onbekend", "git@github.com:acme/onbekend.git"));

        List<LocalRepositories.Status> statuses = local.statusFor(project);

        assertThat(statuses).extracting(LocalRepositories.Status::name, LocalRepositories.Status::available)
                .containsExactly(tuple("api", true), tuple("web", true), tuple("docs", false),
                        tuple("weg", false), tuple("onbekend", false));
        assertThat(statuses.get(0).problem()).isNull();
        assertThat(statuses.get(0).remoteUrl()).isEqualTo("git@github.com:acme/api.git");
        assertThat(statuses.get(2).problem()).contains("geen git-repository");
        assertThat(statuses.get(3).problem()).contains("bestaat niet");
        assertThat(statuses.get(4).problem()).contains("hivebrain.repositories.onbekend");
    }

    @Test
    void aProjectWithoutRepositoriesHasNothingToReport() {
        LocalRepositories local = new LocalRepositories(new LocalRepositoryProperties(null));

        assertThat(local.statusFor(project())).isEmpty();
    }

    private static Project project(Project.RepositoryRef... repositories) {
        return new Project(UUID.randomUUID(), "p", List.of(repositories), new Project.Thresholds(80, 80, 3), Instant.now());
    }
}
