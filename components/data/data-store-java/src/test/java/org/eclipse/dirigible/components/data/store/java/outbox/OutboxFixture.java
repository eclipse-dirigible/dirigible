/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.store.java.outbox;

import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

/**
 * A real outbox for a test of another package: its constructor and its stop are the platform's own.
 */
public final class OutboxFixture {

    private OutboxFixture() {}

    /**
     * @param dataSourcesManager where the outbox table is
     * @param tenantContext the tenant context
     * @return an outbox without participants, in the configured dispatch mode
     */
    public static EventOutbox outbox(DataSourcesManager dataSourcesManager, TenantContext tenantContext) {
        return new EventOutbox(new EventOutboxStore(dataSourcesManager, tenantContext),
                new StaticListableBeanFactory().getBeanProvider(OutboxRecordingParticipant.class), tenantContext);
    }

    /**
     * @param outbox the outbox whose threads to stop
     */
    public static void stop(EventOutbox outbox) {
        outbox.stop();
    }
}
