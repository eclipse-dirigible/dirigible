/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.issues;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.flowable.task.service.delegate.DelegateTask;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/**
 * An issue's task is completed only through the issues engine: the Inbox's generic Complete is a
 * refused move, answered with a catalog sentence.
 */
class IssueTaskCompletionGuardTest {

    private final IssueTaskCompletionGuard guard = new IssueTaskCompletionGuard();

    @Test
    void aCompletionFromOutsideTheIssuesEngineIsRefused() {
        Refusal refused = assertThrows(Refusal.class, () -> guard.notify(mock(DelegateTask.class)));

        assertEquals(HttpStatus.CONFLICT, refused.getStatus());
        assertEquals("application-core:refusals.issues.completeFromIssuesPage", refused.getMessageKey());
    }

    @Test
    void aCompletionTheIssuesEngineRunsPasses() {
        assertDoesNotThrow(() -> IssueTaskCompletionGuard.allow(() -> {
            guard.notify(mock(DelegateTask.class));
            return null;
        }));
    }
}
