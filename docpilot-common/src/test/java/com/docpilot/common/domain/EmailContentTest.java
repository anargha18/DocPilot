package com.docpilot.common.domain;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class EmailContentTest {

    @Test
    void splitsLeadingSubjectLine() {
        EmailContent content = EmailContent.parse("Subject: Quarterly results  \n\nHello team,\nNumbers are up.");
        assertThat(content.subject()).isEqualTo("Quarterly results");
        assertThat(content.body()).isEqualTo("Hello team,\nNumbers are up.");
    }

    @Test
    void textWithoutSubjectIsAllBody() {
        EmailContent content = EmailContent.parse("Hello team");
        assertThat(content.subject()).isNull();
        assertThat(content.body()).isEqualTo("Hello team");
    }

    @Test
    void onlyTheFirstSubjectLineIsTheSubject() {
        EmailContent content = EmailContent.parse("Subject: A\nBody\nSubject: B");
        assertThat(content.subject()).isEqualTo("A");
        assertThat(content.body()).isEqualTo("Body\nSubject: B");
    }

    @Test
    void nullIsEmpty() {
        assertThat(EmailContent.parse(null)).isEqualTo(new EmailContent(null, ""));
    }
}
