package com.example.platform.creative;

import java.util.regex.Pattern;

/** Shared by the records and their OpenAPI schemas. Keep identifiers and drafts verbatim. */
public final class RevisionText {
    private RevisionText() {}
    public static final int NAME_LIMIT = 80;
    public static final int TEXT_LIMIT = 4000;
    // Character.isWhitespace in portable JSON Schema syntax, including the C0 separators.
    public static final String NONBLANK = "[^\\u0009-\\u000d\\u001c-\\u0020\\u1680\\u2000-\\u2006"
            + "\\u2008-\\u200a\\u2028\\u2029\\u205f\\u3000]";
    private static final Pattern CONTENT = Pattern.compile(NONBLANK);

    static boolean present(String value) {
        return value != null && CONTENT.matcher(value).find();
    }

    static boolean valid(String value, int limit) {
        return present(value) && value.codePointCount(0, value.length()) <= limit;
    }
}
