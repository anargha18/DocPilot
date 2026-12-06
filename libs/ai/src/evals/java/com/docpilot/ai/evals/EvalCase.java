package com.docpilot.ai.evals;

import java.util.List;

/** One dataset entry ({@code evals/cases.json}). */
public record EvalCase(String id, String description, String document, String generator, Expect expect,
                       List<String> forbidCitationIds) {

    public record Expect(List<String> categories, List<String> facts, List<String> forbidden, String strategy) {
    }

    public List<String> forbidCitationIds() {
        return forbidCitationIds != null ? forbidCitationIds : List.of();
    }

    public String text() {
        if (document != null) {
            return document;
        }
        if ("large-report".equals(generator)) {
            return largeReport();
        }
        throw new IllegalArgumentException("Case " + id + " has neither a document nor a known generator");
    }

    /** About 7,000 tokens: one fact at the start, one at the end, filler without figures in between. */
    static String largeReport() {
        String[] numerals = {"I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X"};
        StringBuilder text = new StringBuilder("Annual Regional Operations Report 2026.\n");
        text.append("The programme starts on 3 February 2027 with the first regional rollout.\n\n");
        for (int chapter = 0; chapter < 38; chapter++) {
            String name = numerals[chapter % 10] + "-" + numerals[chapter / 10];
            text.append("Chapter ").append(name).append(". ");
            text.append("This chapter describes regional operations, staffing, logistics and training in detail. ".repeat(12));
            text.append("\n\n");
        }
        text.append("In conclusion, the board approved a total budget of 820,000 EUR for the rollout.\n");
        return text.toString();
    }
}
