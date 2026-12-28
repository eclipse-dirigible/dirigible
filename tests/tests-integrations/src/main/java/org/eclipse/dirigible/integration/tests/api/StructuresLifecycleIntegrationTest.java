/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.api;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Set;
import java.util.TreeSet;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Publishes structure files and looks at what the database of a tenant holds for them.
 */
abstract class StructuresLifecycleIntegrationTest extends IntegrationTest {

    @Autowired
    protected SynchronizationProcessor synchronizationProcessor;
    @Autowired
    private IRepository repository;
    @Autowired
    private DataSourcesManager dataSourcesManager;
    @Autowired
    private TenantContext tenantContext;

    /** What runs in one tenant. */
    protected interface TenantWork {
        void run() throws SQLException;
    }

    @BeforeEach
    void retrySoon() {
        Configuration.set("DIRIGIBLE_SYNCHRONIZER_CROSS_RETRY_COUNT", "1");
        Configuration.set("DIRIGIBLE_SYNCHRONIZER_CROSS_RETRY_INTERVAL_MILLIS", "100");
        Configuration.set("DIRIGIBLE_SYNCHRONIZER_FAILED_RETRY_INTERVAL_SECONDS", "1");
    }

    protected abstract String project();

    protected DirigibleTestTenant provisionTenant(String name) {
        DirigibleTestTenant tenant = new DirigibleTestTenant(name);
        createTenants(tenant);
        waitForTenantProvisioning(tenant);
        return tenant;
    }

    protected void in(DirigibleTestTenant tenant, TenantWork work) throws SQLException {
        tenantContext.execute(tenant.getId(), () -> {
            work.run();
            return null;
        });
    }

    protected void publish(String file, String content) {
        write(file, content);
        synchronizationProcessor.forceProcessSynchronizers();
    }

    protected void remove(String... files) {
        for (String file : files) {
            repository.removeResource(path(file));
        }
        synchronizationProcessor.forceProcessSynchronizers();
    }

    /** A pass over the whole registry, as any unrelated publish causes. */
    protected void publishSomethingElse() {
        publish("unrelated-" + System.nanoTime() + ".view",
                "{\"name\": \"UNRELATED_" + System.nanoTime() + "\", \"type\": \"VIEW\", \"query\": \"SELECT 1 as \\\"X\\\"\"}");
    }

    protected void write(String file, String content) {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        IResource existing = repository.getResource(path(file));
        if (existing.exists()) {
            existing.setContent(bytes);
        } else {
            repository.createResource(path(file), bytes);
        }
    }

    protected String location(String file) {
        return "/" + project() + "/" + file;
    }

    private String path(String file) {
        return IRepositoryStructure.PATH_REGISTRY_PUBLIC + location(file);
    }

    protected Set<String> columns(String name) throws SQLException {
        try (Connection connection = connection();
                ResultSet found = connection.getMetaData()
                                            .getColumns(null, connection.getSchema(), name, null)) {
            Set<String> columns = new TreeSet<>();
            while (found.next()) {
                columns.add(found.getString("COLUMN_NAME"));
            }
            return columns;
        }
    }

    protected boolean exists(String name) throws SQLException {
        return !columns(name).isEmpty();
    }

    protected boolean isPostgreSQL() throws SQLException {
        try (Connection connection = connection()) {
            return "PostgreSQL".equals(connection.getMetaData()
                                                 .getDatabaseProductName());
        }
    }

    protected String comment(String view) throws SQLException {
        try (Connection connection = connection();
                ResultSet found = connection.getMetaData()
                                            .getTables(null, connection.getSchema(), view, null)) {
            return found.next() ? found.getString("REMARKS") : null;
        }
    }

    protected int foreignKeys(String table) throws SQLException {
        try (Connection connection = connection()) {
            DatabaseMetaData metadata = connection.getMetaData();
            try (ResultSet found = metadata.getImportedKeys(null, connection.getSchema(), table)) {
                int count = 0;
                while (found.next()) {
                    count++;
                }
                return count;
            }
        }
    }

    protected int sum(String column, String from) throws SQLException {
        try (Connection connection = connection();
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("SELECT SUM(\"" + column + "\") FROM \"" + from + "\"")) {
            rows.next();
            return rows.getInt(1);
        }
    }

    protected void execute(String sql) throws SQLException {
        try (Connection connection = connection(); Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private Connection connection() throws SQLException {
        return dataSourcesManager.getDefaultDataSource()
                                 .getConnection();
    }
}
