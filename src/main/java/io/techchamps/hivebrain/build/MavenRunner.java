package io.techchamps.hivebrain.build;

import io.techchamps.hivebrain.git.ProcessRunner;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/** Draait tests, coverage en mutation testing met Maven in een lokale kloon. */
public class MavenRunner {

    private final Duration timeout;

    private final ThreadLocal<java.util.function.Consumer<String>> progress = new ThreadLocal<>();

    public MavenRunner(Duration timeout) {
        this.timeout = timeout;
    }

    /** Geeft de uitvoerregels van Maven-aanroepen op deze thread live door, tot {@link #stopListening()}. */
    public void listen(java.util.function.Consumer<String> onLine) {
        progress.set(onLine);
    }

    public void stopListening() {
        progress.remove();
    }

    /** Resultaat van een Maven-aanroep; {@code output} is de staart van de uitvoer. */
    public record BuildResult(boolean success, String output) {
    }

    public record CoverageResult(boolean testsPassed, double lineCoverage, String output) {
    }

    public BuildResult compile(Path dir) {
        return mvn(dir, "pom.xml", "-q", "-B", "compile");
    }

    public BuildResult test(Path dir) {
        return mvn(dir, "pom.xml", "-B", "test");
    }

    /** Draait de tests met JaCoCo en leest de line coverage. */
    public CoverageResult coverage(Path dir) {
        String jacoco = "org.jacoco:jacoco-maven-plugin:" + PomInjector.JACOCO_VERSION;
        BuildResult build = mvn(dir, "pom.xml", "-B", jacoco + ":prepare-agent", "test", jacoco + ":report");
        if (!build.success()) {
            return new CoverageResult(false, 0, build.output());
        }
        Path xml = dir.resolve("target/site/jacoco/jacoco.xml");
        double coverage = Files.exists(xml) ? ReportParsers.parseJacocoLineCoverage(xml) : 0.0;
        return new CoverageResult(true, coverage, build.output());
    }

    /** Draait PIT. Gooit een IllegalStateException als PIT zelf mislukt (bijvoorbeeld falende tests). */
    public MutationReport mutation(Path dir) {
        Path pom = PomInjector.inject(dir);
        try {
            BuildResult build = mvn(dir, pom.getFileName().toString(), "-B", "test-compile",
                    "org.pitest:pitest-maven:" + PomInjector.PIT_VERSION + ":mutationCoverage");
            Path xml = dir.resolve("target/pit-reports/mutations.xml");
            if (!build.success() || !Files.exists(xml)) {
                throw new IllegalStateException("PIT mislukte: " + build.output());
            }
            return ReportParsers.parsePit(xml);
        } finally {
            try {
                Files.deleteIfExists(pom);
            } catch (IOException ignored) {
                // een achtergebleven tijdelijke pom is hinderlijk maar niet fataal
            }
        }
    }

    private BuildResult mvn(Path dir, String pom, String... args) {
        String[] command = new String[args.length + 3];
        command[0] = "mvn";
        command[1] = "-f";
        command[2] = pom;
        System.arraycopy(args, 0, command, 3, args.length);
        var result = ProcessRunner.run(dir, timeout, progress.get(), command);
        return new BuildResult(result.ok(), tail(result.output()));
    }

    private static String tail(String s) {
        return s.length() > 6000 ? "..." + s.substring(s.length() - 6000) : s;
    }
}
