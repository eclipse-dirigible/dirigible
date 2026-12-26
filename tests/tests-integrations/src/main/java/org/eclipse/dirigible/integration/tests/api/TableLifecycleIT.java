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

import org.eclipse.dirigible.components.base.artefact.ArtefactLifecycle;
import org.eclipse.dirigible.components.data.structures.domain.Table;
import org.eclipse.dirigible.components.data.structures.service.TableService;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

/**
 * What the database refuses for a {@code .table} file is recorded FAILED with its reason and heals
 * (dirigible #9858): the creation of the table, and the drop of the empty table of a removed file -
 * never of one that holds rows.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class TableLifecycleIT extends StructuresLifecycleIntegrationTest {

    @Autowired
    private TableService tableService;

    @Override
    protected String project() {
        return "table-lifecycle-it";
    }

    @Test
    void aRefusedCreationIsRecordedFailedAndHealsOnAnIdleInstance() throws SQLException {
        DirigibleTestTenant tenant = provisionTenant("tl-orders");
        publish("customer.table", table("TL_CUSTOMER", ""));
        // H2 refuses the table for the name of its check, PostgreSQL for its own, which a sequence holds
        execute("CREATE TABLE \"TL_BLOCKER\" (\"ID\" INTEGER, CONSTRAINT \"TL_ORDER_CHECK\" CHECK (\"ID\" > 0))");
        execute("CREATE SEQUENCE \"TL_ORDER\"");
        String order = table("TL_ORDER",
                ", \"constraints\": {\"checks\": [{\"name\": \"TL_ORDER_CHECK\", \"expression\": \"\\\"SIZE\\\" > 0\"}],"
                        + "\"foreignKeys\": [{\"name\": \"TL_ORDER_FK\", \"columns\": [\"CUSTOMER\"], \"referencedTable\": \"TL_CUSTOMER\","
                        + " \"referencedColumns\": [\"ID\"]}]}");

        publish("order.table", order);

        assertThat(exists("TL_ORDER")).isFalse();
        awaitFailed("order.table", "TL_ORDER");
        in(tenant, () -> assertThat(foreignKeys("TL_ORDER")).isEqualTo(1));

        execute("DROP TABLE \"TL_BLOCKER\"");
        execute("DROP SEQUENCE \"TL_ORDER\"");

        await().atMost(Duration.ofSeconds(60))
               .untilAsserted(() -> assertThat(tableAt("order.table").getLifecycle()).isEqualTo(ArtefactLifecycle.CREATED));
        // the state is recorded tenant by tenant, so CREATED may be read before the last one is attempted
        await().atMost(Duration.ofSeconds(60))
               .untilAsserted(() -> assertThat(foreignKeys("TL_ORDER")).isEqualTo(1));
        await().atMost(Duration.ofSeconds(60))
               .until(() -> !synchronizationProcessor.isFailedRetryPending());
        assertThat(tableAt("order.table").getLifecycle()).isEqualTo(ArtefactLifecycle.CREATED);
        assertThat(tableAt("order.table").getError()).isNullOrEmpty();
    }

    @Test
    void anEmptyTableLeavesTogetherWithTheViewReadingIt() throws SQLException {
        publish("city.table", table("TL_CITY", ""));
        publish("cities.view", "{\"name\": \"TL_CITIES\", \"type\": \"VIEW\", \"query\": \"SELECT \\\"ID\\\" FROM \\\"TL_CITY\\\"\"}");
        assertThat(exists("TL_CITIES")).isTrue();

        remove("city.table", "cities.view");

        assertThat(exists("TL_CITIES")).isFalse();
        assertThat(exists("TL_CITY")).isFalse();
        assertThat(tablesAt("city.table")).isEmpty();
    }

    @Test
    void aDropRefusedInOneTenantIsRecordedAndHealsOnAnIdleInstance() throws SQLException {
        DirigibleTestTenant tenant = provisionTenant("tl-towns");
        publish("town.table", table("TL_TOWN", ""));
        in(tenant, () -> execute("CREATE VIEW \"TL_READER\" AS SELECT \"ID\" FROM \"TL_TOWN\""));

        remove("town.table");

        assertThat(exists("TL_TOWN")).isFalse();
        in(tenant, () -> assertThat(exists("TL_TOWN")).isTrue());
        awaitFailed("town.table", "TL_TOWN", "TL_READER", tenant.getId());

        in(tenant, () -> execute("DROP VIEW \"TL_READER\""));

        await().atMost(Duration.ofSeconds(60))
               .untilAsserted(() -> assertThat(tablesAt("town.table")).isEmpty());
        in(tenant, () -> assertThat(exists("TL_TOWN")).isFalse());
    }

    @Test
    void aTableWithRowsStaysInItsTenantAndKeepsItsArtefact() throws SQLException {
        DirigibleTestTenant tenant = provisionTenant("tl-roads");
        publish("road.table", table("TL_ROAD", ""));
        in(tenant, () -> execute("INSERT INTO \"TL_ROAD\" VALUES (1, 10, NULL)"));

        remove("road.table");
        publishSomethingElse();

        assertThat(exists("TL_ROAD")).isFalse();
        in(tenant, () -> assertThat(sum("SIZE", "TL_ROAD")).isEqualTo(10));
        assertThat(tableAt("road.table").getLifecycle()).as("rows are no refusal: nothing is retried or reported")
                                                        .isEqualTo(ArtefactLifecycle.CREATED);
        assertThat(synchronizationProcessor.isFailedRetryPending()).isFalse();
    }

    @Test
    void tablesReferringToEachOtherLeaveTogether() throws SQLException {
        write("hen.table", table("TL_HEN", reference("TL_HEN_FK", "TL_EGG")));
        publish("egg.table", table("TL_EGG", reference("TL_EGG_FK", "TL_HEN")));
        publishSomethingElse();
        assertThat(foreignKeys("TL_HEN")).isEqualTo(1);
        assertThat(foreignKeys("TL_EGG")).isEqualTo(1);

        remove("hen.table", "egg.table");

        assertThat(exists("TL_HEN")).isFalse();
        assertThat(exists("TL_EGG")).isFalse();
        assertThat(tablesAt("hen.table")).isEmpty();
        assertThat(tablesAt("egg.table")).isEmpty();
    }

    @Test
    void aRenamedFileKeepsItsTable() throws SQLException {
        publish("lake.table", table("TL_LAKE", ""));

        write("pond.table", table("TL_LAKE", ""));
        remove("lake.table");

        assertThat(exists("TL_LAKE")).isTrue();
        assertThat(tablesAt("lake.table")).isEmpty();
    }

    @Test
    void aFormerNameOfTheFileIsNotCreatedForANewTenantAndItsTableStays() throws SQLException {
        publish("hill.table", table("TL_HILL", ""));

        publish("hill.table", table("TL_UPLAND", ""));

        assertThat(exists("TL_HILL")).isTrue();
        assertThat(tablesAt("hill.table")).extracting(Table::getName)
                                          .containsExactly("TL_UPLAND");
        DirigibleTestTenant late = provisionTenant("tl-hills-late");
        in(late, () -> {
            assertThat(exists("TL_UPLAND")).isTrue();
            assertThat(exists("TL_HILL")).isFalse();
        });
    }

    /**
     * A retry records its state tenant by tenant, so the table may read CREATED while one is running.
     */
    private void awaitFailed(String file, String... reason) {
        await().atMost(Duration.ofSeconds(60))
               .untilAsserted(() -> {
                   assertThat(tableAt(file).getLifecycle()).isEqualTo(ArtefactLifecycle.FAILED);
                   assertThat(tableAt(file).getError()).contains(reason);
               });
    }

    private Table tableAt(String file) {
        List<Table> found = tablesAt(file);
        assertThat(found).hasSize(1);
        return found.get(0);
    }

    private List<Table> tablesAt(String file) {
        return tableService.findByLocation(location(file));
    }

    private static String reference(String name, String to) {
        return ", \"constraints\": {\"foreignKeys\": [{\"name\": \"" + name + "\", \"columns\": [\"CUSTOMER\"], \"referencedTable\": \""
                + to + "\", \"referencedColumns\": [\"ID\"]}]}";
    }

    private static String table(String name, String attributes) {
        return "{\"name\": \"" + name + "\", \"type\": \"TABLE\"" + attributes + ", \"columns\": ["
                + "{\"name\": \"ID\", \"type\": \"INTEGER\", \"primaryKey\": true, \"nullable\": false},"
                + "{\"name\": \"SIZE\", \"type\": \"INTEGER\", \"nullable\": true},"
                + "{\"name\": \"CUSTOMER\", \"type\": \"INTEGER\", \"nullable\": true}]}";
    }
}
