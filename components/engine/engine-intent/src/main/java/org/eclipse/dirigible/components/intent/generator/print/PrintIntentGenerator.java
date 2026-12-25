/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator.print;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import org.eclipse.dirigible.components.intent.LoggedValue;
import org.eclipse.dirigible.components.intent.generator.IntentEntities;
import org.eclipse.dirigible.components.intent.generator.IntentGenerationContext;
import org.eclipse.dirigible.components.intent.generator.IntentNaming;
import org.eclipse.dirigible.components.intent.generator.IntentTargetGenerator;
import org.eclipse.dirigible.components.intent.generator.edm.CrossModelSupport;
import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.FieldIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.RelationIntent;
import org.eclipse.dirigible.components.intent.model.UsesIntent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Emits one standard print template per document (header-items) entity — the document-template DSL
 * counterpart of the entity's Harmonia document view. The file is written into the project's
 * {@code doc/} folder at the exact path it must occupy in the CMS
 * ({@code doc/Templates/<Entity>/Print/en/standard.print}): on publish engine-document's
 * {@code PrintTemplateSynchronizer} seeds it into every tenant's CMS as the immutable version
 * {@code Templates/<Entity>/Print/en/standard@<version>.print}, beside the versions shipped before;
 * a tenant customises a duplicate of it and selects which layout prints (Settings → Print
 * Templates).
 *
 * <p>
 * The template is written <b>once and never regenerated over</b> (via
 * {@link IntentGenerationContext#writeModelFileIfAbsent(String, String)}, like the developer-owned
 * {@code .settings} file): a printed business document is a formatted, audited artifact the
 * developer adapts by hand, so a later Generate must not overwrite it — and a new model field must
 * not silently appear on an already-designed invoice. The emitted file is deliberately a minimal
 * starting point (a per-tenant CMS seed to be adapted), not a ready-to-use layout.
 *
 * <p>
 * Document masters are detected exactly like the EDM generator's document layout: an entity is a
 * document master when it is the composition parent of a child entity named {@code *Item}.
 *
 * <p>
 * The data contract the template binds against (assembled by the Print action from the already
 * loaded page state): a {@code document} object with the header entity's PascalCase properties
 * (relation FKs already resolved to display labels by the client) and an {@code items} list with
 * the line-item properties.
 */
@Component
@Order(800)
public class PrintIntentGenerator implements IntentTargetGenerator {

    private static final Logger LOGGER = LoggerFactory.getLogger(PrintIntentGenerator.class);

    @Override
    public String name() {
        return "print";
    }

    @Override
    public void generate(IntentGenerationContext context) {
        IntentModel model = context.getModel();
        Map<EntityIntent, EntityIntent> masters = documentMasters(model);
        for (Map.Entry<EntityIntent, EntityIntent> master : masters.entrySet()) {
            // The CMS-mirroring path under doc/: Templates/<Entity>/Print/en/standard.print.
            String fileName = "doc/Templates/" + master.getKey()
                                                       .getName()
                    + "/Print/en/standard.print";
            Map<String, EntityIntent> byName = IntentEntities.byName(model);
            Predicate<RelationIntent> crossModelLabelled = relation -> isLabelledByItsOwner(relation, context);
            context.writeModelFileIfAbsent(fileName, buildTemplate(master.getKey(), master.getValue(), byName, crossModelLabelled));
            LOGGER.debug("Generated standard print template [{}]", LoggedValue.of(fileName));
            unlabelledRelations(master.getKey(), master.getKey(), byName, crossModelLabelled).forEach(context::addIssue);
            unlabelledRelations(master.getKey(), master.getValue(), byName, crossModelLabelled).forEach(context::addIssue);
        }
    }

    /**
     * The warnings for the to-one relations of {@code entity} (the document or its line) that the
     * standard template of {@code document} does not carry because the target resolves no label by the
     * print rule: the views would show such a relation by its key, which a printed document must not. A
     * relation to another model is taken as labelled here - the four-argument form asks its owner.
     */
    public static List<String> unlabelledRelations(EntityIntent document, EntityIntent entity, Map<String, EntityIntent> byName) {
        return unlabelledRelations(document, entity, byName, relation -> true);
    }

    /**
     * {@link #unlabelledRelations(EntityIntent, EntityIntent, Map)} where a relation to another model
     * is asked of its owner: one whose target the owner gives no label a printout may carry is reported
     * too.
     *
     * @param document the document master
     * @param entity the document or its line-items entity
     * @param byName all entities by name
     * @param crossModelLabelled whether a relation to another model's entity resolves a print label
     * @return the warnings, empty when every relation is carried
     */
    public static List<String> unlabelledRelations(EntityIntent document, EntityIntent entity, Map<String, EntityIntent> byName,
            Predicate<RelationIntent> crossModelLabelled) {
        List<String> warnings = new ArrayList<>();
        String where = entity == document ? document.getName() : entity.getName() + " of " + document.getName();
        for (RelationIntent relation : entity.getRelations()) {
            if (isToOne(relation) && relation.getName() != null && relation.getTo() != null
                    && (isCrossModel(relation) || byName.containsKey(relation.getTo()))
                    && !isLabeled(relation, byName, crossModelLabelled)) {
                warnings.add("The standard print template of " + document.getName() + " does not carry the relation " + relation.getName()
                        + " (" + where + "): " + relation.getTo() + " has no label to print it by - give " + relation.getTo()
                        + (isCrossModel(relation) ? " (model " + relation.getModel() + ")" : "")
                        + " a name field, a label: expression, a field with function: DocumentTitle or an unrestricted string field."
                        + " An existing standard.print is kept as it is.");
            }
        }
        return warnings;
    }

    /**
     * The document masters of the model: entities that own the document's line-items, mapped to that
     * items entity (in declaration order). An items entity is one flagged
     * {@code function: DocumentItem} or (legacy) named {@code *Item}; additionally, a master flagged
     * {@code function: Document} with a single composition child adopts that child. Same resolution the
     * EDM generator uses.
     *
     * @param model the parsed intent model
     * @return master entity to items entity, in declaration order
     */
    public static Map<EntityIntent, EntityIntent> documentMasters(IntentModel model) {
        Map<String, EntityIntent> byName = new LinkedHashMap<>();
        for (EntityIntent entity : model.getEntities()) {
            if (entity.getName() != null) {
                byName.put(entity.getName(), entity);
            }
        }
        Map<EntityIntent, EntityIntent> masters = new LinkedHashMap<>();
        for (EntityIntent child : model.getEntities()) {
            String childName = child.getName();
            if (childName == null || !(child.isDocumentItem() || childName.endsWith("Item"))) {
                continue;
            }
            EntityIntent parent = compositionParentOf(child, byName);
            if (parent != null && !masters.containsKey(parent)) {
                masters.put(parent, child);
            }
        }
        for (EntityIntent master : model.getEntities()) {
            if (!master.isDocument() || masters.containsKey(master)) {
                continue;
            }
            EntityIntent sole = soleCompositionChild(master, model.getEntities(), byName);
            if (sole != null) {
                masters.put(master, sole);
            }
        }
        return masters;
    }

    /**
     * The entity targeted by {@code child}'s first {@code composition: true} to-one relation, or null.
     */
    private static EntityIntent compositionParentOf(EntityIntent child, Map<String, EntityIntent> byName) {
        for (RelationIntent relation : child.getRelations()) {
            boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
            if (toOne && relation.isComposition() && relation.getTo() != null) {
                return byName.get(relation.getTo());
            }
        }
        return null;
    }

    /** The single composition child of {@code master}, or null when it has zero or several. */
    private static EntityIntent soleCompositionChild(EntityIntent master, java.util.List<EntityIntent> entities,
            Map<String, EntityIntent> byName) {
        EntityIntent only = null;
        for (EntityIntent entity : entities) {
            if (compositionParentOf(entity, byName) == master) {
                if (only != null) {
                    return null;
                }
                only = entity;
            }
        }
        return only;
    }

    /**
     * Builds the standard template for one document master. Every placeholder the scaffold emits is a
     * key the generated print feeder actually puts (the scaffold/feeder contract): the primary key is
     * never referenced (the feeder deliberately excludes it), and a same-model relation appears only
     * when its target resolves a label - a dead {@code {{...}}} renders as an empty value that a
     * template author then hunts through the whole pipeline.
     *
     * @param master the header entity
     * @param items the line-items entity
     * @param byName all entities by name (to resolve a relation target's label)
     * @return the {@code .print} template source
     */
    public static String buildTemplate(EntityIntent master, EntityIntent items, Map<String, EntityIntent> byName) {
        return buildTemplate(master, items, byName, relation -> true);
    }

    /**
     * {@link #buildTemplate(EntityIntent, EntityIntent, Map)} where a relation to another model is
     * asked of its owner: the feeder puts no label for a target whose only text is a field the owner
     * restricts, so the scaffold omits that relation as it omits an unlabelled one of this model.
     *
     * @param master the header entity
     * @param items the line-items entity
     * @param byName all entities by name (to resolve a relation target's label)
     * @param crossModelLabelled whether a relation to another model's entity resolves a print label
     * @return the {@code .print} template source
     */
    public static String buildTemplate(EntityIntent master, EntityIntent items, Map<String, EntityIntent> byName,
            Predicate<RelationIntent> crossModelLabelled) {
        String label = IntentNaming.humanize(master.getName());
        StringBuilder template = new StringBuilder(4096);
        template.append("<!-- Standard print template for ")
                .append(label)
                .append(", generated from the intent model.\n")
                .append("     Each published version is seeded into the CMS under Templates/")
                .append(master.getName())
                .append("/Print/<lang>/ as an\n")
                .append("     immutable standard@<version>.print. To customize it, duplicate it in Settings > Print Templates,\n")
                .append("     edit the copy there and set it active - an edit to a shipped version is not kept.\n")
                .append(PrintLogo.comment())
                .append("     -->\n");
        template.append("<document id=\"")
                .append(IntentNaming.upperSnake(master.getName())
                                    .toLowerCase()
                                    .replace('_', '-'))
                .append("-print\">\n");
        template.append("    <page width=\"595\" height=\"842\" padding=\"40\">\n\n");

        // Header: the humanized title on the left, the document number (when a documentTitle field
        // exists) on the right - the classic printed-document header line.
        FieldIntent number = documentTitleField(master);
        template.append("        <header>\n");
        if (number != null) {
            template.append("            <row>\n");
            template.append("                <stack width=\"*\">\n");
            PrintLogo.append(template, "                    ");
            template.append("                    <text style=\"title\">")
                    .append(escape(label))
                    .append("</text>\n");
            template.append("                </stack>\n");
            template.append("                <stack width=\"*\">\n");
            template.append("                    <text align=\"right\" style=\"subtitle\">{{document.")
                    .append(IntentNaming.pascalCase(number.getName()))
                    .append("}}</text>\n");
            template.append("                </stack>\n");
            template.append("            </row>\n");
        } else {
            PrintLogo.append(template, "            ");
            template.append("            <text style=\"title\">")
                    .append(escape(label))
                    .append("</text>\n");
        }
        template.append("            <line/>\n");
        template.append("        </header>\n\n");

        // Header data in two columns: the plain non-aggregate fields on the left, the to-one
        // relation labels on the right - two weighted stacks instead of one long field list.
        List<String> plainFields = new ArrayList<>();
        for (FieldIntent field : master.getFields()) {
            if (field.isPrimaryKey() || field.isAggregate() || field == number) {
                continue;
            }
            plainFields.add(field.getName());
        }
        List<String> relationFields = new ArrayList<>();
        for (RelationIntent relation : master.getRelations()) {
            if (!isToOne(relation) || relation.getName() == null) {
                continue;
            }
            // The feeder labels a same-model relation only when its target resolves a label property
            // (name / label: / DocumentTitle); without one, a bare {{document.<Relation>}} would render
            // an empty value - so the scaffold omits the field instead of emitting a dead placeholder.
            // A cross-model target is labeled by what its owner model names it by, on the same rule.
            if (isLabeled(relation, byName, crossModelLabelled)) {
                relationFields.add(relation.getName());
            }
        }
        if (!plainFields.isEmpty() && !relationFields.isEmpty()) {
            template.append("        <row gap=\"16\">\n");
            template.append("            <stack width=\"*\">\n");
            for (String name : plainFields) {
                appendField(template, "                ", name);
            }
            template.append("            </stack>\n");
            template.append("            <stack width=\"*\">\n");
            for (String name : relationFields) {
                appendField(template, "                ", name);
            }
            template.append("            </stack>\n");
            template.append("        </row>\n\n");
        } else {
            template.append("        <section>\n");
            for (String name : plainFields) {
                appendField(template, "            ", name);
            }
            for (String name : relationFields) {
                appendField(template, "            ", name);
            }
            template.append("        </section>\n\n");
        }

        // line items - left out when the line has nothing to print: a table without columns renders
        // rows without cells
        List<ItemColumn> itemColumns = itemColumns(items, byName, crossModelLabelled);
        if (!itemColumns.isEmpty()) {
            template.append("        <table source=\"items\">\n");
            for (int i = 0; i < itemColumns.size(); i++) {
                ItemColumn column = itemColumns.get(i);
                String width = i == 0 ? "3*" : "*";
                String align = column.numeric() ? " align=\"right\"" : "";
                template.append("            <column width=\"")
                        .append(width)
                        .append("\"")
                        .append(align)
                        .append(" label=\"")
                        .append(escape(IntentNaming.humanize(column.name())))
                        .append("\">{{")
                        .append(IntentNaming.pascalCase(column.name()))
                        .append("}}</column>\n");
            }
            template.append("        </table>\n\n");
        }

        // totals: aggregate fields, the last one emphasized as the document total
        List<FieldIntent> aggregates = new ArrayList<>();
        for (FieldIntent field : master.getFields()) {
            if (field.isAggregate()) {
                aggregates.add(field);
            }
        }
        if (!aggregates.isEmpty()) {
            FieldIntent total = totalField(aggregates);
            // Totals as label/value COLUMNS (a row of weighted stacks - 2* spacer, labels, values)
            // so the figures align under each other; a right-aligned label:value line per total
            // leaves the values ragged.
            if (aggregates.size() > 1) {
                template.append("        <row>\n");
                template.append("            <stack width=\"2*\">\n");
                template.append("            </stack>\n");
                template.append("            <stack width=\"*\">\n");
                for (FieldIntent aggregate : aggregates) {
                    if (aggregate == total) {
                        continue;
                    }
                    template.append("                <text align=\"right\">")
                            .append(escape(IntentNaming.humanize(aggregate.getName())))
                            .append(":</text>\n");
                }
                template.append("            </stack>\n");
                template.append("            <stack width=\"*\">\n");
                for (FieldIntent aggregate : aggregates) {
                    if (aggregate == total) {
                        continue;
                    }
                    template.append("                <text align=\"right\">{{document.")
                            .append(IntentNaming.pascalCase(aggregate.getName()))
                            .append("}}</text>\n");
                }
                template.append("            </stack>\n");
                template.append("        </row>\n");
            }
            template.append("        <total align=\"right\">")
                    .append(escape(IntentNaming.humanize(total.getName())))
                    .append(": {{document.")
                    .append(IntentNaming.pascalCase(total.getName()))
                    .append("}}</total>\n\n");
        }

        // Footer: the label plus the document number when one exists. NEVER the primary key - the
        // feeder deliberately excludes it, so {{document.Id}} would be a dead placeholder.
        template.append("        <footer>\n");
        template.append("            <text align=\"center\">")
                .append(escape(label));
        if (number != null) {
            template.append(" {{document.")
                    .append(IntentNaming.pascalCase(number.getName()))
                    .append("}}");
        }
        template.append("</text>\n");
        template.append("        </footer>\n\n");
        template.append("    </page>\n");
        template.append("</document>\n");
        return template.toString();
    }

    private static void appendField(StringBuilder template, String indent, String name) {
        template.append(indent)
                .append("<field label=\"")
                .append(escape(IntentNaming.humanize(name)))
                .append("\">{{document.")
                .append(IntentNaming.pascalCase(name))
                .append("}}</field>\n");
    }

    /** An items-table column: the line property it prints and whether it is right-aligned. */
    private record ItemColumn(String name, boolean numeric) {
    }

    /**
     * The line-item columns: every field except the PK, then every to-one relation printed by its
     * target's label (as the header relations are); the composition back-reference to the document
     * never shows.
     */
    private static List<ItemColumn> itemColumns(EntityIntent items, Map<String, EntityIntent> byName,
            Predicate<RelationIntent> crossModelLabelled) {
        List<ItemColumn> columns = new ArrayList<>();
        for (FieldIntent field : items.getFields()) {
            if (!field.isPrimaryKey()) {
                columns.add(new ItemColumn(field.getName(), isNumeric(field)));
            }
        }
        for (RelationIntent relation : items.getRelations()) {
            if (isToOne(relation) && relation.getName() != null && isLabeled(relation, byName, crossModelLabelled)) {
                columns.add(new ItemColumn(relation.getName(), false));
            }
        }
        return columns;
    }

    /**
     * Whether the feeder puts a label for the relation: a same-model target resolves a label property,
     * a cross-model one is labeled by what its owner model names it by.
     */
    private static boolean isLabeled(RelationIntent relation, Map<String, EntityIntent> byName,
            Predicate<RelationIntent> crossModelLabelled) {
        return isCrossModel(relation) ? relation.getTo() == null || crossModelLabelled.test(relation)
                : !IntentEntities.labelFieldOf(byName.get(relation.getTo()), relation)
                                 .isEmpty();
    }

    private static boolean isCrossModel(RelationIntent relation) {
        return relation.getModel() != null && !relation.getModel()
                                                       .isBlank();
    }

    /**
     * Whether the feeder puts a label for a relation to another model's entity - the question
     * {@code PrintFeederSupport} answers for the node: the owner's print label, or the convention
     * ({@code Name}) where the model does not declare the {@code uses:}.
     */
    private static boolean isLabelledByItsOwner(RelationIntent relation, IntentGenerationContext context) {
        for (UsesIntent uses : context.getModel()
                                      .getUses()) {
            if (relation.getModel()
                        .equals(uses.getModel())) {
                return !CrossModelSupport.resolve(context, uses, relation.getTo())
                                         .printLabelField()
                                         .isEmpty();
            }
        }
        return true;
    }

    private static FieldIntent documentTitleField(EntityIntent master) {
        for (FieldIntent field : master.getFields()) {
            if (field.isDocumentTitle()) {
                return field;
            }
        }
        return null;
    }

    /** The field named {@code total} when present, else the last aggregate. */
    private static FieldIntent totalField(List<FieldIntent> aggregates) {
        for (FieldIntent aggregate : aggregates) {
            if ("total".equalsIgnoreCase(aggregate.getName())) {
                return aggregate;
            }
        }
        return aggregates.get(aggregates.size() - 1);
    }

    private static boolean isToOne(RelationIntent relation) {
        return ("manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind())) && !relation.isComposition();
    }

    private static boolean isNumeric(FieldIntent field) {
        return switch (field.getType() == null ? "" : field.getType()) {
            case "integer", "int", "long", "decimal", "double" -> true;
            default -> false;
        };
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;")
                   .replace("<", "&lt;")
                   .replace(">", "&gt;")
                   .replace("\"", "&quot;");
    }
}
