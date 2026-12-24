/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package com.zaxxer.hikari.pool;

import com.zaxxer.hikari.util.ConcurrentBag;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@Component
public class LeakedConnectionsDoctor {

    public static final int INITIAL_DELAY = 30;
    private static final Logger LOGGER = LoggerFactory.getLogger(LeakedConnectionsDoctor.class);
    private static final long MAX_IN_USE_MILLIS =
            TimeUnit.SECONDS.toMillis(DirigibleConfig.LEAKED_CONNECTIONS_MAX_IN_USE_SECONDS.getIntValue());
    // registered from every thread that borrows a connection while the check thread iterates - the
    // weakly consistent iteration of a concurrent set never throws ConcurrentModificationException
    private static final Set<InUseConnectionEntry> IN_USE_CONNECTIONS = ConcurrentHashMap.newKeySet();

    public static void init() {
        ScheduledExecutorService executor = Executors.newScheduledThreadPool(1);

        LOGGER.info("Scheduling check for leaked connection with initial delay of [{}] seconds and interval [{}] seconds.", INITIAL_DELAY,
                DirigibleConfig.LEAKED_CONNECTIONS_CHECK_INTERVAL_SECONDS.getIntValue());
        executor.scheduleAtFixedRate(LeakedConnectionsDoctor::checkForLeakedConnections, INITIAL_DELAY,
                DirigibleConfig.LEAKED_CONNECTIONS_CHECK_INTERVAL_SECONDS.getIntValue(), TimeUnit.SECONDS);

        Runtime.getRuntime()
               .addShutdownHook(new Thread(() -> {
                   executor.shutdown();
                   try {
                       executor.awaitTermination(5, TimeUnit.SECONDS);
                   } catch (InterruptedException ex) {
                       LOGGER.warn("Failed to await for termination", ex);
                   } finally {
                       if (!executor.isTerminated()) {
                           executor.shutdownNow();
                       }
                   }
               }));
    }

    private static void checkForLeakedConnections() {
        try {
            closeLeakedConnections(MAX_IN_USE_MILLIS);
        } catch (Throwable ex) {
            // a scheduled task that throws is never executed again and the executor reports nothing,
            // so every connection registered from then on would be retained until the heap is exhausted
            LOGGER.error("Failed to check for leaked connections. Will retry on the next scheduled execution.", ex);
        }
    }

    /**
     * Closes the borrowed connections nothing was executed on and no row was read from for longer than
     * the limit. A connection that is executing or reading, or was within the limit, is in use however
     * long ago it was borrowed: closing it rolls back the transaction of its borrower (#9653) or cuts
     * the result it reads (#9689).
     *
     * @param maxIdleMillis the limit
     */
    static void closeLeakedConnections(long maxIdleMillis) {
        LOGGER.debug("Checking [{}] registered connections for leaks...", IN_USE_CONNECTIONS.size());

        for (InUseConnectionEntry entry : IN_USE_CONNECTIONS) {
            if (isClosed(entry.getConnection())) {
                LOGGER.debug("Connection [{}] borrowed at [{}] is closed. Will be removed from the list.", entry.getConnection(),
                        entry.getBorrowedAt());
                IN_USE_CONNECTIONS.remove(entry);
                continue;
            }

            if (entry.getConnection() instanceof HikariProxyConnection hikariProxyConnection
                    && isInUse(hikariProxyConnection.getPoolEntry())
                    && (isNotBorrowedSinceRegistered(hikariProxyConnection.getPoolEntry(), entry)
                            && isNotAccessedSinceRegistered(hikariProxyConnection.getPoolEntry(), entry))) {

                if (entry.getActivity()
                         .isIdleLongerThan(maxIdleMillis)) {
                    closeLeakedEntry(entry, hikariProxyConnection, maxIdleMillis);
                    IN_USE_CONNECTIONS.remove(entry);
                } else {
                    LOGGER.debug(
                            "Connection [{}] borrowed at [{}] was used within the last [{}] millis. Will check it on the next execution.",
                            entry.getConnection(), entry.getBorrowedAt(), maxIdleMillis);
                }
            } else {
                IN_USE_CONNECTIONS.remove(entry);
            }
        }
    }

    private static void closeLeakedEntry(InUseConnectionEntry entry, HikariProxyConnection hikariProxyConnection, long maxIdleMillis) {
        try {
            LOGGER.warn(
                    "Found leaked connection [{}] borrowed at [{}]: it was not returned, and nothing was executed on it and no row was read for more than [{}] millis (DIRIGIBLE_LEAKED_CONNECTIONS_MAX_IN_USE_SECONDS). Will be closed.",
                    entry.getConnection(), entry.getBorrowedAt(), maxIdleMillis);
            entry.getConnection()
                 .close();
            hikariProxyConnection.getPoolEntry()
                                 .evict("The connection is leaked since it is in state IN_USE, and nothing was executed on it and no row was read for more than ["
                                         + maxIdleMillis + "] millis.");
            LOGGER.debug("Leaked connection [{}] borrowed at [{}] was closed", entry.getConnection(), entry.getBorrowedAt());
        } catch (RuntimeException | SQLException ex) {
            LOGGER.warn("Failed to close connection [{}] which was borrowed at [{}]", entry.getConnection(), entry.getBorrowedAt(), ex);
        }
    }

    private static boolean isNotAccessedSinceRegistered(PoolEntry poolEntry, InUseConnectionEntry entry) {
        return poolEntry.lastAccessed <= entry.getBorrowedAt();

    }

    private static boolean isInUse(PoolEntry poolEntry) {
        return poolEntry.getState() == ConcurrentBag.IConcurrentBagEntry.STATE_IN_USE;
    }

    private static boolean isNotBorrowedSinceRegistered(PoolEntry poolEntry, InUseConnectionEntry entry) {
        return poolEntry.lastBorrowed <= entry.getBorrowedAt();
    }

    private static boolean isClosed(Connection connection) {
        try {
            return connection.isClosed();
        } catch (SQLException e) {
            LOGGER.warn("Connection [{}] cannot be checked for isClosed. Will consider it is closed.", connection, e);
            return true;
        }
    }

    /**
     * Registers a borrowed connection for the check.
     *
     * @param connection the borrowed connection
     * @return the activity the borrower has to report what it executes to
     */
    public static ConnectionActivity registerConnection(Connection connection) {
        InUseConnectionEntry entry = new InUseConnectionEntry(connection);
        IN_USE_CONNECTIONS.add(entry);
        return entry.getActivity();
    }

    /**
     * Forgets a connection that was returned to the pool, so that it is not retained until the next
     * check.
     *
     * @param connection the connection registered by {@link #registerConnection(Connection)}
     */
    public static void unregisterConnection(Connection connection) {
        IN_USE_CONNECTIONS.remove(new InUseConnectionEntry(connection));
    }

    static boolean isRegistered(Connection connection) {
        return IN_USE_CONNECTIONS.contains(new InUseConnectionEntry(connection));
    }
}
