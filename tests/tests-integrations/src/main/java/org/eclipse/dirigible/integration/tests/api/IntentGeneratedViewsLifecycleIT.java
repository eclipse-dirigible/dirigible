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

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.base.artefact.ArtefactLifecycle;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.data.structures.domain.View;
import org.eclipse.dirigible.components.data.structures.service.ViewService;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The generated views of a statement over a {@code union:} with a scalar account code, followed
 * through the publishes of an application's life, in the default tenant and in a second one: a
 * changed union member reaches the figures (dirigible #9840), also when the release before left
 * views reading each other in the database, and the views of a removed report leave the database
 * (dirigible #9845) and return with it.
 */
class IntentGeneratedViewsLifecycleIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "viewlife";
    private static final String SHEET = "/services/java/" + PROJECT + "/gen/sheet/api/reports/SheetController";
    private static final String UNION_VIEW = "VIEWLIFE_SHEET_UNION";
    private static final String LINES_VIEW = "VIEWLIFE_SHEET_LINES";
    private static final long TIMEOUT_SECONDS = 90;

    private static final String MODEL = """
            name: viewlife
            description: a statement over a union whose account code is a plain column

            entities:
              - name: Posting
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: code,     type: string, length: 20 }
                  - { name: bookedOn, type: date }
                  - { name: ledger,   type: integer }
                  - { name: debit,    type: decimal, precision: 18, scale: 2 }
                  - { name: credit,   type: decimal, precision: 18, scale: 2 }
              - name: Correction
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: code,     type: string, length: 20 }
                  - { name: bookedOn, type: date }
                  - { name: debit,    type: decimal, precision: 18, scale: 2 }
                  - { name: credit,   type: decimal, precision: 18, scale: 2 }
            """;

    private static final String REPORT = """

            reports:
              - name: Sheet
                kind: statement
                union:
                  - { source: Posting, filter: "ledger == #LEDGER#", date: bookedOn, debit: debit, credit: credit,
                      columns: { code: code } }
                  - { source: Correction, date: bookedOn, debit: debit, credit: credit, columns: { code: code } }
                account: code
                lines:
                  - { code: A, label: Receivables, accounts: "41*", measure: closingNetDebit }
            """;

    /** The two views as 15.63.0 generated them, the lines one reading the union one. */
    private static final String EARLIER_UNION = """
            SELECT CAST('Posting' AS VARCHAR(255)) as "SHEET_SOURCE", Posting."POSTING_CODE" as "SHEET_CODE", \
            CAST(Posting."POSTING_BOOKED_ON" AS DATE) as "SHEET_DATE", COALESCE(Posting."POSTING_DEBIT", 0) as "SHEET_DEBIT", \
            COALESCE(Posting."POSTING_CREDIT", 0) as "SHEET_CREDIT"
            FROM "VIEWLIFE_POSTING" as Posting
            WHERE Posting."POSTING_LEDGER" = #LEDGER#
            UNION ALL
            SELECT CAST('Correction' AS VARCHAR(255)) as "SHEET_SOURCE", Correction."CORRECTION_CODE" as "SHEET_CODE", \
            CAST(Correction."CORRECTION_BOOKED_ON" AS DATE) as "SHEET_DATE", COALESCE(Correction."CORRECTION_DEBIT", 0) as "SHEET_DEBIT", \
            COALESCE(Correction."CORRECTION_CREDIT", 0) as "SHEET_CREDIT"
            FROM "VIEWLIFE_CORRECTION" as Correction""";

    private static final String EARLIER_LINES = """
            SELECT 1 as "LINE_ORDINAL", CAST('A' AS VARCHAR(255)) as "LINE_CODE", CAST('Receivables' AS VARCHAR(4000)) as "LINE_LABEL", \
            0 as "TERM_SIGN", CAST(NULL AS VARCHAR(255)) as "TERM_MEASURE", CAST(NULL AS VARCHAR(255)) as "ACCOUNT_CODE"
            UNION ALL
            SELECT DISTINCT 1 as "LINE_ORDINAL", CAST('A' AS VARCHAR(255)) as "LINE_CODE", \
            CAST('Receivables' AS VARCHAR(4000)) as "LINE_LABEL", 1 as "TERM_SIGN", \
            CAST('closingNetDebit' AS VARCHAR(255)) as "TERM_MEASURE", Sheet."SHEET_CODE" as "ACCOUNT_CODE"
            FROM "VIEWLIFE_SHEET_UNION" as Sheet
            WHERE Sheet."SHEET_CODE" LIKE '41%'""";

    @Autowired
    private IRepository repository;
    @Autowired
    private RestAssuredExecutor restAssuredExecutor;
    @Autowired
    private SynchronizationProcessor synchronizationProcessor;
    @Autowired
    private ViewService viewService;
    @Autowired
    private DataSourcesManager dataSourcesManager;
    @Autowired
    private TenantContext tenantContext;

    @Test
    void theViewsFollowTheModelInEveryTenant() throws Exception {
        DirigibleTestTenant tenant = new DirigibleTestTenant(PROJECT);
        createTenants(tenant);
        waitForTenantProvisioning(tenant);

        generateAndPublish(model(1));
        seed();
        tenantContext.execute(tenant.getId(), () -> {
            seed();
            return null;
        });
        assertUnionReads(tenant, "15");
        assertReceivables("15");

        // A changed member reaches the figures.
        generateAndPublish(model(2));
        assertUnionReads(tenant, "205");
        assertReceivables("205");

        // What the release before left: the lines view reads the union view, whose last change the
        // database had refused, so it is older than its own file.
        writeView("SheetUnion.view", UNION_VIEW, EARLIER_UNION.replace("#LEDGER#", "2"));
        writeView("SheetLines.view", LINES_VIEW, EARLIER_LINES);
        synchronizationProcessor.forceProcessSynchronizers();
        leaveUnionBehind();
        tenantContext.execute(tenant.getId(), () -> {
            leaveUnionBehind();
            return null;
        });
        assertUnionReads(tenant, "15");

        // The first publish after the upgrade gets through - of the same model, then of a changed one.
        generateAndPublish(model(2));
        assertUnionReads(tenant, "205");
        assertReceivables("205");
        generateAndPublish(model(1));
        assertUnionReads(tenant, "15");
        assertReceivables("15");

        // The report is removed: its views go, in both schemas, and the tables stay.
        generateAndPublish(MODEL);
        assertThat(views()).isEmpty();
        assertObjects(false);
        tenantContext.execute(tenant.getId(), () -> {
            assertObjects(false);
            return null;
        });

        // ... and returns.
        generateAndPublish(model(2));
        assertObjects(true);
        assertUnionReads(tenant, "205");
        assertReceivables("205");
    }

    private static String model(int ledger) {
        return MODEL + REPORT.replace("#LEDGER#", String.valueOf(ledger));
    }

    /** 10 in ledger 1, 200 in ledger 2, 5 corrected, and an account no line selects. */
    private void seed() throws SQLException {
        execute("INSERT INTO \"VIEWLIFE_POSTING\" (\"POSTING_CODE\", \"POSTING_BOOKED_ON\", \"POSTING_LEDGER\", \"POSTING_DEBIT\") VALUES"
                + " ('4110', DATE '2026-03-15', 1, 10), ('4120', DATE '2026-04-16', 2, 200)");
        execute("INSERT INTO \"VIEWLIFE_CORRECTION\" (\"CORRECTION_CODE\", \"CORRECTION_BOOKED_ON\", \"CORRECTION_DEBIT\") VALUES"
                + " ('4110', DATE '2026-05-17', 5)");
    }

    private void leaveUnionBehind() throws SQLException {
        assertThatThrownBy(() -> execute("DROP VIEW \"" + UNION_VIEW + "\"")).as("the lines view should read the union view")
                                                                             .isInstanceOf(SQLException.class);
        execute("CREATE OR REPLACE VIEW \"" + UNION_VIEW + "\" AS " + EARLIER_UNION.replace("#LEDGER#", "1"));
    }

    private void assertUnionReads(DirigibleTestTenant tenant, String expected) throws Exception {
        assertThat(views()).hasSize(2)
                           .allSatisfy(view -> assertThat(view.getLifecycle()).as("%s: %s", view.getName(), view.getError())
                                                                              .isIn(ArtefactLifecycle.CREATED, ArtefactLifecycle.UPDATED));
        assertThat(unionDebit()).isEqualByComparingTo(expected);
        assertThat((BigDecimal) tenantContext.execute(tenant.getId(), this::unionDebit)).isEqualByComparingTo(expected);
    }

    private BigDecimal unionDebit() throws SQLException {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("SELECT SUM(\"SHEET_DEBIT\") FROM \"" + UNION_VIEW + "\"")) {
            rows.next();
            return rows.getBigDecimal(1);
        }
    }

    private void assertObjects(boolean viewsExpected) throws SQLException {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection()) {
            assertThat(exists(connection, UNION_VIEW, "VIEW")).isEqualTo(viewsExpected);
            assertThat(exists(connection, LINES_VIEW, "VIEW")).isEqualTo(viewsExpected);
            assertThat(exists(connection, "VIEWLIFE_POSTING", "TABLE", "BASE TABLE")).isTrue();
        }
    }

    private static boolean exists(Connection connection, String name, String... types) throws SQLException {
        try (ResultSet found = connection.getMetaData()
                                         .getTables(null, connection.getSchema(), name, types)) {
            return found.next();
        }
    }

    private void execute(String sql) throws SQLException {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private List<View> views() {
        return viewService.getAll()
                          .stream()
                          .filter(view -> view.getLocation()
                                              .startsWith("/" + PROJECT + "/"))
                          .toList();
    }

    private void assertReceivables(String expected) {
        AtomicReference<List<Map<String, Object>>> rows = new AtomicReference<>();
        restAssuredExecutor.execute(() -> rows.set(given().queryParam("fromDate", "2026-01-01")
                                                          .queryParam("toDate", "2026-12-31")
                                                          .when()
                                                          .get(SHEET)
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .jsonPath()
                                                          .getList("$")),
                TIMEOUT_SECONDS);
        assertThat(rows.get()).hasSize(1);
        assertThat(new BigDecimal(String.valueOf(rows.get()
                                                     .get(0)
                                                     .get("Amount")))).isEqualByComparingTo(expected);
    }

    private void writeView(String file, String name, String query) {
        String content = "{\"name\": \"" + name + "\", \"type\": \"VIEW\", \"query\": \"" + query.replace("\"", "\\\"")
                                                                                                 .replace("\n", "\\n")
                + "\"}";
        write(IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + PROJECT + "/" + file, content);
    }

    private void write(String path, String content) {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(bytes);
        } else {
            repository.createResource(path, bytes);
        }
    }

    private void generateAndPublish(String intent) {
        write(IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT + "/app.intent", intent);
        AtomicReference<List<Map<String, Object>>> generations = new AtomicReference<>();
        restAssuredExecutor.execute(() -> generations.set(given().when()
                                                                 .post("/services/ide/intent/generate?workspace=" + WORKSPACE + "&project="
                                                                         + PROJECT + "&path=app.intent")
                                                                 .then()
                                                                 .statusCode(200)
                                                                 .extract()
                                                                 .jsonPath()
                                                                 .getList("codeGenerations")));
        assertThat(generations.get()).allSatisfy(generation -> assertThat(generation).containsEntry("generated", true));
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
