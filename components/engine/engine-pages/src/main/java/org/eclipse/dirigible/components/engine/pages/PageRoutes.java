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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.http.server.PathContainer;
import org.springframework.stereotype.Component;
import org.springframework.web.util.pattern.PathPattern;

/**
 * The pages of every site, by project. A project's routes are kept in the order they are tried: the
 * more specific first, so {@code /product/new} is answered by its own page and not by
 * {@code /product/{slug}}.
 *
 * <p>
 * The table is rebuilt whenever the applications' code is: every page of the old generation leaves
 * and every page of the new one arrives. Between the two a request finds no page that was there a
 * moment ago and will be there again, which {@link #isInstalling()} lets the caller tell from a
 * page that does not exist.
 */
@Component
class PageRoutes {

    /**
     * The page that answers a path.
     *
     * @param route the page
     * @param variables the values of the route's variables, by name
     */
    record Match(PageRoute route, Map<String, String> variables) {
    }

    private static final Comparator<PageRoute> TRIED_IN_ORDER = Comparator.comparing(PageRoute::pattern, PathPattern.SPECIFICITY_COMPARATOR)
                                                                          .thenComparing(PageRoute::fqn);

    private final Map<String, List<PageRoute>> byProject = new ConcurrentHashMap<>();

    private volatile boolean installing;

    /**
     * Adds a page, in place of the one the same class registered before.
     *
     * @param route the page
     * @throws IllegalArgumentException when another page of the project answers the same route
     */
    void register(PageRoute route) {
        byProject.compute(route.project(), (project, routes) -> {
            List<PageRoute> next = new ArrayList<>(routes == null ? List.of() : routes);
            next.removeIf(known -> known.fqn()
                                        .equals(route.fqn()));
            for (PageRoute known : next) {
                if (known.pattern()
                         .equals(route.pattern())) {
                    throw new IllegalArgumentException("the route [" + route.pattern() + "] is already answered by [" + known.fqn() + "]");
                }
            }
            next.add(route);
            next.sort(TRIED_IN_ORDER);
            return List.copyOf(next);
        });
    }

    /**
     * Removes the page a class registered.
     *
     * @param project the project
     * @param fqn the class name of the handler
     */
    void unregister(String project, String fqn) {
        byProject.computeIfPresent(project, (key, routes) -> {
            List<PageRoute> next = routes.stream()
                                         .filter(route -> !route.fqn()
                                                                .equals(fqn))
                                         .toList();
            return next.isEmpty() ? null : next;
        });
    }

    /**
     * The page that answers a path.
     *
     * @param project the project
     * @param path the path relative to the site
     * @return the page with the values of its route's variables, or empty when no page answers
     */
    Optional<Match> match(String project, PathContainer path) {
        for (PageRoute route : of(project)) {
            PathPattern.PathMatchInfo info = route.pattern()
                                                  .matchAndExtract(path);
            if (info != null) {
                return Optional.of(new Match(route, info.getUriVariables()));
            }
        }
        return Optional.empty();
    }

    /**
     * The pages of a project.
     *
     * @param project the project
     * @return its pages in the order they are tried, empty when the project has no site
     */
    List<PageRoute> of(String project) {
        return byProject.getOrDefault(project, List.of());
    }

    /**
     * Whether the pages are being replaced right now.
     *
     * @return true between the first page of a generation leaving and its last page arriving
     */
    boolean isInstalling() {
        return installing;
    }

    /**
     * Marks the start and the end of a replacement of the pages.
     *
     * @param installing true when the replacement starts, false when it is done
     */
    void installing(boolean installing) {
        this.installing = installing;
    }
}
