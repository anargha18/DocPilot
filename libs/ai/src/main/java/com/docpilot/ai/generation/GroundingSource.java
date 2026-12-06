package com.docpilot.ai.generation;

/**
 * One chunk of the document given to the model as evidence.
 *
 * @param id         label the model cites, {@code S<chunkIndex + 1>} (stable per document)
 * @param chunkIndex position of the chunk in the document ({@code document_chunks.chunk_index})
 */
public record GroundingSource(String id, int chunkIndex, String text) {

    public static GroundingSource of(int chunkIndex, String text) {
        return new GroundingSource("S" + (chunkIndex + 1), chunkIndex, text);
    }
}
