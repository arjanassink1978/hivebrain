package io.techchamps.hivebrain.build;

import io.techchamps.hivebrain.build.MavenRunner.BuildResult;
import io.techchamps.hivebrain.git.ProcessRunner;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Bouwt en test een frontend-repository met npm. Het tegenhanger van {@link MavenRunner} voor Java. */
public class NpmRunner {

    private final Duration timeout;
    private final ThreadLocal<Consumer<String>> progress = new ThreadLocal<>();

    public NpmRunner(Duration timeout) {
        this.timeout = timeout;
    }

    /** Geeft de uitvoerregels van npm-aanroepen op deze thread live door, tot {@link #stopListening()}. */
    public void listen(Consumer<String> onLine) {
        progress.set(onLine);
    }

    public void stopListening() {
        progress.remove();
    }

    /** Installeert de afhankelijkheden en bouwt (voor Next.js ook typecontrole): de controle van de codefase. */
    public BuildResult build(Path dir) {
        BuildResult install = npm(dir, "install", "--no-audit", "--no-fund", "--loglevel=error");
        return install.success() ? npm(dir, "run", "build") : install;
    }

    /** Installeert de afhankelijkheden en draait de tests eenmalig (geen watch-modus). */
    public BuildResult test(Path dir) {
        BuildResult install = npm(dir, "install", "--no-audit", "--no-fund", "--loglevel=error");
        return install.success() ? npm(dir, "test") : install;
    }

    private BuildResult npm(Path dir, String... args) {
        List<String> command = new ArrayList<>(List.of("env", "CI=true", "npm"));
        command.addAll(List.of(args));
        var result = ProcessRunner.run(dir, timeout, progress.get(), command.toArray(String[]::new));
        return new BuildResult(result.ok(), tail(result.output()));
    }

    private static String tail(String s) {
        return s.length() > 6000 ? "..." + s.substring(s.length() - 6000) : s;
    }
}
