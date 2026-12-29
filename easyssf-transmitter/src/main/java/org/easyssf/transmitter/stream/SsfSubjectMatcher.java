package org.easyssf.transmitter.stream;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.easyssf.core.event.SsfSubject;
import org.easyssf.core.event.SsfSubjectIdentifier;
import org.easyssf.core.event.SsfSubjectIdentifiers;
import org.easyssf.core.support.SsfAssert;

/**
 * Says which subjects a receiver may have added to or removed from its stream that stand
 * for the subject of an event, besides that subject itself: a group for its members, a
 * tenant for its users, a trust domain for its workloads. SSF 1.0 matches a subject with
 * itself, and a complex subject with its members (section 8.1.3.1), which the transmitter
 * does without being told; what else counts is the application's to say.
 *
 * <p>
 * A matcher does not compare: it names the subjects, and the transmitter asks the
 * {@link SsfStreamSubjectStore} for the streams that registered one of them, as it does
 * for the subject of the event. So a rule costs one more look-up key for every subject it
 * names and nothing for every stream, and a store never has to match. With
 * {@code default_subjects} {@code NONE} a stream that added one of the subjects gets the
 * event; with {@code ALL} a stream that removed one of them does not.
 */
@FunctionalInterface
public interface SsfSubjectMatcher {

    /**
     * A subject is matched with itself and nothing else: SSF 1.0 as it is.
     */
    SsfSubjectMatcher EXACT = (subject) -> List.of();

    /**
     * @param subject the subject of an event
     * @return the subject identifiers that stand for it, as a receiver would have
     * registered them; empty if there are none. The subject itself needs not be among
     * them
     */
    List<Map<String, Object>> standingFor(SsfSubject subject);

    /**
     * A {@code uri} subject without a path stands for every {@code uri} subject under it:
     * the origin, a scheme and an authority, as the subject of a trust domain is written
     * ({@code wimse://trust.example.com} for
     * {@code wimse://trust.example.com/workload/payment}), with and without a slash at
     * its end. Nothing stands for a subject of another format, a URI without an
     * authority, or one that is an origin itself; a path prefix
     * ({@code wimse://trust.example.com/workload}) stands for nothing, and a {@code uri}
     * member of a complex subject is not looked at.
     */
    static SsfSubjectMatcher uriOrigin() {
        return (subject) -> {
            if (!SsfSubjectIdentifier.URI.equals(subject.raw().get("format"))
                    || !(subject.raw().get("uri") instanceof String value)) {
                return List.of();
            }
            URI uri;
            try {
                uri = new URI(value);
            }
            catch (URISyntaxException ex) {
                return List.of();
            }
            String path = uri.getRawPath();
            if (uri.getScheme() == null || uri.getRawAuthority() == null || path == null || path.isEmpty()
                    || path.equals("/")) {
                return List.of();
            }
            String origin = uri.getScheme() + "://" + uri.getRawAuthority();
            return List.of(SsfSubjectIdentifiers.uri(origin), SsfSubjectIdentifiers.uri(origin + "/"));
        };
    }

    /**
     * @return a matcher for which a subject stands for another if it does for one of the
     * given ones
     */
    static SsfSubjectMatcher anyOf(List<SsfSubjectMatcher> matchers) {
        SsfAssert.notNull(matchers, "matchers must not be null");
        List<SsfSubjectMatcher> all = List.copyOf(matchers);
        if (all.size() == 1) {
            return all.get(0);
        }
        return (subject) -> {
            List<Map<String, Object>> standingFor = new ArrayList<>();
            for (SsfSubjectMatcher matcher : all) {
                List<Map<String, Object>> subjects = matcher.standingFor(subject);
                if (subjects != null) {
                    standingFor.addAll(subjects);
                }
            }
            return standingFor;
        };
    }

}
