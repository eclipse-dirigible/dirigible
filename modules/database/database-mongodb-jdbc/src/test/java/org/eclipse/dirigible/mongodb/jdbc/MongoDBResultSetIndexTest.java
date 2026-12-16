/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.mongodb.jdbc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.Arrays;
import java.util.Iterator;

import org.bson.Document;
import org.junit.Test;

import com.mongodb.client.FindIterable;
import com.mongodb.client.MongoCursor;

/**
 * JDBC columns are 1-based: the result set and its metadata must agree on that for every accessor
 * (#9428), without a MongoDB.
 */
public class MongoDBResultSetIndexTest {

    private static MongoDBResultSet resultSetOf(Document... documents) throws SQLException {
        MongoDBConnection connection = mock(MongoDBConnection.class);
        when(connection.getCollectionName()).thenReturn("people");
        Connection jdbcConnection = mock(Connection.class);
        when(jdbcConnection.unwrap(MongoDBConnection.class)).thenReturn(connection);
        Statement statement = mock(Statement.class);
        when(statement.getConnection()).thenReturn(jdbcConnection);

        Iterator<Document> rows = Arrays.asList(documents)
                                        .iterator();
        @SuppressWarnings("unchecked")
        MongoCursor<Document> cursor = mock(MongoCursor.class);
        when(cursor.hasNext()).thenAnswer(invocation -> rows.hasNext());
        when(cursor.next()).thenAnswer(invocation -> rows.next());
        @SuppressWarnings("unchecked")
        FindIterable<Document> iterable = mock(FindIterable.class);
        when(iterable.iterator()).thenReturn(cursor);
        return new MongoDBResultSet(statement, iterable);
    }

    @Test
    public void everyColumnIsReadByItsOneBasedIndex() throws SQLException {
        ResultSet resultSet = resultSetOf(new Document("name", "Ada").append("age", 36)
                                                                     .append("address", new Document("city", "London")));

        assertTrue(resultSet.next());
        ResultSetMetaData metaData = resultSet.getMetaData();
        assertEquals(3, metaData.getColumnCount());
        // columns are the document's keys in sorted order: address, age, name
        assertEquals("address", metaData.getColumnName(1));
        assertEquals("age", metaData.getColumnLabel(2));
        assertEquals("name", metaData.getColumnName(3));
        assertEquals(Types.INTEGER, metaData.getColumnType(2));

        assertEquals(new Document("city", "London"), resultSet.getObject(1));
        assertEquals(36, resultSet.getObject(2));
        assertEquals(36, resultSet.getInt(2));
        assertEquals("Ada", resultSet.getObject(3));
        assertEquals("Ada", resultSet.getString(3));
        assertEquals("36", resultSet.getString(2));
    }

    @Test
    public void numericAndBooleanAccessorsReadTheirColumn() throws SQLException {
        ResultSet resultSet = resultSetOf(new Document("a", true).append("b", 7)
                                                                 .append("c", 9L)
                                                                 .append("d", 1.5));
        assertTrue(resultSet.next());

        assertTrue(resultSet.getBoolean(1));
        assertEquals(7, resultSet.getInt(2));
        assertEquals(7, resultSet.getShort(2));
        assertEquals(7, resultSet.getByte(2));
        assertEquals(9L, resultSet.getLong(3));
        assertEquals(1.5, resultSet.getDouble(4), 0.0);
        assertEquals(1.5f, resultSet.getFloat(4), 0.0f);
    }

    @Test
    public void aRowWithAnotherKeySetIsReadAgainstItsOwnColumns() throws SQLException {
        ResultSet resultSet = resultSetOf(new Document("a", 1).append("b", 2), new Document("b", 3));

        assertTrue(resultSet.next());
        assertEquals(2, resultSet.getMetaData()
                                 .getColumnCount());
        assertEquals(2, resultSet.getObject(2));
        assertTrue(resultSet.next());
        assertEquals(1, resultSet.getMetaData()
                                 .getColumnCount());
        assertEquals("b", resultSet.getMetaData()
                                   .getColumnName(1));
        assertEquals(3, resultSet.getObject(1));
    }

    @Test
    public void aMissingValueIsNull() throws SQLException {
        ResultSet resultSet = resultSetOf(new Document("a", null));
        assertTrue(resultSet.next());

        assertNull(resultSet.getObject(1));
        assertNull(resultSet.getString(1));
    }

    @Test
    public void aColumnOutsideTheRowIsASqlException() throws SQLException {
        ResultSet resultSet = resultSetOf(new Document("a", 1));
        assertTrue(resultSet.next());

        for (int column : new int[] {0, -1, 2}) {
            try {
                resultSet.getObject(column);
                fail("column " + column + " must be refused");
            } catch (SQLException expected) {
                assertNotNull(expected.getMessage());
            }
            try {
                resultSet.getMetaData()
                         .getColumnName(column);
                fail("column " + column + " must be refused by the metadata");
            } catch (SQLException expected) {
                assertNotNull(expected.getMessage());
            }
        }
        assertFalse(resultSet.next());
    }

    @Test
    public void everyResultSetOfTheDatabaseMetadataIsNonNull() throws Exception {
        MongoDBConnection connection = mock(MongoDBConnection.class);
        MongoDBDatabaseMetadata metadata = new MongoDBDatabaseMetadata(connection);

        assertEmpty(metadata.getProcedures(null, null, "%"));
        assertEmpty(metadata.getProcedureColumns(null, null, "%", "%"));
        assertEmpty(metadata.getFunctions(null, null, "%"));
        assertEmpty(metadata.getFunctionColumns(null, null, "%", "%"));
        assertEmpty(metadata.getCatalogs());
        assertEmpty(metadata.getTableTypes());
        assertEmpty(metadata.getColumnPrivileges(null, null, "t", "%"));
        assertEmpty(metadata.getTablePrivileges(null, null, "%"));
        assertEmpty(metadata.getBestRowIdentifier(null, null, "t", 0, true));
        assertEmpty(metadata.getVersionColumns(null, null, "t"));
        assertEmpty(metadata.getImportedKeys(null, null, "t"));
        assertEmpty(metadata.getExportedKeys(null, null, "t"));
        assertEmpty(metadata.getCrossReference(null, null, "t", null, null, "u"));
        assertEmpty(metadata.getTypeInfo());
        assertEmpty(metadata.getUDTs(null, null, "%", null));
        assertEmpty(metadata.getSuperTypes(null, null, "%"));
        assertEmpty(metadata.getSuperTables(null, null, "%"));
        assertEmpty(metadata.getAttributes(null, null, "%", "%"));
        assertEmpty(metadata.getClientInfoProperties());
        assertEmpty(metadata.getPseudoColumns(null, null, "%", "%"));
    }

    private static void assertEmpty(ResultSet resultSet) throws SQLException {
        assertNotNull(resultSet);
        assertEquals(0, resultSet.getMetaData()
                                 .getColumnCount());
        assertFalse(resultSet.next());
    }
}
