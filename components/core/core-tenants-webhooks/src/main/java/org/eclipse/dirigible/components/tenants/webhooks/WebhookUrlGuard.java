/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.tenants.webhooks;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Optional;

import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.http.OutboundUrlGuard;

/**
 * Decides whether a webhook URL may be called: HTTPS only, and never an address inside the
 * deployment's own network (SSRF). Asked at registration and again before every attempt, because a
 * name can be pointed elsewhere after it was registered. The rules are {@link OutboundUrlGuard}'s.
 *
 * <p>
 * {@link DirigibleConfig#TENANT_WEBHOOKS_ALLOW_LOOPBACK_FOR_TESTS} lets a test receive on a plain
 * HTTP loopback URL; link-local and private addresses stay refused with it.
 */
final class WebhookUrlGuard {

    /** Resolves a host name. */
    @FunctionalInterface
    interface Resolver {

        /**
         * Resolves a host.
         *
         * @param host the host name or literal
         * @return every address it resolves to
         * @throws UnknownHostException when it resolves to nothing
         */
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    private WebhookUrlGuard() {}

    /**
     * Why the URL may not be called, under the configured switch and the system resolver.
     *
     * @param url the URL
     * @return the reason, empty when it may be called
     */
    static Optional<String> problem(String url) {
        return OutboundUrlGuard.problem(url, DirigibleConfig.TENANT_WEBHOOKS_ALLOW_LOOPBACK_FOR_TESTS.getBooleanValue());
    }

    /**
     * Why the URL may not be called.
     *
     * @param url the URL
     * @param allowLoopback whether the test switch is on
     * @param resolver the resolver
     * @return the reason, empty when it may be called
     */
    static Optional<String> problem(String url, boolean allowLoopback, Resolver resolver) {
        return OutboundUrlGuard.problem(url, allowLoopback, resolver::resolve);
    }
}
