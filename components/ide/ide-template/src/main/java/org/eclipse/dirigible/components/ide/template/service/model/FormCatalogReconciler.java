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

import static org.eclipse.dirigible.components.ide.template.service.model.ModelValues.asMap;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.ide.template.service.model.FormCatalogMigration.Field;
import org.eclipse.dirigible.components.problems.domain.Problem;
import org.eclipse.dirigible.components.problems.service.ProblemService;
import org.eclipse.dirigible.components.workspace.domain.File;
import org.eclipse.dirigible.components.workspace.domain.Folder;
import org.eclipse.dirigible.components.workspace.domain.Project;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Brings a form's catalogs in the other languages along with a Generate (#8786): moves their
 * translations to the keys the form now uses ({@link FormCatalogMigration}), and reports in the
 * Problems view what a person has to decide - a key no element uses any more, and a field whose
 * English text changed since the last Generate. Each Generate of the form replaces its entries.
 * Where no Problems view is deployed - the headless generate (#7642) - the warnings are only
 * logged.
 */
@Component
class FormCatalogReconciler {

    private static final Logger LOGGER = LoggerFactory.getLogger(FormCatalogReconciler.class);

    /** The Problems view category of the entries. */
    static final String PROBLEM_CATEGORY = "Form translations";

    /** The Problems view type of the entries: each concerns one form. */
    static final String PROBLEM_TYPE = "form";

    private static final String PROBLEM_MODULE = "ide-template";

    private static final String PROBLEM_SOURCE = "FormCatalogReconciler";

    private static final String PROBLEM_PROGRAM = "Eclipse Dirigible";

    /** The language the form's catalog is generated in; every other one is written by a person. */
    private static final String DEFAULT_LOCALE = "en-US";

    private static final String CATALOGS_FOLDER = "i18n";

    /** The length of the Problems view's cause column. */
    private static final int PROBLEM_CAUSE_MAX = 1024;

    private final ObjectProvider<ProblemService> problemService;

    FormCatalogReconciler(ObjectProvider<ProblemService> problemService) {
        this.problemService = problemService;
    }

    /**
     * Reconciles the catalogs of a form with the English catalog its Generate produced. Call it before
     * the generated files are written: the English catalog in the project is still the previous one.
     *
     * @param projectObject the project
     * @param project the project name
     * @param path the project-relative path of the model file
     * @param generated the files the Generate is about to write
     * @return the catalogs in other languages to write as well - the ones whose translations moved
     */
    List<GeneratedFile> reconcile(Project projectObject, String project, String path, List<GeneratedFile> generated) {
        if (!path.endsWith(".form")) {
            return List.of();
        }
        String catalogPath = ModelTranslations.catalogPath(path);
        GeneratedFile english = generated.stream()
                                         .filter(file -> catalogPath.equals(file.path()))
                                         .findFirst()
                                         .orElse(null);
        File model = projectObject.getFile(path);
        if (english == null || model == null || !model.exists()) {
            return List.of();
        }
        Map<String, Object> englishRoot = ModelJson.parseObject(english.content());
        if (englishRoot.size() != 1) {
            return List.of();
        }
        String prefix = englishRoot.keySet()
                                   .iterator()
                                   .next();
        Map<String, Object> englishTranslations = translations(englishRoot, prefix);
        if (englishTranslations == null) {
            return List.of();
        }
        Set<String> used = englishTranslations.keySet();
        List<Field> fields = FormCatalogMigration.fields(ModelJson.parseObject(content(model)));

        List<String> warnings = new ArrayList<>();
        List<GeneratedFile> migrated = new ArrayList<>();
        Map<String, Set<String>> localesByKey = new LinkedHashMap<>();
        String catalogName = catalogPath.substring(catalogPath.lastIndexOf('/') + 1);
        Folder catalogs = projectObject.getFolder(CATALOGS_FOLDER);
        if (catalogs != null && catalogs.exists()) {
            for (Folder locale : catalogs.getFolders()) {
                File catalog = DEFAULT_LOCALE.equals(locale.getName()) ? null : locale.getFile(catalogName);
                if (catalog == null || !catalog.exists()) {
                    continue;
                }
                Map<String, Object> root = ModelJson.parseObject(content(catalog));
                Map<String, Object> translations = translations(root, prefix);
                if (translations == null) {
                    continue;
                }
                if (FormCatalogMigration.migrate(fields, translations, used)) {
                    migrated.add(new GeneratedFile(null, CATALOGS_FOLDER + "/" + locale.getName() + "/" + catalogName,
                            JavaScriptJson.pretty(root)));
                }
                for (String key : FormCatalogMigration.unusedKeys(translations, used)) {
                    warnings.add("The " + locale.getName() + " catalog of the form keeps [t." + key
                            + "], which no element of the form uses any more. Translate the element's new text, then remove the key.");
                }
                for (String key : translations.keySet()) {
                    localesByKey.computeIfAbsent(key, any -> new TreeSet<>())
                                .add(locale.getName());
                }
            }
        }

        File previous = projectObject.getFile(catalogPath);
        if (previous != null && previous.exists()) {
            Map<String, Object> previousTranslations = translations(ModelJson.parseObject(content(previous)), prefix);
            List<Map.Entry<Field, String>> changes =
                    previousTranslations == null ? List.of() : FormCatalogMigration.changedTexts(fields, previousTranslations);
            for (Map.Entry<Field, String> change : changes) {
                Field field = change.getKey();
                Set<String> locales = localesByKey.get(field.key());
                if (locales != null) {
                    warnings.add("The text of [" + field.controlId() + "] changed (\"" + change.getValue() + "\" -> \"" + field.text()
                            + "\"). Check its " + String.join(", ", locales) + " translation.");
                }
            }
        }

        report("/" + project + "/" + path, warnings);
        return migrated;
    }

    private void report(String location, List<String> warnings) {
        for (String warning : warnings) {
            LOGGER.warn("{}: {}", LogSanitizer.sanitize(location), LogSanitizer.sanitize(warning));
        }
        ProblemService problems = problemService.getIfAvailable();
        if (problems == null) {
            return;
        }
        problems.deleteByLocationAndTypeAndCategory(location, PROBLEM_TYPE, PROBLEM_CATEGORY);
        for (String warning : warnings) {
            String cause = warning.length() > PROBLEM_CAUSE_MAX ? warning.substring(0, PROBLEM_CAUSE_MAX) : warning;
            problems.save(new Problem(location, PROBLEM_TYPE, "", "", cause, "", PROBLEM_CATEGORY, PROBLEM_MODULE, PROBLEM_SOURCE,
                    PROBLEM_PROGRAM));
        }
    }

    /**
     * The {@code t} section of a catalog under the form's prefix.
     *
     * @return the section, or {@code null} when the catalog has none
     */
    private static Map<String, Object> translations(Map<String, Object> root, String prefix) {
        Map<String, Object> catalog = asMap(root.get(prefix));
        return catalog == null ? null : asMap(catalog.get("t"));
    }

    private static String content(File file) {
        return new String(file.getContent(), StandardCharsets.UTF_8);
    }
}
