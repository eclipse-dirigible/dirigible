/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.sdk.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * dirigible #9539: a write another write collided with is refused with the platform's shared
 * sentence, in the reader's language, carrying its key.
 */
class ConcurrentWriteExceptionTest {

    private static final String BG =
            "Записът беше променен от друга операция, докато се записваше - нищо не е запазено. Презаредете го и опитайте отново.";

    private static final CheckMessages.CatalogReader CATALOGS = (language,
            key) -> "bg".equals(language) && "application-core:generated.checks.recordChangedConcurrently".equals(key) ? BG : null;

    @Test
    void theRefusalReadsTheSharedSentenceInTheReadersLanguageAndCarriesItsKey() {
        IllegalStateException cause = new IllegalStateException("Unexpected row count");
        ConcurrentWriteException refusal = ConcurrentWriteException.collided("bg", CATALOGS, cause);

        assertEquals(BG, refusal.getMessage());
        assertEquals("application-core:generated.checks.recordChangedConcurrently", refusal.getMessageKey());
        assertEquals(Map.of(), refusal.getMessageParams());
        assertSame(cause, refusal.getCause());
    }

    @Test
    void withoutATranslationTheRefusalKeepsTheDefaultText() {
        assertEquals(ConcurrentWriteException.COLLIDED_TEXT, ConcurrentWriteException.collided(null, CATALOGS, null)
                                                                                     .getMessage());
    }
}
