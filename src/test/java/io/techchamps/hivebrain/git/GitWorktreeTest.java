package io.techchamps.hivebrain.git;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class GitWorktreeTest {

    @TempDir
    Path dir;
    @TempDir
    Path lanes;
    GitRepo repo;

    @BeforeEach
    void setUp() throws Exception {
        repo = new GitRepo(dir);
        repo.git("init", "-q", "-b", "main");
        Files.writeString(dir.resolve("shared.txt"), "begin");
        repo.commitAll("start");
        repo.checkoutOrCreate("hivebrain/run");
    }

    @Test
    void twoWorktreesWorkSeparatelyAndMergeBackWithoutTouchingTheMainFolder() throws Exception {
        Path code = lanes.resolve("code"), api = lanes.resolve("api");
        repo.addWorktree(code, "hivebrain/run-code", "hivebrain/run");
        repo.addWorktree(api, "hivebrain/run-api", "hivebrain/run");

        Files.writeString(code.resolve("Code.java"), "class Code {}");
        Files.writeString(api.resolve("ApiTest.java"), "class ApiTest {}");
        new GitRepo(code).commitAll("code");
        new GitRepo(api).commitAll("api");
        assertThat(dir.resolve("Code.java")).doesNotExist();

        assertThat(repo.merge("hivebrain/run-code", "merge code")).isTrue();
        assertThat(repo.merge("hivebrain/run-api", "merge api")).isTrue();
        repo.removeWorktree(code);
        repo.removeWorktree(api);
        repo.deleteBranch("hivebrain/run-code");
        repo.deleteBranch("hivebrain/run-api");

        assertThat(dir.resolve("Code.java")).exists();
        assertThat(dir.resolve("ApiTest.java")).exists();
        assertThat(repo.isClean()).isTrue();
        assertThat(repo.branchExists("hivebrain/run-code")).isFalse();
        assertThat(code).doesNotExist();
    }

    @Test
    void aConflictAbortsTheMergeAndLeavesTheFolderClean() throws Exception {
        Path one = lanes.resolve("one"), two = lanes.resolve("two");
        repo.addWorktree(one, "hivebrain/run-one", "hivebrain/run");
        repo.addWorktree(two, "hivebrain/run-two", "hivebrain/run");
        Files.writeString(one.resolve("shared.txt"), "versie een");
        Files.writeString(two.resolve("shared.txt"), "versie twee");
        new GitRepo(one).commitAll("een");
        new GitRepo(two).commitAll("twee");

        assertThat(repo.merge("hivebrain/run-one", "merge een")).isTrue();
        assertThat(repo.merge("hivebrain/run-two", "merge twee")).isFalse();

        assertThat(repo.isClean()).as("de merge is afgebroken").isTrue();
        assertThat(Files.readString(dir.resolve("shared.txt"))).isEqualTo("versie een");
    }
}
