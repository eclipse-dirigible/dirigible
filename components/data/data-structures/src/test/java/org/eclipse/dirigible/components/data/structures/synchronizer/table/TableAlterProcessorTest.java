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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import org.eclipse.dirigible.components.data.structures.domain.TableConstraintCheck;
import org.eclipse.dirigible.components.data.structures.domain.TableConstraints;
import org.eclipse.dirigible.components.data.structures.domain.TableIndex;
import org.eclipse.dirigible.components.data.structures.domain.TableConstraintUnique;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.readiness.PlatformReadiness;
import org.eclipse.dirigible.components.data.structures.domain.Table;
import org.eclipse.dirigible.components.data.structures.domain.TableColumn;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The ALTER phase of a re-publish over an existing database, driven against a real H2 instance.
 */
class TableAlterProcessorTest {

    @AfterEach
    void resetState() {
        Configuration.remove(DirigibleConfig.DATABASE_DROP_UNDECLARED_COLUMNS.getKey());
        PlatformReadiness.getInstance()
                         .reset();
    }

    /**
     * #7635: a column the definition no longer declares - a removed or renamed field - is kept with its
     * data, counted as an orphan, and relaxed to nullable so the inserts that no longer set it pass.
     */
    @Test
    void anUndeclaredColumnIsKeptWithItsData() throws SQLException {
        try (Connection connection = connect("alter_undeclared_kept")) {
            createTable(connection, "\"A\" VARCHAR(20), \"B\" VARCHAR(20) NOT NULL");
            insert(connection, "INSERT INTO \"T_NOTES\" VALUES (1, 'a', 'b')");
            Table tableModel = new Table("T_NOTES");
            new TableColumn("ID", "INTEGER", null, tableModel);
            new TableColumn("A", "VARCHAR", "20", tableModel);

            TableAlterProcessor.execute(connection, tableModel);

            assertEquals("b", value(connection, "B"), "the undeclared column keeps its data");
            assertEquals(1, PlatformReadiness.getInstance()
                                             .getOrphanColumns());
            assertDoesNotThrow(() -> insert(connection, "INSERT INTO \"T_NOTES\" (\"ID\", \"A\") VALUES (2, 'a')"),
                    "the kept column no longer refuses an insert that does not set it");
        }
    }

    /**
     * A string column added with a default: the default is the text the model carries, quoted into the
     * DDL - a bare word after DEFAULT is a column reference PostgreSQL refuses (dirigible #7765). The
     * existing row, which never set the column, reads the literal back.
     */
    @Test
    void anAddedStringColumnGetsItsDefaultAsALiteral() throws SQLException {
        try (Connection connection = connect("alter_string_default")) {
            createTable(connection, "\"A\" VARCHAR(20)");
            insert(connection, "INSERT INTO \"T_NOTES\" VALUES (1, 'a')");
            Table tableModel = new Table("T_NOTES");
            new TableColumn("ID", "INTEGER", null, tableModel);
            new TableColumn("A", "VARCHAR", "20", tableModel);
            new TableColumn("CHANNEL", "VARCHAR", "20", true, false, "web", "0", "0", false, tableModel);
            new TableColumn("COPY", "VARCHAR", "40", true, false, "Owner's copy", "0", "0", false, tableModel);

            TableAlterProcessor.execute(connection, tableModel);

            assertEquals("web", value(connection, "CHANNEL"));
            assertEquals("Owner's copy", value(connection, "COPY"));
        }
    }

    /**
     * #8339: a required column with a default, added to a table that holds rows, is added NOT NULL with
     * its default - the existing rows take the default - instead of failing the table on every pass.
     */
    @Test
    void anAddedRequiredColumnWithADefaultIsNotNullAndFillsTheExistingRows() throws SQLException {
        try (Connection connection = connect("alter_required_default")) {
            createTable(connection, "\"A\" VARCHAR(20)");
            insert(connection, "INSERT INTO \"T_NOTES\" VALUES (1, 'a')");
            Table tableModel = new Table("T_NOTES");
            new TableColumn("ID", "INTEGER", null, tableModel);
            new TableColumn("A", "VARCHAR", "20", tableModel);
            new TableColumn("ZERO_RATED", "BOOLEAN", null, false, false, "false", null, null, false, tableModel);

            TableAlterProcessor.execute(connection, tableModel);
            assertDoesNotThrow(() -> TableAlterProcessor.execute(connection, tableModel), "a second run has nothing to add");

            assertEquals("FALSE", value(connection, "ZERO_RATED").toUpperCase());
            assertFalse(isNullable(connection, "ZERO_RATED"), "the column is NOT NULL as declared");
            assertThrows(SQLException.class, () -> insert(connection, "INSERT INTO \"T_NOTES\" VALUES (2, 'b', NULL)"));
            insert(connection, "INSERT INTO \"T_NOTES\" (\"ID\", \"A\") VALUES (3, 'c')");
        }
    }

    /**
     * #8339: a required column without a default cannot be NOT NULL over the rows a table already holds
     * - it is added nullable, once, and the table is not failed.
     */
    @Test
    void anAddedRequiredColumnWithoutADefaultOnAPopulatedTableIsAddedNullable() throws SQLException {
        try (Connection connection = connect("alter_required_no_default")) {
            createTable(connection, "\"A\" VARCHAR(20)");
            insert(connection, "INSERT INTO \"T_NOTES\" VALUES (1, 'a')");
            Table tableModel = new Table("T_NOTES");
            new TableColumn("ID", "INTEGER", null, tableModel);
            new TableColumn("A", "VARCHAR", "20", tableModel);
            new TableColumn("CODE", "VARCHAR", "20", false, false, null, null, null, false, tableModel);

            assertDoesNotThrow(() -> TableAlterProcessor.execute(connection, tableModel));
            assertDoesNotThrow(() -> TableAlterProcessor.execute(connection, tableModel), "a second run has nothing to add");

            assertTrue(isNullable(connection, "CODE"));
        }
    }

    @Test
    void anAddedRequiredColumnWithoutADefaultOnAnEmptyTableIsNotNull() throws SQLException {
        try (Connection connection = connect("alter_required_empty")) {
            createTable(connection, "\"A\" VARCHAR(20)");
            Table tableModel = new Table("T_NOTES");
            new TableColumn("ID", "INTEGER", null, tableModel);
            new TableColumn("A", "VARCHAR", "20", tableModel);
            new TableColumn("CODE", "VARCHAR", "20", false, false, null, null, null, false, tableModel);

            TableAlterProcessor.execute(connection, tableModel);

            assertFalse(isNullable(connection, "CODE"));
        }
    }

    @Test
    void aColumnListedAsDroppedIsDropped() throws SQLException {
        try (Connection connection = connect("alter_undeclared_dropped")) {
            createTable(connection, "\"A\" VARCHAR(20), \"B\" VARCHAR(20)");
            insert(connection, "INSERT INTO \"T_NOTES\" VALUES (1, 'a', 'b')");
            Table tableModel = new Table("T_NOTES");
            new TableColumn("ID", "INTEGER", null, tableModel);
            new TableColumn("A", "VARCHAR", "20", tableModel);
            tableModel.setDropped(new String[] {"B"});

            TableAlterProcessor.execute(connection, tableModel);

            assertFalse(hasColumn(connection, "B"));
            assertEquals(0, PlatformReadiness.getInstance()
                                             .getOrphanColumns());
        }
    }

    @Test
    void theOperatorOptInDropsEveryUndeclaredColumn() throws SQLException {
        try (Connection connection = connect("alter_undeclared_opt_in")) {
            createTable(connection, "\"A\" VARCHAR(20), \"B\" VARCHAR(20)");
            Configuration.set(DirigibleConfig.DATABASE_DROP_UNDECLARED_COLUMNS.getKey(), "true");
            Table tableModel = new Table("T_NOTES");
            new TableColumn("ID", "INTEGER", null, tableModel);
            new TableColumn("A", "VARCHAR", "20", tableModel);

            TableAlterProcessor.execute(connection, tableModel);

            assertFalse(hasColumn(connection, "B"));
        }
    }

    @Test
    void aRenamedColumnIsRenamedInPlaceWithItsData() throws SQLException {
        try (Connection connection = connect("alter_renamed")) {
            createTable(connection, "\"INVOICE_DATE\" VARCHAR(20) NOT NULL");
            insert(connection, "INSERT INTO \"T_NOTES\" VALUES (1, '2026-10-05')");
            Table tableModel = new Table("T_NOTES");
            new TableColumn("ID", "INTEGER", null, tableModel);
            new TableColumn("ISSUE_DATE", "VARCHAR", "20", false, false, null, null, null, false, false, tableModel).setRenamedFrom(
                    "INVOICE_DATE");

            TableAlterProcessor.execute(connection, tableModel);
            assertDoesNotThrow(() -> TableAlterProcessor.execute(connection, tableModel), "a second run has nothing to rename");

            assertEquals("2026-10-05", value(connection, "ISSUE_DATE"));
            assertFalse(hasColumn(connection, "INVOICE_DATE"));
            assertEquals(0, PlatformReadiness.getInstance()
                                             .getOrphanColumns());
        }
    }

    /**
     * A table whose columns the database reports in another - but equivalent - representation than the
     * definition declares must not fail the table: a {@code CLOB} column comes back as
     * {@code CHARACTER VARYING} once it was created from a plain {@code String} mapping, and an
     * {@code Instant} column comes back as {@code TIMESTAMP WITH TIME ZONE} (JDBC type 2014, which used
     * to have no mapping at all). Both used to abort the whole schema artefact on every re-publish.
     */
    @Test
    void equivalentColumnTypesAreNotAnIncompatibleChange() throws SQLException {
        try (Connection connection = connect("alter_equivalent")) {
            createTable(connection, "\"NOTE\" VARCHAR(255), \"CREATED_AT\" TIMESTAMP WITH TIME ZONE, \"STARTS_AT\" TIME WITH TIME ZONE");

            Table tableModel = new Table("T_NOTES");
            new TableColumn("ID", "INTEGER", null, tableModel);
            new TableColumn("NOTE", "CLOB", null, tableModel);
            new TableColumn("CREATED_AT", "TIMESTAMP", null, tableModel);
            new TableColumn("STARTS_AT", "TIME", null, tableModel);

            assertDoesNotThrow(() -> TableAlterProcessor.execute(connection, tableModel));

            // the existing columns are kept as they are, none of them re-created or dropped
            assertEquals(Types.VARCHAR, columnType(connection, "NOTE"));
            assertEquals(Types.TIMESTAMP_WITH_TIMEZONE, columnType(connection, "CREATED_AT"));
            assertEquals(Types.TIME_WITH_TIMEZONE, columnType(connection, "STARTS_AT"));
        }
    }

    /**
     * A genuine type change still fails the table - the tolerance above must not swallow it.
     */
    @Test
    void incompatibleColumnTypeStillFails() throws SQLException {
        try (Connection connection = connect("alter_incompatible")) {
            createTable(connection, "\"NOTE\" VARCHAR(255)");

            Table tableModel = new Table("T_NOTES");
            new TableColumn("ID", "INTEGER", null, tableModel);
            new TableColumn("NOTE", "INTEGER", null, tableModel);

            SQLException exception = assertThrows(SQLException.class, () -> TableAlterProcessor.execute(connection, tableModel));
            assertTrue(exception.getMessage()
                                .contains("Incompatible change of table"),
                    exception.getMessage());
        }
    }

    /**
     * #9274: an integer key that widens to {@code long} is altered in place - it keeps its rows, stays
     * an identity with its counter, and takes a value past the INTEGER range; a longer VARCHAR and a
     * DECIMAL with more digits widen alike, and a second run changes nothing.
     */
    @Test
    void aWiderDeclaredTypeWidensTheLiveColumnAndKeepsItsIdentity() throws SQLException {
        try (Connection connection = connect("alter_widen")) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE \"T_CITIES\" (\"ID\" INTEGER GENERATED BY DEFAULT AS IDENTITY NOT NULL PRIMARY KEY,"
                        + " \"NAME\" VARCHAR(20), \"AREA\" DECIMAL(10,2))");
            }
            insert(connection, "INSERT INTO \"T_CITIES\" (\"NAME\", \"AREA\") VALUES ('Sofia', 492.00)");
            insert(connection, "INSERT INTO \"T_CITIES\" (\"NAME\", \"AREA\") VALUES ('Plovdiv', 101.98)");
            Table tableModel = new Table("T_CITIES");
            new TableColumn("ID", "BIGINT", null, false, true, null, null, null, false, true, tableModel);
            new TableColumn("NAME", "VARCHAR", "100", tableModel);
            new TableColumn("AREA", "DECIMAL", null, true, false, null, "18", "4", false, tableModel);

            TableAlterProcessor.execute(connection, tableModel);
            assertDoesNotThrow(() -> TableAlterProcessor.execute(connection, tableModel), "a second run has nothing to widen");

            assertEquals(Types.BIGINT, columnType(connection, "T_CITIES", "ID"));
            assertEquals(100, columnSize(connection, "T_CITIES", "NAME"));
            assertEquals(18, columnSize(connection, "T_CITIES", "AREA"));
            insert(connection, "INSERT INTO \"T_CITIES\" (\"ID\", \"NAME\") VALUES (276011000000, 'Berlin')");
            insert(connection, "INSERT INTO \"T_CITIES\" (\"NAME\") VALUES ('Varna')");
            try (Statement statement = connection.createStatement();
                    ResultSet rs = statement.executeQuery("SELECT \"ID\" FROM \"T_CITIES\" WHERE \"NAME\" = 'Varna'")) {
                assertTrue(rs.next());
                assertEquals(3L, rs.getLong(1), "the identity keeps its counter");
            }
        }
    }

    /**
     * #9910: a column the model declares CLOB that an entity mapping cut to {@code VARCHAR(255)} before
     * #9886 is widened back in place by a schema's alter - it keeps its values, takes one longer than
     * the cut, and a second run changes nothing; a table's alter keeps it as it is (#6346). Awkward
     * data on purpose: an apostrophe, a comma, an empty and a null value.
     */
    @Test
    void aVarcharDeclaredALargeTextIsWidenedBackWithItsValuesBySchemaAlterOnly() throws SQLException {
        try (Connection connection = connect("alter_widen_large_text")) {
            createTable(connection, "\"TRACE\" VARCHAR(255) NOT NULL, \"NOTE\" VARCHAR(255)");
            String kept = "o'brien, " + "a".repeat(246);
            insert(connection, "INSERT INTO \"T_NOTES\" VALUES (1, '" + kept.replace("'", "''") + "', '')");
            insert(connection, "INSERT INTO \"T_NOTES\" VALUES (2, 'b', NULL)");
            Table tableModel = new Table("T_NOTES");
            new TableColumn("ID", "INTEGER", null, tableModel);
            new TableColumn("TRACE", "CLOB", null, false, false, tableModel);
            new TableColumn("NOTE", "TEXT", null, tableModel);

            TableAlterProcessor.execute(connection, tableModel);
            assertEquals(Types.VARCHAR, columnType(connection, "TRACE"), "a table's alter keeps the column as it is");

            TableAlterProcessor.execute(connection, tableModel, true);
            assertDoesNotThrow(() -> TableAlterProcessor.execute(connection, tableModel, true), "a second run has nothing to widen");

            // H2 creates a TEXT as its largest VARCHAR, not as a CLOB
            assertEquals(Types.CLOB, columnType(connection, "TRACE"));
            assertEquals(kept, value(connection, "TRACE"));
            assertEquals("", value(connection, "NOTE"));
            assertFalse(isNullable(connection, "TRACE"), "the column keeps its NOT NULL");
            String longer = "c".repeat(4000);
            insert(connection, "INSERT INTO \"T_NOTES\" VALUES (3, '" + longer + "', '" + longer + "')");
        }
    }

    /**
     * #9981: a large-text widening the database refuses - H2 holds no CLOB in an index - leaves the
     * table's other changes standing and is attempted again by the retry of a schema's table, which
     * widens the column once nothing refuses it any more.
     */
    @Test
    void aRefusedLargeTextWideningIsAttemptedAgainByTheRetry() throws SQLException {
        try (Connection connection = connect("alter_widen_large_text_refused")) {
            createTable(connection, "\"TRACE\" VARCHAR(255)");
            insert(connection, "CREATE INDEX \"T_NOTES_BY_TRACE\" ON \"T_NOTES\" (\"TRACE\")");
            insert(connection, "INSERT INTO \"T_NOTES\" VALUES (1, 'o''brien, kept')");
            Table tableModel = new Table("T_NOTES");
            new TableColumn("ID", "INTEGER", null, tableModel);
            new TableColumn("TRACE", "CLOB", null, tableModel);
            new TableColumn("ADDED", "VARCHAR", "20", tableModel);

            assertDoesNotThrow(() -> TableAlterProcessor.execute(connection, tableModel, true), "a refused widening fails nothing");
            assertEquals(Types.VARCHAR, columnType(connection, "TRACE"), "the index keeps the column bounded");
            assertTrue(hasColumn(connection, "ADDED"), "the table's other changes stand");

            TableAlterProcessor.retryConstraints(connection, tableModel, true);
            assertEquals(Types.VARCHAR, columnType(connection, "TRACE"), "refused again while the index stands");

            insert(connection, "DROP INDEX \"T_NOTES_BY_TRACE\"");
            TableAlterProcessor.retryConstraints(connection, tableModel, true);

            assertEquals(Types.CLOB, columnType(connection, "TRACE"), "widened by the retry, with no change to the model");
            assertEquals("o'brien, kept", value(connection, "TRACE"));
        }
    }

    /**
     * #9312: a widened identity takes the bounds of its new type, so its counter goes on past the
     * INTEGER range - H2 would keep the INTEGER bounds and refuse it.
     */
    @Test
    void aWidenedIdentityGeneratesKeysPastItsFormerRange() throws SQLException {
        try (Connection connection = connect("alter_widen_identity")) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE \"T_CITIES\" (\"ID\" INTEGER GENERATED BY DEFAULT AS IDENTITY NOT NULL PRIMARY KEY,"
                        + " \"NAME\" VARCHAR(20))");
            }
            Table tableModel = new Table("T_CITIES");
            new TableColumn("ID", "BIGINT", null, false, true, null, null, null, false, true, tableModel);
            new TableColumn("NAME", "VARCHAR", "20", tableModel);

            TableAlterProcessor.execute(connection, tableModel);

            try (Statement statement = connection.createStatement()) {
                statement.execute("ALTER TABLE \"T_CITIES\" ALTER COLUMN \"ID\" RESTART WITH 3000000000");
            }
            insert(connection, "INSERT INTO \"T_CITIES\" (\"NAME\") VALUES ('Berlin')");
            try (Statement statement = connection.createStatement();
                    ResultSet rs = statement.executeQuery("SELECT \"ID\" FROM \"T_CITIES\" WHERE \"NAME\" = 'Berlin'")) {
                assertTrue(rs.next());
                assertEquals(3000000000L, rs.getLong(1));
            }
        }
    }

    /**
     * #9312: an identity widened by a release that left its bounds behind is given the range of its
     * type by the next alter, though that alter widens nothing and the column declares no floor.
     */
    @Test
    void anIdentityWidenedEarlierWithoutAFloorGeneratesKeysPastItsFormerRange() throws SQLException {
        try (Connection connection = connect("alter_widened_earlier")) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE \"T_CITIES\" (\"ID\" INTEGER GENERATED BY DEFAULT AS IDENTITY NOT NULL PRIMARY KEY,"
                        + " \"NAME\" VARCHAR(20))");
                // as 15.48 / 15.49 widened it
                statement.execute("ALTER TABLE \"T_CITIES\" ALTER COLUMN \"ID\" SET DATA TYPE BIGINT");
            }
            assertEquals(Integer.MAX_VALUE, identityMaximum(connection, "T_CITIES"));
            Table tableModel = new Table("T_CITIES");
            new TableColumn("ID", "BIGINT", null, false, true, null, null, null, false, true, tableModel);
            new TableColumn("NAME", "VARCHAR", "20", tableModel);

            TableAlterProcessor.execute(connection, tableModel);

            assertEquals(Long.MAX_VALUE, identityMaximum(connection, "T_CITIES"));
            try (Statement statement = connection.createStatement()) {
                statement.execute("ALTER TABLE \"T_CITIES\" ALTER COLUMN \"ID\" RESTART WITH 3000000000");
            }
            insert(connection, "INSERT INTO \"T_CITIES\" (\"NAME\") VALUES ('Berlin')");
            try (Statement statement = connection.createStatement();
                    ResultSet rs = statement.executeQuery("SELECT \"ID\" FROM \"T_CITIES\" WHERE \"NAME\" = 'Berlin'")) {
                assertTrue(rs.next());
                assertEquals(3000000000L, rs.getLong(1));
            }
        }
    }

    /**
     * #9312: an identity that was never widened keeps the bounds it was created with - the alter only
     * moves one that ends below its type's maximum.
     */
    @Test
    void anIdentityAtTheRangeOfItsTypeKeepsItsBounds() throws SQLException {
        try (Connection connection = connect("alter_identity_bounds_kept")) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE \"T_CITIES\" (\"ID\" INTEGER GENERATED BY DEFAULT AS IDENTITY NOT NULL PRIMARY KEY,"
                        + " \"NAME\" VARCHAR(20))");
            }
            Table tableModel = new Table("T_CITIES");
            new TableColumn("ID", "INTEGER", null, false, true, null, null, null, false, true, tableModel);
            new TableColumn("NAME", "VARCHAR", "20", tableModel);

            TableAlterProcessor.execute(connection, tableModel);

            assertEquals(Integer.MAX_VALUE, identityMaximum(connection, "T_CITIES"));
        }
    }

    /**
     * #9274: a foreign key column - here enforced by the database - widens with the key it refers to,
     * by its own table's declaration, whichever of the two tables is altered first.
     */
    @Test
    void aForeignKeyColumnWidensByItsOwnDeclaration() throws SQLException {
        try (Connection connection = connect("alter_widen_fk")) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE \"T_CITIES\" (\"ID\" INTEGER NOT NULL PRIMARY KEY)");
                statement.execute("CREATE TABLE \"T_CUSTOMERS\" (\"ID\" INTEGER NOT NULL PRIMARY KEY, \"CITY\" INTEGER,"
                        + " CONSTRAINT \"FK_CITY\" FOREIGN KEY (\"CITY\") REFERENCES \"T_CITIES\" (\"ID\"))");
            }
            insert(connection, "INSERT INTO \"T_CITIES\" VALUES (1)");
            insert(connection, "INSERT INTO \"T_CUSTOMERS\" VALUES (1, 1)");
            Table customers = new Table("T_CUSTOMERS");
            new TableColumn("ID", "INTEGER", null, false, true, customers);
            new TableColumn("CITY", "BIGINT", null, customers);
            Table cities = new Table("T_CITIES");
            new TableColumn("ID", "BIGINT", null, false, true, cities);

            TableAlterProcessor.execute(connection, customers);
            TableAlterProcessor.execute(connection, cities);

            insert(connection, "INSERT INTO \"T_CITIES\" VALUES (276011000000)");
            insert(connection, "INSERT INTO \"T_CUSTOMERS\" VALUES (2, 276011000000)");
            assertEquals(Types.BIGINT, columnType(connection, "T_CUSTOMERS", "CITY"));
        }
    }

    /**
     * #9329: a column created as DECIMAL(5,2) where the model declares (5,0) is brought to (5,0) while
     * it holds whole numbers only, and refused naming the table while a value has a fraction.
     */
    @Test
    void aDecimalCreatedWithTheDefaultScaleTakesTheDeclaredScaleWhileItHoldsNoFractions() throws SQLException {
        try (Connection connection = connect("alter_decimal_scale_zero")) {
            createTable(connection, "\"UNITS\" DECIMAL(5,2)");
            insert(connection, "INSERT INTO \"T_NOTES\" (\"ID\", \"UNITS\") VALUES (1, 12.00)");
            Table tableModel = new Table("T_NOTES");
            tableModel.setLocation("/fixed/fixed.schema");
            new TableColumn("ID", "INTEGER", null, tableModel);
            new TableColumn("UNITS", "DECIMAL", null, true, false, null, "5", "0", false, tableModel);

            TableAlterProcessor.execute(connection, tableModel);
            assertDoesNotThrow(() -> TableAlterProcessor.execute(connection, tableModel), "a second run changes nothing");

            assertEquals(5, columnSize(connection, "T_NOTES", "UNITS"));
            try (Statement statement = connection.createStatement();
                    ResultSet rs = statement.executeQuery("SELECT \"UNITS\" FROM \"T_NOTES\"")) {
                assertTrue(rs.next());
                assertEquals(12, rs.getInt(1), "the value is kept");
                assertEquals(0, rs.getMetaData()
                                  .getScale(1));
            }
        }
    }

    @Test
    void aDecimalHoldingAFractionIsNeverNarrowedToAWholeNumber() throws SQLException {
        try (Connection connection = connect("alter_decimal_scale_zero_fraction")) {
            createTable(connection, "\"UNITS\" DECIMAL(5,2)");
            insert(connection, "INSERT INTO \"T_NOTES\" (\"ID\", \"UNITS\") VALUES (1, 12.50)");
            Table tableModel = new Table("T_NOTES");
            tableModel.setLocation("/fixed/fixed.schema");
            new TableColumn("ID", "INTEGER", null, tableModel);
            new TableColumn("UNITS", "DECIMAL", null, true, false, null, "5", "0", false, tableModel);

            SQLException exception = assertThrows(SQLException.class, () -> TableAlterProcessor.execute(connection, tableModel));

            assertTrue(exception.getMessage()
                                .contains("Column [UNITS] of table [T_NOTES] is DECIMAL(5,2) in the database and is declared DECIMAL(5,0)"),
                    exception.getMessage());
            try (Statement statement = connection.createStatement();
                    ResultSet rs = statement.executeQuery("SELECT \"UNITS\" FROM \"T_NOTES\"")) {
                assertTrue(rs.next());
                assertEquals("12.50", rs.getBigDecimal(1)
                                        .toPlainString());
            }
        }
    }

    /** #9329: a DECIMAL column added to an existing table takes the declared precision and scale. */
    @Test
    void anAddedDecimalColumnTakesTheDeclaredPrecisionAndScale() throws SQLException {
        try (Connection connection = connect("alter_add_decimal")) {
            createTable(connection, "\"NAME\" VARCHAR(20)");
            Table tableModel = new Table("T_NOTES");
            new TableColumn("ID", "INTEGER", null, tableModel);
            new TableColumn("NAME", "VARCHAR", "20", tableModel);
            new TableColumn("UNITS", "DECIMAL", null, true, false, null, "5", "0", false, tableModel);

            TableAlterProcessor.execute(connection, tableModel);

            try (ResultSet columns = connection.getMetaData()
                                               .getColumns(null, null, "T_NOTES", "UNITS")) {
                assertTrue(columns.next());
                assertEquals(5, columns.getInt("COLUMN_SIZE"));
                assertEquals(0, columns.getInt("DECIMAL_DIGITS"));
            }
        }
    }

    /**
     * #9274: a narrower declared type is never applied - the table fails naming the table and the
     * column, the column keeps its type and values, and the table's other changes still stand.
     */
    @Test
    void aNarrowerDeclaredTypeIsRefusedNamingTheTableAndTheColumn() throws SQLException {
        try (Connection connection = connect("alter_narrow")) {
            createTable(connection, "\"CODE\" BIGINT, \"NAME\" VARCHAR(50), \"AREA\" DECIMAL(10,2)");
            insert(connection, "INSERT INTO \"T_NOTES\" VALUES (1, 276011000000, 'Berlin', 891.12)");
            Table tableModel = new Table("T_NOTES");
            tableModel.setLocation("/cities/cities.table");
            new TableColumn("ID", "INTEGER", null, tableModel);
            new TableColumn("CODE", "INTEGER", null, tableModel);
            new TableColumn("NAME", "VARCHAR", "20", tableModel);
            new TableColumn("AREA", "DECIMAL", null, true, false, null, "10", "4", false, tableModel);
            new TableColumn("ADDED", "VARCHAR", "20", tableModel);

            SQLException exception = assertThrows(SQLException.class, () -> TableAlterProcessor.execute(connection, tableModel));

            assertTrue(exception.getMessage()
                                .contains("Column [CODE] of table [T_NOTES] is BIGINT in the database and is declared INTEGER by"
                                        + " [/cities/cities.table]"),
                    exception.getMessage());
            assertTrue(exception.getMessage()
                                .contains("Column [NAME] of table [T_NOTES] is VARCHAR(50) in the database and is declared VARCHAR(20)"),
                    exception.getMessage());
            assertTrue(exception.getMessage()
                                .contains(
                                        "Column [AREA] of table [T_NOTES] is DECIMAL(10,2) in the database and is declared DECIMAL(10,4)"),
                    exception.getMessage());
            assertEquals(Types.BIGINT, columnType(connection, "T_NOTES", "CODE"));
            assertEquals(50, columnSize(connection, "T_NOTES", "NAME"));
            assertEquals("Berlin", value(connection, "NAME"));
            assertTrue(hasColumn(connection, "ADDED"), "the table's other changes stand");
        }
    }

    /**
     * #7019: a model that moves a key from one column to a composite gets exactly that on an existing
     * table.
     */
    @Test
    void aWithdrawnColumnUniqueIsDroppedAndTheDeclaredCompositeKeyIsAdded() throws SQLException {
        try (Connection connection = connect("alter_unique_move")) {
            createTable(connection, "\"COMPANY\" INTEGER, \"NUMBER\" VARCHAR(100) UNIQUE");
            Table tableModel = modelWithCompositeKey();

            TableAlterProcessor.execute(connection, tableModel);

            Map<String, List<String>> uniques = uniqueConstraints(connection);
            assertEquals(1, uniques.size(), "the single-column UNIQUE is gone and the composite key is there: " + uniques);
            assertEquals(List.of("COMPANY", "NUMBER"), uniques.get("Notes_Company_Number"),
                    "the declared name and column order: " + uniques);
        }
    }

    @Test
    void aDeclaredColumnUniqueIsAddedToAnExistingTable() throws SQLException {
        try (Connection connection = connect("alter_unique_add")) {
            createTable(connection, "\"CODE\" VARCHAR(20)");
            Table tableModel = new Table("T_NOTES");
            new TableColumn("ID", "INTEGER", null, tableModel);
            new TableColumn("CODE", "VARCHAR", "20", true, false, null, null, null, true, false, tableModel);

            TableAlterProcessor.execute(connection, tableModel);

            Map<String, List<String>> uniques = uniqueConstraints(connection);
            assertEquals(List.of(List.of("CODE")), new ArrayList<>(uniques.values()), "the model's unique column is enforced: " + uniques);
        }
    }

    @Test
    void aMatchingKeyIsKeptWhateverItsNameAndASecondRunChangesNothing() throws SQLException {
        try (Connection connection = connect("alter_unique_idempotent")) {
            createTable(connection,
                    "\"COMPANY\" INTEGER, \"NUMBER\" VARCHAR(100), CONSTRAINT \"HAND_MADE\" UNIQUE (\"COMPANY\", \"NUMBER\")");
            Table tableModel = modelWithCompositeKey();

            TableAlterProcessor.execute(connection, tableModel);
            TableAlterProcessor.execute(connection, tableModel);

            Map<String, List<String>> uniques = uniqueConstraints(connection);
            assertEquals(Map.of("HAND_MADE", List.of("COMPANY", "NUMBER")), uniques,
                    "an equal key under another name is not churned, and the primary key is untouched");
        }
    }

    @Test
    void aRefusedConstraintChangeDoesNotFailTheAlter() throws SQLException {
        try (Connection connection = connect("alter_unique_refused")) {
            createTable(connection, "\"COMPANY\" INTEGER, \"NUMBER\" VARCHAR(100)");
            try (Statement statement = connection.createStatement()) {
                statement.execute("INSERT INTO \"T_NOTES\" VALUES (1, 1, 'SI1'), (2, 1, 'SI1')");
            }
            Table tableModel = modelWithCompositeKey();

            assertDoesNotThrow(() -> TableAlterProcessor.execute(connection, tableModel),
                    "duplicate rows make the ADD fail - logged, not thrown");
            assertTrue(uniqueConstraints(connection).isEmpty());
        }
    }

    /**
     * #8317: a key the alter could not add because of duplicate rows is attempted again once the
     * duplicates are resolved, without the table's definition changing.
     */
    @Test
    void aRefusedKeyIsAddedByALaterRetryOnceTheDuplicatesAreResolved() throws SQLException {
        try (Connection connection = connect("alter_unique_retry")) {
            createTable(connection, "\"COMPANY\" INTEGER, \"NUMBER\" VARCHAR(100)");
            insert(connection, "INSERT INTO \"T_NOTES\" VALUES (1, 1, 'SI1'), (2, 1, 'SI1')");
            Table tableModel = modelWithCompositeKey();

            TableAlterProcessor.execute(connection, tableModel);
            assertTrue(uniqueConstraints(connection).isEmpty(), "the duplicates refuse the key");

            TableAlterProcessor.retryConstraints(connection, tableModel);
            assertTrue(uniqueConstraints(connection).isEmpty(), "still refused while the duplicates are there");

            insert(connection, "DELETE FROM \"T_NOTES\" WHERE \"ID\" = 2");
            TableAlterProcessor.retryConstraints(connection, tableModel);

            assertEquals(Map.of("Notes_Company_Number", List.of("COMPANY", "NUMBER")), uniqueConstraints(connection));
        }
    }

    @Test
    void aRetryAddsADeclaredKeyButNeverDropsAnUndeclaredOne() throws SQLException {
        try (Connection connection = connect("alter_unique_retry_no_drop")) {
            createTable(connection, "\"COMPANY\" INTEGER, \"NUMBER\" VARCHAR(100), \"CODE\" VARCHAR(20) UNIQUE");
            Table tableModel = modelWithCompositeKey();

            TableAlterProcessor.retryConstraints(connection, tableModel);

            Map<String, List<String>> uniques = uniqueConstraints(connection);
            assertEquals(List.of("COMPANY", "NUMBER"), uniques.get("Notes_Company_Number"), "the declared key is added: " + uniques);
            assertTrue(uniques.containsValue(List.of("CODE")), "the undeclared key is the alter's to drop, not the retry's: " + uniques);
        }
    }

    /**
     * A table created with a composite key holds it as a UNIQUE INDEX, which the constraint catalog
     * does not list - the retry must not add it a second time as a constraint.
     */
    @Test
    void aKeyEnforcedByAUniqueIndexIsNotAddedAgain() throws SQLException {
        try (Connection connection = connect("alter_unique_retry_index")) {
            createTable(connection, "\"COMPANY\" INTEGER, \"NUMBER\" VARCHAR(100)");
            insert(connection, "CREATE UNIQUE INDEX \"Notes_Company_Number\" ON \"T_NOTES\" (\"COMPANY\", \"NUMBER\")");

            TableAlterProcessor.retryConstraints(connection, modelWithCompositeKey());

            assertTrue(uniqueConstraints(connection).isEmpty(), "the index already enforces the key");
        }
    }

    /**
     * #8498: the alter of a re-publish (an added column) must not add again a key the table was born
     * with as a UNIQUE INDEX - on PostgreSQL that ADD is refused, the index already holding the name.
     */
    @Test
    void theAlterDoesNotAddAgainAKeyTheTableWasBornWithAsAUniqueIndex() throws SQLException {
        try (Connection connection = connect("alter_unique_born_as_index")) {
            createTable(connection, "\"COMPANY\" INTEGER, \"NUMBER\" VARCHAR(100)");
            insert(connection, "CREATE UNIQUE INDEX \"Notes_Company_Number\" ON \"T_NOTES\" (\"COMPANY\", \"NUMBER\")");
            insert(connection, "INSERT INTO \"T_NOTES\" VALUES (1, 1, 'N1')");
            Table tableModel = modelWithCompositeKey();
            new TableColumn("NOTE", "VARCHAR", "20", tableModel);

            TableAlterProcessor.execute(connection, tableModel);

            assertTrue(hasColumn(connection, "NOTE"), "the added column is added");
            assertTrue(uniqueConstraints(connection).isEmpty(), "the index the table was born with already enforces the key");
            assertThrows(SQLException.class,
                    () -> insert(connection, "INSERT INTO \"T_NOTES\" (\"ID\", \"COMPANY\", \"NUMBER\") VALUES (2, 1, 'N1')"),
                    "the key still refuses a duplicate");
        }
    }

    /**
     * #9322: a composite key the table was born with as a UNIQUE INDEX, and that the model replaces by
     * one over other columns, is dropped - it kept refusing rows the new key admits.
     */
    @Test
    void aUniqueIndexTheModelNoLongerDeclaresIsDropped() throws SQLException {
        try (Connection connection = connect("alter_unique_index_dropped")) {
            createTable(connection, "\"COMPANY\" INTEGER, \"KIND\" INTEGER, \"NUMBER\" VARCHAR(100)");
            insert(connection, "CREATE UNIQUE INDEX \"Notes_Company_Number\" ON \"T_NOTES\" (\"COMPANY\", \"NUMBER\")");
            insert(connection, "INSERT INTO \"T_NOTES\" VALUES (1, 1, 1, 'N3')");
            Table tableModel = new Table("T_NOTES");
            new TableColumn("ID", "INTEGER", null, tableModel);
            new TableColumn("COMPANY", "INTEGER", null, tableModel);
            new TableColumn("KIND", "INTEGER", null, tableModel);
            new TableColumn("NUMBER", "VARCHAR", "100", tableModel);
            TableConstraints constraints = new TableConstraints(tableModel);
            tableModel.setConstraints(constraints);
            constraints.getUniqueIndexes()
                       .add(new TableConstraintUnique("Notes_Company_Kind_Number", null, new String[] {"COMPANY", "KIND", "NUMBER"},
                               constraints, null, null));

            TableAlterProcessor.execute(connection, tableModel);

            insert(connection, "INSERT INTO \"T_NOTES\" VALUES (2, 1, 2, 'N3')");
            assertThrows(SQLException.class, () -> insert(connection, "INSERT INTO \"T_NOTES\" VALUES (3, 1, 2, 'N3')"),
                    "the new key still refuses a duplicate");
        }
    }

    /**
     * #9761: an entry of {@code indexes} with {@code unique: true} added to the definition of an
     * existing table is its key like one of {@code constraints.uniqueIndexes} - added once, and not
     * dropped by the next alter.
     */
    @Test
    void aUniqueEntryOfIndexesIsAddedAndASecondAlterChangesNothing() throws SQLException {
        try (Connection connection = connect("alter_unique_entry")) {
            createTable(connection, "\"COMPANY\" INTEGER, \"NUMBER\" VARCHAR(100)");
            Table tableModel = modelWithIndexes();
            new TableIndex("NOTES_KEY", "", true, null, new String[] {"COMPANY", "NUMBER"}, tableModel);
            new TableIndex("NOTES_NUMBER", "", false, null, new String[] {"NUMBER"}, tableModel);

            TableAlterProcessor.execute(connection, tableModel);

            assertEquals(Map.of("NOTES_KEY", List.of("COMPANY", "NUMBER")), uniqueConstraints(connection));
            Map<String, Boolean> indexes = indexes(connection);
            assertEquals(Boolean.FALSE, indexes.get("NOTES_NUMBER"), "the plain index of the same table: " + indexes);
            insert(connection, "INSERT INTO \"T_NOTES\" VALUES (1, 1, 'N1')");
            assertThrows(SQLException.class, () -> insert(connection, "INSERT INTO \"T_NOTES\" VALUES (2, 1, 'N1')"));

            TableAlterProcessor.execute(connection, tableModel);

            assertEquals(Map.of("NOTES_KEY", List.of("COMPANY", "NUMBER")), uniqueConstraints(connection));
            assertEquals(indexes, indexes(connection), "a second alter issues nothing");
        }
    }

    /**
     * #9761: a table born with the key, or given it by hand, holds it as a UNIQUE INDEX. The alter
     * keeps it while an entry of {@code indexes} declares it, and drops it once none does.
     */
    @Test
    void aUniqueIndexStaysWhileAnEntryOfIndexesDeclaresIt() throws SQLException {
        try (Connection connection = connect("alter_unique_entry_index")) {
            createTable(connection, "\"COMPANY\" INTEGER, \"NUMBER\" VARCHAR(100)");
            insert(connection, "CREATE UNIQUE INDEX \"BY_HAND\" ON \"T_NOTES\" (\"NUMBER\")");
            Table tableModel = modelWithIndexes();
            new TableIndex("NOTES_NUMBER", "", true, null, new String[] {"NUMBER"}, tableModel);

            TableAlterProcessor.execute(connection, tableModel);

            assertEquals(Map.of("BY_HAND", true), indexes(connection), "the index already enforces the declared key");

            TableAlterProcessor.execute(connection, modelWithIndexes());

            assertEquals(Map.of(), indexes(connection), "the model no longer declares it");
        }
    }

    @Test
    void aUniqueEntryRemovedFromIndexesIsDropped() throws SQLException {
        try (Connection connection = connect("alter_unique_entry_removed")) {
            createTable(connection, "\"COMPANY\" INTEGER, \"NUMBER\" VARCHAR(100)");
            Table tableModel = modelWithIndexes();
            new TableIndex("NOTES_NUMBER", "", true, null, new String[] {"NUMBER"}, tableModel);
            TableAlterProcessor.execute(connection, tableModel);
            assertEquals(Map.of("NOTES_NUMBER", List.of("NUMBER")), uniqueConstraints(connection));

            TableAlterProcessor.execute(connection, modelWithIndexes());

            assertEquals(Map.of(), uniqueConstraints(connection));
            assertEquals(Map.of(), indexes(connection));
        }
    }

    @Test
    void aUniqueEntryOfIndexesRefusedByDuplicatesIsAddedByALaterRetry() throws SQLException {
        try (Connection connection = connect("alter_unique_entry_retry")) {
            createTable(connection, "\"COMPANY\" INTEGER, \"NUMBER\" VARCHAR(100)");
            insert(connection, "INSERT INTO \"T_NOTES\" VALUES (1, 1, 'N1'), (2, 1, 'N1')");
            Table tableModel = modelWithIndexes();
            new TableIndex("NOTES_NUMBER", "", true, null, new String[] {"NUMBER"}, tableModel);

            assertDoesNotThrow(() -> TableAlterProcessor.execute(connection, tableModel), "the refused key is logged, not thrown");
            assertEquals(Map.of(), uniqueConstraints(connection), "the duplicates refuse the key");

            insert(connection, "DELETE FROM \"T_NOTES\" WHERE \"ID\" = 2");
            TableAlterProcessor.retryConstraints(connection, tableModel);

            assertEquals(Map.of("NOTES_NUMBER", List.of("NUMBER")), uniqueConstraints(connection));
        }
    }

    /**
     * #8498: PostgreSQL's "relation already exists" is a name clash, not a refusal of the key - it is
     * logged as such, apart from the duplicate-rows refusals the retry of #8317 waits on.
     */
    @Test
    void aDuplicateRelationRefusalIsANameClash() {
        assertTrue(TableAlterProcessor.isNameTaken(new SQLException("relation \"K\" already exists", "42P07")));
        SQLException batch = new SQLException("batch failed", "25P02");
        batch.setNextException(new SQLException("relation \"K\" already exists", "42P07"));
        assertTrue(TableAlterProcessor.isNameTaken(batch), "the clash is found down the chain");
        assertFalse(TableAlterProcessor.isNameTaken(new SQLException("could not create unique index", "23505")),
                "duplicate rows refuse the key itself");
        assertFalse(TableAlterProcessor.isNameTaken(new SQLException("no state")));
    }

    @Test
    void aRetryOfATableNotYetCreatedDoesNothing() throws SQLException {
        try (Connection connection = connect("alter_unique_retry_missing")) {
            assertDoesNotThrow(() -> TableAlterProcessor.retryConstraints(connection, modelWithCompositeKey()));
        }
    }

    /**
     * #8794: a key over columns created with quoted mixed-case names - like a language table's
     * {@code "Language"} - is added under those names; their upper-cased spelling is for comparing with
     * the catalog only.
     */
    @Test
    void aDeclaredKeyOverMixedCaseColumnsIsAdded() throws SQLException {
        try (Connection connection = connect("alter_unique_mixed_case")) {
            createTable(connection, "\"Code\" VARCHAR(20), \"Language\" VARCHAR(2)");
            Table tableModel = new Table("T_NOTES");
            new TableColumn("ID", "INTEGER", null, tableModel);
            new TableColumn("Code", "VARCHAR", "20", tableModel);
            new TableColumn("Language", "VARCHAR", "2", tableModel);
            TableConstraints constraints = new TableConstraints(tableModel);
            tableModel.setConstraints(constraints);
            constraints.getUniqueIndexes()
                       .add(new TableConstraintUnique("Notes_Language", null, new String[] {"Code", "Language"}, constraints, null, null));

            TableAlterProcessor.execute(connection, tableModel);

            assertEquals(Map.of("Notes_Language", List.of("Code", "Language")), uniqueConstraints(connection));
        }
    }

    /**
     * #8794: a check the model declares that an existing table lacks is added - the language table of a
     * deployment generated before the check existed.
     */
    @Test
    void aDeclaredCheckIsAddedToAnExistingTable() throws SQLException {
        try (Connection connection = connect("alter_check_added")) {
            createTable(connection, "\"LANGUAGE\" VARCHAR(2)");
            insert(connection, "INSERT INTO \"T_NOTES\" VALUES (1, 'bg')");

            TableAlterProcessor.execute(connection, modelWithLowerCaseCheck());

            assertEquals(Set.of("NOTES_LOWER"), checkConstraints(connection));
            assertThrows(SQLException.class, () -> insert(connection, "INSERT INTO \"T_NOTES\" VALUES (2, 'BG')"),
                    "the check refuses an upper-case code");
        }
    }

    /**
     * #8794: rows that break a declared check refuse it - logged, not thrown - and a later retry adds
     * it once they are fixed, without the table's definition changing.
     */
    @Test
    void aCheckTheRowsBreakIsAddedByALaterRetryOnceTheyAreFixed() throws SQLException {
        try (Connection connection = connect("alter_check_retry")) {
            createTable(connection, "\"LANGUAGE\" VARCHAR(2)");
            insert(connection, "INSERT INTO \"T_NOTES\" VALUES (1, 'BG')");
            Table tableModel = modelWithLowerCaseCheck();

            assertDoesNotThrow(() -> TableAlterProcessor.execute(connection, tableModel), "the refused check is logged, not thrown");
            assertTrue(checkConstraints(connection).isEmpty(), "the upper-case row refuses the check");

            TableAlterProcessor.retryConstraints(connection, tableModel);
            assertTrue(checkConstraints(connection).isEmpty(), "still refused while the row is there");

            insert(connection, "UPDATE \"T_NOTES\" SET \"LANGUAGE\" = 'bg'");
            TableAlterProcessor.retryConstraints(connection, tableModel);

            assertEquals(Set.of("NOTES_LOWER"), checkConstraints(connection));
        }
    }

    @Test
    void aCheckTheTableHasIsNotAddedAgain() throws SQLException {
        try (Connection connection = connect("alter_check_present")) {
            createTable(connection, "\"LANGUAGE\" VARCHAR(2), CONSTRAINT \"NOTES_LOWER\" CHECK (\"LANGUAGE\" = LOWER(\"LANGUAGE\"))");
            Table tableModel = modelWithLowerCaseCheck();

            assertDoesNotThrow(() -> TableAlterProcessor.execute(connection, tableModel));
            TableAlterProcessor.retryConstraints(connection, tableModel);

            assertEquals(Set.of("NOTES_LOWER"), checkConstraints(connection));
        }
    }

    private static Table modelWithLowerCaseCheck() {
        Table tableModel = new Table("T_NOTES");
        new TableColumn("ID", "INTEGER", null, tableModel);
        new TableColumn("LANGUAGE", "VARCHAR", "2", tableModel);
        TableConstraints constraints = new TableConstraints(tableModel);
        tableModel.setConstraints(constraints);
        new TableConstraintCheck("NOTES_LOWER", null, null, constraints, "\"LANGUAGE\" = LOWER(\"LANGUAGE\")");
        return tableModel;
    }

    private static Set<String> checkConstraints(Connection connection) throws SQLException {
        Set<String> checks = new HashSet<>();
        try (Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("SELECT CONSTRAINT_NAME FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS"
                        + " WHERE CONSTRAINT_TYPE = 'CHECK' AND TABLE_NAME = 'T_NOTES'")) {
            while (rs.next()) {
                checks.add(rs.getString(1));
            }
        }
        return checks;
    }

    private static Table modelWithCompositeKey() {
        Table tableModel = new Table("T_NOTES");
        new TableColumn("ID", "INTEGER", null, tableModel);
        new TableColumn("COMPANY", "INTEGER", null, tableModel);
        new TableColumn("NUMBER", "VARCHAR", "100", tableModel);
        TableConstraints constraints = new TableConstraints(tableModel);
        tableModel.setConstraints(constraints);
        constraints.getUniqueIndexes()
                   .add(new TableConstraintUnique("Notes_Company_Number", null, new String[] {"COMPANY", "NUMBER"}, constraints, null,
                           null));
        return tableModel;
    }

    private static Table modelWithIndexes() {
        Table tableModel = new Table("T_NOTES");
        new TableColumn("ID", "INTEGER", null, tableModel);
        new TableColumn("COMPANY", "INTEGER", null, tableModel);
        new TableColumn("NUMBER", "VARCHAR", "100", tableModel);
        return tableModel;
    }

    /** The table's indexes by name, and whether each is unique. */
    private static Map<String, Boolean> indexes(Connection connection) throws SQLException {
        Map<String, Boolean> indexes = new LinkedHashMap<>();
        try (ResultSet rs = connection.getMetaData()
                                      .getIndexInfo(null, null, "T_NOTES", false, false)) {
            while (rs.next()) {
                indexes.put(rs.getString("INDEX_NAME"), !rs.getBoolean("NON_UNIQUE"));
            }
        }
        return indexes;
    }

    private static Map<String, List<String>> uniqueConstraints(Connection connection) throws SQLException {
        Map<String, List<String>> uniques = new LinkedHashMap<>();
        try (Statement statement = connection.createStatement();
                ResultSet rs =
                        statement.executeQuery("SELECT tc.CONSTRAINT_NAME, kcu.COLUMN_NAME FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS tc"
                                + " JOIN INFORMATION_SCHEMA.KEY_COLUMN_USAGE kcu ON kcu.CONSTRAINT_NAME = tc.CONSTRAINT_NAME"
                                + " WHERE tc.CONSTRAINT_TYPE = 'UNIQUE' AND tc.TABLE_NAME = 'T_NOTES' ORDER BY tc.CONSTRAINT_NAME, kcu.ORDINAL_POSITION")) {
            while (rs.next()) {
                uniques.computeIfAbsent(rs.getString(1), name -> new ArrayList<>())
                       .add(rs.getString(2));
            }
        }
        return uniques;
    }

    private static long identityMaximum(Connection connection, String table) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("SELECT IDENTITY_MAXIMUM FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_NAME = '" + table
                        + "' AND COLUMN_NAME = 'ID'")) {
            assertTrue(rs.next());
            return rs.getLong(1);
        }
    }

    private static Connection connect(String database) throws SQLException {
        return DriverManager.getConnection("jdbc:h2:mem:" + database, "sa", "");
    }

    private static void createTable(Connection connection, String columns) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE \"T_NOTES\" (\"ID\" INTEGER, " + columns + ")");
        }
    }

    private static void insert(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static String value(Connection connection, String column) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("SELECT \"" + column + "\" FROM \"T_NOTES\" WHERE \"ID\" = 1")) {
            assertTrue(rs.next(), "Missing row 1");
            return rs.getString(1);
        }
    }

    private static boolean hasColumn(Connection connection, String column) throws SQLException {
        try (ResultSet columns = connection.getMetaData()
                                           .getColumns(null, connection.getSchema(), "T_NOTES", column)) {
            return columns.next();
        }
    }

    private static boolean isNullable(Connection connection, String column) throws SQLException {
        try (ResultSet columns = connection.getMetaData()
                                           .getColumns(null, connection.getSchema(), "T_NOTES", column)) {
            assertTrue(columns.next(), "Missing column [" + column + "]");
            return columns.getInt(11) != DatabaseMetaData.columnNoNulls;
        }
    }

    private static int columnType(Connection connection, String table, String column) throws SQLException {
        try (ResultSet columns = connection.getMetaData()
                                           .getColumns(null, connection.getSchema(), table, column)) {
            assertTrue(columns.next(), "Missing column [" + column + "]");
            return columns.getInt(5);
        }
    }

    private static int columnSize(Connection connection, String table, String column) throws SQLException {
        try (ResultSet columns = connection.getMetaData()
                                           .getColumns(null, connection.getSchema(), table, column)) {
            assertTrue(columns.next(), "Missing column [" + column + "]");
            return columns.getInt(7);
        }
    }

    private static int columnType(Connection connection, String column) throws SQLException {
        try (ResultSet columns = connection.getMetaData()
                                           .getColumns(null, connection.getSchema(), "T_NOTES", column)) {
            assertTrue(columns.next(), "Missing column [" + column + "]");
            return columns.getInt(5);
        }
    }
}
