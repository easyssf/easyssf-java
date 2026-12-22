package org.easyssf.receiver.spring.boot;

import org.easyssf.receiver.session.SsfSessionTerminator;
import org.easyssf.receiver.spring.boot.oidcclient.SpringSessionSsfSessionTerminator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.session.SessionRepository;
import org.springframework.session.data.redis.RedisIndexedSessionRepository;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.complex;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.email;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.issSub;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.opaque;

/**
 * The sessions of Spring Session in Redis, with the repository that finds sessions by
 * principal name ({@code spring.session.data.redis.repository-type=indexed}): an event
 * ends them in Redis.
 */
@SpringBootTest(classes = SpringSessionIntegrationTests.SpringSessionApplication.class,
        webEnvironment = WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = "spring.session.data.redis.repository-type=indexed")
class SpringSessionRedisIndexedIntegrationTests extends AbstractSpringSessionRedisTests {

    @Autowired
    private SsfSessionTerminator sessionTerminator;

    @Autowired
    private SessionRepository<?> sessionRepository;

    @Test
    void sessionsAreKeptInRedisAndTerminatedThere() throws Exception {
        assertThat(this.sessionRepository).isInstanceOf(RedisIndexedSessionRepository.class);
        assertThat(this.sessionTerminator).isInstanceOf(SpringSessionSsfSessionTerminator.class);
        String session = login("alice", "sid-1", transmitter.issuer());
        assertThat(get("/me", session).body()).isEqualTo("alice");
        assertThat(sessionsOf("alice")).isEqualTo(1);

        assertThat(push(transmitter.set("CaepSessionRevoked", issSub(transmitter.issuer(), "alice"))).statusCode())
            .isEqualTo(202);

        assertThat(sessionsOf("alice")).isZero();
        assertThat(get("/me", session).statusCode()).isEqualTo(302);
    }

    @Test
    void sessionRevokedEventEndsThatSessionOfTheUserOnly() throws Exception {
        String revoked = login("bob", "sid-2", transmitter.issuer());
        String otherSession = login("bob", "sid-3", transmitter.issuer());
        String otherUser = login("carol", "sid-2", transmitter.issuer());

        assertThat(push(
                transmitter.set("CaepSessionRevoked", complex(issSub(transmitter.issuer(), "bob"), opaque("sid-2"))))
            .statusCode()).isEqualTo(202);

        assertThat(get("/me", revoked).statusCode()).isEqualTo(302);
        assertThat(get("/me", otherSession).body()).isEqualTo("bob");
        assertThat(get("/me", otherUser).body()).isEqualTo("carol");
        assertThat(sessionsOf("bob")).isEqualTo(1);
    }

    @Test
    void userOfAnotherIssuerAndSubjectWithoutPrincipalNameKeepTheirSessions() throws Exception {
        String elsewhere = login("dave", "sid-4", "https://other.example");
        String here = login("erin", "sid-5", transmitter.issuer());

        assertThat(push(transmitter.set("CaepSessionRevoked", issSub(transmitter.issuer(), "dave"))).statusCode())
            .isEqualTo(202);
        assertThat(push(transmitter.set("CaepSessionRevoked", opaque("dave"))).statusCode()).isEqualTo(202);
        // Redis has no index for an email address or a session identifier either
        assertThat(push(transmitter.set("CaepSessionRevoked", email("erin@example.com"))).statusCode()).isEqualTo(202);
        assertThat(push(transmitter.set("CaepSessionRevoked", opaque("sid-5"))).statusCode()).isEqualTo(202);

        assertThat(get("/me", elsewhere).body()).isEqualTo("dave");
        assertThat(get("/me", here).body()).isEqualTo("erin");
    }

    private int sessionsOf(String principalName) {
        return ((RedisIndexedSessionRepository) this.sessionRepository).findByPrincipalName(principalName).size();
    }

}
