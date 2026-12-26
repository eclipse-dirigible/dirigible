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

import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.eclipse.dirigible.components.base.artefact.ArtefactLifecycle;
import org.eclipse.dirigible.components.data.structures.domain.Schema;
import org.eclipse.dirigible.components.data.structures.service.SchemaService;
import org.eclipse.dirigible.components.data.structures.service.TableService;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

/**
 * What the database holds for a {@code .schema} file through its life: a schema the database
 * refused in part heals on an idle instance, and neither its retry nor a new tenant brings back
 * what the file no longer declares (dirigible #9860).
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SchemaLifecycleIT extends StructuresLifecycleIntegrationTest {

    @Autowired
    private SchemaService schemaService;
    @Autowired
    private TableService tableService;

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

        awaitFailed("items.schema", "SL_LATE");
        assertItems();
        in(tenant, this::assertItems);

        publishSomethingElse();
        awaitFailed("items.schema", "SL_LATE");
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
    void theEmptyTablesOfARemovedFileStay() throws SQLException {
        publish("bare.schema", schema(table("SL_BARE", "", column("ID"))));

        remove("bare.schema");

        assertThat(exists("SL_BARE")).isTrue();
        assertThat(tableService.findByLocation(location("bare.schema"))).isEmpty();
    }

    /**
     * A retry records its state tenant by tenant, so the schema may read CREATED while one is running.
     */
    private void awaitFailed(String file, String reason) {
        await().atMost(Duration.ofSeconds(60))
               .untilAsserted(() -> {
                   assertThat(schemaAt(file).getLifecycle()).isEqualTo(ArtefactLifecycle.FAILED);
                   assertThat(schemaAt(file).getError()).contains(reason);
               });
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
}
