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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.eclipse.dirigible.components.base.i18n.CatalogMessages;
import org.eclipse.dirigible.components.base.i18n.EffectiveLanguage;
import org.eclipse.dirigible.components.base.i18n.PluralCategories;
import org.eclipse.dirigible.repository.api.IRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Translates a {@link Refusal} for the request it answers, from the registry's catalogs - the same
 * catalogs and the same resolution a generated application's check messages use.
 */
@Component
public class RefusalMessages {

    /**
     * The repository the catalogs live in; absent in a context without one, where every refusal reads
     * its default text.
     */
    private final ObjectProvider<IRepository> repository;

    RefusalMessages(ObjectProvider<IRepository> repository) {
        this.repository = repository;
    }

    /**
     * The body that answers a refusal, its sentence in the request's language, else the installation's
     * default (#9162).
     *
     * @param refusal the refusal
     * @param request the request it answers
     * @return the body
     */
    public Map<String, Object> body(Refusal refusal, HttpServletRequest request) {
        Optional<String> language = Optional.of(EffectiveLanguage.current(request));
        CatalogMessages.CatalogReader reader = reader();
        Map<String, Object> params = params(refusal, language, reader);
        return RefusalBody.of(refusal.getStatus(), message(refusal, language, reader, params), refusal.getMessageKey(), params,
                refusal.getField());
    }

    /**
     * A refusal's sentence in a language.
     *
     * @param refusal the refusal
     * @param language the language, or empty for the default text
     * @return the sentence
     */
    public String message(Refusal refusal, Optional<String> language) {
        CatalogMessages.CatalogReader reader = reader();
        return message(refusal, language, reader, params(refusal, language, reader));
    }

    private static String message(Refusal refusal, Optional<String> language, CatalogMessages.CatalogReader reader,
            Map<String, Object> params) {
        return CatalogMessages.resolve(language.orElse(null), reader, List.of(refusal.getMessageKey()),
                Map.of(PluralCategories.OTHER, refusal.getText()), params);
    }

    /**
     * The placeholder values, each {@link Refusal.Label} translated into the sentence's language - so
     * the body's parameters read as its message does.
     */
    private static Map<String, Object> params(Refusal refusal, Optional<String> language, CatalogMessages.CatalogReader reader) {
        Map<String, Object> params = new LinkedHashMap<>();
        refusal.getMessageParams()
               .forEach((name, value) -> params.put(name, value instanceof Refusal.Label label ? label(label, language, reader) : value));
        return params;
    }

    private static String label(Refusal.Label label, Optional<String> language, CatalogMessages.CatalogReader reader) {
        if (label.key() == null || label.key()
                                        .isBlank()) {
            return label.text();
        }
        return CatalogMessages.resolve(language.orElse(null), reader, List.of(label.key()), Map.of(PluralCategories.OTHER, label.text()),
                Map.of());
    }

    private CatalogMessages.CatalogReader reader() {
        IRepository catalogs = repository.getIfAvailable();
        return catalogs == null ? (lang, key) -> null
                : (lang, key) -> CatalogMessages.readRegistryCatalog(catalogs::getCollection, lang, key);
    }
}
