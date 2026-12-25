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

import org.eclipse.dirigible.engine.java.controller.ControllerEntry;
import org.eclipse.dirigible.engine.java.controller.Route;

/**
 * A controller operation offered to assistants.
 *
 * @param name the name the tool is called by: in its project's endpoint the declared one, in the
 *        group's the one {@link ToolDeclarations#groupNameOf} gives it
 * @param title what a person reads for the tool: in its project's endpoint
 *        {@link ToolDeclarations#titleOf}, in the group's {@link ToolDeclarations#groupTitleOf}
 * @param description what the operation answers, written for the model
 * @param entry the controller the operation belongs to
 * @param route the operation
 */
record ToolDefinition(String name, String title, String description, ControllerEntry entry, Route route) {

    /**
     * The same operation as the group's endpoint offers it.
     *
     * @param groupName the name in the group
     * @return the tool under that name, its title naming the project
     */
    ToolDefinition inGroup(String groupName) {
        return new ToolDefinition(groupName, ToolDeclarations.groupTitleOf(entry.project(), title), description, entry, route);
    }

    /**
     * Whether a call of the tool is kept as a proposal for its person to confirm instead of made.
     *
     * @return {@code true} for an operation that writes
     */
    boolean proposes() {
        return ToolDeclarations.proposes(route);
    }

    /**
     * The path the operation is served at as a REST call, without the secured prefix and with its
     * placeholders as declared: {@code /<project>/<package-path>/<ClassName>/orders/{id}}.
     */
    String restPath() {
        return "/" + entry.project() + "/" + entry.basePath() + suffix();
    }

    /**
     * The operation's path under its controller, starting with a slash; empty for the controller's own
     * path.
     */
    String suffix() {
        String template = route.pathTemplate() == null ? ""
                : route.pathTemplate()
                       .trim();
        if (template.isEmpty() || "/".equals(template)) {
            return "";
        }
        return template.startsWith("/") ? template : "/" + template;
    }

}
