package org.easyssf.receiver.spring.boot;

import org.easyssf.receiver.session.SsfSessionTerminator;
import org.easyssf.receiver.spring.boot.oidcclient.HttpSessionSsfSessionTerminator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.SessionRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.issSub;

/**
 * The sessions of Spring Session in Redis with the repository Spring Boot configures by
 * default, which does not find sessions by principal name: the starter says so on
 * startup, and an event does not end the sessions. This is the limit the README
 * describes, kept here so that it is noticed when it changes.
 */
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(classes = SpringSessionIntegrationTests.SpringSessionApplication.class,
        webEnvironment = WebEnvironment.RANDOM_PORT)
class SpringSessionRedisDefaultIntegrationTests extends AbstractSpringSessionRedisTests {

    @Autowired
    private SsfSessionTerminator sessionTerminator;

    @Autowired
    private SessionRepository<?> sessionRepository;

    @Test
    void sessionsOfARepositoryWithoutIndexAreWarnedAboutAndNotTerminated(CapturedOutput output) throws Exception {
        assertThat(this.sessionRepository).isNotInstanceOf(FindByIndexNameSessionRepository.class);
        assertThat(this.sessionTerminator).isInstanceOf(HttpSessionSsfSessionTerminator.class);
        assertThat(output.getAll()).contains("does not find them by principal name")
            .contains("spring.session.data.redis.repository-type=indexed");

        String session = login("alice", "sid-1", transmitter.issuer());
        assertThat(push(transmitter.set("CaepSessionRevoked", issSub(transmitter.issuer(), "alice"))).statusCode())
            .isEqualTo(202);
        assertThat(get("/me", session).body()).isEqualTo("alice");
    }

}
