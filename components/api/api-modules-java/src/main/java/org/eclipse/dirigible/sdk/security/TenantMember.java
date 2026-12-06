/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.sdk.security;

/**
 * A member of a tenant the platform tells an application about: one who signed in, one the users
 * snapshot of the provisioning system reports present or removed, or one the tenant is told to
 * forget. Handed to every {@link TenantMemberHandler}.
 *
 * <p>
 * The facts are the person's personal data: a handler never writes them to a log line.
 *
 * @param signal what happened
 * @param email the member's e-mail address, trimmed and lower-cased - the key an identity record is
 *        found by
 * @param name the member's display name - the name claim of the identity token on a sign-in - or
 *        {@code null} when the signal carries none (a snapshot, an erasure)
 */
public record TenantMember(Signal signal, String email, String name) {

    /** What the platform tells about a member. */
    public enum Signal {

        /** The member signed in to the tenant. */
        SIGN_IN,

        /** The users snapshot reports the member present (invited or assigned). */
        SNAPSHOT,

        /** The users snapshot reports the member removed. */
        REMOVED,

        /** The tenant is told to forget the member: their personal data is to be erased. */
        FORGET
    }

    /** The fact {@code email}. */
    public static final String EMAIL = "email";

    /** The fact {@code name}. */
    public static final String NAME = "name";

    /**
     * The first of the named facts the member carries a value for, so {@code firstOf("name", "email")}
     * reads the name claim and falls back to the e-mail.
     *
     * @param facts the facts, in the order they are tried: {@link #EMAIL}, {@link #NAME}
     * @return the first non-blank value, or {@code null} when none of them has one
     * @throws IllegalArgumentException for a fact a member does not carry
     */
    public String firstOf(String... facts) {
        for (String fact : facts) {
            String value = switch (fact) {
                case EMAIL -> email;
                case NAME -> name;
                default -> throw new IllegalArgumentException("A tenant member carries no fact [" + fact + "]");
            };
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }
}
