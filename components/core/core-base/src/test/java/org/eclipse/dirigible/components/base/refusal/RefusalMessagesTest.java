/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.base.refusal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.repository.api.ICollection;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import jakarta.servlet.http.HttpServletRequest;

/**
 * A label passed as a placeholder is translated with its sentence, into the same language, and the
 * body's parameters read as its message does (#8734).
 */
class RefusalMessagesTest {

    /** The request asks for Bulgarian, which the installation must offer to answer in it (#9376). */
    @BeforeEach
    void offer() {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en,bg");
    }

    @AfterEach
    void restore() {
        Configuration.remove(DirigibleConfig.APPLICATION_LANGUAGES.getKey());
    }

    private static final String BG_CATALOG = """
            {
              "refusals": { "action": "Не можете да изберете „{action}“ за ваш собствен запис „{document}“." },
              "Review-form": { "t": { "SendBack": "Върни" } },
              "app-model": { "t": { "APP_EXPENSE_CLAIM": "Разходен отчет" } }
            }
            """;

    private static final Refusal REFUSAL =
            Refusal.conflict("app:refusals.action", "You cannot {action, lowercase} your own {document, lowercase}.", "action",
                    Refusal.label("app:Review-form.t.SendBack", "Send Back"), "document",
                    Refusal.label("app:app-model.t.APP_EXPENSE_CLAIM", "Expense Claim"));

    private final RefusalMessages messages = new RefusalMessages(provider(registry()));

    @Test
    void theLabelsAreTranslatedIntoTheSentencesLanguage() {
        assertEquals("Не можете да изберете „Върни“ за ваш собствен запис „Разходен отчет“.",
                messages.message(REFUSAL, Optional.of("bg-BG")));
    }

    @Test
    void aLanguageWithoutACatalogReadsTheDefaultSentenceAndLabels() {
        assertEquals("You cannot send back your own expense claim.", messages.message(REFUSAL, Optional.of("de")));
        assertEquals("You cannot send back your own expense claim.", REFUSAL.getMessage());
    }

    @Test
    void theBodysParametersAreTheTranslatedLabels() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getHeader("Accept-Language")).thenReturn("bg-BG");

        Map<String, Object> body = messages.body(REFUSAL, request);

        assertEquals(Map.of("action", "Върни", "document", "Разходен отчет"), body.get("messageParams"));
        assertEquals("app:refusals.action", body.get("messageKey"));
    }

    @Test
    void aLabelWithoutAKeyIsItsText() {
        Refusal refusal = Refusal.conflict("app:refusals.action", "You cannot {action, lowercase} your own {document, lowercase}.",
                "action", Refusal.label("app:Review-form.t.SendBack", "Send Back"), "document", Refusal.label(null, "Expense Claim"));

        assertEquals("Не можете да изберете „Върни“ за ваш собствен запис „Expense Claim“.",
                messages.message(refusal, Optional.of("bg-BG")));
    }

    /** A registry holding one project, {@code app}, with a bg-BG catalog only. */
    private static IRepository registry() {
        IResource catalog = mock(IResource.class);
        when(catalog.getContent()).thenReturn(BG_CATALOG.getBytes(StandardCharsets.UTF_8));
        ICollection locale = mock(ICollection.class);
        when(locale.getResourcesNames()).thenReturn(List.of("app.json"));
        when(locale.getResource("app.json")).thenReturn(catalog);
        ICollection i18n = mock(ICollection.class);
        when(i18n.exists()).thenReturn(true);
        when(i18n.getCollectionsNames()).thenReturn(List.of("bg-BG"));
        when(i18n.getCollection("bg-BG")).thenReturn(locale);
        ICollection none = mock(ICollection.class);
        IRepository repository = mock(IRepository.class);
        when(repository.getCollection(anyString())).thenReturn(none);
        when(repository.getCollection(IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/app/i18n")).thenReturn(i18n);
        return repository;
    }

    private static ObjectProvider<IRepository> provider(IRepository repository) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("repository", repository);
        return beans.getBeanProvider(IRepository.class);
    }
}
