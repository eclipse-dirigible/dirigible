/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.base.context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.eclipse.dirigible.components.base.i18n.EffectiveLanguage;
import org.junit.jupiter.api.Test;

import jakarta.servlet.http.HttpServletRequest;

/**
 * The originating user is bound for exactly one scope and never stays on the (pooled) thread
 * (#8228).
 */
class OriginatingUserTest {

    @Test
    void the_user_is_bound_for_the_scope_only() {
        try (OriginatingUser.Binding binding = OriginatingUser.bind("alice")) {
            assertThat(OriginatingUser.get()).contains("alice");
        }

        assertThat(OriginatingUser.get()).isEmpty();
    }

    @Test
    void a_nested_scope_restores_the_outer_user() {
        try (OriginatingUser.Binding outer = OriginatingUser.bind("alice")) {
            try (OriginatingUser.Binding inner = OriginatingUser.bind("bob")) {
                assertThat(OriginatingUser.get()).contains("bob");
            }
            assertThat(OriginatingUser.get()).contains("alice");
        }
    }

    @Test
    void no_user_unbinds_the_outer_one_for_the_scope() {
        try (OriginatingUser.Binding outer = OriginatingUser.bind("alice")) {
            try (OriginatingUser.Binding none = OriginatingUser.bind(null)) {
                assertThat(OriginatingUser.get()).isEmpty();
            }
            try (OriginatingUser.Binding blank = OriginatingUser.bind(" ")) {
                assertThat(OriginatingUser.get()).isEmpty();
            }
            assertThat(OriginatingUser.get()).contains("alice");
        }
    }

    /** The language of the user's write is bound in the same scope (#8776). */
    @Test
    void the_language_is_bound_for_the_scope_only_and_the_outer_one_restored() {
        ThreadLanguage.set("en");
        try {
            try (OriginatingUser.Binding binding = OriginatingUser.bind("alice", "bg")) {
                assertThat(OriginatingUser.get()).contains("alice");
                assertThat(ThreadLanguage.get()).contains("bg");
                try (OriginatingUser.Binding none = OriginatingUser.bind("bob", null)) {
                    assertThat(ThreadLanguage.get()).isEmpty();
                    assertThat(ThreadLanguage.isBoundToNone()).isTrue();
                }
                assertThat(ThreadLanguage.get()).contains("bg");
            }
            assertThat(OriginatingUser.get()).isEmpty();
            assertThat(ThreadLanguage.get()).contains("en");
        } finally {
            ThreadLanguage.clear();
        }
    }

    /** A user bound alone leaves the language as it is - and a language set inside does not leak. */
    @Test
    void a_user_bound_alone_keeps_the_language_and_restores_it() {
        try (OriginatingUser.Binding outer = OriginatingUser.bind("alice", "bg")) {
            try (OriginatingUser.Binding inner = OriginatingUser.bind("bob")) {
                assertThat(ThreadLanguage.get()).contains("bg");
                ThreadLanguage.set("de");
            }
            assertThat(ThreadLanguage.get()).contains("bg");
        }
        assertThat(ThreadLanguage.get()).isEmpty();
    }

    @Test
    void a_throwing_scope_does_not_leave_the_user_behind() {
        assertThatThrownBy(() -> {
            try (OriginatingUser.Binding binding = OriginatingUser.bind("alice", "bg")) {
                throw new IllegalStateException("boom");
            }
        }).isInstanceOf(IllegalStateException.class);

        assertThat(OriginatingUser.get()).isEmpty();
        assertThat(ThreadLanguage.get()).isEmpty();
    }

    /** Closing a binding inside {@code bindNone()} leaves the thread bound to none (#9374). */
    @Test
    void closing_a_binding_restores_a_binding_of_no_language() {
        try (ThreadLanguage.Scope export = ThreadLanguage.bindNone()) {
            try (OriginatingUser.Binding binding = OriginatingUser.bind("alice", "bg")) {
                assertThat(ThreadLanguage.get()).contains("bg");
            }
            assertThat(ThreadLanguage.isBoundToNone()).isTrue();

            try (OriginatingUser.Binding binding = OriginatingUser.bind("alice")) {
                assertThat(ThreadLanguage.isBoundToNone()).isTrue();
            }
            assertThat(ThreadLanguage.isBoundToNone()).isTrue();
        }
        assertThat(ThreadLanguage.isBoundToNone()).isFalse();
        assertThat(ThreadLanguage.get()).isEmpty();
    }

    /**
     * A user bound without a language is not lent the language of whoever sent the request (#9374).
     */
    @Test
    void a_user_without_a_language_does_not_take_the_request_language() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getHeader("Accept-Language")).thenReturn("en");

        try (OriginatingUser.Binding binding = OriginatingUser.bind("alice", null)) {
            assertThat(EffectiveLanguage.find(request)).isEmpty();
        }
        assertThat(EffectiveLanguage.find(request)).isPresent();

        try (OriginatingUser.Binding binding = OriginatingUser.bind("alice", " ")) {
            assertThat(EffectiveLanguage.find(request)).isEmpty();
        }
        assertThat(ThreadLanguage.isBoundToNone()).isFalse();
    }

    /**
     * An unreadable language - the wildcard, or what an external producer stamped - is no language
     * either: the user is not lent the request's (#9374).
     */
    @Test
    void a_user_with_an_unreadable_language_does_not_take_the_request_language() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getHeader("Accept-Language")).thenReturn("en");

        try (OriginatingUser.Binding binding = OriginatingUser.bind("alice", "*")) {
            assertThat(ThreadLanguage.isBoundToNone()).isTrue();
            assertThat(EffectiveLanguage.find(request)).isEmpty();
        }
        try (OriginatingUser.Binding binding = OriginatingUser.bind("alice", "!!")) {
            assertThat(EffectiveLanguage.find(request)).isEmpty();
        }
        assertThat(ThreadLanguage.isBoundToNone()).isFalse();
    }
}
