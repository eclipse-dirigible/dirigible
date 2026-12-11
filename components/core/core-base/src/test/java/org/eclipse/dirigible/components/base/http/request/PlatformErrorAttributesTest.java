/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.base.http.request;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.web.error.ErrorAttributeOptions;
import org.springframework.boot.web.error.ErrorAttributeOptions.Include;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.server.ResponseStatusException;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.ServletException;

/**
 * A failure nobody handled answers 500 without its text (#9097), except to the IDE; a failure the
 * code answered on purpose keeps its message.
 */
class PlatformErrorAttributesTest {

    private static final String SECRET = "relation \"CUSTOMER_SECRETS\" does not exist";

    @Test
    void an_unhandled_failure_of_an_application_request_has_no_message() {
        Map<String, Object> attributes = attributes("/services/java/shop/Orders", 500, new SQLException(SECRET));

        assertFalse(attributes.containsKey("message"), "the failure's text must not reach the body, got: " + attributes);
        assertEquals("req-1", attributes.get(RequestIds.MDC_KEY), "the body names the request the log names");
        assertEquals(500, attributes.get("status"));
    }

    @Test
    void an_unhandled_failure_wrapped_by_the_servlet_has_no_message_either() {
        Map<String, Object> attributes =
                attributes("/services/java/shop/Orders", 500, new ServletException(new IllegalStateException(SECRET)));

        assertFalse(attributes.containsKey("message"));
    }

    @Test
    void an_unhandled_failure_of_an_ide_request_keeps_its_message_for_the_developer() {
        Map<String, Object> attributes = attributes("/services/ide/workspaces/w/p", 500, new IllegalStateException(SECRET));

        assertEquals(SECRET, attributes.get("message"));
    }

    /** The Database shell is a staff shell: its reader troubleshoots from the message (#9124). */
    @Test
    void an_unhandled_failure_of_a_database_shell_request_keeps_its_message() {
        Map<String, Object> attributes =
                attributes("/services/data/metadata/X", 500, new ServletException(new IllegalStateException(SECRET)));

        assertEquals(SECRET, attributes.get("message"));
    }

    /** The tenant export is called by the tenant owner's Settings, not by the Database shell. */
    @Test
    void an_unhandled_failure_of_the_tenant_export_has_no_message() {
        assertFalse(attributes("/services/data/tenant-export", 500, new IllegalStateException(SECRET)).containsKey("message"));
        assertFalse(attributes("/services/data/tenant-export/42/archive", 500, new IllegalStateException(SECRET)).containsKey("message"));
    }

    /** The Monitoring shell is a staff shell: its operator troubleshoots from the message (#9125). */
    @Test
    void an_unhandled_failure_of_a_monitoring_request_keeps_its_message() {
        assertEquals(SECRET, attributes("/services/jobs", 500, new IllegalStateException(SECRET)).get("message"));
        assertEquals(SECRET, attributes("/services/jobs/trigger/p/a.job", 500, new IllegalStateException(SECRET)).get("message"));
        assertEquals(SECRET, attributes("/services/bpm/bpm-processes/instance", 500, new IllegalStateException(SECRET)).get("message"));
        assertEquals(SECRET, attributes("/services/issues/operator/7/decision", 500, new IllegalStateException(SECRET)).get("message"));
    }

    /**
     * The process tasks and the Inbox are any signed-in user's, a reporter's issues the reporter's.
     */
    @Test
    void an_unhandled_failure_of_a_task_or_of_a_reporters_issue_has_no_message() {
        assertFalse(attributes("/services/bpm/bpm-processes/tasks", 500, new IllegalStateException(SECRET)).containsKey("message"));
        assertFalse(attributes("/services/bpm/bpm-processes/tasks/42", 500, new IllegalStateException(SECRET)).containsKey("message"));
        assertFalse(attributes("/services/inbox/tasks/42", 500, new IllegalStateException(SECRET)).containsKey("message"));
        assertFalse(attributes("/services/issues/7/messages", 500, new IllegalStateException(SECRET)).containsKey("message"));
        assertFalse(attributes("/services/issues/operatorX", 500, new IllegalStateException(SECRET)).containsKey("message"));
        assertFalse(attributes("/services/jobsX", 500, new IllegalStateException(SECRET)).containsKey("message"));
    }

    /**
     * A ResponseStatusException reaches the error page as Spring's resolver sends it: a reason, no
     * exception.
     */
    @Test
    void a_reason_the_code_gave_on_purpose_is_kept() {
        MockHttpServletRequest request = request("/services/java/shop/Orders", 500);
        request.setAttribute(RequestDispatcher.ERROR_MESSAGE, "Try again later.");

        assertEquals("Try again later.", attributes(request).get("message"));
    }

    @Test
    void an_error_response_left_for_the_error_page_keeps_its_text() {
        Map<String, Object> attributes = attributes("/services/java/shop/Orders", 503,
                new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Try again later."));

        assertTrue(String.valueOf(attributes.get("message"))
                         .contains("Try again later."));
    }

    @Test
    void a_client_error_is_not_touched() {
        Map<String, Object> attributes = attributes("/services/java/shop/Orders", 400, new IllegalArgumentException("Bad value"));

        assertEquals("Bad value", attributes.get("message"));
    }

    private static Map<String, Object> attributes(String path, int status, Throwable error) {
        MockHttpServletRequest request = request(path, status);
        request.setAttribute(RequestDispatcher.ERROR_EXCEPTION, error);
        return attributes(request);
    }

    private static MockHttpServletRequest request(String path, int status) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/error");
        request.setAttribute(RequestDispatcher.ERROR_STATUS_CODE, status);
        request.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, path);
        request.setAttribute(RequestIds.ATTRIBUTE, "req-1");
        return request;
    }

    /**
     * The options the platform's error controller builds the body with: the defaults and the message.
     */
    private static Map<String, Object> attributes(MockHttpServletRequest request) {
        return new PlatformErrorAttributes().getErrorAttributes(new ServletWebRequest(request), ErrorAttributeOptions.defaults()
                                                                                                                     .including(
                                                                                                                             Include.MESSAGE));
    }
}
