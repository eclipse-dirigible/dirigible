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

/**
 * The outcome of a tool call.
 *
 * @param text what the operation answered, or why the call was refused
 * @param error whether the call failed: the operation answered an error status, or was not reached
 * @param proposalId the proposal the call left waiting for its person; {@code null} for a call that
 *        read, or left none
 */
record ToolResult(String text, boolean error, Long proposalId) {

    /** The outcome of a call that left no proposal. */
    ToolResult(String text, boolean error) {
        this(text, error, null);
    }

    /** A call that did not reach its operation. */
    static ToolResult refused(String reason) {
        return new ToolResult(reason, true);
    }

}
