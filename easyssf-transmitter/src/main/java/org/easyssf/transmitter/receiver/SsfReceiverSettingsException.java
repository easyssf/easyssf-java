package org.easyssf.transmitter.receiver;

/**
 * A receiver is configured in a way that cannot be: names the receiver and which of its
 * settings is wrong, so that an integration can say it with the name the setting has in
 * its configuration.
 */
public class SsfReceiverSettingsException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    private final String receiver;

    private final Setting setting;

    private final String value;

    public SsfReceiverSettingsException(String receiver, Setting setting, String message) {
        this(receiver, setting, null, message);
    }

    /**
     * @param value the value the setting has and that is wrong, {@code null} if it has
     * none or it is not to be shown; see {@link #value()}
     */
    public SsfReceiverSettingsException(String receiver, Setting setting, String value, String message) {
        super(message);
        this.receiver = receiver;
        this.setting = setting;
        this.value = value;
    }

    /**
     * @return the name of the receiver, {@code null} for what is wrong with the receivers
     * as a whole
     */
    public String receiver() {
        return this.receiver;
    }

    /**
     * @return the setting that is wrong
     */
    public Setting setting() {
        return this.setting;
    }

    /**
     * The value that is wrong, where the setting has one: an integration reads a setting
     * from more than one place, the issuer of a receiver from the receiver or from the
     * client registration it names, and cannot tell from its own configuration alone
     * whether a setting is missing or which value was refused.
     * @return the value, {@code null} for a setting that is missing and where the value
     * is not said
     */
    public String value() {
        return this.value;
    }

    /**
     * The settings of a receiver that can be wrong. An integration maps each onto the
     * name the setting has in its configuration, with a {@code switch} that names them
     * all: a value that is added here does not compile there until it has a name, which
     * is wanted, and makes a new value a change every integration has to follow.
     */
    public enum Setting {

        /** what the receiver may do */
        ACCESS,

        /** its fixed access token */
        ACCESS_TOKEN,

        /** the client it is */
        CLIENT_ID,

        /** the version of the protocol it speaks */
        PROFILE,

        /**
         * the issuer of the authorization server whose client it is: not named, or no URL
         * of an authorization server, which the message says
         */
        ISSUER,

        /**
         * where the metadata of that authorization server is, which follows from its
         * issuer: named when the issuer is known and its metadata is at no URL that may
         * be called
         */
        METADATA_URI,

        /** where the keys of that authorization server are */
        JWK_SET_URI,

        /** that its access tokens are introspected at all */
        INTROSPECTION,

        /** the introspection endpoint */
        INTROSPECTION_URI,

        /** the client the introspection endpoint is called as */
        INTROSPECTION_CLIENT_ID,

        /** the secret of that client */
        INTROSPECTION_CLIENT_SECRET

    }

}
