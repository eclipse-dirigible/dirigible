/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.commons.logging;

import org.eclipse.dirigible.components.base.http.request.RequestIds;
import org.eclipse.dirigible.components.base.logging.JdbcErrorThrowableConverter;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;

/**
 * The Console Logging Appender.
 */
public class ConsoleLoggingAppender extends AppenderBase<ILoggingEvent> {

    /**
     * Append.
     *
     * @param event the event
     */
    @Override
    protected void append(ILoggingEvent event) {
        ConsoleLogRecord record = new ConsoleLogRecord(event.getLevel()
                                                            .toString(),
                JdbcErrorThrowableConverter.withoutDriverMessages(event.getFormattedMessage(), event.getThrowableProxy()),
                event.getTimeStamp(), event.getMDCPropertyMap()
                                           .get(RequestIds.MDC_KEY));
        ConsoleWebsocketHandler.distribute(record);
    }

}
