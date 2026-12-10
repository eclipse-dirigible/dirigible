/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.database.sql.dialects.h2;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import org.eclipse.dirigible.database.sql.DataType;
import org.eclipse.dirigible.database.sql.SqlFactory;
import org.junit.Test;

/**
 * The Class CreateTableTest.
 */
public class CreateTableTest {

    /**
     * Creates the table generic.
     */
    @Test
    public void createTableGeneric() {
        String sql = SqlFactory.getNative(new H2SqlDialect())
                               .create()
                               .table("CUSTOMERS")
                               .column("ID", DataType.INTEGER, true, false, false)
                               .column("FIRST_NAME", DataType.VARCHAR, false, false, true, "(20)")
                               .column("LAST_NAME", DataType.VARCHAR, false, true, false, "(30)")
                               .build();

        assertNotNull(sql);
        assertEquals(
                "CREATE TABLE \"CUSTOMERS\" ( \"ID\" INTEGER NOT NULL PRIMARY KEY , \"FIRST_NAME\" VARCHAR (20) NOT NULL UNIQUE , \"LAST_NAME\" VARCHAR (30) )",
                sql);
    }

    /**
     * Creates the table type safe.
     */
    @Test
    public void createTableTypeSafe() {
        String sql = SqlFactory.getNative(new H2SqlDialect())
                               .create()
                               .table("CUSTOMERS")
                               .columnInteger("ID", true, false, false)
                               .columnVarchar("FIRST_NAME", 20, false, true, true)
                               .columnVarchar("LAST_NAME", 30, false, true, false)
                               .build();

        assertNotNull(sql);
        assertEquals(
                "CREATE TABLE \"CUSTOMERS\" ( \"ID\" INTEGER NOT NULL PRIMARY KEY , \"FIRST_NAME\" VARCHAR (20) UNIQUE , \"LAST_NAME\" VARCHAR (30) )",
                sql);
    }

    /**
     * An autoincrement key whose generated values start at a floor (dirigible #9275).
     */
    @Test
    public void createTableWithAutoincrementStart() {
        String sql = SqlFactory.getNative(new H2SqlDialect())
                               .create()
                               .table("CITIES")
                               .column("ID", DataType.BIGINT, true, false, false, true, 1000000000000L, false, false)
                               .column("NAME", DataType.VARCHAR, false, true, false, "(40)")
                               .build();

        assertEquals("CREATE TABLE \"CITIES\" ( \"ID\" BIGINT NOT NULL AUTO_INCREMENT(1000000000000) PRIMARY KEY , \"NAME\" VARCHAR (40) )",
                sql);
    }

}
