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

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

import org.eclipse.dirigible.database.sql.SqlFactory;
import org.eclipse.dirigible.database.sql.builders.user.CredentialStatements;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * H2 quotes the statement it failed on in its message; a failing CREATE USER or ALTER USER names
 * the user and H2's reason, never the password.
 */
public class CredentialStatementsH2Test {

    private Connection connection;

    @Before
    public void open() throws SQLException {
        connection = DriverManager.getConnection("jdbc:h2:mem:credential-statements;DB_CLOSE_DELAY=-1", "sa", "");
    }

    @After
    public void close() throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute("DROP ALL OBJECTS");
        }
        connection.close();
    }

    /**
     * A duplicate user: H2's reason and the user are named, the password is not.
     */
    @Test
    public void duplicateUserDoesNotEchoThePassword() throws SQLException {
        String create = SqlFactory.getNative(new H2SqlDialect())
                                  .create()
                                  .user("APP_USER", "Twice-Secret-2")
                                  .build();
        CredentialStatements.execute(connection, create, "Twice-Secret-2", "create user [APP_USER]");

        SQLException failure = assertThrows(SQLException.class,
                () -> CredentialStatements.execute(connection, create, "Twice-Secret-2", "create user [APP_USER]"));

        assertTrue(failure.getMessage(), failure.getMessage()
                                                .startsWith("Failed to create user [APP_USER]: User \"APP_USER\" already exists"));
        assertFalse(failure.getMessage(), failure.getMessage()
                                                 .contains("Twice-Secret-2"));
    }

    /**
     * The new password of a missing user, with a quote and a semicolon in it, is masked in both its
     * spellings and executed as one literal.
     */
    @Test
    public void missingUserDoesNotEchoTheNewPassword() {
        String password = "Rot'ated;Secret";
        String alter = SqlFactory.getNative(new H2SqlDialect())
                                 .alter()
                                 .user("NOT_THERE", password)
                                 .build();

        SQLException failure = assertThrows(SQLException.class,
                () -> CredentialStatements.execute(connection, alter, password, "set the password of user [NOT_THERE]"));

        assertTrue(failure.getMessage(), failure.getMessage()
                                                .startsWith(
                                                        "Failed to set the password of user [NOT_THERE]: User \"NOT_THERE\" not found"));
        assertFalse(failure.getMessage(), failure.getMessage()
                                                 .contains("Rot"));
        assertFalse(failure.getMessage(), failure.getMessage()
                                                 .contains("Secret"));
    }
}
