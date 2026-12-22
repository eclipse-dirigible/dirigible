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

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.eclipse.dirigible.engine.java.controller.schema.OperationSchemas;
import org.eclipse.dirigible.engine.java.spi.JavaClassConsumer;
import org.eclipse.dirigible.engine.java.spi.LoadedClass;
import org.eclipse.dirigible.sdk.http.Controller;
import org.eclipse.dirigible.sdk.http.Get;
import org.eclipse.dirigible.sdk.mcp.Tool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Tells the developer, once per publish, about every {@link Tool} declaration that is not offered
 * and every offered one whose answer an assistant cannot read by a schema - a result typed as
 * {@code Object}, a {@code Map<String, Object>} or {@code void} (#9349): in the log and, through
 * {@link #warnings()}, in the Problems view on the controller's file. It registers nothing: the
 * tools are read from the controller router, which the controller consumer ordered before this one
 * has filled by the time a generation ends.
 */
@Component
@Order(310)
class ToolClassConsumer implements JavaClassConsumer {

    private static final Logger LOGGER = LoggerFactory.getLogger(ToolClassConsumer.class);

    private final ToolCatalogue catalogue;

    /** The projects whose classes were loaded in the generation being installed. */
    private final Set<String> loadedProjects = ConcurrentHashMap.newKeySet();

    /**
     * Per controller, what the developer is told about its declarations in the generation installed.
     */
    private final Map<String, String> warnings = new ConcurrentHashMap<>();

    ToolClassConsumer(ToolCatalogue catalogue) {
        this.catalogue = catalogue;
    }

    @Override
    public boolean accepts(Class<?> clazz) {
        if (!clazz.isAnnotationPresent(Controller.class)) {
            return false;
        }
        try {
            for (Method method : clazz.getDeclaredMethods()) {
                if (method.isAnnotationPresent(Tool.class)) {
                    return true;
                }
            }
        } catch (LinkageError e) {
            // a controller naming a class that did not compile: the controller consumer reports it
            LOGGER.debug("The methods of [{}] cannot be read", clazz.getName(), e);
        }
        return false;
    }

    @Override
    public void onClassLoaded(LoadedClass info) {
        loadedProjects.add(info.project());
        for (Method method : info.type()
                                 .getDeclaredMethods()) {
            if (!method.isAnnotationPresent(Tool.class)) {
                continue;
            }
            Optional<String> refusal = ToolDeclarations.refusalOf(method);
            if (refusal.isPresent()) {
                LOGGER.warn("The tool declared on [{}#{}] of project [{}] is not offered to assistants: {}.", info.fqn(), method.getName(),
                        info.project(), refusal.get());
                warn(info.fqn(), "The tool declared on " + method.getName() + " is not offered to assistants: " + refusal.get() + ".");
                continue;
            }
            // a tool that proposes answers that a proposal waits, whatever its operation returns
            Optional<String> untyped = method.isAnnotationPresent(Get.class) ? OperationSchemas.untypedResult(method) : Optional.empty();
            if (untyped.isPresent()) {
                LOGGER.warn("The tool declared on [{}#{}] of project [{}] has no output schema: {}. Return a record or an entity.",
                        info.fqn(), method.getName(), info.project(), untyped.get());
                warn(info.fqn(), "The tool declared on " + method.getName() + " has no output schema, so an assistant reads its answer"
                        + " as text only: " + untyped.get() + ". Return a record or an entity.");
            }
        }
    }

    private void warn(String fqn, String warning) {
        warnings.merge(fqn, warning, (first, second) -> first + System.lineSeparator() + second);
    }

    @Override
    public Map<String, String> warnings() {
        return Map.copyOf(warnings);
    }

    @Override
    public void onClassUnloaded(LoadedClass info) {
        // nothing was registered
    }

    @Override
    public void beginGeneration() {
        loadedProjects.clear();
        warnings.clear();
    }

    @Override
    public void endGeneration() {
        for (String project : loadedProjects) {
            for (String name : catalogue.duplicateNames(project)) {
                LOGGER.warn("Project [{}] declares the tool [{}] more than once, so none of its declarations is offered to assistants.",
                        project, name);
            }
        }
        catalogue.duplicateGroupNames()
                 .forEach((groupName, tools) -> {
                     List<String> owners = tools.stream()
                                                .map(tool -> tool.entry()
                                                                 .project())
                                                .toList();
                     if (owners.stream()
                               .anyMatch(loadedProjects::contains)) {
                         LOGGER.warn(
                                 "The tools of projects {} are all named [{}] at the endpoint of every application, so none of them is offered there.",
                                 owners, groupName);
                     }
                 });
        loadedProjects.clear();
    }

}
