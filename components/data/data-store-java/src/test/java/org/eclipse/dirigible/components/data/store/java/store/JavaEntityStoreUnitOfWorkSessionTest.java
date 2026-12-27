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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.data.store.config.CurrentTenantIdentifierResolverImpl;
import org.eclipse.dirigible.components.data.store.config.MultiTenantConnectionProviderImpl;
import org.eclipse.dirigible.components.data.store.java.manager.JavaEntityManager;
import org.eclipse.dirigible.components.data.store.java.outbox.EventOutbox;
import org.eclipse.dirigible.components.data.store.java.repository.Criteria;
import org.eclipse.dirigible.components.database.DirigibleConnection;
import org.eclipse.dirigible.components.database.DirigibleDataSource;
import org.eclipse.dirigible.sdk.db.Column;
import org.eclipse.dirigible.sdk.db.Entity;
import org.eclipse.dirigible.sdk.db.GeneratedValue;
import org.eclipse.dirigible.sdk.db.GenerationType;
import org.eclipse.dirigible.sdk.db.Id;
import org.eclipse.dirigible.sdk.db.Table;
import org.h2.jdbcx.JdbcDataSource;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.event.service.spi.EventListenerRegistry;
import org.hibernate.event.spi.EventType;
import org.hibernate.event.spi.FlushEntityEventListener;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import jakarta.persistence.PessimisticLockException;

/**
 * A unit of work on a real H2 database: its session holds no row between two store calls (dirigible
 * #9478), and a block still reads what it wrote. Every flush compares every row the session holds
 * with the state it was read in, so a session that kept the unit's rows made each call of a long
 * unit cost as much as the unit had written so far.
 */
class JavaEntityStoreUnitOfWorkSessionTest {

    private static final int SHEETS = 40;

    private static final int LINES_PER_SHEET = 10;

    /** Held open so the in-memory database outlives every session. */
    private Connection keepAlive;

    private JavaEntityManager entityManager;

    private JavaEntityStore store;

    /** How many rows the flushes of the test compared with the state they were read in. */
    private final AtomicLong comparedRows = new AtomicLong();

    @BeforeEach
    void setUp() throws SQLException {
        JdbcDataSource h2 = new JdbcDataSource();
        h2.setURL("jdbc:h2:mem:unit-session-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        keepAlive = h2.getConnection();

        DirigibleDataSource dataSource = mock(DirigibleDataSource.class);
        when(dataSource.getConnection()).thenAnswer(invocation -> mock(DirigibleConnection.class, delegatesTo(h2.getConnection())));
        DataSourcesManager dataSourcesManager = mock(DataSourcesManager.class);
        when(dataSourcesManager.getDefaultDataSource()).thenReturn(dataSource);
        entityManager = new JavaEntityManager(dataSourcesManager, new MultiTenantConnectionProviderImpl(dataSourcesManager, dataSource),
                new CurrentTenantIdentifierResolverImpl(mock(TenantContext.class)));
        entityManager.register("test::" + Sheet.class.getName(), Sheet.class);
        entityManager.register("test::" + SheetView.class.getName(), SheetView.class);
        entityManager.register("test::" + Line.class.getName(), Line.class);
        FlushEntityEventListener counter = event -> comparedRows.incrementAndGet();
        entityManager.getSessionFactory()
                     .unwrap(SessionFactoryImplementor.class)
                     .getServiceRegistry()
                     .requireService(EventListenerRegistry.class)
                     .appendListeners(EventType.FLUSH_ENTITY, counter);

        store = new JavaEntityStore(entityManager, mock(EventOutbox.class));
    }

    @AfterEach
    void tearDown() throws SQLException {
        entityManager.destroy();
        keepAlive.close();
    }

    /**
     * One parent with its children and their lines, written as a scheduled generation writes them: a
     * lock and a read of the parent, the lines so far and the insert, for every line. The flushes
     * compare a bounded number of rows per call, not every row the unit has written.
     */
    @Test
    void theFlushesOfALongUnitDoNotCompareTheRowsItHasWritten() {
        int calls = store.inUnitOfWork(() -> {
            int made = 0;
            for (int s = 0; s < SHEETS; s++) {
                Sheet sheet = store.save(sheet("0"));
                made++;
                for (int l = 0; l < LINES_PER_SHEET; l++) {
                    assertTrue(store.lockForUpdate(Sheet.class, sheet.Id));
                    assertEquals(sheet.Id, store.findById(Sheet.class, sheet.Id).Id);
                    assertEquals(l, store.findAll(Line.class, Criteria.create()
                                                                      .eq("Sheet", sheet.Id))
                                         .size());
                    assertTrue(store.lockForShare(Sheet.class.getName(), sheet.Id));
                    store.save(line(sheet.Id, "8"));
                    made += 5;
                }
            }
            return made;
        });

        assertEquals(SHEETS * LINES_PER_SHEET, store.count(Line.class));
        // A call flushes at most what it read or wrote itself: here never more than a sheet's lines.
        // Holding the unit's rows, the same block compared about 400 000.
        assertTrue(comparedRows.get() <= (long) calls * LINES_PER_SHEET,
                "the flushes of " + calls + " store calls compared " + comparedRows.get() + " rows");
    }

    @Test
    void aBlockReadsTheRowsItWrote() {
        store.inUnitOfWork(() -> {
            Sheet sheet = store.save(sheet("1.50"));

            assertEquals(0, new BigDecimal("1.50").compareTo(store.findById(Sheet.class, sheet.Id).Hours));
            assertTrue(store.existsById(Sheet.class.getName(), sheet.Id));
            assertEquals(1, store.count(Sheet.class));

            sheet.Hours = new BigDecimal("2.50");
            store.update(sheet);
            assertEquals(0, new BigDecimal("2.50").compareTo(store.findById(Sheet.class, sheet.Id).Hours));

            // a targeted write is read back as the statement left it, not as an earlier read saw it
            assertEquals(1, store.updateProperties(Sheet.class, sheet.Id, Map.of("Hours", new BigDecimal("3.50"))));
            assertEquals(0, new BigDecimal("3.50").compareTo(store.findById(Sheet.class, sheet.Id).Hours));
            assertEquals(0, new BigDecimal("3.50").compareTo(store.totals(Sheet.class, Criteria.create(), List.of("Hours"), null)
                                                                  .sum("Hours")));

            store.deleteById(Sheet.class, sheet.Id);
            assertNull(store.findById(Sheet.class, sheet.Id));
            assertFalse(store.lockForUpdate(Sheet.class, sheet.Id));
            return null;
        });

        assertEquals(0, store.count(Sheet.class));
    }

    @Test
    void anUpdateOfARowTheBlockReadEarlierIsWritten() {
        Sheet stored = store.save(sheet("1"));

        store.inUnitOfWork(() -> {
            Sheet read = store.findById(Sheet.class, stored.Id);
            store.save(line(read.Id, "8"));
            read.Hours = new BigDecimal("8");
            return store.update(read);
        });

        assertEquals(0, new BigDecimal("8").compareTo(store.findById(Sheet.class, stored.Id).Hours));
        assertEquals(1, store.count(Line.class));
    }

    @Test
    void aFailedBlockLeavesNothingBehind() {
        assertThrows(IllegalStateException.class, () -> store.inUnitOfWork(() -> {
            Sheet sheet = store.save(sheet("1"));
            store.save(line(sheet.Id, "8"));
            store.findById(Sheet.class, sheet.Id);
            throw new IllegalStateException("refused");
        }));

        assertEquals(0, store.count(Sheet.class));
        assertEquals(0, store.count(Line.class));
    }

    @Test
    void aFailedNestedBlockTakesBackItsOwnRowsOnly() {
        store.inUnitOfWork(() -> {
            Sheet kept = store.save(sheet("1"));
            store.save(line(kept.Id, "8"));
            assertThrows(IllegalStateException.class, () -> store.inNestedUnitOfWork(() -> {
                Sheet refused = store.save(sheet("2"));
                store.save(line(refused.Id, "8"));
                kept.Hours = new BigDecimal("9");
                store.update(kept);
                throw new IllegalStateException("refused");
            }));

            assertEquals(1, store.count(Sheet.class));
            assertEquals(1, store.count(Line.class));
            assertEquals(0, BigDecimal.ONE.compareTo(store.findById(Sheet.class, kept.Id).Hours));
            store.save(line(kept.Id, "4"));
            return null;
        });

        assertEquals(1, store.count(Sheet.class));
        assertEquals(2, store.count(Line.class));
    }

    /**
     * A row lock lasts until the unit ends, so the unit that writes many children of one parent asks
     * the database for the parent's lock once (#9525); the weaker lock of the reference check is part
     * of it, the stronger one is not part of the weaker.
     */
    @Test
    void aRowTheUnitHoldsIsNotLockedAgain() {
        Integer id = store.save(sheet("1")).Id;

        store.inUnitOfWork(() -> {
            assertEquals(1, statementsOf(() -> assertTrue(store.lockForShare(Sheet.class.getName(), id))));
            assertEquals(0, statementsOf(() -> assertTrue(store.lockForShare(Sheet.class.getName(), id))));
            assertEquals(1, statementsOf(() -> assertTrue(store.lockForUpdate(Sheet.class, id))));
            assertEquals(0, statementsOf(() -> assertTrue(store.lockForUpdate(Sheet.class, Long.valueOf(id)))));
            assertEquals(0, statementsOf(() -> assertTrue(store.lockForShare(Sheet.class.getName(), id))));
            return null;
        });

        store.inUnitOfWork(() -> {
            assertEquals(1, statementsOf(() -> assertTrue(store.lockForUpdate(Sheet.class, id))), "the lock ended with its unit");
            return null;
        });
    }

    /** The lock of a row the unit deletes vouches for nothing: a later reference to it is refused. */
    @Test
    void aRowTheUnitDeletedIsNotFoundByItsLock() {
        Integer id = store.save(sheet("1")).Id;

        store.inUnitOfWork(() -> {
            assertTrue(store.lockForUpdate(Sheet.class, id));
            assertThrows(IllegalStateException.class, () -> store.inNestedUnitOfWork(() -> {
                store.deleteById(Sheet.class, id);
                assertFalse(store.lockForShare(Sheet.class.getName(), id));
                throw new IllegalStateException("refused");
            }));
            assertTrue(store.lockForShare(Sheet.class.getName(), id), "the refused block's delete was taken back");
            store.deleteById(Sheet.class, id);
            assertFalse(store.lockForShare(Sheet.class.getName(), id));
            assertFalse(store.lockForUpdate(Sheet.class, id));
            return null;
        });
    }

    /**
     * PostgreSQL gives back what was locked after a savepoint it rolls back to, so it is asked again.
     */
    @Test
    void aLockTakenByAFailedNestedBlockIsTakenAgain() {
        Integer before = store.save(sheet("1")).Id;
        Integer inside = store.save(sheet("2")).Id;

        store.inUnitOfWork(() -> {
            store.lockForUpdate(Sheet.class, before);
            assertThrows(IllegalStateException.class, () -> store.inNestedUnitOfWork(() -> {
                store.lockForUpdate(Sheet.class, inside);
                throw new IllegalStateException("refused");
            }));

            assertEquals(0, statementsOf(() -> store.lockForUpdate(Sheet.class, before)));
            assertEquals(1, statementsOf(() -> store.lockForUpdate(Sheet.class, inside)));
            return null;
        });
    }

    /**
     * A unit that writes many children of one parent reads the parent once (#9525): while it holds the
     * row's lock and has only inserted since, nothing can have changed the row.
     */
    @Test
    void aLockedRowIsReadOnceWhileTheUnitOnlyInserts() {
        Integer id = store.save(sheet("1")).Id;

        store.inUnitOfWork(() -> {
            assertEquals(2, statementsOf(() -> assertHours("1", id)), "the lock and the read");
            store.save(line(id, "8"));
            store.lockForShare(Sheet.class.getName(), id);
            assertEquals(0, statementsOf(() -> assertHours("1", id)));
            assertEquals(1, statementsOf(() -> store.findById(Sheet.class, id)), "any other read asks the database");
            return null;
        });

        store.inUnitOfWork(() -> {
            assertEquals(2, statementsOf(() -> assertHours("1", id)), "the row was the ended unit's");
            return null;
        });
    }

    /** Every way the unit itself can change the row, each followed by a guard's read of it. */
    @Test
    void aLockedRowIsReadAgainAfterTheUnitChangedIt() {
        Integer id = store.save(sheet("1")).Id;

        store.inUnitOfWork(() -> {
            assertHours("1", id);
            Sheet changed = store.findById(Sheet.class, id);
            changed.Hours = new BigDecimal("2");
            store.update(changed);
            assertHours("2", id);

            store.updateProperty(Sheet.class, id, "Hours", new BigDecimal("3"));
            assertHours("3", id);

            store.updateProperties(Sheet.class, id, Map.of("Hours", new BigDecimal("4")));
            assertHours("4", id);

            // the same table written through another entity mapped to it
            store.updateProperties(SheetView.class, id, Map.of("Hours", new BigDecimal("5")));
            assertHours("5", id);

            // a statement on the unit's own connection, as a document number is drawn
            store.join(connection -> {
                try (Statement statement = connection.createStatement()) {
                    return statement.executeUpdate("update UNIT_SHEET set HOURS = 6");
                }
            });
            assertHours("6", id);

            store.deleteById(Sheet.class, id);
            assertNull(store.lockAndFind(Sheet.class, id));
            return null;
        });
    }

    /**
     * The store runs no bulk statement: a query that writes is refused, so none can change a locked
     * row.
     */
    @Test
    void aQueryCannotChangeALockedRow() {
        Integer id = store.save(sheet("1")).Id;

        assertThrows(IllegalArgumentException.class, () -> store.inUnitOfWork(() -> {
            assertHours("1", id);
            return store.query(Sheet.class, "update UnitSheet set Hours = 7", Map.of());
        }));

        assertEquals(0, BigDecimal.ONE.compareTo(store.findById(Sheet.class, id).Hours));
    }

    /** What a failed nested block changed is taken back, and so is what it read of it. */
    @Test
    void aLockedRowIsReadAgainAfterANestedBlockWasTakenBack() {
        Integer id = store.save(sheet("1")).Id;

        store.inUnitOfWork(() -> {
            assertHours("1", id);
            assertThrows(IllegalStateException.class, () -> store.inNestedUnitOfWork(() -> {
                store.updateProperties(Sheet.class, id, Map.of("Hours", new BigDecimal("2")));
                assertHours("2", id);
                throw new IllegalStateException("refused");
            }));
            assertHours("1", id);
            return null;
        });
    }

    /** A read made before the lock may be out of date once the lock is granted: it is not reused. */
    @Test
    void aRowReadBeforeItWasLockedIsReadAgain() {
        Integer id = store.save(sheet("1")).Id;

        store.inUnitOfWork(() -> {
            assertEquals(0, BigDecimal.ONE.compareTo(store.findById(Sheet.class, id).Hours));
            CompletableFuture.runAsync(() -> store.updateProperties(Sheet.class, id, Map.of("Hours", new BigDecimal("2"))))
                             .join();
            assertHours("2", id);
            return null;
        });
    }

    @Test
    void aLockedRowIsHandedOutAsAnInstanceOfItsOwn() {
        Sheet stored = sheet("1");
        stored.Day = new Timestamp(1000);
        Integer id = store.save(stored).Id;

        store.inUnitOfWork(() -> {
            for (int i = 0; i < 3; i++) {
                Sheet read = store.lockAndFind(Sheet.class, id);
                assertEquals(1000, read.Day.getTime());
                assertHours("1", id);
                read.Hours = new BigDecimal("9");
                read.Day.setTime(9000);
            }
            return null;
        });
    }

    /**
     * A unit of many parents keeps the latest few, and reads an earlier one again when asked for it.
     */
    @Test
    void aUnitKeepsTheLatestLockedRowsOnly() {
        List<Integer> ids = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            ids.add(store.save(sheet(String.valueOf(i))).Id);
        }

        store.inUnitOfWork(() -> {
            for (int i = 0; i < 40; i++) {
                assertHours(String.valueOf(i), ids.get(i));
            }
            assertEquals(0, statementsOf(() -> assertHours("39", ids.get(39))));
            assertEquals(1, statementsOf(() -> assertHours("0", ids.get(0))), "read again, still under its lock");
            return null;
        });
    }

    @Test
    void aRowIsLockedAndReadInAUnitOnly() {
        Integer id = store.save(sheet("1")).Id;

        assertThrows(IllegalStateException.class, () -> store.lockAndFind(Sheet.class, id));
    }

    private void assertHours(String expected, Integer id) {
        assertEquals(0, new BigDecimal(expected).compareTo(store.lockAndFind(Sheet.class, id).Hours));
    }

    /** How many statements the calls prepare. */
    private long statementsOf(Runnable calls) {
        Statistics statistics = entityManager.getSessionFactory()
                                             .getStatistics();
        statistics.setStatisticsEnabled(true);
        long before = statistics.getPrepareStatementCount();
        calls.run();
        return statistics.getPrepareStatementCount() - before;
    }

    /**
     * A deadlock victim that is run again starts from the entities its caller handed over (#9618): the
     * rolled-back insert had already given the sheet its key and the block had filled its hours in, and
     * a second insert of a sheet that carries a key is refused as a detached one.
     */
    @Test
    void aRepeatedBlockStartsFromTheEntitiesAsTheyWereHandedOver() {
        Sheet sheet = new Sheet();
        Line line = line(null, "8");
        List<String> handedOver = new ArrayList<>();

        store.inUnitOfWorkRetryingDeadlock(sheet, () -> {
            handedOver.add(sheet.Id + " " + sheet.Hours + " " + line.Id);
            sheet.Hours = new BigDecimal(handedOver.size());
            line.Sheet = store.save(sheet).Id;
            store.save(line);
            if (handedOver.size() == 1) {
                throw new PessimisticLockException("deadlock", new SQLException("Deadlock detected", "40001"));
            }
            return null;
        });

        assertEquals(List.of("null null null", "null null null"), handedOver);
        assertEquals(1, store.count(Sheet.class));
        assertEquals(1, store.count(Line.class));
        assertEquals(0, new BigDecimal(2).compareTo(store.findById(Sheet.class, sheet.Id).Hours));
        assertEquals(sheet.Id, store.findById(Line.class, line.Id).Sheet);
    }

    /** The same when the repeating unit is the caller's and the entity's own only joins it. */
    @Test
    void anEntityHandedToAJoiningBlockIsPutBackToo() {
        Sheet sheet = new Sheet();
        List<String> handedOver = new ArrayList<>();

        store.inUnitOfWorkRetryingDeadlock(() -> store.inUnitOfWorkRetryingDeadlock(sheet, () -> {
            handedOver.add(sheet.Id + " " + sheet.Hours);
            sheet.Hours = new BigDecimal(handedOver.size());
            store.save(sheet);
            if (handedOver.size() == 1) {
                throw new PessimisticLockException("deadlock", new SQLException("Deadlock detected", "40001"));
            }
            return null;
        }));

        assertEquals(List.of("null null", "null null"), handedOver);
        assertEquals(1, store.count(Sheet.class));
    }

    private static Sheet sheet(String hours) {
        Sheet sheet = new Sheet();
        sheet.Hours = new BigDecimal(hours);
        return sheet;
    }

    private static Line line(Integer sheet, String hours) {
        Line line = new Line();
        line.Sheet = sheet;
        line.Hours = new BigDecimal(hours);
        return line;
    }

    @Entity(name = "UnitSheet")
    @Table(name = "UNIT_SHEET")
    public static class Sheet {

        @Id
        @GeneratedValue(strategy = GenerationType.IDENTITY)
        @Column(name = "ID")
        public Integer Id;

        @Column(name = "HOURS", precision = 10, scale = 2)
        public BigDecimal Hours;

        @Column(name = "SHEET_DAY")
        public Timestamp Day;
    }

    /** A second entity over the table of {@link Sheet}. */
    @Entity(name = "UnitSheetView")
    @Table(name = "UNIT_SHEET")
    public static class SheetView {

        @Id
        @GeneratedValue(strategy = GenerationType.IDENTITY)
        @Column(name = "ID")
        public Integer Id;

        @Column(name = "HOURS", precision = 10, scale = 2)
        public BigDecimal Hours;
    }

    @Entity(name = "UnitLine")
    @Table(name = "UNIT_LINE")
    public static class Line {

        @Id
        @GeneratedValue(strategy = GenerationType.IDENTITY)
        @Column(name = "ID")
        public Integer Id;

        @Column(name = "SHEET")
        public Integer Sheet;

        @Column(name = "HOURS", precision = 10, scale = 2)
        public BigDecimal Hours;
    }
}
