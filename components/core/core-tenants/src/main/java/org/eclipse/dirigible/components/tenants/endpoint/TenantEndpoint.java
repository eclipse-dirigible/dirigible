/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.tenants.endpoint;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.eclipse.dirigible.components.base.endpoint.BaseEndpoint;
import org.eclipse.dirigible.components.base.endpoint.RequiredFields;
import org.eclipse.dirigible.components.tenants.domain.Tenant;
import org.eclipse.dirigible.components.tenants.domain.TenantIds;
import org.eclipse.dirigible.components.tenants.domain.TenantStatus;
import org.eclipse.dirigible.components.tenants.service.TenantService;
import org.eclipse.dirigible.components.tenants.service.UserService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import jakarta.annotation.security.RolesAllowed;
import jakarta.validation.Valid;

/**
 * The Class TenantEndpoint.
 */
@RestController
@RequestMapping(BaseEndpoint.PREFIX_ENDPOINT_SECURITY + "tenants")
@RolesAllowed({"ADMINISTRATOR", "OPERATOR"})
public class TenantEndpoint {


    /** The tenant service. */
    private final TenantService tenantService;

    /** The user service. */
    private final UserService userService;

    /**
     * Instantiates a new tenants endpoint.
     *
     * @param tenantService the tenant service
     */
    @Autowired
    public TenantEndpoint(TenantService tenantService, UserService userService) {
        this.tenantService = tenantService;
        this.userService = userService;
    }

    /**
     * Gets the all.
     *
     * @return the all
     */
    @GetMapping
    public ResponseEntity<List<Tenant>> getAll() {
        return ResponseEntity.ok(tenantService.getAll());
    }

    /**
     * Gets the tenant.
     *
     * @param id the id
     * @return the response entity
     */
    @GetMapping("/{id}")
    public ResponseEntity<Tenant> get(@PathVariable("id") String id) {
        return ResponseEntity.ok(findExisting(id));
    }

    /**
     * Find by subdomain.
     *
     * @param subdomain the subdomain
     * @return the response entity
     */
    @GetMapping("/search")
    public ResponseEntity<Tenant> findByName(@RequestParam("subdomain") String subdomain) {
        return ResponseEntity.ok(tenantService.findBySubdomain(subdomain)
                                              .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                                                      "There is no tenant with subdomain [" + subdomain + "]")));
    }

    /**
     * Creates the tenant.
     *
     * @param tenantParameter the tenant parameter
     * @return the response entity
     * @throws URISyntaxException the URI syntax exception
     */
    @PostMapping
    public ResponseEntity<URI> createTenant(@Valid @RequestBody TenantParameter tenantParameter) throws URISyntaxException {
        validate(tenantParameter, null);
        Tenant tenant = new Tenant("API_" + tenantParameter.getName(), tenantParameter.getName(), "", tenantParameter.getSubdomain(),
                TenantStatus.INITIAL);
        tenant.setId(UUID.randomUUID()
                         .toString());
        tenant.updateKey();
        tenant = tenantService.save(tenant);
        return ResponseEntity.created(new URI(BaseEndpoint.PREFIX_ENDPOINT_SECURITY + "tenants/" + tenant.getId()))
                             .build();
    }

    /**
     * Updates the tenant.
     *
     * @param id the id of the tenant
     * @param tenantParameter the tenant parameter
     * @return the response entity
     * @throws URISyntaxException the URI syntax exception
     */
    @PutMapping("{id}")
    public ResponseEntity<URI> updateTenant(@PathVariable("id") String id, @Valid @RequestBody TenantParameter tenantParameter)
            throws URISyntaxException {
        Tenant tenant = findExisting(id);
        validate(tenantParameter, id);
        tenant.setName(tenantParameter.getName());
        tenant.setSubdomain(tenantParameter.getSubdomain());
        tenant.updateKey();
        tenant = tenantService.save(tenant);
        return ResponseEntity.created(new URI(BaseEndpoint.PREFIX_ENDPOINT_SECURITY + "tenants/" + tenant.getId()))
                             .build();
    }

    /** The statuses a tenant may be deleted in - see {@link #deleteTenant(String)}. */
    private static final Set<TenantStatus> DELETABLE_STATUSES = EnumSet.of(TenantStatus.INITIAL, TenantStatus.PENDING_ACTIVATION);

    /**
     * Deletes the tenant.
     *
     * <p>
     * A {@link TenantStatus#PENDING_ACTIVATION} tenant is deletable for the same reason an
     * {@link TenantStatus#INITIAL} one is: nothing has been materialized for it yet, so removing it
     * destroys no data. It is the rollback path of the tenant provisioning API - a provisioner that
     * fails between registering a tenant and activating it can take its registration back instead of
     * leaving a half-registered tenant behind. Deleting a {@link TenantStatus#PROVISIONED} tenant is
     * still refused; that is deprovisioning, and it is a different problem.
     *
     * @param id the id of the tenant
     * @return the response entity
     * @throws URISyntaxException the URI syntax exception
     */
    @DeleteMapping("{id}")
    public ResponseEntity<String> deleteTenant(@PathVariable("id") String id) throws URISyntaxException {
        Tenant tenant = findExisting(id);
        if (DELETABLE_STATUSES.contains(tenant.getStatus())) {
            userService.findUsersByTenantId(tenant.getId())
                       .forEach(user -> userService.deleteUser(user.getId()));
            tenantService.delete(tenant);
            return ResponseEntity.noContent()
                                 .build();
        }
        return ResponseEntity.badRequest()
                             .body("Deletion of already provisioned tenants is currently not supported");
    }

    /**
     * Finds a tenant by id.
     *
     * @param id the id
     * @return the tenant
     * @throws ResponseStatusException 404 when there is none
     */
    private Tenant findExisting(String id) {
        return tenantService.findById(id)
                            .orElseThrow(
                                    () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "There is no tenant with id [" + id + "]"));
    }

    /**
     * Refuses a tenant body the platform could not serve: a missing name or subdomain, a subdomain no
     * host name can carry, or one another tenant holds.
     *
     * @param tenantParameter the body
     * @param id the id of the tenant being updated, null on create
     * @throws ResponseStatusException 400 or 409, naming the field
     */
    private void validate(TenantParameter tenantParameter, String id) {
        RequiredFields.of()
                      .field("name", tenantParameter.getName())
                      .field("subdomain", tenantParameter.getSubdomain())
                      .check();
        String subdomain = tenantParameter.getSubdomain();
        if (!TenantIds.isValid(subdomain)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, TenantIds.invalidSubdomainMessage(subdomain));
        }
        tenantService.findBySubdomain(subdomain)
                     .filter(owner -> !owner.getId()
                                            .equals(id))
                     .ifPresent(owner -> {
                         throw new ResponseStatusException(HttpStatus.CONFLICT,
                                 "Subdomain [" + subdomain + "] is already used by tenant [" + owner.getId() + "]");
                     });
    }

}
