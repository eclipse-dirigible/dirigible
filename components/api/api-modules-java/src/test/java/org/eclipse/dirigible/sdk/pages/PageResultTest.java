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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class PageResultTest {

    @Test
    void aViewCarriesItsFileAndItsDataInTheOrderAdded() {
        PageResult result = PageResult.view("pages/product.ssr.html")
                                      .with("product", "shirt")
                                      .with("related", List.of())
                                      .with("badge", null);

        assertEquals(PageResult.Kind.VIEW, result.kind());
        assertEquals("pages/product.ssr.html", result.template());
        assertEquals(List.of("product", "related", "badge"), List.copyOf(result.model()
                                                                               .keySet()));
        assertNull(result.model()
                         .get("badge"));
        assertTrue(result.indexable());
        assertNull(result.canonical());
        assertNull(result.cacheControl());
    }

    @Test
    void addingToAResultLeavesTheOriginalAsItWas() {
        PageResult base = PageResult.view("pages/home.ssr.html");
        PageResult extended = base.with("title", "Home")
                                  .canonical("/")
                                  .cacheControl("public, max-age=60")
                                  .noIndex();

        assertTrue(base.model()
                       .isEmpty());
        assertTrue(base.indexable());
        assertEquals("Home", extended.model()
                                     .get("title"));
        assertEquals("/", extended.canonical());
        assertEquals("public, max-age=60", extended.cacheControl());
        assertFalse(extended.indexable());
    }

    @Test
    void theDataOfAResultCannotBeChangedFromOutside() {
        PageResult result = PageResult.view("pages/home.ssr.html")
                                      .with("title", "Home");

        assertThrows(UnsupportedOperationException.class, () -> result.model()
                                                                      .put("title", "Other"));
    }

    @Test
    void aResultThatIsNotAPageIsNeverIndexed() {
        assertEquals(PageResult.Kind.NOT_FOUND, PageResult.notFound()
                                                          .kind());
        assertFalse(PageResult.notFound()
                              .indexable());
        assertEquals(PageResult.Kind.GONE, PageResult.gone()
                                                     .kind());
        assertFalse(PageResult.gone()
                              .indexable());
    }

    @Test
    void aRedirectCarriesItsTargetAndItsKind() {
        PageResult temporary = PageResult.redirect("/products");
        PageResult permanent = PageResult.permanentRedirect("https://example.com/products");

        assertEquals(PageResult.Kind.REDIRECT, temporary.kind());
        assertEquals("/products", temporary.location());
        assertEquals(PageResult.Kind.PERMANENT_REDIRECT, permanent.kind());
        assertEquals("https://example.com/products", permanent.location());
        assertNull(permanent.template());
    }

    @Test
    void aMissingFileOrTargetIsRefusedWhereItIsWritten() {
        assertThrows(NullPointerException.class, () -> PageResult.view(null));
        assertThrows(NullPointerException.class, () -> PageResult.redirect(null));
        assertThrows(NullPointerException.class, () -> PageResult.permanentRedirect(null));
    }
}
