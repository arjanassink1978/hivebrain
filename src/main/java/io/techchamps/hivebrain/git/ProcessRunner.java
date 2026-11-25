package io.techchamps.hivebrain.git;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Draait een extern commando in een map en geeft uitvoer en exitcode terug. */
public final class ProcessRunner {

    public record Result(int exitCode, String output) {
        public boolean ok() {
            return exitCode == 0;
        }
    }

    private ProcessRunner() {
    }

    public static Result run(Path dir, Duration timeout, String... command) {
        try {
            Process process = new ProcessBuilder(List.of(command))
                    .directory(dir.toFile())
                    .redirectErrorStream(true)
                    .start();
            process.getOutputStream().close();
            // Uitvoer lezen op een aparte thread zodat een volle pipe het proces niet blokkeert.
            var reader = new java.util.concurrent.CompletableFuture<String>();
            Thread.startVirtualThread(() -> {
                try {
                    reader.complete(new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
                } catch (IOException e) {
                    reader.completeExceptionally(e);
                }
            });
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                return new Result(-1, "Time-out na " + timeout.toSeconds() + " seconden: " + String.join(" ", command));
            }
            return new Result(process.exitValue(), reader.get(5, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Onderbroken: " + String.join(" ", command), e);
        } catch (Exception e) {
            throw new IllegalStateException("Kon commando niet uitvoeren: " + String.join(" ", command) + ": " + e.getMessage(), e);
        }
    }
}
