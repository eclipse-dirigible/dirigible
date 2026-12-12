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

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.base.http.request.RequestIds;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.jpa.vendor.HibernateJpaDialect;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.classic.util.LogbackMDCAdapter;
import ch.qos.logback.core.Appender;
import ch.qos.logback.core.joran.spi.JoranException;
import ch.qos.logback.core.read.ListAppender;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * dirigible #9219: a fault caused by a statement the database refused is logged with its stack
 * trace, and neither the trace nor the line that quotes it carries the driver's message, which
 * quotes the refused value - not even where Hibernate's and Spring's exceptions repeat it.
 */
class JdbcErrorThrowableConverterTest {

    private static final String REFUSED = "ann@example.com";

    private static final String POSTGRESQL_DUPLICATE = "ERROR: duplicate key value violates unique constraint \"member_email_key\"\n"
            + "  Detail: Key (\"EMAIL\")=(" + REFUSED + ") already exists.";

    /** Registered and used as in logback.xml. */
    private static final String CONFIGURATION = """
            <configuration packagingData="true">
                <conversionRule conversionWord="redactedMsg"
                                class="org.eclipse.dirigible.components.base.logging.JdbcErrorMessageConverter"/>
                <conversionRule conversionWord="redactedEx"
                                class="org.eclipse.dirigible.components.base.logging.JdbcErrorThrowableConverter"/>
                <appender name="FILE" class="ch.qos.logback.core.FileAppender">
                    <file>${LOG_FILE}</file>
                    <encoder>
                        <pattern>%level %logger [%file:%line] %redactedMsg%n%redactedEx</pattern>
                    </encoder>
                </appender>
                <root level="DEBUG">
                    <appender-ref ref="FILE"/>
                </root>
            </configuration>
            """;

    @TempDir
    Path folder;

    private final LoggerContext context = new LoggerContext();

    private Path log;

    @BeforeEach
    void configure() throws JoranException {
        context.setMDCAdapter(new LogbackMDCAdapter());
        log = folder.resolve("dirigible.log");
        context.putProperty("LOG_FILE", log.toString());
        JoranConfigurator configurator = new JoranConfigurator();
        configurator.setContext(context);
        configurator.doConfigure(new ByteArrayInputStream(CONFIGURATION.getBytes(UTF_8)));
    }

    @AfterEach
    void release() {
        context.stop();
    }

    @Test
    void aFaultOfARefusedStatementIsLoggedWithoutTheRefusedValue() throws IOException {
        ConstraintViolationException failure = refusedInsert();
        DataAccessException translated = new HibernateJpaDialect().translateExceptionIfPossible(failure);
        assertTrue(translated instanceof DataIntegrityViolationException, String.valueOf(translated));

        // as the controller runtime and the error page log a fault
        context.getLogger("org.eclipse.dirigible.engine.java.controller.ControllerInvoker")
               .error("Controller [{}#{}] threw: {}", "app.Members", "create", failure.getMessage(), failure);
        context.getLogger("org.eclipse.dirigible.components.base.http.request.PlatformErrorAttributes")
               .error("Request [{}] to [{}] failed", "r-9219", "/services/data/members", translated);

        String written = written();
        assertFalse(written.contains(REFUSED), "the refused value reached the log:\n" + written);
        assertTrue(written.contains("Controller [app.Members#create] threw: could not execute statement [JDBC error [23505], "
                + "SQLState [23505]: integrity constraint violation [PUBLIC."), written);
        assertTrue(written.contains("PUBLIC.PERSON(EMAIL"), "the violated key is named:\n" + written);
        assertTrue(written.contains(DataIntegrityViolationException.class.getName() + ": could not execute statement [JDBC error"),
                written);
        assertTrue(written.contains("Caused by: " + ConstraintViolationException.class.getName() + ": could not execute statement"),
                written);
        assertTrue(written.contains("Caused by: org.h2.jdbc.JdbcSQLIntegrityConstraintViolationException: JDBC error [23505]"), written);
        assertTrue(written.contains("\tat org.eclipse.dirigible.components.base.logging.JdbcErrorThrowableConverterTest.insert("),
                "the stack trace is still logged:\n" + written);
    }

    @Test
    void thePostgreSqlDetailIsNotLoggedWhereverTheChainQuotesIt() throws IOException {
        SQLException duplicate = new SQLException(POSTGRESQL_DUPLICATE, "23505", 0);
        RuntimeException hibernate = new RuntimeException(
                "could not execute statement [" + POSTGRESQL_DUPLICATE + "] [insert into member (email) values (?)]", duplicate);
        RuntimeException outer = new RuntimeException(hibernate);

        context.getLogger("app.members")
               .error("Saving a member failed: {}", outer.getMessage(), outer);

        String written = written();
        assertFalse(written.contains(REFUSED), written);
        assertTrue(written.contains("Saving a member failed: java.lang.RuntimeException: could not execute statement [JDBC error [0], "
                + "SQLState [23505]: integrity constraint violation [duplicate key value violates unique constraint "
                + "\"member_email_key\"] - the driver's message is not logged, it quotes the refused data] "
                + "[insert into member (email) values (?)]"), written);
        assertTrue(written.contains("Caused by: java.sql.SQLException: JDBC error [0], SQLState [23505]"), written);
    }

    @Test
    void everyErrorAboutTheDataOfTheChainIsLeftOut() throws IOException {
        SQLException batch =
                new SQLException("Batch entry 0 insert into member (email,id) values (('" + REFUSED + "'),(2)) was aborted", "23505", 0);
        batch.setNextException(new SQLException(POSTGRESQL_DUPLICATE, "23505", 0));
        RuntimeException failure = new RuntimeException("Import failed", batch);
        failure.addSuppressed(
                new SQLException("Value too long for column \"EMAIL CHARACTER VARYING(5)\": \"'" + REFUSED + "' (15)\"", "22001", 22001));

        context.getLogger("org.eclipse.dirigible.components.data.csvim")
               .warn("Import failed", failure);

        String written = written();
        assertFalse(written.contains(REFUSED), written);
        assertTrue(written.contains("Suppressed: java.sql.SQLException: JDBC error [22001], SQLState [22001]: data exception"), written);
        assertTrue(written.contains("Caused by: java.sql.SQLException: JDBC error [0], SQLState [23505]: integrity constraint violation"),
                written);
    }

    @Test
    void anErrorThatIsNotAboutTheDataKeepsItsMessage() throws IOException {
        String missing = "Table \"MEMBERS\" not found; SQL statement:\nselect * from MEMBERS [42102-232]";
        RuntimeException failure =
                new RuntimeException("could not prepare statement [" + missing + "]", new SQLException(missing, "42S02", 42102));

        context.getLogger("app.members")
               .error("Listing members failed: {}", failure.getMessage(), failure);

        String written = written();
        assertTrue(written.contains("Listing members failed: could not prepare statement [" + missing + "]"), written);
        assertTrue(written.contains("Caused by: java.sql.SQLException: " + missing), written);
    }

    @Test
    void theLinesKeptForAnIssueReportHaveNoRefusedValue() {
        SQLException duplicate = new SQLException(POSTGRESQL_DUPLICATE, "23505", 0);
        RuntimeException failure = new RuntimeException("could not execute statement [" + POSTGRESQL_DUPLICATE + "]", duplicate);
        Logger logger = context.getLogger("app.members");
        LoggingEvent event = new LoggingEvent(Logger.class.getName(), logger, Level.ERROR, "Saving a member failed: {}", failure,
                new Object[] {failure.getMessage()});
        String requestId = "r-9219-" + System.nanoTime();
        event.setMDCPropertyMap(Map.of(RequestIds.MDC_KEY, requestId));
        RequestLogAppender appender = new RequestLogAppender();
        appender.setContext(context);
        appender.start();

        appender.doAppend(event);

        List<RequestLogBuffer.Line> lines = RequestLogBuffer.get()
                                                            .excerpt(List.of(requestId), null, null);
        assertEquals(1, lines.size(), lines.toString());
        String kept = lines.get(0)
                           .message();
        assertFalse(kept.contains(REFUSED), kept);
        assertTrue(kept.startsWith("Saving a member failed: could not execute statement [JDBC error [0], SQLState [23505]"), kept);
        assertTrue(kept.contains("\nCaused by: java.sql.SQLException: JDBC error [0], SQLState [23505]"), kept);
    }

    /**
     * dirigible #9317: a refused {@code DatabaseFacade} call is logged with its throwable, so the line
     * and its trace are written as any other fault's - without the driver's message.
     */
    @Test
    void aRefusedCallOfTheLoggingExecutorIsLoggedWithItsThrowableAndWithoutTheRefusedValue() throws IOException {
        ConstraintViolationException failure = refusedInsert();
        Logger executor = (Logger) LoggerFactory.getLogger(LoggingExecutor.class);
        ListAppender<ILoggingEvent> logged = new ListAppender<>();
        logged.start();
        executor.addAppender(logged);
        try {
            assertSame(failure,
                    assertThrows(ConstraintViolationException.class, () -> LoggingExecutor.executeNoResultWithException(null, () -> {
                        throw failure;
                    })));
            assertSame(failure, assertThrows(ConstraintViolationException.class, () -> LoggingExecutor.executeWithException(null, () -> {
                throw failure;
            })));
            assertSame(failure, assertThrows(ConstraintViolationException.class, () -> LoggingExecutor.executeWithoutException(() -> {
                throw failure;
            })));
        } finally {
            executor.detachAppender(logged);
        }
        assertEquals(3, logged.list.size(), logged.list.toString());

        // written as logback.xml writes them
        Appender<ILoggingEvent> file = context.getLogger(Logger.ROOT_LOGGER_NAME)
                                              .getAppender("FILE");
        logged.list.forEach(file::doAppend);

        String written = written();
        assertFalse(written.contains(REFUSED), "the refused value reached the log:\n" + written);
        assertEquals(3, written.split("Failed to execute a code \\[", -1).length - 1, written);
        assertEquals(3, written.split(
                "Caused by: org\\.h2\\.jdbc\\.JdbcSQLIntegrityConstraintViolationException: JDBC error \\[23505\\], SQLState \\[23505\\]",
                -1).length - 1, written);
        assertTrue(written.contains("\tat org.eclipse.dirigible.components.base.logging.JdbcErrorThrowableConverterTest.insert("),
                "the stack trace is logged:\n" + written);
    }

    private String written() throws IOException {
        context.stop();
        return Files.readString(log, UTF_8);
    }

    private static ConstraintViolationException refusedInsert() {
        Configuration configuration = new Configuration().addAnnotatedClass(Person.class)
                                                         .setProperty("hibernate.connection.url",
                                                                 "jdbc:h2:mem:jdbc-error-throwable;DB_CLOSE_DELAY=-1")
                                                         .setProperty("hibernate.hbm2ddl.auto", "create-drop");
        try (SessionFactory sessionFactory = configuration.buildSessionFactory()) {
            insert(sessionFactory);
            return assertThrows(ConstraintViolationException.class, () -> insert(sessionFactory));
        }
    }

    private static void insert(SessionFactory sessionFactory) {
        try (Session session = sessionFactory.openSession()) {
            session.beginTransaction();
            try {
                Person person = new Person();
                person.email = REFUSED;
                session.persist(person);
                session.getTransaction()
                       .commit();
            } catch (RuntimeException e) {
                session.getTransaction()
                       .rollback();
                throw e;
            }
        }
    }

    /** A record whose primary key is personal data. */
    @Entity
    @Table(name = "PERSON")
    static class Person {

        @Id
        @Column(name = "EMAIL")
        String email;
    }
}
