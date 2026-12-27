/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.management.service;


import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.data.sources.domain.DataSource;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.data.sources.service.DataSourceService;
import org.eclipse.dirigible.components.database.DirigibleDataSource;
import org.eclipse.dirigible.components.database.helpers.DatabaseQueryHelper;
import org.eclipse.dirigible.components.database.helpers.DatabaseResultSetHelper;
import org.eclipse.dirigible.components.database.helpers.DatabaseQueryHelper.RequestExecutionCallback;
import org.eclipse.dirigible.components.database.sql.SqlScript;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.google.gson.JsonElement;

/**
 * The Class DataSourceMetadataService.
 */
@Service
public class DatabaseExecutionService {

    /** The Constant logger. */
    private static final Logger logger = LoggerFactory.getLogger(DatabaseExecutionService.class);

    /** Runs one statement of a script on a connection. */
    @FunctionalInterface
    private interface StatementRunner {
        void run(Connection connection, String statement, RequestExecutionCallback callback);
    }

    /** The limited. */
    private final boolean LIMITED = true;

    /** The data sources manager. */
    private final DataSourcesManager datasourceManager;

    /** The data sources service. */
    private final DataSourceService datasourceService;

    /**
     * Instantiates a new data source endpoint.
     *
     * @param datasourceManager the datasource manager
     * @param datasourceService the datasource service
     */
    @Autowired
    public DatabaseExecutionService(DataSourcesManager datasourceManager, DataSourceService datasourceService) {
        this.datasourceManager = datasourceManager;
        this.datasourceService = datasourceService;
    }

    /**
     * Gets the data sources.
     *
     * @return the data sources
     */
    public Set<String> getDataSourcesNames() {
        return datasourceService.getAll()
                                .stream()
                                .map(DataSource::getName)
                                .collect(Collectors.toSet());
    }


    /**
     * Execute query.
     *
     * @param datasource the datasource
     * @param sql the sql
     * @param isJson the is json
     * @param isCsv the is csv
     * @param output the output
     */
    public void executeQuery(String datasource, String sql, boolean isJson, boolean isCsv, OutputStream output) {
        javax.sql.DataSource dataSource = datasourceManager.getDataSource(datasource);
        if (dataSource != null) {
            executeStatement(dataSource, sql, true, isJson, isCsv, true, output);
        }
    }

    /**
     * Execute update.
     *
     * @param datasource the datasource
     * @param sql the sql
     * @param isJson the is json
     * @param isCsv the is csv
     * @param output the output
     */
    public void executeUpdate(String datasource, String sql, boolean isJson, boolean isCsv, OutputStream output) {
        javax.sql.DataSource dataSource = datasourceManager.getDataSource(datasource);
        if (dataSource != null) {
            executeStatement(dataSource, sql, false, isJson, isCsv, true, output);
        }
    }

    /**
     * Execute update.
     *
     * @param datasource the datasource
     * @param sql the sql
     * @param isJson the is json
     * @param isCsv the is csv
     * @param output the output
     */
    public void executeProcedure(String datasource, String sql, boolean isJson, boolean isCsv, OutputStream output) {
        javax.sql.DataSource dataSource = datasourceManager.getDataSource(datasource);
        if (dataSource != null) {
            executeProcedure(dataSource, sql, isJson, isCsv, output);
        }
    }

    /**
     * Executes statements of any kind. The answer is the rows of each statement that gives some, and,
     * where a statement gives none, the number of rows changed by all such statements together.
     *
     * @param datasource the datasource
     * @param sql the sql
     * @param isJson the is json
     * @param isCsv the is csv
     * @param output the output
     */
    public void execute(String datasource, String sql, boolean isJson, boolean isCsv, OutputStream output) {
        DirigibleDataSource dataSource = datasourceManager.getDataSource(datasource);
        if (dataSource == null) {
            return;
        }
        if (dataSource.getDatabaseSystem()
                      .isMongoDB()) {
            // its driver runs queries and updates only
            executeStatement(dataSource, sql, true, isJson, isCsv, true, output);
            return;
        }
        Long changed = run(dataSource, split(sql), isJson, isCsv, true, output, DatabaseQueryHelper::executeAnyStatement);
        if (changed != null) {
            try {
                output.write(changed.toString()
                                    .getBytes(StandardCharsets.UTF_8));
                output.flush();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    /**
     * Execute statement.
     *
     * @param dataSource the data source
     * @param sql the sql
     * @param isQuery the is query
     * @param isJson the is json
     * @param isCsv the is csv
     * @param limited the limited
     * @param output the output
     */
    public void executeStatement(javax.sql.DataSource dataSource, String sql, boolean isQuery, boolean isJson, boolean isCsv,
            boolean limited, OutputStream output) {
        List<SqlScript.Statement> statements = isQuery ? splitQueries(sql) : split(sql);
        run(dataSource, statements, isJson, isCsv, limited, output,
                (connection, statement, callback) -> DatabaseQueryHelper.executeSingleStatement(connection, statement, isQuery, callback));
    }

    public void executeStatement(DirigibleDataSource dataSource, String sql, Optional<JsonElement> parameters, boolean isQuery,
            boolean isJson, boolean isCsv, boolean limited, OutputStream output) {
        List<SqlScript.Statement> statements = isQuery ? splitQueries(sql) : split(sql);
        run(dataSource, statements, isJson, isCsv, limited, output, (connection, statement,
                callback) -> DatabaseQueryHelper.executeSingleStatement(connection, statement, isQuery, parameters, callback));
    }

    /**
     * Execute procedure.
     *
     * @param dataSource the data source
     * @param sql the sql
     * @param isJson the is json
     * @param isCsv the is csv
     * @param output the output
     */
    private void executeProcedure(javax.sql.DataSource dataSource, String sql, boolean isJson, boolean isCsv, OutputStream output) {
        run(dataSource, split(sql), isJson, isCsv, LIMITED, output, DatabaseQueryHelper::executeSingleProcedure);
    }

    private static List<SqlScript.Statement> split(String sql) {
        return sql == null ? List.of() : SqlScript.split(sql);
    }

    /**
     * The statements of a script of queries. One that is by its own words not a query is refused before
     * any of them is run: a driver may run it first and object after (#9888).
     */
    private static List<SqlScript.Statement> splitQueries(String sql) {
        List<SqlScript.Statement> statements = split(sql);
        for (int i = 0; i < statements.size(); i++) {
            if (statements.get(i)
                          .isChange()) {
                throw Refusal.badRequest("application-core:refusals.dataManagement.notAQuery",
                        "Statement {number} changes data or structure and is not a query. Nothing was run.", "number", i + 1);
            }
        }
        return statements;
    }

    /**
     * Runs the statements one after the other, each committed by itself and each on its own connection.
     * One that fails does not stop the next ones; the refusal at the end says which were applied.
     *
     * @return the number of rows changed by the statements that gave no result set, or null when there
     *         was no such statement
     */
    private Long run(javax.sql.DataSource dataSource, List<SqlScript.Statement> statements, boolean isJson, boolean isCsv, boolean limited,
            OutputStream output, StatementRunner runner) {

        // Writing a result sends the response off as a success, and a failure of a later statement could
        // no longer be told: the results of a script wait for its end. Only where their size is limited.
        boolean held = limited && statements.size() > 1;
        ByteArrayOutputStream results = new ByteArrayOutputStream();
        OutputStream target = held ? results : output;

        Map<Integer, List<String>> errors = new LinkedHashMap<>();
        Long[] changed = {null};

        for (int i = 0; i < statements.size(); i++) {
            List<String> statementErrors = new ArrayList<>();

            try (Connection connection = dataSource.getConnection()) {
                runner.run(connection, statements.get(i)
                                                 .sql(),
                        new RequestExecutionCallback() {
                            @Override
                            public void updateDone(int recordsCount) {
                                changed[0] = (changed[0] == null ? 0 : changed[0]) + Math.max(recordsCount, 0);
                            }

                            @Override
                            public void queryDone(ResultSet rs) {
                                try {
                                    if (isJson) {
                                        DatabaseResultSetHelper.toJson(rs, limited, true, target);
                                    } else if (isCsv) {
                                        DatabaseResultSetHelper.toCsv(rs, limited, false, target);
                                    } else {
                                        DatabaseResultSetHelper.print(rs, limited, target);
                                    }
                                } catch (Exception e) {
                                    if (logger.isWarnEnabled()) {
                                        logger.warn(e.getMessage(), e);
                                    }
                                    statementErrors.add(e.getMessage());
                                }
                            }

                            @Override
                            public void error(Throwable t) {
                                if (logger.isWarnEnabled()) {
                                    logger.warn(t.getMessage(), t);
                                }
                                statementErrors.add(t.getMessage());
                            }
                        });
            } catch (SQLException e) {
                if (logger.isWarnEnabled()) {
                    logger.warn(e.getMessage(), e);
                }
                statementErrors.add(reasonOf(e));
            }

            if (!statementErrors.isEmpty()) {
                errors.put(i + 1, statementErrors);
            }
        }

        if (!errors.isEmpty()) {
            throw failed(errors, statements.size());
        }

        if (held) {
            try {
                results.writeTo(output);
                output.flush();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return changed[0];
    }

    /**
     * Why a statement could not run: the failure's message, followed by its cause's when that differs.
     * A connection the pool could not give says only "Connection is not available"; the driver's own
     * words - the database refusing or not answering - are its cause (#9124).
     *
     * @param failure the failure
     * @return the reason
     */
    private static String reasonOf(SQLException failure) {
        Throwable cause = failure.getCause();
        String own = failure.getMessage();
        if (cause == null || cause.getMessage() == null || cause.getMessage()
                                                                .equals(own)) {
            return own;
        }
        return own + " " + cause.getMessage();
    }

    /**
     * The refusal of a script with statements the database refused. The driver's own messages are what
     * the developer who wrote the statement needs, so they are the sentence's reason, untranslated. Of
     * several statements it says which were applied and which were not: each is committed by itself.
     *
     * @param errors the driver's messages by the number of the failed statement, counted from one
     * @param total the number of statements in the script
     * @return the refusal to throw
     */
    private static Refusal failed(Map<Integer, List<String>> errors, int total) {
        String reason = errors.values()
                              .stream()
                              .flatMap(List::stream)
                              .collect(Collectors.joining("\n"));
        if (total == 1) {
            return Refusal.badRequest("application-core:refusals.dataManagement.statementFailed", "The statement failed: {reason}",
                    "reason", reason);
        }
        if (errors.size() == total) {
            return Refusal.badRequest("application-core:refusals.dataManagement.scriptNotApplied",
                    "None of the {total} statements was applied: {reason}", "total", total, "reason", reason);
        }
        String applied = IntStream.rangeClosed(1, total)
                                  .filter(number -> !errors.containsKey(number))
                                  .mapToObj(String::valueOf)
                                  .collect(Collectors.joining(", "));
        String failed = errors.keySet()
                              .stream()
                              .map(String::valueOf)
                              .collect(Collectors.joining(", "));
        return Refusal.badRequest("application-core:refusals.dataManagement.scriptPartlyApplied",
                "Of the {total} statements, these were applied: {applied}. These failed: {failed}. Reason: {reason}", "total", total,
                "applied", applied, "failed", failed, "reason", reason);
    }

}
