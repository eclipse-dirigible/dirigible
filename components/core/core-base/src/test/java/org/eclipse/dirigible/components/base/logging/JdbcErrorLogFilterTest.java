/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.base.logging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.util.List;

import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import ch.qos.logback.core.spi.FilterReply;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * dirigible #9198: a statement the database refuses is reported in the log with its error code, its
 * SQLState and the constraint it violated - never with the value it refused, which for a member's
 * record is a person's e-mail.
 */
class JdbcErrorLogFilterTest {

    private static final String REFUSED = "ann@example.com";

    private static final String POSTGRESQL_DUPLICATE = "ERROR: duplicate key value violates unique constraint \"member_email_key\"\n"
            + "  Detail: Key (\"EMAIL\")=(" + REFUSED + ") already exists.";

    private static final String POSTGRESQL_NOT_NULL = "ERROR: null value in column \"NAME\" of relation \"member\" violates not-null "
            + "constraint\n  Detail: Failing row contains (7, " + REFUSED + ", null).";

    private static final String H2_FOREIGN_KEY =
            "Referential integrity constraint violation: \"MEMBER_FK: PUBLIC.MEMBER FOREIGN KEY(EMAIL) "
                    + "REFERENCES PUBLIC.PERSON(EMAIL) ('" + REFUSED
                    + "')\"; SQL statement:\ninsert into MEMBER (EMAIL,ID) values (?,?) [23506-232]";

    private final LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
    private final Logger hibernateLog = context.getLogger(JdbcErrorLogFilter.HIBERNATE_JDBC_ERROR_LOGGER);
    private final Logger filterLog = context.getLogger(JdbcErrorLogFilter.class);
    private final JdbcErrorLogFilter filter = new JdbcErrorLogFilter();
    private final ListAppender<ILoggingEvent> logged = new ListAppender<>();

    @BeforeEach
    void capture() {
        filter.setContext(context);
        filter.start();
        context.addTurboFilter(filter);
        logged.setContext(context);
        logged.start();
        hibernateLog.addAppender(logged);
        filterLog.addAppender(logged);
    }

    @AfterEach
    void release() {
        hibernateLog.detachAppender(logged);
        filterLog.detachAppender(logged);
        context.getTurboFilterList()
               .remove(filter);
    }

    @Test
    void aUniqueKeyViolationIsReportedWithoutTheRefusedValue() {
        Configuration configuration = new Configuration().addAnnotatedClass(Member.class)
                                                         .setProperty("hibernate.connection.url",
                                                                 "jdbc:h2:mem:jdbc-error-log;DB_CLOSE_DELAY=-1")
                                                         .setProperty("hibernate.hbm2ddl.auto", "create-drop");
        try (SessionFactory sessionFactory = configuration.buildSessionFactory()) {
            insert(sessionFactory, 1L);
            assertThrows(ConstraintViolationException.class, () -> insert(sessionFactory, 2L));
        }

        assertFalse(lines().toString()
                           .contains(REFUSED),
                "the refused value reached the log: " + lines());
        assertEquals(1, lines().size(), "one line per error: " + lines());
        String line = lines().get(0);
        assertTrue(line.contains("SQLState [23505]") && line.contains("integrity constraint violation"), line);
        assertTrue(line.contains("PUBLIC.MEMBER(EMAIL"), "the violated key is named: " + line);
        assertEquals(Level.WARN, logged.list.get(0)
                                            .getLevel());
        assertEquals(JdbcErrorLogFilter.class.getName(), logged.list.get(0)
                                                                    .getLoggerName());
    }

    @Test
    void thePostgreSqlDetailLineIsNotLogged() {
        report(new SQLException(POSTGRESQL_DUPLICATE, "23505", 0));
        report(new SQLException(POSTGRESQL_NOT_NULL, "23502", 0));

        assertFalse(lines().toString()
                           .contains(REFUSED),
                lines().toString());
        assertTrue(lines().get(0)
                          .contains("[duplicate key value violates unique constraint \"member_email_key\"]"),
                lines().toString());
        assertTrue(lines().get(1)
                          .contains("[null value in column \"NAME\" of relation \"member\" violates not-null constraint]"),
                lines().toString());
    }

    @Test
    void aMessageOfAnUnknownShapeNamesNoConstraint() {
        report(new SQLException("Duplicate entry '" + REFUSED + "' for key 'member.email'", "23000", 1062));
        report(new SQLException(H2_FOREIGN_KEY, "23506", 23506));
        report(new SQLException("Value too long for column \"EMAIL CHARACTER VARYING(5)\": \"'" + REFUSED + "' (15)\"", "22001", 22001));

        assertFalse(lines().toString()
                           .contains(REFUSED),
                lines().toString());
        assertEquals(List.of(
                "JDBC error [1062], SQLState [23000]: integrity constraint violation - the driver's message is not logged, it quotes the refused data",
                "JDBC error [23506], SQLState [23506]: integrity constraint violation - the driver's message is not logged, it quotes the refused data",
                "JDBC error [22001], SQLState [22001]: data exception - the driver's message is not logged, it quotes the refused data"),
                lines());
    }

    @Test
    void everyErrorOfAChainIsReported() {
        SQLException batch =
                new SQLException("Batch entry 0 insert into member (email,id) values (('" + REFUSED + "'),(2)) was aborted", "23505", 0);
        batch.setNextException(new SQLException(POSTGRESQL_DUPLICATE, "23505", 0));

        report(batch);

        assertEquals(2, lines().size(), lines().toString());
        assertFalse(lines().toString()
                           .contains(REFUSED),
                lines().toString());
    }

    @Test
    void anErrorThatIsNotAboutTheDataKeepsItsMessage() {
        report(new SQLException("Table \"MEMBERS\" not found; SQL statement:\nselect * from MEMBERS [42102-232]", "42S02", 42102));

        assertEquals(List.of("JDBC error [42102], SQLState [42S02]: Table \"MEMBERS\" not found; SQL statement:\n"
                + "select * from MEMBERS [42102-232]"), lines());
    }

    @Test
    void hibernatesOwnLinesAreDroppedAndOtherLoggersAreLeftAlone() {
        assertEquals(FilterReply.DENY, filter.decide(null, hibernateLog, Level.WARN, null, null, null));
        assertEquals(FilterReply.DENY, filter.decide(null, hibernateLog, Level.WARN, POSTGRESQL_DUPLICATE, null, null));
        assertEquals(FilterReply.ACCEPT, filter.decide(null, hibernateLog, Level.DEBUG, null, null, null));
        assertEquals(FilterReply.NEUTRAL, filter.decide(null, hibernateLog, Level.ERROR, "text", null, null));
        assertEquals(FilterReply.NEUTRAL, filter.decide(null, filterLog, Level.WARN, "text", null, null));
        assertEquals(FilterReply.NEUTRAL,
                filter.decide(null, filterLog, Level.DEBUG, "text", null, new SQLException(POSTGRESQL_DUPLICATE, "23505")));
        assertTrue(lines().isEmpty(), lines().toString());
    }

    private void report(SQLException failure) {
        assertEquals(FilterReply.DENY, filter.decide(null, hibernateLog, Level.DEBUG, "could not execute statement", null, failure));
    }

    private List<String> lines() {
        return logged.list.stream()
                          .map(ILoggingEvent::getFormattedMessage)
                          .toList();
    }

    private static void insert(SessionFactory sessionFactory, long id) {
        try (Session session = sessionFactory.openSession()) {
            session.beginTransaction();
            try {
                Member member = new Member();
                member.id = id;
                member.email = REFUSED;
                session.persist(member);
                session.getTransaction()
                       .commit();
            } catch (RuntimeException e) {
                session.getTransaction()
                       .rollback();
                throw e;
            }
        }
    }

    /** A record with a unique key holding personal data. */
    @Entity
    @Table(name = "MEMBER")
    static class Member {

        @Id
        @Column(name = "ID")
        Long id;

        @Column(name = "EMAIL", unique = true)
        String email;
    }
}
