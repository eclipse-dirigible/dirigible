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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import org.eclipse.dirigible.components.intent.generator.generates.GeneratesIntentGenerator;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IResource;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * What a create-from's dialog texts (issue #9197) generate: the action descriptor's
 * {@code description}, {@code submit}, per-entry {@code help}, the {@code texts} catalog key and
 * the {@code recordFields} the description reads.
 */
class GeneratesDialogTextsDescriptorTest {

    private static final String MODEL = """
            name: support
            entities:
              - name: Customer
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Ticket
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer }
              - name: Callback
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: outcome, type: string }
                  - { name: date, type: date }
                relations:
                  - { name: Ticket, kind: manyToOne, to: Ticket }
            generates:
              - name: record-callback
                from: Ticket
                to: Callback
                label: Record Callback
                map: { Ticket: id }
            """;

    private static final String TEXTS = """
                description: "Records that {Customer} was called back about ticket {number}. No e-mail is sent."
                submit: Record
                prompt:
                  - { field: outcome, required: true, help: "What the customer said, in a sentence." }
                  - { field: date }
            """;

    @Test
    void theDescriptorCarriesTheTextsTheirCatalogKeyAndTheRecordFields() {
        String descriptor = descriptor(MODEL + TEXTS);
        assertTrue(
                descriptor.contains(
                        "\"description\": \"Records that {Customer} was called back about ticket {number}. No e-mail is sent.\""),
                descriptor);
        assertTrue(descriptor.contains("\"submit\": \"Record\""), descriptor);
        assertTrue(descriptor.contains("\"texts\": {\n    \"key\": \"proj:support-model.actionTexts.record-callback\"\n  }"), descriptor);
        assertTrue(descriptor.contains(
                "\"name\": \"Outcome\",\n      \"required\": true,\n      \"help\": \"What the customer said," + " in a sentence.\""),
                descriptor);
        // A field is read off the record as it is, a to-one relation through its target's display text.
        assertTrue(descriptor.contains("\"number\": {\n      \"property\": \"Number\"\n    }"), descriptor);
        assertTrue(descriptor.contains("\"Customer\": {\n      \"property\": \"Customer\",\n      \"lookup\": {"), descriptor);
        assertTrue(descriptor.contains("\"url\": \"/services/java/proj/gen/support/api/customer/CustomerController\""), descriptor);
    }

    /** A description alone - the plain confirm dialog's - needs no prompt. */
    @Test
    void aDescriptionWithoutAPromptIsCarried() {
        String descriptor = descriptor(MODEL + "    description: Records the call.\n");
        assertTrue(descriptor.contains("\"description\": \"Records the call.\""), descriptor);
        assertTrue(descriptor.contains("\"texts\""), descriptor);
        assertFalse(descriptor.contains("\"recordFields\""), descriptor);
        assertFalse(descriptor.contains("\"submit\""), descriptor);
        assertFalse(descriptor.contains("\"prompt\""), descriptor);
    }

    /** A model without the keys generates the descriptor it always did. */
    @Test
    void aGeneratesWithoutTheKeysIsByteIdentical() {
        String prompt = """
                    prompt:
                      - { field: outcome, required: true }
                      - { field: date }
                """;
        assertEquals("""
                {
                  "id": "proj-Ticket-record-callback",
                  "label": "Record Callback",
                  "translation": {
                    "key": "proj:support-model.actions.record-callback"
                  },
                  "endpoint": "/services/java/proj/gen/events/support/RecordCallbackGenerate/run",
                  "view": "Ticket",
                  "type": "entity",
                  "prompt": [
                    {
                      "name": "Outcome",
                      "required": true
                    },
                    {
                      "name": "Date",
                      "required": false
                    }
                  ],
                  "promptEntity": "Callback",
                  "promptColumns": [
                    {
                      "name": "Outcome",
                      "label": "Outcome",
                      "tkey": "proj:support-model.t.CALLBACK_OUTCOME",
                      "widget": "TEXT"
                    },
                    {
                      "name": "Date",
                      "label": "Date",
                      "tkey": "proj:support-model.t.CALLBACK_DATE",
                      "widget": "DATE"
                    }
                  ]
                }""", descriptor(MODEL + prompt));
    }

    private static String descriptor(String yaml) {
        IntentModel model = IntentParser.parse(yaml);
        IRepository repository = mock(IRepository.class);
        IResource missing = mock(IResource.class);
        when(repository.getResource(anyString())).thenReturn(missing);
        when(missing.exists()).thenReturn(false);
        IntentGenerationContext context = new IntentGenerationContext(model, "/proj", "proj", "workspace", "app", repository);
        context.setSettings(IntentSettings.scaffold(model));

        new GeneratesIntentGenerator().generate(context);

        ArgumentCaptor<String> paths = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<byte[]> contents = ArgumentCaptor.forClass(byte[].class);
        verify(repository, atLeastOnce()).createResource(paths.capture(), contents.capture());
        for (int i = 0; i < paths.getAllValues()
                                 .size(); i++) {
            if (paths.getAllValues()
                     .get(i)
                     .endsWith("/record-callback-generate-action.json")) {
                return new String(contents.getAllValues()
                                          .get(i),
                        StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("the action descriptor was not written; wrote " + paths.getAllValues());
    }
}
