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

import java.io.IOException;

/**
 * Raised by a CMS provider when the object asked for does not exist, so that callers can tell a
 * missing object from a failing store whichever provider is configured.
 */
public class CmisObjectNotFoundException extends IOException {

    private static final long serialVersionUID = 1L;

    private final String path;

    /**
     * Instantiates a new exception.
     *
     * @param path the id or path that was asked for
     */
    public CmisObjectNotFoundException(String path) {
        super("No object at [" + path + "]");
        this.path = path;
    }

    /**
     * Gets the path.
     *
     * @return the id or path that was asked for
     */
    public String getPath() {
        return path;
    }
}
