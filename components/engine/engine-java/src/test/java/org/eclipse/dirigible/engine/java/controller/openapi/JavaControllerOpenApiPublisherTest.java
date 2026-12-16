/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.engine.java.controller.openapi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.eclipse.dirigible.components.openapi.domain.OpenAPI;
import org.eclipse.dirigible.components.openapi.service.OpenAPIService;
import org.eclipse.dirigible.sdk.http.Body;
import org.eclipse.dirigible.sdk.http.Controller;
import org.eclipse.dirigible.sdk.http.Get;
import org.eclipse.dirigible.sdk.http.PathParam;
import org.eclipse.dirigible.sdk.http.Post;
import org.eclipse.dirigible.sdk.http.QueryParam;
import org.eclipse.dirigible.sdk.security.Roles;
import org.eclipse.dirigible.engine.java.controller.ControllerClassConsumer;
import org.eclipse.dirigible.engine.java.controller.ControllerEntry;
import org.eclipse.dirigible.engine.java.controller.ControllerRouter;
import org.eclipse.dirigible.engine.java.controller.schema.OperationSchemas;
import org.eclipse.dirigible.sdk.db.Column;
import org.eclipse.dirigible.sdk.db.Id;
import org.eclipse.dirigible.sdk.platform.Documentation;
import org.eclipse.dirigible.engine.java.spi.LoadedClass;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import io.swagger.v3.parser.OpenAPIV3Parser;
import io.swagger.v3.parser.core.models.SwaggerParseResult;

class JavaControllerOpenApiPublisherTest {

    private final ControllerRouter router = new ControllerRouter();

    private final ControllerClassConsumer consumer = new ControllerClassConsumer(router, Optional.empty(),
            org.eclipse.dirigible.engine.java.component.TestComponentContainers.of(Sample.class));

    @Test
    void publish_persists_a_valid_openapi_fragment() throws Exception {
        OpenAPIService service = mock(OpenAPIService.class);
        when(service.findByLocation(any())).thenReturn(List.of());
        JavaControllerOpenApiPublisher publisher = new JavaControllerOpenApiPublisher(service, new ObjectMapper());

        ControllerEntry entry = consumer.build(loaded(Sample.class));
        publisher.publish(entry);

        ArgumentCaptor<OpenAPI> captor = ArgumentCaptor.forClass(OpenAPI.class);
        verify(service, atLeastOnce()).save(captor.capture());

        OpenAPI saved = captor.getValue();
        // Location anchored to the controller's .java source path so the framework's orphan
        // cleanup (which deletes OpenAPI artefacts whose location doesn't resolve to a registry
        // resource) doesn't wipe it between rebuilds.
        assertEquals("/p/" + Sample.class.getName()
                                         .replace('.', '/')
                + ".java", saved.getLocation());
        assertEquals(Sample.class.getName(), saved.getName());

        JsonNode root = new ObjectMapper().readTree(saved.getContent());
        assertEquals("3.0.0", root.get("openapi")
                                  .asText());
        assertEquals("Sample", root.get("info")
                                   .get("title")
                                   .asText());

        JsonNode paths = root.get("paths");
        String basePath = "/services/java/p/" + Sample.class.getName()
                                                            .replace('.', '/');

        assertTrue(paths.has(basePath + "/list"));
        assertTrue(paths.has(basePath + "/{id}"));
        assertTrue(paths.has(basePath));

        JsonNode createOp = paths.get(basePath)
                                 .get("post");
        assertTrue(createOp.has("requestBody"));
        // Roles annotation surfaced as a security requirement.
        assertTrue(createOp.has("security"));

        JsonNode byIdOp = paths.get(basePath + "/{id}")
                               .get("get");
        JsonNode parameters = byIdOp.get("parameters");
        assertEquals(1, parameters.size());
        assertEquals("id", parameters.get(0)
                                     .get("name")
                                     .asText());
        assertEquals("path", parameters.get(0)
                                       .get("in")
                                       .asText());
    }

    @Test
    void an_operation_is_described_by_the_schemas_the_tool_list_shows() throws Exception {
        OpenAPIService service = mock(OpenAPIService.class);
        when(service.findByLocation(any())).thenReturn(List.of());
        JavaControllerOpenApiPublisher publisher = new JavaControllerOpenApiPublisher(service, new ObjectMapper());
        ControllerClassConsumer typedConsumer = new ControllerClassConsumer(router, Optional.empty(),
                org.eclipse.dirigible.engine.java.component.TestComponentContainers.of(Typed.class));

        ControllerEntry entry = typedConsumer.build(loaded(Typed.class));
        publisher.publish(entry);
        ArgumentCaptor<OpenAPI> captor = ArgumentCaptor.forClass(OpenAPI.class);
        verify(service, atLeastOnce()).save(captor.capture());
        String content = captor.getValue()
                               .getContent();

        // the aggregator's parser takes the fragment as it is
        SwaggerParseResult parsed = new OpenAPIV3Parser().readContents(content);
        assertTrue(parsed.getMessages() == null || parsed.getMessages()
                                                         .isEmpty(),
                String.valueOf(parsed.getMessages()));

        JsonNode operation = new ObjectMapper().readTree(content)
                                               .get("paths")
                                               .get("/services/java/p/" + Typed.class.getName()
                                                                                     .replace('.', '/')
                                                       + "/{id}")
                                               .get("get");
        JsonNode result = operation.at("/responses/200/content/application~1json/schema");
        assertEquals(JavaControllerOpenApiPublisher.openApi30(OperationSchemas.result(entry.routes()
                                                                                           .get(0)
                                                                                           .method())
                                                                              .orElseThrow()),
                result);
        // the one difference from the tool list: a value that may be null
        assertEquals("string", result.at("/properties/Name/type")
                                     .asString());
        assertTrue(result.at("/properties/Name/nullable")
                         .asBoolean());
        assertEquals("Id", result.at("/required/0")
                                 .asString());
        assertEquals("The number of the order", operation.at("/parameters/0/description")
                                                         .asString());
        assertEquals("The number of the order", operation.at("/parameters/0/schema/description")
                                                         .asString());
    }

    @Test
    void retract_deletes_existing_artefact() {
        OpenAPIService service = mock(OpenAPIService.class);
        String location = "/p/demo/Sample.java";
        OpenAPI existing = new OpenAPI(location, "demo.Sample", "x");
        when(service.findByLocation(location)).thenReturn(List.of(existing));
        JavaControllerOpenApiPublisher publisher = new JavaControllerOpenApiPublisher(service, new ObjectMapper());

        publisher.retract("p", "demo.Sample");

        verify(service).delete(existing);
    }

    @Controller
    @Roles({"DEVELOPER"})
    static class Sample {

        @Get("/list")
        public List<String> list(@QueryParam("limit") Integer limit) {
            return List.of();
        }

        @Get("/{id}")
        public String byId(@PathParam("id") Long id) {
            return id.toString();
        }

        @Post
        public String create(@Body Payload p) {
            return p.name;
        }

        static class Payload {
            public String name;
        }
    }

    @Controller
    static class Typed {

        @Get("/{id}")
        public OrderEntity byId(@PathParam("id") @Documentation("The number of the order") int id) {
            OrderEntity order = new OrderEntity();
            order.Id = id;
            return order;
        }
    }

    public static class OrderEntity {

        @Id
        @Column(name = "ORDER_ID")
        public Integer Id;

        @Column(name = "ORDER_NAME")
        @Documentation("What the order is for")
        public String Name;
    }

    private static LoadedClass loaded(Class<?> type) {
        return new LoadedClass("p", type.getName(), type, type.getClassLoader());
    }
}
