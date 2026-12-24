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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;

import org.awaitility.Awaitility;
import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.data.csvim.service.CsvimService;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.integration.tests.api.perf.StatementCounter;
import org.eclipse.dirigible.integration.tests.api.perf.StatementCountingDriver;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Optional seed packs, end to end on one instance (#9275): two tenants and a project whose csvim
 * has a default seed and one optional pack. After the publish neither tenant has the pack's rows;
 * the Owner of one imports it - a background job that reports its progress - and only that tenant
 * has them; a republish with two more rows in the pack adds them to that tenant only, and a row the
 * tenant edited stays edited. A new container over the same database does not go through the
 * imported rows again (#9631).
 *
 * <p>
 * Driven with MockMvc under {@code TOKEN_GROUPS}: a fabricated OIDC person selects the tenant, the
 * way the picker does.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SeedPacksIT extends IntegrationTest {

    private static final String PACKS = "/services/core/seed-packs";
    private static final String SELECTION = "/services/security/tenant-selection";
    private static final String APP_ID = "library";
    private static final String GROUPS_CLAIM = "groups";
    private static final String PROJECT = "seed-packs-it";
    private static final String TABLE = "SEED_PACK_CITY";
    private static final String PACK = "cities-test";
    private static final String LABEL = "Test cities";
    private static final String ALPHA_OWNER = "owner.alpha@example.com";
    private static final String BETA_OWNER = "owner.beta@example.com";
    private static final int DEFAULT_ROW = 1;
    private static final String EDITED = "Edited by alpha";
    private static final Duration WAIT = Duration.ofSeconds(120);
    /** The rows of the pack a new container finds imported already. */
    private static final int LARGE_PACK = 2_000;

    private static DirigibleTestTenant alpha;
    private static DirigibleTestTenant beta;

    @Autowired
    private MockMvc mvc;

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

    private final ObjectMapper json = new ObjectMapper();

    /**
     * Runs before the context starts: every statement on the DefaultDB goes through the counting
     * driver.
     */
    @BeforeAll
    static void selectTenantsByGroups() {
        DirigibleConfig.MULTI_TENANT_MODE_ENABLED.setBooleanValue(true);
        DirigibleConfig.TENANT_RESOLUTION_STRATEGY.setStringValue("TOKEN_GROUPS");
        DirigibleConfig.APP_ID.setStringValue(APP_ID);
        DirigibleConfig.TENANT_GROUPS_CLAIM.setStringValue(GROUPS_CLAIM);
        Configuration.set("DIRIGIBLE_DATASOURCE_DEFAULT_DRIVER", StatementCountingDriver.class.getName());
    }

    @BeforeEach
    void provisionTheTenantsAndPublishOnce() {
        if (alpha != null) {
            return;
        }
        DirigibleTestTenant first = new DirigibleTestTenant("seedpackalpha");
        DirigibleTestTenant second = new DirigibleTestTenant("seedpackbeta");
        createTenants(first, second);
        waitForTenantsProvisioning(List.of(first, second));

        publish("""
                100,Berlin
                101,Hamburg
                102,Munich
                """);
        awaitDefaultSeed(first);
        awaitDefaultSeed(second);
        alpha = first;
        beta = second;
    }

    @Test
    @Order(1)
    void neitherTenantHasThePackAfterThePublish() throws Exception {
        assertEquals(Map.of(DEFAULT_ROW, "Default"), cities(alpha));
        assertEquals(Map.of(DEFAULT_ROW, "Default"), cities(beta));

        JsonNode pack = pack(enter(alpha, ALPHA_OWNER, "Owner"), person(alpha, ALPHA_OWNER, "Owner"));
        assertEquals(LABEL, pack.get("label")
                                .asString(),
                pack.toString());
        assertEquals(3, pack.get("rows")
                            .asLong(),
                pack.toString());
        assertTrue(notChosen(pack), pack.toString());
    }

    @Test
    @Order(2)
    void anOwnerImportsThePackIntoTheirTenantOnly() throws Exception {
        MockHttpSession owner = enter(alpha, ALPHA_OWNER, "Owner");
        Authentication ann = person(alpha, ALPHA_OWNER, "Owner");

        mvc.perform(post(PACKS + "/" + PACK + "/import").session(owner)
                                                        .with(authentication(ann)))
           .andExpect(status().isAccepted())
           .andExpect(jsonPath("$.pack").value(PACK))
           .andExpect(jsonPath("$.status").value("RUNNING"));

        JsonNode completed = awaitCompleted(owner, ann);
        assertEquals(3, completed.get("rowsDone")
                                 .asLong(),
                completed.toString());
        assertEquals(3, completed.get("rowsTotal")
                                 .asLong(),
                completed.toString());

        assertEquals(Map.of(DEFAULT_ROW, "Default", 100, "Berlin", 101, "Hamburg", 102, "Munich"), cities(alpha));
        assertEquals(Map.of(DEFAULT_ROW, "Default"), cities(beta));
        JsonNode betaPack = pack(enter(beta, BETA_OWNER, "Owner"), person(beta, BETA_OWNER, "Owner"));
        assertTrue(notChosen(betaPack), betaPack.toString());
    }

    @Test
    @Order(3)
    void anImportedPackIsNotImportedAgainAndAMemberMayNotImport() throws Exception {
        mvc.perform(post(PACKS + "/" + PACK + "/import").session(enter(alpha, ALPHA_OWNER, "Owner"))
                                                        .with(authentication(person(alpha, ALPHA_OWNER, "Owner"))))
           .andExpect(status().isConflict())
           .andExpect(jsonPath("$.messageKey").value("application-core:refusals.seedPacks.imported"));
        mvc.perform(post(PACKS + "/unknown-pack/import").session(enter(alpha, ALPHA_OWNER, "Owner"))
                                                        .with(authentication(person(alpha, ALPHA_OWNER, "Owner"))))
           .andExpect(status().isNotFound());

        MockHttpSession member = enter(beta, "member.beta@example.com", "User");
        Authentication mia = person(beta, "member.beta@example.com", "User");
        mvc.perform(get(PACKS).session(member)
                              .with(authentication(mia)))
           .andExpect(status().isForbidden());
        mvc.perform(post(PACKS + "/" + PACK + "/import").session(member)
                                                        .with(authentication(mia)))
           .andExpect(status().isForbidden());
    }

    @Test
    @Order(4)
    void aLaterReleaseAddsItsRowsToTheTenantThatChoseThePackOnly() throws Exception {
        edit(alpha, 100, EDITED);

        publish("""
                100,Berlin
                101,Hamburg
                102,Munich
                103,Cologne
                104,Frankfurt
                """);

        Awaitility.await()
                  .atMost(WAIT)
                  .pollInterval(Duration.ofSeconds(2))
                  .until(() -> cities(alpha).size() == 6);
        assertEquals(Map.of(DEFAULT_ROW, "Default", 100, EDITED, 101, "Hamburg", 102, "Munich", 103, "Cologne", 104, "Frankfurt"),
                cities(alpha));
        assertEquals(Map.of(DEFAULT_ROW, "Default"), cities(beta));
    }

    /**
     * #9631: the first synchronization of a new container runs every csvim through its phases. An
     * imported pack and default seed that did not change are not gone through again, row by row, for
     * every tenant: a row a tenant deleted stays deleted. A pack that changed is still imported.
     */
    @Test
    @Order(5)
    void aNewContainerDoesNotGoThroughAnUnchangedPackAgain() throws Exception {
        StringBuilder rows = new StringBuilder();
        for (int id = 100; id < 100 + LARGE_PACK; id++) {
            rows.append(id)
                .append(",City ")
                .append(id)
                .append('\n');
        }
        publish(rows.toString());
        int last = 100 + LARGE_PACK - 1;
        Awaitility.await()
                  .atMost(WAIT)
                  .pollInterval(Duration.ofSeconds(2))
                  .until(() -> cities(alpha).containsKey(last));
        delete(alpha, last);
        delete(beta, DEFAULT_ROW);

        // a container whose content arrives after its first synchronization: the csvim is gone for a
        // pass and comes back NEW, and the next container finds it CREATED
        startWithAnEmptyRegistry();
        publish(rows.toString());
        long started = System.nanoTime();
        Map<String, Integer> statements;
        StatementCounter.begin();
        try {
            startSynchronizationOfANewProcess();
        } finally {
            statements = StatementCounter.end();
        }
        long millis = (System.nanoTime() - started) / 1_000_000;
        int overTable = statements.entrySet()
                                  .stream()
                                  .filter(statement -> statement.getKey()
                                                                .toUpperCase(Locale.ROOT)
                                                                .contains(TABLE))
                                  .mapToInt(Map.Entry::getValue)
                                  .sum();
        assertTrue(overTable < 10, "a new container ran [" + overTable + "] statements over the imported " + LARGE_PACK + "-row pack in ["
                + millis + "] ms: " + statements);
        assertFalse(cities(alpha).containsKey(last), "a pack row the tenant deleted stays deleted");
        assertFalse(cities(beta).containsKey(DEFAULT_ROW), "a default seed row the tenant deleted stays deleted");

        publish(rows + "99999,Changed\n");
        Awaitility.await()
                  .atMost(WAIT)
                  .pollInterval(Duration.ofSeconds(2))
                  .until(() -> cities(alpha).containsKey(99999));
        assertTrue(cities(alpha).containsKey(last), "a changed pack is imported create-if-absent");
        assertEquals(Map.of(DEFAULT_ROW, "Default"), cities(beta),
                "a changed csvim reaches every tenant, its pack only the one that chose it");
    }

    /** What the first synchronization of a process does: every artefact runs through its phases. */
    private void startSynchronizationOfANewProcess() {
        ((AtomicBoolean) ReflectionTestUtils.getField(synchronizationProcessor, "initialized")).set(false);
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private void startWithAnEmptyRegistry() {
        repository.removeCollection(IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + PROJECT);
        startSynchronizationOfANewProcess();
        Awaitility.await()
                  .atMost(WAIT)
                  .pollInterval(Duration.ofSeconds(1))
                  .until(() -> {
                      synchronizationProcessor.forceProcessSynchronizers();
                      return csvimService.findByLocation("/" + PROJECT + "/cities.csvim")
                                         .isEmpty();
                  });
    }

    // --- the project ------------------------------------------------------------------------------

    /**
     * Publishes the table, a csvim with its default seed and the optional pack, and the pack's rows.
     */
    private void publish(String packRows) {
        String root = IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + PROJECT + "/";
        write(root + TABLE + ".table", """
                {
                    "name": "%s",
                    "type": "TABLE",
                    "columns": [
                        { "name": "CITY_ID", "type": "INTEGER", "length": "0", "nullable": "false", "primaryKey": "true" },
                        { "name": "CITY_NAME", "type": "VARCHAR", "length": "100", "nullable": "true" }
                    ]
                }
                """.formatted(TABLE));
        write(root + "default.csv", "CITY_ID,CITY_NAME\n" + DEFAULT_ROW + ",Default\n");
        write(root + "cities.csv", "CITY_ID,CITY_NAME\n" + packRows);
        write(root + "cities.csvim", """
                {
                    "files": [
                        {
                            "table": "%1$s", "schema": "PUBLIC", "file": "/%2$s/default.csv",
                            "header": true, "useHeaderNames": true, "delimField": ",", "delimEnclosing": "\\"",
                            "distinguishEmptyFromNull": false
                        },
                        {
                            "table": "%1$s", "schema": "PUBLIC", "file": "/%2$s/cities.csv",
                            "header": true, "useHeaderNames": true, "delimField": ",", "delimEnclosing": "\\"",
                            "distinguishEmptyFromNull": false,
                            "optional": true, "pack": "%3$s", "label": "%4$s"
                        }
                    ]
                }
                """.formatted(TABLE, PROJECT, PACK, LABEL));
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private void write(String path, String content) {
        repository.createResource(path, content.getBytes(StandardCharsets.UTF_8), false, "application/octet-stream", true);
    }

    // --- the tenants' data ------------------------------------------------------------------------

    /** The default seed reaches a tenant's schema with the synchronization of that tenant. */
    private void awaitDefaultSeed(DirigibleTestTenant tenant) {
        Awaitility.await()
                  .atMost(WAIT)
                  .pollInterval(Duration.ofSeconds(2))
                  .ignoreExceptions()
                  .until(() -> cities(tenant).containsKey(DEFAULT_ROW));
    }

    private Map<Integer, String> cities(DirigibleTestTenant tenant) throws SQLException {
        try (Connection connection = tenantConnection(tenant);
                PreparedStatement statement = connection.prepareStatement("SELECT \"CITY_ID\", \"CITY_NAME\" FROM \"" + TABLE + "\"");
                ResultSet rows = statement.executeQuery()) {
            Map<Integer, String> cities = new TreeMap<>();
            while (rows.next()) {
                cities.put(rows.getInt(1), rows.getString(2));
            }
            return cities;
        }
    }

    private void edit(DirigibleTestTenant tenant, int id, String name) throws SQLException {
        try (Connection connection = tenantConnection(tenant);
                PreparedStatement statement =
                        connection.prepareStatement("UPDATE \"" + TABLE + "\" SET \"CITY_NAME\" = ? WHERE \"CITY_ID\" = ?")) {
            statement.setString(1, name);
            statement.setInt(2, id);
            assertEquals(1, statement.executeUpdate());
        }
    }

    private void delete(DirigibleTestTenant tenant, int id) throws SQLException {
        try (Connection connection = tenantConnection(tenant);
                PreparedStatement statement = connection.prepareStatement("DELETE FROM \"" + TABLE + "\" WHERE \"CITY_ID\" = ?")) {
            statement.setInt(1, id);
            assertEquals(1, statement.executeUpdate());
        }
    }

    private Connection tenantConnection(DirigibleTestTenant tenant) throws SQLException {
        return tenantContext.execute(tenant.getId(), () -> dataSourcesManager.getDefaultDataSource()
                                                                             .getConnection());
    }

    // --- the import -------------------------------------------------------------------------------

    private JsonNode awaitCompleted(MockHttpSession session, Authentication person) {
        Awaitility.await()
                  .atMost(WAIT)
                  .pollInterval(Duration.ofSeconds(1))
                  .until(() -> {
                      JsonNode pack = pack(session, person);
                      String status = pack.path("status")
                                          .asString("");
                      if ("FAILED".equals(status)) {
                          throw new AssertionError("the import failed: " + pack);
                      }
                      return "COMPLETED".equals(status);
                  });
        return pack(session, person);
    }

    private JsonNode pack(MockHttpSession session, Authentication person) {
        try {
            JsonNode packs = json.readTree(mvc.perform(get(PACKS).session(session)
                                                                 .with(authentication(person)))
                                              .andExpect(status().isOk())
                                              .andReturn()
                                              .getResponse()
                                              .getContentAsString());
            for (JsonNode pack : packs) {
                if (PACK.equals(pack.get("pack")
                                    .asString())) {
                    return pack;
                }
            }
            throw new AssertionError("pack [" + PACK + "] is not listed: " + packs);
        } catch (Exception ex) {
            throw new IllegalStateException("Could not read the seed packs", ex);
        }
    }

    /** A pack the tenant has not chosen carries no status - null, or left out of the body. */
    private static boolean notChosen(JsonNode pack) {
        JsonNode status = pack.path("status");
        return status.isNull() || status.isMissingNode();
    }

    // --- who calls --------------------------------------------------------------------------------

    private MockHttpSession enter(DirigibleTestTenant tenant, String email, String role) throws Exception {
        MockHttpSession session = new MockHttpSession();
        mvc.perform(post(SELECTION).session(session)
                                   .with(authentication(person(tenant, email, role)))
                                   .contentType(MediaType.APPLICATION_JSON)
                                   .content("{\"tenantId\":\"" + tenant.getId() + "\"}"))
           .andExpect(status().isOk());
        return session;
    }

    /** A signed-in person whose groups make them [role] of the tenant, as a selection leaves them. */
    private static Authentication person(DirigibleTestTenant tenant, String email, String role) {
        OidcIdToken idToken = new OidcIdToken("id-token", Instant.now(), Instant.now()
                                                                                .plusSeconds(300),
                Map.of("sub", email, "email", email, GROUPS_CLAIM, List.of(tenant.getId() + "." + APP_ID + "." + role)));
        return new OAuth2AuthenticationToken(new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_USER")), idToken),
                List.of(new SimpleGrantedAuthority("ROLE_" + role)), "keycloak");
    }
}
