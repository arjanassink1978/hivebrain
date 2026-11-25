package io.techchamps.hivebrain.build;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Draait de echte npm tegen een minimale package.json zonder afhankelijkheden; vereist npm op het pad. */
class NpmRunnerTest {

    @TempDir
    Path dir;
    NpmRunner runner = new NpmRunner(Duration.ofMinutes(2));

    @Test
    void buildAndTestReportSuccessAndFailureAndStreamTheOutput() throws IOException {
        assumeTrue(npmAvailable(), "npm is niet beschikbaar");
        write("node -e \"console.log('bouwt')\"", "node -e \"console.log('tests slagen')\"");
        List<String> lines = new ArrayList<>();
        runner.listen(lines::add);

        var build = runner.build(dir);
        var test = runner.test(dir);
        runner.stopListening();

        assertThat(build.success()).isTrue();
        assertThat(build.output()).contains("bouwt");
        assertThat(test.success()).isTrue();
        assertThat(lines).anyMatch(l -> l.contains("tests slagen"));

        write("node -e \"process.exit(1)\"", "node -e \"console.error('test faalt'); process.exit(1)\"");
        assertThat(runner.build(dir).success()).isFalse();
        var failed = runner.test(dir);
        assertThat(failed.success()).isFalse();
        assertThat(failed.output()).contains("test faalt");
    }

    @Test
    void aMissingTestScriptFails() throws IOException {
        assumeTrue(npmAvailable(), "npm is niet beschikbaar");
        Files.writeString(dir.resolve("package.json"), "{\"name\":\"x\",\"version\":\"1.0.0\",\"scripts\":{}}");

        assertThat(runner.test(dir).success()).isFalse();
    }

    private void write(String build, String test) throws IOException {
        Files.writeString(dir.resolve("package.json"), "{\"name\":\"x\",\"version\":\"1.0.0\",\"scripts\":{\"build\":"
                + quote(build) + ",\"test\":" + quote(test) + "}}");
    }

    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static boolean npmAvailable() {
        try {
            return new ProcessBuilder("npm", "--version").redirectErrorStream(true).start().waitFor() == 0;
        } catch (IOException | InterruptedException e) {
            return false;
        }
    }
}
