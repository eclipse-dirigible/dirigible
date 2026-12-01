/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.ide.lsp.java.endpoint;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import jakarta.annotation.security.RolesAllowed;
import org.eclipse.dirigible.components.base.endpoint.BaseEndpoint;
import org.eclipse.dirigible.components.ide.lsp.java.process.JdtLsInstance;
import org.eclipse.dirigible.components.ide.lsp.java.process.JdtLsManager;
import org.eclipse.dirigible.components.ide.lsp.java.process.LanguageServerCapacityException;
import org.eclipse.dirigible.components.ide.lsp.java.process.UnknownWorkspaceException;
import org.eclipse.dirigible.components.workspace.domain.InvalidWorkspacePathException;
import org.eclipse.dirigible.components.workspace.domain.Workspace;
import org.eclipse.dirigible.components.ide.workspace.service.WorkspaceService;
import org.eclipse.dirigible.engine.java.synchronizer.JavaSynchronizer;
import org.eclipse.dirigible.repository.api.ICollection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.security.Principal;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * HTTP facade over a workspace's JDT Language Server for IDE views that live outside the Monaco
 * editor iframe (Call Hierarchy, Type Hierarchy). Those views cannot reuse the editor's per-iframe
 * LSP WebSocket, so each request here drives the shared {@link JdtLsInstance} directly.
 *
 * <p>
 * Request and response bodies are handled as raw JSON strings, parsed/produced with this module's
 * own Jackson 2 {@link ObjectMapper}. Spring Boot 4's default HTTP message converter is Jackson 3
 * ({@code tools.jackson}), which cannot bind to Jackson 2 {@code JsonNode} types — so the
 * controller boundary deliberately stays on {@code String} and never exposes a {@code JsonNode}
 * parameter or return value.
 *
 * <p>
 * URIs travel as the browser's virtual form ({@code file:///workspace/<ws>/...}); the bridge
 * translates to/from the real on-disk paths, so responses come back virtual and are usable by the
 * views as-is.
 *
 * <p>
 * Every request names a workspace, and a language server is only looked up or started over one of
 * the caller's own existing workspaces ({@link JdtLsManager#getOrStart}): any other name is
 * answered {@code 400} or {@code 404} and starts nothing.
 */
@RestController
@RequestMapping(BaseEndpoint.PREFIX_ENDPOINT_IDE + "java-lsp")
@RolesAllowed({"ADMINISTRATOR", "DEVELOPER"})
@ConditionalOnProperty(name = "java.lsp.enabled", havingValue = "true", matchIfMissing = true)
public class JavaLspQueryEndpoint {

    private static final Logger logger = LoggerFactory.getLogger(JavaLspQueryEndpoint.class);

    private static final long REQUEST_TIMEOUT_SECONDS = 60;

    private static final String NODE_MODULES = "node_modules";

    private static final String HIDDEN_PREFIX = ".";

    private final JdtLsManager manager;
    private final WorkspaceService workspaceService;
    private final ObjectMapper mapper = new ObjectMapper();

    public JavaLspQueryEndpoint(JdtLsManager manager, WorkspaceService workspaceService) {
        this.manager = manager;
        this.workspaceService = workspaceService;
    }

    /** Resolves the call-hierarchy item at a position ({@code textDocument/prepareCallHierarchy}). */
    @PostMapping("/call-hierarchy/prepare")
    public ResponseEntity<String> prepareCallHierarchy(@RequestBody String body, Principal principal) {
        JsonNode b = parse(body);
        return json(request(principal, workspaceOf(b), "textDocument/prepareCallHierarchy", positionParams(b)));
    }

    /** Callers of the given call-hierarchy item ({@code callHierarchy/incomingCalls}). */
    @PostMapping("/call-hierarchy/incoming")
    public ResponseEntity<String> incomingCalls(@RequestBody String body, Principal principal) {
        JsonNode b = parse(body);
        return json(request(principal, workspaceOf(b), "callHierarchy/incomingCalls", itemParams(b)));
    }

    /** Callees of the given call-hierarchy item ({@code callHierarchy/outgoingCalls}). */
    @PostMapping("/call-hierarchy/outgoing")
    public ResponseEntity<String> outgoingCalls(@RequestBody String body, Principal principal) {
        JsonNode b = parse(body);
        return json(request(principal, workspaceOf(b), "callHierarchy/outgoingCalls", itemParams(b)));
    }

    /** Resolves the type-hierarchy item at a position ({@code textDocument/prepareTypeHierarchy}). */
    @PostMapping("/type-hierarchy/prepare")
    public ResponseEntity<String> prepareTypeHierarchy(@RequestBody String body, Principal principal) {
        JsonNode b = parse(body);
        return json(request(principal, workspaceOf(b), "textDocument/prepareTypeHierarchy", positionParams(b)));
    }

    /** Supertypes of the given type-hierarchy item ({@code typeHierarchy/supertypes}). */
    @PostMapping("/type-hierarchy/supertypes")
    public ResponseEntity<String> supertypes(@RequestBody String body, Principal principal) {
        JsonNode b = parse(body);
        return json(request(principal, workspaceOf(b), "typeHierarchy/supertypes", itemParams(b)));
    }

    /** Subtypes of the given type-hierarchy item ({@code typeHierarchy/subtypes}). */
    @PostMapping("/type-hierarchy/subtypes")
    public ResponseEntity<String> subtypes(@RequestBody String body, Principal principal) {
        JsonNode b = parse(body);
        return json(request(principal, workspaceOf(b), "typeHierarchy/subtypes", itemParams(b)));
    }

    /**
     * Workspace-wide Java diagnostics snapshot for the live Java Problems view. Returns the latest
     * {@code textDocument/publishDiagnostics} JDT.LS has emitted (it builds the whole workspace), as a
     * JSON array of {@code { uri, diagnostics[] }}. Starting/initializing the instance triggers the
     * build that fills the snapshot — the first call may be partial until that build completes.
     *
     * <p>
     * A workspace without Java sources is answered with an empty snapshot unless an instance already
     * runs for it: JDT.LS has nothing to report there, and an instance it started would hold a JVM
     * until shutdown.
     */
    @PostMapping("/diagnostics")
    public ResponseEntity<String> diagnostics(@RequestBody String body, Principal principal) {
        String workspace = workspaceOf(parse(body));
        if (workspace == null || workspace.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Missing 'workspace'");
        }
        String username = principal != null ? principal.getName() : "anonymous";
        if (!manager.isRunning(username, workspace) && !containsJavaSource(workspaceService.getWorkspace(workspace))) {
            return json(mapper.createArrayNode());
        }
        try {
            JdtLsInstance instance = manager.getOrStart(username, workspace);
            instance.ensureInitialized()
                    .get(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            return json(instance.diagnosticsSnapshot());
        } catch (InvalidWorkspacePathException | UnknownWorkspaceException | LanguageServerCapacityException refused) {
            throw refusal(refused);
        } catch (IllegalStateException notReady) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, notReady.getMessage(), notReady);
        } catch (InterruptedException ie) {
            Thread.currentThread()
                  .interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Interrupted", ie);
        } catch (Exception e) {
            logger.warn("[java-lsp] diagnostics snapshot failed for workspace {}", workspace, e);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "JDT.LS request failed", e);
        }
    }

    // -------------------------------------------------------------------------

    private JsonNode parse(String body) {
        try {
            return mapper.readTree(body);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid JSON body", e);
        }
    }

    private static ResponseEntity<String> json(JsonNode node) {
        return ResponseEntity.ok()
                             .contentType(MediaType.APPLICATION_JSON)
                             .body(node.toString());
    }

    private JsonNode request(Principal principal, String workspace, String method, JsonNode params) {
        if (workspace == null || workspace.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Missing 'workspace'");
        }
        String username = principal != null ? principal.getName() : "anonymous";
        try {
            JdtLsInstance instance = manager.getOrStart(username, workspace);
            instance.ensureInitialized()
                    .get(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            JsonNode response = instance.sendRequest(method, mapper.writeValueAsString(params))
                                        .get(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            return response.path("result");
        } catch (InvalidWorkspacePathException | UnknownWorkspaceException | LanguageServerCapacityException refused) {
            throw refusal(refused);
        } catch (IllegalStateException notReady) {
            // JDT.LS still starting up or not bundled in this build.
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, notReady.getMessage(), notReady);
        } catch (InterruptedException ie) {
            Thread.currentThread()
                  .interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Interrupted", ie);
        } catch (Exception e) {
            logger.warn("[java-lsp] {} failed for workspace {}", method, workspace, e);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "JDT.LS request failed", e);
        }
    }

    /**
     * Answers a workspace that is not the caller's, or no room for another server, with its own status.
     */
    private static ResponseStatusException refusal(RuntimeException refused) {
        HttpStatus status;
        if (refused instanceof InvalidWorkspacePathException) {
            status = HttpStatus.BAD_REQUEST;
        } else if (refused instanceof UnknownWorkspaceException) {
            status = HttpStatus.NOT_FOUND;
        } else {
            status = HttpStatus.SERVICE_UNAVAILABLE;
        }
        return new ResponseStatusException(status, refused.getMessage(), refused);
    }

    private static String workspaceOf(JsonNode body) {
        return body.path("workspace")
                   .asText(null);
    }

    private static boolean containsJavaSource(Workspace workspace) {
        return workspace.exists() && hasJavaSource(workspace);
    }

    /**
     * Looks for a {@code .java} file the way the Java engine recognises a source, stopping at the first
     * one. A project's unit tests ({@code custom/test/**}) count too, since JDT.LS reports on them;
     * {@code node_modules} and hidden folders hold no source of the project and are not searched.
     */
    private static boolean hasJavaSource(ICollection folder) {
        for (String name : folder.getResourcesNames()) {
            if (name.toLowerCase(Locale.ROOT)
                    .endsWith(JavaSynchronizer.FILE_EXTENSION)) {
                return true;
            }
        }
        for (String name : folder.getCollectionsNames()) {
            if (!NODE_MODULES.equals(name) && !name.startsWith(HIDDEN_PREFIX) && hasJavaSource(folder.getCollection(name))) {
                return true;
            }
        }
        return false;
    }

    /** Builds {@code {textDocument:{uri}, position:{line,character}}} from the request body. */
    private ObjectNode positionParams(JsonNode body) {
        ObjectNode params = mapper.createObjectNode();
        params.putObject("textDocument")
              .put("uri", body.path("uri")
                              .asText());
        params.putObject("position")
              .put("line", body.path("line")
                               .asInt())
              .put("character", body.path("character")
                                    .asInt());
        return params;
    }

    /** Builds {@code {item: <hierarchy item>}} from the request body's {@code item} field. */
    private ObjectNode itemParams(JsonNode body) {
        ObjectNode params = mapper.createObjectNode();
        params.set("item", body.path("item"));
        return params;
    }
}
