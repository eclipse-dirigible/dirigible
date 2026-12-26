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

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.components.base.artefact.ArtefactLifecycle;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.data.structures.domain.View;
import org.eclipse.dirigible.components.data.structures.service.SchemaService;
import org.eclipse.dirigible.components.data.structures.service.ViewService;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

/**
 * What the database holds for a {@code .view} file through its life: what the database refuses is
 * recorded FAILED with its reason and heals (dirigible #9840), and a view leaves with its file
 * (dirigible #9845) - only the view, only when no other file declares it, and never a reader of it.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ViewLifecycleIT extends IntegrationTest {

    private static final String PROJECT = "view-lifecycle-it";

    @Autowired
    private IRepository repository;
    @Autowired
    private SynchronizationProcessor synchronizationProcessor;
    @Autowired
    private ViewService viewService;
    @Autowired
    private SchemaService schemaService;
    @Autowired
    private DataSourcesManager dataSourcesManager;

    @BeforeEach
    void retrySoon() {
        Configuration.set("DIRIGIBLE_SYNCHRONIZER_CROSS_RETRY_COUNT", "1");
        Configuration.set("DIRIGIBLE_SYNCHRONIZER_CROSS_RETRY_INTERVAL_MILLIS", "100");
        Configuration.set("DIRIGIBLE_SYNCHRONIZER_FAILED_RETRY_INTERVAL_SECONDS", "1");
    }

    @Test
    void aRefusedChangeIsRecordedFailedAndHealsOnAnIdleInstance() throws SQLException {
        table("VL_CITY");
        publish("cities.view", view("VL_CITIES", "SELECT \"ID\", \"SIZE\" FROM \"VL_CITY\""));
        execute("CREATE VIEW \"VL_READER\" AS SELECT \"SIZE\" FROM \"VL_CITIES\"");

        publish("cities.view", view("VL_CITIES", "SELECT \"ID\" FROM \"VL_CITY\""));

        assertThat(artefact("cities.view").getLifecycle()).isEqualTo(ArtefactLifecycle.FAILED);
        assertThat(artefact("cities.view").getError()).contains("VL_CITIES", "VL_READER");
        assertThat(sum("SIZE", "VL_READER")).as("the reader is not dropped with the view")
                                            .isEqualTo(30);

        execute("DROP VIEW \"VL_READER\"");

        await().atMost(Duration.ofSeconds(60))
               .untilAsserted(
                       () -> assertThat(artefact("cities.view").getLifecycle()).isIn(ArtefactLifecycle.CREATED, ArtefactLifecycle.UPDATED));
        assertThat(artefact("cities.view").getError()).isNullOrEmpty();
        assertThat(columns("VL_CITIES")).isEqualTo(1);
    }

    @Test
    void aRefusedDropIsRecordedFailedAndHealsOnAnIdleInstance() throws SQLException {
        table("VL_TOWN");
        publish("towns.view", view("VL_TOWNS", "SELECT \"SIZE\" FROM \"VL_TOWN\""));
        execute("CREATE VIEW \"VL_TOWNS_READER\" AS SELECT \"SIZE\" FROM \"VL_TOWNS\"");

        remove("towns.view");

        assertThat(artefact("towns.view").getLifecycle()).isEqualTo(ArtefactLifecycle.FAILED);
        assertThat(artefact("towns.view").getError()).contains("VL_TOWNS", "VL_TOWNS_READER");
        assertThat(sum("SIZE", "VL_TOWNS_READER")).isEqualTo(30);

        execute("DROP VIEW \"VL_TOWNS_READER\"");

        await().atMost(Duration.ofSeconds(60))
               .untilAsserted(() -> assertThat(artefacts("towns.view")).isEmpty());
        assertThat(columns("VL_TOWNS")).isZero();
        assertThat(sum("SIZE", "VL_TOWN")).isEqualTo(30);
    }

    @Test
    void viewsReadingEachOtherLeaveTogetherAndReturn() throws SQLException {
        table("VL_LAKE");
        String base = view("VL_LAKES", "SELECT \"SIZE\" FROM \"VL_LAKE\"");
        String reader = view("VL_LAKES_READER", "SELECT \"SIZE\" FROM \"VL_LAKES\"");
        write("lakes.view", base);
        publish("lakes-reader.view", reader);
        assertThat(sum("SIZE", "VL_LAKES_READER")).isEqualTo(30);

        repository.removeResource(path("lakes.view"));
        remove("lakes-reader.view");
        assertThat(columns("VL_LAKES")).isZero();
        assertThat(columns("VL_LAKES_READER")).isZero();
        assertThat(artefacts("lakes.view")).isEmpty();

        write("lakes.view", base);
        publish("lakes-reader.view", reader);
        assertThat(sum("SIZE", "VL_LAKES_READER")).isEqualTo(30);
    }

    @Test
    void aRenamedFileKeepsItsView() throws SQLException {
        table("VL_HILL");
        String hills = view("VL_HILLS", "SELECT \"SIZE\" FROM \"VL_HILL\"");
        publish("hills.view", hills);

        repository.removeResource(path("hills.view"));
        publish("uplands.view", hills);

        assertThat(artefacts("hills.view")).isEmpty();
        assertThat(sum("SIZE", "VL_HILLS")).isEqualTo(30);
    }

    @Test
    void aViewWhoseNameChangesLeavesNoneOfTheOldName() throws SQLException {
        table("VL_PIER");
        publish("piers.view", view("VL_PIERS", "SELECT \"SIZE\" FROM \"VL_PIER\""));
        execute("CREATE VIEW \"VL_PIERS_READER\" AS SELECT \"SIZE\" FROM \"VL_PIERS\"");

        publish("piers.view", view("VL_QUAYS", "SELECT \"SIZE\" FROM \"VL_PIER\""));

        assertThat(sum("SIZE", "VL_QUAYS")).isEqualTo(30);
        assertThat(artefacts("piers.view")).filteredOn(view -> "VL_PIERS".equals(view.getName()))
                                           .singleElement()
                                           .satisfies(view -> {
                                               assertThat(view.getLifecycle()).isEqualTo(ArtefactLifecycle.FAILED);
                                               assertThat(view.getError()).contains("VL_PIERS_READER");
                                           });

        execute("DROP VIEW \"VL_PIERS_READER\"");

        await().atMost(Duration.ofSeconds(60))
               .untilAsserted(() -> assertThat(artefact("piers.view").getName()).isEqualTo("VL_QUAYS"));
        assertThat(columns("VL_PIERS")).isZero();
        assertThat(sum("SIZE", "VL_QUAYS")).isEqualTo(30);
    }

    @Test
    void aTableOfTheSameNameIsNeverTouched() throws SQLException {
        table("VL_ROAD");
        publish("road.view", view("VL_ROAD", "SELECT 1 as \"X\""));
        assertThat(artefact("road.view").getLifecycle()).isEqualTo(ArtefactLifecycle.FAILED);

        remove("road.view");

        assertThat(artefacts("road.view")).isEmpty();
        assertThat(sum("SIZE", "VL_ROAD")).isEqualTo(30);
    }

    @Test
    void aSchemaWithARefusedViewHealsOnALaterPublishAndForgetsAViewItNoLongerDeclares() throws SQLException {
        table("VL_PARK");
        String parks = "{\"name\": \"VL_PARKS\", \"type\": \"VIEW\", \"columns\": [{\"query\": \"SELECT * FROM \\\"VL_PARK\\\"\"}]}";
        String broken = "{\"name\": \"VL_BROKEN\", \"type\": \"VIEW\", \"columns\": [{\"query\": \"SELECT * FROM \\\"VL_LATE\\\"\"}]}";

        publish("parks.schema", schema(parks + "," + broken));
        assertThat(schemaService.findByLocation("/" + PROJECT + "/parks.schema")).singleElement()
                                                                                 .satisfies(schema -> {
                                                                                     assertThat(schema.getLifecycle()).isEqualTo(
                                                                                             ArtefactLifecycle.FAILED);
                                                                                     assertThat(schema.getError()).contains("VL_BROKEN");
                                                                                 });
        assertThat(sum("SIZE", "VL_PARKS")).isEqualTo(30);

        table("VL_LATE");
        publish("late.view", view("VL_LATER", "SELECT \"SIZE\" FROM \"VL_LATE\""));
        assertThat(sum("SIZE", "VL_BROKEN")).isEqualTo(30);

        publish("parks.schema", schema(parks));
        assertThat(schemaService.findByLocation("/" + PROJECT + "/parks.schema")).singleElement()
                                                                                 .satisfies(schema -> assertThat(schema.getViews()).hasSize(
                                                                                         1));
        assertThat(viewService.getAll()).noneMatch(view -> "VL_BROKEN".equals(view.getName()));
    }

    private static String schema(String structures) {
        return "{\"schema\": {\"structures\": [" + structures + "]}}";
    }

    private static String view(String name, String query) {
        return "{\"name\": \"" + name + "\", \"type\": \"VIEW\", \"query\": \"" + query.replace("\"", "\\\"") + "\"}";
    }

    private void table(String name) throws SQLException {
        execute("CREATE TABLE \"" + name + "\" (\"ID\" INTEGER, \"SIZE\" INTEGER)");
        execute("INSERT INTO \"" + name + "\" VALUES (1, 10), (2, 20)");
    }

    private void publish(String file, String content) {
        write(file, content);
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private void remove(String file) {
        repository.removeResource(path(file));
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private void write(String file, String content) {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        IResource existing = repository.getResource(path(file));
        if (existing.exists()) {
            existing.setContent(bytes);
        } else {
            repository.createResource(path(file), bytes);
        }
    }

    private static String path(String file) {
        return IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + PROJECT + "/" + file;
    }

    private View artefact(String file) {
        List<View> found = artefacts(file);
        assertThat(found).hasSize(1);
        return found.get(0);
    }

    private List<View> artefacts(String file) {
        return viewService.findByLocation("/" + PROJECT + "/" + file);
    }

    private int columns(String name) throws SQLException {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                ResultSet columns = connection.getMetaData()
                                              .getColumns(null, connection.getSchema(), name, null)) {
            int count = 0;
            while (columns.next()) {
                count++;
            }
            return count;
        }
    }

    private int sum(String column, String from) throws SQLException {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("SELECT SUM(\"" + column + "\") FROM \"" + from + "\"")) {
            rows.next();
            return rows.getInt(1);
        }
    }

    private void execute(String sql) throws SQLException {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
