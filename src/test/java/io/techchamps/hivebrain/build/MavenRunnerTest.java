package io.techchamps.hivebrain.build;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** Draait de echte Maven tegen het voorbeeldproject; vereist mvn op het pad en toegang tot Maven Central. */
class MavenRunnerTest {

    @TempDir
    Path dir;
    MavenRunner runner = new MavenRunner(Duration.ofMinutes(5));

    @BeforeEach
    void copySample() throws IOException {
        Path source = Path.of("src/test/resources/sample-project");
        try (Stream<Path> files = Files.walk(source)) {
            for (Path file : (Iterable<Path>) files.filter(p -> !p.toString().contains("/target"))::iterator) {
                Path target = dir.resolve(source.relativize(file).toString());
                if (Files.isDirectory(file)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(file, target);
                }
            }
        }
    }

    @Test
    void runsTestsAndReportsFailures() throws IOException {
        assertThat(runner.test(dir).success()).isTrue();

        Files.writeString(dir.resolve("src/main/java/demo/PriceCalculator.java"), "kapot");
        assertThat(runner.compile(dir).success()).isFalse();
    }

    @Test
    void measuresLineCoverage() {
        var coverage = runner.coverage(dir);

        assertThat(coverage.testsPassed()).isTrue();
        // 6 van de 8 regels worden geraakt door de twee tests
        assertThat(coverage.lineCoverage()).isBetween(50.0, 90.0);
    }

    @Test
    void measuresMutationScoreAndListsSurvivors() {
        MutationReport report = runner.mutation(dir);

        assertThat(report.total()).isGreaterThan(5);
        assertThat(report.score()).isBetween(30.0, 79.0);
        assertThat(report.survivors()).isNotEmpty()
                .allSatisfy(s -> assertThat(s.className()).isEqualTo("demo.PriceCalculator"));
        assertThat(report.survivorsAsText()).contains("PriceCalculator.discountedPrice regel");
        assertThat(dir.resolve(PomInjector.INJECTED_POM)).doesNotExist();
        assertThat(dir.resolve("pom.xml")).content().doesNotContain("pitest");
    }
}
