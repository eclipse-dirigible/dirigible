/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.store.java.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Optional;

import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.data.store.java.store.JavaEntityStore;
import org.eclipse.dirigible.components.database.DatabaseSystem;
import org.eclipse.dirigible.components.database.DirigibleConnection;
import org.eclipse.dirigible.components.database.DirigibleDataSource;
import org.eclipse.dirigible.components.engine.numbering.WriteTransaction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The lock that stands for a whole register (dirigible #9969): its row is made on first use, on a
 * connection of its own, and locked on the unit's connection.
 */
class RegisterLocksTest {

    private static final String URL = "jdbc:h2:mem:register-locks-test;DB_CLOSE_DELAY=-1";

    private Connection unitConnection;

    private JavaEntityStore store;

    private RegisterLocks locks;

    @BeforeEach
    void setUp() throws SQLException {
        unitConnection = DriverManager.getConnection(URL);
        unitConnection.setAutoCommit(false);
        DirigibleDataSource dataSource = mock(DirigibleDataSource.class);
        when(dataSource.getConnection()).thenAnswer(invocation -> dirigible(DriverManager.getConnection(URL)));
        DataSourcesManager dataSources = mock(DataSourcesManager.class);
        when(dataSources.getDefaultDataSource()).thenReturn(dataSource);
        TenantContext tenantContext = mock(TenantContext.class);
        when(tenantContext.isNotInitialized()).thenReturn(true);
        store = mock(JavaEntityStore.class);
        when(store.join(any())).thenAnswer(invocation -> Optional.of(invocation.<WriteTransaction.Work<?>>getArgument(0)
                                                                               .run(unitConnection)));
        locks = new RegisterLocks(dataSources, tenantContext, store);
    }

    /** The H2 connection as the platform's data source hands one out. */
    private static DirigibleConnection dirigible(Connection connection) {
        return (DirigibleConnection) Proxy.newProxyInstance(RegisterLocksTest.class.getClassLoader(),
                new Class<?>[] {DirigibleConnection.class}, (proxy, method, arguments) -> {
                    switch (method.getName()) {
                        case "getDatabaseSystem":
                            return DatabaseSystem.H2;
                        case "isOfType":
                            return arguments[0] == DatabaseSystem.H2;
                        default:
                            try {
                                return method.invoke(connection, arguments);
                            } catch (InvocationTargetException e) {
                                throw e.getCause();
                            }
                    }
                });
    }

    @AfterEach
    void tearDown() throws SQLException {
        unitConnection.rollback();
        try (Statement statement = unitConnection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS \"DIRIGIBLE_REGISTER_LOCKS\"");
        }
        unitConnection.close();
    }

    @Test
    void theRowOfARegisterIsMadeOnceAndLockedOnTheUnitsConnection() throws SQLException {
        locks.lock("journal/FiscalPeriod", false);
        locks.lock("journal/FiscalPeriod", true);
        locks.lock("O'Brien_ledger/FiscalPeriod", false);

        try (Connection other = DriverManager.getConnection(URL);
                Statement statement = other.createStatement();
                ResultSet rows = statement.executeQuery("SELECT \"LOCK_NAME\" FROM \"DIRIGIBLE_REGISTER_LOCKS\" ORDER BY 1")) {
            rows.next();
            assertEquals("O'Brien_ledger/FiscalPeriod", rows.getString(1));
            rows.next();
            assertEquals("journal/FiscalPeriod", rows.getString(1), "made by its own committed connection, one row per register");
            assertEquals(false, rows.next());
        }
    }

    @Test
    void theLockIsHeldUntilTheUnitEnds() throws SQLException {
        locks.lock("journal/FiscalPeriod", true);

        try (Connection other = DriverManager.getConnection(URL + ";LOCK_TIMEOUT=200"); Statement statement = other.createStatement()) {
            other.setAutoCommit(false);
            assertThrows(SQLException.class, () -> statement.executeQuery(
                    "SELECT \"LOCK_NAME\" FROM \"DIRIGIBLE_REGISTER_LOCKS\" WHERE \"LOCK_NAME\" = 'journal/FiscalPeriod' FOR UPDATE"),
                    "another transaction waits for the unit's lock");
            other.rollback();
        }
        unitConnection.commit();
        try (Connection other = DriverManager.getConnection(URL);
                Statement statement = other.createStatement();
                ResultSet row = statement.executeQuery(
                        "SELECT \"LOCK_NAME\" FROM \"DIRIGIBLE_REGISTER_LOCKS\" WHERE \"LOCK_NAME\" = 'journal/FiscalPeriod' FOR UPDATE")) {
            assertEquals(true, row.next(), "and free once it committed");
        }
    }

    /** A tenant's data replaced by an import empties the table under the node's memory of its rows. */
    @Test
    void aRowThatWentAwayIsMadeAgain() throws SQLException {
        locks.lock("journal/FiscalPeriod", false);
        unitConnection.commit();
        try (Connection other = DriverManager.getConnection(URL); Statement statement = other.createStatement()) {
            statement.executeUpdate("DELETE FROM \"DIRIGIBLE_REGISTER_LOCKS\"");
        }

        locks.lock("journal/FiscalPeriod", false);

        try (Connection other = DriverManager.getConnection(URL);
                Statement statement = other.createStatement();
                ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM \"DIRIGIBLE_REGISTER_LOCKS\"")) {
            rows.next();
            assertEquals(1, rows.getInt(1));
        }
    }

    @Test
    void outsideAUnitOfWorkTheLockIsRefused() {
        doReturn(Optional.empty()).when(store)
                                  .join(any());

        assertThrows(IllegalStateException.class, () -> locks.lock("journal/FiscalPeriod", false));
    }

    @Test
    void aNameOutsideTheColumnIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> locks.lock(" ", false));
        assertThrows(IllegalArgumentException.class, () -> locks.lock("x".repeat(RegisterLocks.NAME_MAX_LENGTH + 1), false));
    }
}
