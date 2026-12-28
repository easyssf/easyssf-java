package org.easyssf.receiver.session;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.easyssf.core.event.SsfEventToken;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.event.SsfSubject;
import org.easyssf.receiver.event.SsfEventContext;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.easyssf.core.event.SsfSubjectIdentifiers.complex;
import static org.easyssf.core.event.SsfSubjectIdentifiers.email;
import static org.easyssf.core.event.SsfSubjectIdentifiers.issSub;
import static org.easyssf.core.event.SsfSubjectIdentifiers.opaque;
import static org.easyssf.core.event.SsfSubjectIdentifiers.scim;

class SsfSessionTerminationEventHandlerTests {

    private final List<SsfSubject> terminated = new ArrayList<>();

    private final List<Set<String>> issuers = new ArrayList<>();

    private final SsfSessionTerminationEventHandler handler = new SsfSessionTerminationEventHandler(
            new SsfSessionTerminator() {

                @Override
                public int terminateSessions(SsfSubject subject) {
                    throw new AssertionError("sessions are terminated within the issuers of the transmitter");
                }

                @Override
                public int terminateSessions(SsfSubject subject, Set<String> issuers) {
                    SsfSessionTerminationEventHandlerTests.this.terminated.add(subject);
                    SsfSessionTerminationEventHandlerTests.this.issuers.add(issuers);
                    return 1;
                }

            }, List.of("CaepSessionRevoked"), List.of("CaepCredentialChange", "ScimProvDeactivate", "ScimProvDelete"));

    @Test
    void subjectOfAnIssuerTheTransmitterIsNotResponsibleForTerminatesNothing() {
        this.handler.handle(context(SsfEventTypes.CAEP_SESSION_REVOKED, issSub("https://other.example", "alice")));
        this.handler.handle(context(SsfEventTypes.CAEP_SESSION_REVOKED,
                complex(issSub("https://other.example", "alice"), opaque("session-1"))));
        this.handler.handle(context(SsfEventTypes.CAEP_CREDENTIAL_CHANGE,
                complex(issSub("https://other.example", "alice"), opaque("session-1"))));
        assertThat(this.terminated).isEmpty();
    }

    @Test
    void sessionsAreTerminatedWithinTheIssuersOfTheTransmitter() {
        this.handler.handle(context(SsfEventTypes.CAEP_SESSION_REVOKED, email("alice@example.com")));
        assertThat(this.issuers).containsExactly(Set.of("https://idp.example"));
    }

    @Test
    void subjectOfAFurtherIssuerOfTheTransmitterTerminatesItsSessions() {
        this.handler.handle(
                new SsfEventContext(token(SsfEventTypes.CAEP_SESSION_REVOKED, issSub("https://other.example", "alice")),
                        List.of("https://other.example")));
        assertThat(this.terminated).hasSize(1);
        assertThat(this.issuers).containsExactly(Set.of("https://idp.example", "https://other.example"));
    }

    @Test
    void terminatorThatDoesNotKnowIssuersIsStillCalled() {
        List<SsfSubject> terminated = new ArrayList<>();
        SsfSessionTerminationEventHandler handler = new SsfSessionTerminationEventHandler((subject) -> {
            terminated.add(subject);
            return 1;
        }, List.of("CaepSessionRevoked"), List.of());
        handler.handle(context(SsfEventTypes.CAEP_SESSION_REVOKED, issSub("https://other.example", "alice")));
        assertThat(terminated).isEmpty();
        handler.handle(context(SsfEventTypes.CAEP_SESSION_REVOKED, issSub("https://idp.example", "alice")));
        assertThat(terminated).hasSize(1);
    }

    @Test
    void eventThatIsOnlyLoggedEndsNoSession() {
        List<SsfSubject> terminated = new ArrayList<>();
        SsfSessionTerminationEventHandler handler = SsfSessionTerminationEventHandler.builder((subject) -> {
            terminated.add(subject);
            return 1;
        }).loggedEventTypes(List.of("CaepSessionRevoked")).build();
        handler.handle(context(SsfEventTypes.CAEP_SESSION_REVOKED, issSub("https://idp.example", "alice")));
        assertThat(terminated).isEmpty();
    }

    @Test
    void eventThatAsksForANewLoginIsNotActedOnForASubjectOfAnotherIssuer() {
        List<SsfSubject> asked = new ArrayList<>();
        SsfSessionTerminationEventHandler handler = SsfSessionTerminationEventHandler
            .builder(reauthenticating(asked, new ArrayList<>()))
            .reauthenticationEventTypes(List.of("CaepCredentialChange"))
            .build();
        handler.handle(context(SsfEventTypes.CAEP_CREDENTIAL_CHANGE, issSub("https://other.example", "alice")));
        assertThat(asked).isEmpty();
    }

    @Test
    void eventThatAsksForANewLoginEndsNoSession() {
        List<SsfSubject> asked = new ArrayList<>();
        List<SsfSubject> terminated = new ArrayList<>();
        SsfSessionTerminationEventHandler handler = SsfSessionTerminationEventHandler
            .builder(reauthenticating(asked, terminated))
            .reauthenticationEventTypes(List.of("CaepCredentialChange"))
            .build();
        handler.handle(context(SsfEventTypes.CAEP_CREDENTIAL_CHANGE, issSub("https://idp.example", "alice")));
        assertThat(asked).hasSize(1);
        assertThat(terminated).isEmpty();
    }

    @Test
    void terminatorThatCannotTakeTheLoginOutOfASessionEndsIt() {
        List<SsfSubject> terminated = new ArrayList<>();
        SsfSessionTerminationEventHandler handler = SsfSessionTerminationEventHandler.builder((subject) -> {
            terminated.add(subject);
            return 1;
        }).reauthenticationEventTypes(List.of("CaepCredentialChange")).build();
        handler.handle(context(SsfEventTypes.CAEP_CREDENTIAL_CHANGE, issSub("https://idp.example", "alice")));
        // nobody stays logged in who should not
        assertThat(terminated).hasSize(1);
    }

    private static SsfSessionTerminator reauthenticating(List<SsfSubject> asked, List<SsfSubject> terminated) {
        return new SsfSessionTerminator() {

            @Override
            public int terminateSessions(SsfSubject subject) {
                terminated.add(subject);
                return 1;
            }

            @Override
            public int requireAuthentication(SsfSubject subject, Set<String> issuers) {
                asked.add(subject);
                return 1;
            }

        };
    }

    @Test
    void sessionEventTerminatesTheSessionNamed() {
        this.handler.handle(context(SsfEventTypes.CAEP_SESSION_REVOKED,
                complex(issSub("https://idp.example", "alice"), opaque("session-1"))));
        assertThat(this.terminated).hasSize(1);
        assertThat(this.terminated.get(0).sessionId()).isEqualTo("session-1");
    }

    @Test
    void userEventTerminatesAllSessionsOfTheUser() {
        this.handler.handle(context(SsfEventTypes.CAEP_CREDENTIAL_CHANGE, issSub("https://idp.example", "alice")));
        assertThat(this.terminated).hasSize(1);
        assertThat(this.terminated.get(0).sessionId()).isNull();
        assertThat(this.terminated.get(0).subject()).isEqualTo("alice");
    }

    @Test
    void userEventThatNamesASessionTerminatesThatSessionAndAllSessionsOfTheUser() {
        // the session by itself: a receiver that does not find the user of the event
        // in it would otherwise leave open the one session the transmitter names
        this.handler.handle(context(SsfEventTypes.CAEP_CREDENTIAL_CHANGE,
                complex(issSub("https://idp.example", "alice"), opaque("session-1"))));
        assertThat(this.terminated).hasSize(2);
        assertThat(this.terminated.get(0).sessionId()).isEqualTo("session-1");
        assertThat(this.terminated.get(1).sessionId()).isNull();
        assertThat(this.terminated.get(1).subject()).isEqualTo("alice");
    }

    @Test
    void userEventThatNamesASessionAndNoUserTerminatesThatSession() {
        // nothing says whose session it is: ending no session would leave open the one
        // the transmitter revoked
        this.handler
            .handle(context(SsfEventTypes.CAEP_CREDENTIAL_CHANGE, complex(Map.of("session", opaque("session-1")))));
        assertThat(this.terminated).hasSize(1);
        assertThat(this.terminated.get(0).sessionId()).isEqualTo("session-1");
        assertThat(this.terminated.get(0).hasUser()).isFalse();
    }

    @Test
    void eventTypeOfBothListsTerminatesTheSessionAndTheSessionsOfTheUserOnceEach() {
        List<SsfSubject> ended = new ArrayList<>();
        SsfSessionTerminationEventHandler both = new SsfSessionTerminationEventHandler((subject) -> {
            ended.add(subject);
            return 1;
        }, List.of("CaepSessionRevoked"), List.of("CaepSessionRevoked"));
        // the session, where nothing says whose it is
        both.handle(context(SsfEventTypes.CAEP_SESSION_REVOKED, complex(Map.of("session", opaque("session-1")))));
        assertThat(ended).hasSize(1);
        assertThat(ended.get(0).sessionId()).isEqualTo("session-1");
        // the session and all sessions of the user, as until 0.9.0: the session also
        // where the receiver does not find the user of the event in it
        ended.clear();
        both.handle(context(SsfEventTypes.CAEP_SESSION_REVOKED,
                complex(issSub("https://idp.example", "alice"), opaque("session-1"))));
        assertThat(ended).hasSize(2);
        assertThat(ended.get(0).sessionId()).isEqualTo("session-1");
        assertThat(ended.get(1).sessionId()).isNull();
        assertThat(ended.get(1).subject()).isEqualTo("alice");
    }

    @Test
    void scimDeactivateAndDeleteTerminateTheSessionsOfTheResource() {
        this.handler.handle(context(SsfEventTypes.SCIM_PROV_DEACTIVATE, scim("/Users/2b2f880a", "alice")));
        this.handler.handle(context(SsfEventTypes.SCIM_PROV_DELETE, scim("/Users/2b2f880a")));
        this.handler.handle(context(SsfEventTypes.SCIM_PROV_ACTIVATE, scim("/Users/2b2f880a")));
        assertThat(this.terminated).hasSize(2)
            .allSatisfy((subject) -> assertThat(subject.userIdentifier().isScim()).isTrue());
    }

    @Test
    void eventWithoutSubjectTerminatesNothing() {
        this.handler.handle(context(SsfEventTypes.SCIM_PROV_DEACTIVATE, null));
        assertThat(this.terminated).isEmpty();
    }

    private static SsfEventContext context(String eventType, Map<String, Object> subjectId) {
        return new SsfEventContext(token(eventType, subjectId));
    }

    private static SsfEventToken token(String eventType, Map<String, Object> subjectId) {
        return new SsfEventToken("jti-1", "https://idp.example", Instant.parse("2026-10-04T10:00:00Z"), List.of(),
                Map.of(eventType, Map.of()), subjectId, null, Map.of());
    }

}
