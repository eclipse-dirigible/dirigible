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
import java.util.concurrent.atomic.AtomicBoolean;

import org.awaitility.Awaitility;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.data.csvim.service.CsvimService;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * A demo csvim limited to empty tables is a tenant's own data once it was imported (#9570): a row
 * the tenant deleted stays deleted when a new container starts over the same databases, however the
 * container gets its content, and when anything else is published. A changed CSV, a tenant
 * provisioned later, an import that did not finish and a decision recorded by an earlier version
 * are still imported. The same holds for a seed without {@code importInto} (#9631).
 *
 * <p>
 * The first synchronization of a process runs every artefact through its phases. The test repeats
 * it in one process by putting the processor back to the state it starts in.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class CsvimImportedOnceIT extends IntegrationTest {

    private static final String PROJECT = "csvim-imported-once-it";
    private static final String ROOT = IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + PROJECT;
    private static final String GUARDED = "IMPORTED_ONCE_DEMO";
    private static final String PLAIN = "IMPORTED_ONCE_SEED";
    private static final String TWO_ROWS = "1,One\n2,Two\n";
    private static final String THREE_ROWS = TWO_ROWS + "3,Three\n";
    private static final String FOUR_ROWS = THREE_ROWS + "4,Four\n";
    private static final Duration WAIT = Duration.ofSeconds(120);
    /** The demo's row among a tenant's rows: every csvim has one (#9631). */
    private static final String DEMO_KEY = "%/" + PROJECT + "/demo.csvim%";

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private DataSourcesManager dataSourcesManager;

    @Autowired
    private TenantContext tenantContext;

    @Autowired
    private CsvimService csvimService;

    @Test
    void aRowATenantDeletedFromAnImportedDemoStaysDeleted() throws Exception {
        DirigibleConfig.MULTI_TENANT_MODE_ENABLED.setBooleanValue(true);
        DirigibleConfig.TENANT_RESOLUTION_STRATEGY.setStringValue("TOKEN_GROUPS");
        DirigibleConfig.APP_ID.setStringValue("library");
        DirigibleConfig.TENANT_GROUPS_CLAIM.setStringValue("groups");
        DirigibleTestTenant first = new DirigibleTestTenant("importedoncefirst");
        DirigibleTestTenant second = new DirigibleTestTenant("importedoncesecond");
        createTenants(first, second);
        waitForTenantsProvisioning(List.of(first, second));
        publish(TWO_ROWS);
        synchronizationProcessor.forceProcessSynchronizers();
        for (DirigibleTestTenant tenant : List.of(first, second)) {
            awaitIds(tenant, GUARDED, "1,2");
            awaitIds(tenant, PLAIN, "1,2");
        }

        // a new container whose content is in its registry before the first synchronization
        deleteRow(first, GUARDED, 1);
        deleteRow(first, PLAIN, 1);
        startSynchronizationOfANewProcess();
        assertEquals("2", ids(first, GUARDED), "an unchanged demo is not imported again");
        assertEquals("2", ids(first, PLAIN), "an unchanged seed without importInto is not imported again either (#9631)");
        assertEquals("1,2", ids(second, GUARDED));

        // a new container whose content arrives after it: the artefacts are gone and then new again
        startWithAnEmptyRegistry();
        publish(TWO_ROWS);
        synchronizationProcessor.forceProcessSynchronizers();
        assertEquals("2", ids(first, GUARDED), "a demo that disappeared and came back unchanged is not imported again");

        // an unrelated publish runs every artefact through its phases as well
        write("unrelated.table", table("IMPORTED_ONCE_UNRELATED"));
        synchronizationProcessor.forceProcessSynchronizers();
        assertEquals("2", ids(first, GUARDED), "a publish of something else does not import the demo again");

        // a changed CSV is imported create-if-absent, also when it arrives with a new container
        publish(THREE_ROWS);
        startSynchronizationOfANewProcess();
        assertEquals("1,2,3", ids(first, GUARDED), "a changed demo is imported create-if-absent");
        assertEquals("1,2,3", ids(first, PLAIN), "and so is a changed seed");
        assertEquals("1,2,3", ids(second, GUARDED));
        deleteRow(first, GUARDED, 1);
        startWithAnEmptyRegistry();
        publish(FOUR_ROWS);
        synchronizationProcessor.forceProcessSynchronizers();
        assertEquals("1,2,3,4", ids(first, GUARDED));

        // a tenant provisioned later
        DirigibleTestTenant late = new DirigibleTestTenant("importedoncelate");
        createTenants(late);
        waitForTenantsProvisioning(List.of(late));
        awaitIds(late, GUARDED, "1,2,3,4");
        assertEquals("IMPORTED", decision(late, "CSVGUARD_DECISION"));

        // no completed import on record: an interrupted import, or a decision of an earlier version
        deleteRow(first, GUARDED, 1);
        deleteRow(second, GUARDED, 1);
        forgetCompletedImport(first);
        startSynchronizationOfANewProcess();
        assertEquals("1,2,3,4", ids(first, GUARDED), "an import without a recorded end is completed");
        assertEquals("2,3,4", ids(second, GUARDED), "the other tenant's import had ended");
        assertEquals(decision(second, "CSVGUARD_IMPORTED_CHECKSUM"), decision(first, "CSVGUARD_IMPORTED_CHECKSUM"));
        deleteRow(first, GUARDED, 1);
        startSynchronizationOfANewProcess();
        assertEquals("2,3,4", ids(first, GUARDED), "and only once");
    }

    private void publish(String rows) {
        write(GUARDED + ".table", table(GUARDED));
        write(PLAIN + ".table", table(PLAIN));
        write("rows.csv", "ROW_ID,ROW_NAME\n" + rows);
        write("demo.csvim", csvim("\"importInto\": \"emptyTables\",", GUARDED));
        write("seed.csvim", csvim("", PLAIN));
    }

    /** What the first synchronization of a process does: every artefact runs through its phases. */
    private void startSynchronizationOfANewProcess() {
        ((AtomicBoolean) ReflectionTestUtils.getField(synchronizationProcessor, "initialized")).set(false);
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private void startWithAnEmptyRegistry() {
        repository.removeCollection(ROOT);
        startSynchronizationOfANewProcess();
        Awaitility.await()
                  .atMost(WAIT)
                  .pollInterval(Duration.ofSeconds(1))
                  .until(() -> {
                      synchronizationProcessor.forceProcessSynchronizers();
                      return csvimService.findByLocation("/" + PROJECT + "/demo.csvim")
                                         .isEmpty();
                  });
    }

    private static String table(String name) {
        return """
                {
                    "name": "%s",
                    "type": "TABLE",
                    "columns": [
                        { "name": "ROW_ID", "type": "INTEGER", "length": "0", "nullable": "false", "primaryKey": "true" },
                        { "name": "ROW_NAME", "type": "VARCHAR", "length": "100", "nullable": "true" }
                    ]
                }
                """.formatted(name);
    }

    private static String csvim(String importInto, String table) {
        return """
                {
                    %s
                    "files": [
                        {
                            "table": "%s", "schema": "PUBLIC", "file": "/%s/rows.csv",
                            "header": true, "useHeaderNames": true, "delimField": ",", "delimEnclosing": "\\"",
                            "distinguishEmptyFromNull": false
                        }
                    ]
                }
                """.formatted(importInto, table, PROJECT);
    }

    private void write(String name, String content) {
        repository.createResource(ROOT + "/" + name, content.getBytes(StandardCharsets.UTF_8), false, "application/octet-stream", true);
    }

    private void awaitIds(DirigibleTestTenant tenant, String table, String expected) {
        Awaitility.await()
                  .atMost(WAIT)
                  .pollInterval(Duration.ofSeconds(2))
                  .ignoreExceptions()
                  .until(() -> expected.equals(ids(tenant, table)));
    }

    private String ids(DirigibleTestTenant tenant, String table) throws SQLException {
        StringBuilder ids = new StringBuilder();
        try (Connection connection = tenantConnection(tenant);
                PreparedStatement statement = connection.prepareStatement("SELECT \"ROW_ID\" FROM \"" + table + "\" ORDER BY \"ROW_ID\"");
                ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                ids.append(ids.isEmpty() ? "" : ",")
                   .append(rows.getInt(1));
            }
        }
        return ids.toString();
    }

    private void deleteRow(DirigibleTestTenant tenant, String table, int id) throws SQLException {
        try (Connection connection = tenantConnection(tenant);
                PreparedStatement statement = connection.prepareStatement("DELETE FROM \"" + table + "\" WHERE \"ROW_ID\" = ?")) {
            statement.setInt(1, id);
            assertEquals(1, statement.executeUpdate());
        }
    }

    /** The system schema's names are unquoted: PostgreSQL folds them to lower case. */
    private String decision(DirigibleTestTenant tenant, String column) throws SQLException {
        try (Connection connection = dataSourcesManager.getSystemDataSource()
                                                       .getConnection();
                PreparedStatement statement = connection.prepareStatement("SELECT " + column
                        + " FROM DIRIGIBLE_CSVIM_IMPORT_GUARDS WHERE CSVGUARD_TENANT_ID = ? AND CSVGUARD_CSVIM_KEY LIKE ?")) {
            statement.setString(1, tenant.getId());
            statement.setString(2, DEMO_KEY);
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
                return rows.getString(1);
            }
        }
    }

    private void forgetCompletedImport(DirigibleTestTenant tenant) throws SQLException {
        try (Connection connection = dataSourcesManager.getSystemDataSource()
                                                       .getConnection();
                PreparedStatement statement = connection.prepareStatement(
                        "UPDATE DIRIGIBLE_CSVIM_IMPORT_GUARDS SET CSVGUARD_IMPORTED_CHECKSUM = NULL WHERE CSVGUARD_TENANT_ID = ? AND CSVGUARD_CSVIM_KEY LIKE ?")) {
            statement.setString(1, tenant.getId());
            statement.setString(2, DEMO_KEY);
            assertEquals(1, statement.executeUpdate());
        }
    }

    private Connection tenantConnection(DirigibleTestTenant tenant) throws SQLException {
        return tenantContext.execute(tenant.getId(), () -> dataSourcesManager.getDefaultDataSource()
                                                                             .getConnection());
    }
}
