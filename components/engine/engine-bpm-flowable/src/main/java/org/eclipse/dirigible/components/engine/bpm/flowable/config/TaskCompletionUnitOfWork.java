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
import org.flowable.common.engine.impl.AbstractEngineConfiguration;
import org.flowable.common.engine.impl.interceptor.AbstractCommandInterceptor;
import org.flowable.common.engine.impl.interceptor.Command;
import org.flowable.common.engine.impl.interceptor.CommandConfig;
import org.flowable.common.engine.impl.interceptor.CommandExecutor;
import org.flowable.common.engine.impl.interceptor.CommandInterceptor;
import org.flowable.engine.impl.cmd.CompleteTaskCmd;

/**
 * Runs a task completion - the task and every step the process takes synchronously after it - as
 * ONE unit of work on the application's records (issue #8962).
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
 */
public final class TaskCompletionUnitOfWork extends AbstractCommandInterceptor {

    private final Supplier<RecordsUnitOfWork> units;

    private TaskCompletionUnitOfWork(Supplier<RecordsUnitOfWork> units) {
        this.units = units;
    }

    /**
     * Registers the interceptor on an engine configuration, keeping any post-command interceptors
     * already registered.
     *
     * @param configuration the engine configuration, before the engine is built
     * @param units the records' unit of work, asked on each completion; {@code null} when there is
     *        none, and the completion then runs as before
     */
    public static void register(AbstractEngineConfiguration configuration, Supplier<RecordsUnitOfWork> units) {
        List<CommandInterceptor> interceptors = configuration.getCustomPostCommandInterceptors() == null ? new ArrayList<>()
                : new ArrayList<>(configuration.getCustomPostCommandInterceptors());
        interceptors.add(new TaskCompletionUnitOfWork(units));
        configuration.setCustomPostCommandInterceptors(interceptors);
    }

    @Override
    public <T> T execute(CommandConfig config, Command<T> command, CommandExecutor commandExecutor) {
        RecordsUnitOfWork unit = command instanceof CompleteTaskCmd ? units.get() : null;
        if (unit == null) {
            return next.execute(config, command, commandExecutor);
        }
        return unit.inUnitOfWork(() -> next.execute(config, command, commandExecutor));
    }
}
