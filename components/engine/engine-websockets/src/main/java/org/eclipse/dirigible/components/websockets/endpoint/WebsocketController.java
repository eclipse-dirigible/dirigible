/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.websockets.endpoint;

import java.security.Principal;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;

import org.eclipse.dirigible.components.api.websockets.WebsocketsFacade;
import org.eclipse.dirigible.components.base.callable.CallableResultAndException;
import org.eclipse.dirigible.components.base.context.OriginatingUser;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.websockets.message.InputMessage;
import org.eclipse.dirigible.components.websockets.message.OutputMessage;
import org.eclipse.dirigible.components.websockets.service.WebsocketProcessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageExceptionHandler;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.annotation.SendToUser;
import org.springframework.stereotype.Controller;

/**
 * The Class WebsocketController.
 */
@Controller
public class WebsocketController {

    /** The Constant logger. */
    private static final Logger logger = LoggerFactory.getLogger(WebsocketController.class);

    /**
     * The session attribute holding the language a session was opened in, absent when it named none.
     */
    public static final String SESSION_LANGUAGE_ATTRIBUTE = WebsocketController.class.getName() + ".LANGUAGE";

    /**
     * The session attribute holding the {@link Tenant} a session was opened in, absent when the
     * handshake ran in none.
     */
    public static final String SESSION_TENANT_ATTRIBUTE = WebsocketController.class.getName() + ".TENANT";

    /** The processor. */
    private final WebsocketProcessor processor;

    private final TenantContext tenantContext;

    /**
     * Instantiates a new websockets service.
     *
     * @param processor the processor
     * @param tenantContext the tenant context a frame's handler is run in
     */
    @Autowired
    public WebsocketController(WebsocketProcessor processor, TenantContext tenantContext) {
        this.processor = processor;
        this.tenantContext = tenantContext;
    }

    /**
     * Gets the processor.
     *
     * @return the processor
     */
    public WebsocketProcessor getProcessor() {
        return processor;
    }

    /**
     * On message. The handler works in the tenant the session was opened in, for the session's user, in
     * the language the session was opened in (#9692) - the same binding an event's handler gets - and
     * the frame's pooled thread is left as it was found.
     *
     * @param endpoint the endpoint
     * @param message the message
     * @param user the session's user, if any
     * @param headers the frame's headers, carrying the session's attributes
     * @return the output message
     * @throws Exception the exception
     */
    @MessageMapping("/stomp/{endpoint}")
    @SendToUser("/queue/reply/{endpoint}")
    public OutputMessage onMessage(@DestinationVariable String endpoint, final InputMessage message, Principal user,
            SimpMessageHeaderAccessor headers) throws Exception {
        final String time = new SimpleDateFormat("HH:mm").format(new Date());
        if (logger.isTraceEnabled()) {
            logger.trace(String.format("[websocket] Endpoint '%s' received message:%s ", endpoint, message));
        }
        Map<Object, Object> context = new HashMap<>();
        context.put("message", message.getText());
        context.put("from", message.getFrom());
        context.put("method", "onmessage");
        try (OriginatingUser.Binding session = bindSession(user, headers)) {
            Object result = inSessionTenant(headers, () -> getProcessor().processEvent(endpoint, context));
            return new OutputMessage(message.getFrom(), result != null ? result.toString() : "", time);
        } catch (SuspendedTenantException e) {
            logger.warn("[websocket] Endpoint '{}' handled no message: {}", endpoint, e.getMessage());
            return new OutputMessage(message.getFrom(), PROCESSING_FAILED, time);
        } catch (Exception e) {
            if (logger.isErrorEnabled()) {
                logger.error(e.getMessage(), e);
            }
            return new OutputMessage(message.getFrom(), PROCESSING_FAILED, time);
        }
    }

    /** What a client is told about a failure - the reason is in the log, not the client's business. */
    static final String PROCESSING_FAILED = "The message could not be processed";

    /**
     * Handle exception.
     *
     * @param endpoint the endpoint
     * @param throwable the throwable
     * @param user the session's user, if any
     * @param headers the frame's headers, carrying the session's attributes
     * @return the message the client is told
     */
    @MessageExceptionHandler
    @SendToUser("/queue/errors/{endpoint}")
    public String handleException(@DestinationVariable String endpoint, Throwable throwable, Principal user,
            SimpMessageHeaderAccessor headers) {
        if (logger.isErrorEnabled()) {
            logger.error(String.format("[ws:console] Endpoint '%s' error %s", endpoint, throwable.getMessage()));
        }
        if (logger.isErrorEnabled()) {
            logger.error("[websocket] " + throwable.getMessage(), throwable);
        }
        Map<Object, Object> context = new HashMap<>();
        context.put("error", throwable.getMessage());
        context.put("method", "onerror");
        try (OriginatingUser.Binding session = bindSession(user, headers)) {
            inSessionTenant(headers, () -> getProcessor().processEvent(endpoint, context));
        } catch (SuspendedTenantException e) {
            logger.warn("[websocket] Endpoint '{}' handled no error: {}", endpoint, e.getMessage());
        } catch (Exception e) {
            if (logger.isErrorEnabled()) {
                logger.error(e.getMessage(), e);
            }
        }
        return PROCESSING_FAILED;
    }

    /**
     * Binds the session's user and the language it was opened in until the returned binding is closed,
     * which restores what the thread had. A session that named no language binds none: the handler
     * reads the default, never a language an earlier frame left on the thread.
     */
    private static OriginatingUser.Binding bindSession(Principal user, SimpMessageHeaderAccessor headers) {
        Map<String, Object> attributes = headers == null ? null : headers.getSessionAttributes();
        Object language = attributes == null ? null : attributes.get(SESSION_LANGUAGE_ATTRIBUTE);
        return OriginatingUser.bind(user == null ? null : user.getName(), language instanceof String code ? code : null);
    }

    /**
     * Runs a frame's handler in the tenant the session was opened in, and leaves the thread in the
     * tenant it had. A frame of a tenant suspended since the handshake is refused: a suspended tenant
     * runs nothing. A session that keeps no tenant - its handshake ran in none, or it is authenticated
     * by the bearer token of its CONNECT frame, which nothing has admitted to the handshake's tenant -
     * is handled in none.
     */
    private Object inSessionTenant(SimpMessageHeaderAccessor headers, CallableResultAndException<Object, Exception> frame)
            throws Exception {
        Map<String, Object> attributes = headers == null ? null : headers.getSessionAttributes();
        if (attributes == null || !(attributes.get(SESSION_TENANT_ATTRIBUTE) instanceof Tenant tenant)) {
            return frame.call();
        }
        if (!tenant.isDefault() && tenantContext.isSuspended(tenant.getId())) {
            throw new SuspendedTenantException(tenant.getId());
        }
        return tenantContext.execute(tenant, frame);
    }

    /** A frame of a session whose tenant was suspended after the handshake. */
    private static final class SuspendedTenantException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        SuspendedTenantException(String tenantId) {
            super("the tenant [" + tenantId + "] of the session is suspended");
        }
    }
}
