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

    public SsfReceiverSettingsException(String receiver, Setting setting, String message) {
        super(message);
        this.receiver = receiver;
        this.setting = setting;
    }

    /**
     * @return the name of the receiver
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
     * The settings of a receiver that can be wrong.
     */
    public enum Setting {

        /** what the receiver may do */
        ACCESS,

        /** its fixed access token */
        ACCESS_TOKEN,

        /** the client it is */
        CLIENT_ID,

        /** the version of the protocol it speaks */
        PROFILE

    }

}
