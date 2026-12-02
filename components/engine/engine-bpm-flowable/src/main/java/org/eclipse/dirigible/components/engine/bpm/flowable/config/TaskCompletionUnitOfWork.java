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

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import org.eclipse.dirigible.components.engine.bpm.flowable.service.RecordsUnitOfWork;
import org.flowable.common.engine.impl.interceptor.AbstractCommandInterceptor;
import org.flowable.common.engine.impl.interceptor.Command;
import org.flowable.common.engine.impl.interceptor.CommandConfig;
import org.flowable.common.engine.impl.interceptor.CommandExecutor;
import org.flowable.common.engine.impl.interceptor.CommandInterceptor;
import org.flowable.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.flowable.engine.impl.cmd.CompleteTaskCmd;
import org.flowable.engine.impl.delegate.invocation.DelegateInvocation;
import org.flowable.engine.impl.delegate.invocation.JavaDelegateInvocation;
import org.flowable.engine.impl.interceptor.DelegateInterceptor;

/**
 * Runs a task completion - the task and every step the process takes synchronously after it - as
 * ONE unit of work on the application's records, and each step on a savepoint of it (issue #8962).
 *
 * <p>
 * The steps after a task write the application's records through the data store: the writer that
 * stores the form's editable fields, a number stamp, a status setter, a client delegate. Each write
 * used to be a transaction of its own, on another database than the engine's. A step that refused
 * further on - a {@code checks:} gate on the status write, a delegate's own refusal - rolled the
 * engine back, so the task stayed in the Inbox and the person who completed it was told why, but
 * every record write made before the refusal stayed: the record carried the edits of a completion
 * that never happened.
 *
 * <p>
 * Here the engine's work for a completion runs inside one unit of the records' store, so a step
 * that throws takes every record write of the completion back together with the engine's own. The
 * interceptor sits inside the engine's command context, around the command's execution: the unit
 * ends when the steps are done, before the engine flushes and commits, so whatever runs after the
 * engine's commit - a deferred announcement, the next step behind an asynchronous boundary - finds
 * the records written. Every other command keeps a transaction per write.
 *
 * <p>
 * A step's failure does not always refuse the completion: an {@code onError:} route or another BPMN
 * error boundary takes the process on to another step. So each Java delegate that runs inside an
 * open unit runs on a savepoint of it. A step that fails takes back its own writes and nothing
 * else, along with the database error it may have hit (which on PostgreSQL aborts the whole
 * transaction), so the error route still writes and the completion still commits. A failure nobody
 * routes reaches the command and rolls the whole unit back, as before.
 */
public final class TaskCompletionUnitOfWork extends AbstractCommandInterceptor implements DelegateInterceptor {

    private final Supplier<RecordsUnitOfWork> units;

    /** The delegate interceptor the configuration had before, if any. */
    private final DelegateInterceptor delegates;

    private TaskCompletionUnitOfWork(Supplier<RecordsUnitOfWork> units, DelegateInterceptor delegates) {
        this.units = units;
        this.delegates = delegates;
    }

    /**
     * Registers the interceptor on an engine configuration, around commands and around delegates,
     * keeping any interceptors already registered.
     *
     * @param configuration the engine configuration, before the engine is built
     * @param units the records' unit of work, asked on each completion and each step; {@code null} when
     *        there is none, and the completion then runs as before
     */
    public static void register(ProcessEngineConfigurationImpl configuration, Supplier<RecordsUnitOfWork> units) {
        TaskCompletionUnitOfWork interceptor = new TaskCompletionUnitOfWork(units, configuration.getDelegateInterceptor());
        List<CommandInterceptor> interceptors = configuration.getCustomPostCommandInterceptors() == null ? new ArrayList<>()
                : new ArrayList<>(configuration.getCustomPostCommandInterceptors());
        interceptors.add(interceptor);
        configuration.setCustomPostCommandInterceptors(interceptors);
        configuration.setDelegateInterceptor(interceptor);
    }

    @Override
    public <T> T execute(CommandConfig config, Command<T> command, CommandExecutor commandExecutor) {
        RecordsUnitOfWork unit = command instanceof CompleteTaskCmd ? units.get() : null;
        if (unit == null) {
            return next.execute(config, command, commandExecutor);
        }
        return unit.inUnitOfWork(() -> next.execute(config, command, commandExecutor));
    }

    @Override
    public void handleInvocation(DelegateInvocation invocation) {
        RecordsUnitOfWork unit = invocation instanceof JavaDelegateInvocation ? units.get() : null;
        if (unit == null || !unit.isInUnitOfWork()) {
            proceed(invocation);
            return;
        }
        unit.inNestedUnitOfWork(() -> {
            proceed(invocation);
            return null;
        });
    }

    private void proceed(DelegateInvocation invocation) {
        if (delegates == null) {
            invocation.proceed();
        } else {
            delegates.handleInvocation(invocation);
        }
    }
}
