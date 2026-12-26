/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.structures.synchronizer;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.text.ParseException;

import org.eclipse.dirigible.components.base.artefact.ArtefactLifecycle;
import org.eclipse.dirigible.components.data.structures.domain.Schema;
import org.eclipse.dirigible.components.data.structures.domain.Table;
import org.eclipse.dirigible.components.data.structures.domain.TableColumn;
import org.eclipse.dirigible.components.data.structures.domain.TableConstraintCheck;
import org.eclipse.dirigible.components.data.structures.domain.TableConstraintForeignKey;
import org.eclipse.dirigible.components.data.structures.domain.TableConstraintUnique;
import org.eclipse.dirigible.components.data.structures.domain.TableIndex;
import org.eclipse.dirigible.components.data.structures.domain.View;
import org.eclipse.dirigible.components.data.structures.repository.TableColumnRepository;
import org.eclipse.dirigible.components.data.structures.service.SchemaService;
import org.eclipse.dirigible.components.data.structures.service.TableService;
import org.eclipse.dirigible.components.data.structures.service.ViewService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.ComponentScan;

/**
 * What is stored of a {@code .schema} and a {@code .table} file is what the file declares (#9860):
 * a retry and a new tenant create the structures from the stored rows, so a row the file dropped
 * would bring its column back.
 */
@SpringBootTest
@ComponentScan(basePackages = {"org.eclipse.dirigible.components"})
@EntityScan("org.eclipse.dirigible.components")
class StoredStructuresFollowTheFileTest {

    private static final String SCHEMA = "/app/app.schema";
    private static final String TABLE = "/app/line.table";

    @Autowired
    private SchemasSynchronizer schemas;
    @Autowired
    private TablesSynchronizer tables;
    @Autowired
    private SchemaService schemaService;
    @Autowired
    private TableService tableService;
    @Autowired
    private ViewsSynchronizer views;
    @Autowired
    private ViewService viewService;
    @Autowired
    private TableColumnRepository columnRepository;

    @AfterEach
    void forget() {
        schemaService.getAll()
                     .forEach(schemaService::delete);
        tableService.getAll()
                    .forEach(tableService::delete);
        viewService.getAll()
                   .forEach(viewService::delete);
    }

    @Test
    void aSchemaParsedAgainKeepsNothingItsFileDropped() throws ParseException {
        parseSchema(schema(line("\"A\", \"B\""), "{\"name\": \"GONE\", \"type\": \"TABLE\", \"columns\": [" + column("A") + "]}"));
        Table before = schemaTable();
        assertThat(before.getColumns()).hasSize(2);
        assertThat(before.getConstraints()
                         .getUniqueIndexes()).hasSize(1);
        assertThat(before.getConstraints()
                         .getChecks()).hasSize(1);

        parseSchema(schema("{\"name\": \"LINE\", \"type\": \"TABLE\", \"dropped\": [\"B\"], \"columns\": [" + column("A") + "]}"));

        Table after = schemaTable();
        assertThat(after.getId()).isEqualTo(before.getId());
        assertThat(after.getColumns()).extracting(TableColumn::getName)
                                      .containsExactly("A");
        assertThat(after.getConstraints()
                        .getUniqueIndexes()).isEmpty();
        assertThat(after.getConstraints()
                        .getChecks()).isEmpty();
        assertThat(tableService.getAll()).extracting(Table::getName)
                                         .containsExactly("LINE");
        assertThat(columnRepository.count()).isEqualTo(1);
    }

    @Test
    void theRowsAnEarlierReleaseLeftInASchemaAreRemoved() throws ParseException {
        String file = schema(line("\"A\""));
        parseSchema(file);
        leaveColumn(schemaTable());
        Table former = new Table(SCHEMA, "GONE", "", null, "TABLE", null);
        former.updateKey();
        former.setSchemaReference(storedSchema());
        tableService.save(former);
        Schema failed = storedSchema();
        assertThat(failed.getTables()).hasSize(2);
        failed.setLifecycle(ArtefactLifecycle.FAILED);
        failed.setError("refused");
        schemaService.save(failed);

        schemas.followFile(SCHEMA, file.getBytes(StandardCharsets.UTF_8));

        assertThat(storedSchema().getTables()).extracting(Table::getName)
                                              .containsExactly("LINE");
        assertThat(storedSchema().getLifecycle()).isEqualTo(ArtefactLifecycle.FAILED);
        assertThat(storedSchema().getError()).isEqualTo("refused");
        Table line = schemaTable();
        assertThat(line.getColumns()).extracting(TableColumn::getName)
                                     .containsExactly("A");
        assertThat(line.getConstraints()
                       .getUniqueIndexes()).extracting(TableConstraintUnique::getName)
                                           .containsExactly("LINE_KEY");
        assertThat(line.getConstraints()
                       .getChecks()).extracting(TableConstraintCheck::getName)
                                    .containsExactly("LINE_CHECK");
        assertThat(columnRepository.count()).isEqualTo(1);
    }

    @Test
    void aStructureMissingFromAStoredSchemaIsStoredAgain() throws ParseException {
        parseSchema(schema(line("\"A\"")));
        String file = schema(line("\"A\", \"B\""), "{\"name\": \"LINES\", \"type\": \"VIEW\", \"columns\": [{\"query\": \"SELECT 1\"}]}");

        schemas.followFile(SCHEMA, file.getBytes(StandardCharsets.UTF_8));

        assertThat(schemaTable().getColumns()).extracting(TableColumn::getName)
                                              .containsExactlyInAnyOrder("A", "B");
        assertThat(storedSchema().getViews()).hasSize(1);
    }

    @Test
    void aTableParsedAgainKeepsNothingItsFileDropped() throws ParseException {
        parseTable(tableFile("LINE", column("A") + "," + column("B"), """
                , "indexes": [{"name": "LINE_INDEX", "type": "", "columns": ["B"]}],
                "constraints": {"primaryKey": {"name": "LINE_PK", "columns": ["A"]},
                    "foreignKeys": [{"name": "LINE_FK", "columns": ["B"], "referencedTable": "OTHER", "referencedColumns": ["ID"]}],
                    "uniqueIndexes": [{"name": "LINE_KEY", "columns": ["A", "B"]}],
                    "checks": [{"name": "LINE_CHECK", "expression": "B > 0"}]}
                """));
        Table before = storedTable();
        assertThat(before.getIndexes()).extracting(TableIndex::getName)
                                       .containsExactly("LINE_INDEX");
        assertThat(before.getConstraints()
                         .getPrimaryKey()).isNotNull();
        assertThat(before.getConstraints()
                         .getForeignKeys()).extracting(TableConstraintForeignKey::getName)
                                           .containsExactly("LINE_FK");

        parseTable(tableFile("LINE", column("A"), ", \"indexes\": null, \"constraints\": {\"checks\": null}"));

        Table after = storedTable();
        assertThat(after.getId()).isEqualTo(before.getId());
        assertThat(after.getColumns()).extracting(TableColumn::getName)
                                      .containsExactly("A");
        assertThat(after.getIndexes()).isEmpty();
        assertThat(after.getConstraints()
                        .getPrimaryKey()).isNull();
        assertThat(after.getConstraints()
                        .getForeignKeys()).isEmpty();
        assertThat(after.getConstraints()
                        .getUniqueIndexes()).isEmpty();
        assertThat(after.getConstraints()
                        .getChecks()).isEmpty();
    }

    @Test
    void theRowsAnEarlierReleaseLeftOfATableAreRemoved() throws ParseException {
        String file = tableFile("LINE", column("A"), "");
        parseTable(file);
        leaveColumn(storedTable());
        Table former = new Table(TABLE, "FORMER_LINE", "", null, "TABLE", null);
        former.updateKey();
        tableService.save(former);

        tables.followFile(TABLE, file.getBytes(StandardCharsets.UTF_8));

        assertThat(storedTable().getName()).isEqualTo("LINE");
        assertThat(storedTable().getColumns()).extracting(TableColumn::getName)
                                              .containsExactly("A");
    }

    @Test
    void aTableFileThatChangesItsNameKeepsOneRow() throws ParseException {
        parseTable(tableFile("LINE", column("A"), ""));

        parseTable(tableFile("ROW", column("A"), ""));

        assertThat(storedTable().getName()).isEqualTo("ROW");
    }

    @Test
    void aViewItsSchemaNoLongerDeclaresIsRetiredUntilItIsDropped() throws ParseException {
        parseSchema(schema(view("LINES"), view("TOTALS")));
        View before = view(SCHEMA, "TOTALS");

        parseSchema(schema(view("LINES")));

        assertThat(storedSchema().getViews()).extracting(View::getName)
                                             .containsExactly("LINES");
        View retired = view(SCHEMA, "TOTALS");
        assertThat(views.isRetired(retired)).isTrue();
        assertThat(retired.getSchemaReference()).isNull();
        assertThat(retired.getId()).isEqualTo(before.getId());
        assertThat(views.isRetired(view(SCHEMA, "LINES"))).isFalse();

        parseSchema(schema(view("LINES"), view("TOTALS")));

        assertThat(storedSchema().getViews()).hasSize(2);
        assertThat(views.isRetired(view(SCHEMA, "TOTALS"))).isFalse();
        assertThat(view(SCHEMA, "TOTALS").getId()).isEqualTo(before.getId());
        assertThat(view(SCHEMA, "TOTALS").getCreatedAt()).isEqualTo(before.getCreatedAt());
    }

    @Test
    void theViewsOfARemovedSchemaAreRetiredAndItsTablesForgotten() throws ParseException {
        parseSchema(schema(line("\"A\""), view("LINES")));

        schemas.cleanup(storedSchema());

        assertThat(schemaService.getAll()).isEmpty();
        assertThat(tableService.getAll()).isEmpty();
        assertThat(views.isRetired(view(SCHEMA, "LINES"))).isTrue();
    }

    @Test
    void aViewAnotherInstanceDeclaresInTheSchemaIsNotRetired() throws ParseException {
        String file = schema(view("LINES"));
        parseSchema(file);
        View newer = new View(SCHEMA, "NEWER", "", null, "VIEW", null, "SELECT 1");
        newer.updateKey();
        newer.setSchemaReference(storedSchema());
        viewService.save(newer);
        assertThat(view(SCHEMA, "NEWER").getCreatedAt()).as("set by the auditing")
                                                        .isNotNull();

        schemas.followFile(SCHEMA, file.getBytes(StandardCharsets.UTF_8));
        parseSchema(file);

        assertThat(views.isRetired(view(SCHEMA, "NEWER"))).isFalse();
        assertThat(storedSchema().getViews()).hasSize(2);
    }

    @Test
    void theFormerNameOfAViewFileIsRetired() throws ParseException {
        views.parseImpl("/app/lines.view", viewFile("LINES"));

        views.parseImpl("/app/lines.view", viewFile("ROWS"));

        assertThat(views.retrieve("/app/lines.view")).extracting(View::getName)
                                                     .containsExactly("ROWS");
        assertThat(views.isRetired(view("/app/lines.view", "LINES"))).isTrue();
    }

    private static byte[] viewFile(String name) {
        return ("{\"name\": \"" + name + "\", \"type\": \"VIEW\", \"query\": \"SELECT 1\"}").getBytes(StandardCharsets.UTF_8);
    }

    private static String view(String name) {
        return "{\"name\": \"" + name + "\", \"type\": \"VIEW\", \"columns\": [{\"query\": \"SELECT 1\"}]}";
    }

    private View view(String location, String name) {
        return viewService.findByLocation(location)
                          .stream()
                          .filter(view -> name.equals(view.getName()))
                          .findFirst()
                          .orElseThrow();
    }

    private void leaveColumn(Table table) {
        TableColumn column = new TableColumn();
        column.setName("DROPPED");
        column.setType("INTEGER");
        column.setTable(table);
        columnRepository.saveAndFlush(column);
    }

    private void parseSchema(String content) throws ParseException {
        schemas.parseImpl(SCHEMA, content.getBytes(StandardCharsets.UTF_8));
    }

    private void parseTable(String content) throws ParseException {
        tables.parseImpl(TABLE, content.getBytes(StandardCharsets.UTF_8));
    }

    private Schema storedSchema() {
        assertThat(schemaService.findByLocation(SCHEMA)).hasSize(1);
        return schemaService.findByLocation(SCHEMA)
                            .get(0);
    }

    private Table schemaTable() {
        return storedSchema().findTable("LINE");
    }

    private Table storedTable() {
        assertThat(tableService.findByLocation(TABLE)).hasSize(1);
        return tableService.findByLocation(TABLE)
                           .get(0);
    }

    private static String schema(String... structures) {
        return "{\"schema\": {\"structures\": [" + String.join(",", structures) + "]}}";
    }

    private static String line(String columns) {
        return "{\"name\": \"LINE\", \"type\": \"TABLE\", \"columns\": [" + columns.replaceAll("\"(\\w)\"", column("$1"))
                + "], \"constraints\": {\"uniqueIndexes\": [{\"name\": \"LINE_KEY\", \"columns\": [" + columns + "]}],"
                + " \"checks\": [{\"name\": \"LINE_CHECK\", \"expression\": \"A > 0\"}]}}";
    }

    private static String tableFile(String name, String columns, String more) {
        return "{\"name\": \"" + name + "\", \"type\": \"TABLE\", \"columns\": [" + columns + "]" + more + "}";
    }

    private static String column(String name) {
        return "{\"name\": \"" + name + "\", \"type\": \"INTEGER\", \"nullable\": true}";
    }

    @SpringBootApplication
    static class TestConfiguration {
    }

}
