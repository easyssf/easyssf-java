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
import org.easyssf.core.jdbc.SsfJdbcKeys;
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

    private final SsfJdbcOperations jdbc;

    private final SsfTransmitterJdbcStatements sql;

    public JdbcSsfStreamStore(SsfJdbcOperations jdbc) {
        this(jdbc, SsfTransmitterJdbcStatements.of(jdbc));
    }

    /**
     * @param jdbc runs the SQL
     * @param dialect the SQL of the database
     * @param tablePrefix the prefix of the table names
     */
    public JdbcSsfStreamStore(SsfJdbcOperations jdbc, SsfJdbcDialect dialect, String tablePrefix) {
        this(jdbc, statements(dialect, tablePrefix));
    }

    /**
     * @param jdbc runs the SQL
     * @param statements the SQL, for an installation with statements of its own
     */
    public JdbcSsfStreamStore(SsfJdbcOperations jdbc, SsfTransmitterJdbcStatements statements) {
        SsfAssert.notNull(jdbc, "jdbc must not be null");
        SsfAssert.notNull(statements, "statements must not be null");
        this.jdbc = jdbc;
        this.sql = statements;
    }

    @Override
    public Optional<SsfEventStream> find(String issuer, String streamId) {
        if (issuer == null || streamId == null) {
            return Optional.empty();
        }
        List<SsfEventStream> streams = this.jdbc.query(this.sql.streamSelect(), JdbcSsfStreamStore::stream,
                SsfJdbcKeys.of(issuer), streamId);
        // the collation of the column may take another spelling for the same identifier
        return streams.stream().filter((stream) -> stream.streamId().equals(streamId)).findFirst();
    }

    @Override
    public List<SsfEventStream> findByReceiver(String issuer, String receiver) {
        if (issuer == null || receiver == null) {
            return List.of();
        }
        return this.jdbc.query(this.sql.streamSelectByReceiver(), JdbcSsfStreamStore::stream, SsfJdbcKeys.of(issuer),
                SsfJdbcKeys.of(receiver));
    }

    @Override
    public List<SsfEventStream> findAll(String issuer) {
        if (issuer == null) {
            return List.of();
        }
        return this.jdbc.query(this.sql.streamSelectAll(), JdbcSsfStreamStore::stream, SsfJdbcKeys.of(issuer));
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
            inserted = this.jdbc.update(this.sql.streamInsert(), SsfJdbcKeys.of(stream.issuer()), stream.streamId(),
                    stream.issuer(), SsfJdbcKeys.of(stream.receiver()), stream.receiver(), status(stream),
                    reason(stream), JSONObjectUtils.toJSONString(stream.configuration().claims()),
                    JSONObjectUtils.toJSONString(stream.request().claims()), attributes(stream),
                    seconds(stream.metadata().createdAt()), seconds(stream.metadata().updatedAt()),
                    seconds(stream.metadata().lastActivityAt()), stream.metadata().generation());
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
        return this.jdbc.update(this.sql.streamUpdate(), SsfJdbcKeys.of(stream.receiver()), stream.receiver(),
                status(stream), reason(stream), JSONObjectUtils.toJSONString(stream.configuration().claims()),
                JSONObjectUtils.toJSONString(stream.request().claims()), attributes(stream),
                seconds(stream.metadata().createdAt()), seconds(stream.metadata().updatedAt()),
                stream.metadata().generation(), SsfJdbcKeys.of(stream.issuer()), stream.streamId());
    }

    /**
     * One value of the row and nothing else: {@link #save(SsfEventStream)} of a stream
     * that exists leaves it alone, so that a change of a stream and its receiver being
     * seen at the same moment do not undo each other.
     */
    @Override
    public void touch(String issuer, String streamId, Instant at) {
        if (issuer == null || streamId == null || at == null) {
            return;
        }
        this.jdbc.update(this.sql.streamTouch(), seconds(at), SsfJdbcKeys.of(issuer), streamId);
    }

    @Override
    public boolean delete(String issuer, String streamId) {
        if (issuer == null || streamId == null) {
            return false;
        }
        return this.jdbc.update(this.sql.streamDelete(), SsfJdbcKeys.of(issuer), streamId) > 0;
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
                // a stream of before the column was there has none: the first
                .metadata(SsfStreamMetadata
                    .of(instant(row, "CREATED_AT"), instant(row, "UPDATED_AT"), instant(row, "LAST_ACTIVITY_AT"),
                            attributes)
                    .withGeneration(row.getLong("GENERATION")));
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

    private static SsfTransmitterJdbcStatements statements(SsfJdbcDialect dialect, String tablePrefix) {
        SsfAssert.notNull(dialect, "dialect must not be null");
        return dialect.statements(tablePrefix);
    }

}
