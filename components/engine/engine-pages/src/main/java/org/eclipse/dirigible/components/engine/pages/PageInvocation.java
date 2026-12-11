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

import java.util.function.Supplier;

import org.eclipse.dirigible.components.base.context.ThreadLanguage;

/**
 * Runs the application's code of a page - its handler, and the render that reads its data - the way
 * that code expects to run: with the class loader of its own generation on the thread, and with the
 * page's language bound, so the application's repositories return translated rows and the texts of
 * the page are read in the same language.
 *
 * <p>
 * The tenant and its configuration are bound by the request's filters before this is reached.
 */
final class PageInvocation {

    private PageInvocation() {}

    /**
     * Runs application code.
     *
     * @param <T> what the code answers
     * @param loader the class loader the handler was loaded by
     * @param language the language of the page
     * @param work the code
     * @return what the code answers
     */
    static <T> T call(ClassLoader loader, String language, Supplier<T> work) {
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        thread.setContextClassLoader(loader);
        try (ThreadLanguage.Scope bound = ThreadLanguage.bind(language)) {
            return work.get();
        } finally {
            thread.setContextClassLoader(previous);
        }
    }
}
