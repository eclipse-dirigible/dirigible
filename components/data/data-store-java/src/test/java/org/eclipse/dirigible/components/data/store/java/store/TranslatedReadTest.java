/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.store.java.store;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.eclipse.dirigible.components.data.store.java.hbm.JavaEntityToHbmMapper;
import org.eclipse.dirigible.components.data.store.java.manager.RegisteredEntity;
import org.eclipse.dirigible.sdk.db.Entity;
import org.eclipse.dirigible.sdk.db.Id;
import org.eclipse.dirigible.sdk.db.Multilingual;
import org.eclipse.dirigible.sdk.db.Translatable;
import org.junit.jupiter.api.Test;

/** How a translated read writes its query (dirigible #9165). */
class TranslatedReadTest {

    private static final RegisteredEntity COUNTRY = JavaEntityToHbmMapper.map("p::Country", Country.class)
                                                                         .registered();

    @Test
    void joinsTheLanguageRowOfTheReadsLanguage() {
        TranslatedRead read = new TranslatedRead(COUNTRY, "bg", null);

        assertEquals("select e, coalesce(translation.Name, e.Name) from Country e left join Country_LANG translation"
                + " on translation.Id = e.Id and translation.Language = :translationLanguage", read.select() + " " + read.from());
    }

    @Test
    void readsOnlyTheTranslatableReferencesOutsideLiteralsTranslated() {
        TranslatedRead read = new TranslatedRead(COUNTRY, "bg", null);

        assertEquals("lower(coalesce(translation.Name, e.Name)) like :p0 escape '!' and e.Code = 'e.Name' and e.Names = :p1",
                read.where("lower(e.Name) like :p0 escape '!' and e.Code = 'e.Name' and e.Names = :p1"));
        assertEquals("e.Code", read.expression("Code"));
    }

    /**
     * #9614: a value the platform issues (a uuid, a document number, a process id) is not marked
     * {@code @Translatable} by the generated entity, so a lookup by it in a request with a language
     * compares the base column - the one its index covers - and joins nothing into the condition.
     */
    @Test
    void aLookupByAnUntranslatedValueComparesTheBaseColumn() {
        TranslatedRead read = new TranslatedRead(COUNTRY, "bg", null);

        assertEquals("e.Uuid = :p0", read.where("e.Uuid = :p0"));
    }

    @Test
    void ordersTheTranslationByTheLanguagesCollation() {
        TranslatedRead read = new TranslatedRead(COUNTRY, "bg", "\"bg-x-icu\"");

        assertEquals("cast(sql('? collate \"bg-x-icu\"', coalesce(translation.Name, e.Name)) as String) desc, e.Code asc",
                read.orderBy("e.Name desc, e.Code asc"));
        assertEquals("coalesce(translation.Name, e.Name)", new TranslatedRead(COUNTRY, "bg", null).orderExpression("Name"));
    }

    @Entity
    @Multilingual
    static class Country {
        @Id
        public Long Id;

        @Translatable
        public String Name;

        public String Code;

        public String Names;

        public String Uuid;
    }
}
