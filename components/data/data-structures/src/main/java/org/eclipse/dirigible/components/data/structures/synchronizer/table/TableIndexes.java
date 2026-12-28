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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.eclipse.dirigible.components.data.structures.domain.Table;
import org.eclipse.dirigible.components.data.structures.domain.TableColumn;
import org.eclipse.dirigible.components.data.structures.domain.TableConstraintUnique;
import org.eclipse.dirigible.components.data.structures.domain.TableConstraints;
import org.eclipse.dirigible.components.data.structures.domain.TableIndex;
import org.eclipse.dirigible.components.database.DatabaseNameNormalizer;
import org.eclipse.dirigible.database.sql.SqlFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The plain (non-unique) indexes of a table (#9488): the ones a {@code .table} declares under
 * {@code indexes}, and the one a {@code .schema} gets for each of its foreign keys - a foreign key
 * never becomes a database constraint, so nothing else indexes a relation column, and every read of
 * "the rows of this parent" scanned the child table.
 *
 * <p>
 * The reconciliation is <b>create-missing only</b>. An index the model does not declare - made by
 * hand, or declared by an earlier version of the model - is never dropped, and neither is one that
 * differs from its declaration. A declared index is not created when the table is already indexed
 * by its columns, in its order, under any name: by a live index that leads with them (unique or
 * not), or by a key of the model that does. An entry of {@code indexes} with {@code unique: true}
 * is such a key and not a plain index, see {@link DeclaredUniqueKeys}.
 */
public final class TableIndexes {

    private static final Logger logger = LoggerFactory.getLogger(TableIndexes.class);

    /** The prefix of a generated index name. */
    private static final String NAME_PREFIX = "IDX_";

    /**
     * The longest generated name: PostgreSQL keeps 63 bytes of an identifier, the shortest limit of the
     * databases shipped here.
     */
    static final int MAX_NAME_LENGTH = 63;

    /** The hexadecimal digits of the digest that end a shortened name. */
    private static final int DIGEST_LENGTH = 8;

    private TableIndexes() {}

    /**
     * The name of the index over the given columns of a table: {@code IDX_
     *
    <table>
     * _<columns>}. A table's name is unique in its schema, so the index's is too - PostgreSQL and H2
     * name indexes per schema, not per table. A name longer than {@value #MAX_NAME_LENGTH} characters
     * is cut and ended with a digest of the whole name, so it stays the same on every run and two long
     * names that share their beginning stay apart.
     *
     * @param table the table name
     * @param columns the indexed columns, in the index's order
     * @return the index name
     */
    public static String nameOf(String table, String... columns) {
        String name = NAME_PREFIX + table + "_" + String.join("_", columns);
        if (name.length() <= MAX_NAME_LENGTH) {
            return name;
        }
        return name.substring(0, MAX_NAME_LENGTH - DIGEST_LENGTH - 1) + "_" + digest(name);
    }

    private static String digest(String name) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                                       .digest(name.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of()
                            .withUpperCase()
                            .formatHex(hash)
                            .substring(0, DIGEST_LENGTH);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    /**
     * Creates every declared plain index the table lacks. Fails soft, as the addition of a declared
     * unique key does: a statement the database refuses is logged with its cause and leaves the table's
     * other changes and its publish as they are, and the answer tells the caller to attempt it again on
     * a later pass. A database without plain indexes skips the step.
     *
     * @param connection the connection
     * @param tableModel the model
     * @return whether the table is indexed as declared
     */
    static boolean createMissing(Connection connection, Table tableModel) {
        if (declared(tableModel).isEmpty()) {
            return true;
        }
        String tableName = DatabaseNameNormalizer.normalizeTableName(tableModel.getName());
        List<List<String>> live;
        try {
            live = liveIndexes(connection, tableName);
        } catch (SQLException e) {
            logger.warn("Indexes of table [{}] are not reconciled - the catalog read failed", tableName, e);
            return false;
        }
        boolean indexedAsDeclared = true;
        for (TableIndex index : missing(tableModel, live)) {
            List<String> columns = Arrays.stream(index.getColumns())
                                         .map(DatabaseNameNormalizer::normalizeColumnName)
                                         .toList();
            String sql = SqlFactory.deriveDialect(connection)
                                   .createIndex(index.getName(), index.getType(), tableName, columns, index.getOrder());
            if (sql == null) {
                logger.info("Indexes of table [{}] are not created - this database has no plain indexes", tableName);
                return true;
            }
            logger.info("Adding index [{}] on table [{}] over {}", index.getName(), tableName, columns);
            logger.info(sql);
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.executeUpdate();
            } catch (SQLException e) {
                logger.warn("Index [{}] on table [{}] over {} could not be created - the table's other changes stand, and it is"
                        + " attempted again on a later pass. Statement: [{}]", index.getName(), tableName, columns, sql, e);
                indexedAsDeclared = false;
            }
        }
        return indexedAsDeclared;
    }

    /**
     * The declared plain indexes that have to be created: the ones neither a live index nor a key of
     * the model already covers, each column list once.
     *
     * @param tableModel the model
     * @param liveIndexes the columns of every index the table has, upper-cased and in the index's order
     * @return the indexes to create, in the declared order
     */
    static List<TableIndex> missing(Table tableModel, List<List<String>> liveIndexes) {
        List<List<String>> covering = new ArrayList<>(liveIndexes);
        covering.addAll(modelKeys(tableModel));
        Set<String> declaredColumns = new HashSet<>();
        for (TableColumn column : tableModel.getColumns()) {
            declaredColumns.add(canonical(column.getName()));
        }
        List<TableIndex> missing = new ArrayList<>();
        for (TableIndex index : declared(tableModel)) {
            List<String> columns = canonical(index.getColumns());
            if (!declaredColumns.containsAll(columns)) {
                logger.debug("Index [{}] of table [{}] names a column the table does not declare and is left out", index.getName(),
                        tableModel.getName());
                continue;
            }
            if (covering.stream()
                        .anyMatch(covered -> leadsWith(covered, columns))) {
                continue;
            }
            missing.add(index);
            covering.add(columns);
        }
        return missing;
    }

    private static List<TableIndex> declared(Table tableModel) {
        if (tableModel.getIndexes() == null) {
            return List.of();
        }
        return tableModel.getIndexes()
                         .stream()
                         .filter(index -> !index.isUnique() && index.getColumns() != null && index.getColumns().length > 0)
                         .toList();
    }

    /**
     * The column lists the model's own keys index: the primary key, every unique column and every
     * declared unique key. The database keeps an index for each, so a declared index they lead is not
     * created beside it.
     */
    private static List<List<String>> modelKeys(Table tableModel) {
        List<List<String>> keys = new ArrayList<>();
        List<String> primaryKey = new ArrayList<>();
        for (TableColumn column : tableModel.getColumns()) {
            if (column.isPrimaryKey()) {
                primaryKey.add(canonical(column.getName()));
            } else if (column.isUnique()) {
                keys.add(List.of(canonical(column.getName())));
            }
        }
        keys.add(primaryKey);
        TableConstraints constraints = tableModel.getConstraints();
        if (constraints != null) {
            if (constraints.getPrimaryKey() != null && constraints.getPrimaryKey()
                                                                  .getColumns() != null) {
                keys.add(canonical(constraints.getPrimaryKey()
                                              .getColumns()));
            }
        }
        for (TableConstraintUnique unique : DeclaredUniqueKeys.of(tableModel)) {
            if (unique.getColumns() != null) {
                keys.add(canonical(unique.getColumns()));
            }
        }
        return keys;
    }

    private static boolean leadsWith(List<String> index, List<String> columns) {
        return index.size() >= columns.size() && index.subList(0, columns.size())
                                                      .equals(columns);
    }

    /**
     * The columns of every index of a table that covers all its rows, as the catalog lists them.
     *
     * @param connection the connection
     * @param tableName the (unquoted) table
     * @return the column lists, upper-cased and in each index's order
     * @throws SQLException when the catalog cannot be read
     */
    private static List<List<String>> liveIndexes(Connection connection, String tableName) throws SQLException {
        Map<String, Map<Short, String>> indexes = new LinkedHashMap<>();
        Set<String> partial = new HashSet<>();
        try (ResultSet rs = connection.getMetaData()
                                      .getIndexInfo(null, connection.getSchema(), tableName, false, false)) {
            while (rs.next()) {
                String index = rs.getString("INDEX_NAME");
                String column = rs.getString("COLUMN_NAME");
                if (index == null || column == null) {
                    continue;
                }
                indexes.computeIfAbsent(index, name -> new TreeMap<>())
                       .put(rs.getShort("ORDINAL_POSITION"), canonical(column));
                String filter = rs.getString("FILTER_CONDITION");
                if (filter != null && !filter.isBlank()) {
                    partial.add(index);
                }
            }
        }
        List<List<String>> columns = new ArrayList<>();
        indexes.forEach((index, byPosition) -> {
            if (!partial.contains(index)) {
                columns.add(List.copyOf(byPosition.values()));
            }
        });
        return columns;
    }

    static List<String> canonical(String[] columns) {
        return Arrays.stream(columns)
                     .map(TableIndexes::canonical)
                     .toList();
    }

    private static String canonical(String column) {
        return DatabaseNameNormalizer.normalizeColumnName(column.trim())
                                     .toUpperCase(Locale.ROOT);
    }

}
