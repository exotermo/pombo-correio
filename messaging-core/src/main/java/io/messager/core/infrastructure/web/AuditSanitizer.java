package io.messager.core.infrastructure.web;

import java.util.regex.Pattern;

/** Last line of defence so a careless call site cannot persist secrets in audit text. */
public final class AuditSanitizer {
    private static final Pattern BEARER = Pattern.compile("(?i)bearer\\s+[A-Za-z0-9._~+/=-]+");
    private static final Pattern JWT = Pattern.compile("eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}");
    private static final Pattern KEY_VALUE = Pattern.compile("(?i)(secret|password|passwd|token|api[_-]?key|authorization)(\"?\\s*[:=]\\s*\"?)[^\\s\",;&}]+");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}&&[^\\n\\t]]");

    private AuditSanitizer() { }

    public static String sanitize(String text, int maxLength) {
        if (text == null) return null;
        String out = JWT.matcher(text).replaceAll("[redacted]");
        out = BEARER.matcher(out).replaceAll("Bearer [redacted]");
        out = KEY_VALUE.matcher(out).replaceAll("$1$2[redacted]");
        out = CONTROL.matcher(out).replaceAll(" ");
        return out.length() <= maxLength ? out : out.substring(0, maxLength);
    }
}
