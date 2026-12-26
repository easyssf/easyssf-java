/**
 * The vocabulary of the Shared Signals Framework: event types, subjects, transmitter
 * metadata and stream configuration. Depends on nothing but the JDK.
 *
 * <p>
 * {@code org.easyssf.core.jdbc} is the access to a database the JDBC stores of receivers
 * and transmitters are built on. It is the one package that needs {@code java.sql}, which
 * an application that does not use it does not have to have.
 * {@code org.easyssf.core.http} is how receivers and transmitters call each other; its
 * {@code JdkSsfHttpClient} needs {@code java.net.http} in the same way.
 */
module org.easyssf.core {
    requires static transitive java.sql;
    requires static transitive java.net.http;

    exports org.easyssf.core;
    exports org.easyssf.core.caep;
    exports org.easyssf.core.event;
    exports org.easyssf.core.http;
    exports org.easyssf.core.jdbc;
    exports org.easyssf.core.metadata;
    exports org.easyssf.core.risc;
    exports org.easyssf.core.scim;
    exports org.easyssf.core.stream;
    exports org.easyssf.core.subject;
    exports org.easyssf.core.support;
}
