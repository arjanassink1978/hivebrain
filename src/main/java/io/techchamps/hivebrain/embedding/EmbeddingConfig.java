package io.techchamps.hivebrain.embedding;

import dev.langchain4j.model.embedding.onnx.OnnxEmbeddingModel;
import dev.langchain4j.model.embedding.onnx.PoolingMode;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;
import java.util.Locale;

@Configuration
@EnableConfigurationProperties(EmbeddingProperties.class)
public class EmbeddingConfig {

    /** De vectorkolom in de database is VECTOR(384); andere waarden vragen om een migratie. */
    private static final int SCHEMA_DIMENSIONS = 384;

    @Bean
    public EmbeddingProvider embeddingProvider(EmbeddingProperties props) {
        if (props.dimensions() != SCHEMA_DIMENSIONS) {
            throw new IllegalStateException("hivebrain.embedding.dimensions=" + props.dimensions()
                    + " past niet bij het schema (" + SCHEMA_DIMENSIONS + ")");
        }
        if (!"onnx".equals(props.provider())) {
            throw new IllegalStateException("Onbekende embedding provider: " + props.provider());
        }
        Path model;
        Path tokenizer;
        if (props.modelPath() != null && props.tokenizerPath() != null) {
            model = props.modelPath();
            tokenizer = props.tokenizerPath();
        } else {
            ModelDownloader downloader = new ModelDownloader();
            Path dir = props.cacheDir().resolve(props.modelId());
            model = downloader.ensure(dir, "model.onnx", props.modelUrl());
            tokenizer = downloader.ensure(dir, "tokenizer.json", props.tokenizerUrl());
        }
        PoolingMode pooling = PoolingMode.valueOf(props.pooling().toUpperCase(Locale.ROOT));
        return new OnnxEmbeddingProvider(new OnnxEmbeddingModel(model, tokenizer, pooling),
                props.modelId(), props.dimensions());
    }
}
