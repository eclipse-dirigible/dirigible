/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.base.i18n;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.eclipse.dirigible.repository.api.ICollection;
import org.eclipse.dirigible.repository.api.IEntityInformation;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * A catalog file that is not valid JSON costs its own texts, never the other files of its language,
 * and is reported once at ERROR with its path (#9541).
 */
class CatalogUnreadableFileTest {

    private static final String READABLE = """
            { "checks": { "amountPositive": "Сумата трябва да е положителна." } }
            """;

    /** A translator's trailing comma. */
    private static final String MALFORMED = """
            { "checks": { "dateOrder": "Датата е преди началото.", } }
            """;

    private final Logger logger = (Logger) LoggerFactory.getLogger(CatalogMessages.class);

    private final ListAppender<ILoggingEvent> logged = new ListAppender<>();

    @BeforeEach
    void capture() {
        logged.start();
        logger.addAppender(logged);
    }

    @AfterEach
    void release() {
        logger.detachAppender(logged);
    }

    @Test
    void the_readable_file_still_answers_and_the_broken_one_is_reported_once() {
        Function<String, ICollection> registry = registry("unreadable1", Map.of("app.json", READABLE, "broken.json", MALFORMED), 1000L);

        for (int i = 0; i < 3; i++) {
            assertEquals("Сумата трябва да е положителна.",
                    CatalogMessages.readRegistryCatalog(registry, "bg", "unreadable1:checks.amountPositive"));
            assertNull(CatalogMessages.readRegistryCatalog(registry, "bg", "unreadable1:checks.dateOrder"));
        }

        List<ILoggingEvent> errors = errors();
        assertEquals(1, errors.size());
        assertEquals("/registry/public/unreadable1/i18n/bg-BG/broken.json", errors.get(0)
                                                                                  .getArgumentArray()[0]);
    }

    @Test
    void a_file_broken_again_after_a_change_is_reported_again() {
        Map<String, String> files = Map.of("broken.json", MALFORMED);
        CatalogMessages.readRegistryCatalog(registry("unreadable2", files, 1000L), "bg", "unreadable2:checks.dateOrder");
        CatalogMessages.readRegistryCatalog(registry("unreadable2", files, 2000L), "bg", "unreadable2:checks.dateOrder");

        assertEquals(2, errors().size());
    }

    @Test
    void a_file_that_is_json_but_not_an_object_answers_nothing_without_an_error() {
        Function<String, ICollection> registry = registry("unreadable3", Map.of("app.json", READABLE, "list.json", "[]"), 1000L);

        assertEquals("Сумата трябва да е положителна.",
                CatalogMessages.readRegistryCatalog(registry, "bg", "unreadable3:checks.amountPositive"));
        assertNull(CatalogMessages.readRegistryCatalog(registry, "bg", "unreadable3:checks.dateOrder"));
        assertEquals(List.of(), errors());
    }

    private List<ILoggingEvent> errors() {
        return logged.list.stream()
                          .filter(event -> event.getLevel() == Level.ERROR)
                          .toList();
    }

    /**
     * One project's {@code i18n/bg-BG/} folder with the given files, each modified at the given time.
     */
    private static Function<String, ICollection> registry(String project, Map<String, String> files, long modifiedAt) {
        String folderPath = IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + project + "/i18n";
        ICollection locale = mock(ICollection.class);
        when(locale.getResourcesNames()).thenReturn(List.copyOf(files.keySet()));
        files.forEach((name, content) -> {
            IResource resource = mock(IResource.class);
            IEntityInformation information = mock(IEntityInformation.class);
            when(information.getModifiedAt()).thenReturn(new Date(modifiedAt));
            when(resource.getInformation()).thenReturn(information);
            when(resource.getPath()).thenReturn(folderPath + "/bg-BG/" + name);
            when(resource.getContent()).thenReturn(content.getBytes(StandardCharsets.UTF_8));
            when(locale.getResource(name)).thenReturn(resource);
        });
        ICollection i18n = mock(ICollection.class);
        when(i18n.exists()).thenReturn(true);
        when(i18n.getCollectionsNames()).thenReturn(List.of("bg-BG"));
        when(i18n.getCollection("bg-BG")).thenReturn(locale);
        return path -> folderPath.equals(path) ? i18n : null;
    }
}
