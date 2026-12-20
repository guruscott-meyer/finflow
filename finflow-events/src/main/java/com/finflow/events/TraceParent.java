package com.finflow.events;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The W3C "traceparent" text that identifies a point in a trace: version-traceId-spanId-flags.
 * It is saved next to each outbox row, so that when the row is sent to Kafka later, by a different
 * thread, the message still continues the trace of the request that created it.
 */
public record TraceParent(String traceId, String spanId, boolean sampled) {

    private static final Pattern PATTERN = Pattern.compile("^00-([0-9a-f]{32})-([0-9a-f]{16})-([0-9a-f]{2})$");

    /** Returns null if the ids are not valid (for example when there is no real span). */
    public static String format(String traceId, String spanId, boolean sampled) {
        if (traceId == null || spanId == null) {
            return null;
        }
        String trace = traceId.toLowerCase(Locale.ROOT);
        String span = spanId.toLowerCase(Locale.ROOT);
        if (!isValidId(trace, 32) || !isValidId(span, 16)) {
            return null;
        }
        return "00-" + trace + "-" + span + "-" + (sampled ? "01" : "00");
    }

    /** Returns null for null, blank or malformed input. */
    public static TraceParent parse(String value) {
        if (value == null) {
            return null;
        }
        Matcher m = PATTERN.matcher(value.trim());
        if (!m.matches() || !isValidId(m.group(1), 32) || !isValidId(m.group(2), 16)) {
            return null;
        }
        boolean sampled = (Integer.parseInt(m.group(3), 16) & 1) == 1;
        return new TraceParent(m.group(1), m.group(2), sampled);
    }

    private static boolean isValidId(String id, int length) {
        if (id.length() != length) {
            return false;
        }
        boolean allZero = true;
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!hex) {
                return false;
            }
            if (c != '0') {
                allZero = false;
            }
        }
        return !allZero;
    }
}
