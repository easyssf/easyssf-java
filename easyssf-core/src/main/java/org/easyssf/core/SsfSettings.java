package org.easyssf.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.easyssf.core.event.SsfEventFamily;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.support.SsfAssert;

/**
 * What an application settles once for all of easyssf in it, for its receiver and its
 * transmitter alike: so far the event types of its own, the
 * {@link SsfEventFamily#register families} and {@link SsfEventTypes#registerAlias
 * aliases}. Immutable.
 *
 * <p>
 * An integration reads these settings from its configuration where it is not the one of a
 * receiver or of a transmitter, the Spring Boot starters at {@code easyssf.*}, and
 * {@link #apply() applies} them before anything resolves an event type. Applying them
 * twice, by the receiver and by the transmitter of one application for instance, is the
 * same as applying them once.
 */
public final class SsfSettings {

    private final Map<String, EventFamily> eventFamilies;

    private final Map<String, String> eventAliases;

    private SsfSettings(Builder builder) {
        this.eventFamilies = Collections.unmodifiableMap(new LinkedHashMap<>(builder.eventFamilies));
        this.eventAliases = Collections.unmodifiableMap(new LinkedHashMap<>(builder.eventAliases));
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * A family of event types of the application.
     *
     * @param namespace what the URIs of its event types begin with
     * @param eventTypes the names of its event types, as they end their URIs; each gets
     * the alias {@link SsfEventFamily#aliasOf(String)} makes of it
     */
    public record EventFamily(
            String namespace,
            List<String> eventTypes
    ) {

        public EventFamily {
            eventTypes = (eventTypes != null) ? List.copyOf(eventTypes) : List.of();
        }

    }

    /**
     * @return the families of event types of the application by their name
     */
    public Map<String, EventFamily> eventFamilies() {
        return this.eventFamilies;
    }

    /**
     * @return the aliases of event types of the application: their URIs by the alias
     */
    public Map<String, String> eventAliases() {
        return this.eventAliases;
    }

    /**
     * Makes the settings those of the application: registers the families, then the
     * aliases, in the order they were given. What is registered with the same value
     * already is left as it is.
     * @throws SsfSettingsException for the first setting that is refused, a family with
     * the name or the namespace of another or an alias that is taken for instance; what
     * came before it stays registered
     */
    public void apply() {
        this.eventFamilies.forEach((name, family) -> {
            SsfEventFamily registered;
            try {
                registered = SsfEventFamily.register(name, family.namespace());
            }
            catch (IllegalArgumentException ex) {
                throw new SsfSettingsException(SsfSettingsException.Setting.EVENT_FAMILY, name, family.namespace(),
                        ex.getMessage());
            }
            for (String eventType : family.eventTypes()) {
                try {
                    registered.registerEventTypes(eventType);
                }
                catch (IllegalArgumentException ex) {
                    // the entry is the family, what was refused is one of its event types
                    throw new SsfSettingsException(SsfSettingsException.Setting.EVENT_FAMILY, name, eventType,
                            ex.getMessage());
                }
            }
        });
        this.eventAliases.forEach((alias, uri) -> {
            try {
                SsfEventTypes.registerAlias(alias, uri);
            }
            catch (IllegalArgumentException ex) {
                throw new SsfSettingsException(SsfSettingsException.Setting.EVENT_ALIAS, alias, uri, ex.getMessage());
            }
        });
    }

    @Override
    public String toString() {
        return "SsfSettings[eventFamilies=" + this.eventFamilies + ", eventAliases=" + this.eventAliases + "]";
    }

    /**
     * Builds {@link SsfSettings}. Whether a family or an alias can be registered is told
     * by {@link SsfSettings#apply()}, as it depends on what is registered then.
     */
    public static final class Builder {

        private final Map<String, EventFamily> eventFamilies = new LinkedHashMap<>();

        private final Map<String, String> eventAliases = new LinkedHashMap<>();

        private Builder() {
        }

        /**
         * @param name the name a configuration refers to the family by
         * @param namespace what the event type URIs of the family begin with
         * @see SsfEventFamily#register(String, String)
         */
        public Builder eventFamily(String name, String namespace) {
            return eventFamily(name, namespace, List.of());
        }

        /**
         * @param name the name a configuration refers to the family by
         * @param namespace what the event type URIs of the family begin with
         * @param eventTypes the names of its event types, as they end their URIs
         * @see SsfEventFamily#registerEventTypes(java.util.Collection)
         */
        public Builder eventFamily(String name, String namespace, List<String> eventTypes) {
            SsfAssert.notNull(name, "name must not be null");
            this.eventFamilies.put(name, new EventFamily(namespace, eventTypes));
            return this;
        }

        /**
         * @param eventFamilies families by their name, added to the ones given before;
         * {@code null} for none
         */
        public Builder eventFamilies(Map<String, String> eventFamilies) {
            if (eventFamilies != null) {
                eventFamilies.forEach((name, namespace) -> eventFamily(name, namespace));
            }
            return this;
        }

        /**
         * @param alias the alias
         * @param uri the event type URI it stands for
         * @see SsfEventTypes#registerAlias(String, String)
         */
        public Builder eventAlias(String alias, String uri) {
            SsfAssert.notNull(alias, "alias must not be null");
            this.eventAliases.put(alias, uri);
            return this;
        }

        /**
         * @param eventAliases event type URIs by their alias, added to the ones given
         * before; {@code null} for none
         */
        public Builder eventAliases(Map<String, String> eventAliases) {
            if (eventAliases != null) {
                eventAliases.forEach(this::eventAlias);
            }
            return this;
        }

        public SsfSettings build() {
            return new SsfSettings(this);
        }

    }

}
