package org.easyssf.transmitter.jdbc;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.ParseException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.SsfProfile;
import org.easyssf.core.jdbc.SsfJdbcDuplicateKeyException;
import org.easyssf.core.jdbc.SsfJdbcKeys;
import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.easyssf.core.stream.SsfStreamState;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.auth.SsfReceiverAccess;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;

import com.nimbusds.jose.util.JSONObjectUtils;

/**
 * What a transmitter knows of its receivers in a table, {@code EASYSSF_RECEIVER} by
 * default: receivers that are registered while the application runs are known to all its
 * instances and after a restart. A registration is kept as JSON and found by the name of
 * the receiver or by its client.
 *
 * <p>
 * A registration says what a receiver may have, not how it proves who it is: no
 * credential of a receiver is kept here.
 */
public class JdbcSsfReceiverRegistrationStore implements SsfReceiverRegistrationStore {

    private final SsfJdbcOperations jdbc;

    private final SsfTransmitterJdbcStatements sql;

    public JdbcSsfReceiverRegistrationStore(SsfJdbcOperations jdbc) {
        this(jdbc, SsfTransmitterJdbcStatements.of(jdbc));
    }

    /**
     * @param jdbc runs the SQL
     * @param dialect the SQL of the database
     * @param tablePrefix the prefix of the table names
     */
    public JdbcSsfReceiverRegistrationStore(SsfJdbcOperations jdbc, SsfJdbcDialect dialect, String tablePrefix) {
        this(jdbc, statements(dialect, tablePrefix));
    }

    /**
     * @param jdbc runs the SQL
     * @param statements the SQL, for an installation with statements of its own
     */
    public JdbcSsfReceiverRegistrationStore(SsfJdbcOperations jdbc, SsfTransmitterJdbcStatements statements) {
        SsfAssert.notNull(jdbc, "jdbc must not be null");
        SsfAssert.notNull(statements, "statements must not be null");
        this.jdbc = jdbc;
        this.sql = statements;
    }

    @Override
    public Optional<SsfReceiverRegistration> findByName(String issuer, String name) {
        if (issuer == null || name == null) {
            return Optional.empty();
        }
        return this.jdbc
            .query(this.sql.receiverSelectByName(), JdbcSsfReceiverRegistrationStore::registration,
                    SsfJdbcKeys.of(issuer), SsfJdbcKeys.of(name))
            .stream()
            .findFirst();
    }

    @Override
    public Optional<SsfReceiverRegistration> findByClientId(String issuer, String clientId) {
        if (issuer == null || clientId == null) {
            return Optional.empty();
        }
        return this.jdbc
            .query(this.sql.receiverSelectByClient(), JdbcSsfReceiverRegistrationStore::registration,
                    SsfJdbcKeys.of(issuer), SsfJdbcKeys.of(clientId))
            .stream()
            .findFirst();
    }

    @Override
    public List<SsfReceiverRegistration> findAll(String issuer) {
        if (issuer == null) {
            return List.of();
        }
        return this.jdbc.query(this.sql.receiverSelectAll(), JdbcSsfReceiverRegistrationStore::registration,
                SsfJdbcKeys.of(issuer));
    }

    @Override
    public void save(String issuer, SsfReceiverRegistration registration) {
        SsfAssert.hasText(issuer, "issuer must not be empty");
        SsfAssert.notNull(registration, "registration must not be null");
        String issuerKey = SsfJdbcKeys.of(issuer);
        String nameKey = SsfJdbcKeys.of(registration.name());
        String clientId = registration.clientId().orElse(null);
        String clientKey = (clientId != null) ? SsfJdbcKeys.of(clientId) : null;
        if (clientId != null) {
            // a client is one receiver of a transmitter; the unique key of the table
            // says so as well, for two nodes that register at the same time
            findByClientId(issuer, clientId).filter((other) -> !other.name().equals(registration.name()))
                .ifPresent((other) -> {
                    throw taken(clientId, other.name());
                });
        }
        String json = JSONObjectUtils.toJSONString(toJson(registration));
        try {
            if (this.jdbc.update(this.sql.receiverUpdate(), clientKey, json, issuerKey, nameKey) > 0) {
                return;
            }
            if (this.jdbc.update(this.sql.receiverInsert(), issuerKey, nameKey, issuer, registration.name(), clientKey,
                    json) == 0) {
                // another node registered the receiver meanwhile: this is the newer state
                this.jdbc.update(this.sql.receiverUpdate(), clientKey, json, issuerKey, nameKey);
            }
        }
        catch (SsfJdbcDuplicateKeyException ex) {
            if (clientId != null
                    && findByClientId(issuer, clientId).filter((other) -> !other.name().equals(registration.name()))
                        .isPresent()) {
                throw taken(clientId, findByClientId(issuer, clientId).orElseThrow().name());
            }
            // the receiver itself, registered by another node at the same moment
            this.jdbc.update(this.sql.receiverUpdate(), clientKey, json, issuerKey, nameKey);
        }
    }

    private static IllegalArgumentException taken(String clientId, String receiver) {
        return new IllegalArgumentException("The client " + clientId + " is the receiver " + receiver + " already");
    }

    @Override
    public boolean delete(String issuer, String name) {
        if (issuer == null || name == null) {
            return false;
        }
        return this.jdbc.update(this.sql.receiverDelete(), SsfJdbcKeys.of(issuer), SsfJdbcKeys.of(name)) > 0;
    }

    private static Map<String, Object> toJson(SsfReceiverRegistration registration) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("name", registration.name());
        registration.clientId().ifPresent((clientId) -> json.put("client_id", clientId));
        registration.description().ifPresent((description) -> json.put("description", description));
        json.put("audience", registration.audience());
        // a member that is missing means "whatever the transmitter offers"
        registration.events().ifPresent((events) -> json.put("events", events));
        registration.deliveryMethods()
            .ifPresent(
                    (methods) -> json.put("delivery_methods", methods.stream().map(SsfDeliveryMethod::name).toList()));
        json.put("access", registration.access().name());
        json.put("push_endpoint_patterns", registration.pushEndpointPatterns());
        json.put("profile", registration.profile().name());
        registration.minVerificationInterval()
            .ifPresent((interval) -> json.put("min_verification_interval", interval.toSeconds()));
        registration.verifyStreamAfterCreation()
            .ifPresent((verify) -> json.put("verify_stream_after_creation", verify));
        registration.inactivityTimeout().ifPresent((timeout) -> json.put("inactivity_timeout", timeout.toSeconds()));
        registration.defaultStreamStatus().ifPresent((status) -> json.put("default_stream_status", status.value()));
        registration.verificationRegardlessOfStatus()
            .ifPresent((regardless) -> json.put("verification_regardless_of_status", regardless));
        registration.tracePropagation().ifPresent((propagated) -> json.put("trace_propagation", propagated));
        json.put("attributes", registration.attributes());
        return json;
    }

    private static SsfReceiverRegistration registration(ResultSet row) throws SQLException {
        try {
            Map<String, Object> json = JSONObjectUtils.parse(row.getString("REGISTRATION"));
            SsfReceiverRegistration.Builder registration = SsfReceiverRegistration.builder((String) json.get("name"))
                .clientId((String) json.get("client_id"))
                .description((String) json.get("description"))
                .audience(strings(json.get("audience")))
                .access(SsfReceiverAccess.valueOf((String) json.get("access")))
                .pushEndpointPatterns(strings(json.get("push_endpoint_patterns")))
                .profile(SsfProfile.valueOf((String) json.get("profile")));
            if (json.get("min_verification_interval") instanceof Number seconds) {
                registration.minVerificationInterval(Duration.ofSeconds(seconds.longValue()));
            }
            if (json.get("verify_stream_after_creation") instanceof Boolean verify) {
                registration.verifyStreamAfterCreation(verify);
            }
            if (json.get("inactivity_timeout") instanceof Number seconds) {
                registration.inactivityTimeout(Duration.ofSeconds(seconds.longValue()));
            }
            if (json.get("default_stream_status") instanceof String status) {
                registration.defaultStreamStatus(SsfStreamState.from(status));
            }
            if (json.get("verification_regardless_of_status") instanceof Boolean regardless) {
                registration.verificationRegardlessOfStatus(regardless);
            }
            if (json.get("trace_propagation") instanceof Boolean propagated) {
                registration.tracePropagation(propagated);
            }
            if (json.get("events") != null) {
                registration.events(strings(json.get("events")));
            }
            if (json.get("delivery_methods") != null) {
                registration.deliveryMethods(
                        strings(json.get("delivery_methods")).stream().map(SsfDeliveryMethod::valueOf).toList());
            }
            if (json.get("attributes") instanceof Map<?, ?> attributes) {
                Map<String, Object> named = new LinkedHashMap<>();
                attributes.forEach((name, value) -> named.put(String.valueOf(name), value));
                registration.attributes(named);
            }
            return registration.build();
        }
        catch (ParseException | RuntimeException ex) {
            throw new SQLException("A receiver registration is not stored as it should be", ex);
        }
    }

    private static List<String> strings(Object value) {
        List<String> strings = new ArrayList<>();
        if (value instanceof List<?> values) {
            values.forEach((element) -> strings.add(String.valueOf(element)));
        }
        return strings;
    }

    private static SsfTransmitterJdbcStatements statements(SsfJdbcDialect dialect, String tablePrefix) {
        SsfAssert.notNull(dialect, "dialect must not be null");
        return dialect.statements(tablePrefix);
    }

}
