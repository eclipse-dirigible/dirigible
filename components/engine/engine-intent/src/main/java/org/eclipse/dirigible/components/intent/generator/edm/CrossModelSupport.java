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

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.eclipse.dirigible.components.intent.LoggedValue;
import org.eclipse.dirigible.components.intent.generator.IntentEntities;
import org.eclipse.dirigible.components.intent.generator.IntentGenerationContext;
import org.eclipse.dirigible.components.intent.generator.IntentNaming;
import org.eclipse.dirigible.components.intent.generator.ToolSupport;
import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.RelationIntent;
import org.eclipse.dirigible.components.intent.model.UsesIntent;
import org.eclipse.dirigible.components.intent.parser.IntentValidationException;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.repository.api.RepositoryPath;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.Gson;

/**
 * Resolves the facts a consuming model needs about a cross-model relation's target entity: the
 * perspective it lives under in its owner model (drives the dropdown's REST URL), its table name
 * and primary-key column (drive the projection entity + the cross-model foreign key in the {@code
 * .schema}), and its key / label fields (drive the dropdown).
 *
 * <p>
 * Resolution is <b>order-independent</b> and reads a <b>real</b> model from two equally valid
 * sources: the owner's WORKSPACE {@code .model} (a locally-developed dependency generated this
 * cycle), else its PUBLISHED {@code .model} in the registry. The registry is not a mere fallback -
 * a prebuilt, prepackaged npm-module dependency ({@code uoms}, {@code currencies}, ...) ships
 * <b>only</b> in the registry and is never in the workspace, so the registry read is a first-class
 * source. This makes the outcome immune to the alphabetical "generate all" order (e.g.
 * {@code sales-invoices} generated before its {@code uoms} leaf).
 *
 * <p>
 * If neither source has the model, resolution <b>fails loudly</b> with an
 * {@link IntentValidationException} - it does NOT guess a perspective from the naming convention,
 * because a wrong guess for a setting target (Settings vs the entity name) silently produced a dead
 * dropdown / 404 controller URL. Generate the dependency, or install/publish its prebuilt module,
 * first.
 */
public final class CrossModelSupport {

    private static final Logger LOGGER = LoggerFactory.getLogger(CrossModelSupport.class);
    private static final Gson GSON = new Gson();

    /**
     * The {@code .model} entity key naming, comma-separated, the properties no tool may answer (#9558).
     */
    static final String KEPT_OUT_OF_TOOLS = "propertiesKeptOutOfTools";

    private CrossModelSupport() {}

    /**
     * Everything the consuming generator needs about a cross-model target.
     *
     * @param resolved whether the owner model was found and parsed (false → convention fallbacks)
     * @param perspectiveName the target's perspective in its owner model ({@code Settings} for a
     *        setting, else the entity name)
     * @param tableDataName the target's physical table name (owner's {@code dataName})
     * @param keyField the target's primary-key property name (PascalCase)
     * @param keyColumn the target's primary-key column name
     * @param labelField the target's label property name (PascalCase) for the dropdown value
     * @param printLabelField the property a printout and a prompt lookup label the target by: the
     *        {@code labelField} chain, except that a property the owner restricts ({@code sensitive} or
     *        {@code visibleTo}) is never its first-string-field fallback - those surfaces are read by
     *        people the property is withheld from, as for a target of the same model
     *        ({@code IntentEntities.labelFieldOf}); {@code ""} when nothing else names the target,
     *        {@code Name} when the model was not resolved
     * @param fkType the JDBC type of the foreign-key column (the target PK's type)
     * @param propertyNames the target's property names (PascalCase), for validating references to its
     *        properties (a {@code dependsOn} {@code valueFrom}/{@code filterBy}); {@code null} when the
     *        model was not resolved (convention fallback) - callers then skip the check
     * @param propertyWidgets the target's property name → widget type (e.g. {@code Period} →
     *        {@code MONTH}) - the only place a consumer can learn a cross-model field's LOGICAL type
     *        ({@code month}/{@code week} are VARCHAR at the JDBC level); {@code null} when the model
     *        was not resolved - callers then fall back to the untyped behavior
     * @param statusProperty the entity's {@code function: EntityStatus} relation property (PascalCase)
     *        - the one carrying the {@code DOCUMENT_STATUS} widget; {@code null} when it has none or
     *        the model was not resolved. A cross-model {@code generates} SOURCE needs it to render the
     *        {@code sourceStatus} completion hook, which reads the same fact off
     *        {@code RelationIntent.isEntityStatus()} in the local case
     * @param propertyRelations the target's to-one property name → the entity it references (the
     *        owner's {@code relationshipEntityName}); {@code null} when the model was not resolved. A
     *        consumer that binds to a property of a FOREIGN entity as a foreign key (a roll-up over a
     *        cross-model child) needs it to check that the property really points at the entity it
     *        expects - a property that resolves but references something else would silently key the
     *        aggregate on the wrong rows
     * @param translatedProperties the target's translatable property names (PascalCase) - the columns
     *        its sibling <code>&lt;TABLE&gt;_LANG</code> table carries, empty when the target is not
     *        {@code multilingual} or the model was not resolved. A consumer reading the target's
     *        columns directly (a report SELECT) needs it to overlay the caller's language the way the
     *        target's own repository does
     * @param propertyTypes the target's property name -&gt; JDBC data type (the owner's
     *        {@code dataType}), the only place a consumer can learn what SHAPE a cross-model column is
     *        compared in - a {@code where} moment on a {@code DATE} column must be a
     *        {@code CURRENT_DATE}, or the query fails to bind on every tick (issue #7393); {@code null}
     *        when the model was not resolved - callers then skip the check
     * @param draftNumberProperties the target's {@code number: { stampOn: issue }} property names (the
     *        owner's {@code numberStampOnIssue}), whose value is a UUID placeholder until the document
     *        is issued - a dropdown labelled by one, or a {@code show:} column of one, shows the draft
     *        marker instead (issue #7722); empty when the model was not resolved
     * @param hierarchyColumn the physical column of the {@code hierarchyProperty} tree edge (the
     *        owner's {@code dataName} for it) - what a consumer walking the tree in SQL joins on, as a
     *        {@code kind: ledger} report does to widen a group account to its leaves (issue #7887);
     *        {@code null} when the target declares no hierarchy or the model was not resolved
     * @param writeRoles the comma-separated write gate the owner model's generated controller enforces
     *        for the target (the owner's {@code roleWrite}: its {@code can:} grants or convention role,
     *        its {@code access.extraRoles} appended) - what a create-from in another model must demand
     *        of a caller who writes the target through it (issue #7913); {@code null} when the model
     *        was not resolved or records no gate
     * @param statusStages the {@code stage:} classification of the target's status nomenclature (the
     *        owner's {@code statusStages} on its {@code DOCUMENT_STATUS} property): each stage with its
     *        seed ids in seed order, as {@code LifecycleStages.stagesOf} reads it in the owner. A
     *        cross-model posting needs it to know which later statuses still hold its post (issue
     *        #8243); empty when the owner classifies none or the model was not resolved
     * @param singleFlags the target's {@code single:} booleans (the owner's {@code singleFlags}): each
     *        flag property with its scoping relation's property, {@code ""} when fleet-wide. A relation
     *        defaulting from one ({@code init: { flag: }}, issue #8683) is checked against it; empty
     *        when the owner declares none, {@code null} when the model was not resolved
     */
    public record TargetInfo(boolean resolved, String perspectiveName, String tableDataName, String keyField, String keyColumn,
            String labelField, String printLabelField, String fkType, java.util.Set<String> propertyNames, String hierarchyProperty,
            String identityProperty, java.util.Map<String, String> propertyWidgets, String statusProperty,
            java.util.Map<String, String> propertyRelations, java.util.Set<String> translatedProperties,
            java.util.Map<String, String> propertyTypes, java.util.Set<String> draftNumberProperties, String hierarchyColumn,
            String writeRoles, java.util.Map<String, List<Integer>> statusStages, java.util.Map<String, String> singleFlags) {
    }

    @SuppressWarnings("unchecked")
    public static TargetInfo resolve(IntentGenerationContext context, UsesIntent uses, String targetEntity) {
        String alias = uses.getModel();
        String project = uses.resolveProject();
        // Naming-convention DEFAULTS for the within-model sub-fields (table/key column) a found model may
        // omit - NOT a substitute for a missing model (we fail loudly for that, below).
        TargetInfo defaults = convention(alias, targetEntity);
        if (context == null || context.getRepository() == null || context.getProjectRoot() == null) {
            return defaults; // no repository to read from (e.g. a unit test) - cannot resolve against a real model
        }
        IRepository repository = context.getRepository();
        // Order-INDEPENDENT resolution against a REAL model, from two equally valid sources:
        // 1. the sibling's WORKSPACE .model - a locally-developed dependency generated this cycle; and
        // 2. its PUBLISHED .model in the registry - which is ALSO where a prebuilt, prepackaged npm-module
        // dependency (uoms, currencies, ...) lives: such a dependency is NEVER in the workspace, only
        // in the registry. So the registry read is a first-class source, not merely a fallback.
        // Workspace wins when present (local dev overrides the published copy); otherwise the registry.
        // This makes the result independent of project generation order (the alphabetical "generate all"
        // trap where `sales-invoices` is generated before its `uoms` leaf).
        String workspacePath = siblingModelPath(context.getProjectRoot(), project, alias);
        TargetInfo fromWorkspace = readTarget(repository, workspacePath, targetEntity, defaults);
        if (fromWorkspace != null) {
            return fromWorkspace;
        }
        String registryPath = registryModelPath(uses);
        TargetInfo fromRegistry = readTarget(repository, registryPath, targetEntity, defaults);
        if (fromRegistry != null) {
            return fromRegistry;
        }
        // Fail LOUDLY. We never guess a perspective from the naming convention: guessing wrong for a
        // setting target (Settings vs the entity name) silently produces a dead dropdown / 404 controller
        // URL - the bug this replaced. A cross-model dependency must resolve against a real model.
        throw new IntentValidationException(List.of("Cross-model relation target [" + targetEntity + "] (model alias [" + alias
                + "], project [" + project + "]) cannot be resolved: no model found in the workspace [" + workspacePath
                + "] or the registry [" + registryPath + "]. Generate the [" + alias
                + "] model first, or install/publish its prebuilt module so its .model is in the registry."));
    }

    /**
     * The SQL type of the key a to-one relation points at, so of the relation's own column:
     * {@code BIGINT} for a {@code long} key, {@code INTEGER} otherwise. The target is read off this
     * model, or - a relation of another model - off its owner's.
     *
     * @param relation the relation
     * @param model the model declaring it
     * @param byName its entities, by name
     * @param context the generation context the other model is resolved in
     * @return the SQL type
     */
    public static String keySqlType(RelationIntent relation, IntentModel model, Map<String, EntityIntent> byName,
            IntentGenerationContext context) {
        if (!relation.isCrossModel()) {
            return IntentEntities.keySqlType(byName.get(relation.getTo()));
        }
        for (UsesIntent uses : model.getUses()) {
            if (relation.getModel()
                        .equals(uses.getModel())) {
                return resolve(context, uses, relation.getTo()).fkType();
            }
        }
        return "INTEGER";
    }

    /**
     * Everything a {@code generates} computed-line
     * ({@link org.eclipse.dirigible.components.intent.model.GeneratesIntent#getItemLines()}) needs to
     * type its cells against a cross-model target's line-items child: the child entity name and the
     * perspective it lives under (== the master's, a document renders its items there), plus each
     * property's JDBC type / decimal scale and which properties are to-one relations. Types drive the
     * per-cell rendering (numeric {@code Calc} vs {@code {}} string interpolation vs foreign-key copy)
     * exactly as the local {@code FieldIntent} does for a same-model target.
     *
     * @param resolved whether the owner model was found, parsed AND contained a composition child of
     *        the master (false → nothing resolved; the caller treats the target as having no items
     *        child)
     */
    public record ItemsChildInfo(boolean resolved, String childEntity, String perspectiveName, Map<String, String> propertyTypes,
            Map<String, Integer> propertyScales, java.util.Set<String> relationProperties, Map<String, String> propertyWidgets) {
    }

    /**
     * Resolve the composition line-items child of a cross-model {@code generates} target master (e.g.
     * {@code SalesInvoiceItem} for {@code SalesInvoice}). Order-independent and read from the same two
     * sources as {@link #resolve} (workspace {@code .model}, else the published registry copy); fails
     * loudly the same way when neither is present so a computed-line create-from never silently drops
     * its lines. A resolved model that simply has no composition child of the master returns an
     * <b>unresolved</b> {@link ItemsChildInfo} (not an error) - the caller reports "no items child".
     */
    public static ItemsChildInfo resolveItemsChild(IntentGenerationContext context, UsesIntent uses, String masterEntity) {
        if (context == null || context.getRepository() == null || context.getProjectRoot() == null) {
            return new ItemsChildInfo(false, null, masterEntity, java.util.Map.of(), java.util.Map.of(), java.util.Set.of(),
                    java.util.Map.of()); // no repository (unit test)
        }
        String alias = uses.getModel();
        String project = uses.resolveProject();
        IRepository repository = context.getRepository();
        String workspacePath = siblingModelPath(context.getProjectRoot(), project, alias);
        ItemsChildInfo fromWorkspace = readItemsChild(repository, workspacePath, masterEntity);
        if (fromWorkspace != null) {
            return fromWorkspace;
        }
        String registryPath = registryModelPath(uses);
        ItemsChildInfo fromRegistry = readItemsChild(repository, registryPath, masterEntity);
        if (fromRegistry != null) {
            return fromRegistry;
        }
        throw new IntentValidationException(List.of("Cross-model generates target [" + masterEntity + "] (model alias [" + alias
                + "], project [" + project + "]) cannot be resolved for computed item lines: no model found in the workspace ["
                + workspacePath + "] or the registry [" + registryPath + "]. Generate the [" + alias
                + "] model first, or install/publish its prebuilt module so its .model is in the registry."));
    }

    /**
     * Everything a read-only related-records register needs about a REFERENCING entity owned by another
     * model: where its controller lives, which of its properties is the foreign key back to the
     * referenced entity, and the property metadata its columns render from.
     *
     * @param entity the referencing entity's name
     * @param perspectiveName the perspective it lives under in its owner model (drives its REST URL)
     * @param dataName its physical table name
     * @param primaryKey its primary-key property name (PascalCase)
     * @param fkProperty the property holding the foreign key back to the referenced entity
     * @param properties its property maps, verbatim from the owner's {@code .model}, each relation
     *        property additionally carrying {@code referencedModel} when ITS target is a projection of
     *        yet another model - so a column's label lookup resolves against the right project
     */
    public record RelatedSourceInfo(String entity, String perspectiveName, String dataName, String primaryKey, String fkProperty,
            List<Map<String, Object>> properties) {
    }

    /**
     * Resolve a cross-model related-records register's SOURCE - the entity that references the one
     * declaring the register. Read from the same two order-independent sources as {@link #resolve} (the
     * owner's workspace {@code .model}, else its published copy in the registry) and failing just as
     * loudly when neither has it: a register whose columns silently came out empty would look like a
     * feature that does not work rather than a dependency that was not generated.
     *
     * @param context the generation context; a context without a repository (a unit test) yields
     *        {@code null} - there is nothing to resolve against
     * @param uses the {@code uses:} entry naming the owner model
     * @param sourceEntity the referencing entity
     * @param referencedEntity the entity declaring the register (the relation's target)
     * @param via the source's relation to filter by, or null to take its only one
     * @return the resolved source, or null when there is no repository to read from
     */
    public static RelatedSourceInfo resolveRelatedSource(IntentGenerationContext context, UsesIntent uses, String sourceEntity,
            String referencedEntity, String via) {
        if (context == null || context.getRepository() == null || context.getProjectRoot() == null) {
            return null;
        }
        String alias = uses.getModel();
        String project = uses.resolveProject();
        IRepository repository = context.getRepository();
        String workspacePath = siblingModelPath(context.getProjectRoot(), project, alias);
        RelatedSourceInfo fromWorkspace = readRelatedSource(repository, workspacePath, sourceEntity, referencedEntity, via);
        if (fromWorkspace != null) {
            return fromWorkspace;
        }
        String registryPath = registryModelPath(uses);
        RelatedSourceInfo fromRegistry = readRelatedSource(repository, registryPath, sourceEntity, referencedEntity, via);
        if (fromRegistry != null) {
            return fromRegistry;
        }
        throw new IntentValidationException(List.of("Related register source [" + sourceEntity + "] (model alias [" + alias + "], project ["
                + project + "]) cannot be resolved: no model found in the workspace [" + workspacePath + "] or the registry ["
                + registryPath + "]. Generate the [" + alias
                + "] model first, or install/publish its prebuilt module so its .model is in the registry."));
    }

    /**
     * Read the register's source entity from a {@code .model} resource, or {@code null} when the
     * resource is absent, unparseable or does not declare the entity (so the caller tries the next
     * source). A resolved model that declares the entity but no matching foreign key is an authoring
     * error, reported as such rather than by falling through to the next source.
     */
    @SuppressWarnings("unchecked")
    private static RelatedSourceInfo readRelatedSource(IRepository repository, String modelPath, String sourceEntity,
            String referencedEntity, String via) {
        if (modelPath == null) {
            return null;
        }
        IResource resource = repository.getResource(modelPath);
        if (!resource.exists()) {
            return null;
        }
        List<Map<String, Object>> entities;
        try {
            String content = new String(resource.getContent(), StandardCharsets.UTF_8);
            Map<String, Object> root = GSON.fromJson(content, Map.class);
            Map<String, Object> body = (Map<String, Object>) root.get("model");
            entities = body == null ? null : (List<Map<String, Object>>) body.get("entities");
        } catch (RuntimeException e) {
            LOGGER.warn("Failed to read owner model [{}] for related register source [{}]", LoggedValue.of(modelPath),
                    LoggedValue.of(sourceEntity), e);
            return null;
        }
        if (entities == null) {
            return null;
        }
        Map<String, Object> source = null;
        for (Map<String, Object> entity : entities) {
            if (sourceEntity.equals(entity.get("name"))) {
                source = entity;
                break;
            }
        }
        if (source == null) {
            return null;
        }
        // The register shows the source's list columns, so in its list order (intent `list:`, #7614),
        // its collection columns among them (#8295).
        List<Map<String, Object>> properties = EdmIntentGenerator.listColumnsOf(source);
        String fkProperty = relatedForeignKey(properties, sourceEntity, referencedEntity, via);
        String primaryKey = "Id";
        for (Map<String, Object> property : properties) {
            if ("true".equals(String.valueOf(property.get("dataPrimaryKey")))) {
                primaryKey = str(property.get("name"), primaryKey);
                break;
            }
        }
        return new RelatedSourceInfo(sourceEntity, str(source.get("perspectiveName"), sourceEntity), str(source.get("dataName"), null),
                primaryKey, fkProperty, withProjectionOwners(properties, entities));
    }

    /**
     * The source property holding the foreign key back at the referenced entity: the one named by
     * {@code via:}, or - when the source references it exactly once - that single property. Anything
     * else fails loudly; the cross-model half of the check the parser runs on a same-model source.
     */
    private static String relatedForeignKey(List<Map<String, Object>> properties, String sourceEntity, String referencedEntity,
            String via) {
        List<String> candidates = new java.util.ArrayList<>();
        for (Map<String, Object> property : properties) {
            if (referencedEntity.equals(str(property.get("relationshipEntityName"), null))) {
                candidates.add(str(property.get("name"), null));
            }
        }
        if (via != null && !via.isBlank()) {
            String wanted = IntentNaming.pascalCase(via);
            if (candidates.contains(wanted)) {
                return wanted;
            }
            throw new IntentValidationException(List.of("Related register source [" + sourceEntity + "] via [" + via
                    + "] is not one of its relations targeting [" + referencedEntity + "] " + candidates));
        }
        if (candidates.isEmpty()) {
            throw new IntentValidationException(List.of("Related register source [" + sourceEntity + "] declares no relation targeting ["
                    + referencedEntity + "], so there is nothing to list"));
        }
        if (candidates.size() > 1) {
            throw new IntentValidationException(List.of("Related register source [" + sourceEntity + "] references [" + referencedEntity
                    + "] through " + candidates.size() + " relations " + candidates + " - name the one to list through with via:"));
        }
        return candidates.get(0);
    }

    /**
     * Where an entity named in a {@code uses:} model's {@code .model} really lives (dirigible #8491):
     * that model itself, or - when it carries the entity as a PROJECTION of a third model - the model
     * the projection names. It is what a reader of a cross-model entity's to-one needs: the projects
     * model's {@code EmployeeProjectAssignment.Employee} points at an {@code Employee} the employees
     * model owns, and only the owner generates its repository and knows its fields. Read from the same
     * two sources as {@link #resolve}; without a repository (a unit test) the model itself is the
     * answer.
     *
     * @param context the generation context
     * @param uses the {@code uses:} entry naming the model that mentions the entity
     * @param entity the entity's name in that model
     * @return a {@code uses:} entry addressing the entity's owner - {@code uses} itself unless the
     *         entity is a projection there
     */
    @SuppressWarnings("unchecked")
    public static UsesIntent ownerOf(IntentGenerationContext context, UsesIntent uses, String entity) {
        if (context == null || context.getRepository() == null || context.getProjectRoot() == null) {
            return uses;
        }
        for (String path : new String[] {siblingModelPath(context.getProjectRoot(), uses.resolveProject(), uses.getModel()),
                registryModelPath(uses)}) {
            IResource resource = path == null ? null
                    : context.getRepository()
                             .getResource(path);
            if (resource == null || !resource.exists()) {
                continue;
            }
            Map<String, Object> body =
                    (Map<String, Object>) GSON.fromJson(new String(resource.getContent(), StandardCharsets.UTF_8), Map.class)
                                              .get("model");
            List<Map<String, Object>> entities = body == null ? List.of() : (List<Map<String, Object>>) body.get("entities");
            for (Map<String, Object> candidate : entities == null ? List.<Map<String, Object>>of() : entities) {
                java.util.regex.Matcher owner = MODEL_PATH.matcher(str(candidate.get("projectionReferencedModel"), ""));
                if (entity.equals(candidate.get("name")) && "PROJECTION".equals(candidate.get("type")) && owner.matches()) {
                    UsesIntent projected = new UsesIntent();
                    projected.setProject(owner.group(1));
                    projected.setModel(owner.group(2));
                    return projected;
                }
            }
            return uses;
        }
        return uses;
    }

    /** A projection's {@code projectionReferencedModel}: {@code /<project>/<model>.model}. */
    private static final java.util.regex.Pattern MODEL_PATH = java.util.regex.Pattern.compile("/([^/]+)/([^/]+)\\.model");

    /**
     * Stamps {@code referencedModel} on every relation property whose own target is a PROJECTION of the
     * owner model - i.e. an entity of a THIRD model. Without it a consumer would resolve that column's
     * label lookup against the source's project and hit a controller that does not exist there.
     */
    private static List<Map<String, Object>> withProjectionOwners(List<Map<String, Object>> properties,
            List<Map<String, Object>> entities) {
        Map<String, String> projectionOwners = new java.util.LinkedHashMap<>();
        for (Map<String, Object> entity : entities) {
            String owner = str(entity.get("projectionReferencedModel"), null);
            String name = str(entity.get("name"), null);
            if (owner != null && name != null && "PROJECTION".equals(str(entity.get("type"), null))) {
                projectionOwners.put(name, owner);
            }
        }
        List<Map<String, Object>> stamped = new java.util.ArrayList<>(properties.size());
        for (Map<String, Object> property : properties) {
            String owner = projectionOwners.get(str(property.get("relationshipEntityName"), null));
            if (owner == null) {
                stamped.add(property);
                continue;
            }
            Map<String, Object> copy = new java.util.LinkedHashMap<>(property);
            copy.put("referencedModel", owner);
            stamped.add(copy);
        }
        return stamped;
    }

    /**
     * Read the target master's composition line-items child from a {@code .model} resource, or
     * {@code null} when the resource is absent / unparseable (so the caller tries the next source). A
     * resource that parses but has no composition child of the master returns a resolved-but-empty
     * {@link ItemsChildInfo} so the caller stops looking and reports "no items child".
     */
    @SuppressWarnings("unchecked")
    private static ItemsChildInfo readItemsChild(IRepository repository, String modelPath, String masterEntity) {
        if (modelPath == null) {
            return null;
        }
        IResource resource = repository.getResource(modelPath);
        if (!resource.exists()) {
            return null;
        }
        try {
            String content = new String(resource.getContent(), StandardCharsets.UTF_8);
            Map<String, Object> root = GSON.fromJson(content, Map.class);
            Map<String, Object> body = (Map<String, Object>) root.get("model");
            List<Map<String, Object>> entities = body == null ? null : (List<Map<String, Object>>) body.get("entities");
            if (entities == null) {
                return null;
            }
            for (Map<String, Object> entity : entities) {
                List<Map<String, Object>> properties = (List<Map<String, Object>>) entity.get("properties");
                if (properties == null) {
                    continue;
                }
                boolean isChild = false;
                for (Map<String, Object> p : properties) {
                    if ("COMPOSITION".equals(String.valueOf(p.get("relationshipType")))
                            && masterEntity.equals(String.valueOf(p.get("relationshipEntityName")))) {
                        isChild = true;
                        break;
                    }
                }
                if (!isChild) {
                    continue;
                }
                String childEntity = str(entity.get("name"), null);
                String perspective = str(entity.get("perspectiveName"), masterEntity);
                Map<String, String> propertyTypes = new java.util.LinkedHashMap<>();
                Map<String, Integer> propertyScales = new java.util.LinkedHashMap<>();
                java.util.Set<String> relationProperties = new java.util.LinkedHashSet<>();
                Map<String, String> propertyWidgets = new java.util.LinkedHashMap<>();
                for (Map<String, Object> p : properties) {
                    String propertyName = str(p.get("name"), null);
                    if (propertyName == null) {
                        continue;
                    }
                    propertyTypes.put(propertyName, str(p.get("dataType"), "VARCHAR"));
                    Object scale = p.get("dataScale");
                    if (scale != null) {
                        try {
                            propertyScales.put(propertyName, (int) Double.parseDouble(String.valueOf(scale)));
                        } catch (NumberFormatException ignore) {
                            // a non-numeric scale is meaningless - leave it unscaled (default applies)
                        }
                    }
                    String relationshipType = str(p.get("relationshipType"), null);
                    if (relationshipType != null && !"null".equals(relationshipType)) {
                        relationProperties.add(propertyName);
                    }
                    String widget = str(p.get("widgetType"), null);
                    if (widget != null) {
                        propertyWidgets.put(propertyName, widget);
                    }
                }
                return new ItemsChildInfo(true, childEntity, perspective, propertyTypes, propertyScales, relationProperties,
                        propertyWidgets);
            }
            // The model resolved but declares no composition child of the master - stop looking here.
            return new ItemsChildInfo(false, null, masterEntity, java.util.Map.of(), java.util.Map.of(), java.util.Set.of(),
                    java.util.Map.of());
        } catch (RuntimeException e) {
            LOGGER.warn("Failed to read owner model [{}] for cross-model items child of [{}]", LoggedValue.of(modelPath),
                    LoggedValue.of(masterEntity), e);
        }
        return null;
    }

    /**
     * Read the cross-model target entity's facts from a {@code .model} resource, or {@code null} when
     * the resource is absent, unparseable, or does not contain the target entity (so the caller can try
     * the next source).
     */
    @SuppressWarnings("unchecked")
    private static TargetInfo readTarget(IRepository repository, String modelPath, String targetEntity, TargetInfo fallback) {
        if (modelPath == null) {
            return null;
        }
        IResource resource = repository.getResource(modelPath);
        if (!resource.exists()) {
            return null;
        }
        try {
            String content = new String(resource.getContent(), StandardCharsets.UTF_8);
            Map<String, Object> root = GSON.fromJson(content, Map.class);
            Map<String, Object> body = (Map<String, Object>) root.get("model");
            List<Map<String, Object>> entities = body == null ? null : (List<Map<String, Object>>) body.get("entities");
            if (entities == null) {
                return null;
            }
            for (Map<String, Object> entity : entities) {
                if (!targetEntity.equals(entity.get("name"))) {
                    continue;
                }
                String perspective = str(entity.get("perspectiveName"), targetEntity);
                String tableDataName = str(entity.get("dataName"), fallback.tableDataName());
                List<Map<String, Object>> properties = (List<Map<String, Object>>) entity.get("properties");
                String keyField = "Id";
                String keyColumn = fallback.keyColumn();
                String fkType = "INTEGER";
                String labelField = "Name";
                String printLabelField = "Name";
                java.util.Set<String> propertyNames = null;
                java.util.Map<String, String> propertyWidgets = null;
                java.util.Map<String, String> propertyRelations = null;
                java.util.Map<String, String> propertyTypes = null;
                java.util.Map<String, String> propertyColumns = new java.util.LinkedHashMap<>();
                String statusProperty = null;
                java.util.Map<String, List<Integer>> statusStages = java.util.Map.of();
                if (properties != null) {
                    propertyNames = new java.util.LinkedHashSet<>();
                    propertyWidgets = new java.util.LinkedHashMap<>();
                    propertyRelations = new java.util.LinkedHashMap<>();
                    propertyTypes = new java.util.LinkedHashMap<>();
                    for (Map<String, Object> p : properties) {
                        if ("true".equals(String.valueOf(p.get("dataPrimaryKey")))) {
                            keyField = str(p.get("name"), keyField);
                            keyColumn = str(p.get("dataName"), keyColumn);
                            fkType = str(p.get("dataType"), fkType);
                        }
                        String propertyName = str(p.get("name"), null);
                        if (propertyName != null) {
                            propertyNames.add(propertyName);
                            String dataName = str(p.get("dataName"), null);
                            if (dataName != null) {
                                propertyColumns.put(propertyName, dataName);
                            }
                            String dataType = str(p.get("dataType"), null);
                            if (dataType != null) {
                                propertyTypes.put(propertyName, dataType);
                            }
                            String widget = str(p.get("widgetType"), null);
                            if (widget != null) {
                                propertyWidgets.put(propertyName, widget);
                            }
                            String references = str(p.get("relationshipEntityName"), null);
                            if (references != null) {
                                propertyRelations.put(propertyName, references);
                            }
                            // The EntityStatus FK is the one the edm generator gave the DOCUMENT_STATUS
                            // widget (EdmIntentGenerator: isEntityStatus() ? DOCUMENT_STATUS : DROPDOWN),
                            // so the owner's .model carries the fact without a new attribute.
                            if ("DOCUMENT_STATUS".equals(widget)) {
                                statusProperty = propertyName;
                                statusStages = statusStages(str(p.get("statusStages"), ""));
                            }
                        }
                    }
                    labelField = labelField(properties, keyField);
                    printLabelField = printLabelField(properties);
                }
                String hierarchyProperty = str(entity.get("hierarchyProperty"), null);
                String identityProperty = str(entity.get("identityProperty"), null);
                return new TargetInfo(true, perspective, tableDataName, keyField, keyColumn, labelField, printLabelField, fkType,
                        propertyNames, hierarchyProperty, identityProperty, propertyWidgets, statusProperty, propertyRelations,
                        translatedProperties("true".equals(String.valueOf(entity.get("multilingual"))), properties), propertyTypes,
                        draftNumberProperties(properties), hierarchyProperty == null ? null : propertyColumns.get(hierarchyProperty),
                        str(entity.get("roleWrite"), null), statusStages, singleFlags(entity.get("singleFlags")));
            }
        } catch (RuntimeException e) {
            LOGGER.warn("Failed to read owner model [{}] for cross-model target [{}]", LoggedValue.of(modelPath),
                    LoggedValue.of(targetEntity), e);
        }
        return null;
    }

    /**
     * The properties a multilingual entity's sibling <code>&lt;TABLE&gt;_LANG</code> table carries a
     * column for - mirroring exactly what the schema template emits there: the character-typed
     * properties that are neither the primary key, nor a foreign key, nor a {@code kind: subset} key
     * list (the {@code MULTISELECT} widget), nor calculated, nor an audit column, nor marked
     * {@code translatable: false} (a key, not a label). A consumer that reads the base table directly
     * can only overlay a property that actually has a language column;
     * {@code SchemaLanguageColumnsTest} holds this rule to the template's.
     *
     * @param multilingual whether the entity keeps per-language values at all
     * @param properties the entity's model properties
     * @return the translatable property names, empty when there is no language table
     */
    static java.util.Set<String> translatedProperties(boolean multilingual, List<Map<String, Object>> properties) {
        if (!multilingual || properties == null) {
            return java.util.Set.of();
        }
        java.util.Set<String> translated = new java.util.LinkedHashSet<>();
        for (Map<String, Object> property : properties) {
            String name = str(property.get("name"), null);
            String dataType = str(property.get("dataType"), "");
            boolean character = "VARCHAR".equals(dataType) || "CHAR".equals(dataType) || "CLOB".equals(dataType);
            boolean audit = !"NONE".equals(str(property.get("auditType"), "NONE"));
            if (name == null || !character || audit || "true".equals(String.valueOf(property.get("dataPrimaryKey")))
                    || "MULTISELECT".equals(property.get("widgetType"))
                    || "true".equals(String.valueOf(property.get("isCalculatedProperty")))
                    || "false".equals(String.valueOf(property.get("translatable"))) || property.get("relationshipEntityName") != null) {
                continue;
            }
            translated.add(name);
        }
        return translated;
    }

    /**
     * The {@code number: { stampOn: issue }} property names - the ones whose value is a UUID
     * placeholder until their document is issued.
     */
    private static java.util.Set<String> draftNumberProperties(List<Map<String, Object>> properties) {
        if (properties == null) {
            return java.util.Set.of();
        }
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        for (Map<String, Object> p : properties) {
            if ("true".equals(String.valueOf(p.get("numberStampOnIssue"))) && p.get("name") != null) {
                names.add(String.valueOf(p.get("name")));
            }
        }
        return names;
    }

    /**
     * The label property, in the order the owner's own pickers use: the target's {@code Name} field
     * (authored, or the stored name of a {@code label:} expression), else its {@code documentTitle}
     * field (the {@code DOCUMENT_NUMBER} widget), else its first non-PK string field, else the key.
     */
    static String labelField(List<Map<String, Object>> properties, String keyField) {
        for (Map<String, Object> p : properties) {
            if ("Name".equalsIgnoreCase(String.valueOf(p.get("name")))) {
                return str(p.get("name"), "Name");
            }
        }
        for (Map<String, Object> p : properties) {
            if ("DOCUMENT_NUMBER".equals(String.valueOf(p.get("widgetType"))) && p.get("name") != null) {
                return str(p.get("name"), keyField);
            }
        }
        for (Map<String, Object> p : properties) {
            boolean pk = "true".equals(String.valueOf(p.get("dataPrimaryKey")));
            if (!pk && "VARCHAR".equals(String.valueOf(p.get("dataType")))) {
                return str(p.get("name"), keyField);
            }
        }
        return keyField;
    }

    /**
     * Deterministic fallbacks matching the Dirigible naming convention an intent owner would produce:
     * table {@code <ALIAS>_<ENTITY>}, PK column {@code <ENTITY>_ID}, integer key {@code Id}, label
     * {@code Name}, and (lacking the owner model) a PRIMARY-style perspective equal to the entity name.
     */
    private static TargetInfo convention(String alias, String targetEntity) {
        String table = IntentNaming.upperSnake(alias) + "_" + IntentNaming.upperSnake(targetEntity);
        String keyColumn = IntentNaming.upperSnake(targetEntity) + "_ID";
        return new TargetInfo(false, targetEntity, table, "Id", keyColumn, "Name", "Name", "INTEGER", null, null, null, null, null, null,
                java.util.Set.of(), null, java.util.Set.of(), null, null, java.util.Map.of(), null);
    }

    /**
     * The property a printout or a prompt labels the target by: its {@code Name}, else its
     * {@code documentTitle} field, else its first non-PK string property the owner does not restrict
     * ({@link #isRestricted}), else {@code ""} - never the key, which no printout may copy.
     */
    static String printLabelField(List<Map<String, Object>> properties) {
        for (Map<String, Object> p : properties) {
            if ("Name".equalsIgnoreCase(String.valueOf(p.get("name")))) {
                return str(p.get("name"), "Name");
            }
        }
        for (Map<String, Object> p : properties) {
            if ("DOCUMENT_NUMBER".equals(String.valueOf(p.get("widgetType"))) && p.get("name") != null) {
                return str(p.get("name"), "");
            }
        }
        for (Map<String, Object> p : properties) {
            boolean pk = "true".equals(String.valueOf(p.get("dataPrimaryKey")));
            if (!pk && "VARCHAR".equals(String.valueOf(p.get("dataType"))) && !isRestricted(p)) {
                return str(p.get("name"), "");
            }
        }
        return "";
    }

    /**
     * Whether the owner withholds the property from some readers: {@code sensitive}
     * ({@code sensitiveProperty}) or limited by {@code visibleTo} (a {@code roleRead}).
     */
    private static boolean isRestricted(Map<String, Object> property) {
        Object roleRead = property.get("roleRead");
        return "true".equals(String.valueOf(property.get("sensitiveProperty"))) || roleRead != null && !String.valueOf(roleRead)
                                                                                                              .isBlank();
    }

    /**
     * The owner's {@code singleFlags} read back as flag property to scoping property ({@code ""} when
     * fleet-wide); an owner without the attribute declares none.
     */
    private static java.util.Map<String, String> singleFlags(Object attribute) {
        java.util.Map<String, String> flags = new java.util.LinkedHashMap<>();
        if (attribute instanceof List<?> declared) {
            for (Object entry : declared) {
                if (entry instanceof Map<?, ?> flag && flag.get("property") != null) {
                    flags.put(String.valueOf(flag.get("property")), flag.get("per") == null ? "" : String.valueOf(flag.get("per")));
                }
            }
        }
        return flags;
    }

    /**
     * The owner's {@code statusStages} attribute read back into the shape
     * {@code LifecycleStages.stagesOf} gives in the owner: {@code live:3,4;void:9} to each stage's seed
     * ids in seed order. An absent attribute - an owner that classifies no status, or one generated
     * before the attribute existed - reads as no classification.
     *
     * @param attribute the attribute value, empty when absent
     * @return stage to seed ids, never {@code null}
     */
    static java.util.Map<String, List<Integer>> statusStages(String attribute) {
        java.util.Map<String, List<Integer>> stages = new java.util.LinkedHashMap<>();
        for (String stage : attribute.split(";")) {
            int colon = stage.indexOf(':');
            if (colon < 0) {
                continue;
            }
            List<Integer> ids = new java.util.ArrayList<>();
            for (String id : stage.substring(colon + 1)
                                  .split(",")) {
                if (id.trim()
                      .matches("\\d+")) {
                    ids.add(Integer.valueOf(id.trim()));
                }
            }
            stages.put(stage.substring(0, colon)
                            .trim(),
                    ids);
        }
        return stages;
    }

    /**
     * The repository path of the owner model's PUBLISHED copy under the registry - the second of the
     * two equally valid sources {@link #resolve} reads, and the only one a prebuilt, prepackaged module
     * ever has.
     *
     * @param uses the {@code uses:} entry naming the owner model
     * @return the registry-absolute path of the owner's {@code .model}
     */
    private static String registryModelPath(UsesIntent uses) {
        return modelPath(IRepositoryStructure.PATH_REGISTRY_PUBLIC, uses.resolveProject(), uses.getModel());
    }

    /**
     * Whether the owner model's {@code .model} FILE is readable from either source - the workspace copy
     * or the published one. This is the "the dependency has not been generated yet" question, and it is
     * deliberately narrower than {@link #resolve} succeeding: a model that IS there but declares no
     * such entity is an authoring error, and must keep failing loudly even where the absence is
     * tolerated (the {@code generates} bootstrap pass, dirigible #6539).
     *
     * @param context the generation context; without a repository or a project root there is nothing to
     *        read from and resolution falls back to convention rather than failing, so the answer is
     *        {@code true}
     * @param uses the {@code uses:} entry naming the owner model
     * @return {@code true} when either source has the owner's {@code .model}
     */
    public static boolean ownerModelExists(IntentGenerationContext context, UsesIntent uses) {
        if (context == null || context.getRepository() == null || context.getProjectRoot() == null) {
            return true;
        }
        IRepository repository = context.getRepository();
        String workspacePath = siblingModelPath(context.getProjectRoot(), uses.resolveProject(), uses.getModel());
        if (workspacePath != null && repository.getResource(workspacePath)
                                               .exists()) {
            return true;
        }
        return repository.getResource(registryModelPath(uses))
                         .exists();
    }

    /**
     * Who may read a cross-model target, and whether its label is kept out of tools (#9558) - read off
     * the owner's {@code .model}, from the same two sources as {@link #resolve}. An owner generated
     * before its model carried what is kept out of tools says nothing of it, and is regenerated to.
     *
     * @param context the generation context
     * @param uses the {@code uses:} entry naming the owner model
     * @param targetEntity the target entity
     * @param labelField the property the target is labelled by
     * @return the rules, or null when no readable model of the owner holds the entity, and when the one
     *         that does only projects it from a third model: no repository answers for it there
     */
    @SuppressWarnings("unchecked")
    public static ToolSupport.ReadRules readRules(IntentGenerationContext context, UsesIntent uses, String targetEntity,
            String labelField) {
        if (context == null || context.getRepository() == null || context.getProjectRoot() == null) {
            return null;
        }
        for (String path : java.util.Arrays.asList(siblingModelPath(context.getProjectRoot(), uses.resolveProject(), uses.getModel()),
                registryModelPath(uses))) {
            IResource resource = path == null ? null
                    : context.getRepository()
                             .getResource(path);
            if (resource == null || !resource.exists()) {
                continue;
            }
            List<Map<String, Object>> entities;
            try {
                Map<String, Object> root = GSON.fromJson(new String(resource.getContent(), StandardCharsets.UTF_8), Map.class);
                Map<String, Object> body = root == null ? null : (Map<String, Object>) root.get("model");
                entities = body == null ? null : (List<Map<String, Object>>) body.get("entities");
            } catch (RuntimeException e) {
                LOGGER.warn("Failed to read owner model [{}] for the read rules of [{}]", LoggedValue.of(path),
                        LoggedValue.of(targetEntity), e);
                continue;
            }
            for (Map<String, Object> entity : entities == null ? List.<Map<String, Object>>of() : entities) {
                if (targetEntity.equals(entity.get("name"))) {
                    if ("PROJECTION".equals(str(entity.get("type"), null))) {
                        return null;
                    }
                    return new ToolSupport.ReadRules(str(entity.get("roleRead"), ""), str(entity.get("roleWrite"), ""),
                            str(entity.get("perspectiveRole"), ""), List.of(str(entity.get(KEPT_OUT_OF_TOOLS), "").split(","))
                                                                        .contains(labelField));
                }
            }
        }
        return null;
    }

    /**
     * The model that OWNS an entity a cross-model target's model names (issue #7748): that model
     * itself, or - when the entity is a PROJECTION there, an entity of a third model - the model the
     * projection references, read off its {@code projectionReferencedModel}
     * ({@code /<project>/<alias>.model}). A payment's method lives in the payment-methods model, so its
     * picker's controller is that model's, never the payments model's.
     *
     * @param context the generation context; without a repository the named model is returned as is
     * @param uses the {@code uses:} entry naming the model the entity is named in
     * @param entityName the entity
     * @return the owning model, as a {@code uses:} entry
     */
    @SuppressWarnings("unchecked")
    public static UsesIntent owningModel(IntentGenerationContext context, UsesIntent uses, String entityName) {
        if (context == null || context.getRepository() == null || context.getProjectRoot() == null) {
            return uses;
        }
        IRepository repository = context.getRepository();
        for (String path : java.util.Arrays.asList(siblingModelPath(context.getProjectRoot(), uses.resolveProject(), uses.getModel()),
                registryModelPath(uses))) {
            IResource resource = path == null ? null : repository.getResource(path);
            if (resource == null || !resource.exists()) {
                continue;
            }
            Map<String, Object> root = GSON.fromJson(new String(resource.getContent(), StandardCharsets.UTF_8), Map.class);
            Map<String, Object> body = root == null ? null : (Map<String, Object>) root.get("model");
            List<Map<String, Object>> entities = body == null ? null : (List<Map<String, Object>>) body.get("entities");
            for (Map<String, Object> entity : entities == null ? List.<Map<String, Object>>of() : entities) {
                if (!entityName.equals(entity.get("name"))) {
                    continue;
                }
                String referenced = str(entity.get("projectionReferencedModel"), null);
                if (!"PROJECTION".equals(str(entity.get("type"), null)) || referenced == null) {
                    return uses;
                }
                String[] parts = referenced.replaceFirst("^/", "")
                                           .split("/");
                if (parts.length != 2 || !parts[1].endsWith(".model")) {
                    throw new IntentValidationException(List.of("Projection [" + entityName + "] in model [" + uses.getModel()
                            + "] references [" + referenced + "], which is not a /<project>/<model>.model path"));
                }
                UsesIntent owner = new UsesIntent();
                owner.setProject(parts[0]);
                owner.setModel(parts[1].substring(0, parts[1].length() - ".model".length()));
                return owner;
            }
        }
        return uses;
    }

    /**
     * The repository path of a sibling project's {@code <alias>.model}. {@code projectRoot} is
     * {@code /users/<user>/<workspace>/<thisProject>}; the owner is a sibling under the same workspace.
     */
    private static String siblingModelPath(String projectRoot, String project, String alias) {
        int lastSlash = projectRoot.lastIndexOf('/');
        if (lastSlash <= 0) {
            return null;
        }
        String workspaceRoot = projectRoot.substring(0, lastSlash);
        return modelPath(workspaceRoot, project, alias);
    }

    /**
     * The path of a model, refused when its project or alias leads outside the folder of the projects.
     */
    private static String modelPath(String projectsRoot, String project, String alias) {
        String relative = project + "/" + alias + ".model";
        if (RepositoryPath.normalizeRelative(relative)
                          .isEmpty()) {
            throw new IntentValidationException(
                    List.of("Model alias [" + alias + "] of project [" + project + "] leads outside the workspace"));
        }
        return projectsRoot + "/" + relative;
    }

    private static String str(Object value, String fallback) {
        if (value == null) {
            return fallback;
        }
        String s = String.valueOf(value);
        return s.isBlank() ? fallback : s;
    }

    /** Lower-cased helper retained for symmetry with callers that key on the alias. */
    static String lower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }
}
