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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Locale;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * An exposed path of a {@code web.json} is a folder or a file of its project: it exposes itself and
 * what is under it, never a sibling whose name merely starts with it.
 */
class ExposeManagerTest {

    /** The project the tests register. */
    private static final String PROJECT = "expose-manager-probe";

    /**
     * The registered projects are static, so the probe is removed for the tests that follow.
     */
    @AfterEach
    void forgetProject() {
        ExposeManager.unregisterProject(PROJECT);
    }

    /**
     * {@code "ui"} exposes the folder and what is under it, not {@code ui-secret.csv} or {@code uix/}.
     */
    @Test
    void anExposedFolderDoesNotExposeASiblingStartingWithItsName() {
        ExposeManager.registerExposableProject(PROJECT, new String[] {"ui"});

        assertTrue(ExposeManager.isPathExposed(PROJECT + "/ui/index.html"), "A file in the folder is exposed");
        assertTrue(ExposeManager.isPathExposed("/" + PROJECT + "/ui/js/app.js"), "A file deeper in the folder is exposed");
        assertTrue(ExposeManager.isPathExposed(PROJECT + "/ui/"), "The folder itself is exposed");
        assertTrue(ExposeManager.isPathExposed(PROJECT + "/ui"), "The folder without its slash is exposed");
        assertFalse(ExposeManager.isPathExposed(PROJECT + "/ui-secret.csv"), "A file starting with the folder's name is not");
        assertFalse(ExposeManager.isPathExposed(PROJECT + "/uix/secret.csv"), "A folder starting with its name is not");
        assertFalse(ExposeManager.isPathExposed(PROJECT + "/data/customers.csv"), "Another folder is not");
    }

    /**
     * An exposed path written with slashes around it means the same folder, and an exposed file exposes
     * itself only.
     */
    @Test
    void slashesAroundAnExposedPathDoNotChangeItsMeaning() {
        ExposeManager.registerExposableProject(PROJECT, new String[] {"/ui/", "docs/readme.md"});

        assertTrue(ExposeManager.isPathExposed(PROJECT + "/ui/index.html"), "A file in the folder is exposed");
        assertFalse(ExposeManager.isPathExposed(PROJECT + "/uix/secret.csv"), "A folder starting with its name is not");
        assertTrue(ExposeManager.isPathExposed(PROJECT + "/docs/readme.md"), "The exposed file is exposed");
        assertFalse(ExposeManager.isPathExposed(PROJECT + "/docs/readme.md.bak"), "A file starting with its name is not");
    }

    /**
     * On a case-insensitive repository folder another spelling of the project's name reads the same
     * files, so it meets the same restriction, and the same refusal.
     */
    @Test
    void anotherSpellingOfTheProjectNameMeetsTheSameRestriction() {
        ExposeManager.registerExposableProject(PROJECT, new String[] {"ui"});

        String otherSpelling = PROJECT.toUpperCase(Locale.ROOT);
        assertFalse(ExposeManager.isPathExposed(otherSpelling + "/data/customers.csv"), "A hidden file is hidden in any spelling");
        assertTrue(ExposeManager.isPathExposed(otherSpelling + "/ui/index.html"), "An exposed file is exposed in any spelling");

        ExposeManager.registerUnreadableProject(PROJECT);
        assertTrue(ExposeManager.isProjectUnreadable(otherSpelling + "/ui/index.html"), "The refusal holds in any spelling");
        assertFalse(ExposeManager.isPathExposed(otherSpelling + "/ui/index.html"), "... and nothing of the project is exposed");
    }

    /**
     * The registered projects are listed regardless of case, so a caller that removes the projects it
     * still restricts does not leave another spelling of one of them behind to be unregistered.
     */
    @Test
    void theRegisteredProjectsAreListedRegardlessOfCase() {
        ExposeManager.registerExposableProject(PROJECT, new String[] {"ui"});

        Set<String> registered = ExposeManager.listRegisteredProjects();
        // other test classes of the same JVM may leave their own projects registered: look at the probe
        // only
        assertTrue(registered.remove(PROJECT.toUpperCase(Locale.ROOT)), "Another spelling removes the project");
        assertFalse(registered.contains(PROJECT), "... and leaves no spelling of it behind");
    }

    /**
     * An empty exposed path is the project's folder, as it always was: it exposes the whole project.
     */
    @Test
    void anEmptyExposedPathExposesTheWholeProject() {
        ExposeManager.registerExposableProject(PROJECT, new String[] {""});

        assertTrue(ExposeManager.isPathExposed(PROJECT + "/data/customers.csv"), "Every file of the project is exposed");
    }
}
