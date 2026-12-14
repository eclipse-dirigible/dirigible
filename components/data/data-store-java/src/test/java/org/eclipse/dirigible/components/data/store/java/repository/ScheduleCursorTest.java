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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;

import org.eclipse.dirigible.components.base.spring.BeanProvider;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.database.DatabaseSystem;
import org.eclipse.dirigible.components.database.DirigibleConnection;
import org.eclipse.dirigible.components.database.DirigibleDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/**
 * The cursor of a batched schedule (#9344) is a row of the tenant's database: what one tick stores,
 * the next one reads, and a tick holds the row locked until it closes.
 */
class ScheduleCursorTest {

    private static final String SCHEDULE = "gen.events.app.SweepJob";

    /** A stand-in for a generated entity: its key is a public field, as a generated one's is. */
    public static class IntegerKeyed {

        /** The key. */
        public Integer Id;
    }

    /** A stand-in for a generated entity with a {@code long} key. */
    public static class LongKeyed {

        /** The key. */
        public Long Id;
    }

    private MockedStatic<BeanProvider> beans;

    private String url;

    @BeforeEach
    void setUp() throws SQLException {
        // A short lock timeout, so a second lock of a held cursor fails fast instead of waiting.
        url = "jdbc:h2:mem:cursor-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=200";
        DirigibleDataSource dataSource = mock(DirigibleDataSource.class);
        when(dataSource.getConnection()).thenAnswer(invocation -> h2Connection());
        DataSourcesManager dataSourcesManager = mock(DataSourcesManager.class);
        when(dataSourcesManager.getDefaultDataSource()).thenReturn(dataSource);
        beans = mockStatic(BeanProvider.class);
        beans.when(() -> BeanProvider.getBean(DataSourcesManager.class))
             .thenReturn(dataSourcesManager);
    }

    @AfterEach
    void tearDown() {
        beans.close();
    }

    @Test
    void a_new_schedule_has_no_pass_in_progress() {
        try (ScheduleCursor cursor = ScheduleCursor.lock(SCHEDULE, IntegerKeyed.class, "Id")) {
            assertNull(cursor.after());
        }
    }

    @Test
    void the_next_lock_reads_the_key_the_previous_one_stored_in_the_key_type() {
        try (ScheduleCursor cursor = ScheduleCursor.lock(SCHEDULE, IntegerKeyed.class, "Id")) {
            cursor.advance(42);
        }
        try (ScheduleCursor cursor = ScheduleCursor.lock(SCHEDULE, IntegerKeyed.class, "Id")) {
            assertEquals(Integer.valueOf(42), cursor.after());
        }
        try (ScheduleCursor cursor = ScheduleCursor.lock(SCHEDULE, LongKeyed.class, "Id")) {
            assertEquals(Long.valueOf(42), cursor.after());
        }
    }

    @Test
    void a_cleared_cursor_ends_the_pass() {
        try (ScheduleCursor cursor = ScheduleCursor.lock(SCHEDULE, IntegerKeyed.class, "Id")) {
            cursor.advance(7);
        }
        try (ScheduleCursor cursor = ScheduleCursor.lock(SCHEDULE, IntegerKeyed.class, "Id")) {
            cursor.clear();
        }
        try (ScheduleCursor cursor = ScheduleCursor.lock(SCHEDULE, IntegerKeyed.class, "Id")) {
            assertNull(cursor.after());
        }
    }

    @Test
    void schedules_keep_cursors_of_their_own() {
        try (ScheduleCursor cursor = ScheduleCursor.lock(SCHEDULE, IntegerKeyed.class, "Id")) {
            cursor.advance(3);
        }
        try (ScheduleCursor cursor = ScheduleCursor.lock("gen.events.app.OtherJob", IntegerKeyed.class, "Id")) {
            assertNull(cursor.after());
        }
    }

    @Test
    void a_held_cursor_cannot_be_locked_again_until_it_is_closed() {
        try (ScheduleCursor held = ScheduleCursor.lock(SCHEDULE, IntegerKeyed.class, "Id")) {
            held.advance(5);
            assertThrows(IllegalStateException.class, () -> ScheduleCursor.lock(SCHEDULE, IntegerKeyed.class, "Id"));
        }
        try (ScheduleCursor cursor = ScheduleCursor.lock(SCHEDULE, IntegerKeyed.class, "Id")) {
            assertEquals(5, cursor.after());
        }
    }

    @Test
    void an_unknown_key_property_is_refused() {
        assertThrows(IllegalArgumentException.class, () -> ScheduleCursor.lock(SCHEDULE, IntegerKeyed.class, "Missing"));
    }

    private DirigibleConnection h2Connection() throws SQLException {
        Connection connection = DriverManager.getConnection(url);
        return (DirigibleConnection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {DirigibleConnection.class},
                (proxy, method, args) -> {
                    if ("getDatabaseSystem".equals(method.getName())) {
                        return DatabaseSystem.H2;
                    }
                    if ("isOfType".equals(method.getName())) {
                        return args[0] == DatabaseSystem.H2;
                    }
                    try {
                        return method.invoke(connection, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }
}
