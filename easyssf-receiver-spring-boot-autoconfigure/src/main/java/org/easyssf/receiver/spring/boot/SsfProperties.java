package org.easyssf.receiver.spring.boot;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.easyssf.core.SsfSettings;
import org.easyssf.core.SsfSettingsException;
import org.easyssf.core.event.SsfEventFamily;
import org.easyssf.core.event.SsfEventTypes;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;

/**
 * Configuration properties at {@code easyssf.*}: the {@link SsfSettings settings} of the
 * library that are the same for the receiver and the transmitter of an application. So
 * far that is the event types of the application, as {@link SsfEventFamily} and
 * {@link SsfEventTypes} keep what is registered once for both. The starter of the
 * transmitter binds the same properties with a class of its own, so that neither needs
 * the other; what the properties mean is in {@link SsfSettings} for both.
 */
@ConfigurationProperties("easyssf")
public class SsfProperties {

    /**
     * Families of event types of the application, or of a profile that is still a draft,
     * by the name they are referred to with. A family that is named here can be named
     * where 'caep' or 'risc' can: for the age of its SETs, and for all its event types
     * where event types are listed.
     */
    private final Map<String, EventFamily> eventFamilies = new LinkedHashMap<>();

    /**
     * Aliases for event type URIs, e.g. 'AcmeLogin: https://events.acme.example/login',
     * usable wherever an event type is named, by the receiver and by the transmitter.
     * They add to the built-in aliases of the SSF, CAEP, RISC and SCIM event types and
     * cannot redefine one.
     */
    private final Map<String, String> eventAliases = new LinkedHashMap<>();

    public Map<String, EventFamily> getEventFamilies() {
        return this.eventFamilies;
    }

    public Map<String, String> getEventAliases() {
        return this.eventAliases;
    }

    /**
     * @return these properties as the settings of the library
     */
    public SsfSettings toSettings() {
        SsfSettings.Builder settings = SsfSettings.builder().eventAliases(this.eventAliases);
        this.eventFamilies
            .forEach((name, family) -> settings.eventFamily(name, family.getNamespace(), family.getEventTypes()));
        return settings.build();
    }

    /**
     * {@link SsfSettings#apply() Applies} the settings, which has to happen before a bean
     * resolves an event type or reads a property that names a family. What is applied
     * already with the same value, by the other starter for instance, is left as it is.
     * @throws InvalidConfigurationPropertyValueException for what the library refuses,
     * said with the name of its property
     */
    public void apply() {
        try {
            toSettings().apply();
        }
        catch (SsfSettingsException ex) {
            String property = switch (ex.setting()) {
                case EVENT_FAMILY -> "easyssf.event-families." + ex.name();
                case EVENT_ALIAS -> "easyssf.event-aliases." + ex.name();
            };
            throw new InvalidConfigurationPropertyValueException(property, ex.value(), ex.getMessage());
        }
    }

    /**
     * A family of event types: 'namespace' and 'event-types', or the namespace alone as
     * the value of the family.
     */
    public static class EventFamily {

        /**
         * What the URIs of the event types of the family start with, ending in '/' or
         * ':'.
         */
        private String namespace;

        /**
         * The event types of the family, each by what follows the namespace in its URI,
         * 'workload-disabled' for instance. Each gets an alias, the name of the family
         * and its own in Pascal case ('WiseWorkloadDisabled'), and all of them are named
         * together by the name of the family where event types are listed.
         */
        private List<String> eventTypes = new ArrayList<>();

        public EventFamily() {
        }

        /**
         * A family that is given by its namespace alone:
         * 'easyssf.event-families.wise=https://...'.
         */
        public EventFamily(String namespace) {
            this.namespace = namespace;
        }

        public String getNamespace() {
            return this.namespace;
        }

        public void setNamespace(String namespace) {
            this.namespace = namespace;
        }

        public List<String> getEventTypes() {
            return this.eventTypes;
        }

        public void setEventTypes(List<String> eventTypes) {
            this.eventTypes = eventTypes;
        }

    }

}
