/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.web.exposure;

import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.ConcurrentSkipListSet;

import org.eclipse.dirigible.repository.api.IRepository;

/**
 * Web Expose Manager class .
 */
public class ExposeManager {

    /**
     * The restricted projects and their exposed paths. Keyed regardless of case: on a case-insensitive
     * repository folder (Windows, macOS) {@code P1/data/x.csv} reads the file of project {@code p1}, so
     * it must meet {@code p1}'s restriction too. On a case-sensitive one, two projects differing only
     * in case share the restriction - the narrower outcome.
     */
    private static final Map<String, String[]> EXPOSABLE_PROJECTS = new ConcurrentSkipListMap<>(String.CASE_INSENSITIVE_ORDER);

    /**
     * The projects whose {@code web.json} cannot be read. What such a file meant to expose is unknown,
     * so nothing of the project is. Regardless of case, as {@link #EXPOSABLE_PROJECTS}.
     */
    private static final Set<String> UNREADABLE_PROJECTS = new ConcurrentSkipListSet<>(String.CASE_INSENSITIVE_ORDER);

    /**
     * Whether the project name is known.
     *
     * @param name the project name
     * @return true if it is known
     */
    public static boolean existExposableProject(String name) {
        return EXPOSABLE_PROJECTS.keySet()
                                 .contains(name);
    }

    /**
     * Register the project as known for exposures.
     *
     * @param name the project name
     * @param paths the paths within the project to be exposed
     */
    public static void registerExposableProject(String name, String[] paths) {
        // the paths first: the project is at no instant unknown, which would expose all of it
        EXPOSABLE_PROJECTS.put(name, paths);
        UNREADABLE_PROJECTS.remove(name);
    }

    /**
     * Register the project as one whose {@code web.json} cannot be read, so that nothing of it is
     * exposed.
     *
     * @param name the project name
     */
    public static void registerUnreadableProject(String name) {
        // the refusal first: the project is at no instant unknown, which would expose all of it
        UNREADABLE_PROJECTS.add(name);
        EXPOSABLE_PROJECTS.remove(name);
    }

    /**
     * Whether the path belongs to a project whose {@code web.json} cannot be read.
     *
     * @param path the URI
     * @return true if nothing of the path's project is exposed for that reason
     */
    public static boolean isProjectUnreadable(String path) {
        String relative = path.startsWith(IRepository.SEPARATOR) ? path.substring(1) : path;
        int index = relative.indexOf(IRepository.SEPARATOR);
        return UNREADABLE_PROJECTS.contains(index > 0 ? relative.substring(0, index) : relative);
    }

    /**
     * Whether a path can be accessed.
     *
     * @param path the URI
     * @return true if it can
     */
    public static boolean isPathExposed(String path) {

        if (isProjectUnreadable(path)) {
            return false;
        }

        // path must not start with '/'
        if (path.startsWith(IRepository.SEPARATOR)) {
            path = path.substring(1);
        }

        // path should have at least two segments
        int index = path.indexOf(IRepository.SEPARATOR);
        if (index > 0) {

            // the project name segment
            String name = path.substring(0, index);

            if (existExposableProject(name)) {

                // project is known, so to be checked
                String[] exposedPaths = EXPOSABLE_PROJECTS.get(name);
                if (exposedPaths.length == 0) {
                    // no expose elements present
                    return true;
                }
                for (String exposedPath : exposedPaths) {

                    // normalize the exposed path value
                    if (!exposedPath.startsWith(IRepository.SEPARATOR)) {
                        exposedPath = IRepository.SEPARATOR + exposedPath;
                    }

                    // the exposed path is a folder or a file of the project: it exposes itself and
                    // what is under it, never a sibling that merely starts with its name
                    // ("ui" does not expose "ui-secret.csv" or "uix/")
                    String exposed = name + exposedPath;
                    while (exposed.endsWith(IRepository.SEPARATOR)) {
                        exposed = exposed.substring(0, exposed.length() - 1);
                    }
                    if (path.equals(exposed) || path.startsWith(exposed + IRepository.SEPARATOR)) {
                        return true;
                    }
                }

                // path does not match any of the registered exposed values of a known project, so it is not allowed
                return false;
            }
        } else {
            // it is a single segment only
            return true;
        }

        // unknown project, so expose all by default
        return true;
    }

    /**
     * Getter for all the registered projects: the exposable ones and the ones whose {@code web.json}
     * cannot be read.
     *
     * @return all the registered projects
     */
    public static Set<String> listRegisteredProjects() {
        // regardless of case, as the registrations: removing "p1" from it must remove "P1" too
        Set<String> registered = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        registered.addAll(UNREADABLE_PROJECTS);
        registered.addAll(EXPOSABLE_PROJECTS.keySet());
        return registered;
    }

    /**
     * Unregister a project.
     *
     * @param registeredProject the registered project
     */
    public static void unregisterProject(String registeredProject) {
        EXPOSABLE_PROJECTS.remove(registeredProject);
        UNREADABLE_PROJECTS.remove(registeredProject);
    }

}
