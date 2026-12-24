/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.eclipse.dirigible.components.base.refusal.RefusalMessages;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.engine.mcp.ToolProposer.Answer;
import org.eclipse.dirigible.components.engine.mcp.administration.McpCall;
import org.eclipse.dirigible.components.engine.mcp.administration.McpCallLimits;
import org.eclipse.dirigible.components.engine.mcp.administration.McpCallRecord;
import org.eclipse.dirigible.components.engine.mcp.administration.McpCaller;
import org.eclipse.dirigible.components.engine.mcp.administration.McpTenantAccessService;
import org.eclipse.dirigible.components.engine.mcp.proposal.McpProposal;
import org.eclipse.dirigible.components.engine.mcp.proposal.McpProposalRepository;
import org.eclipse.dirigible.components.engine.mcp.proposal.McpProposals;
import org.eclipse.dirigible.components.engine.mcp.proposal.McpProposals.Dismissal;
import org.eclipse.dirigible.engine.java.component.ComponentContainer;
import org.eclipse.dirigible.engine.java.controller.ControllerClassConsumer;
import org.eclipse.dirigible.engine.java.controller.ControllerRouter;
import org.eclipse.dirigible.engine.java.controller.RouteMatch;
import org.eclipse.dirigible.engine.java.runtime.ClientBeansHolder;
import org.eclipse.dirigible.engine.java.spi.LoadedClass;
import org.eclipse.dirigible.sdk.http.Body;
import org.eclipse.dirigible.sdk.http.Controller;
import org.eclipse.dirigible.sdk.http.Post;
import org.eclipse.dirigible.sdk.mcp.Tool;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactoryBean;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.DefaultTransactionStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;

/**
 * What becomes of a proposal around the one call of its operation, on a real database whose commits
 * can be made to fail: the application commits in its own database, so the proposal must never wait
 * again once the operation may have written.
 */
class ProposalConfirmationTest {

    private static final String TENANT = "tenant-1";

    private static final String CLERK = "clerk";

    private static final AtomicInteger DATABASES = new AtomicInteger();

    private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();

    private final ToolCaller caller = mock(ToolCaller.class);

    private final McpCallRecord record = mock(McpCallRecord.class);

    private final AtomicInteger operationCalls = new AtomicInteger();

    /** What the application's operation does and answers. */
    private volatile Supplier<Integer> operation = () -> 200;

    private FailingTransactionManager transactions;

    private McpProposals proposals;

    private ToolProposer proposer;

    @BeforeEach
    void start() {
        ControllerRouter router = new ControllerRouter();
        ComponentContainer container = new ComponentContainer(new ClientBeansHolder());
        LoadedClass loaded = new LoadedClass("shop", Orders.class.getName(), Orders.class, Orders.class.getClassLoader());
        container.rebuild(List.of(loaded));
        new ControllerClassConsumer(router, Optional.empty(), container).onClassLoaded(loaded);

        when(caller.matchOf(any(), any())).thenReturn(Optional.of(new RouteMatch(null, null, Map.of())));
        when(caller.constraintRefusal(any(), any(), any())).thenReturn(Optional.empty());
        when(caller.serve(any(), any(), any(), any())).then(call -> {
            operationCalls.incrementAndGet();
            ToolResponse answer = new ToolResponse(new MockHttpServletResponse());
            answer.setStatus(operation.get());
            return answer;
        });
        McpTenantAccessService access = mock(McpTenantAccessService.class);
        when(access.admission(any(), any(Authentication.class))).thenReturn(McpTenantAccessService.Admission.ADMITTED);
        Tenant tenant = mock(Tenant.class);
        when(tenant.getId()).thenReturn(TENANT);
        TenantContext tenantContext = mock(TenantContext.class);
        when(tenantContext.getCurrentTenant()).thenReturn(tenant);

        DataSource database = new DriverManagerDataSource("jdbc:h2:mem:proposals" + DATABASES.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        context.registerBean("entityManagerFactory", LocalContainerEntityManagerFactoryBean.class, () -> entityManagerFactory(database));
        context.registerBean("transactionManager", FailingTransactionManager.class,
                () -> new FailingTransactionManager(context.getBean(EntityManagerFactory.class)));
        context.registerBean("mcpProposalRepository", JpaRepositoryFactoryBean.class, () -> {
            JpaRepositoryFactoryBean<McpProposalRepository, McpProposal, Long> repository =
                    new JpaRepositoryFactoryBean<>(McpProposalRepository.class);
            repository.setEntityManager(context.getBean(EntityManager.class));
            return repository;
        });
        context.registerBean(McpCallRecord.class, () -> record);
        context.register(McpProposals.class);
        context.refresh();

        transactions = context.getBean(FailingTransactionManager.class);
        proposals = context.getBean(McpProposals.class);
        McpCallLimits limits = mock(McpCallLimits.class);
        when(limits.recordsRefusedConfirmation(anyLong())).thenReturn(true);
        proposer = new ToolProposer(new ToolCatalogue(router), caller, proposals, record, limits, access, mock(RefusalMessages.class),
                tenantContext);
        signIn();
    }

    @AfterEach
    void stop() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    @Test
    void aConfirmationInterruptedAfterTheChangeWasMadeIsNotRunAgain() {
        long id = proposed();
        operation = () -> {
            transactions.failing = true;
            return 200;
        };

        assertEquals(200, confirm(id).orElseThrow()
                                     .status(),
                "the change was made, so that is what the person is told");
        transactions.failing = false;
        operation = () -> 200;

        Answer again = confirm(id).orElseThrow();

        assertEquals(1, operationCalls.get(), "the calls of the application's operation");
        assertStarted(again);
        assertEquals(1, proposer.waiting()
                                .size(),
                "the proposal its person is told of");
        assertEquals(Dismissal.STARTED, proposer.dismiss(id, new MockHttpServletRequest()));
        assertTrue(proposer.waiting()
                           .isEmpty());
        assertEquals(List.of(McpCall.Outcome.CONFIRMED, McpCall.Outcome.INTERRUPTED), outcomes());
    }

    @ParameterizedTest
    @ValueSource(ints = {302, 500, 503})
    void aFailureOfTheApplicationIsNoRefusalAndIsNotRunAgain(int failure) {
        long id = proposed();
        operation = () -> failure;

        assertEquals(failure, confirm(id).orElseThrow()
                                         .status());

        assertStarted(confirm(id).orElseThrow());
        assertEquals(1, operationCalls.get());
        assertEquals(List.of(McpCall.Outcome.INTERRUPTED), outcomes());
    }

    @Test
    void anOperationThatThrowsIsNotRunAgain() {
        long id = proposed();
        operation = () -> {
            throw new IllegalStateException("after the change was made");
        };

        assertThrows(IllegalStateException.class, () -> confirm(id));

        assertStarted(confirm(id).orElseThrow());
        assertEquals(1, operationCalls.get());
    }

    @Test
    void aStartThatCannotBeKeptMakesNoChange() {
        long id = proposed();
        transactions.failing = true;

        assertThrows(TransactionSystemException.class, () -> confirm(id));

        assertEquals(0, operationCalls.get());
        transactions.failing = false;
        assertEquals(200, confirm(id).orElseThrow()
                                     .status());
    }

    @Test
    void aProposalDismissedWhileItsConfirmationRunsIsGoneAlsoWhenTheChangeIsRefused() {
        long id = proposed();
        operation = () -> {
            assertEquals(Dismissal.STARTED, proposer.dismiss(id, new MockHttpServletRequest()));
            return 409;
        };

        assertEquals(409, confirm(id).orElseThrow()
                                     .status());

        assertTrue(proposer.waiting()
                           .isEmpty());
        assertEquals(Optional.empty(), confirm(id));
    }

    @Test
    void aWaitingProposalIsDismissedWithNothingChanged() {
        long id = proposed();

        assertEquals(Dismissal.UNCHANGED, proposer.dismiss(id, new MockHttpServletRequest()));
        assertEquals(Dismissal.NONE, proposer.dismiss(id, new MockHttpServletRequest()));
        assertEquals(List.of(McpCall.Outcome.DISMISSED), outcomes());
    }

    private static void assertStarted(Answer answer) {
        assertEquals(409, answer.status());
        assertEquals("application-core:refusals.mcp.proposalStarted", answer.refusal()
                                                                            .getMessageKey());
    }

    private List<McpCall.Outcome> outcomes() {
        ArgumentCaptor<McpCallRecord.Call> recorded = ArgumentCaptor.forClass(McpCallRecord.Call.class);
        verify(record, atLeastOnce()).record(any(), recorded.capture(), any());
        return recorded.getAllValues()
                       .stream()
                       .map(McpCallRecord.Call::outcome)
                       .toList();
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 403, 404, 409, 428})
    void aRefusedChangeKeepsWaitingAndCanBeConfirmedAgain(int refusal) {
        long id = proposed();
        operation = () -> refusal;

        assertEquals(refusal, confirm(id).orElseThrow()
                                         .status());

        assertEquals(1, proposer.waiting()
                                .size());
        operation = () -> 200;
        assertEquals(200, confirm(id).orElseThrow()
                                     .status());
        assertEquals(2, operationCalls.get());
        assertTrue(proposer.waiting()
                           .isEmpty());
    }

    @Test
    void twoConfirmationsAtTheSameMomentMakeOneChange() throws Exception {
        long id = proposed();
        CountDownLatch bothAsked = new CountDownLatch(2);
        operation = () -> {
            pause();
            return 200;
        };
        ExecutorService people = Executors.newFixedThreadPool(2);
        try {
            List<Future<Object>> answers =
                    List.of(people.submit(() -> confirmWith(bothAsked, id)), people.submit(() -> confirmWith(bothAsked, id)));
            for (Future<Object> answer : answers) {
                answer.get(30, TimeUnit.SECONDS);
            }
        } finally {
            people.shutdownNow();
        }

        assertEquals(1, operationCalls.get(), "the calls of the application's operation");
        assertTrue(proposer.waiting()
                           .isEmpty());
    }

    private Object confirmWith(CountDownLatch bothAsked, long id) throws InterruptedException {
        signIn();
        bothAsked.countDown();
        bothAsked.await();
        return confirm(id);
    }

    private static void pause() {
        try {
            Thread.sleep(300);
        } catch (InterruptedException e) {
            Thread.currentThread()
                  .interrupt();
        }
    }

    private static void signIn() {
        SecurityContextHolder.getContext()
                             .setAuthentication(UsernamePasswordAuthenticationToken.authenticated(CLERK, "n/a", List.of()));
    }

    private long proposed() {
        return proposals.store(new McpCaller(TENANT, CLERK, McpCall.SignIn.BASIC, null, null, "Desk assistant"), false, "shop", "open",
                "{\"Note\":\"n\"}")
                        .getId();
    }

    private Optional<Answer> confirm(long id) {
        return proposer.confirm(id, new MockHttpServletRequest(), new MockHttpServletResponse());
    }

    private static LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource database) {
        LocalContainerEntityManagerFactoryBean factory = new LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(database);
        factory.setPackagesToScan(McpProposal.class.getPackageName());
        factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        Properties properties = new Properties();
        properties.setProperty("hibernate.hbm2ddl.auto", "create");
        factory.setJpaProperties(properties);
        return factory;
    }

    /** The SystemDB whose connection can be lost: while it is, nothing is committed. */
    static class FailingTransactionManager extends JpaTransactionManager {

        private volatile boolean failing;

        FailingTransactionManager(EntityManagerFactory factory) {
            super(factory);
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            if (failing) {
                super.doRollback(status);
                throw new TransactionSystemException("The connection to the SystemDB is lost");
            }
            super.doCommit(status);
        }
    }

    public record Order(String Note) {
    }

    @Controller
    public static class Orders {

        @Post("/open")
        @Tool(value = "Opens an order.", name = "open")
        public String open(@Body Order order) {
            return "opened " + order;
        }
    }
}
