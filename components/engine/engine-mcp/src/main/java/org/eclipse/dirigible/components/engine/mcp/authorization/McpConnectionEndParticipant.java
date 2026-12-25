/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp.authorization;

/**
 * Takes part when a connection of an assistant ends - its person or an administrator ended it, its
 * sign-in expired, or a token of it was used twice: what the assistant left behind through that
 * connection ends with it.
 */
public interface McpConnectionEndParticipant {

    /**
     * A connection of an assistant has ended.
     *
     * @param connectionId the connection
     */
    void connectionEnded(long connectionId);
}
