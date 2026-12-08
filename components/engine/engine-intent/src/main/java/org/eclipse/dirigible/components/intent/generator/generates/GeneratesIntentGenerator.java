/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator.generates;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.base.helpers.JsonHelper;
import org.eclipse.dirigible.components.intent.LoggedValue;
import org.eclipse.dirigible.components.intent.generator.GeneratesBootstrap;
import org.eclipse.dirigible.components.intent.generator.GeneratesGuardSupport;
import org.eclipse.dirigible.components.intent.generator.IntentGenerationContext;
import org.eclipse.dirigible.components.intent.generator.IntentNaming;
import org.eclipse.dirigible.components.intent.generator.ReportItemsSupport;
import org.eclipse.dirigible.components.intent.generator.IntentTargetGenerator;
import org.eclipse.dirigible.components.intent.generator.action.ActionPlaceholders;
import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.GeneratesIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.RelationIntent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Materializes the <b>client half</b> of each {@code generates} (create-from) action: a
 * contribution to the app's {@code <project>-custom-action} extension point - one
 * {@code <name>-generate-action.extension} plus one {@code <name>-generate-action.json} (the action
 * descriptor). Unlike a plain {@link org.eclipse.dirigible.components.intent.model.ActionIntent}
 * the descriptor carries an {@code endpoint} (not a {@code page}): the shared {@code customActions}
 * store POSTs the selected record's id to that endpoint and toasts the result rather than opening a
 * dialog.
 *
 * <p>
 * The dialog's own texts are carried when declared (issue #9197): {@code description}, the run
 * button's {@code submit} caption and each prompt entry's {@code help}, with the catalog key they
 * are translated under ({@code texts}) and the {@code recordFields} the description's
 * {@code {property}} placeholders read off the record.
 *
 * <p>
 * The endpoint is the REST {@code @Controller} generated (server half) from the {@code .glue}
 * file's {@code generates} collection by the {@code template-application-events-java} template,
 * served under {@code /services/java/<project>/gen/events/<module>/<ClassName>Generate/run}
 * (mirroring the inbound webhook URL layout).
 *
 * <p>
 * Idempotent: identical input always produces byte-identical output. The {@code .extension} files
 * are intent-owned (see
 * {@link org.eclipse.dirigible.components.intent.generator.IntentGenerationService}), so a
 * generates action removed from the intent is scrubbed on the next Generate.
 */
@Component
@Order(460)
public class GeneratesIntentGenerator implements IntentTargetGenerator {

    private static final Logger LOGGER = LoggerFactory.getLogger(GeneratesIntentGenerator.class);

    @Override
    public String name() {
        return "generates";
    }

    @Override
    public void generate(IntentGenerationContext context) {
        IntentModel model = context.getModel();
        if (model.getGenerates()
                 .isEmpty()) {
            return;
        }
        String project = context.getProjectName();
        Map<String, EntityIntent> byName = new LinkedHashMap<>();
        for (EntityIntent entity : model.getEntities()) {
            byName.put(entity.getName(), entity);
        }
        for (GeneratesIntent g : model.getGenerates()) {
            String name = g.getName();
            if (name == null || name.isBlank()) {
                LOGGER.warn("Skipping generates action with no name");
                continue;
            }
            if (GeneratesBootstrap.skipped(g, model, context)) {
                // The bootstrap pass of a mutual cross-model cycle (dirigible #6539) left the server
                // controller out, so the button must go with it: a descriptor whose endpoint does not
                // exist is a click that 404s. The glue generator already reported the skip.
                LOGGER.debug("Generates action [{}] is skipped by the bootstrap pass - contributing no client action",
                        LoggedValue.of(name));
                continue;
            }
            if (!g.hasButton()) {
                // Event-driven only (issue #6711): the create-from runs by itself, so there is no button
                // to contribute - and contributing one anyway would offer the user a click that only
                // re-reads the document the event already created.
                LOGGER.debug("Generates action [{}] is event-driven with no button - contributing no client action", LoggedValue.of(name));
                continue;
            }
            String fileBase = name + "-generate-action";
            String modulePath = project + "/" + fileBase + ".json";
            // The button renders on the SOURCE entity's view, so it must be contributed to the
            // custom-action point that view reads. For a cross-model source (`fromUses:`) that view is
            // generated by the OWNER project, whose point is <owner>-custom-action - contributing to our
            // own point would emit a descriptor no view ever fetches. The descriptor file itself still
            // lives in this project; only the point it registers on belongs to the owner.
            String actionPoint = g.isCrossModelSource() ? resolveProject(model, g.getFromUses()) : project;
            context.writeModelFile(fileBase + ".extension", buildExtensionJson(project, actionPoint, modulePath, g));
            context.writeModelFile(fileBase + ".json",
                    buildDescriptorModule(project, IntentNaming.javaModule(context), g,
                            IntentNaming.customActionTranslationKey(project, context, name),
                            GeneratesGuardSupport.of(g, GeneratesGuardSupport.statusProperty(g, model, context)),
                            GeneratesGuardSupport.whenDescriptor(g, g.isCrossModelSource() ? null : byName.get(g.getFrom()), byName),
                            PromptColumns.of(g, model, context), IntentNaming.customActionTextsKey(project, context, name),
                            recordFields(g, byName.get(g.getForEntity()), model, context)));
            if (g.hasUndo() && g.readsReport()) {
                // The undo of what a run generated (#8329): a second button on the same record, served by
                // the same controller.
                String undoBase = ReportItemsSupport.undoName(g) + "-generate-action";
                String undoPath = project + "/" + undoBase + ".json";
                context.writeModelFile(undoBase + ".extension", buildExtensionJson(project, actionPoint, undoPath, g));
                context.writeModelFile(undoBase + ".json", buildUndoDescriptor(project, IntentNaming.javaModule(context), g,
                        IntentNaming.customActionTranslationKey(project, context, ReportItemsSupport.undoName(g))));
            }
        }
    }

    private static String buildUndoDescriptor(String project, String javaModule, GeneratesIntent g, String translationKey) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", project + "-" + g.getForEntity() + "-" + ReportItemsSupport.undoName(g));
        view.put("label", ReportItemsSupport.undoLabel(g));
        view.put("translation", Map.of("key", translationKey));
        view.put("endpoint", "/services/java/" + project + "/gen/events/" + javaModule + "/" + IntentNaming.pascalIdentifier(g.getName())
                + "Generate/undo");
        view.put("view", g.getForEntity());
        view.put("type", g.getScope());
        return JsonHelper.toJson(view);
    }

    /**
     * What the description's {@code {property}} placeholders read off the record the button is on
     * (issue #9197), keyed by placeholder, in the shape a {@code call:} action's descriptor carries:
     * the record's property and, for a to-one relation, the lookup its display text is read through.
     * Empty when the description names none.
     */
    private static Map<String, Object> recordFields(GeneratesIntent g, EntityIntent entity, IntentModel model,
            IntentGenerationContext context) {
        Map<String, Object> fields = new LinkedHashMap<>();
        for (String placeholder : ActionPlaceholders.in(g.getDescription())) {
            Map<String, Object> field = new LinkedHashMap<>();
            field.put("property", ActionPlaceholders.property(entity, placeholder));
            RelationIntent relation = ActionPlaceholders.relation(entity, placeholder);
            if (relation != null) {
                field.put("lookup", PromptColumns.toOneLookup(relation, model, context));
            }
            fields.put(placeholder, field);
        }
        return fields;
    }

    /** The project owning a {@code uses:} alias (its {@code project:}, defaulting to the alias). */
    private static String resolveProject(IntentModel model, String alias) {
        for (org.eclipse.dirigible.components.intent.model.UsesIntent uses : model.getUses()) {
            if (alias.equals(uses.getModel())) {
                return uses.resolveProject();
            }
        }
        return alias; // parser rejects an undeclared alias; fall back to the convention
    }

    private static String buildExtensionJson(String project, String actionPoint, String modulePath, GeneratesIntent g) {
        Map<String, Object> extension = new LinkedHashMap<>();
        extension.put("module", modulePath);
        extension.put("extensionPoint", actionPoint + "-custom-action");
        extension.put("description", "Generate action [" + g.getName() + "] on [" + g.getForEntity() + "]"
                + (g.isCrossModelSource() ? " (contributed from [" + project + "])" : ""));
        return JsonHelper.toJson(extension);
    }

    private static String buildDescriptorModule(String project, String javaModule, GeneratesIntent g, String translationKey,
            GeneratesGuardSupport.Guard guard, List<Map<String, Object>> whenGuard, List<Map<String, Object>> promptColumns,
            String textsKey, Map<String, Object> recordFields) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", project + "-" + g.getForEntity() + "-" + g.getName());
        String label = IntentNaming.customActionLabel(g.getName(), g.getLabel());
        view.put("label", label);
        // The renderer shows T(translation.key, label) - untranslated apps keep the raw label.
        view.put("translation", Map.of("key", translationKey));
        // The server controller (server half) is served under gen/events; NOT the entity api base.
        view.put("endpoint", "/services/java/" + project + "/gen/events/" + javaModule + "/" + IntentNaming.pascalIdentifier(g.getName())
                + "Generate/run");
        view.put("view", g.getForEntity());
        view.put("type", g.getScope());
        if (g.getIcon() != null && !g.getIcon()
                                     .isBlank()) {
            view.put("icon", g.getIcon());
        }
        if (g.getOrder() != null) {
            view.put("order", g.getOrder());
        }
        if (g.isPrimary()) {
            // The record's filled button when it applies (#8119) - emitted only when declared, so a
            // descriptor without it is byte-identical to before.
            view.put("primary", true);
        }
        if (guard != null) {
            // The from-status guard (issue #7068): the button stops offering itself on a record the
            // action would refuse - a proforma already INVOICED must not carry a live "Generate
            // Invoice". The descriptor carries the source's status FK and the ids, so the shared
            // customActions store decides it from the record it already has, with no extra request;
            // the generated controller's 409 stays the contract for every other caller.
            view.put("guard", guard.descriptor());
        }
        if (whenGuard != null) {
            // The guard on the source's own values (issue #7992): the button stops offering itself on a
            // record the condition refuses - a paused template must not carry a live "Create now". Its
            // terms are compared as text off the record the page already holds; the generated
            // controller's 409 stays the contract for every other caller.
            view.put("when", whenGuard);
        }
        if (g.hasDescription()) {
            // What the action does (issue #9197), under the title of its prompt or confirm dialog, in the
            // default language. Emitted only when declared, as every key below: a descriptor without them
            // is byte-identical to before.
            view.put("description", g.getDescription());
        }
        if (g.hasSubmit()) {
            view.put("submit", g.getSubmit());
        }
        if (g.hasDialogTexts()) {
            // Where the catalog carries the dialog's texts: `description`, `submit` and
            // `help.<Property>` under this key, beside the label's.
            view.put("texts", Map.of("key", textsKey));
        }
        if (!recordFields.isEmpty()) {
            view.put("recordFields", recordFields);
        }
        if (g.hasPrompt()) {
            // Declared input form (issue #6685): the customActions store opens a dialog instead of the
            // plain confirm, rendering one control per entry. For a target that is a detail of this view
            // the descriptor carries only the authored names (PascalCased to the generated property
            // names) - control types, lookups and dependsOn metadata are resolved AT RUNTIME from the
            // target's own detail registration (App.detailsFor(view)); any other target carries its
            // controls in promptColumns below.
            view.put("prompt", PromptColumns.entries(g.getPrompt()));
            view.put("promptEntity", g.getTo());
            if (promptColumns != null) {
                // A target that is not a detail of this view - a standalone or a cross-model one (issue
                // #7748) - has no detail registration to type the dialog from, so the controls ride
                // the descriptor itself.
                view.put("promptColumns", promptColumns);
            }
        }
        // A JSON extension module: the view object itself, read by the views aggregation without a script
        // engine.
        return JsonHelper.toJson(view);
    }
}
