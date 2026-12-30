package org.easyssf.receiver.spring.boot;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.event.SsfSubject;
import org.easyssf.core.http.SsfHttpResponse;
import org.easyssf.core.jdbc.SsfJdbcDatabase;
import org.easyssf.receiver.event.SsfEventActionHandler;
import org.easyssf.receiver.jdbc.JdbcSsfPollAckStore;
import org.easyssf.receiver.session.SsfSubjectClaimsMatcher;
import org.easyssf.receiver.transmitter.SsfTransmitter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.DeprecatedConfigurationProperty;
import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;
import org.springframework.util.unit.DataSize;

/**
 * Configuration properties for the OpenID Shared Signals Framework (SSF) receiver.
 *
 * <p>
 * The settings of a transmitter ({@link SsfTransmitterProperties}) at
 * {@code easyssf.receiver.*} configure the {@link SsfTransmitter#DEFAULT_NAME default}
 * transmitter; {@link #getTransmitters() easyssf.receiver.transmitters.&lt;name&gt;.*}
 * adds further ones, each complete on its own. Everything else is shared by all
 * transmitters.
 */
@ConfigurationProperties("easyssf.receiver")
public class SsfReceiverProperties extends SsfTransmitterProperties {

    /**
     * Whether the SSF receiver is enabled.
     */
    private boolean enabled = true;

    /**
     * Aliases for event type URIs, as 'easyssf.event-aliases', which is for the receiver
     * and the transmitter of an application alike.
     */
    private final Map<String, String> eventAliases = new LinkedHashMap<>();

    /**
     * The members of a complex subject the application interprets. A SET with a member a
     * transmitter declared critical (critical_subject_members) that is not listed here is
     * rejected. Defaults to the members SsfSubject gives access to: user, session,
     * device, application, tenant, org_unit, group.
     */
    private List<String> understoodSubjectMembers = new ArrayList<>(SsfSubject.MEMBERS);

    /**
     * Further transmitters by name, each with the settings of a transmitter. The settings
     * at easyssf.receiver.* configure the transmitter named 'default'.
     */
    private final Map<String, SsfTransmitterProperties> transmitters = new LinkedHashMap<>();

    private final Http http = new Http();

    private final Metrics metrics = new Metrics();

    private final Jdbc jdbc = new Jdbc();

    private final Push push = new Push();

    private final Dedup dedup = new Dedup();

    private final ResourceServer resourceServer = new ResourceServer();

    private final OidcClient oidcClient = new OidcClient();

    /**
     * What an event does, by event type (alias, or URI in brackets). To the local
     * sessions of an application that logs users in ('oidc-client'): 'terminate-session'
     * ends the session the event names, or all sessions of the user if it names none;
     * 'logout-user' ends all sessions of the user; 'require-authentication' makes the
     * user log in again and keeps the session; 'log' logs the event and its subject and
     * changes nothing. In any application: 'ignore' does nothing, which also takes a
     * default away, and any other name is that of a SsfEventAction bean of the
     * application. Entries add to the defaults.
     */
    private Map<String, String> eventActions = new LinkedHashMap<>(defaultEventActions());

    public boolean isEnabled() {
        return this.enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    @Deprecated(since = "0.10.0", forRemoval = true)
    @DeprecatedConfigurationProperty(replacement = "easyssf.event-aliases", since = "0.10.0")
    public Map<String, String> getEventAliases() {
        return this.eventAliases;
    }

    public List<String> getUnderstoodSubjectMembers() {
        return this.understoodSubjectMembers;
    }

    public void setUnderstoodSubjectMembers(List<String> understoodSubjectMembers) {
        this.understoodSubjectMembers = understoodSubjectMembers;
    }

    public Map<String, SsfTransmitterProperties> getTransmitters() {
        return this.transmitters;
    }

    /**
     * The transmitters that are configured, by name: the default one if its issuer is
     * set, and the named ones.
     * @throws IllegalStateException if a named transmitter is called 'default' while the
     * default transmitter is configured as well
     */
    public Map<String, SsfTransmitterProperties> getConfiguredTransmitters() {
        Map<String, SsfTransmitterProperties> configured = new LinkedHashMap<>();
        boolean hasDefault = getTransmitterIssuer() != null && !getTransmitterIssuer().isBlank();
        if (hasDefault) {
            configured.put(SsfTransmitter.DEFAULT_NAME, this);
        }
        this.transmitters.forEach((name, transmitter) -> {
            if (name == null || name.isBlank()) {
                throw new IllegalStateException("A transmitter under easyssf.receiver.transmitters needs a name");
            }
            if (SsfTransmitter.DEFAULT_NAME.equals(name) && hasDefault) {
                throw new IllegalStateException("The transmitter named '" + SsfTransmitter.DEFAULT_NAME
                        + "' is the one configured at easyssf.receiver.*, it cannot be configured under "
                        + "easyssf.receiver.transmitters as well");
            }
            configured.put(name, transmitter);
        });
        return configured;
    }

    public Http getHttp() {
        return this.http;
    }

    public Metrics getMetrics() {
        return this.metrics;
    }

    public Jdbc getJdbc() {
        return this.jdbc;
    }

    @Override
    public Push getPush() {
        return this.push;
    }

    public Dedup getDedup() {
        return this.dedup;
    }

    public ResourceServer getResourceServer() {
        return this.resourceServer;
    }

    public OidcClient getOidcClient() {
        return this.oidcClient;
    }

    public Map<String, String> getEventActions() {
        return this.eventActions;
    }

    public void setEventActions(Map<String, String> eventActions) {
        this.eventActions = eventActions;
    }

    /**
     * What every event type does, by its URI: the entries of 'event-actions' with the
     * names of their actions in lower case, and in place of the events of
     * 'terminate-session' and 'logout-user' those of the lists of 'oidc-client' that were
     * there before, where one of them is set. An alias is found whatever its case is, as
     * an environment variable does not keep it
     * ({@code EASYSSF_RECEIVER_EVENTACTIONS_CAEPSESSIONREVOKED}); such an entry goes
     * before one that writes the alias as it is, a default for instance.
     * @return the name of the action of each event type URI; no entry for 'ignore'
     * @throws InvalidConfigurationPropertyValueException if a key of 'event-actions' is
     * no event type, neither a URI nor an alias
     */
    public Map<String, String> resolvedEventActions() {
        // by URI: an alias and its URI are one event type, and the entry that was
        // bound last says what it does
        Map<String, String> resolved;
        try {
            resolved = SsfEventActionHandler.resolveActionNames(this.eventActions);
        }
        catch (SsfEventActionHandler.UnknownEventTypeException ex) {
            throw new InvalidConfigurationPropertyValueException("easyssf.receiver.event-actions." + ex.eventType(),
                    ex.action(), ex.getMessage());
        }
        List<String> userEventTypes = this.oidcClient.userEventTypes;
        if (userEventTypes != null) {
            resolved.values().removeIf(OidcClient.SessionAction.LOGOUT_USER.actionName()::equals);
            userEventTypes.forEach((eventType) -> resolved.put(SsfEventTypes.resolve(eventType),
                    OidcClient.SessionAction.LOGOUT_USER.actionName()));
        }
        List<String> sessionEventTypes = this.oidcClient.sessionEventTypes;
        if (sessionEventTypes != null) {
            resolved.values().removeIf(OidcClient.SessionAction.TERMINATE_SESSION.actionName()::equals);
            // an event type of both lists did both until 0.9.0, which ended all
            // sessions of the user: the list of sessions does not take that away
            // from an event that logs the user out, by a list or by its default
            sessionEventTypes.forEach((eventType) -> resolved.merge(SsfEventTypes.resolve(eventType),
                    OidcClient.SessionAction.TERMINATE_SESSION.actionName(),
                    (mapped, session) -> OidcClient.SessionAction.LOGOUT_USER.actionName().equals(mapped) ? mapped
                            : session));
        }
        resolved.values().removeIf(OidcClient.SessionAction.IGNORE.actionName()::equals);
        return resolved;
    }

    /**
     * The entries of {@link #resolvedEventActions()} that are not what the defaults say:
     * what the configuration names for itself. An entry that says what a default says is
     * not told from the default.
     * @return the name of the action of each such event type URI
     */
    public Map<String, String> configuredEventActions() {
        Map<String, String> configured = new LinkedHashMap<>(resolvedEventActions());
        defaultEventActions()
            .forEach((eventType, action) -> configured.remove(SsfEventTypes.resolve(eventType), action));
        return configured;
    }

    private static Map<String, String> defaultEventActions() {
        Map<String, String> actions = new LinkedHashMap<>();
        actions.put("CaepSessionRevoked", OidcClient.SessionAction.TERMINATE_SESSION.actionName());
        actions.put("CaepCredentialChange", OidcClient.SessionAction.LOGOUT_USER.actionName());
        return actions;
    }

    /**
     * Outbound HTTP calls to the transmitter.
     */
    public static class Http {

        /**
         * The timeout that applies when none is configured.
         */
        public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(5);

        /**
         * Whether the transmitter is called with the RestClient of the application, if it
         * has a RestClient.Builder. Otherwise the HTTP client of the JDK is used.
         */
        private boolean useRestClient = true;

        /**
         * Connect timeout for calls to the transmitter. When not set, the timeout of the
         * HTTP clients of the application (spring.http.clients.connect-timeout) applies
         * to the RestClient, and 5 seconds otherwise.
         */
        private Duration connectTimeout;

        /**
         * Read timeout for calls to the transmitter. When not set, the timeout of the
         * HTTP clients of the application (spring.http.clients.read-timeout) applies to
         * the RestClient, and 5 seconds otherwise.
         */
        private Duration readTimeout;

        /**
         * User-Agent header for calls to the transmitter. The default of the JDK HTTP
         * client ('Java-http-client/<version>') is sent when not set.
         */
        private String userAgent;

        /**
         * The largest response body accepted from the transmitter; a larger response
         * fails the call. Metadata, JWK Sets, stream configurations and poll responses
         * stay far below the default of 4MB.
         */
        private DataSize maxResponseSize = DataSize.ofBytes(SsfHttpResponse.DEFAULT_MAX_BODY_SIZE);

        private final Ssl ssl = new Ssl();

        public boolean isUseRestClient() {
            return this.useRestClient;
        }

        public void setUseRestClient(boolean useRestClient) {
            this.useRestClient = useRestClient;
        }

        public Duration getConnectTimeout() {
            return this.connectTimeout;
        }

        public void setConnectTimeout(Duration connectTimeout) {
            this.connectTimeout = connectTimeout;
        }

        public Duration getReadTimeout() {
            return this.readTimeout;
        }

        public void setReadTimeout(Duration readTimeout) {
            this.readTimeout = readTimeout;
        }

        public String getUserAgent() {
            return this.userAgent;
        }

        public void setUserAgent(String userAgent) {
            this.userAgent = userAgent;
        }

        public DataSize getMaxResponseSize() {
            return this.maxResponseSize;
        }

        public void setMaxResponseSize(DataSize maxResponseSize) {
            this.maxResponseSize = maxResponseSize;
        }

        public Ssl getSsl() {
            return this.ssl;
        }

        /**
         * TLS for calls to the transmitter and to the token endpoint.
         */
        public static class Ssl {

            /**
             * Name of the SSL bundle (spring.ssl.bundle.*) for calls to the transmitter
             * and to the token endpoint: its trust material and, for mutual TLS, the
             * client certificate of this receiver. When not set, the RestClient uses the
             * bundle of the HTTP clients of the application
             * (spring.http.clients.ssl.bundle), and the JDK HTTP client the default of
             * the JDK.
             */
            private String bundle;

            public String getBundle() {
                return this.bundle;
            }

            public void setBundle(String bundle) {
                this.bundle = bundle;
            }

        }

    }

    public static class Metrics {

        /**
         * Whether received SETs and polls are recorded with Micrometer, if the
         * application has a MeterRegistry.
         */
        private boolean enabled = true;

        public boolean isEnabled() {
            return this.enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

    }

    /**
     * Stores that keep the state of the receiver in the database of the application.
     */
    public static class Jdbc {

        /**
         * Whether processed SETs and revocations are kept in the database if the
         * application has a JdbcTemplate. Otherwise they are kept in memory.
         */
        private boolean enabled = true;

        /**
         * When to create the tables if they do not exist: 'embedded' for embedded
         * databases only, 'always' or 'never'.
         */
        private InitializeSchema initializeSchema = InitializeSchema.EMBEDDED;

        /**
         * Prefix of the names of the tables.
         */
        private String tablePrefix = "EASYSSF_";

        /**
         * The database to take the one of the application for, where it is compatible
         * with another and its JDBC driver reports a name of its own: 'postgresql',
         * 'mysql', 'mariadb', 'oracle', 'sqlserver' or 'h2'. The tables and statements
         * are the ones of that database. By default the one the driver names.
         */
        private SsfJdbcDatabase database;

        /**
         * How often expired rows (processed SETs past 'easyssf.receiver.dedup.retention',
         * revocations past 'easyssf.receiver.resource-server.revocation-ttl') are purged.
         * The stores also purge when they are written to; '0' turns the periodic cleanup
         * off.
         */
        private Duration cleanupInterval = Duration.ofMinutes(15);

        /**
         * How long the JDBC store keeps an acknowledgement a polling receiver owes its
         * transmitter if no poll request manages to deliver it.
         */
        private Duration ackRetention = Duration.ofDays(7);

        /**
         * How many acknowledgements one DELETE of the JDBC store removes at once;
         * databases limit the parameters of a statement.
         */
        private int ackDeleteBatchSize = JdbcSsfPollAckStore.DEFAULT_DELETE_BATCH_SIZE;

        public boolean isEnabled() {
            return this.enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public InitializeSchema getInitializeSchema() {
            return this.initializeSchema;
        }

        public void setInitializeSchema(InitializeSchema initializeSchema) {
            this.initializeSchema = initializeSchema;
        }

        public String getTablePrefix() {
            return this.tablePrefix;
        }

        public SsfJdbcDatabase getDatabase() {
            return this.database;
        }

        public void setDatabase(SsfJdbcDatabase database) {
            this.database = database;
        }

        public void setTablePrefix(String tablePrefix) {
            this.tablePrefix = tablePrefix;
        }

        public Duration getCleanupInterval() {
            return this.cleanupInterval;
        }

        public void setCleanupInterval(Duration cleanupInterval) {
            this.cleanupInterval = cleanupInterval;
        }

        public Duration getAckRetention() {
            return this.ackRetention;
        }

        public void setAckRetention(Duration ackRetention) {
            this.ackRetention = ackRetention;
        }

        public int getAckDeleteBatchSize() {
            return this.ackDeleteBatchSize;
        }

        public void setAckDeleteBatchSize(int ackDeleteBatchSize) {
            this.ackDeleteBatchSize = ackDeleteBatchSize;
        }

        public enum InitializeSchema {

            EMBEDDED, ALWAYS, NEVER

        }

    }

    /**
     * The push endpoint of this application (RFC 8935), shared by all transmitters, and
     * PUSH delivery from the default transmitter.
     */
    public static class Push extends SsfTransmitterProperties.Push {

        /**
         * Whether to expose the push endpoint when a transmitter delivers by 'push'.
         */
        private boolean enabled = true;

        /**
         * Path of the push endpoint, relative to the DispatcherServlet.
         */
        private String endpointPath = "/ssf/push";

        /**
         * Which push endpoints to expose: 'shared', one for all transmitters at the
         * endpoint path, which the issuer of a SET tells apart; 'per-transmitter', one
         * for each transmitter at the endpoint path followed by its name, that only
         * accepts the SETs and the Authorization header of that transmitter; or 'both'.
         */
        private Endpoints endpoints = Endpoints.SHARED;

        private final Security security = new Security();

        public boolean isEnabled() {
            return this.enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getEndpointPath() {
            return this.endpointPath;
        }

        public void setEndpointPath(String endpointPath) {
            this.endpointPath = endpointPath;
        }

        public Endpoints getEndpoints() {
            return this.endpoints;
        }

        public void setEndpoints(Endpoints endpoints) {
            this.endpoints = endpoints;
        }

        public Security getSecurity() {
            return this.security;
        }

        /**
         * The push endpoints of a receiver.
         */
        public enum Endpoints {

            /**
             * One endpoint for all transmitters.
             */
            SHARED,

            /**
             * An endpoint for each transmitter, at a path with its name.
             */
            PER_TRANSMITTER,

            /**
             * The shared endpoint and the ones per transmitter.
             */
            BOTH;

            public boolean isShared() {
                return this != PER_TRANSMITTER;
            }

            public boolean isPerTransmitter() {
                return this != SHARED;
            }

        }

        public static class Security {

            /**
             * Whether to register a dedicated Spring Security filter chain that opens the
             * push endpoint (no CSRF, no session, no authentication). Disable to secure
             * the endpoint in your own filter chain.
             */
            private boolean enabled = true;

            public boolean isEnabled() {
                return this.enabled;
            }

            public void setEnabled(boolean enabled) {
                this.enabled = enabled;
            }

        }

    }

    /**
     * De-duplication of SETs by 'jti'.
     */
    public static class Dedup {

        /**
         * Whether SETs that were already processed are skipped.
         */
        private boolean enabled = true;

        /**
         * Number of SET identifiers the in-memory store remembers.
         */
        private int capacity = 10_000;

        /**
         * How long the JDBC store remembers a processed SET. Has to cover the time the
         * transmitter keeps trying to deliver a SET.
         */
        private Duration retention = Duration.ofDays(7);

        /**
         * How long a SET counts as being handled by the instance that claimed it without
         * renewing the claim, which it does every third of this time while its handlers
         * run. Another instance that receives the SET in that time leaves it for a
         * redelivery; after it, the claim counts as abandoned by a crashed instance and
         * the SET is handled again.
         */
        private Duration lease = Duration.ofSeconds(60);

        public boolean isEnabled() {
            return this.enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getCapacity() {
            return this.capacity;
        }

        public void setCapacity(int capacity) {
            this.capacity = capacity;
        }

        public Duration getRetention() {
            return this.retention;
        }

        public void setRetention(Duration retention) {
            this.retention = retention;
        }

        public Duration getLease() {
            return this.lease;
        }

        public void setLease(Duration lease) {
            this.lease = lease;
        }

    }

    /**
     * Resource server integration: rejects access tokens of revoked sessions.
     */
    public static class ResourceServer {

        /**
         * Whether access tokens are rejected once their session or subject was revoked.
         */
        private boolean enabled = true;

        /**
         * Event types (alias or URI) that revoke access tokens.
         */
        private List<String> eventTypes = new ArrayList<>(List.of("CaepSessionRevoked"));

        /**
         * How long a revocation is remembered. At least the maximum lifetime of the
         * tokens it guards: a revoked token whose revocation was forgotten before it
         * expired is valid again.
         */
        private Duration revocationTtl = Duration.ofHours(24);

        public boolean isEnabled() {
            return this.enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public List<String> getEventTypes() {
            return this.eventTypes;
        }

        public void setEventTypes(List<String> eventTypes) {
            this.eventTypes = eventTypes;
        }

        public Duration getRevocationTtl() {
            return this.revocationTtl;
        }

        public void setRevocationTtl(Duration revocationTtl) {
            this.revocationTtl = revocationTtl;
        }

    }

    /**
     * OIDC client integration: terminates local sessions of revoked users / sessions.
     */
    public static class OidcClient {

        /**
         * Whether local sessions are terminated when a matching event is received.
         */
        private boolean enabled = true;

        /**
         * Event types (alias or URI) that terminate the sessions identified by the
         * event's subject (session id and / or user). If set, the events that
         * 'event-actions' gives 'terminate-session' are not looked at. An event type that
         * logs the user out, by 'user-event-types' or by its default, keeps doing that:
         * only 'event-actions' makes it end one session.
         */
        private List<String> sessionEventTypes;

        /**
         * Event types (alias or URI) that terminate all sessions of the user identified
         * by the event's subject. If set, the events that 'event-actions' gives
         * 'logout-user' are not looked at.
         */
        private List<String> userEventTypes;

        /**
         * Attributes of the 'scim' subject of a SCIM Event (RFC 9967) and the claim of
         * the logged-in user each is compared with, e.g. 'externalId: sub'. A
         * multi-valued attribute such as 'emails' matches if any of its values does. The
         * subject matches if any pair does.
         */
        private Map<String, String> scimAttributeClaims = new LinkedHashMap<>(
                SsfSubjectClaimsMatcher.DEFAULT_SCIM_ATTRIBUTE_CLAIMS);

        public boolean isEnabled() {
            return this.enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        @Deprecated(since = "0.10.0", forRemoval = true)
        @DeprecatedConfigurationProperty(replacement = "easyssf.receiver.event-actions", since = "0.10.0")
        public List<String> getSessionEventTypes() {
            return this.sessionEventTypes;
        }

        public void setSessionEventTypes(List<String> sessionEventTypes) {
            this.sessionEventTypes = sessionEventTypes;
        }

        @Deprecated(since = "0.10.0", forRemoval = true)
        @DeprecatedConfigurationProperty(replacement = "easyssf.receiver.event-actions", since = "0.10.0")
        public List<String> getUserEventTypes() {
            return this.userEventTypes;
        }

        public void setUserEventTypes(List<String> userEventTypes) {
            this.userEventTypes = userEventTypes;
        }

        public Map<String, String> getScimAttributeClaims() {
            return this.scimAttributeClaims;
        }

        public void setScimAttributeClaims(Map<String, String> scimAttributeClaims) {
            this.scimAttributeClaims = scimAttributeClaims;
        }

        /**
         * The actions the starter has for the events of an application that logs users
         * in. An application adds others as SsfEventAction beans.
         */
        public enum SessionAction {

            /**
             * The session the event names is ended, the one whose ID token has the
             * {@code sid} of the subject; if the event names a user and no session, all
             * sessions of that user are.
             */
            TERMINATE_SESSION,

            /**
             * All sessions of the user the event names are ended, whatever session it
             * names besides. If it names a session and no user, that session is ended.
             */
            LOGOUT_USER,

            /**
             * The user of the session the event names has to log in again, or of all
             * sessions of the user if it names none: the login is taken out of the
             * session, and what else the session holds stays.
             */
            REQUIRE_AUTHENTICATION,

            /**
             * The event and its subject are logged and no session is ended: to see what a
             * transmitter sends before acting on it.
             */
            LOG,

            /**
             * The event does nothing to the sessions: for a default that is not wanted,
             * and an event the application handles itself.
             */
            IGNORE;

            /**
             * @return the name of the action in 'event-actions', 'logout-user' for
             * instance
             */
            public String actionName() {
                return name().toLowerCase(Locale.ROOT).replace('_', '-');
            }

        }

    }

}
