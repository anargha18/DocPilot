package com.docpilot.ai.text;

import java.text.BreakIterator;
import java.util.Locale;

/**
 * Fits a social post into the platform limit without splitting a user-perceived character (emoji with modifiers,
 * flags, combining accents: finding F-19). Cuts at a word boundary where possible and ends with an ellipsis.
 * The limit is counted in UTF-16 units, like {@code Communication.SOCIAL_MAX_CHARS} and the web app.
 */
public final class SocialText {

    private static final String ELLIPSIS = "…";

    private SocialText() {
    }

    public static boolean fits(String text, int maxChars) {
        return text.length() <= maxChars;
    }

    public static String fit(String text, int maxChars) {
        String trimmed = text == null ? "" : text.strip();
        if (fits(trimmed, maxChars)) {
            return trimmed;
        }
        int limit = maxChars - ELLIPSIS.length();
        BreakIterator graphemes = BreakIterator.getCharacterInstance(Locale.ROOT);
        graphemes.setText(trimmed);
        int end = graphemes.isBoundary(limit) ? limit : graphemes.preceding(limit);
        int space = lastWhitespace(trimmed, end);
        if (space > limit * 6 / 10) {
            end = space;
        }
        return trimmed.substring(0, Math.max(0, end)).stripTrailing() + ELLIPSIS;
    }

    private static int lastWhitespace(String text, int end) {
        for (int i = end; i > 0; i--) {
            if (Character.isWhitespace(text.charAt(i - 1))) {
                return i - 1;
            }
        }
        return -1;
    }
}
