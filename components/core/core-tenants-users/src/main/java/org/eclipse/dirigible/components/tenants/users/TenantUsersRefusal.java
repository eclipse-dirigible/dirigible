/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.tenants.users;

/**
 * The body of a failure of the tenant users endpoints that is not a refusal a person reads - a
 * missing role, a missing user, a body that is not JSON, a change that could not be sent. The page
 * shows its own sentence for the status; a {@code 400} or {@code 409} is the platform's refusal
 * body.
 *
 * @param status the HTTP status
 * @param error the status name
 * @param message why, in English, for the log and support
 * @param reason why, for a program
 */
record TenantUsersRefusal(int status, String error, String message, String reason) {
}
