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
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import org.awaitility.Awaitility;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import tools.jackson.databind.ObjectMapper;

/**
 * A unit of work that writes many children of one parent reads the parent once (dirigible #9525),
 * and its capacity still holds as the unit itself moves it: every case writes a child, changes the
 * parent's capacity in one of the ways a unit can, and writes another child.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentCapacityParentReuseIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "capreuse";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String ORDERS = API + "/purchase/PurchaseController";
    private static final String GRANTS = API + "/grantpayment/GrantPaymentController";
    private static final String CASES = "/services/java/" + PROJECT + "/custom/CasesController";
    private static final Duration WAIT = Duration.ofSeconds(90);

    private static final String INTENT = """
            name: capreuse
            description: a capacity that moves inside the unit of work it guards

            entities:
              - name: Fund
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: budget,  type: decimal, precision: 8, scale: 2 }
                  - { name: granted, type: decimal, precision: 8, scale: 2 }
              - name: GrantPayment
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 8, scale: 2 }
                relations:
                  - { name: Fund, kind: manyToOne, to: Fund }

              # A document whose own total is the capacity: its lines move it.
              - name: Purchase
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: total, type: decimal, precision: 8, scale: 2, aggregate: true }
                  - { name: paid,  type: decimal, precision: 8, scale: 2 }
              - name: PurchaseItem
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: total, type: decimal, precision: 8, scale: 2 }
                relations:
                  - { name: Purchase, kind: manyToOne, to: Purchase, composition: true, required: true }
              - name: PurchasePayment
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 8, scale: 2 }
                relations:
                  - { name: Purchase, kind: manyToOne, to: Purchase }

            rollups:
              - { name: fundGranted,  entity: GrantPayment,    via: Fund,     field: granted, op: sum, of: amount, capacity: budget }
              - { name: purchasePaid, entity: PurchasePayment, via: Purchase, field: paid,    op: sum, of: amount, capacity: total }
            """;

    private static final String CONTROLLER = """
            package custom;

            import java.math.BigDecimal;
            import java.util.Map;

            import org.eclipse.dirigible.components.data.store.java.repository.UnitOfWork;
            import org.eclipse.dirigible.sdk.db.Database;
            import org.eclipse.dirigible.sdk.http.Controller;
            import org.eclipse.dirigible.sdk.http.PathParam;
            import org.eclipse.dirigible.sdk.http.Post;

            import gen.capreuse.data.fund.FundEntity;
            import gen.capreuse.data.fund.FundRepository;
            import gen.capreuse.data.grantpayment.GrantPaymentEntity;
            import gen.capreuse.data.grantpayment.GrantPaymentRepository;
            import gen.capreuse.data.purchase.PurchaseEntity;
            import gen.capreuse.data.purchase.PurchaseItemEntity;
            import gen.capreuse.data.purchase.PurchaseItemRepository;
            import gen.capreuse.data.purchase.PurchaseRepository;
            import gen.capreuse.data.purchasepayment.PurchasePaymentEntity;
            import gen.capreuse.data.purchasepayment.PurchasePaymentRepository;

            @Controller
            public class CasesController {

                /** The budget is 100: 40 is granted, the budget moves, 40 more is asked for. */
                @Post("/{name}")
                public String run(@PathParam("name") String name) {
                    FundEntity created = new FundEntity();
                    created.Budget = new BigDecimal(100);
                    Integer fund = new FundRepository().save(created).Id;
                    return UnitOfWork.call(() -> {
                        switch (name) {
                            case "unchanged" -> {
                                grant(fund, 40);
                                grant(fund, 40);
                                grant(fund, 20);
                            }
                            case "exceeded" -> {
                                grant(fund, 40);
                                grant(fund, 40);
                                grant(fund, 40);
                            }
                            case "lowered-by-update" -> {
                                grant(fund, 40);
                                budgetByUpdate(fund, 50);
                                grant(fund, 40);
                            }
                            case "raised-by-update" -> {
                                grant(fund, 40);
                                budgetByUpdate(fund, 500);
                                grant(fund, 400);
                            }
                            case "lowered-by-column" -> {
                                grant(fund, 40);
                                new FundRepository().updateProperty(fund, "Budget", new BigDecimal(50));
                                grant(fund, 40);
                            }
                            case "raised-by-columns" -> {
                                grant(fund, 40);
                                new FundRepository().updateProperties(fund, Map.of("Budget", new BigDecimal(500)));
                                grant(fund, 400);
                            }
                            case "raise-taken-back" -> {
                                grant(fund, 40);
                                refused(() -> {
                                    budgetByUpdate(fund, 500);
                                    grant(fund, 400);
                                    throw new IllegalStateException("taken back");
                                });
                                grant(fund, 400);
                            }
                            case "refused-child-skipped" -> {
                                grant(fund, 40);
                                refused(() -> grant(fund, 61));
                                grant(fund, 60);
                            }
                            case "lowered-before-the-lock" -> {
                                new FundRepository().findById(fund);
                                budgetElsewhere(fund, 50);
                                grant(fund, 60);
                            }
                            case "deleted" -> {
                                GrantPaymentEntity granted = grant(fund, 40);
                                new GrantPaymentRepository().delete(granted);
                                new FundRepository().deleteById(fund);
                                grant(fund, 40);
                            }
                            case "raised-by-its-lines" -> {
                                Integer purchase = new PurchaseRepository().save(new PurchaseEntity()).Id;
                                item(purchase, 50);
                                pay(purchase, 50);
                                item(purchase, 30);
                                pay(purchase, 30);
                            }
                            case "lowered-by-its-lines" -> {
                                Integer purchase = new PurchaseRepository().save(new PurchaseEntity()).Id;
                                item(purchase, 50);
                                PurchaseItemEntity removed = item(purchase, 30);
                                pay(purchase, 50);
                                new PurchaseItemRepository().delete(removed);
                                pay(purchase, 30);
                            }
                            default -> throw new IllegalArgumentException(name);
                        }
                        return "saved";
                    });
                }

                private static GrantPaymentEntity grant(Integer fund, int amount) {
                    GrantPaymentEntity payment = new GrantPaymentEntity();
                    payment.Fund = fund;
                    payment.Amount = new BigDecimal(amount);
                    return new GrantPaymentRepository().save(payment);
                }

                private static PurchaseItemEntity item(Integer purchase, int total) {
                    PurchaseItemEntity item = new PurchaseItemEntity();
                    item.Purchase = purchase;
                    item.Total = new BigDecimal(total);
                    return new PurchaseItemRepository().save(item);
                }

                private static void pay(Integer purchase, int amount) {
                    PurchasePaymentEntity payment = new PurchasePaymentEntity();
                    payment.Purchase = purchase;
                    payment.Amount = new BigDecimal(amount);
                    new PurchasePaymentRepository().save(payment);
                }

                private static void budgetByUpdate(Integer fund, int budget) {
                    FundEntity changed = new FundRepository().findById(fund);
                    changed.Budget = new BigDecimal(budget);
                    new FundRepository().update(changed);
                }

                /** Another transaction, committed before this unit holds the fund. */
                private static void budgetElsewhere(Integer fund, int budget) {
                    try (var connection = Database.getConnection();
                            var statement = connection.prepareStatement(
                                    "UPDATE \\"CAPREUSE_FUND\\" SET \\"FUND_BUDGET\\" = ? WHERE \\"FUND_ID\\" = ?")) {
                        statement.setBigDecimal(1, new BigDecimal(budget));
                        statement.setInt(2, fund);
                        statement.executeUpdate();
                    } catch (Throwable e) {
                        throw new IllegalStateException(e);
                    }
                }

                private static void refused(Runnable work) {
                    try {
                        UnitOfWork.runNested(work);
                    } catch (RuntimeException expected) {
                        return;
                    }
                    throw new IllegalStateException("the nested unit was to be refused");
                }
            }
            """;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void the_capacity_holds_as_the_unit_moves_it() throws Exception {
        deploy();
        assertAll(() -> assertSaved("unchanged"), () -> assertRefused("exceeded", "100"),

                () -> assertRefused("lowered-by-update", "50"), () -> assertSaved("raised-by-update"),

                () -> assertRefused("lowered-by-column", "50"), () -> assertSaved("raised-by-columns"),

                () -> assertRefused("raise-taken-back", "100"), () -> assertSaved("refused-child-skipped"),

                () -> assertRefused("lowered-before-the-lock", "50"),

                () -> run("deleted").andExpect(status().isBadRequest())
                                    .andExpect(jsonPath("$.field").value("Fund")),

                () -> assertSaved("raised-by-its-lines"), () -> assertRefused("lowered-by-its-lines", "50"));
    }

    private void assertSaved(String name) throws Exception {
        run(name).andExpect(status().isOk())
                 .andExpect(content().string(containsString("saved")));
    }

    private void assertRefused(String name, String capacity) throws Exception {
        run(name).andExpect(status().isBadRequest())
                 .andExpect(jsonPath("$.field").value("Amount"))
                 .andExpect(jsonPath("$.message").value(containsString(capacity)));
    }

    private ResultActions run(String name) throws Exception {
        return mvc.perform(asAdmin(post(CASES + "/" + name)).contentType(MediaType.APPLICATION_JSON)
                                                            .content("{}"));
    }

    private static MockHttpServletRequestBuilder asAdmin(MockHttpServletRequestBuilder request) {
        DirigibleTestTenant tenant = DirigibleTestTenant.createDefaultTenant();
        return request.with(httpBasic(tenant.getUsername(), tenant.getPassword()));
    }

    private void deploy() throws Exception {
        repository.createResource(PROJECT_PATH + "/app.intent", INTENT.getBytes(StandardCharsets.UTF_8));
        repository.createResource(PROJECT_PATH + "/custom/CasesController.java", CONTROLLER.getBytes(StandardCharsets.UTF_8));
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
        mvc.perform(asAdmin(post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")))
           .andExpect(status().isOk());
        synchronizationProcessor.forceProcessSynchronizers();
        for (String controller : List.of(ORDERS, GRANTS)) {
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
