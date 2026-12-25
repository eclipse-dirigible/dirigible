/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors
 * SPDX-License-Identifier: EPL-2.0
 */
package acting;

import org.eclipse.dirigible.sdk.security.User;
import org.flowable.task.service.delegate.DelegateTask;
import org.flowable.task.service.delegate.TaskListener;

/** Records the user and the language its task listener runs for. */
public class RecordingTaskListener implements TaskListener {

    @Override
    public void notify(DelegateTask task) {
        task.setVariable("taskListenerUser", User.getName());
        task.setVariable("taskListenerLanguage", User.findLanguage()
                                                     .orElse("none"));
    }
}
