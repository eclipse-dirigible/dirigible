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

import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import org.eclipse.dirigible.components.base.http.roles.ApplicationRoles;
import org.eclipse.dirigible.components.base.http.roles.Roles;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.stereotype.Component;

/**
 * What the users endpoints need beyond their {@code @RolesAllowed}: the tenant they act on - never
 * the default one, which has no users of its own - and, for the page, whether the caller would pass
 * those role checks.
 *
 * <p>
 * The role sets here are the ones {@link TenantUsersEndpoint} declares: managing is for the
 * {@link ApplicationRoles#OWNER} of the selected tenant, a developer or an administrator; reading
 * also for an operator.
 */
@Component
class TenantUsersAccess {

    private static final Logger LOGGER = LoggerFactory.getLogger(TenantUsersAccess.class);

    /**
     * Whether the warning about a principal without an email was written - once, and without its name.
     */
    private static final AtomicBoolean WARNED = new AtomicBoolean();

    /** The authority prefix of a role. */
    private static final String ROLE_PREFIX = "ROLE_";

    /** The roles that manage users - as {@code TenantUsersEndpoint} declares them. */
    static final Set<String> MANAGERS = Set.of(ApplicationRoles.OWNER, Roles.RoleNames.DEVELOPER, Roles.RoleNames.ADMINISTRATOR);

    /** The roles that read users - as {@code TenantUsersEndpoint} declares them. */
    static final Set<String> READERS =
            Set.of(ApplicationRoles.OWNER, Roles.RoleNames.DEVELOPER, Roles.RoleNames.ADMINISTRATOR, Roles.RoleNames.OPERATOR);

    /** The tenant context. */
    private final TenantContext tenantContext;

    /**
     * Instantiates the access rules.
     *
     * @param tenantContext the tenant context
     */
    TenantUsersAccess(TenantContext tenantContext) {
        this.tenantContext = tenantContext;
    }

    /**
     * Whether the caller may manage the users of the current tenant.
     *
     * @return true for an owner, a developer or an administrator in a tenant other than the default one
     */
    boolean canManage() {
        return currentTenantOrNull() != null && holdsAny(MANAGERS);
    }

    /**
     * Whether the caller may read the users of the current tenant.
     *
     * @return true for a manager or an operator in a tenant other than the default one
     */
    boolean canRead() {
        return currentTenantOrNull() != null && holdsAny(READERS);
    }

    /**
     * The current tenant, refusing the default one.
     *
     * @return the tenant id
     */
    String requireTenant() {
        Tenant tenant = currentTenantOrNull();
        if (tenant == null) {
            throw TenantUsersException.refused("DEFAULT_TENANT",
                    Refusal.conflict("application-core:refusals.tenantUsers.defaultTenant", "Select a tenant to manage its users."));
        }
        return tenant.getId();
    }

    /**
     * The caller's name.
     *
     * @return the principal name
     */
    String callerName() {
        Authentication authentication = SecurityContextHolder.getContext()
                                                             .getAuthentication();
        return authentication == null ? null : authentication.getName();
    }

    /**
     * Who asks, as the change requests record it: the lower-cased email of a signed-in OAuth2/OIDC
     * person, else the principal name when it is an email address, else - with a warning, once per
     * principal - the principal name as it is. It is audit data, never an authorization input.
     *
     * @return the requester, or null without an authentication
     */
    String requestedBy() {
        Authentication authentication = SecurityContextHolder.getContext()
                                                             .getAuthentication();
        if (authentication == null) {
            return null;
        }
        if (authentication.getPrincipal() instanceof OAuth2AuthenticatedPrincipal principal
                && principal.getAttribute("email") instanceof String email && !email.isBlank()) {
            return TenantUserRules.normalize(email);
        }
        String name = authentication.getName();
        if (name != null && TenantUserRules.isEmail(name.trim()
                                                        .toLowerCase(Locale.ROOT))) {
            return TenantUserRules.normalize(name);
        }
        if (name != null && WARNED.compareAndSet(false, true)) {
            // without the name: it is a person's, whatever its shape
            LOGGER.warn("A principal carries no email address - change requests record such a principal's name as the requester");
        }
        return name;
    }

    /**
     * The current tenant unless it is the default one.
     *
     * @return the tenant, or null
     */
    private Tenant currentTenantOrNull() {
        if (tenantContext.isNotInitialized()) {
            return null;
        }
        Tenant tenant = tenantContext.getCurrentTenant();
        return tenant == null || tenant.isDefault() ? null : tenant;
    }

    /**
     * Whether the caller holds any of the roles.
     *
     * @param roles the roles
     * @return whether they do
     */
    private static boolean holdsAny(Set<String> roles) {
        Authentication authentication = SecurityContextHolder.getContext()
                                                             .getAuthentication();
        if (authentication == null) {
            return false;
        }
        Set<String> held = authentication.getAuthorities()
                                         .stream()
                                         .map(GrantedAuthority::getAuthority)
                                         .collect(Collectors.toSet());
        return roles.stream()
                    .anyMatch(role -> held.contains(ROLE_PREFIX + role));
    }
}
