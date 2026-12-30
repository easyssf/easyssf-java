package org.easyssf.core.jdbc;

/**
 * The databases the JDBC stores have tables and statements for, each with the name its
 * JDBC driver reports ({@code DatabaseMetaData.getDatabaseProductName()}), by which the
 * stores tell them apart. A database that is compatible with one of them and reports a
 * name of its own is taken for that one with
 * {@link SsfJdbcOperations#withDatabase(SsfJdbcDatabase)}.
 */
public enum SsfJdbcDatabase {

    /** H2, the embedded database of the tests and of development. */
    H2("H2"),

    /** PostgreSQL, and what speaks its SQL. */
    POSTGRESQL("PostgreSQL"),

    /** MySQL 8.0 or newer. */
    MYSQL("MySQL"),

    /**
     * MariaDB. The driver of MySQL reports {@code MySQL} for a MariaDB server, which does
     * not know the collation the tables have on MySQL: this is the one to name there.
     */
    MARIADB("MariaDB"),

    /** Oracle Database. */
    ORACLE("Oracle"),

    /** Microsoft SQL Server, and Azure SQL. */
    SQLSERVER("Microsoft SQL Server");

    private final String productName;

    SsfJdbcDatabase(String productName) {
        this.productName = productName;
    }

    /**
     * @return the name the JDBC driver of the database reports
     */
    public String productName() {
        return this.productName;
    }

    /**
     * @param productName the name a JDBC driver reports, in any case; may be {@code null}
     * @return the database of that name, {@code null} for a name of none of them
     */
    public static SsfJdbcDatabase of(String productName) {
        for (SsfJdbcDatabase database : values()) {
            if (database.productName.equalsIgnoreCase(productName)) {
                return database;
            }
        }
        return null;
    }

}
