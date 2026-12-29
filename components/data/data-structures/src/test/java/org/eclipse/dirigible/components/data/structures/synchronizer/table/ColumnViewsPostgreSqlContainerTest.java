/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.structures.synchronizer.table;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;

import org.eclipse.dirigible.components.data.structures.domain.Table;
import org.eclipse.dirigible.components.data.structures.domain.TableColumn;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/**
 * PostgreSQL refuses to change the type of a column a view reads (#9875). A view a file declares is
 * dropped before the change and created again after it, also when the change is refused; a view no
 * file declares is left alone and named in the refusal. The schema is a tenant's: upper case, with
 * an underscore.
 */
@Tag("testcontainers")
@DisabledOnOs(OS.WINDOWS)
class ColumnViewsPostgreSqlContainerTest {

    /** The image, pinned by digest (the multi-architecture index of postgres:16). */
    private static final String IMAGE = "postgres:16@sha256:a58e0deb74f7f4e9241cabc21dc18b9ba9d1e6d311fe099edbfd52fc8692c811";

    private static final String SCHEMA = "TENANT_A";

    private static final long BERLIN = 276011000000L;

    /** The query of the declared view every case starts with. */
    private static final String ITEMS = "SELECT \"ITEM_ID\", \"ITEM_QTY\", \"ITEM_NAME\" FROM \"ITEM\"";

    private static GenericContainer<?> postgres;

    @BeforeAll
    static void startTheDatabase() throws Exception {
        postgres = new GenericContainer<>(DockerImageName.parse(IMAGE)).withExposedPorts(5432)
                                                                       .withEnv("POSTGRES_PASSWORD", "probe")
                                                                       // logged once by the init run and once by the server that stays
                                                                       .waitingFor(Wait.forLogMessage(
                                                                               ".*database system is ready to accept connections.*\\n", 2));
        postgres.start();
        awaitConnectable();
    }

    /**
     * The server's log says ready before the port is forwarded where Docker runs in a virtual machine.
     */
    private static void awaitConnectable() throws Exception {
        Instant deadline = Instant.now()
                                  .plus(Duration.ofMinutes(1));
        while (true) {
            try (Connection connection = DriverManager.getConnection(url(), "postgres", "probe")) {
                return;
            } catch (SQLException e) {
                if (Instant.now()
                           .isAfter(deadline)) {
                    throw e;
                }
                Thread.sleep(250);
            }
        }
    }

    private static String url() {
        return "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/postgres";
    }

    @AfterAll
    static void stopTheDatabase() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @BeforeEach
    void freshSchemas() throws SQLException {
        try (Connection connection = DriverManager.getConnection(url(), "postgres", "probe")) {
            execute(connection, "DROP SCHEMA IF EXISTS \"" + SCHEMA + "\" CASCADE");
            execute(connection, "DROP SCHEMA IF EXISTS \"OTHER\" CASCADE");
            execute(connection, "CREATE SCHEMA \"" + SCHEMA + "\"");
            execute(connection, "CREATE SCHEMA \"OTHER\"");
        }
    }

    /**
     * The declared views reading the widened columns, one of them through another, are back with the
     * wider types, and a value past the INTEGER range reads through them.
     */
    @Test
    void theDeclaredViewsReadingTheColumnAreCreatedAgainAroundTheChange() throws SQLException {
        try (Connection connection = connect()) {
            createItems(connection);
            execute(connection, "CREATE VIEW \"ITEM_VIEW\" AS " + ITEMS);
            execute(connection, "CREATE VIEW \"Item_Total\" AS SELECT SUM(\"ITEM_QTY\") AS \"TOTAL\" FROM \"ITEM_VIEW\"");
            execute(connection, "CREATE VIEW \"ITEM_PAIR\" AS SELECT v.\"ITEM_NAME\", i.\"ITEM_QTY\" FROM \"ITEM_VIEW\" v"
                    + " JOIN \"ITEM\" i ON i.\"ITEM_ID\" = v.\"ITEM_ID\"");

            TableAlterProcessor.execute(connection, widened(), Set.of("ITEM_VIEW", "Item_Total", "ITEM_PAIR")::contains);

            assertThat(typeOf(connection, "ITEM", "ITEM_QTY")).isEqualTo("int8");
            assertThat(typeOf(connection, "ITEM_VIEW", "ITEM_QTY")).as("the view is created again on the wider column")
                                                                   .isEqualTo("int8");
            assertThat(typeOf(connection, "ITEM_VIEW", "ITEM_NAME")).isEqualTo("varchar(40)");
            execute(connection, "INSERT INTO \"ITEM\" VALUES (2, " + BERLIN + ", 'Berlin')");
            assertThat(longValue(connection, "SELECT \"TOTAL\" FROM \"Item_Total\"")).isEqualTo(BERLIN + 5);
            assertThat(longValue(connection, "SELECT COUNT(*) FROM \"ITEM_PAIR\"")).isEqualTo(2);
            assertThat(connection.getAutoCommit()).isTrue();
        }
    }

    /**
     * A change the database refuses for another reason - here a policy that reads the column - leaves
     * the declared view as it was. The refusal is {@code 0A000}, for which the pool closes the
     * connection in the middle of the transaction, as it does in the platform.
     */
    @Test
    void theDeclaredViewIsBackWhenTheChangeIsRefused() throws SQLException {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(url());
        config.setUsername("postgres");
        config.setPassword("probe");
        config.setConnectionInitSql("SET search_path TO \"" + SCHEMA + "\"");
        try (HikariDataSource pool = new HikariDataSource(config)) {
            try (Connection connection = pool.getConnection()) {
                createItems(connection);
                execute(connection, "CREATE VIEW \"ITEM_VIEW\" AS " + ITEMS);
                execute(connection, "CREATE POLICY \"ITEM_QTY_POSITIVE\" ON \"ITEM\" USING (\"ITEM_QTY\" > 0)");

                SQLException refusal =
                        assertThrows(SQLException.class, () -> TableAlterProcessor.execute(connection, widened(), "ITEM_VIEW"::equals));

                assertThat(refusal.getMessage()).contains("policy");
            }
            try (Connection connection = pool.getConnection()) {
                assertThat(typeOf(connection, "ITEM", "ITEM_QTY")).isEqualTo("int4");
                assertThat(typeOf(connection, "ITEM_VIEW", "ITEM_QTY")).as("the view is there")
                                                                       .isEqualTo("int4");
                assertThat(longValue(connection, "SELECT SUM(\"ITEM_QTY\") FROM \"ITEM_VIEW\"")).isEqualTo(5);
            }
        }
    }

    /**
     * Views no file declares - one reading a declared view, one in another schema - are left alone, and
     * so is the declared view between them; the refusal names them, and the table's other changes
     * stand.
     */
    @Test
    void theViewsNoFileDeclaresAreLeftAloneAndNamed() throws SQLException {
        try (Connection connection = connect()) {
            createItems(connection);
            execute(connection, "CREATE VIEW \"ITEM_VIEW\" AS " + ITEMS);
            execute(connection, "CREATE VIEW \"HAND_MADE\" AS SELECT \"ITEM_QTY\" * 2 AS \"TWICE\" FROM \"ITEM_VIEW\"");
            execute(connection, "CREATE VIEW \"OTHER\".\"ITEM_ELSEWHERE\" AS SELECT \"ITEM_NAME\" FROM \"" + SCHEMA + "\".\"ITEM\"");
            Table model = widened();
            new TableColumn("ITEM_NOTE", "VARCHAR", "20", model);

            SQLException refusal =
                    assertThrows(SQLException.class, () -> TableAlterProcessor.execute(connection, model, "ITEM_VIEW"::equals));

            assertThat(refusal.getMessage()).contains("Column [ITEM_QTY] of table [ITEM]", "views [HAND_MADE]", "no file declares them")
                                            .contains("Column [ITEM_NAME] of table [ITEM]", "views [HAND_MADE, OTHER.ITEM_ELSEWHERE]");
            assertThat(typeOf(connection, "ITEM", "ITEM_QTY")).isEqualTo("int4");
            assertThat(typeOf(connection, "ITEM", "ITEM_NAME")).isEqualTo("varchar(20)");
            assertThat(longValue(connection, "SELECT SUM(\"TWICE\") FROM \"HAND_MADE\"")).isEqualTo(10);
            assertThat(longValue(connection, "SELECT COUNT(*) FROM \"OTHER\".\"ITEM_ELSEWHERE\"")).isEqualTo(1);
            assertThat(typeOf(connection, "ITEM", "ITEM_NOTE")).as("the new column is added")
                                                               .isEqualTo("varchar(20)");
        }
    }

    private static Connection connect() throws SQLException {
        Connection connection = DriverManager.getConnection(url(), "postgres", "probe");
        execute(connection, "SET search_path TO \"" + SCHEMA + "\"");
        return connection;
    }

    private static void createItems(Connection connection) throws SQLException {
        execute(connection, "CREATE TABLE \"ITEM\" (\"ITEM_ID\" INTEGER PRIMARY KEY, \"ITEM_QTY\" INTEGER, \"ITEM_NAME\" VARCHAR(20))");
        execute(connection, "INSERT INTO \"ITEM\" VALUES (1, 5, 'Sofia, l''Est')");
    }

    /** The items, with a {@code long} quantity and a longer name. */
    private static Table widened() {
        Table table = new Table("ITEM");
        new TableColumn("ITEM_ID", "INTEGER", null, false, true, table);
        new TableColumn("ITEM_QTY", "BIGINT", null, table);
        new TableColumn("ITEM_NAME", "VARCHAR", "40", table);
        return table;
    }

    /** The column's type as PostgreSQL spells it, with its length. */
    private static String typeOf(Connection connection, String relation, String column) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("SELECT format_type(a.atttypid, a.atttypmod) FROM pg_catalog.pg_attribute a"
                        + " JOIN pg_catalog.pg_class c ON c.oid = a.attrelid JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace"
                        + " WHERE n.nspname = '" + SCHEMA + "' AND c.relname = '" + relation + "' AND a.attname = '" + column + "'")) {
            assertThat(rs.next()).as("column %s of %s", column, relation)
                                 .isTrue();
            return rs.getString(1)
                     .replace("bigint", "int8")
                     .replace("integer", "int4")
                     .replace("character varying", "varchar");
        }
    }

    private static long longValue(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
            assertThat(rs.next()).as("a row for %s", sql)
                                 .isTrue();
            return rs.getLong(1);
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
