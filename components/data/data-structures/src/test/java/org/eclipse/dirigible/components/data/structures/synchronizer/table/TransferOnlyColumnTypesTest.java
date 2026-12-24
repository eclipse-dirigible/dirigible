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

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

import org.eclipse.dirigible.components.data.structures.domain.Table;
import org.eclipse.dirigible.components.data.structures.domain.TableColumn;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * UUID and TIMESTAMP WITH TIME ZONE exist for the data transfer, which creates a table from what a
 * source database reports. A table definition (a {@code .table} or {@code .schema}) is not one of
 * its users: a column of these types is refused at once, as it always was, instead of being created
 * and then failing every re-publish in the alter path, which cannot read the type back.
 */
class TransferOnlyColumnTypesTest {

    @ParameterizedTest
    @ValueSource(strings = {"UUID", "TIMESTAMP WITH TIME ZONE"})
    void aTableDefinitionRefusesTheTypeAtCreate(String type) throws SQLException {
        try (Connection connection =
                DriverManager.getConnection("jdbc:h2:mem:transfer_only_create_" + type.length() + ";DB_CLOSE_DELAY=-1")) {
            Table tableModel = new Table("T_ITEM");
            tableModel.setSchema(null);
            new TableColumn("ID", "INTEGER", null, false, true, tableModel);
            new TableColumn("VALUE", type, null, tableModel);

            Exception refusal = assertThrows(Exception.class, () -> TableCreateProcessor.execute(connection, tableModel));

            assertTrue(refusal.getMessage()
                              .contains("DataType not found"),
                    refusal.getMessage());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"UUID", "TIMESTAMP WITH TIME ZONE"})
    void aTableDefinitionRefusesTheTypeAtAlter(String type) throws SQLException {
        try (Connection connection =
                DriverManager.getConnection("jdbc:h2:mem:transfer_only_alter_" + type.length() + ";DB_CLOSE_DELAY=-1")) {
            try (var statement = connection.createStatement()) {
                statement.execute("CREATE TABLE \"T_ITEM\" (\"ID\" INTEGER PRIMARY KEY, \"VALUE\" " + type + ")");
            }
            Table tableModel = new Table("T_ITEM");
            tableModel.setSchema(null);
            new TableColumn("ID", "INTEGER", null, false, true, tableModel);
            new TableColumn("VALUE", type, null, tableModel);

            Exception refusal = assertThrows(Exception.class, () -> TableAlterProcessor.execute(connection, tableModel));

            assertTrue(refusal.getMessage()
                              .contains("DataType not found"),
                    refusal.getMessage());
        }
    }
}
