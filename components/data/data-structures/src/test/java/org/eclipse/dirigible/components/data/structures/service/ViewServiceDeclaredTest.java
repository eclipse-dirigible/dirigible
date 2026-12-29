/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.structures.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Set;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.data.structures.domain.Schema;
import org.eclipse.dirigible.components.data.structures.domain.View;
import org.eclipse.dirigible.components.data.structures.repository.ViewRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * A view counts as declared in the data source its file creates it in (#9875): a {@code .view}
 * file's in the default one, a {@code .schema} file's in the one the schema names.
 */
class ViewServiceDeclaredTest {

    private final ViewRepository repository = mock(ViewRepository.class);

    private final ViewService service = new ViewService(repository);

    @AfterEach
    void resetTheDefaultName() {
        Configuration.remove(DirigibleConfig.DEFAULT_DATA_SOURCE_NAME.getKey());
    }

    @Test
    void aViewIsDeclaredInTheDataSourceItsFileCreatesItIn() {
        when(repository.findByNameAndRetiredFromIsNull("ORDER_TOTAL")).thenReturn(List.of(view(null)));
        when(repository.findByNameAndRetiredFromIsNull("ORDER_SUM")).thenReturn(List.of(view(schema("Reports_DB"))));
        when(repository.findByNameAndRetiredFromIsNull("ORDER_COUNT")).thenReturn(List.of(view(schema(""))));

        assertTrue(service.isDeclared("ORDER_TOTAL", null));
        assertTrue(service.isDeclared("ORDER_TOTAL", "DefaultDB"));
        assertFalse(service.isDeclared("ORDER_TOTAL", "Reports_DB"));
        assertTrue(service.isDeclared("ORDER_SUM", "Reports_DB"));
        assertFalse(service.isDeclared("ORDER_SUM", null));
        assertTrue(service.isDeclared("ORDER_COUNT", null), "a schema without a data source is in the default one");
        assertFalse(service.isDeclared("HAND_MADE", null));
    }

    @Test
    void aSchemaNamingTheConfiguredDefaultIsInTheDefaultDataSource() {
        Configuration.set(DirigibleConfig.DEFAULT_DATA_SOURCE_NAME.getKey(), "Main_DB");
        when(repository.findByNameAndRetiredFromIsNull("ORDER_SUM")).thenReturn(List.of(view(schema("Main_DB"))));

        assertTrue(service.isDeclared("ORDER_SUM", null));
        assertTrue(service.isDeclared("ORDER_SUM", "DefaultDB"));
    }

    private static Schema schema(String dataSource) {
        Schema schema = new Schema("/orders/orders.schema", "orders", "", Set.of());
        schema.setDataSource(dataSource);
        return schema;
    }

    private static View view(Schema schema) {
        View view = new View("/orders/order.view", "ORDER", "", Set.of(), "VIEW", null, "SELECT 1");
        view.setSchemaReference(schema);
        return view;
    }
}
