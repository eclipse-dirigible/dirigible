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
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import jakarta.servlet.http.HttpServletRequest;

/**
 * The addresses the authorization compares: the platform's own address as a request reached it, the
 * address of an MCP endpoint in one spelling, and the redirect address of an assistant.
 *
 * <p>
 * The platform's address is read from the request, so every tenant's host is its own issuer and its
 * own set of resources. Behind a proxy that terminates TLS the request carries the external address
 * only when the forwarded headers are honoured ({@code server.forward-headers-strategy}).
 */
final class McpUrls {

    private static final String HTTPS = "https";

    private static final String HTTP = "http";

    private static final int HTTPS_PORT = 443;

    private static final int HTTP_PORT = 80;

    private static final Pattern APPLICATION_NAME = Pattern.compile("[A-Za-z0-9._~-]+");

    private static final Set<String> LOOPBACK_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");

    private McpUrls() {}

    /**
     * The address the platform was reached at: scheme, host and a port that is not the scheme's own.
     *
     * @param request the request
     * @return the address, without a trailing slash
     */
    static String baseOf(HttpServletRequest request) {
        return origin(request.getScheme(), request.getServerName(), request.getServerPort());
    }

    /**
     * The address of the MCP endpoint a request is sent to, as a token names it.
     *
     * @param request the request
     * @return the resource
     */
    static String resourceOf(HttpServletRequest request) {
        return baseOf(request) + withoutTrailingSlash(pathOf(request));
    }

    /**
     * The path of a request within the application.
     *
     * @param request the request
     * @return the path
     */
    static String pathOf(HttpServletRequest request) {
        String path = request.getRequestURI();
        String context = request.getContextPath();
        return context != null && !context.isEmpty() && path.startsWith(context) ? path.substring(context.length()) : path;
    }

    /**
     * One spelling of a resource a client named: lower-case scheme and host, no port that is the
     * scheme's own, no trailing slash.
     *
     * @param resource the resource as the client sent it
     * @return the resource, empty when it is no absolute http(s) address or carries a query or a
     *         fragment
     */
    static Optional<String> canonicalResource(String resource) {
        URI uri = parse(resource);
        if (uri == null || uri.getHost() == null || uri.getRawQuery() != null || uri.getRawFragment() != null
                || uri.getRawUserInfo() != null) {
            return Optional.empty();
        }
        String scheme = uri.getScheme()
                           .toLowerCase(Locale.ROOT);
        if (!HTTPS.equals(scheme) && !HTTP.equals(scheme)) {
            return Optional.empty();
        }
        String path = uri.getRawPath() == null ? "" : uri.getRawPath();
        return Optional.of(origin(scheme, uri.getHost(), uri.getPort()) + withoutTrailingSlash(path));
    }

    /**
     * Whether a resource is an MCP endpoint of this platform: the one of an application, or the one of
     * every application together.
     *
     * @param base the platform's address
     * @param resource the resource, in its one spelling
     * @return {@code true} for an address a token can be issued for
     */
    static boolean isResource(String base, String resource) {
        return isEveryApplication(base, resource) || applicationOf(base, resource).isPresent();
    }

    /**
     * Whether a resource is the MCP endpoint of every application together.
     *
     * @param base the platform's address
     * @param resource the resource, in its one spelling
     * @return {@code true} for the MCP path itself
     */
    static boolean isEveryApplication(String base, String resource) {
        return resource.equals(base + McpOAuth.RESOURCE_PATH);
    }

    /**
     * The application a resource of this platform is the MCP endpoint of.
     *
     * @param base the platform's address
     * @param resource the resource, in its one spelling
     * @return what follows the MCP path, empty for an address that is no MCP endpoint of one
     *         application of this platform
     */
    static Optional<String> applicationOf(String base, String resource) {
        String prefix = base + McpOAuth.RESOURCE_PATH + "/";
        if (!resource.startsWith(prefix)) {
            return Optional.empty();
        }
        String application = resource.substring(prefix.length());
        // an endpoint is one segment below the MCP path, and a name has one spelling: an escape or a
        // path parameter would be a second address of the same endpoint, shown to nobody as what it is
        return APPLICATION_NAME.matcher(application)
                               .matches() ? Optional.of(application) : Optional.empty();
    }

    /**
     * Whether an assistant may be sent to an address: https, or plain http on the computer the browser
     * runs on, and never with a fragment.
     *
     * @param redirectUri the address
     * @return {@code true} when it is a redirect address
     */
    static boolean isRedirectAddress(String redirectUri) {
        URI uri = parse(redirectUri);
        if (uri == null || uri.getHost() == null || uri.getRawFragment() != null || uri.getRawUserInfo() != null) {
            return false;
        }
        String scheme = uri.getScheme()
                           .toLowerCase(Locale.ROOT);
        return HTTPS.equals(scheme) || (HTTP.equals(scheme) && isLoopback(uri));
    }

    /**
     * Whether an address is on the computer the browser runs on.
     *
     * @param redirectUri the address
     * @return {@code true} for a loopback host
     */
    static boolean isLoopback(String redirectUri) {
        URI uri = parse(redirectUri);
        return uri != null && uri.getHost() != null && isLoopback(uri);
    }

    /**
     * The host of an address, as a person is shown it.
     *
     * @param address the address
     * @return the host, or the address itself when it names none
     */
    static String hostOf(String address) {
        URI uri = parse(address);
        return uri == null || uri.getHost() == null ? address : uri.getHost();
    }

    /**
     * Whether the address an assistant asks to be sent to is one it declared. The addresses are
     * compared as written; a declared loopback address also stands for the same address on another
     * port, since a program on a person's computer listens on whichever port is free (RFC 8252, 7.3).
     *
     * @param declared an address of the client's metadata document
     * @param requested the address of the authorization request
     * @return {@code true} when the request may be answered there
     */
    static boolean redirectMatches(String declared, String requested) {
        if (declared.equals(requested)) {
            return true;
        }
        URI declaredUri = parse(declared);
        URI requestedUri = parse(requested);
        if (declaredUri == null || requestedUri == null || declaredUri.getHost() == null || requestedUri.getHost() == null
                || !isLoopback(declaredUri) || !HTTP.equalsIgnoreCase(declaredUri.getScheme())) {
            return false;
        }
        return declaredUri.getScheme()
                          .equalsIgnoreCase(requestedUri.getScheme())
                && declaredUri.getHost()
                              .equalsIgnoreCase(requestedUri.getHost())
                && equal(declaredUri.getRawPath(), requestedUri.getRawPath())
                && equal(declaredUri.getRawQuery(), requestedUri.getRawQuery()) && requestedUri.getRawFragment() == null
                && requestedUri.getRawUserInfo() == null;
    }

    private static boolean isLoopback(URI uri) {
        return LOOPBACK_HOSTS.contains(uri.getHost()
                                          .toLowerCase(Locale.ROOT));
    }

    private static boolean equal(String one, String other) {
        return one == null ? other == null : one.equals(other);
    }

    private static URI parse(String address) {
        if (address == null || address.isBlank()) {
            return null;
        }
        try {
            URI uri = new URI(address);
            return uri.isAbsolute() && !uri.isOpaque() ? uri : null;
        } catch (URISyntaxException e) {
            return null;
        }
    }

    private static String origin(String scheme, String host, int port) {
        String lowerScheme = scheme.toLowerCase(Locale.ROOT);
        String lowerHost = host.toLowerCase(Locale.ROOT);
        String authority = lowerHost.contains(":") && !lowerHost.startsWith("[") ? "[" + lowerHost + "]" : lowerHost;
        boolean ownPort = port <= 0 || (HTTPS.equals(lowerScheme) && port == HTTPS_PORT) || (HTTP.equals(lowerScheme) && port == HTTP_PORT);
        return lowerScheme + "://" + authority + (ownPort ? "" : ":" + port);
    }

    private static String withoutTrailingSlash(String path) {
        String trimmed = path;
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }
}
