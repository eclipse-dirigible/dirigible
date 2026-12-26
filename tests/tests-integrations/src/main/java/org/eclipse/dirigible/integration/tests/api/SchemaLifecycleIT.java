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
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.eclipse.dirigible.components.api.platform.ProblemsFacade;
import org.eclipse.dirigible.components.base.artefact.ArtefactLifecycle;
import org.eclipse.dirigible.components.data.structures.domain.Schema;
import org.eclipse.dirigible.components.data.structures.domain.Table;
import org.eclipse.dirigible.components.data.structures.domain.TableColumn;
import org.eclipse.dirigible.components.data.structures.domain.View;
import org.eclipse.dirigible.components.data.structures.repository.TableColumnRepository;
import org.eclipse.dirigible.components.data.structures.service.SchemaService;
import org.eclipse.dirigible.components.data.structures.service.TableService;
import org.eclipse.dirigible.components.data.structures.service.ViewService;
import org.eclipse.dirigible.components.initializers.definition.Definition;
import org.eclipse.dirigible.components.initializers.definition.DefinitionService;
import org.eclipse.dirigible.components.initializers.definition.DefinitionState;
import org.eclipse.dirigible.components.problems.service.ProblemService;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

/**
 * What the database holds for a {@code .schema} file through its life: a schema the database
 * refused in part heals on an idle instance, and neither its retry nor a new tenant brings back
 * what the file no longer declares (dirigible #9860); a view leaves the database of every tenant
 * with its declaration or with the file, the tables stay (dirigible #9857).
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SchemaLifecycleIT extends StructuresLifecycleIntegrationTest {

    @Autowired
    private ProblemService problemService;
    @Autowired
    private DefinitionService definitionService;
    @Autowired
    private SchemaService schemaService;
    @Autowired
    private TableService tableService;
    @Autowired
    private TableColumnRepository tableColumnRepository;
    @Autowired
    private ViewService viewService;

    @Override
    protected String project() {
        return "schema-lifecycle-it";
    }

    @Test
    void aRetryAndANewTenantLeaveOutWhatTheFileNoLongerDeclares() throws SQLException {
        DirigibleTestTenant tenant = provisionTenant("sl-items");
        publish("items.schema", schema(table("SL_ITEM", "", column("ID"), column("NOTE"), column("OLD_NAME")), //
                table("SL_GONE", "", column("ID"))));
        execute("INSERT INTO \"SL_ITEM\" VALUES (1, 2, 3)");
        // refuses the table SL_LATE in the default tenant alone
        execute("CREATE VIEW \"SL_LATE\" AS SELECT \"ID\" as \"X\" FROM \"SL_ITEM\"");

        publish("items.schema",
                schema(table("SL_ITEM", ", \"dropped\": [\"NOTE\"]", column("ID"),
                        "{\"name\": \"NEW_NAME\", \"type\": \"INTEGER\", \"nullable\": true, \"renamedFrom\": \"OLD_NAME\"}"),
                        table("SL_LATE", "", column("ID"))));

        assertFailed("items.schema", "SL_LATE");
        assertItems();
        in(tenant, this::assertItems);

        publishSomethingElse();
        assertFailed("items.schema", "SL_LATE");
        assertItems();
        in(tenant, this::assertItems);

        execute("DROP VIEW \"SL_LATE\"");
        awaitHealed("items.schema");

        assertThat(columns("SL_LATE")).containsExactly("ID");
        assertItems();
        assertThat(sum("NEW_NAME", "SL_ITEM")).isEqualTo(3);
        in(tenant, this::assertItems);
        assertThat(columns("SL_GONE")).as("a table the file no longer declares stays in the database")
                                      .containsExactly("ID");

        DirigibleTestTenant late = provisionTenant("sl-items-late");
        in(late, () -> {
            assertItems();
            assertThat(columns("SL_LATE")).containsExactly("ID");
            assertThat(exists("SL_GONE")).isFalse();
        });
    }

    private void assertItems() throws SQLException {
        assertThat(columns("SL_ITEM")).containsExactly("ID", "NEW_NAME");
    }

    @Test
    void theRowsAnEarlierReleaseLeftAreNotCreatedAgain() throws SQLException {
        publish("cities.schema", schema(table("SL_CITY", "", column("ID")), view("SL_CITIES", "SELECT \"ID\" FROM \"SL_CITY\"")));
        String location = location("cities.schema");
        // what the releases before #9860 kept: rows of a column, a table and a view the file no longer
        // declares
        Schema schema = schemaAt("cities.schema");
        TableColumn column = new TableColumn();
        column.setName("DROPPED");
        column.setType("INTEGER");
        column.setNullable(true);
        column.setTable(schema.findTable("SL_CITY"));
        tableColumnRepository.saveAndFlush(column);
        Table table = new Table(location, "SL_FORMER", "", null, "table", null);
        table.updateKey();
        table.setSchemaReference(schema);
        new TableColumn("ID", "INTEGER", null, true, false, null, null, null, false, table);
        tableService.save(table);
        View view = new View(location, "SL_FORMER_CITIES", "", null, "view", null, "SELECT \"ID\" FROM \"SL_CITY\"");
        view.updateKey();
        view.setSchemaReference(schema);
        view = viewService.save(view);
        view.setCreatedAt(new Date(0)); // before this instance started, else it is another instance's
        viewService.save(view);
        execute("CREATE VIEW \"SL_FORMER_CITIES\" AS SELECT \"ID\" FROM \"SL_CITY\"");
        schema = schemaAt("cities.schema");
        assertThat(schema.getTables()).hasSize(2);
        assertThat(schema.getViews()).hasSize(2);
        schemaService.save(failed(schema));

        publishSomethingElse();

        awaitHealed("cities.schema");
        assertThat(columns("SL_CITY")).containsExactly("ID");
        assertThat(exists("SL_FORMER")).isFalse();
        assertThat(exists("SL_FORMER_CITIES")).isFalse();
        assertThat(exists("SL_CITIES")).isTrue();
        Schema followed = schemaAt("cities.schema");
        assertThat(followed.getTables()).extracting(Table::getName)
                                        .containsExactly("SL_CITY");
        assertThat(followed.findTable("SL_CITY")
                           .getColumns()).extracting(TableColumn::getName)
                                         .containsExactly("ID");
        assertThat(followed.getViews()).extracting(View::getName)
                                       .containsExactly("SL_CITIES");
        DirigibleTestTenant late = provisionTenant("sl-cities-late");
        in(late, () -> {
            assertThat(columns("SL_CITY")).containsExactly("ID");
            assertThat(exists("SL_FORMER")).isFalse();
        });
    }

    private static Schema failed(Schema schema) {
        schema.setLifecycle(ArtefactLifecycle.FAILED);
        schema.setError("refused by an earlier release");
        return schema;
    }

    @Test
    void aViewLeavesWithItsDeclarationAndWithTheFileInEveryTenant() throws SQLException {
        DirigibleTestTenant tenant = provisionTenant("sl-parks");
        String park = table("SL_PARK", "", column("ID"), column("SIZE"));
        String parks = view("SL_PARKS", "SELECT \"ID\", \"SIZE\" FROM \"SL_PARK\"");
        String big = view("SL_BIG_PARKS", "SELECT \"SIZE\" FROM \"SL_PARKS\"");
        String moved = view("SL_MOVED_PARKS", "SELECT \"SIZE\" FROM \"SL_PARK\"");
        publish("parks.schema", schema(park, parks, big, moved));
        execute("INSERT INTO \"SL_PARK\" VALUES (1, 10)");
        assertThat(sum("SIZE", "SL_BIG_PARKS")).isEqualTo(10);

        // two views leave, one of them reading the other, and one moves to a file of its own; the
        // column they read becomes wider, which PostgreSQL refuses while a view reads it
        write("moved.view", "{\"name\": \"SL_MOVED_PARKS\", \"type\": \"VIEW\", \"query\": \"SELECT \\\"ID\\\" FROM \\\"SL_PARK\\\"\"}");
        publish("parks.schema", schema(park.replace("\"SIZE\", \"type\": \"INTEGER\"", "\"SIZE\", \"type\": \"BIGINT\"")));

        // the moved view reads the column until its own file, processed after the schema, replaces it
        awaitHealed("parks.schema");
        TenantWork left = () -> {
            assertThat(exists("SL_PARKS")).isFalse();
            assertThat(exists("SL_BIG_PARKS")).isFalse();
            assertThat(columns("SL_MOVED_PARKS")).containsExactly("ID");
            assertThat(columns("SL_PARK")).containsExactly("ID", "SIZE");
        };
        left.run();
        in(tenant, left);
        assertThat(schemaAt("parks.schema").getViews()).isEmpty();
        assertThat(viewsAt("parks.schema")).isEmpty();

        publish("parks.schema", schema(park.replace("INTEGER", "BIGINT"), parks, big));
        in(tenant, () -> assertThat(exists("SL_BIG_PARKS")).isTrue());

        remove("parks.schema");
        left.run();
        in(tenant, left);
        assertThat(sum("SIZE", "SL_PARK")).isEqualTo(10);
        assertThat(schemaService.findByLocation(location("parks.schema"))).isEmpty();
    }

    /**
     * The changed view cannot take the place of the one a hand-made view reads. The view of the schema
     * that reads it works, and is not dropped and created again by every retry.
     */
    @Test
    void aRetryLeavesTheReadersOfARefusedViewAlone() throws SQLException {
        String land = table("SL_LAND", "", column("ID"), column("SIZE"));
        String reader = view("SL_LAND_READER", "SELECT 1 as \"X\" FROM \"SL_LANDS\"");
        publish("lands.schema", schema(land, view("SL_LANDS", "SELECT \"ID\" FROM \"SL_LAND\""), reader));
        execute("CREATE VIEW \"SL_HAND_MADE\" AS SELECT \"ID\" FROM \"SL_LANDS\"");

        publish("lands.schema", schema(land, view("SL_LANDS", "SELECT \"SIZE\" FROM \"SL_LAND\""), reader));

        assertFailed("lands.schema", "SL_LANDS");
        execute("COMMENT ON VIEW \"SL_LAND_READER\" IS 'the same as before'");
        publishSomethingElse();
        publishSomethingElse();
        assertFailed("lands.schema", "SL_LANDS");
        assertThat(comment("SL_LAND_READER")).as("a view that is dropped loses its comment")
                                             .isEqualTo("the same as before");

        // names both views and reads neither
        execute("CREATE VIEW \"SL_UNRELATED\" AS SELECT 1 as \"SL_LANDS\", 'SL_LAND_READER' as \"KIND\"");
        execute("DROP VIEW \"SL_HAND_MADE\"");
        awaitHealed("lands.schema");

        assertThat(columns("SL_LANDS")).containsExactly("SIZE");
        assertThat(columns("SL_LAND_READER")).containsExactly("X");
    }

    /**
     * An earlier release accepted a check without an expression. The file is reported and its table
     * stays as it is; a tenant created meanwhile gets everything else, and the table with the corrected
     * file.
     */
    @Test
    void aFileThisReleaseRefusesConcernsItselfOnly() throws SQLException {
        DirigibleTestTenant tenant = provisionTenant("sl-ponds");
        publish("ponds.schema", schema(table("SL_POND", "", column("ID"))));
        publish("wells.schema", schema(table("SL_WELL", "", column("ID"))));
        in(tenant, () -> execute("INSERT INTO \"SL_POND\" VALUES (7)"));
        String accepted = schema(table("SL_POND", ", \"constraints\": {\"checks\": [{\"name\": \"SL_CHECK\"}]}", column("ID")));
        Definition definition = definitionAt("ponds.schema");
        definition.updateChecksum(accepted.getBytes(StandardCharsets.UTF_8));
        definitionService.save(definition);
        write("ponds.schema", accepted);

        publishSomethingElse();

        assertThat(definitionAt("ponds.schema").getState()).isEqualTo(DefinitionState.BROKEN);
        assertThat(definitionAt("ponds.schema").getMessage()).contains("SL_POND", "expression");
        assertFailed("ponds.schema", "SL_POND");
        assertThat(problemService.findByCategory(ProblemsFacade.CATEGORY_SYNCHRONIZATION)).anyMatch(
                problem -> location("ponds.schema").equals(problem.getLocation()) && problem.getCause()
                                                                                            .contains("SL_POND"));
        in(tenant, () -> assertThat(sum("ID", "SL_POND")).isEqualTo(7));
        DirigibleTestTenant late = provisionTenant("sl-ponds-late");
        in(late, () -> {
            assertThat(columns("SL_WELL")).containsExactly("ID");
            assertThat(exists("SL_POND")).isFalse();
        });

        publish("ponds.schema", schema(table("SL_POND", "", column("ID"), column("DEPTH"))));

        awaitHealed("ponds.schema");
        TenantWork corrected = () -> assertThat(columns("SL_POND")).containsExactly("DEPTH", "ID");
        in(tenant, corrected);
        in(late, corrected);
        in(tenant, () -> assertThat(sum("ID", "SL_POND")).isEqualTo(7));
    }

    private Definition definitionAt(String file) {
        return definitionService.findByTypes(Set.of(Schema.ARTEFACT_TYPE))
                                .stream()
                                .filter(definition -> location(file).equals(definition.getLocation()))
                                .findFirst()
                                .orElseThrow();
    }

    /** PostgreSQL alone tells about readers that are no views of the same schema. */
    @Test
    void aMaterializedViewReadingARefusedViewKeepsItsReadersToo() throws SQLException {
        assumeTrue(isPostgreSQL());
        String dune = table("SL_DUNE", "", column("ID"), column("SIZE"));
        String reader = view("SL_DUNE_READER", "SELECT 1 as \"X\" FROM \"SL_DUNES\"");
        String containsTheName = view("SL_DUNE_TAX", "SELECT 1 as \"SL_DUNES_TAX\"");
        publish("dunes.schema", schema(dune, view("SL_DUNES", "SELECT \"ID\" FROM \"SL_DUNE\""), reader, containsTheName));
        execute("CREATE MATERIALIZED VIEW \"SL_DUNES_COPY\" AS SELECT \"ID\" FROM \"SL_DUNES\"");
        execute("CREATE VIEW \"SL_DUNE_TAX_COPY\" AS SELECT * FROM \"SL_DUNE_TAX\"");

        publish("dunes.schema", schema(dune, view("SL_DUNES", "SELECT \"SIZE\" FROM \"SL_DUNE\""), reader, containsTheName));

        execute("COMMENT ON VIEW \"SL_DUNE_READER\" IS 'the same as before'");
        publishSomethingElse();
        assertFailed("dunes.schema", "SL_DUNES");
        assertThat(comment("SL_DUNE_READER")).isEqualTo("the same as before");

        execute("DROP MATERIALIZED VIEW \"SL_DUNES_COPY\"");
        awaitHealed("dunes.schema");
        assertThat(columns("SL_DUNES")).containsExactly("SIZE");
    }

    @Test
    void theEmptyTablesOfARemovedFileStay() throws SQLException {
        publish("bare.schema", schema(table("SL_BARE", "", column("ID"))));

        remove("bare.schema");

        assertThat(exists("SL_BARE")).isTrue();
        assertThat(tableService.findByLocation(location("bare.schema"))).isEmpty();
    }

    @Test
    void aRefusedDropOfAnUndeclaredViewIsRecordedAndHealsOnAnIdleInstance() throws SQLException {
        DirigibleTestTenant tenant = provisionTenant("sl-lakes");
        String lake = table("SL_LAKE", "", column("ID"));
        publish("lakes.schema", schema(lake, view("SL_LAKES", "SELECT \"ID\" FROM \"SL_LAKE\"")));
        in(tenant, () -> execute("CREATE VIEW \"SL_READER\" AS SELECT \"ID\" FROM \"SL_LAKES\""));

        publish("lakes.schema", schema(lake));

        assertThat(exists("SL_LAKES")).isFalse();
        in(tenant, () -> assertThat(exists("SL_LAKES")).isTrue());
        assertThat(viewsAt("lakes.schema")).singleElement()
                                           .satisfies(view -> {
                                               assertThat(view.getLifecycle()).isEqualTo(ArtefactLifecycle.FAILED);
                                               assertThat(view.getError()).contains("SL_LAKES", "SL_READER", tenant.getId());
                                           });
        DirigibleTestTenant late = provisionTenant("sl-lakes-late");
        in(late, () -> assertThat(exists("SL_LAKES")).as("a view no longer declared is not created for a new tenant")
                                                     .isFalse());

        in(tenant, () -> execute("DROP VIEW \"SL_READER\""));

        await().atMost(Duration.ofSeconds(60))
               .untilAsserted(() -> assertThat(viewsAt("lakes.schema")).isEmpty());
        in(tenant, () -> assertThat(exists("SL_LAKES")).isFalse());
        assertThat(schemaAt("lakes.schema").getLifecycle()).isEqualTo(ArtefactLifecycle.UPDATED);
    }

    @Test
    void aRefusedDropOfTheViewsOfARemovedFileIsRecordedAndHealsOnAnIdleInstance() throws SQLException {
        publish("hills.schema", schema(table("SL_HILL", "", column("ID")), view("SL_HILLS", "SELECT \"ID\" FROM \"SL_HILL\""), //
                view("SL_OTHER_HILLS", "SELECT \"ID\" FROM \"SL_HILL\"")));
        execute("CREATE VIEW \"SL_HILLS_READER\" AS SELECT \"ID\" FROM \"SL_HILLS\"");

        remove("hills.schema");

        assertThat(schemaService.findByLocation(location("hills.schema"))).isEmpty();
        assertThat(viewsAt("hills.schema")).singleElement()
                                           .satisfies(view -> {
                                               assertThat(view.getLifecycle()).isEqualTo(ArtefactLifecycle.FAILED);
                                               assertThat(view.getError()).contains("SL_HILLS");
                                           });
        assertThat(exists("SL_OTHER_HILLS")).isFalse();
        assertThat(exists("SL_HILL")).as("an empty table stays while the views are attempted again")
                                     .isTrue();

        execute("DROP VIEW \"SL_HILLS_READER\"");

        await().atMost(Duration.ofSeconds(60))
               .untilAsserted(() -> assertThat(viewsAt("hills.schema")).isEmpty());
        assertThat(exists("SL_HILLS")).isFalse();
        assertThat(exists("SL_HILL")).isTrue();
    }

    /**
     * Not awaited: a retry that heals nothing never lets the schema read CREATED, not even for a
     * moment.
     */
    private void assertFailed(String file, String reason) {
        Schema schema = schemaAt(file);
        assertThat(schema.getLifecycle()).isEqualTo(ArtefactLifecycle.FAILED);
        assertThat(schema.getError()).contains(reason);
    }

    private void awaitHealed(String file) {
        await().atMost(Duration.ofSeconds(60))
               .untilAsserted(() -> assertThat(schemaAt(file).getLifecycle()).as(schemaAt(file).getError())
                                                                             .isIn(ArtefactLifecycle.CREATED, ArtefactLifecycle.UPDATED));
        await().atMost(Duration.ofSeconds(60))
               .until(() -> !synchronizationProcessor.isFailedRetryPending());
    }

    private Schema schemaAt(String file) {
        List<Schema> found = schemaService.findByLocation(location(file));
        assertThat(found).hasSize(1);
        return found.get(0);
    }

    private List<View> viewsAt(String file) {
        return viewService.findByLocation(location(file));
    }

    private static String schema(String... structures) {
        return "{\"schema\": {\"structures\": [" + String.join(",", structures) + "]}}";
    }

    private static String table(String name, String attributes, String... columns) {
        return "{\"name\": \"" + name + "\", \"type\": \"TABLE\"" + attributes + ", \"columns\": [" + Stream.of(columns)
                                                                                                            .collect(
                                                                                                                    Collectors.joining(","))
                + "]}";
    }

    private static String column(String name) {
        return "{\"name\": \"" + name + "\", \"type\": \"INTEGER\", \"nullable\": true}";
    }

    private static String view(String name, String query) {
        return "{\"name\": \"" + name + "\", \"type\": \"VIEW\", \"columns\": [{\"query\": \"" + query.replace("\"", "\\\"") + "\"}]}";
    }
}
