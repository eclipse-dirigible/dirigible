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

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.components.base.artefact.ArtefactLifecycle;
import org.eclipse.dirigible.components.base.artefact.ArtefactPhase;
import org.eclipse.dirigible.components.base.artefact.ArtefactService;
import org.eclipse.dirigible.components.base.artefact.topology.TopologyWrapper;
import org.eclipse.dirigible.components.base.helpers.JsonHelper;
import org.eclipse.dirigible.components.base.synchronizer.MultitenantBaseSynchronizer;
import org.eclipse.dirigible.components.base.synchronizer.SynchronizerCallback;
import org.eclipse.dirigible.components.base.synchronizer.SynchronizersOrder;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.data.structures.domain.View;
import org.eclipse.dirigible.components.data.structures.service.ViewService;
import org.eclipse.dirigible.components.data.structures.synchronizer.view.ViewCreateProcessor;
import org.eclipse.dirigible.components.data.structures.synchronizer.view.ViewDropProcessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.text.ParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import javax.sql.DataSource;

/**
 * Keeps the views of the {@code .view} files in every tenant's schema.
 * <p>
 * A view holds no data, so it is dropped with its file, or once the file no longer declares it
 * (#9857), and created again when the file returns (#9845) - also where the file was only absent
 * for one pass. What the database refuses, a drop or a create, is recorded {@code FAILED} with its
 * reason and attempted again (#9840); a view is never dropped with a cascade. The views declared
 * inside a {@code .schema} file are created by the {@link SchemasSynchronizer}, which retires those
 * that leave; they are dropped here.
 */
@Component
@Order(SynchronizersOrder.VIEW)
public class ViewsSynchronizer extends MultitenantBaseSynchronizer<View, Long> {

    /** The Constant logger. */
    private static final Logger logger = LoggerFactory.getLogger(ViewsSynchronizer.class);

    /** The Constant FILE_EXTENSION_VIEW. */
    private static final String FILE_EXTENSION_VIEW = ".view";

    /** The name that stands for the default data source, whatever it is configured to be. */
    private static final String DEFAULT_DATA_SOURCE = "DefaultDB";

    /** The view service. */
    private final ViewService viewService;

    /** The datasources manager. */
    private final DataSourcesManager datasourcesManager;

    /** The tenant context. */
    private final TenantContext tenantContext;

    /** The views whose files this instance parsed. */
    private final InstanceArtefacts instanceArtefacts = new InstanceArtefacts();

    /** The refusals of the drops of the cleanup that is running, or that ran last, by artefact key. */
    private final Map<String, Exception> refusedDrops = new ConcurrentHashMap<>();

    /** Why each tenant's database refused to drop a view the last time. */
    private final TenantRefusals refusals;

    /** The synchronization callback. */
    private SynchronizerCallback callback;

    /**
     * Instantiates a new view synchronizer.
     *
     * @param viewService the view service
     * @param datasourcesManager the datasources manager
     * @param tenantContext the tenant context
     */
    @Autowired
    public ViewsSynchronizer(ViewService viewService, DataSourcesManager datasourcesManager, TenantContext tenantContext) {
        this.viewService = viewService;
        this.datasourcesManager = datasourcesManager;
        this.tenantContext = tenantContext;
        this.refusals = new TenantRefusals(tenantContext);
    }

    /**
     * Checks if is accepted.
     *
     * @param type the type
     * @return true, if is accepted
     */
    @Override
    public boolean isAccepted(String type) {
        return View.ARTEFACT_TYPE.equals(type);
    }

    /**
     * Load.
     *
     * @param location the location
     * @param content the content
     * @return the list
     * @throws ParseException the parse exception
     */
    @Override
    protected List<View> parseImpl(String location, byte[] content) throws ParseException {
        View view = read(location, content);
        instanceArtefacts.parsed(view);
        refusals.forget(view.getKey());
        try {
            view = StoredStructures.store(location, () -> replaceStored(read(location, content)));
        } catch (Exception e) {
            if (logger.isErrorEnabled()) {
                logger.error(e.getMessage(), e);
            }
            if (logger.isErrorEnabled()) {
                logger.error("view: {}", view);
            }
            if (logger.isErrorEnabled()) {
                logger.error("content: {}", new String(content));
            }
            throw new ParseException(e.getMessage(), 0);
        }
        return List.of(view);
    }

    /**
     * Stores the declared view in the place of the stored one, if there is one.
     */
    private View replaceStored(View view) {
        View maybe = getService().findByKey(view.getKey());
        if (maybe != null) {
            view.setId(maybe.getId());
            view.setCreatedAt(maybe.getCreatedAt());
        }
        View result = getService().save(view);
        retireFormerNames(result);
        return result;
    }

    /**
     * The view as its file declares it, before it is compared with what is stored.
     */
    private static View read(String location, byte[] content) {
        View view = JsonHelper.fromJson(new String(content, StandardCharsets.UTF_8), View.class);
        Configuration.configureObject(view);
        view.setLocation(location);
        if (view.getKind() == null) {
            view.setKind(view.getType());
        }
        view.setType(View.ARTEFACT_TYPE);
        view.updateKey();
        return view;
    }

    /**
     * Gets the service.
     *
     * @return the service
     */
    @Override
    public ArtefactService<View, Long> getService() {
        return viewService;
    }

    /**
     * Retires the stored views of the names the file had before.
     *
     * @param location the location
     * @param content the file, which the stored view was parsed from
     */
    @Override
    public void followFile(String location, byte[] content) throws ParseException {
        View declared = StoredStructures.readAgain(() -> read(location, content));
        instanceArtefacts.parsed(declared);
        StoredStructures.store(location, () -> {
            retireFormerNames(declared);
            return declared;
        });
    }

    /**
     * A file declares one view: when its name changes, the view of the former name is dropped in every
     * tenant's schema (#9857). One another instance of a rolling deployment declares stays.
     */
    private void retireFormerNames(View declared) {
        for (View former : retrieve(declared.getLocation())) {
            if (!former.getKey()
                       .equals(declared.getKey())
                    && !instanceArtefacts.isAnothers(former)) {
                logger.info("[{}] declares view [{}] instead of [{}], which will be dropped", declared.getLocation(), declared.getName(),
                        former.getName());
                former.retire(DEFAULT_DATA_SOURCE);
                getService().save(former);
            }
        }
    }

    /**
     * Whether the file of the view no longer declares it.
     *
     * @param view the view
     * @return true, if the view is only registered until it is dropped in every tenant's schema
     */
    @Override
    public boolean isRetired(View view) {
        return view.getRetiredFrom() != null;
    }

    /**
     * Retrieve the view the file declares.
     *
     * @param location the location
     * @return the list
     */
    @Override
    public List<View> retrieve(String location) {
        return getService().findByLocation(location)
                           .stream()
                           .filter(view -> !isRetired(view))
                           .collect(Collectors.toCollection(ArrayList::new));
    }

    /**
     * Sets the status.
     *
     * @param artefact the artefact
     * @param lifecycle the lifecycle
     * @param error the error
     */
    @Override
    public void setStatus(View artefact, ArtefactLifecycle lifecycle, String error) {
        artefact.setLifecycle(lifecycle);
        artefact.setError(error);
        getService().save(artefact);
    }

    /**
     * Complete impl.
     *
     * @param wrapper the wrapper
     * @param flow the flow
     * @return true, if successful
     */
    @Override
    protected boolean completeImpl(TopologyWrapper<View> wrapper, ArtefactPhase flow) {
        View view = wrapper.getArtefact();
        ArtefactLifecycle lifecycle = view.getLifecycle();
        // A FAILED view is attempted in every phase: what refused it may heal later in the same pass -
        // the tables it selects from belong to a module published later (#6942), the view that reads it
        // is replaced after it - or on an idle instance, whose retry requests START alone (#7248).
        boolean failed = ArtefactLifecycle.FAILED.equals(lifecycle);
        try {
            switch (flow) {
                case CREATE:
                    if (failed || ArtefactLifecycle.NEW.equals(lifecycle)) {
                        place(view);
                        callback.registerState(this, wrapper, ArtefactLifecycle.CREATED);
                    }
                    break;
                case UPDATE:
                    if (failed || ArtefactLifecycle.MODIFIED.equals(lifecycle)) {
                        place(view);
                        callback.registerState(this, wrapper, ArtefactLifecycle.UPDATED);
                    }
                    break;
                case START:
                    if (failed) {
                        place(view);
                        callback.registerState(this, wrapper, ArtefactLifecycle.CREATED);
                    }
                    break;
                case DELETE:
                    if (failed || ArtefactLifecycle.CREATED.equals(lifecycle) || ArtefactLifecycle.UPDATED.equals(lifecycle)) {
                        drop(view);
                        callback.registerState(this, wrapper, ArtefactLifecycle.DELETED);
                    }
                    break;
                default:
            }
            return true;
        } catch (SQLException | RuntimeException e) {
            callback.addError(e.getMessage());
            callback.registerState(this, wrapper, ArtefactLifecycle.FAILED, e);
            return false;
        }
    }

    private void place(View view) throws SQLException {
        try (Connection connection = datasourcesManager.getDefaultDataSource()
                                                       .getConnection()) {
            ViewCreateProcessor.createOrReplace(connection, view);
        }
    }

    private void drop(View view) throws SQLException {
        String name = view.getRetiredFrom();
        boolean inDefaultDataSource = name == null || name.isBlank() || DEFAULT_DATA_SOURCE.equals(name);
        if (!inDefaultDataSource && !isRegistered(name)) {
            logger.warn("View [{}] of [{}] stays in data source [{}], which is no longer registered", view.getName(), view.getLocation(),
                    name);
            return;
        }
        DataSource dataSource = inDefaultDataSource ? datasourcesManager.getDefaultDataSource() : datasourcesManager.getDataSource(name);
        try (Connection connection = dataSource.getConnection()) {
            ViewDropProcessor.execute(connection, view);
        }
    }

    private boolean isRegistered(String dataSource) {
        try {
            return datasourcesManager.getDataSourceDefinition(dataSource) != null;
        } catch (IllegalArgumentException e) {
            logger.debug("Data source [{}] is not registered", dataSource, e);
            return false;
        }
    }

    /**
     * Drops the view whose file is gone, or no longer declares it, in every tenant's schema and then
     * forgets it. While some database refuses the drop, the artefact stays registered, {@code FAILED}
     * with the reason, and {@link #isCleanupRefused(View)} asks for another attempt. A view another
     * file declares under the same name - the file was renamed or moved - is that file's now and stays,
     * and so does one a {@code .schema} still declares. During a rolling deployment the view of a file
     * only the newer instance has is left to that instance.
     *
     * @param view the view
     */
    @Override
    public void cleanup(View view) {
        refusedDrops.remove(view.getKey());
        if (view.getSchemaReference() != null) {
            logger.info("View [{}] is declared by schema [{}], which stays registered", view.getName(), view.getLocation());
            return;
        }
        if (!isRetired(view) && instanceArtefacts.isAnothers(view)) {
            logger.info("View [{}] of [{}] was created by another instance after this one started, hence it is left to it", view.getName(),
                    view.getLocation());
            return;
        }
        if (viewService.isDeclaredElsewhere(view)) {
            logger.info("View [{}] of [{}] belongs to another file, hence it stays in the database", view.getName(), view.getLocation());
        } else {
            super.cleanup(view);
        }
        Exception refusal = refusedDrops.get(view.getKey());
        if (refusal == null) {
            getService().delete(view);
            refusals.forget(view.getKey());
        } else {
            registerRefusal(view, refusal);
        }
    }

    /**
     * Records the refused drop. The row is shared by the instances of a deployment, and another one may
     * have dropped the view and deleted it meanwhile: that must not end the pass.
     */
    private void registerRefusal(View view, Exception refusal) {
        try {
            callback.registerState(this, view, ArtefactLifecycle.FAILED, refusal);
        } catch (RuntimeException e) {
            logger.warn("The refused drop of view [{}] of [{}] cannot be recorded", view.getName(), view.getLocation(), e);
        }
    }

    /**
     * Drops the view in the current tenant's schema.
     *
     * @param view the view
     */
    @Override
    protected void cleanupImpl(View view) {
        try {
            drop(view);
        } catch (SQLException | RuntimeException e) {
            String tenantId = tenantContext.getCurrentTenant()
                                           .getId();
            if (refusals.isRepeated(view.getKey(), e.getMessage())) {
                logger.debug("View [{}] of [{}] still cannot be dropped for tenant [{}]", view.getName(), view.getLocation(), tenantId, e);
            } else {
                callback.addError(e.getMessage());
                logger.warn("View [{}] of [{}] cannot be dropped for tenant [{}]", view.getName(), view.getLocation(), tenantId, e);
            }
            refusedDrops.put(view.getKey(), new SQLException("Tenant [" + tenantId + "]: " + e.getMessage(), e));
        }
    }

    @Override
    public boolean isCleanupRefused(View view) {
        return refusedDrops.containsKey(view.getKey());
    }

    /**
     * Sets the callback.
     *
     * @param callback the new callback
     */
    @Override
    public void setCallback(SynchronizerCallback callback) {
        this.callback = callback;
    }

    /**
     * Gets the file extension.
     *
     * @return the file extension
     */
    @Override
    public String getFileExtension() {
        return FILE_EXTENSION_VIEW;
    }

    /**
     * Gets the artefact type.
     *
     * @return the artefact type
     */
    @Override
    public String getArtefactType() {
        return View.ARTEFACT_TYPE;
    }

}
