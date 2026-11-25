package io.techchamps.hivebrain.git;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GitRepoTest {

    @TempDir
    Path dir;
    GitRepo repo;

    @BeforeEach
    void setUp() throws Exception {
        repo = new GitRepo(dir);
        repo.git("init", "-q", "-b", "main");
        Files.writeString(dir.resolve("a.txt"), "een");
        repo.commitAll("start");
    }

    @Test
    void createsAndReusesABranch() {
        repo.checkoutOrCreate("hivebrain/x");
        assertThat(repo.currentBranch()).isEqualTo("hivebrain/x");

        repo.git("checkout", "main");
        assertThat(repo.branchExists("hivebrain/x")).isTrue();
        repo.checkoutOrCreate("hivebrain/x");
        assertThat(repo.currentBranch()).isEqualTo("hivebrain/x");
    }

    @Test
    void commitReturnsNewShaOrHeadWhenNothingChanged() throws Exception {
        String before = repo.head();
        assertThat(repo.commitAll("niets")).isEqualTo(before);

        Files.writeString(dir.resolve("b.txt"), "twee");
        String after = repo.commitAll("nieuw");

        assertThat(after).isNotEqualTo(before);
        assertThat(repo.isClean()).isTrue();
        assertThat(repo.diffSince(before)).contains("b.txt");
    }

    @Test
    void refusesToSwitchBranchWithUncommittedChanges() throws Exception {
        Files.writeString(dir.resolve("a.txt"), "gewijzigd");

        assertThatThrownBy(() -> repo.checkoutOrCreate("hivebrain/y"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("niet-gecommitte");
    }

    @Test
    void pushesToARemote(@TempDir Path remoteDir) {
        new GitRepo(remoteDir).git("init", "-q", "--bare", "-b", "main");
        repo.git("remote", "add", "origin", remoteDir.toString());
        repo.checkoutOrCreate("hivebrain/z");

        repo.push("hivebrain/z");

        assertThat(new GitRepo(remoteDir).git("branch", "--list")).contains("hivebrain/z");
    }
}
