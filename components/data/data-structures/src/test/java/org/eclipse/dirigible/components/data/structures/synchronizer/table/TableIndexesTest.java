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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.eclipse.dirigible.components.base.readiness.PlatformReadiness;
import org.eclipse.dirigible.components.data.structures.domain.Table;
import org.eclipse.dirigible.components.data.structures.domain.TableColumn;
import org.eclipse.dirigible.components.data.structures.domain.TableConstraintUnique;
import org.eclipse.dirigible.components.data.structures.domain.TableConstraints;
import org.eclipse.dirigible.components.data.structures.domain.TableIndex;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The plain indexes of a table (#9488): how they are named, which declared ones are created, and
 * that nothing is ever dropped - the decision on its own, and the create and alter paths against a
 * real H2 instance.
 */
class TableIndexesTest {

    private static final String RELATION_INDEX = "IDX_T_LINES_PARENT";

    @AfterEach
    void resetState() {
        PlatformReadiness.getInstance()
                         .reset();
    }

    @Test
    void aNameIsThePrefixTheTableAndTheColumns() {
        assertEquals("IDX_PERFKIDS_DAY_LINE_DAY_LINE_TIMESHEET", TableIndexes.nameOf("PERFKIDS_DAY_LINE", "DAY_LINE_TIMESHEET"));
        assertEquals("IDX_T_A_B", TableIndexes.nameOf("T", "A", "B"));
    }

    @Test
    void aLongNameIsCutToTheShortestLimitAndStaysStableAndDistinct() {
        String table = "SALESORDERMANAGEMENT_SALES_ORDER_ITEM_DELIVERY_SCHEDULE";
        String first = TableIndexes.nameOf(table, "SALES_ORDER_ITEM_DELIVERY_SCHEDULE_WAREHOUSE");
        String second = TableIndexes.nameOf(table, "SALES_ORDER_ITEM_DELIVERY_SCHEDULE_CARRIER");

        assertEquals(TableIndexes.MAX_NAME_LENGTH, first.length());
        assertEquals(TableIndexes.MAX_NAME_LENGTH, second.length());
        assertEquals(first, TableIndexes.nameOf(table, "SALES_ORDER_ITEM_DELIVERY_SCHEDULE_WAREHOUSE"), "the same on every run");
        assertNotEquals(first, second, "two names that share their first 63 characters stay apart");
        assertTrue(first.startsWith("IDX_SALESORDERMANAGEMENT_SALES_ORDER_ITEM_DELIVERY_SCH"), first);
    }

    @Test
    void aDeclaredIndexTheTableLacksIsMissing() {
        assertEquals(List.of(RELATION_INDEX), names(TableIndexes.missing(lines(), List.of(List.of("ID")))));
    }

    @Test
    void anIndexLeadingWithTheColumnUnderAnotherNameCoversIt() {
        assertTrue(TableIndexes.missing(lines(), List.of(List.of("PARENT")))
                               .isEmpty(),
                "a hand-made index over the column");
        assertTrue(TableIndexes.missing(lines(), List.of(List.of("PARENT", "DAY")))
                               .isEmpty(),
                "a hand-made composite index that leads with the column");
    }

    @Test
    void anIndexThatOnlyContainsTheColumnDoesNotCoverIt() {
        assertEquals(List.of(RELATION_INDEX), names(TableIndexes.missing(lines(), List.of(List.of("DAY", "PARENT")))));
    }

    @Test
    void aKeyOfTheModelLeadingWithTheColumnCoversIt() {
        Table composite = lines();
        unique(composite, "PARENT", "DAY");
        assertTrue(TableIndexes.missing(composite, List.of())
                               .isEmpty(),
                "a composite unique key that leads with the column");

        Table uniqueEntry = lines();
        index(uniqueEntry, "LINES_KEY", "PARENT", "DAY");
        uniqueEntry.getIndexes()
                   .get(1)
                   .setUnique(true);
        assertTrue(TableIndexes.missing(uniqueEntry, List.of())
                               .isEmpty(),
                "the same key declared as a unique entry of the indexes");

        Table trailing = lines();
        unique(trailing, "DAY", "PARENT");
        assertEquals(List.of(RELATION_INDEX), names(TableIndexes.missing(trailing, List.of())),
                "a key the column only takes part in does not");

        Table uniqueColumn = new Table("T_LINES");
        new TableColumn("ID", "INTEGER", null, false, true, uniqueColumn);
        new TableColumn("PARENT", "INTEGER", null, true, false, null, null, null, true, uniqueColumn);
        index(uniqueColumn, RELATION_INDEX, "PARENT");
        assertTrue(TableIndexes.missing(uniqueColumn, List.of())
                               .isEmpty(),
                "a unique column");
    }

    @Test
    void theSameColumnsAreIndexedOnceAndAnUndeclaredColumnIsLeftOut() {
        Table tableModel = lines();
        index(tableModel, "IDX_SECOND", "PARENT");
        index(tableModel, "IDX_GONE", "REMOVED");

        assertEquals(List.of(RELATION_INDEX), names(TableIndexes.missing(tableModel, List.of())));
    }

    @Test
    void aUniqueDeclaredIndexIsNotThisPathsToCreate() {
        Table tableModel = lines();
        tableModel.getIndexes()
                  .get(0)
                  .setUnique(true);

        assertTrue(TableIndexes.missing(tableModel, List.of())
                               .isEmpty());
    }

    @Test
    void aNewTableIsCreatedWithItsDeclaredIndex() throws SQLException {
        try (Connection connection = connect("index_created_with_table")) {
            Table tableModel = lines();
            tableModel.setSchema(null);

            TableCreateProcessor.execute(connection, tableModel, true);

            assertEquals(List.of("PARENT"), indexes(connection).get(RELATION_INDEX));
        }
    }

    @Test
    void anExistingTableGetsTheIndexAndASecondRunAddsNothing() throws SQLException {
        try (Connection connection = connect("index_added_to_existing")) {
            createLines(connection);
            assertFalse(indexes(connection).containsKey(RELATION_INDEX));

            TableAlterProcessor.execute(connection, lines());
            Map<String, List<String>> afterFirst = indexes(connection);
            TableAlterProcessor.execute(connection, lines());

            assertEquals(List.of("PARENT"), afterFirst.get(RELATION_INDEX));
            assertEquals(afterFirst, indexes(connection), "a second run has nothing to add");
        }
    }

    @Test
    void anIndexMadeByHandIsNeverDroppedAndNeverDuplicated() throws SQLException {
        try (Connection connection = connect("index_by_hand_kept")) {
            createLines(connection);
            execute(connection, "CREATE INDEX \"BY_HAND_DAY\" ON \"T_LINES\" (\"DAY\")");
            execute(connection, "CREATE INDEX \"BY_HAND_PARENT\" ON \"T_LINES\" (\"PARENT\", \"DAY\")");

            TableAlterProcessor.execute(connection, lines());

            Map<String, List<String>> indexes = indexes(connection);
            assertEquals(List.of("DAY"), indexes.get("BY_HAND_DAY"), "an index the model does not declare stays");
            assertEquals(List.of("PARENT", "DAY"), indexes.get("BY_HAND_PARENT"));
            assertFalse(indexes.containsKey(RELATION_INDEX), "the column is already led by an index: " + indexes);
        }
    }

    @Test
    void anIndexTheModelNoLongerDeclaresStays() throws SQLException {
        try (Connection connection = connect("index_undeclared_kept")) {
            createLines(connection);
            TableAlterProcessor.execute(connection, lines());
            Table withoutIndex = lines();
            withoutIndex.getIndexes()
                        .clear();

            TableAlterProcessor.execute(connection, withoutIndex);

            assertEquals(List.of("PARENT"), indexes(connection).get(RELATION_INDEX));
        }
    }

    /**
     * An index name is unique in the schema, so another table's index of the same name refuses the
     * statement. The alter goes on - the column it also declares is added - and a later retry creates
     * the index once the name is free.
     */
    @Test
    void aRefusedIndexDoesNotFailTheAlterAndIsCreatedByALaterRetry() throws SQLException {
        try (Connection connection = connect("index_refused_retried")) {
            createLines(connection);
            execute(connection, "CREATE TABLE \"T_OTHER\" (\"ID\" INTEGER)");
            execute(connection, "CREATE INDEX \"" + RELATION_INDEX + "\" ON \"T_OTHER\" (\"ID\")");
            Table tableModel = lines();
            new TableColumn("NOTE", "VARCHAR", "20", tableModel);

            assertDoesNotThrow(() -> TableAlterProcessor.execute(connection, tableModel));
            assertTrue(indexes(connection).values()
                                          .stream()
                                          .noneMatch(List.of("PARENT")::equals));
            try (ResultSet rs = connection.getMetaData()
                                          .getColumns(null, null, "T_LINES", "NOTE")) {
                assertTrue(rs.next(), "the table's other changes stand");
            }

            execute(connection, "DROP INDEX \"" + RELATION_INDEX + "\"");
            TableAlterProcessor.retryConstraints(connection, tableModel);

            assertEquals(List.of("PARENT"), indexes(connection).get(RELATION_INDEX));
        }
    }

    /** A child table with a relation column and the index a schema declares for it. */
    private static Table lines() {
        Table tableModel = new Table("T_LINES");
        new TableColumn("ID", "INTEGER", null, false, true, tableModel);
        new TableColumn("DAY", "DATE", null, tableModel);
        new TableColumn("PARENT", "INTEGER", null, tableModel);
        index(tableModel, RELATION_INDEX, "PARENT");
        return tableModel;
    }

    private static void index(Table tableModel, String name, String... columns) {
        TableIndex index = new TableIndex();
        index.setName(name);
        index.setType("");
        index.setColumns(columns);
        index.setTable(tableModel);
        tableModel.getIndexes()
                  .add(index);
    }

    private static void unique(Table tableModel, String... columns) {
        TableConstraints constraints = new TableConstraints(tableModel);
        tableModel.setConstraints(constraints);
        constraints.getUniqueIndexes()
                   .add(new TableConstraintUnique("LINES_KEY", null, columns, constraints, null, null));
    }

    private static List<String> names(List<TableIndex> indexes) {
        return indexes.stream()
                      .map(TableIndex::getName)
                      .toList();
    }

    private static Connection connect(String database) throws SQLException {
        return DriverManager.getConnection("jdbc:h2:mem:" + database, "sa", "");
    }

    private static void createLines(Connection connection) throws SQLException {
        execute(connection, "CREATE TABLE \"T_LINES\" (\"ID\" INTEGER NOT NULL PRIMARY KEY, \"DAY\" DATE, \"PARENT\" INTEGER)");
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    /** The columns of the table's indexes that are not its primary key's, by index name. */
    private static Map<String, List<String>> indexes(Connection connection) throws SQLException {
        Map<String, List<String>> indexes = new TreeMap<>();
        try (ResultSet rs = connection.getMetaData()
                                      .getIndexInfo(null, null, "T_LINES", false, false)) {
            while (rs.next()) {
                if (!rs.getString("INDEX_NAME")
                       .startsWith("PRIMARY_KEY")) {
                    indexes.computeIfAbsent(rs.getString("INDEX_NAME"), name -> new ArrayList<>())
                           .add(rs.getString("COLUMN_NAME"));
                }
            }
        }
        return indexes;
    }

}
