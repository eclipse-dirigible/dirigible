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

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.eclipse.dirigible.components.base.artefact.ArtefactLifecycle;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.data.structures.domain.Schema;
import org.eclipse.dirigible.components.data.structures.service.SchemaService;
import org.eclipse.dirigible.components.data.structures.synchronizer.table.TableAlterProcessor;
import org.eclipse.dirigible.components.data.structures.synchronizer.table.TableIndexes;
import org.eclipse.dirigible.components.engine.template.velocity.VelocityGenerationEngine;
import org.eclipse.dirigible.components.initializers.definition.Definition;
import org.eclipse.dirigible.components.initializers.definition.DefinitionService;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * A generated table is indexed by its relation columns (#9488). The schema is the one the real
 * {@code application.schema.template} renders for a parent and its lines, published as a generated
 * application publishes it, and every assertion reads the database's own catalog: the index is
 * created with a new table, added to a table that existed without it, never made a second time
 * beside an index that already leads the column, and no index made by hand is ever dropped.
 */
class SchemaRelationIndexIT extends IntegrationTest {

    private static final String TEMPLATE_LOCATION = "/META-INF/dirigible/template-application-schema/data/application.schema.template";

    @Autowired
    private VelocityGenerationEngine velocityGenerationEngine;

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
    void aNewTableIsCreatedWithAnIndexOnItsRelationColumn() throws Exception {
        String location = "/relation-index-it-fresh/fresh.schema";

        publish(location, generatedSchema("RELIDXFRESH_", true));

        assertSettled(location);
        assertThat(indexes("RELIDXFRESH_LINE")).containsEntry("IDX_RELIDXFRESH_LINE_LINE_PARENT", List.of("LINE_PARENT"));
        assertThat(foreignKeys("RELIDXFRESH_LINE")).as("the relation is still no database constraint")
                                                   .isZero();
    }

    @Test
    void aTableThatExistedWithoutTheIndexGetsItAndKeepsTheIndexesMadeByHand() throws Exception {
        String location = "/relation-index-it-older/older.schema";
        publish(location, generatedSchema("RELIDXOLDER_", false));
        assertThat(indexes("RELIDXOLDER_LINE")).as("the table exists without the relation index")
                                               .doesNotContainKey("IDX_RELIDXOLDER_LINE_LINE_PARENT");
        execute("CREATE INDEX \"RELIDXOLDER_BY_HAND\" ON \"RELIDXOLDER_LINE\" (\"LINE_DAY\")");

        String withRelation = generatedSchema("RELIDXOLDER_", true);
        publish(location, withRelation);

        assertSettled(location);
        assertThat(indexes("RELIDXOLDER_LINE")).containsEntry("IDX_RELIDXOLDER_LINE_LINE_PARENT", List.of("LINE_PARENT"))
                                               .containsEntry("RELIDXOLDER_BY_HAND", List.of("LINE_DAY"));

        Map<String, List<String>> before = indexes("RELIDXOLDER_LINE");
        List<String> statements = statementsOf(() -> publish(location, withRelation + "\n"));

        assertSettled(location);
        assertThat(statements).as("the republish ran the alter of both tables")
                              .anyMatch(message -> message.contains("Processing Alter Table: \"RELIDXOLDER_LINE\""));
        assertThat(statements).as("and issued no statement")
                              .noneMatch(message -> message.startsWith("CREATE ") || message.startsWith("ALTER ")
                                      || message.startsWith("DROP ") || message.startsWith("Adding index"));
        assertThat(indexes("RELIDXOLDER_LINE")).as("the index made by hand survives the republish")
                                               .isEqualTo(before);
    }

    @Test
    void anIndexMadeByHandThatLeadsTheRelationColumnIsNotDuplicated() throws Exception {
        String location = "/relation-index-it-byhand/byhand.schema";
        publish(location, generatedSchema("RELIDXHAND_", false));
        execute("CREATE INDEX \"RELIDXHAND_BY_HAND\" ON \"RELIDXHAND_LINE\" (\"LINE_PARENT\", \"LINE_DAY\")");

        publish(location, generatedSchema("RELIDXHAND_", true));

        assertSettled(location);
        assertThat(indexes("RELIDXHAND_LINE")).containsEntry("RELIDXHAND_BY_HAND", List.of("LINE_PARENT", "LINE_DAY"))
                                              .doesNotContainKey("IDX_RELIDXHAND_LINE_LINE_PARENT");
    }

    /**
     * The upgrade: a release before #9488 processed the same file, so its definition carries the
     * checksum of the file's bytes alone and its table has no index. The first pass parses it again and
     * the alter adds the index - with no change to the file.
     */
    @Test
    void aSchemaProcessedByAnEarlierReleaseGetsItsIndexesWithoutAChangeToTheFile() throws Exception {
        String location = "/relation-index-it-upgrade/upgrade.schema";
        String schema = generatedSchema("RELIDXUPGR_", true);
        publish(location, schema);
        execute("DROP INDEX \"IDX_RELIDXUPGR_LINE_LINE_PARENT\"");
        Definition definition = definitionService.findByLocation(location);
        definition.updateChecksum(schema.getBytes(StandardCharsets.UTF_8));
        definitionService.save(definition);

        synchronizationProcessor.forceProcessSynchronizers();

        assertSettled(location);
        assertThat(indexes("RELIDXUPGR_LINE")).containsEntry("IDX_RELIDXUPGR_LINE_LINE_PARENT", List.of("LINE_PARENT"));
    }

    /**
     * The schema of a parent and its lines, as the template generates it.
     *
     * @param tablePrefix the prefix of both tables
     * @param withRelation whether the line's parent column is a relation - without it the column is a
     *        plain integer, as a table made before the relation was modelled
     */
    private String generatedSchema(String tablePrefix, boolean withRelation) throws Exception {
        Map<String, Object> parentColumn = property("Parent", "LINE_PARENT", "INTEGER");
        if (withRelation) {
            parentColumn.put("relationshipName", "Line_Parent");
            parentColumn.put("relationshipEntityName", "Parent");
        }
        List<Map<String, Object>> models = List.of(entity("Parent", "PARENT", key("PARENT_ID")),
                entity("Line", "LINE", key("LINE_ID"), property("Day", "LINE_DAY", "DATE"), parentColumn));
        String template;
        try (InputStream in = getClass().getResourceAsStream(TEMPLATE_LOCATION)) {
            assertThat(in).as("the schema template on the classpath")
                          .isNotNull();
            template = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        Map<String, Object> parameters = new HashMap<>();
        parameters.put("models", models);
        parameters.put("tablePrefix", tablePrefix);
        parameters.put("dataSource", "DefaultDB");
        return new String(velocityGenerationEngine.generate(parameters, TEMPLATE_LOCATION, template.getBytes(StandardCharsets.UTF_8)),
                StandardCharsets.UTF_8);
    }

    @SafeVarargs
    private static Map<String, Object> entity(String name, String dataName, Map<String, Object>... properties) {
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("name", name);
        model.put("dataName", dataName);
        model.put("type", "PRIMARY");
        model.put("properties", new ArrayList<>(List.of(properties)));
        return model;
    }

    private static Map<String, Object> key(String dataName) {
        Map<String, Object> property = property("Id", dataName, "INTEGER");
        property.put("dataPrimaryKey", Boolean.TRUE);
        property.put("dataAutoIncrement", Boolean.TRUE);
        property.put("dataNotNull", Boolean.TRUE);
        return property;
    }

    private static Map<String, Object> property(String name, String dataName, String dataType) {
        Map<String, Object> property = new LinkedHashMap<>();
        property.put("name", name);
        property.put("dataName", dataName);
        property.put("dataType", dataType);
        property.put("dataPrimaryKey", Boolean.FALSE);
        return property;
    }

    private void publish(String location, String content) {
        repository.createResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + location, content.getBytes(StandardCharsets.UTF_8), false,
                "text/plain", true);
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

    /** What the table paths logged while the action ran - every statement they issue is logged. */
    private static List<String> statementsOf(Runnable action) {
        ListAppender<ILoggingEvent> log = new ListAppender<>();
        log.start();
        Logger alterLogger = (Logger) LoggerFactory.getLogger(TableAlterProcessor.class);
        Logger indexesLogger = (Logger) LoggerFactory.getLogger(TableIndexes.class);
        alterLogger.addAppender(log);
        indexesLogger.addAppender(log);
        try {
            action.run();
        } finally {
            alterLogger.detachAppender(log);
            indexesLogger.detachAppender(log);
        }
        return log.list.stream()
                       .map(ILoggingEvent::getFormattedMessage)
                       .toList();
    }

    /** The columns of every index of the table, by index name, as the catalog lists them. */
    private Map<String, List<String>> indexes(String table) throws Exception {
        Map<String, Map<Short, String>> byPosition = new TreeMap<>();
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                ResultSet rs = connection.getMetaData()
                                         .getIndexInfo(null, connection.getSchema(), table, false, false)) {
            while (rs.next()) {
                String index = rs.getString("INDEX_NAME");
                if (index != null) {
                    byPosition.computeIfAbsent(index, name -> new TreeMap<>())
                              .put(rs.getShort("ORDINAL_POSITION"), rs.getString("COLUMN_NAME"));
                }
            }
        }
        Map<String, List<String>> indexes = new TreeMap<>();
        byPosition.forEach((index, columns) -> indexes.put(index, List.copyOf(columns.values())));
        return indexes;
    }

    private int foreignKeys(String table) throws Exception {
        int count = 0;
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                ResultSet rs = connection.getMetaData()
                                         .getImportedKeys(null, connection.getSchema(), table)) {
            while (rs.next()) {
                count++;
            }
        }
        return count;
    }

    private void execute(String sql) throws Exception {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

}
