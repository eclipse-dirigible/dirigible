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
        return unique(declared().getOrDefault(project, Map.of()));
    }

    /**
     * The names a project declares more than once.
     *
     * @param project the project
     * @return the names, sorted
     */
    Set<String> duplicateNames(String project) {
        return duplicates(declared().getOrDefault(project, Map.of())).keySet();
    }

    /**
     * The tools of the group: every tool every project offers, each under its name in the group
     * ({@link ToolDeclarations#groupNameOf}), in the order of those names. A name in the group that two
     * tools would carry is offered by neither, by the rule {@link #of} keeps in a project.
     *
     * @return the tools; empty when no project offers one
     */
    List<ToolDefinition> ofGroup() {
        return unique(inGroup());
    }

    /**
     * The names in the group that more than one tool would carry, each with those tools under their
     * names in their projects.
     *
     * @return the tools by name in the group, sorted by name
     */
    Map<String, List<ToolDefinition>> duplicateGroupNames() {
        return duplicates(inGroup());
    }

    private Map<String, List<ToolDefinition>> inGroup() {
        Map<String, List<ToolDefinition>> byGroupName = new TreeMap<>();
        declared().forEach((project, byName) -> {
            for (ToolDefinition tool : unique(byName)) {
                byGroupName.computeIfAbsent(ToolDeclarations.groupNameOf(project, tool.name()), key -> new ArrayList<>())
                           .add(tool);
            }
        });
        Map<String, List<ToolDefinition>> renamed = new TreeMap<>();
        byGroupName.forEach((groupName, tools) -> renamed.put(groupName, tools.stream()
                                                                              .map(tool -> tool.inGroup(groupName))
                                                                              .toList()));
        return renamed;
    }

    private static List<ToolDefinition> unique(Map<String, List<ToolDefinition>> byName) {
        List<ToolDefinition> tools = new ArrayList<>();
        for (List<ToolDefinition> sameName : byName.values()) {
            if (sameName.size() == 1) {
                tools.add(sameName.getFirst());
            }
        }
        return tools;
    }

    private static Map<String, List<ToolDefinition>> duplicates(Map<String, List<ToolDefinition>> byName) {
        Map<String, List<ToolDefinition>> duplicates = new TreeMap<>();
        byName.forEach((name, sameName) -> {
            if (sameName.size() > 1) {
                duplicates.put(name, sameName);
            }
        });
        return duplicates;
    }

    /** The offered declarations of every project, by project and by name, both sorted. */
    private Map<String, Map<String, List<ToolDefinition>>> declared() {
        Map<String, Map<String, List<ToolDefinition>>> byProject = new TreeMap<>();
        for (ControllerEntry entry : router.snapshot()) {
            for (Route route : entry.routes()) {
                Tool tool = route.method()
                                 .getAnnotation(Tool.class);
                if (tool == null || ToolDeclarations.refusalOf(route.method())
                                                    .isPresent()) {
                    continue;
                }
                String name = ToolDeclarations.nameOf(route.method());
                byProject.computeIfAbsent(entry.project(), key -> new TreeMap<>())
                         .computeIfAbsent(name, key -> new ArrayList<>())
                         .add(new ToolDefinition(name, ToolDeclarations.titleOf(route.method()), tool.value()
                                                                                                     .trim(),
                                 entry, route));
            }
        }
        return byProject;
    }

}
