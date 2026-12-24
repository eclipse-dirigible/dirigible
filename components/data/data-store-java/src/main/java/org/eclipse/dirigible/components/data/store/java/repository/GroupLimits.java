/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.store.java.repository;

import org.eclipse.dirigible.commons.config.DirigibleConfig;

/**
 * The limits of an aggregate an application offers to assistants (dirigible #9352): the fewest rows
 * a group answered has, and the most groups one call answers.
 */
public final class GroupLimits {

    /** The groups one call answers when it does not say how many. */
    public static final int DEFAULT_GROUPS = 100;

    private GroupLimits() {}

    /**
     * The fewest rows a group answered has: what the tool declares, else the deployment's
     * {@link DirigibleConfig#MCP_AGGREGATE_MIN_GROUP_SIZE}.
     *
     * @param declared the tool's own minimum, or {@code null}
     * @return the minimum, one or more
     */
    public static long minimumGroupSize(Integer declared) {
        int size = declared == null ? DirigibleConfig.MCP_AGGREGATE_MIN_GROUP_SIZE.getIntValue() : declared.intValue();
        return Math.max(1, size);
    }

    /**
     * The most groups a call answers: what it asks for, {@value #DEFAULT_GROUPS} when it does not say,
     * and never more than the deployment's {@link DirigibleConfig#MCP_AGGREGATE_MAX_GROUPS}.
     *
     * @param asked the number the call asks for, or {@code null}
     * @return the limit, one or more
     */
    public static int groups(Integer asked) {
        int most = Math.max(1, DirigibleConfig.MCP_AGGREGATE_MAX_GROUPS.getIntValue());
        int wanted = asked == null || asked.intValue() < 1 ? DEFAULT_GROUPS : asked.intValue();
        return Math.min(wanted, most);
    }
}
