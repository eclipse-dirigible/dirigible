/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.structures.synchronizer.table;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import org.eclipse.dirigible.components.data.structures.domain.TableConstraintCheck;
import org.eclipse.dirigible.components.data.structures.domain.TableConstraintUnique;
import java.util.HashSet;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.readiness.PlatformReadiness;

import org.eclipse.dirigible.components.data.structures.domain.Table;
import org.eclipse.dirigible.components.data.structures.domain.TableColumn;
import org.eclipse.dirigible.components.database.DatabaseNameNormalizer;
import org.eclipse.dirigible.components.database.DatabaseSystem;
import org.eclipse.dirigible.components.database.DirigibleConnection;
import org.eclipse.dirigible.database.sql.DataType;
import org.eclipse.dirigible.database.sql.DataTypeUtils;
import org.eclipse.dirigible.database.sql.ISqlDialect;
import org.eclipse.dirigible.database.sql.ISqlKeywords;
import org.eclipse.dirigible.database.sql.SqlException;
import org.eclipse.dirigible.database.sql.SqlFactory;
import org.eclipse.dirigible.database.sql.builders.table.AlterTableBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;

/**
 * The Table Alter Processor.
 */
public class TableAlterProcessor {

    /** The Constant logger. */
    private static final Logger logger = LoggerFactory.getLogger(TableAlterProcessor.class);

    /** The Constant INCOMPATIBLE_CHANGE_OF_TABLE. */
    private static final String INCOMPATIBLE_CHANGE_OF_TABLE = "Incompatible change of table [%s] by adding a column [%s] which is [%s]";

    /**
     * A declared type narrower than the live one (#9274): the column, the table, both types, the
     * artefact.
     */
    private static final String NARROWING_REFUSED = "Column [%s] of table [%s] is %s in the database and is declared %s by [%s] - a"
            + " narrower type is never applied, it could cut or refuse the values the column holds. Declare %3$s or wider again,"
            + " or change the column and its values with a migration";

    /**
     * A widening the database cannot apply in place: the column, the table, both types, the artefact.
     */
    private static final String WIDENING_UNSUPPORTED = "Column [%s] of table [%s] is %s in the database and is declared %s by [%s] -"
            + " this database cannot widen a column in place; widen it with a migration";

    /**
     * The tables, by {@link #tableIdentity}, whose declared unique keys, checks and plain indexes this
     * process saw holding - the ones {@link #retryConstraints} has nothing to attempt on (#8317, #8794,
     * #9488).
     */
    private static final Set<String> DECLARED_CONSTRAINTS_HOLD = ConcurrentHashMap.newKeySet();

    /**
     * The columns, by {@link #tableIdentity} and live column name, whose refused large-text widening
     * this process logged as a warning (#9981): the retry attempts it on each pass that runs it, and
     * says so again only at debug.
     */
    private static final Set<String> REPORTED_WIDENING_REFUSALS = ConcurrentHashMap.newKeySet();

    /** The views and rules of PostgreSQL reading a column: the schema, the table and the column. */
    private static final String COLUMN_READERS = "SELECT DISTINCT reader.relname FROM pg_catalog.pg_depend d" //
            + " JOIN pg_catalog.pg_rewrite rule ON rule.oid = d.objid" //
            + " JOIN pg_catalog.pg_class reader ON reader.oid = rule.ev_class" //
            + " JOIN pg_catalog.pg_class target ON target.oid = d.refobjid" //
            + " JOIN pg_catalog.pg_namespace n ON n.oid = target.relnamespace" //
            + " JOIN pg_catalog.pg_attribute a ON a.attrelid = target.oid AND a.attnum = d.refobjsubid" //
            + " WHERE d.classid = 'pg_catalog.pg_rewrite'::regclass AND d.refclassid = 'pg_catalog.pg_class'::regclass"
            + " AND reader.oid <> target.oid AND n.nspname = ? AND target.relname = ? AND a.attname = ?";

    /**
     * PostgreSQL's {@code duplicate_table}: a relation - table or index - of that name already exists.
     */
    private static final String DUPLICATE_RELATION_SQL_STATE = "42P07";
    // $NON-NLS-1$

    /**
     * Execute the corresponding statement.
     *
     * @param connection the connection
     * @param tableModel the table model
     * @throws SQLException when the database refuses a change, or naming every column whose declared
     *         type is narrower than the live one - those are refused after the table's other changes
     *         were applied (#9274)
     */
    public static void execute(Connection connection, Table tableModel) throws SQLException {
        execute(connection, tableModel, false);
    }

    /**
     * Execute the corresponding statement.
     *
     * @param connection the connection
     * @param tableModel the table model
     * @param widenLargeTexts whether a bounded {@code VARCHAR} the model declares a large text is
     *        widened to it (#9910) - the alter of a {@code .schema}, whose generated entities map such
     *        a property {@code @Lob} since #9886. A {@code .table} keeps the column as it is (#6346):
     *        its hand-written entity may map it as a bounded {@code String}, and would cut it back on
     *        every deploy
     * @throws SQLException when the database refuses a change, or naming every column whose declared
     *         type is narrower than the live one - those are refused after the table's other changes
     *         were applied (#9274)
     */
    public static void execute(Connection connection, Table tableModel, boolean widenLargeTexts) throws SQLException {
        String tableName = "\"" + tableModel.getName() + "\"";

        logger.info("Processing Alter Table: " + tableName);

        Map<String, String> columnDefinitions = new HashMap<>();
        // the live columns' names as the database spells them, and the ones it holds NOT NULL - both
        // keyed by the canonical (upper-case) name every comparison below uses
        Map<String, String> liveNames = new HashMap<>();
        Set<String> notNullColumns = new HashSet<>();
        // the live columns' length, or precision, and scale - what a widening is measured against
        Map<String, ColumnSize> liveSizes = new HashMap<>();
        liveColumns(connection, tableName).forEach((canonicalName, live) -> {
            columnDefinitions.put(canonicalName, live.type());
            liveNames.put(canonicalName, live.name());
            liveSizes.put(canonicalName, live.size());
            if (live.notNull()) {
                notNullColumns.add(canonicalName);
            }
        });

        renameColumns(connection, tableModel, columnDefinitions, liveNames, notNullColumns, liveSizes);

        List<String> modelColumnNames = new ArrayList<>();
        List<String> refusedTypeChanges = new ArrayList<>();
        boolean largeTextsWidened = true;

        // ADD iteration
        for (TableColumn columnModel : tableModel.getColumns()) {
            String name = DatabaseNameNormalizer.normalizeColumnName(columnModel.getName());

            DataType type = DataType.valueOfByName(columnModel.getType());
            String length = columnModel.getLength();
            boolean isNullable = columnModel.isNullable();
            boolean isPrimaryKey = columnModel.isPrimaryKey();
            boolean isUnique = columnModel.isUnique();
            String defaultValue = columnModel.getDefaultValue();
            String scale = columnModel.getScale();
            String args = "";
            if (type.equals(DataType.DECIMAL) && columnModel.getPrecision() != null && !"0".equals(columnModel.getPrecision())
                    && scale != null) {
                args = ISqlKeywords.OPEN + columnModel.getPrecision() + "," + scale + ISqlKeywords.CLOSE;
            } else if (length != null) {
                if (type.equals(DataType.VARCHAR) || type.equals(DataType.CHAR) || type.equals(DataType.NVARCHAR)
                        || type.equals(DataType.CHARACTER_VARYING) || type.equals(DataType.CHARACTER)) {
                    args = ISqlKeywords.OPEN + length + ISqlKeywords.CLOSE;
                }
                if (scale != null) {
                    if (type.equals(DataType.DECIMAL)) {
                        args = ISqlKeywords.OPEN + length + "," + scale + ISqlKeywords.CLOSE;
                    }
                }
            }
            String defaultClause = ColumnDefaultClause.of(type, defaultValue);
            args += defaultClause;

            modelColumnNames.add(name.toUpperCase());

            String nameOriginalCanonical = name.toUpperCase();
            if (!columnDefinitions.containsKey(nameOriginalCanonical)) {
                // a rename this database cannot do in place: the new column is added and the values are
                // copied over, while the old column stays (undeclared, so kept) - the NOT NULL the model
                // declares cannot be added to a column that starts out empty
                String copyFrom = renamedLiveColumn(columnModel, liveNames);
                if (copyFrom != null && !isNullable) {
                    logger.warn("Column [{}] of table [{}] is renamed from [{}] by adding it - it is created nullable,"
                            + " this database cannot rename a column in place", name, tableName, copyFrom);
                    isNullable = true;
                }
                // a NOT NULL column with a declared default is added as such, the existing rows taking
                // the default (#8339); without one, the rows already in the table would hold NULL in it,
                // which every database refuses - so it is added nullable, once, rather than failing the
                // table on every pass
                if (copyFrom == null && !isNullable && !isPrimaryKey && !declaresValue(defaultClause, defaultValue)
                        && holdsRows(connection, tableName)) {
                    logger.warn("Column [{}] of table [{}] is declared NOT NULL without a default and the table already holds rows"
                            + " - it is added nullable; fill it and declare a default to have it enforced", name, tableName);
                    isNullable = true;
                }

                AlterTableBuilder alterTableBuilder = SqlFactory.getNative(connection)
                                                                .alter()
                                                                .table(tableName);

                alterTableBuilder.add()
                                 .column("\"" + name + "\"", type, isPrimaryKey, isNullable, isUnique, args);

                if (isPrimaryKey) {
                    logger.error("Column Definitions: {}", columnDefinitions);
                    throw new SQLException(String.format(INCOMPATIBLE_CHANGE_OF_TABLE, tableName, name, "PRIMARY KEY"));
                }

                executeAlterBuilder(connection, alterTableBuilder);
                if (copyFrom != null) {
                    copyColumn(connection, tableName, copyFrom, name);
                }

            } else {
                String typeFromMetadata = columnDefinitions.get(nameOriginalCanonical);
                ColumnSize liveSize = liveSizes.get(nameOriginalCanonical);
                ColumnTypeChange typeChange = ColumnTypeChange.of(typeFromMetadata, liveSize.size(), liveSize.scale(), type, length,
                        columnModel.getPrecision(), scale);
                if (typeChange.kind() == ColumnTypeChange.Kind.LARGE_TEXT_WIDENING && widenLargeTexts) {
                    largeTextsWidened &= widenToLargeText(connection, tableModel, liveNames.get(nameOriginalCanonical), type, typeChange);
                    continue;
                }
                if (typeChange.kind() != ColumnTypeChange.Kind.NONE && typeChange.kind() != ColumnTypeChange.Kind.LARGE_TEXT_WIDENING) {
                    String refusal = changeColumnType(connection, tableModel, liveNames.get(nameOriginalCanonical), type, typeChange);
                    if (refusal != null) {
                        refusedTypeChanges.add(refusal);
                    }
                    continue;
                }
                String typeFromDefinition = type.toString();
                String unifiedTypeFromMetadata = DataTypeUtils.getUnifiedDatabaseType(typeFromMetadata);
                String unifiedTypeFromDefinition = DataTypeUtils.getUnifiedDatabaseType(typeFromDefinition);
                if (!unifiedTypeFromMetadata.equals(unifiedTypeFromDefinition)) {
                    if (!DataTypeUtils.isCharacterType(unifiedTypeFromMetadata)
                            || !DataTypeUtils.isCharacterType(unifiedTypeFromDefinition)) {
                        logger.error("Column Definitions: {}", columnDefinitions);
                        throw new SQLException(String.format(INCOMPATIBLE_CHANGE_OF_TABLE, tableName, name,
                                "of type " + typeFromMetadata + " to be changed to " + type));
                    }
                    // Both are character types, so the existing column can hold the same kind of value and
                    // is left as it is - the alternative, failing the whole table, drowns the real
                    // incompatible changes in noise on every re-publish over an existing database.
                    logger.warn(
                            "Column [{}] of table [{}] is [{}] in the database while it is defined as [{}]. The column is kept as it is.",
                            name, tableName, typeFromMetadata, typeFromDefinition);
                }
            }
        }

        reconcileUndeclaredColumns(connection, tableName, tableModel, modelColumnNames, liveNames, notNullColumns);
        IdentityFloors.widen(connection, tableModel.getName());
        IdentityFloors.reconcile(connection, tableName, tableModel);
        boolean declaredConstraintsHold = reconcileUniqueConstraints(connection, tableName, tableModel);
        declaredConstraintsHold &= reconcileCheckConstraints(connection, tableName, tableModel);
        // after the keys: a declared index a key's own index already leads is not created beside it
        declaredConstraintsHold &= TableIndexes.createMissing(connection, tableModel);
        // a refused large-text widening keeps the table off the list, so the retry attempts it (#9981)
        rememberWhetherDeclaredConstraintsHold(connection, tableName, declaredConstraintsHold && largeTextsWidened);
        if (!refusedTypeChanges.isEmpty()) {
            throw new SQLException(String.join("; ", refusedTypeChanges));
        }
    }

    /**
     * Widens a live column to the type the model declares, or refuses the change (#9274). A wider type
     * holds every value the column holds, so it is applied in place - the column keeps its values,
     * nullability, default and identity with its counter, the identity taking the bounds of the wider
     * type (#9312) - before the seed import and the migrations of the same publish run (their
     * synchronizers come after the tables'). A foreign key column in another table, or another project,
     * is widened by that table's own declaration, which names the wider type too. A narrower type is
     * never applied: it could cut or refuse values the column holds.
     *
     * @param connection the connection
     * @param tableModel the model
     * @param column the live column name
     * @param type the declared type
     * @param change how the declared type relates to the live one
     * @return the refusal, naming the table and the column, or {@code null} when the column was widened
     * @throws SQLException when the database refuses the widening
     */
    private static String changeColumnType(Connection connection, Table tableModel, String column, DataType type, ColumnTypeChange change)
            throws SQLException {
        String table = DatabaseNameNormalizer.normalizeTableName(tableModel.getName());
        if (change.kind() == ColumnTypeChange.Kind.NARROWING
                || (change.kind() == ColumnTypeChange.Kind.FRACTION_NARROWING && holdsFractions(connection, table, column, change))) {
            return String.format(NARROWING_REFUSED, column, table, change.live(), change.declared(), tableModel.getLocation());
        }
        ISqlDialect dialect = SqlFactory.deriveDialect(connection);
        String sql = dialect.alterColumnType(table, column, dialect.getDataTypeName(type) + change.arguments());
        if (sql == null) {
            return String.format(WIDENING_UNSUPPORTED, column, table, change.live(), change.declared(), tableModel.getLocation());
        }
        logger.info("Widening column [{}] of table [{}] from [{}] to [{}], declared by [{}]", column, table, change.live(),
                change.declared(), tableModel.getLocation());
        executeStatement(connection, sql);
        return null;
    }

    /**
     * Widens a bounded {@code VARCHAR} the model declares a large text (#9910) - a column an entity
     * mapping cut before #9886. Before, every character column was kept whatever its declared type, so
     * a database that cannot widen it, or refuses the statement, keeps it as it is and the table's
     * other changes stand. A column a view reads on PostgreSQL is not attempted at all: the database
     * refuses the type change with {@code 0A000}, after which the pool drops the connection the rest of
     * the pass runs on. A refused or skipped widening - a column in an index H2 cannot hold a large
     * text in, a view reading the column - is attempted again by
     * {@link #retryConstraints(Connection, Table, boolean)} (#9981); it is a warning the first time
     * this process meets it, and a debug line on every retry after.
     *
     * @param connection the connection
     * @param tableModel the model
     * @param column the live column name
     * @param type the declared type
     * @param change the widening
     * @return whether nothing is left that a later pass could widen: the column was widened, or this
     *         database cannot widen it in place
     * @throws SQLException when the connection cannot name its catalog
     */
    private static boolean widenToLargeText(Connection connection, Table tableModel, String column, DataType type, ColumnTypeChange change)
            throws SQLException {
        String table = DatabaseNameNormalizer.normalizeTableName(tableModel.getName());
        ISqlDialect dialect = SqlFactory.deriveDialect(connection);
        String sql = dialect.alterColumnType(table, column, dialect.getDataTypeName(type) + change.arguments());
        if (sql == null) {
            logger.warn(
                    "Column [{}] of table [{}] is [{}] in the database and is declared [{}] by [{}] - this database cannot widen"
                            + " it in place, so it is kept as it is; widen it with a migration",
                    column, table, change.live(), change.declared(), tableModel.getLocation());
            return true;
        }
        String refusal = tableIdentity(connection, "\"" + tableModel.getName() + "\"") + "." + column;
        boolean refusedBefore = REPORTED_WIDENING_REFUSALS.contains(refusal);
        Set<String> readers = viewsReading(connection, table, column);
        if (!readers.isEmpty()) {
            logger.atLevel(REPORTED_WIDENING_REFUSALS.add(refusal) ? Level.WARN : Level.DEBUG)
                  .log("Column [{}] of table [{}] is [{}] in the database and is declared [{}] by [{}] - it is read by the view(s)"
                          + " {}, under which this database changes no type, so it is kept as it is and widened on a later pass"
                          + " once no view the schema does not declare reads it", column, table, change.live(), change.declared(),
                          tableModel.getLocation(), readers);
            return false;
        }
        logger.atLevel(refusedBefore ? Level.DEBUG : Level.INFO)
              .log("Widening column [{}] of table [{}] from [{}] to [{}], declared by [{}]", column, table, change.live(),
                      change.declared(), tableModel.getLocation());
        try {
            executeStatement(connection, sql);
            REPORTED_WIDENING_REFUSALS.remove(refusal);
            return true;
        } catch (SQLException e) {
            logger.atLevel(REPORTED_WIDENING_REFUSALS.add(refusal) ? Level.WARN : Level.DEBUG)
                  .setCause(e)
                  .log("Column [{}] of table [{}] could not be widened from [{}] to [{}] - it is kept as it is, the table's other"
                          + " changes stand, and the widening is attempted again on a later pass. Statement: [{}]", column, table,
                          change.live(), change.declared(), sql);
            return false;
        }
    }

    /**
     * Whether a decimal column holds a value with a fraction its narrower declared scale would cut
     * (#9329). A column created with the database's default scale where the model declares scale 0
     * holds only whole numbers, and takes the declared scale without losing a value.
     *
     * @param connection the connection
     * @param table the table name
     * @param column the live column name
     * @param change the declared change, whose scale is the narrower one
     * @return whether at least one value has digits the declared scale would drop
     * @throws SQLException when the check fails
     */
    private static boolean holdsFractions(Connection connection, String table, String column, ColumnTypeChange change) throws SQLException {
        String declaredScale = change.arguments()
                                     .replaceAll("[()]", "")
                                     .split(",")[1];
        String quoted = "\"" + column + "\"";
        String sql = "SELECT COUNT(*) FROM \"" + table + "\" WHERE " + quoted + " <> ROUND(" + quoted + ", " + declaredScale + ")";
        try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
            return rs.next() && rs.getLong(1) > 0;
        }
    }

    /** A live column's length, or precision, and scale, as the database catalog reports them. */
    private record ColumnSize(int size, int scale) {
    }

    /**
     * Whether a column's DEFAULT clause gives the existing rows a value - a declared {@code NULL}
     * default does not.
     *
     * @param defaultClause the rendered clause, empty when the column declares no default
     * @param defaultValue the default as the model carries it
     * @return whether the rows already in the table would get a value
     */
    private static boolean declaresValue(String defaultClause, String defaultValue) {
        return !defaultClause.isEmpty() && !"NULL".equalsIgnoreCase(defaultValue.trim());
    }

    /**
     * Whether the table holds at least one row.
     *
     * @param connection the connection
     * @param quotedTableName the table name as the builders want it (quoted)
     * @return whether the table holds rows
     * @throws SQLException when the count fails
     */
    private static boolean holdsRows(Connection connection, String quotedTableName) throws SQLException {
        return SqlFactory.deriveDialect(connection)
                         .count(connection, DatabaseNameNormalizer.normalizeTableName(quotedTableName)) > 0;
    }

    /**
     * Renames in place every live column the model declares a column {@code renamedFrom} (#7635), so
     * the values move with the name instead of the old column being left behind and the new one added
     * empty. A rename runs only while the old name is live and the new one is not, so a second run
     * issues nothing. On a database without an in-place rename the column is left to the ADD pass,
     * which copies the values over (see {@link #renamedLiveColumn}). The live-column maps are updated
     * to what the database holds afterwards.
     *
     * @param connection the connection
     * @param tableModel the model
     * @param columnDefinitions the live column types, by canonical name
     * @param liveNames the live column names as the database spells them, by canonical name
     * @param notNullColumns the canonical names of the live NOT NULL columns
     * @param liveSizes the live column sizes, by canonical name
     * @throws SQLException when the database refuses the rename - the data must not be split across two
     *         columns, so the table fails rather than falling through to the ADD
     */
    private static void renameColumns(Connection connection, Table tableModel, Map<String, String> columnDefinitions,
            Map<String, String> liveNames, Set<String> notNullColumns, Map<String, ColumnSize> liveSizes) throws SQLException {
        ISqlDialect dialect = SqlFactory.deriveDialect(connection);
        String table = DatabaseNameNormalizer.normalizeTableName(tableModel.getName());
        for (TableColumn columnModel : tableModel.getColumns()) {
            String from = renamedLiveColumn(columnModel, liveNames);
            if (from == null) {
                continue;
            }
            String to = DatabaseNameNormalizer.normalizeColumnName(columnModel.getName());
            String sql = dialect.renameColumn(table, from, to);
            if (sql == null) {
                continue;
            }
            logger.info("Renaming column [{}] of table [{}] to [{}], declared by [{}]", from, table, to, tableModel.getLocation());
            executeStatement(connection, sql);
            String fromKey = canonical(from);
            String toKey = canonical(to);
            columnDefinitions.put(toKey, columnDefinitions.remove(fromKey));
            liveSizes.put(toKey, liveSizes.remove(fromKey));
            liveNames.remove(fromKey);
            liveNames.put(toKey, to);
            if (notNullColumns.remove(fromKey)) {
                notNullColumns.add(toKey);
            }
        }
    }

    /**
     * The live column a model column is renamed from - only while the rename is still to be done: the
     * old name is live and the new one is not.
     *
     * @param columnModel the model column
     * @param liveNames the live column names as the database spells them, by canonical name
     * @return the live name of the old column, or null when there is nothing to rename
     */
    private static String renamedLiveColumn(TableColumn columnModel, Map<String, String> liveNames) {
        String renamedFrom = columnModel.getRenamedFrom();
        if (renamedFrom == null || renamedFrom.isBlank()) {
            return null;
        }
        String toKey = canonical(DatabaseNameNormalizer.normalizeColumnName(columnModel.getName()));
        String fromKey = canonical(DatabaseNameNormalizer.normalizeColumnName(renamedFrom.trim()));
        if (fromKey.equals(toKey) || liveNames.containsKey(toKey)) {
            return null;
        }
        return liveNames.get(fromKey);
    }

    /**
     * Copies the values of a renamed column into the column that replaces it, on a database that cannot
     * rename in place.
     *
     * @param connection the connection
     * @param quotedTableName the table name as the builders want it (quoted)
     * @param from the live name of the old column
     * @param to the new column
     * @throws SQLException when the copy fails
     */
    private static void copyColumn(Connection connection, String quotedTableName, String from, String to) throws SQLException {
        String escape = String.valueOf(SqlFactory.deriveDialect(connection)
                                                 .getEscapeSymbol());
        String sql = SqlFactory.getNative(connection)
                               .update()
                               .table(quotedTableName)
                               .set("\"" + to + "\"", escape + from + escape)
                               .build();
        logger.info("Copying the values of column [{}] of table [{}] into its successor [{}]", from, quotedTableName, to);
        executeStatement(connection, sql);
    }

    /**
     * Settles every live column the model does not declare (#7635). A column is dropped only when the
     * table lists it as {@code dropped}, or when the operator opted into
     * {@link DirigibleConfig#DATABASE_DROP_UNDECLARED_COLUMNS}; any other is KEPT with its data - a
     * renamed or removed field must never cost the rows their values, in any tenant - logged at WARN
     * with the artefact that owns the table, and counted in the {@code artefacts} health component. A
     * kept column the database holds NOT NULL is relaxed to nullable, because the application no longer
     * writes it and every insert would be refused otherwise.
     *
     * @param connection the connection
     * @param quotedTableName the table name as the builders want it (quoted)
     * @param tableModel the model
     * @param modelColumnNames the canonical names of the declared columns
     * @param liveNames the live column names as the database spells them, by canonical name
     * @param notNullColumns the canonical names of the live NOT NULL columns
     * @throws SQLException when a declared drop fails
     */
    private static void reconcileUndeclaredColumns(Connection connection, String quotedTableName, Table tableModel,
            List<String> modelColumnNames, Map<String, String> liveNames, Set<String> notNullColumns) throws SQLException {
        String table = DatabaseNameNormalizer.normalizeTableName(quotedTableName);
        Set<String> declaredDrops = new HashSet<>();
        if (tableModel.getDropped() != null) {
            for (String dropped : tableModel.getDropped()) {
                String droppedKey = canonical(DatabaseNameNormalizer.normalizeColumnName(dropped.trim()));
                if (modelColumnNames.contains(droppedKey)) {
                    logger.warn("Column [{}] of table [{}] is both declared and listed as dropped by [{}] - it is kept", dropped, table,
                            tableModel.getLocation());
                } else {
                    declaredDrops.add(droppedKey);
                }
            }
        }
        boolean dropUndeclared = DirigibleConfig.DATABASE_DROP_UNDECLARED_COLUMNS.getBooleanValue();
        Set<String> orphans = new TreeSet<>();
        for (Map.Entry<String, String> live : liveNames.entrySet()) {
            String key = live.getKey();
            String column = live.getValue();
            if (modelColumnNames.contains(key)) {
                continue;
            }
            if (declaredDrops.contains(key) || dropUndeclared) {
                logger.warn("Dropping column [{}] of table [{}] with its data - {}", column, table,
                        declaredDrops.contains(key) ? "listed as dropped by [" + tableModel.getLocation() + "]"
                                : DirigibleConfig.DATABASE_DROP_UNDECLARED_COLUMNS.getKey() + " is on");
                AlterTableBuilder alterTableBuilder = SqlFactory.getNative(connection)
                                                                .alter()
                                                                .table(quotedTableName);
                alterTableBuilder.drop()
                                 .column("\"" + column + "\"", DataType.BOOLEAN);
                executeAlterBuilder(connection, alterTableBuilder);
                continue;
            }
            orphans.add(column);
            logger.warn("Column [{}] of table [{}] is not declared by [{}] and is kept with its data - list it as dropped to remove it",
                    column, table, tableModel.getLocation());
            if (notNullColumns.contains(key)) {
                relaxNotNull(connection, table, column);
            }
        }
        PlatformReadiness.getInstance()
                         .recordOrphanColumns(connection.getCatalog() + "." + connection.getSchema() + "." + table, orphans);
    }

    /**
     * Lets a kept undeclared column hold NULL, fail-soft: a database that cannot express it, or refuses
     * it (the column is part of the primary key), leaves the column as it is with the consequence
     * logged, without failing the table.
     *
     * @param connection the connection
     * @param table the (unquoted) table
     * @param column the live column name
     */
    private static void relaxNotNull(Connection connection, String table, String column) {
        String sql = SqlFactory.deriveDialect(connection)
                               .dropNotNull(table, column);
        if (sql == null) {
            logger.warn("Column [{}] of table [{}] is NOT NULL and this database cannot relax it here - an insert that does not set it"
                    + " is refused; declare the column again or list it as dropped", column, table);
            return;
        }
        logger.info("Column [{}] of table [{}] is no longer written, so it is made nullable", column, table);
        try {
            executeStatement(connection, sql);
        } catch (SQLException e) {
            logger.error("Column [{}] of table [{}] could not be made nullable - an insert that does not set it is refused", column, table,
                    e);
        }
    }

    private static String canonical(String columnName) {
        return columnName.toUpperCase();
    }

    /**
     * Executes one statement of the alter path.
     *
     * @param connection the connection
     * @param sql the statement
     * @throws SQLException when the database refuses it
     */
    private static void executeStatement(Connection connection, String sql) throws SQLException {
        logger.info(sql);
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.executeUpdate();
        }
    }

    /**
     * Brings the table's UNIQUE constraints in line with the model - the half of schema evolution the
     * column pass above never covered (#7019). A key the model declares (a {@code unique} column or one
     * of the {@link DeclaredUniqueKeys}) that the database lacks is ADDED; a UNIQUE the database
     * enforces that the model no longer declares is DROPPED - a constraint holds no data, so unlike an
     * undeclared column (#7635) it costs nothing to remove. Keys are compared as column SETS, so a
     * differently named but equal key is left alone and a second run issues nothing. PRIMARY KEY and
     * FOREIGN KEY constraints are never touched.
     *
     * <p>
     * Fails soft: a dialect without a catalog of unique constraints skips the step (no change from
     * before), and a statement the database refuses - duplicate rows already present, a foreign key
     * that depends on the unique - is logged with the table and key, without failing the column
     * reconciliation or the publish.
     *
     * <p>
     * A key that could not be added is not forgotten (#8317): the table is left out of the ones whose
     * declared constraints are known to hold, so {@link #retryConstraints} attempts it again on a later
     * pass.
     *
     * @param connection the connection
     * @param quotedTableName the table name as the alter builder wants it (quoted)
     * @param tableModel the model
     * @return whether every declared key holds
     */
    static boolean reconcileUniqueConstraints(Connection connection, String quotedTableName, Table tableModel) {
        return reconcileUniqueConstraints(connection, quotedTableName, tableModel, true);
    }

    /**
     * Attempts again the declared UNIQUE keys, CHECK constraints and plain indexes
     * ({@link TableIndexes}, #9488) of an existing table that this process has not yet seen holding
     * (#8317, #8794) - one the alter could not add, the rows that blocked it since fixed by a migration
     * or by hand, or any table not checked since the process started. Only what is missing is added;
     * nothing is dropped - a plain index never is, and an undeclared unique key stays the alter's. A
     * table whose constraints hold is remembered and costs nothing on later calls; one that is still
     * refused is logged and attempted again on the next call, without failing anything - its artefact
     * stays as it is.
     *
     * @param connection the connection
     * @param tableModel the model
     */
    public static void retryConstraints(Connection connection, Table tableModel) {
        retryConstraints(connection, tableModel, false);
    }

    /**
     * Attempts again what {@link #retryConstraints(Connection, Table)} attempts and, for the table of a
     * {@code .schema}, a large-text widening the database refused (#9981): the schema's checksum has
     * moved on and its table did not fail, so no other pass would widen the column before its file is
     * edited.
     *
     * @param connection the connection
     * @param tableModel the model
     * @param widenLargeTexts whether a bounded {@code VARCHAR} the model declares a large text is
     *        widened, as in {@link #execute(Connection, Table, boolean)}
     */
    public static void retryConstraints(Connection connection, Table tableModel, boolean widenLargeTexts) {
        String quotedTableName = "\"" + tableModel.getName() + "\"";
        try {
            if (DECLARED_CONSTRAINTS_HOLD.contains(tableIdentity(connection, quotedTableName)) || !SqlFactory.getNative(connection)
                                                                                                             .existsTable(connection,
                                                                                                                     tableModel.getName())) {
                return;
            }
        } catch (SQLException e) {
            logger.warn("Constraints of table [{}] are not attempted again on this pass - the database could not be read",
                    tableModel.getName(), e);
            return;
        }
        boolean declaredConstraintsHold = !widenLargeTexts || retryLargeTextWidenings(connection, quotedTableName, tableModel);
        declaredConstraintsHold &= reconcileUniqueConstraints(connection, quotedTableName, tableModel, false);
        declaredConstraintsHold &= reconcileCheckConstraints(connection, quotedTableName, tableModel);
        declaredConstraintsHold &= TableIndexes.createMissing(connection, tableModel);
        rememberWhetherDeclaredConstraintsHold(connection, quotedTableName, declaredConstraintsHold);
    }

    /**
     * Whether this process saw everything {@link #retryConstraints(Connection, Table, boolean)}
     * attempts holding on the table, so the retry has nothing to do there.
     *
     * @param connection the connection
     * @param tableModel the model
     * @return whether the table is reconciled
     */
    public static boolean isReconciled(Connection connection, Table tableModel) {
        try {
            return DECLARED_CONSTRAINTS_HOLD.contains(tableIdentity(connection, "\"" + tableModel.getName() + "\""));
        } catch (SQLException e) {
            logger.debug("Table [{}] is not known as reconciled - the connection cannot name its catalog", tableModel.getName(), e);
            return false;
        }
    }

    private static boolean retryLargeTextWidenings(Connection connection, String quotedTableName, Table tableModel) {
        try {
            boolean widened = true;
            for (CutLargeText cut : cutLargeTexts(connection, quotedTableName, tableModel)) {
                widened &= widenToLargeText(connection, tableModel, cut.column(), cut.type(), cut.change());
            }
            return widened;
        } catch (SQLException | RuntimeException e) {
            logger.warn("Large-text columns of table [{}] are not attempted again on this pass - the database could not be read",
                    tableModel.getName(), e);
            return false;
        }
    }

    /**
     * The views that read a bounded {@code VARCHAR} of the table its model declares a large text - a
     * column the alter of a {@code .schema} widens (#9910) - on PostgreSQL, which changes no type under
     * a view (#9981). Empty on any other database, and for a table that is not there yet.
     *
     * @param connection the connection
     * @param tableModel the model
     * @return the names of the views, as the database spells them
     * @throws SQLException when the database cannot be read
     */
    public static Set<String> viewsReadingLargeTextsToWiden(Connection connection, Table tableModel) throws SQLException {
        boolean declaresLargeText = tableModel.getColumns()
                                              .stream()
                                              .anyMatch(column -> ColumnTypeChange.isLargeText(DataType.valueOfByName(column.getType())));
        if (!declaresLargeText || !isPostgreSql(connection) || !SqlFactory.getNative(connection)
                                                                          .existsTable(connection, tableModel.getName())) {
            return Set.of();
        }
        String table = DatabaseNameNormalizer.normalizeTableName(tableModel.getName());
        Set<String> readers = new TreeSet<>();
        for (CutLargeText cut : cutLargeTexts(connection, "\"" + tableModel.getName() + "\"", tableModel)) {
            readers.addAll(viewsReading(connection, table, cut.column()));
        }
        return readers;
    }

    /** The views and rules reading a column, on PostgreSQL; empty on any other database. */
    private static Set<String> viewsReading(Connection connection, String table, String column) throws SQLException {
        if (!isPostgreSql(connection)) {
            return Set.of();
        }
        Set<String> readers = new TreeSet<>();
        try (PreparedStatement statement = connection.prepareStatement(COLUMN_READERS)) {
            statement.setString(1, connection.getSchema());
            statement.setString(2, table);
            statement.setString(3, column);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    readers.add(rs.getString(1));
                }
            }
        }
        return readers;
    }

    private static boolean isPostgreSql(Connection connection) {
        return connection instanceof DirigibleConnection current && current.getDatabaseSystem() == DatabaseSystem.POSTGRESQL;
    }

    /** A bounded live column its model declares a large text, with the widening that applies. */
    private record CutLargeText(String column, DataType type, ColumnTypeChange change) {
    }

    private static List<CutLargeText> cutLargeTexts(Connection connection, String quotedTableName, Table tableModel) throws SQLException {
        Map<String, LiveColumn> live = liveColumns(connection, quotedTableName);
        List<CutLargeText> cut = new ArrayList<>();
        for (TableColumn columnModel : tableModel.getColumns()) {
            LiveColumn column = live.get(DatabaseNameNormalizer.normalizeColumnName(columnModel.getName())
                                                               .toUpperCase());
            if (column == null) {
                continue;
            }
            DataType type = DataType.valueOfByName(columnModel.getType());
            ColumnTypeChange change = ColumnTypeChange.of(column.type(), column.size()
                                                                               .size(),
                    column.size()
                          .scale(),
                    type, columnModel.getLength(), columnModel.getPrecision(), columnModel.getScale());
            if (change.kind() == ColumnTypeChange.Kind.LARGE_TEXT_WIDENING) {
                cut.add(new CutLargeText(column.name(), type, change));
            }
        }
        return cut;
    }

    /** A live column: its name as the database spells it, its type, size and nullability. */
    private record LiveColumn(String name, String type, ColumnSize size, boolean notNull) {
    }

    /**
     * The live columns of the table, by the canonical (upper-case) name every comparison of the alter
     * uses.
     */
    private static Map<String, LiveColumn> liveColumns(Connection connection, String quotedTableName) throws SQLException {
        Map<String, LiveColumn> columns = new HashMap<>();
        try (ResultSet rsColumns = connection.getMetaData()
                                             .getColumns(null, connection.getSchema(),
                                                     DatabaseNameNormalizer.normalizeTableName(quotedTableName), null)) {
            while (rsColumns.next()) {
                int columnType = rsColumns.getInt(5);
                String liveName = rsColumns.getString(4);
                String columnName = liveName.toUpperCase();
                try {
                    String typeName = DataTypeUtils.getDatabaseTypeName(columnType);
                    columns.put(DatabaseNameNormalizer.normalizeColumnName(columnName),
                            new LiveColumn(liveName, typeName, new ColumnSize(rsColumns.getInt(7), rsColumns.getInt(9)),
                                    rsColumns.getInt(11) == DatabaseMetaData.columnNoNulls));
                } catch (SqlException ex) {
                    String errorMessage = "Missing type for column [" + columnName + "] and type [" + columnType + "]";
                    throw new SqlException(errorMessage, ex);
                }
            }
        }
        return columns;
    }

    /**
     * The identity of a table across the tenants and databases this process serves.
     *
     * @param connection the connection
     * @param quotedTableName the table name as the alter builder wants it (quoted)
     * @return the catalog, schema and table
     * @throws SQLException when the connection cannot name its catalog or schema
     */
    private static String tableIdentity(Connection connection, String quotedTableName) throws SQLException {
        return connection.getCatalog() + "." + connection.getSchema() + "." + DatabaseNameNormalizer.normalizeTableName(quotedTableName);
    }

    private static boolean reconcileUniqueConstraints(Connection connection, String quotedTableName, Table tableModel,
            boolean dropUndeclared) {
        String tableName = DatabaseNameNormalizer.normalizeTableName(quotedTableName);
        Map<String, List<String>> existing;
        try {
            existing = SqlFactory.getNative(connection)
                                 .uniqueConstraints(connection, tableName);
        } catch (SQLException e) {
            logger.warn("Unique constraints of table [{}] are not reconciled - the catalog read failed: {}", tableName, e.getMessage());
            return false;
        }
        if (existing == null) {
            logger.info("Unique constraints of table [{}] are not reconciled - this database exposes no catalog of them", tableName);
            return true;
        }
        existing.replaceAll((name, columns) -> columns.stream()
                                                      .map(String::toUpperCase)
                                                      .toList());
        Map<Set<String>, DesiredUnique> desired = new LinkedHashMap<>();
        for (TableColumn column : tableModel.getColumns()) {
            if (column.isUnique() && !column.isPrimaryKey()) {
                String columnName = DatabaseNameNormalizer.normalizeColumnName(column.getName());
                String canonicalName = columnName.toUpperCase();
                desired.putIfAbsent(Set.of(canonicalName),
                        new DesiredUnique(tableName + "_" + canonicalName + "_UNIQUE", List.of(columnName)));
            }
        }
        for (TableConstraintUnique unique : DeclaredUniqueKeys.of(tableModel)) {
            if (unique.getColumns() == null || unique.getColumns().length == 0) {
                continue;
            }
            // compared upper-cased, as the catalog reports them, but added as declared: a column
            // created under a quoted mixed-case name ("Language") is not found by its upper-cased one
            List<String> columns = new ArrayList<>(unique.getColumns().length);
            Set<String> canonicalColumns = new HashSet<>();
            for (String column : unique.getColumns()) {
                String columnName = DatabaseNameNormalizer.normalizeColumnName(column);
                columns.add(columnName);
                canonicalColumns.add(columnName.toUpperCase());
            }
            String name = unique.getName() != null && !unique.getName()
                                                             .isBlank() ? unique.getName()
                                                                     : tableName + "_" + String.join("_", columns)
                                                                                               .toUpperCase()
                                                                             + "_UNIQUE";
            desired.putIfAbsent(canonicalColumns, new DesiredUnique(name, columns));
        }
        Set<Set<String>> present = new HashSet<>();
        for (Map.Entry<String, List<String>> constraint : existing.entrySet()) {
            Set<String> columns = new HashSet<>(constraint.getValue());
            if (desired.containsKey(columns)) {
                present.add(columns);
                continue;
            }
            if (!dropUndeclared) {
                continue;
            }
            logger.warn("Dropping unique constraint [{}] on table [{}] over {} - the model no longer declares it", constraint.getKey(),
                    tableName, constraint.getValue());
            AlterTableBuilder drop = SqlFactory.getNative(connection)
                                               .alter()
                                               .table(quotedTableName);
            drop.drop()
                .unique(constraint.getKey(), constraint.getValue()
                                                       .toArray(new String[0]));
            executeConstraintChange(connection, drop, tableName, constraint.getKey());
        }
        if (dropUndeclared) {
            Set<Set<String>> keep = new HashSet<>(desired.keySet());
            existing.values()
                    .forEach(columns -> keep.add(new HashSet<>(columns)));
            dropUndeclaredUniqueIndexes(connection, tableName, keep);
        }
        boolean declaredKeysHold = true;
        Set<Set<String>> indexed = desired.size() > present.size() ? uniqueIndexes(connection, tableName) : Set.of();
        for (Map.Entry<Set<String>, DesiredUnique> key : desired.entrySet()) {
            if (present.contains(key.getKey()) || indexed.contains(key.getKey())) {
                continue;
            }
            DesiredUnique unique = key.getValue();
            logger.info("Adding unique constraint [{}] on table [{}] over {}", unique.name(), tableName, unique.columns());
            AlterTableBuilder add = SqlFactory.getNative(connection)
                                              .alter()
                                              .table(quotedTableName);
            add.add()
               .unique(unique.name(), unique.columns()
                                            .toArray(new String[0]));
            declaredKeysHold &= executeConstraintChange(connection, add, tableName, unique.name());
        }
        return declaredKeysHold;
    }

    /**
     * Adds every CHECK constraint the model declares that the table lacks (#8794). A check says what a
     * stored value may be - the language table's lower-case code - so, like a unique key, it has to
     * hold for every writer, including the ones that never route through the application. Checks are
     * compared by NAME: a database keeps the expression rewritten into its own form. A check the model
     * no longer declares is never dropped - PostgreSQL lists its NOT NULL constraints as checks too.
     *
     * <p>
     * Fails soft like the unique keys: rows that already break the check refuse it, which is logged
     * with their count and leaves the table out of the ones whose declared constraints hold, so
     * {@link #retryConstraints} adds it on the first pass after the rows are fixed. Nothing fails the
     * column reconciliation or the publish.
     *
     * @param connection the connection
     * @param quotedTableName the table name as the alter builder wants it (quoted)
     * @param tableModel the model
     * @return whether every declared check holds
     */
    private static boolean reconcileCheckConstraints(Connection connection, String quotedTableName, Table tableModel) {
        if (tableModel.getConstraints() == null || tableModel.getConstraints()
                                                             .getChecks() == null
                || tableModel.getConstraints()
                             .getChecks()
                             .isEmpty()) {
            return true;
        }
        String tableName = DatabaseNameNormalizer.normalizeTableName(quotedTableName);
        Set<String> existing;
        try {
            existing = SqlFactory.getNative(connection)
                                 .checkConstraints(connection, tableName);
        } catch (SQLException e) {
            logger.warn("Check constraints of table [{}] are not reconciled - the catalog read failed", tableName, e);
            return false;
        }
        if (existing == null) {
            logger.info("Check constraints of table [{}] are not reconciled - this database exposes no catalog of them", tableName);
            return true;
        }
        Set<String> present = new HashSet<>();
        existing.forEach(name -> present.add(name.toUpperCase(Locale.ROOT)));
        boolean declaredChecksHold = true;
        for (TableConstraintCheck check : tableModel.getConstraints()
                                                    .getChecks()) {
            if (!present.contains(check.getName()
                                       .toUpperCase(Locale.ROOT))) {
                declaredChecksHold &= addCheck(connection, quotedTableName, tableName, check);
            }
        }
        return declaredChecksHold;
    }

    /**
     * One ADD CONSTRAINT ... CHECK statement, fail-soft (see {@link #reconcileCheckConstraints}).
     *
     * @param connection the connection
     * @param quotedTableName the table name as the alter builder wants it (quoted)
     * @param tableName the table, for the log
     * @param check the declared check
     * @return whether the database took it
     */
    private static boolean addCheck(Connection connection, String quotedTableName, String tableName, TableConstraintCheck check) {
        AlterTableBuilder add = SqlFactory.getNative(connection)
                                          .alter()
                                          .table(quotedTableName);
        add.add()
           .check(check.getName(), check.getExpression());
        String sql = add.build();
        try {
            executeStatement(connection, sql);
            return true;
        } catch (SQLException e) {
            long offending = rowsBreaking(connection, quotedTableName, check.getExpression());
            if (offending > 0) {
                logger.warn(
                        "Check constraint [{}] on table [{}] is not added - {} row(s) break it: {}. The table's other changes stand;"
                                + " fix the rows and it is added on a later pass",
                        check.getName(), tableName, offending, check.getExpression(), e);
            } else {
                logger.error("Check constraint [{}] on table [{}] could not be added - the table's other changes stand, and it is"
                        + " attempted again on the next pass. Statement: [{}]", check.getName(), tableName, sql, e);
            }
            return false;
        }
    }

    /**
     * How many rows of the table break a check's expression.
     *
     * @param connection the connection
     * @param quotedTableName the table name (quoted)
     * @param expression the check's expression
     * @return the count, or -1 when the database could not count them
     */
    private static long rowsBreaking(Connection connection, String quotedTableName, String expression) {
        String sql = "SELECT COUNT(*) FROM " + quotedTableName + " WHERE NOT (" + expression + ")";
        try (PreparedStatement statement = connection.prepareStatement(sql); ResultSet resultSet = statement.executeQuery()) {
            return resultSet.next() ? resultSet.getLong(1) : 0;
        } catch (SQLException e) {
            logger.debug("Rows of table [{}] breaking [{}] could not be counted", quotedTableName, expression, e);
            return -1;
        }
    }

    /**
     * Records whether every declared constraint of the table holds, so that {@link #retryConstraints}
     * skips it or attempts it again.
     *
     * @param connection the connection
     * @param quotedTableName the table name as the alter builder wants it (quoted)
     * @param declaredConstraintsHold whether every declared unique key and check holds
     */
    private static void rememberWhetherDeclaredConstraintsHold(Connection connection, String quotedTableName,
            boolean declaredConstraintsHold) {
        try {
            String identity = tableIdentity(connection, quotedTableName);
            if (declaredConstraintsHold) {
                DECLARED_CONSTRAINTS_HOLD.add(identity);
            } else {
                DECLARED_CONSTRAINTS_HOLD.remove(identity);
            }
        } catch (SQLException e) {
            logger.warn("Table [{}] is not recorded as reconciled - the connection cannot name its catalog, so its declared"
                    + " constraints are checked again on the next pass", quotedTableName, e);
        }
    }

    /**
     * The column sets of the table's unique indexes. A table created with a composite key holds it as a
     * UNIQUE INDEX, which the catalog of constraints does not list - the key is enforced all the same
     * and must not be added a second time as a constraint (#8317).
     *
     * @param connection the connection
     * @param tableName the (unquoted) table
     * @return the column sets, upper-cased; empty when the database cannot list them
     */
    private static Set<Set<String>> uniqueIndexes(Connection connection, String tableName) {
        Map<String, Set<String>> indexes = new HashMap<>();
        try (ResultSet rs = connection.getMetaData()
                                      .getIndexInfo(null, connection.getSchema(), tableName, true, false)) {
            while (rs.next()) {
                String index = rs.getString("INDEX_NAME");
                String column = rs.getString("COLUMN_NAME");
                if (index != null && column != null) {
                    indexes.computeIfAbsent(index, name -> new HashSet<>())
                           .add(column.toUpperCase());
                }
            }
        } catch (SQLException e) {
            logger.warn("Unique indexes of table [{}] could not be read - a declared key they already enforce may be added again",
                    tableName, e);
            return Set.of();
        }
        return new HashSet<>(indexes.values());
    }

    /**
     * Drops the UNIQUE INDEXES the model no longer declares. A table is born with a composite key as a
     * unique index, which the catalog of constraints does not list, so the drop above never saw it: a
     * key whose columns changed - a number series partitioned by one more relation, the key
     * {@code (CashDesk, number)} becoming {@code (CashDesk, Kind, number)} (#9322) - kept refusing rows
     * the new key admits. An index is left alone when its column set is declared, enforced by a
     * constraint (a constraint's backing index) or the primary key. Fails soft like the constraint
     * drops.
     *
     * @param connection the connection
     * @param tableName the (unquoted) table
     * @param keep the column sets that stay: the declared keys and the ones a constraint enforces
     */
    private static void dropUndeclaredUniqueIndexes(Connection connection, String tableName, Set<Set<String>> keep) {
        Map<String, Set<String>> indexes = new LinkedHashMap<>();
        Set<String> primaryKey = new HashSet<>();
        try (ResultSet rs = connection.getMetaData()
                                      .getIndexInfo(null, connection.getSchema(), tableName, true, false)) {
            while (rs.next()) {
                String index = rs.getString("INDEX_NAME");
                String column = rs.getString("COLUMN_NAME");
                if (index != null && column != null) {
                    indexes.computeIfAbsent(index, name -> new HashSet<>())
                           .add(column.toUpperCase());
                }
            }
        } catch (SQLException e) {
            logger.warn("Unique indexes of table [{}] could not be read - an index the model no longer declares stays", tableName, e);
            return;
        }
        try (ResultSet rs = connection.getMetaData()
                                      .getPrimaryKeys(null, connection.getSchema(), tableName)) {
            while (rs.next()) {
                primaryKey.add(rs.getString("COLUMN_NAME")
                                 .toUpperCase());
            }
        } catch (SQLException e) {
            logger.warn("The primary key of table [{}] could not be read - its unique indexes are left alone", tableName, e);
            return;
        }
        for (Map.Entry<String, Set<String>> index : indexes.entrySet()) {
            if (keep.contains(index.getValue()) || index.getValue()
                                                        .equals(primaryKey)) {
                continue;
            }
            logger.warn("Dropping unique index [{}] on table [{}] over {} - the model no longer declares it", index.getKey(), tableName,
                    index.getValue());
            try {
                executeStatement(connection, "DROP INDEX \"" + index.getKey() + "\"");
            } catch (SQLException e) {
                logger.error("Unique index [{}] on table [{}] could not be dropped - the table's other changes stand, and it is"
                        + " attempted again on the next pass", index.getKey(), tableName, e);
            }
        }
    }

    /** A key the model wants: its constraint name and its columns in the declared order. */
    private record DesiredUnique(String name, List<String> columns) {
    }

    /**
     * One ADD/DROP CONSTRAINT statement, fail-soft (see {@link #reconcileUniqueConstraints}).
     *
     * @param connection the connection
     * @param builder the built statement
     * @param tableName the table, for the log
     * @param constraint the constraint, for the log
     * @return whether the database took the change
     */
    private static boolean executeConstraintChange(Connection connection, AlterTableBuilder builder, String tableName, String constraint) {
        String sql = builder.build();
        if (logger.isInfoEnabled()) {
            logger.info(sql);
        }
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.executeUpdate();
            return true;
        } catch (SQLException e) {
            if (isNameTaken(e)) {
                logger.warn("Unique constraint [{}] on table [{}] is not added - the name is already taken by another index or table in"
                        + " the schema, over other columns than the declared ones. Rename the key or drop that relation; it is attempted"
                        + " again on the next pass. Statement: [{}], database: {}", constraint, tableName, sql, e.getMessage());
                return false;
            }
            logger.error("Unique constraint [{}] on table [{}] could not be reconciled - the table's other changes stand, and it is"
                    + " attempted again on the next pass. Statement: [{}]", constraint, tableName, sql, e);
            return false;
        }
    }

    /**
     * Whether the database refused the statement because the constraint's name is taken by another
     * relation (#8498). On PostgreSQL a constraint is backed by an index of the same name, and index
     * names are unique across the schema, so an index the key was born as - or any other relation of
     * that name - refuses the ADD with SQLState {@code 42P07}. A key whose index already covers the
     * declared columns never gets here: {@link #uniqueIndexes} counts it as present.
     *
     * @param e the refusal
     * @return whether it is a name clash rather than a refusal of the key itself
     */
    static boolean isNameTaken(SQLException e) {
        for (SQLException cause = e; cause != null; cause = cause.getNextException()) {
            if (DUPLICATE_RELATION_SQL_STATE.equals(cause.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Execute alter builder.
     *
     * @param connection the connection
     * @param alterTableBuilder the alter table builder
     * @throws SQLException the SQL exception
     */
    private static void executeAlterBuilder(Connection connection, AlterTableBuilder alterTableBuilder) throws SQLException {
        final String sql = alterTableBuilder.build();
        if (logger.isInfoEnabled()) {
            logger.info(sql);
        }
        PreparedStatement statement = connection.prepareStatement(sql);
        try {
            statement.executeUpdate();
        } catch (SQLException e) {
            if (logger.isErrorEnabled()) {
                logger.error(sql);
            }
            if (logger.isErrorEnabled()) {
                logger.error(e.getMessage(), e);
            }
            throw new SQLException(e.getMessage(), e);
        } finally {
            if (statement != null) {
                statement.close();
            }
        }
    }

}
