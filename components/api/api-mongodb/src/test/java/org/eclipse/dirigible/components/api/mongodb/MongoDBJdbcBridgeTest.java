/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.api.mongodb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSetMetaData;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Optional;
import java.util.Properties;

import org.bson.Document;
import org.eclipse.dirigible.components.database.DatabaseSystem;
import org.eclipse.dirigible.components.database.DirigibleConnection;
import org.eclipse.dirigible.components.database.domain.SchemaMetadata;
import org.eclipse.dirigible.components.database.format.ResultSetJsonWriter;
import org.eclipse.dirigible.mongodb.jdbc.Driver;
import org.eclipse.dirigible.mongodb.jdbc.MongoDBConnection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

/**
 * The MongoDB JDBC bridge against a real MongoDB (dirigible #7791). Nothing exercised
 * {@code database-mongodb-jdbc} before, which is how it could sit on an end-of-life driver
 * unnoticed; this drives it the way a caller does - through {@link Driver}, a {@link Connection}
 * and a {@link Statement} - so what is covered is the part the module owns: the connection-string
 * parsing, the find translation and the ResultSet over BSON.
 *
 * <p>
 * It lives here rather than next to the bridge on purpose: {@code modules/} is on JUnit 4, where
 * the {@code testcontainers} tag the root pom excludes by default is read as a JUnit 4 category and
 * therefore excludes nothing (dirigible #7215), so a container test there would run on every build
 * and demand Docker.
 */
@Tag("testcontainers")
@DisabledOnOs(OS.WINDOWS)
@Testcontainers
class MongoDBJdbcBridgeTest {

    private static final String DB = "testdb";

    private static final String COLLECTION = "people";

    @Container
    static GenericContainer<?> mongo = new GenericContainer<>(DockerImageName.parse("mongo:7.0")).withExposedPorts(27017);

    private static String connectionString() {
        return "mongodb://" + mongo.getHost() + ":" + mongo.getFirstMappedPort();
    }

    /** The bridge strips the "jdbc:" prefix and parses the rest as a connection string. */
    private static String jdbcUrl() {
        return "jdbc:" + connectionString() + "/" + DB;
    }

    @BeforeEach
    void seed() {
        try (MongoClient client = MongoClients.create(connectionString())) {
            client.getDatabase(DB)
                  .getCollection(COLLECTION)
                  .drop();
            client.getDatabase(DB)
                  .getCollection(COLLECTION)
                  .insertMany(List.of(new Document("name", "Ada").append("city", "London"),
                          new Document("name", "Grace").append("city", "New York")));
        }
    }

    @Test
    void the_driver_accepts_a_mongodb_url_and_connects() throws Exception {
        Driver driver = new Driver();
        assertTrue(driver.acceptsURL(jdbcUrl()), "the bridge must claim jdbc:mongodb URLs");
        assertFalse(driver.acceptsURL("jdbc:postgresql://localhost/x"), "and claim nothing else");

        try (Connection connection = driver.connect(jdbcUrl(), new Properties())) {
            assertFalse(connection.isClosed());
            // The database name comes out of the connection string - the part the 3.12
            // MongoClientURI used to do and ConnectionString does now. It is read back through
            // getMongoDatabase() and NOT through getCatalog(), which this bridge has always
            // answered with null (on 3.12 too) - asserting the name there tested the JDBC
            // method rather than the parsing this change is about.
            assertEquals(DB, ((MongoDBConnection) connection).getMongoDatabase()
                                                             .getName());
        }
    }

    @Test
    void a_find_query_returns_the_documents_as_a_result_set() throws Exception {
        try (Connection connection = new Driver().connect(jdbcUrl(), new Properties());
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery("{ \"find\": \"" + COLLECTION + "\" }")) {

            int rows = 0;
            boolean sawAda = false;
            while (resultSet.next()) {
                rows++;
                if ("Ada".equals(resultSet.getString("name"))) {
                    sawAda = true;
                    assertEquals("London", resultSet.getString("city"));
                }
            }
            assertEquals(2, rows, "both seeded documents must come back through the bridge");
            assertTrue(sawAda, "a field of a document must be readable by name");
        }
    }

    @Test
    void a_filtered_find_narrows_the_result_set() throws Exception {
        try (Connection connection = new Driver().connect(jdbcUrl(), new Properties());
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery("{ \"find\": \"" + COLLECTION + "\", \"filter\": { \"name\": \"Grace\" } }")) {

            assertTrue(resultSet.next(), "the filter must match the seeded document");
            assertEquals("New York", resultSet.getString("city"));
            assertFalse(resultSet.next(), "and only that one");
        }
    }

    /**
     * Every column of a find is readable by its 1-based index, over documents with differing key sets
     * (#9428).
     */
    @Test
    void a_find_is_readable_by_index_for_every_column() throws Exception {
        try (MongoClient client = MongoClients.create(connectionString())) {
            client.getDatabase(DB)
                  .getCollection("mixed")
                  .drop();
            client.getDatabase(DB)
                  .getCollection("mixed")
                  .insertMany(List.of(new Document("name", "Ada").append("age", 36)
                                                                 .append("address", new Document("city", "London")),
                          new Document("name", "Grace").append("rank", "Rear Admiral")));
        }
        try (Connection connection = new Driver().connect(jdbcUrl(), new Properties());
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery("{ \"find\": \"mixed\" }")) {
            int rows = 0;
            while (resultSet.next()) {
                rows++;
                ResultSetMetaData metaData = resultSet.getMetaData();
                boolean sawName = false;
                for (int i = 1; i <= metaData.getColumnCount(); i++) {
                    Object value = resultSet.getObject(i);
                    assertEquals(resultSet.getObject(metaData.getColumnName(i)), value, "column " + i + " must be its own value");
                    if ("name".equals(metaData.getColumnName(i))) {
                        sawName = true;
                        assertEquals(value, resultSet.getString(i), "getString(int) must return the value, not the column name");
                    }
                }
                assertTrue(sawName);
            }
            assertEquals(2, rows);
        }
    }

    /**
     * The JSON writer of the SQL endpoint, the real consumer, writes the find rows by index (#9428).
     */
    @Test
    void the_json_writer_writes_a_find_with_differing_key_sets_and_a_nested_document() throws Exception {
        try (MongoClient client = MongoClients.create(connectionString())) {
            client.getDatabase(DB)
                  .getCollection("nested")
                  .drop();
            client.getDatabase(DB)
                  .getCollection("nested")
                  .insertMany(List.of(new Document("name", "Ada").append("address", new Document("city", "London")),
                          new Document("name", "Grace").append("rank", "Rear Admiral")));
        }
        try (Connection connection = new Driver().connect(jdbcUrl(), new Properties());
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery("{ \"find\": \"nested\" }")) {
            ResultSetJsonWriter writer = new ResultSetJsonWriter();
            writer.setStringified(false);
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            writer.write(resultSet, output, Optional.empty());
            String json = output.toString(StandardCharsets.UTF_8);

            assertTrue(json.contains("\"name\":\"Ada\""), json);
            assertTrue(json.contains("London"), json);
            assertTrue(json.contains("\"name\":\"Grace\""), json);
            assertTrue(json.contains("\"rank\":\"Rear Admiral\""), json);
        }
    }

    /**
     * The metadata calls the pool's proxy makes on a browsed source answer a result set, never null
     * (#9428).
     */
    @Test
    void the_database_metadata_never_answers_a_null_result_set() throws Exception {
        try (Connection connection = new Driver().connect(jdbcUrl(), new Properties())) {
            java.sql.DatabaseMetaData metaData = connection.getMetaData();
            assertFalse(metaData.getProcedures(null, null, "%")
                                .next());
            assertFalse(metaData.getFunctions(null, null, "%")
                                .next());
            assertTrue(metaData.getTables(null, null, "%", null)
                               .next());
        }
    }

    /**
     * The schema model the Database explorer builds lists the collections and logs no error (#9428).
     */
    @Test
    void the_explorers_schema_metadata_lists_the_collections_without_an_error() throws Exception {
        Logger schemaLogger = (Logger) org.slf4j.LoggerFactory.getLogger(SchemaMetadata.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        schemaLogger.addAppender(appender);
        try (Connection raw = new Driver().connect(jdbcUrl(), new Properties())) {
            // the platform hands the explorer a DirigibleConnection that knows its database system
            Connection connection = (Connection) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[] {DirigibleConnection.class}, (proxy, method, args) -> {
                        if ("getDatabaseSystem".equals(method.getName())) {
                            return DatabaseSystem.MONGODB;
                        }
                        if ("isOfType".equals(method.getName())) {
                            return args[0] == DatabaseSystem.MONGODB;
                        }
                        try {
                            return method.invoke(raw, args);
                        } catch (java.lang.reflect.InvocationTargetException e) {
                            throw e.getCause();
                        }
                    });
            SchemaMetadata schema = new SchemaMetadata(DB, connection, null, name -> true);

            assertTrue(schema.getTables()
                             .stream()
                             .anyMatch(table -> COLLECTION.equals(table.getName())),
                    "the collections must be listed");
            assertTrue(schema.getProcedures()
                             .isEmpty());
            assertTrue(schema.getFunctions()
                             .isEmpty());
            assertTrue(schema.getSequences()
                             .isEmpty());
            assertTrue(appender.list.stream()
                                    .noneMatch(event -> event.getLevel()
                                                             .isGreaterOrEqual(Level.WARN)),
                    "building the model must log no warning or error: " + appender.list);
        } finally {
            schemaLogger.detachAppender(appender);
        }
    }

    /** Closing a statement hands the connection back untouched: it stays open and valid (#9405). */
    @Test
    void closing_a_statement_leaves_the_connection_open_and_valid() throws Exception {
        try (Connection connection = new Driver().connect(jdbcUrl(), new Properties())) {
            Statement statement = connection.createStatement();
            statement.executeQuery("{ \"find\": \"" + COLLECTION + "\" }")
                     .close();
            statement.close();

            assertFalse(connection.isClosed(), "closing a statement must not close its connection");
            assertTrue(connection.isValid(1), "the connection must still answer the pool's validation");
            try (Statement next = connection.createStatement();
                    ResultSet resultSet = next.executeQuery("{ \"find\": \"" + COLLECTION + "\" }")) {
                assertTrue(resultSet.next(), "and it must still run queries");
            }
        }
    }

    /** A closed connection answers false to isValid rather than throwing (#9405). */
    @Test
    void a_closed_connection_is_not_valid() throws Exception {
        Connection connection = new Driver().connect(jdbcUrl(), new Properties());
        connection.close();

        assertFalse(connection.isValid(1));
    }

    /**
     * Through a real Hikari pool, a sequence of queries reuses one physical connection that stays valid
     * (#9405).
     */
    @Test
    void a_pool_reuses_its_connection_across_queries() throws Exception {
        HikariConfig config = new HikariConfig();
        config.setDriverClassName(Driver.class.getName());
        config.setJdbcUrl(jdbcUrl());
        config.setMaximumPoolSize(1);
        config.setMinimumIdle(1);
        try (HikariDataSource pool = new HikariDataSource(config)) {
            MongoDBConnection first;
            try (Connection connection = pool.getConnection(); Statement statement = connection.createStatement()) {
                first = connection.unwrap(MongoDBConnection.class);
                statement.executeQuery("{ \"find\": \"" + COLLECTION + "\" }");
            }
            // Hikari validates an idle connection only after its alive-bypass window (500 ms)
            Thread.sleep(700);
            for (int i = 0; i < 3; i++) {
                try (Connection connection = pool.getConnection(); Statement statement = connection.createStatement()) {
                    assertSame(first, connection.unwrap(MongoDBConnection.class), "the pool must reuse its connection, not replace it");
                    assertTrue(statement.executeQuery("{ \"find\": \"" + COLLECTION + "\" }")
                                        .next());
                }
                Thread.sleep(700);
            }
            assertFalse(first.isClosed());
        }
    }

    /**
     * Closing a statement mid-iteration frees its server cursor (1500 documents: more than the 1000 the
     * result set reads ahead, so the cursor is still open), which the shared client no longer does by
     * closing (#9405).
     */
    @Test
    void closing_a_statement_mid_iteration_closes_its_server_cursor() throws Exception {
        try (MongoClient client = MongoClients.create(connectionString())) {
            List<Document> many = new java.util.ArrayList<>();
            for (int i = 0; i < 1500; i++) {
                many.add(new Document("n", i));
            }
            client.getDatabase(DB)
                  .getCollection("many")
                  .drop();
            client.getDatabase(DB)
                  .getCollection("many")
                  .insertMany(many);

            long before = openCursors(client);
            try (Connection connection = new Driver().connect(jdbcUrl(), new Properties())) {
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery("{ \"find\": \"many\", \"batchSize\": 100 }");
                assertTrue(resultSet.next());
                assertEquals(before + 1, openCursors(client), "the find leaves a cursor open on the server");

                statement.close();

                long deadline = System.currentTimeMillis() + 5000;
                while (openCursors(client) > before && System.currentTimeMillis() < deadline) {
                    Thread.sleep(100);
                }
                assertEquals(before, openCursors(client), "closing the statement must close the cursor");
                assertFalse(connection.isClosed());
            }
        }
    }

    /**
     * A validation with the server unreachable honours its timeout instead of waiting for server
     * selection (#9405).
     */
    @Test
    void validation_of_an_unreachable_server_is_bounded_by_its_timeout() throws Exception {
        java.sql.Connection connection;
        try (Connection live = new Driver().connect(jdbcUrl(), new Properties())) {
            assertTrue(live.isValid(1));
            org.junit.jupiter.api.Assertions.assertThrows(java.sql.SQLException.class, () -> live.isValid(-1));
        }
        // a reserved port nothing listens on; the connection string's own selection timeout is the 30 s
        // default
        connection = new Driver().connect("jdbc:mongodb://127.0.0.1:1/" + DB, new Properties());
        long start = System.nanoTime();
        assertFalse(connection.isValid(1));
        assertTrue((System.nanoTime() - start) < java.util.concurrent.TimeUnit.SECONDS.toNanos(5),
                "the ping must stop after about the 1 s asked");
        connection.close();
    }

    private static long openCursors(MongoClient client) {
        Document status = client.getDatabase("admin")
                                .runCommand(new Document("serverStatus", 1));
        Document cursor = status.get("metrics", Document.class)
                                .get("cursor", Document.class);
        return ((Number) cursor.get("open", Document.class)
                               .get("total")).longValue();
    }

    /**
     * Through the JSON writer every row has the same keys and each value sits under its own key
     * (#9432).
     */
    @Test
    void the_json_writer_gives_every_row_the_same_keys_over_documents_with_different_key_sets() throws Exception {
        try (MongoClient client = MongoClients.create(connectionString())) {
            client.getDatabase(DB)
                  .getCollection("books")
                  .drop();
            client.getDatabase(DB)
                  .getCollection("books")
                  .insertMany(List.of(new Document("title", "A").append("price", 10), new Document("title", "B").append("author", "Ann")
                                                                                                                .append("meta",
                                                                                                                        new Document(
                                                                                                                                "pages",
                                                                                                                                7)),
                          new Document("isbn", "123")));
        }
        try (Connection connection = new Driver().connect(jdbcUrl(), new Properties());
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery("{ \"find\": \"books\", \"projection\": { \"_id\": 0 } }")) {
            ResultSetJsonWriter writer = new ResultSetJsonWriter();
            writer.setStringified(false);
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            writer.write(resultSet, output, Optional.empty());
            tools.jackson.databind.JsonNode rows =
                    new tools.jackson.databind.ObjectMapper().readTree(output.toString(StandardCharsets.UTF_8));

            assertEquals(3, rows.size());
            java.util.List<String> columns = rows.get(0)
                                                 .propertyNames()
                                                 .stream()
                                                 .toList();
            assertEquals(List.of("author", "isbn", "meta", "price", "title"), columns);
            for (tools.jackson.databind.JsonNode row : rows) {
                assertEquals(columns, row.propertyNames()
                                         .stream()
                                         .toList(),
                        "every row must carry the same keys in the same order");
            }
            assertEquals("A", rows.get(0)
                                  .get("title")
                                  .asString());
            assertEquals(10, rows.get(0)
                                 .get("price")
                                 .asInt());
            assertEquals("B", rows.get(1)
                                  .get("title")
                                  .asString());
            assertEquals("Ann", rows.get(1)
                                    .get("author")
                                    .asString());
            assertTrue(rows.get(1)
                           .get("meta")
                           .asString()
                           .contains("pages"));
            assertEquals("123", rows.get(2)
                                    .get("isbn")
                                    .asString());
            assertTrue(rows.get(2)
                           .get("title")
                           .isNull());
        }
    }

    /** A count still answers its single value (#9432). */
    @Test
    void a_count_still_answers_the_number_of_documents() throws Exception {
        try (Connection connection = new Driver().connect(jdbcUrl(), new Properties());
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery("{ \"count\": \"" + COLLECTION + "\" }")) {
            assertTrue(resultSet.next());
            assertEquals("2", resultSet.getString(1));
        }
    }

    /**
     * One document carrying every richer type, through the real JSON writer: each reads as its value
     * (#9437).
     */
    @Test
    void the_json_writer_renders_the_richer_bson_types_as_their_values() throws Exception {
        try (MongoClient client = MongoClients.create(connectionString())) {
            client.getDatabase(DB)
                  .getCollection("rich")
                  .drop();
            client.getDatabase(DB)
                  .getCollection("rich")
                  .insertOne(new Document("dec", new org.bson.types.Decimal128(
                          new java.math.BigDecimal("12345678901234567890.123456789"))).append("big", 9007199254740993L)
                                                                                      .append("nested",
                                                                                              new Document("publisher", "X").append("year",
                                                                                                      1999))
                                                                                      .append("tags", List.of("a", "b"))
                                                                                      .append("when", new java.util.Date(1588723200000L))
                                                                                      .append("name", "plain")
                                                                                      .append("count", 3)
                                                                                      .append("ratio", 1.5)
                                                                                      .append("ok", true));
        }
        try (Connection connection = new Driver().connect(jdbcUrl(), new Properties());
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery("{ \"find\": \"rich\", \"projection\": { \"_id\": 0 } }")) {
            ResultSetJsonWriter writer = new ResultSetJsonWriter();
            writer.setStringified(false);
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            writer.write(resultSet, output, Optional.empty());
            String json = output.toString(StandardCharsets.UTF_8);
            tools.jackson.databind.JsonNode row = new tools.jackson.databind.ObjectMapper().readTree(json)
                                                                                           .get(0);

            assertTrue(json.contains("\"dec\":12345678901234567890.123456789"), "the decimal is a number with its exact text: " + json);
            assertTrue(json.contains("\"big\":9007199254740993"), "the server's JSON carries the exact digits: " + json);
            assertEquals("{\"publisher\":\"X\",\"year\":1999}", row.get("nested")
                                                                   .asString());
            assertEquals("[\"a\",\"b\"]", row.get("tags")
                                             .asString());
            assertTrue(row.get("when")
                          .asString()
                          .startsWith("2020-05-0"),
                    json);
            assertEquals("plain", row.get("name")
                                     .asString());
            assertEquals(3, row.get("count")
                               .asInt());
            assertEquals(1.5, row.get("ratio")
                                 .asDouble());
            assertTrue(row.get("ok")
                          .asBoolean());
        }
    }
}
