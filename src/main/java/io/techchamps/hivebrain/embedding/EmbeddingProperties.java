package io.techchamps.hivebrain.embedding;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;

/**
 * Instellingen voor de embedding-laag.
 *
 * <p>Standaard wordt het gequantiseerde ONNX-model van paraphrase-multilingual-MiniLM-L12-v2 (384 dimensies,
 * Nederlands en Engels) bij de eerste start gedownload en gecachet. Voor een omgeving zonder internet kunnen
 * {@code modelPath} en {@code tokenizerPath} naar lokale bestanden wijzen; dan wordt er niets gedownload.
 */
@ConfigurationProperties("hivebrain.embedding")
public record EmbeddingProperties(
        String provider,
        int dimensions,
        String modelId,
        Path cacheDir,
        String modelUrl,
        String tokenizerUrl,
        Path modelPath,
        Path tokenizerPath,
        String pooling) {

    public EmbeddingProperties {
        if (provider == null || provider.isBlank()) {
            provider = "onnx";
        }
        if (dimensions <= 0) {
            dimensions = 384;
        }
        if (pooling == null || pooling.isBlank()) {
            pooling = "mean";
        }
    }
}
