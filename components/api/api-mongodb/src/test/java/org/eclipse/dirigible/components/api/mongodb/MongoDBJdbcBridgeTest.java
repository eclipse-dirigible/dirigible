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
}
