/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.pages;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** A page rendered for one signed-in user is never kept by a cache that others share. */
class PageAccessTest {

    @Test
    void anAnswerWithoutItsOwnCachingIsPrivateAndRevalidated() {
        assertEquals("private, no-cache", PageAccess.privately(null));
        assertEquals("private, no-cache", PageAccess.privately(" "));
    }

    @Test
    void publicBecomesPrivateAndTheRestIsKept() {
        assertEquals("private, max-age=60", PageAccess.privately("public, max-age=60"));
        assertEquals("private, no-cache", PageAccess.privately("no-cache"));
        assertEquals("private, max-age=60, s-maxage=600", PageAccess.privately("PUBLIC,max-age=60, s-maxage=600"));
    }

    @Test
    void anAnswerAlreadyPrivateOrNeverStoredIsLeftAsItIs() {
        assertEquals("private, max-age=60", PageAccess.privately("private, max-age=60"));
        assertEquals("no-store", PageAccess.privately("no-store"));
    }
}
