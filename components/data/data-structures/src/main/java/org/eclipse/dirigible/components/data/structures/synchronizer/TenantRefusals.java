/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.structures.synchronizer;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.dirigible.components.base.tenant.TenantContext;

/**
 * What the database of each tenant still refuses of a failed artefact. An artefact has one state
 * for all its tenants, so a failed one is attempted in each of them, on an idle instance every
 * {@code DIRIGIBLE_SYNCHRONIZER_FAILED_RETRY_INTERVAL_SECONDS}: only what was refused is attempted
 * again, and nothing where all of it was accepted (#9860). It is known since the last start, a file
 * that changed is attempted as a whole.
 */
final class TenantRefusals {

    private final TenantContext tenantContext;

    /** The refused names by tenant, by artefact key; an empty set where everything was accepted. */
    private final Map<String, Map<String, Set<String>>> refused = new ConcurrentHashMap<>();

    /** The last reason of a refusal by tenant, by artefact key. */
    private final Map<String, Map<String, String>> reasons = new ConcurrentHashMap<>();

    TenantRefusals(TenantContext tenantContext) {
        this.tenantContext = tenantContext;
    }

    /**
     * What the current tenant's database refused in the last attempt.
     *
     * @param artefactKey the artefact key
     * @return the refused names, empty when all was accepted, or nothing when the last attempt is
     *         unknown
     */
    Optional<Set<String>> of(String artefactKey) {
        return Optional.ofNullable(refused.getOrDefault(artefactKey, Map.of())
                                          .get(currentTenant()));
    }

    void record(String artefactKey, Set<String> names) {
        if (names.isEmpty()) {
            reasons.computeIfPresent(artefactKey, (key, byTenant) -> {
                byTenant.remove(currentTenant());
                return byTenant;
            });
        }
        refused.computeIfAbsent(artefactKey, key -> new ConcurrentHashMap<>())
               .put(currentTenant(), Set.copyOf(names));
    }

    /**
     * Records why the current tenant's database refused the artefact.
     *
     * @param artefactKey the artefact key
     * @param reason the reason
     * @return true, if it was refused for the same reason the last time, which is no news
     */
    boolean isRepeated(String artefactKey, String reason) {
        String before = reasons.computeIfAbsent(artefactKey, key -> new ConcurrentHashMap<>())
                               .put(currentTenant(), String.valueOf(reason));
        return String.valueOf(reason)
                     .equals(before);
    }

    void forget(String artefactKey) {
        refused.remove(artefactKey);
        reasons.remove(artefactKey);
    }

    private String currentTenant() {
        return tenantContext.getCurrentTenant()
                            .getId();
    }

}
