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

import java.util.List;

import org.eclipse.dirigible.components.security.domain.Access;
import org.eclipse.dirigible.components.security.filter.SecurityFilter;
import org.eclipse.dirigible.components.security.verifier.AccessVerifier;
import org.springframework.http.server.PathContainer;
import org.springframework.stereotype.Component;

/**
 * The routes of a site that a project's {@code .access} constraints reserve for a role. Such a
 * route is a page of the secured prefix only: under {@code /public/pages} nobody is asked who they
 * are, so nothing there could hold the constraint, and the route is not served.
 *
 * <p>
 * A constraint is read the way the security filter reads it for {@code /services/pages}: written on
 * the path with the prefix stripped ({@code /<project>/admin/**}), the most specific one deciding.
 * A route is reserved when the constraints that decide for it name any role other than
 * {@code Public}; one without a constraint, or with {@code Public} alone, is everyone's.
 *
 * <p>
 * A page is read with {@code GET} and {@code HEAD}, and is one resource for both: what the
 * constraints say for {@code GET} decides, and only where they say nothing for it, what they say
 * for {@code HEAD}. So a route opened with {@code Public} for {@code GET} is open, and one reserved
 * for either method is reserved for both.
 *
 * <p>
 * The answer comes from the access verifier's in-memory index, which is rebuilt when the
 * synchronization that read an {@code .access} file finishes; no request reads the database for it.
 */
@Component
class ReservedRoutes {

    /** The methods a page is read with, the one that decides first. */
    private static final List<String> READING_METHODS = List.of("GET", "HEAD");

    private static final String SEPARATOR = "/";

    private final AccessVerifier accessVerifier;

    ReservedRoutes(AccessVerifier accessVerifier) {
        this.accessVerifier = accessVerifier;
    }

    /**
     * Whether a path of a site is reserved for a role.
     *
     * @param project the project
     * @param path the path relative to the site, as the client sent it
     * @return true when a constraint with a role other than {@code Public} covers the path
     */
    boolean reserves(String project, PathContainer path) {
        String constrained = SEPARATOR + project + decoded(path);
        if (isReserved(constrained)) {
            return true;
        }
        // A constraint on the literal path [/shop/admin] stands for [/shop/admin/] as well.
        return constrained.endsWith(SEPARATOR) && isReserved(constrained.substring(0, constrained.length() - 1));
    }

    private boolean isReserved(String path) {
        for (String method : READING_METHODS) {
            List<Access> deciding = accessVerifier.getMatchingSecurityAccesses(SecurityFilter.CONSTRAINT_SCOPE_HTTP, path, method);
            if (!deciding.isEmpty()) {
                return deciding.stream()
                               .anyMatch(access -> !SecurityFilter.ROLE_PUBLIC.equalsIgnoreCase(access.getRole()));
            }
        }
        return false;
    }

    /**
     * The path as a route is matched against it: each segment decoded, without its parameters. A
     * request that reaches a route is therefore judged on the very path that route matched.
     */
    private static String decoded(PathContainer path) {
        StringBuilder decoded = new StringBuilder();
        for (PathContainer.Element element : path.elements()) {
            decoded.append(element instanceof PathContainer.PathSegment segment ? segment.valueToMatch() : SEPARATOR);
        }
        return decoded.toString();
    }
}
