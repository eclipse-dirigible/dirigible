/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.base.logging;

import ch.qos.logback.classic.pattern.MessageConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;

/**
 * Renders the message of a logging event without the driver's message of an integrity constraint
 * violation or a data exception of the throwable logged with it (dirigible #9219).
 *
 * <p>
 * A fault is commonly logged as {@code LOGGER.error("... threw: {}", e.getMessage(), e)}, so the
 * line quotes what its throwable says; the throwable itself is rendered by
 * {@link JdbcErrorThrowableConverter}, and this message the same way. Registered as
 * {@code %redactedMsg} in the logback configuration. A message logged without its throwable is
 * rendered as it is.
 */
public class JdbcErrorMessageConverter extends MessageConverter {

    @Override
    public String convert(ILoggingEvent event) {
        return JdbcErrorThrowableConverter.withoutDriverMessages(super.convert(event), event.getThrowableProxy());
    }
}
