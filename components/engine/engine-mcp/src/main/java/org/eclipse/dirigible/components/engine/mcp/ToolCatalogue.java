/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.eclipse.dirigible.engine.java.controller.ControllerEntry;
import org.eclipse.dirigible.engine.java.controller.ControllerRouter;
import org.eclipse.dirigible.engine.java.controller.Route;
import org.eclipse.dirigible.sdk.mcp.Tool;
import org.springframework.stereotype.Component;

/**
 * The tools of a project: the controller operations registered right now that carry an offered
 * {@link Tool} declaration. It is read from the router on every request, so it follows a publish
 * the moment the controllers do and keeps no state of its own.
 */
@Component
class ToolCatalogue {

    private final ControllerRouter router;

    ToolCatalogue(ControllerRouter router) {
        this.router = router;
    }

    /**
     * The tools a project offers, in the order of their names. A name declared by more than one
     * operation is offered by none of them: which one a call would reach must not depend on the order
     * the classes were loaded in.
     *
     * @param project the project
     * @return the tools; empty for a project that offers none, or that does not exist
     */
    List<ToolDefinition> of(String project) {
        List<ToolDefinition> tools = new ArrayList<>();
        for (List<ToolDefinition> sameName : byName(project).values()) {
            if (sameName.size() == 1) {
                tools.add(sameName.getFirst());
            }
        }
        return tools;
    }

    /**
     * The names a project declares more than once.
     *
     * @param project the project
     * @return the names, sorted
     */
    Set<String> duplicateNames(String project) {
        Set<String> names = new TreeSet<>();
        byName(project).forEach((name, sameName) -> {
            if (sameName.size() > 1) {
                names.add(name);
            }
        });
        return names;
    }

    private Map<String, List<ToolDefinition>> byName(String project) {
        Map<String, List<ToolDefinition>> byName = new TreeMap<>();
        for (ControllerEntry entry : router.snapshot()) {
            if (!entry.project()
                      .equals(project)) {
                continue;
            }
            for (Route route : entry.routes()) {
                Tool tool = route.method()
                                 .getAnnotation(Tool.class);
                if (tool == null || ToolDeclarations.refusalOf(route.method())
                                                    .isPresent()) {
                    continue;
                }
                String name = ToolDeclarations.nameOf(route.method());
                byName.computeIfAbsent(name, key -> new ArrayList<>())
                      .add(new ToolDefinition(name, tool.value()
                                                        .trim(),
                              entry, route));
            }
        }
        return byName;
    }

}
