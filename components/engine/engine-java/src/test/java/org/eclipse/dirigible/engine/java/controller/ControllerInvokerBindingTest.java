/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.engine.java.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.eclipse.dirigible.components.base.refusal.RefusalMessages;
import org.eclipse.dirigible.sdk.db.ConcurrentWriteException;
import org.eclipse.dirigible.sdk.http.Body;
import org.eclipse.dirigible.sdk.http.Controller;
import org.eclipse.dirigible.sdk.http.Get;
import org.eclipse.dirigible.sdk.http.PathParam;
import org.eclipse.dirigible.sdk.http.Post;
import org.eclipse.dirigible.sdk.http.QueryParam;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.ObjectMapper;

import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

class ControllerInvokerBindingTest {

    private ControllerRouter router;

    private ControllerClassConsumer consumer;

    private ControllerInvoker invoker;

    @BeforeEach
    void setUp() {
        router = new ControllerRouter();
        consumer = new ControllerClassConsumer(router, Optional.empty(),
                org.eclipse.dirigible.engine.java.component.TestComponentContainers.of(Demo.class));
        invoker = new ControllerInvoker(new ObjectMapper());
    }

    @Test
    void path_param_long_is_coerced() {
        ControllerEntry entry = consumer.build(loaded(Demo.class));
        Route route = entry.routes()
                           .stream()
                           .filter(r -> r.method()
                                         .getName()
                                         .equals("byId"))
                           .findFirst()
                           .orElseThrow();

        FakeResponse resp = new FakeResponse();
        invoker.invoke(new RouteMatch(entry, route, Map.of("id", "42")), mockRequest(null), resp);

        assertEquals(200, resp.status());
        assertEquals("got-42", resp.body());
    }

    /**
     * #9352: a date query parameter is read as an ISO date, absent when not sent, and a value that is
     * not a date is refused about the parameter like any other value that does not bind.
     */
    @Test
    void a_date_query_param_is_an_iso_date() throws Exception {
        ControllerEntry entry = consumer.build(loaded(Demo.class));
        Route since = entry.routes()
                           .stream()
                           .filter(r -> r.method()
                                         .getName()
                                         .equals("since"))
                           .findFirst()
                           .orElseThrow();

        HttpServletRequest sent = mockRequest(null);
        when(sent.getParameter("from")).thenReturn("2026-03-01");
        FakeResponse read = new FakeResponse();
        invoker.invoke(new RouteMatch(entry, since, Map.of()), sent, read);
        assertEquals("from=2026-03-01", read.body());

        FakeResponse absent = new FakeResponse();
        invoker.invoke(new RouteMatch(entry, since, Map.of()), mockRequest(null), absent);
        assertEquals("from=null", absent.body());

        HttpServletRequest wrong = mockRequest(null);
        when(wrong.getParameter("from")).thenReturn("01.03.2026");
        FakeResponse refused = new FakeResponse();
        invoker.invoke(new RouteMatch(entry, since, Map.of()), wrong, refused);
        assertEquals(HttpStatus.BAD_REQUEST.value(), refused.getStatus(), refused.body());
        Map<?, ?> body = new ObjectMapper().readValue(refused.body(), Map.class);
        assertEquals("application-core:refusals.request.invalidValue", body.get("messageKey"), refused.body());
        assertEquals("from", body.get("field"), refused.body());
    }

    @Test
    void string_return_defaults_to_text_plain() {
        ControllerEntry entry = consumer.build(loaded(Demo.class));
        Route route = entry.routes()
                           .stream()
                           .filter(r -> r.method()
                                         .getName()
                                         .equals("byId"))
                           .findFirst()
                           .orElseThrow();

        FakeResponse resp = new FakeResponse();
        invoker.invoke(new RouteMatch(entry, route, Map.of("id", "42")), mockRequest(null), resp);

        assertEquals("text/plain;charset=UTF-8", resp.getContentType());
    }

    @Test
    void string_return_keeps_an_explicitly_set_content_type() {
        // A controller returning a JSON string may set the content type itself (via
        // sdk.http.Response.setContentType) - the dispatcher must not stamp text/plain over it.
        ControllerEntry entry = consumer.build(loaded(Demo.class));
        Route route = entry.routes()
                           .stream()
                           .filter(r -> r.method()
                                         .getName()
                                         .equals("byId"))
                           .findFirst()
                           .orElseThrow();

        FakeResponse resp = new FakeResponse();
        resp.setContentType("application/json");
        invoker.invoke(new RouteMatch(entry, route, Map.of("id", "42")), mockRequest(null), resp);

        assertEquals("application/json", resp.getContentType());
        assertEquals("got-42", resp.body());
    }

    @Test
    void query_param_can_be_missing_for_boxed_type() {
        ControllerEntry entry = consumer.build(loaded(Demo.class));
        Route route = entry.routes()
                           .stream()
                           .filter(r -> r.method()
                                         .getName()
                                         .equals("list"))
                           .findFirst()
                           .orElseThrow();

        FakeResponse resp = new FakeResponse();
        invoker.invoke(new RouteMatch(entry, route, Map.of()), mockRequest(null), resp);
        // Demo.list returns "limit=null" when limit is null.
        assertEquals("limit=null", resp.body());
    }

    @Test
    void body_param_is_deserialized() throws Exception {
        ControllerEntry entry = consumer.build(loaded(Demo.class));
        Route route = entry.routes()
                           .stream()
                           .filter(r -> r.method()
                                         .getName()
                                         .equals("create"))
                           .findFirst()
                           .orElseThrow();

        FakeResponse resp = new FakeResponse();
        invoker.invoke(new RouteMatch(entry, route, Map.of()), mockRequest("{\"name\":\"X\"}"), resp);
        assertEquals("name=X", resp.body());
    }

    @Test
    void invalid_path_param_yields_400() {
        ControllerEntry entry = consumer.build(loaded(Demo.class));
        Route route = entry.routes()
                           .stream()
                           .filter(r -> r.method()
                                         .getName()
                                         .equals("byId"))
                           .findFirst()
                           .orElseThrow();

        FakeResponse response = new FakeResponse();
        invoker.invoke(new RouteMatch(entry, route, Map.of("id", "abc")), mockRequest(null), response);
        assertEquals(HttpStatus.BAD_REQUEST.value(), response.getStatus());
        assertTrue(response.body()
                           .contains("\"status\":400"),
                response.body());
    }

    /**
     * #8099, #8856: a query or path value that does not parse is refused with the platform catalog's
     * sentence about the parameter it names - never with the JDK's {@code NumberFormatException} text
     * ({@code For input string}) or the value itself.
     */
    @Test
    void an_unparsable_query_or_path_value_is_refused_without_the_exception_text() throws Exception {
        ControllerEntry entry = consumer.build(loaded(Demo.class));
        Route list = entry.routes()
                          .stream()
                          .filter(r -> r.method()
                                        .getName()
                                        .equals("list"))
                          .findFirst()
                          .orElseThrow();
        HttpServletRequest request = mockRequest(null);
        when(request.getParameter("limit")).thenReturn("abc");
        FakeResponse queryResponse = new FakeResponse();
        invoker.invoke(new RouteMatch(entry, list, Map.of()), request, queryResponse);
        assertEquals(HttpStatus.BAD_REQUEST.value(), queryResponse.getStatus(), queryResponse.body());
        Map<?, ?> queryBody = new ObjectMapper().readValue(queryResponse.body(), Map.class);
        assertEquals("The value entered is not valid.", queryBody.get("message"), queryResponse.body());
        assertEquals("application-core:refusals.request.invalidValue", queryBody.get("messageKey"), queryResponse.body());
        assertEquals("limit", queryBody.get("field"), queryResponse.body());

        Route byId = entry.routes()
                          .stream()
                          .filter(r -> r.method()
                                        .getName()
                                        .equals("byId"))
                          .findFirst()
                          .orElseThrow();
        FakeResponse pathResponse = new FakeResponse();
        invoker.invoke(new RouteMatch(entry, byId, Map.of("id", "99999999999999999999")), mockRequest(null), pathResponse);
        assertEquals(HttpStatus.BAD_REQUEST.value(), pathResponse.getStatus(), pathResponse.body());
        Map<?, ?> pathBody = new ObjectMapper().readValue(pathResponse.body(), Map.class);
        assertEquals("The value entered is not valid.", pathBody.get("message"), pathResponse.body());
        assertEquals("id", pathBody.get("field"), pathResponse.body());
    }

    @Test
    void invalid_body_yields_400() {
        ControllerEntry entry = consumer.build(loaded(Demo.class));
        Route route = entry.routes()
                           .stream()
                           .filter(r -> r.method()
                                         .getName()
                                         .equals("create"))
                           .findFirst()
                           .orElseThrow();

        FakeResponse response = new FakeResponse();
        invoker.invoke(new RouteMatch(entry, route, Map.of()), mockRequest("not json"), response);
        assertEquals(HttpStatus.BAD_REQUEST.value(), response.getStatus());
        assertTrue(response.body()
                           .contains("\"status\":400"),
                response.body());
        // what Jackson said goes to the log only (#8856)
        assertTrue(response.body()
                           .contains("\"message\":\"The request could not be read.\""),
                response.body());
    }

    /**
     * A fraction sent for a whole-number field is refused about that field, never truncated (#8178) -
     * the sentence from the platform catalog, the field in the body's {@code field} (#8856). Built
     * through the Spring constructor, which is where production configures the mapper.
     */
    @Test
    void a_fraction_for_a_whole_number_field_yields_400_naming_the_field() {
        ControllerInvoker springInvoker = new ControllerInvoker(new StaticListableBeanFactory().getBeanProvider(ObjectMapper.class),
                new StaticListableBeanFactory().getBeanProvider(RefusalMessages.class));
        ControllerEntry entry = consumer.build(loaded(Demo.class));
        Route route = entry.routes()
                           .stream()
                           .filter(r -> r.method()
                                         .getName()
                                         .equals("count"))
                           .findFirst()
                           .orElseThrow();

        for (String fraction : List.of("2.9", "1.5", "2.0", "1e1")) {
            FakeResponse response = new FakeResponse();
            springInvoker.invoke(new RouteMatch(entry, route, Map.of()), mockRequest("{\"count\":" + fraction + "}"), response);
            assertEquals(HttpStatus.BAD_REQUEST.value(), response.getStatus(), fraction + ": " + response.body());
            assertTrue(response.body()
                               .contains("\"message\":\"Enter a whole number.\""),
                    response.body());
            assertTrue(response.body()
                               .contains("\"field\":\"count\""),
                    response.body());
        }

        FakeResponse whole = new FakeResponse();
        springInvoker.invoke(new RouteMatch(entry, route, Map.of()), mockRequest("{\"count\":3}"), whole);
        assertEquals("count=3", whole.body());
    }

    @Test
    void method_throwing_yields_500() {
        ControllerEntry entry = consumer.build(loaded(Demo.class));
        Route route = entry.routes()
                           .stream()
                           .filter(r -> r.method()
                                         .getName()
                                         .equals("boom"))
                           .findFirst()
                           .orElseThrow();

        FakeResponse response = new FakeResponse();
        invoker.invoke(new RouteMatch(entry, route, Map.of()), mockRequest(null), response);
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR.value(), response.getStatus());
    }

    @Test
    void validation_exception_yields_400() {
        ControllerEntry entry = consumer.build(loaded(Demo.class));
        Route route = entry.routes()
                           .stream()
                           .filter(r -> r.method()
                                         .getName()
                                         .equals("reject"))
                           .findFirst()
                           .orElseThrow();

        FakeResponse response = new FakeResponse();
        invoker.invoke(new RouteMatch(entry, route, Map.of()), mockRequest(null), response);
        // A domain validation (checks: gate, capacity guard, hand-written) is a user-fixable client
        // error - the dispatcher maps ValidationException to 400 with the authored message, not a 500 -
        // and the message must REACH THE CALLER in the body (Spring Boot 4 drops the exception reason).
        assertEquals(HttpStatus.BAD_REQUEST.value(), response.getStatus());
        assertTrue(response.body()
                           .contains("debits must equal credits"),
                response.body());
    }

    @Test
    void a_translated_refusal_and_warning_carry_their_key_and_params() throws Exception {
        ControllerEntry entry = consumer.build(loaded(Demo.class));
        for (String name : List.of("rejectKeyed", "warnKeyed")) {
            Route route = entry.routes()
                               .stream()
                               .filter(r -> r.method()
                                             .getName()
                                             .equals(name))
                               .findFirst()
                               .orElseThrow();
            FakeResponse response = new FakeResponse();
            invoker.invoke(new RouteMatch(entry, route, Map.of()), mockRequest(null), response);
            Map<?, ?> body = new ObjectMapper().readValue(response.body(), Map.class);
            // #7611: the key and the parameters ride next to the resolved text, so a client can
            // render the message again in another language.
            Map<?, ?> carrier = "rejectKeyed".equals(name) ? body : (Map<?, ?>) ((List<?>) body.get("warnings")).get(0);
            assertEquals("billing:billing-model.checks.Invoice_zeroLines", carrier.get("messageKey"), response.body());
            assertEquals(Map.of("count", 2), carrier.get("messageParams"), response.body());
            assertEquals("2 line(s) at price zero", carrier.get("message"), response.body());
        }
    }

    @Test
    void a_refusal_about_one_property_names_it_as_field() throws Exception {
        ControllerEntry entry = consumer.build(loaded(Demo.class));
        for (Map.Entry<String, Integer> expected : Map.of("rejectField", 400, "conflictField", 409)
                                                      .entrySet()) {
            Route route = entry.routes()
                               .stream()
                               .filter(r -> r.method()
                                             .getName()
                                             .equals(expected.getKey()))
                               .findFirst()
                               .orElseThrow();
            FakeResponse response = new FakeResponse();
            invoker.invoke(new RouteMatch(entry, route, Map.of()), mockRequest(null), response);
            Map<?, ?> body = new ObjectMapper().readValue(response.body(), Map.class);
            // #8596 / #8597: the form marks the field from the body, not from the (translated) sentence.
            assertEquals(expected.getValue(), response.getStatus(), response.body());
            assertEquals("rejectField".equals(expected.getKey()) ? "Rate" : "Sap", body.get("field"), response.body());
            assertTrue(((String) body.get("messageKey")).startsWith("billing:billing-model.checks.field"), response.body());
        }
    }

    /**
     * #8661: a write that collided with a business key is refused with the key's authored message and
     * 409, whichever endpoint made it - a generate action's run as much as a REST create - never the
     * driver's text as a 500.
     */
    @Test
    void duplicate_key_exception_yields_409_with_the_authored_message() throws Exception {
        ControllerEntry entry = consumer.build(loaded(Demo.class));
        Route route = entry.routes()
                           .stream()
                           .filter(r -> r.method()
                                         .getName()
                                         .equals("duplicateKey"))
                           .findFirst()
                           .orElseThrow();

        FakeResponse response = new FakeResponse();
        invoker.invoke(new RouteMatch(entry, route, Map.of()), mockRequest(null), response);

        assertEquals(HttpStatus.CONFLICT.value(), response.getStatus(), response.body());
        Map<?, ?> body = new ObjectMapper().readValue(response.body(), Map.class);
        assertEquals("This asset already has a depreciation document for this month", body.get("message"), response.body());
        assertEquals("assets:assets-model.checks.Depreciation_Asset_Period", body.get("messageKey"), response.body());
    }

    @Test
    void unconfirmed_warnings_yield_428_listing_them() throws Exception {
        ControllerEntry entry = consumer.build(loaded(Demo.class));
        Route route = entry.routes()
                           .stream()
                           .filter(r -> r.method()
                                         .getName()
                                         .equals("warn"))
                           .findFirst()
                           .orElseThrow();

        FakeResponse response = new FakeResponse();
        invoker.invoke(new RouteMatch(entry, route, Map.of()), mockRequest(null), response);
        // A soft `severity: warn` check (#7466) is neither a fault nor a refusal: the caller is told
        // which warnings to confirm, each with the code it echoes back in X-Confirm-Warnings.
        assertEquals(HttpStatus.PRECONDITION_REQUIRED.value(), response.getStatus());
        Map<?, ?> body = new ObjectMapper().readValue(response.body(), Map.class);
        assertEquals("ConfirmationRequired", body.get("errorType"));
        List<?> warnings = (List<?>) body.get("warnings");
        assertEquals(2, warnings.size());
        assertEquals(Map.of("code", "Customer.duplicate.0", "message", "A customer with this name exists"), warnings.get(0));
        assertEquals("Product.compare.1", ((Map<?, ?>) warnings.get(1)).get("code"));
    }

    @Test
    void delete_restriction_exception_yields_409() {
        ControllerEntry entry = consumer.build(loaded(Demo.class));
        Route route = entry.routes()
                           .stream()
                           .filter(r -> r.method()
                                         .getName()
                                         .equals("deleteMe"))
                           .findFirst()
                           .orElseThrow();

        FakeResponse response = new FakeResponse();
        invoker.invoke(new RouteMatch(entry, route, Map.of()), mockRequest(null), response);
        // whenTargetDeleted: restrict (#7547) - the row is well-formed, the refusal is about OTHER rows
        // that reference it right now, so it is a 409 Conflict, not a 400.
        assertEquals(HttpStatus.CONFLICT.value(), response.getStatus());
        assertTrue(response.body()
                           .contains("referenced by"),
                response.body());
    }

    @Test
    void a_translated_delete_refusal_carries_its_key_and_params() throws Exception {
        ControllerEntry entry = consumer.build(loaded(Demo.class));
        Route route = entry.routes()
                           .stream()
                           .filter(r -> r.method()
                                         .getName()
                                         .equals("deleteMeKeyed"))
                           .findFirst()
                           .orElseThrow();

        FakeResponse response = new FakeResponse();
        invoker.invoke(new RouteMatch(entry, route, Map.of()), mockRequest(null), response);
        Map<?, ?> body = new ObjectMapper().readValue(response.body(), Map.class);
        // #8569: the 409 keeps its readable message and adds the key and the parameters next to it.
        assertEquals(HttpStatus.CONFLICT.value(), response.getStatus());
        assertEquals("This Category is referenced by 2 Expense records, 1 Budget record and cannot be deleted", body.get("message"),
                response.body());
        assertEquals("ledger:ledger-model.checks.deleteReferenced", body.get("messageKey"), response.body());
        assertEquals(Map.of("entity", "Category", "references", "2 Expense records, 1 Budget record"), body.get("messageParams"),
                response.body());
    }

    @Test
    void concurrent_write_exception_yields_409() throws Exception {
        ControllerEntry entry = consumer.build(loaded(Demo.class));
        Route route = entry.routes()
                           .stream()
                           .filter(r -> r.method()
                                         .getName()
                                         .equals("collide"))
                           .findFirst()
                           .orElseThrow();

        FakeResponse response = new FakeResponse();
        invoker.invoke(new RouteMatch(entry, route, Map.of()), mockRequest(null), response);
        // Another writer changed the same rows mid-write and the write was rolled back whole (#7716):
        // a conflict the caller can repeat, not a server fault - refused with the platform's shared
        // sentence, whose key the body carries (#9539).
        assertEquals(HttpStatus.CONFLICT.value(), response.getStatus());
        Map<?, ?> body = new ObjectMapper().readValue(response.body(), Map.class);
        assertEquals(ConcurrentWriteException.COLLIDED_TEXT, body.get("message"), response.body());
        assertEquals("application-core:generated.checks.recordChangedConcurrently", body.get("messageKey"), response.body());
    }

    // --- fixtures --------------------------------------------------------------------------------

    @Controller
    static class Demo {

        @Get("/items/{id}")
        public String byId(@PathParam("id") long id) {
            return "got-" + id;
        }

        @Get("/list")
        public String list(@QueryParam("limit") Integer limit) {
            return "limit=" + limit;
        }

        @Get("/since")
        public String since(@QueryParam("from") java.time.LocalDate from) {
            return "from=" + from;
        }

        @Post
        public String create(@Body Payload payload) {
            return "name=" + payload.name;
        }

        @Post("/count")
        public String count(@Body Payload payload) {
            return "count=" + payload.count;
        }

        @Get("/boom")
        public String boom() {
            throw new RuntimeException("kaboom");
        }

        @Get("/warn")
        public String warn() {
            throw new org.eclipse.dirigible.sdk.db.ConfirmationRequiredException(
                    List.of(new org.eclipse.dirigible.sdk.db.Warning("Customer.duplicate.0", "A customer with this name exists"),
                            new org.eclipse.dirigible.sdk.db.Warning("Product.compare.1", "The price is zero")));
        }

        @Get("/reject-keyed")
        public String rejectKeyed() {
            throw new org.eclipse.dirigible.sdk.db.ValidationException("2 line(s) at price zero",
                    "billing:billing-model.checks.Invoice_zeroLines", Map.of("count", 2));
        }

        @Get("/reject-field")
        public String rejectField() {
            throw new org.eclipse.dirigible.sdk.db.ValidationException("The 'Rate' property is required",
                    "billing:billing-model.checks.fieldRequired", Map.of("label", "Rate"), "Rate");
        }

        @Get("/conflict-field")
        public String conflictField() {
            org.eclipse.dirigible.sdk.db.ValidationException refusal = new org.eclipse.dirigible.sdk.db.ValidationException(
                    "A UoM with this 'Sap' already exists", "billing:billing-model.checks.fieldDuplicate", Map.of("label", "Sap"), "Sap");
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.CONFLICT, refusal.getMessage(), refusal);
        }

        @Get("/duplicate-key")
        public String duplicateKey() {
            org.eclipse.dirigible.sdk.db.ValidationException refusal =
                    new org.eclipse.dirigible.sdk.db.ValidationException("This asset already has a depreciation document for this month",
                            "assets:assets-model.checks.Depreciation_Asset_Period", Map.of(), null);
            throw new org.eclipse.dirigible.sdk.db.DuplicateKeyException(refusal,
                    new RuntimeException("could not execute statement [Unique index or primary key violation]"));
        }

        @Get("/warn-keyed")
        public String warnKeyed() {
            throw new org.eclipse.dirigible.sdk.db.ConfirmationRequiredException(
                    List.of(new org.eclipse.dirigible.sdk.db.Warning("Invoice.itemsCompare.0", "2 line(s) at price zero",
                            "billing:billing-model.checks.Invoice_zeroLines", Map.of("count", 2))));
        }

        @Get("/reject")
        public String reject() {
            throw new org.eclipse.dirigible.sdk.db.ValidationException("debits must equal credits");
        }

        @Get("/delete-me")
        public String deleteMe() {
            throw new org.eclipse.dirigible.sdk.db.DeleteRestrictionException("This Category is referenced by Expense records");
        }

        @Get("/delete-me-keyed")
        public String deleteMeKeyed() {
            throw new org.eclipse.dirigible.sdk.db.DeleteRestrictionException(
                    "This Category is referenced by 2 Expense records, 1 Budget record and cannot be deleted",
                    "ledger:ledger-model.checks.deleteReferenced",
                    Map.of("entity", "Category", "references", "2 Expense records, 1 Budget record"));
        }

        @Get("/collide")
        public String collide() {
            throw ConcurrentWriteException.collided(new IllegalStateException("Unexpected row count (expected row count 1 but was 0)"));
        }
    }

    static class Payload {
        public String name;
        public Integer count;
    }

    // --- HTTP test plumbing ----------------------------------------------------------------------

    static org.eclipse.dirigible.engine.java.spi.LoadedClass loaded(Class<?> type) {
        return new org.eclipse.dirigible.engine.java.spi.LoadedClass("p", type.getName(), type, type.getClassLoader());
    }

    // Mockito hands the in-memory stream to the controller under test; ByteArrayInputStream.close()
    // is a no-op so leaving it open is harmless, and try-with-resources here would close it before
    // the test consumes it. Suppressing CodeQL's java/input-resource-leak.
    @SuppressWarnings("resource")
    static HttpServletRequest mockRequest(String body) {
        HttpServletRequest req = mock(HttpServletRequest.class);
        if (body != null) {
            try {
                when(req.getInputStream()).thenReturn(new InMemoryServletInputStream(body));
            } catch (IOException ignored) {
                // mocks don't throw
            }
        }
        return req;
    }

    static class InMemoryServletInputStream extends ServletInputStream {
        private final ByteArrayInputStream in;

        InMemoryServletInputStream(String content) {
            this.in = new ByteArrayInputStream(content.getBytes());
        }

        @Override
        public int read() {
            return in.read();
        }

        @Override
        public boolean isFinished() {
            return in.available() == 0;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(jakarta.servlet.ReadListener readListener) {}
    }

    static class FakeResponse implements HttpServletResponse {

        private int status = 200;

        private String contentType;

        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        private final ServletOutputStream sos = new ServletOutputStream() {
            @Override
            public void write(int b) {
                out.write(b);
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setWriteListener(WriteListener writeListener) {}
        };

        public int status() {
            return status;
        }

        public String body() {
            return out.toString();
        }

        // --- the rest is boilerplate; we don't exercise it in tests ---------------------------

        @Override
        public void setStatus(int sc) {
            this.status = sc;
        }

        @Override
        public int getStatus() {
            return status;
        }

        @Override
        public void setContentType(String type) {
            this.contentType = type;
        }

        @Override
        public String getContentType() {
            return contentType;
        }

        @Override
        public ServletOutputStream getOutputStream() {
            return sos;
        }

        @Override
        public PrintWriter getWriter() {
            return new PrintWriter(out);
        }

        @Override
        public boolean isCommitted() {
            return false;
        }

        // Stubs — unused.
        @Override
        public void addCookie(jakarta.servlet.http.Cookie cookie) {}

        @Override
        public boolean containsHeader(String name) {
            return false;
        }

        @Override
        public String encodeURL(String url) {
            return url;
        }

        @Override
        public String encodeRedirectURL(String url) {
            return url;
        }

        @Override
        public void sendError(int sc, String msg) {}

        @Override
        public void sendError(int sc) {}

        @Override
        public void sendRedirect(String location) {}

        // Added in Jakarta Servlet 6.1 (Spring Boot 4) — unused in tests.
        @Override
        public void sendRedirect(String location, int sc, boolean clearBuffer) {}

        @Override
        public void setDateHeader(String name, long date) {}

        @Override
        public void addDateHeader(String name, long date) {}

        @Override
        public void setHeader(String name, String value) {}

        @Override
        public void addHeader(String name, String value) {}

        @Override
        public void setIntHeader(String name, int value) {}

        @Override
        public void addIntHeader(String name, int value) {}

        @Override
        public String getHeader(String name) {
            return null;
        }

        @Override
        public java.util.Collection<String> getHeaders(String name) {
            return List.of();
        }

        @Override
        public java.util.Collection<String> getHeaderNames() {
            return List.of();
        }

        @Override
        public String getCharacterEncoding() {
            return "UTF-8";
        }

        @Override
        public void setCharacterEncoding(String charset) {}

        @Override
        public void setContentLength(int len) {}

        @Override
        public void setContentLengthLong(long len) {}

        @Override
        public void setBufferSize(int size) {}

        @Override
        public int getBufferSize() {
            return 0;
        }

        @Override
        public void flushBuffer() {}

        @Override
        public void resetBuffer() {}

        @Override
        public void reset() {}

        @Override
        public void setLocale(java.util.Locale loc) {}

        @Override
        public java.util.Locale getLocale() {
            return java.util.Locale.US;
        }
    }
}
