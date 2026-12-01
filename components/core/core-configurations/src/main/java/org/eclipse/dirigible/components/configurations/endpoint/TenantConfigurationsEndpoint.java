/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.configurations.endpoint;

import java.sql.SQLException;
import java.util.List;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.commons.config.ConfigDescriptors;
import org.eclipse.dirigible.components.base.endpoint.BaseEndpoint;
import org.eclipse.dirigible.components.base.http.roles.ApplicationRoles;
import org.eclipse.dirigible.components.base.http.roles.Roles.RoleNames;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.configurations.domain.TenantConfiguration;
import org.eclipse.dirigible.components.configurations.domain.TenantConfigurationGroup;
import org.eclipse.dirigible.components.configurations.service.SensitiveConfigurations;
import org.eclipse.dirigible.components.configurations.tenant.TenantConfigurationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import jakarta.annotation.security.RolesAllowed;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Manages the configuration entries of the current tenant, stored in the tenant's own
 * DIRIGIBLE_CONFIGURATIONS table. Only the allow-listed keys among them are actually injected into
 * the runtime configuration for the tenant's requests; the rest are stored but inert. Values of
 * sensitive keys are returned masked (see {@link SensitiveConfigurations}).
 *
 * <p>
 * The tenant's {@link ApplicationRoles#OWNER} manages its tenant settings - the allow-listed keys -
 * beside platform staff. Every other key is instance-wide and stays with staff: an owner neither
 * sees it among the stored entries nor writes or deletes it.
 */
@RestController
@RequestMapping(BaseEndpoint.PREFIX_ENDPOINT_CORE + "configurations/tenant")
@RolesAllowed({ApplicationRoles.OWNER, RoleNames.ADMINISTRATOR, RoleNames.OPERATOR})
public class TenantConfigurationsEndpoint extends BaseEndpoint {

    private static final Logger LOGGER = LoggerFactory.getLogger(TenantConfigurationsEndpoint.class);

    private final TenantConfigurationService tenantConfigurationService;

    public TenantConfigurationsEndpoint(TenantConfigurationService tenantConfigurationService) {
        this.tenantConfigurationService = tenantConfigurationService;
    }

    /**
     * Lists the current tenant's configuration entries - only its tenant settings for a caller who is
     * not platform staff.
     *
     * @param request the request, for the caller's roles
     * @return the entries
     */
    @GetMapping
    public ResponseEntity<List<TenantConfiguration>> findAll(HttpServletRequest request) {
        try {
            List<TenantConfiguration> entries = tenantConfigurationService.listForCurrentTenant();
            if (!isStaff(request)) {
                entries = entries.stream()
                                 .filter(entry -> tenantConfigurationService.isTenantOverridable(entry.key()))
                                 .toList();
            }
            return ResponseEntity.ok(masked(entries));
        } catch (SQLException ex) {
            throw readFailure(ex);
        }
    }

    /**
     * Lists the predefined (overridable) configuration keys with the current tenant's value for each
     * ({@code value} is {@code null} when unset). This is the fixed set the settings UI renders.
     *
     * @param group the group ids to keep (repeatable or comma-separated); all keys when absent
     * @return the predefined entries
     */
    @GetMapping("/predefined")
    public ResponseEntity<List<TenantConfiguration>> findPredefined(@RequestParam(name = "group", required = false) List<String> group) {
        try {
            if (group == null || group.isEmpty()) {
                return ResponseEntity.ok(masked(tenantConfigurationService.listPredefinedForCurrentTenant()));
            }
            return ResponseEntity.ok(
                    masked(tenantConfigurationService.listPredefinedForCurrentTenant(ConfigurationsEndpoint.groups(group))));
        } catch (SQLException ex) {
            throw readFailure(ex);
        }
    }

    /**
     * The groups holding tenant-overridable keys, with the number of those keys and of the ones the
     * current tenant sets.
     *
     * @return the groups, in display order
     */
    @GetMapping("/groups")
    public ResponseEntity<List<ConfigDescriptors.GroupSummary>> findGroups() {
        try {
            return ResponseEntity.ok(tenantConfigurationService.listGroupsForCurrentTenant());
        } catch (SQLException ex) {
            throw readFailure(ex);
        }
    }

    /**
     * The tenant-overridable keys, grouped, each with the tenant's value and the platform value it
     * overrides.
     *
     * @param group the group ids to keep (repeatable or comma-separated); all groups when absent
     * @return the groups
     */
    @GetMapping("/descriptors")
    public ResponseEntity<List<TenantConfigurationGroup>> findDescriptors(
            @RequestParam(name = "group", required = false) List<String> group) {
        try {
            return ResponseEntity.ok(tenantConfigurationService.describeForCurrentTenant(ConfigurationsEndpoint.groups(group)));
        } catch (SQLException ex) {
            throw readFailure(ex);
        }
    }

    /**
     * Inserts or updates a configuration entry of the current tenant. The mask submitted back for a
     * sensitive key is an unchanged edit and keeps the stored value.
     *
     * @param configuration the entry to store
     * @param request the request, for the caller's roles
     * @return an empty 200 response
     */
    @PutMapping
    public ResponseEntity<Void> set(@RequestBody TenantConfiguration configuration, HttpServletRequest request) {
        if (configuration == null || configuration.key() == null || configuration.key()
                                                                                 .isBlank()) {
            throw keyRequired();
        }
        requireManageable(configuration.key(), request);
        if (SensitiveConfigurations.isMaskEcho(configuration.key(), configuration.value())) {
            return ResponseEntity.ok()
                                 .build();
        }
        try {
            tenantConfigurationService.set(configuration.key(), configuration.value());
            return ResponseEntity.ok()
                                 .build();
        } catch (SQLException ex) {
            LOGGER.error("Failed to store the tenant configuration [{}]", LogSanitizer.sanitize(configuration.key()), ex);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    /**
     * Deletes a configuration entry of the current tenant.
     *
     * @param key the configuration key
     * @param request the request, for the caller's roles
     * @return an empty 204 response
     */
    @DeleteMapping
    public ResponseEntity<Void> delete(@RequestParam("key") String key, HttpServletRequest request) {
        if (key == null || key.isBlank()) {
            throw keyRequired();
        }
        requireManageable(key, request);
        try {
            tenantConfigurationService.delete(key);
            return ResponseEntity.noContent()
                                 .build();
        } catch (SQLException ex) {
            LOGGER.error("Failed to delete the tenant configuration [{}]", LogSanitizer.sanitize(key), ex);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    private void requireManageable(String key, HttpServletRequest request) {
        if (!isStaff(request) && !tenantConfigurationService.isTenantOverridable(key)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "[" + key + "] is not a tenant setting - only platform staff manage instance-wide configuration");
        }
    }

    private static Refusal keyRequired() {
        return Refusal.badRequest("application-core:refusals.tenantConfig.keyRequired", "Enter the setting's key.")
                      .about("key");
    }

    private static ResponseStatusException readFailure(SQLException ex) {
        LOGGER.error("Failed to read the tenant configuration", ex);
        return new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR);
    }

    private static boolean isStaff(HttpServletRequest request) {
        return request.isUserInRole(RoleNames.ADMINISTRATOR) || request.isUserInRole(RoleNames.OPERATOR);
    }

    private static List<TenantConfiguration> masked(List<TenantConfiguration> configurations) {
        return configurations.stream()
                             .map(c -> new TenantConfiguration(c.key(), SensitiveConfigurations.mask(c.key(), c.value())))
                             .toList();
    }

}
