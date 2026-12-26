/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.structures.synchronizer.view;

import org.eclipse.dirigible.components.data.structures.domain.View;
import org.eclipse.dirigible.database.sql.SqlFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * The View Drop Processor.
 */
public class ViewDropProcessor {

    /** The Constant logger. */
    private static final Logger logger = LoggerFactory.getLogger(ViewDropProcessor.class);

    /** The metadata type of a view, which no table is reported under. */
    private static final String[] VIEW_TYPE = {"VIEW"};

    /**
     * Drops the view. Nothing is done where the database holds no view of that name - a table of the
     * same name is never touched. The drop is never a cascade: a view another object reads is refused
     * by the database.
     *
     * @param connection the connection
     * @param viewModel the view model
     * @throws SQLException the refusal, naming the view and carrying the database's reason
     */
    public static void execute(Connection connection, View viewModel) throws SQLException {
        logger.info("Processing Drop View: [{}]", viewModel.getName());
        if (!exists(connection, viewModel.getName())) {
            return;
        }
        String sql = SqlFactory.getNative(connection)
                               .drop()
                               .view("\"" + viewModel.getName() + "\"")
                               .build();
        logger.info(sql);
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.executeUpdate();
        } catch (SQLException e) {
            if (!exists(connection, viewModel.getName())) {
                logger.debug("View [{}] was dropped by another instance meanwhile", viewModel.getName(), e);
                return;
            }
            throw new SQLException("Failed to drop view [" + viewModel.getName() + "]: " + e.getMessage(), e);
        }
    }

    /**
     * Whether the connection's schema holds a view of exactly this name. The metadata lookup takes the
     * name as a pattern, in which an underscore matches any character, so what it finds is compared.
     */
    private static boolean exists(Connection connection, String name) throws SQLException {
        DatabaseMetaData metadata = connection.getMetaData();
        boolean caseSensitive = metadata.supportsMixedCaseQuotedIdentifiers();
        try (ResultSet views = metadata.getTables(null, connection.getSchema(), name, VIEW_TYPE)) {
            while (views.next()) {
                String found = views.getString("TABLE_NAME");
                if (caseSensitive ? name.equals(found) : name.equalsIgnoreCase(found)) {
                    return true;
                }
            }
            return false;
        }
    }

}
