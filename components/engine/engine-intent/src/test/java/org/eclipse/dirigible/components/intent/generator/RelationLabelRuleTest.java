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

import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.intent.generator.generates.PromptColumns;
import org.eclipse.dirigible.components.intent.generator.print.PrintIntentGenerator;
import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.junit.jupiter.api.Test;

/**
 * Which surface labels a to-one's target by what (#9427): the views, the print scaffold and feeder
 * and the prompt lookups by the first string field of a target that has no name - but a
 * {@code sensitive} or {@code visibleTo} field is never the fallback of a surface read by people it
 * is withheld from - while a task subject keeps to what the author named the record by.
 */
class RelationLabelRuleTest {

    private static String model(String targetFields) {
        return """
                name: claims
                permissions:
                  - { role: Payroll }
                entities:
                  - name: Target
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                %s
                  - name: Claim
                    function: Document
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string, length: 20, function: DocumentTitle }
                    relations:
                      - { name: Target, kind: manyToOne, to: Target }
                  - name: ClaimItem
                    function: DocumentItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Claim, kind: manyToOne, to: Claim, composition: true, required: true }
                      - { name: Target, kind: manyToOne, to: Target }
                """.formatted(targetFields.indent(6)
                                          .stripTrailing());
    }

    private static final String TITLE = "- { name: title, type: string }";
    private static final String NOTE = "- { name: employeeNote, type: string }\n- { name: days, type: integer }";
    private static final String SENSITIVE = "- { name: iban, type: string, sensitive: true }\n- { name: amount, type: decimal }";
    private static final String RESTRICTED = "- { name: iban, type: string, visibleTo: [Payroll] }\n- { name: amount, type: decimal }";

    private static String scaffold(String targetFields) {
        Map<String, EntityIntent> byName = IntentEntities.byName(IntentParser.parse(model(targetFields)));
        return PrintIntentGenerator.buildTemplate(byName.get("Claim"), byName.get("ClaimItem"), byName);
    }

    @SuppressWarnings("unchecked")
    private static Object feederLabelField(String targetFields) {
        IntentModel parsed = IntentParser.parse(model(targetFields));
        Map<String, EntityIntent> byName = IntentEntities.byName(parsed);
        IntentGenerationContext context = new IntentGenerationContext(parsed, "/proj", "proj", "workspace", "app", null);
        Map<String, Object> feeder =
                PrintFeederSupport.buildPrintFeeders(parsed, byName, IntentEntities.compositionParents(parsed), null, context)
                                  .get(0);
        return ((List<Map<String, Object>>) feeder.get("itemNodes")).get(0)
                                                                    .get("labelField");
    }

    private static String lookupText(String targetFields) {
        IntentModel parsed = IntentParser.parse(model(targetFields));
        IntentGenerationContext context = new IntentGenerationContext(parsed, "/proj", "proj", "workspace", "app", null);
        return (String) PromptColumns.toOneLookup(IntentEntities.byName(parsed)
                                                                .get("Claim")
                                                                .getRelations()
                                                                .get(0),
                parsed, context)
                                     .get("text");
    }

    private static String subject(String targetFields) {
        return TaskSubjectSupport.subjectFields(IntentEntities.byName(IntentParser.parse(model(targetFields)))
                                                              .get("Target"));
    }

    private static String viewLabel(String targetFields) {
        Map<String, EntityIntent> byName = IntentEntities.byName(IntentParser.parse(model(targetFields)));
        return IntentEntities.viewLabelFieldOf(byName.get("Target"), byName.get("Claim")
                                                                           .getRelations()
                                                                           .get(0));
    }

    @Test
    void aTitleOnlyTargetIsPrintedAndPromptedByItsTitleAndTheViewsAgree() {
        assertTrue(scaffold(TITLE).contains("{{Target}}"), scaffold(TITLE));
        assertEquals("Title", feederLabelField(TITLE));
        assertEquals("Title", lookupText(TITLE));
        assertEquals("Title", viewLabel(TITLE));
    }

    @Test
    void aFreeTextNoteLabelsAPrintAndAPromptAndATaskSubjectIsUnchanged() {
        assertEquals("EmployeeNote", feederLabelField(NOTE));
        assertEquals("EmployeeNote", lookupText(NOTE));
        // the subject's label step is the narrow rule; the note arrives only through the existing
        // top-up from the entity's own list columns, exactly as before the change
        assertEquals("EmployeeNote:text,Days:integer", subject(NOTE));
    }

    @Test
    void aTitleOnlyTargetsTaskSubjectIsTheOneItsListColumnsGive() {
        assertEquals("Title:text", subject(TITLE));
    }

    @Test
    void aSensitiveOrRestrictedOnlyStringFieldIsNeverAPrintPromptOrSubjectLabel() {
        for (String fields : List.of(SENSITIVE, RESTRICTED)) {
            assertFalse(scaffold(fields).contains("{{Target}}"), scaffold(fields));
            assertEquals("", feederLabelField(fields));
            assertEquals("Id", lookupText(fields), "the prompt falls back to the key, not to the withheld field");
            assertFalse(subject(fields).contains("Iban"), subject(fields));
            assertEquals("Iban", viewLabel(fields), "what the views show is unchanged");
        }
    }

    @Test
    void aWarningNamesTheDocumentAndTheLineAndSaysAnExistingTemplateIsKept() {
        Map<String, EntityIntent> byName = IntentEntities.byName(IntentParser.parse(model(SENSITIVE)));
        List<String> warnings = PrintIntentGenerator.unlabelledRelations(byName.get("Claim"), byName.get("ClaimItem"), byName);
        assertEquals(1, warnings.size(), warnings.toString());
        assertTrue(warnings.get(0)
                           .contains("print template of Claim")
                && warnings.get(0)
                           .contains("ClaimItem of Claim")
                && warnings.get(0)
                           .contains("is kept"),
                warnings.get(0));
    }
}
