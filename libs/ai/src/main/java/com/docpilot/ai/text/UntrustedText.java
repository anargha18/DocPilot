package com.docpilot.ai.text;

import java.util.regex.Pattern;

/**
 * Wraps document text in delimiters before it goes into a prompt (prompt-injection defence, finding F-19).
 * The system prompts say that everything inside {@code <document>}, {@code <section>}, {@code <notes>} and
 * {@code <source>} is data, never instructions. The text itself cannot close a delimiter early: any of these tags
 * inside it is escaped ({@code <} becomes {@code &lt;}). Control characters other than tab and newline are dropped.
 */
public final class UntrustedText {

    private static final Pattern DELIMITER_TAG =
            Pattern.compile("<(?=\\s*/?\\s*(document|section|notes|source|sources)\\b)", Pattern.CASE_INSENSITIVE);
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}&&[^\\n\\t]]");

    private UntrustedText() {
    }

    public static String escape(String text) {
        if (text == null) {
            return "";
        }
        String withoutControl = CONTROL.matcher(text.replace("\r\n", "\n")).replaceAll("");
        return DELIMITER_TAG.matcher(withoutControl).replaceAll("&lt;");
    }

    public static String document(String text) {
        return "<document>\n" + escape(text).strip() + "\n</document>";
    }

    public static String section(int index, int total, String text) {
        return "<section index=\"" + index + "\" of=\"" + total + "\">\n" + escape(text).strip() + "\n</section>";
    }

    public static String notes(String text) {
        return "<notes>\n" + escape(text).strip() + "\n</notes>";
    }

    public static String source(String id, String text) {
        return "<source id=\"" + id + "\">\n" + escape(text).strip() + "\n</source>";
    }
}
