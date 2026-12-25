package org.easyssf.core.event;

import java.util.Map;

/**
 * One event of a SET (RFC 8417, section 2.2): its type and the members that go with it.
 * What the event families have in common, so that an event can be published or handled
 * without knowing its family: {@link org.easyssf.core.caep.SsfCaepEvent},
 * {@link org.easyssf.core.risc.SsfRiscEvent}, {@link org.easyssf.core.scim.SsfScimEvent},
 * the events about a stream itself, {@link org.easyssf.core.stream.SsfStreamEvent}, and
 * {@link SsfGenericEvent} for every other type.
 *
 * <p>
 * The subject of an event is not part of it: SSF 1.0 names it once for the SET
 * ({@code sub_id}).
 */
public interface SsfEvent {

    /**
     * @return the event type, a URI
     */
    String eventType();

    /**
     * @return the members of the event, the value of its type in the {@code events} claim
     */
    Map<String, Object> payload();

    /**
     * @return the alias of the event type, such as {@code CaepSessionRevoked};
     * {@code null} for a type that has none
     */
    default String alias() {
        String alias = SsfEventTypes.aliasOf(eventType());
        return alias.equals(eventType()) ? null : alias;
    }

    /**
     * @return who invoked the event, the {@code initiating_entity} of CAEP 1.0, section
     * 2, which events of other families may carry as well; {@code null} if the event does
     * not say, or says something else than CAEP knows
     */
    default SsfInitiatingEntity initiator() {
        return SsfInitiatingEntity.from(payload().get(SsfInitiatingEntity.CLAIM));
    }

}
