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

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;

import org.awaitility.Awaitility;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

/**
 * A demo csvim limited to empty tables (#9323), end to end: a tenant that already holds a record in
 * the parent table never gets the demo's rows - parent or child - and stays without them when the
 * demo is republished with another child row; a tenant whose tables are empty imports the demo, and
 * a republish adds the new child row to it.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class CsvimImportIntoEmptyTablesIT extends IntegrationTest {

    private static final String PROJECT = "csvim-import-into-it";
    private static final String PARENT = "IMPORT_INTO_INVOICE";
    private static final String CHILD = "IMPORT_INTO_ITEM";
    private static final Duration WAIT = Duration.ofSeconds(120);

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private DataSourcesManager dataSourcesManager;

    @Autowired
    private TenantContext tenantContext;

    @Test
    void aGuardedDemoReachesOnlyATenantWithEmptyTables() throws Exception {
        DirigibleConfig.MULTI_TENANT_MODE_ENABLED.setBooleanValue(true);
        DirigibleConfig.TENANT_RESOLUTION_STRATEGY.setStringValue("TOKEN_GROUPS");
        DirigibleConfig.APP_ID.setStringValue("library");
        DirigibleConfig.TENANT_GROUPS_CLAIM.setStringValue("groups");
        DirigibleTestTenant used = new DirigibleTestTenant("importintoused");
        DirigibleTestTenant fresh = new DirigibleTestTenant("importintofresh");
        createTenants(used, fresh);
        waitForTenantsProvisioning(List.of(used, fresh));

        publishTables();
        awaitTables(used);
        awaitTables(fresh);
        execute(used, "INSERT INTO \"" + PARENT + "\" (\"INVOICE_ID\", \"INVOICE_NAME\") VALUES (1, 'User invoice')");

        publishDemo("1,1,Demo line\n");
        awaitRows(fresh, CHILD, 1);

        assertEquals(1, count(used, PARENT), "the tenant's own record is the only parent row");
        assertEquals(0, count(used, CHILD), "no demo child row is attached to the tenant's invoice");
        assertEquals(2, count(fresh, PARENT));
        assertEquals(1, count(fresh, CHILD));

        publishDemo("1,1,Demo line\n2,2,Another demo line\n");
        awaitRows(fresh, CHILD, 2);

        assertEquals(0, count(used, CHILD), "a republish does not reach a tenant that skipped the demo");
        assertEquals(1, count(used, PARENT));
        assertEquals(1, decisions(used, "SKIPPED"));
        assertEquals(1, decisions(fresh, "IMPORTED"));
    }

    private void publishTables() {
        String root = IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + PROJECT + "/";
        write(root + PARENT + ".table", """
                {
                    "name": "%s",
                    "type": "TABLE",
                    "columns": [
                        { "name": "INVOICE_ID", "type": "INTEGER", "length": "0", "nullable": "false", "primaryKey": "true" },
                        { "name": "INVOICE_NAME", "type": "VARCHAR", "length": "100", "nullable": "true" }
                    ]
                }
                """.formatted(PARENT));
        write(root + CHILD + ".table", """
                {
                    "name": "%s",
                    "type": "TABLE",
                    "columns": [
                        { "name": "ITEM_ID", "type": "INTEGER", "length": "0", "nullable": "false", "primaryKey": "true" },
                        { "name": "ITEM_INVOICE", "type": "INTEGER", "length": "0", "nullable": "false" },
                        { "name": "ITEM_NAME", "type": "VARCHAR", "length": "100", "nullable": "true" }
                    ]
                }
                """.formatted(CHILD));
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private void publishDemo(String itemRows) {
        String root = IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + PROJECT + "/";
        write(root + "invoices.csv", "INVOICE_ID,INVOICE_NAME\n1,Demo invoice\n2,Second demo invoice\n");
        write(root + "items.csv", "ITEM_ID,ITEM_INVOICE,ITEM_NAME\n" + itemRows);
        write(root + "demo.csvim", """
                {
                    "importInto": "emptyTables",
                    "files": [
                        {
                            "table": "%1$s", "schema": "PUBLIC", "file": "/%3$s/invoices.csv",
                            "header": true, "useHeaderNames": true, "delimField": ",", "delimEnclosing": "\\"",
                            "distinguishEmptyFromNull": false
                        },
                        {
                            "table": "%2$s", "schema": "PUBLIC", "file": "/%3$s/items.csv",
                            "header": true, "useHeaderNames": true, "delimField": ",", "delimEnclosing": "\\"",
                            "distinguishEmptyFromNull": false
                        }
                    ]
                }
                """.formatted(PARENT, CHILD, PROJECT));
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private void write(String path, String content) {
        repository.createResource(path, content.getBytes(StandardCharsets.UTF_8), false, "application/octet-stream", true);
    }

    private void awaitTables(DirigibleTestTenant tenant) {
        Awaitility.await()
                  .atMost(WAIT)
                  .pollInterval(Duration.ofSeconds(2))
                  .ignoreExceptions()
                  .until(() -> count(tenant, PARENT) >= 0 && count(tenant, CHILD) >= 0);
    }

    private void awaitRows(DirigibleTestTenant tenant, String table, int rows) {
        Awaitility.await()
                  .atMost(WAIT)
                  .pollInterval(Duration.ofSeconds(2))
                  .ignoreExceptions()
                  .until(() -> count(tenant, table) == rows);
    }

    private int count(DirigibleTestTenant tenant, String table) throws SQLException {
        try (Connection connection = tenantConnection(tenant);
                PreparedStatement statement = connection.prepareStatement("SELECT COUNT(*) FROM \"" + table + "\"");
                ResultSet rows = statement.executeQuery()) {
            rows.next();
            return rows.getInt(1);
        }
    }

    private void execute(DirigibleTestTenant tenant, String sql) throws SQLException {
        try (Connection connection = tenantConnection(tenant); PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.executeUpdate();
        }
    }

    /**
     * The decisions the system database holds for the tenant, by what was decided. The names are left
     * unquoted: the system schema is created with unquoted names, which PostgreSQL folds to lower case.
     */
    private int decisions(DirigibleTestTenant tenant, String decision) throws SQLException {
        try (Connection connection = dataSourcesManager.getSystemDataSource()
                                                       .getConnection();
                PreparedStatement statement = connection.prepareStatement(
                        "SELECT COUNT(*) FROM DIRIGIBLE_CSVIM_IMPORT_GUARDS WHERE CSVGUARD_TENANT_ID = ? AND CSVGUARD_DECISION = ?")) {
            statement.setString(1, tenant.getId());
            statement.setString(2, decision);
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
                return rows.getInt(1);
            }
        }
    }

    private Connection tenantConnection(DirigibleTestTenant tenant) throws SQLException {
        return tenantContext.execute(tenant.getId(), () -> dataSourcesManager.getDefaultDataSource()
                                                                             .getConnection());
    }
}
