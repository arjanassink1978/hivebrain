package io.techchamps.hivebrain.flow;

import io.techchamps.hivebrain.project.LocalRepositoryProperties;
import io.techchamps.hivebrain.run.RunService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class IdeOpenerTest {

    @TempDir
    Path repo;
    @TempDir
    Path elsewhere;

    private IdeOpener opener() {
        RunService runs = mock(RunService.class);
        when(runs.workDirs()).thenReturn(List.of(repo.toString()));
        return new IdeOpener(runs, new LocalRepositoryProperties(Map.of()), "true");
    }

    @Test
    void opensFilesInsideAWorkDirWithTheConfiguredCommand() throws Exception {
        Path file = Files.writeString(repo.resolve("A.java"), "class A {}");

        assertThat(opener().open(file.toString())).isEqualTo("true");
        assertThat(opener().open(repo.toString())).isEqualTo("true");
    }

    @Test
    void refusesPathsOutsideKnownRepositories() throws Exception {
        Path other = Files.writeString(elsewhere.resolve("secret.txt"), "x");

        assertThatThrownBy(() -> opener().open(other.toString())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> opener().open(repo.resolve("../" + elsewhere.getFileName() + "/secret.txt").toString()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
