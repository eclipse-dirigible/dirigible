/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.database.sql.builders.user;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

/**
 * A failing credential statement names the operation and the database's reason, never the
 * credential.
 */
public class CredentialStatementsTest {

    /**
     * The driver quotes the failed statement, credential included; the rethrown failure keeps
     * everything but the credential, and carries no cause that would still hold it.
     */
    @Test
    public void failureKeepsReasonAndMasksCredential() {
        String statement = "CREATE USER \"APP_USER\" PASSWORD 'S3cret-first'";
        Connection connection = failingConnection(
                new SQLException("Admin rights are required for this operation; SQL statement:\n" + statement + " [90040-240]", "42000",
                        90040),
                new ArrayList<>());

        SQLException failure = assertThrows(SQLException.class,
                () -> CredentialStatements.execute(connection, statement, "S3cret-first", "create user [APP_USER]"));

        assertEquals("Failed to create user [APP_USER]: Admin rights are required for this operation; SQL statement:\n"
                + "CREATE USER \"APP_USER\" PASSWORD '****' [90040-240]", failure.getMessage());
        assertEquals("42000", failure.getSQLState());
        assertEquals(90040, failure.getErrorCode());
        assertNull(failure.getCause());
        assertTrue(failure.getStackTrace().length > 0);
    }

    /**
     * A quote in the credential is doubled in the literal; the doubled spelling is masked as well as
     * the plain one.
     */
    @Test
    public void credentialWithQuoteIsMaskedInBothSpellings() {
        String masked = CredentialStatements.mask("PASSWORD 'it''s' near: it's", "it's");

        assertEquals("PASSWORD '****' near: ****", masked);
    }

    /**
     * Nothing to hide leaves the message as the database wrote it.
     */
    @Test
    public void emptyCredentialLeavesTheMessage() {
        assertEquals("reason", CredentialStatements.mask("reason", ""));
        assertEquals("reason", CredentialStatements.mask("reason", null));
        assertNull(CredentialStatements.mask(null, "secret"));
    }

    /**
     * Statements are separated at a semicolon outside quotes only, so a semicolon in the credential
     * stays in its literal.
     */
    @Test
    public void semicolonInsideLiteralDoesNotSplit() throws SQLException {
        List<String> executed = new ArrayList<>();
        Connection connection = failingConnection(null, executed);

        CredentialStatements.execute(connection, "CREATE LOGIN [U] WITH PASSWORD ='a;''b'; CREATE USER \"x;y\" FOR LOGIN [U]", "a;'b",
                "create user [U]");

        assertEquals(List.of("CREATE LOGIN [U] WITH PASSWORD ='a;''b'", "CREATE USER \"x;y\" FOR LOGIN [U]"), executed);
    }

    /**
     * The new password of an ALTER USER is masked as well.
     */
    @Test
    public void everyStatementIsMasked() {
        Connection connection = failingConnection(new SQLException("bad PASSWORD 'p@ss' here"), new ArrayList<>());

        SQLException failure = assertThrows(SQLException.class, () -> CredentialStatements.execute(connection,
                "ALTER USER \"U\" SET PASSWORD 'p@ss'", "p@ss", "set the password of user [U]"));

        assertFalse(failure.getMessage()
                           .contains("p@ss"));
    }

    /**
     * A connection whose statements either record their SQL and succeed, or fail with the given
     * exception.
     */
    private static Connection failingConnection(SQLException failure, List<String> executed) {
        return (Connection) Proxy.newProxyInstance(CredentialStatementsTest.class.getClassLoader(), new Class<?>[] {Connection.class},
                (connectionProxy, connectionMethod, connectionArgs) -> {
                    if (!"prepareStatement".equals(connectionMethod.getName())) {
                        throw new UnsupportedOperationException(connectionMethod.getName());
                    }
                    String sql = (String) connectionArgs[0];
                    return Proxy.newProxyInstance(CredentialStatementsTest.class.getClassLoader(),
                            new Class<?>[] {java.sql.PreparedStatement.class}, (statementProxy, statementMethod, statementArgs) -> {
                                switch (statementMethod.getName()) {
                                    case "executeUpdate":
                                        if (failure != null) {
                                            throw failure;
                                        }
                                        executed.add(sql);
                                        return 0;
                                    case "close":
                                        return null;
                                    default:
                                        throw new UnsupportedOperationException(statementMethod.getName());
                                }
                            });
                });
    }
}
