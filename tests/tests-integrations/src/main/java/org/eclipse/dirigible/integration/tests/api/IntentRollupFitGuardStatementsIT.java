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

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

import org.awaitility.Awaitility;
import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.integration.tests.api.perf.StatementCounter;
import org.eclipse.dirigible.integration.tests.api.perf.StatementCountingDriver;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import tools.jackson.databind.ObjectMapper;

/**
 * The guards of a sum roll-up cost one aggregate statement per distinct filter, however many
 * children the parent has (dirigible #9630).
 *
 * <p>
 * The fit guard and the capacity guard re-sum the parent's children before a child is stored. They
 * loaded every one of them into Java, the fit guard once per summed field, so creating N children
 * of one parent mapped about N * N rows. Here a parent already has {@value #SIBLINGS} children, and
 * the statements over the child table are counted for one more create and one update. The refusals
 * are the ones they always gave: at the boundary, over the rows the roll-up's own filter selects,
 * without the row being updated, for the parent a row moves to, and over what the unit of work has
 * written and not committed yet.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentRollupFitGuardStatementsIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "fitguard";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String VOUCHERS = API + "/voucher/VoucherController";
    private static final String LINES = API + "/voucherline/VoucherLineController";
    private static final String FUNDS = API + "/fund/FundController";
    private static final String GRANTS = API + "/grantpayment/GrantPaymentController";
    private static final String BOTH_LINES = "/services/java/" + PROJECT + "/custom/TwoLinesController";
    private static final String LINE_TABLE = "FITGUARD_VOUCHER_LINE";
    private static final String GRANT_TABLE = "FITGUARD_GRANT_PAYMENT";
    private static final int SIBLINGS = 3000;
    private static final Duration WAIT = Duration.ofSeconds(90);

    /**
     * Three sums over the same rows and one over the rows its own filter selects: two distinct filters.
     */
    private static final String INTENT = """
            name: fitguard
            description: the guards of sum roll-ups over a parent with many children

            entities:
              - name: Voucher
                fields:
                  - { name: id,          type: integer, primaryKey: true, generated: true }
                  - { name: debitTotal,  type: decimal, precision: 6, scale: 2 }
                  - { name: creditTotal, type: decimal, precision: 6, scale: 2 }
                  - { name: pieceTotal,  type: decimal, precision: 6, scale: 2 }
                  - { name: heldTotal,   type: decimal, precision: 5, scale: 2 }
              - name: VoucherLine
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: kind,   type: string, length: 10 }
                  - { name: debit,  type: decimal, precision: 6, scale: 2 }
                  - { name: credit, type: decimal, precision: 6, scale: 2 }
                  - { name: pieces, type: integer }
                relations:
                  - { name: Voucher, kind: manyToOne, to: Voucher }
              - name: Fund
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: budget,  type: decimal, precision: 8, scale: 2 }
                  - { name: granted, type: decimal, precision: 8, scale: 2 }
                  - { name: left,    type: decimal, precision: 8, scale: 2 }
              - name: GrantPayment
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 8, scale: 2 }
                relations:
                  - { name: Fund, kind: manyToOne, to: Fund }

            rollups:
              - { name: voucherDebit,  entity: VoucherLine, via: Voucher, field: debitTotal,  op: sum, of: debit }
              - { name: voucherCredit, entity: VoucherLine, via: Voucher, field: creditTotal, op: sum, of: credit }
              - { name: voucherPieces, entity: VoucherLine, via: Voucher, field: pieceTotal,  op: sum, of: pieces }
              - { name: voucherHeld,   entity: VoucherLine, via: Voucher, field: heldTotal,   op: sum, of: debit,
                  where: [ { field: kind, op: eq, value: HELD } ] }
              - { name: fundGranted, entity: GrantPayment, via: Fund, field: granted, op: sum, of: amount,
                  capacity: budget, balance: left, message: "Only {remaining} of {capacity} left after {sum}" }
            """;

    /**
     * Two lines written in one unit of work: the second is guarded over the first, not committed yet.
     */
    private static final String TWO_LINES_CONTROLLER = """
            package custom;

            import java.math.BigDecimal;

            import org.eclipse.dirigible.components.data.store.java.repository.UnitOfWork;
            import org.eclipse.dirigible.sdk.http.Controller;
            import org.eclipse.dirigible.sdk.http.PathParam;
            import org.eclipse.dirigible.sdk.http.Post;

            import gen.fitguard.data.voucherline.VoucherLineEntity;
            import gen.fitguard.data.voucherline.VoucherLineRepository;

            @Controller
            public class TwoLinesController {

                @Post("/{voucher}")
                public String create(@PathParam("voucher") Integer voucher) {
                    return UnitOfWork.call(() -> {
                        new VoucherLineRepository().save(line(voucher));
                        new VoucherLineRepository().save(line(voucher));
                        return "both";
                    });
                }

                private static VoucherLineEntity line(Integer voucher) {
                    VoucherLineEntity line = new VoucherLineEntity();
                    line.Voucher = voucher;
                    line.Debit = new BigDecimal("6000.00");
                    return line;
                }
            }
            """;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private DataSourcesManager dataSourcesManager;

    /**
     * Set before the context starts: every statement on the DefaultDB goes through the counting driver.
     */
    @BeforeAll
    static void countStatements() {
        Configuration.set("DIRIGIBLE_DATASOURCE_DEFAULT_DRIVER", StatementCountingDriver.class.getName());
    }

    @Test
    void the_guards_sum_the_siblings_in_the_database_and_refuse_as_before() throws Exception {
        deploy();
        a_write_under_a_parent_with_many_children_reads_none_of_them();
        a_capacity_guard_reads_none_of_them_either();
        the_filtered_total_counts_the_rows_of_its_filter_only();
        an_update_is_guarded_without_the_row_itself_and_over_the_parent_it_moves_to();
        a_line_is_guarded_over_what_its_own_unit_wrote();
    }

    private void a_write_under_a_parent_with_many_children_reads_none_of_them() throws Exception {
        int voucher = create(VOUCHERS, "{}");
        // 3 000 x 3.33 = 9 990.00 of the 9 999.99 the total can hold; every credit is empty.
        insert("INSERT INTO \"" + LINE_TABLE
                + "\" (\"VOUCHER_LINE_KIND\", \"VOUCHER_LINE_DEBIT\", \"VOUCHER_LINE_PIECES\", \"VOUCHER_LINE_VOUCHER\")"
                + " VALUES ('OPEN', 3.33, 1, ?)", voucher);

        Map<String, Integer> created =
                counted(() -> send(post(LINES), line(voucher, "HELD", "9.99", 1)).andExpect(status().isOk()), LINE_TABLE);
        assertEquals(2, aggregates(created), "one aggregate per distinct filter answers the four fit guards: " + created);
        assertEquals(0, rowReads(created), "and nothing loads the lines: " + created);

        // One cent more than the column holds; the message names the exact total.
        send(post(LINES), line(voucher, "OPEN", "0.01", 1)).andExpect(status().isBadRequest())
                                                           .andExpect(jsonPath("$.message", containsString("10000.00")))
                                                           .andExpect(jsonPath("$.messageKey", endsWith("checks.fieldOverflow")))
                                                           .andExpect(jsonPath("$.field").value("DebitTotal"));
        // The sum of a whole-number column is guarded by its own field: 3 001 pieces and 6 999 more.
        send(post(LINES), line(voucher, "OPEN", "0", 6999)).andExpect(status().isBadRequest())
                                                           .andExpect(jsonPath("$.message", containsString("10000.00")))
                                                           .andExpect(jsonPath("$.field").value("PieceTotal"));
    }

    private void a_capacity_guard_reads_none_of_them_either() throws Exception {
        int fund = create(FUNDS, "{\"Budget\":6000}");
        insert("INSERT INTO \"" + GRANT_TABLE + "\" (\"GRANT_PAYMENT_AMOUNT\", \"GRANT_PAYMENT_FUND\") VALUES (1.50, ?)", fund);

        Map<String, Integer> created =
                counted(() -> send(post(GRANTS), "{\"Fund\":" + fund + ",\"Amount\":1500}").andExpect(status().isOk()), GRANT_TABLE);
        assertEquals(2, aggregates(created), "one aggregate for the capacity guard and one for the fit guard: " + created);
        assertEquals(0, rowReads(created), "and nothing loads the payments: " + created);

        send(post(GRANTS), "{\"Fund\":" + fund + ",\"Amount\":0.01}").andExpect(status().isBadRequest())
                                                                     .andExpect(jsonPath("$.message").value(
                                                                             "Only 0.00 of 6000.00 left after 6000.00"));
    }

    private void the_filtered_total_counts_the_rows_of_its_filter_only() throws Exception {
        int voucher = create(VOUCHERS, "{}");
        create(LINES, line(voucher, "OPEN", "900", 1));
        create(LINES, line(voucher, "HELD", "900", 1));
        // 1 000.00 of held debits do not fit DECIMAL(5, 2); the open 900.00 is not one of them.
        create(LINES, line(voucher, "HELD", "99.99", 1));
        send(post(LINES), line(voucher, "HELD", "0.01", 1)).andExpect(status().isBadRequest())
                                                           .andExpect(jsonPath("$.message", containsString("1000.00")))
                                                           .andExpect(jsonPath("$.field").value("HeldTotal"));
        // A row the filter leaves out moves no held total.
        create(LINES, line(voucher, "OPEN", "0.01", 1));
    }

    private void an_update_is_guarded_without_the_row_itself_and_over_the_parent_it_moves_to() throws Exception {
        int full = create(VOUCHERS, "{}");
        create(LINES, line(full, "OPEN", "6000", 1));
        int other = create(VOUCHERS, "{}");
        int moving = create(LINES, line(other, "OPEN", "6000", 1));

        // Counted twice, 6 000 and 9 999.99 would not fit.
        send(put(LINES + "/" + moving), line(other, "OPEN", "9999.99", 1)).andExpect(status().isOk());
        send(put(LINES + "/" + moving), line(full, "OPEN", "4000", 1)).andExpect(status().isBadRequest())
                                                                      .andExpect(jsonPath("$.message", containsString("10000.00")));
        send(put(LINES + "/" + moving), line(full, "OPEN", "3999.99", 1)).andExpect(status().isOk());
        // The parent the row left has its room back.
        create(LINES, line(other, "OPEN", "9999.99", 1));
    }

    private void a_line_is_guarded_over_what_its_own_unit_wrote() throws Exception {
        int voucher = create(VOUCHERS, "{}");
        send(post(BOTH_LINES + "/" + voucher), "{}").andExpect(status().isBadRequest())
                                                    .andExpect(jsonPath("$.message", containsString("12000.00")));
        // ...and the refused unit left neither line behind: a whole total still fits.
        create(LINES, line(voucher, "OPEN", "9999.99", 1));
    }

    private static String line(int voucher, String kind, String debit, int pieces) {
        return "{\"Voucher\":" + voucher + ",\"Kind\":\"" + kind + "\",\"Debit\":" + debit + ",\"Pieces\":" + pieces + "}";
    }

    /** A request to run on the test's own thread, the one {@link StatementCounter} counts. */
    private interface Request {

        void send() throws Exception;
    }

    /** The statements over one table a request executed, by SQL text. */
    private static Map<String, Integer> counted(Request request, String table) throws Exception {
        StatementCounter.begin();
        Map<String, Integer> statements;
        try {
            request.send();
        } finally {
            statements = StatementCounter.end();
        }
        statements.keySet()
                  .removeIf(sql -> !sql.toUpperCase(Locale.ROOT)
                                       .contains(table));
        return statements;
    }

    /** The guards' statements: the count and the sums of a filter's rows, one row back. */
    private static int aggregates(Map<String, Integer> statements) {
        return count(statements, sql -> sql.startsWith("SELECT COUNT(*),SUM("));
    }

    /** The statements that read rows of the table other than by primary key. */
    private static int rowReads(Map<String, Integer> statements) {
        return count(statements, sql -> sql.startsWith("SELECT ") && !sql.startsWith("SELECT COUNT(*)") && !sql.endsWith("_ID\"=?"));
    }

    private static int count(Map<String, Integer> statements, Predicate<String> kind) {
        return statements.entrySet()
                         .stream()
                         .filter(statement -> kind.test(statement.getKey()
                                                                 .toUpperCase(Locale.ROOT)))
                         .mapToInt(Map.Entry::getValue)
                         .sum();
    }

    /**
     * Stores {@value #SIBLINGS} children of one parent - what the guards used to load on every write.
     */
    private void insert(String sql, int parent) throws SQLException {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < SIBLINGS; i++) {
                statement.setInt(1, parent);
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private int create(String controller, String body) throws Exception {
        String created = send(post(controller), body).andExpect(status().isOk())
                                                     .andReturn()
                                                     .getResponse()
                                                     .getContentAsString(StandardCharsets.UTF_8);
        return new ObjectMapper().readTree(created)
                                 .get("Id")
                                 .asInt();
    }

    private ResultActions send(MockHttpServletRequestBuilder request, String body) throws Exception {
        return mvc.perform(asAdmin(request).contentType(MediaType.APPLICATION_JSON)
                                           .content(body));
    }

    private static MockHttpServletRequestBuilder asAdmin(MockHttpServletRequestBuilder request) {
        DirigibleTestTenant tenant = DirigibleTestTenant.createDefaultTenant();
        return request.with(httpBasic(tenant.getUsername(), tenant.getPassword()));
    }

    private void deploy() throws Exception {
        repository.createResource(PROJECT_PATH + "/app.intent", INTENT.getBytes(StandardCharsets.UTF_8));
        String generated = mvc.perform(
                asAdmin(post("/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent")))
                              .andExpect(status().isOk())
                              .andReturn()
                              .getResponse()
                              .getContentAsString(StandardCharsets.UTF_8);
        new ObjectMapper().readTree(generated)
                          .get("codeGenerations")
                          .forEach(generation -> assertEquals(true, generation.get("generated")
                                                                              .asBoolean(),
                                  generation.toString()));
        repository.createResource(PROJECT_PATH + "/custom/TwoLinesController.java", TWO_LINES_CONTROLLER.getBytes(StandardCharsets.UTF_8));
        mvc.perform(asAdmin(post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")))
           .andExpect(status().isOk());
        synchronizationProcessor.forceProcessSynchronizers();
        for (String controller : List.of(VOUCHERS, LINES, FUNDS, GRANTS)) {
            Awaitility.await()
                      .atMost(WAIT)
                      .pollInterval(Duration.ofSeconds(1))
                      .until(() -> mvc.perform(asAdmin(get(controller)))
                                      .andReturn()
                                      .getResponse()
                                      .getStatus() == 200);
        }
    }
}
