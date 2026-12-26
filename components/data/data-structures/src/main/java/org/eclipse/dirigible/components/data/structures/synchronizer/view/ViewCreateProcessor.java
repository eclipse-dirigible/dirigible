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
import java.sql.PreparedStatement;
import java.sql.SQLException;

/**
 * The View Create Processor.
 */
public class ViewCreateProcessor {

    /** The Constant logger. */
    private static final Logger logger = LoggerFactory.getLogger(ViewCreateProcessor.class);

    private static final String CREATE = "CREATE ";

    private static final String CREATE_OR_REPLACE = "CREATE OR REPLACE ";

    /**
     * Creates the view, in the place of the one the database already holds under its name. It is
     * replaced where it stands if the database allows it, which it does as long as the columns stay:
     * nobody finds it missing meanwhile, and another view reading it reads the new definition.
     * Otherwise it is dropped and created. When the drop is refused, because another object reads the
     * view, it keeps its old definition and the refusal is thrown - the readers are never dropped with
     * it.
     *
     * @param connection the connection
     * @param viewModel the view model
     * @throws SQLException the refusal, carrying the database's reason
     */
    public static void createOrReplace(Connection connection, View viewModel) throws SQLException {
        SQLException refusedReplace;
        try {
            executeUpdate(connection, CREATE_OR_REPLACE + createStatement(connection, viewModel).substring(CREATE.length()));
            return;
        } catch (SQLException e) {
            logger.debug("View [{}] cannot be replaced in place, hence it will be dropped and created", viewModel.getName(), e);
            refusedReplace = e;
        }
        try {
            ViewDropProcessor.execute(connection, viewModel);
        } catch (SQLException refusedDrop) {
            throw new SQLException(refusedDrop.getMessage() + "; replacing it in place failed too: " + refusedReplace.getMessage(),
                    refusedDrop);
        }
        execute(connection, viewModel);
    }

    /**
     * Execute the corresponding statement.
     *
     * @param connection the connection
     * @param viewModel the view model
     * @throws SQLException the refusal, also where a table or a view of that name exists
     */
    public static void execute(Connection connection, View viewModel) throws SQLException {
        logger.info("Processing Create View: [{}]", viewModel.getName());
        String sql = createStatement(connection, viewModel);
        try {
            executeUpdate(connection, sql);
        } catch (SQLException ex) {
            throw new SQLException("Failed to create view [" + viewModel + "] using sql [" + sql + "]", ex);
        }
    }

    private static String createStatement(Connection connection, View viewModel) throws SQLException {
        return SqlFactory.getNative(connection)
                         .create()
                         .view("\"" + viewModel.getName() + "\"")
                         .asSelect(viewModel.getQuery())
                         .build();
    }

    private static void executeUpdate(Connection connection, String sql) throws SQLException {
        logger.info("About to execute sql [{}]", sql);
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.executeUpdate();
        }
    }

}
