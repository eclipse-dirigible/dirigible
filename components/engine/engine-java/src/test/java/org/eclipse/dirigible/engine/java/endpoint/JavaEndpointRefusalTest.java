/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.engine.java.endpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.engine.java.controller.ControllerInvoker;
import org.eclipse.dirigible.engine.java.controller.ControllerRouter;
import org.eclipse.dirigible.engine.java.handler.JavaHandler;
import org.eclipse.dirigible.engine.java.runtime.JavaClassRegistry;
import org.eclipse.dirigible.engine.java.runtime.LoadedHandler;
import org.eclipse.dirigible.sdk.db.ValidationException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.databind.ObjectMapper;

/**
 * dirigible #9545: a refusal a {@link JavaHandler} throws is answered as one - the 400 / 409 with
 * its key, logged at DEBUG - as from a controller method; anything else stays a 500 without its
 * text, logged at ERROR.
 */
class JavaEndpointRefusalTest {

    private final Logger invokerLog = (Logger) LoggerFactory.getLogger(ControllerInvoker.class);

    private final ListAppender<ILoggingEvent> logged = new ListAppender<>();

    @BeforeEach
    void capture() {
        logged.start();
        invokerLog.addAppender(logged);
    }

    @AfterEach
    void release() {
        invokerLog.detachAppender(logged);
    }

    @Test
    void a_handlers_validation_refusal_is_answered_400_with_its_key() throws Exception {
        MockHttpServletResponse response = post(Validating.class);

        assertEquals(400, response.getStatus());
        Map<?, ?> body = body(response);
        assertEquals("app:app-model.checks.amountPositive", body.get("messageKey"));
        assertEquals("The amount must be positive", body.get("message"));
        assertEquals("Amount", body.get("field"));
        assertEquals(List.of(), errors());
    }

    @Test
    void a_handlers_platform_refusal_is_answered_409_with_its_key() throws Exception {
        MockHttpServletResponse response = post(Conflicting.class);

        assertEquals(409, response.getStatus());
        Map<?, ?> body = body(response);
        assertEquals("app:refusals.issues.completeFromIssuesPage", body.get("messageKey"));
        assertEquals("Complete this task from the issue's page.", body.get("message"));
        assertEquals(List.of(), errors());
    }

    @Test
    void a_handlers_fault_is_answered_500_without_its_text_and_logged_at_error() throws Exception {
        MockHttpServletResponse response = post(Failing.class);

        assertEquals(500, response.getStatus());
        assertFalse(response.getContentAsString()
                            .contains("secret"),
                response.getContentAsString());
        assertNull(body(response).get("message"));
        assertEquals(1, errors().size());
    }

    private MockHttpServletResponse post(Class<? extends JavaHandler> handler) {
        JavaClassRegistry registry = mock(JavaClassRegistry.class);
        when(registry.find("app", handler.getName())).thenReturn(
                Optional.of(new LoadedHandler("app", handler.getName(), handler.getClassLoader(), handler)));
        ControllerRouter router = mock(ControllerRouter.class);
        when(router.match(any(HttpMethod.class), any(String.class), any(String.class))).thenReturn(Optional.empty());
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        ControllerInvoker invoker = new ControllerInvoker(beans.getBeanProvider(ObjectMapper.class),
                beans.getBeanProvider(org.eclipse.dirigible.components.base.refusal.RefusalMessages.class));
        JavaEndpoint endpoint = new JavaEndpoint(registry, router, invoker);
        MockHttpServletResponse response = new MockHttpServletResponse();
        endpoint.post("app", "/" + handler.getName()
                                          .replace('.', '/'),
                new MockHttpServletRequest("POST", "/services/java/app"), response);
        return response;
    }

    private static Map<?, ?> body(MockHttpServletResponse response) throws Exception {
        return new ObjectMapper().readValue(response.getContentAsString(StandardCharsets.UTF_8), Map.class);
    }

    private List<ILoggingEvent> errors() {
        return logged.list.stream()
                          .filter(event -> event.getLevel() == Level.ERROR)
                          .toList();
    }

    public static class Validating implements JavaHandler {

        @Override
        public void handle(HttpServletRequest request, HttpServletResponse response) {
            throw new ValidationException("The amount must be positive", "app:app-model.checks.amountPositive", Map.of(), "Amount");
        }
    }

    public static class Conflicting implements JavaHandler {

        @Override
        public void handle(HttpServletRequest request, HttpServletResponse response) {
            throw Refusal.conflict("app:refusals.issues.completeFromIssuesPage", "Complete this task from the issue's page.");
        }
    }

    public static class Failing implements JavaHandler {

        @Override
        public void handle(HttpServletRequest request, HttpServletResponse response) {
            throw new IllegalStateException("secret internal state");
        }
    }
}
