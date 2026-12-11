/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.store.java.store;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.hibernate.Session;
import org.hibernate.dialect.PostgreSQLDialect;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The collation a database orders a language's text by, for a translated {@code order by}
 * (dirigible #9165). Without one, text is ordered by the database's default collation - on a
 * {@code C} database by code point.
 *
 * <ul>
 * <li>PostgreSQL: the ICU collation of the language ({@code "bg-x-icu"}), when the server was built
 * with ICU - it is looked up in {@code pg_collation} once per database and language.</li>
 * <li>Any other database (H2 included): none. H2 compares text by code point, which keeps the
 * Bulgarian alphabet's order within one letter case (it uses no letter Unicode places between its
 * own), and orders every upper-case letter before every lower-case one.</li>
 * </ul>
 */
final class LanguageCollations {

    private static final Logger LOGGER = LoggerFactory.getLogger(LanguageCollations.class);

    /** By database URL and language: the quoted collation, or empty when the database has none. */
    private final Map<String, Optional<String>> known = new ConcurrentHashMap<>();

    /**
     * @param session the session the read runs on
     * @param language a language code, of letters only
     * @return the quoted collation name to order the language's text by, or {@code null}
     */
    String of(Session session, String language) {
        if (!(session.getSessionFactory()
                     .unwrap(SessionFactoryImplementor.class)
                     .getJdbcServices()
                     .getDialect() instanceof PostgreSQLDialect)) {
            return null;
        }
        return session.doReturningWork(connection -> known.computeIfAbsent(connection.getMetaData()
                                                                                     .getURL()
                + "|" + language, key -> icuCollation(connection, language)))
                      .orElse(null);
    }

    private static Optional<String> icuCollation(Connection connection, String language) {
        String name = language + "-x-icu";
        try (PreparedStatement statement = connection.prepareStatement("select 1 from pg_collation where collname = ?")) {
            statement.setString(1, name);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (resultSet.next()) {
                    return Optional.of("\"" + name + "\"");
                }
            }
            LOGGER.info("PostgreSQL has no ICU collation [{}]: text translated into [{}] is ordered by the database's default collation",
                    name, language);
            return Optional.empty();
        } catch (SQLException e) {
            LOGGER.warn("Could not look up the PostgreSQL collation [{}]; text translated into [{}] is ordered by the default collation",
                    name, language, e);
            return Optional.empty();
        }
    }
}
