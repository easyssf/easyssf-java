/**
 * A minimal, framework-free SSF transmitter: transmitter metadata, stream management,
 * verification, and poll and push delivery of signed SETs, everything in memory. A proof
 * of concept that uses the types of {@code easyssf-core} from the producing side; not
 * published.
 */
module org.easyssf.transmitter {
    requires transitive org.easyssf.core;
    requires com.nimbusds.jose.jwt;
    requires org.slf4j;
    requires java.net.http;
    requires static micrometer.core;
    requires static micrometer.observation;
    requires static micrometer.commons;

    exports org.easyssf.transmitter;
    exports org.easyssf.transmitter.auth;
    exports org.easyssf.transmitter.auth.oauth2;
    exports org.easyssf.transmitter.delivery;
    exports org.easyssf.transmitter.delivery.poll;
    exports org.easyssf.transmitter.delivery.push;
    exports org.easyssf.transmitter.http;
    exports org.easyssf.transmitter.lock;
    exports org.easyssf.transmitter.metadata;
    exports org.easyssf.transmitter.metrics;
    exports org.easyssf.transmitter.observation;
    exports org.easyssf.transmitter.outbox;
    exports org.easyssf.transmitter.receiver;
    exports org.easyssf.transmitter.set;
    exports org.easyssf.transmitter.settings;
    exports org.easyssf.transmitter.stream;
    exports org.easyssf.transmitter.thread;
    exports org.easyssf.transmitter.registry;
}
