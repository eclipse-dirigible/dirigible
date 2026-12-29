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

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.dirigible.components.base.artefact.ArtefactLifecycle;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.data.structures.domain.Schema;
import org.eclipse.dirigible.components.data.structures.service.SchemaService;
import org.eclipse.dirigible.components.initializers.definition.Definition;
import org.eclipse.dirigible.components.initializers.definition.DefinitionService;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * A {@code .schema} column declared {@code CLOB} that an entity mapping cut to {@code VARCHAR(255)}
 * before #9886 is widened back by the first pass after the upgrade (#9910) even where something
 * refuses it on that pass (#9981): a view of the same schema reading the column, which PostgreSQL
 * refuses to change the type under, is dropped and created again around the widening; a refusal the
 * pass cannot remove - a view the schema does not declare, an index H2 holds no large text in - is
 * attempted again on a later pass, with no change to the file, the schema's own view dropped and
 * created again around it there too. A refused widening never fails the schema.
 * <p>
 * The cut column is made with an ALTER, and the upgrade is simulated by giving the schema's
 * definition the checksum a release before #9910 stored.
 */
class SchemaLargeTextWideningIT extends IntegrationTest {

    /** The cut that every entity registration made of a {@code CLOB} property before #9886. */
    private static final int CUT = 255;

    /** A value the cut column cannot hold - an apostrophe and a comma in it on purpose. */
    private static final String LONGER = "o'brien, " + "x".repeat(4000);

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private DataSourcesManager dataSourcesManager;

    @Autowired
    private SchemaService schemaService;

    @Autowired
    private DefinitionService definitionService;

    @Test
    void aColumnAViewOfTheSchemaReadsIsWidenedAndTheViewStays() throws Exception {
        String location = "/large-text-widening-it-view/notes.schema";
        String schema = schema("LTWVIEW_NOTE", "LTWVIEW_NOTE_TRACE");
        publish(location, schema);
        execute("DROP VIEW \"LTWVIEW_NOTE_TRACE\"");
        cut("LTWVIEW_NOTE");
        execute("INSERT INTO \"LTWVIEW_NOTE\" (\"NOTE_ID\", \"NOTE_TRACE\") VALUES (1, 'kept, o''brien')");
        execute("CREATE VIEW \"LTWVIEW_NOTE_TRACE\" AS SELECT \"NOTE_ID\", \"NOTE_TRACE\" FROM \"LTWVIEW_NOTE\"");

        upgrade(location, schema);

        assertSettled(location);
        assertThat(columnSize("LTWVIEW_NOTE")).as("the column the view reads is widened")
                                              .isGreaterThan(CUT);
        execute("INSERT INTO \"LTWVIEW_NOTE\" (\"NOTE_ID\", \"NOTE_TRACE\") VALUES (2, '" + LONGER.replace("'", "''") + "')");
        assertThat(traces("LTWVIEW_NOTE_TRACE")).as("the view is there again, and reads the kept and the longer value")
                                                .containsExactly("kept, o'brien", LONGER);
    }

    @Test
    void aWideningRefusedOnThePassAfterTheUpgradeIsAttemptedAgainOnALaterPass() throws Exception {
        String location = "/large-text-widening-it-retry/notes.schema";
        String schema = schema("LTWRETRY_NOTE", "LTWRETRY_NOTE_TRACE");
        publish(location, schema);
        execute("DROP VIEW \"LTWRETRY_NOTE_TRACE\"");
        cut("LTWRETRY_NOTE");
        execute("CREATE VIEW \"LTWRETRY_NOTE_TRACE\" AS SELECT \"NOTE_ID\", \"NOTE_TRACE\" FROM \"LTWRETRY_NOTE\"");
        execute("INSERT INTO \"LTWRETRY_NOTE\" (\"NOTE_ID\", \"NOTE_TRACE\") VALUES (1, 'kept, o''brien')");
        // what the schema cannot remove: H2 holds no large text in an index, and PostgreSQL changes no
        // type under a view - this one is declared by no schema
        execute("CREATE INDEX \"LTWRETRY_BY_TRACE\" ON \"LTWRETRY_NOTE\" (\"NOTE_TRACE\")");
        execute("CREATE VIEW \"LTWRETRY_BY_HAND\" AS SELECT \"NOTE_TRACE\" FROM \"LTWRETRY_NOTE\"");

        upgrade(location, schema);

        assertSettled(location);
        assertThat(columnSize("LTWRETRY_NOTE")).as("the widening is refused on the pass after the upgrade")
                                               .isEqualTo(CUT);

        execute("DROP VIEW \"LTWRETRY_BY_HAND\"");
        execute("DROP INDEX \"LTWRETRY_BY_TRACE\"");
        // a later pass that runs the START of every artefact: any other publish (or the first pass
        // after a restart), as for the retried constraints (#8317)
        publish("/large-text-widening-it-other/other.schema", schema("LTWRETRY_OTHER", null));

        assertSettled(location);
        assertThat(columnSize("LTWRETRY_NOTE")).as("a later pass widens it, with no change to the file")
                                               .isGreaterThan(CUT);
        execute("INSERT INTO \"LTWRETRY_NOTE\" (\"NOTE_ID\", \"NOTE_TRACE\") VALUES (2, '" + LONGER.replace("'", "''") + "')");
        assertThat(traces("LTWRETRY_NOTE_TRACE")).as("the schema's view is there again, and reads the kept and the longer value")
                                                 .containsExactly("kept, o'brien", LONGER);
    }

    /**
     * A schema of one table with a large-text column, and optionally a view reading it.
     *
     * @param table the table
     * @param view the view, {@code null} for none
     */
    private static String schema(String table, String view) {
        String viewStructure = view == null ? ""
                : ", {\"name\": \"" + view
                        + "\", \"type\": \"VIEW\", \"columns\": [{\"query\": \"SELECT \\\"NOTE_ID\\\", \\\"NOTE_TRACE\\\"" + " FROM \\\""
                        + table + "\\\"\"}]}";
        return "{\"schema\": {\"structures\": [{\"name\": \"" + table + "\", \"type\": \"TABLE\", \"columns\": ["
                + "{\"name\": \"NOTE_ID\", \"type\": \"INTEGER\", \"primaryKey\": true, \"nullable\": false},"
                + " {\"name\": \"NOTE_TRACE\", \"type\": \"CLOB\", \"nullable\": true}]}" + viewStructure + "]},"
                + " \"datasource\": \"DefaultDB\"}";
    }

    private void publish(String location, String content) {
        repository.createResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + location, content.getBytes(StandardCharsets.UTF_8), false,
                "text/plain", true);
        synchronizationProcessor.forceProcessSynchronizers();
    }

    /** The cut of an installation from before #9886. */
    private void cut(String table) throws Exception {
        execute("ALTER TABLE \"" + table + "\" ALTER COLUMN \"NOTE_TRACE\" SET DATA TYPE VARCHAR(" + CUT + ")");
        assertThat(columnSize(table)).as("the column is cut")
                                     .isEqualTo(CUT);
    }

    /**
     * The first pass after the upgrade: the schema's definition carries the checksum of the file's
     * bytes, as a release before #9910 stored it for a schema without a foreign key.
     */
    private void upgrade(String location, String schema) {
        Definition definition = definitionService.findByLocation(location);
        definition.updateChecksum(schema.getBytes(StandardCharsets.UTF_8));
        definitionService.save(definition);
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private void assertSettled(String location) {
        List<Schema> schemas = schemaService.findByLocation(location);
        assertThat(schemas).as("the schema artefact of %s", location)
                           .hasSize(1);
        assertThat(schemas.get(0)
                          .getLifecycle()).as("%s settles: %s", location, schemas.get(0)
                                                                                 .getError())
                                          .isIn(ArtefactLifecycle.CREATED, ArtefactLifecycle.UPDATED);
    }

    private int columnSize(String table) throws Exception {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                ResultSet rs = connection.getMetaData()
                                         .getColumns(null, connection.getSchema(), table, "NOTE_TRACE")) {
            assertThat(rs.next()).as("the column NOTE_TRACE of %s", table)
                                 .isTrue();
            return rs.getInt("COLUMN_SIZE");
        }
    }

    private List<String> traces(String view) throws Exception {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                PreparedStatement statement =
                        connection.prepareStatement("SELECT \"NOTE_TRACE\" FROM \"" + view + "\" ORDER BY \"NOTE_ID\"");
                ResultSet rs = statement.executeQuery()) {
            List<String> traces = new ArrayList<>();
            while (rs.next()) {
                traces.add(rs.getString(1));
            }
            return traces;
        }
    }

    private void execute(String sql) throws Exception {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

}
