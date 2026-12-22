/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.csvim.processor;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.apache.commons.csv.QuoteMode;
import org.apache.commons.lang3.StringUtils;
import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.data.csvim.domain.CsvFile;
import org.eclipse.dirigible.components.data.csvim.domain.CsvRecord;
import org.eclipse.dirigible.components.data.csvim.synchronizer.CsvimProcessingException;
import org.eclipse.dirigible.components.data.csvim.utils.CsvimUtils;
import org.eclipse.dirigible.components.data.sources.config.DefaultDataSourceName;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.data.structures.synchronizer.table.IdentityFloors;
import org.eclipse.dirigible.components.database.DatabaseSystem;
import org.eclipse.dirigible.components.database.DirigibleDataSource;
import org.eclipse.dirigible.components.database.domain.ColumnMetadata;
import org.eclipse.dirigible.components.database.domain.TableMetadata;
import org.eclipse.dirigible.database.sql.SqlFactory;
import org.eclipse.dirigible.database.sql.builders.records.SelectBuilder;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.repository.api.RepositoryReadException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.LongConsumer;
import java.util.stream.Collectors;

import static org.eclipse.dirigible.components.api.platform.RepositoryFacade.getResource;

/**
 * The Class CsvimProcessor.
 */
@Component
public class CsvimProcessor {

    /**
     * The Constant logger.
     */
    private static final Logger logger = LoggerFactory.getLogger(CsvimProcessor.class);

    /**
     * The Constant MODULE.
     */
    private static final String MODULE = "dirigible-cms-csvim";

    /**
     * The Constant ERROR_TYPE_PROCESSOR.
     */
    private static final String ERROR_TYPE_PROCESSOR = "PROCESSOR";

    /**
     * The Constant ERROR_MESSAGE_DIFFERENT_COLUMNS_SIZE.
     */
    private static final String ERROR_MESSAGE_DIFFERENT_COLUMNS_SIZE =
            "Error while trying to process CSV record from location [%s]. The number of CSV items should be equal to the number of columns of the database entity.";

    /**
     * The Constant PROBLEM_MESSAGE_DIFFERENT_COLUMNS_SIZE.
     */
    private static final String PROBLEM_MESSAGE_DIFFERENT_COLUMNS_SIZE =
            "Error while trying to process CSV record with Id [%s]. The number of CSV items should be equal to the number of columns of the database entity.";

    /** The Constant PROBLEM_WITH_TABLE_METADATA_OR_CSVPARSER. */
    private static final String PROBLEM_WITH_TABLE_METADATA_OR_CSVPARSER =
            "No table metadata found for table [%s] or CSVParser not created";

    /** The progress of an import nobody follows. */
    private static final LongConsumer NO_PROGRESS = done -> {
    };

    /** The csv processor. */
    private final CsvProcessor csvProcessor;

    /** The datasources manager. */
    private final DataSourcesManager datasourcesManager;

    /** The default data source name. */
    private final String defaultDataSourceName;

    /** The strict mode. */
    private boolean strictMode;

    /**
     * Instantiates a new csvim processor.
     *
     * @param csvProcessor the csvprocessor service
     * @param datasourcesManager the datasources manager
     * @param defaultDataSourceName the default data source name
     */
    @Autowired
    public CsvimProcessor(CsvProcessor csvProcessor, DataSourcesManager datasourcesManager,
            @DefaultDataSourceName String defaultDataSourceName) {
        this.csvProcessor = csvProcessor;
        this.datasourcesManager = datasourcesManager;
        this.defaultDataSourceName = defaultDataSourceName;
        this.strictMode = Boolean.parseBoolean(Configuration.get("DIRIGIBLE_CSV_STRICT_MODE", "false"));
    }

    public void process(CsvFile csvFile, byte[] content, String dataSourceName) throws Exception {
        process(csvFile, content, dataSourceName, NO_PROGRESS);
    }

    /**
     * Processes a CSV file and reports, after every batch and once at the end, how many of its records
     * it has gone through - written or found already present (#9275).
     *
     * @param csvFile the csv file
     * @param content the content
     * @param dataSourceName the data source name, null for the default one
     * @param progress told the records gone through so far
     * @throws Exception the exception
     */
    public void process(CsvFile csvFile, byte[] content, String dataSourceName, LongConsumer progress) throws Exception {
        try (InputStream inStream = new ByteArrayInputStream(content)) {
            this.process(csvFile, inStream, dataSourceName, progress);
        }
    }

    /**
     * Counts the records of a CSV file, read the way an import reads them: the header line, when the
     * file has one, is not a record.
     *
     * @param csvFile the csv file
     * @param content the content
     * @return the number of records
     * @throws Exception when the content cannot be parsed
     */
    public long countRecords(CsvFile csvFile, byte[] content) throws Exception {
        try (InputStream inStream = new ByteArrayInputStream(content); CSVParser csvParser = getCsvParser(csvFile, inStream)) {
            return csvParser.stream()
                            .count();
        }
    }

    /**
     * Process.
     *
     * @param csvFile the csv file
     * @param content the content
     * @param dataSourceName the dataSourceName, if a null is passed, the default DataSource will be
     *        used
     * @throws Exception the exception
     */
    public void process(CsvFile csvFile, InputStream content, String dataSourceName) throws Exception {
        process(csvFile, content, dataSourceName, NO_PROGRESS);
    }

    private void process(CsvFile csvFile, InputStream content, String dataSourceName, LongConsumer progress) throws Exception {
        boolean defaultDataSource = isDefaultDataSource(dataSourceName);
        DirigibleDataSource dataSource =
                defaultDataSource ? datasourcesManager.getDefaultDataSource() : datasourcesManager.getDataSource(dataSourceName);
        try (Connection connection = dataSource.getConnection()) {

            String targetSchema = selectTargetSchema(csvFile, dataSource, dataSourceName, connection);
            String tableName = csvFile.getTable();
            CSVParser csvParser = getCsvParser(csvFile, content);
            TableMetadata tableMetadata = CsvimUtils.getTableMetadata(tableName, targetSchema, connection);
            if (tableMetadata == null) {
                String errorMessage = "Table metadata was not found for table [" + tableName + "] in schema [" + targetSchema + "]";
                throw new CsvimProcessingException((errorMessage));
            }

            String pkName = getPkName(tableMetadata, csvParser.getHeaderNames());
            List<String> keyColumns = keyColumnsOf(csvFile, tableMetadata, csvParser.getHeaderNames());

            List<CSVRecord> recordsToInsert = new ArrayList<>();
            List<CSVRecord> recordsToUpdate = new ArrayList<>();

            String pkNameForCSVRecord = getPkNameForCSVRecord(connection, tableName, targetSchema, csvParser.getHeaderNames());

            List<ColumnMetadata> tableColumns = tableMetadata.getColumns();
            boolean skipComparing = isEmptyTable(targetSchema, tableName, connection);

            int countAll = 0;
            int countBatch = 0;
            int imported = 0;
            int batchSize = getCsvDataBatchSize();
            for (CSVRecord csvRecord : csvParser) {
                countAll++;
                countBatch++;
                if (csvRecord.size() != tableColumns.size()) {
                    if (isStrictMode()) {
                        CsvimUtils.logProcessorErrors(String.format(PROBLEM_MESSAGE_DIFFERENT_COLUMNS_SIZE, csvFile.getFile()),
                                ERROR_TYPE_PROCESSOR, csvFile.getFile(), CsvFile.ARTEFACT_TYPE, MODULE);
                        throw new Exception(String.format(ERROR_MESSAGE_DIFFERENT_COLUMNS_SIZE, csvFile.getFile()));
                    }
                }
                if (skipComparing) {
                    recordsToInsert.add(csvRecord);
                } else if (!keyColumns.isEmpty()) {
                    if (recordExists(targetSchema, tableMetadata, keyColumns, csvRecord, csvParser.getHeaderNames(), csvFile, connection)) {
                        recordsToUpdate.add(csvRecord);
                    } else {
                        recordsToInsert.add(csvRecord);
                    }
                } else {
                    String pkValueForCSVRecord = getPkValueForCSVRecord(csvRecord, tableMetadata, csvParser.getHeaderNames());

                    if (pkValueForCSVRecord == null) {
                        recordsToInsert.add(csvRecord);
                    } else {
                        if (!recordExists(targetSchema, tableName, pkNameForCSVRecord, pkValueForCSVRecord, connection)) {
                            recordsToInsert.add(csvRecord);
                        } else {
                            recordsToUpdate.add(csvRecord);
                        }
                    }
                }
                if (countBatch >= batchSize) {
                    countBatch = 0;
                    imported = writeBatch(dataSource, connection, targetSchema, tableMetadata, recordsToInsert, recordsToUpdate,
                            csvParser.getHeaderNames(), pkName, keyColumns, csvFile, imported);
                    recordsToInsert.clear();
                    recordsToUpdate.clear();
                    progress.accept(countAll);
                }
            }

            writeBatch(dataSource, connection, targetSchema, tableMetadata, recordsToInsert, recordsToUpdate, csvParser.getHeaderNames(),
                    pkName, keyColumns, csvFile, imported);
            progress.accept(countAll);
            updateSequence(csvFile, connection, countAll);
            if (countAll > 0) {
                // CSV inserts always carry an explicit PK value; the DB's IDENTITY counter is therefore
                // not advanced by the load. Bump it to MAX(col)+1 so a subsequent INSERT … DEFAULT
                // (e.g. from a Hibernate @GeneratedValue(IDENTITY) entity) doesn't collide on the seeded
                // rows.
                restartIdentityColumns(dataSource, connection, targetSchema, tableName);
            }
        }
    }

    public void updateSequence(CsvFile csvFile, Connection connection, int countAll) throws SQLException {
        if (countAll > 0 && csvFile.getSequence() != null) {
            int sequenceStart = countAll + 1;

            PreparedStatement preparedStatement = null;
            try {
                String createSequenceSql = SqlFactory.getNative(connection)
                                                     .create()
                                                     .sequence(csvFile.getSequence())
                                                     .start(sequenceStart)
                                                     .increment(50)
                                                     .build();
                preparedStatement = connection.prepareStatement(createSequenceSql);
                preparedStatement.executeUpdate();
            } catch (SQLException e) {
                if (preparedStatement != null) {
                    preparedStatement.close();
                }
                try {
                    String alterSequenceSql = SqlFactory.getNative(connection)
                                                        .alter()
                                                        .sequence(csvFile.getSequence())
                                                        .restartWith(sequenceStart)
                                                        .increment(50)
                                                        .build();
                    preparedStatement = connection.prepareStatement(alterSequenceSql);
                    preparedStatement.executeUpdate();
                } catch (SQLException e1) {
                    logger.error("Failed to restart database sequence [" + csvFile.getSequence() + "]", e1);
                } finally {
                    if (preparedStatement != null) {
                        preparedStatement.close();
                    }
                }
            } finally {
                if (preparedStatement != null) {
                    preparedStatement.close();
                }
            }
        }
    }

    /**
     * Walks JDBC metadata for the freshly-loaded table, finds every {@code IS_AUTOINCREMENT == YES}
     * column, and advances its internal counter to {@code MAX(col) + 1} - or to the identity's floor,
     * its start value, when that is higher (#9275), so a create never lands in a seeded key range - and
     * never moves it below where it stands (#9598), so a deleted record's id is not handed out again.
     * Most engines (H2, PostgreSQL, MSSQL, MySQL) do not auto-advance an identity counter when the
     * INSERT supplies an explicit value, which leaves the next "generate-me-one" INSERT colliding with
     * the seeded rows on PK = 1.
     *
     * <p>
     * Failures here are logged and swallowed — the CSV data is already persisted, and not every dialect
     * supports identity restart in a portable way. Production traffic will surface the same collision
     * the user already saw if the restart fails, but at least the seeded rows survive.
     *
     * @param dataSource the data source the table is in
     * @param connection a connection to it
     * @param schema the table's schema
     * @param tableName the table that was loaded
     */
    public void restartIdentityColumns(DirigibleDataSource dataSource, Connection connection, String schema, String tableName) {
        try (ResultSet cols = connection.getMetaData()
                                        .getColumns(connection.getCatalog(), schema, tableName, "%")) {
            while (cols.next()) {
                if (!"YES".equalsIgnoreCase(cols.getString("IS_AUTOINCREMENT"))) {
                    continue;
                }
                String column = cols.getString("COLUMN_NAME");
                try {
                    // never below the identity's floor (#9275): seeded keys stay in their own range - and
                    // never below where the counter stands (#9598): a counter moved back hands a deleted
                    // record's id out again, and whatever still names that id - its history, its events,
                    // its translations - names the new record
                    Long floor = IdentityFloors.liveStart(connection, schema, tableName, column);
                    Long counter = IdentityFloors.liveNext(connection, schema, tableName, column);
                    long next = Math.max(computeNextValue(connection, schema, tableName, column),
                            Math.max(floor != null ? floor : 1L, counter != null ? counter : 1L));
                    executeIdentityRestart(dataSource, connection, schema, tableName, column, next);
                    logger.info("Advanced IDENTITY counter on [{}.{}.{}] to [{}]", sanitize(schema), sanitize(tableName), sanitize(column),
                            next);
                } catch (SQLException restartError) {
                    logger.warn("Failed to advance IDENTITY counter on [{}.{}.{}]", sanitize(schema), sanitize(tableName), sanitize(column),
                            restartError);
                }
            }
        } catch (SQLException metadataError) {
            logger.warn("Failed to look up IDENTITY columns on [{}.{}]", sanitize(schema), sanitize(tableName), metadataError);
        }
    }

    /**
     * Computes the next value to seed an identity counter with: {@code MAX(col) + 1}. Every identifier
     * is quoted with the delimiter the driver reports, so a name that is not a bare unquoted identifier
     * — a tenant schema is a random UUID — reaches the query correctly instead of being refused.
     */
    private long computeNextValue(Connection connection, String schema, String table, String column) throws SQLException {
        String sql = "SELECT MAX(" + quote(connection, column) + ") FROM " + qualified(connection, schema, table);
        try (PreparedStatement ps = connection.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                long current = rs.getLong(1);
                return rs.wasNull() ? 1L : current + 1L;
            }
        }
        return 1L;
    }

    /**
     * Emits dialect-specific DDL to advance an identity counter past {@code next}. A dialect with no
     * supported restart form is the only remaining skip, and says so — better than throwing and
     * aborting the whole CSVIM cycle.
     */
    private void executeIdentityRestart(DirigibleDataSource dataSource, Connection connection, String schema, String table, String column,
            long next) throws SQLException {
        String sql = identityRestartSql(dataSource.getDatabaseSystem(), identifierQuote(connection), schema, table, column, next);
        if (sql == null) {
            logger.warn(
                    "IDENTITY restart not implemented for dialect [{}] — skipping [{}.{}.{}]. The counter stays where the seed import left it",
                    dataSource.getDatabaseSystem(), sanitize(schema), sanitize(table), sanitize(column));
            return;
        }
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.execute();
        }
    }

    /**
     * Builds the statement that advances an identity counter so the next generated value is
     * {@code next}, or {@code null} when the dialect has no supported form. Every identifier is quoted
     * the way its dialect spells quoting, which is what lets a name the platform generates itself — a
     * tenant schema is its tenant's id uppercased, hence a UUID — reach the statement at all.
     */
    static String identityRestartSql(DatabaseSystem databaseSystem, String identifierQuote, String schema, String table, String column,
            long next) {
        if (databaseSystem.isH2()) {
            return "ALTER TABLE " + qualified(schema, table, identifierQuote, identifierQuote) + " ALTER COLUMN "
                    + quote(column, identifierQuote, identifierQuote) + " RESTART WITH " + next;
        }
        if (databaseSystem.isPostgreSQL()) {
            // pg_get_serial_sequence case-folds its first argument unless inner double-quotes preserve
            // the original casing. We must pass "<schema>"."<table>" (with the quotes inside the SQL
            // string literal) or PG will look up a lower-cased table that doesn't exist. Its second
            // argument is read as an already-unquoted column name, so it keeps its case as written.
            // setval(seq, n, false) -> next nextval() returns exactly n.
            return "SELECT setval(pg_get_serial_sequence(" + literal(qualified(schema, table, "\"", "\"")) + ", " + literal(column) + "), "
                    + next + ", false)";
        }
        if (databaseSystem.isMSSQL()) {
            // RESEED stores the *current* identity, so the next assigned id is current + increment.
            return "DBCC CHECKIDENT(" + literal(qualified(schema, table, "[", "]")) + ", RESEED, " + (next - 1) + ")";
        }
        if (databaseSystem.isMySQL() || databaseSystem.isMariaDB()) {
            return "ALTER TABLE " + qualified(schema, table, "`", "`") + " AUTO_INCREMENT = " + next;
        }
        return null;
    }

    /**
     * MSSQL refuses to insert an explicit value into an IDENTITY column unless
     * {@code SET IDENTITY_INSERT [table] ON} is in effect. We only need to toggle the flag when the
     * target table has an IDENTITY column AND the CSV headers actually supply a value for it.
     */
    private boolean csvSuppliesIdentityColumn(Connection connection, String schema, String tableName, List<String> headerNames) {
        try (ResultSet cols = connection.getMetaData()
                                        .getColumns(connection.getCatalog(), schema, tableName, "%")) {
            while (cols.next()) {
                if (!"YES".equalsIgnoreCase(cols.getString("IS_AUTOINCREMENT"))) {
                    continue;
                }
                String column = cols.getString("COLUMN_NAME");
                for (String header : headerNames) {
                    if (header != null && header.equalsIgnoreCase(column)) {
                        return true;
                    }
                }
            }
        } catch (SQLException probeError) {
            logger.warn("Could not probe IDENTITY columns on [{}.{}] for IDENTITY_INSERT toggle", sanitize(schema), sanitize(tableName),
                    probeError);
        }
        return false;
    }

    /**
     * Toggle MSSQL {@code SET IDENTITY_INSERT [table] ON|OFF} around an explicit-id batch insert.
     */
    private void setMssqlIdentityInsert(Connection connection, String schema, String tableName, boolean on) {
        String sql = identityInsertSql(schema, tableName, on);
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.execute();
        } catch (SQLException e) {
            logger.warn("Failed to {} IDENTITY_INSERT on [{}.{}]", on ? "enable" : "disable", sanitize(schema), sanitize(tableName), e);
        }
    }

    /**
     * Builds the MSSQL {@code SET IDENTITY_INSERT} toggle. Bracket-quoted, so a tenant schema is
     * addressable here too — without the toggle MSSQL rejects the explicit ids the seed import carries
     * and the import itself fails, not merely the counter behind it.
     */
    static String identityInsertSql(String schema, String tableName, boolean on) {
        return "SET IDENTITY_INSERT " + qualified(schema, tableName, "[", "]") + " " + (on ? "ON" : "OFF");
    }

    /**
     * Quotes a SQL identifier between the given delimiters, doubling any embedded closing delimiter —
     * the escape each of these dialects defines. Quoting rather than allow-listing is what keeps a name
     * the platform generates itself usable: a tenant's schema is its id uppercased, and that id is a
     * random UUID, so it carries hyphens and two times out of three a leading digit.
     */
    private static String quote(String identifier, String open, String close) {
        return open + identifier.replace(close, close + close) + close;
    }

    /**
     * Quotes a SQL identifier with the delimiter the driver reports, falling back to the SQL-standard
     * double quote for a driver that reports none.
     */
    private static String quote(Connection connection, String identifier) throws SQLException {
        String delimiter = identifierQuote(connection);
        return quote(identifier, delimiter, delimiter);
    }

    /**
     * The identifier quote string of the connection's driver, defaulting to the SQL-standard double
     * quote — JDBC reports a blank one when the driver does not support quoting.
     */
    private static String identifierQuote(Connection connection) throws SQLException {
        String quoteString = connection.getMetaData()
                                       .getIdentifierQuoteString();
        return StringUtils.isBlank(quoteString) ? "\"" : quoteString;
    }

    /**
     * A schema-qualified table reference, or the bare table when no schema is known — the connection's
     * own schema then resolves it, which is exactly what the caller left it null for.
     */
    private static String qualified(String schema, String table, String open, String close) {
        String quotedTable = quote(table, open, close);
        return StringUtils.isEmpty(schema) ? quotedTable : quote(schema, open, close) + "." + quotedTable;
    }

    /**
     * A schema-qualified table reference quoted with the delimiter the driver reports.
     */
    private static String qualified(Connection connection, String schema, String table) throws SQLException {
        String delimiter = identifierQuote(connection);
        return qualified(schema, table, delimiter, delimiter);
    }

    /**
     * Renders a value as a SQL string literal, doubling embedded single quotes. Needed where a dialect
     * takes an identifier as text rather than as an identifier — PostgreSQL's
     * {@code pg_get_serial_sequence} and MSSQL's {@code DBCC CHECKIDENT}.
     */
    private static String literal(String value) {
        return "'" + value.replace("'", "''") + "'";
    }

    /**
     * Strip line breaks and tabs so a (still user-influenced) value can be passed to {@code logger.*}
     * without splitting / spoofing the log structure. The line-break pass is {@code \R} rather than a
     * {@code [\r\n]} character class on purpose: it covers every Unicode line terminator (NEL, LS, PS)
     * instead of only the ASCII two, and it is the shape static analysis recognises as a CWE-117
     * sanitizer - a hand-rolled class reads as no sanitizer at all and leaves a log-injection finding
     * on every call site.
     */
    static String sanitize(String value) {
        return value == null ? null
                : value.replaceAll("\\R", "_")
                       .replace('\t', '_');
    }

    /**
     * Points the connection at the schema the file's table is in - the tenant's own for the default
     * schema of the default data source - and returns it.
     */
    private String selectTargetSchema(CsvFile csvFile, DirigibleDataSource dataSource, String dataSourceName, Connection connection)
            throws SQLException {
        boolean defaultDataSource = isDefaultDataSource(dataSourceName);
        String fileSchema = csvFile.getSchema();
        String targetSchema = fileSchema;
        if (defaultDataSource) {
            if (("PUBLIC".equals(fileSchema) && dataSource.isOfType(DatabaseSystem.H2))//
                    || ("public".equals(fileSchema) && dataSource.isOfType(DatabaseSystem.POSTGRESQL))//
                    || ("dbo".equals(fileSchema) && dataSource.isOfType(DatabaseSystem.MSSQL))//
                    || (dataSourceName == null && "public".equalsIgnoreCase(fileSchema))) {
                // 1. needed for the multitenancy logic - change the schema to the default db schema for this tenant
                // 2. when datasource is not specified but the import is for default schema - import into defaultdb
                // schema
                logger.debug("Changing target schema from [{}] to default data source schema [{}]", targetSchema, connection.getSchema());
                targetSchema = connection.getSchema();
            }
        }

        if (null != targetSchema) {
            logger.debug("Updating connection schema to [{}]", targetSchema);
            connection.setSchema(targetSchema);
        }
        return targetSchema;
    }

    /**
     * Whether every table the files import into holds no rows (#9323).
     *
     * @param csvFiles the files
     * @param dataSourceName the csvim's data source, or null for the default one
     * @return true when none of the tables holds a row
     * @throws Exception when a table cannot be looked into
     */
    public boolean allTablesEmpty(List<CsvFile> csvFiles, String dataSourceName) throws Exception {
        DirigibleDataSource dataSource = dataSourceOf(dataSourceName);
        for (CsvFile csvFile : csvFiles) {
            if (!isEmptyIn(csvFile, csvFile.getTable(), dataSource, dataSourceName)) {
                return false;
            }
        }
        return true;
    }

    /**
     * The tables a csvim lists in {@code alsoEmpty} that hold rows (#9480). A listed table is looked up
     * in the schema of the first file; one that does not exist fails the check with its name, as a
     * missing table of the files does, rather than passing as empty.
     *
     * @param csvFiles the csvim's files
     * @param alsoEmpty the listed tables, or null for none
     * @param dataSourceName the csvim's data source, or null for the default one
     * @return the listed tables that hold at least one row, in the order they are listed
     * @throws Exception when a table cannot be looked into
     */
    public List<String> listedTablesWithRows(List<CsvFile> csvFiles, String[] alsoEmpty, String dataSourceName) throws Exception {
        List<String> withRows = new ArrayList<>();
        if (alsoEmpty == null || csvFiles.isEmpty()) {
            return withRows;
        }
        DirigibleDataSource dataSource = dataSourceOf(dataSourceName);
        for (String table : alsoEmpty) {
            try {
                if (!isEmptyIn(csvFiles.get(0), table, dataSource, dataSourceName)) {
                    withRows.add(table);
                }
            } catch (SQLException e) {
                CsvimProcessingException failure = new CsvimProcessingException(
                        "The table [" + table + "] listed in alsoEmpty cannot be looked into: " + e.getMessage());
                failure.initCause(e);
                throw failure;
            }
        }
        return withRows;
    }

    /**
     * Whether two csvim files name the same data source, the default one being named or left out.
     *
     * @param dataSourceName a csvim's data source, or null for the default one
     * @param otherDataSourceName another csvim's data source, or null for the default one
     * @return true when both import into the same data source
     */
    public boolean isSameDataSource(String dataSourceName, String otherDataSourceName) {
        if (isDefaultDataSource(dataSourceName)) {
            return isDefaultDataSource(otherDataSourceName);
        }
        return dataSourceName.equalsIgnoreCase(otherDataSourceName);
    }

    private DirigibleDataSource dataSourceOf(String dataSourceName) {
        return isDefaultDataSource(dataSourceName) ? datasourcesManager.getDefaultDataSource()
                : datasourcesManager.getDataSource(dataSourceName);
    }

    private boolean isEmptyIn(CsvFile schemaOf, String table, DirigibleDataSource dataSource, String dataSourceName) throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            String schema = selectTargetSchema(schemaOf, dataSource, dataSourceName, connection);
            return isEmptyTable(schema, table, connection);
        }
    }

    private boolean isDefaultDataSource(String dataSourceName) {
        return null == dataSourceName || dataSourceName.equalsIgnoreCase(defaultDataSourceName);
    }

    /**
     * Checks if is strict mode.
     *
     * @return true, if is strict mode
     */
    public boolean isStrictMode() {
        return strictMode;
    }

    /**
     * Sets the strict mode.
     *
     * @param strictMode the new strict mode
     */
    public void setStrictMode(boolean strictMode) {
        this.strictMode = strictMode;
    }

    /**
     * Gets the csv parser.
     *
     * @param csvFile the csv file
     * @param contentAsInputStream the content as input stream
     * @return the csv parser
     * @throws Exception the exception
     */
    private CSVParser getCsvParser(CsvFile csvFile, InputStream contentAsInputStream) throws Exception {
        try {
            CSVFormat csvFormat = createCSVFormat(csvFile);
            return CSVParser.parse(contentAsInputStream, StandardCharsets.UTF_8, csvFormat);
        } catch (Exception ex) {
            String errorMessage = String.format("Error occurred while trying to parse data from CSV file [%s].", csvFile.getFile());
            CsvimUtils.logProcessorErrors(errorMessage, ERROR_TYPE_PROCESSOR, csvFile.getFile(), CsvFile.ARTEFACT_TYPE, MODULE);
            logger.error(errorMessage, ex);
            throw ex;
        }
    }

    /**
     * Creates the CSV format.
     *
     * @param csvFile the csv file
     * @return the CSV format
     * @throws Exception the exception
     */
    private CSVFormat createCSVFormat(CsvFile csvFile) throws Exception {
        if (csvFile.getDelimField() != null && (!csvFile.getDelimField()
                                                        .equals(",")
                && !csvFile.getDelimField()
                           .equals(";")
                && !csvFile.getDelimField()
                           .equals("\t"))) {
            String errorMessage = "Only ';', ',' or tab characters are supported as delimiters for CSV files.";
            CsvimUtils.logProcessorErrors(errorMessage, ERROR_TYPE_PROCESSOR, csvFile.getFile(), CsvFile.ARTEFACT_TYPE, MODULE);
            throw new Exception(errorMessage);
        }
        if (csvFile.getDelimEnclosing() != null && csvFile.getDelimEnclosing()
                                                          .length() > 1) {
            String errorMessage = "Delim enclosing should only contain one character.";
            CsvimUtils.logProcessorErrors(errorMessage, ERROR_TYPE_PROCESSOR, csvFile.getFile(), CsvFile.ARTEFACT_TYPE, MODULE);
            throw new Exception(errorMessage);
        }

        char delimiter = Objects.isNull(csvFile.getDelimField()) ? ','
                : csvFile.getDelimField()
                         .charAt(0);
        char quote = Objects.isNull(csvFile.getDelimEnclosing()) ? '"'
                : csvFile.getDelimEnclosing()
                         .charAt(0);

        // import csv format must be aligned with the used export csv format
        CSVFormat csvFormat = CSVFormat.newFormat(delimiter)
                                       .withIgnoreEmptyLines()
                                       .withQuoteMode(QuoteMode.ALL_NON_NULL)
                                       .withQuote(quote);

        boolean useHeader = !Objects.isNull(csvFile.getHeader()) && csvFile.getHeader();
        if (useHeader) {
            csvFormat = csvFormat.withFirstRecordAsHeader();
        }
        boolean trim = !Objects.isNull(csvFile.getTrim()) && csvFile.getTrim();
        if (trim) {
            csvFormat = csvFormat.withTrim(trim);
        }

        return csvFormat;
    }

    /**
     * Gets the pk name for CSV record.
     *
     * @param connection the connection
     * @param tableName the table name
     * @param schema the schema
     * @param headerNames the header names
     * @return the pk name for CSV record
     */
    private String getPkNameForCSVRecord(Connection connection, String tableName, String schema, List<String> headerNames) {
        TableMetadata tableModel = CsvimUtils.getTableMetadata(tableName, schema, connection);
        if (tableModel != null) {
            List<ColumnMetadata> columnModels = tableModel.getColumns();
            if (headerNames.size() > 0) {
                ColumnMetadata found = columnModels.stream()
                                                   .filter(ColumnMetadata::isKey)
                                                   .findFirst()
                                                   .orElse(null);
                return found != null ? found.getName() : null;
            }

            for (ColumnMetadata columnModel : columnModels) {
                if (columnModel.isKey()) {
                    return columnModel.getName();
                }
            }
        }

        return null;
    }

    /**
     * Gets the csv data batch size.
     *
     * @return the csv data batch size
     */
    private int getCsvDataBatchSize() {
        return DirigibleConfig.CSV_DATA_BATCH_SIZE.getIntValue();
    }

    /**
     * Writes one batch of a CSV file's records - its inserts, then, for an upsert, its updates - and
     * counts what the import has written so far.
     *
     * @return the records written, the batch's included
     * @throws CsvRecordsRefusedException when the database refused a record of the batch: the import
     *         stops there, with the batches before it written (#9098)
     */
    private int writeBatch(DirigibleDataSource dataSource, Connection connection, String schema, TableMetadata tableModel,
            List<CSVRecord> recordsToInsert, List<CSVRecord> recordsToUpdate, List<String> headerNames, String pkName,
            List<String> keyColumns, CsvFile csvFile, int imported) throws CsvRecordsRefusedException {
        int written = imported;
        try {
            if (!recordsToInsert.isEmpty()) {
                insertCsvRecords(dataSource, connection, schema, tableModel, recordsToInsert, headerNames, csvFile);
                written += recordsToInsert.size();
            }
            if (Boolean.TRUE.equals(csvFile.getUpsert()) && !recordsToUpdate.isEmpty()) {
                updateCsvRecords(connection, schema, tableModel, recordsToUpdate, headerNames, pkName, keyColumns, csvFile);
                written += recordsToUpdate.size();
            }
            return written;
        } catch (SQLException e) {
            throw new CsvRecordsRefusedException(tableModel.getName(), csvFile.getFile(), written, e);
        }
    }

    /**
     * Insert csv records, in a transaction of their own: a refused record leaves none of the batch
     * behind. The transaction holds the inserts only - the existence probes before them may fail on
     * purpose (a text key compared to a number column), which on PostgreSQL would abort it.
     *
     * @param connection the connection
     * @param schema the schema
     * @param tableModel the table model
     * @param recordsToProcess the records to process
     * @param headerNames the header names
     * @param csvFile the csv file
     * @throws SQLException when the database refused a record of the batch
     */
    private void insertCsvRecords(DirigibleDataSource dataSource, Connection connection, String schema, TableMetadata tableModel,
            List<CSVRecord> recordsToProcess, List<String> headerNames, CsvFile csvFile) throws SQLException {
        List<CsvRecord> csvRecords = recordsToProcess.stream()
                                                     .map(e -> new CsvRecord(e, tableModel, headerNames,
                                                             csvFile.getDistinguishEmptyFromNull(), csvFile.getParsedLocale()))
                                                     .collect(Collectors.toList());

        // MSSQL refuses INSERTs that supply a value for an IDENTITY column unless
        // SET IDENTITY_INSERT <table> ON is in effect. Every other CSVIM-supported engine
        // happily accepts the explicit value and just leaves its own counter behind.
        boolean toggleMssqlIdentityInsert = dataSource.isOfType(DatabaseSystem.MSSQL)
                && csvSuppliesIdentityColumn(connection, schema, tableModel.getName(), headerNames);
        if (toggleMssqlIdentityInsert) {
            setMssqlIdentityInsert(connection, schema, tableModel.getName(), true);
        }
        try {
            inTransaction(connection, () -> csvProcessor.insert(connection, schema, tableModel, csvRecords, headerNames, csvFile));
        } finally {
            if (toggleMssqlIdentityInsert) {
                setMssqlIdentityInsert(connection, schema, tableModel.getName(), false);
            }
        }
    }

    /**
     * Update csv records, in a transaction of their own, like {@link #insertCsvRecords}.
     *
     * @param connection the connection
     * @param schema the schema
     * @param tableModel the table model
     * @param recordsToProcess the records to process
     * @param headerNames the header names
     * @param pkName the pk name
     * @param csvFile the csv file
     * @throws SQLException when the database refused a record of the batch
     */
    private void updateCsvRecords(Connection connection, String schema, TableMetadata tableModel, List<CSVRecord> recordsToProcess,
            List<String> headerNames, String pkName, List<String> keyColumns, CsvFile csvFile) throws SQLException {
        List<CsvRecord> csvRecords = recordsToProcess.stream()
                                                     .map(e -> new CsvRecord(e, tableModel, headerNames,
                                                             csvFile.getDistinguishEmptyFromNull(), csvFile.getParsedLocale()))
                                                     .collect(Collectors.toList());
        inTransaction(connection, () -> {
            if (keyColumns.isEmpty()) {
                csvProcessor.update(connection, schema, tableModel, csvRecords, headerNames, pkName, csvFile);
            } else {
                csvProcessor.update(connection, schema, tableModel, csvRecords, headerNames, keyColumns, csvFile);
            }
        });
    }

    /** A batch write that may be refused. */
    @FunctionalInterface
    private interface BatchWrite {

        void run() throws SQLException;
    }

    /**
     * Runs a batch write as one transaction, and leaves the connection's auto-commit as it found it.
     */
    private static void inTransaction(Connection connection, BatchWrite write) throws SQLException {
        boolean autoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            write.run();
            connection.commit();
        } catch (SQLException | RuntimeException e) {
            connection.rollback();
            throw e;
        } finally {
            connection.setAutoCommit(autoCommit);
        }
    }

    /**
     * Gets the pk value for CSV record.
     *
     * @param csvRecord the csv record
     * @param tableModel the table model
     * @param headerNames the header names
     * @return the pk value for CSV record
     */
    private String getPkValueForCSVRecord(CSVRecord csvRecord, TableMetadata tableModel, List<String> headerNames) {
        if (tableModel != null) {
            List<ColumnMetadata> columnModels = tableModel.getColumns();
            if (headerNames.size() > 0) {
                ColumnMetadata found = columnModels.stream()
                                                   .filter(ColumnMetadata::isKey)
                                                   .findFirst()
                                                   .orElse(null);
                String pkColumnName = found != null ? found.getName() : null;
                if (pkColumnName != null) {
                    int csvRecordPkValueIndex = headerNames.indexOf(pkColumnName);
                    return csvRecordPkValueIndex >= 0 ? csvRecord.get(csvRecordPkValueIndex) : null;
                }
                return null;
            }

            for (int i = 0; i < csvRecord.size(); i++) {
                boolean isColumnPk = columnModels.get(i)
                                                 .isKey();
                if (isColumnPk && !StringUtils.isEmpty(csvRecord.get(i))) {
                    return csvRecord.get(i);
                }
            }
        }

        return null;
    }

    /**
     * Gets the pk value for CSV record.
     *
     * @param tableModel the table model
     * @param headerNames the header names
     * @return the pk name or null
     */
    private String getPkName(TableMetadata tableModel, List<String> headerNames) {
        if (tableModel != null) {
            List<ColumnMetadata> columnModels = tableModel.getColumns();
            if (headerNames.size() > 0) {
                ColumnMetadata found = columnModels.stream()
                                                   .filter(ColumnMetadata::isKey)
                                                   .findFirst()
                                                   .orElse(null);
                return found != null ? found.getName() : null;
            }
        }
        return null;
    }

    /**
     * The columns the file's rows are matched by (#9595), or an empty list when they are matched by the
     * primary key. Each must be named by the header and be a column of the table: a key the rows do not
     * carry would match every row, or none. The names returned are the table's own, never the file's
     * text, since they are written into the statements' {@code WHERE}.
     */
    private static List<String> keyColumnsOf(CsvFile csvFile, TableMetadata tableMetadata, List<String> headerNames) {
        String[] declared = csvFile.getKeyColumns();
        if (declared == null || declared.length == 0) {
            return List.of();
        }
        List<String> keyColumns = new ArrayList<>(declared.length);
        for (String keyColumn : declared) {
            if (!headerNames.contains(keyColumn)) {
                throw new CsvimProcessingException("The key column [" + keyColumn + "] of CSV file [" + csvFile.getFile()
                        + "] is not named by its header " + headerNames + " - keyColumns needs a header carrying every key column");
            }
            ColumnMetadata column = tableMetadata.getColumns()
                                                 .stream()
                                                 .filter(candidate -> candidate.getName()
                                                                               .equals(keyColumn))
                                                 .findFirst()
                                                 .orElseThrow(() -> new CsvimProcessingException(
                                                         "The key column [" + keyColumn + "] of CSV file [" + csvFile.getFile()
                                                                 + "] is not a column of table [" + tableMetadata.getName() + "]"));
            keyColumns.add(column.getName());
        }
        return List.copyOf(keyColumns);
    }

    /**
     * Whether a row holding the record's values in every key column exists. Each value is bound as its
     * column's type, so a numeric key and a text key compare as the database compares them.
     */
    private boolean recordExists(String schema, TableMetadata tableMetadata, List<String> keyColumns, CSVRecord csvRecord,
            List<String> headerNames, CsvFile csvFile, Connection connection) throws SQLException {
        SelectBuilder selectBuilder = new SelectBuilder(SqlFactory.deriveDialect(connection));
        String sql = selectBuilder.column("1")
                                  .from(tableMetadata.getName())
                                  .schema(schema)
                                  .where(keyColumns.stream()
                                                   .map(keyColumn -> keyColumn + " = ?")
                                                   .collect(Collectors.joining(" AND ")))
                                  .build();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < keyColumns.size(); i++) {
                String keyColumn = keyColumns.get(i);
                ColumnMetadata column = tableMetadata.getColumns()
                                                     .stream()
                                                     .filter(candidate -> candidate.getName()
                                                                                   .equals(keyColumn))
                                                     .findFirst()
                                                     .orElseThrow();
                int index = headerNames.indexOf(keyColumn);
                csvProcessor.setValue(statement, i + 1, column.getType(), csvRecord.isSet(index) ? csvRecord.get(index) : null,
                        csvFile.getParsedLocale());
            }
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next();
            }
        }
    }

    /**
     * Record exists.
     *
     * @param schema the schema name
     * @param tableName the table name
     * @param pkNameForCSVRecord the pk name for CSV record
     * @param pkValueForCSVRecord the pk value for CSV record
     * @param connection the connection
     * @return true, if successful
     * @throws SQLException the SQL exception
     */
    private boolean recordExists(String schema, String tableName, String pkNameForCSVRecord, String pkValueForCSVRecord,
            Connection connection) throws SQLException {
        boolean exists = false;
        SelectBuilder selectBuilder = new SelectBuilder(SqlFactory.deriveDialect(connection));
        String sql = selectBuilder.distinct()
                                  .column("1")
                                  .from(tableName)
                                  .schema(schema)
                                  .where(pkNameForCSVRecord + " = ?")
                                  .build();
        try (PreparedStatement pstmt = connection.prepareCall(sql)) {
            ResultSet rs = queryByKey(pstmt, pkValueForCSVRecord);
            if (rs.next()) {
                try {
                    exists = "1".equals(rs.getString(1));
                } catch (Throwable e) {
                    exists = 1 == rs.getInt(1);
                }
            }
        }
        return exists;
    }

    /**
     * Runs a lookup by key: bound as text, or - where the database refuses text for a numeric key
     * column, as PostgreSQL does - as a {@code long}, so a key beyond the {@code int} range is found as
     * well (#9303).
     *
     * @param statement the lookup, its key the first parameter
     * @param key the key, as the CSV holds it
     * @return the rows found
     * @throws SQLException the SQL exception
     */
    static ResultSet queryByKey(PreparedStatement statement, String key) throws SQLException {
        try {
            statement.setString(1, key);
            return statement.executeQuery();
        } catch (SQLException ex) {
            logger.debug("Lookup by the text key [{}] refused, retrying it as a number", key, ex);
            statement.setLong(1, Long.parseLong(key));
            return statement.executeQuery();
        }
    }

    /**
     * Checks if is empty table.
     *
     * @param schema the schema name
     * @param tableName the table name
     * @param connection the connection
     * @return true, if is empty table
     * @throws SQLException the SQL exception
     */
    private boolean isEmptyTable(String schema, String tableName, Connection connection) throws SQLException {
        boolean isEmpty = false;
        SelectBuilder selectBuilder = new SelectBuilder(SqlFactory.deriveDialect(connection));
        String sql = selectBuilder.column("COUNT(*)")
                                  .from(tableName)
                                  .schema(schema)
                                  .build();
        try (PreparedStatement pstmt = connection.prepareCall(sql)) {
            ResultSet rs = pstmt.executeQuery();
            if (rs.next()) {
                isEmpty = rs.getInt(1) == 0;
            }
        }
        return isEmpty;
    }

    /**
     * Gets the csv resource.
     *
     * @param csvFile the csv file
     * @return the csv resource
     */
    public static IResource getCsvResource(CsvFile csvFile) {
        return getResource(convertToActualFileName(csvFile.getFile()));
    }

    /**
     * Convert to actual file name.
     *
     * @param fileNamePath the file name path
     * @return the string
     */
    private static String convertToActualFileName(String fileNamePath) {
        return IRepositoryStructure.PATH_REGISTRY_PUBLIC + IRepository.SEPARATOR + fileNamePath;
    }

    /**
     * Gets the csv content.
     *
     * @param resource the resource
     * @return the csv content
     * @throws RepositoryReadException the repository read exception
     * @throws IOException Signals that an I/O exception has occurred.
     */
    public byte[] getCsvContent(IResource resource) throws RepositoryReadException, IOException {
        return resource.getContent();
    }

    /**
     * The bytes of the CSV a file definition refers to.
     *
     * @param csvFile the csv file
     * @return the content, or null when the registry holds no such CSV
     * @throws IOException when the CSV cannot be read
     */
    public byte[] contentOf(CsvFile csvFile) throws IOException {
        IResource resource = getCsvResource(csvFile);
        return resource.exists() ? getCsvContent(resource) : null;
    }

}
