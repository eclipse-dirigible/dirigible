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

/**
 * A page file that cannot be compiled or rendered. It names the file and the line, so the developer
 * finds the mistake from the log; a page that fails is never sent half rendered.
 */
public final class PageTemplateException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** The registry path of the page file. */
    private final String template;

    /** The line the mistake is on, 0 when it is not tied to one. */
    private final int line;

    /**
     * Creates the exception.
     *
     * @param template the registry path of the page file
     * @param line the line the mistake is on, 0 when it is not tied to one
     * @param detail what is wrong
     * @param cause the failure underneath, may be {@code null}
     */
    PageTemplateException(String template, int line, String detail, Throwable cause) {
        super(line > 0 ? "Template [" + template + "] line " + line + ": " + detail : "Template [" + template + "]: " + detail, cause);
        this.template = template;
        this.line = line;
    }

    /**
     * The page file the mistake is in.
     *
     * @return the registry path of the page file
     */
    public String getTemplate() {
        return template;
    }

    /**
     * The line the mistake is on.
     *
     * @return the line, 0 when the mistake is not tied to one
     */
    public int getLine() {
        return line;
    }
}
