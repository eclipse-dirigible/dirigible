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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.util.Arrays;
import java.util.List;

import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.data.structures.domain.Schema;
import org.eclipse.dirigible.components.data.structures.domain.Table;
import org.eclipse.dirigible.components.data.structures.domain.TableIndex;
import org.eclipse.dirigible.components.data.structures.service.SchemaService;
import org.eclipse.dirigible.components.data.structures.service.TableService;
import org.eclipse.dirigible.components.data.structures.service.ViewService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A schema's foreign keys never reach the database, and each of them declares a plain index over
 * its columns instead (#9488).
 */
class SchemasSynchronizerRelationIndexesTest {

    private static final String SCHEMA = """
            {"schema": {"structures": [
              {"name": "APP_PARENT", "type": "TABLE", "columns": [
                {"name": "PARENT_ID", "type": "INTEGER", "primaryKey": true, "identity": true}]},
              {"name": "APP_LINE", "type": "TABLE", "columns": [
                {"name": "LINE_ID", "type": "INTEGER", "primaryKey": true, "identity": true},
                {"name": "LINE_PARENT", "type": "INTEGER", "nullable": true},
                {"name": "LINE_OTHER", "type": "INTEGER", "nullable": true}]},
              {"name": "Line_Parent", "type": "foreignKey", "table": "APP_LINE", "constraintName": "Line_Parent",
               "columns": "LINE_PARENT", "referencedTable": "APP_PARENT", "referencedColumns": "PARENT_ID"},
              {"name": "Line_Other", "type": "foreignKey", "table": "APP_LINE", "constraintName": "Line_Other",
               "columns": "LINE_OTHER", "referencedTable": "APP_PARENT", "referencedColumns": "PARENT_ID"}
            ]}}
            """;

    private SchemasSynchronizer synchronizer;

    @BeforeEach
    void setUp() {
        SchemaService schemaService = mock(SchemaService.class);
        when(schemaService.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        synchronizer = new SchemasSynchronizer(schemaService, mock(DataSourcesManager.class), mock(TableService.class),
                mock(ViewService.class), "DefaultDB", OneTenant.context());
    }

    @Test
    void everyForeignKeyDeclaresOneIndexOverItsColumnsAndNoConstraint() throws ParseException {
        Schema schema = synchronizer.parseImpl("/app/app.schema", SCHEMA.getBytes(StandardCharsets.UTF_8))
                                    .get(0);
        Table lines = table(schema, "APP_LINE");

        assertEquals(List.of("IDX_APP_LINE_LINE_PARENT", "IDX_APP_LINE_LINE_OTHER"), lines.getIndexes()
                                                                                          .stream()
                                                                                          .map(TableIndex::getName)
                                                                                          .toList());
        TableIndex index = lines.getIndexes()
                                .get(0);
        assertArrayEquals(new String[] {"LINE_PARENT"}, index.getColumns());
        assertFalse(index.isUnique());
        assertSame(lines, index.getTable());
        assertTrue(lines.getConstraints()
                        .getForeignKeys()
                        .isEmpty(),
                "a foreign key still never becomes a database constraint");
        assertTrue(table(schema, "APP_PARENT").getIndexes()
                                              .isEmpty());
    }

    @Test
    void aSchemaWithForeignKeysIsChecksummedApartFromItsBytesAndOneWithoutIsNot() {
        byte[] withKeys = SCHEMA.getBytes(StandardCharsets.UTF_8);
        byte[] withoutKeys = "{\"schema\": {\"structures\": []}}".getBytes(StandardCharsets.UTF_8);

        byte[] marked = synchronizer.checksumContent("/app/app.schema", withKeys);

        assertFalse(Arrays.equals(withKeys, marked), "parsed again by the first pass after an upgrade");
        assertArrayEquals(marked, synchronizer.checksumContent("/app/app.schema", withKeys), "and only once");
        assertSame(withoutKeys, synchronizer.checksumContent("/app/app.schema", withoutKeys));
    }

    /**
     * #9910: a schema that declares a large-text column is parsed again once after the upgrade, so its
     * alter widens a column cut before #9886; a schema with foreign keys and no large text keeps the
     * checksum of #9488 and is not parsed again.
     */
    @Test
    void aSchemaWithALargeTextColumnIsChecksummedApartFromItsBytesAndFromRelease9488() {
        byte[] withKeys = SCHEMA.getBytes(StandardCharsets.UTF_8);
        byte[] withLargeText = "{\"schema\": {\"structures\": [{\"columns\": [{\"name\": \"TRACE\", \"type\": \"CLOB\"}]}]}}".getBytes(
                StandardCharsets.UTF_8);
        byte[] withKeysAsOf9488 = (SCHEMA + "\nrelation-indexes:1").getBytes(StandardCharsets.UTF_8);

        byte[] marked = synchronizer.checksumContent("/app/app.schema", withLargeText);

        assertFalse(Arrays.equals(withLargeText, marked), "parsed again by the first pass after an upgrade");
        assertArrayEquals(marked, synchronizer.checksumContent("/app/app.schema", withLargeText), "and only once");
        assertArrayEquals(withKeysAsOf9488, synchronizer.checksumContent("/app/app.schema", withKeys),
                "a schema without a large text is not parsed again");

        byte[] withKeysAndLargeText = SCHEMA.replace("{\"name\": \"LINE_PARENT\", \"type\": \"INTEGER\", \"nullable\": true}",
                "{\"name\": \"LINE_PARENT\", \"type\": \"INTEGER\", \"nullable\": true}, {\"name\": \"LINE_NOTE\", \"type\": \"CLOB\"}")
                                            .getBytes(StandardCharsets.UTF_8);
        assertFalse(Arrays.equals(withKeysAndLargeText, withKeys), "the fixture declares a large text next to its foreign keys");
        assertArrayEquals(
                (new String(withKeysAndLargeText, StandardCharsets.UTF_8) + "\nrelation-indexes:1\nlarge-text-widening:1").getBytes(
                        StandardCharsets.UTF_8),
                synchronizer.checksumContent("/app/app.schema", withKeysAndLargeText), "a schema with both is parsed again once, too");
    }

    private static Table table(Schema schema, String name) {
        return schema.getTables()
                     .stream()
                     .filter(table -> name.equals(table.getName()))
                     .findFirst()
                     .orElseThrow();
    }

}
