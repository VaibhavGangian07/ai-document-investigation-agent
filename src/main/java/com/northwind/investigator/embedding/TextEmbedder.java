package com.northwind.investigator.embedding;

/**
 * Turns text into a dense vector. Returned vectors are L2-normalized, so cosine
 * similarity is a plain dot product.
 */
public interface TextEmbedder {

    /** Stable identifier of the model; part of the index signature. */
    String modelId();

    int dimensions();

    float[] embed(String text);
}
