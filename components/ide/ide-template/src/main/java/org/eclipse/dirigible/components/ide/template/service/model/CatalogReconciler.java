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
import java.util.Comparator;
import java.util.HashSet;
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
 * Problems view what a person has to decide. Each Generate of the model file that writes its
 * catalog replaces its entries, also when it has nothing to report. Where no Problems view is
 * deployed - the headless generate (#7642) - the warnings are only logged.
 * <ul>
 * <li>Every catalog in another language, over all its sections (#9490): the keys it has no
 * translation of, the keys it translates whose English text changed since the last Generate, and
 * the keys the English catalog no longer has ({@link CatalogComparison}).</li>
 * <li>A form (#8786): its translations move to the keys the form now uses
 * ({@link FormCatalogMigration}).</li>
 * <li>Any other model (#9358): a check message the model now writes only in plural forms is
 * replaced by the platform's plural forms where the catalog still carries the platform's old text
 * ({@link ModelCatalogMigration}); one the project translated itself is reported. A translation
 * under the positional key a check had before it was keyed by what it is about follows the check to
 * its new key ({@link CheckKeyMigration}, #9492); one that cannot is reported.</li>
 * <li>A catalog whose model file the project no longer has - a renamed model's (#9490).</li>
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

    /** The Problems view type of a catalog without its model: each concerns the project's catalogs. */
    static final String CATALOG_PROBLEM_TYPE = "catalog";

    /** The model files a Generate writes a catalog of, as their extensions read. */
    private static final List<String> MODEL_EXTENSIONS = List.of(".model", ".form", ".report");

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
            // A template that writes no catalog owns none of the entries: the DAO and REST templates run
            // on the same model file as the UI template that translates it.
            return List.of();
        }
        reportCatalogsWithoutModel(projectObject, project);
        boolean form = path.endsWith(".form");
        String location = "/" + project + "/" + path;
        String type = form ? FORM_PROBLEM_TYPE : MODEL_PROBLEM_TYPE;
        String category = form ? FORM_PROBLEM_CATEGORY : MODEL_PROBLEM_CATEGORY;
        Map<String, Object> englishRoot = ModelJson.parseObject(english.content());
        if (englishRoot.size() != 1) {
            report(location, type, category, List.of());
            return List.of();
        }
        String prefix = englishRoot.keySet()
                                   .iterator()
                                   .next();
        String catalogName = catalogPath.substring(catalogPath.lastIndexOf('/') + 1);
        List<String> warnings = new ArrayList<>();
        Map<String, Object> previousRoot = previousCatalog(projectObject, catalogPath, warnings);
        Map<String, String> previous = previousRoot == null ? Map.of() : CatalogComparison.texts(previousRoot.get(prefix));
        Map<String, Object> previousChecks = previousRoot == null ? null : section(previousRoot, prefix, CHECKS_SECTION);
        Map<String, String> englishTexts = CatalogComparison.texts(englishRoot.get(prefix));
        List<Field> fields = form ? formFields(projectObject, path) : List.of();

        List<GeneratedFile> migrated = new ArrayList<>();
        for (Folder locale : otherLocales(projectObject)) {
            File catalog = locale.getFile(catalogName);
            if (catalog == null || !catalog.exists()) {
                continue;
            }
            String localePath = CATALOGS_FOLDER + "/" + locale.getName() + "/" + catalogName;
            Map<String, Object> root = readCatalog(catalog, localePath, warnings);
            if (root == null) {
                continue;
            }
            if (asMap(root.get(prefix)) == null) {
                warnings.add(localePath + " has no [" + prefix + "] entry, the key the " + (form ? "form" : "model")
                        + "'s texts are read under, so none of its translations is used. If the " + (form ? "form" : "model")
                        + " was renamed, rename the catalog's top key to [" + prefix + "].");
                continue;
            }
            boolean changed = form ? migrateForm(fields, root, englishRoot, prefix)
                    : migrateModel(root, englishRoot, previousChecks, prefix, locale.getName(), localePath, warnings);
            if (changed) {
                migrated.add(new GeneratedFile(null, localePath, JavaScriptJson.pretty(root)));
            }
            CatalogComparison.Result comparison =
                    CatalogComparison.compare(previous, englishTexts, CatalogComparison.texts(root.get(prefix)));
            warnings.addAll(comparisonWarnings(localePath, form ? "form" : "model", comparison));
        }
        report(location, type, category, warnings);
        return migrated;
    }

    /**
     * The English catalog of the last Generate - the one still in the project.
     *
     * @return the catalog; {@code null} at the first Generate, or when the catalog cannot be read
     */
    private static Map<String, Object> previousCatalog(Project projectObject, String catalogPath, List<String> warnings) {
        File previous = projectObject.getFile(catalogPath);
        return previous != null && previous.exists() ? readCatalog(previous, catalogPath, warnings) : null;
    }

    /** The texts of the form's input controls, for the move to their id keys. */
    private static List<Field> formFields(Project projectObject, String path) {
        File model = projectObject.getFile(path);
        return model == null || !model.exists() ? List.of() : FormCatalogMigration.fields(ModelJson.parseObject(content(model)));
    }

    /**
     * Moves a form's translations from their old text keys to the input controls' keys (#8786).
     *
     * @return whether the catalog changed
     */
    private static boolean migrateForm(List<Field> fields, Map<String, Object> root, Map<String, Object> englishRoot, String prefix) {
        Map<String, Object> translations = section(root, prefix, TEXTS_SECTION);
        Map<String, Object> englishTranslations = section(englishRoot, prefix, TEXTS_SECTION);
        if (translations == null || englishTranslations == null) {
            return false;
        }
        return FormCatalogMigration.migrate(fields, translations, englishTranslations.keySet());
    }

    /**
     * Moves a model's check messages from the positional keys of its checks to the keys naming what
     * each check is about (#9492), then brings them to the plural forms the model now writes (#9358).
     *
     * @return whether the catalog changed
     */
    private boolean migrateModel(Map<String, Object> root, Map<String, Object> englishRoot, Map<String, Object> previousChecks,
            String prefix, String language, String localePath, List<String> warnings) {
        Map<String, Object> written = section(englishRoot, prefix, CHECKS_SECTION);
        Map<String, Object> checks = section(root, prefix, CHECKS_SECTION);
        if (written == null || checks == null) {
            return false;
        }
        // First the keys a check had by its position, so the plural migration sees each translation
        // under the key the model writes now.
        CheckKeyMigration.Result moved = CheckKeyMigration.migrate(checks, previousChecks, written);
        for (String key : moved.kept()) {
            warnings.add("The " + language + " catalog of the model keeps [checks." + key
                    + "], which no check of the model uses any more: the check's message is now under a key naming what the check is"
                    + " about. Translate that key, then remove this one.");
        }
        ModelCatalogMigration.Result result = ModelCatalogMigration.migrate(checks, written, language, platform);
        result.unread()
              .forEach((key, error) -> warnings.add("The platform's " + language + " catalog cannot be read (" + error + "), so [checks."
                      + key + "] of " + localePath + " was not brought to its plural forms."));
        for (String key : result.kept()) {
            String forms = ModelCatalogMigration.pluralForms(key, written)
                                                .stream()
                                                .map(form -> "[checks." + form + "]")
                                                .collect(Collectors.joining(" / "));
            warnings.add("The " + language + " catalog of the model keeps [checks." + key + "], which the model now writes as " + forms
                    + ". Translate those, then remove the key: while it is there, its text is read for every count.");
        }
        return moved.changed() || result.changed();
    }

    /**
     * One entry per kind of finding of a language's catalog, so many keys stay one line of the Problems
     * view. Each starts with its count, which survives the cause column's cut.
     */
    private static List<String> comparisonWarnings(String localePath, String owner, CatalogComparison.Result comparison) {
        List<String> warnings = new ArrayList<>();
        if (!comparison.untranslated()
                       .isEmpty()) {
            warnings.add(localePath + " has no translation of " + keys(comparison.untranslated()
                                                                                 .size())
                    + ", which read in English until translated: " + bracketed(comparison.untranslated()) + ".");
        }
        if (!comparison.changed()
                       .isEmpty()) {
            String changes = comparison.changed()
                                       .stream()
                                       .map(change -> "[" + change.key() + "] (\"" + change.before() + "\" -> \"" + change.after() + "\")")
                                       .collect(Collectors.joining(", "));
            warnings.add("The English text of " + keys(comparison.changed()
                                                                 .size())
                    + " changed since the last Generate; check the translation in " + localePath + ": " + changes + ".");
        }
        if (!comparison.orphaned()
                       .isEmpty()) {
            warnings.add(localePath + " keeps " + keys(comparison.orphaned()
                                                                 .size())
                    + " the " + owner + " no longer has: " + bracketed(comparison.orphaned())
                    + ". Move each translation to the key that replaced it, then remove the key.");
        }
        return warnings;
    }

    private static String keys(int count) {
        return count == 1 ? "1 key" : count + " keys";
    }

    private static String bracketed(List<String> keys) {
        return keys.stream()
                   .map(key -> "[" + key + "]")
                   .collect(Collectors.joining(", "));
    }

    /**
     * Reports the catalogs the project keeps for a model file it no longer has - a renamed model leaves
     * its catalogs behind under the old file name, and its translations are then read by nothing. Each
     * Generate that writes a catalog replaces the project's entries.
     */
    private void reportCatalogsWithoutModel(Project projectObject, String project) {
        Folder catalogs = projectObject.getFolder(CATALOGS_FOLDER);
        Map<String, List<String>> warnings = new LinkedHashMap<>();
        warnings.put(MODEL_PROBLEM_CATEGORY, new ArrayList<>());
        warnings.put(FORM_PROBLEM_CATEGORY, new ArrayList<>());
        if (catalogs != null && catalogs.exists()) {
            Set<String> fileNames = new HashSet<>();
            collectFileNames(projectObject, fileNames);
            for (Folder locale : byName(catalogs.getFolders())) {
                for (String catalogName : new TreeSet<>(locale.getResourcesNames())) {
                    String modelName = modelNameOf(catalogName);
                    if (modelName == null || fileNames.contains(modelName)) {
                        continue;
                    }
                    String localePath = CATALOGS_FOLDER + "/" + locale.getName() + "/" + catalogName;
                    String warning = DEFAULT_LOCALE.equals(locale.getName())
                            ? localePath + " was generated from " + modelName + ", which the project no longer has. Remove it."
                            : localePath + " has no model: the project has no " + modelName + ". If the model was renamed, rename this file"
                                    + " after it and its top key [" + ModelTranslations.catalogPrefix(modelName)
                                    + "] to the renamed model's.";
                    warnings.get(modelName.endsWith(".form") ? FORM_PROBLEM_CATEGORY : MODEL_PROBLEM_CATEGORY)
                            .add(warning);
                }
            }
        }
        String location = "/" + project + "/" + CATALOGS_FOLDER;
        warnings.forEach((category, entries) -> report(location, CATALOG_PROBLEM_TYPE, category, entries));
    }

    /**
     * The model file a catalog is generated from, by its name.
     *
     * @return the model file's name, or {@code null} when the catalog is not one a Generate writes
     */
    private static String modelNameOf(String catalogName) {
        if (!catalogName.endsWith(".json")) {
            return null;
        }
        String modelName = catalogName.substring(0, catalogName.length() - ".json".length());
        return MODEL_EXTENSIONS.stream()
                               .anyMatch(modelName::endsWith) ? modelName : null;
    }

    private static void collectFileNames(Folder folder, Set<String> fileNames) {
        fileNames.addAll(folder.getResourcesNames());
        for (Folder child : folder.getFolders()) {
            collectFileNames(child, fileNames);
        }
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
        return byName(catalogs.getFolders()).stream()
                                            .filter(locale -> !DEFAULT_LOCALE.equals(locale.getName()))
                                            .toList();
    }

    /** Folders in the order of their names, for a report that does not depend on the file system. */
    private static List<Folder> byName(List<Folder> folders) {
        return folders.stream()
                      .sorted(Comparator.comparing(Folder::getName))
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
