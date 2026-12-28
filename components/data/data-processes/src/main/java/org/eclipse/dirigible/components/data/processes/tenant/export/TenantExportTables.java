/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.processes.tenant.export;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.data.structures.domain.Table;
import org.eclipse.dirigible.components.data.structures.service.TableService;
import org.eclipse.dirigible.components.database.DirigibleDataSource;
import org.eclipse.dirigible.database.persistence.utils.DatabaseMetadataUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;

/**
 * Which tables a tenant export takes, by its {@link TenantExportProfile}.
 *
 * <p>
 * A tenant's schema is not only the application's - the platform keeps tables of its own beside
 * them. For an owner ({@code APPLICATION}) the set is therefore not a schema listing: it is the
 * tables the published applications declare (the deployed {@link Table} artefacts) that exist in
 * the tenant's schema; the tables those depend on through foreign keys are added by the schema
 * export itself.
 *
 * <p>
 * A copy of the tenant ({@code COMPLETE}) takes every table of the schema but
 * {@link #BOUND_TO_THE_TENANT_ID}. A platform table is classified here, in one place: a new one
 * that is on neither list is still exported, because a copy that misses a table is not the tenant,
 * and {@link #unclassified} names it so that a test fails until somebody decides.
 */
@Component
@Conditional(TenantExportEnabledCondition.class)
public class TenantExportTables {

    private static final Logger LOGGER = LoggerFactory.getLogger(TenantExportTables.class);

    /** The prefix of the platform's own tables. */
    private static final String PLATFORM_PREFIX = "DIRIGIBLE_";

    /**
     * The platform's tables in a tenant's schema that are the tenant's data: its settings, its document
     * numbering, who may open which document, the migrations that ran on it, its events not yet
     * delivered, the rows its period registers are locked by (made again on first use if missing).
     */
    static final Set<String> COPIED_WITH_THE_TENANT = Set.of("DIRIGIBLE_CONFIGURATIONS", "DIRIGIBLE_DOCUMENT_NUMBERS",
            "DIRIGIBLE_CMS_ACCESS", "DIRIGIBLE_MIGRATIONS", "DIRIGIBLE_EVENT_OUTBOX", "DIRIGIBLE_REGISTER_LOCKS");

    /**
     * The platform's tables in a tenant's schema whose rows mean nothing under another tenant id, so a
     * copy leaves them behind: a webhook delivery's body is signed and names the tenant, and a share
     * link's stored hash can cover the tenant's id.
     */
    static final Set<String> BOUND_TO_THE_TENANT_ID =
            Set.of("DIRIGIBLE_WEBHOOK_DELIVERIES", "DIRIGIBLE_WEBHOOK_ATTEMPTS", "DIRIGIBLE_SHARE_LINKS", "DIRIGIBLE_SHARE_LINK_OPENS");

    /**
     * The columns of the tables copied with a tenant that hold the tenant's id, by table. An import
     * into another tenant writes its own id there: a copy never names the tenant it came from.
     */
    public static final Map<String, String> NAMES_THE_TENANT = Map.of("DIRIGIBLE_MIGRATIONS", "MIGRATION_TENANT");

    private final DataSourcesManager dataSourcesManager;
    private final TableService tableService;

    TenantExportTables(DataSourcesManager dataSourcesManager, TableService tableService) {
        this.dataSourcesManager = dataSourcesManager;
        this.tableService = tableService;
    }

    /**
     * What the current tenant's export reads from.
     *
     * @param dataSource the tenant's data source
     * @param schema the tenant's schema
     * @param tables the tables the export takes
     * @param leftOut the tables of the schema the export must not take, even as another table's
     *        dependency
     */
    record Source(String dataSource, String schema, Set<String> tables, Set<String> leftOut) {
    }

    /**
     * Resolves the current tenant's data source, its schema and the tables a profile takes of it.
     *
     * @param profile the profile
     * @return what the export reads from
     * @throws SQLException when the schema cannot be read
     */
    Source resolve(TenantExportProfile profile) throws SQLException {
        String dataSourceName = DirigibleConfig.DEFAULT_DATA_SOURCE_NAME.getStringValue();
        DirigibleDataSource dataSource = dataSourcesManager.getDataSource(dataSourceName);
        String schema;
        try (Connection connection = dataSource.getConnection()) {
            schema = connection.getSchema();
        }
        List<String> schemaTables = DatabaseMetadataUtil.getTablesInSchema(dataSource, schema);
        if (profile == TenantExportProfile.COMPLETE) {
            Set<String> unclassified = unclassified(schemaTables);
            if (!unclassified.isEmpty()) {
                LOGGER.warn("The platform tables {} of schema [{}] are on neither list of {} - they are exported", unclassified, schema,
                        TenantExportTables.class.getSimpleName());
            }
            return new Source(dataSourceName, schema, selectComplete(schemaTables), boundToTheTenantId(schemaTables));
        }
        List<String> declared = tableService.getAll()
                                            .stream()
                                            .map(Table::getName)
                                            .toList();
        return new Source(dataSourceName, schema, select(schemaTables, declared), Set.of());
    }

    /**
     * Every table of a schema that a copy of the tenant takes: all but the ones bound to the tenant's
     * id, by name ignoring case.
     *
     * @param schemaTables the tables of the schema
     * @return the tables to export, sorted
     */
    static Set<String> selectComplete(Collection<String> schemaTables) {
        if (schemaTables == null) {
            return Set.of();
        }
        return schemaTables.stream()
                           .filter(table -> !BOUND_TO_THE_TENANT_ID.contains(normalize(table)))
                           .collect(Collectors.toCollection(TreeSet::new));
    }

    /**
     * The tables of a schema that a copy of the tenant leaves behind, as the schema spells them.
     *
     * @param schemaTables the tables of the schema
     * @return the tables left out, sorted
     */
    static Set<String> boundToTheTenantId(Collection<String> schemaTables) {
        if (schemaTables == null) {
            return Set.of();
        }
        return schemaTables.stream()
                           .filter(table -> BOUND_TO_THE_TENANT_ID.contains(normalize(table)))
                           .collect(Collectors.toCollection(TreeSet::new));
    }

    /**
     * The platform's tables of a schema that nobody decided about: on neither
     * {@link #COPIED_WITH_THE_TENANT} nor {@link #BOUND_TO_THE_TENANT_ID}.
     *
     * @param schemaTables the tables of the schema
     * @return the tables to classify, sorted
     */
    static Set<String> unclassified(Collection<String> schemaTables) {
        if (schemaTables == null) {
            return Set.of();
        }
        return schemaTables.stream()
                           .filter(table -> normalize(table).startsWith(PLATFORM_PREFIX))
                           .filter(table -> !COPIED_WITH_THE_TENANT.contains(normalize(table)))
                           .filter(table -> !BOUND_TO_THE_TENANT_ID.contains(normalize(table)))
                           .collect(Collectors.toCollection(TreeSet::new));
    }

    /**
     * The tables of a schema that the applications declare, by name ignoring case, without the
     * platform's own.
     *
     * @param schemaTables the tables in the tenant's schema, or null when it has none
     * @param declaredTables the names of the deployed table artefacts
     * @return the tables to export, as the schema names them
     */
    static Set<String> select(Collection<String> schemaTables, Collection<String> declaredTables) {
        if (schemaTables == null) {
            return Set.of();
        }
        Set<String> declared = declaredTables.stream()
                                             .filter(name -> name != null)
                                             .map(TenantExportTables::normalize)
                                             .collect(Collectors.toSet());
        return schemaTables.stream()
                           .filter(table -> !normalize(table).startsWith(PLATFORM_PREFIX))
                           .filter(table -> declared.contains(normalize(table)))
                           .collect(Collectors.toCollection(TreeSet::new));
    }

    private static String normalize(String table) {
        return table.toUpperCase(Locale.ROOT);
    }
}
