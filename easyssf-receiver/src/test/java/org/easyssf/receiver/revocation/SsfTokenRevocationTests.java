package org.easyssf.receiver.revocation;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import org.easyssf.core.event.SsfEventToken;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.receiver.event.SsfEventContext;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.complex;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.email;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.issSub;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.opaque;

class SsfTokenRevocationTests {

    private static final Instant NOW = Instant.parse("2026-10-02T10:00:00Z");

    private static final String ISSUER = "https://idp.example";

    private final MutableClock clock = new MutableClock(NOW);

    private final InMemorySsfTokenRevocationStore store = new InMemorySsfTokenRevocationStore(Duration.ofMinutes(10),
            this.clock);

    private final SsfTokenRevocationEventHandler handler = new SsfTokenRevocationEventHandler(this.store,
            List.of("CaepSessionRevoked"));

    @Test
    void sessionEventRevokesTokensOfThatSessionOnly() {
        this.handler.handle(sessionRevoked(complex(issSub("https://idp.example", "alice"), opaque("session-1"))));
        assertThat(isValid(token("alice", "session-1", NOW.minusSeconds(60)))).isFalse();
        assertThat(isValid(token("alice", "session-1", NOW.plusSeconds(60)))).isFalse();
        assertThat(isValid(token("alice", "session-2", NOW.minusSeconds(60)))).isTrue();
    }

    @Test
    void userEventRevokesTokensIssuedUpToTheEvent() {
        this.handler.handle(sessionRevoked(issSub("https://idp.example", "alice")));
        assertThat(isValid(token("alice", "session-1", NOW.minusSeconds(60)))).isFalse();
        assertThat(isValid(token("alice", "session-1", NOW))).isFalse();
        assertThat(isValid(token("alice", "session-2", NOW.plusSeconds(1)))).isTrue();
        assertThat(isValid(token("bob", "session-3", NOW.minusSeconds(60)))).isTrue();
    }

    @Test
    void userEventRevokesAllTokensOfTheUserEvenIfItsSubjectNamesASession() {
        SsfTokenRevocationEventHandler handler = new SsfTokenRevocationEventHandler(this.store,
                List.of("CaepSessionRevoked", "CaepCredentialChange"));
        handler.handle(event(SsfEventTypes.CAEP_CREDENTIAL_CHANGE,
                complex(issSub("https://idp.example", "alice"), opaque("session-1"))));
        // the tokens of the other sessions are those of the old credential as well
        assertThat(isValid(token("alice", "session-2", NOW.minusSeconds(60)))).isFalse();
        assertThat(isValid(token("alice", "session-1", NOW.minusSeconds(60)))).isFalse();
        assertThat(isValid(token("alice", "session-3", NOW.plusSeconds(1)))).isTrue();
        assertThat(isValid(token("bob", "session-4", NOW.minusSeconds(60)))).isTrue();
    }

    @Test
    void userEventThatOnlyNamesASessionRevokesThatSession() {
        SsfTokenRevocationEventHandler handler = new SsfTokenRevocationEventHandler(this.store, List.of(),
                List.of("CaepCredentialChange"));
        handler.handle(event(SsfEventTypes.CAEP_CREDENTIAL_CHANGE, complex(null, opaque("session-1"))));
        assertThat(isValid(token("alice", "session-1", NOW.minusSeconds(60)))).isFalse();
        assertThat(isValid(token("alice", "session-2", NOW.minusSeconds(60)))).isTrue();
    }

    @Test
    void opaqueSubjectRevokesMatchingSessionAndSubject() {
        this.handler.handle(sessionRevoked(opaque("abc")));
        assertThat(isValid(token("alice", "abc", NOW.plusSeconds(60)))).isFalse();
        assertThat(isValid(token("abc", "session-1", NOW.minusSeconds(60)))).isFalse();
        assertThat(isValid(token("alice", "session-1", NOW.minusSeconds(60)))).isTrue();
    }

    @Test
    void revocationsAreScopedToTheIssuer() {
        this.handler.handle(sessionRevoked(complex(issSub("https://idp.example", "alice"), opaque("session-1"))));
        this.handler.handle(sessionRevoked(issSub("https://idp.example", "bob")));
        Token otherIssuer = new Token("https://other.example", "bob", "session-1", NOW.minusSeconds(60));
        assertThat(isValid(otherIssuer)).isTrue();
        assertThat(this.store.isRevoked("https://other.example", "session-1", null, null)).isFalse();
        assertThat(this.store.isRevoked(null, "session-1", "bob", NOW)).isFalse();
    }

    @Test
    void subjectOfAnIssuerTheTransmitterIsNotResponsibleForRevokesNothing() {
        this.handler.handle(sessionRevoked(issSub("https://other.example", "alice")));
        this.handler.handle(sessionRevoked(complex(issSub("https://other.example", "alice"), opaque("session-1"))));
        this.handler.handle(sessionRevoked(complex(issSub(ISSUER, "alice"),
                Map.of("format", "iss_sub", "iss", "https://other.example", "sub", "session-2"))));
        assertThat(this.store.getSubjectRevokedAt("https://other.example", "alice")).isNull();
        assertThat(this.store.isSessionRevoked("https://other.example", "session-1")).isFalse();
        assertThat(this.store.isSessionRevoked("https://other.example", "session-2")).isFalse();
        // and not at the transmitter instead
        assertThat(this.store.getSubjectRevokedAt(ISSUER, "alice")).isNull();
        assertThat(this.store.isSessionRevoked(ISSUER, "session-1")).isFalse();
        assertThat(this.store.isSessionRevoked(ISSUER, "session-2")).isFalse();
    }

    @Test
    void sessionIsRevokedAtTheIssuerOfItsUser() {
        this.handler.handle(sessionRevoked(complex(issSub("https://other.example", "alice"), opaque("session-1")),
                "https://other.example"));
        assertThat(this.store.isSessionRevoked("https://other.example", "session-1")).isTrue();
        assertThat(this.store.isSessionRevoked(ISSUER, "session-1")).isFalse();
        assertThat(isValid(token("alice", "session-1", NOW))).isTrue();
    }

    @Test
    void identifierOfAFurtherIssuerOfTheTransmitterIsRevokedAtThatIssuer() {
        this.handler.handle(sessionRevoked(issSub("https://other.example", "alice"), "https://other.example"));
        assertThat(this.store.getSubjectRevokedAt("https://other.example", "alice")).isEqualTo(NOW);
        assertThat(this.store.getSubjectRevokedAt(ISSUER, "alice")).isNull();
    }

    @Test
    void ignoresOtherEventsAndSubjectsWithoutSessionOrSubject() {
        this.handler.handle(event(SsfEventTypes.CAEP_CREDENTIAL_CHANGE, issSub("https://idp.example", "alice")));
        this.handler.handle(sessionRevoked(email("alice@example.com")));
        assertThat(isValid(token("alice", "session-1", NOW.minusSeconds(60)))).isTrue();
    }

    @Test
    void revocationsExpire() {
        this.store.revokeSession(ISSUER, "session-1");
        this.store.revokeSubject(ISSUER, "alice", NOW);
        this.clock.advance(Duration.ofMinutes(9));
        assertThat(this.store.isSessionRevoked(ISSUER, "session-1")).isTrue();
        assertThat(this.store.getSubjectRevokedAt(ISSUER, "alice")).isEqualTo(NOW);
        this.clock.advance(Duration.ofMinutes(2));
        assertThat(this.store.isSessionRevoked(ISSUER, "session-1")).isFalse();
        assertThat(this.store.getSubjectRevokedAt(ISSUER, "alice")).isNull();
    }

    @Test
    void expiredRevocationsAreRemovedNowAndThenNotWithEveryRevocation() {
        this.store.revokeSession(ISSUER, "session-1");
        this.store.revokeSubject(ISSUER, "alice", NOW);
        this.clock.advance(Duration.ofMinutes(10).minusSeconds(1));
        // goes through the revocations, none of which is expired yet
        this.store.revokeSession(ISSUER, "session-2");
        assertThat(this.store.size()).isEqualTo(3);

        // expired, and no longer answered, but a revocation right after another one does
        // not go through all of them again
        this.clock.advance(Duration.ofSeconds(2));
        this.store.revokeSession(ISSUER, "session-3");
        assertThat(this.store.isSessionRevoked(ISSUER, "session-1")).isFalse();
        assertThat(this.store.getSubjectRevokedAt(ISSUER, "alice")).isNull();
        assertThat(this.store.size()).isEqualTo(4);

        this.clock.advance(Duration.ofMinutes(1));
        this.store.revokeSession(ISSUER, "session-4");
        assertThat(this.store.size()).isEqualTo(3);
        assertThat(this.store.isSessionRevoked(ISSUER, "session-2")).isTrue();
    }

    /**
     * An expired revocation stays in memory until the next removal. It must not count for
     * a revocation that follows: the store would answer with a time of revocation that
     * had expired.
     */
    @Test
    void expiredRevocationThatWasNotRemovedYetDoesNotCountForARevocationThatFollows() {
        this.store.revokeSubject(ISSUER, "alice", NOW);
        this.clock.advance(Duration.ofMinutes(9).plusSeconds(30));
        // removes what is expired, nothing yet, and will not again for a minute
        this.store.revokeSession(ISSUER, "session-1");
        this.clock.advance(Duration.ofSeconds(31));
        assertThat(this.store.getSubjectRevokedAt(ISSUER, "alice")).isNull();
        assertThat(this.store.size()).isEqualTo(2);

        // an event of an earlier revocation, delivered late
        Instant earlier = NOW.minusSeconds(60);
        this.store.revokeSubject(ISSUER, "alice", earlier);
        assertThat(this.store.getSubjectRevokedAt(ISSUER, "alice")).isEqualTo(earlier);
        assertThat(this.store.isRevoked(ISSUER, null, "alice", NOW.minusSeconds(30))).isFalse();
        assertThat(this.store.isRevoked(ISSUER, null, "alice", earlier)).isTrue();
    }

    @Test
    void manyRevocationsAtOnceDoNotGoThroughAllRevocationsEachTime() {
        InMemorySsfTokenRevocationStore store = new InMemorySsfTokenRevocationStore(Duration.ofHours(1));
        long started = System.nanoTime();
        for (int i = 0; i < 200_000; i++) {
            store.revokeSession(ISSUER, "session-" + i);
        }
        // seconds to minutes when every revocation scans the ones before it
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));
        assertThat(store.size()).isEqualTo(200_000);
    }

    @Test
    void eventDeliveredLateDoesNotShortenMoreRecentRevocation() {
        this.store.revokeSubject(ISSUER, "alice", NOW);
        this.store.revokeSubject(ISSUER, "alice", NOW.minusSeconds(120));
        assertThat(this.store.getSubjectRevokedAt(ISSUER, "alice")).isEqualTo(NOW);
    }

    private boolean isValid(Token token) {
        return !this.store.isRevoked(token.issuer(), token.sessionId(), token.subject(), token.issuedAt());
    }

    private static Token token(String subject, String sessionId, Instant issuedAt) {
        return new Token(ISSUER, subject, sessionId, issuedAt);
    }

    private record Token(
            String issuer,
            String subject,
            String sessionId,
            Instant issuedAt
    ) {
    }

    private static SsfEventContext sessionRevoked(Map<String, Object> subjectId, String... subjectIssuers) {
        return event(SsfEventTypes.CAEP_SESSION_REVOKED, subjectId, subjectIssuers);
    }

    private static SsfEventContext event(String eventType, Map<String, Object> subjectId, String... subjectIssuers) {
        Map<String, Object> events = Map.of(eventType, Map.of("event_timestamp", NOW.getEpochSecond()));
        return new SsfEventContext(
                new SsfEventToken("jti-1", "https://idp.example", NOW, List.of(), events, subjectId, null, Map.of()),
                List.of(subjectIssuers));
    }

    private static final class MutableClock extends Clock {

        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            this.now = this.now.plus(duration);
        }

        @Override
        public Instant instant() {
            return this.now;
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

    }

}
