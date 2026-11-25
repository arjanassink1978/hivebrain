package io.techchamps.hivebrain.embedding;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;

/**
 * Haalt een modelbestand eenmalig op en bewaart het in een cachemap.
 *
 * <p>Het bestand wordt eerst naar een tijdelijk bestand geschreven en pas na een volledige en geslaagde download
 * atomair op zijn plek gezet, zodat een afgebroken download nooit als geldig model wordt gezien. Een
 * bestandsslot voorkomt dat twee processen tegelijk hetzelfde bestand downloaden.
 */
public class ModelDownloader {

    private static final Logger log = LoggerFactory.getLogger(ModelDownloader.class);

    private final HttpClient client = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.ALWAYS)
            .connectTimeout(Duration.ofSeconds(20))
            .build();

    /** Geeft het pad van het bestand in {@code dir}; downloadt het eerst als het er nog niet is. */
    public Path ensure(Path dir, String fileName, String url) {
        Path target = dir.resolve(fileName);
        if (isUsable(target)) {
            return target;
        }
        try {
            Files.createDirectories(dir);
            try (FileChannel lockChannel = FileChannel.open(dir.resolve(fileName + ".lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 FileLock ignored = lockChannel.lock()) {
                // Een ander proces kan het bestand klaargezet hebben terwijl we op het slot wachten.
                if (!isUsable(target)) {
                    download(url, target);
                }
            }
            return target;
        } catch (IOException e) {
            throw new IllegalStateException("Kan " + fileName + " niet ophalen van " + url
                    + ". Zet hivebrain.embedding.model-path en tokenizer-path voor gebruik zonder internet.", e);
        }
    }

    private void download(String url, Path target) throws IOException {
        log.info("Model ophalen: {} -> {}", url, target);
        Path part = target.resolveSibling(target.getFileName() + ".part");
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .header("User-Agent", "hivebrain-model-downloader")
                .timeout(Duration.ofMinutes(15))
                .GET()
                .build();
        try {
            HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() != 200) {
                throw new IOException("HTTP " + response.statusCode());
            }
            long expected = response.headers().firstValueAsLong("Content-Length").orElse(-1);
            long written;
            try (InputStream in = response.body()) {
                written = Files.copy(in, part, StandardCopyOption.REPLACE_EXISTING);
            }
            if (written == 0 || (expected >= 0 && written != expected)) {
                throw new IOException("Download onvolledig: " + written + " van " + expected + " bytes");
            }
            Files.move(part, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            log.info("Model opgeslagen ({} bytes)", written);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Download onderbroken", e);
        } finally {
            Files.deleteIfExists(part);
        }
    }

    private static boolean isUsable(Path file) {
        try {
            return Files.isRegularFile(file) && Files.size(file) > 0;
        } catch (IOException e) {
            return false;
        }
    }
}
