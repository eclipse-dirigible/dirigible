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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.components.intent.parser.IntentValidationException;
import org.junit.jupiter.api.Test;

/**
 * An identity entity's {@code members:} (#9180): what the parser accepts and refuses, and the glue
 * entry the generated handler is rendered from.
 */
class MembersSupportTest {

    private static final String HEAD = """
            name: staff
            entities:
              - name: Employee
                identity: username
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: username, type: string,  required: true, unique: true }
                  - { name: name,     type: string,  required: true }
                  - { name: email,    type: string }
                  - { name: active,   type: boolean }
                  - { name: grade,    type: integer }
                  - { name: hired,    type: date }
            """;

    private static final String VALID = HEAD + """
                members:
                  create: [signIn, snapshot]
                  set: { email: "{email}", name: "{name|email}", active: true, grade: 1 }
                  removed: { set: { active: false } }
                  forget: { set: { username: "{erased}", name: "{erased}", email: null } }
            """;

    @Test
    void theGlueEntryCarriesTheKeyTheSignalsAndEveryValueAsData() {
        List<Map<String, Object>> entries = MembersSupport.build(IntentParser.parse(VALID), new IntentSettings());

        assertEquals(1, entries.size());
        Map<String, Object> entry = entries.get(0);
        assertEquals("EmployeeMembers", entry.get("className"));
        assertEquals("Employee", entry.get("entity"));
        assertEquals("Id", entry.get("keyProperty"));
        assertEquals("Username", entry.get("identityProperty"));
        assertEquals("true", entry.get("createOnSignIn"));
        assertEquals("true", entry.get("createOnSnapshot"));
        assertEquals(List.of(Map.of("field", "Email", "dataType", "VARCHAR", "kind", "fact", "facts", List.of("email")),
                Map.of("field", "Name", "dataType", "VARCHAR", "kind", "fact", "facts", List.of("name", "email")),
                Map.of("field", "Active", "dataType", "BOOLEAN", "kind", "literal", "value", "true"),
                Map.of("field", "Grade", "dataType", "INTEGER", "kind", "literal", "value", "1")), entry.get("create"));
        assertEquals(List.of(Map.of("field", "Active", "dataType", "BOOLEAN", "kind", "literal", "value", "false")), entry.get("removed"));
        assertEquals(
                List.of(Map.of("field", "Username", "dataType", "VARCHAR", "kind", "erased"),
                        Map.of("field", "Name", "dataType", "VARCHAR", "kind", "erased"),
                        Map.of("field", "Email", "dataType", "VARCHAR", "kind", "null")),
                entry.get("forget"), "a null value survives the parse: it is the erasure of the field");
    }

    @Test
    void oneSignalAloneIsKept() {
        Map<String, Object> entry = MembersSupport.build(IntentParser.parse(HEAD + """
                    members:
                      create: [snapshot]
                """), new IntentSettings())
                                                  .get(0);

        assertEquals("false", entry.get("createOnSignIn"));
        assertEquals("true", entry.get("createOnSnapshot"));
        assertEquals(List.of(), entry.get("removed"));
    }

    @Test
    void withoutTheKeyNothingIsEmitted() {
        IntentModel model = IntentParser.parse(HEAD);

        assertTrue(MembersSupport.build(model, new IntentSettings())
                                 .isEmpty());
        assertNull(model.getEntities()
                        .get(0)
                        .getMembers());
    }

    @Test
    void theKeyNeedsAnIdentity() {
        assertRefused("""
                name: staff
                entities:
                  - name: Employee
                    fields:
                      - { name: id, type: integer, primaryKey: true }
                      - { name: email, type: string, unique: true }
                    members:
                      create: [signIn]
                """, "entity [Employee] members needs identity:");
    }

    @Test
    void aRecordThatIsMadeNeedsAUniqueIdentity() {
        assertRefused("""
                name: staff
                entities:
                  - name: Employee
                    identity: email
                    fields:
                      - { name: id, type: integer, primaryKey: true }
                      - { name: email, type: string }
                    members:
                      create: [signIn]
                """, "entity [Employee] members makes a record per member, so its identity field [email] must declare unique: true");
    }

    @Test
    void anUnknownSignalIsRefused() {
        assertRefused(HEAD + """
                    members:
                      create: [login]
                """, "entity [Employee] members create lists [login] - the signals that make the record are signIn and snapshot");
    }

    @Test
    void theIdentityFieldIsTheKeyAndNeverSetOnCreateOrRemoval() {
        assertRefused(HEAD + """
                    members:
                      create: [signIn]
                      set: { username: "{email}" }
                """, "entity [Employee] members set [username] is the identity field");
        assertRefused(HEAD + """
                    members:
                      removed: { set: { username: x } }
                """, "entity [Employee] members removed set [username] is the identity field");
    }

    @Test
    void anErasureMustBlankTheIdentity() {
        assertRefused(HEAD + """
                    members:
                      forget: { set: { name: "{erased}" } }
                """, "entity [Employee] members forget set must name the identity field [username]");
    }

    @Test
    void aRequiredFieldIsNeverEmptied() {
        assertRefused(HEAD + """
                    members:
                      forget: { set: { username: null } }
                """, "entity [Employee] members forget set [username] is null, but the field is required");
    }

    @Test
    void factsAreReadOnlyByCreateAndIntoText() {
        assertRefused(HEAD + """
                    members:
                      create: [signIn]
                      set: { grade: "{name}" }
                """, "entity [Employee] members set [grade] reads a member fact into a [integer] field");
        assertRefused(HEAD + """
                    members:
                      removed: { set: { name: "{email}" } }
                """, "entity [Employee] members removed set [name] reads a member fact, which only a new record is made with");
        assertRefused(HEAD + """
                    members:
                      create: [signIn]
                      set: { name: "{phone}" }
                """, "entity [Employee] members set [name] reads [phone], which is not a member fact");
        assertRefused(HEAD + """
                    members:
                      create: [signIn]
                      set: { name: "Dr. {name}" }
                """, "entity [Employee] members set [name] is not a member fact");
    }

    @Test
    void erasedIsWrittenOnlyByForget() {
        assertRefused(HEAD + """
                    members:
                      removed: { set: { name: "{erased}" } }
                """, "entity [Employee] members removed set [name] is {erased}, which only forget: writes");
    }

    @Test
    void aLiteralIsOfTheFieldsType() {
        assertRefused(HEAD + """
                    members:
                      removed: { set: { active: maybe } }
                """, "entity [Employee] members removed set [active] is [maybe] on a boolean field");
        assertRefused(HEAD + """
                    members:
                      removed: { set: { grade: high } }
                """, "entity [Employee] members removed set [grade] is [high] on a whole-number field");
        assertRefused(HEAD + """
                    members:
                      removed: { set: { hired: "2026-01-01" } }
                """, "entity [Employee] members removed set [hired] is a [date] field");
    }

    @Test
    void aFieldThatDoesNotExistAndAnEmptyRemovalAreRefused() {
        assertRefused(HEAD + """
                    members:
                      create: [signIn]
                      set: { company: 1 }
                """, "entity [Employee] members set [company] is not a field of [Employee]");
        assertRefused(HEAD + """
                    members:
                      removed: { set: {} }
                """, "entity [Employee] members removed set names no field");
    }

    @Test
    void anUnknownKeyUnderMembersIsRefused() {
        IntentValidationException refused = assertThrows(IntentValidationException.class, () -> IntentParser.parse(HEAD + """
                    members:
                      create: [signIn]
                      delete: true
                """));

        assertTrue(refused.getIssues()
                          .stream()
                          .anyMatch(issue -> issue.contains("[delete]")),
                refused.getIssues()
                       .toString());
    }

    @Test
    void theValueKinds() {
        assertEquals(MembersSupport.Kind.NULL, MembersSupport.classify(null)
                                                             .kind());
        assertEquals(MembersSupport.Kind.ERASED, MembersSupport.classify(" {erased} ")
                                                               .kind());
        assertEquals(List.of("name", "email"), MembersSupport.classify("{ name | email }")
                                                             .facts());
        assertEquals("false", MembersSupport.classify(Boolean.FALSE)
                                            .text());
        assertFalse(MembersSupport.classify(List.of())
                                  .kind() != MembersSupport.Kind.INVALID);
    }

    private static void assertRefused(String yaml, String expected) {
        IntentValidationException refused = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(refused.getIssues()
                          .stream()
                          .anyMatch(issue -> issue.startsWith(expected)),
                "expected an issue starting [" + expected + "], got " + refused.getIssues());
    }
}
