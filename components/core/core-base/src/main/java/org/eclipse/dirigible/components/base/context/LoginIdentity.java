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

import java.util.Locale;
import java.util.Set;

/**
 * The form in which an application's identity value - the field it maps its people to the login
 * with, typically an e-mail address - is stored and compared: trimmed and lower-cased. The
 * generated repository stores the identity field in this form whatever case it was typed in, and
 * every place that maps a login to it (the personal, partner and owner lookups, a
 * {@code separateFrom: personal} refusal, a task assigned to the record's owner) brings the login
 * to the same form once and then compares exactly.
 */
public final class LoginIdentity {

    private LoginIdentity() {}

    /**
     * The canonical form of an identity value or login.
     *
     * @param value an identity value or login, not null
     * @return the value trimmed and lower-cased in the root locale
     */
    public static String canonical(String value) {
        return value.trim()
                    .toLowerCase(Locale.ROOT);
    }

    /**
     * The assignees a task addressed to the given login may carry: the login as signed in (what a claim
     * records) and its canonical form (what an assignment to a record's owner records, from the stored
     * identity value).
     *
     * @param login the login, not null
     * @return one or two values, compared exactly
     */
    public static Set<String> assigneesOf(String login) {
        String canonical = canonical(login);
        return canonical.equals(login) ? Set.of(login) : Set.of(login, canonical);
    }
}
