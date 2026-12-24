/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.eclipse.dirigible.components.base.context.ContextException;
import org.eclipse.dirigible.components.base.context.ThreadContextFacade;
import org.eclipse.dirigible.components.base.endpoint.BaseEndpoint;
import org.eclipse.dirigible.components.security.filter.SecurityFilter;
import org.eclipse.dirigible.engine.java.controller.ControllerInvoker;
import org.eclipse.dirigible.engine.java.controller.ControllerRouter;
import org.eclipse.dirigible.engine.java.controller.RouteMatch;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.databind.JsonNode;

/**
 * Calls the operation behind a tool that reads the way its REST call is served: the path is
 * resolved by the controller router, the project's access constraints are checked for that path,
 * and the controller invoker checks the operation's roles, binds the parameters and writes the
 * answer. No rule of the REST call is restated here, so a tool cannot answer what the URL would
 * refuse.
 */
@Component
class ToolCaller {

    private static final String JAVA_PREFIX = "/" + BaseEndpoint.PREFIX_ENDPOINT_SECURED + "java";

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{(\\w+)\\}");

    private static final int FIRST_NOT_OK = 300;

    private final ControllerRouter router;

    private final ControllerInvoker invoker;

    private final SecurityFilter securityFilter;

    ToolCaller(ControllerRouter router, ControllerInvoker invoker, SecurityFilter securityFilter) {
        this.router = router;
        this.invoker = invoker;
        this.securityFilter = securityFilter;
    }

    /**
     * Whether a tool is listed for the caller: the caller holds a role of the operation and the
     * project's access constraints let the caller reach the operation's path. The constraints are
     * matched against the path with its placeholders as declared, so a constraint on one particular
     * record is decided by the call, not by the list.
     *
     * @param tool the tool
     * @param request the request that carries the caller
     * @return {@code true} when the tool is listed
     */
    boolean offers(ToolDefinition tool, HttpServletRequest request) {
        return invoker.permits(tool.route(), request) && securityFilter.refusal(request, tool.restPath(), tool.route()
                                                                                                              .httpMethod()
                                                                                                              .name())
                                                                       .isEmpty();
    }

    /**
     * Whether the caller holds a role of the operation right now.
     *
     * @param tool the tool
     * @param request the request that carries the caller
     * @return {@code true} when the operation's role check would pass
     */
    boolean permits(ToolDefinition tool, HttpServletRequest request) {
        return invoker.permits(tool.route(), request);
    }

    /**
     * The operation the tool's path names once its placeholders carry their values. The router decides
     * what the path names, as for the URL. A value that turns the path into another operation's - an id
     * spelled like a sibling's literal path - must not reach that operation through this tool, and a
     * value the path cannot carry names nothing.
     *
     * @param tool the tool
     * @param pathValues the values of the path's placeholders, all of them
     * @return the tool's own operation at that path; empty when the path names another one or none
     */
    Optional<RouteMatch> matchOf(ToolDefinition tool, Map<String, String> pathValues) {
        return router.match(tool.route()
                                .httpMethod(),
                tool.entry()
                    .project(),
                classPathOf(tool, pathValues))
                     .filter(match -> match.route()
                                           .method()
                                           .equals(tool.route()
                                                       .method()));
    }

    /**
     * The path of the tool's REST call with its placeholders filled, without the secured prefix:
     * {@code /<project>/<package-path>/<ClassName>/orders/7}.
     *
     * @param tool the tool
     * @param pathValues the values of the path's placeholders, all of them
     * @return the path
     */
    static String restPathOf(ToolDefinition tool, Map<String, String> pathValues) {
        return "/" + tool.entry()
                         .project()
                + "/" + classPathOf(tool, pathValues);
    }

    /**
     * Why the project's access constraints keep the caller from a path.
     *
     * @param request the request that carries the caller
     * @param restPath the path, without the secured prefix
     * @param method the method of the REST call
     * @return the reason; empty when the caller may reach the path
     */
    Optional<String> constraintRefusal(HttpServletRequest request, String restPath, HttpMethod method) {
        return securityFilter.refusal(request, restPath, method.name());
    }

    /**
     * Serves a REST request in process: the invoker checks the operation's roles, binds the parameters
     * and writes the answer, which is taken instead of sent.
     *
     * @param match the operation
     * @param restRequest the REST request, with the secured prefix in its path
     * @param request the request the caller arrived in
     * @param response the response of that request, which the operation never writes to
     * @return what the operation answered
     */
    ToolResponse serve(RouteMatch match, HttpServletRequest restRequest, HttpServletRequest request, HttpServletResponse response) {
        ToolResponse answer = new ToolResponse(response);
        boolean bound = bind(restRequest, answer);
        try {
            invoker.invoke(match, restRequest, answer);
        } finally {
            if (bound) {
                bind(request, response);
            }
        }
        return answer;
    }

    /**
     * The address a REST path is served at.
     *
     * @param restPath the path, without the secured prefix
     * @return the servlet path
     */
    static String servletPathOf(String restPath) {
        return JAVA_PREFIX + restPath;
    }

    private static String classPathOf(ToolDefinition tool, Map<String, String> pathValues) {
        return tool.entry()
                   .basePath()
                + filled(tool.suffix(), pathValues);
    }

    /**
     * Calls a tool on behalf of the caller of the request.
     *
     * @param tool the tool
     * @param arguments the arguments of the call, a JSON object; may be {@code null}
     * @param request the request the call arrived in, which carries the caller
     * @param response the response the call is answered on, which the operation never writes to
     * @return what the operation answered, or why it was not reached
     */
    ToolResult call(ToolDefinition tool, JsonNode arguments, HttpServletRequest request, HttpServletResponse response) {
        if (tool.proposes()) {
            // an operation that writes is reached by its person's confirmation only, never from here
            return ToolResult.refused("This tool proposes a change and is not called.");
        }
        Map<String, String> pathValues = new HashMap<>();
        Map<String, String[]> parameters = new LinkedHashMap<>();
        if (arguments != null) {
            for (Map.Entry<String, JsonNode> argument : arguments.properties()) {
                String name = argument.getKey();
                String[] values = valuesOf(argument.getValue());
                if (values == null) {
                    return ToolResult.refused("The argument [" + name + "] is not a text, a number, a boolean or a list of them.");
                }
                if (values.length == 0) {
                    continue;
                }
                if (!tool.route()
                         .placeholders()
                         .contains(name)) {
                    parameters.put(name, values);
                } else if (values.length == 1) {
                    pathValues.put(name, values[0]);
                } else {
                    return ToolResult.refused("The argument [" + name + "] takes one value.");
                }
            }
        }
        for (String placeholder : tool.route()
                                      .placeholders()) {
            if (!pathValues.containsKey(placeholder)) {
                return ToolResult.refused("The argument [" + placeholder + "] is required.");
            }
        }

        Optional<RouteMatch> match = matchOf(tool, pathValues);
        if (match.isEmpty()) {
            return ToolResult.refused("The arguments do not name a record this tool can read.");
        }

        String restPath = restPathOf(tool, pathValues);
        Optional<String> refusal = constraintRefusal(request, restPath, HttpMethod.GET);
        if (refusal.isPresent()) {
            return ToolResult.refused("Forbidden: " + refusal.get());
        }

        ToolResponse answer = serve(match.get(), new ToolRequest(request, servletPathOf(restPath), parameters), request, response);
        String text = answer.text();
        if (!text.isEmpty() && !isText(answer.getContentType())) {
            return ToolResult.refused("The operation answered [" + answer.getContentType() + "], which a tool cannot return.");
        }
        return new ToolResult(text, answer.getStatus() >= FIRST_NOT_OK);
    }

    /**
     * The values of an argument as request parameters; none for {@code null}, {@code null} for what is
     * no parameter.
     */
    private static String[] valuesOf(JsonNode value) {
        if (value.isNull()) {
            return new String[0];
        }
        if (value.isArray()) {
            String[] values = new String[value.size()];
            for (int i = 0; i < values.length; i++) {
                JsonNode element = value.get(i);
                if (!isScalar(element)) {
                    return null;
                }
                values[i] = element.asString();
            }
            return values;
        }
        return isScalar(value) ? new String[] {value.asString()} : null;
    }

    /**
     * Makes a request and its response the thread's current ones, which is what the SDK's
     * {@code Request} and {@code Response} facades answer from: an operation that reads a parameter or
     * writes its answer through them must meet the REST call it is written for, not the message the
     * tool call arrived in - whose response it would otherwise write into.
     *
     * @return {@code false} when the thread has no context to bind in, as outside a served request
     */
    private static boolean bind(HttpServletRequest request, HttpServletResponse response) {
        if (!ThreadContextFacade.isValid()) {
            return false;
        }
        try {
            ThreadContextFacade.set(HttpServletRequest.class.getCanonicalName(), request);
            ThreadContextFacade.set(HttpServletResponse.class.getCanonicalName(), response);
            return true;
        } catch (ContextException e) {
            throw new IllegalStateException("The request of a tool call cannot be bound to its thread", e);
        }
    }

    private static boolean isScalar(JsonNode value) {
        return value.isString() || value.isNumber() || value.isBoolean();
    }

    private static String filled(String suffix, Map<String, String> pathValues) {
        Matcher placeholder = PLACEHOLDER.matcher(suffix);
        StringBuilder path = new StringBuilder();
        while (placeholder.find()) {
            placeholder.appendReplacement(path, Matcher.quoteReplacement(pathValues.get(placeholder.group(1))));
        }
        placeholder.appendTail(path);
        return path.toString();
    }

    private static boolean isText(String contentType) {
        if (contentType == null) {
            return true;
        }
        String type = contentType.toLowerCase(Locale.ROOT);
        return type.startsWith("text/") || type.contains("json") || type.contains("xml");
    }

}
