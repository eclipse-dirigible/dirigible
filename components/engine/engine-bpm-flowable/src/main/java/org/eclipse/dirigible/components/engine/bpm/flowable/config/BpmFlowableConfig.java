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

import java.time.Duration;
import java.util.List;
import javax.sql.DataSource;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.engine.bpm.BpmProvider;
import org.eclipse.dirigible.components.engine.bpm.flowable.delegate.ResilientActivityBehaviorFactory;
import org.eclipse.dirigible.components.engine.bpm.flowable.delegate.EarlyMessageJobHandler;
import org.eclipse.dirigible.components.engine.bpm.flowable.delegate.ResilientClassDelegateFactory;
import org.eclipse.dirigible.components.engine.bpm.flowable.delegate.SelfCaughtErrorGuard;
import org.eclipse.dirigible.components.engine.bpm.flowable.delegate.TimerRoundAttempts;
import org.eclipse.dirigible.components.engine.bpm.flowable.diagram.DirigibleProcessDiagramGenerator;
import org.eclipse.dirigible.components.engine.bpm.flowable.shape.BpmnShapeCorrections;
import org.eclipse.dirigible.components.engine.bpm.flowable.service.RecordsUnitOfWork;
import org.eclipse.dirigible.engine.java.runtime.ClientClassLoaderHolder;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.ProcessEngineConfiguration;
import org.flowable.common.engine.api.FlowableIllegalArgumentException;
import org.flowable.common.engine.impl.history.HistoryLevel;
import org.flowable.engine.impl.bpmn.parser.factory.DefaultListenerFactory;
import org.flowable.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.flowable.spring.SpringProcessEngineConfiguration;
import org.flowable.spring.boot.actuate.endpoint.ProcessEngineEndpoint;
import org.flowable.spring.boot.actuate.info.FlowableInfoContributor;
import org.flowable.variable.api.types.VariableType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.liquibase.autoconfigure.LiquibaseAutoConfiguration;
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * The Class BpmFlowableConfig.
 */
@Configuration
@EnableAutoConfiguration(exclude = {LiquibaseAutoConfiguration.class, TaskExecutionAutoConfiguration.class})
public class BpmFlowableConfig {
    private static final Logger LOGGER = LoggerFactory.getLogger(BpmFlowableConfig.class);

    /** The longest job lock time whose milliseconds still fit the int the engine computes them in. */
    static final long MAX_LOCK_TIME_SECONDS = Integer.MAX_VALUE / 1000;

    /**
     * The data sources manager.
     */
    @Autowired
    private DataSourcesManager datasourceManager;

    /**
     * Holder of the currently-installed client {@code .java} ClassLoader. Used to teach Flowable's
     * delegate-class resolution about user-compiled classes.
     */
    @Autowired
    private ClientClassLoaderHolder clientClassLoaderHolder;

    /** The application records' unit of work, which a task completion runs its steps in (#8962). */
    @Autowired
    private ObjectProvider<RecordsUnitOfWork> recordsUnitOfWork;

    @Bean("BPM_PROVIDER")
    BpmProvider getBpmProvider(BpmProviderFlowable bpmProviderFlowable) {
        return bpmProviderFlowable;
    }

    /**
     * Enable actuator flowable endpoint
     */
    @Bean
    ProcessEngineEndpoint getProcessEngineEndpoint(ProcessEngine processEngine) {
        return new ProcessEngineEndpoint(processEngine);
    }

    @Bean
    FlowableInfoContributor getFlowableInfoContributor() {
        return new FlowableInfoContributor();
    }

    @Bean
    ProcessEngine getProcessEngine(@Qualifier("SystemDB") DataSource datasource, PlatformTransactionManager transactionManager,
            ApplicationContext applicationContext) {
        LOGGER.info("Initializing the Flowable Process Engine...");

        SpringProcessEngineConfiguration cfg = createProcessEngineConfig(datasource, transactionManager, applicationContext);
        ProcessEngine processEngine = cfg.buildProcessEngine();
        cfg.start();

        LOGGER.info("Done initializing the Flowable Process Engine.");
        return processEngine;
    }

    private SpringProcessEngineConfiguration createProcessEngineConfig(DataSource datasource, PlatformTransactionManager transactionManager,
            ApplicationContext applicationContext) {
        SpringProcessEngineConfiguration config = new SpringProcessEngineConfiguration();

        setDatabaseConfig(config, datasource, transactionManager);

        boolean updateSchema = DirigibleConfig.FLOWABLE_DATABASE_SCHEMA_UPDATE.getBooleanValue();
        config.setDatabaseSchemaUpdate(
                updateSchema ? ProcessEngineConfiguration.DB_SCHEMA_UPDATE_TRUE : ProcessEngineConfiguration.DB_SCHEMA_UPDATE_FALSE);
        config.setHistory(historyLevel().getKey());

        config.setAsyncExecutorActivate(true);
        applyJobLockTimes(config);
        // A job always releases its process instance, also when the instance changed under it (#9710).
        InstanceReleasingAsyncRunnable.register(config);
        // An item of a multi-instance step whose job failed stays open until it has run (#9900).
        MultiInstanceFailedJobCommandFactory.register(config);
        // Runs the shapes the engine accepts and then runs wrongly as the BPMN says (#9899, #9903).
        BpmnShapeCorrections.register(config);
        config.setApplicationContext(applicationContext);

        config.setProcessDiagramGenerator(new DirigibleProcessDiagramGenerator());

        List<VariableType> customPreVariableTypes = List.of(new SimpleCollectionVariableType());
        config.setCustomPreVariableTypes(customPreVariableTypes);

        // Allow flowable:class="my.fqn.MyClass" on a service task to resolve to client .java code
        // compiled by engine-java. The parent stays the platform CL so Flowable + Dirigible classes
        // remain reachable; the ClientClassLoader is consulted only when the parent fails.
        ClassLoader parent = BpmFlowableConfig.class.getClassLoader();
        config.setClassLoader(new ClientAwareClassLoader(parent, clientClassLoaderHolder));

        // Resolve delegate classes via ClassLoader.loadClass (which ClientAwareClassLoader overrides to
        // consult the current client generation) instead of Class.forName. Class.forName caches the
        // resolved class in the JVM against the loader instance Flowable captured at boot, so a
        // recompiled flowable:class delegate would keep running its old version until a restart; the
        // loadClass path lets each resolution pick up the freshly compiled bytecode
        // (FlowableClientClassLoaderRefresher additionally evicts the parsed-process cache on rebuild).
        config.setUseClassForNameClassLoading(false);

        // Run every service task through the resilient behaviours - the flowable:class ones through the
        // resilient ClassDelegate, the flowable:delegateExpression ones (${JavaTask} / ${JSTask}, i.e.
        // every generated handler) through the resilient delegate-expression behaviour: a task carrying
        // an intent onError error boundary has its FINAL failed attempt converted to the caught BPMN
        // error (message published for {error}) instead of dead-lettering; everything else is
        // untouched. The engine's initBehaviorFactory injects the expression manager into this factory
        // later.
        ResilientClassDelegateFactory classDelegateFactory = new ResilientClassDelegateFactory();
        config.setActivityBehaviorFactory(new ResilientActivityBehaviorFactory(classDelegateFactory));
        // An error event subprocess never catches its own error, which would repeat without end (#9901).
        SelfCaughtErrorGuard.register(config);
        // Each round of a repeating timer starts with all its attempts (#9902).
        TimerRoundAttempts.register(config);

        // The same ClassDelegate seam for the listener path: Flowable builds its own
        // DefaultListenerFactory carrying a stock DefaultClassDelegateFactory, so a flowable:class
        // execution or task listener would be instantiated reflectively and never reach the client bean
        // container - a constructor collaborator fails, an @Inject field silently reads null (#7222).
        // The engine keeps a pre-set listener factory and only injects the expression manager into it.
        config.setListenerFactory(new DefaultListenerFactory(classDelegateFactory));

        // Delivers a message that reached an instance before its catch event subscribed, once the
        // arming has committed (EarlyMessages, #8106), and ends the flow of a deleted row (RowFlows,
        // #9891).
        config.setCustomJobHandlers(List.of(new EarlyMessageJobHandler(), new RowWithdrawalJobHandler()));

        // A completion takes the task's row lock before the process moves on from the task, so a
        // concurrent completion of the same task fails before its service steps write anything (#8547).
        TaskCompletionLock.register(config);

        // The answers of a task asked once per row are counted together, under a lock of their own that
        // is taken before the task's (#9891).
        TaskRowsAnswers.register(config);

        // A completion's steps write the application's records as one unit, so a step refusing further
        // on takes back the writes made before it - the task form's editable fields among them (#8962).
        TaskCompletionUnitOfWork.register(config, recordsUnitOfWork::getIfAvailable);

        return config;
    }

    /**
     * The history level the engine runs with - set explicitly, never left to the engine's default, so
     * an operator reading the configuration can tell what the instance records. {@code none} is
     * accepted as the opt-out it is, but said out loud: with it a finished or deleted instance leaves
     * nothing behind to establish what happened to it (#7598).
     *
     * @return the validated level
     * @throws IllegalArgumentException when the configured value is not a Flowable history level
     */
    static HistoryLevel historyLevel() {
        String configured = DirigibleConfig.FLOWABLE_HISTORY_LEVEL.getStringValue();
        HistoryLevel level;
        try {
            level = HistoryLevel.getHistoryLevelForKey(configured);
        } catch (FlowableIllegalArgumentException ex) {
            throw new IllegalArgumentException(DirigibleConfig.FLOWABLE_HISTORY_LEVEL.getKey() + " is [" + configured
                    + "] but must be one of none, instance, task, activity, audit or full", ex);
        }
        if (level == HistoryLevel.NONE) {
            LOGGER.warn("Flowable history level is [{}] ({}): finished and deleted process instances leave no trace", level.getKey(),
                    DirigibleConfig.FLOWABLE_HISTORY_LEVEL.getKey());
        } else {
            LOGGER.info("Flowable history level is [{}]", level.getKey());
        }
        return level;
    }

    /**
     * Sets the configured job lock times on the engine's async executor (#8871). The engine does not
     * extend a lock while a step runs, so a step cut by a stop or a crash keeps its job and its process
     * instance locked by the gone instance until the lock time has passed - that is how long the next
     * instance waits before it continues the step. A due timer is locked for the timer lock time only
     * while the executor hands it on to run as an async job, under the async job lock time; one picked
     * up by an instance that stopped before handing it on waits the timer lock time. The defaults are
     * Flowable's own (one hour): a lock time shorter than the longest step lets a second thread run the
     * step while the first still does, so only an operator who knows the deployment's steps lowers it.
     *
     * @param config the engine configuration, before the engine is built
     * @throws IllegalArgumentException when a configured value is not a positive whole number of
     *         seconds
     */
    static void applyJobLockTimes(ProcessEngineConfigurationImpl config) {
        Duration asyncJobLockTime = asyncJobLockTime();
        Duration timerLockTime = timerLockTime();
        config.getAsyncExecutorConfiguration()
              .setAsyncJobLockTime(asyncJobLockTime);
        config.getAsyncExecutorConfiguration()
              .setTimerLockTime(timerLockTime);
        LOGGER.info("Flowable job lock times: async jobs [{}s] ({}), timer jobs [{}s] ({})", asyncJobLockTime.toSeconds(),
                DirigibleConfig.FLOWABLE_ASYNC_JOB_LOCK_TIME_SECONDS.getKey(), timerLockTime.toSeconds(),
                DirigibleConfig.FLOWABLE_TIMER_JOB_LOCK_TIME_SECONDS.getKey());
    }

    /**
     * How long the engine locks an async job and its process instance while the job runs.
     *
     * @return the validated lock time
     * @throws IllegalArgumentException when the configured value is not a positive whole number of
     *         seconds
     */
    static Duration asyncJobLockTime() {
        return lockTime(DirigibleConfig.FLOWABLE_ASYNC_JOB_LOCK_TIME_SECONDS);
    }

    /**
     * How long the engine locks a due timer job while it hands the job on to run as an async job; the
     * run itself is locked for {@link #asyncJobLockTime()}.
     *
     * @return the validated lock time
     * @throws IllegalArgumentException when the configured value is not a positive whole number of
     *         seconds
     */
    static Duration timerLockTime() {
        return lockTime(DirigibleConfig.FLOWABLE_TIMER_JOB_LOCK_TIME_SECONDS);
    }

    private static Duration lockTime(DirigibleConfig key) {
        String configured = key.getStringValue();
        long seconds;
        try {
            seconds = Long.parseLong(configured == null ? "" : configured.trim());
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(key.getKey() + " is [" + configured + "] but must be a positive whole number of seconds",
                    ex);
        }
        // Flowable computes the lock expiry from the lock time in int milliseconds, so a longer one
        // would wrap around to a lock that has already expired.
        if (seconds <= 0 || seconds > MAX_LOCK_TIME_SECONDS) {
            throw new IllegalArgumentException(key.getKey() + " is [" + configured
                    + "] but must be a positive whole number of seconds, at most " + MAX_LOCK_TIME_SECONDS);
        }
        return Duration.ofSeconds(seconds);
    }

    private void setDatabaseConfig(SpringProcessEngineConfiguration config, DataSource datasource,
            PlatformTransactionManager transactionManager) {
        String dataSourceName = DirigibleConfig.FLOWABLE_DATABASE_DATASOURCE_NAME.getStringValue();
        String driver = DirigibleConfig.FLOWABLE_DATABASE_DRIVER.getStringValue();
        String url = DirigibleConfig.FLOWABLE_DATABASE_URL.getStringValue();
        String user = DirigibleConfig.FLOWABLE_DATABASE_USER.getStringValue();
        String password = DirigibleConfig.FLOWABLE_DATABASE_PASSWORD.getStringValue();

        String mailServerHost = DirigibleConfig.FLOWABLE_MAIL_SERVER_HOST.getStringValue();
        int mailServerPort = DirigibleConfig.FLOWABLE_MAIL_SERVER_PORT.getIntValue();
        String mailServerUsername = DirigibleConfig.FLOWABLE_MAIL_SERVER_USERNAME.getStringValue();
        String mailServerPassword = DirigibleConfig.FLOWABLE_MAIL_SERVER_PASSWORD.getStringValue();
        boolean mailServerUseTLS = DirigibleConfig.FLOWABLE_MAIL_SERVER_USE_TLS.getBooleanValue();
        boolean mailServerUseSSL = DirigibleConfig.FLOWABLE_MAIL_SERVER_USE_SSL.getBooleanValue();
        String mailServerDefaultFrom = DirigibleConfig.FLOWABLE_MAIL_SERVER_DEFAULT_FROM.getStringValue();

        if (dataSourceName != null) {
            LOGGER.info("Initializing the Flowable Process Engine with datasource name");
            DataSource customDataSource = this.datasourceManager.getDataSource(dataSourceName);
            config.setDataSource(customDataSource);
        } else if (driver != null && url != null) {
            LOGGER.info("Initializing the Flowable Process Engine with environment variables datasource parameters");

            config.setJdbcUrl(url);
            config.setJdbcUsername(user);
            config.setJdbcPassword(password);
            config.setJdbcDriver(driver);
        } else {
            LOGGER.info("Initializing the Flowable Process Engine with datasource [{}]", datasource);
            config.setDataSource(datasource);
        }
        config.setTransactionManager(transactionManager);

        if (mailServerHost != null) {
            LOGGER.info("Configuring Flowable Mail Server Host: {}", mailServerHost);
            config.setMailServerHost(mailServerHost);
            config.setMailServerPort(mailServerPort);
            config.setMailServerUsername(mailServerUsername);
            config.setMailServerPassword(mailServerPassword);
            config.setMailServerUseTLS(mailServerUseTLS);
            config.setMailServerUseSSL(mailServerUseSSL);
            config.setMailServerDefaultFrom(mailServerDefaultFrom);
        }
    }
}
