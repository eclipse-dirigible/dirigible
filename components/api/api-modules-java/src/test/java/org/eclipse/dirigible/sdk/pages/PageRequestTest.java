/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.sdk.pages;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;

class PageRequestTest {

    @Test
    void aRouteVariableIsReadByItsName() {
        PageRequest request = new PageRequest("/product/blue-shirt", Map.of("slug", "blue-shirt"), Map.of(), "en");

        assertEquals("blue-shirt", request.pathParam("slug"));
    }

    @Test
    void aVariableTheRouteDoesNotDeclareIsAMistakeOfTheHandler() {
        PageRequest request = new PageRequest("/products", Map.of(), Map.of(), "en");

        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, () -> request.pathParam("slug"));
        assertTrue(refused.getMessage()
                          .contains("slug"));
    }

    @Test
    void aQueryParameterAnswersItsFirstValueOrNothing() {
        PageRequest request = new PageRequest("/products", Map.of(), Map.of("sort", List.of("price", "name"), "empty", List.of()), "en");

        assertEquals(Optional.of("price"), request.queryParam("sort"));
        assertEquals(Optional.empty(), request.queryParam("empty"));
        assertEquals(Optional.empty(), request.queryParam("page"));
    }

    @Test
    void theRequestKeepsItsOwnCopyOfWhatItWasGiven() {
        Map<String, String> variables = new HashMap<>(Map.of("slug", "blue-shirt"));
        List<String> values = new ArrayList<>(List.of("price"));
        Map<String, List<String>> query = new HashMap<>(Map.of("sort", values));
        PageRequest request = new PageRequest("/product/blue-shirt", variables, query, "en");

        variables.put("slug", "changed");
        values.add("name");

        assertEquals("blue-shirt", request.pathParam("slug"));
        assertEquals(List.of("price"), request.queryParams()
                                              .get("sort"));
        assertThrows(UnsupportedOperationException.class, () -> request.pathParams()
                                                                       .put("other", "value"));
    }
}
