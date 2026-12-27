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
import static org.hamcrest.Matchers.both;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.lessThan;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;
import io.restassured.http.ContentType;
import java.util.ArrayList;
import java.util.HashSet;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.Base64;
import java.util.Optional;
import java.util.zip.GZIPInputStream;
import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.integration.tests.api.perf.StatementCounter;
import org.eclipse.dirigible.integration.tests.api.perf.StatementCountingDriver;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.BeforeAll;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.ObjectMapper;

/**
 * The generated power controller honours the page its callers ask for (dirigible #7982), run
 * against a generated, compiled and published project:
 * <ul>
 * <li>a master's lines ({@code ?Order=<id>}) - what {@code api.getAll} walks with
 * {@code $limit}/{@code $offset} on a document page; they used to come back whole on every page, so
 * a document with 1000+ lines never finished loading;</li>
 * <li>{@code POST /search} with {@code $limit}/{@code $offset} in the body next to the conditions -
 * the shell's report widgets ask for 1 or 5 rows and were handed every match;</li>
 * <li>{@code POST /count}, counted in the database.</li>
 * </ul>
 * The pages have an order whether or not the entity declares one, with the key at its end, so an
 * edited row stays on its page (dirigible #9890) - PostgreSQL is what moves it otherwise, H2 does
 * not.
 * <p>
 * Without a page the lists stay whole, as before - and a whole list is one statement however many
 * rows it has, and gzipped for a client that accepts it (dirigible #9484: an unpaged read of 10 900
 * rows was 10.5 MB on the wire).
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class GeneratedListPagingIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "list-paging";
    private static final String ORDERS = "/services/java/" + PROJECT + "/gen/paging/api/order/OrderController";
    private static final String ITEMS = "/services/java/" + PROJECT + "/gen/paging/api/order/OrderItemController";
    private static final String PARTIES = "/services/java/" + PROJECT + "/gen/paging/api/party/PartyController";
    private static final String TICKETS = "/services/java/" + PROJECT + "/gen/paging/api/ticket/TicketController";
    private static final long TIMEOUT_SECONDS = 90;
    private static final int LINES = 7;
    /** Orders written straight into the table, enough for a list well past the 2 KB gzip threshold. */
    private static final int SEEDED = 300;

    private static final String INTENT = """
            name: paging
            description: list-paging fixture - an order and its lines

            entities:
              - name: Order
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 40 }

              - name: OrderItem
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: quantity, type: integer }
                relations:
                  - { name: Order, kind: manyToOne, to: Order, composition: true }

              - name: Party
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 40 }

              - name: Ticket
                orderBy: [{ field: priority, dir: desc }]
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: name,     type: string, length: 40 }
                  - { name: priority, type: integer }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private DataSourcesManager dataSourcesManager;

    @LocalServerPort
    private int port;

    /**
     * Set before the context starts: every statement on the DefaultDB goes through the counting driver.
     */
    @BeforeAll
    static void countStatements() {
        Configuration.set("DIRIGIBLE_DATASOURCE_DEFAULT_DRIVER", StatementCountingDriver.class.getName());
    }

    @Test
    void theGeneratedListsServeThePageTheyAreAskedFor() throws Exception {
        writeIntent();
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        int order = createOrder();
        createOrder(); // a second master, whose lines must not leak into the first one's
        List<Integer> lines = new ArrayList<>();
        for (int i = 0; i < LINES; i++) {
            lines.add(createLine(order, i));
        }

        // a master's lines, page by page: three pages of 3 + 3 + 1, together exactly the lines
        List<Integer> walked = new ArrayList<>();
        for (int offset = 0; offset < LINES; offset += 3) {
            List<Integer> page = ids(get(ITEMS + "?Order=" + order + "&$limit=3&$offset=" + offset));
            assertTrue(page.size() <= 3, "a page of the master's lines is at most the limit: " + page);
            walked.addAll(page);
        }
        assertEquals(LINES, walked.size(), "the pages cover every line once: " + walked);
        assertEquals(new HashSet<>(lines), new HashSet<>(walked));
        assertEquals(LINES, ids(get(ITEMS + "?Order=" + order)).size(), "without a page the master's lines are listed whole");

        // the search: the page rides in the body next to the conditions
        String conditions = "\"conditions\":[{\"propertyName\":\"Order\",\"operator\":\"EQ\",\"value\":" + order + "}]";
        assertEquals(1, ids(post(ITEMS + "/search", "{" + conditions + ",\"$limit\":1}")).size(), "a widget asking for one row gets one");
        assertEquals(List.of(walked.get(6)), ids(post(ITEMS + "/search", "{" + conditions + ",\"$limit\":3,\"$offset\":6}")),
                "the offset skips in the same stable order");
        assertEquals(LINES, ids(post(ITEMS + "/search", "{" + conditions + "}")).size(), "without a page the search is whole");

        // the count, in the database
        AtomicReference<Number> count = new AtomicReference<>();
        restAssuredExecutor.execute(() -> count.set(given().when()
                                                           .contentType(ContentType.JSON)
                                                           .body("{\"equals\":{\"Order\":" + order + "}}")
                                                           .post(ITEMS + "/count")
                                                           .then()
                                                           .statusCode(200)
                                                           .extract()
                                                           .path("count")),
                TIMEOUT_SECONDS);
        assertEquals(LINES, count.get()
                                 .intValue());

        // the whole list (dirigible #9484): a row more costs no statement more, and the answer is gzipped
        Map<String, Integer> fewRows = statementsOfWholeOrderList();
        assertTrue(fewRows.keySet()
                          .stream()
                          .anyMatch(sql -> sql.contains("PAGING_ORDER")),
                "the read of the orders is counted: " + fewRows);
        seedOrders();
        assertEquals(fewRows, statementsOfWholeOrderList(), "the whole list is read in the same statements however many rows it has");
        assertWholeOrderListIsGzipped(2 + SEEDED);
    }

    @Test
    void anEditedRowStaysOnItsPage() throws Exception {
        writeIntent();
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        assertAll(
                // no declared order: by key
                () -> assertAnEditMovesNoRow(PARTIES, "{\"Name\":\"party\"}", "\"Name\":\"edited\""),
                // a declared order whose values are all equal: the key decides
                () -> assertAnEditMovesNoRow(TICKETS, "{\"Name\":\"ticket\",\"Priority\":1}", "\"Name\":\"edited\",\"Priority\":1"));
    }

    private void assertAnEditMovesNoRow(String controller, String body, String edited) {
        List<Integer> created = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            created.add(create(controller, body));
        }
        assertEquals(created.subList(0, 3), ids(get(controller + "?$limit=3")));

        int third = created.get(2);
        restAssuredExecutor.execute(() -> given().when()
                                                 .contentType(ContentType.JSON)
                                                 .body("{\"Id\":" + third + "," + edited + "}")
                                                 .put(controller + "/" + third)
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);

        assertEquals(created.subList(3, 6), ids(get(controller + "?$limit=3&$offset=3")), "the second page after an edit on the first");
        assertEquals(created.subList(0, 3), ids(get(controller + "?$limit=3")), "the edited row is still where it was");
        assertEquals(created.subList(3, 6), ids(post(controller + "/search", "{\"$limit\":3,\"$offset\":3}")),
                "the search pages in the same order");
    }

    private Map<String, Integer> statementsOfWholeOrderList() throws Exception {
        DirigibleTestTenant tenant = DirigibleTestTenant.createDefaultTenant();
        Map<String, Integer> statements;
        StatementCounter.begin();
        try {
            mvc.perform(MockMvcRequestBuilders.get(ORDERS + "?$limit=100000")
                                              .with(httpBasic(tenant.getUsername(), tenant.getPassword())))
               .andExpect(status().isOk());
        } finally {
            statements = StatementCounter.end();
        }
        return statements;
    }

    private void seedOrders() throws Exception {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                PreparedStatement insert = connection.prepareStatement("INSERT INTO \"PAGING_ORDER\" (\"ORDER_NOTE\") VALUES (?)")) {
            for (int i = 0; i < SEEDED; i++) {
                insert.setString(1, "seeded order " + i);
                insert.addBatch();
            }
            insert.executeBatch();
        }
    }

    private void assertWholeOrderListIsGzipped(int rows) throws Exception {
        DirigibleTestTenant tenant = DirigibleTestTenant.createDefaultTenant();
        String credentials = Base64.getEncoder()
                                   .encodeToString((tenant.getUsername() + ":" + tenant.getPassword()).getBytes(StandardCharsets.UTF_8));
        HttpResponse<byte[]> answer = HttpClient.newHttpClient()
                                                .send(HttpRequest.newBuilder(
                                                        URI.create("http://localhost:" + port + ORDERS + "?$limit=100000"))
                                                                 .header("Authorization", "Basic " + credentials)
                                                                 .header("Accept-Encoding", "gzip")
                                                                 .GET()
                                                                 .build(),
                                                        HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, answer.statusCode());
        assertEquals(Optional.of("gzip"), answer.headers()
                                                .firstValue("Content-Encoding"),
                "a JSON list is gzipped for a client that accepts it");
        byte[] json;
        try (GZIPInputStream unzipped = new GZIPInputStream(new ByteArrayInputStream(answer.body()))) {
            json = unzipped.readAllBytes();
        }
        assertEquals(rows, new ObjectMapper().readTree(json)
                                             .size());
        assertTrue(answer.body().length * 4 < json.length,
                "gzipped " + answer.body().length + " bytes of " + json.length + ": a list is mostly repeated property names");
    }

    private static List<Integer> ids(List<Map<String, Object>> rows) {
        return rows.stream()
                   .map(row -> ((Number) row.get("Id")).intValue())
                   .toList();
    }

    private List<Map<String, Object>> get(String url) {
        AtomicReference<List<Map<String, Object>>> rows = new AtomicReference<>();
        restAssuredExecutor.execute(() -> rows.set(given().when()
                                                          .get(url)
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .jsonPath()
                                                          .getList("$")),
                TIMEOUT_SECONDS);
        return rows.get();
    }

    private List<Map<String, Object>> post(String url, String body) {
        AtomicReference<List<Map<String, Object>>> rows = new AtomicReference<>();
        restAssuredExecutor.execute(() -> rows.set(given().when()
                                                          .contentType(ContentType.JSON)
                                                          .body(body)
                                                          .post(url)
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .jsonPath()
                                                          .getList("$")),
                TIMEOUT_SECONDS);
        return rows.get();
    }

    private int createOrder() {
        return create(ORDERS, "{\"Note\":\"paging\"}");
    }

    private int create(String controller, String body) {
        AtomicReference<Integer> id = new AtomicReference<>();
        restAssuredExecutor.execute(() -> id.set(given().when()
                                                        .contentType(ContentType.JSON)
                                                        .body(body)
                                                        .post(controller)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                TIMEOUT_SECONDS);
        return id.get();
    }

    private int createLine(int order, int quantity) {
        return create(ITEMS, "{\"Order\":" + order + ",\"Quantity\":" + quantity + "}");
    }

    private void generateProject() {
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

    private void publishProject() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
    }

    private void writeIntent() {
        String path = projectPath() + "/app.intent";
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(INTENT.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, INTENT.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String projectPath() {
        return IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    }

    @AfterEach
    void cleanup() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT)
                                                 .then()
                                                 .statusCode(both(greaterThanOrEqualTo(200)).and(lessThan(300))));
        if (repository.hasCollection(projectPath())) {
            repository.removeCollection(projectPath());
        }
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
