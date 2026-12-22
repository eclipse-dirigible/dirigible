/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp.administration;

/**
 * The sign-in of an assistant that holds a connection a person allowed: which connection, and the
 * assistant as it named itself. The record of calls tells such a caller apart from a person's own
 * session or bearer token by it.
 */
public interface AssistantAuthentication {

    /**
     * The connection the call's token belongs to.
     *
     * @return its id
     */
    long connectionId();

    /**
     * The assistant: the address of its client metadata document.
     *
     * @return the client id
     */
    String clientId();

    /**
     * The name the assistant gave itself.
     *
     * @return the name
     */
    String clientName();
}
