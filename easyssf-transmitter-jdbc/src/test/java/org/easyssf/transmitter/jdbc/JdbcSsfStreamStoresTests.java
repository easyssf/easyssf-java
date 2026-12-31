package org.easyssf.transmitter.jdbc;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.SsfProfile;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.event.SsfSubjectIdentifiers;
import org.easyssf.core.jdbc.SsfJdbcException;
import org.easyssf.core.jdbc.SsfJdbcMigrator;
import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.stream.SsfStreamStatus;
import org.easyssf.transmitter.auth.SsfReceiverAccess;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.easyssf.transmitter.stream.SsfEventStream;
import org.easyssf.transmitter.stream.SsfStreamMetadata;
import org.easyssf.transmitter.stream.SsfStreamSubjectStore.Kind;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * The streams, their subjects and the schema on H2. The classes that extend this run the
 * same on the other databases.
 */
class JdbcSsfStreamStoresTests {

    private static final String ISSUER = "https://transmitter.example";

    private static final String OTHER_ISSUER = "https://transmitter.example/tenants/other";

    private static final String STREAM_TABLE_UPDATE_REQUEST = "UPDATE EASYSSF_STREAM SET REQUEST = ? WHERE STREAM_ID = ?";

    private SsfJdbcOperations jdbc;

    private JdbcSsfStreamStore streams;

    private JdbcSsfStreamSubjectStore subjects;

    protected TestDatabase database() {
        return TestDatabase.H2;
    }

    @BeforeEach
    void createStores() {
        this.jdbc = database().withTables();
        this.streams = new JdbcSsfStreamStore(this.jdbc);
        this.subjects = new JdbcSsfStreamSubjectStore(this.jdbc);
    }

    private static SsfEventStream stream(String issuer, String streamId, String receiver) {
        SsfStreamRequest request = SsfStreamRequest.push(URI.create("https://receiver.example/push"), "Bearer s3cr3t",
                List.of("CaepSessionRevoked"), "the stream of " + receiver);
        Map<String, Object> configuration = new LinkedHashMap<>(request.claims());
        configuration.put("stream_id", streamId);
        configuration.put("iss", issuer);
        configuration.put("aud", "https://receiver.example");
        return SsfEventStream.builder(receiver)
            .configuration(SsfStreamConfiguration.from(configuration))
            .request(request)
            .metadata(SsfStreamMetadata.createdAt(Instant.parse("2026-01-01T12:00:00Z")))
            .build();
    }

    @Test
    void streamThatIsNotStoredIsNotFound() {
        assertThat(this.streams.find(ISSUER, "unknown")).isEmpty();
        assertThat(this.streams.findAll(ISSUER)).isEmpty();
        assertThat(this.streams.findByReceiver(ISSUER, "alice")).isEmpty();
        assertThat(this.streams.delete(ISSUER, "unknown")).isFalse();
    }

    @Test
    void streamOfOneIssuerIsNotThatOfAnother() {
        this.streams.save(stream(ISSUER, "s1", "alice"));
        assertThat(this.streams.find(OTHER_ISSUER, "s1")).isEmpty();
        assertThat(this.streams.findAll(OTHER_ISSUER)).isEmpty();
        assertThat(this.streams.delete(OTHER_ISSUER, "s1")).isFalse();
        // the same identifier may be another issuer's stream
        this.streams.save(stream(OTHER_ISSUER, "s1", "bob"));
        assertThat(this.streams.find(ISSUER, "s1").orElseThrow().receiver()).isEqualTo("alice");
        assertThat(this.streams.find(OTHER_ISSUER, "s1").orElseThrow().receiver()).isEqualTo("bob");
    }

    @Test
    void identifierInAnotherSpellingIsAnotherStream() {
        this.streams.save(stream(ISSUER, "stream-a", "alice"));
        assertThat(this.streams.find(ISSUER, "STREAM-A")).isEmpty();
        assertThat(this.streams.findByReceiver(ISSUER, "ALICE")).isEmpty();
    }

    @Test
    void streamIsReadAsItWasStored() {
        SsfEventStream stored = stream(ISSUER, "s1", "alice").toBuilder()
            .status(SsfStreamStatus.PAUSED, "maintenance")
            .metadata(SsfStreamMetadata.of(Instant.parse("2026-01-01T12:00:00Z"), Instant.parse("2026-02-01T12:00:00Z"),
                    Map.of("tenant", "acme", "approved-by", "ops")))
            .build();
        this.streams.save(stored);

        SsfEventStream read = this.streams.find(ISSUER, "s1").orElseThrow();
        assertThat(read).isEqualTo(stored);
        assertThat(read.issuer()).isEqualTo(ISSUER);
        assertThat(read.isPush()).isTrue();
        assertThat(read.isEnabled()).isFalse();
        assertThat(read.status().reason()).isEqualTo("maintenance");
        assertThat(read.configuration().deliveryEndpointUrl()).isEqualTo(URI.create("https://receiver.example/push"));
        // what the transmitter sends with its pushes has to survive
        assertThat(read.pushAuthorizationHeader()).isEqualTo("Bearer s3cr3t");
        assertThat(read.metadata().attributes()).containsOnly(Map.entry("tenant", "acme"),
                Map.entry("approved-by", "ops"));
        assertThat(this.streams.findByReceiver(ISSUER, "alice")).containsExactly(stored);
        assertThat(this.streams.findAll(ISSUER)).containsExactly(stored);
    }

    /**
     * A push endpoint with user information was taken before it was refused. A stream
     * that was kept with one must not keep the streams of its issuer from being read, or
     * no event of the issuer is dispatched.
     */
    @Test
    void streamOfBeforeUserInformationWasRefusedDoesNotKeepTheOthersFromBeingRead() {
        this.streams.save(stream(ISSUER, "legacy", "alice"));
        this.streams.save(stream(ISSUER, "s2", "bob"));
        assertThat(
                this.jdbc.update(STREAM_TABLE_UPDATE_REQUEST,
                        "{\"delivery\":{\"method\":\"" + SsfDeliveryMethod.PUSH.uri()
                                + "\",\"endpoint_url\":\"https://user:pw0rd@receiver.example/push\"}}",
                        "legacy"))
            .isEqualTo(1);

        assertThat(this.streams.findAll(ISSUER)).extracting(SsfEventStream::streamId)
            .containsExactlyInAnyOrder("legacy", "s2");
        SsfStreamRequest legacy = this.streams.find(ISSUER, "legacy").orElseThrow().request();
        assertThat(legacy.delivery().orElseThrow().endpointUrl()).isNull();
    }

    @Test
    void generationOfAStreamIsKept() {
        SsfEventStream stream = stream(ISSUER, "s1", "alice");
        this.streams.save(stream);
        assertThat(this.streams.find(ISSUER, "s1").orElseThrow().metadata().generation()).isZero();

        this.streams.save(stream.toBuilder()
            .status(SsfStreamStatus.DISABLED, null)
            .metadata(stream.metadata().withGeneration(3))
            .build());
        assertThat(this.streams.find(ISSUER, "s1").orElseThrow().metadata().generation()).isEqualTo(3);
        assertThat(this.streams.findAll(ISSUER)).singleElement()
            .satisfies((read) -> assertThat(read.metadata().generation()).isEqualTo(3));
    }

    @Test
    void receiverBeingSeenIsNotedApartFromWhatElseChangesAStream() {
        SsfEventStream stream = stream(ISSUER, "s1", "alice");
        this.streams.save(stream);
        // not seen yet: counted from when the stream was created
        assertThat(this.streams.find(ISSUER, "s1").orElseThrow().metadata().lastActivityAt())
            .isEqualTo(Instant.parse("2026-01-01T12:00:00Z"));

        Instant seen = Instant.parse("2026-03-01T08:30:00Z");
        this.streams.touch(ISSUER, "s1", seen);
        this.streams.touch(OTHER_ISSUER, "s1", seen.plusSeconds(60));
        this.streams.touch(ISSUER, "unknown", seen);
        assertThat(this.streams.find(ISSUER, "s1").orElseThrow().metadata().lastActivityAt()).isEqualTo(seen);

        // a change of the stream by somebody who read it before does not take that back
        this.streams.save(stream.toBuilder().status(SsfStreamStatus.PAUSED, "maintenance").build());
        SsfEventStream read = this.streams.find(ISSUER, "s1").orElseThrow();
        assertThat(read.isEnabled()).isFalse();
        assertThat(read.metadata().lastActivityAt()).isEqualTo(seen);
    }

    @Test
    void streamWithoutAStatusIsEnabled() {
        this.streams.save(stream(ISSUER, "s1", "alice"));
        SsfEventStream read = this.streams.find(ISSUER, "s1").orElseThrow();
        assertThat(read.isEnabled()).isTrue();
        assertThat(read.metadata().updatedAt()).isEqualTo(read.metadata().createdAt());
    }

    @Test
    void savingAgainReplacesTheStream() {
        SsfEventStream first = stream(ISSUER, "s1", "alice");
        this.streams.save(first);
        SsfEventStream changed = first.toBuilder().status(SsfStreamStatus.DISABLED, null).build();
        this.streams.save(changed);
        assertThat(this.streams.findAll(ISSUER)).containsExactly(changed);

        assertThat(this.streams.delete(ISSUER, "s1")).isTrue();
        assertThat(this.streams.find(ISSUER, "s1")).isEmpty();
    }

    @Test
    void subjectOfOneStreamIssuerOrKindIsNotThatOfAnother() {
        Map<String, Object> user = SsfSubjectIdentifiers.email("user@example.com");
        this.subjects.register(ISSUER, "s1", user, Kind.FOLLOWED);
        this.subjects.register(ISSUER, "s2", user, Kind.EXCLUDED);
        this.subjects.register(OTHER_ISSUER, "s3", user, Kind.FOLLOWED);
        this.subjects.register(ISSUER, "s4", SsfSubjectIdentifiers.email("USER@example.com"), Kind.FOLLOWED);

        assertThat(this.subjects.findStreams(ISSUER, List.of(user), Kind.FOLLOWED)).containsExactly("s1");
        assertThat(this.subjects.findStreams(ISSUER, List.of(user), Kind.EXCLUDED)).containsExactly("s2");
        assertThat(this.subjects.findStreams(OTHER_ISSUER, List.of(user), Kind.FOLLOWED)).containsExactly("s3");
        assertThat(this.subjects.findStreams(ISSUER, List.of(), Kind.FOLLOWED)).isEmpty();
        assertThat(this.subjects.findStreams(ISSUER, List.of(SsfSubjectIdentifiers.email("nobody@example.com")),
                Kind.FOLLOWED))
            .isEmpty();
    }

    @Test
    void subjectIsTheSameInWhateverOrderItsMembersCome() {
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("format", "iss_sub");
        user.put("iss", "https://idp.example");
        user.put("sub", "user-1");
        Map<String, Object> reordered = new LinkedHashMap<>();
        reordered.put("sub", "user-1");
        reordered.put("iss", "https://idp.example");
        reordered.put("format", "iss_sub");
        Map<String, Object> complex = SsfSubjectIdentifiers
            .complex(Map.of("user", user, "tenant", SsfSubjectIdentifiers.opaque("acme")));
        Map<String, Object> complexReordered = SsfSubjectIdentifiers
            .complex(Map.of("tenant", SsfSubjectIdentifiers.opaque("acme"), "user", reordered));

        this.subjects.register(ISSUER, "s1", user, Kind.FOLLOWED);
        this.subjects.register(ISSUER, "s2", complex, Kind.FOLLOWED);
        assertThat(this.subjects.findStreams(ISSUER, List.of(reordered), Kind.FOLLOWED)).containsExactly("s1");
        assertThat(this.subjects.findStreams(ISSUER, List.of(complexReordered), Kind.FOLLOWED)).containsExactly("s2");
        assertThat(this.subjects.findStreams(ISSUER, List.of(reordered, complexReordered), Kind.FOLLOWED))
            .containsExactlyInAnyOrder("s1", "s2");
        assertThat(this.subjects.unregister(ISSUER, "s1", reordered)).isTrue();
        assertThat(this.subjects.unregister(ISSUER, "s1", reordered)).isFalse();
    }

    @Test
    void registeringAgainChangesTheKind() {
        Map<String, Object> user = SsfSubjectIdentifiers.email("user@example.com");
        this.subjects.register(ISSUER, "s1", user, Kind.FOLLOWED);
        this.subjects.register(ISSUER, "s1", user, Kind.EXCLUDED);
        assertThat(this.subjects.findStreams(ISSUER, List.of(user), Kind.FOLLOWED)).isEmpty();
        assertThat(this.subjects.findStreams(ISSUER, List.of(user), Kind.EXCLUDED)).containsExactly("s1");
    }

    @Test
    void manySubjectsAreAskedForAtOnce() {
        List<Map<String, Object>> users = new java.util.ArrayList<>();
        for (int i = 0; i < 250; i++) {
            users.add(SsfSubjectIdentifiers.email("user-" + i + "@example.com"));
        }
        this.subjects.register(ISSUER, "first", users.get(0), Kind.FOLLOWED);
        this.subjects.register(ISSUER, "last", users.get(249), Kind.FOLLOWED);
        assertThat(this.subjects.findStreams(ISSUER, users, Kind.FOLLOWED)).containsExactlyInAnyOrder("first", "last");
    }

    @Test
    void registrationsOfADeletedStreamAreGone() {
        Map<String, Object> user = SsfSubjectIdentifiers.email("user@example.com");
        this.subjects.register(ISSUER, "s1", user, Kind.FOLLOWED);
        this.subjects.register(ISSUER, "s2", user, Kind.FOLLOWED);
        this.subjects.register(OTHER_ISSUER, "s1", user, Kind.FOLLOWED);
        this.subjects.clear(ISSUER, "s1");
        assertThat(this.subjects.findStreams(ISSUER, List.of(user), Kind.FOLLOWED)).containsExactly("s2");
        assertThat(this.subjects.findStreams(OTHER_ISSUER, List.of(user), Kind.FOLLOWED)).containsExactly("s1");
    }

    @Test
    void receiverIsFoundByNameAndByClientAndReadAsItWasStored() {
        JdbcSsfReceiverRegistrationStore receivers = new JdbcSsfReceiverRegistrationStore(this.jdbc);
        assertThat(receivers.findByName(ISSUER, "acme")).isEmpty();
        assertThat(receivers.findAll(ISSUER)).isEmpty();
        assertThat(receivers.delete(ISSUER, "acme")).isFalse();

        receivers.save(ISSUER,
                SsfReceiverRegistration.builder("acme")
                    .clientId("acme-client")
                    .description("The receiver of Acme")
                    .audience("https://acme.example")
                    .events("CaepSessionRevoked", "CaepCredentialChange")
                    .deliveryMethods(SsfDeliveryMethod.PUSH)
                    .access(SsfReceiverAccess.READ)
                    .pushEndpointPatterns("https://acme.example/ssf/*")
                    .profile(SsfProfile.SSE_CAEP)
                    .minVerificationInterval(java.time.Duration.ofMinutes(5))
                    .verifyStreamAfterCreation(true)
                    .inactivityTimeout(java.time.Duration.ofHours(2))
                    .defaultStreamStatus(org.easyssf.core.stream.SsfStreamState.PAUSED)
                    .verificationRegardlessOfStatus(true)
                    .tracePropagation(true)
                    .attributes(Map.of("tenant", "acme", "limits", Map.of("streams", 1)))
                    .build());
        receivers.save(ISSUER, SsfReceiverRegistration.builder("plain").build());

        SsfReceiverRegistration read = receivers.findByName(ISSUER, "acme").orElseThrow();
        assertThat(read.name()).isEqualTo("acme");
        assertThat(read.clientId()).contains("acme-client");
        assertThat(read.description()).contains("The receiver of Acme");
        assertThat(read.audience()).containsExactly("https://acme.example");
        assertThat(read.events().orElseThrow()).containsExactly(SsfEventTypes.CAEP_SESSION_REVOKED,
                SsfEventTypes.CAEP_CREDENTIAL_CHANGE);
        assertThat(read.deliveryMethods().orElseThrow()).containsExactly(SsfDeliveryMethod.PUSH);
        assertThat(read.access()).isEqualTo(SsfReceiverAccess.READ);
        assertThat(read.pushEndpointPatterns()).containsExactly("https://acme.example/ssf/*");
        assertThat(read.profile()).isEqualTo(SsfProfile.SSE_CAEP);
        assertThat(read.minVerificationInterval()).contains(java.time.Duration.ofMinutes(5));
        assertThat(read.verifyStreamAfterCreation()).contains(true);
        assertThat(read.inactivityTimeout()).contains(java.time.Duration.ofHours(2));
        assertThat(read.defaultStreamStatus()).contains(org.easyssf.core.stream.SsfStreamState.PAUSED);
        assertThat(read.verificationRegardlessOfStatus()).contains(true);
        assertThat(read.tracePropagation()).contains(true);
        assertThat(read.attributes().get("tenant")).isEqualTo("acme");
        assertThat(receivers.findByClientId(ISSUER, "acme-client").orElseThrow().name()).isEqualTo("acme");
        assertThat(receivers.findByClientId(ISSUER, "ACME-CLIENT")).isEmpty();

        // what a registration leaves open stays open
        SsfReceiverRegistration plain = receivers.findByName(ISSUER, "plain").orElseThrow();
        assertThat(plain.clientId()).isEmpty();
        assertThat(plain.events()).isEmpty();
        assertThat(plain.deliveryMethods()).isEmpty();
        assertThat(plain.minVerificationInterval()).isEmpty();
        assertThat(plain.verifyStreamAfterCreation()).isEmpty();
        assertThat(plain.inactivityTimeout()).isEmpty();
        assertThat(plain.defaultStreamStatus()).isEmpty();
        assertThat(plain.verificationRegardlessOfStatus()).isEmpty();
        assertThat(plain.tracePropagation()).isEmpty();
        assertThat(plain.access()).isEqualTo(SsfReceiverRegistration.builder("x").build().access());
        assertThat(receivers.findAll(ISSUER)).extracting(SsfReceiverRegistration::name)
            .containsExactly("acme", "plain");

        // of one transmitter, not of another
        assertThat(receivers.findByName(OTHER_ISSUER, "acme")).isEmpty();
        assertThat(receivers.findByClientId(OTHER_ISSUER, "acme-client")).isEmpty();
        assertThat(receivers.delete(ISSUER, "acme")).isTrue();
        assertThat(receivers.findByClientId(ISSUER, "acme-client")).isEmpty();
    }

    @Test
    void clientIsOneReceiverOfATransmitter() {
        JdbcSsfReceiverRegistrationStore receivers = new JdbcSsfReceiverRegistrationStore(this.jdbc);
        receivers.save(ISSUER, SsfReceiverRegistration.builder("acme").clientId("client").build());
        assertThatIllegalArgumentException()
            .isThrownBy(
                    () -> receivers.save(ISSUER, SsfReceiverRegistration.builder("other").clientId("client").build()))
            .withMessageContaining("acme");
        // the same receiver again, with another client, and the client at another
        // transmitter
        receivers.save(ISSUER, SsfReceiverRegistration.builder("acme").clientId("client").description("again").build());
        receivers.save(ISSUER, SsfReceiverRegistration.builder("acme").clientId("new-client").build());
        receivers.save(ISSUER, SsfReceiverRegistration.builder("other").clientId("client").build());
        receivers.save(OTHER_ISSUER, SsfReceiverRegistration.builder("third").clientId("client").build());
        assertThat(receivers.findByClientId(ISSUER, "client").orElseThrow().name()).isEqualTo("other");
        assertThat(receivers.findByClientId(ISSUER, "new-client").orElseThrow().name()).isEqualTo("acme");
        // several receivers without a client are no clash
        receivers.save(ISSUER, SsfReceiverRegistration.builder("no-client-1").build());
        receivers.save(ISSUER, SsfReceiverRegistration.builder("no-client-2").build());
        assertThat(receivers.findAll(ISSUER)).hasSize(4);
    }

    @Test
    void tablePrefixThatIsNotANameIsRefused() {
        assertThatIllegalArgumentException().isThrownBy(() -> JdbcSsfTransmitterSchema.outboxTable("X; DROP TABLE Y"));
        assertThatIllegalArgumentException().isThrownBy(() -> JdbcSsfTransmitterSchema.statements(""));
    }

    private static final List<SsfJdbcMigrator.Migration> THINGS = List.of(
            new SsfJdbcMigrator.Migration(1, "things", List.of("CREATE TABLE MIG_THING (ID INTEGER NOT NULL)")),
            new SsfJdbcMigrator.Migration(2, "things have names",
                    List.of("ALTER TABLE MIG_THING ADD NAME VARCHAR(20)")),
            new SsfJdbcMigrator.Migration(3, "things are found by name",
                    List.of("CREATE INDEX MIG_THING_IX1 ON MIG_THING (NAME)")));

    private SsfJdbcMigrator migrator() {
        SsfJdbcMigrator migrator = new SsfJdbcMigrator(this.jdbc, "MIG_SCHEMA_VERSION", SsfJdbcMigrator.COMMON);
        // a test does not wait for a migration nobody is running
        migrator.setPatience(Duration.ZERO);
        return migrator;
    }

    @Test
    void migrationThatFailsStaysUnfinishedAndNothingAfterItIsApplied() {
        List<SsfJdbcMigrator.Migration> broken = List.of(THINGS.get(0), new SsfJdbcMigrator.Migration(2, "broken",
                List.of("ALTER TABLE MIG_NO_SUCH_TABLE ADD NAME VARCHAR(20)")), THINGS.get(2));
        assertThatExceptionOfType(SsfJdbcException.class).isThrownBy(() -> migrator().migrate(broken))
            .withMessageContaining("Migration 2 of 'common' (broken) failed at: ALTER TABLE MIG_NO_SUCH_TABLE")
            .withMessageContaining("remove the row of version 2 of the component 'common' from MIG_SCHEMA_VERSION");
        assertThat(migrator().version()).hasValue(1);
        assertThat(migrator().mismatch(broken))
            .isEqualTo("migration 2 of 'common' (broken) was started and did not finish");

        // every later start refuses, with the migration as it should be as well
        assertThatExceptionOfType(SsfJdbcException.class).isThrownBy(() -> migrator().migrate(THINGS))
            .withMessageContaining("Migration 2 of 'common' (things have names) was started and did not finish");
        assertThat(migrator().version()).hasValue(1);

        // somebody looked at it and removed the row
        this.jdbc.update("DELETE FROM MIG_SCHEMA_VERSION WHERE VERSION = 2");
        assertThat(migrator().migrate(THINGS)).extracting(SsfJdbcMigrator.Migration::version).containsExactly(2, 3);
        assertThat(migrator().mismatch(THINGS)).isNull();
    }

    @Test
    void migrationsAreAppliedInOrderAndEachOnce() {
        assertThat(migrator().version()).isEmpty();
        assertThat(migrator().mismatch(THINGS)).isEqualTo("there is no table MIG_SCHEMA_VERSION");
        // in whatever order they are handed over
        List<SsfJdbcMigrator.Migration> shuffled = List.of(THINGS.get(2), THINGS.get(0), THINGS.get(1));
        assertThat(migrator().migrate(shuffled)).extracting(SsfJdbcMigrator.Migration::version)
            .containsExactly(1, 2, 3);
        assertThat(migrator().version()).hasValue(3);
        this.jdbc.update("INSERT INTO MIG_THING (ID, NAME) VALUES (?, ?)", 1, "one");

        assertThat(migrator().migrate(THINGS)).isEmpty();
        // a release that brings one more applies that one
        List<SsfJdbcMigrator.Migration> next = new ArrayList<>(THINGS);
        next.add(new SsfJdbcMigrator.Migration(4, "things have a colour",
                List.of("ALTER TABLE MIG_THING ADD COLOUR VARCHAR(20)")));
        assertThat(migrator().mismatch(next))
            .isEqualTo("migration 4 of 'common' (things have a colour) was not applied");
        assertThat(migrator().migrate(next)).extracting(SsfJdbcMigrator.Migration::version).containsExactly(4);
        assertThat(this.jdbc.query("SELECT NAME, COLOUR FROM MIG_THING", (row) -> row.getString(1) + row.getString(2)))
            .containsExactly("onenull");
    }

    @Test
    void nodesThatStartAtTheSameTimeApplyAMigrationOnce() throws Exception {
        List<String> failures = new CopyOnWriteArrayList<>();
        List<Integer> applied = new CopyOnWriteArrayList<>();
        try (ExecutorService nodes = Executors.newFixedThreadPool(4)) {
            CountDownLatch start = new CountDownLatch(1);
            for (int node = 0; node < 4; node++) {
                nodes.submit(() -> {
                    try {
                        start.await();
                        SsfJdbcMigrator migrator = new SsfJdbcMigrator(this.jdbc, "MIG_SCHEMA_VERSION",
                                SsfJdbcMigrator.COMMON);
                        migrator.migrate(THINGS).forEach((migration) -> applied.add(migration.version()));
                    }
                    catch (Exception ex) {
                        failures.add(ex.toString());
                    }
                });
            }
            start.countDown();
        }
        // a table or an index that is created twice would have failed
        assertThat(failures).isEmpty();
        assertThat(applied).containsExactlyInAnyOrder(1, 2, 3);
        assertThat(migrator().version()).hasValue(3);
    }

    @Test
    void nodeWaitsForAMigrationAsLongAsTheMigrationSays() throws Exception {
        // another node has started the second migration and is still at it
        migrator().migrate(THINGS.subList(0, 1));
        this.jdbc.update(
                "INSERT INTO MIG_SCHEMA_VERSION (COMPONENT, VERSION, DESCRIPTION, STARTED_AT) VALUES (?, ?, ?, ?)",
                SsfJdbcMigrator.COMMON, 2, "things have names", 1L);
        // not with the patience of the migrator, which is none here
        assertThatExceptionOfType(SsfJdbcException.class).isThrownBy(() -> migrator().migrate(THINGS))
            .withMessageContaining("was started and did not finish");

        // a migration that takes long says so: the node waits, and goes on when it is
        // done
        List<SsfJdbcMigrator.Migration> patient = List.of(THINGS.get(0),
                new SsfJdbcMigrator.Migration(2, "things have names", THINGS.get(1).statements(),
                        Duration.ofSeconds(30)),
                new SsfJdbcMigrator.Migration(3, "things have a size",
                        List.of("ALTER TABLE MIG_THING ADD SIZE_OF INTEGER")));
        try (ExecutorService other = Executors.newSingleThreadExecutor()) {
            other.submit(() -> {
                Thread.sleep(600);
                return this.jdbc.update("UPDATE MIG_SCHEMA_VERSION SET FINISHED_AT = ? WHERE VERSION = 2", 2L);
            });
            assertThat(migrator().migrate(patient)).extracting(SsfJdbcMigrator.Migration::version).containsExactly(3);
        }
        assertThat(migrator().version()).hasValue(3);
    }

    @Test
    void componentsShareTheVersionTableAndApplyOnlyTheirOwnMigrations() {
        // a receiver in the same database, under the same prefix, at a version of its own
        SsfJdbcMigrator receiver = new SsfJdbcMigrator(this.jdbc, "EASYSSF_SCHEMA_VERSION", SsfJdbcMigrator.RECEIVER);
        List<SsfJdbcMigrator.Migration> ofTheReceiver = List.of(
                new SsfJdbcMigrator.Migration(1, "things", List.of("CREATE TABLE MIG_THING (ID INTEGER NOT NULL)")),
                new SsfJdbcMigrator.Migration(2, "more", List.of("ALTER TABLE MIG_THING ADD NAME VARCHAR(20)")),
                new SsfJdbcMigrator.Migration(3, "broken", List.of("ALTER TABLE MIG_NO_SUCH_TABLE ADD X INTEGER")));
        assertThatExceptionOfType(SsfJdbcException.class).isThrownBy(() -> receiver.migrate(ofTheReceiver));
        assertThat(receiver.version()).hasValue(2);

        // the transmitter is where it was, and neither held up nor moved by that
        SsfJdbcMigrator transmitter = new SsfJdbcMigrator(this.jdbc, "EASYSSF_SCHEMA_VERSION",
                JdbcSsfTransmitterSchema.COMPONENT);
        assertThat(transmitter.version()).hasValue(4);
        assertThat(JdbcSsfTransmitterSchema.migrate(this.jdbc, "EASYSSF_")).isEmpty();
        assertThat(JdbcSsfTransmitterSchema.mismatch(this.jdbc, "EASYSSF_")).isNull();
        assertThat(this.jdbc.query("SELECT COMPONENT, VERSION FROM EASYSSF_SCHEMA_VERSION ORDER BY COMPONENT, VERSION",
                (row) -> row.getString(1) + " " + row.getInt(2)))
            .containsExactly("receiver 1", "receiver 2", "receiver 3", "transmitter 1", "transmitter 2",
                    "transmitter 3", "transmitter 4");
        // a name that is no component is refused
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new SsfJdbcMigrator(this.jdbc, "EASYSSF_SCHEMA_VERSION", "Receiver; DROP"));
    }

    @Test
    void tablesThatAreThereWithoutAVersionTableAreTakenForTheFirstVersion() {
        // the tables as they were when the schema got its versions
        JdbcSsfTransmitterSchema.migrations("APP_", this.jdbc.databaseProductName())
            .get(0)
            .statements()
            .forEach(this.jdbc::execute);
        assertThat(this.jdbc.tableExists("APP_SCHEMA_VERSION")).isFalse();
        // the first version is not run against them, as creating them again would
        // fail; what came after it is
        assertThat(JdbcSsfTransmitterSchema.migrate(this.jdbc, "APP_")).extracting(SsfJdbcMigrator.Migration::version)
            .containsExactly(2, 3, 4);
        assertThat(new SsfJdbcMigrator(this.jdbc, "APP_SCHEMA_VERSION", JdbcSsfTransmitterSchema.COMPONENT).version())
            .hasValue(4);
        assertThat(JdbcSsfTransmitterSchema.mismatch(this.jdbc, "APP_")).isNull();
    }

    @Test
    void migrationsLeadToTheSchemaOfTheFullScript() {
        // the tables of this test came by the migrations; these by the script for a
        // database that is new, which every migration has to be written into as well
        JdbcSsfTransmitterSchema.statements("FULL_", this.jdbc.databaseProductName()).forEach(this.jdbc::execute);
        Map<String, List<String>> migrated = database().describe("EASYSSF_");
        assertThat(migrated.get("OUTBOX")).hasSizeGreaterThan(20);
        assertThat(migrated).isEqualTo(database().describe("FULL_"));
        // and an installation that applies the scripts itself is not held up for having
        // no version table of the library
        assertThat(JdbcSsfTransmitterSchema.mismatch(this.jdbc, "FULL_")).isNull();
        assertThat(JdbcSsfTransmitterSchema.mismatch(this.jdbc, "EASYSSF_")).isNull();
    }

    @Test
    void tablesAreCreatedOnceAndUnderThePrefixOfTheApplication() {
        // the default ones are there already
        assertThat(JdbcSsfTransmitterSchema.migrate(this.jdbc, "EASYSSF_")).isEmpty();
        assertThat(JdbcSsfTransmitterSchema.migrate(this.jdbc, "APP_")).extracting(SsfJdbcMigrator.Migration::version)
            .containsExactly(1, 2, 3, 4);
        for (String table : List.of("APP_OUTBOX", "APP_LOCK", "APP_STREAM", "APP_STREAM_SUBJECT", "APP_RECEIVER",
                "APP_SCHEMA_VERSION")) {
            assertThat(this.jdbc.tableExists(table)).as(table).isTrue();
        }
        JdbcSsfStreamStore own = new JdbcSsfStreamStore(this.jdbc, SsfJdbcDialect.of(this.jdbc.databaseProductName()),
                "APP_");
        own.save(stream(ISSUER, "s1", "alice"));
        assertThat(own.findAll(ISSUER)).hasSize(1);
        assertThat(this.streams.findAll(ISSUER)).isEmpty();
    }

    @Test
    void dialectIsChosenByTheNameOfTheDatabase() {
        assertThat(SsfJdbcDialect.of("PostgreSQL")).isSameAs(SsfJdbcDialect.POSTGRESQL);
        // neither INSERT IGNORE, which stores a value that does not fit cut off, nor the
        // claim in one statement, which deadlocks on InnoDB
        assertThat(SsfJdbcDialect.of("MySQL")).isSameAs(SsfJdbcDialect.STANDARD);
        assertThat(SsfJdbcDialect.of("MariaDB")).isSameAs(SsfJdbcDialect.STANDARD);
        assertThat(SsfJdbcDialect.STANDARD.claimSkippingLocked("T", "SELECT o.ID FROM T o", 5)).isNull();
        assertThat(SsfJdbcDialect.POSTGRESQL.claimSkippingLocked("T", "SELECT o.ID FROM T o", 5)).isEqualTo(
                "UPDATE T SET CLAIM_TOKEN = ?, CLAIMED_UNTIL = ? WHERE ID IN (SELECT o.ID FROM T o LIMIT 5 FOR UPDATE OF o SKIP LOCKED)");
        assertThat(SsfJdbcDialect.of("Oracle")).isSameAs(SsfJdbcDialect.STANDARD);
        assertThat(SsfJdbcDialect.of("Microsoft SQL Server")).isSameAs(SsfJdbcDialect.SQLSERVER);
        assertThat(SsfJdbcDialect.SQLSERVER.claimSkippingLocked("T", "SELECT o.ID FROM T o WHERE o.KIND = ?", 5))
            .isEqualTo(
                    "UPDATE T WITH (READPAST) SET CLAIM_TOKEN = ?, CLAIMED_UNTIL = ? WHERE ID IN (SELECT TOP (5) o.ID"
                            + " FROM T o WITH (UPDLOCK, READPAST, ROWLOCK) WHERE o.KIND = ?)");
        // SQL Server has a query wait for a row that is written and not committed: the
        // queries that look through the outbox pass over it, unless told otherwise
        SsfTransmitterJdbcStatements sqlServer = SsfJdbcDialect.SQLSERVER.statements("T_");
        String hint = " FROM T_OUTBOX WITH (READCOMMITTEDLOCK, READPAST) WHERE";
        assertThat(List.of(sqlServer.outboxSelectDue(false), sqlServer.outboxSelectPending(), sqlServer.outboxCount(),
                sqlServer.outboxCountByStatus(true), sqlServer.outboxSelectBusyOwners(),
                sqlServer.outboxSelectExpired(false), sqlServer.outboxSelectByStatus(false)))
            .allSatisfy((statement) -> assertThat(statement).contains(hint));
        // whether a stream has an older entry, or one under way, is not asked that way
        assertThat(sqlServer.outboxSelectHeads(false, 0)).doesNotContain("READCOMMITTEDLOCK");
        for (SsfJdbcDialect plain : List.of(SsfJdbcDialect.sqlServer(false), SsfJdbcDialect.STANDARD,
                SsfJdbcDialect.POSTGRESQL)) {
            assertThat(plain.passingOverLockedRows()).isEmpty();
            assertThat(plain.statements("T_").outboxSelectDue(false)).contains(" FROM T_OUTBOX WHERE");
        }
        assertThat(SsfJdbcDialect.sqlServer(false).claimSkippingLocked("T", "SELECT o.ID FROM T o", 5))
            .isEqualTo(SsfJdbcDialect.SQLSERVER.claimSkippingLocked("T", "SELECT o.ID FROM T o", 5));
        // a script for each family of types
        assertThat(JdbcSsfTransmitterSchema.schemaResource("Oracle")).endsWith("schema-oracle.sql");
        assertThat(JdbcSsfTransmitterSchema.schemaResource("Microsoft SQL Server")).endsWith("schema-sqlserver.sql");
        assertThat(JdbcSsfTransmitterSchema.schemaResource("PostgreSQL")).endsWith("schema.sql");
        assertThat(JdbcSsfTransmitterSchema.statements("EASYSSF_", "Oracle")).hasSize(12)
            .anyMatch((statement) -> statement.contains("CLOB"));
        assertThat(JdbcSsfTransmitterSchema.statements("APP_", "Microsoft SQL Server")).hasSize(12)
            .allMatch((statement) -> !statement.contains("EASYSSF_"));
        assertThat(SsfJdbcDialect.of("H2")).isSameAs(SsfJdbcDialect.STANDARD);
        assertThat(SsfJdbcDialect.of(null)).isSameAs(SsfJdbcDialect.STANDARD);
        assertThat(SsfJdbcDialect.POSTGRESQL.insertIgnoringDuplicates("T", List.of("A", "B"), List.of("A")))
            .isEqualTo("INSERT INTO T (A, B) VALUES (?, ?) ON CONFLICT (A) DO NOTHING");
        assertThat(SsfJdbcDialect.STANDARD.insertIgnoringDuplicates("T", List.of("A", "B"), List.of("A")))
            .isEqualTo("INSERT INTO T (A, B) VALUES (?, ?)");
    }

}
