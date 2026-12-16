/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.base.endpoint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.base.context.ThreadLanguage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * A language a request binds to its pooled worker thread ends with the request (#9043): code that
 * calls {@code User.setLanguage} and never clears it - or throws before its {@code finally} - must
 * not answer the next request served by the same thread in that language.
 */
class HttpContextFilterTest {

    private final HttpContextFilter filter = new HttpContextFilter();

    @AfterEach
    void clear() {
        ThreadLanguage.clear();
    }

    @Test
    void a_language_the_request_leaves_bound_ends_with_the_request() throws Exception {
        filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), (request, response) -> ThreadLanguage.set("zz"));

        assertThat(ThreadLanguage.get()).isEmpty();
    }

    @Test
    void a_language_ends_with_the_request_that_failed() {
        assertThatThrownBy(() -> filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), (request, response) -> {
            ThreadLanguage.set("zz");
            throw new IllegalStateException("failed before its finally");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(ThreadLanguage.get()).isEmpty();
    }

    @Test
    void a_request_does_not_inherit_a_language_bound_on_its_thread_before_it() throws Exception {
        ThreadLanguage.set("zz");
        AtomicReference<Optional<String>> seen = new AtomicReference<>();

        filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), (request, response) -> seen.set(ThreadLanguage.get()));

        assertThat(seen.get()).isEmpty();
        assertThat(ThreadLanguage.get()).as("a leaked language is cleared, not restored for the next request (#9375)")
                                        .isEmpty();
    }

    /** A binding of no language the thread arrived with ends too. */
    @Test
    void a_binding_of_no_language_bound_before_the_request_ends_with_it() throws Exception {
        ThreadLanguage.bindNone();

        filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), (request, response) -> {
        });

        assertThat(ThreadLanguage.isBoundToNone()).isFalse();
    }
}
