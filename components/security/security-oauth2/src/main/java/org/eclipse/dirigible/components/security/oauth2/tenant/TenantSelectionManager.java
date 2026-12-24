/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.security.oauth2.tenant;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.tenant.GlobalRolesScope;
import org.eclipse.dirigible.components.base.tenant.groups.TenantGroupsParser;
import org.eclipse.dirigible.components.base.tenant.groups.UserTenantAssignments;
import org.eclipse.dirigible.components.base.tenant.clients.IntegrationClient;
import org.eclipse.dirigible.components.base.util.AuthoritiesUtil;
import org.eclipse.dirigible.components.security.oauth2.resourceserver.IntegrationClientAuthenticationToken;
import org.eclipse.dirigible.components.tenants.domain.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.tenants.domain.TenantStatus;
import org.eclipse.dirigible.components.tenants.service.TenantService;
import org.eclipse.dirigible.components.tenants.tenant.TenantAccessRefusedEvent;
import org.eclipse.dirigible.components.tenants.tenant.TenantEnteredEvent;
import org.eclipse.dirigible.components.tenants.tenant.TenantImpl;
import org.eclipse.dirigible.components.tenants.tenant.TenantSelectionConstants;
import org.eclipse.dirigible.components.tenants.tenant.TenantSelectionRevokedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.stereotype.Component;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Grants a user the tenant they picked.
 *
 * <p>
 * The selection is kept in the HTTP session, where the tenant scope of every following request
 * reads it, and the authorities of the session become the user's global roles plus the roles their
 * groups grant them <em>in that tenant</em>. Selecting again is how a user switches tenant: the
 * session attribute and the authorities are replaced together, with no re-login. A bearer request
 * has no session and names its tenant on every request instead - see
 * {@link #enterTenant(JwtAuthenticationToken, String)}.
 *
 * <p>
 * The identity provider stays the authority on membership - a selection is only accepted when the
 * user's own groups grant the tenant.
 */
@Component
public class TenantSelectionManager {

    /** The Constant LOGGER. */
    private static final Logger LOGGER = LoggerFactory.getLogger(TenantSelectionManager.class);

    private final TenantGroupsClaim groupsClaim;

    private final TenantService tenantService;

    private final SecurityContextRepository securityContextRepository;

    private final ApplicationEventPublisher events;

    /** The tenant the current request was opened in - the selected one, when it is provisioned. */
    private final TenantContext tenantContext;

    /**
     * Instantiates a new tenant selection manager. Annotated because the class carries a second
     * constructor for the tests, so the injectable one has to be named.
     *
     * @param groupsClaim the claim the user groups are read from
     * @param tenantService the tenant registry of this instance
     * @param events where a tenant entered is announced
     * @param tenantContext the tenant scope of the current request
     */
    @Autowired
    public TenantSelectionManager(TenantGroupsClaim groupsClaim, TenantService tenantService, ApplicationEventPublisher events,
            TenantContext tenantContext) {
        this(groupsClaim, tenantService, new HttpSessionSecurityContextRepository(), events, tenantContext);
    }

    /**
     * Instantiates a new tenant selection manager.
     *
     * @param groupsClaim the claim the user groups are read from
     * @param tenantService the tenant registry of this instance
     * @param securityContextRepository where the rebuilt authentication is persisted
     * @param events where a tenant entered is announced
     * @param tenantContext the tenant scope of the current request
     */
    TenantSelectionManager(TenantGroupsClaim groupsClaim, TenantService tenantService, SecurityContextRepository securityContextRepository,
            ApplicationEventPublisher events, TenantContext tenantContext) {
        this.groupsClaim = groupsClaim;
        this.tenantService = tenantService;
        this.securityContextRepository = securityContextRepository;
        this.events = events;
        this.tenantContext = tenantContext;
    }

    /**
     * What the groups of the authenticated user say about this application.
     *
     * @param authentication the authentication; may be {@code null}
     * @return the assignments, never {@code null}
     */
    public UserTenantAssignments assignmentsOf(Authentication authentication) {
        Set<String> groups = groupsClaim.groupsOf(authentication);
        if (groups.isEmpty()) {
            return UserTenantAssignments.empty();
        }
        return TenantGroupsParser.parse(groups, DirigibleConfig.APP_ID.getStringValue(), GlobalRolesScope.fromConfiguration());
    }

    /**
     * The tenants the user may enter, in the order their groups name them.
     *
     * @param authentication the authentication; may be {@code null}
     * @return the tenants, never {@code null}
     */
    public List<TenantOption> availableTenants(Authentication authentication) {
        List<TenantOption> options = new ArrayList<>();
        String user = authentication == null ? null : authentication.getName();
        for (String tenantId : assignmentsOf(authentication).tenantIds()) {
            Optional<Tenant> tenant = tenantService.findById(tenantId);
            String name = tenant.map(Tenant::getName)
                                .orElse(tenantId);
            TenantOption.State state = stateOf(tenant, tenantId, user);
            options.add(new TenantOption(tenantId, name, TenantOption.State.READY == state, state));
        }
        return options;
    }

    /**
     * The tenant the session has selected, if any.
     *
     * @param request the request
     * @return the selected tenant id, or {@code null}
     */
    public String selectedTenantId(HttpServletRequest request) {
        Object selected = request.getSession(false) == null ? null
                : request.getSession(false)
                         .getAttribute(TenantSelectionConstants.SELECTED_TENANT_ID_SESSION_ATTRIBUTE);
        return selected == null ? null : selected.toString();
    }

    /**
     * Enters a tenant: stores the selection in the session and rebuilds the authorities of the
     * authenticated user as their global roles plus their roles in that tenant.
     *
     * <p>
     * The tenant scope of the current request was opened before this ran, so the selection takes effect
     * from the next request on - which is why the picker navigates away after a successful selection.
     *
     * @param request the request
     * @param response the response
     * @param tenantId the tenant to enter
     * @return the role names the user now has
     * @throws TenantSelectionException if the user's groups do not grant the tenant, if this instance
     *         does not know it or has not provisioned it, or if the request carries no interactive
     *         session
     */
    public Set<String> selectTenant(HttpServletRequest request, HttpServletResponse response, String tenantId) {
        Authentication authentication = SecurityContextHolder.getContext()
                                                             .getAuthentication();
        if (!(authentication instanceof OAuth2AuthenticationToken oauth2Authentication)) {
            throw new TenantSelectionException(TenantSelectionException.Reason.NOT_AN_INTERACTIVE_SESSION, tenantId,
                    "Only a logged in user can select a tenant - a bearer request names its tenant in the ["
                            + TenantSelectionConstants.TENANT_HEADER + "] header instead");
        }
        UserTenantAssignments assignments = assignmentsOf(authentication);
        enterableTenant(assignments, tenantId, authentication.getName());
        String previousTenantId = selectedTenantId(request);
        request.getSession()
               .setAttribute(TenantSelectionConstants.SELECTED_TENANT_ID_SESSION_ATTRIBUTE, tenantId);
        Set<String> roles = rolesOf(assignments, tenantId);
        reauthenticate(oauth2Authentication, roles, request, response);

        LOGGER.debug("User [{}] selected tenant [{}] and has roles [{}].", authentication.getName(), tenantId, roles);
        // The one place both the picker and the auto-selection of a user's only tenant go through, so it
        // is where a sign-in into a tenant is announced. A listener's failure must not undo the selection,
        // which is why listeners catch their own.
        OidcUser oidcUser = oauth2Authentication.getPrincipal() instanceof OidcUser user ? user : null;
        String email = oidcUser == null ? null : oidcUser.getEmail();
        String name = oidcUser == null ? null : oidcUser.getFullName();
        events.publishEvent(new TenantEnteredEvent(tenantId, authentication.getName(), email, Instant.now(), previousTenantId, name));
        return roles;
    }

    /**
     * Enters a tenant for the duration of one bearer request: validates the tenant exactly as a session
     * selection is validated and hands back the authentication the request continues with - the token's
     * own authorities plus the roles the user's groups grant in that tenant.
     *
     * <p>
     * Nothing is stored: a bearer request carries no session, so the next request names its tenant
     * again. The identity provider stays the authority on membership, as for a session.
     *
     * @param authentication the authenticated bearer token
     * @param tenantId the tenant the request names
     * @return the tenant to run the request in and the authentication to run it as
     * @throws TenantSelectionException if the user's groups do not grant the tenant, or if this
     *         instance does not know it or has not provisioned it
     */
    public BearerTenantSelection enterTenant(JwtAuthenticationToken authentication, String tenantId) {
        UserTenantAssignments assignments = assignmentsOf(authentication);
        Tenant tenant = enterableTenant(assignments, tenantId, authentication.getName());
        Set<GrantedAuthority> authorities = new LinkedHashSet<>(authentication.getAuthorities());
        authorities.addAll(AuthoritiesUtil.toAuthorities(assignments.rolesFor(tenantId)));
        JwtAuthenticationToken entered = new JwtAuthenticationToken(authentication.getToken(), authorities, authentication.getName());
        entered.setDetails(authentication.getDetails());

        LOGGER.debug("Bearer user [{}] enters tenant [{}] with roles [{}] for this request.", authentication.getName(), tenantId,
                AuthoritiesUtil.toRoleNames(authorities));
        return new BearerTenantSelection(TenantImpl.createFromEntity(tenant), entered);
    }

    /**
     * Enters the tenant of an integration client for the duration of one request: only the tenant the
     * registry registers the client for, and only once it is provisioned here. The request continues
     * with the roles the registry gives the client there - nothing its token's scopes map to.
     *
     * @param client the authenticated integration client
     * @param tenantId the tenant the request names
     * @return the tenant to run the request in and the authentication to run it as
     * @throws TenantSelectionException if the client is not registered for the tenant, or if this
     *         instance does not know it or has not provisioned it
     */
    public BearerTenantSelection enterTenantAsClient(IntegrationClientAuthenticationToken client, String tenantId) {
        IntegrationClient registered = client.getClient();
        if (!registered.tenantId()
                       .equals(tenantId)) {
            refuseNotAMember(tenantId, client.getName());
            throw new TenantSelectionException(TenantSelectionException.Reason.NOT_A_MEMBER, tenantId,
                    "Client [" + client.getName() + "] is not registered for tenant [" + tenantId + "] of this application");
        }
        Tenant tenant = registeredAndProvisioned(tenantId, client.getName());
        IntegrationClientAuthenticationToken entered = client.inItsTenant();

        // the registry's tenant id, equal to the requested one by now - the header itself is not logged
        LOGGER.debug("Integration client [{}] enters tenant [{}] with roles [{}] for this request.", registered.clientId(),
                registered.tenantId(), registered.roles());
        return new BearerTenantSelection(TenantImpl.createFromEntity(tenant), entered);
    }

    /**
     * The tenant a user may enter: one their groups grant, registered here and provisioned.
     *
     * @param assignments what the user's groups say
     * @param tenantId the tenant asked for
     * @param user the user, for the messages
     * @return the registration of the tenant
     * @throws TenantSelectionException if the tenant cannot be entered
     */
    private Tenant enterableTenant(UserTenantAssignments assignments, String tenantId, String user) {
        if (assignments.rolesFor(tenantId)
                       .isEmpty()) {
            refuseNotAMember(tenantId, user);
            throw new TenantSelectionException(TenantSelectionException.Reason.NOT_A_MEMBER, tenantId,
                    "User [" + user + "] is not assigned to tenant [" + tenantId + "] of this application");
        }
        return registeredAndProvisioned(tenantId, user);
    }

    /**
     * Announces a refused attempt to enter a tenant the caller does not belong to.
     *
     * @param tenantId the tenant asked for
     * @param principal the caller
     */
    private void refuseNotAMember(String tenantId, String principal) {
        if (tenantId != null && principal != null) {
            events.publishEvent(
                    new TenantAccessRefusedEvent(tenantId, principal, TenantSelectionException.Reason.NOT_A_MEMBER.name(), Instant.now()));
        }
    }

    /**
     * The registration of a tenant that may be entered: registered here and provisioned.
     *
     * @param tenantId the tenant asked for
     * @param user the caller, for the messages
     * @return the registration of the tenant
     * @throws TenantSelectionException if this instance does not know the tenant or has not provisioned
     *         it
     */
    private Tenant registeredAndProvisioned(String tenantId, String user) {
        Optional<Tenant> tenant = tenantService.findById(tenantId);
        if (tenant.isEmpty()) {
            warnUnknownTenant(tenantId, user);
            throw new TenantSelectionException(TenantSelectionException.Reason.UNKNOWN_HERE, tenantId,
                    "Tenant [" + tenantId + "] is not registered in this application");
        }
        if (isSuspended(tenant)) {
            throw new TenantSelectionException(TenantSelectionException.Reason.SUSPENDED, tenantId,
                    "Tenant [" + tenantId + "] is suspended. Contact its owner.");
        }
        if (!isProvisioned(tenant)) {
            throw new TenantSelectionException(TenantSelectionException.Reason.NOT_PROVISIONED_HERE, tenantId,
                    "Tenant [" + tenantId + "] is not provisioned in this application yet");
        }
        return tenant.get();
    }

    /**
     * Re-applies the authorities the current selection implies, when they drifted from what the user's
     * groups now grant.
     *
     * <p>
     * Two things make them drift: an access-token refresh rebuilds the authorities from the identity
     * provider, which yields the global roles only, and a group revoked at the identity provider is
     * reflected in the very next token. A selection that is no longer granted is dropped, so the user
     * is asked to pick again instead of keeping roles they lost.
     *
     * <p>
     * The tenant scope of the current request was opened from the selection before this ran, so a
     * caller must not serve the request in it once the selection is dropped - see the return value.
     *
     * @param request the request
     * @param response the response
     * @return false when the selection was dropped, so the current request must not continue in the
     *         tenant scope it was opened in; true otherwise
     */
    public boolean ensureConsistent(HttpServletRequest request, HttpServletResponse response) {
        Authentication authentication = SecurityContextHolder.getContext()
                                                             .getAuthentication();
        if (!(authentication instanceof OAuth2AuthenticationToken oauth2Authentication)) {
            return true;
        }
        String selectedTenantId = selectedTenantId(request);
        if (selectedTenantId == null) {
            return true;
        }
        UserTenantAssignments assignments = assignmentsOf(authentication);
        if (assignments.rolesFor(selectedTenantId)
                       .isEmpty()) {
            LOGGER.debug("User [{}] is no longer assigned to the selected tenant [{}]. Dropping the selection.", authentication.getName(),
                    selectedTenantId);
            request.getSession()
                   .removeAttribute(TenantSelectionConstants.SELECTED_TENANT_ID_SESSION_ATTRIBUTE);
            reauthenticate(oauth2Authentication, assignments.globalRoles(), request, response);
            events.publishEvent(new TenantSelectionRevokedEvent(selectedTenantId, authentication.getName(), Instant.now()));
            return false;
        }
        if (isSuspendedSelection(selectedTenantId)) {
            // The scope of this request was not opened in the tenant (a suspended tenant is never
            // resolved), and no later one may be: the selection goes, whatever the session's age.
            LOGGER.debug("The selected tenant [{}] of user [{}] is suspended. Dropping the selection.", selectedTenantId,
                    authentication.getName());
            request.getSession()
                   .removeAttribute(TenantSelectionConstants.SELECTED_TENANT_ID_SESSION_ATTRIBUTE);
            reauthenticate(oauth2Authentication, assignments.globalRoles(), request, response);
            return false;
        }
        Set<String> expectedRoles = rolesOf(assignments, selectedTenantId);
        Set<String> currentRoles = new LinkedHashSet<>(AuthoritiesUtil.toRoleNames(authentication.getAuthorities()));
        if (!currentRoles.equals(expectedRoles)) {
            LOGGER.debug("Re-applying the roles of tenant [{}] for user [{}]: [{}] instead of [{}].", selectedTenantId,
                    authentication.getName(), expectedRoles, currentRoles);
            reauthenticate(oauth2Authentication, expectedRoles, request, response);
        }
        return true;
    }

    private Set<String> rolesOf(UserTenantAssignments assignments, String tenantId) {
        Set<String> roles = new LinkedHashSet<>(assignments.globalRoles());
        roles.addAll(assignments.rolesFor(tenantId));
        return roles;
    }

    /**
     * Replaces the authentication of the session with one carrying the given roles, the way the session
     * revalidation does after a token refresh. The session id is deliberately kept: it is the same user
     * in the same identity provider session.
     *
     * @param authentication the current authentication
     * @param roles the role names to grant
     * @param request the request
     * @param response the response
     */
    private void reauthenticate(OAuth2AuthenticationToken authentication, Set<String> roles, HttpServletRequest request,
            HttpServletResponse response) {
        Collection<GrantedAuthority> authorities = new LinkedHashSet<>(AuthoritiesUtil.toAuthorities(roles));
        OAuth2AuthenticationToken reauthenticated = new OAuth2AuthenticationToken(authentication.getPrincipal(), authorities,
                authentication.getAuthorizedClientRegistrationId());
        reauthenticated.setDetails(authentication.getDetails());

        SecurityContext securityContext = SecurityContextHolder.createEmptyContext();
        securityContext.setAuthentication(reauthenticated);
        SecurityContextHolder.setContext(securityContext);
        securityContextRepository.saveContext(securityContext, request, response);
    }

    private boolean isProvisioned(Optional<Tenant> tenant) {
        return tenant.filter(found -> TenantStatus.PROVISIONED == found.getStatus())
                     .isPresent();
    }

    /**
     * Whether the selected tenant is suspended. Asked on every request that holds a selection, so the
     * registry is read only when it can be: the request's scope was opened from the selection by the
     * tenant extractor, which resolves a provisioned tenant only - a request running in the selected
     * tenant cannot have a suspended one.
     *
     * @param selectedTenantId the selected tenant
     * @return true when the selected tenant is suspended
     */
    private boolean isSuspendedSelection(String selectedTenantId) {
        if (tenantContext.isInitialized() && selectedTenantId.equals(tenantContext.getCurrentTenant()
                                                                                  .getId())) {
            return false;
        }
        return isSuspended(tenantService.findById(selectedTenantId));
    }

    private boolean isSuspended(Optional<Tenant> tenant) {
        return tenant.filter(found -> TenantStatus.SUSPENDED == found.getStatus())
                     .isPresent();
    }

    /**
     * What this instance knows about a tenant a user's groups grant them.
     *
     * @param tenant the registration, empty when there is none
     * @param tenantId the tenant id the groups name
     * @param user the user the groups belong to, for the log
     * @return the state
     */
    private TenantOption.State stateOf(Optional<Tenant> tenant, String tenantId, String user) {
        if (tenant.isEmpty()) {
            warnUnknownTenant(tenantId, user);
            return TenantOption.State.UNKNOWN;
        }
        if (isSuspended(tenant)) {
            return TenantOption.State.SUSPENDED;
        }
        return isProvisioned(tenant) ? TenantOption.State.READY : TenantOption.State.PREPARING;
    }

    /**
     * Reports a tenant the identity provider grants and this instance has never been told about.
     *
     * <p>
     * At WARN because nothing here will resolve it on its own and the user cannot act on it: the group
     * is real, the tenant is not, and only an operator can tell which of the two is wrong. The picker
     * is rendered on sign-in and on an explicit switch, so this does not sit on a hot path.
     *
     * @param tenantId the tenant the groups name
     * @param user the user the groups belong to
     */
    private void warnUnknownTenant(String tenantId, String user) {
        LOGGER.warn(
                "User [{}] is granted tenant [{}] of application [{}] by their groups, but no such tenant is registered in this instance,"
                        + " so it cannot be entered. Either it was never provisioned here, or its registration was lost.",
                user, tenantId, DirigibleConfig.APP_ID.getStringValue());
    }
}
