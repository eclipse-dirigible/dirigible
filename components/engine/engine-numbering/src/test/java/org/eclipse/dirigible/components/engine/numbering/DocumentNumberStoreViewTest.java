/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.numbering;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.database.DatabaseSystem;
import org.eclipse.dirigible.components.database.DirigibleConnection;
import org.eclipse.dirigible.components.database.DirigibleDataSource;
import org.junit.jupiter.api.Test;

/**
 * A partition source may be a view: it is read, though {@code existsTable} answers for tables only
 * (#9874).
 */
class DocumentNumberStoreViewTest {

    private static final String URL = "jdbc:h2:mem:numbering_partition_view;DB_CLOSE_DELAY=-1";

    @Test
    void aViewIsReadAsThePartitionSource() throws Exception {
        try (Connection connection = DriverManager.getConnection(URL, "sa", ""); Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE \"BRANCH_ROWS\" (\"CODE\" VARCHAR(10), \"NAME\" VARCHAR(20))");
            statement.execute("INSERT INTO \"BRANCH_ROWS\" VALUES ('SOF', 'Sofia')");
            statement.execute("CREATE VIEW \"BRANCHES\" AS SELECT * FROM \"BRANCH_ROWS\"");

            DirigibleDataSource dataSource = mock(DirigibleDataSource.class);
            when(dataSource.getConnection()).thenAnswer(invocation -> connect());
            DataSourcesManager dataSources = mock(DataSourcesManager.class);
            when(dataSources.getDefaultDataSource()).thenReturn(dataSource);

            List<DocumentNumberStore.PartitionValue> values =
                    new DocumentNumberStore(dataSources, null).readPartitionSource("BRANCHES", "CODE", "NAME");

            assertEquals(List.of(new DocumentNumberStore.PartitionValue("SOF", "Sofia")), values);
        } finally {
            try (Connection connection = DriverManager.getConnection(URL, "sa", ""); Statement statement = connection.createStatement()) {
                statement.execute("DROP ALL OBJECTS");
            }
        }
    }

    private static DirigibleConnection connect() throws SQLException {
        DirigibleConnection connection = mock(DirigibleConnection.class, delegatesTo(DriverManager.getConnection(URL, "sa", "")));
        doReturn(DatabaseSystem.H2).when(connection)
                                   .getDatabaseSystem();
        return connection;
    }
}
