/**
 * The access to a database the JDBC stores of receivers and transmitters are built on:
 * {@link org.easyssf.core.jdbc.SsfJdbcOperations} runs their SQL, over a
 * {@code DataSource} with {@link org.easyssf.core.jdbc.DataSourceSsfJdbcOperations} or
 * over what a framework has, so that its transactions and its translation of exceptions
 * apply. Not part of the vocabulary of SSF; here because both sides need the same thing
 * and this is the module they share.
 */
package org.easyssf.core.jdbc;
