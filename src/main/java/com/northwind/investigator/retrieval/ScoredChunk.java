package com.northwind.investigator.retrieval;

/**
 * A chunk with the score assigned by one search method. Lists of these are ordered
 * best-first; the 1-based position in the list is the rank used by fusion.
 */
public record ScoredChunk(IndexedChunk chunk, double score) {
}
