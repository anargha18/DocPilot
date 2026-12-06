package com.docpilot.ai.generation;

import com.docpilot.ai.AiProperties;
import com.docpilot.ai.DocumentEmbeddingService;
import com.docpilot.ai.mock.MockEmbeddingModel;
import com.docpilot.ai.text.TokenCounter;
import org.junit.jupiter.api.Test;
import org.springframework.ai.vectorstore.SimpleVectorStore;

import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class GroundingRetrieverTest {

    private final DocumentEmbeddingService embeddings =
            new DocumentEmbeddingService(SimpleVectorStore.builder(new MockEmbeddingModel()).build());

    private GroundingRetriever retriever(int wholeDocumentMaxTokens) {
        AiProperties.Generation limits = new AiProperties.Generation();
        limits.setWholeDocumentMaxTokens(wholeDocumentMaxTokens);
        limits.setMaxSources(4);
        limits.setPerQueryTopK(2);
        return new GroundingRetriever(embeddings, new TokenCounter(), limits);
    }

    private static String longText() {
        return IntStream.range(0, 12).mapToObj(i -> "Topic " + i + ": the " + (i % 2 == 0 ? "harbour" : "railway")
                + " project number " + i + " is described here. " + "Background detail sentence. ".repeat(140))
                .collect(Collectors.joining("\n\n"));
    }

    @Test
    void smallDocumentUsesEveryChunkInOrder() {
        UUID documentId = UUID.randomUUID();
        int chunks = embeddings.replaceChunks(documentId, "a.txt", longText()).size();
        assertThat(chunks).isGreaterThan(2);

        List<GroundingSource> sources = retriever(100_000).sources(documentId, "harbour project", List.of());

        assertThat(sources).hasSize(chunks);
        assertThat(sources).extracting(GroundingSource::chunkIndex).isSorted();
        assertThat(sources.getFirst().id()).isEqualTo("S1");
    }

    @Test
    void largerDocumentRetrievesPerFactAndCapsTheSources() {
        UUID documentId = UUID.randomUUID();
        embeddings.replaceChunks(documentId, "a.txt", longText());
        embeddings.replaceChunks(UUID.randomUUID(), "other.txt", "Unrelated railway text. ".repeat(50));

        List<GroundingSource> sources = retriever(50).sources(documentId, "harbour project",
                List.of("railway project number 3", "harbour project number 8"));

        assertThat(sources).hasSizeBetween(2, 4);
        assertThat(sources).extracting(GroundingSource::chunkIndex).isSorted().doesNotHaveDuplicates();
        assertThat(sources).allMatch(s -> s.id().equals("S" + (s.chunkIndex() + 1)));
        assertThat(sources).noneMatch(s -> s.text().startsWith("Unrelated"));
    }

    @Test
    void noChunksMeansNoSources() {
        assertThat(retriever(100).sources(UUID.randomUUID(), "x", List.of("y"))).isEmpty();
    }
}
