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

import org.eclipse.dirigible.commons.api.helpers.NamingHelper;
import org.eclipse.dirigible.components.ide.template.domain.GenerationTemplateMetadataSource;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.eclipse.dirigible.components.ide.template.service.model.ModelValues.asMaps;
import static org.eclipse.dirigible.components.ide.template.service.model.ModelValues.isTrue;
import static org.eclipse.dirigible.components.ide.template.service.model.ModelValues.str;
import static org.eclipse.dirigible.components.ide.template.service.model.ModelValues.strOr;
import static org.eclipse.dirigible.components.ide.template.service.model.ModelValues.truthy;

/**
 * Generates the glue artefacts of a model - the listeners, delegates, jobs and controllers that
 * wire an application's processes, notifications, roll-ups and postings together.
 *
 * <p>
 * Unlike the entity collections, a glue collection is not entity-shaped: each entry is a descriptor
 * the intent layer already resolved, so almost everything here is marshalling one descriptor into
 * one template context. What is genuinely computed is confined to a handful of places - the roll-up
 * coalescing, the aggregate variants, the period step of an expansion, and the fully-qualified
 * class names that only the generation layer knows the package layout for.
 *
 * <p>
 * Two conventions run through every case. A Java package segment is the <em>sanitized</em>
 * perspective, while an event topic keeps the <em>raw</em> perspective, because that is what the
 * repository publishes to. And a cross-model reference resolves against the owner model's
 * generation folder rather than this project's.
 */
class GlueGenerator {

    /**
     * The perspective every generated report backend is emitted under - the same literal the report
     * model adapter sets, and what puts a report repository in {@code gen/<report>/data/Reports/}.
     */
    private static final String REPORT_PERSPECTIVE = "Reports";

    /** The names of the collections this generator handles. */
    private static final List<String> COLLECTIONS = List.of("triggers", "resolvers", "fieldLoaders", "assignees", "taskRows", "rowFlows",
            "timerLoaders", "waits", "taskEnds", "aborts", "deleteAborts", "setters", "claimListeners", "stampListeners", "writers",
            "notifications", "schedules", "scheduleDelegates", "scheduleContinuations", "integrations", "inbound", "inboundMessages",
            "inboundFiles", "imports", "captures", "outbound", "exports", "stepEvents", "rollups", "expansions", "expansionCleanups",
            "settlements", "settlementListeners", "settlementCleanups", "generates", "generateEvents", "generateReopens",
            "generateLineReleases", "createItems", "transitions", "personalTransitions", "sends", "posts", "aggregates", "postings",
            "postingReopens", "postReopens", "periodReopenNotices", "printFeeders", "snapshots", "numbering", "resolves", "members");

    /** The renderer. */
    private final ModelTemplateRenderer renderer;

    /**
     * Instantiates a new glue generator.
     *
     * @param renderer the renderer
     */
    GlueGenerator(ModelTemplateRenderer renderer) {
        this.renderer = renderer;
    }

    /**
     * Tests whether a collection is a glue collection.
     *
     * @param collection the collection name
     * @return true when this generator handles it
     */
    static boolean handles(String collection) {
        return COLLECTIONS.contains(collection);
    }

    /**
     * Generates one glue collection.
     *
     * @param collection the collection name
     * @param source the template source
     * @param content the template content
     * @param model the model
     * @param parameters the generation parameters
     * @return the generated files, empty when the model declares nothing for this collection
     * @throws IOException when rendering fails
     */
    List<GeneratedFile> generate(String collection, GenerationTemplateMetadataSource source, String content, Map<String, Object> model,
            Map<String, Object> parameters) throws IOException {
        return switch (collection) {
            case "triggers" -> each(collection, source, content, model, parameters, GlueGenerator::bindTrigger);
            case "resolvers" -> each(collection, source, content, model, parameters, GlueGenerator::bindResolver);
            case "fieldLoaders" -> each(collection, source, content, model, parameters, GlueGenerator::bindFieldLoader);
            case "assignees" -> each(collection, source, content, model, parameters, GlueGenerator::bindAssignee);
            // Rendered by two templates: the delegate reading the rows and the listener withdrawing one.
            case "taskRows" -> each(collection, source, content, model, parameters, GlueGenerator::bindTaskRows);
            // Rendered by three templates: the delegates reading the rows and opening a row's chain, and the
            // listener ending the chain of a deleted row.
            case "rowFlows" -> each(collection, source, content, model, parameters, GlueGenerator::bindRowFlow);
            case "timerLoaders" -> each(collection, source, content, model, parameters, GlueGenerator::bindTimerLoader);
            case "waits" -> each(collection, source, content, model, parameters, GlueGenerator::bindWait);
            case "taskEnds" -> each(collection, source, content, model, parameters, GlueGenerator::bindTaskEnd);
            case "aborts" -> each(collection, source, content, model, parameters, GlueGenerator::bindAbort);
            case "deleteAborts" -> each(collection, source, content, model, parameters, GlueGenerator::bindDeleteAbort);
            case "setters" -> each(collection, source, content, model, parameters, GlueGenerator::bindSetter);
            case "claimListeners" -> each(collection, source, content, model, parameters, GlueGenerator::bindClaimListener);
            case "stampListeners" -> each(collection, source, content, model, parameters, GlueGenerator::bindStampListener);
            case "writers" -> each(collection, source, content, model, parameters, GlueGenerator::bindWriter);
            case "notifications" -> each(collection, source, content, model, parameters, GlueGenerator::bindNotification);
            case "schedules" -> each(collection, source, content, model, parameters, GlueGenerator::bindSchedule);
            case "scheduleDelegates" -> each(collection, source, content, model, parameters, GlueGenerator::bindScheduleDelegate);
            case "scheduleContinuations" -> each(collection, source, content, model, parameters, GlueGenerator::bindScheduleContinuation);
            case "integrations" -> each(collection, source, content, model, parameters, GlueGenerator::bindIntegration);
            case "inbound" -> each(collection, source, content, model, parameters, GlueGenerator::bindInbound);
            case "inboundMessages" -> each(collection, source, content, model, parameters, GlueGenerator::bindInboundMessage);
            case "inboundFiles" -> each(collection, source, content, model, parameters, GlueGenerator::bindInboundFile);
            case "imports" -> each(collection, source, content, model, parameters, GlueGenerator::bindImport);
            case "captures" -> each(collection, source, content, model, parameters, GlueGenerator::bindCapture);
            case "outbound" -> each(collection, source, content, model, parameters, GlueGenerator::bindOutbound);
            case "exports" -> each(collection, source, content, model, parameters, GlueGenerator::bindExport);
            case "stepEvents" -> each(collection, source, content, model, parameters, GlueGenerator::bindStepEvent);
            case "expansions" -> each(collection, source, content, model, parameters, GlueGenerator::bindExpansion);
            case "expansionCleanups" -> each(collection, source, content, model, parameters, GlueGenerator::bindExpansionCleanup);
            case "settlements" -> each(collection, source, content, model, parameters, GlueGenerator::bindSettlement);
            case "settlementListeners" -> each(collection, source, content, model, parameters, GlueGenerator::bindSettlementListener);
            // The payment's delete moment (issue #7061) - the same descriptor, rendered by its own
            // template, so a settlement contributes exactly one cleanup handler per collection entry.
            case "settlementCleanups" -> each(collection, source, content, model, parameters, GlueGenerator::bindSettlementListener);
            // All four collections carry the SAME create-from descriptors (generateEvents is the
            // event-driven subset, generateReopens the declared-reopen one, generateLineReleases the one
            // whose generated lines carry a consumed row), so they share one binding - the listeners and
            // the create-from they surround cannot be rendered from divergent data.
            case "generates", "generateEvents", "generateReopens", "generateLineReleases" -> each(collection, source, content, model,
                    parameters, GlueGenerator::bindGenerate);
            // A create-from descriptor too (#9194), plus the header's foreign key naming the source.
            case "createItems" -> each(collection, source, content, model, parameters, (item, context, generation) -> {
                bindGenerate(item, context, generation);
                context.put("viaProperty", str(item, "viaProperty"));
            });
            case "transitions" -> each(collection, source, content, model, parameters, GlueGenerator::bindTransition);
            // The owner's run from the personal surface (issue #8406): the same descriptor and the same
            // template as the power run, bound with the personal scope on top.
            case "personalTransitions" -> each(collection, source, content, model, parameters, GlueGenerator::bindPersonalTransition);
            case "sends" -> each(collection, source, content, model, parameters, GlueGenerator::bindSend);
            case "posts" -> each(collection, source, content, model, parameters, GlueGenerator::bindPost);
            // A posts: row's reopen sweep (#8772) renders the posting's sweep template, bound from the
            // row's descriptor in the posting's vocabulary.
            case "postReopens" -> each(collection, source, content, model, parameters, GlueGenerator::bindPostReopen);
            case "periodReopenNotices" -> each(collection, source, content, model, parameters, GlueGenerator::bindPeriodReopenNotice);
            // The reopen sweep renders from the posting it re-runs (#7703), so the two cannot
            // disagree about which documents qualify.
            case "postings", "postingReopens" -> each(collection, source, content, model, parameters, GlueGenerator::bindPosting);
            case "printFeeders" -> each(collection, source, content, model, parameters, GlueGenerator::bindPrintFeeder);
            case "snapshots" -> each(collection, source, content, model, parameters, GlueGenerator::bindSnapshot);
            case "numbering" -> each(collection, source, content, model, parameters, GlueGenerator::bindNumbering);
            case "resolves" -> each(collection, source, content, model, parameters, GlueGenerator::bindResolve);
            case "members" -> each(collection, source, content, model, parameters, GlueGenerator::bindMembers);
            case "rollups" -> rollups(source, content, model, parameters);
            case "aggregates" -> aggregates(source, content, model, parameters);
            default -> List.of();
        };
    }

    /**
     * Binds and renders one file per entry of a collection.
     *
     * @param collection the collection name
     * @param source the template source
     * @param content the template content
     * @param model the model
     * @param parameters the generation parameters
     * @param binder the per-entry binding
     * @return the generated files
     * @throws IOException when rendering fails
     */
    private List<GeneratedFile> each(String collection, GenerationTemplateMetadataSource source, String content, Map<String, Object> model,
            Map<String, Object> parameters, Binder binder) throws IOException {
        List<GeneratedFile> files = new ArrayList<>();
        for (Map<String, Object> item : asMaps(model.get(collection))) {
            Map<String, Object> context = ModelValues.copy(parameters);
            binder.bind(item, context, parameters);
            files.add(render(source, content, ModelValues.cleaned(context)));
        }
        return files;
    }

    /**
     * Renders one file.
     *
     * @param source the template source
     * @param content the template content
     * @param context the template context
     * @return the generated file
     * @throws IOException when rendering fails
     */
    private GeneratedFile render(GenerationTemplateMetadataSource source, String content, Map<String, Object> context) throws IOException {
        return new GeneratedFile(source.getLocation(), renderer.renderPath(source.getLocation(), source.getRename(), context),
                renderer.render(source, content, context));
    }

    /**
     * Binds a process trigger - the listener that starts a process when a record is created.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindTrigger(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "process", "entity", "perspective", "keyProperty", "businessKeyProperty", "generateBusinessKey", "topicSuffix",
                "subjectFields", "personalFkProperty", "personalIdentityProperty");
        bindEventGuard(context, item);
        context.put("javaPerspective", sanitize(item, "perspective"));
        // How the restart path turns the record id it receives as text into the repository's key type.
        // A descriptor written before the key type was recorded is an intent-generated one, whose keys
        // are integers.
        context.put("keyParse", keyParse(str(item, "keyType")));
        // The identity repository the listener resolves a personal task assignee through.
        if (truthy(item, "personalFkProperty")) {
            context.put("personalIdentityRepositoryClass", personalIdentityRepositoryClass(item, parameters));
        } else {
            context.remove("personalIdentityRepositoryClass");
        }
        context.put("relationLinks", relationLinks(item.get("relationLinks"), parameters));
        context.put("itemLinks", itemLinks(item.get("itemLinks"), parameters));
        // What a refused restart names (#9061); a .glue written before the keys has no catalog and names
        // the entity and the process by their humanized names.
        context.put("refusalCatalogJava", javaStringOrNull(strOr(item, "refusalCatalog", "")));
        context.put("entityLabelJava", labelJava(strOr(item, "entityLabel", NamingHelper.humanizeName(strOr(item, "entity", ""))),
                strOr(item, "entityLabelKey", "")));
        context.put("processLabelJava", labelJava(strOr(item, "processLabel", NamingHelper.humanizeName(strOr(item, "process", ""))),
                strOr(item, "processLabelKey", "")));
    }

    /**
     * Assembles the controller URL of each composition child whose lines a task form of the trigger's
     * process lists (issue #7907). A child lives in its master's model, so the URL is this project's.
     *
     * @param raw the declared links
     * @param parameters the generation parameters
     * @return the resolved links
     */
    private static List<Object> itemLinks(Object raw, Map<String, Object> parameters) {
        List<Object> links = new ArrayList<>();
        for (Map<String, Object> link : asMaps(raw)) {
            Map<String, Object> resolved = new LinkedHashMap<>();
            resolved.put("entity", link.get("entity"));
            resolved.put("url", "/services/java/" + str(parameters, "projectName") + "/gen/" + str(parameters, "javaGenFolderName")
                    + "/api/" + sanitize(link, "perspective") + "/" + str(link, "entity") + "Controller");
            links.add(resolved);
        }
        return links;
    }

    /**
     * The repository of the identity entity an entry's personal owner relation points at. A cross-model
     * target resolves against the owner model's generation folder.
     *
     * @param item the descriptor carrying the personal owner coordinates
     * @param parameters the generation parameters
     * @return the fully qualified repository class
     */
    private static String personalIdentityRepositoryClass(Map<String, Object> item, Map<String, Object> parameters) {
        return identityRepositoryClass(item, "personal", parameters);
    }

    /**
     * The repository of the identity entity whose coordinates an entry carries under the given key
     * prefix ({@code <prefix>TargetEntity}, {@code <prefix>TargetPerspective}, ...). A cross-model
     * target resolves against the owner model's generation folder.
     *
     * @param item the descriptor
     * @param prefix the prefix of the target coordinates
     * @param parameters the generation parameters
     * @return the fully qualified repository class
     */
    private static String identityRepositoryClass(Map<String, Object> item, String prefix, Map<String, Object> parameters) {
        String genFolder =
                truthy(item, prefix + "CrossModel") ? sanitize(item, prefix + "TargetModel") : str(parameters, "javaGenFolderName");
        return "gen." + genFolder + ".data." + sanitize(item, prefix + "TargetPerspective") + "." + str(item, prefix + "TargetEntity")
                + "Repository";
    }

    /**
     * Assembles the target controller URL of each to-one relation the trigger's task list links to. The
     * intent layer carries only logical names; the path layout is known here.
     *
     * @param raw the declared links
     * @param parameters the generation parameters
     * @return the resolved links
     */
    private static List<Object> relationLinks(Object raw, Map<String, Object> parameters) {
        List<Object> links = new ArrayList<>();
        for (Map<String, Object> link : asMaps(raw)) {
            boolean crossModel = truthy(link, "crossModel");
            String targetGenFolder = crossModel ? sanitize(link, "targetModel") : str(parameters, "javaGenFolderName");
            String targetProject = crossModel ? str(link, "targetProject") : str(parameters, "projectName");
            Map<String, Object> resolved = new LinkedHashMap<>();
            resolved.put("fkProperty", link.get("fkProperty"));
            resolved.put("labelField", link.get("labelField"));
            resolved.put("url", "/services/java/" + targetProject + "/gen/" + targetGenFolder + "/api/"
                    + sanitize(link, "targetPerspective") + "/" + str(link, "targetEntity") + "Controller");
            links.add(resolved);
        }
        return links;
    }

    /**
     * Binds a decision resolver - the delegate that publishes a referenced field before a gateway.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindResolver(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "process", "handler", "fkProperty", "targetEntity", "targetPerspective", "targetField", "targetIdAccessor",
                "variable", "ownerEntity", "ownerPerspective", "ownerKeyProperty", "ownerKeyAccessor");
        context.put("javaTargetPerspective", sanitize(item, "targetPerspective"));
        context.put("javaOwnerPerspective", sanitize(item, "ownerPerspective"));
        // A cross-model target's Entity/Repository live in the OWNER model's generation folder. Defaulted
        // rather than copied: a .glue written before this key existed carries none, and an absent key
        // renders as its own literal in Velocity - here, a package that does not compile.
        context.put("javaTargetGenFolder",
                truthy(item, "crossModel") ? sanitize(item, "targetModel") : str(parameters, "javaGenFolderName"));
    }

    /**
     * Binds an own-field decision loader - the delegate that loads the trigger record and publishes the
     * fields a gateway branches on.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindFieldLoader(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "process", "handler", "ownerEntity", "ownerPerspective", "ownerKeyProperty", "ownerKeyAccessor", "fields");
        context.put("javaOwnerPerspective", sanitize(item, "ownerPerspective"));
    }

    /**
     * Binds a user-task assignee resolver - the delegate that walks the trigger record's relations to
     * the person a task belongs to and publishes their login.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindAssignee(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "process", "step", "handler", "variable", "path", "ownerEntity", "ownerPerspective", "ownerKeyProperty",
                "ownerKeyAccessor", "firstFkProperty", "identityLocal", "identityProperty");
        context.put("javaOwnerPerspective", sanitize(item, "ownerPerspective"));
        context.put("hops", assigneeHops(item.get("hops"), parameters));
    }

    /**
     * Binds a user task asked once per row (#9891) - the delegate that reads the rows, with the person
     * each names, and the listener that withdraws a deleted one.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindTaskRows(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "process", "step", "variablePrefix", "handler", "deletedHandler", "path", "ownerEntity", "ownerPerspective",
                "ownerKeyProperty", "ownerKeyAccessor", "rowEntity", "rowPerspective", "rowKeyProperty", "rowFkProperty", "firstFkProperty",
                "identityLocal", "identityProperty");
        context.put("javaOwnerPerspective", sanitize(item, "ownerPerspective"));
        context.put("javaRowPerspective", sanitize(item, "rowPerspective"));
        context.put("hops", assigneeHops(item.get("hops"), parameters));
    }

    /**
     * Binds a chain of steps run once per row (#9891): the row is named to its steps as a trigger names
     * the record to those of the process.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindRowFlow(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "process", "step", "variablePrefix", "handler", "openHandler", "deletedHandler", "ownerEntity",
                "ownerPerspective", "ownerKeyProperty", "ownerKeyAccessor", "rowEntity", "rowPerspective", "rowKeyProperty",
                "rowKeyAccessor", "rowFkProperty", "subjectFields", "personalFkProperty", "personalIdentityProperty", "written");
        context.put("javaOwnerPerspective", sanitize(item, "ownerPerspective"));
        context.put("javaRowPerspective", sanitize(item, "rowPerspective"));
        if (truthy(item, "personalFkProperty")) {
            context.put("personalIdentityRepositoryClass", personalIdentityRepositoryClass(item, parameters));
        } else {
            context.remove("personalIdentityRepositoryClass");
        }
        context.put("relationLinks", relationLinks(item.get("relationLinks"), parameters));
        context.put("itemLinks", itemLinks(item.get("itemLinks"), parameters));
    }

    /**
     * Resolves each hop of an assignee walk to the generated classes it loads. The intent layer carries
     * only logical names; the package layout is known here, and a cross-model hop resolves against the
     * owner model's generation folder rather than this project's.
     *
     * @param raw the declared hops
     * @param parameters the generation parameters
     * @return the resolved hops
     */
    private static List<Object> assigneeHops(Object raw, Map<String, Object> parameters) {
        List<Object> hops = new ArrayList<>();
        for (Map<String, Object> hop : asMaps(raw)) {
            String genFolder = truthy(hop, "crossModel") ? sanitize(hop, "targetModel") : str(parameters, "javaGenFolderName");
            String qualified = "gen." + genFolder + ".data." + sanitize(hop, "perspective") + "." + str(hop, "entity");
            Map<String, Object> resolved = new LinkedHashMap<>();
            resolved.put("local", hop.get("local"));
            resolved.put("nextFkProperty", strOr(hop, "nextFkProperty", ""));
            resolved.put("entityClass", qualified + "Entity");
            resolved.put("repositoryClass", qualified + "Repository");
            hops.add(resolved);
        }
        return hops;
    }

    /**
     * Binds an expiry loader - the delegate that publishes the date a task's boundary timer binds to.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindTimerLoader(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "process", "handler", "ownerEntity", "ownerPerspective", "ownerKeyProperty", "ownerKeyAccessor", "variable");
        bindExpression(context, item, "due", "dueExpression", false);
        context.put("javaOwnerPerspective", sanitize(item, "ownerPerspective"));
    }

    /**
     * Binds a wait listener - the handler that correlates a parked catch event with the event that
     * resumes it.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindWait(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "process", "className", "messageName", "eventEntity", "eventPerspective", "eventKeyProperty", "topicSuffix",
                "viaFkProperty", "parentEntity", "parentPerspective");
        bindEventGuard(context, item);
        context.put("javaEventPerspective", sanitize(item, "eventPerspective"));
        context.put("javaParentPerspective", sanitize(item, "parentPerspective"));
    }

    /**
     * Binds a task-ending listener (#9247) - the handler that ends a waiting user task when an entity
     * event overtakes it. It resolves the process-carrying record exactly as a wait listener does, so
     * it carries the wait's keys plus the task it ends.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindTaskEnd(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        bindWait(item, context, parameters);
        copy(context, item, "task");
    }

    /**
     * Binds an abort listener - the handler that cancels an instance when the record reaches a matching
     * status.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindAbort(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "process", "entity", "perspective", "messageName", "statusMatchExpression");
        context.put("javaPerspective", sanitize(item, "perspective"));
    }

    /**
     * Binds a delete-abort listener - the handler that cancels a process's own instance when the row it
     * runs for is deleted.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindDeleteAbort(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "process", "entity", "perspective");
        context.put("javaPerspective", sanitize(item, "perspective"));
    }

    /**
     * Binds a field setter - the delegate that writes a literal, or a seed relation, onto the record.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindSetter(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "process", "className", "entity", "perspective", "keyProperty", "keyAccessor", "field", "value", "relation",
                "clear", "errorMessage", "now", "nowExpression", "via", "targetEntity", "targetPerspective", "targetKeyAccessor",
                "rollupStatus", "rollupDisplacedStatus", "rollupOwnedStatuses");
        copyJavaLiterals(context, item, "value");
        context.put("javaPerspective", sanitize(item, "perspective"));
        // A one-hop setter (#7934) writes through its target's repository, in the target's package.
        if (item.containsKey("targetPerspective")) {
            context.put("javaTargetPerspective", sanitize(item, "targetPerspective"));
        }
        // A set: map (#8042) writes all its members in one updateProperties.
        List<Map<String, Object>> assignments = asMaps(item.get("assignments"));
        if (!assignments.isEmpty()) {
            context.put("assignments", setterAssignments(assignments));
            context.put("readsErrorMessage", assignments.stream()
                                                        .anyMatch(assignment -> isTrue(assignment, "errorMessage")));
        }
    }

    /**
     * Binds a claim listener (#8461) - the task listener that moves the record into one status while
     * its user task is claimed and back when it is unclaimed.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindClaimListener(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "process", "userTask", "className", "entity", "perspective", "keyProperty", "keyAccessor", "field",
                "claimValue", "unclaimValue");
        context.put("javaPerspective", sanitize(item, "perspective"));
    }

    /**
     * Binds a stamp listener (#9248) - the task listener that writes who completed its user task, and
     * when, on the record. A completer written as a record resolves through the identity entity's
     * repository, in the owner model's generation folder when that entity is another model's.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindStampListener(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "process", "userTask", "className", "entity", "perspective", "keyProperty", "keyAccessor", "byField", "atField",
                "byFkProperty", "byTargetEntity", "byIdentityProperty", "byTargetKey", "rowsOf", "outcomeField");
        context.put("javaPerspective", sanitize(item, "perspective"));
        context.put("perRow", truthy(item, "rowsOf"));
        context.put("outcome", !strOr(item, "outcomeField", "").isEmpty());
        context.put("byLogin", !strOr(item, "byField", "").isEmpty());
        context.put("stampsAt", !strOr(item, "atField", "").isEmpty());
        boolean byRecord = truthy(item, "byFkProperty");
        context.put("byRecord", byRecord);
        if (byRecord) {
            context.put("byIdentityRepositoryClass", identityRepositoryClass(item, "by", parameters));
        } else {
            context.remove("byIdentityRepositoryClass");
        }
    }

    /**
     * Binds an identity entity's {@code members:} (#9180) - the tenant member handler that makes the
     * record of a member who signs in or whom the users snapshot reports, and writes what a removal and
     * an erasure write on it. The descriptor carries each value as data (the field, its SQL type, a
     * literal or the member facts it reads); the Java each one becomes is decided here.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindMembers(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "className", "entity", "perspective", "keyProperty", "identityProperty");
        context.put("javaPerspective", sanitize(item, "perspective"));
        boolean signIn = truthy(item, "createOnSignIn");
        boolean snapshot = truthy(item, "createOnSnapshot");
        context.put("createOnSignIn", signIn);
        context.put("createOnSnapshot", snapshot);
        context.put("creates", signIn || snapshot);
        String keyProperty = str(item, "keyProperty");
        context.put("createAssignments", memberAssignments(asMaps(item.get("create")), keyProperty));
        List<Map<String, Object>> removed = memberAssignments(asMaps(item.get("removed")), keyProperty);
        List<Map<String, Object>> forget = memberAssignments(asMaps(item.get("forget")), keyProperty);
        context.put("removedAssignments", removed);
        context.put("forgetAssignments", forget);
        context.put("writesRemoved", !removed.isEmpty());
        context.put("writesForget", !forget.isEmpty());
    }

    /**
     * Renders the values of a {@code members:} {@code set:} map, in the authored order, as the Java
     * expression each one assigns: {@code null}; a member fact read off the {@code member} handed to
     * the handler, the first with a value winning; {@code {erased}} as a placeholder unique to the
     * record held in {@code current}; else the literal in the field's own Java type.
     *
     * @param assignments the descriptor's values
     * @param keyProperty the entity's primary-key property, which {@code {erased}} is made unique by
     * @return one {@code {field, expression}} per value
     */
    static List<Map<String, Object>> memberAssignments(List<Map<String, Object>> assignments, String keyProperty) {
        List<Map<String, Object>> rendered = new ArrayList<>(assignments.size());
        for (Map<String, Object> assignment : assignments) {
            String field = str(assignment, "field");
            String expression = switch (strOr(assignment, "kind", "")) {
                case "null" -> "null";
                case "erased" -> "\"erased-\" + current." + keyProperty;
                case "fact" -> {
                    List<String> facts = new ArrayList<>();
                    Object raw = assignment.get("facts");
                    if (raw instanceof List<?> list) {
                        for (Object fact : list) {
                            facts.add(javaString(String.valueOf(fact)));
                        }
                    }
                    yield "member.firstOf(" + String.join(", ", facts) + ")";
                }
                default -> {
                    String javaClass = ModelDataTypes.parse(str(assignment, "dataType"))
                                                     .javaClass();
                    String literal = JavaLiterals.defaultValueExpression(javaClass, str(assignment, "value"), field);
                    yield literal == null ? javaString(str(assignment, "value")) : literal;
                }
            };
            Map<String, Object> member = new LinkedHashMap<>();
            member.put("field", field);
            member.put("expression", expression);
            rendered.add(member);
        }
        return rendered;
    }

    /**
     * Renders the members of a {@code set:} setter, in the authored order, as the Java value each one
     * puts into the single {@code updateProperties} map - the same value its single-member setter
     * assigns: a relation's seed id unquoted, {@code null} for an erasure, the {@code {now}} moment,
     * the {@code errorMessage} variable for {@code {error}}, else the escaped literal.
     *
     * @param assignments the descriptor's {@code assignments}
     * @return one {@code {field, expression}} per member
     */
    static List<Map<String, Object>> setterAssignments(List<Map<String, Object>> assignments) {
        List<Map<String, Object>> rendered = new ArrayList<>(assignments.size());
        for (Map<String, Object> assignment : assignments) {
            String expression;
            if (isTrue(assignment, "relation")) {
                expression = str(assignment, "value");
            } else if (isTrue(assignment, "clear")) {
                expression = "null";
            } else if (isTrue(assignment, "now")) {
                expression = str(assignment, "nowExpression");
            } else if (isTrue(assignment, "errorMessage")) {
                expression = "errorMessage == null ? \"\" : errorMessage.toString()";
            } else {
                expression = javaString(str(assignment, "value"));
            }
            Map<String, Object> member = new LinkedHashMap<>();
            member.put("field", str(assignment, "field"));
            member.put("expression", expression);
            rendered.add(member);
        }
        return rendered;
    }

    /**
     * Binds a writer - the delegate that writes a reviewer's edits back onto the record after a task.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindWriter(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "process", "userTask", "className", "entity", "perspective", "keyProperty", "keyAccessor", "fields");
        context.put("javaPerspective", sanitize(item, "perspective"));
    }

    /**
     * Binds a notification - the listener that mails on an entity event.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindNotification(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "name", "className", "entity", "perspective", "topicSuffix", "toExpression", "ccExpression", "bccExpression",
                "subjectExpression", "bodyExpression", "htmlExpression", "attachKeyProperty", "attach", "attachEntity",
                "attachLanguageFkProperty", "attachLanguageTargetEntity", "attachReport");
        bindEventGuard(context, item);
        context.put("javaPerspective", sanitize(item, "perspective"));
        context.put("relationLoads", relationLoads(item.get("relationLoads"), parameters));
        bindDeepLinks(item, context);
        bindNotifyOutcome(item, context, parameters);
        bindAttachLanguage(item, context, parameters);
        bindAttachReport(item, context);
    }

    /**
     * Binds a schedule - the job that queries an entity and either notifies about, or generates a
     * record from, every matching row.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindSchedule(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        // A tick may do BOTH (issue #7276). The flags are read from the descriptor when it carries them
        // and fall back to the single `action` a .glue written before the combined form has, so such a
        // job renders exactly what it always did.
        boolean generates = item.containsKey("generates") ? truthy(item, "generates") : "generate".equals(str(item, "action"));
        boolean notifies = item.containsKey("notifies") ? truthy(item, "notifies") : !"generate".equals(str(item, "action"));
        copy(context, item, "name", "className", "cron", "entity", "perspective", "toExpression", "ccExpression", "bccExpression",
                "subjectExpression", "bodyExpression", "htmlExpression", "attachKeyProperty", "attach", "attachEntity",
                "attachLanguageFkProperty", "attachLanguageTargetEntity", "attachReport", "genToEntity", "genToPk",
                // The scheduled generation's natural key (issue #7070). Absent on a .glue written
                // before it existed, which `copy` turns into an absent context key - so the guard's
                // `#if` is false and such a job renders byte-identically to what it always did.
                "hasGenUnique", "genUnique",
                // The days-past-due escalation ladder (issue #7276), likewise absent on an older .glue.
                "hasEscalation", "escalationEntity", "escalationLocal", "escalationKeyProperty", "escalationAfterProperty",
                "escalationSinceProperty", "escalationIntoProperty");
        bindCriteria(context, item);
        // The tick's bound (issue #9327) as the digits the Java source needs: a JSON number reaches here
        // as a Double, and "50.0" is not an int literal. Empty = unbounded, as every .glue written before.
        context.put("batchSize", item.get("batch") instanceof Number batch && batch.intValue() > 0 ? String.valueOf(batch.intValue()) : "");
        if (item.containsKey("genUnique")) {
            context.put("genUnique", uniqueTerms(item.get("genUnique")));
        }
        if (item.containsKey("genFieldAssignments")) {
            context.put("genFieldAssignments", assignments(item.get("genFieldAssignments")));
        } else {
            context.remove("genFieldAssignments");
        }
        bindCron(item, context);
        context.put("generates", generates);
        context.put("notifies", notifies);
        context.put("javaPerspective", sanitize(item, "perspective"));
        // The ladder is a LOCAL entity (the parser refuses a cross-model source and target for an
        // escalation), so its generated classes live in this project's own gen folder.
        String escalationPackage = "gen." + str(parameters, "javaGenFolderName") + ".data." + sanitize(item, "escalationPerspective") + ".";
        context.put("escalationEntityClass",
                truthy(item, "hasEscalation") ? escalationPackage + str(item, "escalationEntity") + "Entity" : "");
        context.put("escalationRepositoryClass",
                truthy(item, "hasEscalation") ? escalationPackage + str(item, "escalationEntity") + "Repository" : "");
        // The source's generation folder is the owner model's when the source is cross-model, else
        // this project's - always supplied, so a local source stays unchanged.
        context.put("sourceGenFolder",
                truthy(item, "sourceCrossModel") ? sanitize(item, "sourceModel") : str(parameters, "javaGenFolderName"));
        context.put("action", strOr(item, "action", "notify"));
        context.put("relationLoads", relationLoads(item.get("relationLoads"), parameters));
        bindDeepLinks(item, context);
        bindNotifyOutcome(item, context, parameters);
        bindAttachLanguage(item, context, parameters);
        bindAttachReport(item, context);
        context.put("genToGenFolder",
                generates ? (truthy(item, "genCrossModel") ? sanitize(item, "genToModel") : str(parameters, "javaGenFolderName")) : "");
        context.put("genToJavaPerspective", generates ? sanitize(item, "genToPerspective") : "");
        context.put("genChildren", scheduleChildren(item.get("genChildren"), parameters));
    }

    /**
     * Binds the continuation of a bounded schedule (issue #9327) - the job that resumes its tick from
     * where the previous one stopped.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindScheduleContinuation(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "name", "className");
    }

    /**
     * Binds a delegate schedule (issue #9253) - the job that hands every row its query matches, or once
     * per firing the bare tick, to the hand-written class the schedule names.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindScheduleDelegate(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "name", "className", "delegateClass", "entity", "rowKeyProperty");
        bindCron(item, context);
        boolean hasEntity = truthy(item, "hasEntity");
        context.put("hasEntity", hasEntity);
        if (hasEntity) {
            bindCriteria(context, item);
            context.put("javaPerspective", sanitize(item, "perspective"));
            context.put("sourceGenFolder",
                    truthy(item, "sourceCrossModel") ? sanitize(item, "sourceModel") : str(parameters, "javaGenFolderName"));
        }
    }

    /**
     * Binds a schedule's cron: the expression as a Java literal, or - for a {@code cron: "@config:KEY"}
     * (issue #9253) - the key the job reads it from when it is registered. A descriptor written before
     * the key existed carries none, so its job renders as it always did.
     *
     * @param item the descriptor
     * @param context the template context
     */
    private static void bindCron(Map<String, Object> item, Map<String, Object> context) {
        copyJavaLiterals(context, item, "cron", "cronConfigKey");
        String configKey = str(item, "cronConfigKey");
        context.put("cronFromConfig", configKey != null && !configKey.isBlank());
    }

    /**
     * Resolves the fully-qualified classes of a schedule's collection-driven children, recursively. The
     * child target lives in the generation target's model, while the iterated collection is local
     * unless the child named another model.
     *
     * @param raw the declared children
     * @param parameters the generation parameters
     * @return the resolved children
     */
    private static List<Object> scheduleChildren(Object raw, Map<String, Object> parameters) {
        List<Object> children = new ArrayList<>();
        for (Map<String, Object> child : asMaps(raw)) {
            Map<String, Object> resolved = ModelValues.copy(child);
            String childGenFolder = truthy(child, "toCrossModel") ? sanitize(child, "toModel") : str(parameters, "javaGenFolderName");
            String childPackage = "gen." + childGenFolder + ".data." + sanitize(child, "toPerspective") + ".";
            String forEachGenFolder =
                    truthy(child, "forEachCrossModel") ? sanitize(child, "forEachModel") : str(parameters, "javaGenFolderName");
            String forEachPackage = "gen." + forEachGenFolder + ".data." + sanitize(child, "forEachPerspective") + ".";
            resolved.put("toEntityClass", childPackage + str(child, "toEntity") + "Entity");
            resolved.put("toRepositoryClass", childPackage + str(child, "toEntity") + "Repository");
            if (truthy(child, "forEachEntity")) {
                resolved.put("forEachEntityClass", forEachPackage + str(child, "forEachEntity") + "Entity");
                resolved.put("forEachRepositoryClass", forEachPackage + str(child, "forEachEntity") + "Repository");
            } else {
                resolved.remove("forEachEntityClass");
                resolved.remove("forEachRepositoryClass");
            }
            resolved.put("fieldAssignments", assignments(child.get("fieldAssignments")));
            resolved.put("whereChain", childWhereChain(child, parameters));
            resolved.put("children", scheduleChildren(child.get("children"), parameters));
            children.add(resolved);
        }
        return children;
    }

    /**
     * An entity child's row rule (#8491) as the {@code Criteria} chain appended to the query that
     * selects its rows by their match key: the row's own clauses, then one {@code in} per relation the
     * rule reads through - the relation's foreign key among the keys of the target rows that the same
     * clauses select. Empty for a child without a rule, so its job renders as it always did.
     *
     * @param child the child descriptor
     * @param parameters the generation parameters
     * @return the chain, e.g.
     *         {@code .in("Employee", new ...EmployeeRepository().findAll(Criteria.create()
     *         .eq("Active", true)).stream().map(r1Hop -> r1Hop.Id).toList())}
     */
    private static String childWhereChain(Map<String, Object> child, Map<String, Object> parameters) {
        StringBuilder chain = new StringBuilder(JavaLiterals.criteriaChain(asMaps(child.get("criteria"))));
        String hopVar = str(child, "rowVar") + "Hop";
        for (Object raw : relationLoads(child.get("hops"), parameters)) {
            @SuppressWarnings("unchecked")
            Map<String, Object> hop = (Map<String, Object>) raw;
            // ponytail: the target's keys are read whole and bound as an IN list, once per source row; a
            // subquery in Criteria is the upgrade if a hop target grows past a few thousand rows.
            chain.append(".in(\"")
                 .append(JavaLiterals.escape(str(hop, "fkProperty")))
                 .append("\", new gen.")
                 .append(str(hop, "javaGenFolder"))
                 .append(".data.")
                 .append(str(hop, "javaTargetPerspective"))
                 .append('.')
                 .append(str(hop, "targetEntity"))
                 .append("Repository().findAll(Criteria.create()")
                 .append(JavaLiterals.criteriaChain(asMaps(hop.get("criteria"))))
                 .append(").stream().map(")
                 .append(hopVar)
                 .append(" -> ")
                 .append(hopVar)
                 .append('.')
                 .append(str(hop, "targetPk"))
                 .append(").toList())");
        }
        return chain.toString();
    }

    /**
     * Binds an outbound integration - the listener that forwards an entity event to an external
     * endpoint.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindIntegration(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "name", "className", "entity", "perspective", "topicSuffix", "clientMethod", "hasBody", "urlExpression",
                "hasGuard", "hasPayload", "payloadFields");
        bindEventGuard(context, item);
        // The declared payload reads the record and, for a one-hop value, a related record - the same
        // loads a notification performs, so the same package resolution applies.
        context.put("javaPerspective", sanitize(item, "perspective"));
        context.put("relationLoads", relationLoads(item.get("relationLoads"), parameters));
    }

    /**
     * Binds an inbound webhook - the controller that ingests a posted payload as a record.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindInbound(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "name", "className", "entity", "perspective", "path");
        copyJavaLiterals(context, item, "path");
        context.put("javaPerspective", sanitize(item, "perspective"));
        bindArrival(item, context);
    }

    /**
     * Binds an inbound message ingest - the listener that ingests every record arriving on a queue or a
     * topic.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindInboundMessage(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "name", "className", "entity", "perspective", "destination", "listenerKind");
        copyJavaLiterals(context, item, "destination");
        context.put("javaPerspective", sanitize(item, "perspective"));
        bindArrival(item, context);
    }

    /**
     * Binds an inbound file ingest - the job that polls a drop folder and ingests every file that
     * arrived.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindInboundFile(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "name", "className", "entity", "perspective", "folder", "cron");
        copyJavaLiterals(context, item, "cron");
        context.put("javaPerspective", sanitize(item, "perspective"));
        bindArrival(item, context);
    }

    /**
     * Binds a declared export (#7855) - the controller whose download runs it, which is also the bean a
     * job or custom code calls. The descriptor carries facts and readings; this is where they become
     * Java: the SDK {@code ExportFile} factory for the format, one {@code ExportField} layout constant
     * per record, the value expression of every field and total, and the conversion of every filter.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindExport(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "name", "className", "format", "ledger", "sourceKind", "entity", "report", "orderBy", "normalises");
        context.put("nameJavaLiteral", JavaLiterals.escape(str(item, "name")));
        context.put("javaLedgerPerspective", sanitize(item, "ledgerPerspective"));
        boolean report = "report".equals(str(item, "sourceKind"));
        context.put("reportSource", report);
        if (report) {
            context.put("reportGenFolder", NamingHelper.sanitizeJavaIdentifier(str(item, "report")));
            context.put("reportPerspective", NamingHelper.sanitizeJavaIdentifier(REPORT_PERSPECTIVE));
        } else {
            context.put("javaPerspective", sanitize(item, "perspective"));
        }
        context.put("fileFactory", exportFileFactory(item));
        List<Object> exportParameters = new ArrayList<>();
        for (Map<String, Object> declared : asMaps(item.get("parameters"))) {
            Map<String, Object> parameter = ModelValues.copy(declared);
            parameter.put("nameJavaLiteral", JavaLiterals.escape(str(declared, "name")));
            if (declared.containsKey("convert")) {
                parameter.put("convertExpression", JavaExpressions.expression(declared.get("convert")));
            }
            exportParameters.add(parameter);
        }
        context.put("exportParameters", exportParameters);
        List<Object> loads = relationLoads(item.get("loads"), parameters);
        context.put("loads", loads);
        context.put("hasLoads", !loads.isEmpty());
        for (String records : List.of("headerRecords", "lineRecords", "trailerRecords")) {
            List<Object> bound = new ArrayList<>();
            for (Map<String, Object> declared : asMaps(item.get(records))) {
                Map<String, Object> record = new LinkedHashMap<>();
                record.put("constant", str(declared, "constant"));
                record.put("elementJavaLiteral", JavaLiterals.escape(str(declared, "element")));
                List<Object> fields = new ArrayList<>();
                for (Map<String, Object> field : asMaps(declared.get("fields"))) {
                    Map<String, Object> boundField = new LinkedHashMap<>();
                    boundField.put("specExpression", exportFieldSpec(field));
                    boundField.put("valueExpression", JavaExpressions.qualifiedExpression(field.get("reading")));
                    if (field.get("withheldBy") instanceof List<?> guards && !guards.isEmpty()) {
                        List<String> locals = new ArrayList<>();
                        guards.forEach(guard -> locals.add(String.valueOf(guard)));
                        boundField.put("withheldCondition", String.join(" || ", locals));
                    }
                    fields.add(boundField);
                }
                record.put("fields", fields);
                bound.add(record);
            }
            context.put(records, bound);
        }
        List<Object> aggregates = new ArrayList<>();
        for (Map<String, Object> declared : asMaps(item.get("aggregates"))) {
            Map<String, Object> aggregate = new LinkedHashMap<>();
            aggregate.put("local", str(declared, "local"));
            aggregate.put("sum", "sum".equals(str(declared, "kind")));
            if (declared.containsKey("reading")) {
                aggregate.put("valueExpression", JavaExpressions.qualifiedExpression(declared.get("reading")));
            }
            aggregates.add(aggregate);
        }
        context.put("aggregates", aggregates);
        List<Object> withheld = new ArrayList<>();
        for (Map<String, Object> declared : asMaps(item.get("withheld"))) {
            Map<String, Object> guard = new LinkedHashMap<>();
            guard.put("local", str(declared, "local"));
            guard.put("entityClass", "gen." + str(parameters, "javaGenFolderName") + ".data." + sanitize(declared, "perspective") + "."
                    + str(declared, "entity") + "Entity");
            guard.put("propertyJavaLiteral", JavaLiterals.escape(str(declared, "property")));
            guard.put("labelJavaLiteral", JavaLiterals.escape(str(declared, "label")));
            withheld.add(guard);
        }
        context.put("withheldGuards", withheld);
        context.put("hasWithheld", !withheld.isEmpty());
        // An export reading something translated reads it in its run's language, or without one -
        // never in the caller's (#9159); one reading nothing translated is generated as it was.
        List<String> languages = new ArrayList<>();
        if (item.get("languages") instanceof List<?> declared) {
            declared.forEach(language -> languages.add(javaString(String.valueOf(language))));
        }
        context.put("hasLanguages", !languages.isEmpty());
        context.put("languagesJava", String.join(", ", languages));
        context.put("translates", isTrue(item, "translates"));
        context.put("readLanguage", languages.isEmpty() ? "null" : "paramLanguage");
        context.put("fileNameExpression", JavaExpressions.qualifiedExpression(item.get("fileNameReading")));
        String roles = str(item, "roles");
        List<String> quotedRoles = new ArrayList<>();
        if (roles != null) {
            for (String role : roles.split(",")) {
                if (!role.isBlank()) {
                    quotedRoles.add(javaString(role.trim()));
                }
            }
        }
        context.put("rolesAnnotation", quotedRoles.isEmpty() ? "" : "@Roles({" + String.join(", ", quotedRoles) + "})");
    }

    /** The SDK {@code ExportFile} factory call a descriptor's format and its options spell. */
    private static String exportFileFactory(Map<String, Object> item) {
        String encoding = javaString(str(item, "encoding"));
        String factory = switch (strOr(item, "format", "")) {
            case "delimited" -> "ExportFile.delimited(" + encoding + ", " + javaString(str(item, "lineEnding")) + ", "
                    + javaString(str(item, "delimiter")) + ", " + javaString(str(item, "quote")) + ", " + truthy(item, "quoteAll") + ")";
            case "xml" -> "ExportFile.xml(" + encoding + ", " + javaString(str(item, "root")) + ")";
            default -> "ExportFile.fixedWidth(" + encoding + ", " + javaString(str(item, "lineEnding")) + ")";
        };
        return item.containsKey("endOfFile") ? factory + ".endOfFile(" + javaString(str(item, "endOfFile")) + ")" : factory;
    }

    /** One record field's {@code ExportField} layout, as the fluent chain that builds it. */
    private static String exportFieldSpec(Map<String, Object> field) {
        StringBuilder spec = new StringBuilder("ExportField.named(").append(javaString(str(field, "name")))
                                                                    .append(")");
        if (field.containsKey("width")) {
            spec.append(".width(")
                .append(Integer.parseInt(str(field, "width")))
                .append(")");
        }
        if (truthy(field, "alignRight")) {
            spec.append(".alignRight()");
        }
        if (field.containsKey("pad")) {
            spec.append(".pad('")
                .append(javaChar(str(field, "pad")))
                .append("')");
        }
        if (truthy(field, "truncate")) {
            spec.append(".truncate()");
        }
        if (field.containsKey("scale")) {
            spec.append(".scale(")
                .append(Integer.parseInt(str(field, "scale")))
                .append(")");
        }
        if (field.containsKey("decimalSeparator")) {
            spec.append(".decimalSeparator(")
                .append(javaString(str(field, "decimalSeparator")))
                .append(")");
        }
        if (field.containsKey("pattern")) {
            spec.append(".pattern(")
                .append(javaString(str(field, "pattern")))
                .append(")");
        }
        if (truthy(field, "attribute")) {
            spec.append(".attribute()");
        }
        if (field.containsKey("quote")) {
            spec.append(".quote(")
                .append(truthy(field, "quote"))
                .append(")");
        }
        // The text normalisation (#7925), in the order the field applies it.
        for (Map<String, Object> replacement : asMaps(field.get("replace"))) {
            spec.append(".replace(")
                .append(javaString(str(replacement, "target")))
                .append(", ")
                .append(javaString(str(replacement, "replacement")))
                .append(")");
        }
        if ("upper".equals(str(field, "case"))) {
            spec.append(".upperCase()");
        } else if ("lower".equals(str(field, "case"))) {
            spec.append(".lowerCase()");
        }
        if (field.containsKey("allowed")) {
            spec.append(".allowed(")
                .append(javaString(str(field, "allowed")))
                .append(")");
            if ("strip".equals(str(field, "onDisallowed"))) {
                spec.append(".stripDisallowed()");
            } else if ("space".equals(str(field, "onDisallowed"))) {
                spec.append(".spaceDisallowed()");
            }
        }
        if (truthy(field, "collapseSpaces")) {
            spec.append(".collapseSpaces()");
        }
        if (truthy(field, "failOnLoss")) {
            spec.append(".failOnLoss()");
        }
        return spec.toString();
    }

    /** A Java string literal. */
    private static String javaString(String value) {
        return "\"" + JavaLiterals.escape(value == null ? "" : value) + "\"";
    }

    /** The body of a Java char literal for one character. */
    private static String javaChar(String value) {
        char character = value.charAt(0);
        return switch (character) {
            case '\'' -> "\\'";
            case '\\' -> "\\\\";
            default -> String.valueOf(character);
        };
    }

    /**
     * Binds a file import - the controller that reads an uploaded file into the rows of an entity, and
     * the bean method a job calls to import a file it fetched. Its ledger is the entity's {@code
     *
    <TABLE>
     * _IMPORTS} sibling, so the table name carries the deployment's table prefix exactly as the schema
     * template's does.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindImport(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "name", "nameLiteral", "className", "entity", "perspective", "format", "readerExpression", "valuesExpression",
                "roles", "mapFields", "hasDuplicateKey", "hasWhere", "whereExpression");
        // A refused duplicate names each key field by its label and the label's catalog key (#9239) - a
        // .glue written before the key existed names it by its raw name.
        List<Map<String, Object>> duplicateKey = new ArrayList<>();
        for (Map<String, Object> declared : asMaps(item.get("duplicateKey"))) {
            Map<String, Object> field = ModelValues.copy(declared);
            field.put("labelJava", javaString(strOr(field, "label", str(field, "property"))));
            field.put("labelKeyJava", javaStringOrNull(strOr(field, "labelKey", "")));
            duplicateKey.add(field);
        }
        context.put("duplicateKey", duplicateKey);
        context.put("javaPerspective", sanitize(item, "perspective"));
        String tablePrefix = strOr(parameters, "tablePrefix", "");
        if (!tablePrefix.isEmpty() && !tablePrefix.endsWith("_")) {
            tablePrefix = tablePrefix + "_";
        }
        context.put("table", tablePrefix + str(item, "table"));
    }

    /**
     * Binds a document capture: what the model is asked for, the fields and relations its answer fills,
     * and the rows the capture owns. A relation is resolved through its target's repository, which
     * lives in the owner model's generation folder when the target is declared in another model.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindCapture(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "name", "nameLiteral", "className", "entity", "perspective", "keyProperty", "roles", "readRoles",
                "instructionsLiteral", "hasQr", "qrSeparatorLiteral", "qrPartsLiteral", "schemaFields", "schemaItems", "fields", "compares",
                "hasRelations", "hasCompares", "hasItems", "itemFields", "itemEntity", "itemBackRef", "hasAttachment", "attachmentEntity",
                "attachmentBackRef", "hasWarnings");
        context.put("javaPerspective", sanitize(item, "perspective"));
        context.put("javaItemPerspective", truthy(item, "hasItems") ? sanitize(item, "itemPerspective") : "");
        context.put("javaAttachmentPerspective", truthy(item, "hasAttachment") ? sanitize(item, "attachmentPerspective") : "");
        List<Object> itemRelations = captureRelations(item.get("itemRelations"), parameters);
        context.put("relations", captureRelations(item.get("relations"), parameters));
        context.put("itemRelations", itemRelations);
        context.put("hasItemRelations", !itemRelations.isEmpty());
        context.put("hasRequired", anyRequired(item.get("fields")) || anyRequired(item.get("relations")));
        context.put("hasItemRequired", anyRequired(item.get("itemFields")) || anyRequired(item.get("itemRelations")));
        String tablePrefix = strOr(parameters, "tablePrefix", "");
        if (!tablePrefix.isEmpty() && !tablePrefix.endsWith("_")) {
            tablePrefix = tablePrefix + "_";
        }
        context.put("table", tablePrefix + str(item, "table"));
        // A line captured under an existing record (#8626), named by the line's key to it - also by its
        // owner from the personal surface when the record is `personal:`.
        copy(context, item, "hasMaster", "masterEntity", "masterBackRef", "masterKeyJavaClass", "hasPersonalMaster", "keyJavaClass");
        context.put("javaMasterPerspective", truthy(item, "hasMaster") ? sanitize(item, "masterPerspective") : "");
    }

    /** Whether any of a capture's fields or relations is one its row cannot be inserted without. */
    private static boolean anyRequired(Object raw) {
        for (Map<String, Object> entry : asMaps(raw)) {
            if (truthy(entry, "required")) {
                return true;
            }
        }
        return false;
    }

    /**
     * Resolves the Java packages of the relations a capture matches by a natural key.
     *
     * @param raw the declared relations
     * @param parameters the generation parameters
     * @return the relations, each with its target's generation folder and package segment
     */
    private static List<Object> captureRelations(Object raw, Map<String, Object> parameters) {
        List<Object> relations = new ArrayList<>();
        for (Map<String, Object> relation : asMaps(raw)) {
            Map<String, Object> resolved = new LinkedHashMap<>(relation);
            resolved.put("genFolder",
                    truthy(relation, "crossModel") ? sanitize(relation, "targetModel") : str(parameters, "javaGenFolderName"));
            resolved.put("javaTargetPerspective", sanitize(relation, "targetPerspective"));
            relations.add(resolved);
        }
        return relations;
    }

    /**
     * Binds the declared arrival mapping every inbound shape shares: the {@code accept:} gate and the
     * {@code map:} projection, including the business-key lookups that fill the record's relations. A
     * lookup imports the looked-up entity's repository, so its package segment is resolved the way
     * every other cross-entity import is.
     *
     * <p>
     * Unlike {@link #relationLoads(Object, Map)} this needs no generation parameters: a lookup reads an
     * entity of the SAME model, so there is no owner generation folder to resolve against. Widening it
     * to a cross-model target is what would bring them back.
     *
     * @param item the descriptor
     * @param context the template context
     */
    private static void bindArrival(Map<String, Object> item, Map<String, Object> context) {
        copy(context, item, "hasEnvelope", "hasAccept", "acceptExpression", "acceptSummary", "acceptSummaryLiteral", "hasMap", "mapFields",
                "hasDeadLetterLookups");
        List<Object> lookups = resolvedLookups(item.get("lookups"));
        context.put("lookups", lookups);
        // A collection writes composition child rows, so its child entity and every element lookup
        // import a repository whose package segment resolves like any other cross-entity import.
        List<Object> collections = new ArrayList<>();
        boolean elementLookups = false;
        for (Map<String, Object> collection : asMaps(item.get("collections"))) {
            Map<String, Object> resolved = ModelValues.copy(collection);
            resolved.put("javaChildPerspective", sanitize(collection, "childPerspective"));
            List<Object> resolvedLookups = resolvedLookups(collection.get("lookups"));
            resolved.put("lookups", resolvedLookups);
            elementLookups |= !resolvedLookups.isEmpty();
            collections.add(resolved);
        }
        // Always bound, so a descriptor without collections renders exactly as it did before them.
        context.put("hasCollections", !collections.isEmpty());
        context.put("collections", collections);
        context.put("hasLookups", !lookups.isEmpty() || elementLookups);
        // Only an arrival declaring a dedupe carries one, so a descriptor without it binds as before.
        copy(context, item, "dedupe");
        context.put("hasDedupe", item.containsKey("dedupe"));
    }

    private static List<Object> resolvedLookups(Object declared) {
        List<Object> lookups = new ArrayList<>();
        for (Map<String, Object> lookup : asMaps(declared)) {
            Map<String, Object> resolved = ModelValues.copy(lookup);
            resolved.put("javaTargetPerspective", sanitize(lookup, "targetPerspective"));
            // A composite key's hops import their own targets' repositories. Only a composite lookup
            // carries terms, so a single key binds exactly as before.
            if (lookup.containsKey("terms")) {
                List<Object> terms = new ArrayList<>();
                for (Map<String, Object> term : asMaps(lookup.get("terms"))) {
                    Map<String, Object> resolvedTerm = ModelValues.copy(term);
                    if (Boolean.TRUE.equals(term.get("hop"))) {
                        resolvedTerm.put("javaHopPerspective", sanitize(term, "hopPerspective"));
                    }
                    terms.add(resolvedTerm);
                }
                resolved.put("terms", terms);
            }
            lookups.add(resolved);
        }
        return lookups;
    }

    /**
     * Binds an outbound departure - the publisher that emits the record on a queue or a topic when its
     * event fires. Reads the record (and, for a one-hop payload value, a related record) exactly as an
     * integration does, so the same package resolution applies.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindOutbound(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "name", "className", "entity", "perspective", "topicSuffix", "destination", "channel", "producerMethod",
                "hasGuard", "hasPayload", "payloadFields");
        bindEventGuard(context, item);
        copyJavaLiterals(context, item, "destination");
        context.put("javaPerspective", sanitize(item, "perspective"));
        context.put("relationLoads", relationLoads(item.get("relationLoads"), parameters));
    }

    /**
     * Binds a process-step event emitter - the delegate that publishes the process's record when the
     * execution reaches or completes a step.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindStepEvent(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "name", "className", "process", "step", "entity", "perspective", "keyProperty", "keyAccessor", "topicSuffix");
        context.put("javaPerspective", sanitize(item, "perspective"));
    }

    /**
     * Binds a period expansion - the handler that reconciles a master's child rows across a date span.
     * Only the period step is derived here; the type-dependent pieces arrive pre-rendered.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindExpansion(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "className", "masterEntity", "masterPerspective", "masterPk", "childEntity", "childPk", "fkProperty",
                "startProperty", "endProperty", "mapProperty", "unit");
        bindForeignKeyCriteria(context, item, "master", strOr(item, "masterPk", "Id"));
        context.put("javaMasterPerspective", sanitize(item, "masterPerspective"));
        context.put("javaChildPerspective", sanitize(item, "childPerspective"));
        String unit = str(item, "unit");
        context.put("periodStep", "month".equals(unit) ? "d.plusMonths(1)" : ("week".equals(unit) ? "d.plusWeeks(1)" : "d.plusDays(1)"));
        context.put("skipDays", strOr(item, "skipDays", ""));
        context.put("defaultsBlock", strOr(item, "defaultsBlock", ""));
        context.put("spreadTotalProperty", strOr(item, "spreadTotalProperty", ""));
        context.put("spreadIntoProperty", strOr(item, "spreadIntoProperty", ""));
        context.put("spreadRound", strOr(item, "spreadRound", "2"));
        context.put("countProperty", strOr(item, "countProperty", ""));
        context.put("countValue", strOr(item, "countValue", ""));
        context.put("topicSuffix", strOr(item, "topicSuffix", ""));
    }

    /**
     * Binds an expansion cleanup - the handler that removes an expansion's generated rows when their
     * master is deleted. It needs only the master's identity and the child set's criteria, so the span,
     * unit, defaults and spread the regeneration binds are deliberately absent.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindExpansionCleanup(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "className", "masterEntity", "masterPerspective", "masterPk", "childEntity");
        bindForeignKeyCriteria(context, item, "master", strOr(item, "masterPk", "Id"));
        context.put("javaMasterPerspective", sanitize(item, "masterPerspective"));
        context.put("javaChildPerspective", sanitize(item, "childPerspective"));
        context.put("topicSuffix", strOr(item, "topicSuffix", "-deleted"));
    }

    /**
     * Binds an auto-settlement - the listener and delegate pair that applies a payment to an invoice
     * through their junction.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    static void bindSettlement(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "name", "match", "invoiceOrder", "paymentOrder", "invoiceEntity", "invoicePk", "invoiceTotal", "invoiceStatus",
                "payableCondition", "junctionEntity", "junctionPk", "junctionFkInvoice", "junctionFkPayment", "junctionAmount",
                "paymentEntity", "paymentPk", "paymentPot", "paymentTopic", "invoiceTopic");
        // The rows that consume an invoice, as the paid roll-up and its capacity guard count them (#7559):
        // the settlement sizes an allocation by re-summing them, never from the lagging paid column. A
        // descriptor carrying no clauses - or one written before the key existed - sums every row.
        context.put("invoiceRowsFilter", JavaLiterals.criteriaChain(asMaps(item.get("invoiceRowsFilter"))));
        context.put("invoiceKeyClass", keyClass(item, "invoiceKeyType"));
        context.put("invoiceKeyPrimitive", keyPrimitive(item, "invoiceKeyType"));
        context.put("paymentKeyClass", keyClass(item, "paymentKeyType"));
        context.put("invoiceJavaPerspective", sanitize(item, "invoicePerspective"));
        context.put("junctionJavaPerspective", sanitize(item, "junctionPerspective"));
        context.put("paymentGenFolder", truthy(item, "crossModel") ? sanitize(item, "paymentModel") : str(parameters, "javaGenFolderName"));
        context.put("paymentJavaPerspective", sanitize(item, "paymentPerspective"));
    }

    /**
     * Binds one payment listener of an auto-settlement - the same descriptor as the settlement itself,
     * rendered once per bound payment event (create, correction, re-key, delete).
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindSettlementListener(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        bindSettlement(item, context, parameters);
        copy(context, item, "className", "topicSuffix");
    }

    /**
     * Binds a create-from action - the controller that clones a source record into a fresh target.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindGenerate(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "name", "className", "fromEntity", "toEntity", "toPk", "hasItems", "hasItemLines", "fromItemEntity",
                "toItemEntity", "srcFkProperty", "toFkProperty", "fromPerspective", "sourceStatusProperty", "sourceStatusValue",
                // The event half (issue #6711): the trigger kind, the status guard and the back-reference
                // the at-most-once check reads, plus whether a button is contributed at all. The axis and
                // the cardinality (issue #6800): the topic suffix the listener binds - a lifecycle one or
                // a step-scoped one - and whether the create-from keeps its at-most-once lookup at all.
                // guardCondition (issue #6957) is the COMPLETE pre-rendered guard - the status term AND
                // any string-field terms of a `when` list; the property/value pair stays beside it for
                // the javadoc and for a .glue written before the condition existed.
                "fromPk", "eventOnly", "hasEvent", "isCreate", "guardProperty", "guardValue", "guardCondition", "backRefProperty", "isStep",
                "stepProcess", "stepName", "appendMode",
                // The state half of that guard (issue #6814): which of the target's statuses retire it, so
                // a cancelled or voided document stops blocking its replacement. Gated on the boolean - a
                // .glue written before this key existed keeps the existence-only guard it always had.
                "hasRetiredStatus", "retiredStatusProperty", "retiredStatusCondition",
                // The declared reopen (issue #6868): the status the SOURCE returns to when that target is
                // retired, and the same retiring test rendered against the reopen listener's own local.
                // The raw target perspective comes along because the listener binds the TARGET's topic,
                // and a topic keeps the raw perspective while a package segment is sanitized.
                "hasReopen", "reopenStatusValue", "reopenRetiredCondition", "toPerspective",
                // The declared input form (issue #6685): whether one exists - the prompted properties
                // themselves are bound below, their conversions rendered from the type each carries.
                "hasPrompt",
                // The from-status guard (issue #7068): the pre-rendered boolean over an int
                // currentStatus local, the status FK it reads and the human half of the 409. Gated on
                // the boolean - a .glue written before these keys existed carries none and renders the
                // unguarded run() it always had.
                "hasStatusGuard", "guardStatusProperty", "guardStatusExpr", "guardStatusText", "guardStatuses",
                // The source's warnings gated on the status the button writes (#9050), asked on the click.
                "hasSourceWarnings");
        // Which refusal the from-status guard answers with (#8775). A .glue written before the key tells
        // the implied guard by the sentence it carried.
        context.put("guardStatusImplied", item.containsKey("guardStatusImplied") ? truthy(item, "guardStatusImplied")
                : strOr(item, "guardStatusText", "").startsWith("was already generated"));
        // A status is named by its row's label through the repository of the entity it belongs to (#8775) -
        // only one this model generates, since another model's repository may predate the lookup.
        context.put("sourceStatusLabels", !truthy(item, "crossModelSource"));
        context.put("targetStatusLabels", !truthy(item, "crossModel"));
        context.put("undoStatusIds", strOr(item, "undoStatuses", "").replace("[", "")
                                                                    .replace("]", ""));
        bindWhenGuard(item, context);
        // The mapped values, each rendered from the reading the glue carries (issue #7425) - a copy off
        // the source, a typed literal, today in the target field's shape, a Calc arithmetic cell.
        context.put("fieldAssignments", assignments(item.get("fieldAssignments")));
        context.put("itemFieldAssignments", assignments(item.get("itemFieldAssignments")));
        context.put("itemLines", rows(item.get("itemLines")));
        bindPromptFields(item, context);
        // The topic the listener binds is the glue's to state and the template's to emit verbatim - but
        // a .glue written before the step axis (issue #6800) carries no suffix at all, and a bare
        // reference renders as its own literal into a destination nothing ever publishes on. An absent
        // one is the lifecycle suffix that shape implied: none for a create, -transitioned otherwise.
        context.put("topicSuffix", strOr(item, "topicSuffix", truthy(item, "isCreate") ? "" : "-transitioned"));
        // The source statuses that withdraw it before the listener ran (issue #8510): the listener
        // judges the moment on the event's payload and skips a source cancelled or voided since. A
        // .glue written before the keys existed carries neither, and renders no veto.
        context.put("withdrawnStatusProperty", strOr(item, "withdrawnStatusProperty", ""));
        context.put("withdrawnStatusValues", strOr(item, "withdrawnStatusValues", ""));
        // The role gate of the click (issue #7913): the write gates of the source and the target, each
        // a comma-separated role list written into a Java string literal. A .glue written before the
        // keys existed carries neither, and an absent gate renders as an empty one that no caller
        // satisfies - a run() refused to everyone until the application is regenerated from its intent,
        // never the ungated one it used to be.
        context.put("sourceWriteRolesJavaLiteral", JavaLiterals.escape(strOr(item, "sourceWriteRoles", "")));
        context.put("targetWriteRolesJavaLiteral", JavaLiterals.escape(strOr(item, "targetWriteRoles", "")));
        // Whether the created target withholds a field from its caller, so the answer strips it as its
        // controller does.
        context.put("targetWithholdsReads", Boolean.TRUE.equals(item.get("targetWithholdsReads")));
        context.put("fromKeyClass", keyClass(item, "fromKeyType"));
        context.put("fromJavaPerspective", sanitize(item, "fromPerspective"));
        // The SOURCE's gen folder / owning project: this project unless the source belongs to another
        // model (intent `fromUses:`). That is what lets a create-from be authored on the module owning
        // the TARGET and keeps the two modules' generated Java acyclic - only one side references the
        // other.
        context.put("fromGenFolder", truthy(item, "crossModelSource") ? sanitize(item, "fromModel") : str(parameters, "javaGenFolderName"));
        context.put("fromProjectName", truthy(item, "crossModelSource") ? str(item, "fromProject") : str(parameters, "projectName"));
        context.put("toGenFolder", truthy(item, "crossModel") ? sanitize(item, "toModel") : str(parameters, "javaGenFolderName"));
        context.put("toJavaPerspective", sanitize(item, "toPerspective"));
        // The project publishing the TARGET's "-transitioned" topic, which only the reopen listener
        // binds: the owner's for a cross-model target (#7954), as for a cross-model source above.
        context.put("toProjectName", truthy(item, "crossModel") ? str(item, "toProject") : str(parameters, "projectName"));
        // A primary source item that is not a composition child lives outside the source document's
        // perspective, which the intent layer resolves; for the common case it is the same one.
        context.put("fromItemJavaPerspective",
                NamingHelper.sanitizeJavaIdentifier(strOr(item, "fromItemPerspective", str(item, "fromPerspective"))));
        // The source line's own key, named when a mapped line is refused (#7069). A .glue written before
        // the key existed defaults to the intent convention rather than rendering its own literal into
        // Java that would not compile.
        context.put("fromItemPk", strOr(item, "fromItemPk", "Id"));
        // What a refusal names a row by instead of its key (#9548): the target's, the source's and the
        // source line's label property. A .glue written before the keys existed names the key, as before.
        context.put("toLabelProperty", strOr(item, "toLabelProperty", ""));
        context.put("fromLabelProperty", strOr(item, "fromLabelProperty", ""));
        context.put("fromItemLabelProperty", strOr(item, "fromItemLabelProperty", ""));
        // The source-row rule (issue #7091): the Criteria tail that narrows the item query, and the
        // authored message an unqualified row refuses the whole create-from with. Both default to the
        // empty string, so a .glue written before the keys existed renders the unfiltered clone loop it
        // always had rather than its own literal into Java that would not compile.
        context.put("itemWhere", item.containsKey("itemCriteria") ? JavaLiterals.criteriaChain(asMaps(item.get("itemCriteria")))
                : strOr(item, "itemWhere", ""));
        context.put("itemRefuse", strOr(item, "itemRefuse", ""));
        // The mark each consumed source row receives (issue #7956), and the clause that leaves a marked row
        // out of every item query. A .glue written before the key existed marks nothing and selects as
        // before.
        String itemBackLink = strOr(item, "itemBackLink", "");
        context.put("itemBackLink", itemBackLink);
        // What deleting a generated line does to the row it carries (issue #8977) - read only by the
        // line-release rule, which only a descriptor carrying them is rendered for.
        context.put("itemLineSource", strOr(item, "itemLineSource", ""));
        context.put("itemLineRelease", strOr(item, "itemLineRelease", ""));
        context.put("itemUnconsumed", itemBackLink.isEmpty() ? "" : ".isNull(\"" + JavaLiterals.escape(itemBackLink) + "\")");
        // The refusal is written into a Java string literal, so a quote or a backslash in the authored
        // message would end that literal and fail the compile of the whole generated module (#7241).
        context.put("itemRefuseJavaLiteral", JavaLiterals.escape(strOr(item, "itemRefuse", "")));
        // The one-hop `relation.field` map sources: one load per distinct relation, which the template
        // emits before the mapping reads a field off it. A .glue written before this key existed carries
        // none, and the loop renders nothing - the direct-property mapping it always had.
        context.put("relationLoads", relationLoads(item.get("relationLoads"), parameters));
        // The link row back to the source (issue #7748): a composition child of the source, so it lives
        // in the source's gen folder. A .glue written before the key existed carries no hasLink and
        // renders the create-from it always had.
        copy(context, item, "hasLink", "linkEntity", "linkParentFk", "linkTargetFk");
        context.put("linkJavaPerspective", sanitize(item, "linkPerspective"));
        context.put("linkAssignments", asMaps(item.get("linkAssignments")));
        // A declared reversal (issue #7886): the refusals decided over the original under its row lock,
        // each rendered from its neutral terms with the message as a Java literal, and the back-link the
        // original receives. A .glue written before the keys existed carries no booleans and renders the
        // create-from it always had.
        copy(context, item, "hasRefusals", "hasBackLink", "backLinkProperty");
        context.put("refusals", refusals(item.get("refusals"), strOr(item, "refusalCatalog", "")));
        // Lines read from a report's result rows (issue #8329): the report run with the source's values,
        // the line and counter cells, the row rule, the test of a live document a second run is refused
        // over, and the undo booking the target's reversal. A .glue written before the keys existed
        // carries no hasReportItems and renders the create-from it always had.
        copy(context, item, "hasReportItems", "reportName", "liveCondition", "hasUndo", "undoReversalClass", "undoReversalRefuses",
                "undoBackLinkProperty", "undoStatusProperty", "undoStatusExpr", "undoStatuses",
                // One target row per report row, and the undo that deletes them (#8329).
                "hasReportRows", "undoDelete");
        context.put("reportGenFolder", sanitize(item, "reportName"));
        context.put("reportPerspective", NamingHelper.sanitizeJavaIdentifier(REPORT_PERSPECTIVE));
        context.put("reportParameters", asMaps(item.get("reportParameters")));
        context.put("reportCells", reportCells(item.get("reportCells")));
        // What a refused cell names its column by (#9588): each column's label and its key in the
        // report's catalog. A .glue written before the keys existed names the column by its alias.
        context.put("reportCatalogJava", JavaLiterals.escape(strOr(item, "reportCatalog", "")));
        context.put("reportColumns", reportColumns(item.get("reportColumns")));
        context.put("counterCells", reportCells(item.get("counterCells")));
        List<Map<String, Object>> where = reportCells(item.get("reportWhere"));
        where.forEach(term -> term.put("valueJavaLiteral", JavaLiterals.escape(strOr(term, "value", ""))));
        context.put("reportWhere", where);
        bindRefusalNames(item, context);
    }

    /**
     * What a create-from's refusals are translated through (dirigible #8646), as Java expressions: the
     * intent's model catalog, the source, target, source item and action as
     * {@code GenerateRefusals.Label}s, and the catalog key of an authored {@code items: refuse:}
     * sentence. A .glue written before the keys existed has no catalog - the refusals keep their
     * default-language text - and names each entity by its humanized name.
     *
     * @param item the descriptor
     * @param context the template context
     */
    private static void bindRefusalNames(Map<String, Object> item, Map<String, Object> context) {
        context.put("refusalCatalogJava", javaStringOrNull(strOr(item, "refusalCatalog", "")));
        for (String role : List.of("fromEntity", "toEntity", "fromItemEntity")) {
            context.put(role + "LabelJava", labelJava(strOr(item, role + "Label", NamingHelper.humanizeName(strOr(item, role, ""))),
                    strOr(item, role + "LabelKey", "")));
        }
        context.put("actionLabelJava", labelJava(strOr(item, "actionLabel", NamingHelper.humanizeName(strOr(item, "name", ""))),
                strOr(item, "actionLabelKey", "")));
        context.put("itemRefuseKeyJava", javaStringOrNull(strOr(item, "itemRefuseKey", "")));
    }

    /** A {@code GenerateRefusals.Label} as a Java expression; a blank key is {@code null}. */
    private static String labelJava(String text, String key) {
        return "new org.eclipse.dirigible.sdk.db.GenerateRefusals.Label(" + javaString(text) + ", " + javaStringOrNull(key) + ")";
    }

    /** A Java string literal of the value, or {@code null} for a blank one. */
    private static String javaStringOrNull(String value) {
        return value == null || value.isBlank() ? "null" : javaString(value);
    }

    /**
     * The cells (or row conditions) of a report-sourced row (issue #8329), each with its column aliases
     * as Java string literals' content and its scales as whole numbers - the glue's JSON reads them
     * back as doubles.
     *
     * @param raw the declared cells, may be absent
     * @return the cells the template renders
     */
    /** The report columns a create-from's cells read, as Java string literals' content (#9588). */
    private static List<Map<String, Object>> reportColumns(Object raw) {
        List<Map<String, Object>> columns = new ArrayList<>();
        for (Map<String, Object> declared : asMaps(raw)) {
            Map<String, Object> column = new LinkedHashMap<>();
            column.put("aliasJavaLiteral", JavaLiterals.escape(str(declared, "alias")));
            column.put("labelJavaLiteral", JavaLiterals.escape(strOr(declared, "label", str(declared, "alias"))));
            column.put("tIdJavaLiteral", JavaLiterals.escape(strOr(declared, "tId", "")));
            columns.add(column);
        }
        return columns;
    }

    private static List<Map<String, Object>> reportCells(Object raw) {
        List<Map<String, Object>> cells = new ArrayList<>();
        for (Map<String, Object> declared : asMaps(raw)) {
            Map<String, Object> cell = ModelValues.copy(declared);
            cell.put("aliasJavaLiteral", JavaLiterals.escape(str(declared, "alias")));
            // A closing balance derived from two columns names the second one and how (#8329).
            cell.put("minusAliasJavaLiteral", JavaLiterals.escape(strOr(declared, "minusAlias", "")));
            cell.put("derive", strOr(declared, "derive", ""));
            for (String scale : List.of("scale", "sourceScale")) {
                Object value = declared.get(scale);
                cell.put(scale, value instanceof Number number ? String.valueOf(number.intValue()) : strOr(declared, scale, "0"));
            }
            cells.add(cell);
        }
        return cells;
    }

    /**
     * The guard of a create-from on the source's own values (issue #7992): its condition over the
     * {@code source} local the click reads under its row lock, and the authored refusal as a Java
     * string literal's content beside its catalog key as a Java expression (#8775) - {@code null} for a
     * .glue written before the key, whose refusal keeps the authored text. A .glue written before the
     * keys existed carries no {@code hasWhenGuard} and renders the run() it always had.
     *
     * @param item the descriptor
     * @param context the template context
     */
    private static void bindWhenGuard(Map<String, Object> item, Map<String, Object> context) {
        boolean guarded = Boolean.TRUE.equals(item.get("hasWhenGuard"));
        String condition = guarded ? JavaLiterals.conditionExpression(asMaps(item.get("whenGuardTerms"))) : null;
        if (guarded && condition == null) {
            // A guard that does not render must never become no guard at all - the generator refuses an
            // unreadable condition, so only a hand-edited .glue reaches this.
            throw new IllegalArgumentException("A create-from when guard carries no renderable condition: " + item.get("whenGuardTerms"));
        }
        context.put("hasWhenGuard", guarded);
        context.put("whenGuardCondition", guarded ? condition : "");
        context.put("whenMessage", guarded ? JavaLiterals.escape(strOr(item, "whenMessage", "")) : "");
        context.put("whenMessageKeyJava", guarded ? javaStringOrNull(strOr(item, "whenMessageKey", "")) : "null");
    }

    /**
     * A reversal's refusals (issue #7886), each its condition over the loaded original, the message as
     * a Java string literal's content and the message's catalog key as a Java expression (#8775) -
     * {@code null} for a .glue written before the key, whose refusal keeps its default text.
     *
     * @param raw the declared refusals, may be absent
     * @param catalog the model catalog the messages are entries of, blank for none
     * @return the refusals the template renders
     */
    static List<Map<String, Object>> refusals(Object raw, String catalog) {
        List<Map<String, Object>> refusals = new ArrayList<>();
        for (Map<String, Object> declared : asMaps(raw)) {
            String condition = JavaLiterals.conditionExpression(asMaps(declared.get("terms")));
            if (condition == null) {
                // A refusal that does not render must never become no refusal at all - the generator
                // refuses an unreadable condition, so only a hand-edited .glue reaches this.
                throw new IllegalArgumentException("A reversal refusal carries no renderable condition: " + declared);
            }
            Map<String, Object> refusal = new LinkedHashMap<>();
            refusal.put("condition", condition);
            refusal.put("message", JavaLiterals.escape(str(declared, "message")));
            String messageKey = strOr(declared, "messageKey", "");
            refusal.put("messageKeyJava", catalog.isBlank() || messageKey.isBlank() ? "null"
                    : javaString(catalog + "." + ModelTranslations.CHECKS_CATALOG + "." + messageKey));
            refusals.add(refusal);
        }
        return refusals;
    }

    /**
     * Binds the {@code prompt:} inputs of a create-from (issue #6685) or a transition (#7909): each
     * input's conversion rendered from the type it carries - an answer of another type refused naming
     * the input (#9009) - its source default (#7748; one written before the key existed has none), and
     * the label and catalog key a missing required input is refused with (#8646) - a .glue written
     * before the label existed names it by its humanized name.
     *
     * @param item the descriptor
     * @param context the template context
     */
    private static void bindPromptFields(Map<String, Object> item, Map<String, Object> context) {
        List<Map<String, Object>> promptFields = assignments(item.get("promptFields"));
        promptFields.forEach(field -> {
            String answer = JavaExpressions.answer(field.get("reading"), str(field, "prop"));
            if (answer != null) {
                field.put("expr", answer);
            }
            field.putIfAbsent("defaultProp", "");
            field.put("labelJava", javaString(strOr(field, "label", NamingHelper.humanizeName(str(field, "prop")))));
            field.put("labelKeyJava", javaStringOrNull(strOr(field, "labelKey", "")));
        });
        context.put("promptFields", promptFields);
    }

    /**
     * Binds an on-demand transition - the controller that validates the guards and flips only the
     * status column, optionally notifying afterwards.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindTransition(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "name", "className", "entity", "perspective", "recordKeyProperty", "attachKeyProperty", "statusProperty",
                "setStatus", "allowedExpr", "fromStatuses", "guardText", "notify", "forEach", "forEachFkProperty", "forEachKeyProperty",
                "notifyToExpression", "notifyCcExpression", "notifyBccExpression", "notifySubjectExpression", "notifyBodyExpression",
                "notifyHtmlExpression", "notifyRecordScoped", "attach", "attachEntity", "attachLanguageFkProperty",
                "attachLanguageTargetEntity", "attachReport");
        context.put("recordKeyClass", keyClass(item, "recordKeyType"));
        // The `when` guard over the loaded source, spelled with the SDK evaluator fully qualified: the
        // transition controller, unlike the posting and create-from handlers, imports no Calc.
        bindExpression(context, item, "guardReading", "guardExpr", true);
        // The role gate of the click (issue #7913), as for a create-from: a .glue written before the key
        // existed renders an empty gate that no caller satisfies, never the ungated run() it used to be.
        context.put("writeRolesJavaLiteral", JavaLiterals.escape(strOr(item, "writeRoles", "")));
        // Whether the record withholds a field from its caller, so the answer strips it as its controller
        // does.
        context.put("withholdsReads", Boolean.TRUE.equals(item.get("withholdsReads")));
        // What the guards' refusals are translated through (#8775); a .glue written before the keys has no
        // catalog and names the action and the entity by their humanized names.
        context.put("refusalCatalogJava", javaStringOrNull(strOr(item, "refusalCatalog", "")));
        context.put("actionLabelJava", labelJava(strOr(item, "actionLabel", NamingHelper.humanizeName(strOr(item, "name", ""))),
                strOr(item, "actionLabelKey", "")));
        context.put("entityLabelJava", labelJava(strOr(item, "entityLabel", NamingHelper.humanizeName(strOr(item, "entity", ""))),
                strOr(item, "entityLabelKey", "")));
        context.put("javaPerspective", sanitize(item, "perspective"));
        context.put("notifyRelationLoads", relationLoads(item.get("notifyRelationLoads"), parameters));
        context.put("javaForEachPerspective", NamingHelper.sanitizeJavaIdentifier(strOr(item, "forEachPerspective", "")));
        bindDeepLinks(item, context);
        bindNotifyOutcome(item, context, parameters);
        bindAttachLanguage(item, context, parameters);
        bindAttachReport(item, context);
        // The numbers the move issues (#8493), drawn as the NumberStamp delegate draws them - bound
        // the way bindNumbering binds the one it stamps. A .glue written before the key issues none.
        List<Map<String, Object>> stampNumbers = new ArrayList<>();
        for (Map<String, Object> number : asMaps(item.get("stampNumbers"))) {
            Map<String, Object> bound = new LinkedHashMap<>(number);
            copyJavaLiterals(bound, number, "series");
            bound.put("partitionJava", NumberPartitions.expression("issued", str(number, "per"), str(number, "perDefault")));
            stampNumbers.add(bound);
        }
        context.put("stampNumbers", stampNumbers);
        // The record's own inputs, written with the status (#7909); a .glue without the key asks none.
        bindPromptFields(item, context);
        context.put("refusalCatalogJava", javaStringOrNull(strOr(item, "refusalCatalog", "")));
        context.put("personalSurface", "false");
        bindTransitionTools(item, context, parameters);
    }

    /**
     * Binds the tools that propose the transition to assistants (intent {@code tools:} with
     * {@code action:}, #9353): each tool's Java names, the write gate as a {@code @Roles} array, and
     * the inputs the move asks for as typed arguments, each with the label its prompt is asked by. A
     * .glue without the key offers none.
     *
     * @param item the descriptor
     * @param context the template context, with its prompt fields bound
     * @param parameters the generation parameters
     */
    @SuppressWarnings("unchecked")
    private static void bindTransitionTools(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        List<Map<String, Object>> tools = new ArrayList<>();
        Map<String, Map<String, Object>> labels = new LinkedHashMap<>();
        Map<String, Map<String, Object>> prompts = new LinkedHashMap<>();
        ((List<Map<String, Object>>) context.get("promptFields")).forEach(field -> prompts.put(str(field, "prop"), field));
        String writeRoles = strOr(item, "writeRoles", "");
        for (Map<String, Object> declared : asMaps(item.get("tools"))) {
            Map<String, Object> tool = new LinkedHashMap<>(declared);
            ToolLiterals.name(tool);
            // an empty gate admits nobody, as the run itself: the tool is then shown to nobody either
            tool.put("rolesJava", writeRoles.isBlank() ? "\"\"" : ToolLiterals.quoted(writeRoles, null));
            List<Map<String, Object>> inputs = new ArrayList<>();
            for (Map<String, Object> input : asMaps(declared.get("inputs"))) {
                Map<String, Object> prompt = prompts.get(str(input, "prop"));
                if (prompt == null) {
                    continue;
                }
                Map<String, Object> bound = new LinkedHashMap<>();
                bound.put("prop", str(input, "prop"));
                bound.put("javaClass", ToolLiterals.promptClass(str(input, "type")));
                bound.put("labelJava", prompt.get("labelJava"));
                bound.put("labelKeyJava", prompt.get("labelKeyJava"));
                bound.put("documentationJava", JavaLiterals.escape(strOr(prompt, "label", str(input, "prop"))));
                if (input.get("target") instanceof Map<?, ?> target) {
                    bound.put("labelled", true);
                    bound.put("keyClass", ToolLiterals.promptClass(str((Map<String, Object>) target, "keyType")));
                    labels.computeIfAbsent(str(input, "prop"), prop -> reviewLabel(prop, (Map<String, Object>) target, parameters));
                }
                inputs.add(bound);
            }
            tool.put("inputs", inputs);
            tools.add(tool);
        }
        context.put("tools", tools);
        context.put("toolLabels", new ArrayList<>(labels.values()));
        context.put("toolActionLabelJava", javaString(strOr(item, "actionLabel", NamingHelper.humanizeName(strOr(item, "name", "")))));
        context.put("toolActionLabelKeyJava", javaStringOrNull(strOr(item, "actionLabelKey", "")));
    }

    /**
     * What the review of a proposed transition reads a relation input's label with (#9728): the
     * repository of its target - another model's in that model's generation folder -, the key and the
     * property it is shown by, and the roles that may read it.
     */
    private static Map<String, Object> reviewLabel(String property, Map<String, Object> target, Map<String, Object> parameters) {
        String model = strOr(target, "model", "");
        String genFolder = model.isBlank() ? str(parameters, "javaGenFolderName") : NamingHelper.sanitizeJavaIdentifier(model);
        Map<String, Object> label = new LinkedHashMap<>();
        label.put("name", property);
        label.put("targetRepositoryClass",
                "gen." + genFolder + ".data." + sanitize(target, "perspective") + "." + str(target, "entity") + "Repository");
        label.put("targetKey", str(target, "key"));
        label.put("targetText", str(target, "label"));
        label.put("readRolesJava", ToolLiterals.readRoles(target));
        label.put("perspectiveRoleJava", JavaLiterals.escape(strOr(target, "perspectiveRole", "")));
        return label;
    }

    /**
     * Binds the personal run of a transition (issue #8406) - the power binding, scoped to the caller's
     * identity record through the entity's personal owner relation instead of gated by its write roles.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindPersonalTransition(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        bindTransition(item, context, parameters);
        copy(context, item, "personalFkProperty", "personalIdentityProperty");
        context.put("personalIdentityRepositoryClass", personalIdentityRepositoryClass(item, parameters));
        context.put("personalSurface", "true");
    }

    /**
     * Binds a sending step - the delegate that re-loads the process's record and mails it.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindSend(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "process", "step", "className", "entity", "perspective", "keyProperty", "keyAccessor", "recordKeyProperty",
                "forEach", "forEachFkProperty", "forEachKeyProperty", "notifyToExpression", "notifyCcExpression", "notifyBccExpression",
                "notifyReadsVariables", "notifySubjectExpression", "notifyBodyExpression", "notifyHtmlExpression", "notifyRecordScoped",
                "attachKeyProperty", "attach", "attachEntity", "attachLanguageFkProperty", "attachLanguageTargetEntity", "attachReport");
        context.put("javaPerspective", sanitize(item, "perspective"));
        context.put("notifyRelationLoads", relationLoads(item.get("notifyRelationLoads"), parameters));
        context.put("javaForEachPerspective", NamingHelper.sanitizeJavaIdentifier(strOr(item, "forEachPerspective", "")));
        bindDeepLinks(item, context);
        bindNotifyOutcome(item, context, parameters);
        bindAttachLanguage(item, context, parameters);
        bindAttachReport(item, context);
    }

    /**
     * Binds an event-driven posting rule - the handler that emits mapped rows into a target, keyed by
     * the back reference so it stays idempotent.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindPost(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "name", "className", "sourcePerspective", "sourceKeyField", "isCreate", "event", "statusProperty",
                "statusValue", "perItem", "itemsEntity", "itemsFk", "itemsPerspective", "into", "targetPerspective", "targetPk", "backRef");
        context.put("assigns", assignments(item.get("assigns")));
        context.put("sourceEntity", item.get("entity"));
        context.put("sourceJavaPerspective", sanitize(item, "sourcePerspective"));
        context.put("itemsJavaPerspective", sanitize(item, "itemsPerspective"));
        context.put("targetJavaPerspective", sanitize(item, "targetPerspective"));
        // The target's period lock (#8772), as a posting carries it - empty for a row that writes
        // nothing locked, and for a .glue written before the key existed.
        bindPeriodLock(item, context);
        context.put("heldStatusValues", strOr(item, "heldStatusValues", strOr(item, "statusValue", "")));
        context.put("sweeps", !str(context, "periodRegisterEntity").isEmpty() && !str(context, "backRef").isEmpty());
    }

    /**
     * Binds the period-reopen sweep of a {@code posts:} row (#8772) onto the posting's sweep template:
     * the row's source, target and status guard under the names that template reads, and the post
     * handler as the one it re-runs.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindPostReopen(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        bindPost(item, context, parameters);
        context.put("handlerClassName", str(item, "className") + "Post");
        context.put("targetEntity", item.get("into"));
        context.put("guardProperty", strOr(item, "statusProperty", ""));
        context.put("guardValue", strOr(item, "statusValue", ""));
        context.put("sourceJavaGenFolder", str(parameters, "javaGenFolderName"));
    }

    /**
     * Binds the reopening relay of a period register (#8755): the handler that re-announces a period
     * standing open again on the model-agnostic topic a posting of another model listens to.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindPeriodReopenNotice(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "name", "className", "perspective", "keyField", "startProperty", "endProperty", "statusProperty",
                "closedValues", "topicSuffix");
        context.put("javaPerspective", sanitize(item, "perspective"));
    }

    /**
     * Binds the period lock a posting or a {@code posts:} row carries from its target (#7703, #8772).
     * Every key defaults to the EMPTY STRING rather than being left out, because the templates gate on
     * it - an absent reference renders as its own literal and would read as "there is a lock" for every
     * entry of a .glue written before the key existed.
     *
     * @param item the descriptor
     * @param context the template context
     */
    private static void bindPeriodLock(Map<String, Object> item, Map<String, Object> context) {
        for (String key : new String[] {"periodRegisterEntity", "periodRegisterPerspective", "periodRegisterKeyField",
                "periodStartProperty", "periodEndProperty", "periodStatusProperty", "periodClosedValues", "periodDateProperty",
                "periodSourceDateProperty", "reopenClassName", "reopenTopicSuffix", "periodRegisterModel"}) {
            context.put(key, strOr(item, key, ""));
        }
        context.put("periodRegisterJavaPerspective", sanitize(item, "periodRegisterPerspective"));
    }

    /**
     * Binds a declarative posting - the handler that creates a document and its computed items from a
     * source record's transition.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindPosting(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "name", "className", "isCreate", "sourcePerspective", "sourceEntity", "sourceKeyField", "guardProperty",
                "guardValue", "targetEntity", "targetPk", "itemsEntity", "itemsFk", "backRefProperty", "stornoProperty",
                "stornoFilterProperty", "hasRule", "ruleEntity", "ruleMatchProperty", "ruleMatchValueJava", "usedRuleColumns");
        // The target's period lock (#7703): the handler asks the register before it writes, and the
        // sweep re-runs what a closed period refused.
        bindPeriodLock(item, context);
        context.put("handlerClassName", str(item, "className") + "Posting");
        // The statuses the posting holds in (#8243). A .glue written before it holds the guard status
        // alone - exactly what that shape's handler and sweep tested.
        context.put("heldStatusValues", strOr(item, "heldStatusValues", strOr(item, "guardValue", "")));
        // The statuses that say the source was withdrawn before its posting ran (#8505). A .glue written
        // before it vetoes none, as that shape's handler judged only the guard.
        context.put("sourceStatusProperty", strOr(item, "sourceStatusProperty", ""));
        context.put("withdrawnStatusValues", strOr(item, "withdrawnStatusValues", ""));
        // The source properties the derivation reads, which a derived write must touch to count as an
        // edit for the follower (#8504). Absent from a .glue written before it, which must not read as
        // "reads nothing" - that would skip every derived write - so the skip is gated on the key.
        context.put("watchesDerivedWrites", item.containsKey("derivationReads"));
        context.put("derivationReads", item.containsKey("derivationReads") ? item.get("derivationReads") : List.of());
        // The derived line rows, each cell and each row guard rendered from the reading the glue
        // carries (issue #7425); the classifier ternaries the handler null-guards up front are the
        // very cells that carry one, collected here rather than shipped twice.
        List<Map<String, Object>> itemRows = rows(item.get("itemRows"));
        context.put("itemRows", itemRows);
        context.put("conditionalRuleGuards",
                item.containsKey("conditionalRuleGuards") ? item.get("conditionalRuleGuards") : conditionalRuleGuards(itemRows));
        // The bound axis (issue #6929): the channel the handler subscribes to, and the sentence its
        // header comment describes it in. Both are absent from a .glue written before the enrichment
        // phase existed, and a bare reference would render as its own literal - so each falls back to
        // exactly what that shape used to emit, the two-state lifecycle branch the template hardcoded.
        context.put("topicSuffix", strOr(item, "topicSuffix", truthy(item, "isCreate") ? "" : "-transitioned"));
        context.put("moment",
                strOr(item, "moment", truthy(item, "isCreate") ? "is created" : "transitions into status " + str(item, "guardValue")));
        boolean crossModel = truthy(item, "crossModel");
        context.put("sourceTopicProject", crossModel ? item.get("sourceProject") : parameters.get("projectName"));
        context.put("sourceJavaGenFolder", crossModel ? sanitize(item, "sourceGenFolder") : str(parameters, "javaGenFolderName"));
        context.put("sourceJavaPerspective", sanitize(item, "sourcePerspective"));
        context.put("targetJavaPerspective", sanitize(item, "targetPerspective"));
        context.put("itemsJavaPerspective", sanitize(item, "itemsPerspective"));
        context.put("ruleJavaPerspective", truthy(item, "rulePerspective") ? sanitize(item, "rulePerspective") : "");
        // The amendment half (issue #7071). A .glue written before it carries neither key, and a bare
        // reference would render as its own literal - so both fall back to what that shape used to
        // emit: no compared properties (every existing post reads as unchanged, the old no-op) and no
        // lifecycle guard around the rewrite.
        context.put("amendableGuard", strOr(item, "amendableGuard", ""));
        // Which posted documents are history (issue #7959). A .glue written before it counts every one,
        // as that shape's handler did.
        context.put("deadEntryCondition", strOr(item, "deadEntryCondition", ""));
        // The following values a rewrite leaves to the repository (#9709). A .glue written before it names
        // none, and its handler carries them back as that shape's did.
        context.put("followingUnassigned", item.containsKey("followingUnassigned") ? item.get("followingUnassigned") : List.of());
        // The compared item cells, each carrying how the write leaves its column. #7188 renamed the
        // #7163 key `expressionDefault` to `compareOnlyWhenDerived` and the template reads only the new
        // one, so a .glue generated between the two rendered its CURRENT_DATE-default cells with that
        // treatment silently dropped - a plain same() reading every redelivery of such a row as an
        // amendment - until the intent was re-generated (#7234). The former spelling is honoured
        // wherever the current one is absent, here and in the header assignments normalised below.
        context.put("itemComparedProps", comparedCells(item.get("itemComparedProps")));
        // Which of the default-aware comparison helpers the handler's own comparison calls, and so
        // which of them the template must emit alongside it. Unbound, they read as undefined and every
        // call to one of the two helpers was emitted without its method - a generated handler that does
        // not compile the moment a compared posting column carries a default (#7177). A .glue written
        // before the amendment half carries neither key and needs neither helper.
        context.put("comparesAgainstDefaults", truthy(item, "comparesAgainstDefaults"));
        context.put("comparesUnlessDerivedIsEmpty", truthy(item, "comparesUnlessDerivedIsEmpty"));
        // The source-following half (issue #7634): the create posting's twin on the source's edit,
        // which never writes a first post, and the reversal of a DELETED source, read off the
        // -deleted payload and mirroring the original's stored lines. A .glue written before it
        // carries none of the keys and binds what that shape emitted: a re-loading handler that
        // derives its lines and may create the post.
        context.put("followsSource", truthy(item, "followsSource"));
        context.put("fromPayload", truthy(item, "fromPayload"));
        context.put("mirrorsOriginal", truthy(item, "mirrorsOriginal"));
        context.put("mirrorRows", rows(item.get("mirrorRows")));
        List<Map<String, Object>> headerAssignments = headerAssignments(item.get("headerAssignments"));
        context.put("headerAssignments", headerAssignments);
        context.put("hoistsHeaderValues", headerAssignments.stream()
                                                           .anyMatch(assignment -> truthy(assignment, "hoisted")));
    }

    /**
     * Normalises the header assignments of a posting. The keys the hoisting half of the amend
     * comparison reads (#7131) live <em>inside</em> each entry rather than on the descriptor, so the
     * fallbacks the descriptor's own keys carry do not reach them: an entry written before that change
     * carries {@code targetProp} and {@code expr} alone, and the bare references would render as their
     * own literal text - {@code var $a.local = source.Date;}, which does not compile.
     *
     * <p>
     * Each entry therefore falls back to exactly what its shape used to emit: the expression read
     * inline at both the comparison and the assignment, no hoisted local, and no default-aware
     * comparison. {@code value} is what both sites read, so the template needs no branch of its own.
     * The "compare only when derived" flag is read under either of its spellings - see
     * {@code comparesOnlyWhenDerived} (dirigible #7234).
     *
     * @param raw the declared assignments
     * @return the normalised assignments
     */
    static List<Map<String, Object>> headerAssignments(Object raw) {
        List<Map<String, Object>> assignments = new ArrayList<>();
        for (Map<String, Object> declared : asMaps(raw)) {
            String local = strOr(declared, "local", "");
            String expr = expression(declared, "expr", "");
            Map<String, Object> assignment = new LinkedHashMap<>();
            assignment.put("targetProp", declared.get("targetProp"));
            assignment.put("expr", expr);
            assignment.put("hoisted", !local.isEmpty());
            assignment.put("local", local);
            assignment.put("value", local.isEmpty() ? expr : local);
            assignment.put("derivedDefault", derivedDefault(declared));
            assignment.put("compareOnlyWhenDerived", comparesOnlyWhenDerived(declared));
            assignment.put("overwrittenOnSave", truthy(declared, "overwrittenOnSave"));
            assignments.add(assignment);
        }
        return assignments;
    }

    /**
     * The compared item properties of a posting, copied, with the "compare only when derived" flag read
     * under its #7163 spelling {@code expressionDefault} wherever the #7188 spelling
     * {@code compareOnlyWhenDerived} is absent (dirigible #7234). A cell carrying the current key keeps
     * it; a cell carrying neither - a .glue written before the amendment half, or a plainly compared
     * column - is copied as it is, and an absent list binds as an empty one.
     *
     * @param raw the descriptor's list of cells, may be absent
     * @return the cells the template renders
     */
    static List<Map<String, Object>> comparedCells(Object raw) {
        List<Map<String, Object>> cells = new ArrayList<>();
        for (Map<String, Object> cell : asMaps(raw)) {
            Map<String, Object> resolved = ModelValues.copy(cell);
            if (!resolved.containsKey("compareOnlyWhenDerived") && resolved.containsKey("expressionDefault")) {
                resolved.put("compareOnlyWhenDerived", comparesOnlyWhenDerived(cell));
            }
            resolved.put("derivedDefault", derivedDefault(cell));
            cells.add(resolved);
        }
        return cells;
    }

    /**
     * The Java literal {@code same()} compares a defaulted column against, rendered from the READING
     * the glue carries (issue #7406) - the default the insert would fill the column with, which is what
     * makes a redelivery distinguishable from an amendment (#7131).
     *
     * <p>
     * The empty string is the "no default" answer, not an absent key: the template's own {@code #if}
     * reads it, and an undefined Velocity variable renders as its own name. A .glue written before the
     * split carries the Java itself and is read exactly as it always was.
     *
     * @param entry the assignment or compared cell as the descriptor carries it
     * @return the literal, or the empty string
     */
    private static String derivedDefault(Map<String, Object> entry) {
        String rendered = JavaLiterals.derivedDefaultExpression(entry.get("derivedDefaultValue"));
        return rendered != null ? rendered : strOr(entry, "derivedDefault", "");
    }

    /**
     * Whether a compared cell's column is filled only when the write leaves it empty, read under the
     * #7188 spelling {@code compareOnlyWhenDerived} when the cell carries it and under the #7163
     * spelling {@code expressionDefault} otherwise - the ONE rule both the header assignments and the
     * item cells are read by, so a .glue generated between the two releases renders the treatment its
     * intent asked for instead of a plain comparison (dirigible #7234).
     *
     * @param cell the compared cell as the descriptor carries it
     * @return the flag
     */
    private static boolean comparesOnlyWhenDerived(Map<String, Object> cell) {
        return cell.containsKey("compareOnlyWhenDerived") ? truthy(cell, "compareOnlyWhenDerived") : truthy(cell, "expressionDefault");
    }

    /**
     * Binds a print feeder - the controller that assembles the nested payload a print template binds. A
     * cross-model node's fields are deliberately not enumerated: the template copies the loaded record
     * reflectively, so this project's generated output survives the owner retiring a field.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindPrintFeeder(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "className", "entity", "rootScalars", "itemsEntity", "itemsFkProperty", "itemScalars");
        context.put("rootKeyClass", keyClass(item, "rootKeyType"));
        context.put("javaPerspective", sanitize(item, "perspective"));
        context.put("itemsJavaPerspective", sanitize(item, "itemsPerspective"));
        context.put("hasCrossModel", Boolean.TRUE.equals(item.get("hasCrossModel")));
        // The role gate of the endpoint (issue #7921), as for a click (#7913): a .glue written before the
        // key existed renders an empty gate that no caller satisfies, never the ungated endpoint.
        context.put("readRolesJavaLiteral", JavaLiterals.escape(strOr(item, "readRoles", "")));
        // Whether a record of the payload may withhold a field from the caller, so serve() strips it.
        context.put("withholdsReads", Boolean.TRUE.equals(item.get("withholdsReads")));
        List<Object> itemNodes = feederNodes(item.get("itemNodes"), parameters, false);
        List<Object> nodes = feederNodes(item.get("nodes"), parameters, true);
        context.put("itemNodes", itemNodes);
        context.put("nodes", nodes);
        // Whether any node follows its record's own references (issue #7752) - drives the one shared
        // per-payload load cache. A .glue written before the key existed has none, and renders as before.
        context.put("expandsReferences", expandsReferences(nodes) || expandsReferences(itemNodes));
    }

    /**
     * Resolves the relation nodes of a print feeder.
     *
     * @param raw the declared nodes
     * @param parameters the generation parameters
     * @param withParent whether the nodes carry a parent reference
     * @return the resolved nodes
     */
    private static List<Object> feederNodes(Object raw, Map<String, Object> parameters, boolean withParent) {
        List<Object> nodes = new ArrayList<>();
        for (Map<String, Object> node : asMaps(raw)) {
            boolean crossModel = Boolean.TRUE.equals(node.get("crossModel"));
            Map<String, Object> resolved = new LinkedHashMap<>();
            resolved.put("entityVar", node.get("entityVar"));
            resolved.put("mapVar", node.get("mapVar"));
            if (withParent) {
                resolved.put("parentEntityVar", node.get("parentEntityVar"));
                resolved.put("parentMapVar", node.get("parentMapVar"));
            }
            resolved.put("fkProperty", node.get("fkProperty"));
            resolved.put("keyInParent", node.get("keyInParent"));
            resolved.put("entity", node.get("entity"));
            resolved.put("crossModel", crossModel);
            resolved.put("model", node.get("model"));
            resolved.put("genFolder", crossModel ? sanitize(node, "model") : str(parameters, "javaGenFolderName"));
            resolved.put("javaPerspective", sanitize(node, "perspective"));
            resolved.put("labelField", node.get("labelField"));
            resolved.put("scalars", node.get("scalars"));
            // Only a record of another model is followed: this model's own relations are named nodes.
            resolved.put("expandReferences", crossModel && Boolean.TRUE.equals(node.get("expandReferences")));
            nodes.add(resolved);
        }
        return nodes;
    }

    private static boolean expandsReferences(List<Object> nodes) {
        return nodes.stream()
                    .anyMatch(node -> Boolean.TRUE.equals(((Map<?, ?>) node).get("expandReferences")));
    }

    /**
     * Binds a snapshot generator - the delegate that renders a document through its print feeder and
     * stores the result as an attachment.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindSnapshot(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "master", "masterPk", "languageFkProperty", "languageTargetEntity", "snapshotEntity", "snapshotMasterFk");
        context.put("masterKeyPrimitive", keyPrimitive(item, "masterKeyType"));
        bindExpression(context, item, "language", "languageExpression", false);
        bindExpression(context, item, "fileName", "fileNameExpression", false);
        context.put("masterJavaPerspective", NamingHelper.sanitizeJavaIdentifier(strOr(item, "masterPerspective", "")));
        // The one-hop loads a fileName pattern reads off the master - the same shape (and the same
        // cross-model package resolution) a notify listener's relation loads have.
        context.put("fileNameLoads", relationLoads(item.get("fileNameLoads"), parameters));
        context.put("languageTargetJavaPerspective", NamingHelper.sanitizeJavaIdentifier(strOr(item, "languageTargetPerspective", "")));
        context.put("languageTargetJavaGenFolder",
                truthy(item, "languageTargetModel") ? sanitize(item, "languageTargetModel") : str(parameters, "javaGenFolderName"));
        context.put("snapshotJavaPerspective", sanitize(item, "snapshotPerspective"));
    }

    /**
     * Binds a numbering stamp - the delegate that allocates the real document number at the issue step.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindNumbering(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        // The RAW perspective too, not only the sanitized Java one: the stamp publishes "-updated", and
        // an event topic is built from the raw perspective (the sanitized form is the Java package).
        // perDefault: the partition a null FK falls back to (the relation's init:, #7101).
        copy(context, item, "entity", "masterPk", "field", "series", "per", "perDefault", "perspective");
        copyJavaLiterals(context, item, "series");
        context.put("masterKeyPrimitive", keyPrimitive(item, "masterKeyType"));
        context.put("partitionJava", NumberPartitions.expression("entity", str(item, "per"), str(item, "perDefault")));
        context.put("javaPerspective", sanitize(item, "perspective"));
        // The status each stamp step precedes (#7577), keyed the way the running stamp finds itself:
        // the process definition's key and the activity id. A .glue written before the key carries no
        // gates, which leaves the stamp as it was.
        List<Map<String, Object>> gates = new ArrayList<>();
        for (Map<String, Object> gate : asMaps(item.get("gates"))) {
            String status = str(gate, "status");
            if (status == null || !status.matches("\\d+")) {
                continue;
            }
            Map<String, Object> bound = new LinkedHashMap<>();
            bound.put("keyJavaLiteral", JavaLiterals.escape(str(gate, "process") + "/" + str(gate, "step")));
            bound.put("status", status);
            gates.add(bound);
        }
        context.put("statusGates", gates);
    }

    /**
     * Binds an effective-dated register lookup - the listener that fills a to-one from the register row
     * valid on the record's date.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindResolve(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        copy(context, item, "name", "className", "entity", "perspective", "keyProperty", "topicSuffix", "setProperty", "registerEntity",
                "registerPerspective", "registerValueProperty", "matchSummary", "startProperty", "endProperty", "valueProperty",
                "outcomeProperty", "statusProperty", "foundStatus", "notFoundStatus", "ambiguousStatus", "writesStatus");
        bindEventGuard(context, item);
        // The `where:` filter keys arrived after resolves shipped, so a `.glue` written before them
        // carries neither - and `copy` REMOVES an absent key, which Velocity then renders as its own
        // literal (`${filterSummary}` in the generated javadoc, an unfiltered lookup that LOOKS
        // filtered). Default them to the no-filter shape instead, the same migration pattern the
        // create-from's topicSuffix uses.
        context.put("filters", item.containsKey("filters") ? item.get("filters") : java.util.List.of());
        context.put("filterSummary", strOr(item, "filterSummary", ""));
        context.put("javaPerspective", sanitize(item, "perspective"));
        context.put("javaRegisterPerspective", sanitize(item, "registerPerspective"));
        // The header-path and scalar-copy keys (dirigible #7025) arrived after resolves shipped, so a
        // `.glue` written before them carries none - defaulted to the no-path, no-copy shape for the
        // same reason `filters` is: an absent key renders as its own literal in Velocity, which here
        // would be a load of a record named `${load.entity}` and a lookup that does not compile.
        context.put("matches", resolveMatches(item.get("matches"), parameters));
        context.put("valueExpression", strOr(item, "valueExpression", "entity." + str(item, "valueProperty")));
        context.put("pathLoads", resolvePathLoads(item.get("pathLoads"), parameters));
        // The copies themselves are filled by the record's repository at write time (#7911); the handler
        // only names them in its javadoc.
        context.put("hasCopies", strOr(item, "hasCopies", "false"));
        context.put("copySummary", strOr(item, "copySummary", ""));
        // The as-of mode (#7916): the register start column's type, or "" for a lookup by period.
        context.put("asOf", strOr(item, "asOf", ""));
    }

    /**
     * A lookup's match keys, each hoisted into a local by the generated handler. A descriptor written
     * before header paths existed carries only the record's own column, which is exactly what the
     * default expression reads.
     *
     * @param raw the declared match keys
     * @param parameters the generation parameters
     * @return the resolved match keys
     */
    private static List<Object> resolveMatches(Object raw, Map<String, Object> parameters) {
        List<Object> matches = new ArrayList<>();
        for (Map<String, Object> match : asMaps(raw)) {
            Map<String, Object> resolved = ModelValues.copy(match);
            resolved.put("recordExpression", strOr(match, "recordExpression", "entity." + str(match, "recordProperty")));
            resolved.put("local", strOr(match, "local", "key" + matches.size()));
            matches.add(resolved);
        }
        return matches;
    }

    /**
     * Resolves each hop of a lookup's header path to the generated classes it loads. A cross-model hop
     * resolves against the owner model's generation folder, as every other cross-model reference does.
     *
     * @param raw the declared hops
     * @param parameters the generation parameters
     * @return the resolved hops
     */
    private static List<Object> resolvePathLoads(Object raw, Map<String, Object> parameters) {
        List<Object> loads = new ArrayList<>();
        for (Map<String, Object> load : asMaps(raw)) {
            String genFolder = truthy(load, "crossModel") ? sanitize(load, "targetModel") : str(parameters, "javaGenFolderName");
            String qualified = "gen." + genFolder + ".data." + sanitize(load, "perspective") + "." + str(load, "entity");
            Map<String, Object> resolved = new LinkedHashMap<>();
            resolved.put("local", load.get("local"));
            resolved.put("sourceExpression", load.get("sourceExpression"));
            resolved.put("entityClass", qualified + "Entity");
            resolved.put("repositoryClass", qualified + "Repository");
            loads.add(resolved);
        }
        return loads;
    }

    /**
     * Generates the roll-up handlers, coalescing every roll-up that shares a child entity, a parent
     * relation and an event into ONE handler.
     *
     * <p>
     * The coalescing is what keeps the totals correct: separate handlers would each persist the whole
     * parent row and clobber each other's fields. The event is part of the grouping key because a
     * handler binds exactly one topic, so each of the child's create / update / delete events yields
     * its own handler carrying the aggregate blocks of every roll-up that shares that child and
     * relation.
     *
     * <p>
     * The roll-ups of a handler share its event, not their filter: each aggregate is computed over the
     * rows its own {@code where:} selects, so a handler reads the child rows once per distinct filter
     * (#8330) - and exactly once, as before, when they all declare the same one or none.
     *
     * @param source the template source
     * @param content the template content
     * @param model the model
     * @param parameters the generation parameters
     * @return the generated files
     * @throws IOException when rendering fails
     */
    private List<GeneratedFile> rollups(GenerationTemplateMetadataSource source, String content, Map<String, Object> model,
            Map<String, Object> parameters) throws IOException {
        Map<String, List<Map<String, Object>>> groups = new LinkedHashMap<>();
        for (Map<String, Object> rollup : asMaps(model.get("rollups"))) {
            // The child's MODEL is part of the key: a foreign child and a local one of the same name
            // rolling up through the same relation are two handlers, not one coalesced group.
            // A handler on the PARENT's topic (#9896) is a group of its own: its "-transitioned" is not the
            // child's.
            String key = strOr(rollup, "childModel", "") + "|" + str(rollup, "childEntity") + "|" + str(rollup, "fkProperty") + "|"
                    + strOr(rollup, "topicSuffix", "") + "|" + truthy(rollup, "onParent");
            groups.computeIfAbsent(key, ignored -> new ArrayList<>())
                  .add(rollup);
        }
        List<GeneratedFile> files = new ArrayList<>();
        for (List<Map<String, Object>> group : groups.values()) {
            Map<String, Object> first = group.get(0);
            boolean onParent = truthy(first, "onParent");
            // The key the event names: the child row's foreign key, or - on the parent's own topic - the
            // parent's id.
            String payloadKey = onParent ? str(first, "parentKey") : strOr(first, "fkProperty", "");
            // A roll-up recomputes from the store for the parent the fired child row points at, so the
            // key is read off that row itself - narrowed by the roll-up's OWN where:. The roll-ups of a
            // group share the handler, not the filter (#8330): each distinct filter reads its own rows,
            // the first into the template's `rows`, every further one into a query of its own.
            Map<String, List<Map<String, Object>>> byCriteria = new LinkedHashMap<>();
            for (Map<String, Object> rollup : group) {
                Map<String, Object> criteria = new LinkedHashMap<>();
                bindForeignKeyCriteria(criteria, rollup, "entity", payloadKey);
                byCriteria.computeIfAbsent(str(criteria, "criteriaExpression"), ignored -> new ArrayList<>())
                          .add(rollup);
            }
            // A status two or more roll-ups move is decided once per handler, after every sum of the
            // handler, from the parent row (#9978) - keyed by the status relation it decides.
            Map<String, Map<String, Object>> statusGroups = new LinkedHashMap<>();
            for (Map<String, Object> rollup : group) {
                if (!RollupAggregates.statusGroup(rollup)
                                     .isEmpty()) {
                    statusGroups.putIfAbsent(str(rollup, "statusField"), rollup);
                }
            }
            StringBuilder aggregateBlock = new StringBuilder();
            if (!onParent) {
                statusGroups.values()
                            .forEach(rollup -> aggregateBlock.append(RollupAggregates.renderStatusGroupFlag(rollup)));
            }
            int rowSets = 0;
            for (Map.Entry<String, List<Map<String, Object>>> rowSet : byCriteria.entrySet()) {
                // The take-over of a status decided together reads the sums off the parent row, so a row
                // set read only for it is not read at all.
                if (onParent && rowSet.getValue()
                                      .stream()
                                      .allMatch(rollup -> !RollupAggregates.statusGroup(rollup)
                                                                           .isEmpty())) {
                    continue;
                }
                rowSets++;
                String totals = rowSets == 1 ? "totals" : "totals" + rowSets;
                aggregateBlock.append(RollupAggregates.renderTotals(str(first, "childEntity"), totals, rowSet.getKey(), rowSet.getValue()));
                for (Map<String, Object> rollup : rowSet.getValue()) {
                    if (onParent && !RollupAggregates.statusGroup(rollup)
                                                     .isEmpty()) {
                        continue;
                    }
                    aggregateBlock.append(onParent ? RollupAggregates.renderStatusTakeOver(rollup, totals)
                            : RollupAggregates.render(rollup, totals, rowSet.getKey()));
                }
            }
            statusGroups.values()
                        .forEach(rollup -> aggregateBlock.append(onParent ? RollupAggregates.renderStatusGroupTakeOver(rollup)
                                : RollupAggregates.renderStatusGroup(rollup)));
            Map<String, Object> context = ModelValues.copy(parameters);
            copy(context, first, "className", "childEntity", "childPerspective", "parentEntity", "parentPerspective", "fkProperty");
            context.put("onParent", onParent);
            context.put("payloadKey", payloadKey);
            context.put("javaChildPerspective", sanitize(first, "childPerspective"));
            context.put("javaParentPerspective", sanitize(first, "parentPerspective"));
            // A cross-model roll-up writes into the owner model's generated package.
            context.put("parentGenFolder",
                    truthy(first, "parentCrossModel") ? sanitize(first, "parentModel") : str(parameters, "javaGenFolderName"));
            // ... and reads a cross-model CHILD out of the package - and off the topic - of the project
            // that owns it. Both fall back to this project, so a local roll-up renders unchanged.
            boolean childCrossModel = truthy(first, "childCrossModel");
            context.put("childGenFolder", childCrossModel ? sanitize(first, "childModel") : str(parameters, "javaGenFolderName"));
            context.put("childProject", childCrossModel ? str(first, "childProject") : str(parameters, "projectName"));
            context.put("topicSuffix", strOr(first, "topicSuffix", ""));
            context.put("aggregateBlock", aggregateBlock.toString());
            files.add(render(source, content, ModelValues.cleaned(context)));
        }
        return files;
    }

    /**
     * Generates the keyed aggregate handlers. Each declared aggregate expands into four handlers - one
     * per source event - because every one upserts the incoming row's key tuple and recomputes the
     * total from the store, which makes them idempotent and self-healing.
     *
     * <p>
     * The fourth, re-keyed, variant is the same handler fed a row whose grouping moved: the repository
     * publishes that event only when a grouping key actually changed - the previous row, so recomputing
     * the former tuple, which no longer contains it, drops the total it left behind, and on the
     * targeted write path the written row as well, since that path publishes no "-updated" for the
     * tuple the row moved into. Without it, editing a grouping key leaves a stale aggregate behind.
     *
     * @param source the template source
     * @param content the template content
     * @param model the model
     * @param parameters the generation parameters
     * @return the generated files
     * @throws IOException when rendering fails
     */
    private List<GeneratedFile> aggregates(GenerationTemplateMetadataSource source, String content, Map<String, Object> model,
            Map<String, Object> parameters) throws IOException {
        List<GeneratedFile> files = new ArrayList<>();
        for (Map<String, Object> aggregate : asMaps(model.get("aggregates"))) {
            List<Map<String, Object>> keys = asMaps(aggregate.get("keys"));
            StringBuilder keyNullGuards = new StringBuilder();
            StringBuilder keyCriteria = new StringBuilder("Criteria.create()");
            StringBuilder keyAssigns = new StringBuilder();
            List<String> keyNames = new ArrayList<>(keys.size());
            for (Map<String, Object> keyEntry : keys) {
                String key = str(keyEntry, "key");
                keyNames.add(key);
                keyNullGuards.append(" || row.")
                             .append(key)
                             .append(" == null");
                keyCriteria.append(".eq(\"")
                           .append(key)
                           .append("\", row.")
                           .append(key)
                           .append(")");
                keyAssigns.append("        target.")
                          .append(key)
                          .append(" = row.")
                          .append(key)
                          .append(";\n");
            }
            String sumField = str(aggregate, "sumField");
            String aggregateStep = "count".equals(str(aggregate, "op")) ? "agg = agg.add(java.math.BigDecimal.ONE);"
                    : "if (r." + sumField + " != null) { agg = agg.add(r." + sumField + "); }";
            for (AggregateVariant variant : AggregateVariant.values()) {
                Map<String, Object> context = ModelValues.copy(parameters);
                copy(context, aggregate, "op", "sourceEntity", "sourcePerspective", "targetEntity", "targetPerspective", "targetField",
                        "targetPk", "sumField");
                context.put("className", str(aggregate, "className") + "Aggregate" + variant.classSuffix());
                context.put("topicSuffix", variant.topicSuffix());
                context.put("sourceJavaPerspective", sanitize(aggregate, "sourcePerspective"));
                context.put("targetJavaPerspective", sanitize(aggregate, "targetPerspective"));
                context.put("keyList", String.join(", ", keyNames));
                context.put("keyNullGuards", keyNullGuards.toString());
                context.put("keyCriteria", keyCriteria.toString());
                context.put("keyAssigns", keyAssigns.toString());
                context.put("aggregateStep", aggregateStep);
                files.add(render(source, content, ModelValues.cleaned(context)));
            }
        }
        return files;
    }

    /**
     * Binds the coordinates a print attachment's render language is resolved through.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindAttachLanguage(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        // The render language and the file name, each rendered from the reading the glue carries
        // (issue #7425): a literal, the platform default, a language read off a loaded record; a
        // sanitized file-name pattern or the document's number-or-id default.
        bindExpression(context, item, "attachLanguage", "attachLanguageExpression", false);
        bindExpression(context, item, "attachFileName", "attachFileNameExpression", false);
        context.put("attachLanguageJavaTargetPerspective",
                NamingHelper.sanitizeJavaIdentifier(strOr(item, "attachLanguageTargetPerspective", "")));
        context.put("attachLanguageJavaGenFolder", truthy(item, "attachLanguageCrossModel") ? sanitize(item, "attachLanguageTargetModel")
                : str(parameters, "javaGenFolderName"));
    }

    /**
     * Binds where a report attachment's generated repository lives. A {@code .report} is generated as
     * its own model file, so its generation folder is the REPORT's name rather than this glue's, and
     * its perspective is the fixed {@code Reports} every report backend is emitted under - the two
     * facts that compose the package, resolved here because this is the layer that knows the generated
     * layout (the intent descriptor carries only the report's name).
     *
     * @param item the descriptor
     * @param context the template context
     */
    private static void bindAttachReport(Map<String, Object> item, Map<String, Object> context) {
        String report = strOr(item, "attachReport", "");
        context.put("attachReportGenFolder", report.isEmpty() ? "" : NamingHelper.sanitizeJavaIdentifier(report));
        context.put("attachReportPerspective", report.isEmpty() ? "" : NamingHelper.sanitizeJavaIdentifier(REPORT_PERSPECTIVE));
        context.put("attachReportBindings",
                item.get("attachReportBindings") == null ? new ArrayList<>() : item.get("attachReportBindings"));
    }

    /**
     * Binds the deep-link keys every notify call site carries: which of the reserved link locals
     * ({@code recordUrl} / {@code inboxUrl} / {@code shareUrl}) the message references, plus the entity
     * and key property the record link is built from. The route itself is assembled in the template,
     * which is the layer that knows the generated application's URL layout.
     *
     * @param item the descriptor
     * @param context the template context
     */
    private static void bindDeepLinks(Map<String, Object> item, Map<String, Object> context) {
        copy(context, item, "usesRecordUrl", "usesInboxUrl", "usesShareUrl", "recordUrlEntity", "recordUrlKeyProperty");
    }

    /**
     * Resolves a notify block's optional delivery-outcome stamp (dirigible #7023) - the record the
     * attempt is recorded on, and the Java class of its repository.
     *
     * <p>
     * Defaulted to the no-stamp shape rather than copied, because a {@code .glue} written before these
     * keys existed carries none of them: an absent key renders as its own literal in Velocity, which
     * here would be a repository named {@code ${notifyOutcomeEntity}Repository} and a sender that does
     * not compile. The same migration the {@code filters} keys of a lookup take.
     *
     * <p>
     * The repository arrives fully qualified rather than as an import, so the sender needs no
     * conditional import block for a class only one of its branches names - the assignee walk's hops
     * take the same shape. The RAW perspective travels alongside it because the failure TOPIC is built
     * from that, while the Java package is its sanitized form.
     *
     * @param item the descriptor
     * @param context the template context
     * @param parameters the generation parameters
     */
    private static void bindNotifyOutcome(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters) {
        String property = strOr(item, "notifyOutcomeProperty", "");
        context.put("notifyOutcomeProperty", property);
        context.put("notifyOutcomeEntity", strOr(item, "notifyOutcomeEntity", ""));
        // The RAW perspective stays too: the failure topic is built from it, while the sanitized form
        // is the Java package the repository lives in.
        context.put("notifyOutcomePerspective", strOr(item, "notifyOutcomePerspective", ""));
        context.put("notifyOutcomeKeyProperty", strOr(item, "notifyOutcomeKeyProperty", ""));
        context.put("notifyOutcomeLength", strOr(item, "notifyOutcomeLength", "64"));
        context.put("notifyOutcomeRepositoryClass",
                property.isEmpty() ? ""
                        : "gen." + str(parameters, "javaGenFolderName") + ".data."
                                + NamingHelper.sanitizeJavaIdentifier(strOr(item, "notifyOutcomePerspective", "")) + "."
                                + strOr(item, "notifyOutcomeEntity", "") + "Repository");
    }

    /**
     * Resolves the Java package of each one-hop relation load. A cross-model load imports from the
     * owner model's generation folder; a same-model one from this project's.
     *
     * @param raw the declared loads
     * @param parameters the generation parameters
     * @return the resolved loads
     */
    private static List<Object> relationLoads(Object raw, Map<String, Object> parameters) {
        List<Object> loads = new ArrayList<>();
        for (Map<String, Object> load : asMaps(raw)) {
            Map<String, Object> resolved = ModelValues.copy(load);
            resolved.put("javaTargetPerspective", sanitize(load, "targetPerspective"));
            resolved.put("javaGenFolder",
                    truthy(load, "crossModel") ? sanitize(load, "targetModel") : str(parameters, "javaGenFolderName"));
            loads.add(resolved);
        }
        return loads;
    }

    /**
     * Copies keys from a descriptor onto a template context. A key the descriptor does not carry is
     * <em>removed</em> from the context rather than set to null, because the context starts as a copy
     * of the generation parameters and may already hold a same-named value.
     *
     * @param target the template context
     * @param source the descriptor
     * @param keys the keys to copy
     */
    /**
     * The Java expression converting {@code id} (a String) to a primary key of the given intent type.
     */
    private static String keyParse(String keyType) {
        return switch (keyType == null ? "integer" : keyType) {
            case "long" -> "Long.valueOf(id)";
            case "string", "text", "uuid" -> "id";
            default -> "Integer.valueOf(id)";
        };
    }

    /**
     * The Java class a record's own key is taken in (#9826): the descriptor names a {@code long} key,
     * and one naming none - an integer key, or a .glue written before the key existed - is an Integer.
     */
    private static String keyClass(Map<String, Object> item, String keyType) {
        return "long".equals(str(item, keyType)) ? "Long" : "Integer";
    }

    /**
     * The primitive of {@link #keyClass}, which also prefixes the {@link Number} accessor reading it.
     */
    private static String keyPrimitive(Map<String, Object> item, String keyType) {
        return "long".equals(str(item, keyType)) ? "long" : "int";
    }

    private static void copy(Map<String, Object> target, Map<String, Object> source, String... keys) {
        for (String key : keys) {
            if (source.containsKey(key)) {
                target.put(key, source.get(key));
            } else {
                target.remove(key);
            }
        }
    }

    /**
     * Copies the escaped twin of each named descriptor value, for the templates that write it into a
     * Java string literal.
     *
     * <p>
     * Every one of these is authored: a setter's value, a series name, a cron expression, a queue or
     * topic name, a webhook path. Interpolated verbatim, a quote or a backslash in any of them ends the
     * literal it is written into and fails the compile of the whole generated module - not just the one
     * class carrying it (#7295, the #7241 class). A key the descriptor does not carry is removed rather
     * than emptied, so the template's {@code #if} reads its absence exactly as it reads the raw key's.
     *
     * @param target the template context
     * @param source the descriptor
     * @param keys the keys whose twins to derive
     */
    static void copyJavaLiterals(Map<String, Object> target, Map<String, Object> source, String... keys) {
        for (String key : keys) {
            String value = str(source, key);
            if (value == null) {
                target.remove(key + "JavaLiteral");
            } else {
                target.put(key + "JavaLiteral", JavaLiterals.escape(value));
            }
        }
    }

    /**
     * Derives a descriptor's {@code Criteria} expression from the NEUTRAL clauses it carries (issue
     * #7406).
     *
     * <p>
     * The glue describes the query as clauses - an operator, a property, a value reading - and the
     * builder call is written here, the layer that knows it is generating Java. A descriptor written
     * before the split carries the rendered {@code criteriaExpression} instead and is bound as it
     * always was, so an unregenerated project renders byte-identically.
     *
     * @param target the template context
     * @param source the descriptor
     */
    static void bindCriteria(Map<String, Object> target, Map<String, Object> source) {
        if (source.containsKey("criteria")) {
            target.put("criteriaExpression", JavaLiterals.criteriaExpression(asMaps(source.get("criteria"))));
        } else {
            copy(target, source, "criteriaExpression");
        }
    }

    /**
     * The {@code Criteria} a roll-up or an expansion queries the affected rows by: the foreign key
     * alone, read off the row that fired the event or off the master being reconciled (issue #7406).
     *
     * <p>
     * Both used to reach here pre-rendered. The key and the owner are descriptor values this binder
     * already reads, so nothing is lost by writing the two-call builder here - and the
     * {@code org.eclipse.dirigible.sdk} package leaves the process description. A descriptor that still
     * carries the rendered expression keeps it.
     *
     * @param target the template context
     * @param source the descriptor
     * @param owner the variable the key is read off - {@code entity} for a roll-up's child row,
     *        {@code master} for an expansion's master
     * @param keyProperty the property on that variable holding the key
     */
    static void bindForeignKeyCriteria(Map<String, Object> target, Map<String, Object> source, String owner, String keyProperty) {
        if (source.containsKey("criteriaExpression")) {
            copy(target, source, "criteriaExpression");
            return;
        }
        String fkProperty = str(source, "fkProperty");
        // A roll-up may narrow WHICH of the child's rows it counts (issue #7542). The clauses are the
        // neutral ones every other criteria carries, appended to the foreign key the recompute is keyed
        // on - and the SAME clauses the capacity guard re-sums by, so the stored balance and the
        // enforced ceiling cannot disagree. A descriptor carrying none renders exactly as before.
        target.put("criteriaExpression", "Criteria.create().eq(\"" + JavaLiterals.escape(fkProperty == null ? "" : fkProperty) + "\", "
                + owner + "." + keyProperty + ")" + JavaLiterals.criteriaChain(asMaps(source.get("filter"))));
    }

    /**
     * The scheduled generation's natural key terms, with the Java the guard queries by derived from the
     * PERIOD each range term carries (issue #7406).
     *
     * <p>
     * A term naming a period is rendered into the two bounds of the current one - or, for a
     * {@code day}, into today itself; a term written before the split carries its own {@code lower} /
     * {@code upper} / {@code expr} and is passed through, so an unregenerated project renders
     * byte-identically.
     *
     * @param raw the declared terms
     * @return the terms, each carrying what the template reads
     */
    static List<Map<String, Object>> uniqueTerms(Object raw) {
        List<Map<String, Object>> terms = new ArrayList<>();
        for (Map<String, Object> declared : asMaps(raw)) {
            Map<String, Object> term = ModelValues.copy(declared);
            String period = str(declared, "period");
            String lower = JavaLiterals.periodLowerExpression(period);
            if (lower != null) {
                term.put("lower", lower);
                term.put("upper", JavaLiterals.periodUpperExpression(period));
            } else if ("day".equals(period)) {
                // A single day needs no range: `between(today, today)` is not what `run: day` says.
                term.put("expr", JavaLiterals.todayExpression());
            } else if (declared.containsKey("reading")) {
                // A property term reads the very value the target is about to be assigned (issue #7070)
                // - the same reading, rendered here (issue #7425).
                term.put("expr", expression(declared, "expr", ""));
            }
            terms.add(term);
        }
        return terms;
    }

    /**
     * Binds an event binding's guard - the Java boolean the generated handler tests before it acts -
     * from the NEUTRAL terms the glue carries (issue #7425), {@code true} when it carries none.
     *
     * <p>
     * A descriptor written before the split carries the rendered {@code guardExpression} instead and is
     * bound as it always was, so an unregenerated project renders byte-identically.
     *
     * @param target the template context
     * @param source the descriptor
     */
    static void bindEventGuard(Map<String, Object> target, Map<String, Object> source) {
        if (!source.containsKey("guardTerms")) {
            copy(target, source, "guardExpression");
            return;
        }
        String guard = JavaLiterals.conditionExpression(asMaps(source.get("guardTerms")));
        target.put("guardExpression", guard == null ? "true" : guard);
    }

    /**
     * Binds one expression key from the reading the glue carries (issue #7425), falling back to the
     * rendered key a descriptor written before the split carries - and to the empty string, the
     * templates' own "nothing here", when it carries neither or the reading is empty.
     *
     * @param target the template context
     * @param source the descriptor
     * @param readingKey the key the reading is carried under
     * @param renderedKey the key the template reads the Java under
     * @param qualified whether the SDK {@code Calc} is spelled fully qualified (a template that does
     *        not import it)
     */
    static void bindExpression(Map<String, Object> target, Map<String, Object> source, String readingKey, String renderedKey,
            boolean qualified) {
        if (source.containsKey(readingKey)) {
            String rendered = qualified ? JavaExpressions.qualifiedExpression(source.get(readingKey))
                    : JavaExpressions.expression(source.get(readingKey));
            target.put(renderedKey, rendered == null ? "" : rendered);
        } else {
            target.put(renderedKey, strOr(source, renderedKey, ""));
        }
    }

    /**
     * An assignment's Java expression: rendered from its {@code reading} when the glue carries one
     * (issue #7425), else the {@code expr} a descriptor written before the split carries.
     *
     * @param entry the assignment, prompt field or key term as the descriptor carries it
     * @param renderedKey the key the rendered Java is carried under
     * @param fallback the value when the entry carries neither
     * @return the expression
     */
    private static String expression(Map<String, Object> entry, String renderedKey, String fallback) {
        String rendered = entry.containsKey("reading") ? JavaExpressions.expression(entry.get("reading")) : null;
        return rendered != null ? rendered : strOr(entry, renderedKey, fallback);
    }

    /**
     * The assignments of a mapping - a create-from's fields, a posted row's cells, a prompted input's
     * conversion - each carrying the {@code expr} the template writes, rendered from its reading.
     *
     * @param raw the declared assignments, may be absent
     * @return the assignments the template renders
     */
    static List<Map<String, Object>> assignments(Object raw) {
        List<Map<String, Object>> assignments = new ArrayList<>();
        for (Map<String, Object> declared : asMaps(raw)) {
            Map<String, Object> assignment = ModelValues.copy(declared);
            assignment.put("expr", expression(declared, "expr", ""));
            assignments.add(assignment);
        }
        return assignments;
    }

    /**
     * The derived line rows of a posting or a create-from - each a {@code when} guard over the source
     * and the cells it assigns - with the guard and every cell rendered from their readings. A row with
     * no guard carries the empty string, which the template's own {@code #if} reads.
     *
     * @param raw the declared rows, may be absent
     * @return the rows the template renders
     */
    static List<Map<String, Object>> rows(Object raw) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> declared : asMaps(raw)) {
            Map<String, Object> row = ModelValues.copy(declared);
            String guard = declared.containsKey("guardReading") ? JavaExpressions.expression(declared.get("guardReading")) : null;
            row.put("guard", guard != null ? guard : strOr(declared, "guard", ""));
            row.put("assigns", assignments(declared.get("assigns")));
            // The classifier ternaries this row's own cells carry, for the null-check that belongs
            // inside its guard (#7649). Empty for an unguarded row - those are gated up front.
            row.put("ruleCaseGuards", str(row, "guard").isEmpty() ? List.of() : ruleCaseExpressions(row));
            rows.add(row);
        }
        return rows;
    }

    /**
     * The classifier ternaries a posting handler null-guards before it posts (dirigible #6534): the
     * rendered expression of every cell whose reading is a conditional rule column, in row and cell
     * order - the same list the glue used to carry beside the rows.
     *
     * @param rows the rows from {@link #rows(Object)}
     * @return the guards
     */
    static List<String> conditionalRuleGuards(List<Map<String, Object>> rows) {
        List<String> guards = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            // A GUARDED row's classifier ternaries are required only where that row books (#7649), so
            // they are carried on the row and null-checked inside its own guard; only an unguarded
            // row's reach the up-front gate, which every document of this type passes through.
            if (!str(row, "guard").isEmpty()) {
                continue;
            }
            guards.addAll(ruleCaseExpressions(row));
        }
        return guards;
    }

    /** The classifier ternaries one row's cells carry, already rendered. */
    static List<String> ruleCaseExpressions(Map<String, Object> row) {
        List<String> expressions = new ArrayList<>();
        for (Map<String, Object> assignment : asMaps(row.get("assigns"))) {
            if (assignment.get("reading") instanceof Map<?, ?> reading && "ruleCase".equals(reading.get("kind"))) {
                expressions.add(str(assignment, "expr"));
            }
        }
        return expressions;
    }

    /**
     * Sanitizes a descriptor's value into a Java identifier.
     *
     * @param source the descriptor
     * @param key the key
     * @return the sanitized identifier
     */
    private static String sanitize(Map<String, Object> source, String key) {
        return NamingHelper.sanitizeJavaIdentifier(str(source, key));
    }

    /**
     * The four handlers one declared aggregate expands into.
     */
    private enum AggregateVariant {

        /** Maintains the total when a source row is created. */
        ON_CREATE("", "OnCreate"),

        /** Maintains the total when a source row changes. */
        ON_UPDATE("-updated", "OnUpdate"),

        /** Maintains the total when a source row is deleted. */
        ON_DELETE("-deleted", "OnDelete"),

        /** Drops the total a source row left behind when its grouping key moved. */
        ON_REKEY("-rekeyed", "OnRekey");

        /** The event topic suffix. */
        private final String topicSuffix;

        /** The suffix of the generated handler's class name. */
        private final String classSuffix;

        /**
         * Instantiates a new aggregate variant.
         *
         * @param topicSuffix the event topic suffix
         * @param classSuffix the class name suffix
         */
        AggregateVariant(String topicSuffix, String classSuffix) {
            this.topicSuffix = topicSuffix;
            this.classSuffix = classSuffix;
        }

        /**
         * Gets the event topic suffix.
         *
         * @return the topic suffix
         */
        String topicSuffix() {
            return topicSuffix;
        }

        /**
         * Gets the class name suffix.
         *
         * @return the class suffix
         */
        String classSuffix() {
            return classSuffix;
        }
    }

    /**
     * Binds one descriptor onto a template context.
     */
    @FunctionalInterface
    private interface Binder {

        /**
         * Binds a descriptor.
         *
         * @param item the descriptor
         * @param context the template context
         * @param parameters the generation parameters
         */
        void bind(Map<String, Object> item, Map<String, Object> context, Map<String, Object> parameters);
    }

}
