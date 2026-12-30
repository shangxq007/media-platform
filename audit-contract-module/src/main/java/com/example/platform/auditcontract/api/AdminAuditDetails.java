package com.example.platform.auditcontract.api;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** The publisher and its callers independently enforce the same detail-field policy. */
public final class AdminAuditDetails {
    private static final Set<String> SENSITIVE = Set.of(
            "authorization", "cookie", "token", "accesstoken", "refreshtoken",
            "apikey", "key", "secret", "password", "passwd", "signedurl",
            "virtualkey", "litellmkey", "bearer");

    private AdminAuditDetails() {}

    public static Map<String, String> sanitize(Map<String, String> details) {
        if (details == null) return null;
        Map<String, String> safe = new LinkedHashMap<>();
        details.forEach((field, value) -> {
            String key = field.toLowerCase(Locale.ROOT).replace("-", "").replace("_", "");
            safe.put(field, SENSITIVE.contains(key) ? "[REDACTED]" : value);
        });
        return safe;
    }
}
