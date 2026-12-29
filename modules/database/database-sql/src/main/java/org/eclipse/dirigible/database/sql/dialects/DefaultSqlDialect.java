/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.database.sql.dialects;

import org.eclipse.dirigible.database.sql.*;
import org.eclipse.dirigible.database.sql.builders.AlterBranchingBuilder;
import org.eclipse.dirigible.database.sql.builders.CreateBranchingBuilder;
import org.eclipse.dirigible.database.sql.builders.DropBranchingBuilder;
import org.eclipse.dirigible.database.sql.builders.ExpressionBuilder;
import org.eclipse.dirigible.database.sql.builders.records.DeleteBuilder;
import org.eclipse.dirigible.database.sql.builders.records.InsertBuilder;
import org.eclipse.dirigible.database.sql.builders.records.SelectBuilder;
import org.eclipse.dirigible.database.sql.builders.records.UpdateBuilder;
import org.eclipse.dirigible.database.sql.builders.sequence.LastValueIdentityBuilder;
import org.eclipse.dirigible.database.sql.builders.sequence.NextValueSequenceBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.ArrayList;
import java.util.Set;

/**
 * The Default SQL Dialect.
 *
 * @param <SELECT> the generic type
 * @param <INSERT> the generic type
 * @param <UPDATE> the generic type
 * @param <DELETE> the generic type
 * @param <CREATE> the generic type
 * @param <ALTER> the generic type
 * @param <DROP> the generic type
 * @param <NEXT> the generic type
 * @param <LAST> the generic type
 */
public class DefaultSqlDialect<SELECT extends SelectBuilder, INSERT extends InsertBuilder, UPDATE extends UpdateBuilder, DELETE extends DeleteBuilder, CREATE extends CreateBranchingBuilder, ALTER extends AlterBranchingBuilder, DROP extends DropBranchingBuilder, NEXT extends NextValueSequenceBuilder, LAST extends LastValueIdentityBuilder>
        implements ISqlDialect<SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, DROP, NEXT, LAST> {

    public static final Set<String> RESERVED_KEYWORDS =
            Set.of("and", "or", "not", "in", "between", "is", "null", "case", "when", "then", "else", "end", "exists", "like");

    /** The Constant FUNCTIONS. */
    public static final Set<String> FUNCTIONS = Collections.synchronizedSet(new HashSet<String>(Arrays.asList("ascii", "char_length",
            "character_length", "concat", "concat_ws", "field", "find_in_set", "format", "insert", "instr", "lcase", "left", "length",
            "locate", "lower", "lpad", "ltrim", "mid", "position", "repeat", "replace", "reverse", "right", "rpad", "rtrim", "space",
            "strcmp", "substr", "substring", "substring_index", "trim", "ucase", "upper", "abs", "acos", "asin", "atan", "atan2", "avg",
            "ceil", "ceiling", "cos", "cot", "count", "degrees", "div", "exp", "floor", "greatest", "least", "ln", "log", "log10", "log2",
            "max", "min", "mod", "pi", "pow", "power", "radians", "rand", "round", "sign", "sin", "sqrt", "sum", "tan", "truncate",
            "adddate", "addtime", "curdate", "current_date", "current_time", "current_timestamp", "curtime", "date", "datediff", "date_add",
            "date_format", "date_sub", "day", "dayname", "dayofmonth", "dayofweek", "dayofyear", "extract", "from_days", "hour", "last_day",
            "localtime", "localtimestamp", "makedate", "maketime", "microsecond", "minute", "month", "monthname", "now", "period_add",
            "period_diff", "quarter", "second", "sec_to_time", "str_to_date", "subdate", "subtime", "sysdate", "time", "time_format",
            "time_to_sec", "timediff", "timestamp", "to_days", "week", "weekday", "weekofyear", "year", "yearweek", "bin", "binary", "case",
            "cast", "coalesce", "connection_id", "conv", "convert", "current_user", "database", "if", "ifnull", "isnull", "last_insert_id",
            "nullif", "session_user", "system_user", "user", "version", "and", "or", "between", "binary", "case", "div", "in", "is", "not",
            "null", "like", "rlike", "xor")));

    private static final Logger logger = LoggerFactory.getLogger(DefaultSqlDialect.class);

    /** What the catalog lists under a name that holds no table. */
    private static final Set<String> NOT_TABLES = Set.of(METADATA_VIEW, METADATA_ALIAS, METADATA_SYNONYM);

    /**
     * Select.
     *
     * @return the select
     */
    @Override
    public SELECT select() {
        return (SELECT) new SelectBuilder(this);
    }

    /**
     * Insert.
     *
     * @return the insert
     */
    @Override
    public INSERT insert() {
        return (INSERT) new InsertBuilder(this);
    }

    /**
     * Update.
     *
     * @return the update
     */
    @Override
    public UPDATE update() {
        return (UPDATE) new UpdateBuilder(this);
    }

    /**
     * Delete.
     *
     * @return the delete
     */
    @Override
    public DELETE delete() {
        return (DELETE) new DeleteBuilder(this);
    }

    /**
     * Expression.
     *
     * @return the expression builder
     */
    @Override
    public ExpressionBuilder expression() {
        return new ExpressionBuilder(this);
    }

    /**
     * Creates the.
     *
     * @return the creates the
     */
    @Override
    public CREATE create() {
        return (CREATE) new CreateBranchingBuilder(this);
    }

    /**
     * Alter.
     *
     * @return the alter
     */
    @Override
    public ALTER alter() {
        return (ALTER) new AlterBranchingBuilder(this);
    }

    /**
     * Drop.
     *
     * @return the drop
     */
    @Override
    public DROP drop() {
        return (DROP) new DropBranchingBuilder(this);
    }

    /**
     * Nextval.
     *
     * @param sequence the sequence
     * @return the next
     */
    @Override
    public NEXT nextval(String sequence) {
        return (NEXT) new NextValueSequenceBuilder(this, sequence);
    }

    /**
     * Gets the data type name.
     *
     * @param dataType the data type
     * @return the data type name
     */
    @Override
    public String getDataTypeName(DataType dataType) {

        if (DataType.ENUM.equals(dataType)) {
            logger.info("Enum data type [{}] will be mapped to [{}]", dataType, DataType.NVARCHAR);
            return DataType.NVARCHAR.toString();
        }

        if (dataType.isTransferOnly() && !getTransferOnlyDataTypes().contains(dataType)) {
            throw new SqlException(String.format("A column of type %s cannot be created in a %s database: it has no such type.", dataType,
                    getClass().getSimpleName()
                              .replace("SqlDialect", "")));
        }

        return dataType.toString();
    }

    /**
     * The transfer-only types (see {@link DataType#isTransferOnly()}) this database has natively and
     * renders as the type's own name. A dialect that stores one under another name overrides
     * {@link #getDataTypeName(DataType)} for it and lists it here too; every other one is refused when
     * the table is created, never emitted as SQL the database rejects.
     *
     * @return the supported transfer-only types, none by default
     */
    protected Set<DataType> getTransferOnlyDataTypes() {
        return Set.of();
    }

    /**
     * Gets the primary key argument.
     *
     * @return the primary key argument
     */
    @Override
    public String getPrimaryKeyArgument() {
        return KEYWORD_PRIMARY + SPACE + KEYWORD_KEY;
    }

    /**
     * Gets the identity argument.
     *
     * @return the identity argument
     */
    @Override
    public String getIdentityArgument() {
        return KEYWORD_IDENTITY;
    }

    /**
     * Gets the not null argument.
     *
     * @return the not null argument
     */
    @Override
    public String getNotNullArgument() {
        return KEYWORD_NOT + SPACE + KEYWORD_NULL;
    }

    @Override
    public String getAutoincrementArgument() {
        return "AUTO_INCREMENT";
    }

    /**
     * Gets the unique argument.
     *
     * @return the unique argument
     */
    @Override
    public String getUniqueArgument() {
        return KEYWORD_UNIQUE;
    }

    /**
     * Whether the connection's schema holds a table of this name. A view, an alias or a synonym of the
     * name is no table (#9874): it is not altered as one.
     *
     * @param connection the connection
     * @param table the table
     * @return true, if successful
     * @throws SQLException the SQL exception
     */
    @Override
    public boolean existsTable(Connection connection, String table) throws SQLException {
        String type = objectType(connection, connection.getSchema(), table);
        return type != null && !NOT_TABLES.contains(type);
    }

    /**
     * Exists.
     *
     * @param connection the connection
     * @param table the table
     * @param type the type
     * @return true, if successful
     * @throws SQLException the SQL exception
     */
    @Override
    public boolean exists(Connection connection, String table, int type) throws SQLException {
        return exists(connection, connection.getSchema(), table, type);
    }

    /**
     * Exists.
     *
     * @param connection the connection
     * @param schema the schema
     * @param table the table
     * @param type the type
     * @return true, if successful
     * @throws SQLException the SQL exception
     */
    @Override
    public boolean exists(Connection connection, String schema, String table, int type) throws SQLException {
        return objectType(connection, schema, table) != null;
    }

    /**
     * The type the catalog lists the object of this name under in the schema - TABLE (BASE TABLE on
     * H2), VIEW, SYNONYM, ... - or null when there is none. The name is looked up as it is, then as the
     * database folds an unquoted one. {@code getTables} reads the name as a pattern, in which an
     * underscore matches any one character, so what it returns is compared with the name (#9874) -
     * rather than escaped, which a driver may not support (MongoDB's has no escape and lists every
     * collection).
     *
     * @param connection the connection
     * @param schema the schema, null for any
     * @param table the name, quoted or not
     * @return the type, or null
     * @throws SQLException the SQL exception
     */
    public static String objectType(Connection connection, String schema, String table) throws SQLException {
        String name = normalizeTableName(table);
        DatabaseMetaData metadata = connection.getMetaData();
        String type = objectType(metadata, schema, name);
        String folded = metadata.storesLowerCaseIdentifiers() ? name.toLowerCase(Locale.ROOT) : name.toUpperCase(Locale.ROOT);
        return type != null || folded.equals(name) ? type : objectType(metadata, schema, folded);
    }

    /**
     * A table of the name wins over a synonym or a view of it, which a lookup in several schemas may
     * list first.
     */
    private static String objectType(DatabaseMetaData metadata, String schema, String name) throws SQLException {
        boolean caseSensitive = metadata.supportsMixedCaseQuotedIdentifiers();
        String type = null;
        try (ResultSet found = metadata.getTables(null, schema, name, ISqlKeywords.METADATA_TABLE_TYPES.toArray(new String[] {}))) {
            while (found.next()) {
                String foundName = found.getString("TABLE_NAME");
                if (caseSensitive ? name.equals(foundName) : name.equalsIgnoreCase(foundName)) {
                    String foundType = found.getString("TABLE_TYPE");
                    if (!NOT_TABLES.contains(foundType)) {
                        return foundType;
                    }
                    type = type != null ? type : foundType;
                }
            }
        }
        return type;
    }

    /**
     * Normalize table name.
     *
     * @param table the table
     * @return the string
     */
    public static String normalizeTableName(String table) {
        if (table != null && table.startsWith("\"") && table.endsWith("\"")) {
            table = table.substring(1, table.length() - 1);
        }
        if (table.indexOf("\".\"") > 0) {
            table = table.replace("\".\"", ".");
        }
        return table;
    }

    /**
     * Normalize table name.
     *
     * @param table the table
     * @return the string
     */
    public static String normalizeTableNameOnly(String table) {
        if (table != null && table.startsWith("\"") && table.endsWith("\"")) {
            table = table.substring(1, table.length() - 1);
        }
        if (table.indexOf("\".\"") > 0) {
            table = table.replace("\".\"", ".");
        }
        String[] tokens = table.split("\\.");
        if (tokens.length == 2) {
            return tokens[1];
        }
        return table;
    }

    /**
     * Exists schema.
     *
     * @param connection the connection
     * @param schema the schema
     * @return true, if successful
     * @throws SQLException the SQL exception
     */
    @Override
    public boolean existsSchema(Connection connection, String schema) throws SQLException {
        String sql = new SelectBuilder(this).column("*")
                                            .schema("information_schema")
                                            .from("schemata")
                                            .where("schema_name = ?")
                                            .build();
        PreparedStatement statement = connection.prepareStatement(sql);
        statement.setString(1, schema);
        ResultSet resultSet = statement.executeQuery();
        return resultSet.next();
    }

    /**
     * The standard INFORMATION_SCHEMA form - TABLE_CONSTRAINTS joined to KEY_COLUMN_USAGE - which H2,
     * PostgreSQL, MySQL, MariaDB and SQL Server all expose. Scoped to the connection's schema (or,
     * where the driver reports none - MySQL and MariaDB call it the catalog - to the catalog), so a
     * same-named table in another schema does not leak in.
     *
     * @param connection the connection
     * @param table the table
     * @return constraint name to ordered columns
     * @throws SQLException when the catalog read fails
     */
    @Override
    public Map<String, List<String>> uniqueConstraints(Connection connection, String table) throws SQLException {
        String schema = constraintSchema(connection);
        String sql = "SELECT tc.CONSTRAINT_NAME, kcu.COLUMN_NAME FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS tc"
                + " JOIN INFORMATION_SCHEMA.KEY_COLUMN_USAGE kcu ON kcu.CONSTRAINT_NAME = tc.CONSTRAINT_NAME"
                + " AND kcu.CONSTRAINT_SCHEMA = tc.CONSTRAINT_SCHEMA AND kcu.TABLE_NAME = tc.TABLE_NAME"
                + " WHERE tc.CONSTRAINT_TYPE = 'UNIQUE' AND tc.TABLE_NAME = ?" + (schema != null ? " AND tc.TABLE_SCHEMA = ?" : "")
                + " ORDER BY tc.CONSTRAINT_NAME, kcu.ORDINAL_POSITION";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, table);
            if (schema != null) {
                statement.setString(2, schema);
            }
            return readUniqueConstraints(statement);
        }
    }

    /**
     * The standard INFORMATION_SCHEMA.TABLE_CONSTRAINTS form, scoped like {@link #uniqueConstraints}.
     * PostgreSQL lists its NOT NULL constraints there too, under generated names no declared check
     * carries.
     *
     * @param connection the connection
     * @param table the table
     * @return the constraint names
     * @throws SQLException when the catalog read fails
     */
    @Override
    public Set<String> checkConstraints(Connection connection, String table) throws SQLException {
        String schema = constraintSchema(connection);
        String sql = "SELECT CONSTRAINT_NAME FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS WHERE CONSTRAINT_TYPE = 'CHECK' AND TABLE_NAME = ?"
                + (schema != null ? " AND TABLE_SCHEMA = ?" : "");
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, table);
            if (schema != null) {
                statement.setString(2, schema);
            }
            Set<String> names = new LinkedHashSet<>();
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    names.add(resultSet.getString(1));
                }
            }
            return names;
        }
    }

    /**
     * The schema the catalog reads of constraints are scoped to: the connection's schema, or where the
     * driver reports none - MySQL and MariaDB call it the catalog - the catalog.
     *
     * @param connection the connection
     * @return the schema, or {@code null} when the driver names neither
     * @throws SQLException when the connection cannot name them
     */
    private static String constraintSchema(Connection connection) throws SQLException {
        String schema = connection.getSchema();
        return schema != null ? schema : connection.getCatalog();
    }

    /**
     * The SQL standard form, which H2, PostgreSQL, MySQL 8, MariaDB 10.5 and Snowflake all accept.
     *
     * @param table the table
     * @param from the current column name
     * @param to the new column name
     * @return the statement
     */
    @Override
    public String renameColumn(String table, String from, String to) {
        return "ALTER TABLE " + quoteIdentifier(table) + " RENAME COLUMN " + quoteIdentifier(from) + " TO " + quoteIdentifier(to);
    }

    /**
     * The form H2, PostgreSQL and Snowflake accept.
     *
     * @param table the table
     * @param column the column
     * @return the statement
     */
    @Override
    public String dropNotNull(String table, String column) {
        return "ALTER TABLE " + quoteIdentifier(table) + " ALTER COLUMN " + quoteIdentifier(column) + " DROP NOT NULL";
    }

    /**
     * The SQL standard form, which H2, PostgreSQL and Snowflake accept. It changes the type alone: the
     * column keeps its nullability, its default and its identity - PostgreSQL widens the identity's
     * sequence with it, H2 keeps the counter.
     *
     * @param table the table
     * @param column the column
     * @param type the new type
     * @return the statement
     */
    @Override
    public String alterColumnType(String table, String column, String type) {
        return "ALTER TABLE " + quoteIdentifier(table) + " ALTER COLUMN " + quoteIdentifier(column) + " SET DATA TYPE " + type;
    }

    /**
     * The form every relational database shipped here accepts: {@code CREATE [type] INDEX name ON table
     * (columns) [order]}.
     *
     * @param name the index name
     * @param type the index type, or {@code null}
     * @param table the table
     * @param columns the columns, in the index's order
     * @param order the order, or {@code null}
     * @return the statement
     */
    @Override
    public String createIndex(String name, String type, String table, List<String> columns, String order) {
        StringBuilder sql = new StringBuilder("CREATE ");
        if (type != null && !type.isBlank()) {
            sql.append(type.trim())
               .append(' ');
        }
        sql.append("INDEX ")
           .append(quoteIdentifier(name))
           .append(" ON ")
           .append(quoteIdentifier(table))
           .append(" (");
        for (int i = 0; i < columns.size(); i++) {
            sql.append(i == 0 ? "" : ", ")
               .append(quoteIdentifier(columns.get(i)));
        }
        sql.append(')');
        if (order != null && !order.isBlank()) {
            sql.append(' ')
               .append(order.trim());
        }
        return sql.toString();
    }

    /**
     * Quotes a bare identifier with this dialect's escape symbol, doubling an embedded one so the name
     * cannot end the quoted identifier early.
     *
     * @param identifier the identifier
     * @return the quoted identifier
     */
    protected String quoteIdentifier(String identifier) {
        String escape = String.valueOf(getEscapeSymbol());
        return escape + identifier.replace(escape, escape + escape) + escape;
    }

    /**
     * Collects a (constraint name, column name) result ordered by constraint and position into the
     * {@link #uniqueConstraints} shape. Shared by the dialects' catalog queries.
     *
     * @param statement the prepared, bound statement
     * @return constraint name to ordered columns
     * @throws SQLException when the query fails
     */
    protected static Map<String, List<String>> readUniqueConstraints(PreparedStatement statement) throws SQLException {
        Map<String, List<String>> constraints = new LinkedHashMap<>();
        try (ResultSet resultSet = statement.executeQuery()) {
            while (resultSet.next()) {
                constraints.computeIfAbsent(resultSet.getString(1), name -> new ArrayList<>())
                           .add(resultSet.getString(2));
            }
        }
        return constraints;
    }

    /**
     * Exists user.
     *
     * <p>
     * There is no portable answer: SQL standardises {@code information_schema} for schemata but not for
     * principals, so every database keeps its users in a catalog of its own - {@code pg_roles},
     * {@code sys.database_principals}, {@code mysql.user}. A dialect that knows where to look overrides
     * this; the rest say so rather than guess, because a wrong "no" would have a caller create a user
     * that already exists.
     *
     * @param connection the connection
     * @param userId the user id
     * @return true, if successful
     * @throws SQLException the SQL exception
     */
    @Override
    public boolean existsUser(Connection connection, String userId) throws SQLException {
        throw new SQLFeatureNotSupportedException(
                "Checking whether a user exists is not implemented for database [" + connection.getMetaData()
                                                                                               .getDatabaseProductName()
                        + "]");
    }

    /**
     * Checks if is schema filter supported.
     *
     * @return true, if is schema filter supported
     */
    @Override
    public boolean isSchemaFilterSupported() {
        return false;
    }

    /**
     * Gets the schema filter script.
     *
     * @return the schema filter script
     */
    @Override
    public String getSchemaFilterScript() {
        return null;
    }

    /**
     * Checks if is catalog for schema.
     *
     * @return true, if is catalog for schema
     */
    @Override
    public boolean isCatalogForSchema() {
        return false;
    }

    /**
     * Function current date.
     *
     * @return the string
     */
    @Override
    public String functionCurrentDate() {
        return ISqlKeywords.FUNCTION_CURRENT_DATE;
    }

    /**
     * Function current time.
     *
     * @return the string
     */
    @Override
    public String functionCurrentTime() {
        return ISqlKeywords.FUNCTION_CURRENT_TIME;
    }

    /**
     * Function current timestamp.
     *
     * @return the string
     */
    @Override
    public String functionCurrentTimestamp() {
        return ISqlKeywords.FUNCTION_CURRENT_TIMESTAMP;
    }

    /**
     * Lastval.
     *
     * @param args the args
     * @return the last
     */
    @Override
    public LAST lastval(String... args) {
        return (LAST) new LastValueIdentityBuilder(this);
    }

    /**
     * Checks if is sequence supported.
     *
     * @return true, if is sequence supported
     */
    @Override
    public boolean isSequenceSupported() {
        return true;
    }

    /**
     * Gets the database name.
     *
     * @param connection the connection
     * @return the database name
     */
    @Override
    public String getDatabaseName(Connection connection) {
        try {
            return connection.getMetaData()
                             .getDatabaseProductName();
        } catch (Exception e) {
            throw new SqlException("Cannot retrieve the database name", e);
        }
    }

    /**
     * Checks if is synonym supported.
     *
     * @return true, if is synonym supported
     */
    @Override
    public boolean isSynonymSupported() {
        return true;
    }

    /**
     * Gets the functions names.
     *
     * @return the functions names
     */
    @Override
    public Set<String> getFunctionsNames() {
        return FUNCTIONS;
    }

    /**
     * Gets the fuzzy search index.
     *
     * @return the fuzzy search index
     */
    @Override
    public String getFuzzySearchIndex() {
        return " ";
    }

    /**
     * Gets the escape symbol.
     *
     * @return the escape symbol
     */
    @Override
    public char getEscapeSymbol() {
        return '"';
    }

    /**
     * Count.
     *
     * @param connection the connection
     * @param table the table
     * @return the int
     * @throws SQLException the SQL exception
     */
    @Override
    public int count(Connection connection, String table) throws SQLException {
        return count(connection, null, table);
    }

    /**
     * Count.
     *
     * @param connection the connection
     * @param schema the schema
     * @param table the table
     * @return the int
     * @throws SQLException the SQL exception
     */
    public int count(Connection connection, String schema, String table) throws SQLException {
        String sql = countQuery(schema, table);
        PreparedStatement statement = connection.prepareStatement(sql);
        ResultSet resultSet = statement.executeQuery();
        if (resultSet.next()) {
            return resultSet.getInt(1);
        }
        throw new SQLException("Cannot calculate the count of records of table: " + table);
    }

    /**
     * Count query.
     *
     * @param schema the schema
     * @param table the table
     * @return the string
     */
    public String countQuery(String schema, String table) {
        String normalizeTableName = normalizeTableName(table);
        return new SelectBuilder(this).column("COUNT(*)")
                                      .from(quoteTableName(normalizeTableName))
                                      .schema(schema)
                                      .build();
    }

    /**
     * Quote table name.
     *
     * @param table the table
     * @return the string
     */
    public static String quoteTableName(String table) {
        table = normalizeTableName(table);
        String[] tokens = table.split("\\.");
        if (tokens.length == 1) {
            return "\"" + table + "\"";
        }
        if (tokens.length == 2) {
            return "\"" + tokens[0] + "\".\"" + tokens[1] + "\"";
        }
        return table;
    }

    /**
     * All.
     *
     * @param connection the connection
     * @param table the table
     * @return the result set
     * @throws SQLException the SQL exception
     */
    @Override
    public ResultSet all(Connection connection, String table) throws SQLException {
        String sql = allQuery(table);
        PreparedStatement statement = connection.prepareStatement(sql);
        return statement.executeQuery();
    }

    /**
     * All query.
     *
     * @param table the table
     * @return the string
     */
    @Override
    public String allQuery(String table) {
        return new SelectBuilder(this).column("*")
                                      .from(quoteTableName(table))
                                      .build();
    }

    /**
     * Count query.
     *
     * @param table the table
     * @return the string
     */
    @Override
    public String countQuery(String table) {
        return countQuery(null, table);
    }

    /**
     * Gets the database type.
     *
     * @param connection the connection
     * @return the database type
     */
    @Override
    public String getDatabaseType(Connection connection) {
        return DatabaseType.RDBMS.getName();
    }

    /**
     * Export data.
     *
     * @param connection the connection
     * @param table the table
     * @param output the output
     * @throws Exception the exception
     */
    @Override
    public void exportData(Connection connection, String table, OutputStream output) throws Exception {
        throw new SQLFeatureNotSupportedException();
    }

    /**
     * Import data.
     *
     * @param connection the connection
     * @param table the table
     * @param input the input
     * @throws Exception the exception
     */
    @Override
    public void importData(Connection connection, String table, InputStream input) throws Exception {
        throw new SQLFeatureNotSupportedException();
    }

    /**
     * Process SQL.
     *
     * @param dataSource the data source
     * @param schema the schema
     * @param is the is
     * @throws Exception the exception
     */
    @Override
    public void processSQL(DataSource dataSource, String schema, InputStream is, long fileSize) throws Exception {
        long processedSize = 0;
        long startTime = System.currentTimeMillis();
        logger.info("Import of SQL dump started");

        BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
        StringBuilder builder = new StringBuilder();

        boolean inSingleQuote = false;
        boolean inDoubleQuote = false;
        boolean escapeNextChar = false;
        int ch;

        Connection connection = null;

        int updatesCounter = 0;
        int maxUpdatesPerConnection = 1000;

        try {
            connection = dataSource.getConnection();

            while ((ch = reader.read()) != -1) {
                processedSize++;
                if (escapeNextChar) {
                    escapeNextChar = false;
                } else if (ch == '\\') {
                    escapeNextChar = true;
                } else if (ch == '\'' && !inDoubleQuote) {
                    inSingleQuote = !inSingleQuote;
                } else if (ch == '"' && !inSingleQuote) {
                    inDoubleQuote = !inDoubleQuote;
                }

                if (ch == ';' && !inSingleQuote && !inDoubleQuote && !escapeNextChar) {
                    executeUpdate(connection, builder.toString());
                    updatesCounter++;
                    if (updatesCounter >= maxUpdatesPerConnection) {
                        connection.close();
                        connection = dataSource.getConnection();
                        updatesCounter = 0;
                        logger.info(
                                "SQL dump processed " + String.format("%.2f", ((double) processedSize / (double) fileSize) * 100) + "%");
                    }
                    builder.setLength(0);
                } else {
                    builder.append((char) ch);
                }
            }
            if (builder.length() > 0) {
                executeUpdate(connection, builder.toString());
            }
        } catch (Exception e) {
            logger.warn("SQL dump partially processed " + "[" + processedSize + " / " + fileSize + "] "
                    + String.format("%.1f", ((double) processedSize / (double) fileSize) * 100) + " due to an exception for "
                    + (System.currentTimeMillis() - startTime) / 1000 + " seconds");
            logger.warn("Failed to process the following statement:\n" + builder);
            throw e;
        } finally {
            if (connection != null) {
                connection.close();
            }
        }
        reader.close();

        logger.info("SQL dump successfully processed for " + (System.currentTimeMillis() - startTime) / 1000 + " seconds");
    }

    /**
     * Execute update.
     *
     * @param connection the connection
     * @param sql the sql
     * @throws SQLException the SQL exception
     */
    private void executeUpdate(Connection connection, String sql) throws SQLException {
        if (sql.trim()
               .length() > 0) {
            PreparedStatement statement = connection.prepareStatement(sql);
            statement.executeUpdate();
        }
    }

}
