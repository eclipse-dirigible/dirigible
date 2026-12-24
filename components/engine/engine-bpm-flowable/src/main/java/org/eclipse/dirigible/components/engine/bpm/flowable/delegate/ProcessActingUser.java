/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.bpm.flowable.delegate;

import java.util.Optional;

import org.eclipse.dirigible.components.api.security.UserFacade;
import org.eclipse.dirigible.components.base.context.OriginatingUser;
import org.eclipse.dirigible.components.engine.bpm.flowable.config.BpmProviderFlowable;
import org.flowable.engine.delegate.DelegateExecution;

/**
 * The user a process step acts for (issue #8690), bound as the thread's {@link OriginatingUser}
 * while the step runs, and that user's language (issue #8776). A step after an asynchronous
 * boundary runs on the job executor, where no request carries a user, so a write it makes - a
 * workflow setter moving the record's status - was attributed to nobody.
 *
 * <p>
 * The user and the language always come from the same source (issue #9147), the first that has a
 * user: the thread (a request, or the handler of an event a user raised) with its own language; the
 * latest user who moved the instance - who completed its latest user task, or whose write resumed
 * it with a message (#9695) - with the language recorded beside them; the user who started the
 * instance, with the language the start recorded. A step never pairs one user with another user's
 * language, and a step before any completed task runs in its starter's. Where none has a user the
 * step keeps whatever language the thread has.
 */
final class ProcessActingUser {

    private ProcessActingUser() {}

    /**
     * Binds the user the step acts for, and their language, until the returned binding is closed.
     *
     * @param execution the step's execution
     * @return the binding to close
     */
    static OriginatingUser.Binding bind(DelegateExecution execution) {
        Optional<String> threadUser = UserFacade.findName();
        if (threadUser.isPresent()) {
            return OriginatingUser.bind(threadUser.get(), threadLanguage());
        }
        String completedBy = variable(execution, BpmProviderFlowable.LAST_COMPLETED_BY);
        if (completedBy != null) {
            return OriginatingUser.bind(completedBy, variable(execution, BpmProviderFlowable.LAST_COMPLETED_LANGUAGE));
        }
        String startedBy = variable(execution, BpmProviderFlowable.STARTED_BY);
        if (startedBy != null) {
            return OriginatingUser.bind(startedBy, variable(execution, BpmProviderFlowable.STARTED_LANGUAGE));
        }
        return OriginatingUser.bind(null, threadLanguage());
    }

    private static String threadLanguage() {
        return UserFacade.findLanguage()
                         .orElse(null);
    }

    private static String variable(DelegateExecution execution, String name) {
        return execution.getVariable(name) instanceof String value ? value : null;
    }
}
