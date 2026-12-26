package org.easyssf.core.jdbc;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class SsfJdbcScriptsTests {

    private static final Map<String, String> SCRIPTS = Map.of("V1__baseline.sql",
            "-- the tables\nCREATE TABLE X_A (ID INT);\n\nCREATE INDEX X_A_ID\n    ON X_A (ID);\n",
            "V2__larger_text.sql", "-- nothing to do here\n", "V2__larger_text.mysql.sql",
            "-- patience: PT30M\nALTER TABLE X_A MODIFY ID BIGINT;\n");

    private static List<SsfJdbcMigrator.Migration> migrations(String database) {
        return SsfJdbcScripts.migrations(List.of("V1__baseline", "V2__larger_text"), database, SCRIPTS::get,
                (statement) -> statement.replace("X_", "MY_"));
    }

    @Test
    void nameThatIsNotOneOfAMigrationIsRefused() {
        assertThatIllegalArgumentException()
            .isThrownBy(
                    () -> SsfJdbcScripts.migrations(List.of("baseline"), null, SCRIPTS::get, (statement) -> statement))
            .withMessageContaining("baseline");
    }

    @Test
    void migrationWithoutAScriptIsRefused() {
        assertThatIllegalArgumentException().isThrownBy(
                () -> SsfJdbcScripts.migrations(List.of("V3__missing"), null, SCRIPTS::get, (statement) -> statement))
            .withMessageContaining("V3__missing.sql");
    }

    @Test
    void scriptsBecomeMigrationsWithTheirNumberWordsAndStatements() {
        List<SsfJdbcMigrator.Migration> migrations = migrations("PostgreSQL");
        assertThat(migrations).extracting(SsfJdbcMigrator.Migration::version).containsExactly(1, 2);
        assertThat(migrations).extracting(SsfJdbcMigrator.Migration::description)
            .containsExactly("baseline", "larger text");
        assertThat(migrations.get(0).statements()).containsExactly("CREATE TABLE MY_A (ID INT)",
                "CREATE INDEX MY_A_ID\n    ON MY_A (ID)");
        assertThat(migrations.get(1).statements()).isEmpty();
    }

    @Test
    void variantOfADatabaseTakesThePlaceOfTheScriptForAllAndSaysHowLongItTakes() {
        SsfJdbcMigrator.Migration larger = migrations("MySQL").get(1);
        assertThat(larger.statements()).containsExactly("ALTER TABLE MY_A MODIFY ID BIGINT");
        assertThat(larger.patience()).isEqualTo(Duration.ofMinutes(30));
        // and no other database takes it
        assertThat(migrations("MariaDB").get(1).statements()).isEmpty();
    }

    @Test
    void databaseIsNamedAsTheVariantsOfScriptsAre() {
        assertThat(SsfJdbcScripts.database("Microsoft SQL Server")).isEqualTo("sqlserver");
        assertThat(SsfJdbcScripts.database("Oracle")).isEqualTo("oracle");
        assertThat(SsfJdbcScripts.database("PostgreSQL")).isEqualTo("postgresql");
        assertThat(SsfJdbcScripts.database("MariaDB")).isEqualTo("mariadb");
        assertThat(SsfJdbcScripts.database("MySQL")).isEqualTo("mysql");
        assertThat(SsfJdbcScripts.database("H2")).isEqualTo("h2");
        assertThat(SsfJdbcScripts.database("DB2")).isEqualTo("unknown");
        assertThat(SsfJdbcScripts.database(null)).isEqualTo("unknown");
    }

}
