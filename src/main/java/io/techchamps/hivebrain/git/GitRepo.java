package io.techchamps.hivebrain.git;

import java.nio.file.Path;
import java.time.Duration;

/** Dunne laag om de git-CLI voor één lokale kloon. */
public class GitRepo {

    private static final Duration TIMEOUT = Duration.ofMinutes(2);
    private final Path dir;

    public GitRepo(Path dir) {
        this.dir = dir;
    }

    public Path dir() {
        return dir;
    }

    public String git(String... args) {
        String[] command = new String[args.length + 1];
        command[0] = "git";
        System.arraycopy(args, 0, command, 1, args.length);
        var result = ProcessRunner.run(dir, TIMEOUT, command);
        if (!result.ok()) {
            throw new IllegalStateException("git " + String.join(" ", args) + " mislukte: " + result.output().strip());
        }
        return result.output().strip();
    }

    public boolean isClean() {
        return git("status", "--porcelain").isEmpty();
    }

    public String currentBranch() {
        return git("rev-parse", "--abbrev-ref", "HEAD");
    }

    public String head() {
        return git("rev-parse", "HEAD");
    }

    public boolean branchExists(String branch) {
        return ProcessRunner.run(dir, TIMEOUT, "git", "rev-parse", "--verify", "--quiet", "refs/heads/" + branch).ok();
    }

    /** Wisselt naar de branch en maakt hem aan als hij nog niet bestaat. Weigert bij uncommitted wijzigingen. */
    public void checkoutOrCreate(String branch) {
        if (currentBranch().equals(branch)) {
            return;
        }
        if (!isClean()) {
            throw new IllegalStateException("Kloon " + dir + " heeft niet-gecommitte wijzigingen; commit of stash ze eerst");
        }
        if (branchExists(branch)) {
            git("checkout", branch);
        } else {
            git("checkout", "-b", branch);
        }
    }

    /** Commit alle wijzigingen; geeft de nieuwe sha, of de huidige HEAD als er niets te committen was. */
    public String commitAll(String message) {
        git("add", "-A");
        if (git("status", "--porcelain").isEmpty()) {
            return head();
        }
        git("-c", "user.name=Hivebrain", "-c", "user.email=hivebrain@localhost", "commit", "-q", "-m", message);
        return head();
    }

    /** Of deze kloon een remote heeft om naartoe te pushen. */
    public boolean hasRemote() {
        return !git("remote").isBlank();
    }

    public void push(String branch) {
        git("push", "--set-upstream", "origin", branch);
    }

    /** Het diff-overzicht van de branch ten opzichte van een basis-commit. */
    public String diffSince(String baseSha) {
        return git("diff", baseSha, "HEAD");
    }

    /** Maakt een tweede werkmap op een eigen branch, zodat een agent daar kan werken zonder deze map te raken. */
    public void addWorktree(Path path, String branch, String baseBranch) {
        git("worktree", "add", "-B", branch, path.toString(), baseBranch);
    }

    public void removeWorktree(Path path) {
        git("worktree", "remove", "--force", path.toString());
    }

    public void deleteBranch(String branch) {
        git("branch", "-D", branch);
    }

    /** Voegt een branch samen in de huidige. Bij een conflict wordt de merge afgebroken en volgt false. */
    public boolean merge(String branch, String message) {
        var result = ProcessRunner.run(dir, TIMEOUT, "git", "-c", "user.name=Hivebrain", "-c",
                "user.email=hivebrain@localhost", "merge", "--no-ff", "-m", message, branch);
        if (result.ok()) {
            return true;
        }
        ProcessRunner.run(dir, TIMEOUT, "git", "merge", "--abort");
        return false;
    }
}
