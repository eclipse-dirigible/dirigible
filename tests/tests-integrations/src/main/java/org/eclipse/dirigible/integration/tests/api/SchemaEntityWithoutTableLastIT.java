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
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

import org.eclipse.dirigible.components.base.artefact.ArtefactLifecycle;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.data.structures.domain.Schema;
import org.eclipse.dirigible.components.data.structures.service.SchemaService;
import org.eclipse.dirigible.components.ide.template.service.model.GeneratedFile;
import org.eclipse.dirigible.components.ide.template.service.model.ModelGenerationService;
import org.eclipse.dirigible.components.workspace.domain.Project;
import org.eclipse.dirigible.components.workspace.domain.Workspace;
import org.eclipse.dirigible.components.ide.workspace.service.WorkspaceService;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * A model whose last entity has no table of its own - a report, a filter, a projection - generates
 * a schema that creates every table, with and without a relation (#10009). It used to close the
 * last table with a dangling comma when no foreign key followed, which failed the whole
 * {@code .schema}: no table of the project was created, and every seed of it failed with "Table
 * metadata was not found".
 */
class SchemaEntityWithoutTableLastIT extends IntegrationTest {

    private static final String WORKSPACE = "schema-entity-without-table-last-it";
    private static final String MODEL = "shop.model";
    private static final String TEMPLATE = "template-application-schema/template/template.js";

    @Autowired
    private WorkspaceService workspaceService;

    @Autowired
    private ModelGenerationService modelGenerationService;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private SchemaService schemaService;

    @Autowired
    private DataSourcesManager dataSourcesManager;

    private final List<String> published = new ArrayList<>();
    private final List<String> tables = new ArrayList<>();

    @ParameterizedTest
    @CsvSource({"REPORT, false", "FILTER, false", "PROJECTION, false", "REPORT, true", "FILTER, true", "PROJECTION, true"})
    void everyTableIsCreatedWhenTheLastEntityHasNoTable(String type, boolean related) throws Exception {
        String prefix = "SEP_" + type + (related ? "_REL" : "") + "_";
        String project = (prefix.toLowerCase(Locale.ROOT) + "it").replace('_', '-');
        seed(project, model(prefix, type, related));

        String schema = renderedSchema(project);
        String location = "/" + project + "/" + project + ".schema";
        repository.createResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + location, schema.getBytes(StandardCharsets.UTF_8), false,
                "text/plain", true);
        published.add(location);
        tables.add(prefix + "ITEM");
        tables.add(prefix + "CATEGORY");
        synchronizationProcessor.forceProcessSynchronizers();

        List<Schema> schemas = schemaService.findByLocation(location);
        assertThat(schemas).as("the published schema")
                           .hasSize(1);
        assertThat(schemas.get(0)
                          .getLifecycle()).as("the schema settles: %s\n%s", schemas.get(0)
                                                                                   .getError(),
                                  schema)
                                          .isIn(ArtefactLifecycle.CREATED, ArtefactLifecycle.UPDATED);
        assertThat(count(prefix + "ITEM")).as("the Item table is created and read")
                                          .isZero();
        assertThat(count(prefix + "CATEGORY")).as("the Category table is created and read")
                                              .isZero();
        if (related) {
            // the relation is no database constraint; its foreign key structure indexes the column (#9488)
            assertThat(indexedColumns(prefix + "ITEM")).as("the Item's relation to its Category is indexed")
                                                       .contains("CATEGORY_ID");
        }
    }

    /**
     * A Category, an Item - related to its Category when asked - and, listed last, an entity of the
     * given type, which has no table: an awkward last entry, a name with an underscore and an
     * apostrophe in its label.
     */
    private static String model(String prefix, String type, boolean related) {
        String relation = related ? """
                ,
                {
                    "name": "Category",
                    "dataName": "CATEGORY_ID",
                    "dataType": "INTEGER",
                    "dataNullable": "true",
                    "relationshipName": "%sITEM_CATEGORY",
                    "relationshipEntityName": "Category",
                    "relationshipEntityPerspectiveName": "Shop",
                    "widgetType": "DROPDOWN",
                    "widgetDropDownKey": "Id",
                    "widgetDropDownValue": "Name"
                }""".formatted(prefix) : "";
        return """
                {
                    "model": {
                        "entities": [
                            %s,
                            {
                                "name": "Item",
                                "dataName": "%sITEM",
                                "type": "PRIMARY",
                                "layoutType": "MANAGE",
                                "perspectiveName": "Shop",
                                "properties": [
                                    { "name": "Id", "dataName": "ITEM_ID", "dataType": "INTEGER", "dataPrimaryKey": "true",
                                      "dataAutoIncrement": "true" },
                                    { "name": "Name", "dataName": "ITEM_NAME", "dataType": "VARCHAR", "dataLength": "100" }%s
                                ]
                            },
                            {
                                "name": "Last_%s",
                                "entityLabel": "Last %s's view",
                                "dataName": "%sLAST",
                                "type": "%s",
                                "perspectiveName": "Shop",
                                "properties": [
                                    { "name": "Name", "dataName": "LAST_NAME", "dataType": "VARCHAR", "dataLength": "100",
                                      "dataPrimaryKey": "true" }
                                ]
                            }
                        ],
                        "perspectives": [ { "name": "Shop", "label": "Shop" } ],
                        "navigations": []
                    }
                }
                """.formatted(category(prefix), prefix, relation, type, type, prefix, type);
    }

    private static String category(String prefix) {
        return """
                {
                    "name": "Category",
                    "dataName": "%sCATEGORY",
                    "type": "PRIMARY",
                    "layoutType": "MANAGE",
                    "perspectiveName": "Shop",
                    "properties": [
                        { "name": "Id", "dataName": "CATEGORY_ID", "dataType": "INTEGER", "dataPrimaryKey": "true",
                          "dataAutoIncrement": "true" },
                        { "name": "Name", "dataName": "CATEGORY_NAME", "dataType": "VARCHAR", "dataLength": "100" }
                    ]
                }""".formatted(prefix);
    }

    private void seed(String project, String content) {
        Workspace workspace = workspaceService.existsWorkspace(WORKSPACE) ? workspaceService.getWorkspace(WORKSPACE)
                : workspaceService.createWorkspace(WORKSPACE);
        Project projectObject = workspace.getProject(project);
        if (projectObject == null || !projectObject.exists()) {
            projectObject = workspace.createProject(project);
        }
        projectObject.createFile(MODEL, content.getBytes(StandardCharsets.UTF_8));
    }

    /** The {@code .schema} the schema template renders for the project's model, as Generate would. */
    private String renderedSchema(String project) throws Exception {
        for (GeneratedFile file : modelGenerationService.render(WORKSPACE, project, MODEL, TEMPLATE, new LinkedHashMap<>())) {
            if (file.path()
                    .endsWith(".schema")) {
                return file.content();
            }
        }
        throw new AssertionError("the schema template rendered no .schema for " + project);
    }

    /** The columns a table's indexes cover, as the database reports them. */
    private List<String> indexedColumns(String table) throws Exception {
        List<String> columns = new ArrayList<>();
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                ResultSet indexes = connection.getMetaData()
                                              .getIndexInfo(null, connection.getSchema(), table, false, false)) {
            while (indexes.next()) {
                String column = indexes.getString("COLUMN_NAME");
                if (column != null) {
                    columns.add(column.toUpperCase(Locale.ROOT));
                }
            }
        }
        return columns;
    }

    private long count(String table) throws Exception {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM \"" + table + "\"")) {
            assertThat(rows.next()).isTrue();
            return rows.getLong(1);
        }
    }

    @AfterEach
    void cleanup() throws Exception {
        for (String location : published) {
            repository.removeResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + location);
        }
        synchronizationProcessor.forceProcessSynchronizers();
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                Statement statement = connection.createStatement()) {
            // the Item first: it may hold the foreign key to the Category
            for (String table : tables) {
                statement.execute("DROP TABLE IF EXISTS \"" + table + "\"");
            }
        }
        if (workspaceService.existsWorkspace(WORKSPACE)) {
            workspaceService.deleteWorkspace(WORKSPACE);
        }
    }
}
