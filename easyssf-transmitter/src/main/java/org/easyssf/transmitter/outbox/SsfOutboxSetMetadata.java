package org.easyssf.transmitter.outbox;

import java.text.ParseException;
import java.util.LinkedHashMap;
import java.util.Map;

import com.nimbusds.jose.util.JSONObjectUtils;

/**
 * What the delivery of SETs keeps with a SET in the outbox, in the metadata of its entry
 * ({@link SsfOutboxEntry#metadata()}), and reads back when the SET is pushed or handed
 * out to a poll, whichever of the two it is: a JSON object with what the tracer wants
 * kept under {@code trace}, and the generation of the stream the SET was queued for under
 * {@code generation}.
 */
public final class SsfOutboxSetMetadata {

    /** the member that holds what the tracer wants kept */
    private static final String TRACE = "trace";

    /** the member that holds the generation of the stream */
    private static final String GENERATION = "generation";

    private SsfOutboxSetMetadata() {
    }

    /**
     * @param carried what the tracer handed over when the SET was queued, may be
     * {@code null}
     * @param generation the generation of the stream as the publisher read it, how often
     * it was disabled; the first, zero, is not written
     * @return the metadata of the entry, {@code null} if there is nothing to keep
     */
    public static String of(Map<String, String> carried, long generation) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        if (generation > 0) {
            metadata.put(GENERATION, generation);
        }
        if (carried != null && !carried.isEmpty()) {
            metadata.put(TRACE, new LinkedHashMap<String, Object>(carried));
        }
        return metadata.isEmpty() ? null : JSONObjectUtils.toJSONString(metadata);
    }

    /**
     * What the tracer wanted kept; empty for an entry that has none, or that was queued
     * by something that notes other things with it.
     */
    public static Map<String, String> carried(String metadata) {
        Map<String, String> carried = new LinkedHashMap<>();
        if (parse(metadata).get(TRACE) instanceof Map<?, ?> trace) {
            trace.forEach((name, value) -> {
                if (name instanceof String && value instanceof String) {
                    carried.put((String) name, (String) value);
                }
            });
        }
        return carried;
    }

    /**
     * The generation of the stream a SET was queued for; the first, zero, for an entry
     * that says nothing of it.
     */
    public static long generation(String metadata) {
        return (parse(metadata).get(GENERATION) instanceof Number generation) ? generation.longValue() : 0;
    }

    /**
     * Whether a SET was queued for its stream as it was before it was last disabled: by a
     * publisher that had read the stream before and queued the SET after. A disabled
     * stream keeps nothing for later (SSF 1.0, section 8.1.2), so such a SET is not
     * delivered, pushed or polled, also not once the stream is enabled again. The events
     * that go out whatever the status of a stream is are exempt, which the caller sees
     * to.
     * @param entry the entry of the SET
     * @param streamGeneration the generation of the stream as it is now
     */
    public static boolean isOfAnEarlierGeneration(SsfOutboxEntry entry, long streamGeneration) {
        return streamGeneration > 0 && generation(entry.metadata()) < streamGeneration;
    }

    private static Map<String, Object> parse(String metadata) {
        if (metadata == null || metadata.isBlank()) {
            return Map.of();
        }
        try {
            return JSONObjectUtils.parse(metadata);
        }
        catch (ParseException ex) {
            return Map.of();
        }
    }

}
