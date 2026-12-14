/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.base.logging;

import java.sql.SQLException;

import org.slf4j.LoggerFactory;
import org.slf4j.Marker;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;

/**
 * Reports the JDBC errors Hibernate logs without the data the driver quotes in them (dirigible
 * #9198).
 *
 * <p>
 * Every Hibernate session factory logs a failed statement through
 * {@code org.hibernate.orm.jdbc.error} before anything can catch it: the error code and SQLState at
 * WARN, and then the driver's message word for word. For a refused write that message quotes what
 * was refused - H2's
 * {@code ... ON PUBLIC.EMPLOYEE(EMAIL NULLS FIRST) VALUES ( 'ann@example.com' )}, PostgreSQL's
 * {@code Detail: Key ("EMAIL")=(ann@example.com) already exists.} or {@code Failing row contains
 * (...)} - so a person's e-mail reached the log on an ordinary duplicate, which the platform
 * answers as a 409 and logs nowhere else.
 *
 * <p>
 * This filter replaces those lines with one of its own per error. Hibernate's WARN lines are
 * dropped, and its DEBUG report - the only one that carries the {@link SQLException} itself rather
 * than its text - is switched on for that logger alone, taken here and dropped too. What is logged
 * instead, at WARN under this class's name:
 * <ul>
 * <li>for an integrity constraint violation (SQLState class 23) or a data exception (class 22), the
 * two classes whose messages are about the data of the statement: the error code, the SQLState and,
 * where the message has a shape known to name the constraint apart from the data, the constraint -
 * never the message;</li>
 * <li>for every other error: the error code, the SQLState and the driver's message, as before.</li>
 * </ul>
 * A message shape that is not recognised names no constraint: the codes still say that a constraint
 * was violated and of which kind. Should Hibernate stop handing over the exception, nothing is
 * logged rather than the message.
 *
 * <p>
 * Registered as a {@code turboFilter} in the logback configuration, so it covers every session
 * factory of the process: the system one and the ones of the entity stores. The same error caught
 * and logged with its throwable later on is rendered by {@link JdbcErrorThrowableConverter}.
 */
public class JdbcErrorLogFilter extends TurboFilter {

    /** The logger Hibernate reports a failed statement on (its {@code SQLExceptionLogging}). */
    static final String HIBERNATE_JDBC_ERROR_LOGGER = "org.hibernate.orm.jdbc.error";

    private static final org.slf4j.Logger LOGGER = LoggerFactory.getLogger(JdbcErrorLogFilter.class);

    private static final String INTEGRITY_CONSTRAINT_VIOLATION = "23";
    private static final String DATA_EXCEPTION = "22";

    /** How PostgreSQL starts the primary line of an error; the data follows on its Detail line. */
    private static final String POSTGRESQL_PRIMARY = "ERROR: ";
    private static final String POSTGRESQL_VIOLATES = " violates ";

    /** H2 quotes the constraint, its index, table and columns, and then the refused values. */
    private static final String H2_VIOLATION = "violation: \"";
    private static final String H2_VALUES = " VALUES ";

    @Override
    public FilterReply decide(Marker marker, Logger logger, Level level, String format, Object[] params, Throwable failure) {
        if (!HIBERNATE_JDBC_ERROR_LOGGER.equals(logger.getName())) {
            return FilterReply.NEUTRAL;
        }
        if (Level.WARN.equals(level)) {
            return FilterReply.DENY;
        }
        if (!Level.DEBUG.equals(level)) {
            return FilterReply.NEUTRAL;
        }
        if (failure instanceof SQLException sqlException) {
            report(sqlException);
            return FilterReply.DENY;
        }
        // the question whether DEBUG is on (no message yet) is answered yes, so the exception is handed
        // over
        return format == null ? FilterReply.ACCEPT : FilterReply.NEUTRAL;
    }

    private static void report(SQLException failure) {
        for (SQLException error = failure; error != null; error = error.getNextException()) {
            String summary = summaryOf(error);
            if (summary == null) {
                LOGGER.warn("JDBC error [{}], SQLState [{}]: {}", error.getErrorCode(), error.getSQLState(), error.getMessage());
            } else {
                LOGGER.warn("{}", summary);
            }
        }
    }

    /**
     * What is logged in place of the driver's message of an error about the data of its statement.
     *
     * @param error the error
     * @return the error code, the SQLState and, where it can be read apart from the data, the
     *         constraint - or {@code null} for an error outside SQLState classes 23 and 22, whose
     *         message is logged as it is
     */
    static String summaryOf(SQLException error) {
        String state = error.getSQLState();
        if (!quotesData(state)) {
            return null;
        }
        String constraint = constraintOf(error.getMessage(), state);
        return "JDBC error [" + error.getErrorCode() + "], SQLState [" + state + "]: " + kindOf(state)
                + (constraint == null ? "" : " [" + constraint + "]") + " - the driver's message is not logged, it quotes the refused data";
    }

    private static boolean quotesData(String state) {
        return state != null && (state.startsWith(INTEGRITY_CONSTRAINT_VIOLATION) || state.startsWith(DATA_EXCEPTION));
    }

    private static String kindOf(String state) {
        return state.startsWith(INTEGRITY_CONSTRAINT_VIOLATION) ? "integrity constraint violation" : "data exception";
    }

    /**
     * The constraint an integrity violation names, read only out of a message whose shape is known to
     * keep the refused data apart from it.
     *
     * @param message the driver's message
     * @param state the SQLState of the error
     * @return what the message says up to where the data starts, or {@code null} for a data exception
     *         and for a shape that is not recognised
     */
    static String constraintOf(String message, String state) {
        if (message == null || state == null || !state.startsWith(INTEGRITY_CONSTRAINT_VIOLATION)) {
            return null;
        }
        if (message.startsWith(POSTGRESQL_PRIMARY)) {
            int end = message.indexOf('\n');
            String primary = message.substring(POSTGRESQL_PRIMARY.length(), end < 0 ? message.length() : end)
                                    .trim();
            return primary.contains(POSTGRESQL_VIOLATES) ? primary : null;
        }
        int start = message.indexOf(H2_VIOLATION);
        if (start < 0) {
            return null;
        }
        start += H2_VIOLATION.length();
        int end = message.indexOf(H2_VALUES, start);
        return end < 0 ? null
                : message.substring(start, end)
                         .trim();
    }
}
