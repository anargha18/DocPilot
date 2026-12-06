package com.docpilot.ai.generation;

import com.docpilot.ai.AiTestSupport;
import com.docpilot.ai.prompt.PromptCatalog;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class CommunicationWriterTest {

    private final List<GroundingSource> sources = List.of(
            GroundingSource.of(0, "The board approved the 2027 plan on 14 November. Hiring stays flat."),
            GroundingSource.of(3, "Revenue grew 18% to 42 million EUR, driven by the Nordic region."));
    private final CommunicationWriter writer = new CommunicationWriter(
            AiTestSupport.mockGateway(new AiTestSupport.RecordingRecorder()), new PromptCatalog(Map.of()));

    private DraftRequest request() {
        return new DraftRequest("FINANCIAL", "Annual plan", "The board approved the 2027 plan.",
                List.of("Revenue grew 18%"), null, null, sources, UUID.randomUUID(), UUID.randomUUID(), "c");
    }

    @Test
    void emailHasSubjectBodyAndVerifiedCitations() {
        Draft email = writer.writeEmail(request());
        assertThat(email.subject()).isNotBlank().doesNotStartWith("Subject:");
        assertThat(email.body()).contains("Revenue grew 18%");
        assertThat(email.citations()).isNotEmpty().allMatch(ValidatedCitation::verified);
        assertThat(email.citations()).extracting(ValidatedCitation::chunkIndex).containsExactly(0, 3);
        assertThat(email.usage().promptVersion()).startsWith("email.v1@");
    }

    @Test
    void socialPostFitsAndCitesTheSourceWithTheFigure() {
        Draft post = writer.writeSocial(request(), 280);
        assertThat(post.body().length()).isLessThanOrEqualTo(280);
        assertThat(post.subject()).isNull();
        assertThat(post.citations()).singleElement().satisfies(c -> {
            assertThat(c.sourceId()).isEqualTo("S1");
            assertThat(c.verified()).isTrue();
        });
    }

    @Test
    void citationsToUnknownSourcesAreDroppedAndQuotesChecked() {
        var validated = CommunicationWriter.validate(List.of(
                new Citation("S4", "“Revenue grew 18% to 42 million EUR”."),
                new Citation("s4", "Revenue fell"),
                new Citation("S7", "made up"),
                new Citation(null, "x")), sources);
        assertThat(validated.dropped()).isEqualTo(2);
        assertThat(validated.kept()).extracting(ValidatedCitation::sourceId, ValidatedCitation::verified)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("S4", true), org.assertj.core.groups.Tuple.tuple("S4", false));
    }
}
