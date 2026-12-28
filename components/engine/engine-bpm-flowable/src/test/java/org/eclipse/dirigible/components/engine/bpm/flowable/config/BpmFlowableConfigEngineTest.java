/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.bpm.flowable.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;

import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.engine.bpm.flowable.service.RecordsUnitOfWork;
import org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine;
import org.eclipse.dirigible.engine.java.runtime.ClientClassLoaderHolder;
import org.flowable.engine.ProcessEngine;
import org.flowable.job.service.impl.asyncexecutor.AbstractAsyncExecutor;
import org.flowable.job.service.impl.persistence.entity.JobEntityImpl;
import org.flowable.spring.SpringProcessEngineConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Builds the engine from the platform's own configuration, on a private database. */
@ExtendWith(MockitoExtension.class)
class BpmFlowableConfigEngineTest {

    @Mock
    private DataSourcesManager datasourceManager;

    @Mock
    private ClientClassLoaderHolder clientClassLoaderHolder;

    @Mock
    private ObjectProvider<RecordsUnitOfWork> recordsUnitOfWork;

    @InjectMocks
    private BpmFlowableConfig config;

    /** Without it a process whose instance changed under a failing step stands still (#9710). */
    @Test
    void theEngineRunsItsJobsWithTheRunnableThatReleasesTheInstance() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource("jdbc:h2:mem:bpm-flowable-config;DB_CLOSE_DELAY=-1", "sa", "");
        try (GenericApplicationContext context = new GenericApplicationContext()) {
            context.refresh();
            ProcessEngine engine = config.getProcessEngine(dataSource, new DataSourceTransactionManager(dataSource), context);
            try {
                SpringProcessEngineConfiguration configuration = (SpringProcessEngineConfiguration) engine.getProcessEngineConfiguration();
                AbstractAsyncExecutor executor = assertInstanceOf(AbstractAsyncExecutor.class, configuration.getAsyncExecutor());
                Runnable runnable = executor.getExecuteAsyncRunnableFactory()
                                            .createExecuteAsyncRunnable(new JobEntityImpl(), configuration.getJobServiceConfiguration());
                assertInstanceOf(InstanceReleasingAsyncRunnable.class, runnable);
                assertSame(RunningSteps.of(engine), RunningSteps.of(engine), "The suspension must see the steps the engine runs (#9781)");
            } finally {
                engine.close();
            }
        }
    }

    /** Without them the engine runs some shapes of a process wrongly (#9899, #9900, #9903). */
    @Test
    void theEngineCorrectsTheShapesItWouldRunWrongly() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource("jdbc:h2:mem:bpm-flowable-shapes;DB_CLOSE_DELAY=-1", "sa", "");
        String undoAtEnd = "<startEvent id=\"start\"/>" + ShapeEngine.step("book") + ShapeEngine.compensate("book", "undoBook")
                + ShapeEngine.handlerStep("undoBook") + ShapeEngine.undoAtEnd("end") + ShapeEngine.flow("start", "book")
                + ShapeEngine.flow("book", "end");
        try (GenericApplicationContext context = new GenericApplicationContext()) {
            context.refresh();
            ProcessEngine engine = config.getProcessEngine(dataSource, new DataSourceTransactionManager(dataSource), context);
            try {
                SpringProcessEngineConfiguration configuration = (SpringProcessEngineConfiguration) engine.getProcessEngineConfiguration();
                assertInstanceOf(MultiInstanceFailedJobCommandFactory.class, configuration.getFailedJobCommandFactory());

                ShapeEngine.RAN.clear();
                engine.getRepositoryService()
                      .createDeployment()
                      .addString("probe.bpmn20.xml", ShapeEngine.definition(undoAtEnd))
                      .deploy();
                engine.getRuntimeService()
                      .startProcessInstanceByKey("probe");
                assertEquals(List.of("book", "undoBook"), ShapeEngine.RAN);
            } finally {
                engine.close();
            }
        }
    }
}
