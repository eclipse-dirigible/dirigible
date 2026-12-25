/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.store.java.outbox;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.database.DirigibleDataSource;
import org.eclipse.dirigible.components.database.TenantSchemaTable;
import org.eclipse.dirigible.database.sql.DataType;
import org.eclipse.dirigible.database.sql.SqlFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Persistence for the event outbox. Like the per-tenant configuration table, every operation runs
 * against the default datasource, which inside a tenant execution scope is routed to that tenant's
 * schema — so a distinct DIRIGIBLE_EVENT_OUTBOX table lives in every tenant schema and no tenant
 * column is needed. The table is created on first use (create-if-absent).
 *
 * <p>
 * The insert deliberately takes a caller-supplied {@link Connection}: it is the connection of the
 * Hibernate session that is writing the entity row, so the event and the row share one transaction.
 * Every other operation opens its own connection.
 */
@Component
class EventOutboxStore implements TenantSchemaTable {

    private static final Logger LOGGER = LoggerFactory.getLogger(EventOutboxStore.class);

    /** Unquoted table name — used for metadata existence checks and by the DML builders. */
    static final String TABLE_NAME = "DIRIGIBLE_EVENT_OUTBOX";

    static final String COLUMN_ID = "EVENT_ID";
    static final String COLUMN_TOPIC = "EVENT_TOPIC";
    static final String COLUMN_PAYLOAD = "EVENT_PAYLOAD";
    static final String COLUMN_CREATED_AT = "EVENT_CREATED_AT";
    static final String COLUMN_ATTEMPTS = "EVENT_ATTEMPTS";
    static final String COLUMN_NEXT_ATTEMPT_AT = "EVENT_NEXT_ATTEMPT_AT";
    static final String COLUMN_ERROR = "EVENT_ERROR";
    static final String COLUMN_USER = "EVENT_USER";
    static final String COLUMN_LANGUAGE = "EVENT_LANGUAGE";

    /**
     * The width of {@link #COLUMN_LANGUAGE}: a BCP 47 tag as an {@code Accept-Language} range names it.
     * A longer one is not recorded, see {@code EventOutbox}.
     */
    static final int LANGUAGE_MAX_LENGTH = 35;

    /** Entries sent to the database in one batch. */
    private static final int INSERT_BATCH_SIZE = 100;

    private static final String LANGUAGE_LENGTH = "(" + LANGUAGE_MAX_LENGTH + ")";

    /** Quoted identifiers — used for DDL so the identifiers stay case-exact across dialects. */
    private static final String QUOTED_TABLE = quoted(TABLE_NAME);

    /**
     * Tenants whose outbox table is known to exist. The check is a database-metadata round trip, so it
     * is paid once per tenant per node rather than on every write.
     */
    private final Set<String> preparedTenants = ConcurrentHashMap.newKeySet();

    private final DataSourcesManager dataSourcesManager;

    private final TenantContext tenantContext;

    EventOutboxStore(DataSourcesManager dataSourcesManager, TenantContext tenantContext) {
        this.dataSourcesManager = dataSourcesManager;
        this.tenantContext = tenantContext;
    }

    /**
     * Makes sure the current tenant's outbox table exists, on a connection of its own so that no DDL
     * runs inside the business transaction the event will be recorded in.
     *
     * @throws SQLException if the table is missing and cannot be created
     */
    void prepare() throws SQLException {
        String tenant = currentTenantKey();
        if (preparedTenants.contains(tenant)) {
            return;
        }
        try (Connection connection = connection()) {
            ensureTable(connection);
        }
        preparedTenants.add(tenant);
    }

    @Override
    public String tableName() {
        return TABLE_NAME;
    }

    @Override
    public void ensureTable(Connection connection) throws SQLException {
        createTableIfAbsent(connection);
        addColumnsIfAbsent(connection);
    }

    /**
     * Records events on the given connection — the connection of the transaction that is writing the
     * entity rows — in batches of {@value #INSERT_BATCH_SIZE}.
     *
     * @param connection the transaction's connection
     * @param events the events to record, in the order they are to be delivered
     * @param nextAttemptAt when the relay may first take the entries over; the in-process dispatch that
     *        follows the commit owns them until then
     * @throws SQLException if an insert fails, which must fail the enclosing transaction
     */
    void insert(Connection connection, List<PendingEvent> events, Instant nextAttemptAt) throws SQLException {
        String sql = SqlFactory.getNative(connection)
                               .insert()
                               .into(TABLE_NAME)
                               .column(COLUMN_ID)
                               .column(COLUMN_TOPIC)
                               .column(COLUMN_PAYLOAD)
                               .column(COLUMN_CREATED_AT)
                               .column(COLUMN_ATTEMPTS)
                               .column(COLUMN_NEXT_ATTEMPT_AT)
                               .column(COLUMN_USER)
                               .column(COLUMN_LANGUAGE)
                               .build();
        Instant now = Instant.now();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            int batched = 0;
            for (int i = 0; i < events.size(); i++) {
                PendingEvent event = events.get(i);
                statement.setString(1, event.id());
                statement.setString(2, event.topic());
                statement.setString(3, event.payload());
                // A microsecond apart: the relay reads the entries in this column's order.
                statement.setTimestamp(4, Timestamp.from(now.plus(i, ChronoUnit.MICROS)));
                statement.setInt(5, event.attempts());
                statement.setTimestamp(6, dueAt(nextAttemptAt));
                statement.setString(7, event.user());
                statement.setString(8, event.language());
                statement.addBatch();
                batched++;
                if (batched == INSERT_BATCH_SIZE) {
                    statement.executeBatch();
                    batched = 0;
                }
            }
            if (batched > 0) {
                statement.executeBatch();
            }
        }
    }

    /**
     * Records one event on a connection of its own — the standalone variant for an announcement that is
     * deliberately decoupled from the write it is about (a deferred publish after a synchronous chain's
     * commit), where there is no enclosing transaction to join. The entry and whatever
     * {@code alongside} records commit together in one short transaction, or neither does.
     *
     * @param event the event to record
     * @param nextAttemptAt when the relay may first take the entry over
     * @param alongside more rows to record on the same connection, after the entry
     * @throws SQLException if the insert or {@code alongside} fails; nothing is then recorded
     */
    void insert(PendingEvent event, Instant nextAttemptAt, ConnectionWork alongside) throws SQLException {
        inTransaction(connection -> {
            insert(connection, List.of(event), nextAttemptAt);
            alongside.execute(connection);
            return null;
        });
    }

    /** Work done on the standalone insert's connection, inside its transaction. */
    @FunctionalInterface
    interface ConnectionWork {

        void execute(Connection connection) throws SQLException;
    }

    /**
     * @return true when the current tenant has an outbox table at all — a tenant that never wrote an
     *         entity has none, and the relay must not fail on it
     * @throws SQLException if the metadata lookup fails
     */
    boolean tableExists() throws SQLException {
        String tenant = currentTenantKey();
        if (preparedTenants.contains(tenant)) {
            return true;
        }
        try (Connection connection = connection()) {
            if (!SqlFactory.getNative(connection)
                           .existsTable(connection, TABLE_NAME)) {
                return false;
            }
            // The relay may be the first on this node to touch a table an earlier version created.
            addColumnsIfAbsent(connection);
        }
        preparedTenants.add(tenant);
        return true;
    }

    /**
     * Claims the oldest entries of the current tenant that are due for delivery. Claiming bumps their
     * attempt counter and pushes their next attempt to {@code claimedUntil}: should this instance die,
     * they are due again then.
     *
     * <p>
     * At most one instance holds entries of a tenant at a time, so two instances on one database
     * neither send an entry twice nor overtake each other. The claim is all or nothing: an entry
     * another instance claimed is no longer due, and when one of them is not, or that instance still
     * holds earlier ones, nothing is claimed here.
     *
     * @param now entries whose next attempt is at or before this moment are due
     * @param claimedUntil when the entries become due again unless they are cleared or released
     * @param limit the maximum number of entries to claim
     * @return the claimed entries in the order they are to be delivered; empty when nothing is due or
     *         another instance is delivering
     * @throws SQLException if the claim fails; nothing is then claimed
     */
    List<PendingEvent> claimDue(Instant now, Instant claimedUntil, int limit) throws SQLException {
        return inTransaction(connection -> {
            List<PendingEvent> due = findDue(connection, now, limit);
            if (due.isEmpty()) {
                return due;
            }
            if (claim(connection, due, now, claimedUntil) != due.size() || countClaimed(connection, now) != due.size()) {
                connection.rollback();
                LOGGER.debug("Another instance is delivering this tenant's events; leaving [{}] due entries to it.", due.size());
                return List.of();
            }
            return due.stream()
                      .map(PendingEvent::claimed)
                      .toList();
        });
    }

    private static List<PendingEvent> findDue(Connection connection, Instant now, int limit) throws SQLException {
        String sql = SqlFactory.getNative(connection)
                               .select()
                               .column("*")
                               .from(TABLE_NAME)
                               .where(COLUMN_NEXT_ATTEMPT_AT + " <= ?")
                               .order(COLUMN_CREATED_AT)
                               .order(COLUMN_ID)
                               .limit(limit)
                               .build();
        List<PendingEvent> due = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setTimestamp(1, Timestamp.from(now));
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    due.add(new PendingEvent(resultSet.getString(COLUMN_ID), resultSet.getString(COLUMN_TOPIC),
                            resultSet.getString(COLUMN_PAYLOAD), resultSet.getInt(COLUMN_ATTEMPTS), resultSet.getString(COLUMN_USER),
                            resultSet.getString(COLUMN_LANGUAGE)));
                }
            }
        }
        return due;
    }

    /**
     * Claims those of the entries that are still due; returns how many. One statement, because its
     * count is what decides, and not every driver counts the rows of a batch.
     */
    private static int claim(Connection connection, List<PendingEvent> due, Instant now, Instant claimedUntil) throws SQLException {
        // A claimed entry carries no error: that is what tells it from one that failed and waits.
        String sql = inDialect(connection,
                "UPDATE \"" + TABLE_NAME + "\" SET \"" + COLUMN_ATTEMPTS + "\" = \"" + COLUMN_ATTEMPTS + "\" + 1, \""
                        + COLUMN_NEXT_ATTEMPT_AT + "\" = ?, \"" + COLUMN_ERROR + "\" = NULL WHERE \"" + COLUMN_NEXT_ATTEMPT_AT
                        + "\" <= ? AND " + isOneOf(due));
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setTimestamp(1, dueAt(claimedUntil));
            statement.setTimestamp(2, Timestamp.from(now));
            setIds(statement, 3, due);
            return statement.executeUpdate();
        }
    }

    /**
     * When an entry is due, as the column can hold it. A database rounds a finer moment, possibly up:
     * an entry due now would then not be due yet for a reader whose clock still shows the same moment.
     */
    private static Timestamp dueAt(Instant moment) {
        return Timestamp.from(moment.truncatedTo(ChronoUnit.MICROS));
    }

    /**
     * Statements the builders cannot express: their conditions quote every word a dialect does not list
     * as a function, and not every dialect lists {@code IN} or {@code IS}.
     */
    private static String inDialect(Connection connection, String sql) {
        return sql.replace('"', SqlFactory.deriveDialect(connection)
                                          .getEscapeSymbol());
    }

    private static String isOneOf(List<PendingEvent> events) {
        return "\"" + COLUMN_ID + "\" IN (" + String.join(", ", Collections.nCopies(events.size(), "?")) + ")";
    }

    private static void setIds(PreparedStatement statement, int first, List<PendingEvent> events) throws SQLException {
        for (int i = 0; i < events.size(); i++) {
            statement.setString(first + i, events.get(i)
                                                 .id());
        }
    }

    /** How many entries are claimed and not yet due again, by this or by any other instance. */
    private static int countClaimed(Connection connection, Instant now) throws SQLException {
        String sql = inDialect(connection, "SELECT COUNT(*) FROM \"" + TABLE_NAME + "\" WHERE \"" + COLUMN_ATTEMPTS + "\" > 0 AND \""
                + COLUMN_NEXT_ATTEMPT_AT + "\" > ? AND \"" + COLUMN_ERROR + "\" IS NULL");
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setTimestamp(1, Timestamp.from(now));
            try (ResultSet resultSet = statement.executeQuery()) {
                resultSet.next();
                return resultSet.getInt(1);
            }
        }
    }

    /**
     * Gives back claimed entries whose delivery was not attempted: they are due at once, and the
     * attempt the claim counted is taken off again. An entry somebody else claimed since is left alone.
     *
     * @param claimed the entries, as {@link #claimDue} returned them
     * @param now the current moment
     * @throws SQLException if the update fails; the entries are then due when their claim runs out
     */
    void release(List<PendingEvent> claimed, Instant now) throws SQLException {
        if (claimed.isEmpty()) {
            return;
        }
        inTransaction(connection -> {
            String sql = SqlFactory.getNative(connection)
                                   .update()
                                   .table(TABLE_NAME)
                                   .set(COLUMN_ATTEMPTS, "?")
                                   .set(COLUMN_NEXT_ATTEMPT_AT, "?")
                                   .where(COLUMN_ID + " = ?")
                                   .where(COLUMN_ATTEMPTS + " = ?")
                                   .build();
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                for (PendingEvent event : claimed) {
                    statement.setInt(1, event.attempts() - 1);
                    statement.setTimestamp(2, dueAt(now));
                    statement.setString(3, event.id());
                    statement.setInt(4, event.attempts());
                    statement.addBatch();
                }
                return statement.executeBatch();
            }
        });
    }

    /**
     * Makes a claimed entry whose delivery failed due again, without waiting for its claim to run out.
     *
     * @param event the entry, as {@link #claimDue} returned it
     * @param now the current moment
     * @throws SQLException if the update fails; the entry is then due when its claim runs out
     */
    void retryNow(PendingEvent event, Instant now) throws SQLException {
        try (Connection connection = connection()) {
            String sql = SqlFactory.getNative(connection)
                                   .update()
                                   .table(TABLE_NAME)
                                   .set(COLUMN_NEXT_ATTEMPT_AT, "?")
                                   .where(COLUMN_ID + " = ?")
                                   .where(COLUMN_ATTEMPTS + " = ?")
                                   .build();
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setTimestamp(1, dueAt(now));
                statement.setString(2, event.id());
                statement.setInt(3, event.attempts());
                statement.executeUpdate();
            }
        }
    }

    /**
     * Drops delivered entries, all of them or none.
     *
     * @param delivered the entries
     * @throws SQLException if the delete fails
     */
    void delete(List<PendingEvent> delivered) throws SQLException {
        try (Connection connection = connection()) {
            String sql = inDialect(connection, "DELETE FROM \"" + TABLE_NAME + "\" WHERE " + isOneOf(delivered));
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                setIds(statement, 1, delivered);
                statement.executeUpdate();
            }
        }
    }

    /**
     * Records why the last delivery attempt failed, so an operator reading the table can tell.
     *
     * @param id the entry identifier
     * @param error the failure description; truncated to the column width
     * @throws SQLException if the update fails
     */
    void recordError(String id, String error) throws SQLException {
        try (Connection connection = connection()) {
            String sql = SqlFactory.getNative(connection)
                                   .update()
                                   .table(TABLE_NAME)
                                   .set(COLUMN_ERROR, "?")
                                   .where(COLUMN_ID + " = ?")
                                   .build();
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                String description = error == null ? "The broker gave no reason" : error;
                statement.setString(1, description.substring(0, Math.min(description.length(), 2000)));
                statement.setString(2, id);
                statement.executeUpdate();
            }
        }
    }

    /** Runs the work in a transaction of its own, rolled back when it fails. */
    private <R> R inTransaction(TransactionalWork<R> work) throws SQLException {
        try (Connection connection = connection()) {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                R result = work.execute(connection);
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException ex) {
                connection.rollback();
                throw ex;
            } finally {
                connection.setAutoCommit(autoCommit);
            }
        }
    }

    /** Work done inside a transaction of the store's own. */
    @FunctionalInterface
    private interface TransactionalWork<R> {

        R execute(Connection connection) throws SQLException;
    }

    private Connection connection() throws SQLException {
        DirigibleDataSource dataSource = dataSourcesManager.getDefaultDataSource();
        return dataSource.getConnection();
    }

    private String currentTenantKey() {
        return tenantContext.isNotInitialized() ? ""
                : tenantContext.getCurrentTenant()
                               .getId();
    }

    private void createTableIfAbsent(Connection connection) throws SQLException {
        if (SqlFactory.getNative(connection)
                      .existsTable(connection, TABLE_NAME)) {
            return;
        }
        String sql = SqlFactory.getNative(connection)
                               .create()
                               .table(QUOTED_TABLE)
                               .column(quoted(COLUMN_ID), DataType.VARCHAR, true, false, false, "(36)")
                               .column(quoted(COLUMN_TOPIC), DataType.VARCHAR, false, false, false, "(255)")
                               .column(quoted(COLUMN_PAYLOAD), DataType.CLOB, false, true, false)
                               .column(quoted(COLUMN_CREATED_AT), DataType.TIMESTAMP, false, false, false)
                               .column(quoted(COLUMN_ATTEMPTS), DataType.INTEGER, false, false, false)
                               .column(quoted(COLUMN_NEXT_ATTEMPT_AT), DataType.TIMESTAMP, false, false, false)
                               .column(quoted(COLUMN_ERROR), DataType.VARCHAR, false, true, false, "(2000)")
                               .column(quoted(COLUMN_USER), DataType.VARCHAR, false, true, false, "(255)")
                               .column(quoted(COLUMN_LANGUAGE), DataType.VARCHAR, false, true, false, LANGUAGE_LENGTH)
                               .build();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.executeUpdate();
            LOGGER.info("Created the event outbox table using sql [{}]", sql);
        } catch (SQLException ex) {
            // Another concurrent write may have created the table in the meantime; tolerate it.
            if (SqlFactory.getNative(connection)
                          .existsTable(connection, TABLE_NAME)) {
                LOGGER.debug("Event outbox table already exists after a concurrent creation.", ex);
                return;
            }
            throw ex;
        }
    }

    /**
     * Adds the columns a later version introduced to an outbox table created before them: the
     * {@link #COLUMN_USER} (#8228) and the {@link #COLUMN_LANGUAGE} (#8776). The entries already there
     * carry neither and are delivered without them, exactly as they were before.
     */
    private static void addColumnsIfAbsent(Connection connection) throws SQLException {
        addColumnIfAbsent(connection, COLUMN_USER, "(255)");
        addColumnIfAbsent(connection, COLUMN_LANGUAGE, LANGUAGE_LENGTH);
    }

    private static void addColumnIfAbsent(Connection connection, String column, String length) throws SQLException {
        if (hasColumn(connection, column)) {
            return;
        }
        String sql = SqlFactory.getNative(connection)
                               .alter()
                               .table(QUOTED_TABLE)
                               .add()
                               .column(quoted(column), DataType.VARCHAR, false, true, false, length)
                               .build();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.executeUpdate();
            LOGGER.info("Added the [{}] column to the event outbox table using sql [{}]", column, sql);
        } catch (SQLException ex) {
            // Another node may have added it in the meantime; tolerate it.
            if (hasColumn(connection, column)) {
                LOGGER.debug("Event outbox column [{}] already exists after a concurrent alteration.", column, ex);
                return;
            }
            throw ex;
        }
    }

    /**
     * Probes the column with a query rather than the metadata, which would also see the outbox tables
     * of the other tenants' schemas: an unqualified name resolves exactly as every other statement here
     * resolves it.
     */
    private static boolean hasColumn(Connection connection, String column) {
        String sql = "SELECT " + quoted(column) + " FROM " + QUOTED_TABLE + " WHERE 1 = 0";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.executeQuery()
                     .close();
            return true;
        } catch (SQLException missing) {
            LOGGER.debug("The event outbox table has no [{}] column yet.", column, missing);
            return false;
        }
    }

    private static String quoted(String identifier) {
        return "\"" + identifier + "\"";
    }

}
