/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.structures.synchronizer.schema;

import java.sql.SQLException;
import java.util.Set;

/**
 * The database refused some of the tables or views of a schema, the others are in place.
 */
public final class RefusedStructuresException extends SQLException {

    private static final long serialVersionUID = 1L;

    private final Set<String> names;

    RefusedStructuresException(String message, Set<String> names, Exception first) {
        super(message, first);
        this.names = Set.copyOf(names);
    }

    /**
     * Gets the names of the refused tables and views.
     *
     * @return the names
     */
    public Set<String> getNames() {
        return names;
    }

}
