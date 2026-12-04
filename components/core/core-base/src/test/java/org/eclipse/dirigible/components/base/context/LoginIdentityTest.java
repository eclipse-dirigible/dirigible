/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.base.context;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Set;

import org.junit.jupiter.api.Test;

class LoginIdentityTest {

    @Test
    void theCanonicalFormIsTrimmedAndLowerCased() {
        assertEquals("lo-owner@example.com", LoginIdentity.canonical(" LO-Owner@Example.COM "));
    }

    @Test
    void aLoginWithCapitalsIsAssignedAsSignedInAndInItsCanonicalForm() {
        assertEquals(Set.of("Ann.Lee", "ann.lee"), LoginIdentity.assigneesOf("Ann.Lee"));
        assertEquals(Set.of("ann.lee"), LoginIdentity.assigneesOf("ann.lee"));
    }
}
