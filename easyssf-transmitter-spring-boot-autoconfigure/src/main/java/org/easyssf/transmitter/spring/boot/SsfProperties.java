package org.easyssf.transmitter.spring.boot;

import java.util.LinkedHashMap;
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
 * receiver binds the same properties with a class of its own, so that neither needs the
 * other; what the properties mean is in {@link SsfSettings} for both.
 */
@ConfigurationProperties("easyssf")
public class SsfProperties {

    /**
     * Families of event types of the application, or of a profile that is still a draft,
     * by the name they are referred to with: what the URIs of their event types start
     * with, ending in '/' or ':'. A family that is named here can be named where 'caep'
     * or 'risc' can, in 'easyssf.receiver.set-validation.event-max-age' for instance.
     */
    private final Map<String, String> eventFamilies = new LinkedHashMap<>();

    /**
     * Aliases for event type URIs, e.g. 'AcmeLogin: https://events.acme.example/login',
     * usable wherever an event type is named, by the receiver and by the transmitter.
     * They add to the built-in aliases of the SSF, CAEP, RISC and SCIM event types and
     * cannot redefine one.
     */
    private final Map<String, String> eventAliases = new LinkedHashMap<>();

    public Map<String, String> getEventFamilies() {
        return this.eventFamilies;
    }

    public Map<String, String> getEventAliases() {
        return this.eventAliases;
    }

    /**
     * @return these properties as the settings of the library
     */
    public SsfSettings toSettings() {
        return SsfSettings.builder().eventFamilies(this.eventFamilies).eventAliases(this.eventAliases).build();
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

}
