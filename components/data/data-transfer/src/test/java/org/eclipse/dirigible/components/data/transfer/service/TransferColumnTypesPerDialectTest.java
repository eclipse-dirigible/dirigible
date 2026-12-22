/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.transfer.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.eclipse.dirigible.database.sql.DataType;
import org.eclipse.dirigible.database.sql.ISqlDialect;
import org.eclipse.dirigible.database.sql.SqlException;
import org.eclipse.dirigible.database.sql.dialects.DefaultSqlDialect;
import org.eclipse.dirigible.database.sql.dialects.h2.H2SqlDialect;
import org.eclipse.dirigible.database.sql.dialects.hana.HanaSqlDialect;
import org.eclipse.dirigible.database.sql.dialects.mariadb.MariaDBSqlDialect;
import org.eclipse.dirigible.database.sql.dialects.mssql.MSSQLSqlDialect;
import org.eclipse.dirigible.database.sql.dialects.mysql.MySQLSqlDialect;
import org.eclipse.dirigible.database.sql.dialects.postgres.PostgresSqlDialect;
import org.eclipse.dirigible.database.sql.dialects.snowflake.SnowflakeSqlDialect;
import org.junit.jupiter.api.Test;

/**
 * What a data transfer creates in each database the platform has a dialect for: the character large
 * object, which MySQL and MariaDB call LONGTEXT, and the two types a table definition cannot
 * declare (UUID and TIMESTAMP WITH TIME ZONE), which a dialect either renders as the database's own
 * type or refuses with a sentence naming the type and the database - never as SQL the database
 * rejects.
 */
class TransferColumnTypesPerDialectTest {

    @Test
    void aCharacterLargeObjectIsRenderedAsTheDatabasesUnboundedText() {
        assertEquals("CLOB", name(new H2SqlDialect(), DataType.CLOB));
        assertEquals("TEXT", name(new PostgresSqlDialect(), DataType.CLOB));
        assertEquals("NVARCHAR(MAX)", name(new MSSQLSqlDialect(), DataType.CLOB));
        assertEquals("LONGTEXT", name(new MySQLSqlDialect(), DataType.CLOB));
        assertEquals("LONGTEXT", name(new MariaDBSqlDialect(), DataType.CLOB));
        assertEquals("CLOB", name(new HanaSqlDialect(), DataType.CLOB));
    }

    @Test
    void aUuidIsRenderedWhereTheDatabaseHasOneAndRefusedWhereItDoesNot() {
        assertEquals("UUID", name(new H2SqlDialect(), DataType.UUID));
        assertEquals("UUID", name(new PostgresSqlDialect(), DataType.UUID));
        assertEquals("UNIQUEIDENTIFIER", name(new MSSQLSqlDialect(), DataType.UUID));
        assertRefused(new MySQLSqlDialect(), DataType.UUID, "MySQL");
        assertRefused(new MariaDBSqlDialect(), DataType.UUID, "MariaDB");
        assertRefused(new HanaSqlDialect(), DataType.UUID, "Hana");
        assertRefused(new SnowflakeSqlDialect(), DataType.UUID, "Snowflake");
    }

    @Test
    void aTimestampWithATimeZoneIsRenderedWhereTheDatabaseHasOneAndRefusedWhereItDoesNot() {
        assertEquals("TIMESTAMP WITH TIME ZONE", name(new H2SqlDialect(), DataType.TIMESTAMP_WITH_TIME_ZONE));
        assertEquals("TIMESTAMP WITH TIME ZONE", name(new PostgresSqlDialect(), DataType.TIMESTAMP_WITH_TIME_ZONE));
        assertEquals("DATETIMEOFFSET", name(new MSSQLSqlDialect(), DataType.TIMESTAMP_WITH_TIME_ZONE));
        assertEquals("TIMESTAMP_TZ", name(new SnowflakeSqlDialect(), DataType.TIMESTAMP_WITH_TIME_ZONE));
        assertRefused(new MySQLSqlDialect(), DataType.TIMESTAMP_WITH_TIME_ZONE, "MySQL");
        assertRefused(new MariaDBSqlDialect(), DataType.TIMESTAMP_WITH_TIME_ZONE, "MariaDB");
        assertRefused(new HanaSqlDialect(), DataType.TIMESTAMP_WITH_TIME_ZONE, "Hana");
    }

    @Test
    void aTableDefinitionDoesNotFindTheTransferOnlyTypes() {
        assertThrows(IllegalArgumentException.class, () -> DataType.valueOfByName("UUID"));
        assertThrows(IllegalArgumentException.class, () -> DataType.valueOfByName("timestamp with time zone"));
        assertEquals(DataType.UUID, DataType.valueOfByTransferName("uuid"));
        assertEquals(DataType.TIMESTAMP_WITH_TIME_ZONE, DataType.valueOfByTransferName("TIMESTAMP WITH TIME ZONE"));
        assertEquals(DataType.INTEGER, DataType.valueOfByTransferName("integer"));
    }

    private static String name(ISqlDialect<?, ?, ?, ?, ?, ?, ?, ?, ?> dialect, DataType type) {
        return dialect.getDataTypeName(type);
    }

    private static void assertRefused(DefaultSqlDialect<?, ?, ?, ?, ?, ?, ?, ?, ?> dialect, DataType type, String database) {
        SqlException refusal = assertThrows(SqlException.class, () -> dialect.getDataTypeName(type));
        assertTrue(refusal.getMessage()
                          .contains(type.toString()),
                refusal.getMessage());
        assertTrue(refusal.getMessage()
                          .contains(database + " database"),
                refusal.getMessage());
    }
}
