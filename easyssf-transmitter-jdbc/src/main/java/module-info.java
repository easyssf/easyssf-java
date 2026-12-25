/**
 * The JDBC-backed stores of the transmitter, on plain {@code javax.sql.DataSource} or any
 * {@code SsfJdbcOperations}: the outbox with its lock, the streams and their subjects.
 */
module org.easyssf.transmitter.jdbc {
    requires transitive org.easyssf.transmitter;
    requires transitive java.sql;
    requires com.nimbusds.jose.jwt;
    requires org.slf4j;

    exports org.easyssf.transmitter.jdbc;
}
