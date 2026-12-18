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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;

import org.eclipse.dirigible.components.openapi.domain.OpenAPI;
import org.eclipse.dirigible.components.openapi.service.OpenAPIService;
import org.eclipse.dirigible.sdk.platform.Documentation;
import org.eclipse.dirigible.engine.java.controller.ControllerEntry;
import org.eclipse.dirigible.engine.java.controller.ParamBinding;
import org.eclipse.dirigible.engine.java.controller.Route;
import org.eclipse.dirigible.engine.java.controller.schema.OperationSchemas;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Reflects a {@link ControllerEntry} into a minimal OpenAPI 3.0 fragment and persists it through
 * {@link OpenAPIService} so the global aggregator at {@code /services/openapi} picks it up
 * automatically.
 *
 * <p>
 * Parameters, bodies and results are described by {@link OperationSchemas}, the schemas the Model
 * Context Protocol tool list shows for the same operation (#9349). Those are JSON Schema 2020-12
 * and the aggregated document is OpenAPI 3.0, so each is written through
 * {@link #openApi30(JsonNode)}: a value that may be {@code null} is {@code nullable: true} here, a
 * {@code ["string", "null"]} type there. Nothing else differs.
 */
@Component
public class JavaControllerOpenApiPublisher {

    private static final Logger LOGGER = LoggerFactory.getLogger(JavaControllerOpenApiPublisher.class);

    private static final String ENDPOINT_PREFIX = "/services/java/";

    private final OpenAPIService openAPIService;

    private final ObjectMapper objectMapper;

    @Autowired
    public JavaControllerOpenApiPublisher(OpenAPIService openAPIService, ObjectProvider<ObjectMapper> objectMapperProvider) {
        this.openAPIService = openAPIService;
        // Prefer the Spring-managed ObjectMapper; fall back to a default so the bean still wires up
        // in minimal test contexts where JacksonAutoConfiguration didn't register one.
        this.objectMapper = objectMapperProvider.getIfAvailable(ObjectMapper::new);
    }

    /** Test-friendly constructor — bypasses Spring's ObjectProvider. */
    JavaControllerOpenApiPublisher(OpenAPIService openAPIService, ObjectMapper objectMapper) {
        this.openAPIService = openAPIService;
        this.objectMapper = objectMapper;
    }

    /** Serialise and save an OpenAPI fragment for the controller. Best-effort — errors are logged. */
    public void publish(ControllerEntry entry) {
        try {
            String json = objectMapper.writeValueAsString(buildSpec(entry));
            String location = locationOf(entry.project(), entry.fqn());
            OpenAPI existing = openAPIService.findByLocation(location)
                                             .stream()
                                             .findFirst()
                                             .orElse(null);
            OpenAPI artefact = existing != null ? existing : new OpenAPI(location, entry.fqn(), "Java controller " + entry.fqn());
            artefact.setLocation(location);
            artefact.setName(entry.fqn());
            artefact.setType(OpenAPI.ARTEFACT_TYPE);
            artefact.setDescription("Java controller " + entry.fqn());
            artefact.setContent(json);
            artefact.updateKey();
            openAPIService.save(artefact);
        } catch (JacksonException e) {
            LOGGER.warn("Failed to build OpenAPI fragment for controller [{}]: {}", entry.fqn(), e.getMessage());
        } catch (RuntimeException e) {
            LOGGER.warn("Failed to persist OpenAPI fragment for controller [{}]: {}", entry.fqn(), e.getMessage(), e);
        }
    }

    /** Delete the previously-published fragment for a controller, if any. */
    public void retract(String project, String fqn) {
        try {
            String location = locationOf(project, fqn);
            for (OpenAPI a : openAPIService.findByLocation(location)) {
                openAPIService.delete(a);
            }
        } catch (RuntimeException e) {
            LOGGER.warn("Failed to retract OpenAPI fragment for controller [{}::{}]: {}", project, fqn, e.getMessage(), e);
        }
    }

    private Map<String, Object> buildSpec(ControllerEntry entry) {
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("openapi", "3.0.0");
        spec.put("info", buildInfo(entry));
        spec.put("paths", buildPaths(entry));
        return spec;
    }

    private Map<String, Object> buildInfo(ControllerEntry entry) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("title", simpleName(entry.fqn()));
        info.put("version", "1.0");
        Documentation doc = entry.instance()
                                 .getClass()
                                 .getAnnotation(Documentation.class);
        if (doc != null && !doc.value()
                               .isBlank()) {
            info.put("description", doc.value());
        }
        return info;
    }

    private Map<String, Object> buildPaths(ControllerEntry entry) {
        Map<String, Object> paths = new LinkedHashMap<>();
        String basePath = ENDPOINT_PREFIX + entry.project() + "/" + entry.basePath();
        for (Route route : entry.routes()) {
            String suffix = normaliseSuffix(route.pathTemplate());
            String fullPath = basePath + suffix;
            @SuppressWarnings("unchecked")
            Map<String, Object> pathItem = (Map<String, Object>) paths.computeIfAbsent(fullPath, k -> new LinkedHashMap<>());
            pathItem.put(route.httpMethod()
                              .name()
                              .toLowerCase(),
                    buildOperation(entry, route));
        }
        return paths;
    }

    private Map<String, Object> buildOperation(ControllerEntry entry, Route route) {
        Map<String, Object> op = new LinkedHashMap<>();
        op.put("operationId", entry.fqn() + "::" + route.method()
                                                        .getName()
                + "::" + route.httpMethod()
                              .name());
        Documentation doc = route.method()
                                 .getAnnotation(Documentation.class);
        if (doc != null && !doc.value()
                               .isBlank()) {
            op.put("summary", doc.value());
        }
        op.put("tags", List.of(simpleName(entry.fqn())));

        List<Map<String, Object>> parameters = new ArrayList<>();
        List<ParamBinding> bindings = route.paramBindings();
        for (int i = 0; i < bindings.size(); i++) {
            ParamBinding b = bindings.get(i);
            if (b.kind() == ParamBinding.Kind.PATH) {
                parameters.add(parameterSpec(b.name(), "path", true, OperationSchemas.parameter(route, i)));
            } else if (b.kind() == ParamBinding.Kind.QUERY) {
                parameters.add(parameterSpec(b.name(), "query", false, OperationSchemas.parameter(route, i)));
            }
        }
        if (!parameters.isEmpty()) {
            op.put("parameters", parameters);
        }

        OperationSchemas.body(route)
                        .ifPresent(schema -> op.put("requestBody", requestBodySpec(schema)));

        op.put("responses", responsesSpec(route));

        if (route.roles() != null && !route.roles()
                                           .isEmpty()) {
            List<Map<String, Object>> security = new ArrayList<>();
            Map<String, Object> requirement = new LinkedHashMap<>();
            requirement.put("dirigibleRoles", List.copyOf(route.roles()));
            security.add(requirement);
            op.put("security", security);
        }

        return op;
    }

    private static Map<String, Object> parameterSpec(String name, String in, boolean required, ObjectNode schema) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("name", name);
        p.put("in", in);
        JsonNode description = schema.get("description");
        if (description != null) {
            p.put("description", description.asString());
        }
        p.put("required", required);
        p.put("schema", openApi30(schema));
        return p;
    }

    private static Map<String, Object> requestBodySpec(ObjectNode schema) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("required", true);
        Map<String, Object> jsonMedia = new LinkedHashMap<>();
        jsonMedia.put("schema", openApi30(schema));
        body.put("content", Map.of("application/json", jsonMedia));
        return body;
    }

    private static Map<String, Object> responsesSpec(Route route) {
        Map<String, Object> responses = new LinkedHashMap<>();
        Map<String, Object> ok = new LinkedHashMap<>();
        ok.put("description", "OK");
        Class<?> returnType = route.method()
                                   .getReturnType();
        if (returnType != void.class) {
            Map<String, Object> media = new LinkedHashMap<>();
            String mediaType = CharSequence.class.isAssignableFrom(returnType) ? "text/plain" : "application/json";
            media.put("schema", OperationSchemas.result(route.method())
                                                .map(JavaControllerOpenApiPublisher::openApi30)
                                                .orElseGet(() -> JsonNodeFactory.instance.objectNode()
                                                                                         .put("type", "string")));
            ok.put("content", Map.of(mediaType, media));
        }
        responses.put("200", ok);
        return responses;
    }

    /**
     * A JSON Schema 2020-12 of {@link OperationSchemas} as an OpenAPI 3.0 schema: a type that also
     * names {@code null} becomes the other type with {@code nullable: true}, and an enumeration drops
     * its {@code null}. The one difference between the schema this document shows and the one the tool
     * list shows.
     *
     * @param schema the schema, which is not changed
     * @return the OpenAPI 3.0 schema
     */
    static ObjectNode openApi30(JsonNode schema) {
        ObjectNode converted = (ObjectNode) schema.deepCopy();
        convert(converted);
        return converted;
    }

    private static void convert(ObjectNode schema) {
        JsonNode type = schema.get("type");
        if (type != null && type.isArray()) {
            ArrayNode named = JsonNodeFactory.instance.arrayNode();
            boolean nullable = false;
            for (JsonNode element : type) {
                if ("null".equals(element.asString())) {
                    nullable = true;
                } else {
                    named.add(element);
                }
            }
            if (named.size() == 1) {
                schema.set("type", named.get(0));
            } else {
                schema.set("type", named);
            }
            if (nullable) {
                schema.put("nullable", true);
                if (schema.get("enum") instanceof ArrayNode constants) {
                    for (int i = constants.size() - 1; i >= 0; i--) {
                        if (constants.get(i)
                                     .isNull()) {
                            constants.remove(i);
                        }
                    }
                }
            }
        }
        if (schema.get("properties") instanceof ObjectNode properties) {
            for (Entry<String, JsonNode> property : properties.properties()) {
                convert((ObjectNode) property.getValue());
            }
        }
        if (schema.get("items") instanceof ObjectNode items) {
            convert(items);
        }
        if (schema.get("additionalProperties") instanceof ObjectNode values) {
            convert(values);
        }
    }

    private static String simpleName(String fqn) {
        int dot = fqn.lastIndexOf('.');
        String tail = dot >= 0 ? fqn.substring(dot + 1) : fqn;
        int dollar = tail.lastIndexOf('$');
        return dollar >= 0 ? tail.substring(dollar + 1) : tail;
    }

    private static String normaliseSuffix(String template) {
        if (template == null || template.isBlank()) {
            return "";
        }
        return template.startsWith("/") ? template : "/" + template;
    }

    /**
     * Location is the registry path of the controller's {@code .java} source. Anchoring the artefact to
     * a real file is what keeps {@code SynchronizationProcessor}'s orphan-cleanup pass from deleting
     * it: that pass walks every {@link OpenAPI} artefact and drops any whose location doesn't resolve
     * to a registry resource. When the user deletes the source, the same pass then correctly removes
     * our artefact too.
     */
    private static String locationOf(String project, String fqn) {
        return "/" + project + "/" + fqn.replace('.', '/') + ".java";
    }
}
