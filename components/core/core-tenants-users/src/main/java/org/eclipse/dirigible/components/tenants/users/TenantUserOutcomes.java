/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.tenants.users;

import static java.util.Map.entry;

import java.util.Map;
import java.util.Optional;

import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.base.refusal.RefusalMessages;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;

/**
 * The sentence an Owner reads for why the provisioning system did not apply a change (#8856): a
 * code the platform knows is translated by the server from the catalog
 * ({@code application-core:refusals.tenantUsers.outcome.<CODE>}), so the page only shows it. A
 * {@code FAILED} that carries the provisioning system's own message names it inside the translated
 * sentence - a third party's text is passed as it is, never translated - and an unknown code keeps
 * that message alone.
 */
@Component
@Conditional(TenantUsersEnabledCondition.class)
class TenantUserOutcomes {

    /** The code of a change that could not be carried out at all. */
    static final String FAILED = "FAILED";

    /** The sentence of each code the platform knows, with its catalog key and default-language text. */
    private static final Map<String, Refusal> SENTENCES = Map.ofEntries(
            entry("FAILED",
                    Refusal.conflict("application-core:refusals.tenantUsers.outcome.FAILED", "The change could not be carried out.")),
            entry("REVISION_CONFLICT",
                    Refusal.conflict("application-core:refusals.tenantUsers.outcome.REVISION_CONFLICT",
                            "The user changed in the meantime. Reload and try again.")),
            entry("ALREADY_MEMBER",
                    Refusal.conflict("application-core:refusals.tenantUsers.outcome.ALREADY_MEMBER",
                            "The person is already a member of this tenant.")),
            entry("NOT_A_MEMBER",
                    Refusal.conflict("application-core:refusals.tenantUsers.outcome.NOT_A_MEMBER",
                            "The person is not a member of this tenant.")),
            entry("LAST_OWNER",
                    Refusal.conflict("application-core:refusals.tenantUsers.outcome.LAST_OWNER",
                            "The tenant would be left without an owner.")),
            entry("INVALID_ROLE",
                    Refusal.conflict("application-core:refusals.tenantUsers.outcome.INVALID_ROLE",
                            "One of the roles is not a role of this application.")),
            entry("NO_ROLES", Refusal.conflict("application-core:refusals.tenantUsers.outcome.NO_ROLES", "No role was chosen.")),
            entry("TENANT_NOT_ACTIVE",
                    Refusal.conflict("application-core:refusals.tenantUsers.outcome.TENANT_NOT_ACTIVE", "The tenant is not active.")),
            entry("WORKSPACE_NOT_PROVISIONED",
                    Refusal.conflict("application-core:refusals.tenantUsers.outcome.WORKSPACE_NOT_PROVISIONED",
                            "The application is not provisioned for this tenant yet.")),
            entry("ACCOUNT_MISSING",
                    Refusal.conflict("application-core:refusals.tenantUsers.outcome.ACCOUNT_MISSING", "The person has no account.")),
            entry("SEAT_LIMIT",
                    Refusal.conflict("application-core:refusals.tenantUsers.outcome.SEAT_LIMIT", "Every seat of the tenant was taken.")),
            entry("IDENTITY_MISSING",
                    Refusal.conflict("application-core:refusals.tenantUsers.outcome.IDENTITY_MISSING", "The person has no sign-in.")),
            entry("ORGANIZATION_NOT_ACTIVE",
                    Refusal.conflict("application-core:refusals.tenantUsers.outcome.ORGANIZATION_NOT_ACTIVE",
                            "The organization is not active.")),
            entry("ACCOUNT_NOT_PROVISIONED",
                    Refusal.conflict("application-core:refusals.tenantUsers.outcome.ACCOUNT_NOT_PROVISIONED",
                            "The application is not provisioned for this tenant yet.")),
            entry("ACCOUNT_SUSPENDED",
                    Refusal.conflict("application-core:refusals.tenantUsers.outcome.ACCOUNT_SUSPENDED",
                            "This tenant is suspended. Users cannot be changed until it is resumed.")),
            entry("WRONG_APPLICATION", Refusal.conflict("application-core:refusals.tenantUsers.outcome.WRONG_APPLICATION",
                    "The request came from another application than the tenant's, so it was not applied.")));

    /** The platform's refusal translation. */
    private final RefusalMessages messages;

    /**
     * Instantiates the outcomes.
     *
     * @param messages the platform's refusal translation
     */
    TenantUserOutcomes(RefusalMessages messages) {
        this.messages = messages;
    }

    /**
     * A user as an Owner reads it: its outcome in a language.
     *
     * @param user the user
     * @param language the language, or empty for the default text
     * @return the user, its outcome translated where the platform knows the code
     */
    TenantUserView translated(TenantUserView user, Optional<String> language) {
        TenantUserView.Outcome outcome = user.lastError();
        if (outcome == null) {
            return user;
        }
        Refusal sentence = FAILED.equals(outcome.code()) && outcome.message() != null && !outcome.message()
                                                                                                 .isBlank() ? failedWith(outcome.message())
                                                                                                         : SENTENCES.get(outcome.code());
        if (sentence == null) {
            return user;
        }
        return user.withLastError(
                new TenantUserView.Outcome(outcome.code(), messages.message(sentence, language), sentence.getMessageKey()));
    }

    /**
     * A change that could not be carried out, with what the provisioning system said about it - a third
     * party's text, passed into the translated sentence as it is.
     */
    private static Refusal failedWith(String detail) {
        return Refusal.conflict("application-core:refusals.tenantUsers.outcome.FAILED_DETAIL",
                "The change could not be carried out: {detail}", "detail", detail);
    }
}
