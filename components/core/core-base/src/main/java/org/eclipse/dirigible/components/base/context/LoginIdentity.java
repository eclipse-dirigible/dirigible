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

/**
 * The one rule by which a stored identity value - the field an application maps its people to the
 * login with, typically an e-mail address or a username typed in by whoever registered the person -
 * names a login: equal once surrounding spaces are dropped and letter case is folded. Such a value
 * is case-insensitive by nature, and a comparison letter for letter both hides a person's own
 * records from them and lets a separation rule (an owner kept off their own approval) silently not
 * apply.
 *
 * <p>
 * The database side of the same rule is {@code upper(trim(column)) = upper(trim(:value))}, which is
 * what {@link #canonical(String)} computes in Java, so a lookup and an in-memory comparison agree.
 */
public final class LoginIdentity {

    private LoginIdentity() {}

    /**
     * Whether the stored identity value names the given login.
     *
     * @param identity the stored identity value
     * @param login the login (user name) to compare it with
     * @return true when both are present and equal under the rule; false when either is null
     */
    public static boolean matches(String identity, String login) {
        return identity != null && login != null && canonical(identity).equals(canonical(login));
    }

    /**
     * The form two identity values are compared in: trimmed and upper-cased in the root locale.
     *
     * @param value an identity value or login, not null
     * @return its canonical form
     */
    public static String canonical(String value) {
        return value.trim()
                    .toUpperCase(Locale.ROOT);
    }
}
