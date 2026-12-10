/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.parser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.eclipse.dirigible.components.intent.model.FieldIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.junit.jupiter.api.Test;

/**
 * A generated key's floor (#9275): {@code generated: { from: N }} on a primary key is a generated
 * key whose values start at {@code N}; anywhere else, or with a value that is not a positive whole
 * number in the key's range, it is refused at parse time.
 */
class GeneratedFloorIntentTest {

    private static final String PLACES = """
            name: places
            entities:
              - name: City
                fields:
                  - { name: id, type: long, primaryKey: true, generated: { from: 1000000000000 } }
                  - { name: name, type: string }
            """;

    @Test
    void theObjectFormIsAGeneratedKeyWithItsFloor() {
        FieldIntent id = field(IntentParser.parse(PLACES), "id");

        assertTrue(id.isGenerated());
        assertEquals(1_000_000_000_000L, id.getGeneratedFrom());
    }

    @Test
    void theBooleanFormHasNoFloor() {
        FieldIntent id = field(IntentParser.parse(PLACES.replace("generated: { from: 1000000000000 }", "generated: true")), "id");

        assertTrue(id.isGenerated());
        assertNull(id.getGeneratedFrom());
    }

    @Test
    void anIntegerKeyTakesAFloorInItsRange() {
        FieldIntent id = field(IntentParser.parse(PLACES.replace("type: long", "type: integer")
                                                        .replace("1000000000000", "1000000")),
                "id");

        assertEquals(1_000_000L, id.getGeneratedFrom());
    }

    @Test
    void aFloorBeyondAnIntegerKeyIsRefused() {
        assertRefused(PLACES.replace("type: long", "type: integer"),
                "field [id] generated from [1000000000000] does not fit an integer key (at most 2147483647) - declare the key type: long");
    }

    @Test
    void aFloorOnAFieldThatIsNotTheKeyIsRefused() {
        assertRefused(PLACES.replace("{ name: name, type: string }", "{ name: code, type: long, generated: { from: 5 } }"),
                "field [code] generated from applies to the primary key");
    }

    @Test
    void aFloorThatIsNotAPositiveWholeNumberIsRefused() {
        assertRefused(PLACES.replace("1000000000000", "0"), "field [id] generated from [0] must be a positive whole number");
        assertRefused(PLACES.replace("1000000000000", "1.5"), "field [id] generated from [1.5] must be a positive whole number");
        assertRefused(PLACES.replace("1000000000000", "lots"), "field [id] generated from [lots] must be a positive whole number");
        assertRefused(PLACES.replace("{ from: 1000000000000 }", "{}"), "field [id] generated from [null] must be a positive whole number");
    }

    @Test
    void anUnknownKeyInTheObjectFormIsRefused() {
        assertRefused(PLACES.replace("{ from: 1000000000000 }", "{ from: 1000000000000, by: 10 }"), "unknown key [by]");
    }

    private static FieldIntent field(IntentModel model, String name) {
        return model.getEntities()
                    .get(0)
                    .getFields()
                    .stream()
                    .filter(field -> name.equals(field.getName()))
                    .findFirst()
                    .orElseThrow();
    }

    private static void assertRefused(String yaml, String expected) {
        IntentValidationException exception = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));

        assertTrue(exception.getMessage()
                            .contains(expected),
                () -> "expected an issue containing [" + expected + "] but got: " + exception.getMessage());
    }
}
