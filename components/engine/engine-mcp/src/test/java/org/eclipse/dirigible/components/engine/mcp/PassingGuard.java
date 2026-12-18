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

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import java.util.Optional;
import java.util.function.Supplier;

/** A guard of a tenant with assistant access on, which records nothing and limits nothing. */
final class PassingGuard {

    private PassingGuard() {}

    @SuppressWarnings("unchecked")
    static ToolCallGuard create() {
        ToolCallGuard guard = mock(ToolCallGuard.class);
        when(guard.refusal(any())).thenReturn(Optional.empty());
        when(guard.call(any(), any(), any())).thenAnswer(invocation -> ((Supplier<ToolResult>) invocation.getArgument(2)).get());
        return guard;
    }
}
