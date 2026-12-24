/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.ide.template.service.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.problems.domain.Problem;
import org.eclipse.dirigible.components.problems.service.ProblemService;
import org.eclipse.dirigible.components.workspace.domain.Project;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.repository.local.LocalRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;

/**
 * What a Generate reports about a model's and a form's catalogs in the other languages (#9490):
 * untranslated, changed and orphaned keys over every section, a catalog whose model is gone, and
 * entries that a later Generate with nothing to report clears.
 */
class CatalogReconcilerTest {

    private static final String PROJECT = "shop";

    private static final String PROJECT_PATH = "/users/admin/workspace/" + PROJECT;

    private static final String MODEL = "orders.model";

    private static final String MODEL_LOCATION = "/" + PROJECT + "/" + MODEL;

    private static final String ENGLISH = "i18n/en-US/orders.model.json";

    private static final String BULGARIAN = "i18n/bg-BG/orders.model.json";

    private static final String FORM = "leave.form";

    private static final String FORM_LOCATION = "/" + PROJECT + "/" + FORM;

    private static final String FORM_ENGLISH = "i18n/en-US/leave.form.json";

    private static final String FORM_BULGARIAN = "i18n/bg-BG/leave.form.json";

    private static final String CATALOGS_LOCATION = "/" + PROJECT + "/i18n";

    @TempDir
    Path root;

    private IRepository repository;

    private CatalogReconciler reconciler;

    /** The Problems view's entries, by location, type and category. */
    private final Map<String, List<String>> problems = new LinkedHashMap<>();

    @BeforeEach
    void setUp() {
        repository = new LocalRepository(root.toString(), true);
        ProblemService problemService = mock(ProblemService.class);
        doAnswer(invocation -> problems.remove(
                entry(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2)))).when(problemService)
                                                                                                        .deleteByLocationAndTypeAndCategory(
                                                                                                                anyString(), anyString(),
                                                                                                                anyString());
        doAnswer(invocation -> {
            Problem problem = invocation.getArgument(0);
            problems.computeIfAbsent(entry(problem.getLocation(), problem.getType(), problem.getCategory()), any -> new ArrayList<>())
                    .add(problem.getCause());
            return problem;
        }).when(problemService)
          .save(any(Problem.class));
        @SuppressWarnings("unchecked")
        ObjectProvider<ProblemService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(problemService);
        reconciler = new CatalogReconciler(provider, repository);
        write(MODEL, "{}");
    }

    @Test
    void a_new_key_of_any_section_without_a_translation_is_reported() {
        write(BULGARIAN, """
                {"orders-model": {"t": {"CUSTOMER": "Клиент"}}}
                """);

        generateModel("""
                {"orders-model": {"t": {"CUSTOMER": "Customer", "TOTAL": "Total"},
                                  "actionTexts": {"Invoice": {"description": "Bill the order"}}}}
                """);

        assertEquals(List.of("i18n/bg-BG/orders.model.json has no translation of 2 keys, which read in English until translated: "
                + "[t.TOTAL], [actionTexts.Invoice.description]."), modelProblems());
    }

    @Test
    void a_changed_english_text_of_a_translated_key_is_reported_with_both_texts() {
        write(ENGLISH, """
                {"orders-model": {"t": {"CUSTOMER": "Customer"}, "checks": {"total": "Total must be positive"}}}
                """);
        write(BULGARIAN, """
                {"orders-model": {"t": {"CUSTOMER": "Клиент"}, "checks": {"total": "Сумата трябва да е положителна"}}}
                """);

        generateModel("""
                {"orders-model": {"t": {"CUSTOMER": "Buyer"}, "checks": {"total": "Total must be above zero"}}}
                """);

        assertEquals(List.of("The English text of 2 keys changed since the last Generate; check the translation in "
                + "i18n/bg-BG/orders.model.json: [t.CUSTOMER] (\"Customer\" -> \"Buyer\"), "
                + "[checks.total] (\"Total must be positive\" -> \"Total must be above zero\")."), modelProblems());
    }

    @Test
    void a_key_the_english_catalog_no_longer_has_is_reported() {
        write(BULGARIAN, """
                {"orders-model": {"t": {"CLIENT": "Клиент"}, "banners": {"Order1": "Просрочена"}}}
                """);

        generateModel("""
                {"orders-model": {"t": {"CLIENT": "Client"}}}
                """);

        assertEquals(List.of("i18n/bg-BG/orders.model.json keeps 1 key the model no longer has: [banners.Order1]. "
                + "Move each translation to the key that replaced it, then remove the key."), modelProblems());
    }

    @Test
    void a_plural_key_counts_as_translated_when_one_of_its_forms_is() {
        write(BULGARIAN, """
                {"orders-model": {"checks": {"deleteReference_other": "{count} записа"}}}
                """);

        generateModel("""
                {"orders-model": {"checks": {"deleteReference_one": "{count} record", "deleteReference_other": "{count} records"}}}
                """);

        assertEquals(List.of(), modelProblems());
    }

    @Test
    void a_rerun_with_nothing_changed_reports_nothing_new() {
        String english = """
                {"orders-model": {"t": {"CUSTOMER": "Customer", "TOTAL": "Total"}}}
                """;
        write(BULGARIAN, """
                {"orders-model": {"t": {"CUSTOMER": "Клиент"}}}
                """);
        generateModel(english);
        List<String> first = modelProblems();
        write(ENGLISH, english);

        generateModel(english);

        assertEquals(1, first.size());
        assertEquals(first, modelProblems());
    }

    @Test
    void a_generate_with_nothing_to_report_clears_the_previous_entries() {
        write(BULGARIAN, """
                {"orders-model": {"t": {"CUSTOMER": "Клиент", "OLD": "Старо"}}}
                """);
        generateModel("""
                {"orders-model": {"t": {"CUSTOMER": "Customer"}}}
                """);
        assertEquals(1, modelProblems().size());
        write(BULGARIAN, """
                {"orders-model": {"t": {"CUSTOMER": "Клиент"}}}
                """);

        generateModel("""
                {"orders-model": {"t": {"CUSTOMER": "Customer"}}}
                """);

        assertEquals(List.of(), modelProblems());
    }

    @Test
    void a_catalog_under_another_top_key_is_reported_as_unused() {
        write(BULGARIAN, """
                {"sales-model": {"t": {"CUSTOMER": "Клиент"}}}
                """);

        generateModel("""
                {"orders-model": {"t": {"CUSTOMER": "Customer"}}}
                """);

        List<String> reported = modelProblems();
        assertEquals(1, reported.size());
        assertTrue(reported.get(0)
                           .startsWith("i18n/bg-BG/orders.model.json has no [orders-model] entry"),
                reported.toString());
    }

    @Test
    void the_catalogs_of_a_renamed_model_are_reported() {
        write("i18n/bg-BG/sales.model.json", """
                {"sales-model": {"t": {"CUSTOMER": "Клиент"}}}
                """);
        write("i18n/en-US/sales.model.json", """
                {"sales-model": {"t": {"CUSTOMER": "Customer"}}}
                """);
        write("i18n/bg-BG/messages.json", """
                {"messages": {"hello": "Здравей"}}
                """);

        generateModel("""
                {"orders-model": {"t": {"CUSTOMER": "Customer"}}}
                """);

        assertEquals(
                List.of("i18n/bg-BG/sales.model.json has no model: the project has no sales.model. If the model was renamed, "
                        + "rename this file after it and its top key [sales-model] to the renamed model's.",
                        "i18n/en-US/sales.model.json was generated from sales.model, which the project no longer has. Remove it."),
                problems.get(entry(CATALOGS_LOCATION, CatalogReconciler.CATALOG_PROBLEM_TYPE, CatalogReconciler.MODEL_PROBLEM_CATEGORY)));
        write("sales.model", "{}");

        generateModel("""
                {"orders-model": {"t": {"CUSTOMER": "Customer"}}}
                """);

        assertEquals(null,
                problems.get(entry(CATALOGS_LOCATION, CatalogReconciler.CATALOG_PROBLEM_TYPE, CatalogReconciler.MODEL_PROBLEM_CATEGORY)));
    }

    @Test
    void a_form_reports_a_new_key_a_changed_help_line_and_an_orphaned_key() {
        write(FORM, """
                {"form": [{"controlId": "input-textfield", "id": "requesterId", "label": "Requester"}]}
                """);
        write(FORM_ENGLISH, """
                {"leave-form": {"t": {"requesterId": "Requester", "requesterId_help": "Who asks for the leave"}}}
                """);
        write(FORM_BULGARIAN, """
                {"leave-form": {"t": {"requesterId": "Заявител", "requesterId_help": "Кой иска отпуск", "Confirm": "Потвърди"}}}
                """);

        generateForm("""
                {"leave-form": {"t": {"requesterId": "Requester", "requesterId_help": "Who applies for the leave", "Approve": "Approve"}}}
                """);

        assertEquals(
                List.of("i18n/bg-BG/leave.form.json has no translation of 1 key, which read in English until translated: [t.Approve].",
                        "The English text of 1 key changed since the last Generate; check the translation in i18n/bg-BG/leave.form.json: "
                                + "[t.requesterId_help] (\"Who asks for the leave\" -> \"Who applies for the leave\").",
                        "i18n/bg-BG/leave.form.json keeps 1 key the form no longer has: [t.Confirm]. "
                                + "Move each translation to the key that replaced it, then remove the key."),
                problems.get(entry(FORM_LOCATION, CatalogReconciler.FORM_PROBLEM_TYPE, CatalogReconciler.FORM_PROBLEM_CATEGORY)));
    }

    @Test
    void a_form_translation_still_under_its_text_key_moves_to_the_field_key_before_the_comparison() {
        write(FORM, """
                {"form": [{"controlId": "input-textfield", "id": "requesterId", "label": "Requester"}]}
                """);
        write(FORM_BULGARIAN, """
                {"leave-form": {"t": {"Requester": "Заявител"}}}
                """);

        List<GeneratedFile> migrated = generateForm("""
                {"leave-form": {"t": {"requesterId": "Requester"}}}
                """);

        assertEquals(1, migrated.size());
        assertTrue(migrated.get(0)
                           .content()
                           .contains("\"requesterId\": \"Заявител\""),
                migrated.get(0)
                        .content());
        assertEquals(null,
                problems.get(entry(FORM_LOCATION, CatalogReconciler.FORM_PROBLEM_TYPE, CatalogReconciler.FORM_PROBLEM_CATEGORY)));
    }

    private void generateModel(String english) {
        reconciler.reconcile(project(), PROJECT, MODEL, List.of(new GeneratedFile(null, ENGLISH, english)));
    }

    private List<GeneratedFile> generateForm(String english) {
        return reconciler.reconcile(project(), PROJECT, FORM, List.of(new GeneratedFile(null, FORM_ENGLISH, english)));
    }

    private List<String> modelProblems() {
        List<String> reported =
                problems.get(entry(MODEL_LOCATION, CatalogReconciler.MODEL_PROBLEM_TYPE, CatalogReconciler.MODEL_PROBLEM_CATEGORY));
        return reported == null ? List.of() : reported;
    }

    private Project project() {
        return new Project(repository.getCollection(PROJECT_PATH));
    }

    private void write(String path, String content) {
        IResource resource = repository.getResource(PROJECT_PATH + "/" + path);
        if (resource.exists()) {
            resource.setContent(content.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(PROJECT_PATH + "/" + path, content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String entry(String location, String type, String category) {
        return location + "|" + type + "|" + category;
    }
}
