/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.cms;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The rule every CMS provider holds a path, an id and a new name to: it stays inside the current
 * tenant's root. A provider applies it where it places the path under that root, so that no caller
 * - the client APIs, the Documents service, the attachments, the print templates - has to.
 */
public final class CmisPaths {

    private static final Logger LOGGER = LoggerFactory.getLogger(CmisPaths.class);

    private static final String PARENT_SEGMENT = "..";

    private static final String CURRENT_SEGMENT = ".";

    /** A backslash separates too: some stores and Windows read it as a slash. */
    private static final String SEPARATORS = "[/\\\\]";

    private CmisPaths() {}

    /**
     * Refuses a path with a {@code ..} segment. Such a path is refused even when it would end inside
     * the root: the access rules are matched against the path as it is written. A name that merely
     * holds dots ({@code report..pdf}) is a name like any other.
     *
     * @param path the path, id or name, as the store is about to read it
     * @return the same path
     * @throws Refusal (400) when the path is missing or has a parent segment
     */
    public static String requireInsideRoot(String path) {
        if (path == null || hasParentSegment(path)) {
            LOGGER.warn("Refused the CMS path [{}]: it is missing or has a parent segment", LogSanitizer.sanitize(path));
            throw Refusal.badRequest("application-core:refusals.cms.pathInvalid", "The path is not valid.");
        }
        return path;
    }

    /**
     * Refuses the root folder, for the operations that would take everything in the store with it.
     *
     * @param path the path or id of the object
     * @throws Refusal (409) when it is the root
     */
    public static void requireNotRoot(String path) {
        for (String segment : path.split(SEPARATORS)) {
            if (!segment.isEmpty() && !CURRENT_SEGMENT.equals(segment)) {
                return;
            }
        }
        throw Refusal.conflict("application-core:refusals.cms.rootUnchangeable", "The root folder cannot be renamed or deleted.");
    }

    private static boolean hasParentSegment(String path) {
        for (String segment : path.split(SEPARATORS)) {
            if (PARENT_SEGMENT.equals(segment)) {
                return true;
            }
        }
        return false;
    }
}
