/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator.edm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;

import org.eclipse.dirigible.components.intent.generator.TestContexts;
import org.eclipse.dirigible.components.intent.generator.ToolSupport.ReadRules;
import org.eclipse.dirigible.components.intent.model.UsesIntent;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IResource;
import org.junit.jupiter.api.Test;

/**
 * Who may read a record of another model by its label, as that model says (#9558) - and that a
 * model which cannot say it leaves the relation without a label instead of failing the generation.
 */
class CrossModelReadRulesTest {

    private static final String WORKSPACE = "/users/admin/workspace/places/places.model";
    private static final String REGISTRY = "/registry/public/places/places.model";
    private static final String COUNTRY = """
            {"model": {"entities": [{"name": "Country", "type": "%s", "roleRead": "R", "roleWrite": "W",
              "propertiesKeptOutOfTools": "Code,Name"}]}}
            """;

    @Test
    void theOwnerSaysWhoReadsAndWhatIsKeptOut() {
        assertEquals(new ReadRules("R", "W", "", true), rules(COUNTRY.formatted("PRIMARY"), null, "Name"));
        assertEquals(new ReadRules("R", "W", "", false), rules(COUNTRY.formatted("PRIMARY"), null, "Title"));
    }

    @Test
    void aProjectionHasNoRepositoryToReadALabelFrom() {
        assertNull(rules(COUNTRY.formatted("PROJECTION"), null, "Title"));
    }

    @Test
    void anUnreadableModelIsPassedOverForThePublishedOne() {
        assertEquals(new ReadRules("R", "W", "", false), rules("{ not json", COUNTRY.formatted("PRIMARY"), "Title"));
        assertNull(rules("{ not json", null, "Title"));
    }

    private static ReadRules rules(String workspaceModel, String publishedModel, String label) {
        IRepository repository = mock(IRepository.class);
        IResource missing = mock(IResource.class);
        when(repository.getResource(anyString())).thenReturn(missing);
        IResource workspace = resource(workspaceModel);
        when(repository.getResource(WORKSPACE)).thenReturn(workspace);
        if (publishedModel != null) {
            IResource published = resource(publishedModel);
            when(repository.getResource(REGISTRY)).thenReturn(published);
        }
        UsesIntent uses = new UsesIntent();
        uses.setModel("places");
        uses.setProject("places");
        return CrossModelSupport.readRules(
                TestContexts.context(IntentParser.parse("name: shop\n"), repository, "/users/admin/workspace/shop", "app"), uses, "Country",
                label);
    }

    private static IResource resource(String content) {
        IResource resource = mock(IResource.class);
        when(resource.exists()).thenReturn(true);
        when(resource.getContent()).thenReturn(content.getBytes(StandardCharsets.UTF_8));
        return resource;
    }
}
