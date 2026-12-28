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

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * The tables an owner's export takes are the ones the applications declare - a tenant's schema
 * holds the platform's tables too, and they are never the tenant's to take away. A copy of the
 * tenant takes every table but the ones bound to its id.
 */
class TenantExportTablesTest {

    @Test
    void onlyDeclaredTablesOfTheSchemaAreTaken() {
        Set<String> tables = TenantExportTables.select(List.of("LIBRARY_BOOK", "LIBRARY_AUTHOR", "SOMETHING_ELSE"),
                List.of("LIBRARY_BOOK", "LIBRARY_AUTHOR", "LIBRARY_NOT_CREATED_HERE"));

        assertEquals(Set.of("LIBRARY_BOOK", "LIBRARY_AUTHOR"), tables);
    }

    @Test
    void platformTablesAreNeverTaken() {
        // the platform keeps DIRIGIBLE_CONFIGURATIONS in a tenant's schema, and a declared name does not
        // change that
        Set<String> tables = TenantExportTables.select(List.of("DIRIGIBLE_CONFIGURATIONS", "dirigible_other", "LIBRARY_BOOK"),
                List.of("DIRIGIBLE_CONFIGURATIONS", "DIRIGIBLE_OTHER", "LIBRARY_BOOK"));

        assertEquals(Set.of("LIBRARY_BOOK"), tables);
    }

    @Test
    void namesMatchIgnoringCaseAndAreAnsweredAsTheSchemaSpellsThem() {
        Set<String> tables = TenantExportTables.select(List.of("library_book"), List.of("LIBRARY_BOOK"));

        assertEquals(Set.of("library_book"), tables);
    }

    @Test
    void aSchemaWithoutTablesGivesNone() {
        assertEquals(Set.of(), TenantExportTables.select(null, List.of("LIBRARY_BOOK")));
        assertEquals(Set.of(), TenantExportTables.select(List.of(), List.of("LIBRARY_BOOK")));
    }

    @Test
    void aCopyTakesEveryTableButTheOnesBoundToTheTenantsId() {
        List<String> schema = List.of("LIBRARY_BOOK", "LIBRARY_BOOK_HISTORY", "NOT_DECLARED_BY_ANY_APPLICATION", "DIRIGIBLE_CONFIGURATIONS",
                "DIRIGIBLE_DOCUMENT_NUMBERS", "DIRIGIBLE_CMS_ACCESS", "DIRIGIBLE_MIGRATIONS", "DIRIGIBLE_EVENT_OUTBOX",
                "DIRIGIBLE_REGISTER_LOCKS", "DIRIGIBLE_WEBHOOK_DELIVERIES", "DIRIGIBLE_WEBHOOK_ATTEMPTS", "DIRIGIBLE_SHARE_LINKS",
                "DIRIGIBLE_SHARE_LINK_OPENS");

        assertEquals(Set.of("LIBRARY_BOOK", "LIBRARY_BOOK_HISTORY", "NOT_DECLARED_BY_ANY_APPLICATION", "DIRIGIBLE_CONFIGURATIONS",
                "DIRIGIBLE_DOCUMENT_NUMBERS", "DIRIGIBLE_CMS_ACCESS", "DIRIGIBLE_MIGRATIONS", "DIRIGIBLE_EVENT_OUTBOX",
                "DIRIGIBLE_REGISTER_LOCKS"), TenantExportTables.selectComplete(schema));
        assertEquals(
                Set.of("DIRIGIBLE_WEBHOOK_DELIVERIES", "DIRIGIBLE_WEBHOOK_ATTEMPTS", "DIRIGIBLE_SHARE_LINKS", "DIRIGIBLE_SHARE_LINK_OPENS"),
                TenantExportTables.boundToTheTenantId(schema));
        assertEquals(Set.of(), TenantExportTables.unclassified(schema));
    }

    @Test
    void aCopyLeavesATableOutWhateverCaseTheSchemaSpellsItIn() {
        assertEquals(Set.of("library_book"), TenantExportTables.selectComplete(List.of("library_book", "dirigible_share_links")));
        assertEquals(Set.of("dirigible_share_links"),
                TenantExportTables.boundToTheTenantId(List.of("library_book", "dirigible_share_links")));
    }

    /**
     * A copy that misses a table is not the tenant, so a platform table nobody decided about is
     * exported - and named, so that the integration test of the export fails until it is put on a list.
     */
    @Test
    void aPlatformTableNobodyDecidedAboutIsCopiedAndNamed() {
        List<String> schema = List.of("LIBRARY_BOOK", "DIRIGIBLE_CONFIGURATIONS", "DIRIGIBLE_SOMETHING_NEW");

        assertEquals(Set.of("LIBRARY_BOOK", "DIRIGIBLE_CONFIGURATIONS", "DIRIGIBLE_SOMETHING_NEW"),
                TenantExportTables.selectComplete(schema));
        assertEquals(Set.of("DIRIGIBLE_SOMETHING_NEW"), TenantExportTables.unclassified(schema));
    }

    @Test
    void noTableIsOnBothLists() {
        Set<String> both = new java.util.TreeSet<>(TenantExportTables.COPIED_WITH_THE_TENANT);
        both.retainAll(TenantExportTables.BOUND_TO_THE_TENANT_ID);

        assertEquals(Set.of(), both);
    }

    @Test
    void aSchemaWithoutTablesGivesNoneToACopy() {
        assertEquals(Set.of(), TenantExportTables.selectComplete(null));
        assertEquals(Set.of(), TenantExportTables.boundToTheTenantId(null));
        assertEquals(Set.of(), TenantExportTables.unclassified(null));
    }
}
