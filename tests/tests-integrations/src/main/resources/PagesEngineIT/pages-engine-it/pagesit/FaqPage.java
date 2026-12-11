/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors
 * SPDX-License-Identifier: EPL-2.0
 */
package pagesit;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.sdk.component.Component;
import org.eclipse.dirigible.sdk.pages.PageHandler;
import org.eclipse.dirigible.sdk.pages.PageRequest;
import org.eclipse.dirigible.sdk.pages.PageResult;

/**
 * The questions. An accordion shows a question through its script, so the questions are also in the
 * page's structured data, where a search engine reads them.
 */
@Component
public class FaqPage implements PageHandler {

    private final Catalog catalog;

    public FaqPage(Catalog catalog) {
        this.catalog = catalog;
    }

    @Override
    public String path() {
        return "/faq";
    }

    @Override
    public PageResult render(PageRequest request) {
        List<Map<String, Object>> entities = catalog.questions()
                                                    .stream()
                                                    .map(FaqPage::entityOf)
                                                    .toList();
        Map<String, Object> faqPage = new LinkedHashMap<>();
        faqPage.put("@context", "https://schema.org");
        faqPage.put("@type", "FAQPage");
        faqPage.put("mainEntity", entities);
        return PageResult.view("pages/faq.ssr.html")
                         .with("questions", catalog.questions())
                         .with("faqPage", faqPage);
    }

    private static Map<String, Object> entityOf(Question question) {
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("@type", "Answer");
        answer.put("text", question.Answer);
        Map<String, Object> entity = new LinkedHashMap<>();
        entity.put("@type", "Question");
        entity.put("name", question.Question);
        entity.put("acceptedAnswer", answer);
        return entity;
    }
}
