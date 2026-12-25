/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.database;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * A table of the platform's own that lives in every tenant's schema and is made there the first
 * time the tenant needs it - its configurations, its document numbers, who may open a document, its
 * migrations, its events not yet delivered.
 *
 * <p>
 * A tenant that never needed one has no such table. Whatever writes a tenant's tables without going
 * through the component that owns them - a tenant's import is one - asks the component to make its
 * table first.
 */
public interface TenantSchemaTable {

    /**
     * The table's name, as the platform writes it.
     *
     * @return the name
     */
    String tableName();

    /**
     * Makes the table, in its current shape, in the schema the connection works in - and nothing when
     * it is there already.
     *
     * @param connection a connection to the tenant's database, in the tenant's schema
     * @throws SQLException when the table is missing and cannot be made
     */
    void ensureTable(Connection connection) throws SQLException;
}
