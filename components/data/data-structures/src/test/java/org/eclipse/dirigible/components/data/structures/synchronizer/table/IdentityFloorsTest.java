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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import org.eclipse.dirigible.components.base.readiness.PlatformReadiness;
import org.eclipse.dirigible.components.data.structures.domain.Table;
import org.eclipse.dirigible.components.data.structures.domain.TableColumn;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The floor of an identity column's generated values (dirigible #9275), against a real H2 instance:
 * a create starts the identity there, and an alter brings a live table's identity to the floor its
 * definition declares.
 */
class IdentityFloorsTest {

    private static final long FLOOR = 1_000_000_000_000L;

    @AfterEach
    void resetState() {
        PlatformReadiness.getInstance()
                         .reset();
    }

    @Test
    void aCreatedTableGeneratesItsFirstKeyAtTheFloor() throws SQLException {
        try (Connection connection = connect("floor_create")) {
            TableCreateProcessor.execute(connection, cities(FLOOR));

            assertEquals(FLOOR, IdentityFloors.liveStart(connection, null, "T_CITY", "ID"));
            assertEquals(FLOOR, insert(connection, "Sofia"));
            assertEquals(FLOOR + 1, insert(connection, "Plovdiv"));
        }
    }

    @Test
    void aTableWithoutAFloorStartsAtOne() throws SQLException {
        try (Connection connection = connect("floor_none")) {
            TableCreateProcessor.execute(connection, cities(null));

            assertEquals(1L, IdentityFloors.liveStart(connection, null, "T_CITY", "ID"));
            assertEquals(1L, insert(connection, "Sofia"));
        }
    }

    @Test
    void aFloorOnAColumnThatIsNoIdentityIsRefused() {
        Table table = new Table("T_CITY");
        table.setSchema(null);
        TableColumn code = new TableColumn("CODE", "BIGINT", null, false, true, null, "0", "0", false, false, table);
        code.setIdentityStart(FLOOR);

        assertThrows(IllegalArgumentException.class, () -> {
            try (Connection connection = connect("floor_refused")) {
                TableCreateProcessor.execute(connection, table);
            }
        });
    }

    /**
     * A floor added to a table that already exists and holds seeded rows: the alter moves the start and
     * the counter, so the next create gets the floor - and a second alter, with nothing to change,
     * leaves the counter where the rows put it.
     */
    @Test
    void anAlterBringsAnExistingIdentityToTheFloor() throws SQLException {
        try (Connection connection = connect("floor_alter")) {
            TableCreateProcessor.execute(connection, cities(null));
            try (Statement statement = connection.createStatement()) {
                statement.execute("INSERT INTO \"T_CITY\" (\"ID\", \"NAME\") VALUES (68134, 'Sofia'), (56784, 'Plovdiv')");
            }

            TableAlterProcessor.execute(connection, cities(FLOOR));

            assertEquals(FLOOR, IdentityFloors.liveStart(connection, null, "T_CITY", "ID"));
            assertEquals(FLOOR, insert(connection, "Varna"));

            TableAlterProcessor.execute(connection, cities(FLOOR));

            assertEquals(FLOOR + 1, insert(connection, "Burgas"));
        }
    }

    /**
     * #9312: an INTEGER identity holding rows, re-declared {@code long} with a floor past the INTEGER
     * range, is widened and brought to the floor by the same alter - the widening does not leave the
     * identity at the INTEGER bounds, where the floor would be refused.
     */
    @Test
    void aWidenedIdentityTakesAFloorPastItsFormerRange() throws SQLException {
        try (Connection connection = connect("floor_widen")) {
            TableCreateProcessor.execute(connection, cities("INTEGER", null));
            insert(connection, "Sofia");
            insert(connection, "Plovdiv");

            TableAlterProcessor.execute(connection, cities("BIGINT", FLOOR));

            assertEquals(FLOOR, IdentityFloors.liveStart(connection, null, "T_CITY", "ID"));
            assertEquals(FLOOR, insert(connection, "Varna"));
        }
    }

    /**
     * #9312: an identity widened before it took its bounds along - still ending at the INTEGER maximum
     * - is brought to its floor all the same.
     */
    @Test
    void anIdentityWidenedEarlierTakesAFloorPastItsFormerRange() throws SQLException {
        try (Connection connection = connect("floor_widened")) {
            TableCreateProcessor.execute(connection, cities("INTEGER", null));
            insert(connection, "Sofia");
            try (Statement statement = connection.createStatement()) {
                statement.execute("ALTER TABLE \"T_CITY\" ALTER COLUMN \"ID\" SET DATA TYPE BIGINT");
            }

            TableAlterProcessor.execute(connection, cities("BIGINT", FLOOR));

            assertEquals(FLOOR, insert(connection, "Varna"));
        }
    }

    /**
     * #9598: where the counter stands, read from the catalog - a deleted highest row does not move it.
     */
    @Test
    void theNextValueIsWhereTheCounterStands() throws SQLException {
        try (Connection connection = connect("counter_next")) {
            TableCreateProcessor.execute(connection, cities(null));
            assertEquals(1L, IdentityFloors.liveNext(connection, null, "T_CITY", "ID"));
            insert(connection, "Sofia");
            long plovdiv = insert(connection, "Plovdiv");
            try (Statement statement = connection.createStatement()) {
                statement.execute("DELETE FROM \"T_CITY\" WHERE \"ID\" = " + plovdiv);
            }

            assertEquals(plovdiv + 1, IdentityFloors.liveNext(connection, null, "T_CITY", "ID"));
            assertNull(IdentityFloors.liveNext(connection, null, "T_CITY", "NAME"), "a column that is no identity has no counter");
        }
    }

    private static Table cities(Long floor) {
        return cities("BIGINT", floor);
    }

    private static Table cities(String keyType, Long floor) {
        Table table = new Table("T_CITY");
        table.setSchema(null);
        TableColumn id = new TableColumn("ID", keyType, null, false, true, null, "0", "0", false, true, table);
        id.setIdentityStart(floor);
        new TableColumn("NAME", "VARCHAR", "40", true, false, null, "0", "0", false, table);
        return table;
    }

    private static long insert(Connection connection, String name) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("INSERT INTO \"T_CITY\" (\"NAME\") VALUES ('" + name + "')", Statement.RETURN_GENERATED_KEYS);
            try (ResultSet keys = statement.getGeneratedKeys()) {
                assertTrue(keys.next(), "no generated key");
                return keys.getLong(1);
            }
        }
    }

    private static Connection connect(String database) throws SQLException {
        return DriverManager.getConnection("jdbc:h2:mem:" + database, "sa", "");
    }
}
