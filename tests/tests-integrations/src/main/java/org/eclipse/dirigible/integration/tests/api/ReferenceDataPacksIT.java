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
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import org.awaitility.Awaitility;
import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.integration.tests.api.perf.StatementCounter;
import org.eclipse.dirigible.integration.tests.api.perf.StatementCountingDriver;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Large reference data as optional per-tenant packs, end to end (#9279, #9303): the parts of the
 * umbrella - the identity floor (#9281), optional seed packs (#9282), translation in the query
 * (#9285), server-paged lists (#9287) and bounded lookups (#9289) - each have an IT of their own;
 * this one runs them together on one generated application.
 *
 * <p>
 * The intent has a multilingual {@code City} keyed by {@code long} (ISO 3166-1 numeric x 10^9 +
 * national code) with a generated-key floor of 10^12, a default seed of two cities per country with
 * their Bulgarian names, and an {@code Address} referencing it. The DSL has no pack construct, so
 * three optional packs (Bulgaria, Germany, the United States) are a hand-written csvim next to the
 * generated one; each repeats its country's cities of the default seed under the same keys. Two
 * tenants are provisioned and selected by groups, as {@code SeedPacksIT} does.
 *
 * <p>
 * The methods run in order, one per item of #9279's "Done when", on one instance: the default seed
 * only, the three packs imported into one tenant with every key once, the other tenant untouched, a
 * release adding rows to one pack, a create above the floor, and the reads of 10 000+ rows staying
 * bounded - a picker's page, a translated search in one statement, a list and a referencing list
 * one page and a count each.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ReferenceDataPacksIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "reference-data-packs";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/refdata/api/";
    private static final String CITIES = API + "city/CityController";
    private static final String ADDRESSES = API + "address/AddressController";
    private static final String TABLE = "REFDATA_CITY";
    private static final String LANGUAGE_TABLE = TABLE + "_LANG";
    private static final String ADDRESS_TABLE = "REFDATA_ADDRESS";

    private static final String PACKS = "/services/core/seed-packs";
    private static final String SELECTION = "/services/security/tenant-selection";
    private static final String APP_ID = "refdata";
    private static final String GROUPS_CLAIM = "groups";
    private static final String ALPHA_OWNER = "owner.alpha@example.com";
    private static final String BETA_OWNER = "owner.beta@example.com";

    private static final long FLOOR = 1_000_000_000_000L;
    private static final Duration WAIT = Duration.ofSeconds(120);
    private static final long TIMEOUT_SECONDS = 120;

    /** What the Harmonia picker asks for: its page of 100, plus one row telling it there is more. */
    private static final int PICKER_PAGE = 100;
    private static final int LIST_PAGE = 20;

    /** The scale load: keys under an unassigned country code, below the floor. */
    private static final int BULK_CITIES = 10_000;
    private static final long BULK_KEY_BASE = 999_000_000_000L;
    private static final long BULK_GUID_BASE = 1_000_000L;
    private static final int BULK_ADDRESSES = 1_000;
    private static final int BATCH = 1_000;
    private static final int SEARCHED_BULK_CITY = 4242;

    private record City(long id, String name) {
    }

    private record Pack(String id, String label, String file, List<City> cities) {
    }

    private static final City SOFIA = new City(100_000_068_134L, "Sofia");
    private static final City PLOVDIV = new City(100_000_056_784L, "Plovdiv");
    private static final City VARNA = new City(100_000_010_135L, "Varna");
    private static final City BURGAS = new City(100_000_007_079L, "Burgas");
    private static final City BERLIN = new City(276_011_000_000L, "Berlin");
    private static final City HAMBURG = new City(276_002_000_000L, "Hamburg");
    private static final City MUNICH = new City(276_009_162_000L, "Munich");
    private static final City COLOGNE = new City(276_005_315_000L, "Cologne");
    private static final City FRANKFURT = new City(276_006_412_000L, "Frankfurt");
    private static final City NEW_YORK = new City(840_000_975_772L, "New York");
    private static final City LOS_ANGELES = new City(840_002_410_877L, "Los Angeles");
    private static final City CHICAGO = new City(840_000_428_803L, "Chicago");
    private static final City HOUSTON = new City(840_002_410_796L, "Houston");

    private static final List<City> DEFAULT_SEED = List.of(SOFIA, PLOVDIV, BERLIN, HAMBURG, NEW_YORK, LOS_ANGELES);
    private static final Map<City, String> DEFAULT_SEED_BG = Map.of(SOFIA, "София", PLOVDIV, "Пловдив", BERLIN, "Берлин", HAMBURG,
            "Хамбург", NEW_YORK, "Ню Йорк", LOS_ANGELES, "Лос Анджелис");

    private static final Pack BG =
            new Pack("refdata-cities-bg", "Cities of Bulgaria", "packs/cities-bg.csv", List.of(SOFIA, PLOVDIV, VARNA, BURGAS));
    private static final Pack DE =
            new Pack("refdata-cities-de", "Cities of Germany", "packs/cities-de.csv", List.of(BERLIN, HAMBURG, MUNICH, COLOGNE));
    private static final Pack US = new Pack("refdata-cities-us", "Cities of the United States", "packs/cities-us.csv",
            List.of(NEW_YORK, LOS_ANGELES, CHICAGO, HOUSTON));
    private static final List<Pack> ALL_PACKS = List.of(BG, DE, US);
    /** The release after the first: one more German city. */
    private static final Pack DE_NEXT_RELEASE =
            new Pack(DE.id(), DE.label(), DE.file(), List.of(BERLIN, HAMBURG, MUNICH, COLOGNE, FRANKFURT));

    private static final String EDITED = "München (edited by alpha)";

    private static final String INTENT = """
            name: refdata
            description: reference data seeded by default, and imported per tenant as optional packs
            languages: [en, bg]

            entities:
              - name: City
                multilingual: true
                fields:
                  - { name: id,   type: long, primaryKey: true, generated: { from: 1000000000000 } }
                  - { name: name, type: string, required: true, length: 100 }

              - name: Address
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: street, type: string, length: 100 }
                relations:
                  - { name: City, kind: manyToOne, to: City, required: true }

            seeds:
              - name: cities
                entity: City
                rows:
            %s
              - name: cities-bg
                entity: City
                language: bg
                rows:
            %s
            """;

    private static DirigibleTestTenant alpha;
    private static DirigibleTestTenant beta;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private DataSourcesManager dataSourcesManager;

    @Autowired
    private TenantContext tenantContext;

    private final ObjectMapper json = new ObjectMapper();

    /**
     * Runs before the application context starts: tenants are selected by groups, and every statement
     * on the DefaultDB goes through the counting driver, which wraps the CI database's own driver.
     */
    @BeforeAll
    static void selectTenantsByGroupsAndCountStatements() {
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
        DirigibleTestTenant first = new DirigibleTestTenant("refdataalpha");
        DirigibleTestTenant second = new DirigibleTestTenant("refdatabeta");
        createTenants(first, second);
        waitForTenantsProvisioning(List.of(first, second));

        writeResource(PROJECT_PATH + "/app.intent",
                INTENT.formatted(seedRows(DEFAULT_SEED, Map.of()), seedRows(DEFAULT_SEED, DEFAULT_SEED_BG)));
        generate();
        writePacks(ALL_PACKS);
        publish();
        awaitCities(first, ids(DEFAULT_SEED));
        awaitCities(second, ids(DEFAULT_SEED));
        alpha = first;
        beta = second;
    }

    @Test
    @Order(1)
    void afterThePublishATenantHoldsTheDefaultSeedAndNoPackIsImported() throws Exception {
        assertEquals(ids(DEFAULT_SEED), cityIds(alpha));
        assertEquals(names(DEFAULT_SEED), cities(alpha));

        Map<String, JsonNode> listed = packs(enter(alpha, ALPHA_OWNER, "Owner"), person(alpha, ALPHA_OWNER, "Owner"));
        for (Pack pack : ALL_PACKS) {
            JsonNode entry = listed.get(pack.id());
            assertTrue(entry != null, "pack [" + pack.id() + "] is not listed: " + listed);
            assertEquals(pack.label(), entry.get("label")
                                            .asString(),
                    entry.toString());
            assertEquals(pack.cities()
                             .size(),
                    entry.get("rows")
                         .asLong(),
                    entry.toString());
            assertTrue(notChosen(entry), entry.toString());
        }
    }

    @Test
    @Order(2)
    void anOwnerImportsAllThreePacksAndEveryKeyIsThereOnce() throws Exception {
        MockHttpSession owner = enter(alpha, ALPHA_OWNER, "Owner");
        Authentication ann = person(alpha, ALPHA_OWNER, "Owner");
        for (Pack pack : ALL_PACKS) {
            mvc.perform(post(PACKS + "/" + pack.id() + "/import").session(owner)
                                                                 .with(authentication(ann)))
               .andExpect(status().isAccepted())
               .andExpect(jsonPath("$.pack").value(pack.id()));
            JsonNode completed = awaitCompleted(owner, ann, pack.id());
            assertEquals(pack.cities()
                             .size(),
                    completed.get("rowsTotal")
                             .asLong(),
                    completed.toString());
        }

        List<Long> keys = cityIds(alpha);
        List<Long> union = ids(union(DEFAULT_SEED, ALL_PACKS));
        assertEquals(union.size(), keys.size(), "every key once - the packs overlap the default seed: " + keys);
        assertEquals(union, keys);
    }

    @Test
    @Order(3)
    void theTenantThatImportedNothingStillHoldsTheDefaultSeedOnly() throws Exception {
        assertEquals(ids(DEFAULT_SEED), cityIds(beta));
        Map<String, JsonNode> listed = packs(enter(beta, BETA_OWNER, "Owner"), person(beta, BETA_OWNER, "Owner"));
        for (Pack pack : ALL_PACKS) {
            assertTrue(notChosen(listed.get(pack.id())), String.valueOf(listed.get(pack.id())));
        }
    }

    @Test
    @Order(4)
    void aReleaseAddingRowsToOnePackReachesTheTenantThatChoseItAndKeepsItsEdit() throws Exception {
        edit(alpha, MUNICH.id(), EDITED);

        writePacks(List.of(BG, DE_NEXT_RELEASE, US));
        publish();

        List<Long> expected = ids(union(DEFAULT_SEED, List.of(BG, DE_NEXT_RELEASE, US)));
        Awaitility.await()
                  .atMost(WAIT)
                  .pollInterval(Duration.ofSeconds(2))
                  .until(() -> cityIds(alpha).equals(expected));
        assertEquals(EDITED, cities(alpha).get(MUNICH.id()), "the tenant's edit of an imported row stays");
        assertEquals(FRANKFURT.name(), cities(alpha).get(FRANKFURT.id()));
        assertEquals(ids(DEFAULT_SEED), cityIds(beta));
    }

    @Test
    @Order(5)
    void aRowCreatedThroughTheGeneratedApiGetsAKeyAboveTheFloor() throws Exception {
        JsonNode created = read(mvc.perform(asAdmin(post(CITIES)).contentType(MediaType.APPLICATION_JSON)
                                                                 .content("{\"Name\":\"Pleven\"}"))
                                   .andExpect(status().isOk())
                                   .andReturn()
                                   .getResponse()
                                   .getContentAsString());
        long key = created.get("Id")
                          .asLong();
        assertTrue(key >= FLOOR, "a generated key lies at or above the floor, clear of the seeded keys: " + created);
    }

    @Test
    @Order(6)
    void tenThousandRowsAreReadOnePageAtATime() throws Exception {
        loadCitiesAndAddresses();
        long cityRows = countRows(TABLE);
        assertTrue(cityRows >= BULK_CITIES, "rows loaded: " + cityRows);

        // the picker: one bounded page, never the table
        JsonNode picker = search(CITIES, null, "{\"conditions\":[],\"$limit\":" + (PICKER_PAGE + 1) + "}");
        assertEquals(PICKER_PAGE + 1, picker.size(), "the picker reads its page and one row more, of " + cityRows);

        // a translated name is found by the query, in one statement over the joined language table
        String bgName = bulkName("Град", SEARCHED_BULK_CITY);
        StatementCounter.begin();
        JsonNode found;
        Map<String, Integer> statements;
        try {
            found = search(CITIES, "bg", "{\"conditions\":[{\"propertyName\":\"Name\",\"operator\":\"CONTAINS\",\"value\":\"" + bgName
                    + "\"}],\"$limit\":" + PICKER_PAGE + "}");
        } finally {
            statements = StatementCounter.end();
        }
        assertEquals(1, found.size(), found.toString());
        assertEquals(BULK_KEY_BASE + SEARCHED_BULK_CITY, found.get(0)
                                                              .get("Id")
                                                              .asLong());
        assertEquals(bgName, found.get(0)
                                  .get("Name")
                                  .asString());
        Map<String, Integer> overCities = statements.entrySet()
                                                    .stream()
                                                    .filter(statement -> statement.getKey()
                                                                                  .toUpperCase(Locale.ROOT)
                                                                                  .contains(TABLE))
                                                    .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        assertEquals(1, overCities.values()
                                  .stream()
                                  .mapToInt(Integer::intValue)
                                  .sum(),
                "one statement reads the cities, translated - a separate read of the language table is a full read: " + overCities);
        assertTrue(overCities.keySet()
                             .iterator()
                             .next()
                             .toUpperCase(Locale.ROOT)
                             .contains(LANGUAGE_TABLE),
                "the statement joins the language table: " + overCities);

        // the list and a referencing list: one page and its count each
        assertOnePageAndItsCount(CITIES, cityRows);
        JsonNode addresses = assertOnePageAndItsCount(ADDRESSES, BULK_ADDRESSES);
        // the labels of a referencing list: the cities of the keys on screen, by IN
        TreeSet<Long> keysOnScreen = new TreeSet<>();
        addresses.forEach(address -> keysOnScreen.add(address.get("City")
                                                             .asLong()));
        JsonNode labels =
                search(CITIES, null, "{\"conditions\":[{\"propertyName\":\"Id\",\"operator\":\"IN\",\"value\":" + keysOnScreen + "}]}");
        assertEquals(keysOnScreen.size(), labels.size(), "the label lookup reads the cities on screen only: " + labels);
    }

    // --- the project ------------------------------------------------------------------------------

    private static String seedRows(List<City> cities, Map<City, String> translations) {
        return cities.stream()
                     .map(city -> "          - { id: " + city.id() + ", name: \"" + translations.getOrDefault(city, city.name()) + "\" }")
                     .collect(Collectors.joining("\n"));
    }

    /** The packs: one csvim of optional entries next to the generated one, and a csv per pack. */
    private void writePacks(List<Pack> packs) {
        List<String> entries = new ArrayList<>();
        for (Pack pack : packs) {
            writeResource(PROJECT_PATH + "/" + pack.file(), "CITY_ID,CITY_NAME\n" + pack.cities()
                                                                                        .stream()
                                                                                        .map(city -> city.id() + "," + city.name())
                                                                                        .collect(Collectors.joining("\n"))
                    + "\n");
            entries.add("""
                    {
                        "table": "%s", "schema": "PUBLIC", "file": "/%s/%s",
                        "header": true, "useHeaderNames": true, "delimField": ",", "delimEnclosing": "\\"",
                        "distinguishEmptyFromNull": false,
                        "optional": true, "pack": "%s", "label": "%s"
                    }""".formatted(TABLE, PROJECT, pack.file(), pack.id(), pack.label()));
        }
        writeResource(PROJECT_PATH + "/packs.csvim", "{ \"files\": [\n" + String.join(",\n", entries) + "\n] }\n");
    }

    private void generate() {
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(given().when()
                                                          .post("/services/ide/intent/generate?workspace=" + WORKSPACE + "&project="
                                                                  + PROJECT + "&path=app.intent")
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .jsonPath()
                                                          .getList("codeGenerations")));
        for (Map<String, Object> codeGeneration : plan.get()) {
            assertEquals(Boolean.TRUE, codeGeneration.get("generated"),
                    "generating code from " + codeGeneration.get("path") + " failed: " + codeGeneration.get("error"));
        }
    }

    private void publish() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private void writeResource(String path, String content) {
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(content.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, content.getBytes(StandardCharsets.UTF_8));
        }
    }

    // --- the fixture's expectations ----------------------------------------------------------------

    /**
     * The rows a tenant holds after the default seed and the packs: each key once, the first name kept.
     */
    private static List<City> union(List<City> seed, List<Pack> packs) {
        Map<Long, City> union = new TreeMap<>();
        seed.forEach(city -> union.putIfAbsent(city.id(), city));
        packs.forEach(pack -> pack.cities()
                                  .forEach(city -> union.putIfAbsent(city.id(), city)));
        return List.copyOf(union.values());
    }

    private static List<Long> ids(List<City> cities) {
        return cities.stream()
                     .map(City::id)
                     .sorted()
                     .toList();
    }

    private static Map<Long, String> names(List<City> cities) {
        Map<Long, String> names = new TreeMap<>();
        cities.forEach(city -> names.put(city.id(), city.name()));
        return names;
    }

    // --- the tenants' data ------------------------------------------------------------------------

    /** The default seed reaches a tenant's schema with the synchronization of that tenant. */
    private void awaitCities(DirigibleTestTenant tenant, List<Long> expected) {
        Awaitility.await()
                  .atMost(WAIT)
                  .pollInterval(Duration.ofSeconds(2))
                  .ignoreExceptions()
                  .until(() -> cityIds(tenant).equals(expected));
    }

    /** Every key a tenant holds, sorted, a duplicate listed twice. */
    private List<Long> cityIds(DirigibleTestTenant tenant) throws SQLException {
        try (Connection connection = tenantConnection(tenant);
                PreparedStatement statement = connection.prepareStatement("SELECT \"CITY_ID\" FROM \"" + TABLE + "\" ORDER BY \"CITY_ID\"");
                ResultSet rows = statement.executeQuery()) {
            List<Long> keys = new ArrayList<>();
            while (rows.next()) {
                keys.add(rows.getLong(1));
            }
            return keys;
        }
    }

    private Map<Long, String> cities(DirigibleTestTenant tenant) throws SQLException {
        try (Connection connection = tenantConnection(tenant);
                PreparedStatement statement = connection.prepareStatement("SELECT \"CITY_ID\", \"CITY_NAME\" FROM \"" + TABLE + "\"");
                ResultSet rows = statement.executeQuery()) {
            Map<Long, String> cities = new TreeMap<>();
            while (rows.next()) {
                cities.put(rows.getLong(1), rows.getString(2));
            }
            return cities;
        }
    }

    private void edit(DirigibleTestTenant tenant, long id, String name) throws SQLException {
        try (Connection connection = tenantConnection(tenant);
                PreparedStatement statement =
                        connection.prepareStatement("UPDATE \"" + TABLE + "\" SET \"CITY_NAME\" = ? WHERE \"CITY_ID\" = ?")) {
            statement.setString(1, name);
            statement.setLong(2, id);
            assertEquals(1, statement.executeUpdate());
        }
    }

    private Connection tenantConnection(DirigibleTestTenant tenant) throws SQLException {
        return tenantContext.execute(tenant.getId(), () -> dataSourcesManager.getDefaultDataSource()
                                                                             .getConnection());
    }

    // --- the scale load, in the default tenant -----------------------------------------------------

    /**
     * {@link #BULK_CITIES} cities, each with its Bulgarian name, and {@link #BULK_ADDRESSES} addresses
     * referencing them, in batches: what a large pack leaves in a tenant, without 10 000 requests.
     */
    private void loadCitiesAndAddresses() throws SQLException {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                PreparedStatement city =
                        connection.prepareStatement("INSERT INTO \"" + TABLE + "\" (\"CITY_ID\", \"CITY_NAME\") VALUES (?, ?)");
                PreparedStatement translation = connection.prepareStatement(
                        "INSERT INTO \"" + LANGUAGE_TABLE + "\" (\"GUID\", \"Id\", \"Name\", \"Language\") VALUES (?, ?, ?, 'bg')");
                PreparedStatement address = connection.prepareStatement(
                        "INSERT INTO \"" + ADDRESS_TABLE + "\" (\"ADDRESS_STREET\", \"ADDRESS_CITY\") VALUES (?, ?)")) {
            for (int i = 0; i < BULK_CITIES; i++) {
                city.setLong(1, BULK_KEY_BASE + i);
                city.setString(2, bulkName("Town", i));
                city.addBatch();
                translation.setLong(1, BULK_GUID_BASE + i);
                translation.setLong(2, BULK_KEY_BASE + i);
                translation.setString(3, bulkName("Град", i));
                translation.addBatch();
                if ((i + 1) % BATCH == 0) {
                    city.executeBatch();
                    translation.executeBatch();
                }
            }
            city.executeBatch();
            translation.executeBatch();
            for (int i = 0; i < BULK_ADDRESSES; i++) {
                address.setString(1, "Street " + i);
                address.setLong(2, BULK_KEY_BASE + (i * 7L) % BULK_CITIES);
                address.addBatch();
            }
            address.executeBatch();
        }
    }

    private static String bulkName(String prefix, int index) {
        return String.format("%s %05d", prefix, index);
    }

    private long countRows(String table) throws SQLException {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                PreparedStatement statement = connection.prepareStatement("SELECT COUNT(*) FROM \"" + table + "\"");
                ResultSet rows = statement.executeQuery()) {
            rows.next();
            return rows.getLong(1);
        }
    }

    // --- the generated API, as the Harmonia pages call it -----------------------------------------

    /** What a generated list reads: {@code /search} with its page, {@code /count} beside it. */
    private JsonNode assertOnePageAndItsCount(String controller, long rows) throws Exception {
        JsonNode page = search(controller, null, "{\"conditions\":[],\"$limit\":" + LIST_PAGE + ",\"$offset\":0}");
        assertEquals(LIST_PAGE, page.size(), controller + " reads one page of " + rows + " rows");
        JsonNode counted = read(mvc.perform(asAdmin(post(controller + "/count")).contentType(MediaType.APPLICATION_JSON)
                                                                                .content("{\"conditions\":[]}"))
                                   .andExpect(status().isOk())
                                   .andReturn()
                                   .getResponse()
                                   .getContentAsString());
        assertEquals(rows, counted.get("count")
                                  .asLong(),
                controller + " counts in the database");
        return page;
    }

    private JsonNode search(String controller, String language, String body) throws Exception {
        MockHttpServletRequestBuilder request = asAdmin(post(controller + "/search")).contentType(MediaType.APPLICATION_JSON)
                                                                                     .content(body);
        if (language != null) {
            request.header("Accept-Language", language);
        }
        return read(mvc.perform(request)
                       .andExpect(status().isOk())
                       .andReturn()
                       .getResponse()
                       .getContentAsString(StandardCharsets.UTF_8));
    }

    /**
     * Basic authentication without a session: under {@code TOKEN_GROUPS} that is the default tenant.
     * Through MockMvc the request runs on the test's own thread, where {@link StatementCounter} counts.
     */
    private static MockHttpServletRequestBuilder asAdmin(MockHttpServletRequestBuilder request) {
        DirigibleTestTenant tenant = DirigibleTestTenant.createDefaultTenant();
        return request.with(httpBasic(tenant.getUsername(), tenant.getPassword()));
    }

    private JsonNode read(String body) {
        return json.readTree(body);
    }

    // --- the packs ---------------------------------------------------------------------------------

    private JsonNode awaitCompleted(MockHttpSession session, Authentication person, String pack) {
        Awaitility.await()
                  .atMost(WAIT)
                  .pollInterval(Duration.ofSeconds(1))
                  .until(() -> {
                      JsonNode entry = packs(session, person).get(pack);
                      String status = entry.path("status")
                                           .asString("");
                      if ("FAILED".equals(status)) {
                          throw new AssertionError("the import failed: " + entry);
                      }
                      return "COMPLETED".equals(status);
                  });
        return packs(session, person).get(pack);
    }

    private Map<String, JsonNode> packs(MockHttpSession session, Authentication person) {
        try {
            JsonNode listed = read(mvc.perform(get(PACKS).session(session)
                                                         .with(authentication(person)))
                                      .andExpect(status().isOk())
                                      .andReturn()
                                      .getResponse()
                                      .getContentAsString(StandardCharsets.UTF_8));
            Map<String, JsonNode> packs = new LinkedHashMap<>();
            listed.forEach(pack -> packs.put(pack.get("pack")
                                                 .asString(),
                    pack));
            return packs;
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
