/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.cms.access;

import java.io.IOException;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.base.tenant.TenantDataReplacedListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The single authority on who may read or write a CMS path.
 * <p>
 * Grants are tenant data, kept in {@link CmsAccessStore} and cached per tenant. The cache is
 * dropped on every write, so a grant or a revoke takes effect on the next request - the mechanism
 * this replaces needed up to a minute, a synchronization round and two caches to propagate the same
 * decision. A writer that does not go through this class - a tenant's import replaces the table -
 * announces itself to the {@link TenantDataReplacedListener} this is.
 * <p>
 * The cache is per node. A clustered deployment would need an external invalidation signal, exactly
 * as the per-tenant configuration cache does today; that is a known limitation rather than an
 * oversight (#9808) - after a tenant's import the other nodes are restarted.
 * <p>
 * <b>A path is matched as it is written</b>, case and all: {@code /shop/Staff} is not
 * {@code /shop/staff}, and a grant on one says nothing about the other. So a store answers a name
 * in one spelling: S3 keys are compared byte for byte, and the internal store, which sits on a file
 * system that may take the two for one name, answers the stored spelling only and holds every other
 * for a path with nothing at it. Do not fold case here instead: two documents that differ in case
 * are two documents wherever the store can hold both.
 */
@Component
public class CmsAccessService implements TenantDataReplacedListener {

    private static final Logger LOGGER = LoggerFactory.getLogger(CmsAccessService.class);

    /** Cache key for the single-tenant case and for reads outside a tenant scope. */
    private static final String DEFAULT_TENANT = "__default";

    private final CmsAccessStore store;
    private final TenantContext tenantContext;
    private final Map<String, List<CmsAccessGrant>> cache = new ConcurrentHashMap<>();

    CmsAccessService(CmsAccessStore store, TenantContext tenantContext) {
        this.store = store;
        this.tenantContext = tenantContext;
    }

    /**
     * Whether a caller holding the given roles may act on a path.
     *
     * @param path the CMS path
     * @param method {@code READ} or {@code WRITE}
     * @param holdsRole tells whether the caller holds a role
     * @return true when allowed
     */
    public boolean isAllowed(String path, String method, Predicate<String> holdsRole) {
        List<CmsAccessGrant> grants = grants();
        if (grants.isEmpty()) {
            return true;
        }
        if (CmsAccessGrant.METHOD_WRITE.equalsIgnoreCase(method)
                && !CmsAccessResolution.isAllowed(grants, path, CmsAccessGrant.METHOD_READ, holdsRole)) {
            return false; // writing implies reading
        }
        return CmsAccessResolution.isAllowed(grants, path, method, holdsRole);
    }

    /**
     * The grants that decide a path, for the management surface: those declared ON the path and those
     * inherited from an ancestor.
     *
     * @param path the CMS path
     * @return the effective grants
     */
    public EffectiveGrants effectiveGrants(String path) {
        String normalized = CmsAccessResolution.normalize(path);
        List<CmsAccessGrant> own = grants().stream()
                                           .filter(grant -> CmsAccessResolution.normalize(grant.path())
                                                                               .equals(normalized))
                                           .toList();
        List<CmsAccessGrant> inherited = grants().stream()
                                                 .filter(grant -> !CmsAccessResolution.normalize(grant.path())
                                                                                      .equals(normalized))
                                                 .filter(grant -> CmsAccessResolution.ancestry(normalized)
                                                                                     .contains(CmsAccessResolution.normalize(grant.path())))
                                                 .toList();
        return new EffectiveGrants(normalized, own, inherited);
    }

    /**
     * Grants a role read or write access to a path.
     *
     * @param path the CMS path
     * @param method {@code READ} or {@code WRITE}
     * @param role the role
     * @param user who is granting
     * @throws SQLException when the write fails
     */
    public void grant(String path, String method, String role, String user) throws SQLException {
        store.add(new CmsAccessGrant(CmsAccessResolution.normalize(path), method.toUpperCase(), role), user);
        invalidate();
        LOGGER.info("Granted [{}] on [{}] to role [{}] by [{}]", method, path, role, user);
    }

    /**
     * Revokes a grant.
     *
     * @param path the CMS path
     * @param method {@code READ} or {@code WRITE}
     * @param role the role
     * @param user who is revoking
     * @throws SQLException when the write fails
     */
    public void revoke(String path, String method, String role, String user) throws SQLException {
        store.remove(new CmsAccessGrant(CmsAccessResolution.normalize(path), method.toUpperCase(), role));
        invalidate();
        LOGGER.info("Revoked [{}] on [{}] from role [{}] by [{}]", method, path, role, user);
    }

    /**
     * Moves a path and carries the grants on it and on everything under it to where it lands, so a
     * rename never leaves a subtree behind on a path no grant covers.
     * <p>
     * No moment exists at which the moved content is unprotected: the grants are first copied to the
     * new paths, then the content is moved, and only then are the old paths' grants removed. A move
     * that fails takes the copies back. Should removing the old grants fail after the move succeeded,
     * the move stands and the failure is logged: the grants left on the old paths restrict nothing that
     * is still there.
     *
     * @param fromPath the path being moved
     * @param toPath where it lands
     * @param user who is moving it
     * @param move the move itself
     * @throws IOException when the move fails, or when the grants could not be carried - the move is
     *         not made then
     */
    public void relocate(String fromPath, String toPath, String user, PathMove move) throws IOException {
        relocate(fromPath, toPath, user, move, () -> false);
    }

    /**
     * Like {@link #relocate(String, String, String, PathMove)}, for a store whose move is not atomic:
     * when the move fails, {@code landed} says whether the content is nevertheless at the new path. If
     * it is (or the question cannot be answered), the grants stay on the new path - content there
     * without its rules would be open to everybody - and the failure is still thrown; they are taken
     * back only when the move verifiably did not happen.
     *
     * @param fromPath the path being moved
     * @param toPath where it lands
     * @param user who is moving it
     * @param move the move itself
     * @param landed whether the content is at {@code toPath}
     * @throws IOException when the move fails, or when the grants could not be carried
     */
    public void relocate(String fromPath, String toPath, String user, PathMove move, BooleanSupplier landed) throws IOException {
        String source = CmsAccessResolution.normalize(fromPath);
        String target = CmsAccessResolution.normalize(toPath);
        List<CmsAccessGrant> carried = grants().stream()
                                               .filter(grant -> isAtOrUnder(CmsAccessResolution.normalize(grant.path()), source))
                                               .toList();
        if (carried.isEmpty() || source.equals(target)) {
            // nothing to carry, or nowhere to carry it: the grants already are where the content stays
            move.run();
            return;
        }
        List<CmsAccessGrant> rebased = carried.stream()
                                              .map(grant -> new CmsAccessGrant(target + CmsAccessResolution.normalize(grant.path())
                                                                                                           .substring(source.length()),
                                                      grant.method(), grant.role()))
                                              .toList();
        List<CmsAccessGrant> added;
        try {
            added = store.addAll(rebased, user);
        } catch (SQLException e) {
            throw new IOException("The access grants of [" + source + "] could not be carried to [" + target + "]", e);
        } finally {
            invalidate();
        }
        try {
            move.run();
        } catch (IOException | RuntimeException e) {
            if (isLanded(landed, target)) {
                LOGGER.error("Moving [{}] to [{}] failed, but the content is at the new path: its access grants stay there",
                        LogSanitizer.sanitize(source), LogSanitizer.sanitize(target), e);
            } else {
                takeBack(added, e);
            }
            throw e;
        }
        try {
            store.removeAll(carried);
        } catch (SQLException e) {
            LOGGER.error("Moved [{}] to [{}] with its access grants, but the grants could not be removed from the old paths",
                    LogSanitizer.sanitize(source), LogSanitizer.sanitize(target), e);
        } finally {
            invalidate();
        }
        LOGGER.info("Carried {} access grant(s) from [{}] to [{}] for [{}]", carried.size(), LogSanitizer.sanitize(source),
                LogSanitizer.sanitize(target), LogSanitizer.sanitize(user));
    }

    private static boolean isLanded(BooleanSupplier landed, String target) {
        try {
            return landed.getAsBoolean();
        } catch (RuntimeException e) {
            LOGGER.error("Could not tell whether [{}] exists after a failed move, keeping its access grants", LogSanitizer.sanitize(target),
                    e);
            return true;
        }
    }

    /**
     * Drops the grants on a path that no longer exists and on everything under it, so a folder or
     * document created later under the same name is not restricted by rules written for what was
     * deleted. Called once the content is gone: should removing the grants fail, the delete stands and
     * the failure is logged - rules kept for absent content restrict nothing until something of that
     * name is created again.
     *
     * @param path the deleted path
     */
    public void removeSubtree(String path) {
        String normalized = CmsAccessResolution.normalize(path);
        List<CmsAccessGrant> doomed = grants().stream()
                                              .filter(grant -> isAtOrUnder(CmsAccessResolution.normalize(grant.path()), normalized))
                                              .toList();
        if (doomed.isEmpty()) {
            return;
        }
        try {
            store.removeAll(doomed);
            LOGGER.info("Removed {} access grant(s) of the deleted [{}]", doomed.size(), LogSanitizer.sanitize(normalized));
        } catch (SQLException e) {
            LOGGER.error("Deleted [{}], but its {} access grant(s) could not be removed", LogSanitizer.sanitize(normalized), doomed.size(),
                    e);
        } finally {
            invalidate();
        }
    }

    private void takeBack(List<CmsAccessGrant> added, Exception cause) {
        try {
            store.removeAll(added);
        } catch (SQLException e) {
            LOGGER.error("Failed to remove the {} access grant(s) copied for a move that failed: {}", added.size(),
                    LogSanitizer.sanitize(added), e);
            cause.addSuppressed(e);
        } finally {
            invalidate();
        }
    }

    private static boolean isAtOrUnder(String path, String ancestor) {
        return path.equals(ancestor) || path.startsWith(ancestor.endsWith("/") ? ancestor : ancestor + "/");
    }

    /** Drops the current tenant's cached grants. */
    public void invalidate() {
        cache.remove(tenantKey());
    }

    /**
     * Drops the cached grants of a tenant whose table something else wrote, so the next decision reads
     * the grants the table holds now. The grants read outside a tenant scope go with them: in a
     * single-tenant instance they are the same table.
     *
     * @param tenantId the tenant whose grants were written
     */
    @Override
    public void tenantDataReplaced(String tenantId) {
        cache.remove(tenantId);
        cache.remove(DEFAULT_TENANT);
    }

    /**
     * The current tenant's grants, loaded on first use.
     * <p>
     * A read failure yields NO grants rather than an exception: the CMS is open by default, and a store
     * that cannot be read must not take the Documents surface down with it. It is logged at error level
     * so the cause is visible.
     *
     * @return the grants
     */
    List<CmsAccessGrant> grants() {
        return cache.computeIfAbsent(tenantKey(), key -> {
            try {
                return List.copyOf(store.readAll());
            } catch (SQLException e) {
                LOGGER.error("Failed to read the CMS access grants for tenant [{}]", key, e);
                return List.of();
            }
        });
    }

    private String tenantKey() {
        try {
            return tenantContext.isInitialized() ? tenantContext.getCurrentTenant()
                                                                .getId()
                    : DEFAULT_TENANT;
        } catch (RuntimeException e) {
            LOGGER.debug("No tenant in scope; using the default cache key", e);
            return DEFAULT_TENANT;
        }
    }

    /**
     * A move of CMS content, run by {@link #relocate} between carrying the grants and removing the old
     * ones.
     */
    @FunctionalInterface
    public interface PathMove {

        /**
         * Moves the content.
         *
         * @throws IOException when the CMS cannot be written
         */
        void run() throws IOException;
    }

    /**
     * What decides a path, split into what is declared on it and what it inherits.
     *
     * @param path the normalized path
     * @param own the grants declared on the path itself
     * @param inherited the grants inherited from an ancestor
     */
    public record EffectiveGrants(String path, List<CmsAccessGrant> own, List<CmsAccessGrant> inherited) {

        /**
         * Everything that bears on the path, declared and inherited together.
         *
         * @return the union of the two lists
         */
        public List<CmsAccessGrant> all() {
            List<CmsAccessGrant> all = new java.util.ArrayList<>(own);
            all.addAll(inherited);
            return all;
        }
    }
}
