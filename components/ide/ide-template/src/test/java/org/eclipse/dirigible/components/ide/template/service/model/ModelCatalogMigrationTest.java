/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.ide.template.service.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.base.i18n.CatalogMessages.CatalogReader;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonSyntaxException;
import com.google.gson.stream.MalformedJsonException;

/**
 * A model's catalog in another language follows the check messages the model now writes in plural
 * forms (#9358): a plain {@code deleteReference} that is the platform's untouched old text becomes
 * the platform's {@code _one} / {@code _other} in that language, and a text the project wrote
 * itself stays and is reported.
 */
class ModelCatalogMigrationTest {

    /** The platform's Bulgarian check messages: the old plain text beside its plural forms. */
    private static final Map<String, String> PLATFORM_BG = Map.of( //
            "application-core:generated.checks.deleteReference", "{label}: {count} запис(а)", //
            "application-core:generated.checks.deleteReference_one", "{label}: {count} запис", //
            "application-core:generated.checks.deleteReference_other", "{label}: {count} записа");

    private static final CatalogReader PLATFORM = (language, key) -> "bg-BG".equals(language) ? PLATFORM_BG.get(key) : null;

    /** The en-US checks a Generate writes today. */
    private static final Map<String, Object> WRITTEN =
            linked("deleteReferenced", "This {entity} is referenced by these records and cannot be deleted:\n{references}",
                    "deleteReference_one", "{count} {label} record", "deleteReference_other", "{count} {label} records");

    @Test
    void the_platforms_old_text_becomes_its_plural_forms_in_place() {
        Map<String, Object> checks = linked("deleteReferenced", "{entity} се използва в {references}", "deleteReference",
                "{label}: {count} запис(а)", "deleteReferencedByOthers", "{entity} се използва от други записи");

        ModelCatalogMigration.Result result = ModelCatalogMigration.migrate(checks, WRITTEN, "bg-BG", PLATFORM);

        assertTrue(result.changed());
        assertEquals(List.of(), result.kept());
        assertEquals(List.of("deleteReferenced", "deleteReference_one", "deleteReference_other", "deleteReferencedByOthers"),
                List.copyOf(checks.keySet()), "the plural forms take the old key's place");
        assertEquals("{label}: {count} запис", checks.get("deleteReference_one"));
        assertEquals("{label}: {count} записа", checks.get("deleteReference_other"));
        assertEquals("{entity} се използва в {references}", checks.get("deleteReferenced"), "every other translation stays");
    }

    @Test
    void a_text_the_project_wrote_itself_stays_and_is_reported() {
        Map<String, Object> checks = linked("deleteReference", "{count} бр. {label}");

        ModelCatalogMigration.Result result = ModelCatalogMigration.migrate(checks, WRITTEN, "bg-BG", PLATFORM);

        assertFalse(result.changed());
        assertEquals(List.of("deleteReference"), result.kept());
        assertEquals(linked("deleteReference", "{count} бр. {label}"), checks);
        assertEquals(List.of("deleteReference_one", "deleteReference_other"),
                ModelCatalogMigration.pluralForms("deleteReference", WRITTEN));
    }

    @Test
    void a_language_the_platform_does_not_translate_is_reported() {
        Map<String, Object> checks = linked("deleteReference", "{label}: {count} запис(а)");

        ModelCatalogMigration.Result result = ModelCatalogMigration.migrate(checks, WRITTEN, "de-DE", PLATFORM);

        assertFalse(result.changed());
        assertEquals(List.of("deleteReference"), result.kept());
    }

    @Test
    void a_catalog_that_has_its_plural_forms_already_is_left_alone() {
        Map<String, Object> checks = linked("deleteReference", "{label}: {count} запис(а)", "deleteReference_other", "{count} записа");

        ModelCatalogMigration.Result result = ModelCatalogMigration.migrate(checks, WRITTEN, "bg-BG", PLATFORM);

        assertFalse(result.changed());
        assertEquals(List.of(), result.kept());
        assertEquals(2, checks.size());
    }

    @Test
    void a_second_migration_changes_nothing() {
        Map<String, Object> checks = linked("deleteReference", "{label}: {count} запис(а)");
        ModelCatalogMigration.migrate(checks, WRITTEN, "bg-BG", PLATFORM);
        Map<String, Object> once = new LinkedHashMap<>(checks);

        ModelCatalogMigration.Result again = ModelCatalogMigration.migrate(checks, WRITTEN, "bg-BG", PLATFORM);

        assertFalse(again.changed());
        assertEquals(once, checks);
    }

    @Test
    void an_unreadable_platform_catalog_leaves_the_key_and_says_why() {
        Map<String, Object> checks = linked("deleteReference", "{label}: {count} запис(а)");
        CatalogReader unreadable = (language, key) -> {
            throw new JsonSyntaxException(new MalformedJsonException("Expected name at line 3 column 1 path $.generated"));
        };

        ModelCatalogMigration.Result result = ModelCatalogMigration.migrate(checks, WRITTEN, "bg-BG", unreadable);

        assertFalse(result.changed());
        assertEquals(List.of(), result.kept());
        assertEquals(Map.of("deleteReference", "Expected name at line 3 column 1 path $.generated"), result.unread());
        assertEquals(linked("deleteReference", "{label}: {count} запис(а)"), checks);
    }

    private static Map<String, Object> linked(String... keysAndValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int index = 0; index + 1 < keysAndValues.length; index += 2) {
            map.put(keysAndValues[index], keysAndValues[index + 1]);
        }
        return map;
    }
}
