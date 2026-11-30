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

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Executes the statements that carry a credential in clear text - what {@link CreateUserBuilder}
 * and {@link AlterUserBuilder} build - so that the credential never travels further than the
 * database.
 * <p>
 * A driver quotes the statement it failed on in its exception message (H2 appends
 * {@code SQL statement: CREATE USER ... PASSWORD '...'}), and that message is what every caller
 * logs and what an HTTP error body answers. A failure is therefore rethrown as a new
 * {@link SQLException} that names the operation, keeps the database's reason, SQL state and error
 * code, and has the credential masked. The driver's exception is deliberately not attached as the
 * cause: its message, and the messages of everything chained to it, still hold the credential.
 */
public final class CredentialStatements {

    /** What stands in for the credential in a failure message. */
    static final String MASK = "****";

    /** The quote symbol the user builders encapsulate the credential literal with. */
    private static final String QUOTE = "'";

    private CredentialStatements() {}

    /**
     * Executes what a user builder produced, which on some dialects is more than one statement -
     * creating a user on MSSQL is a server login and a database user. The statements are separated only
     * at a semicolon outside a quoted literal or identifier: the credential is a literal, and a
     * semicolon inside it is part of it.
     *
     * @param connection the connection to execute on
     * @param sql the generated statement, or several separated by a semicolon
     * @param credential the credential the statements carry
     * @param operation what the statements do, naming their subject (e.g. {@code create user [X]}); it
     *        prefixes the failure message
     * @throws SQLException the failure of a statement, naming the operation, with the credential masked
     */
    public static void execute(Connection connection, String sql, String credential, String operation) throws SQLException {
        for (String statement : splitOutsideQuotes(sql)) {
            if (!statement.isBlank()) {
                try (PreparedStatement preparedStatement = connection.prepareStatement(statement.trim())) {
                    preparedStatement.executeUpdate();
                } catch (SQLException ex) {
                    throw withoutCredential(ex, credential, operation);
                }
            }
        }
    }

    /**
     * Splits at every semicolon outside a single- or double-quoted section. A doubled quote inside a
     * section closes and reopens it, which leaves the semicolons in it where they belong.
     *
     * @param sql the statements
     * @return the statements, one per element
     */
    static List<String> splitOutsideQuotes(String sql) {
        List<String> statements = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        char openQuote = 0;
        for (char c : sql.toCharArray()) {
            if (openQuote == 0 && c == ';') {
                statements.add(current.toString());
                current.setLength(0);
                continue;
            }
            if (openQuote == 0 && (c == '\'' || c == '"')) {
                openQuote = c;
            } else if (c == openQuote) {
                openQuote = 0;
            }
            current.append(c);
        }
        statements.add(current.toString());
        return statements;
    }

    /**
     * Builds the failure a caller gets: the operation and the database's reason, without the
     * credential.
     *
     * @param failure the driver's failure
     * @param credential the credential to mask
     * @param operation what the statement does
     * @return the failure to throw
     */
    static SQLException withoutCredential(SQLException failure, String credential, String operation) {
        String reason = mask(failure.getMessage(), credential);
        SQLException masked = new SQLException("Failed to " + operation + ": " + reason, failure.getSQLState(), failure.getErrorCode());
        masked.setStackTrace(failure.getStackTrace());
        return masked;
    }

    /**
     * Masks every occurrence of the credential in a text, both as the statement spells it (a quote
     * inside the literal doubled) and as given.
     *
     * @param text the text
     * @param credential the credential
     * @return the text without the credential
     */
    static String mask(String text, String credential) {
        if (text == null || credential == null || credential.isEmpty()) {
            return text;
        }
        return text.replace(credential.replace(QUOTE, QUOTE + QUOTE), MASK)
                   .replace(credential, MASK);
    }
}
