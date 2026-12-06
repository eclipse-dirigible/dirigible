/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.engine.java.member;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.components.base.context.OriginatingUser;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.base.tenant.TenantMemberEvent;
import org.eclipse.dirigible.components.base.tenant.TenantUserForgetParticipant;
import org.eclipse.dirigible.components.configurations.tenant.TenantConfigurationService;
import org.eclipse.dirigible.engine.java.component.ComponentContainer;
import org.eclipse.dirigible.engine.java.spi.JavaClassConsumer;
import org.eclipse.dirigible.engine.java.spi.LoadedClass;
import org.eclipse.dirigible.sdk.security.TenantMember;
import org.eclipse.dirigible.sdk.security.TenantMemberHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Hands the members of a tenant to the client-Java {@link TenantMemberHandler}s (#9180) - what an
 * intent entity's {@code members:} generates, so that a member of the tenant has their record
 * without anybody typing it.
 *
 * <p>
 * A sign-in and a users snapshot arrive as a {@link TenantMemberEvent}, which the module keeping
 * the tenant's users publishes only where it is switched on: elsewhere nothing reaches a handler,
 * and an instance with plain logins behaves as before. They are handed over on a single worker
 * thread, off the request and after the fact, so a handler never slows down or breaks a sign-in,
 * runs as the system user rather than as whoever made the request, and sees the signals of one
 * member in the order they were published (a snapshot reporting a member present, then one
 * reporting them removed). A failure is logged - by the handler, the signal and the exception's
 * class, never with the person's data, which an exception message may carry - and changes nothing
 * else.
 *
 * <p>
 * An erasure is different: as a {@link TenantUserForgetParticipant} this runs inside it, on its
 * thread, and lets a handler's failure fail it, so the provisioning system repeats it rather than
 * the person's data staying behind.
 *
 * <p>
 * Each handler runs in the member's tenant (through {@link TenantContext}), with the tenant's
 * configuration and the handler's class loader on the thread, exactly as a client-Java listener
 * does.
 */
@Component
@Order(550)
public class TenantMemberClassConsumer implements JavaClassConsumer, TenantUserForgetParticipant, DisposableBean {

    private static final Logger LOGGER = LoggerFactory.getLogger(TenantMemberClassConsumer.class);

    /** The user a handler's writes are attributed to. */
    static final String SYSTEM_USER = "system";

    /** The registered handlers, by class name. */
    private final Map<String, Registered> handlers = new ConcurrentHashMap<>();

    /** The container the handler beans are fetched from. */
    private final ComponentContainer componentContainer;

    /** Runs a handler in the member's tenant. */
    private final TenantContext tenantContext;

    /** The tenant's configuration a handler reads. */
    private final TenantConfigurationService tenantConfigurationService;

    /** The one worker the sign-ins and the snapshots are handed over on, in their order. */
    private final ExecutorService worker;

    /**
     * Instantiates the consumer.
     *
     * @param componentContainer the client bean container
     * @param tenantContext the tenant context
     * @param tenantConfigurationService the tenants' configuration
     */
    @Autowired
    public TenantMemberClassConsumer(ComponentContainer componentContainer, TenantContext tenantContext,
            TenantConfigurationService tenantConfigurationService) {
        this(componentContainer, tenantContext, tenantConfigurationService, Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "dirigible-tenant-members");
            thread.setDaemon(true);
            return thread;
        }));
    }

    /**
     * Instantiates the consumer on a given worker - the tests hand it a direct one.
     *
     * @param componentContainer the client bean container
     * @param tenantContext the tenant context
     * @param tenantConfigurationService the tenants' configuration
     * @param worker the worker the sign-ins and the snapshots are handed over on
     */
    TenantMemberClassConsumer(ComponentContainer componentContainer, TenantContext tenantContext,
            TenantConfigurationService tenantConfigurationService, ExecutorService worker) {
        this.componentContainer = componentContainer;
        this.tenantContext = tenantContext;
        this.tenantConfigurationService = tenantConfigurationService;
        this.worker = worker;
    }

    @Override
    public boolean accepts(Class<?> clazz) {
        return TenantMemberHandler.class.isAssignableFrom(clazz) && !clazz.isInterface();
    }

    @Override
    public void onClassLoaded(LoadedClass info) {
        Object instance = componentContainer.instanceOf(info.type())
                                            .orElse(null);
        if (!(instance instanceof TenantMemberHandler handler)) {
            LOGGER.error("Tenant member handler [{}] was not instantiated as a bean - a TenantMemberHandler must be a @Component; skipped",
                    info.fqn());
            return;
        }
        handlers.put(info.fqn(), new Registered(info.fqn(), handler, info.loader()));
        LOGGER.info("Registered tenant member handler [{}]", info.fqn());
    }

    @Override
    public void onClassUnloaded(LoadedClass info) {
        if (handlers.remove(info.fqn()) != null) {
            LOGGER.info("Unregistered tenant member handler [{}]", info.fqn());
        }
    }

    /**
     * A sign-in or a snapshot: handed to every handler on the worker, after the fact.
     *
     * @param event the event
     */
    @EventListener
    public void onTenantMember(TenantMemberEvent event) {
        if (handlers.isEmpty()) {
            return;
        }
        TenantMember member = new TenantMember(signalOf(event.kind()), event.email(), event.name());
        try {
            worker.execute(() -> handOver(event.tenantId(), member));
        } catch (RejectedExecutionException shuttingDown) {
            LOGGER.warn("Tenant [{}]: a [{}] reached no tenant member handler - the instance is shutting down",
                    LogSanitizer.sanitize(event.tenantId()), member.signal());
        }
    }

    /**
     * Hands one signal to every handler, on the calling thread; a handler's failure is logged without
     * the member's data and does not stop the others.
     *
     * @param tenantId the member's tenant
     * @param member the member and the signal
     */
    void handOver(String tenantId, TenantMember member) {
        for (Registered registered : List.copyOf(handlers.values())) {
            try {
                run(tenantId, registered, member);
            } catch (Exception e) {
                LOGGER.warn("Tenant member handler [{}] failed on a [{}] in tenant [{}] with [{}]", registered.fqn(), member.signal(),
                        LogSanitizer.sanitize(tenantId), e.getClass()
                                                          .getName());
            }
        }
    }

    /**
     * The erasure: every handler blanks what it keeps about the person, on the erasure's thread. A
     * handler's failure fails the erasure, which the provisioning system then repeats.
     *
     * @param tenantId the tenant
     * @param email the person's e-mail address, lower-cased
     */
    @Override
    public void forget(String tenantId, String email) {
        TenantMember member = new TenantMember(TenantMember.Signal.FORGET, email, null);
        for (Registered registered : List.copyOf(handlers.values())) {
            try {
                run(tenantId, registered, member);
            } catch (Exception e) {
                LOGGER.error("Tenant member handler [{}] failed to forget a person in tenant [{}] with [{}]", registered.fqn(),
                        LogSanitizer.sanitize(tenantId), e.getClass()
                                                          .getName());
                // Not the cause: its message may name the person, and the answer to the erasure would carry it.
                throw new IllegalStateException("Tenant member handler [" + registered.fqn() + "] failed to forget a person");
            }
        }
    }

    /**
     * Runs one handler in the tenant, as the system user, with the tenant's configuration and the
     * handler's class loader.
     */
    private void run(String tenantId, Registered registered, TenantMember member) throws Exception {
        tenantContext.execute(tenantId, () -> {
            Thread thread = Thread.currentThread();
            ClassLoader previous = thread.getContextClassLoader();
            thread.setContextClassLoader(registered.loader());
            Configuration.setThreadConfiguration(tenantConfigurationService.resolveInjectableForCurrentTenant());
            try (OriginatingUser.Binding binding = OriginatingUser.bind(SYSTEM_USER)) {
                registered.handler()
                          .onMember(member);
            } finally {
                Configuration.removeThreadConfiguration();
                thread.setContextClassLoader(previous);
            }
            return null;
        });
    }

    private static TenantMember.Signal signalOf(TenantMemberEvent.Kind kind) {
        return switch (kind) {
            case SIGN_IN -> TenantMember.Signal.SIGN_IN;
            case SNAPSHOT -> TenantMember.Signal.SNAPSHOT;
            case REMOVED -> TenantMember.Signal.REMOVED;
        };
    }

    @Override
    public void destroy() {
        worker.shutdown();
    }

    /** A registered handler. */
    private record Registered(String fqn, TenantMemberHandler handler, ClassLoader loader) {
    }
}
