/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.extensions.aggregation;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.dirigible.components.extensions.modules.ExtensionModule;
import org.eclipse.dirigible.components.extensions.modules.ExtensionModuleReader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Aggregates the projections of extension points: named lenses over the deployed module set, each
 * selecting navigation groups (and/or individual perspectives) for the application shell's product
 * switcher.
 *
 * <p>
 * A projection carries {@code id}, {@code label}, optionally {@code description}, {@code icon} and
 * {@code order}; {@code groups} (group ids included wholesale) and {@code items} (perspective ids
 * cherry-picked), or {@code all: true} for the "everything" entry; and optionally {@code roles},
 * offering it only to a user holding at least one of them ({@link CallerRoles}).
 *
 * <p>
 * A projection may also declare {@code exclusiveRoles}: a user holding one of them is offered the
 * projection, and only the projections whose {@code exclusiveRoles} they hold - so a role is
 * confined to its lens without a {@code roles} list on every other projection (#9556). A user who
 * also holds a role another projection names in its {@code roles}, a developer and an administrator
 * are offered the projections as before.
 */
@Component
class ProjectionsAggregator {

    /** The extension point read when the request names none. */
    static final String DEFAULT_EXTENSION_POINT = "application-projections";

    private static final Logger LOGGER = LoggerFactory.getLogger(ProjectionsAggregator.class);

    private static final List<String> EXPORTS = List.of("getProjection");

    private static final String EXCLUSIVE_ROLES = "exclusiveRoles";

    private final ExtensionModuleReader reader;

    /**
     * Instantiates a new projections aggregator.
     *
     * @param reader the extension module reader
     */
    ProjectionsAggregator(ExtensionModuleReader reader) {
        this.reader = reader;
    }

    /**
     * Aggregates the projections of the given extension points that the current user may see.
     *
     * @param extensionPoints the extension points
     * @return the projections, ordered
     */
    List<Map<String, Object>> aggregate(List<String> extensionPoints) {
        Set<Object> ids = new HashSet<>();
        List<Map<String, Object>> projections = new ArrayList<>();
        for (ExtensionModule module : reader.read(extensionPoints, EXPORTS)) {
            Map<String, Object> projection = module.content();
            if (ids.add(projection.get("id"))) {
                projections.add(projection);
            } else {
                LOGGER.warn("Projection with non-unique id [{}] is skipped.", projection.get("id"));
            }
        }
        List<Map<String, Object>> offered = offered(projections);
        offered.sort(ExtensionOrdering.byOrderThenText("label"));
        return offered;
    }

    /**
     * The projections offered to the caller: only those whose {@code exclusiveRoles} the caller holds,
     * when there are any and no other projection names one of the caller's roles in its {@code roles};
     * otherwise each one its {@code roles} or {@code exclusiveRoles} offer.
     */
    private static List<Map<String, Object>> offered(List<Map<String, Object>> projections) {
        List<Map<String, Object>> exclusive = new ArrayList<>();
        List<Map<String, Object>> offered = new ArrayList<>();
        boolean namedElsewhere = false;
        for (Map<String, Object> projection : projections) {
            if (CallerRoles.holdsOneOf(projection.get(EXCLUSIVE_ROLES))) {
                exclusive.add(projection);
                offered.add(projection);
            } else {
                namedElsewhere |= CallerRoles.holdsOneOf(projection.get("roles"));
                if (CallerRoles.offered(projection)) {
                    offered.add(projection);
                }
            }
        }
        return exclusive.isEmpty() || namedElsewhere || CallerRoles.holdsEveryRole() ? offered : exclusive;
    }
}
