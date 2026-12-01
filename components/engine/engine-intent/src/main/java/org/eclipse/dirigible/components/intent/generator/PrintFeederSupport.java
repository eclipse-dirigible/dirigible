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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.dirigible.components.intent.generator.edm.CrossModelSupport;
import org.eclipse.dirigible.components.intent.generator.print.PrintIntentGenerator;
import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.FieldIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.RelationIntent;
import org.eclipse.dirigible.components.intent.model.UsesIntent;

/**
 * Builds the {@code printFeeders} glue collection: one descriptor per document (header-items)
 * master, driving the generated {@code gen/events/<Entity>PrintFeeder.java} controller. The feeder
 * loads the document record and its related graph through the generated repositories and assembles
 * the nested {@code {document, items}} payload the document-template engine
 * ({@code parsers/document}) binds — so a print template can dereference
 * {@code {{document.Customer.Address}}} instead of only a flat FK label.
 *
 * <p>
 * <b>Model-driven, not template-driven:</b> the feeder provides the master's whole reachable to-one
 * graph, not just the paths the current {@code .print} happens to reference — because the
 * {@code .print} is generate-once and adapted per tenant, so a hand-added path must resolve without
 * regenerating the feeder against the frozen template. For a <b>same-model</b> node the generated
 * Java is the audit artifact: it names, line by line, every repository loaded and every field put
 * on the payload.
 *
 * <p>
 * <b>A cross-model node's fields are NOT named one by one</b> (dirigible #6422). Naming them would
 * bake a snapshot of <i>another</i> model's schema into this model's compiled code: the owner is
 * generated on its own cycle, so the day it retires a field, every consumer's already-committed
 * {@code gen/} stops compiling — and because client Java compiles in one all-or-nothing batch, that
 * takes down every module's beans, not just the consumer's. Nothing regenerates the consumer in
 * between; the consumer never changed. So the template copies the loaded record's fields
 * <b>reflectively</b> instead, which (a) cannot go stale, and (b) lets a hand-adapted
 * {@code .print} see the owner's <i>current</i> fields rather than the set that existed when the
 * consumer was last generated. The audit is still explicit at the level that matters — the node
 * names the repository it loads and the key it hangs the record under.
 *
 * <p>
 * <b>Depth:</b> same-model relations recurse to depth 2 (cycle-guarded by entity name). A
 * cross-model relation of the document or of a line item reaches the same depth 2, but <b>not from
 * here</b> (dirigible #7752): this generator emits the depth-1 node only and flags it
 * {@code expandReferences}, and the template then asks the SDK
 * ({@code org.eclipse.dirigible.sdk.print.PrintRecords}) to follow the loaded record's own to-one
 * references - which the OWNER's generated entity declares on its fields
 * ({@code @org.eclipse.dirigible.sdk.db.Reference}). Reading the owner's relation graph out of its
 * {@code .model} here and emitting a node per relation would have named the owner's relations in
 * this model's source: the very snapshot the paragraph above rules out. A cross-model node reached
 * <i>through</i> a same-model relation (depth 2 already) is not expanded - that is the depth bound.
 *
 * <p>
 * <b>Audit columns:</b> an {@code audit: true} document carries its four injected columns
 * ({@code CreatedAt}, {@code CreatedBy}, {@code UpdatedAt}, {@code UpdatedBy}) on {@code document}
 * (dirigible #8609) - they are not authored fields, so they are appended to the root's scalars
 * here.
 *
 * <p>
 * The plan is <b>flattened</b> into an ordered node list (parent before child), each node carrying
 * its parent's entity/map variable, so the Velocity template renders it with a single pass and no
 * recursion.
 */
final class PrintFeederSupport {

    /** Maximum relation depth walked from the document master (root = 0). */
    private static final int MAX_DEPTH = 2;

    /**
     * The audit columns of an {@code audit: true} entity as the generated entity declares them
     * ({@code EdmIntentGenerator.auditProperties}), mapped to whether the column is a timestamp.
     */
    private static final Map<String, Boolean> AUDIT_SCALARS = auditScalars();

    private PrintFeederSupport() {}

    private static Map<String, Boolean> auditScalars() {
        Map<String, Boolean> audit = new LinkedHashMap<>();
        audit.put("CreatedAt", true);
        audit.put("CreatedBy", false);
        audit.put("UpdatedAt", true);
        audit.put("UpdatedBy", false);
        return java.util.Collections.unmodifiableMap(audit);
    }

    /**
     * One feeder descriptor per document master in the model.
     *
     * @param model the parsed intent model
     * @param byName entities indexed by name
     * @param compositionParents each entity's transitive composition parent (perspective resolution)
     * @param settings the project settings (the {@code access.extraRoles} of the read gate), or
     *        {@code null}
     * @param context the generation context (for cross-model {@code .model} resolution)
     * @return the {@code printFeeders} collection (possibly empty)
     */
    static List<Map<String, Object>> buildPrintFeeders(IntentModel model, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, IntentSettings settings, IntentGenerationContext context) {
        PermissionSupport.Gates gates = PermissionSupport.gates(model, settings);
        // The same project name the EDM generator prefixes the entities' convention roles with.
        String contextProject = context == null ? null : context.getProjectName();
        String projectName = contextProject != null && !contextProject.isBlank() ? contextProject : model.getName();
        List<Map<String, Object>> feeders = new ArrayList<>();
        for (Map.Entry<EntityIntent, EntityIntent> entry : PrintIntentGenerator.documentMasters(model)
                                                                               .entrySet()) {
            Map<String, Object> feeder = buildFeeder(entry.getKey(), entry.getValue(), model, byName, compositionParents, context);
            // The role gate of the endpoint (issue #7921): whoever the document's own controller lets read
            // it - its read gate or its write gate. Reading the document reads what it prints, so the
            // related records are not gated one by one.
            String entity = entry.getKey()
                                 .getName();
            String rolePerspective = IntentEntities.compositionPerspective(entity, compositionParents);
            feeder.put("readRoles", gates.readAccess(projectName, rolePerspective, entity));
            feeders.add(feeder);
        }
        return feeders;
    }

    private static Map<String, Object> buildFeeder(EntityIntent master, EntityIntent items, IntentModel model,
            Map<String, EntityIntent> byName, Map<String, String> compositionParents, IntentGenerationContext context) {
        Map<String, Object> feeder = new LinkedHashMap<>();
        feeder.put("className", master.getName());
        feeder.put("entity", master.getName());
        feeder.put("perspective", IntentEntities.resolvePerspective(master.getName(), compositionParents, model));
        feeder.put("rootScalars", rootScalarDescriptors(master));

        feeder.put("itemsEntity", items.getName());
        feeder.put("itemsPerspective", IntentEntities.resolvePerspective(items.getName(), compositionParents, model));
        feeder.put("itemsFkProperty", masterFkProperty(items, master.getName()));
        feeder.put("itemScalars", scalarDescriptors(items));

        List<Map<String, Object>> nodes = new ArrayList<>();
        Set<String> usedVars = new LinkedHashSet<>();
        Set<String> visited = new LinkedHashSet<>();
        visited.add(master.getName());
        for (RelationIntent relation : master.getRelations()) {
            addNode(relation, "root", "document", 1, model, byName, compositionParents, context, nodes, usedVars, visited);
        }
        feeder.put("nodes", nodes);
        feeder.put("itemNodes", buildItemNodes(items, master, model, byName, compositionParents, context, usedVars));
        // Drives the one reflective copy helper the template emits - only when a cross-model node needs it.
        feeder.put("hasCrossModel", hasCrossModel(feeder));
        // The payload is answered to its caller stripped, record by record, of what each entity withholds
        // from them. Recorded only when a record it loads may withhold something, so a feeder over entities
        // without a visibleTo: field generates what it always did.
        if (withholdsReads(master, items, model, byName, context)) {
            feeder.put("withholdsReads", true);
        }
        return feeder;
    }

    /**
     * One node per to-one relation of the LINE-ITEMS entity (its composition back-reference to the
     * master excluded - that is the document itself), so an items-table column can render the
     * relation's label ({@code {{Unit}}} - "1 month") or descend into its fields
     * ({@code {{Unit.Name}}}), exactly as the header relations resolve. Depth 1: an item relation feeds
     * its target's own record, not the target's further graph - except that a cross-model target's own
     * to-one references are followed at runtime, as for a header relation (see the class note).
     */
    private static List<Map<String, Object>> buildItemNodes(EntityIntent items, EntityIntent master, IntentModel model,
            Map<String, EntityIntent> byName, Map<String, String> compositionParents, IntentGenerationContext context,
            Set<String> usedVars) {
        List<Map<String, Object>> itemNodes = new ArrayList<>();
        for (RelationIntent relation : items.getRelations()) {
            if (!isToOne(relation) || relation.getName() == null || relation.getTo() == null) {
                continue;
            }
            if (relation.isComposition() && master.getName()
                                                  .equals(relation.getTo())) {
                continue; // the back-reference to the document - the header, not an item lookup
            }
            boolean crossModel = relation.getModel() != null && !relation.getModel()
                                                                         .isBlank();
            // Prefixed so an item relation named like a header one (Customer on both) cannot collide.
            String entityVar = uniqueVar("item" + IntentNaming.pascalCase(relation.getName()), usedVars);
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("entityVar", entityVar);
            node.put("mapVar", entityVar + "Map");
            node.put("fkProperty", IntentNaming.pascalCase(relation.getName()));
            node.put("keyInParent", IntentNaming.pascalCase(relation.getName()));
            node.put("entity", relation.getTo());
            node.put("crossModel", crossModel);
            if (crossModel) {
                UsesIntent uses = findUses(model, relation.getModel());
                CrossModelSupport.TargetInfo target = uses == null ? null : CrossModelSupport.resolve(context, uses, relation.getTo());
                node.put("model", relation.getModel());
                node.put("perspective", target != null ? target.perspectiveName() : relation.getTo());
                node.put("labelField", target != null ? target.labelField() : "Name");
                // No `scalars`: the template copies the owner's fields reflectively (see the class note).
                node.put("scalars", List.of());
                node.put("expandReferences", true);
            } else {
                EntityIntent target = byName.get(relation.getTo());
                node.put("model", "");
                node.put("perspective", IntentEntities.resolvePerspective(relation.getTo(), compositionParents, model));
                node.put("labelField", nameField(target));
                node.put("scalars", scalarDescriptors(target));
                node.put("expandReferences", false);
            }
            itemNodes.add(node);
        }
        return itemNodes;
    }

    /**
     * Whether a record the feeder loads may withhold a field from its caller: the document, its lines,
     * a record of this model they relate to, or one of another model whose owner restricts a field of
     * it (or cannot be read, since nothing then says it does not). A record reached through another
     * model's own references is the owner's to know about, and is stripped at runtime whenever this
     * says so.
     */
    private static boolean withholdsReads(EntityIntent master, EntityIntent items, IntentModel model, Map<String, EntityIntent> byName,
            IntentGenerationContext context) {
        if (IntentEntities.withholdsReads(master) || IntentEntities.withholdsReads(items)) {
            return true;
        }
        Set<String> visited = new LinkedHashSet<>();
        visited.add(master.getName());
        visited.add(items.getName());
        List<RelationIntent> pending = new ArrayList<>(master.getRelations());
        pending.addAll(items.getRelations());
        while (!pending.isEmpty()) {
            RelationIntent relation = pending.remove(0);
            if (!isToOne(relation) || relation.getTo() == null) {
                continue;
            }
            if (relation.getModel() != null && !relation.getModel()
                                                        .isBlank()) {
                UsesIntent uses = findUses(model, relation.getModel());
                if (uses == null || CrossModelSupport.resolve(context, uses, relation.getTo())
                                                     .withholdsReads()) {
                    return true;
                }
            } else if (visited.add(relation.getTo())) {
                EntityIntent target = byName.get(relation.getTo());
                if (IntentEntities.withholdsReads(target)) {
                    return true;
                }
                if (target != null) {
                    pending.addAll(target.getRelations());
                }
            }
        }
        return false;
    }

    /** Whether any header or item node is cross-model - drives the one reflective copy helper. */
    @SuppressWarnings("unchecked")
    private static boolean hasCrossModel(Map<String, Object> feeder) {
        boolean header = ((List<Map<String, Object>>) feeder.get("nodes")).stream()
                                                                          .anyMatch(node -> Boolean.TRUE.equals(node.get("crossModel")));
        boolean item = ((List<Map<String, Object>>) feeder.get("itemNodes")).stream()
                                                                            .anyMatch(node -> Boolean.TRUE.equals(node.get("crossModel")));
        return header || item;
    }

    /**
     * Append a relation node (and, for a same-model target within the depth budget, its own to-one
     * relations) in pre-order so every parent variable is materialised before the child that reads it.
     */
    private static void addNode(RelationIntent relation, String parentEntityVar, String parentMapVar, int depth, IntentModel model,
            Map<String, EntityIntent> byName, Map<String, String> compositionParents, IntentGenerationContext context,
            List<Map<String, Object>> nodes, Set<String> usedVars, Set<String> visited) {
        if (!isToOne(relation) || relation.getName() == null || relation.getTo() == null) {
            return;
        }
        boolean crossModel = relation.getModel() != null && !relation.getModel()
                                                                     .isBlank();
        String entityVar = uniqueVar(relation.getName(), usedVars);

        Map<String, Object> node = new LinkedHashMap<>();
        node.put("entityVar", entityVar);
        node.put("mapVar", entityVar + "Map");
        node.put("parentEntityVar", parentEntityVar);
        node.put("parentMapVar", parentMapVar);
        node.put("fkProperty", IntentNaming.pascalCase(relation.getName()));
        node.put("keyInParent", IntentNaming.pascalCase(relation.getName()));
        node.put("entity", relation.getTo());
        node.put("crossModel", crossModel);

        if (crossModel) {
            UsesIntent uses = findUses(model, relation.getModel());
            CrossModelSupport.TargetInfo target = uses == null ? null : CrossModelSupport.resolve(context, uses, relation.getTo());
            node.put("model", relation.getModel());
            node.put("perspective", target != null ? target.perspectiveName() : relation.getTo());
            node.put("labelField", target != null ? target.labelField() : "Name");
            // No `scalars`: the template copies the owner's fields reflectively (see the class note) -
            // the label is looked up on the copied map, so even a retired label field is a null, not a
            // compile error.
            node.put("scalars", List.of());
            // One hop further - the owner's own to-one relations - is followed at runtime from what the
            // owner's entity declares, never named here (see the class note). Only for a relation of the
            // document itself: a cross-model record met at depth 2 is the end of the walk.
            node.put("expandReferences", depth == 1);
            nodes.add(node);
        } else {
            EntityIntent target = byName.get(relation.getTo());
            node.put("model", "");
            node.put("perspective", IntentEntities.resolvePerspective(relation.getTo(), compositionParents, model));
            node.put("labelField", nameField(target));
            node.put("scalars", scalarDescriptors(target));
            node.put("expandReferences", false);
            nodes.add(node);
            if (depth < MAX_DEPTH && target != null && visited.add(target.getName())) {
                for (RelationIntent childRelation : target.getRelations()) {
                    addNode(childRelation, entityVar, entityVar + "Map", depth + 1, model, byName, compositionParents, context, nodes,
                            usedVars, visited);
                }
            }
        }
    }

    /**
     * The entity's own persistable fields as {@code {name, date}} descriptors (PascalCase name, primary
     * key excluded). {@code date} flags a {@code date}/{@code timestamp} field so the feeder emits its
     * ISO string ({@code .toString()}) rather than the Jackson array/epoch shape the print binder would
     * otherwise render verbatim; numeric fields stay raw so the binder's money formatting still
     * applies.
     */
    private static List<Map<String, Object>> scalarDescriptors(EntityIntent entity) {
        List<Map<String, Object>> scalars = new ArrayList<>();
        if (entity != null) {
            for (FieldIntent field : entity.getFields()) {
                if (!field.isPrimaryKey() && field.getName() != null) {
                    scalars.add(scalar(IntentNaming.pascalCase(field.getName()), isDateType(field.getType())));
                }
            }
        }
        return scalars;
    }

    /**
     * The document's own scalars, plus the four audit columns an {@code audit: true} entity is given by
     * the EDM generator (dirigible #8609). Those are not authored fields, so
     * {@link #scalarDescriptors(EntityIntent)} does not see them - and without them a print could not
     * name who compiled the document. The names and types are {@link #AUDIT_SCALARS}, the generated
     * entity's own; an authored field of the same name wins (the parser refuses that on an audited
     * entity, so this only keeps the descriptor list free of duplicates).
     */
    private static List<Map<String, Object>> rootScalarDescriptors(EntityIntent master) {
        List<Map<String, Object>> scalars = scalarDescriptors(master);
        if (!master.isAudited()) {
            return scalars;
        }
        Set<String> names = new LinkedHashSet<>();
        for (Map<String, Object> scalar : scalars) {
            names.add((String) scalar.get("name"));
        }
        for (Map.Entry<String, Boolean> audit : AUDIT_SCALARS.entrySet()) {
            if (names.add(audit.getKey())) {
                scalars.add(scalar(audit.getKey(), audit.getValue()));
            }
        }
        return scalars;
    }

    private static Map<String, Object> scalar(String name, boolean date) {
        Map<String, Object> descriptor = new LinkedHashMap<>();
        descriptor.put("name", name);
        descriptor.put("date", date);
        return descriptor;
    }

    private static boolean isDateType(String type) {
        return "date".equals(type) || "timestamp".equals(type);
    }

    /** The item's composition FK property (PascalCase) pointing back at the master. */
    private static String masterFkProperty(EntityIntent items, String masterName) {
        for (RelationIntent relation : items.getRelations()) {
            if (isToOne(relation) && relation.isComposition() && masterName.equals(relation.getTo())) {
                return IntentNaming.pascalCase(relation.getName());
            }
        }
        return masterName;
    }

    /**
     * The same-model to-one target's label property, resolved by the shared
     * {@link IntentEntities#labelFieldOf(EntityIntent)} - an authored {@code name} field, the stored
     * {@code Name} a {@code label:} generates, or the {@code DocumentTitle} field (so a document
     * back-reference labels as its number). Empty when nothing resolves - the template then omits the
     * {@code __label} put rather than emit an accessor for a field that does not exist (which would
     * fail {@code javac}).
     */
    private static String nameField(EntityIntent target) {
        return IntentEntities.labelFieldOf(target);
    }

    private static UsesIntent findUses(IntentModel model, String alias) {
        for (UsesIntent uses : model.getUses()) {
            if (alias.equals(uses.getModel())) {
                return uses;
            }
        }
        return null;
    }

    private static boolean isToOne(RelationIntent relation) {
        return "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
    }

    /** A readable, unique lower-camel Java variable name for the relation (suffixed on collision). */
    private static String uniqueVar(String relationName, Set<String> usedVars) {
        String base = decapitalize(IntentNaming.pascalCase(relationName));
        String candidate = base;
        int index = 2;
        while (!usedVars.add(candidate)) {
            candidate = base + index++;
        }
        return candidate;
    }

    private static String decapitalize(String value) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        return Character.toLowerCase(value.charAt(0)) + value.substring(1);
    }
}
