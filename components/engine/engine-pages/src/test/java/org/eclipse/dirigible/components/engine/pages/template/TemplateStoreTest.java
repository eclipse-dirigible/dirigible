/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.pages.template;

import static org.eclipse.dirigible.components.engine.pages.template.TestTemplates.PROJECT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.ObjectMapper;

class TemplateStoreTest {

    private static final String PAGE = "pages/page.ssr.html";

    private final TestTemplates.Files files = new TestTemplates.Files();

    private final TemplateStore store =
            new TemplateStore(files, new TemplateCompiler(new PageExpressions(new PageFunctions(new ObjectMapper()))));

    @Test
    void aFileIsCompiledOnceAndReusedWhileItDoesNotChange() {
        files.put(PAGE, "<p>{{ name }}</p>");

        CompiledTemplate first = store.get(PROJECT, PAGE);
        CompiledTemplate second = store.get(PROJECT, PAGE);

        assertSame(first, second);
        assertEquals(1, files.reads());
        assertEquals("/shop/pages/page.ssr.html", first.path());
    }

    @Test
    void aChangedFileIsCompiledAgainOnItsNextUse() {
        files.put(PAGE, "<p>old</p>");
        CompiledTemplate old = store.get(PROJECT, PAGE);

        files.put(PAGE, "<p>new</p>");
        CompiledTemplate fresh = store.get(PROJECT, PAGE);

        assertNotSame(old, fresh);
        assertEquals(new Node.Text("<p>new</p>"), fresh.body()
                                                       .getFirst());
    }

    @Test
    void aFileThatWasRemovedIsGoneOnItsNextUse() {
        files.put(PAGE, "<p>x</p>");
        store.get(PROJECT, PAGE);
        assertTrue(store.exists(PROJECT, PAGE));

        files.remove(PAGE);

        assertFalse(store.exists(PROJECT, PAGE));
        PageTemplateException missing = assertThrows(PageTemplateException.class, () -> store.get(PROJECT, PAGE));
        assertEquals("/shop/pages/page.ssr.html", missing.getTemplate());
        assertTrue(missing.getMessage()
                          .contains("no such page file"),
                missing.getMessage());
    }

    @Test
    void aFileThatDoesNotCompileIsCompiledAgainOnEveryUseUntilItDoes() {
        files.put(PAGE, "<!--ssr:if x-->");
        assertThrows(PageTemplateException.class, () -> store.get(PROJECT, PAGE));
        assertThrows(PageTemplateException.class, () -> store.get(PROJECT, PAGE));
        assertEquals(2, files.reads());

        files.put(PAGE, "<!--ssr:if x-->y<!--ssr:end-->");

        assertEquals(1, store.get(PROJECT, PAGE)
                             .body()
                             .size());
    }

    @Test
    void clearingTheStoreCompilesEveryFileAgain() {
        files.put(PAGE, "<p>x</p>");
        CompiledTemplate before = store.get(PROJECT, PAGE);

        store.clear();

        assertNotSame(before, store.get(PROJECT, PAGE));
        assertEquals(2, files.reads());
    }

    @Test
    void resettingThePageFilesKeepsThemRendering() {
        PageTemplates templates = TestTemplates.over(files.put(PAGE, "<p>{{ name }}</p>"));
        assertEquals("<p>Shirt</p>", templates.render(PROJECT, PAGE, Map.of("name", "Shirt"), TestTemplates.context()));

        templates.reset();

        assertEquals("<p>Shirt</p>", templates.render(PROJECT, PAGE, Map.of("name", "Shirt"), TestTemplates.context()));
        assertTrue(templates.exists(PROJECT, PAGE));
        assertFalse(templates.exists(PROJECT, "pages/other.ssr.html"));
    }
}
