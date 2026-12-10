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
     * An empty exposed path is the project's folder, as it always was: it exposes the whole project.
     */
    @Test
    void anEmptyExposedPathExposesTheWholeProject() {
        ExposeManager.registerExposableProject(PROJECT, new String[] {""});

        assertTrue(ExposeManager.isPathExposed(PROJECT + "/data/customers.csv"), "Every file of the project is exposed");
    }
}
