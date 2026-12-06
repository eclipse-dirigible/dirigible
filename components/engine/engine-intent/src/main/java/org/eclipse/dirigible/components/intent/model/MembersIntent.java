/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.model;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An identity entity's {@code members:} (#9180) - the record the application makes and keeps for
 * every member of the tenant, so that a person the provisioning system adds signs in to personal
 * pages that already resolve to them:
 *
 * <pre>
 * members:
 *   create: [signIn, snapshot]          # the platform signals that make the record
 *   set: { email: "{email}", name: "{name|email}" }
 *   removed: { set: { active: false } } # a member the users snapshot reports removed
 *   forget: { set: { username: "{erased}", name: "{erased}", email: null } }
 * </pre>
 *
 * The record is keyed on the entity's {@code identity} field, which holds the member's e-mail
 * address lower-cased: exactly one record per member, an existing one adopted and never
 * overwritten, a removed member's record never deleted. The signals exist only where the tenant's
 * users are managed by the platform's provisioning API; elsewhere the key generates a handler that
 * is never called.
 */
public class MembersIntent {

    /** The {@code create:} signal of a sign-in. */
    public static final String SIGN_IN = "signIn";

    /** The {@code create:} signal of a users snapshot reporting the member present. */
    public static final String SNAPSHOT = "snapshot";

    /** The platform signals that make the record: {@code signIn}, {@code snapshot}, or both. */
    private List<String> create = new ArrayList<>();

    /**
     * The values a new record is made with, by field - a literal, {@code null}, or a member fact
     * ({@code "{email}"}, {@code "{name}"}, {@code "{name|email}"}). The identity field is set by the
     * platform and is never named here.
     */
    private Map<String, Object> set = new LinkedHashMap<>();

    /**
     * What is written on the record of a member the users snapshot reports removed - never a delete.
     */
    private MembersWriteIntent removed;

    /** What is written on the record of a person the tenant is told to forget - their data blanked. */
    private MembersWriteIntent forget;

    public List<String> getCreate() {
        return create == null ? List.of() : create;
    }

    public void setCreate(List<String> create) {
        this.create = create;
    }

    public Map<String, Object> getSet() {
        return set == null ? Map.of() : set;
    }

    public void setSet(Map<String, Object> set) {
        this.set = set;
    }

    public MembersWriteIntent getRemoved() {
        return removed;
    }

    public void setRemoved(MembersWriteIntent removed) {
        this.removed = removed;
    }

    public MembersWriteIntent getForget() {
        return forget;
    }

    public void setForget(MembersWriteIntent forget) {
        this.forget = forget;
    }

    /**
     * Whether a signal makes the record.
     *
     * @param signal {@link #SIGN_IN} or {@link #SNAPSHOT}
     * @return true when {@code create:} lists it
     */
    public boolean createsOn(String signal) {
        return getCreate().contains(signal);
    }
}
