package org.easyssf.core;

import java.util.Collections;
import java.util.LinkedHashMap;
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

    private final Map<String, String> eventFamilies;

    private final Map<String, String> eventAliases;

    private SsfSettings(Builder builder) {
        this.eventFamilies = Collections.unmodifiableMap(new LinkedHashMap<>(builder.eventFamilies));
        this.eventAliases = Collections.unmodifiableMap(new LinkedHashMap<>(builder.eventAliases));
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * @return the families of event types of the application by their name: what the URIs
     * of their event types begin with
     */
    public Map<String, String> eventFamilies() {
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
        this.eventFamilies.forEach((name, namespace) -> {
            try {
                SsfEventFamily.register(name, namespace);
            }
            catch (IllegalArgumentException ex) {
                throw new SsfSettingsException(SsfSettingsException.Setting.EVENT_FAMILY, name, namespace,
                        ex.getMessage());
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

        private final Map<String, String> eventFamilies = new LinkedHashMap<>();

        private final Map<String, String> eventAliases = new LinkedHashMap<>();

        private Builder() {
        }

        /**
         * @param name the name a configuration refers to the family by
         * @param namespace what the event type URIs of the family begin with
         * @see SsfEventFamily#register(String, String)
         */
        public Builder eventFamily(String name, String namespace) {
            SsfAssert.notNull(name, "name must not be null");
            this.eventFamilies.put(name, namespace);
            return this;
        }

        /**
         * @param eventFamilies families by their name, added to the ones given before;
         * {@code null} for none
         */
        public Builder eventFamilies(Map<String, String> eventFamilies) {
            if (eventFamilies != null) {
                eventFamilies.forEach(this::eventFamily);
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
