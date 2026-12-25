/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.api;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

/**
 * A form's field labels are keyed by the field's id, not by their text (#8786), driven through the
 * Generate the form builder calls: a Bulgarian catalog written for the old text keys moves to the
 * field keys at the first Generate, a key no element uses is reported in the Problems view, and a
 * renamed label keeps its translation and is reported for a check (#9490: key by key over the
 * catalog).
 */
// One Dirigible boot for the whole class: the test drives one project through its Generates.
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class FormTranslationKeysIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";

    private static final String PROJECT = "form-keys-it";

    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;

    private static final String FORM = "leave.form";

    private static final String TEMPLATE = "template-form-builder-harmonia/template/template.js";

    private static final String PROBLEMS = "/services/ide/problems";

    private static final String BULGARIAN = "i18n/bg-BG/leave.form.json";

    /** A header, two fields reading "Requester" (the first with an error message) and a button. */
    private static final String FORM_TEMPLATE = """
            {"metadata": {}, "feeds": [], "scripts": [], "code": "",
             "form": [
              {"controlId": "header", "groupId": "fb-display", "label": "Leave request", "headerSize": 2},
              {"controlId": "input-textfield", "groupId": "fb-controls", "id": "requesterId", "label": "%s", "type": "text",
               "model": "requester", "required": false, "errorMessage": "Incorrect input"},
              {"controlId": "input-textfield", "groupId": "fb-controls", "id": "approverId", "label": "Requester", "type": "text",
               "model": "approver", "required": false},
              {"controlId": "button", "groupId": "fb-controls", "label": "Approve", "type": "positive", "isSubmit": true}
             ]}
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void a_bulgarian_catalog_moves_to_the_field_keys_and_keeps_a_renamed_label() {
        write(FORM, FORM_TEMPLATE.formatted("Requester"));
        // the Bulgarian catalog as it was written for the text keys, with a key no element uses
        write(BULGARIAN, """
                {"leave-form": {"t": {"Requester": "Заявител", "Incorrectinput": "Грешна стойност",
                                      "Approve": "Одобри", "Leaverequest": "Заявка за отпуск", "Confirm": "Потвърди"}}}
                """);

        generate();

        Map<String, Object> bulgarian = translations(BULGARIAN);
        assertEquals("Заявител", bulgarian.get("requesterId"), "the field's translation moves to its key");
        assertEquals("Заявител", bulgarian.get("approverId"), "so does the other field that read the old label");
        assertEquals("Грешна стойност", bulgarian.get("requesterId_error"));
        assertEquals("Одобри", bulgarian.get("Approve"), "a button keeps its text key");
        assertFalse(bulgarian.containsKey("Requester"), "the old text key is gone once nothing uses it");
        Map<String, Object> english = translations("i18n/en-US/leave.form.json");
        assertEquals("Requester", english.get("requesterId"));
        assertTrue(content("gen/leave/forms/leave/index.html").contains("leave-form.t.requesterId', 'Requester')"),
                "the generated form asks for the field key");
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(PROBLEMS)
                                                 .then()
                                                 .statusCode(200)
                                                 .body(entries() + ".cause", hasItem(containsString("[t.Confirm]"))));

        // the label is renamed: its translation stays, and the change is reported for a check
        write(FORM, FORM_TEMPLATE.formatted("Applicant"));

        generate();

        assertEquals("Заявител", translations(BULGARIAN).get("requesterId"));
        assertEquals("Applicant", translations("i18n/en-US/leave.form.json").get("requesterId"));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(PROBLEMS)
                                                 .then()
                                                 .statusCode(200)
                                                 .body(entries() + ".cause",
                                                         hasItem(containsString("[t.requesterId] (\"Requester\" -> \"Applicant\")"))));
    }

    private void generate() {
        String payload = "{\"template\":\"" + TEMPLATE + "\",\"parameters\":{}}";
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(payload)
                                                 .when()
                                                 .post("/services/ide/generate/model/" + WORKSPACE + "/" + PROJECT + "?path=" + FORM)
                                                 .then()
                                                 .statusCode(201));
    }

    /** A GPath selecting the form's entries out of the Problems view's list. */
    private static String entries() {
        return "findAll { it.category == 'Form translations' && it.location == '/" + PROJECT + "/" + FORM + "' }";
    }

    private Map<String, Object> translations(String path) {
        Map<String, Map<String, Map<String, Object>>> root =
                new Gson().fromJson(content(path), new TypeToken<Map<String, Map<String, Map<String, Object>>>>() {}.getType());
        return root.get("leave-form")
                   .get("t");
    }

    private void write(String path, String content) {
        IResource resource = repository.getResource(PROJECT_PATH + "/" + path);
        if (resource.exists()) {
            resource.setContent(content.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(PROJECT_PATH + "/" + path, content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private String content(String path) {
        return new String(repository.getResource(PROJECT_PATH + "/" + path)
                                    .getContent(),
                StandardCharsets.UTF_8);
    }
}
