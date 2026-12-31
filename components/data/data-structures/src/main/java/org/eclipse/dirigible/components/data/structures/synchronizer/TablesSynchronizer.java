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
import org.eclipse.dirigible.components.data.structures.domain.*;
import org.eclipse.dirigible.components.data.structures.service.TableService;
import org.eclipse.dirigible.components.data.structures.service.ViewService;
import org.eclipse.dirigible.components.data.structures.synchronizer.table.*;
import org.eclipse.dirigible.database.sql.SqlFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.text.ParseException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The Class TablesSynchronizer.
 */
@Component
@Order(SynchronizersOrder.TABLE)
public class TablesSynchronizer extends MultitenantBaseSynchronizer<Table, Long> {

    /** The Constant logger. */
    private static final Logger logger = LoggerFactory.getLogger(TablesSynchronizer.class);

    /** The Constant FILE_EXTENSION_TABLE. */
    private static final String FILE_EXTENSION_TABLE = ".table";

    /** The table service. */
    private final TableService tableService;

    /** The datasources manager. */
    private final DataSourcesManager datasourcesManager;

    /** The tenant context. */
    private final TenantContext tenantContext;

    /** The views, which a change of a column type they read drops and creates again (#9875). */
    private final ViewService viewService;

    /** What each tenant's database refuses of the failed tables. */
    private final TenantRefusals refusals;

    /** The tables whose files this instance parsed. */
    private final InstanceArtefacts instanceArtefacts = new InstanceArtefacts();

    /** The refusals of the drops of the cleanup that is running, or that ran last, by artefact key. */
    private final Map<String, Exception> refusedDrops = new ConcurrentHashMap<>();

    /** The keys of the removed files' tables that stay, because they hold rows in some tenant. */
    private final Set<String> holdingRows = ConcurrentHashMap.newKeySet();

    /** The synchronization callback. */
    private SynchronizerCallback callback;

    /**
     * Instantiates a new table synchronizer.
     *
     * @param tableService the table service
     * @param datasourcesManager the datasources manager
     * @param tenantContext the tenant context
     * @param viewService the view service
     */
    @Autowired
    public TablesSynchronizer(TableService tableService, DataSourcesManager datasourcesManager, TenantContext tenantContext,
            ViewService viewService) {
        this.tableService = tableService;
        this.datasourcesManager = datasourcesManager;
        this.tenantContext = tenantContext;
        this.viewService = viewService;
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
        return Table.ARTEFACT_TYPE.equals(type);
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
    protected List<Table> parseImpl(String location, byte[] content) throws ParseException {
        Table table = read(location, content);
        refusals.forget(table.getKey());
        instanceArtefacts.parsed(table);
        try {
            return List.of(StoredStructures.store(location, () -> replaceStored(read(location, content))));
        } catch (Exception e) {
            if (logger.isErrorEnabled()) {
                logger.error(e.getMessage(), e);
            }
            if (logger.isErrorEnabled()) {
                logger.error("table: {}", table);
            }
            if (logger.isErrorEnabled()) {
                logger.error("content: {}", new String(content));
            }
            throw new ParseException(e.getMessage(), 0);
        }
    }

    /**
     * Stores the declared table in the place of the stored one, if there is one.
     */
    private Table replaceStored(Table table) {
        Table maybe = getService().findByKey(table.getKey());
        if (maybe != null) {
            table.setId(maybe.getId());
            table.setCreatedAt(maybe.getCreatedAt());
            reassignIds(table, maybe);
        }
        Table result = getService().save(table);
        removeFormerNames(result);
        return result;
    }

    /**
     * The table as its file declares it, before it is compared with what is stored.
     */
    private static Table read(String location, byte[] content) {
        Table table = JsonHelper.fromJson(new String(content, StandardCharsets.UTF_8), Table.class);
        Configuration.configureObject(table);
        table.setLocation(location);
        if (table.getKind() == null) {
            table.setKind(table.getType());
        }
        table.setType(Table.ARTEFACT_TYPE);
        table.updateKey();
        assignParent(table);
        return table;
    }

    /**
     * Assign parent.
     *
     * @param table the table
     */
    static void assignParent(Table table) {
        table.getColumns()
             .forEach(c -> c.setTable(table));
        if (table.getIndexes() != null) {
            table.getIndexes()
                 .forEach(i -> i.setTable(table));
        }
        if (table.getConstraints() != null) {
            table.getConstraints()
                 .setTable(table);
            if (table.getConstraints()
                     .getPrimaryKey() != null) {
                table.getConstraints()
                     .getPrimaryKey()
                     .setConstraints(table.getConstraints());
            }
            if (table.getConstraints()
                     .getForeignKeys() != null) {
                table.getConstraints()
                     .getForeignKeys()
                     .forEach(fk -> fk.setConstraints(table.getConstraints()));
            }
            if (table.getConstraints()
                     .getUniqueIndexes() != null) {
                table.getConstraints()
                     .getUniqueIndexes()
                     .forEach(u -> u.setConstraints(table.getConstraints()));
            }
            if (table.getConstraints()
                     .getChecks() != null) {
                table.getConstraints()
                     .getChecks()
                     .forEach(c -> c.setConstraints(table.getConstraints()));
            }
        }
    }

    /**
     * Gets the service.
     *
     * @return the service
     */
    @Override
    public ArtefactService<Table, Long> getService() {
        return tableService;
    }

    /**
     * Reassign ids.
     *
     * @param table the table
     * @param maybe the maybe
     */
    static void reassignIds(Table table, Table maybe) {
        table.getColumns()
             .forEach(c -> {
                 TableColumn m = maybe.getColumn(c.getName());
                 if (m != null) {
                     c.setId(m.getId());
                 }
             });
        if (table.getIndexes() != null) {
            table.getIndexes()
                 .forEach(i -> {
                     TableIndex m = maybe.getIndex(i.getName());
                     if (m != null) {
                         i.setId(m.getId());
                     }
                 });
        }
        if (table.getConstraints() != null && maybe.getConstraints() != null) {
            table.getConstraints()
                 .setId(maybe.getConstraints()
                             .getId());
            if (table.getConstraints()
                     .getPrimaryKey() != null
                    && maybe.getConstraints()
                            .getPrimaryKey() != null) {
                table.getConstraints()
                     .getPrimaryKey()
                     .setId(maybe.getConstraints()
                                 .getPrimaryKey()
                                 .getId());
            }
            if (table.getConstraints()
                     .getForeignKeys() != null
                    && maybe.getConstraints()
                            .getForeignKeys() != null) {
                table.getConstraints()
                     .getForeignKeys()
                     .forEach(fk -> {
                         TableConstraintForeignKey m = maybe.getConstraints()
                                                            .getForeignKey(fk.getName());
                         if (m != null) {
                             fk.setId(m.getId());
                         }
                     });
            }
            if (table.getConstraints()
                     .getUniqueIndexes() != null
                    && maybe.getConstraints()
                            .getUniqueIndexes() != null) {
                table.getConstraints()
                     .getUniqueIndexes()
                     .forEach(ui -> {
                         TableConstraintUnique m = maybe.getConstraints()
                                                        .getUniqueIndex(ui.getName());
                         if (m != null) {
                             ui.setId(m.getId());
                         }
                     });
            }
            if (table.getConstraints()
                     .getChecks() != null
                    && maybe.getConstraints()
                            .getChecks() != null) {
                table.getConstraints()
                     .getChecks()
                     .forEach(ck -> {
                         TableConstraintCheck m = maybe.getConstraints()
                                                       .getCheck(ck.getName());
                         if (m != null) {
                             ck.setId(m.getId());
                         }
                     });
            }
        }
    }

    /**
     * Stores the table again as its file declares it where the rows hold other columns, indexes or
     * constraints, in the state it was in, and removes the row of a name the file had before. No
     * statement reaches the described table.
     *
     * @param location the location
     * @param content the file, which the stored table was parsed from
     */
    @Override
    public void followFile(String location, byte[] content) throws ParseException {
        instanceArtefacts.parsed(StoredStructures.readAgain(() -> read(location, content)));
        StoredStructures.store(location, () -> bringInLine(read(location, content)));
    }

    private Table bringInLine(Table declared) {
        Table stored = getService().findByKey(declared.getKey());
        if (stored == null) {
            return null;
        }
        if (!StoredStructures.match(stored, declared)) {
            logger.info("The stored table of [{}] differs from its file and is brought in line with it", declared.getLocation());
            declared.setId(stored.getId());
            reassignIds(declared, stored);
            StoredStructures.carryState(stored, declared);
            refusals.forget(declared.getKey());
            getService().save(declared);
        }
        removeFormerNames(declared);
        return declared;
    }

    /**
     * A file declares one table: when its name changes, the row of the former name leaves, or that
     * table would be created again for a new tenant (#9860). The table in the database stays, with its
     * data.
     */
    private void removeFormerNames(Table declared) {
        for (Table former : getService().findByLocation(declared.getLocation())) {
            if (!former.getKey()
                       .equals(declared.getKey())) {
                logger.warn("[{}] declares table [{}] instead of [{}], which stays in the database", declared.getLocation(),
                        declared.getName(), former.getName());
                getService().delete(former);
            }
        }
    }

    /**
     * Retrieve.
     *
     * @param location the location
     * @return the list
     */
    @Override
    public List<Table> retrieve(String location) {
        return getService().findByLocation(location);
    }

    /**
     * Sets the status.
     *
     * @param artefact the artefact
     * @param lifecycle the lifecycle
     * @param error the error
     */
    @Override
    public void setStatus(Table artefact, ArtefactLifecycle lifecycle, String error) {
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
    protected boolean completeImpl(TopologyWrapper<Table> wrapper, ArtefactPhase flow) {
        Table table = wrapper.getArtefact();

        try (Connection connection = datasourcesManager.getDefaultDataSource()
                                                       .getConnection()) {
            switch (flow) {
                case CREATE:
                    // A FAILED table is attempted again, as a FAILED view is: registered CREATED with an
                    // error, nothing ever attempted it (#9858).
                    if (ArtefactLifecycle.NEW.equals(table.getLifecycle()) || ArtefactLifecycle.FAILED.equals(table.getLifecycle())) {
                        if (attempt(connection, table)) {
                            callback.registerState(this, wrapper, ArtefactLifecycle.CREATED);
                        }
                    }
                    break;
                case UPDATE:
                    if (ArtefactLifecycle.CREATED.equals(table.getLifecycle())) {
                        createForeignKeys(connection, table);
                    }
                    if (ArtefactLifecycle.MODIFIED.equals(table.getLifecycle())) {
                        place(connection, table);
                        callback.registerState(this, wrapper, ArtefactLifecycle.UPDATED);
                    }
                    if (ArtefactLifecycle.FAILED.equals(table.getLifecycle())) {
                        // it failed in some tenant, the others go on
                        if (isPlaced(table)) {
                            createForeignKeys(connection, table);
                        }
                        return false;
                    }
                    break;
                case DELETE:
                    if (ArtefactLifecycle.CREATED.equals(table.getLifecycle()) || ArtefactLifecycle.UPDATED.equals(table.getLifecycle())
                            || ArtefactLifecycle.FAILED.equals(table.getLifecycle())) {
                        if (SqlFactory.getNative(connection)
                                      .existsTable(connection, table.getName())) {
                            if (SqlFactory.deriveDialect(connection)
                                          .count(connection, table.getName()) == 0) {
                                executeTableDrop(connection, table);
                                callback.registerState(this, wrapper, ArtefactLifecycle.DELETED);
                            } else {
                                String message = String.format(
                                        "Table [%s] cannot be deleted during the update process, because it is not empty", table.getName());
                                if (logger.isWarnEnabled()) {
                                    logger.warn(message);
                                }
                                callback.registerState(this, wrapper, ArtefactLifecycle.DELETED, message);
                            }
                        }
                    }
                    break;
                // case POST_DELETE:
                // if (table.getLifecycle().equals(ArtefactLifecycle.DELETED)) {
                // if (SqlFactory.getNative(connection).exists(connection, table.getName())) {
                // executeTableForeignKeysDrop(connection, table);
                // callback.registerState(this, wrapper, ArtefactLifecycle.UPDATED);
                // }
                // }
                case START:
                    // the only phase of an idle instance's retry
                    if (ArtefactLifecycle.FAILED.equals(table.getLifecycle())) {
                        if (attempt(connection, table)) {
                            createForeignKeys(connection, table);
                            callback.registerState(this, wrapper, ArtefactLifecycle.CREATED);
                        }
                        break;
                    }
                    // a declared unique key or check the alter could not add is attempted again (#8317, #8794)
                    if (ArtefactLifecycle.CREATED.equals(table.getLifecycle()) || ArtefactLifecycle.UPDATED.equals(table.getLifecycle())) {
                        TableAlterProcessor.retryConstraints(connection, table);
                    }
                    break;
                case STOP:
            }

            return true;
        } catch (SQLException | RuntimeException e) {
            registerRefusal(wrapper, flow, e);
            return false;
        }
    }

    /**
     * Registers the refusal. An idle instance's retry that is refused for the reason it was refused for
     * before changes nothing, so the row is left as it is.
     */
    private void registerRefusal(TopologyWrapper<Table> wrapper, ArtefactPhase flow, Exception refusal) {
        Table table = wrapper.getArtefact();
        callback.addError(refusal.getMessage());
        boolean repeated = refusals.isRepeated(table.getKey(), refusal.getMessage());
        if (repeated && ArtefactPhase.START == flow && ArtefactLifecycle.FAILED == table.getLifecycle()) {
            logger.debug("Table [{}] of [{}] is refused again", table.getName(), table.getLocation(), refusal);
            table.setError(refusal.getMessage());
        } else {
            callback.registerState(this, wrapper, ArtefactLifecycle.FAILED, refusal);
        }
    }

    /**
     * Completes the phase in every tenant. A failed table none of whose tenants has anything left to
     * attempt is created: no tenant registered that, as each registers only what it attempted.
     */
    @Override
    public boolean complete(TopologyWrapper<Table> wrapper, ArtefactPhase flow) {
        boolean completed = super.complete(wrapper, flow);
        if (completed && (ArtefactPhase.CREATE == flow || ArtefactPhase.START == flow) && ArtefactLifecycle.FAILED == wrapper.getArtefact()
                                                                                                                             .getLifecycle()) {
            callback.registerState(this, wrapper, ArtefactLifecycle.CREATED);
        }
        return completed;
    }

    /**
     * Creates or alters the table, unless it failed in other tenants only.
     *
     * @return true, if it was attempted
     */
    private boolean attempt(Connection connection, Table table) throws SQLException {
        if (ArtefactLifecycle.FAILED.equals(table.getLifecycle()) && isPlaced(table)) {
            return false;
        }
        place(connection, table);
        return true;
    }

    private void place(Connection connection, Table table) throws SQLException {
        try {
            executeTableUpdate(connection, table);
            refusals.record(table.getKey(), Set.of());
        } catch (SQLException | RuntimeException e) {
            refusals.record(table.getKey(), Set.of(table.getName()));
            throw e;
        }
    }

    /** Whether the current tenant's database accepted the table in the last attempt. */
    private boolean isPlaced(Table table) {
        return refusals.of(table.getKey())
                       .filter(Set::isEmpty)
                       .isPresent();
    }

    /**
     * A foreign key may refer to a table that is still to be created, so a refused one fails nothing.
     */
    private void createForeignKeys(Connection connection, Table table) throws SQLException {
        if (SqlFactory.getNative(connection)
                      .existsTable(connection, table.getName())) {
            try {
                executeTableForeignKeysCreate(connection, table);
            } catch (SQLException e) {
                logger.warn("The foreign keys of table [{}] cannot be created", table.getName(), e);
            }
        }
    }

    /**
     * Execute table create.
     *
     * @param connection the connection
     * @param tableModel the table model
     * @throws SQLException the SQL exception
     */
    public void executeTableCreate(Connection connection, Table tableModel) throws SQLException {
        TableCreateProcessor.execute(connection, tableModel, true);
    }

    /**
     * Execute table alter.
     *
     * @param connection the connection
     * @param tableModel the table model
     * @throws SQLException the SQL exception
     */
    public void executeTableAlter(Connection connection, Table tableModel) throws SQLException {
        TableAlterProcessor.execute(connection, tableModel, name -> viewService.isDeclared(name, null));
    }

    /**
     * Execute table foreign keys create.
     *
     * @param connection the connection
     * @param tableModel the table model
     * @throws SQLException the SQL exception
     */
    public void executeTableForeignKeysCreate(Connection connection, Table tableModel) throws SQLException {
        TableForeignKeysCreateProcessor.execute(connection, tableModel);
    }

    /**
     * Execute table update.
     *
     * @param connection the connection
     * @param tableModel the table model
     * @throws SQLException the SQL exception
     */
    public void executeTableUpdate(Connection connection, Table tableModel) throws SQLException {
        if (logger.isInfoEnabled()) {
            logger.info("Processing Update Table: " + tableModel.getName());
        }
        if (SqlFactory.getNative(connection)
                      .existsTable(connection, tableModel.getName())) {
            // if (SqlFactory.getNative(connection).count(connection, tableModel.getName()) == 0) {
            // executeTableDrop(connection, tableModel);
            // executeTableCreate(connection, tableModel);
            // } else {
            executeTableAlter(connection, tableModel);
            // }
        } else {
            executeTableCreate(connection, tableModel);
        }
    }

    /**
     * Execute table drop.
     *
     * @param connection the connection
     * @param tableModel the table model
     * @throws SQLException the SQL exception
     */
    public void executeTableDrop(Connection connection, Table tableModel) throws SQLException {
        TableDropProcessor.execute(connection, tableModel);
    }

    /**
     * Drops the table of a removed file in every tenant where it is empty, and then forgets it. Where
     * it holds rows it is never dropped, and the artefact stays registered. While some database refuses
     * the drop, the artefact stays registered too, {@code FAILED} with the reason, and
     * {@link #isCleanupRefused(Table)} asks for another attempt (#9858). A table another file declares
     * under the same name - the file was renamed or moved - is that file's now and stays. A table
     * declared by a {@code .schema} is never dropped with its file, and leaves with the schema's
     * artefact. During a rolling deployment the table of a file only the newer instance has is left to
     * that instance.
     *
     * @param table the table
     */
    @Override
    public void cleanup(Table table) {
        refusedDrops.remove(table.getKey());
        holdingRows.remove(table.getKey());
        if (table.getSchemaReference() != null) {
            return;
        }
        if (instanceArtefacts.isAnothers(table)) {
            logger.info("Table [{}] of [{}] was created by another instance after this one started, hence it is left to it",
                    table.getName(), table.getLocation());
            return;
        }
        if (tableService.isDeclaredElsewhere(table)) {
            logger.info("Table [{}] of [{}] belongs to another file, hence it stays in the database", table.getName(), table.getLocation());
        } else {
            super.cleanup(table);
        }
        Exception refusal = refusedDrops.get(table.getKey());
        if (refusal != null) {
            registerRefusal(table, refusal);
        } else if (!holdingRows.contains(table.getKey())) {
            getService().delete(table);
            refusals.forget(table.getKey());
        } else if (ArtefactLifecycle.FAILED.equals(table.getLifecycle())) {
            // rows arrived after a refused drop: nothing is left to attempt
            callback.registerState(this, table, ArtefactLifecycle.CREATED);
        }
    }

    /**
     * Records the refused drop. The row is shared by the instances of a deployment, and another one may
     * have dropped the table and deleted it meanwhile: that must not end the pass.
     */
    private void registerRefusal(Table table, Exception refusal) {
        try {
            callback.registerState(this, table, ArtefactLifecycle.FAILED, refusal);
        } catch (RuntimeException e) {
            logger.warn("The refused drop of table [{}] of [{}] cannot be recorded", table.getName(), table.getLocation(), e);
        }
    }

    /**
     * Drops the table in the current tenant's schema when it is empty there.
     *
     * @param table the table
     */
    @Override
    protected void cleanupImpl(Table table) {
        try (Connection connection = datasourcesManager.getDefaultDataSource()
                                                       .getConnection()) {
            if (!TableDropProcessor.execute(connection, table)) {
                holdingRows.add(table.getKey());
            }
        } catch (SQLException | RuntimeException e) {
            String tenantId = tenantContext.getCurrentTenant()
                                           .getId();
            if (refusals.isRepeated(table.getKey(), e.getMessage())) {
                logger.debug("Table [{}] of [{}] still cannot be dropped for tenant [{}]", table.getName(), table.getLocation(), tenantId,
                        e);
            } else {
                callback.addError(e.getMessage());
                logger.warn("Table [{}] of [{}] cannot be dropped for tenant [{}]", table.getName(), table.getLocation(), tenantId, e);
            }
            refusedDrops.put(table.getKey(), new SQLException("Tenant [" + tenantId + "]: " + e.getMessage(), e));
        }
    }

    @Override
    public boolean isCleanupRefused(Table table) {
        return refusedDrops.containsKey(table.getKey());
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
     * Execute table foreign keys drop.
     *
     * @param connection the connection
     * @param tableModel the table model
     * @throws SQLException the SQL exception
     */
    public void executeTableForeignKeysDrop(Connection connection, Table tableModel) throws SQLException {
        TableForeignKeysDropProcessor.execute(connection, tableModel);
    }

    /**
     * Gets the file extension.
     *
     * @return the file extension
     */
    @Override
    public String getFileExtension() {
        return FILE_EXTENSION_TABLE;
    }

    /**
     * Gets the artefact type.
     *
     * @return the artefact type
     */
    @Override
    public String getArtefactType() {
        return Table.ARTEFACT_TYPE;
    }

}
