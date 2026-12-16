package com.flight.util;

/**
 * Lightweight HTML escape utility for defense-in-depth XSS mitigation.
 * <p>
 * Converts characters with special meaning in HTML (&lt;, &gt;, &amp;, &quot;, &#39;)
 * into their corresponding HTML entities. Null and empty strings are returned
 * unchanged.
 */
public final class HtmlEscapeUtil {

    private static final int HTML_EXTRA_CAPACITY = 16;

    private HtmlEscapeUtil() {
        // utility class
    }

    /**
     * Escape HTML special characters in the input string.
     *
     * @param input raw input, may be null
     * @return escaped string, or null/empty if input was null/empty
     */
    public static String escapeHtml(String input) {
        if (input == null || input.isEmpty()) {
            return input;
        }

        StringBuilder sb = new StringBuilder(input.length() + HTML_EXTRA_CAPACITY);
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&#39;");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }
}
