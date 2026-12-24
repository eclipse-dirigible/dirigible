/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.ide.template.service.model;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.eclipse.dirigible.components.intent.generator.IntentNaming;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The intent engine builds keys into the catalog the template engine writes for the intent's
 * {@code .model} (dirigible #9497): both must derive the catalog's namespace from the model's name
 * by one rule, or a name with a space, {@code _}, {@code :} or {@code .} sends every action label,
 * dialog text, task name and glue refusal to a namespace nothing writes. In the template engine's
 * package, so it reads the template engine's own, package-private rule.
 */
class IntentCatalogPrefixTest {

    @ParameterizedTest
    @ValueSource(strings = {"sales_orders", "my app", "orders.v2", "a:b", "sales-invoices", "orders"})
    void theIntentEngineNamesTheCatalogAsTheTemplateEngineWritesIt(String name) {
        assertEquals(ModelTranslations.catalogPrefix(name + ".model"), IntentNaming.catalogPrefix(name));
    }
}
