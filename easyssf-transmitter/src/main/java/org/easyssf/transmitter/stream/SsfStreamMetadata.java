package org.easyssf.transmitter.stream;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfCollections;

/**
 * What a transmitter and its application note at a stream for themselves: when it was
 * created and changed, and attributes of the application's own. None of it is defined by
 * SSF and none of it is part of the configuration a receiver reads. Immutable.
 *
 * <p>
 * The times are kept to the second. A store keeps them as seconds since the epoch
 * ({@link Instant#getEpochSecond()}): databases differ in how many fractional digits a
 * timestamp keeps and in how they round, so a finer time would not come back as it was
 * stored.
 */
public final class SsfStreamMetadata {

    private final Instant createdAt;

    private final Instant updatedAt;

    private final Instant lastActivityAt;

    private final Map<String, String> attributes;

    private final long generation;

    private SsfStreamMetadata(Instant createdAt, Instant updatedAt, Instant lastActivityAt,
            Map<String, String> attributes, long generation) {
        SsfAssert.notNull(createdAt, "createdAt must not be null");
        this.createdAt = createdAt.truncatedTo(ChronoUnit.SECONDS);
        this.updatedAt = (updatedAt != null) ? updatedAt.truncatedTo(ChronoUnit.SECONDS) : this.createdAt;
        this.lastActivityAt = (lastActivityAt != null) ? lastActivityAt.truncatedTo(ChronoUnit.SECONDS)
                : this.createdAt;
        this.attributes = SsfCollections.copyOf((attributes != null) ? attributes : Map.of());
        SsfAssert.isTrue(generation >= 0, "generation must not be negative");
        this.generation = generation;
    }

    /**
     * The metadata of a stream that is created now.
     * @param createdAt when the stream was created; kept to the second
     */
    public static SsfStreamMetadata createdAt(Instant createdAt) {
        return new SsfStreamMetadata(createdAt, null, null, null, 0);
    }

    /**
     * The metadata of a stream as a store read it.
     * @param createdAt when the stream was created
     * @param updatedAt when it was changed last, {@code null} if it never was
     * @param attributes the attributes of the application, may be {@code null}
     */
    public static SsfStreamMetadata of(Instant createdAt, Instant updatedAt, Map<String, String> attributes) {
        return new SsfStreamMetadata(createdAt, updatedAt, null, attributes, 0);
    }

    /**
     * The metadata of a stream as a store read it.
     * @param createdAt when the stream was created
     * @param updatedAt when it was changed last, {@code null} if it never was
     * @param lastActivityAt when its receiver was seen last, {@code null} if that was
     * never noted
     * @param attributes the attributes of the application, may be {@code null}
     */
    public static SsfStreamMetadata of(Instant createdAt, Instant updatedAt, Instant lastActivityAt,
            Map<String, String> attributes) {
        return new SsfStreamMetadata(createdAt, updatedAt, lastActivityAt, attributes, 0);
    }

    /**
     * When the stream was created, to the second.
     */
    public Instant createdAt() {
        return this.createdAt;
    }

    /**
     * When the configuration or the status of the stream was changed last, to the second;
     * when it was created if it never was.
     */
    public Instant updatedAt() {
        return this.updatedAt;
    }

    /**
     * What the application notes at the stream for itself, by name: the client the
     * receiver authenticated as, who approved the stream, a reference into another
     * system. The transmitter keeps it and does not look at it.
     */
    public Map<String, String> attributes() {
        return this.attributes;
    }

    /**
     * @return the attribute of that name, {@code null} if there is none
     */
    public String attribute(String name) {
        return this.attributes.get(name);
    }

    /**
     * When the receiver of the stream was seen last, to the second: it polled, or it
     * called the stream management API for the stream. That is the activity an inactivity
     * timeout counts from (SSF 1.0, section 8.1.1, {@code inactivity_timeout}). A
     * transmitter without such a timeout does not note it; then, and for a stream whose
     * receiver was not seen yet, this is when the stream was created.
     */
    public Instant lastActivityAt() {
        return this.lastActivityAt;
    }

    /**
     * @param lastActivityAt when the receiver was seen; kept to the second
     * @return this metadata with that time of the last activity
     */
    public SsfStreamMetadata withLastActivityAt(Instant lastActivityAt) {
        SsfAssert.notNull(lastActivityAt, "lastActivityAt must not be null");
        return new SsfStreamMetadata(this.createdAt, this.updatedAt, lastActivityAt, this.attributes, this.generation);
    }

    /**
     * @param updatedAt when the stream was changed; kept to the second
     * @return this metadata with that time of the last change
     */
    public SsfStreamMetadata withUpdatedAt(Instant updatedAt) {
        SsfAssert.notNull(updatedAt, "updatedAt must not be null");
        return new SsfStreamMetadata(this.createdAt, updatedAt, this.lastActivityAt, this.attributes, this.generation);
    }

    /**
     * @param name the name of an attribute
     * @param value its value, {@code null} to remove it
     * @return this metadata with that attribute
     */
    public SsfStreamMetadata withAttribute(String name, String value) {
        SsfAssert.hasText(name, "name must not be empty");
        Map<String, String> attributes = new LinkedHashMap<>(this.attributes);
        if (value != null) {
            attributes.put(name, value);
        }
        else {
            attributes.remove(name);
        }
        return new SsfStreamMetadata(this.createdAt, this.updatedAt, this.lastActivityAt, attributes, this.generation);
    }

    /**
     * @param attributes the attributes of the application, in place of the ones there are
     * @return this metadata with those attributes
     */
    public SsfStreamMetadata withAttributes(Map<String, String> attributes) {
        return new SsfStreamMetadata(this.createdAt, this.updatedAt, this.lastActivityAt, attributes, this.generation);
    }

    /**
     * How often the stream was disabled. A disabled stream keeps nothing for later (SSF
     * 1.0, section 8.1.2): a SET is queued with the generation of the stream its
     * publisher read, and one of an earlier generation than the stream has is of before
     * the stream was last disabled and not delivered, whenever it turns up.
     */
    public long generation() {
        return this.generation;
    }

    /**
     * @param generation how often the stream was disabled
     * @return this metadata with that generation
     */
    public SsfStreamMetadata withGeneration(long generation) {
        return new SsfStreamMetadata(this.createdAt, this.updatedAt, this.lastActivityAt, this.attributes, generation);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof SsfStreamMetadata metadata && this.createdAt.equals(metadata.createdAt)
                && this.updatedAt.equals(metadata.updatedAt) && this.lastActivityAt.equals(metadata.lastActivityAt)
                && this.attributes.equals(metadata.attributes) && this.generation == metadata.generation;
    }

    @Override
    public int hashCode() {
        return Objects.hash(this.createdAt, this.updatedAt, this.attributes);
    }

    /**
     * With the names of the attributes only: their values are the application's.
     */
    @Override
    public String toString() {
        return "SsfStreamMetadata[createdAt=" + this.createdAt + ", updatedAt=" + this.updatedAt + ", attributes="
                + this.attributes.keySet() + "]";
    }

}
