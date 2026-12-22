/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp.authorization;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.engine.mcp.administration.McpTenantAccessService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.WebUtils;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

/**
 * The authorization endpoint: an assistant sends its user's browser here, the security chain signs
 * the person in by whatever the deployment's login is, and the person is asked whether the
 * assistant may use one application on their behalf.
 *
 * <p>
 * Nothing is granted by the request itself. It is kept in the person's session and the browser is
 * sent to the consent page, which reads it back and posts the person's decision; only that post
 * opens a connection and hands the assistant its code. The decision is JSON on purpose: a page of
 * another origin cannot post it for the person.
 *
 * <p>
 * A request the server does not take - its assistant cannot be identified, it asks to be answered
 * at an address the assistant has not declared, or it is not a request for one MCP endpoint with
 * PKCE - is never answered at the assistant's address: the person is told on the consent page. An
 * assistant is whoever publishes a metadata document, so a redirect before anybody has agreed to
 * anything would make this address lead wherever such a document says. Only the person's own
 * decision is sent back, a refusal like a consent.
 */
@RestController
class McpAuthorizationEndpoint {

    private static final String SESSION_REQUESTS = McpAuthorizationEndpoint.class.getName() + ".requests";

    /** A person decides on one request at a time; a few more may be open in other tabs. */
    private static final int MAX_OPEN_REQUESTS = 5;

    private static final String S256 = "S256";

    private static final int CHALLENGE_MIN = 43;

    private static final int CHALLENGE_MAX = 128;

    /** Why the consent page has nothing to ask: the assistant could not be identified. */
    private static final String PROBLEM_CLIENT = "client";

    /** Why the consent page has nothing to ask: the assistant did not declare the address it named. */
    private static final String PROBLEM_REDIRECT = "redirect";

    private static final String PROBLEM_REQUEST = "request";

    /** Why the consent page has nothing to ask: the tenant has assistant access off. */
    private static final String PROBLEM_OFF = "off";

    /**
     * Why the consent page has nothing to ask: the person holds none of the roles access is limited to.
     */
    private static final String PROBLEM_ROLE = "role";

    private final ClientMetadataDocuments clients;

    private final McpConnections connections;

    private final McpTenants tenants;

    private final McpTenantAccessService access;

    McpAuthorizationEndpoint(ClientMetadataDocuments clients, McpConnections connections, McpTenants tenants,
            McpTenantAccessService access) {
        this.clients = clients;
        this.connections = connections;
        this.tenants = tenants;
        this.access = access;
    }

    /**
     * Takes the authorization request of an assistant.
     *
     * @param parameters the parameters of the request
     * @param request the request of the signed-in person's browser
     * @return a redirect to the consent page, which asks the person or tells why there is nothing to
     *         decide
     */
    @GetMapping(McpOAuth.AUTHORIZE)
    ResponseEntity<Void> authorize(@RequestParam Map<String, String> parameters, HttpServletRequest request) {
        McpDiscoveryEndpoint.requireEnabled();
        switch (admission()) {
            case OFF:
                return redirect(McpOAuth.CONSENT_PAGE + "?problem=" + PROBLEM_OFF);
            case ROLE:
                return redirect(McpOAuth.CONSENT_PAGE + "?problem=" + PROBLEM_ROLE);
            default:
                break;
        }
        Optional<ClientMetadata> client = Optional.ofNullable(parameters.get("client_id"))
                                                  .flatMap(clients::of);
        if (client.isEmpty()) {
            return redirect(McpOAuth.CONSENT_PAGE + "?problem=" + PROBLEM_CLIENT);
        }
        String redirectUri = parameters.get("redirect_uri");
        if (!client.get()
                   .declares(redirectUri)) {
            return redirect(McpOAuth.CONSENT_PAGE + "?problem=" + PROBLEM_REDIRECT);
        }
        if (!"code".equals(parameters.get("response_type"))) {
            return redirect(McpOAuth.CONSENT_PAGE + "?problem=" + PROBLEM_REQUEST);
        }
        String challenge = parameters.get("code_challenge");
        if (challenge == null || challenge.length() < CHALLENGE_MIN || challenge.length() > CHALLENGE_MAX
                || !S256.equals(parameters.get("code_challenge_method"))) {
            return redirect(McpOAuth.CONSENT_PAGE + "?problem=" + PROBLEM_REQUEST);
        }
        String issuer = McpUrls.baseOf(request);
        Optional<String> resource = Optional.ofNullable(parameters.get("resource"))
                                            .flatMap(McpUrls::canonicalResource)
                                            .filter(canonical -> McpUrls.isResource(issuer, canonical));
        if (resource.isEmpty()) {
            return redirect(McpOAuth.CONSENT_PAGE + "?problem=" + PROBLEM_REQUEST);
        }
        // no one application for the endpoint of all of them: the person is asked about every one
        String application = McpUrls.applicationOf(issuer, resource.get())
                                    .orElse(null);
        AuthorizationRequest asked = new AuthorizationRequest(client.get()
                                                                    .clientId(),
                client.get()
                      .name(),
                redirectUri, parameters.get("state"), challenge, resource.get(), application, issuer, tenants.current()
                                                                                                             .getId(),
                request.getRemoteUser(), Instant.now());
        return redirect(McpOAuth.CONSENT_PAGE + "?request=" + keep(request.getSession(), asked));
    }

    /**
     * What the consent page shows of a request.
     *
     * @param id the request
     * @param request the request of the signed-in person's browser
     * @return who asks, for what, and where the answer goes
     */
    @GetMapping(McpOAuth.AUTHORIZATION_REQUESTS + "/{id}")
    Map<String, Object> asked(@PathVariable("id") String id, HttpServletRequest request) {
        McpDiscoveryEndpoint.requireEnabled();
        AuthorizationRequest asked = find(request, id, false);
        Map<String, Object> client = new LinkedHashMap<>();
        client.put("name", asked.clientName());
        client.put("host", McpUrls.hostOf(asked.clientId()));
        Map<String, Object> shown = new LinkedHashMap<>();
        shown.put("client", client);
        shown.put("application", asked.application());
        shown.put("resource", asked.resource());
        shown.put("redirectHost", McpUrls.hostOf(asked.redirectUri()));
        shown.put("redirectsToThisComputer", McpUrls.isLoopback(asked.redirectUri()));
        shown.put("user", asked.username());
        shown.put("tenant", DirigibleConfig.MULTI_TENANT_MODE_ENABLED.getBooleanValue() ? tenants.current()
                                                                                                 .getName()
                : null);
        return shown;
    }

    /**
     * Takes the person's decision on a request.
     *
     * @param id the request
     * @param decision {@code {"allow": true}} or {@code {"allow": false}}
     * @param request the request of the signed-in person's browser
     * @return where the browser goes next: back to the assistant, with a code or with the refusal
     */
    @PostMapping(path = McpOAuth.AUTHORIZATION_REQUESTS + "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> decide(@PathVariable("id") String id, @RequestBody Map<String, Object> decision, HttpServletRequest request) {
        McpDiscoveryEndpoint.requireEnabled();
        AuthorizationRequest asked = find(request, id, true);
        if (!Boolean.TRUE.equals(decision.get("allow"))) {
            return Map.of("redirect", answer(asked.redirectUri(), asked.issuer(), asked.state(), OAuthRefusal.ACCESS_DENIED));
        }
        if (admission() != McpTenantAccessService.Admission.ADMITTED) {
            // assistant access was turned off, or limited to roles the person lacks, while the page was open
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        Authentication authentication = SecurityContextHolder.getContext()
                                                             .getAuthentication();
        String code = connections.allow(asked, PersonRoles.heldBy(authentication));
        Map<String, String> answer = new LinkedHashMap<>();
        answer.put("code", code);
        return Map.of("redirect", withParameters(asked.redirectUri(), answered(answer, asked.issuer(), asked.state())));
    }

    /** What the tenant's assistant access lets the signed-in person do. */
    private McpTenantAccessService.Admission admission() {
        return access.admission(tenants.current()
                                       .getId(),
                SecurityContextHolder.getContext()
                                     .getAuthentication());
    }

    private String keep(HttpSession session, AuthorizationRequest asked) {
        String id = UUID.randomUUID()
                        .toString();
        synchronized (WebUtils.getSessionMutex(session)) {
            LinkedHashMap<String, AuthorizationRequest> open = openRequests(session);
            Instant now = Instant.now();
            open.values()
                .removeIf(request -> request.isExpired(now));
            while (open.size() >= MAX_OPEN_REQUESTS) {
                open.remove(open.keySet()
                                .iterator()
                                .next());
            }
            open.put(id, asked);
            session.setAttribute(SESSION_REQUESTS, open);
        }
        return id;
    }

    /**
     * The request the consent page names, when it is this person's, in this tenant, and still open.
     */
    private AuthorizationRequest find(HttpServletRequest request, String id, boolean decided) {
        HttpSession session = request.getSession(false);
        AuthorizationRequest asked = null;
        if (session != null) {
            synchronized (WebUtils.getSessionMutex(session)) {
                LinkedHashMap<String, AuthorizationRequest> open = openRequests(session);
                asked = decided ? open.remove(id) : open.get(id);
                if (decided) {
                    session.setAttribute(SESSION_REQUESTS, open);
                }
            }
        }
        if (asked == null || asked.isExpired(Instant.now()) || !asked.username()
                                                                     .equals(request.getRemoteUser())
                || !asked.tenantId()
                         .equals(tenants.current()
                                        .getId())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return asked;
    }

    @SuppressWarnings("unchecked")
    private static LinkedHashMap<String, AuthorizationRequest> openRequests(HttpSession session) {
        Object open = session.getAttribute(SESSION_REQUESTS);
        return open instanceof LinkedHashMap ? (LinkedHashMap<String, AuthorizationRequest>) open : new LinkedHashMap<>();
    }

    private static String answer(String redirectUri, String issuer, String state, String error) {
        Map<String, String> answer = new LinkedHashMap<>();
        answer.put("error", error);
        return withParameters(redirectUri, answered(answer, issuer, state));
    }

    /** Every answer names the server that gave it (RFC 9207) and returns the assistant's own state. */
    private static Map<String, String> answered(Map<String, String> answer, String issuer, String state) {
        if (state != null) {
            answer.put("state", state);
        }
        answer.put("iss", issuer);
        return answer;
    }

    private static String withParameters(String redirectUri, Map<String, String> parameters) {
        StringBuilder address = new StringBuilder(redirectUri);
        char separator = redirectUri.contains("?") ? '&' : '?';
        for (Map.Entry<String, String> parameter : parameters.entrySet()) {
            address.append(separator)
                   .append(URLEncoder.encode(parameter.getKey(), StandardCharsets.UTF_8))
                   .append('=')
                   .append(URLEncoder.encode(parameter.getValue(), StandardCharsets.UTF_8));
            separator = '&';
        }
        return address.toString();
    }

    private static ResponseEntity<Void> redirect(String location) {
        return ResponseEntity.status(HttpStatus.FOUND)
                             .location(URI.create(location))
                             .build();
    }
}
