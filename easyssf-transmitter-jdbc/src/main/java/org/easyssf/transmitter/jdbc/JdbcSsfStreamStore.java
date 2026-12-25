package org.easyssf.transmitter.jdbc;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.ParseException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.easyssf.core.jdbc.SsfJdbcDuplicateKeyException;
import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.stream.SsfStreamStatus;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.stream.SsfEventStream;
import org.easyssf.transmitter.stream.SsfStreamMetadata;
import org.easyssf.transmitter.stream.SsfStreamStore;

import com.nimbusds.jose.util.JSONObjectUtils;

/**
 * The streams in a table, {@code EASYSSF_STREAM} by default. The configuration of a
 * stream and what its receiver asked for are kept as the JSON the stream management API
 * speaks (SSF 1.0, section 8.1.1), the status, the receiver and the times in columns of
 * their own.
 *
 * <p>
 * What the receiver asked for includes the {@code authorization_header} the transmitter
 * sends with its pushes (SSF 1.0, section 6.1.1): the table holds credentials of the
 * receivers and is to be protected like one.
 */
public class JdbcSsfStreamStore implements SsfStreamStore {

    private static final List<String> COLUMNS = List.of("ISSUER_KEY", "STREAM_ID", "ISSUER", "RECEIVER_KEY", "RECEIVER",
            "STATUS", "STATUS_REASON", "CONFIGURATION", "REQUEST", "ATTRIBUTES", "CREATED_AT", "UPDATED_AT");

    private static final String SELECT = "SELECT STREAM_ID, RECEIVER, STATUS, STATUS_REASON, CONFIGURATION, REQUEST,"
            + " ATTRIBUTES, CREATED_AT, UPDATED_AT FROM ";

    private final SsfJdbcOperations jdbc;

    private final SsfJdbcDialect dialect;

    private final String table;

    public JdbcSsfStreamStore(SsfJdbcOperations jdbc) {
        this(jdbc, SsfJdbcDialect.of(jdbc.databaseProductName()), JdbcSsfTransmitterSchema.DEFAULT_TABLE_PREFIX);
    }

    /**
     * @param jdbc runs the SQL
     * @param dialect the SQL of the database
     * @param tablePrefix the prefix of the table names
     */
    public JdbcSsfStreamStore(SsfJdbcOperations jdbc, SsfJdbcDialect dialect, String tablePrefix) {
        SsfAssert.notNull(jdbc, "jdbc must not be null");
        SsfAssert.notNull(dialect, "dialect must not be null");
        this.jdbc = jdbc;
        this.dialect = dialect;
        this.table = JdbcSsfTransmitterSchema.streamTable(tablePrefix);
    }

    @Override
    public Optional<SsfEventStream> find(String issuer, String streamId) {
        if (issuer == null || streamId == null) {
            return Optional.empty();
        }
        List<SsfEventStream> streams = this.jdbc.query(SELECT + this.table + " WHERE ISSUER_KEY = ? AND STREAM_ID = ?",
                JdbcSsfStreamStore::stream, SsfJdbcKeys.of(issuer), streamId);
        // the collation of the column may take another spelling for the same identifier
        return streams.stream().filter((stream) -> stream.streamId().equals(streamId)).findFirst();
    }

    @Override
    public List<SsfEventStream> findByReceiver(String issuer, String receiver) {
        if (issuer == null || receiver == null) {
            return List.of();
        }
        return this.jdbc.query(
                SELECT + this.table + " WHERE ISSUER_KEY = ? AND RECEIVER_KEY = ? ORDER BY CREATED_AT, STREAM_ID",
                JdbcSsfStreamStore::stream, SsfJdbcKeys.of(issuer), SsfJdbcKeys.of(receiver));
    }

    @Override
    public List<SsfEventStream> findAll(String issuer) {
        if (issuer == null) {
            return List.of();
        }
        return this.jdbc.query(SELECT + this.table + " WHERE ISSUER_KEY = ? ORDER BY CREATED_AT, STREAM_ID",
                JdbcSsfStreamStore::stream, SsfJdbcKeys.of(issuer));
    }

    @Override
    public void save(SsfEventStream stream) {
        SsfAssert.notNull(stream, "stream must not be null");
        SsfAssert.hasText(stream.issuer(), "the stream must have an issuer");
        if (update(stream) == 1) {
            return;
        }
        int inserted;
        try {
            inserted = this.jdbc.update(
                    this.dialect.insertIgnoringDuplicates(this.table, COLUMNS, List.of("ISSUER_KEY", "STREAM_ID")),
                    SsfJdbcKeys.of(stream.issuer()), stream.streamId(), stream.issuer(),
                    SsfJdbcKeys.of(stream.receiver()), stream.receiver(), status(stream), reason(stream),
                    JSONObjectUtils.toJSONString(stream.configuration().claims()),
                    JSONObjectUtils.toJSONString(stream.request().claims()), attributes(stream),
                    seconds(stream.metadata().createdAt()), seconds(stream.metadata().updatedAt()));
        }
        catch (SsfJdbcDuplicateKeyException ex) {
            inserted = 0;
        }
        if (inserted == 0) {
            // another node stored the stream meanwhile: this is the newer state
            update(stream);
        }
    }

    private int update(SsfEventStream stream) {
        return this.jdbc.update(
                "UPDATE " + this.table + " SET RECEIVER_KEY = ?, RECEIVER = ?, STATUS = ?, STATUS_REASON = ?,"
                        + " CONFIGURATION = ?, REQUEST = ?, ATTRIBUTES = ?, CREATED_AT = ?, UPDATED_AT = ?"
                        + " WHERE ISSUER_KEY = ? AND STREAM_ID = ?",
                SsfJdbcKeys.of(stream.receiver()), stream.receiver(), status(stream), reason(stream),
                JSONObjectUtils.toJSONString(stream.configuration().claims()),
                JSONObjectUtils.toJSONString(stream.request().claims()), attributes(stream),
                seconds(stream.metadata().createdAt()), seconds(stream.metadata().updatedAt()),
                SsfJdbcKeys.of(stream.issuer()), stream.streamId());
    }

    @Override
    public boolean delete(String issuer, String streamId) {
        if (issuer == null || streamId == null) {
            return false;
        }
        return this.jdbc.update("DELETE FROM " + this.table + " WHERE ISSUER_KEY = ? AND STREAM_ID = ?",
                SsfJdbcKeys.of(issuer), streamId) > 0;
    }

    private static String status(SsfEventStream stream) {
        return (stream.status() != null) ? stream.status().status() : null;
    }

    private static String reason(SsfEventStream stream) {
        return (stream.status() != null) ? stream.status().reason() : null;
    }

    private static String attributes(SsfEventStream stream) {
        Map<String, String> attributes = stream.metadata().attributes();
        return attributes.isEmpty() ? null
                : JSONObjectUtils.toJSONString(new LinkedHashMap<String, Object>(attributes));
    }

    /**
     * The times of a stream are kept to the second, as databases differ in what they keep
     * beyond it.
     */
    private static Long seconds(Instant instant) {
        return (instant != null) ? instant.getEpochSecond() : null;
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        long seconds = row.getLong(column);
        return row.wasNull() ? null : Instant.ofEpochSecond(seconds);
    }

    private static SsfEventStream stream(ResultSet row) throws SQLException {
        String streamId = row.getString("STREAM_ID");
        try {
            Map<String, String> attributes = new LinkedHashMap<>();
            String stored = row.getString("ATTRIBUTES");
            if (stored != null) {
                JSONObjectUtils.parse(stored).forEach((name, value) -> attributes.put(name, String.valueOf(value)));
            }
            SsfEventStream.Builder stream = SsfEventStream.builder(row.getString("RECEIVER"))
                .configuration(SsfStreamConfiguration.from(JSONObjectUtils.parse(row.getString("CONFIGURATION"))))
                .request(SsfStreamRequest.from(JSONObjectUtils.parse(row.getString("REQUEST"))))
                .metadata(SsfStreamMetadata.of(instant(row, "CREATED_AT"), instant(row, "UPDATED_AT"), attributes));
            String status = row.getString("STATUS");
            if (status != null) {
                stream.status(new SsfStreamStatus(streamId, status, row.getString("STATUS_REASON")));
            }
            return stream.build();
        }
        catch (ParseException ex) {
            throw new SQLException("Stream " + streamId + " is not stored as JSON", ex);
        }
    }

}
