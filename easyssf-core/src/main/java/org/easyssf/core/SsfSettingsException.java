package org.easyssf.core;

/**
 * A setting of {@link SsfSettings} that cannot be: names the setting and its entry, so
 * that an integration can say it with the name the setting has in its configuration.
 */
public class SsfSettingsException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    private final Setting setting;

    private final String name;

    private final String value;

    public SsfSettingsException(Setting setting, String name, String value, String message) {
        super(message);
        this.setting = setting;
        this.name = name;
        this.value = value;
    }

    /**
     * @return the setting that is wrong
     */
    public Setting setting() {
        return this.setting;
    }

    /**
     * @return which entry of the setting is wrong: the name of the family, the alias
     */
    public String name() {
        return this.name;
    }

    /**
     * @return the value that was refused: the namespace of the family, the URI of the
     * alias
     */
    public String value() {
        return this.value;
    }

    /**
     * The settings that can be wrong. An integration maps each onto the name the setting
     * has in its configuration, with a {@code switch} that names them all: a value that
     * is added here does not compile there until it has a name, which is wanted.
     */
    public enum Setting {

        /** a family of event types, by its name */
        EVENT_FAMILY,

        /** an alias of an event type */
        EVENT_ALIAS

    }

}
