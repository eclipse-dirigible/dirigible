/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp.authorization;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.eclipse.dirigible.components.base.http.roles.Roles;
import org.eclipse.dirigible.components.base.tenant.TenantNotFoundException;
import org.eclipse.dirigible.components.base.util.AuthoritiesUtil;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Component;

/**
 * The roles a call with a connection's token is made with: the ones the connection's person holds
 * in the application at the moment of the call, never the ones held when the connection was
 * allowed.
 *
 * <p>
 * Where the deployment keeps its users itself (a {@link UserDetailsService}), the person is read
 * from there on every call. Where the roles arrive from the identity provider at sign-in, the
 * platform has them only while the person is signed in: every request the person makes records them
 * on the person's connections ({@link RolesObserver}), and a call uses what was last recorded,
 * unless that is older than {@link McpOAuth#rolesMaxAge()} - then nothing is known about the person
 * any more and the assistant has to send them to sign in.
 *
 * <p>
 * The platform's own roles - administering, developing and operating it - are never passed on: an
 * assistant acts in an application, and those roles would let every role check of every application
 * pass.
 */
@Component
class PersonRoles {

    private static final Set<String> PLATFORM_ROLES = Arrays.stream(Roles.values())
                                                            .map(Roles::getRoleName)
                                                            .collect(Collectors.toUnmodifiableSet());

    private final ObjectProvider<UserDetailsService> users;

    private final McpTenants tenants;

    PersonRoles(ObjectProvider<UserDetailsService> users, McpTenants tenants) {
        this.users = users;
        this.tenants = tenants;
    }

    /**
     * Whether the roles are read from the deployment's own users on every call.
     *
     * @return {@code false} where they are the ones last seen at a sign-in
     */
    boolean readFromUsers() {
        return users.getIfUnique() != null;
    }

    /**
     * The roles a call is made with.
     *
     * @param access what the call's token stands for
     * @param now this moment
     * @return the roles, without the platform's own; empty when the person is not known any more
     */
    Optional<Set<String>> of(McpConnections.Access access, Instant now) {
        UserDetailsService directory = users.getIfUnique();
        if (directory == null) {
            return access.rolesObservedAt()
                         .plus(McpOAuth.rolesMaxAge())
                         .isAfter(now) ? Optional.of(passedOn(access.roles())) : Optional.empty();
        }
        try {
            return Optional.of(
                    passedOn(AuthoritiesUtil.toRoleNames(tenants.in(access.tenantId(), () -> directory.loadUserByUsername(access.username())
                                                                                                      .getAuthorities()))));
        } catch (UsernameNotFoundException | TenantNotFoundException e) {
            return Optional.empty();
        }
    }

    /**
     * The roles a signed-in person holds in the request's tenant, as a connection records them.
     *
     * @param authentication the person
     * @return the role names
     */
    static Set<String> heldBy(Authentication authentication) {
        return new TreeSet<>(AuthoritiesUtil.toRoleNames(authentication.getAuthorities()));
    }

    private static Set<String> passedOn(Collection<String> roles) {
        return roles.stream()
                    .filter(role -> !PLATFORM_ROLES.contains(role))
                    .collect(Collectors.toCollection(TreeSet::new));
    }
}
