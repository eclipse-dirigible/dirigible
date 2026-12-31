/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.structures.synchronizer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import io.opentelemetry.api.OpenTelemetry;
import org.eclipse.dirigible.components.base.artefact.ArtefactLifecycle;
import org.eclipse.dirigible.components.base.artefact.ArtefactPhase;
import org.eclipse.dirigible.components.base.artefact.topology.TopologyWrapper;
import org.eclipse.dirigible.components.base.synchronizer.SynchronizerCallback;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.data.structures.domain.Schema;
import org.eclipse.dirigible.components.data.structures.domain.Table;
import org.eclipse.dirigible.components.data.structures.domain.TableColumn;
import org.eclipse.dirigible.components.data.structures.service.TableService;
import org.eclipse.dirigible.components.data.structures.service.ViewService;
import org.eclipse.dirigible.components.database.DatabaseSystem;
import org.eclipse.dirigible.components.database.DirigibleConnection;
import org.eclipse.dirigible.components.database.DirigibleDataSource;
import org.eclipse.dirigible.components.open.telemetry.OpenTelemetryProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;

/**
 * What the database refuses for a {@code .table} file is recorded FAILED and attempted again, and
 * the cleanup of a removed file drops nothing but an empty table of exactly its name (#9858).
 */
class TablesSynchronizerRefusalTest {

    private static final String URL = "jdbc:h2:mem:tables_synchronizer_refusal;DB_CLOSE_DELAY=-1";

    private final AtomicReference<String> tenantId = new AtomicReference<>("one");
    private final TableService service = mock(TableService.class);
    private final SynchronizerCallback callback = mock(SynchronizerCallback.class);
    private final List<ArtefactLifecycle> states = new ArrayList<>();

    /** What a statement has to contain to be refused. */
    private String refusedSql;
    private TablesSynchronizer synchronizer;

    @BeforeAll
    static void withoutTelemetry() {
        ApplicationContext context = mock(ApplicationContext.class);
        when(context.getBean(OpenTelemetry.class)).thenReturn(OpenTelemetry.noop());
        new OpenTelemetryProvider().setApplicationContext(context);
    }

    @BeforeEach
    void setUp() throws SQLException {
        DirigibleDataSource dataSource = mock(DirigibleDataSource.class);
        when(dataSource.getConnection()).thenAnswer(invocation -> connection());
        DataSourcesManager dataSources = mock(DataSourcesManager.class);
        when(dataSources.getDefaultDataSource()).thenReturn(dataSource);
        when(service.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        Tenant tenant = mock(Tenant.class);
        when(tenant.getId()).thenAnswer(invocation -> tenantId.get());
        TenantContext tenantContext = mock(TenantContext.class);
        when(tenantContext.getCurrentTenant()).thenReturn(tenant);
        synchronizer = new TablesSynchronizer(service, dataSources, tenantContext, mock(ViewService.class)) {
            @Override
            public boolean multitenantExecution() {
                return false; // one database, without the application's tenants
            }
        };
        doAnswer(invocation -> {
            state(invocation.getArgument(1), invocation.getArgument(2), "");
            return null;
        }).when(callback)
          .registerState(any(), any(TopologyWrapper.class), any(ArtefactLifecycle.class));
        doAnswer(invocation -> {
            state(invocation.getArgument(1), invocation.getArgument(2), invocation.<Throwable>getArgument(3)
                                                                                  .getMessage());
            return null;
        }).when(callback)
          .registerState(any(), any(TopologyWrapper.class), any(ArtefactLifecycle.class), any(Throwable.class));
        synchronizer.setCallback(callback);
    }

    private void state(TopologyWrapper<?> wrapper, ArtefactLifecycle lifecycle, String error) {
        states.add(lifecycle);
        wrapper.getArtefact()
               .setLifecycle(lifecycle);
        wrapper.getArtefact()
               .setError(error);
    }

    @AfterEach
    void tearDown() throws SQLException {
        execute("DROP ALL OBJECTS");
    }

    @Test
    void aRefusedCreationIsFailedAndRetriedOnAnIdleInstanceWhereItWasRefused() throws SQLException {
        Table table = table("T_ORDER");
        table.setLifecycle(ArtefactLifecycle.NEW);
        TopologyWrapper<Table> wrapper = new TopologyWrapper<>(table, new HashMap<>(), synchronizer);
        refusedSql = "CREATE TABLE";

        assertThat(synchronizer.completeImpl(wrapper, ArtefactPhase.CREATE)).isFalse();
        assertThat(table.getLifecycle()).isEqualTo(ArtefactLifecycle.FAILED);
        assertThat(table.getError()).contains("no CREATE TABLE");

        refusedSql = null;
        tenantId.set("two");
        table.setLifecycle(ArtefactLifecycle.NEW);
        assertThat(synchronizer.completeImpl(wrapper, ArtefactPhase.CREATE)).isTrue();
        execute("DROP TABLE \"T_ORDER\"");
        table.setLifecycle(ArtefactLifecycle.FAILED);
        assertThat(synchronizer.completeImpl(wrapper, ArtefactPhase.START)).isTrue();
        assertThat(exists("T_ORDER")).as("tenant two accepted it, nothing is attempted there")
                                     .isFalse();

        tenantId.set("one");
        table.setLifecycle(ArtefactLifecycle.FAILED);
        assertThat(synchronizer.completeImpl(wrapper, ArtefactPhase.START)).isTrue();
        assertThat(table.getLifecycle()).isEqualTo(ArtefactLifecycle.CREATED);
        assertThat(exists("T_ORDER")).isTrue();
    }

    /**
     * An idle instance retries a failed table every 30 seconds in every tenant: storing the state is
     * left to the tenants something changed for.
     */
    @Test
    void aRetryStoresNothingWhereNothingChanged() throws SQLException {
        Table table = table("T_ORDER");
        table.setLifecycle(ArtefactLifecycle.NEW);
        TopologyWrapper<Table> wrapper = new TopologyWrapper<>(table, new HashMap<>(), synchronizer);
        refusedSql = "CREATE TABLE";
        synchronizer.completeImpl(wrapper, ArtefactPhase.CREATE);
        tenantId.set("two");
        refusedSql = null;
        table.setLifecycle(ArtefactLifecycle.NEW);
        synchronizer.completeImpl(wrapper, ArtefactPhase.CREATE);
        states.clear();

        table.setLifecycle(ArtefactLifecycle.FAILED);
        assertThat(synchronizer.completeImpl(wrapper, ArtefactPhase.START)).isTrue();
        assertThat(states).as("nothing was attempted for tenant two")
                          .isEmpty();

        execute("DROP TABLE \"T_ORDER\"");
        tenantId.set("one");
        refusedSql = "CREATE TABLE";
        assertThat(synchronizer.completeImpl(wrapper, ArtefactPhase.START)).isFalse();
        assertThat(states).as("refused as before")
                          .isEmpty();
        assertThat(table.getLifecycle()).isEqualTo(ArtefactLifecycle.FAILED);

        refusedSql = null;
        assertThat(synchronizer.completeImpl(wrapper, ArtefactPhase.START)).isTrue();
        assertThat(states).containsExactly(ArtefactLifecycle.CREATED);
    }

    @Test
    void aFailedTableWithNothingLeftToAttemptIsCreated() {
        Table table = table("T_ORDER");
        table.setLifecycle(ArtefactLifecycle.NEW);
        TopologyWrapper<Table> wrapper = new TopologyWrapper<>(table, new HashMap<>(), synchronizer);
        synchronizer.completeImpl(wrapper, ArtefactPhase.CREATE);
        table.setLifecycle(ArtefactLifecycle.FAILED);
        states.clear();

        assertThat(synchronizer.complete(wrapper, ArtefactPhase.START)).isTrue();

        assertThat(states).containsExactly(ArtefactLifecycle.CREATED);
    }

    @Test
    void aDropRefusedAgainForTheSameReasonIsNoNews() throws SQLException {
        create("T_ORDER");
        Table table = table("T_ORDER");
        refusedSql = "DROP TABLE";

        synchronizer.cleanup(table);
        synchronizer.cleanup(table);
        verify(callback, times(1)).addError(contains("no DROP TABLE"));

        tenantId.set("two");
        synchronizer.cleanup(table);
        verify(callback, times(2)).addError(contains("no DROP TABLE"));
        assertThat(synchronizer.isCleanupRefused(table)).isTrue();
    }

    @Test
    void aTableWithRowsIsNeverDropped() throws SQLException {
        create("T_ORDER");
        execute("INSERT INTO \"T_ORDER\" VALUES (1)");
        Table table = table("T_ORDER");

        synchronizer.cleanup(table);

        assertThat(exists("T_ORDER")).isTrue();
        assertThat(synchronizer.isCleanupRefused(table)).isFalse();
        verify(service, never()).delete(any());

        execute("DELETE FROM \"T_ORDER\"");
        synchronizer.cleanup(table);
        assertThat(exists("T_ORDER")).isFalse();
        verify(service).delete(table);
    }

    @Test
    void aTableWhoseRowsCannotBeCountedIsNotDropped() throws SQLException {
        create("T_ORDER");
        Table table = table("T_ORDER");
        refusedSql = "COUNT(*)";

        synchronizer.cleanup(table);

        assertThat(exists("T_ORDER")).isTrue();
        assertThat(synchronizer.isCleanupRefused(table)).isTrue();
        verify(service, never()).delete(any());
    }

    @Test
    void onlyATableOfExactlyThatNameIsDropped() throws SQLException {
        create("TXORDER");
        execute("CREATE VIEW \"T_VIEW\" AS SELECT 1 AS \"ID\"");

        synchronizer.cleanup(table("T_ORDER"));
        synchronizer.cleanup(table("T_VIEW"));

        assertThat(exists("TXORDER")).isTrue();
        assertThat(exists("T_VIEW")).isTrue();
        verify(service).delete(argThat(table -> "T_ORDER".equals(table.getName())));
        verify(service).delete(argThat(table -> "T_VIEW".equals(table.getName())));
    }

    @Test
    void aTableOfASchemaOfAnotherFileOrOfAnotherInstanceStays() throws SQLException {
        create("T_ORDER");
        Table ofSchema = table("T_ORDER");
        ofSchema.setSchemaReference(new Schema());
        synchronizer.cleanup(ofSchema);

        Table anothers = table("T_ORDER");
        anothers.setCreatedAt(new Date(System.currentTimeMillis() + 60_000));
        synchronizer.cleanup(anothers);
        verify(service, never()).delete(any());

        Table moved = table("T_ORDER");
        when(service.isDeclaredElsewhere(moved)).thenReturn(true);
        synchronizer.cleanup(moved);
        verify(service).delete(moved);

        assertThat(exists("T_ORDER")).isTrue();
    }

    private static Table table(String name) {
        Table table = new Table("/app/order.table", name, "", null, "TABLE", null);
        new TableColumn("ID", "INTEGER", null, true, false, null, null, null, false, table);
        table.updateKey();
        return table;
    }

    private static void create(String name) throws SQLException {
        execute("CREATE TABLE \"" + name + "\" (\"ID\" INTEGER)");
    }

    private DirigibleConnection connection() throws SQLException {
        Connection real = DriverManager.getConnection(URL, "sa", "");
        DirigibleConnection connection = mock(DirigibleConnection.class, delegatesTo(real));
        doReturn(DatabaseSystem.H2).when(connection)
                                   .getDatabaseSystem();
        if (refusedSql != null) {
            doThrow(new SQLException("no " + refusedSql)).when(connection)
                                                         .prepareStatement(argThat(sql -> sql != null && sql.contains(refusedSql)));
        }
        return connection;
    }

    private static boolean exists(String name) throws SQLException {
        try (Connection connection = DriverManager.getConnection(URL, "sa", "");
                ResultSet found = connection.getMetaData()
                                            .getColumns(null, null, name.replace("_", "\\_"), null)) {
            return found.next();
        }
    }

    private static void execute(String sql) throws SQLException {
        try (Connection connection = DriverManager.getConnection(URL, "sa", ""); Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

}
