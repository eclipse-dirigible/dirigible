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

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.ide.template.domain.GenerationTemplateMetadata;
import org.eclipse.dirigible.components.ide.template.domain.GenerationTemplateMetadataSource;
import org.eclipse.dirigible.components.ide.template.service.TemplateDescriptors;
import org.eclipse.dirigible.components.workspace.domain.File;
import org.eclipse.dirigible.components.workspace.domain.Folder;
import org.eclipse.dirigible.components.workspace.domain.Project;
import org.eclipse.dirigible.components.workspace.domain.Workspace;
import org.eclipse.dirigible.components.ide.workspace.service.PublisherService;
import org.eclipse.dirigible.components.ide.workspace.service.WorkspaceService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.eclipse.dirigible.components.ide.template.service.model.ModelValues.asMap;
import static org.eclipse.dirigible.components.ide.template.service.model.ModelValues.asMaps;
import static org.eclipse.dirigible.components.ide.template.service.model.ModelValues.str;

/**
 * Generates a project's artefacts from one of its model files.
 *
 * <p>
 * The pipeline is: read the model, fold in the entity extensions other projects contribute to it,
 * render the template's sources, clear the generation folders this run writes into, write the
 * files, record what it was generated with, and publish. It is the Java counterpart of the
 * generation endpoint the browser has been calling, and it renders in-process rather than one HTTP
 * round trip per source file.
 */
@Component
public class ModelGenerationService {

    /** The Constant logger. */
    private static final Logger logger = LoggerFactory.getLogger(ModelGenerationService.class);

    /** The folder every generation writes into. */
    private static final String GENERATION_FOLDER = "gen";

    /**
     * The extension of the descriptor recording what a model was generated with. It is appended to the
     * model file's whole name - {@code myapp.model.gen}, {@code myapp.glue.gen} - so that every
     * generation of a project keeps its own record. Naming it after the base name alone made two model
     * files of one project that differ only in extension write the same descriptor, and the surviving
     * file described only the generation that ran last (#7057).
     */
    private static final String DESCRIPTOR_EXTENSION = ".gen";

    /** The workspace service. */
    private final WorkspaceService workspaceService;

    /** The publisher service. */
    private final PublisherService publisherService;

    /** The generator. */
    private final ModelGenerator modelGenerator;

    /** The per-generation consumed-attributes manifest. */
    private final ConsumedAttributesAudit consumedAttributesAudit;

    /** The template descriptors. */
    private final TemplateDescriptors templateDescriptors;

    /** Brings a model file's catalogs in the other languages along with its Generate. */
    private final CatalogReconciler catalogReconciler;

    /**
     * Instantiates a new model generation service.
     *
     * @param workspaceService the workspace service
     * @param publisherService the publisher service
     * @param modelGenerator the model generator
     * @param consumedAttributesAudit the consumed-attributes manifest
     * @param templateDescriptors the template descriptors
     * @param catalogReconciler the catalogs' reconciler
     */
    ModelGenerationService(WorkspaceService workspaceService, PublisherService publisherService, ModelGenerator modelGenerator,
            ConsumedAttributesAudit consumedAttributesAudit, TemplateDescriptors templateDescriptors, CatalogReconciler catalogReconciler) {
        this.workspaceService = workspaceService;
        this.publisherService = publisherService;
        this.modelGenerator = modelGenerator;
        this.consumedAttributesAudit = consumedAttributesAudit;
        this.templateDescriptors = templateDescriptors;
        this.catalogReconciler = catalogReconciler;
    }

    /**
     * Tests whether a template id names a template the platform no longer ships - one of the AngularJS
     * and TypeScript application stacks a project generated before 14.16.0 still records.
     *
     * @param templateId the template's module path
     * @return true when it was retired
     */
    public boolean isRetired(String templateId) {
        return RetiredTemplates.isRetired(templateId);
    }

    /**
     * The Java template that replaces a retired one, for a project to be regenerated with.
     *
     * @param templateId the retired template's module path
     * @return its successor, or empty when it has none
     */
    public Optional<String> successorOf(String templateId) {
        return RetiredTemplates.successorOf(templateId);
    }

    /**
     * Renders everything a generation would write, without writing any of it - the rendered files plus
     * the descriptor recording what the model was generated with.
     *
     * @param workspace the workspace name
     * @param project the project name
     * @param path the project-relative path of the model file
     * @param templateId the template's module path
     * @param parameters the generation parameters from the request, mutated with the derived ones
     * @return the files a generation would write
     * @throws IOException when the model or a template is missing, or rendering fails
     */
    public List<GeneratedFile> render(String workspace, String project, String path, String templateId, Map<String, Object> parameters)
            throws IOException {
        List<GeneratedFile> files = new ArrayList<>(renderSources(workspace, project, path, templateId, parameters));
        files.add(new GeneratedFile(null, path + DESCRIPTOR_EXTENSION, JavaScriptJson.pretty(parameters)));
        return files;
    }

    /**
     * Renders a template's sources.
     *
     * @param workspace the workspace name
     * @param project the project name
     * @param path the project-relative path of the model file
     * @param templateId the template's module path
     * @param parameters the generation parameters from the request, mutated with the derived ones
     * @return the rendered files
     * @throws IOException when the model or a template is missing, or rendering fails
     */
    private List<GeneratedFile> renderSources(String workspace, String project, String path, String templateId,
            Map<String, Object> parameters) throws IOException {
        Workspace workspaceObject = requireWorkspace(workspace);
        Project projectObject = requireProject(workspaceObject, workspace, project);
        String modelText = augmentWithExtensions(readModel(projectObject, workspace, project, path), workspaceObject, project);

        addStandardParameters(parameters, workspace, project, path, templateId);
        // The descriptor is read before the parameters are derived: a script descriptor in a user
        // project may assemble its source list from the request's parameters, never from the derived
        // ones.
        GenerationTemplateMetadata metadata = readDescriptor(templateId, parameters);
        List<GenerationTemplateMetadataSource> sources = metadata.getSources();
        ModelTemplateAdapters.PreparedModel prepared =
                ModelTemplateAdapters.prepare(templateId, metadata.getModel(), modelText, parameters);
        List<GeneratedFile> rendered = prepared.entityShaped() ? modelGenerator.generateFiles(prepared.model(), parameters, sources)
                : modelGenerator.generateGeneric(prepared.model(), parameters, sources);
        return keepExisting(projectObject, rendered, sources);
    }

    /**
     * Keeps the files a source declaring {@code "overwrite": false} would replace: such a file is
     * rendered only for a project that does not have it yet, or has it blank, and otherwise carries the
     * content the project already has.
     *
     * @param projectObject the project
     * @param rendered the rendered files
     * @param sources the template sources they were rendered from
     * @return the files to write
     */
    static List<GeneratedFile> keepExisting(Project projectObject, List<GeneratedFile> rendered,
            List<GenerationTemplateMetadataSource> sources) {
        Set<String> kept = new LinkedHashSet<>();
        for (GenerationTemplateMetadataSource source : sources) {
            if (!source.isOverwrite()) {
                kept.add(source.getLocation());
            }
        }
        if (kept.isEmpty()) {
            return rendered;
        }
        List<GeneratedFile> files = new ArrayList<>(rendered.size());
        for (GeneratedFile file : rendered) {
            File existing = kept.contains(file.location()) ? projectObject.getFile(file.path()) : null;
            String existingContent =
                    existing != null && existing.exists() ? new String(existing.getContent(), StandardCharsets.UTF_8) : null;
            files.add(existingContent == null || existingContent.isBlank() ? file
                    : new GeneratedFile(file.location(), file.path(), existingContent));
        }
        return files;
    }

    /**
     * The per-generation consumed-attributes manifest for one model file: the attributes it sets that
     * neither the template nor the generation stages read (dirigible #6543).
     *
     * <p>
     * Run alongside a generation rather than inside it: an unread attribute costs the generated code a
     * feature, not the generation its result, so it is reported and never thrown. The model text and
     * the template sources are read exactly as {@link #render} reads them - the extensions folded in,
     * the descriptor consulted with the request's parameters - so what is audited is what was generated
     * from.
     *
     * @param workspace the workspace name
     * @param project the project name
     * @param path the project-relative path of the model file
     * @param templateId the template's module path
     * @param parameters the generation parameters from the request; not mutated
     * @return one warning per unclaimed attribute, empty when everything the model sets is claimed
     * @throws IOException when the model is missing
     */
    public List<String> auditConsumedAttributes(String workspace, String project, String path, String templateId,
            Map<String, Object> parameters) throws IOException {
        Workspace workspaceObject = requireWorkspace(workspace);
        Project projectObject = requireProject(workspaceObject, workspace, project);
        String modelText = augmentWithExtensions(readModel(projectObject, workspace, project, path), workspaceObject, project);
        // A copy, and the standard parameters added before the descriptor is read: the order render()
        // uses, so a script descriptor assembles the same source list here as it did there.
        Map<String, Object> descriptorParameters = parameters == null ? new LinkedHashMap<>() : new LinkedHashMap<>(parameters);
        addStandardParameters(descriptorParameters, workspace, project, path, templateId);
        return consumedAttributesAudit.audit(path, modelText, templateId, descriptorParameters);
    }

    /**
     * Renders a template against a model file and writes the result into the project, then publishes
     * it.
     *
     * @param workspace the workspace name
     * @param project the project name
     * @param path the project-relative path of the model file
     * @param templateId the template's module path
     * @param parameters the generation parameters from the request
     * @return the written files
     * @throws IOException when the model or a template is missing, or rendering fails
     */
    public List<File> generate(String workspace, String project, String path, String templateId, Map<String, Object> parameters)
            throws IOException {
        return generate(workspace, project, path, templateId, parameters, new GenerationPass());
    }

    /**
     * Renders a template against a model file as part of a pass that runs several, and records in the
     * pass where it wrote.
     *
     * @param workspace the workspace name
     * @param project the project name
     * @param path the project-relative path of the model file
     * @param templateId the template's module path
     * @param parameters the generation parameters from the request
     * @param pass the pass this generation belongs to
     * @return the written files
     * @throws IOException when the model or a template is missing, or rendering fails
     */
    public List<File> generate(String workspace, String project, String path, String templateId, Map<String, Object> parameters,
            GenerationPass pass) throws IOException {
        Map<String, Object> effectiveParameters = parameters == null ? new LinkedHashMap<>() : parameters;
        List<GeneratedFile> generated = render(workspace, project, path, templateId, effectiveParameters);

        Workspace workspaceObject = requireWorkspace(workspace);
        Project projectObject = requireProject(workspaceObject, workspace, project);
        // Before anything is written: the reconciler compares with the English catalog the previous
        // Generate wrote.
        List<GeneratedFile> catalogs = catalogReconciler.reconcile(projectObject, project, path, generated);
        Set<String> subfolders = generationSubfolders(generated);
        clearGenerationFolders(projectObject, project, subfolders);
        pass.wrote(subfolders);
        removeRetiredOutputs(projectObject, project, ModelTemplateAdapters.retiredOutputs(templateId, effectiveParameters));

        List<File> written = writeAll(projectObject, generated, catalogs);
        removeRetiredDescriptor(projectObject, project, path);
        publisherService.publish(workspace, project, "");
        return written;
    }

    /**
     * Renders a further template - one a project lists beside the template its model is generated with
     * - and writes the result into the project, then publishes it (#9892).
     *
     * <p>
     * It adds to what the pass already wrote: a generation subfolder the pass wrote into is not
     * cleared, and the model's {@code .gen} descriptor, which records the template the editors
     * regenerate the model with, is left as that template wrote it.
     *
     * @param workspace the workspace name
     * @param project the project name
     * @param path the project-relative path of the model file
     * @param templateId the template's module path
     * @param parameters the generation parameters
     * @param pass the pass this generation belongs to
     * @return the written files
     * @throws IOException when the model or a template is missing, or rendering fails
     */
    public List<File> generateFurther(String workspace, String project, String path, String templateId, Map<String, Object> parameters,
            GenerationPass pass) throws IOException {
        Map<String, Object> effectiveParameters = parameters == null ? new LinkedHashMap<>() : parameters;
        List<GeneratedFile> generated = renderSources(workspace, project, path, templateId, effectiveParameters);

        Project projectObject = requireProject(requireWorkspace(workspace), workspace, project);
        List<GeneratedFile> catalogs = catalogReconciler.reconcile(projectObject, project, path, generated);
        Set<String> subfolders = generationSubfolders(generated);
        clearGenerationFolders(projectObject, project, pass.clearable(subfolders));
        pass.wrote(subfolders);
        List<File> written = writeAll(projectObject, generated, catalogs);
        publisherService.publish(workspace, project, "");
        return written;
    }

    private static List<File> writeAll(Project projectObject, List<GeneratedFile> generated, List<GeneratedFile> catalogs) {
        List<File> written = new ArrayList<>(generated.size() + catalogs.size());
        for (GeneratedFile file : generated) {
            written.add(write(projectObject, file.path(), file.content()));
        }
        for (GeneratedFile catalog : catalogs) {
            written.add(write(projectObject, catalog.path(), catalog.content()));
        }
        return written;
    }

    /**
     * The base-name descriptor of a model file, the form a project generated before #7057 carries -
     * {@code myapp.gen} beside {@code myapp.model}.
     *
     * @param path the project-relative path of the model file
     * @return the legacy descriptor's path, or {@code null} when the model file has no extension
     */
    static String legacyDescriptorPath(String path) {
        int dot = path.lastIndexOf('.');
        return dot > path.lastIndexOf('/') + 1 ? path.substring(0, dot) + DESCRIPTOR_EXTENSION : null;
    }

    /**
     * Removes the legacy descriptor of a model file when it records a retired template.
     *
     * <p>
     * The generation that just ran wrote the model's own descriptor; a legacy one beside it that names
     * a retired template describes a generation that can never run again, and the readers that fall
     * back to it would keep offering that template on every Regenerate.
     *
     * @param projectObject the project
     * @param project the project name
     * @param path the project-relative path of the model file
     */
    private void removeRetiredDescriptor(Project projectObject, String project, String path) {
        String legacyPath = legacyDescriptorPath(path);
        if (legacyPath == null) {
            return;
        }
        File legacy = projectObject.getFile(legacyPath);
        if (legacy == null || !legacy.exists() || !recordsRetiredTemplate(legacy)) {
            return;
        }
        legacy.delete();
        publisherService.unpublish(project + "/" + legacyPath);
        logger.info("Removed the descriptor [{}/{}]: it recorded a template the platform no longer ships", sanitizeForLog(project),
                sanitizeForLog(legacyPath));
    }

    /**
     * Tests whether a descriptor records a retired template.
     *
     * @param descriptor the descriptor file
     * @return true when its template id names a retired template
     */
    static boolean recordsRetiredTemplate(File descriptor) {
        try {
            String templateId = str(ModelJson.parseObject(new String(descriptor.getContent(), StandardCharsets.UTF_8)), "templateId");
            return RetiredTemplates.isRetired(templateId);
        } catch (RuntimeException e) {
            logger.debug("Keeping the descriptor [{}]: it does not parse", sanitizeForLog(descriptor.getPath()), e);
            return false;
        }
    }

    /**
     * Adds the parameters every template can rely on, derived from where the model file lives.
     *
     * @param parameters the generation parameters
     * @param workspace the workspace name
     * @param project the project name
     * @param path the project-relative path of the model file
     * @param templateId the template's module path
     */
    private static void addStandardParameters(Map<String, Object> parameters, String workspace, String project, String path,
            String templateId) {
        parameters.put("projectName", project);
        parameters.put("workspaceName", workspace);
        parameters.put("filePath", path);
        parameters.put("templateId", templateId);
        int dot = path.indexOf('.');
        String fileName = dot > 0 ? path.substring(0, dot) : path;
        parameters.put("fileName", fileName);
        parameters.put("genFolderName", fileName);
    }

    /**
     * Reads a template's descriptor.
     *
     * @param templateId the template's module path
     * @param parameters the generation parameters a script descriptor may branch on
     * @return the descriptor, with at least one source
     * @throws IOException when the descriptor declares no sources
     */
    private GenerationTemplateMetadata readDescriptor(String templateId, Map<String, Object> parameters) throws IOException {
        GenerationTemplateMetadata metadata = templateDescriptors.readMetadata(templateId, parameters);
        List<GenerationTemplateMetadataSource> sources = metadata.getSources();
        if (sources == null || sources.isEmpty()) {
            throw new IOException("Template [" + templateId + "] declares no sources.");
        }
        return metadata;
    }

    /**
     * Reads the model file.
     *
     * @param projectObject the project
     * @param workspace the workspace name
     * @param project the project name
     * @param path the project-relative path
     * @return the model file's content
     * @throws IOException when the model file does not exist
     */
    private static String readModel(Project projectObject, String workspace, String project, String path) throws IOException {
        File model = projectObject.getFile(path);
        if (model == null || !model.exists()) {
            throw new IOException(
                    "Model file [" + path + "] does not exist in project [" + project + "] in workspace [" + workspace + "].");
        }
        return new String(model.getContent(), StandardCharsets.UTF_8);
    }

    /**
     * Folds in the entity extensions other projects contribute to this model.
     *
     * <p>
     * Another project may contribute an extension entity that adds fields to one of this model's
     * entities - a localisation module adding a national identifier to an employee, say. Such a
     * contribution cannot rewrite this model at authoring time, so it is folded in at generation time:
     * every sibling project's model is scanned for extensions naming this project, and they are
     * appended to this model's entity list for the generator to merge. They are sorted so that the
     * merged column order is reproducible across regenerations.
     *
     * @param modelText the model file's content
     * @param workspaceObject the workspace
     * @param project the project name
     * @return the model, with the contributed extensions appended
     */
    private static String augmentWithExtensions(String modelText, Workspace workspaceObject, String project) {
        Map<String, Object> root = ModelJson.parseObject(modelText);
        Map<String, Object> model = asMap(root.get("model"));
        if (model == null || !(model.get("entities") instanceof List)) {
            return modelText;
        }
        List<Map<String, Object>> extensions = new ArrayList<>();
        for (Project sibling : workspaceObject.getProjects()) {
            String siblingName = sibling.getName();
            if (siblingName.equals(project)) {
                continue; // an entity is not extended from within its own project
            }
            File siblingModel = sibling.getFile(siblingName + ".model");
            if (siblingModel == null || !siblingModel.exists()) {
                continue;
            }
            Map<String, Object> siblingModelRoot;
            try {
                siblingModelRoot = asMap(ModelJson.parseObject(new String(siblingModel.getContent(), StandardCharsets.UTF_8))
                                                  .get("model"));
            } catch (RuntimeException e) {
                logger.debug("Skipping project [{}] while collecting entity extensions: its model does not parse",
                        sanitizeForLog(siblingName), e);
                continue;
            }
            if (siblingModelRoot == null) {
                continue;
            }
            for (Map<String, Object> entity : asMaps(siblingModelRoot.get("entities"))) {
                if ("EXTENSION".equals(str(entity, "type")) && project.equals(str(entity, "extensionReferencedModel"))) {
                    extensions.add(entity);
                }
            }
        }
        if (extensions.isEmpty()) {
            return modelText;
        }
        extensions.sort((left, right) -> (str(left, "extensionReferencedEntity") + "." + str(left, "name")).compareTo(
                str(right, "extensionReferencedEntity") + "." + str(right, "name")));
        List<Object> entities = ModelValues.asList(model.get("entities"));
        entities.addAll(extensions);
        return JavaScriptJson.compact(root);
    }

    /**
     * The generation subfolders a run writes into, derived from the output paths.
     *
     * @param generated the rendered files
     * @return the subfolder names
     */
    private static Set<String> generationSubfolders(List<GeneratedFile> generated) {
        Set<String> subfolders = new LinkedHashSet<>();
        for (GeneratedFile file : generated) {
            String path = file.path();
            if (path == null || !path.startsWith(GENERATION_FOLDER + "/")) {
                continue;
            }
            String rest = path.substring(GENERATION_FOLDER.length() + 1);
            int slash = rest.indexOf('/');
            String subfolder = slash >= 0 ? rest.substring(0, slash) : rest;
            if (!subfolder.isEmpty()) {
                subfolders.add(subfolder);
            }
        }
        return subfolders;
    }

    /**
     * Clears the generation subfolders this run writes into.
     *
     * <p>
     * Only the subfolders actually written are cleared. The standard templates all write under the
     * model file's own folder, for which this is no different from clearing that one folder - but a
     * template that targets a sibling folder, as the process glue does, must not wipe another
     * template's output for the same model.
     *
     * @param projectObject the project
     * @param project the project name
     * @param subfolders the subfolders to clear
     */
    private void clearGenerationFolders(Project projectObject, String project, Set<String> subfolders) {
        Folder generationFolder = projectObject.getFolder(GENERATION_FOLDER);
        if (generationFolder == null || !generationFolder.exists()) {
            return;
        }
        for (String subfolder : subfolders) {
            if (generationFolder.existsFolder(subfolder)) {
                generationFolder.deleteFolder(subfolder);
                publisherService.unpublish(project + "/" + GENERATION_FOLDER + "/" + subfolder);
            }
        }
    }

    /**
     * Removes what an earlier version of the template wrote where it no longer writes, together with
     * the folders that leaves empty.
     *
     * <p>
     * Runs after the clear and before the write: on a case-insensitive filesystem a retired path can
     * name the very folder about to be written, and by then the clear has already emptied it.
     *
     * @param projectObject the project
     * @param project the project name
     * @param retiredPaths the retired paths, relative to the generation folder
     */
    private void removeRetiredOutputs(Project projectObject, String project, List<String> retiredPaths) {
        Folder generationFolder = projectObject.getFolder(GENERATION_FOLDER);
        if (generationFolder == null || !generationFolder.exists()) {
            return;
        }
        for (String retiredPath : retiredPaths) {
            if (!generationFolder.existsFolder(retiredPath)) {
                continue;
            }
            String removed = retiredPath;
            generationFolder.deleteFolder(removed);
            int slash = removed.lastIndexOf('/');
            while (slash > 0 && generationFolder.getFolder(removed.substring(0, slash))
                                                .isEmpty()) {
                removed = removed.substring(0, slash);
                generationFolder.deleteFolder(removed);
                slash = removed.lastIndexOf('/');
            }
            publisherService.unpublish(project + "/" + GENERATION_FOLDER + "/" + removed);
            logger.info("Removed the retired generated output [{}/{}/{}]", project, GENERATION_FOLDER, removed);
        }
    }

    /**
     * Writes one generated file, creating the folders leading to it.
     *
     * @param projectObject the project
     * @param path the project-relative path
     * @param content the content
     * @return the written file
     */
    private static File write(Project projectObject, String path, String content) {
        return projectObject.createFile(path, content.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Resolves a workspace.
     *
     * @param workspace the workspace name
     * @return the workspace
     * @throws IOException when it does not exist
     */
    private Workspace requireWorkspace(String workspace) throws IOException {
        Workspace workspaceObject = workspaceService.getWorkspace(workspace);
        if (workspaceObject == null || !workspaceObject.exists()) {
            throw new IOException("Workspace [" + workspace + "] does not exist.");
        }
        return workspaceObject;
    }

    /**
     * Resolves a project.
     *
     * @param workspaceObject the workspace
     * @param workspace the workspace name
     * @param project the project name
     * @return the project
     * @throws IOException when it does not exist
     */
    private static Project requireProject(Workspace workspaceObject, String workspace, String project) throws IOException {
        Project projectObject = workspaceObject.getProject(project);
        if (projectObject == null || !projectObject.exists()) {
            throw new IOException("Project [" + project + "] does not exist in workspace [" + workspace + "].");
        }
        return projectObject;
    }


    /**
     * Strip CR/LF (and stray control characters) from a value that arrives in a user-controlled URL
     * segment before it reaches the log, so a crafted request cannot forge log entries.
     *
     * @param value the value
     * @return the value, with anything that could break a log line replaced
     */
    private static String sanitizeForLog(String value) {
        return LogSanitizer.sanitize(value);
    }

}
