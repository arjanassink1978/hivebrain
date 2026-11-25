package io.techchamps.hivebrain.embedding;

/**
 * Zet tekst om naar een vector. Het gebruikte model wordt bij elk kennisitem vastgelegd
 * zodat vectoren van verschillende modellen nooit door elkaar worden vergeleken.
 */
public interface EmbeddingProvider {

    /** Vector met {@link #dimensions()} waarden, genormaliseerd op lengte 1. */
    float[] embed(String text);

    /** Identificatie van het model, bijvoorbeeld "hashing-384-v1". */
    String modelId();

    int dimensions();
}
