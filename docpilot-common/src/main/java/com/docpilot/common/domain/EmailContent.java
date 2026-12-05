package com.docpilot.common.domain;

/**
 * Subject and body of an email. Generated text and legacy edits carry the subject as a leading
 * {@code Subject: ...} line; {@link #parse} splits it out so it is stored separately.
 */
public record EmailContent(String subject, String body) {

    private static final String SUBJECT_PREFIX = "Subject:";

    public static EmailContent parse(String text) {
        if (text == null) {
            return new EmailContent(null, "");
        }
        String subject = null;
        StringBuilder body = new StringBuilder();
        for (String line : text.lines().toList()) {
            if (subject == null && line.trim().startsWith(SUBJECT_PREFIX)) {
                subject = line.trim().substring(SUBJECT_PREFIX.length()).trim();
                continue;
            }
            body.append(line).append('\n');
        }
        return new EmailContent(subject == null || subject.isBlank() ? null : subject, body.toString().trim());
    }
}
