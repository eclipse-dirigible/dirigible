/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.tenants.tenant;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.http.access.ProgrammaticRequestMatcher;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantResolutionStrategy;
import org.eclipse.dirigible.components.tenants.domain.TenantStatus;
import org.eclipse.dirigible.components.tenants.service.TenantService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.stereotype.Service;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

@Service
public class TenantExtractor {

    /** The Constant LOGGER. */
    private static final Logger LOGGER = LoggerFactory.getLogger(TenantExtractor.class);

    private static final List<String> HOST_HEADERS = List.of("host", "x-forwarded-host");

    private static final String AUTHORIZATION_HEADER = "Authorization";

    /**
     * The prefix of every endpoint answered without a user. Its anonymous requests take their tenant
     * from the host: a visitor carries nothing else that names one. One prefix and no list, so a public
     * endpoint added later is covered without being registered here (#9292).
     */
    private static final String PUBLIC_PREFIX = "/public/";

    /** The Constant TENANT_SUBDOMAIN_PATTERN. */
    private static final Pattern TENANT_SUBDOMAIN_PATTERN = Pattern.compile(DirigibleConfig.TENANT_SUBDOMAIN_REGEX.getStringValue());

    /** The Constant tenantCache. */
    public static final Cache<String, Optional<Tenant>> TENANT_CACHE = Caffeine.newBuilder()
                                                                               .expireAfterWrite(10, TimeUnit.MINUTES)
                                                                               .maximumSize(100)
                                                                               .build();

    /**
     * The provisioned tenants by id, for the {@link TenantResolutionStrategy#TOKEN_GROUPS} strategy. A
     * mirror of {@link #TENANT_CACHE}, which is keyed by subdomain. A tenant that is not provisioned is
     * cached as absent, so activating one has to evict it - see
     * {@link #evictFromCaches(String, String)}.
     */
    public static final Cache<String, Optional<Tenant>> TENANT_ID_CACHE = Caffeine.newBuilder()
                                                                                  .expireAfterWrite(10, TimeUnit.MINUTES)
                                                                                  .maximumSize(100)
                                                                                  .build();

    private final TenantService tenantService;
    private final boolean multitenantModeEnabled;
    private final TenantResolutionStrategy resolutionStrategy;
    private final boolean publicHostRequired;
    private final Gson gson;

    public TenantExtractor(TenantService tenantService) {
        this.tenantService = tenantService;
        this.multitenantModeEnabled = DirigibleConfig.MULTI_TENANT_MODE_ENABLED.getBooleanValue();
        this.resolutionStrategy = TenantResolutionStrategy.fromConfiguration();
        this.publicHostRequired = DirigibleConfig.TENANT_PUBLIC_HOST_REQUIRED.getBooleanValue();
        this.gson = new GsonBuilder().serializeNulls()
                                     .create();
    }

    /**
     * Determines the tenant of the request according to the configured resolution strategy.
     *
     * @param request the request
     * @return the tenant, empty when the host names no tenant that may serve the request: under
     *         {@link TenantResolutionStrategy#SUBDOMAIN} a host naming no registered tenant, and with
     *         {@link DirigibleConfig#TENANT_PUBLIC_HOST_REQUIRED} an anonymous public request whose
     *         host names no provisioned tenant
     */
    public Optional<Tenant> determineTenant(HttpServletRequest request) {
        if (multitenantModeEnabled && (resolutionStrategy == TenantResolutionStrategy.TOKEN_GROUPS || publicHostRequired)
                && isAnonymousPublicRequest(request)) {
            return determinePublicTenant(request);
        }
        return switch (resolutionStrategy) {
            case SUBDOMAIN -> determineTenantSubdomain(request);
            case TOKEN_GROUPS -> determineSelectedTenant(request);
        };
    }

    /**
     * Determines the tenant of an anonymous public request from its host, whatever the resolution
     * strategy: a visitor carries no token and no selection, and the host is the one thing that names
     * the tenant whose site, file or service is asked for. A host that does not match the subdomain
     * pattern is the instance's own and serves the default tenant. A host that does, but names no
     * provisioned tenant - unknown, mistyped, stale, not provisioned yet or suspended - serves nothing
     * with {@link DirigibleConfig#TENANT_PUBLIC_HOST_REQUIRED}, so it can never show the default
     * tenant's site or its data; without it, it falls back to the default tenant.
     *
     * @param request an anonymous request on a public prefix
     * @return the tenant the host names, the default tenant, or empty for a host to refuse
     */
    private Optional<Tenant> determinePublicTenant(HttpServletRequest request) {
        List<String> subdomains = HOST_HEADERS.stream()
                                              .map(hostHeader -> determineTenantSubdomain(request, hostHeader))
                                              .flatMap(Optional::stream)
                                              .toList();
        if (subdomains.isEmpty()) {
            LOGGER.debug("The host of the anonymous public request names no tenant subdomain. Will return the default tenant.");
            return Optional.of(TenantImpl.getDefaultTenant());
        }
        for (String subdomain : subdomains) {
            Optional<Tenant> tenant =
                    tenantBySubdomain(Optional.of(subdomain)).filter(found -> provisionedTenantById(found.getId()).isPresent());
            if (tenant.isPresent()) {
                LOGGER.debug("Found provisioned tenant [{}] for the subdomain [{}] of an anonymous public request.", tenant.get(),
                        subdomain);
                return tenant;
            }
        }
        if (publicHostRequired) {
            LOGGER.debug("The subdomains {} of the anonymous public request name no provisioned tenant. Will refuse the request.",
                    subdomains);
            return Optional.empty();
        }
        LOGGER.debug("The subdomains {} of the anonymous public request name no provisioned tenant. Will return the default tenant.",
                subdomains);
        return Optional.of(TenantImpl.getDefaultTenant());
    }

    /**
     * Whether the request is a visitor's: under {@code /public/}, no {@code Authorization} header
     * (bearer or basic) and no session holding a sign-in or a tenant selection. Such a request is read
     * before authentication runs, so it is judged by what it carries, as
     * {@link #determineSelectedTenant(HttpServletRequest)} judges a bearer request.
     *
     * @param request the request
     * @return whether the request is anonymous and on a public prefix
     */
    private static boolean isAnonymousPublicRequest(HttpServletRequest request) {
        return isPublicPath(request) && request.getHeader(AUTHORIZATION_HEADER) == null && !carriesSignedInSession(request);
    }

    private static boolean isPublicPath(HttpServletRequest request) {
        String servletPath = request.getServletPath();
        String pathInfo = request.getPathInfo();
        String path = (servletPath == null ? "" : servletPath) + (pathInfo == null ? "" : pathInfo);
        return path.startsWith(PUBLIC_PREFIX);
    }

    private static boolean carriesSignedInSession(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        return session != null && (session.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY) != null
                || session.getAttribute(TenantSelectionConstants.SELECTED_TENANT_ID_SESSION_ATTRIBUTE) != null);
    }

    /**
     * Determines the tenant the user selected, as stored in the session by the identity provider side.
     *
     * <p>
     * Anything else than a session naming a provisioned tenant falls back to the default tenant: a
     * machine-to-machine call and an anonymous request carry no session at all, and a selection that no
     * longer resolves must not lock the user out of the instance. The host is not consulted for a
     * signed-in or bearer request, so one host serves every tenant; only an anonymous request on a
     * public site takes its tenant from the host - see
     * {@link #determinePublicSiteTenant(HttpServletRequest)}.
     *
     * <p>
     * A request authenticating with a bearer token is opened in the default tenant as well, whatever
     * session cookie rides along: the token proves an identity of its own, and running it in the tenant
     * another identity selected would let a page holding both act across the two. Such a request names
     * the tenant it wants in the {@link TenantSelectionConstants#TENANT_HEADER} header, which the
     * identity provider side reads once the token is authenticated - validated against the token's own
     * groups, as a session selection is - and re-scopes the request into that tenant.
     *
     * <p>
     * The decision here reads the bare {@code Authorization} header, not an authenticated principal:
     * the filter running this precedes authentication on the chains that add it (basic, snowflake,
     * keycloak), so there is no principal yet. It holds because a tenant can be selected on the cognito
     * and keycloak chains only, and both answer a request carrying an invalid bearer token with 401
     * before anything else runs - a header can never move an authenticated session into another tenant.
     *
     * @param request the request
     * @return the selected tenant, or the default tenant
     */
    private Optional<Tenant> determineSelectedTenant(HttpServletRequest request) {
        if (ProgrammaticRequestMatcher.isBearerAuthorization(request.getHeader(AUTHORIZATION_HEADER))) {
            LOGGER.debug("The request authenticates with a bearer token, so a tenant selected in a session does not apply."
                    + " Will return the default tenant.");
            return Optional.of(TenantImpl.getDefaultTenant());
        }
        HttpSession session = request.getSession(false);
        Object selectedTenantId =
                session == null ? null : session.getAttribute(TenantSelectionConstants.SELECTED_TENANT_ID_SESSION_ATTRIBUTE);
        if (selectedTenantId == null) {
            LOGGER.debug("No tenant is selected for the current request. Will return the default tenant.");
            return Optional.of(TenantImpl.getDefaultTenant());
        }
        Optional<Tenant> tenant = provisionedTenantById(selectedTenantId.toString());
        if (tenant.isEmpty()) {
            LOGGER.warn("Selected tenant [{}] is not a provisioned tenant of this instance. Will return the default tenant.",
                    selectedTenantId);
            return Optional.of(TenantImpl.getDefaultTenant());
        }
        LOGGER.debug("Found selected tenant [{}].", tenant.get());
        return tenant;
    }

    private Optional<Tenant> provisionedTenantById(String tenantId) {
        return TENANT_ID_CACHE.get(tenantId, id -> {
            LOGGER.debug("Searching for tenant with id [{}] from database", id);
            return tenantService.findById(id)
                                .filter(tenant -> {
                                    if (tenant.getStatus() == TenantStatus.PROVISIONED) {
                                        return true;
                                    }
                                    LOGGER.warn("Tenant [{}] is in status [{}] and cannot be entered yet.", id, tenant.getStatus());
                                    return false;
                                })
                                .map(TenantImpl::createFromEntity);
        });
    }

    /**
     * Forgets a tenant in both caches, so a change of its registration or status takes effect at once
     * instead of after the cache expires.
     *
     * @param tenantId the tenant id; may be {@code null}
     * @param subdomain the tenant subdomain; may be {@code null}
     */
    public static void evictFromCaches(String tenantId, String subdomain) {
        if (tenantId != null) {
            TENANT_ID_CACHE.invalidate(tenantId);
        }
        if (subdomain != null) {
            TENANT_CACHE.invalidate(subdomain);
        }
    }

    /**
     * Determine current tenant.
     *
     * @param request the request
     * @return the optional
     */
    public Optional<Tenant> determineTenantSubdomain(HttpServletRequest request) {
        if (!multitenantModeEnabled) {
            LOGGER.debug("The app is in single tenant mode. Will return the default tenant.");
            return Optional.of(TenantImpl.getDefaultTenant());
        }
        List<Optional<String>> subdomains = HOST_HEADERS.stream()
                                                        .map(hostHeader -> determineTenantSubdomain(request, hostHeader))
                                                        .toList();
        if (areEmpty(subdomains)) {
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("Tenant subdomain cannot be extracted from the current request. Will return the default tenant. Headers: [{}]",
                        getHeaders(request));
            }
            return Optional.of(TenantImpl.getDefaultTenant());
        }

        for (Optional<String> subdomain : subdomains) {
            Optional<Tenant> tenant = tenantBySubdomain(subdomain);
            if (tenant.isPresent()) {
                LOGGER.debug("Found registered tenant [{}] for subdomain [{}].", tenant.get(), subdomain.get());
                return tenant;
            }
        }
        return Optional.empty();
    }

    private boolean areEmpty(List<Optional<String>> optionals) {
        for (Optional<?> optional : optionals) {
            if (optional.isPresent()) {
                return false;
            }
        }
        return true;
    }

    private Optional<Tenant> tenantBySubdomain(Optional<String> subdomainOpt) {
        if (subdomainOpt.isEmpty()) {
            return Optional.empty();
        }
        String subdomain = subdomainOpt.get();
        return TENANT_CACHE.get(subdomain, k -> {
            LOGGER.debug("Searching for tenant with subdomain [{}] from database", subdomain);
            return tenantService.findBySubdomain(subdomain)
                                .map(TenantImpl::createFromEntity);
        });
    }

    private String getHeaders(HttpServletRequest request) {
        Map<String, String> headers = new HashMap<>();
        HOST_HEADERS.forEach(h -> headers.put(h, request.getHeader(h)));
        return gson.toJson(headers);
    }

    private Optional<String> determineTenantSubdomain(HttpServletRequest request, String hostHeader) {
        String headerValue = request.getHeader(hostHeader);
        if (null == headerValue) {
            LOGGER.debug("Cannot extract subdomain from header [{}] with null value.", hostHeader);
            return Optional.empty();
        }
        Matcher matcher = TENANT_SUBDOMAIN_PATTERN.matcher(headerValue);
        if (matcher.find()) {
            String tenantSubdomain = matcher.group(1);
            LOGGER.debug("Host [{}] from header [{}] MATCHES tenant subdomain pattern [{}]. Extracted subdomain: [{}]", headerValue,
                    hostHeader, TENANT_SUBDOMAIN_PATTERN.pattern(), tenantSubdomain);

            return Optional.of(tenantSubdomain);
        }
        LOGGER.debug("Host [{}] from header [{}] does NOT match tenant subdomain pattern [{}].", headerValue, hostHeader,
                TENANT_SUBDOMAIN_PATTERN.pattern());
        return Optional.empty();
    }
}
