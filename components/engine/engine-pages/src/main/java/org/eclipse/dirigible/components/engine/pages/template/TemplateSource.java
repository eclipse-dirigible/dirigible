/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.pages.template;

/** Where page files are read from: the registry at runtime, a map in a unit test. */
interface TemplateSource {

    /**
     * What tells one state of a file from the next, without reading the file.
     *
     * @param modified when the file was last written, in milliseconds
     * @param size the size of the file in bytes
     */
    record Version(long modified, long size) {
    }

    /**
     * The current state of a file.
     *
     * @param path the registry path of the file, e.g. {@code /shop/pages/product.ssr.html}
     * @return its version, or {@code null} when there is no such file
     */
    Version version(String path);

    /**
     * The content of a file.
     *
     * @param path the registry path of the file
     * @return its content, or {@code null} when there is no such file
     */
    String read(String path);
}
