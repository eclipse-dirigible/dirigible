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
import java.util.stream.Collectors;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.base.i18n.CatalogMessages;
import org.eclipse.dirigible.components.base.i18n.CatalogMessages.CatalogReader;
import org.eclipse.dirigible.components.ide.template.service.model.FormCatalogMigration.Field;
import org.eclipse.dirigible.components.problems.domain.Problem;
import org.eclipse.dirigible.components.problems.service.ProblemService;
import org.eclipse.dirigible.components.workspace.domain.File;
import org.eclipse.dirigible.components.workspace.domain.Folder;
import org.eclipse.dirigible.components.workspace.domain.Project;
import org.eclipse.dirigible.repository.api.IRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import com.google.gson.JsonParseException;

/**
 * Brings a model's catalogs in the other languages along with a Generate, and reports in the
 * Problems view what a person has to decide. Each Generate of the model file replaces its entries.
 * Where no Problems view is deployed - the headless generate (#7642) - the warnings are only
 * logged.
 * <ul>
 * <li>A form (#8786): its translations move to the keys the form now uses
 * ({@link FormCatalogMigration}); a key no element uses any more, and a field whose English text
 * changed since the last Generate, are reported.</li>
 * <li>Any other model (#9358): a check message the model now writes only in plural forms is
 * replaced by the platform's plural forms where the catalog still carries the platform's old text
 * ({@link ModelCatalogMigration}); one the project translated itself is reported. A translation
 * under the positional key a check had before it was keyed by what it is about follows the check to
 * its new key ({@link CheckKeyMigration}, #9492); one that cannot is reported.</li>
 * </ul>
 * A catalog that cannot be read - a translator's trailing comma - is left as it is and reported
 * (#9498): the English output does not depend on it, so the Generate still writes it.
 */
@Component
class CatalogReconciler {

    private static final Logger LOGGER = LoggerFactory.getLogger(CatalogReconciler.class);

    /** The Problems view category of a form's entries. */
    static final String FORM_PROBLEM_CATEGORY = "Form translations";

    /** The Problems view type of a form's entries: each concerns one form. */
    static final String FORM_PROBLEM_TYPE = "form";

    /** The Problems view category of a model's entries. */
    static final String MODEL_PROBLEM_CATEGORY = "Model translations";

    /** The Problems view type of a model's entries: each concerns one model file. */
    static final String MODEL_PROBLEM_TYPE = "model";

    private static final String PROBLEM_MODULE = "ide-template";

    private static final String PROBLEM_SOURCE = "CatalogReconciler";

    private static final String PROBLEM_PROGRAM = "Eclipse Dirigible";

    /** The language a model's catalog is generated in; every other one is written by a person. */
    private static final String DEFAULT_LOCALE = "en-US";

    private static final String CATALOGS_FOLDER = "i18n";

    /** A form's texts. */
    private static final String TEXTS_SECTION = "t";

    /** A model's check messages. */
    private static final String CHECKS_SECTION = ModelTranslations.CHECKS_CATALOG;

    /** The length of the Problems view's cause column. */
    private static final int PROBLEM_CAUSE_MAX = 1024;

    private final ObjectProvider<ProblemService> problemService;

    /** The platform's catalogs, as the registry serves them. */
    private final CatalogReader platform;

    CatalogReconciler(ObjectProvider<ProblemService> problemService, IRepository repository) {
        this.problemService = problemService;
        this.platform = (language, catalogKey) -> CatalogMessages.readRegistryCatalog(repository::getCollection, language, catalogKey);
    }

    /**
     * Reconciles the catalogs of a model file with the English catalog its Generate produced. Call it
     * before the generated files are written: the English catalog in the project is still the previous
     * one.
     *
     * @param projectObject the project
     * @param project the project name
     * @param path the project-relative path of the model file
     * @param generated the files the Generate is about to write
     * @return the catalogs in other languages to write as well - the ones that changed
     */
    List<GeneratedFile> reconcile(Project projectObject, String project, String path, List<GeneratedFile> generated) {
        String catalogPath = ModelTranslations.catalogPath(path);
        GeneratedFile english = generated.stream()
                                         .filter(file -> catalogPath.equals(file.path()))
                                         .findFirst()
                                         .orElse(null);
        if (english == null) {
            return List.of();
        }
        Map<String, Object> englishRoot = ModelJson.parseObject(english.content());
        if (englishRoot.size() != 1) {
            return List.of();
        }
        String prefix = englishRoot.keySet()
                                   .iterator()
                                   .next();
        String catalogName = catalogPath.substring(catalogPath.lastIndexOf('/') + 1);
        return path.endsWith(".form") ? reconcileForm(projectObject, project, path, catalogName, englishRoot, prefix)
                : reconcileModel(projectObject, project, path, catalogName, englishRoot, prefix);
    }

    private List<GeneratedFile> reconcileForm(Project projectObject, String project, String path, String catalogName,
            Map<String, Object> englishRoot, String prefix) {
        File model = projectObject.getFile(path);
        Map<String, Object> englishTranslations = section(englishRoot, prefix, TEXTS_SECTION);
        if (model == null || !model.exists() || englishTranslations == null) {
            return List.of();
        }
        Set<String> used = englishTranslations.keySet();
        List<Field> fields = FormCatalogMigration.fields(ModelJson.parseObject(content(model)));

        List<String> warnings = new ArrayList<>();
        List<GeneratedFile> migrated = new ArrayList<>();
        Map<String, Set<String>> localesByKey = new LinkedHashMap<>();
        for (Folder locale : otherLocales(projectObject)) {
            File catalog = locale.getFile(catalogName);
            if (catalog == null || !catalog.exists()) {
                continue;
            }
            String localePath = CATALOGS_FOLDER + "/" + locale.getName() + "/" + catalogName;
            Map<String, Object> root = readCatalog(catalog, localePath, warnings);
            Map<String, Object> translations = root == null ? null : section(root, prefix, TEXTS_SECTION);
            if (translations == null) {
                continue;
            }
            if (FormCatalogMigration.migrate(fields, translations, used)) {
                migrated.add(new GeneratedFile(null, localePath, JavaScriptJson.pretty(root)));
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

        String previousPath = ModelTranslations.catalogPath(path);
        File previous = projectObject.getFile(previousPath);
        Map<String, Object> previousRoot = previous != null && previous.exists() ? readCatalog(previous, previousPath, warnings) : null;
        if (previousRoot != null) {
            Map<String, Object> previousTranslations = section(previousRoot, prefix, TEXTS_SECTION);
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

        report("/" + project + "/" + path, FORM_PROBLEM_TYPE, FORM_PROBLEM_CATEGORY, warnings);
        return migrated;
    }

    private List<GeneratedFile> reconcileModel(Project projectObject, String project, String path, String catalogName,
            Map<String, Object> englishRoot, String prefix) {
        Map<String, Object> written = section(englishRoot, prefix, CHECKS_SECTION);
        if (written == null) {
            return List.of();
        }
        List<String> warnings = new ArrayList<>();
        List<GeneratedFile> migrated = new ArrayList<>();
        File previous = projectObject.getFile(ModelTranslations.catalogPath(path));
        Map<String, Object> previousChecks =
                previous != null && previous.exists() ? section(ModelJson.parseObject(content(previous)), prefix, CHECKS_SECTION) : null;
        for (Folder locale : otherLocales(projectObject)) {
            File catalog = locale.getFile(catalogName);
            if (catalog == null || !catalog.exists()) {
                continue;
            }
            String localePath = CATALOGS_FOLDER + "/" + locale.getName() + "/" + catalogName;
            Map<String, Object> root = readCatalog(catalog, localePath, warnings);
            Map<String, Object> checks = root == null ? null : section(root, prefix, CHECKS_SECTION);
            if (checks == null) {
                continue;
            }
            // First the keys a check had by its position (#9492), so the plural migration sees each
            // translation under the key the model writes now.
            CheckKeyMigration.Result moved = CheckKeyMigration.migrate(checks, previousChecks, written);
            for (String key : moved.kept()) {
                warnings.add("The " + locale.getName() + " catalog of the model keeps [checks." + key
                        + "], which no check of the model uses any more: the check's message is now under a key naming what the check is"
                        + " about. Translate that key, then remove this one.");
            }
            ModelCatalogMigration.Result result = ModelCatalogMigration.migrate(checks, written, locale.getName(), platform);
            if (moved.changed() || result.changed()) {
                migrated.add(new GeneratedFile(null, localePath, JavaScriptJson.pretty(root)));
            }
            result.unread()
                  .forEach((key, error) -> warnings.add("The platform's " + locale.getName() + " catalog cannot be read (" + error
                          + "), so [checks." + key + "] of " + localePath + " was not brought to its plural forms."));
            for (String key : result.kept()) {
                String forms = ModelCatalogMigration.pluralForms(key, written)
                                                    .stream()
                                                    .map(form -> "[checks." + form + "]")
                                                    .collect(Collectors.joining(" / "));
                warnings.add("The " + locale.getName() + " catalog of the model keeps [checks." + key + "], which the model now writes as "
                        + forms + ". Translate those, then remove the key: while it is there, its text is read for every count.");
            }
        }
        report("/" + project + "/" + path, MODEL_PROBLEM_TYPE, MODEL_PROBLEM_CATEGORY, warnings);
        return migrated;
    }

    /**
     * Reads a catalog of the project.
     *
     * @param catalog the catalog file
     * @param path its project-relative path, for the warning
     * @param warnings where an unreadable catalog is reported
     * @return the catalog, or {@code null} when it is not a JSON object
     */
    private static Map<String, Object> readCatalog(File catalog, String path, List<String> warnings) {
        try {
            return ModelJson.parseObject(content(catalog));
        } catch (JsonParseException e) {
            LOGGER.debug("The catalog [{}] cannot be read", LogSanitizer.sanitize(path), e);
            warnings.add(path + " cannot be read (" + ModelJson.parseError(e) + "); its translations were not checked.");
            return null;
        }
    }

    /** The project's locale folders other than the generated one. */
    private static List<Folder> otherLocales(Project projectObject) {
        Folder catalogs = projectObject.getFolder(CATALOGS_FOLDER);
        if (catalogs == null || !catalogs.exists()) {
            return List.of();
        }
        return catalogs.getFolders()
                       .stream()
                       .filter(locale -> !DEFAULT_LOCALE.equals(locale.getName()))
                       .toList();
    }

    private void report(String location, String type, String category, List<String> warnings) {
        for (String warning : warnings) {
            LOGGER.warn("{}: {}", LogSanitizer.sanitize(location), LogSanitizer.sanitize(warning));
        }
        ProblemService problems = problemService.getIfAvailable();
        if (problems == null) {
            return;
        }
        problems.deleteByLocationAndTypeAndCategory(location, type, category);
        for (String warning : warnings) {
            String cause = warning.length() > PROBLEM_CAUSE_MAX ? warning.substring(0, PROBLEM_CAUSE_MAX) : warning;
            problems.save(new Problem(location, type, "", "", cause, "", category, PROBLEM_MODULE, PROBLEM_SOURCE, PROBLEM_PROGRAM));
        }
    }

    /**
     * A section of a catalog under the model's prefix.
     *
     * @return the section, or {@code null} when the catalog has none
     */
    private static Map<String, Object> section(Map<String, Object> root, String prefix, String name) {
        Map<String, Object> catalog = asMap(root.get(prefix));
        return catalog == null ? null : asMap(catalog.get(name));
    }

    private static String content(File file) {
        return new String(file.getContent(), StandardCharsets.UTF_8);
    }
}
