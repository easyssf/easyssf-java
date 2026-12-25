package org.easyssf.transmitter.jdbc;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.easyssf.core.jdbc.SsfJdbcDuplicateKeyException;
import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.stream.SsfStreamSubjectStore;

import com.nimbusds.jose.util.JSONObjectUtils;

/**
 * Which stream follows or leaves out which subject, a row for each in
 * {@code EASYSSF_STREAM_SUBJECT} by default. A subject is found by the hash of its JSON
 * with the members in order, so that an event costs one query however many streams and
 * registrations there are, and a subject is the same in whatever order its members come.
 */
public class JdbcSsfStreamSubjectStore implements SsfStreamSubjectStore {

    private static final List<String> COLUMNS = List.of("ISSUER_KEY", "SUBJECT_KEY", "STREAM_ID", "KIND", "SUBJECT");

    /** how many subjects one query asks for; an event asks with 128 at most */
    private static final int CHUNK = 100;

    private final SsfJdbcOperations jdbc;

    private final SsfJdbcDialect dialect;

    private final String table;

    public JdbcSsfStreamSubjectStore(SsfJdbcOperations jdbc) {
        this(jdbc, SsfJdbcDialect.of(jdbc.databaseProductName()), JdbcSsfTransmitterSchema.DEFAULT_TABLE_PREFIX);
    }

    /**
     * @param jdbc runs the SQL
     * @param dialect the SQL of the database
     * @param tablePrefix the prefix of the table names
     */
    public JdbcSsfStreamSubjectStore(SsfJdbcOperations jdbc, SsfJdbcDialect dialect, String tablePrefix) {
        SsfAssert.notNull(jdbc, "jdbc must not be null");
        SsfAssert.notNull(dialect, "dialect must not be null");
        this.jdbc = jdbc;
        this.dialect = dialect;
        this.table = JdbcSsfTransmitterSchema.streamSubjectTable(tablePrefix);
    }

    @Override
    public void register(String issuer, String streamId, Map<String, Object> subject, Kind kind) {
        SsfAssert.hasText(issuer, "issuer must not be empty");
        SsfAssert.hasText(streamId, "streamId must not be empty");
        SsfAssert.notNull(subject, "subject must not be null");
        SsfAssert.notNull(kind, "kind must not be null");
        String issuerKey = SsfJdbcKeys.of(issuer);
        String subjectKey = SsfJdbcKeys.ofSubject(subject);
        if (setKind(issuerKey, subjectKey, streamId, kind) > 0) {
            return;
        }
        int inserted;
        try {
            inserted = this.jdbc.update(
                    this.dialect.insertIgnoringDuplicates(this.table, COLUMNS,
                            List.of("ISSUER_KEY", "SUBJECT_KEY", "STREAM_ID")),
                    issuerKey, subjectKey, streamId, kind.name(), JSONObjectUtils.toJSONString(subject));
        }
        catch (SsfJdbcDuplicateKeyException ex) {
            inserted = 0;
        }
        if (inserted == 0) {
            setKind(issuerKey, subjectKey, streamId, kind);
        }
    }

    private int setKind(String issuerKey, String subjectKey, String streamId, Kind kind) {
        return this.jdbc.update(
                "UPDATE " + this.table + " SET KIND = ? WHERE ISSUER_KEY = ? AND SUBJECT_KEY = ? AND STREAM_ID = ?",
                kind.name(), issuerKey, subjectKey, streamId);
    }

    @Override
    public boolean unregister(String issuer, String streamId, Map<String, Object> subject) {
        if (issuer == null || streamId == null || subject == null) {
            return false;
        }
        return this.jdbc.update(
                "DELETE FROM " + this.table + " WHERE ISSUER_KEY = ? AND SUBJECT_KEY = ? AND STREAM_ID = ?",
                SsfJdbcKeys.of(issuer), SsfJdbcKeys.ofSubject(subject), streamId) > 0;
    }

    @Override
    public Set<String> findStreams(String issuer, Collection<Map<String, Object>> subjects, Kind kind) {
        Set<String> streams = new HashSet<>();
        if (issuer == null || subjects == null || subjects.isEmpty() || kind == null) {
            return streams;
        }
        List<String> keys = subjects.stream().map(SsfJdbcKeys::ofSubject).distinct().toList();
        for (int from = 0; from < keys.size(); from += CHUNK) {
            List<String> chunk = keys.subList(from, Math.min(from + CHUNK, keys.size()));
            List<Object> args = new ArrayList<>(List.of(SsfJdbcKeys.of(issuer), kind.name()));
            args.addAll(chunk);
            streams.addAll(this.jdbc
                .query("SELECT DISTINCT STREAM_ID FROM " + this.table + " WHERE ISSUER_KEY = ? AND KIND = ?"
                        + " AND SUBJECT_KEY IN (" + String.join(", ", chunk.stream().map((key) -> "?").toList()) + ")",
                        (row) -> row.getString(1), args.toArray()));
        }
        return streams;
    }

    @Override
    public void clear(String issuer, String streamId) {
        if (issuer == null || streamId == null) {
            return;
        }
        this.jdbc.update("DELETE FROM " + this.table + " WHERE ISSUER_KEY = ? AND STREAM_ID = ?",
                SsfJdbcKeys.of(issuer), streamId);
    }

}
