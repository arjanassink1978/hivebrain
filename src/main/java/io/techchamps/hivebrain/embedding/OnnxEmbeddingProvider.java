package io.techchamps.hivebrain.embedding;

import dev.langchain4j.model.embedding.onnx.OnnxEmbeddingModel;

/**
 * Semantische embeddings met een ONNX-model dat in het proces draait (geen externe dienst, geen code die het
 * netwerk verlaat). Teksten met dezelfde betekenis komen dicht bij elkaar, ook in een andere taal of met andere
 * woorden.
 *
 * <p>Het model heeft een maximale invoerlengte; wat daarbuiten valt telt niet mee. Kennisitems horen daarom kort
 * en gericht te zijn, in de orde van een alinea.
 */
public class OnnxEmbeddingProvider implements EmbeddingProvider {

    private final OnnxEmbeddingModel model;
    private final String modelId;
    private final int dimensions;

    public OnnxEmbeddingProvider(OnnxEmbeddingModel model, String modelId, int dimensions) {
        this.model = model;
        this.modelId = modelId;
        this.dimensions = dimensions;
        // Faal bij het opstarten, niet bij het eerste verzoek, als het model niet bij het schema past.
        int actual = embed("opwarmen").length;
        if (actual != dimensions) {
            throw new IllegalStateException("Model " + modelId + " geeft " + actual
                    + " dimensies, verwacht " + dimensions);
        }
    }

    @Override
    public float[] embed(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("Tekst mag niet leeg zijn");
        }
        float[] vector = model.embed(text).content().vector();
        return normalize(vector);
    }

    @Override
    public String modelId() {
        return modelId;
    }

    @Override
    public int dimensions() {
        return dimensions;
    }

    /** Cosinusafstand in pgvector verwacht geen vaste lengte, maar een vaste lengte maakt scores vergelijkbaar. */
    static float[] normalize(float[] vector) {
        double sum = 0;
        for (float v : vector) {
            sum += (double) v * v;
        }
        if (sum == 0) {
            return vector;
        }
        double norm = Math.sqrt(sum);
        float[] out = new float[vector.length];
        for (int i = 0; i < vector.length; i++) {
            out[i] = (float) (vector[i] / norm);
        }
        return out;
    }
}
