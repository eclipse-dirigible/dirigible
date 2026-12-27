/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.ide.template.service.model.ModelGenerationService;
import org.eclipse.dirigible.components.intent.generator.edm.EdmIntentGenerator;
import org.eclipse.dirigible.components.intent.generator.form.FormIntentGenerator;
import org.eclipse.dirigible.repository.local.LocalRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InOrder;

/**
 * The templates a recipe of the {@code .settings} lists under {@code further} run after every
 * recipe, on the same model files, each with its own outcome (dirigible #9892).
 */
class IntentGenerationServiceFurtherTemplatesTest {

    private static final String PROJECT_ROOT = "/users/admin/workspace/library";

    private static final String YAML = """
            name: library
            entities:
              - name: Book
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string }
            forms:
              - { name: EditBook, forEntity: Book, fields: [title], actions: [save] }
            """;

    private static final String SETTINGS = """
            {"generation": {
              "model": {"templateId": "application.js",
                        "further": [{"templateId": "own/broken.js"}, {"templateId": "own/docs.js", "parameters": {"depth": "2"}}, {}]},
              "form": {"templateId": "form.js"}}}
            """;

    @Test
    void furtherTemplatesRunLastAndAFailureStaysTheirOwn(@TempDir Path root) throws IOException {
        LocalRepository repository = new LocalRepository(root.toString(), true);
        repository.createResource(PROJECT_ROOT + "/library.settings", SETTINGS.getBytes(StandardCharsets.UTF_8));
        ModelGenerationService models = mock(ModelGenerationService.class);
        when(models.generateFurther(any(), any(), any(), eq("own/broken.js"), any(), any())).thenThrow(
                new IllegalArgumentException("no preparation"));

        List<Map<String, Object>> generations = new IntentGenerationService(List.of(new EdmIntentGenerator(), new FormIntentGenerator()),
                repository, models).generate(YAML, PROJECT_ROOT, "library", "workspace", "library")
                                   .codeGenerations();

        assertEquals(List.of("application.js", "form.js", "own/broken.js", "own/docs.js"), generations.stream()
                                                                                                      .map(entry -> entry.get("templateId"))
                                                                                                      .limit(4)
                                                                                                      .toList());
        assertFalse(generations.get(0)
                               .containsKey("further"));
        assertEquals(Boolean.TRUE, generations.get(1)
                                              .get("generated"));
        assertEquals("no preparation", generations.get(2)
                                                  .get("error"));
        assertEquals("library.model", generations.get(3)
                                                 .get("path"));
        assertEquals(Boolean.TRUE, generations.get(3)
                                              .get("further"));
        assertEquals(Boolean.TRUE, generations.get(3)
                                              .get("generated"));
        assertTrue(String.valueOf(generations.get(4)
                                             .get("error"))
                         .contains("templateId"),
                "an entry naming no template is reported, not dropped");

        InOrder order = inOrder(models);
        order.verify(models)
             .generate(any(), any(), eq("library.model"), eq("application.js"), any(), any());
        order.verify(models)
             .generate(any(), any(), eq("EditBook.form"), eq("form.js"), any(), any());
        order.verify(models)
             .generateFurther(any(), any(), eq("library.model"), eq("own/docs.js"), eq(Map.of("depth", "2")), any());
    }
}
