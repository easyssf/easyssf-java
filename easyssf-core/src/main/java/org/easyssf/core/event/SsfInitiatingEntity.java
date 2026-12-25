package org.easyssf.core.event;

/**
 * Who invoked an event, the {@code initiating_entity} of CAEP 1.0, section 2.
 */
public enum SsfInitiatingEntity {

    /**
     * An administrative action.
     */
    ADMIN("admin"),

    /**
     * An action of the end user.
     */
    USER("user"),

    /**
     * A policy evaluation.
     */
    POLICY("policy"),

    /**
     * A system or platform assertion.
     */
    SYSTEM("system");

    /**
     * The member of an event that says who invoked it.
     */
    public static final String CLAIM = "initiating_entity";

    private final String value;

    SsfInitiatingEntity(String value) {
        this.value = value;
    }

    /**
     * @return the value of the {@code initiating_entity} member
     */
    public String value() {
        return this.value;
    }

    /**
     * @param value the value of an {@code initiating_entity} member
     * @return the entity of that value, {@code null} if it is none of them: a transmitter
     * may send what CAEP does not define
     */
    public static SsfInitiatingEntity from(Object value) {
        for (SsfInitiatingEntity entity : values()) {
            if (entity.value.equals(value)) {
                return entity;
            }
        }
        return null;
    }

    @Override
    public String toString() {
        return this.value;
    }

}
