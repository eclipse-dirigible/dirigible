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
import java.util.function.Function;

import org.eclipse.dirigible.components.base.helpers.JsonHelper;
import org.eclipse.dirigible.components.ide.template.service.model.JavaLiterals;
import org.eclipse.dirigible.components.intent.LoggedValue;
import org.eclipse.dirigible.components.intent.generator.ProcessFieldLoadSupport.FieldLoad;
import org.eclipse.dirigible.components.intent.generator.ProcessResolverSupport.Resolver;
import org.eclipse.dirigible.components.intent.generator.SetFieldSupport.Setter;
import org.eclipse.dirigible.components.intent.generator.WriterSupport.WriteField;
import org.eclipse.dirigible.components.intent.generator.WriterSupport.Writer;
import org.eclipse.dirigible.components.intent.generator.edm.CrossModelSupport;
import org.eclipse.dirigible.components.intent.generator.edm.EdmIntentGenerator;
import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.EscalateIntent;
import org.eclipse.dirigible.components.intent.model.FieldIntent;
import org.eclipse.dirigible.components.intent.model.FormIntent;
import org.eclipse.dirigible.components.intent.model.GenerateChildIntent;
import org.eclipse.dirigible.components.intent.model.CreateItemsIntent;
import org.eclipse.dirigible.components.intent.model.GeneratesIntent;
import org.eclipse.dirigible.components.intent.model.GeneratesItemsIntent;
import org.eclipse.dirigible.components.intent.model.ReversalIntent;
import org.eclipse.dirigible.components.intent.model.ReversalRefusalIntent;
import org.eclipse.dirigible.components.intent.model.InboundIntent;
import org.eclipse.dirigible.components.intent.model.InboundSourceIntent;
import org.eclipse.dirigible.components.intent.model.IntegrationIntent;
import org.eclipse.dirigible.components.intent.model.OutboundIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.LifecycleStages;
import org.eclipse.dirigible.components.intent.model.NotificationIntent;
import org.eclipse.dirigible.components.intent.model.PostingRuleSelector;
import org.eclipse.dirigible.components.intent.model.PeriodIntent;
import org.eclipse.dirigible.components.intent.model.PeriodLockIntent;
import org.eclipse.dirigible.components.intent.model.ProcessIntent;
import org.eclipse.dirigible.components.intent.model.RelationIntent;
import org.eclipse.dirigible.components.intent.model.ExpansionIntent;
import org.eclipse.dirigible.components.intent.model.RollupIntent;
import org.eclipse.dirigible.components.intent.model.ScheduleConditionIntent;
import org.eclipse.dirigible.components.intent.model.ScheduleIntent;
import org.eclipse.dirigible.components.intent.model.SettlementIntent;
import org.eclipse.dirigible.components.intent.model.StepIntent;
import org.eclipse.dirigible.components.intent.model.UniqueKeyIntent;
import org.eclipse.dirigible.components.intent.model.UsesIntent;
import org.eclipse.dirigible.components.intent.parser.IntentValidationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Emits the {@code <intent>.glue} file: the process glue-code bindings the language templates need
 * but that belong to neither the EDM nor the BPMN. The EDM describes entities; the BPMN describes
 * control flow; neither knows <i>who starts a process</i> or <i>how its context is populated</i>.
 * Those bindings live here, externalised the same way {@code .report} and {@code .form} were lifted
 * out of the EDM - a standalone artifact today (intent-generated only), with room for a form-based
 * editor later.
 * <p>
 * Two collections, both consumed by the {@code template-application-events-java} ("Application -
 * Glue Code - Java") template:
 * <ul>
 * <li>{@code triggers} - one per process started by {@code trigger: { onCreate: <Entity> }};
 * generates the {@code @Listener} that starts the process on the entity's create event.</li>
 * <li>{@code resolvers} - one per {@code relation.field} referenced in a decision; generates the
 * {@code JavaDelegate} that loads the related entity at the decision and sets the variable the
 * rewritten condition tests (see {@link ProcessResolverSupport}).</li>
 * <li>{@code assignees} - one per user task whose {@code assignee} is a relation walk off the
 * trigger record; generates the {@code JavaDelegate} that walks it to the person the task belongs
 * to and publishes their login (see {@link ProcessAssigneeSupport}).</li>
 * </ul>
 * The matching BPMN nodes (the resolver service task, the rewritten condition) are emitted by the
 * BPMN generator; the {@code ProcessId} back-reference column stays in the EDM (it is a real
 * persisted field). Idempotent: identical input produces byte-identical output.
 */
@Component
@Order(350)
public class GlueIntentGenerator implements IntentTargetGenerator {

    private static final Logger LOGGER = LoggerFactory.getLogger(GlueIntentGenerator.class);

    /** The glue collection of the delegate schedules (#9253), rendered by their own job template. */
    static final String SCHEDULE_DELEGATES = "scheduleDelegates";

    /**
     * The glue collection of the continuation jobs of the schedules that declare a {@code batch:}
     * (#9327).
     */
    static final String SCHEDULE_CONTINUATIONS = "scheduleContinuations";

    /** The key of a schedule entry naming the hand-written class its job hands the work to (#9253). */
    static final String SCHEDULE_DELEGATE_CLASS = "delegateClass";

    /** The key of a schedule entry naming the configuration key its cron is read from (#9253). */
    static final String SCHEDULE_CRON_CONFIG_KEY = "cronConfigKey";

    /** A {@code {path}} placeholder of a notify subject / body - a field or a relation path. */
    private static final java.util.regex.Pattern NOTIFY_PLACEHOLDER =
            java.util.regex.Pattern.compile("\\{([A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*)*)\\}");

    /** The reserved link tokens a notify path may be instead of a property of the record. */
    private static final java.util.Set<String> RESERVED_NOTIFY_TOKENS =
            java.util.Set.of(NotificationSupport.APP_URL_TOKEN, NotificationSupport.RECORD_URL_TOKEN, NotificationSupport.INBOX_URL_TOKEN);

    @Override
    public String name() {
        return "glue";
    }

    @Override
    public void generate(IntentGenerationContext context) {
        IntentModel model = context.getModel();
        Map<String, EntityIntent> byName = IntentEntities.byName(model);
        Map<String, String> compositionParents = IntentEntities.compositionParents(model);

        IntentSettings settings = context.getSettings();
        List<Map<String, Object>> triggers = buildTriggers(model, byName, compositionParents, settings, context);
        List<Map<String, Object>> resolvers = buildResolvers(model, settings, context);
        List<Map<String, Object>> fieldLoaders = buildFieldLoaders(model, settings);
        List<Map<String, Object>> assignees = buildAssignees(model, settings, context);
        List<Map<String, Object>> taskRows = buildTaskRows(model, settings, context);
        List<Map<String, Object>> rowFlows = buildRowFlows(model, byName, compositionParents, settings, context);
        List<Map<String, Object>> timerLoaders = buildTimerLoaders(model, settings);
        List<Map<String, Object>> waits = buildWaits(model, settings);
        List<Map<String, Object>> taskEnds = buildTaskEnds(model, settings);
        List<Map<String, Object>> aborts = buildAborts(model, settings);
        List<Map<String, Object>> deleteAborts = buildDeleteAborts(model, settings);
        List<Map<String, Object>> writers = buildWriters(model, settings);
        List<Map<String, Object>> setters = buildSetters(model, settings);
        List<Map<String, Object>> claimListeners = buildClaimListeners(model, settings);
        List<Map<String, Object>> stampListeners = buildStampListeners(model, byName, compositionParents, settings, context);
        List<Map<String, Object>> members = MembersSupport.build(model, settings);
        List<Map<String, Object>> notifications = buildNotifications(model, byName, compositionParents, settings, context);
        List<Map<String, Object>> scheduled = buildSchedules(model, byName, compositionParents, settings, context);
        // A delegate schedule (#9253) renders its own job template - it may query no entity at all, which
        // the notify/generate job always does - so it travels in a collection of its own.
        List<Map<String, Object>> schedules = new ArrayList<>();
        List<Map<String, Object>> scheduleDelegates = new ArrayList<>();
        // A bounded schedule (#9327) also gets the job that resumes its tick after the first batch.
        List<Map<String, Object>> scheduleContinuations = new ArrayList<>();
        for (Map<String, Object> entry : scheduled) {
            (entry.containsKey(SCHEDULE_DELEGATE_CLASS) ? scheduleDelegates : schedules).add(entry);
            if (entry.get("batch") instanceof Integer) {
                Map<String, Object> continuation = new LinkedHashMap<>();
                continuation.put("name", entry.get("name"));
                continuation.put("className", entry.get("className"));
                scheduleContinuations.add(continuation);
            }
        }
        List<Map<String, Object>> integrations = buildIntegrations(model, byName, compositionParents, settings, context);
        List<Map<String, Object>> inbound = buildInbound(model, byName, compositionParents, settings, context);
        List<Map<String, Object>> inboundMessages = buildInboundMessages(model, byName, compositionParents, settings, context);
        List<Map<String, Object>> inboundFiles = buildInboundFiles(model, byName, compositionParents, settings, context);
        List<Map<String, Object>> imports = ImportSupport.buildImports(model, byName, compositionParents, settings, context);
        List<Map<String, Object>> captures = CaptureSupport.build(model, byName, compositionParents, settings, context);
        List<Map<String, Object>> outbound = buildOutbound(model, byName, compositionParents, settings, context);
        List<Map<String, Object>> exports = ExportSupport.build(model, byName, compositionParents, settings, context);
        List<Map<String, Object>> stepEvents = buildStepEvents(model, compositionParents, settings);
        List<Map<String, Object>> rollups = buildRollups(model, byName, compositionParents, settings, context);
        ExpansionHandlers expansionHandlers = buildExpansions(model, byName, compositionParents, settings);
        List<Map<String, Object>> expansions = expansionHandlers.reconciliations();
        List<Map<String, Object>> expansionCleanups = expansionHandlers.cleanups();
        List<Map<String, Object>> settlements = buildSettlements(model, byName, compositionParents, settings, context);
        List<Map<String, Object>> settlementListeners = buildSettlementListeners(settlements);
        List<Map<String, Object>> settlementCleanups = buildSettlementCleanups(settlements);
        List<Map<String, Object>> generates = buildGenerates(model, byName, compositionParents, settings, context);
        List<Map<String, Object>> createItems = buildCreateItems(model, byName, compositionParents, settings, context);
        List<Map<String, Object>> transitions = buildTransitions(model, byName, compositionParents, settings, context);
        List<Map<String, Object>> sends = buildSends(model, byName, compositionParents, settings, context);
        List<Map<String, Object>> postings = buildPostings(model, byName, compositionParents, settings, context);
        List<Map<String, Object>> postingReopens = buildPostingReopens(postings);
        List<Map<String, Object>> posts = buildPosts(model, byName, compositionParents, context);
        List<Map<String, Object>> postReopens = buildPostReopens(posts);
        List<Map<String, Object>> periodReopenNotices = buildPeriodReopenNotices(model, compositionParents);
        List<Map<String, Object>> aggregates = buildAggregates(model, byName, compositionParents);
        List<Map<String, Object>> resolves = buildResolves(model, byName, compositionParents, settings, context, true);
        List<Map<String, Object>> printFeeders = PrintFeederSupport.buildPrintFeeders(model, byName, compositionParents, settings, context);
        List<Map<String, Object>> snapshots =
                SnapshotSupport.buildSnapshots(model, byName, compositionParents, crossModelLookup(model, context));
        List<Map<String, Object>> numbering = NumberingSupport.buildNumbering(model, compositionParents);

        if (triggers.isEmpty() && resolvers.isEmpty() && fieldLoaders.isEmpty() && assignees.isEmpty() && taskRows.isEmpty()
                && rowFlows.isEmpty() && timerLoaders.isEmpty() && waits.isEmpty() && aborts.isEmpty() && deleteAborts.isEmpty()
                && writers.isEmpty() && setters.isEmpty() && notifications.isEmpty() && scheduled.isEmpty() && integrations.isEmpty()
                && inbound.isEmpty() && inboundMessages.isEmpty() && inboundFiles.isEmpty() && imports.isEmpty() && captures.isEmpty()
                && outbound.isEmpty() && exports.isEmpty() && stepEvents.isEmpty() && rollups.isEmpty() && expansions.isEmpty()
                && settlements.isEmpty() && generates.isEmpty() && transitions.isEmpty() && printFeeders.isEmpty() && postings.isEmpty()
                && snapshots.isEmpty() && numbering.isEmpty() && posts.isEmpty() && aggregates.isEmpty() && sends.isEmpty()
                && resolves.isEmpty() && periodReopenNotices.isEmpty() && members.isEmpty() && createItems.isEmpty()) {
            // No process glue for this intent - any stale .glue is removed by the post-pass scrub.
            return;
        }

        Map<String, Object> glue = new LinkedHashMap<>();
        glue.put("triggers", triggers);
        glue.put("resolvers", resolvers);
        glue.put("fieldLoaders", fieldLoaders);
        glue.put("assignees", assignees);
        // A user task's forEach (#9891). Emitted only when used, so every other intent's descriptor stays
        // byte-identical.
        if (!taskRows.isEmpty()) {
            glue.put("taskRows", taskRows);
        }
        if (!rowFlows.isEmpty()) {
            glue.put("rowFlows", rowFlows);
        }
        glue.put("timerLoaders", timerLoaders);
        glue.put("waits", waits);
        // A user task's endOn (#9247). Emitted only when used, so every other intent's descriptor stays
        // byte-identical.
        if (!taskEnds.isEmpty()) {
            glue.put("taskEnds", taskEnds);
        }
        glue.put("aborts", aborts);
        glue.put("deleteAborts", deleteAborts);
        glue.put("writers", writers);
        glue.put("setters", setters);
        // A user task's onClaim / onUnclaim (#8461). Emitted only when used, so every other intent's
        // descriptor stays byte-identical.
        if (!claimListeners.isEmpty()) {
            glue.put("claimListeners", claimListeners);
        }
        // A user task's stamp (#9248). Emitted only when used, like the claim listeners.
        if (!stampListeners.isEmpty()) {
            glue.put("stampListeners", stampListeners);
        }
        if (!members.isEmpty()) {
            glue.put(MembersSupport.COLLECTION, members);
        }
        glue.put("notifications", notifications);
        glue.put("schedules", schedules);
        // Emitted only when used, so every other intent's descriptor stays byte-identical.
        if (!scheduleDelegates.isEmpty()) {
            glue.put(SCHEDULE_DELEGATES, scheduleDelegates);
        }
        if (!scheduleContinuations.isEmpty()) {
            glue.put(SCHEDULE_CONTINUATIONS, scheduleContinuations);
        }
        glue.put("integrations", integrations);
        glue.put("inbound", inbound);
        glue.put("inboundMessages", inboundMessages);
        glue.put("inboundFiles", inboundFiles);
        glue.put("imports", imports);
        glue.put("captures", captures);
        glue.put("outbound", outbound);
        glue.put("exports", exports);
        // One emitter per observed process-step moment, deduplicated across every notification and
        // integration bound to it: the delegate the BPMN generator inserts at that boundary publishes
        // the trigger entity on the step topic those consumers already bind to.
        glue.put("stepEvents", stepEvents);
        glue.put("rollups", rollups);
        glue.put("expansions", expansions);
        glue.put("expansionCleanups", expansionCleanups);
        glue.put("settlements", settlements);
        glue.put("settlementListeners", settlementListeners);
        glue.put("settlementCleanups", settlementCleanups);
        glue.put("generates", generates);
        // The event-driven subset (issue #6711) - the SAME descriptors, filtered, so the listener and
        // the create-from it calls can never be built from divergent data. A create-from with no event
        // must contribute no listener, which is why this is a collection of its own rather than a flag
        // the listener template branches on (one file per entry is the collection contract).
        glue.put("generateEvents", generates.stream()
                                            .filter(entry -> Boolean.TRUE.equals(entry.get("hasEvent")))
                                            .toList());
        // The declared-reopen subset (issue #6868), filtered from the same descriptors for the same
        // reason: the listener that returns the source when its target is retired must agree with the
        // create-from's own guard about what "retired" means, and a create-from that declares no reopen
        // must contribute no listener at all.
        glue.put("generateReopens", generates.stream()
                                             .filter(entry -> Boolean.TRUE.equals(entry.get("hasReopen")))
                                             .toList());
        // The consumed-row subset (issue #8977): the delete rule that frees, or holds, the row a generated
        // line carries. Emitted only when used, so every other intent's descriptor stays byte-identical.
        List<Map<String, Object>> generateLineReleases = generates.stream()
                                                                  .filter(entry -> entry.containsKey("itemLineRelease"))
                                                                  .toList();
        if (!generateLineReleases.isEmpty()) {
            glue.put("generateLineReleases", generateLineReleases);
        }
        // The create-time line copies (issue #9194): one create-from descriptor per entity `createItems:`
        // block. Emitted only when used, so every other intent's descriptor stays byte-identical.
        if (!createItems.isEmpty()) {
            glue.put("createItems", createItems);
        }
        glue.put("transitions", transitions);
        // The personal subset (issue #8406), filtered from the same descriptors so the owner's run and
        // the power one cannot disagree about the guards and the write: a transition opted into the
        // personal surface gets a second controller, and one file per entry is the collection contract.
        glue.put("personalTransitions", transitions.stream()
                                                   .filter(entry -> Boolean.TRUE.equals(entry.get("personal")))
                                                   .toList());
        glue.put("sends", sends);
        glue.put("postings", postings);
        glue.put("postingReopens", postingReopens);
        glue.put("posts", posts);
        // The posts: sweeps (#8772) and the register relays (#8755) are emitted only when used, so
        // every other intent's descriptor stays byte-identical.
        if (!postReopens.isEmpty()) {
            glue.put("postReopens", postReopens);
        }
        if (!periodReopenNotices.isEmpty()) {
            glue.put("periodReopenNotices", periodReopenNotices);
        }
        glue.put("aggregates", aggregates);
        glue.put("resolves", resolves);
        glue.put("printFeeders", printFeeders);
        glue.put("snapshots", snapshots);
        glue.put("numbering", numbering);
        context.writeModelFile(IntentNaming.baseName(context) + ".glue", JsonHelper.toJson(glue));
        LOGGER.debug(
                "Wrote glue with [{}] trigger(s), [{}] resolver(s), [{}] writer(s), [{}] setter(s),"
                        + " [{}] notification(s), [{}] schedule(s), [{}] integration(s), [{}] inbound webhook(s) and [{}] rollup(s)",
                triggers.size(), resolvers.size(), writers.size(), setters.size(), notifications.size(), schedules.size(),
                integrations.size(), inbound.size(), rollups.size());
    }

    private static List<Map<String, Object>> buildTriggers(IntentModel model, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, IntentSettings settings, IntentGenerationContext context) {
        List<Map<String, Object>> triggers = new ArrayList<>();
        for (ProcessIntent process : model.getProcesses()) {
            if (process.getName() == null || process.getName()
                                                    .isBlank()) {
                continue;
            }
            String entity = TriggerSupport.triggerEntity(process);
            if (entity == null || entity.isBlank() || !byName.containsKey(entity)) {
                continue;
            }
            if (!settings.shouldGenerate("triggers", process.getName())) {
                LOGGER.info("Settings opt-out: keeping existing listener for trigger [{}] (not generated)",
                        LoggedValue.of(process.getName()));
                continue;
            }
            Map<String, Object> trigger = new LinkedHashMap<>();
            trigger.put("process", process.getName());
            trigger.put("entity", entity);
            trigger.put("perspective", IntentEntities.resolvePerspective(entity, compositionParents, model));
            trigger.put("keyProperty", IntentEntities.keyFieldName(byName.get(entity)));
            // The key's intent type: the restart path receives the record id as text and converts it
            // to what the repository expects (#7599).
            trigger.put("keyType", keyType(byName.get(entity)));
            // The BPM business key: the flagged trigger field's property, or the primary key when none
            // is flagged (preserving the historical default). keyProperty stays the PK - the listener
            // still loads the entity by id via findById; only the business key may differ.
            String businessKey = TriggerSupport.triggerBusinessKey(process);
            boolean hasBusinessKey = businessKey != null && !businessKey.isBlank();
            trigger.put("businessKeyProperty",
                    hasBusinessKey ? IntentNaming.pascalCase(businessKey) : IntentEntities.keyFieldName(byName.get(entity)));
            // When a businessKeyStrategy is set, the listener mints the value into the flagged field if
            // it is blank (today: a yyyyMMddHHmmss timestamp) and persists it via the existing update.
            boolean generateBusinessKey = hasBusinessKey && "timestamp".equals(TriggerSupport.triggerBusinessKeyStrategy(process));
            trigger.put("generateBusinessKey", String.valueOf(generateBusinessKey));
            trigger.put("topicSuffix", EventBinding.topicSuffix(TriggerSupport.triggerKind(process)));
            trigger.put("guardTerms", NotificationSupport.guardTerms(TriggerSupport.triggerWhen(process)));
            // Per to-one relation: enough to build the target controller URL so the task form can resolve
            // each FK to a display name (the form falls back to the raw id when a URL is missing).
            trigger.put("relationLinks", buildRelationLinks(byName.get(entity), model, byName, compositionParents, context));
            // Per lines table a task form of this process shows (forms[].items, #7907): the controller the
            // form lists the record's lines from. Absent when no form shows one.
            List<Map<String, Object>> itemLinks = buildItemLinks(process, entity, model, compositionParents);
            if (!itemLinks.isEmpty()) {
                trigger.put("itemLinks", itemLinks);
            }
            // What a task of this process is ABOUT, wherever it is listed away from its own
            // application: the property names the reader resolves live against the record (#7077).
            trigger.put("subjectFields", TaskSubjectSupport.subjectFields(byName.get(entity)));
            putPersonalOwner(trigger, byName.get(entity), model, byName, compositionParents, context);
            putRestartRefusalNames(trigger, process, entity, model, context);
            triggers.add(trigger);
        }
        return triggers;
    }

    /**
     * One link per to-one relation of the trigger entity: the FK property plus the logical names needed
     * to build the target's REST controller URL (project / model / perspective / entity) and its label
     * field. The events template assembles the URL (it knows the path layout); the task form fetches
     * the related record and shows its label, falling back to the raw FK id. Cross-model relations
     * carry the target project + model alias; same-model ones leave those blank so the template uses
     * the owner's.
     */
    /**
     * The template-ready child blocks of a scheduled generation, up to two levels. A child target
     * resolves in the SAME model as the generation target (the {@code uses} alias, or locally); the
     * {@code forEach} collection entity is LOCAL by default, or cross-model when the child's
     * {@code forEach} carries a {@code model:} alias (resolved through {@link CrossModelSupport}). The
     * row variable is {@code r<depth>}; field assignments are pre-rendered against it, defaults against
     * literals.
     */
    private static List<Map<String, Object>> buildGenerateChildren(List<GenerateChildIntent> children, UsesIntent uses, IntentModel model,
            Map<String, EntityIntent> byName, Map<String, String> compositionParents, IntentGenerationContext context, int depth) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (GenerateChildIntent child : children) {
            Map<String, Object> entry = new LinkedHashMap<>();
            boolean crossModel = uses != null;
            CrossModelSupport.TargetInfo target = crossModel ? CrossModelSupport.resolve(context, uses, child.getTo()) : null;
            entry.put("toEntity", child.getTo());
            entry.put("toCrossModel", crossModel);
            entry.put("toModel", crossModel ? uses.getModel() : "");
            entry.put("toPerspective", target != null ? target.perspectiveName()
                    : IntentEntities.resolvePerspective(child.getTo(), compositionParents, model));
            entry.put("toPk", target != null ? target.keyField() : IntentEntities.keyFieldName(byName.get(child.getTo())));
            entry.put("parentFkProperty", IntentNaming.pascalCase(child.getParent()));
            Object days = child.getForEach()
                               .get("days");
            String rowVar = "r" + depth;
            if (days != null) {
                entry.put("kind", "days");
                entry.put("dayField", IntentNaming.pascalCase(child.getDayField()));
                entry.put("fieldAssignments",
                        childAssignments(java.util.Map.of(), child.getDefaults(), rowVar,
                                temporalKinds(crossModel ? null : byName.get(child.getTo()), target),
                                relationKeys(crossModel ? null : byName.get(child.getTo()), target, model, byName, context)));
            } else {
                entry.put("kind", "entity");
                String collection = String.valueOf(child.getForEach()
                                                        .get("entity"));
                Object forEachModelObj = child.getForEach()
                                              .get("model");
                boolean forEachCrossModel = forEachModelObj != null && !String.valueOf(forEachModelObj)
                                                                              .isBlank();
                entry.put("forEachEntity", collection);
                entry.put("forEachCrossModel", forEachCrossModel);
                entry.put("forEachModel", forEachCrossModel ? String.valueOf(forEachModelObj) : "");
                UsesIntent collectionUses = forEachCrossModel ? findUses(model, String.valueOf(forEachModelObj)) : null;
                if (forEachCrossModel) {
                    // The collection lives in another model; its perspective comes from the owner's
                    // .model (already validated resolvable in firstUnresolvableScheduleRef, so this
                    // resolve does not fail for a schedule that reached here).
                    CrossModelSupport.TargetInfo collectionTarget =
                            collectionUses == null ? null : CrossModelSupport.resolve(context, collectionUses, collection);
                    entry.put("forEachPerspective", collectionTarget != null ? collectionTarget.perspectiveName() : collection);
                    if ("skip".equals(child.getOnRefused())) {
                        // Names the row a refused child came from in the job's log line.
                        entry.put("forEachPk", collectionTarget != null ? collectionTarget.keyField() : "Id");
                    }
                } else {
                    entry.put("forEachPerspective", IntentEntities.resolvePerspective(collection, compositionParents, model));
                    if ("skip".equals(child.getOnRefused())) {
                        entry.put("forEachPk", IntentEntities.keyFieldName(byName.get(collection)));
                    }
                }
                if (child.getWhere() != null && !child.getWhere()
                                                      .isEmpty()) {
                    putChildWhere(entry, child, collection, collectionUses, model, byName, compositionParents, context);
                }
                @SuppressWarnings("unchecked")
                Map<String, Object> match = (Map<String, Object>) child.getForEach()
                                                                       .get("match");
                Map.Entry<String, Object> condition = match.entrySet()
                                                           .iterator()
                                                           .next();
                entry.put("matchProperty", IntentNaming.pascalCase(condition.getKey()));
                entry.put("matchSourceExpression", "entity." + IntentNaming.pascalCase(String.valueOf(condition.getValue())));
                entry.put("fieldAssignments",
                        childAssignments(toStringMap(child.getMap()), child.getDefaults(), rowVar,
                                temporalKinds(crossModel ? null : byName.get(child.getTo()), target),
                                relationKeys(crossModel ? null : byName.get(child.getTo()), target, model, byName, context)));
            }
            entry.put("rowVar", rowVar);
            if ("skip".equals(child.getOnRefused())) {
                // Only where authored, so a job without it - and its .glue - stays byte-identical.
                entry.put("onRefusedSkip", true);
            }
            if (child.getChildren() != null && !child.getChildren()
                                                     .isEmpty()) {
                entry.put("children",
                        buildGenerateChildren(child.getChildren(), uses, model, byName, compositionParents, context, depth + 1));
            }
            result.add(entry);
        }
        return result;
    }

    /**
     * The row rule of an {@code entity} child (#8491), as the clauses the glue carries:
     * {@code criteria} over the collection row's own fields - appended to the query that already
     * selects the rows by their match key - and one {@code hops} entry per relation the rule reads
     * through, with the relation's foreign key, its target's coordinates and the clauses on the target.
     * The job narrows the rows to those whose foreign key is among the target rows the clauses select,
     * so the {@code schedules[].where} reading and rendering serve both halves and nothing is compared
     * in generated code.
     *
     * <p>
     * A local collection's relations are read off the intent by the notify {@code Resolver}, which also
     * resolves a target another model owns. A cross-model collection ({@code collectionUses}) is read
     * off its owner's {@code .model}: its fields, the entity each to-one points at, and - through
     * {@link CrossModelSupport#ownerOf} - the model that really owns that entity when the owner carries
     * it as a projection of a third model (the projects model's assignment pointing at the employees
     * model's employee). A field or relation that does not resolve fails the generation, naming it.
     */
    private static void putChildWhere(Map<String, Object> entry, GenerateChildIntent child, String collectionName,
            UsesIntent collectionUses, IntentModel model, Map<String, EntityIntent> byName, Map<String, String> compositionParents,
            IntentGenerationContext context) {
        List<ScheduleConditionIntent> own = new ArrayList<>();
        Map<String, List<ScheduleConditionIntent>> byRelation = new LinkedHashMap<>();
        for (ScheduleConditionIntent condition : child.getWhere()) {
            int dot = condition.getField()
                               .indexOf('.');
            if (dot < 0) {
                own.add(condition);
                continue;
            }
            ScheduleConditionIntent onTarget = new ScheduleConditionIntent();
            onTarget.setField(condition.getField()
                                       .substring(dot + 1));
            onTarget.setOp(condition.getOp());
            onTarget.setValue(condition.getValue());
            byRelation.computeIfAbsent(condition.getField()
                                                .substring(0, dot),
                    ignored -> new ArrayList<>())
                      .add(onTarget);
        }
        CrossModelSupport.TargetInfo collectionTarget =
                collectionUses == null ? null : CrossModelSupport.resolve(context, collectionUses, collectionName);
        EntityIntent collection = collectionTarget == null ? byName.get(collectionName) : null;
        if (collectionTarget == null && collection == null) {
            // The parser refuses a forEach entity this model does not declare and a forEach model alias
            // it does not use, so a parsed intent never gets here; a model assembled another way is
            // refused naming the child rather than read as an empty rule.
            throw new IntentValidationException(List.of("schedule generate child [" + child.getTo() + "] forEach entity [" + collectionName
                    + "] is neither an entity of this model nor of a uses: model, so its where: cannot be read"));
        }
        if (collectionTarget != null) {
            requireOwnerProperties(child, collectionName, collectionTarget, own);
        }
        entry.put("criteria", ScheduleSupport.conditions(own));
        if (byRelation.isEmpty()) {
            return;
        }
        List<Map<String, Object>> hops = new ArrayList<>();
        entry.put("hops", hops);
        if (collectionTarget != null) {
            for (Map.Entry<String, List<ScheduleConditionIntent>> relation : byRelation.entrySet()) {
                String fk = IntentNaming.pascalCase(relation.getKey());
                String targetEntity = collectionTarget.propertyRelations() == null ? null
                        : collectionTarget.propertyRelations()
                                          .get(fk);
                if (targetEntity == null) {
                    throw new IntentValidationException(List.of("schedule generate child [" + child.getTo() + "] where-condition ["
                            + relation.getKey() + ".*] names no to-one relation of [" + collectionName + "] in model ["
                            + collectionUses.getModel() + "]"));
                }
                UsesIntent owner = CrossModelSupport.ownerOf(context, collectionUses, targetEntity);
                CrossModelSupport.TargetInfo target = CrossModelSupport.resolve(context, owner, targetEntity);
                requireOwnerProperties(child, targetEntity, target, relation.getValue());
                Map<String, Object> hop = NotificationSupport.loadFields(List.of(new NotificationSupport.RelationLoad(relation.getKey(),
                        targetEntity, target.perspectiveName(), fk, true, owner.getModel(), owner.resolveProject())))
                                                             .get(0);
                hop.put("targetPk", target.keyField());
                hop.put("criteria", ScheduleSupport.conditions(relation.getValue()));
                hops.add(hop);
            }
            return;
        }
        NotificationSupport.Resolver resolver =
                NotificationSupport.resolver(collection, byName, compositionParents, crossModelLookup(model, context));
        for (ScheduleConditionIntent condition : child.getWhere()) {
            if (condition.getField()
                         .indexOf('.') >= 0
                    && resolver.access(condition.getField(), false) == null) {
                throw new IntentValidationException(List.of("schedule generate child [" + child.getTo() + "] where-condition ["
                        + condition.getField() + "] is not a resolvable one-hop relation.field of the forEach entity"));
            }
        }
        for (NotificationSupport.RelationLoad load : resolver.loads()) {
            Map<String, Object> hop = NotificationSupport.loadFields(List.of(load))
                                                         .get(0);
            hop.put("targetPk", load.crossModel()
                    ? CrossModelSupport.resolve(context, findUses(model, load.targetModel()), load.targetEntity())
                                       .keyField()
                    : IntentEntities.keyFieldName(byName.get(load.targetEntity())));
            hop.put("criteria", ScheduleSupport.conditions(byRelation.get(load.local())));
            hops.add(hop);
        }
    }

    /**
     * A children row rule read against an entity another model owns: every field must be one of the
     * owner's properties, or the query would name a column the generated repository does not have and
     * fail on every tick. The owner model was not resolved (no property list) - trusted as authored.
     */
    private static void requireOwnerProperties(GenerateChildIntent child, String entity, CrossModelSupport.TargetInfo owner,
            List<ScheduleConditionIntent> conditions) {
        for (ScheduleConditionIntent condition : conditions) {
            if (owner.propertyNames() != null && isMissing(owner.propertyNames(), condition.getField())) {
                throw new IntentValidationException(List.of("schedule generate child [" + child.getTo() + "] where-condition reads ["
                        + condition.getField() + "], which is not a property of [" + entity + "] in its owner model"));
            }
        }
    }

    private static Map<String, String> toStringMap(Map<String, String> map) {
        return map == null ? java.util.Map.of() : map;
    }

    private static List<Map<String, Object>> buildRelationLinks(EntityIntent owner, IntentModel model, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, IntentGenerationContext context) {
        List<Map<String, Object>> links = new ArrayList<>();
        if (owner == null) {
            return links;
        }
        for (RelationIntent relation : owner.getRelations()) {
            boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
            if (!toOne || relation.getName() == null || relation.getTo() == null) {
                continue;
            }
            Map<String, Object> link = new LinkedHashMap<>();
            link.put("fkProperty", IntentNaming.pascalCase(relation.getName()));
            link.put("targetEntity", relation.getTo());
            boolean crossModel = relation.getModel() != null && !relation.getModel()
                                                                         .isBlank();
            link.put("crossModel", crossModel);
            if (crossModel) {
                UsesIntent uses = findUses(model, relation.getModel());
                CrossModelSupport.TargetInfo target = uses == null ? null : CrossModelSupport.resolve(context, uses, relation.getTo());
                link.put("targetProject", uses == null ? relation.getModel() : uses.resolveProject());
                link.put("targetModel", relation.getModel());
                link.put("targetPerspective", target != null ? target.perspectiveName() : relation.getTo());
                link.put("labelField", target != null ? target.labelField() : "Name");
            } else {
                EntityIntent target = byName.get(relation.getTo());
                link.put("targetProject", "");
                link.put("targetModel", "");
                // A setting entity's controller lives under the shared "Settings" perspective, not its
                // own name - the settings-aware resolvePerspective handles it, or the FK URL 404s.
                link.put("targetPerspective", IntentEntities.resolvePerspective(relation.getTo(), compositionParents, model));
                link.put("labelField", nameField(target));
            }
            links.add(link);
        }
        return links;
    }

    /**
     * One link per composition child a {@code userTask} form of the process lists as its {@code items:}
     * (issue #7907): the child and its perspective, from which the events template assembles the
     * child's controller URL - the task form lists the record's lines through it, filtered on the
     * line's master key. Only a form bound to the trigger entity counts (the parser refuses any other).
     */
    private static List<Map<String, Object>> buildItemLinks(ProcessIntent process, String entity, IntentModel model,
            Map<String, String> compositionParents) {
        Set<String> taskForms = new LinkedHashSet<>();
        for (StepIntent step : process.getSteps()) {
            if ("userTask".equals(step.getKind()) && step.getArgs() != null && step.getArgs()
                                                                                   .get("form") != null) {
                taskForms.add(String.valueOf(step.getArgs()
                                                 .get("form")));
            }
        }
        Set<String> children = new LinkedHashSet<>();
        for (FormIntent form : model.getForms()) {
            if (taskForms.contains(form.getName()) && entity.equals(form.getForEntity()) && form.getItems() != null && form.getItems()
                                                                                                                           .getEntity() != null) {
                children.add(form.getItems()
                                 .getEntity());
            }
        }
        List<Map<String, Object>> links = new ArrayList<>();
        for (String child : children) {
            Map<String, Object> link = new LinkedHashMap<>();
            link.put("entity", child);
            link.put("perspective", IntentEntities.resolvePerspective(child, compositionParents, model));
            links.add(link);
        }
        return links;
    }

    /**
     * When the trigger entity has a {@code personal: true} owner relation, the listener also seeds the
     * {@code __personalUser} process variable - the identity value (login username) of the record's
     * owner - so user tasks with {@code assignee: personal} land in exactly that person's Inbox. Emits
     * the FK property plus the identity target coordinates (same shapes as relationLinks; the template
     * engine assembles the import).
     */
    /** The intent type of the entity's primary key, {@code integer} when none is declared. */
    private static String keyType(EntityIntent entity) {
        FieldIntent key = entity == null ? null : IntentEntities.primaryKeyOf(entity);
        return key == null || key.getType() == null ? "integer" : key.getType();
    }

    /**
     * The owner's {@code personal: true} relation as an entry carries it: the FK property plus the
     * identity target's coordinates - what a trigger resolves its personal assignee through, and what a
     * personal transition (#8406) resolves the caller's identity record through.
     */
    private static void putPersonalOwner(Map<String, Object> entry, EntityIntent owner, IntentModel model, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, IntentGenerationContext context) {
        if (owner == null || owner.getRelations() == null) {
            return;
        }
        for (RelationIntent relation : owner.getRelations()) {
            if (!relation.isPersonal()) {
                continue;
            }
            entry.put("personalFkProperty", IntentNaming.pascalCase(relation.getName()));
            putIdentityTarget(entry, "personal", relation, model, byName, compositionParents, context);
            return;
        }
    }

    /**
     * What a proposal's review needs to show a prompted relation by its target's label (#9728): where
     * the target is read, its key and display property, and the roles that may read it - the person who
     * confirms is shown no name they could not read. Left out for a target of another model that is
     * unknown here and for one with no label but its key; the review then shows the key.
     */
    private static void putReviewLabel(Map<String, Object> input, RelationIntent relation, IntentModel model,
            Map<String, EntityIntent> byName, Map<String, String> compositionParents, PermissionSupport.Gates gates, String projectName,
            IntentGenerationContext context) {
        Map<String, Object> target = new LinkedHashMap<>();
        target.put("entity", relation.getTo());
        String key;
        String keyType;
        String label;
        if (relation.isCrossModel()) {
            UsesIntent uses = findUses(model, relation.getModel());
            if (uses == null) {
                return;
            }
            CrossModelSupport.TargetInfo info = CrossModelSupport.resolve(context, uses, relation.getTo());
            label = EdmIntentGenerator.crossModelLabelField(info, relation);
            ToolSupport.ReadRules rules = CrossModelSupport.readRules(context, uses, relation.getTo(), label);
            if (rules == null) {
                return;
            }
            key = info.keyField();
            keyType = "BIGINT".equals(info.fkType()) ? "long" : "integer";
            target.put("model", uses.getModel());
            target.put("perspective", info.perspectiveName());
            target.put("roleRead", rules.roleRead());
            target.put("roleWrite", rules.roleWrite());
            target.put("perspectiveRole", rules.perspectiveRole());
        } else {
            EntityIntent entity = byName.get(relation.getTo());
            if (entity == null) {
                return;
            }
            key = IntentEntities.keyFieldName(entity);
            keyType = "BIGINT".equals(IntentEntities.keySqlType(entity)) ? "long" : "integer";
            label = IntentEntities.viewLabelFieldOf(entity, relation);
            String rolePerspective = IntentEntities.compositionPerspective(relation.getTo(), compositionParents);
            target.put("perspective", IntentEntities.resolvePerspective(relation.getTo(), compositionParents, model));
            target.put("roleRead", gates.readGate(projectName, rolePerspective, relation.getTo()));
            target.put("roleWrite", gates.writeGate(projectName, rolePerspective, relation.getTo()));
        }
        if (label == null || label.isEmpty() || label.equals(key)) {
            return;
        }
        target.put("key", key);
        target.put("keyType", keyType);
        target.put("label", label);
        input.put("target", target);
    }

    /**
     * The coordinates of the identity entity a to-one relation points at, under the given key prefix:
     * {@code <prefix>TargetEntity}, {@code <prefix>CrossModel}, {@code <prefix>TargetModel},
     * {@code <prefix>IdentityProperty} and {@code <prefix>TargetPerspective}. A cross-model target is
     * resolved against its owner's {@code .model}.
     *
     * @return the target's primary-key property (PascalCase)
     */
    private static String putIdentityTarget(Map<String, Object> entry, String prefix, RelationIntent relation, IntentModel model,
            Map<String, EntityIntent> byName, Map<String, String> compositionParents, IntentGenerationContext context) {
        entry.put(prefix + "TargetEntity", relation.getTo());
        boolean crossModel = relation.getModel() != null && !relation.getModel()
                                                                     .isBlank();
        entry.put(prefix + "CrossModel", crossModel);
        if (crossModel) {
            UsesIntent uses = findUses(model, relation.getModel());
            CrossModelSupport.TargetInfo target = uses == null ? null : CrossModelSupport.resolve(context, uses, relation.getTo());
            entry.put(prefix + "TargetModel", relation.getModel());
            entry.put(prefix + "IdentityProperty",
                    target != null && target.identityProperty() != null ? target.identityProperty() : "Email");
            entry.put(prefix + "TargetPerspective", target != null ? target.perspectiveName() : relation.getTo());
            return target != null && target.keyField() != null ? target.keyField() : "Id";
        }
        EntityIntent target = byName.get(relation.getTo());
        entry.put(prefix + "TargetModel", "");
        entry.put(prefix + "IdentityProperty",
                target != null && target.getIdentity() != null ? IntentNaming.pascalCase(target.getIdentity()) : "Email");
        entry.put(prefix + "TargetPerspective", IntentEntities.resolvePerspective(relation.getTo(), compositionParents, model));
        return target == null ? "Id" : IntentEntities.keyFieldName(target);
    }

    /** The to-one target's label property: its {@code name} field (PascalCased), else {@code Name}. */
    private static String nameField(EntityIntent target) {
        if (target != null) {
            for (FieldIntent field : target.getFields()) {
                if (field.getName() != null && "name".equalsIgnoreCase(field.getName())) {
                    return IntentNaming.pascalCase(field.getName());
                }
            }
        }
        return "Name";
    }

    /** The {@code uses:} entry for a model alias, or null if the intent declares none. */
    private static UsesIntent findUses(IntentModel model, String alias) {
        for (UsesIntent uses : model.getUses()) {
            if (alias.equals(uses.getModel())) {
                return uses;
            }
        }
        return null;
    }

    private static List<Map<String, Object>> buildNotifications(IntentModel model, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, IntentSettings settings, IntentGenerationContext context) {
        List<Map<String, Object>> notifications = new ArrayList<>();
        NotificationSupport.CrossModelLookup lookup = crossModelLookup(model, context);
        for (NotificationIntent notification : model.getNotifications()) {
            if (notification.getName() == null || notification.getName()
                                                              .isBlank()) {
                continue;
            }
            // Either axis: the entity a lifecycle event names, or the trigger entity of the process a
            // step event names - the record the message is about, and what every path resolves against.
            String entity = StepEventSupport.eventEntity(model, notification.getEvent());
            if (entity == null || !byName.containsKey(entity)) {
                continue;
            }
            if (!settings.shouldGenerate("notifications", notification.getName())) {
                LOGGER.info("Settings opt-out: keeping existing listener for notification [{}] (not generated)",
                        LoggedValue.of(notification.getName()));
                continue;
            }
            NotificationSupport.Plan plan = NotificationSupport.plan(notification, byName.get(entity), null, byName, compositionParents,
                    lookup, mailTextsKey(model, context, NotifySupport.MAIL_NOTIFICATIONS, notification.getName()), model.getSeeds());
            if (plan == null) {
                reportDroppedGlue(context,
                        "Notification [" + notification.getName() + "] recipient [" + notification.getTo() + "]"
                                + copyRecipients(notification) + " is not a resolvable field or relation.field of [" + entity
                                + "] - the notification was NOT generated");
                continue;
            }
            NotifySupport.PrintAttachment attachment = printAttachment(notification, byName.get(entity), model, byName, compositionParents,
                    context, "Notification [" + notification.getName() + "]");
            if (attachment == null && NotifySupport.attachesPrint(notification)) {
                continue; // asked for the document but it cannot be rendered - reported above
            }
            NotifySupport.ReportAttachment reportAttachment = reportAttachment(notification, byName.get(entity), model, byName,
                    compositionParents, context, "Notification [" + notification.getName() + "]");
            if (reportAttachment == null && NotifySupport.attachesReport(notification)) {
                continue; // asked for the report but it cannot be scoped - reported above
            }
            NotifySupport.Language messageLanguage = messageLanguage(notification, byName.get(entity), model, byName, compositionParents,
                    context, "Notification [" + notification.getName() + "]");
            if (messageLanguage == null) {
                continue; // a languageFrom that does not resolve - reported above
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", notification.getName());
            entry.put("className", IntentNaming.pascalCase(notification.getName()));
            entry.put("entity", entity);
            entry.put("perspective", IntentEntities.resolvePerspective(entity, compositionParents, model));
            // The PK property an `attach: print` hands to the generated print feeder. Deliberately
            // NOT named keyProperty: that key marks a TRIGGER entry (its process variable), and the
            // engine IT keys "no trigger was generated" on trigger-only keys being absent.
            entry.put("attachKeyProperty", IntentEntities.keyFieldName(byName.get(entity)));
            entry.put("topicSuffix", StepEventSupport.topicSuffix(notification.getEvent()));
            entry.put("relationLoads", relationLoads(plan, attachment, reportAttachment));
            entry.put("guardTerms", plan.guardTerms());
            entry.put("toExpression", plan.toExpression());
            putCopyExpressions(entry, "ccExpression", "bccExpression", plan);
            entry.put("subjectExpression", plan.subjectExpression());
            entry.put("bodyExpression", plan.bodyExpression());
            putHtmlExpression(entry, "htmlExpression", plan);
            entry.putAll(NotifySupport.attachmentFields(attachment, reportAttachment, messageLanguage));
            entry.putAll(NotifySupport.deepLinkFields(plan, byName.get(entity)));
            entry.putAll(NotifySupport.outcomeFields(notification, byName.get(entity), compositionParents,
                    IntentEntities.settingEntities(byName.values())));
            notifications.add(entry);
        }
        return notifications;
    }

    private static List<Map<String, Object>> buildRollups(IntentModel model, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, IntentSettings settings, IntentGenerationContext context) {
        List<Map<String, Object>> rollups = new ArrayList<>();
        Map<String, List<StatusGroupMember>> statusGroups = new LinkedHashMap<>();
        for (RollupIntent rollup : model.getRollups()) {
            if (rollup.getName() == null || rollup.getName()
                                                  .isBlank()) {
                continue;
            }
            // A CROSS-MODEL CHILD: the counted rows are owned by another model, the total lands on a
            // LOCAL parent this roll-up names outright (a foreign child's relations are not in this
            // document, so `via` alone cannot point at one). The handler binds the OWNER project's topic
            // and reads the rows back through the owner's generated repository - the shape an n:m
            // allocation needs, whose link rows live with one side of the pairing while the other side's
            // total belongs here.
            boolean crossModelChild = rollup.isCrossModelChild();
            EntityIntent child = crossModelChild ? null : byName.get(rollup.getEntity());
            RelationIntent via = child == null ? null : toOneRelation(child, rollup.getVia());
            EntityIntent parent = via == null ? null : byName.get(via.getTo());
            // A CROSS-MODEL parent: the child is local (it owns the event this handler binds to), the
            // parent is owned by another model and reached through `uses`. Its coordinates therefore come
            // from the OWNER's .model, exactly as a cross-model relation target does - the local byName
            // has no entry for it, which is why such a roll-up used to be impossible to express.
            boolean crossModelParent = via != null && via.getModel() != null && !via.getModel()
                                                                                    .isBlank();
            CrossModelSupport.TargetInfo parentTarget = null;
            CrossModelSupport.TargetInfo childTarget = null;
            String childPerspective = null;
            String childProject = "";
            String parentEntity = null;
            String parentPerspective = null;
            if (crossModelChild) {
                UsesIntent uses = findUses(model, rollup.getModel());
                EntityIntent localParent = rollup.getParent() == null ? null : byName.get(rollup.getParent());
                if (uses == null || localParent == null) {
                    continue; // parser already reported the undeclared alias / non-local parent
                }
                try {
                    childTarget = CrossModelSupport.resolve(context, uses, rollup.getEntity());
                } catch (IntentValidationException ex) {
                    reportDroppedGlue(context, "Roll-up [" + rollup.getName() + "] child entity [" + rollup.getEntity() + "] in model ["
                            + rollup.getModel() + "] cannot be resolved: " + ex.getMessage() + " - not generated");
                    continue;
                }
                // The owner model WAS read: every property this roll-up reads off the foreign child must
                // be one of its own. The parser cannot check them (the entity is not local), so a miss is
                // reported here rather than emitted as a handler that fails the client-Java batch.
                String missing = firstUnresolvableChildProperty(rollup, childTarget);
                if (missing != null) {
                    reportDroppedGlue(context, "Roll-up [" + rollup.getName() + "] " + missing + " is not a property of cross-model child ["
                            + rollup.getModel() + ":" + rollup.getEntity() + "] - not generated");
                    continue;
                }
                // And `via` must reference THIS roll-up's parent. A property that exists but points at
                // something else would key the aggregate on foreign ids and look up parents by them -
                // wrong totals with nothing anywhere saying so, which is worse than not generating.
                String references = childTarget.propertyRelations() == null ? null
                        : childTarget.propertyRelations()
                                     .get(IntentNaming.pascalCase(rollup.getVia()));
                if (childTarget.resolved() && childTarget.propertyRelations() != null && !localParent.getName()
                                                                                                     .equals(references)) {
                    reportDroppedGlue(context,
                            "Roll-up [" + rollup.getName() + "] via [" + rollup.getVia() + "] of cross-model child [" + rollup.getModel()
                                    + ":" + rollup.getEntity() + "] references ["
                                    + (references == null ? "nothing - it is not a relation" : references) + "], not the parent ["
                                    + localParent.getName() + "] - not generated");
                    continue;
                }
                childPerspective = childTarget.perspectiveName();
                childProject = uses.resolveProject();
                parentEntity = localParent.getName();
                parentPerspective = IntentEntities.resolvePerspective(parentEntity, compositionParents, model);
            } else if (crossModelParent) {
                UsesIntent uses = findUses(model, via.getModel());
                if (uses == null) {
                    reportDroppedGlue(context, "Roll-up [" + rollup.getName() + "] reaches its parent through model [" + via.getModel()
                            + "], which is not declared in uses - not generated");
                    continue;
                }
                parentTarget = CrossModelSupport.resolve(context, uses, via.getTo());
                // Every parent column this roll-up writes or reads - the counter, and (since #7410) the
                // capacity it measures against and the balance it keeps. The owner model WAS read and
                // carries no such property: the parser cannot catch this (the entity is not local), so
                // surface it here rather than emit a handler that would fail the client-Java batch.
                String missingParentProperty = firstUnresolvableParentProperty(rollup, parentTarget);
                if (missingParentProperty != null) {
                    reportDroppedGlue(context, "Roll-up [" + rollup.getName() + "] " + missingParentProperty
                            + " is not a property of cross-model parent [" + via.getModel() + ":" + via.getTo() + "] - not generated");
                    continue;
                }
            } else if (parent == null) {
                continue; // parser already reported the bad reference
            }
            if (!settings.shouldGenerate("rollups", rollup.getName())) {
                LOGGER.info("Settings opt-out: keeping existing listeners for rollup [{}] (not generated)",
                        LoggedValue.of(rollup.getName()));
                continue;
            }
            String op = rollup.getOp() == null || rollup.getOp()
                                                        .isBlank() ? "count" : rollup.getOp();
            boolean sum = "sum".equals(op);
            boolean latest = "latest".equals(op);
            if (sum && (rollup.getOf() == null || rollup.getOf()
                                                        .isBlank())) {
                LOGGER.warn("Sum roll-up [{}] has no 'of' field - skipping", LoggedValue.of(rollup.getName()));
                continue;
            }
            if (latest && (rollup.getOf() == null || rollup.getOf()
                                                           .isBlank()
                    || rollup.getBy() == null || rollup.getBy()
                                                       .isBlank())) {
                LOGGER.warn("Latest roll-up [{}] needs both 'of' and 'by' - skipping", LoggedValue.of(rollup.getName()));
                continue;
            }
            String fkProperty = IntentNaming.pascalCase(rollup.getVia());
            Map<String, Object> base = new LinkedHashMap<>();
            base.put("childEntity", rollup.getEntity());
            // Empty for a local child - the pipeline then uses this project's gen folder and name, so a
            // local roll-up renders exactly as before.
            base.put("childCrossModel", crossModelChild);
            base.put("childModel", crossModelChild ? rollup.getModel() : "");
            base.put("childProject", childProject);
            // A setting entity's generated code lives under the shared "Settings" perspective, not its
            // own name - so a roll-up whose child/parent is `kind: setting` must resolve there, like
            // the relation-link / personal-assignee builders do. Without this the generated handler
            // imports gen.<mod>.data.<entityname> (which does not exist) instead of ...data.settings
            // and the whole client-Java batch fails to compile (a setting-entity roll-up, e.g.
            // Currency <- CurrencyRate, is the case that exposed it).
            // A cross-model child's perspective comes from ITS owner's model (resolved above).
            base.put("childPerspective",
                    crossModelChild ? childPerspective : IntentEntities.resolvePerspective(rollup.getEntity(), compositionParents, model));
            base.put("parentEntity", crossModelChild ? parentEntity : via.getTo());
            // A cross-model parent's perspective comes from the owner's model (resolved above); a local
            // one from this model's own composition/setting layout.
            base.put("parentPerspective", crossModelParent ? parentTarget.perspectiveName()
                    : crossModelChild ? parentPerspective : IntentEntities.resolvePerspective(via.getTo(), compositionParents, model));
            // Empty for a local parent - the generation pipeline then falls back to this project's gen folder.
            base.put("parentModel", crossModelParent ? via.getModel() : "");
            base.put("parentCrossModel", crossModelParent);
            base.put("fkProperty", fkProperty);
            base.put("countField", IntentNaming.pascalCase(rollup.getField()));
            base.put("op", op);
            base.put("sumField", sum ? IntentNaming.pascalCase(rollup.getOf()) : "");
            // latest: copy the `of` value of the child row with the greatest `by` onto the parent field.
            base.put("ofField", latest ? IntentNaming.pascalCase(rollup.getOf()) : "");
            base.put("byField", latest ? IntentNaming.pascalCase(rollup.getBy()) : "");
            // Optional (sum) capacity/balance/status: keep a `balance` field = capacity - sum, and set a
            // `status` relation to whenFull/whenPartial at the thresholds. Empty string / -1 = not set.
            boolean withCapacity = sum && rollup.getCapacity() != null && !rollup.getCapacity()
                                                                                 .isBlank();
            // enforce: false (#7904) asks for no guard, so its absence on a foreign child is no news.
            if (withCapacity && crossModelChild && rollup.isEnforced()) {
                // The balance and the status ARE maintained (both are writes on the local parent), but the
                // capacity GUARD - the check that refuses a child row overdrawing the parent - is emitted
                // into the child's own DAO, which the owner model generates. Said out loud, because a
                // capacity that enforces nothing is exactly what must not pass for a limit.
                String warning = "Roll-up [" + rollup.getName() + "] measures the cross-model child [" + rollup.getModel() + ":"
                        + rollup.getEntity() + "] against capacity [" + rollup.getCapacity()
                        + "]: the balance and status are maintained, but the overdraw GUARD is not installed - it belongs to the child's"
                        + " own repository, which the [" + rollup.getModel() + "] model generates.";
                LOGGER.warn(LoggedValue.of(warning));
                if (context != null) {
                    // An ADVISORY, not an issue: no change to THIS document installs that guard, so the
                    // assistant's repair loop must never be asked to fix it (dirigible #6956).
                    context.addAdvisory(warning);
                }
            }
            base.put("capacityField", withCapacity ? IntentNaming.pascalCase(rollup.getCapacity()) : "");
            // Unenforced (#7904): the balance is a measurement, so a parent with no capacity has none -
            // null, not -sum. Only such a roll-up carries the key, so every other renders as before.
            if (withCapacity && !rollup.isEnforced()) {
                base.put("enforce", false);
            }
            base.put("balanceField", withCapacity && rollup.getBalance() != null && !rollup.getBalance()
                                                                                           .isBlank()
                                                                                                   ? IntentNaming.pascalCase(
                                                                                                           rollup.getBalance())
                                                                                                   : "");
            boolean withStatus = withCapacity && rollup.getStatus() != null && !rollup.getStatus()
                                                                                      .isBlank();
            base.put("statusField", withStatus ? IntentNaming.pascalCase(rollup.getStatus()) : "");
            if (sum) {
                putIntegralRollupTypes(base, rollup, child, childTarget, crossModelChild ? byName.get(rollup.getParent()) : parent,
                        parentTarget, withCapacity);
            }
            base.put("statusWhenFull", withStatus && rollup.getStatusWhenFull() != null ? rollup.getStatusWhenFull()
                                                                                                .toString()
                    : "");
            base.put("statusWhenPartial", withStatus && rollup.getStatusWhenPartial() != null ? rollup.getStatusWhenPartial()
                                                                                                      .toString()
                    : "");
            // The parent column remembering the status the roll-up DISPLACED when it first moved the parent
            // into whenFull / whenPartial, so a sum that returns to zero can put it back (#7016). Emitted
            // on the parent by the EDM generator (EdmIntentGenerator.displacedStatusProperty) under the
            // same name.
            base.put("statusDisplacedField", withStatus ? IntentNaming.displacedStatusProperty(rollup.getStatus()) : "");
            // The statuses the roll-up leaves alone (#9883): the authored statusKeeps, and - with a lifecycle
            // on the parent - every status no edge leads from into the roll-up's own. Emitted only when
            // either says something, so every other roll-up renders as before.
            EntityIntent statusParent = crossModelChild ? byName.get(rollup.getParent()) : crossModelParent ? null : parent;
            if (withStatus) {
                // A status entity keyed by long makes the status a Long (#9897): the seeds are then
                // written as long literals, so the handler compiles and its comparisons hold.
                IntentEntities.putLongKey(base, "statusKeyType",
                        statusKeySqlType(model, context, byName, statusParent, rollup.getStatus()));
                putStatusRestrictions(base, rollup, statusParent);
                RollupStatusSupport.advisories(model, statusParent, rollup)
                                   .forEach(advisory -> {
                                       LOGGER.warn(LoggedValue.of(advisory));
                                       if (context != null) {
                                           context.addAdvisory(advisory);
                                       }
                                   });
            }
            // WHICH of the child's rows this roll-up counts at all (#7542): the neutral clauses appended
            // to the recompute's own foreign-key query, so a cancelled or voided row stops consuming the
            // parent's capacity instead of holding it for ever. The SAME clauses are stamped on the
            // capacity guard by the EDM generator, which is what keeps the stored balance and the
            // enforced ceiling from disagreeing - one authored definition, two readers.
            List<Map<String, Object>> filter = ScheduleSupport.conditions(rollup.getWhere());
            if (!filter.isEmpty()) {
                base.put("filter", filter);
            }
            // Recompute the value for the affected parent from the store on each child event. The query
            // is the foreign key alone, which the descriptor already carries - the template layer builds
            // the `Criteria` from it rather than the glue carrying the builder call (issue #7406).
            // Handler name derives from the coalescing key (childEntity + parent-fk), NOT the roll-up name:
            // The generation pipeline groups every roll-up sharing (childEntity, fkProperty, event) into one
            // handler, so
            // the name must be shared across the group. Two roll-ups on the same child+fk+event collapse into
            // this one class.
            // A foreign child is qualified by its model: a local and a foreign child of the SAME name
            // rolling up through the same relation are two different handlers, and one class name for
            // both would have the pipeline write one over the other.
            String className = (crossModelChild ? IntentNaming.pascalIdentifier(rollup.getModel()) : "") + rollup.getEntity() + fkProperty;
            int firstEntry = rollups.size();
            rollups.add(rollupEntry(base, className + "RollupOnCreate", ""));
            // EVERY op recomputes on update, not just sum / latest: a line edit changes the sum (or which
            // row is latest, or its value), and an edit that RE-PARENTS a child - the ordinary way a child
            // moves between parents - changes the count of the parent it moved TO. The recompute is the
            // same query for every op and reads the child rows back from the store, so the update handler
            // is idempotent and never op-specific. (The parent the child moved AWAY from is repaired by
            // the RollupOnRekey handler below, off the "-rekeyed" event the DAO publishes for the move.)
            rollups.add(rollupEntry(base, className + "RollupOnUpdate", "-updated"));
            rollups.add(rollupEntry(base, className + "RollupOnDelete", "-deleted"));
            // Re-parenting: the child's create/update/delete events all name the parent it belongs to NOW,
            // so the parent it moved AWAY from is named by no event of theirs and kept the child's
            // contribution forever (#6819). The DAO publishes the row on "-rekeyed" whenever a grouping
            // column moves - the previous row from the full-row write, both the previous and the written
            // one from the targeted writes that publish no "-updated" at all. It is the same recompute
            // keyed on the payload's FK, so one handler repairs whichever side the payload names.
            rollups.add(rollupEntry(base, className + "RollupOnRekey", "-rekeyed"));
            // A filtered roll-up counts only the rows its where: selects, and a status is what such a
            // filter names. A transitions: button, a create-from's sourceStatus flip and a process setter
            // all move it with a targeted write that publishes "-transitioned" alone (#7942), so the same
            // recompute binds that channel too - otherwise the parent kept counting a row the filter now
            // excludes until some unrelated write of a sibling fired.
            if (!filter.isEmpty()) {
                rollups.add(rollupEntry(base, className + "RollupOnTransition", "-transitioned"));
            }
            // A parent can hold money in a status the roll-up leaves alone (#9883): a statusKeeps entry, or
            // one its lifecycle leads no edge from into the roll-up's own. An authored move of the PARENT
            // out of such a status changes no child, so the child's handlers never ran and the parent kept
            // that status until the next payment (#9896). The parent's repository announces every
            // authored move of the status on "-statusMoved" with the row as it stood before
            // (EdmIntentGenerator.keptRollupStatusProperties), and this handler takes the parent over
            // when the status it left was one the roll-up was kept from - only then: a move out of the
            // roll-up's own statuses (a paid invoice shipped) is the author's, and money leaving is a
            // child event. A roll-up that keeps nothing never leaves money behind, so it has no handler.
            if (withStatus && statusParent != null && RollupStatusSupport.keepsAStatus(statusParent, rollup) && !(base.get("statusWhenFull")
                                                                                                                      .toString()
                                                                                                                      .isEmpty()
                    && base.get("statusWhenPartial")
                           .toString()
                           .isEmpty())) {
                FieldIntent parentKey = IntentEntities.primaryKeyOf(statusParent);
                Map<String, Object> onParent = new LinkedHashMap<>(base);
                onParent.put("onParent", true);
                onParent.put("parentKey", parentKey == null ? "Id" : IntentNaming.pascalCase(parentKey.getName()));
                rollups.add(rollupEntry(onParent, className + "RollupOnParentMove", "-statusMoved"));
            }
            if (withStatus && statusParent != null && !(base.get("statusWhenFull")
                                                            .toString()
                                                            .isEmpty()
                    && base.get("statusWhenPartial")
                           .toString()
                           .isEmpty())) {
                statusGroups.computeIfAbsent(statusParent.getName() + "." + base.get("statusField"), ignored -> new ArrayList<>())
                            .add(new StatusGroupMember(statusGroupMember(rollup, base),
                                    new ArrayList<>(rollups.subList(firstEntry, rollups.size()))));
            }
        }
        putStatusGroups(statusGroups);
        return rollups;
    }

    /**
     * A status roll-up of a local parent: what the others on its status relation read of it, and the
     * handler entries it was generated into.
     *
     * @param summary the roll-up's part of the status decision ({@link #statusGroupMember})
     * @param entries the handler descriptors of the roll-up
     */
    private record StatusGroupMember(Map<String, Object> summary, List<Map<String, Object>> entries) {
    }

    /**
     * Two or more roll-ups that move ONE status relation of one parent decide its status together
     * (#9978): each handler of each of them carries {@code statusGroup}, every roll-up of the relation
     * in declaration order, and the emitter decides the status from the parent row - every roll-up's
     * stored sum against its capacity, and the authored status they displaced - instead of each moving
     * it on its own. Payments and credit notes on one invoice each took the other's status over and
     * recorded it as the one to restore, so the status was whichever handler ran last. A relation one
     * roll-up moves carries nothing, so its handlers render as before.
     *
     * @param statusGroups the status roll-ups, by local parent and status relation
     */
    private static void putStatusGroups(Map<String, List<StatusGroupMember>> statusGroups) {
        for (List<StatusGroupMember> members : statusGroups.values()) {
            if (members.size() < 2) {
                continue;
            }
            List<Map<String, Object>> summaries = members.stream()
                                                         .map(StatusGroupMember::summary)
                                                         .toList();
            for (StatusGroupMember member : members) {
                for (Map<String, Object> entry : member.entries()) {
                    entry.put("statusGroup", summaries);
                }
            }
        }
    }

    /**
     * What the status decision reads of one roll-up: its name, the parent columns holding its sum and
     * its capacity (with their integral types), its seeds and the statuses it leaves alone.
     *
     * @param rollup the roll-up
     * @param base its descriptor
     * @return the summary
     */
    private static Map<String, Object> statusGroupMember(RollupIntent rollup, Map<String, Object> base) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("name", rollup.getName());
        for (String key : List.of("countField", "countFieldType", "capacityField", "capacityFieldType", "statusWhenFull",
                "statusWhenPartial", "statusKeeps", "statusFollowsLifecycle", "statusDisplacesFull", "statusDisplacesPartial")) {
            if (base.containsKey(key)) {
                summary.put(key, base.get(key));
            }
        }
        return summary;
    }

    /**
     * Names the Java class of every INTEGRAL column a sum roll-up reads or writes (#7944) - the summed
     * child field ({@code sumFieldType}), the parent total ({@code countFieldType}), its capacity
     * ({@code capacityFieldType}) and balance ({@code balanceFieldType}). The emitter computes in
     * {@code BigDecimal}, converting an integral read on the way in and narrowing an integral write on
     * the way out; a key is put only for an integral column, so a decimal roll-up's descriptor and
     * emitted handler stay byte-identical. A cross-model column is typed from its owner's model, and
     * one that model does not type is left as the {@code BigDecimal} it always was taken for.
     *
     * @param base the roll-up descriptor
     * @param rollup the roll-up
     * @param child the local child, or null for a cross-model one
     * @param childTarget the resolved cross-model child, or null for a local one
     * @param parent the local parent, or null for a cross-model one
     * @param parentTarget the resolved cross-model parent, or null for a local one
     * @param withCapacity whether the capacity and balance are emitted at all
     */
    private static void putIntegralRollupTypes(Map<String, Object> base, RollupIntent rollup, EntityIntent child,
            CrossModelSupport.TargetInfo childTarget, EntityIntent parent, CrossModelSupport.TargetInfo parentTarget,
            boolean withCapacity) {
        putIntegralType(base, "sumFieldType", child, childTarget, rollup.getOf());
        putIntegralType(base, "countFieldType", parent, parentTarget, rollup.getField());
        if (withCapacity) {
            putIntegralType(base, "capacityFieldType", parent, parentTarget, rollup.getCapacity());
            putIntegralType(base, "balanceFieldType", parent, parentTarget, rollup.getBalance());
        }
    }

    /**
     * Puts {@code key} when the named column of the local entity or the cross-model target is integral.
     */
    private static void putIntegralType(Map<String, Object> base, String key, EntityIntent local, CrossModelSupport.TargetInfo foreign,
            String field) {
        if (field == null || field.isBlank()) {
            return;
        }
        String sqlType = null;
        if (local != null) {
            FieldIntent resolved = fieldOf(local, field);
            sqlType = resolved == null ? null : IntentEntities.sqlType(resolved.getType());
        } else if (foreign != null && foreign.propertyTypes() != null) {
            sqlType = foreign.propertyTypes()
                             .get(IntentNaming.pascalCase(field));
        }
        String javaClass = IntentEntities.integralJavaClass(sqlType);
        if (!javaClass.isEmpty()) {
            base.put(key, javaClass);
        }
    }

    /**
     * The first property this roll-up writes or reads on a cross-model PARENT that the owner's model
     * does not declare - its {@code field:} counter, and the {@code capacity:} / {@code balance:} of a
     * capacity-bearing sum. Returns null when everything resolves, and also when the owner's model
     * could not be read (the convention fallback), which is the same rule the child side uses: never
     * fail a generation on a model that was not there to check against.
     *
     * @param rollup the roll-up
     * @param parent the resolved cross-model parent
     * @return a description of the first unresolvable property, or null
     */
    private static String firstUnresolvableParentProperty(RollupIntent rollup, CrossModelSupport.TargetInfo parent) {
        if (!parent.resolved() || parent.propertyNames() == null) {
            return null;
        }
        java.util.Map<String, String> written = new LinkedHashMap<>();
        written.put("field", rollup.getField());
        written.put("capacity", rollup.getCapacity());
        written.put("balance", rollup.getBalance());
        for (Map.Entry<String, String> entry : written.entrySet()) {
            String property = entry.getValue();
            if (property != null && !property.isBlank() && !parent.propertyNames()
                                                                  .contains(IntentNaming.pascalCase(property))) {
                return entry.getKey() + " [" + property + "]";
            }
        }
        return null;
    }

    /**
     * The first property this roll-up reads off a cross-model child that the owner's model does not
     * declare - its {@code via} FK, and the {@code of} / {@code by} fields the aggregation reads.
     * Returns null when everything resolves, and also when the owner's model could not be read (the
     * convention fallback), which is the same rule {@code dependsOn} and the schedules use: never fail
     * a generation on a model that was not there to check against.
     *
     * @param rollup the roll-up
     * @param child the resolved cross-model child
     * @return a description of the first unresolvable property, or null
     */
    private static String firstUnresolvableChildProperty(RollupIntent rollup, CrossModelSupport.TargetInfo child) {
        if (!child.resolved() || child.propertyNames() == null) {
            return null;
        }
        java.util.Map<String, String> read = new LinkedHashMap<>();
        read.put("via", rollup.getVia());
        if ("sum".equals(rollup.getOp()) || "latest".equals(rollup.getOp())) {
            read.put("of", rollup.getOf());
        }
        if ("latest".equals(rollup.getOp())) {
            read.put("by", rollup.getBy());
        }
        for (Map.Entry<String, String> entry : read.entrySet()) {
            String property = entry.getValue();
            if (property != null && !property.isBlank() && !child.propertyNames()
                                                                 .contains(IntentNaming.pascalCase(property))) {
                return entry.getKey() + " [" + property + "]";
            }
        }
        return null;
    }

    /**
     * One glue entry per {@link SettlementIntent}: resolves the junction's two FK properties, the
     * invoice open-amount fields, and the cross-model payment's project/perspective/topic (via
     * {@link CrossModelSupport}) so the two settlement templates (onPayment listener + onInvoice
     * delegate) can be rendered. Java-package sanitization happens in the {@code settlements} case of
     * the generation pipeline (same as triggers), keeping this generator at logical names.
     */
    private static List<Map<String, Object>> buildSettlements(IntentModel model, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, IntentSettings settings, IntentGenerationContext context) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (SettlementIntent s : model.getSettlements()) {
            if (s.getName() == null || s.getName()
                                        .isBlank()) {
                continue;
            }
            EntityIntent junction = byName.get(s.getJunction());
            EntityIntent invoice = byName.get(s.getInvoice());
            if (junction == null || invoice == null) {
                continue; // parser already reported the bad reference
            }
            if (!settings.shouldGenerate("settlements", s.getName())) {
                LOGGER.info("Settings opt-out: keeping existing settlement [{}] (not generated)", LoggedValue.of(s.getName()));
                continue;
            }
            RelationIntent fkInvoice = relationTo(junction, s.getInvoice());
            RelationIntent fkPayment = relationTo(junction, s.getPayment());
            if (fkInvoice == null || fkPayment == null) {
                continue; // parser already reported the missing junction relation
            }
            boolean crossModel = fkPayment.getModel() != null && !fkPayment.getModel()
                                                                           .isBlank();
            UsesIntent uses = crossModel ? findUses(model, fkPayment.getModel()) : null;
            CrossModelSupport.TargetInfo payTarget = uses == null ? null : CrossModelSupport.resolve(context, uses, s.getPayment());
            String paymentProject = crossModel ? (uses == null ? fkPayment.getModel() : uses.resolveProject()) : context.getProjectName();
            String paymentPerspective = payTarget != null ? payTarget.perspectiveName() : s.getPayment();

            Map<String, Object> e = new LinkedHashMap<>();
            e.put("name", IntentNaming.pascalCase(s.getName()));
            e.put("match", pascalList(s.getMatch()));
            // invoice (this project)
            e.put("invoiceEntity", s.getInvoice());
            e.put("invoicePerspective", IntentEntities.resolvePerspective(s.getInvoice(), compositionParents, model));
            e.put("invoicePk", IntentEntities.keyFieldName(invoice));
            IntentEntities.putLongKey(e, "invoiceKeyType", IntentEntities.keySqlType(invoice));
            e.put("invoiceTotal", IntentNaming.pascalCase(s.getTotal()));
            e.put("invoiceStatus", s.getStatus() == null ? "" : IntentNaming.pascalCase(s.getStatus()));
            e.put("payableCondition", payableCondition(s.getPayableStatuses()));
            // The invoice's own "-updated" topic, which the repository publishes under the RAW
            // perspective: a total raised by a derived write after the invoice became payable is
            // settled from the money already on account (#8489).
            e.put("invoiceTopic", context.getProjectName() + "-" + e.get("invoicePerspective") + "-" + s.getInvoice());
            // junction (this project)
            e.put("junctionEntity", s.getJunction());
            e.put("junctionPerspective", IntentEntities.resolvePerspective(s.getJunction(), compositionParents, model));
            e.put("junctionPk", IntentEntities.keyFieldName(junction));
            e.put("junctionFkInvoice", IntentNaming.pascalCase(fkInvoice.getName()));
            e.put("junctionFkPayment", IntentNaming.pascalCase(fkPayment.getName()));
            e.put("junctionAmount", IntentNaming.pascalCase(s.getAmount()));
            List<Map<String, Object>> invoiceRowsFilter = paidRollupFilter(model, s, fkInvoice);
            if (!invoiceRowsFilter.isEmpty()) {
                e.put("invoiceRowsFilter", invoiceRowsFilter);
            }
            // payment (possibly cross-model)
            e.put("crossModel", crossModel);
            e.put("paymentEntity", s.getPayment());
            e.put("paymentProject", paymentProject);
            e.put("paymentModel", crossModel ? fkPayment.getModel() : "");
            e.put("paymentPerspective", paymentPerspective);
            String paymentPk = payTarget != null ? payTarget.keyField() : "Id";
            e.put("paymentPk", paymentPk);
            IntentEntities.putLongKey(e, "paymentKeyType",
                    payTarget != null ? payTarget.fkType() : IntentEntities.keySqlType(byName.get(s.getPayment())));
            e.put("invoiceOrder", totalOrder(s.getOrder(), IntentEntities.keyFieldName(invoice)));
            e.put("paymentOrder", totalOrder(s.getOrder(), paymentPk));
            e.put("paymentPot", IntentNaming.pascalCase(s.getPot()));
            e.put("paymentTopic", paymentProject + "-" + paymentPerspective + "-" + s.getPayment());
            out.add(e);
        }
        return out;
    }

    /**
     * Which of the junction's rows consume an invoice, as the settlement re-sums them (#7559): the
     * {@code where:} clauses of the roll-up that keeps the settlement's {@code paid} column, i.e. the
     * one over the junction, via its invoice relation, summing its amount. The settlement sizes an
     * allocation from the rows rather than from that column, which the roll-up maintains asynchronously
     * and which lags them; summing the very rows the roll-up and its capacity guard count keeps the
     * three on one authored definition, so a cancelled allocation the roll-up has retired does not
     * still hold the invoice's capacity here.
     *
     * @param model the intent model
     * @param settlement the settlement
     * @param fkInvoice the junction's relation to the invoice
     * @return the roll-up's filter clauses, empty when it declares none or no such roll-up exists
     */
    private static List<Map<String, Object>> paidRollupFilter(IntentModel model, SettlementIntent settlement, RelationIntent fkInvoice) {
        for (RollupIntent rollup : model.getRollups()) {
            if (settlement.getJunction()
                          .equals(rollup.getEntity())
                    && fkInvoice.getName()
                                .equalsIgnoreCase(rollup.getVia())
                    && settlement.getPaid()
                                 .equalsIgnoreCase(rollup.getField())
                    && settlement.getAmount()
                                 .equalsIgnoreCase(rollup.getOf())) {
                return ScheduleSupport.conditions(rollup.getWhere());
            }
        }
        return List.of();
    }

    /**
     * The settlement's authored order made TOTAL by the side's primary key (#7556): ordered by
     * {@code order:} alone, documents sharing that value - every invoice issued on the same day - came
     * back in whatever order the database returned them, so a payment could pay the newer invoice and
     * leave the older one partly open. The key ascending is creation order, the oldest-first the
     * settlement promises; it is not repeated when the author already ordered by it.
     *
     * @param order the authored order fields
     * @param primaryKey the side's primary key property
     * @return the order properties, the primary key last
     */
    private static List<String> totalOrder(List<String> order, String primaryKey) {
        List<String> properties = new ArrayList<>();
        for (String field : order) {
            properties.add(IntentNaming.pascalCase(field));
        }
        if (!properties.contains(primaryKey)) {
            properties.add(primaryKey);
        }
        return properties;
    }

    /**
     * One payment-listener entry per settlement per event moment of the payment: its create AND its
     * update. The allocation is written as a recompute of the payment's unallocated balance, so binding
     * the correction event too is safe by construction - a re-delivery with nothing left to allocate
     * does nothing. Bound to create alone (#6818), a payment booked for the wrong amount and corrected
     * afterwards, or created in a draft state and completed later, was never (re-)allocated and the
     * invoice silently kept the original settled figure.
     *
     * @param settlements the settlement descriptors
     * @return one entry per settlement per bound event
     */
    private static List<Map<String, Object>> buildSettlementListeners(List<Map<String, Object>> settlements) {
        List<Map<String, Object>> listeners = new ArrayList<>();
        for (Map<String, Object> settlement : settlements) {
            String name = String.valueOf(settlement.get("name"));
            // The create handler keeps its established class name; the correction one is suffixed.
            listeners.add(rollupEntry(settlement, name + "OnPayment", ""));
            listeners.add(rollupEntry(settlement, name + "OnPaymentUpdated", "-updated"));
            if (!Boolean.TRUE.equals(settlement.get("crossModel"))) {
                // A corrected MATCH column re-targets the allocation wholesale: the payment's DAO
                // publishes "-rekeyed" for the move (the match columns are grouping keys), and this
                // handler releases everything and re-allocates from the STORE - which needs the
                // payment's repository, so it exists only for a local payment. A cross-model payment's
                // DAO belongs to the owner model, which knows nothing of this settlement.
                listeners.add(rollupEntry(settlement, name + "OnPaymentRekeyed", "-rekeyed"));
            }
        }
        return listeners;
    }

    /**
     * One cleanup listener per settlement, bound to the payment's <b>delete</b> moment (issue #7061):
     * it gives the whole allocation back by removing the payment's junction rows, so the invoice's paid
     * roll-up recomputes and the parent relinquishes PAID / PARTIAL through the ordinary
     * allocation-delete path.
     *
     * <p>
     * Nothing else does it: the junction FK to the payment never becomes a database constraint on this
     * platform, so there is no cascade, and when the payment is cross-model its owner knows nothing of
     * this settlement and cannot delete rows it does not own. Left unbound, the allocation rows
     * outlived the payment as orphans pointing at an id that no longer existed and kept the invoice
     * settled forever. Unlike the re-key handler this one needs no payment repository - only the
     * payment's key, off the delete payload - so it is emitted for a cross-model payment too.
     *
     * @param settlements the settlement descriptors
     * @return one entry per settlement
     */
    private static List<Map<String, Object>> buildSettlementCleanups(List<Map<String, Object>> settlements) {
        List<Map<String, Object>> cleanups = new ArrayList<>();
        for (Map<String, Object> settlement : settlements) {
            cleanups.add(rollupEntry(settlement, String.valueOf(settlement.get("name")) + "OnPaymentDeleted", "-deleted"));
        }
        return cleanups;
    }

    /**
     * One glue entry per {@link GeneratesIntent}: resolves the source entity's perspective/genFolder
     * (in this project) and the target's - possibly cross-model, via {@link CrossModelSupport} - plus
     * the pre-rendered field assignment expressions (source-copy, {@code now}, or literal) for the
     * header and (optionally) the composition items. The {@code Generate.java.template} then renders a
     * REST {@code @Controller} that clones a source record into a fresh target record and saves it
     * through the <b>target's</b> generated repository so its create-time logic (numbering, status
     * init) fires. The matching client button is emitted separately by the
     * {@code GeneratesIntentGenerator}.
     *
     * <p>
     * An entry declaring an {@code event} (issue #6711) additionally lands in the
     * {@code generateEvents} collection, whose template renders the listener that calls the same
     * create-from - see {@link #putGeneratesEvent}. One declaring a {@code sourceStatusOnRetire} (issue
     * #6868) lands in {@code generateReopens} as well, whose template renders the listener that returns
     * the source when the target it made is retired - see {@link #putSupersededTarget}.
     */
    private static List<Map<String, Object>> buildGenerates(IntentModel model, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, IntentSettings settings, IntentGenerationContext context) {
        return buildGenerates(model.getGenerates(), model, byName, compositionParents, settings, context);
    }

    /**
     * One glue entry per entity {@code createItems:} block (issue #9194): the create-from descriptor of
     * the block ({@link CreateItemsSupport#asGenerates}), built by {@link #buildGenerates} as an
     * authored create-from's is, plus the header's foreign key naming the source document
     * ({@code viaProperty}). The {@code CreateItems.java.template} renders the handler the entity's
     * create controllers hand their save to.
     */
    private static List<Map<String, Object>> buildCreateItems(IntentModel model, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, IntentSettings settings, IntentGenerationContext context) {
        List<Map<String, Object>> out =
                buildGenerates(CreateItemsSupport.declared(model), model, byName, compositionParents, settings, context);
        for (Map<String, Object> entry : out) {
            EntityIntent entity = byName.get(String.valueOf(entry.get("toEntity")));
            requireSourceCollection(entity, entry, model, context);
            entry.put("viaProperty", IntentNaming.pascalCase(entity.getCreateItems()
                                                                   .getVia()));
        }
        return out;
    }

    /**
     * A cross-model source's line entity is known only to its owner's {@code .model}: refused here, by
     * name, when it does not hold the foreign key to the source document or a mapped property - a local
     * one the parser already checked.
     */
    private static void requireSourceCollection(EntityIntent entity, Map<String, Object> entry, IntentModel model,
            IntentGenerationContext context) {
        RelationIntent via = CreateItemsSupport.viaRelation(entity);
        if (!via.isCrossModel()) {
            return;
        }
        CreateItemsIntent declared = entity.getCreateItems();
        CrossModelSupport.TargetInfo lines = CrossModelSupport.resolve(context, findUses(model, via.getModel()), declared.getFrom());
        if (lines == null || lines.propertyNames() == null) {
            return;
        }
        String subject = "entity [" + entity.getName() + "] createItems";
        String masterKey = String.valueOf(entry.get("srcFkProperty"));
        List<String> issues = new ArrayList<>();
        if (!lines.propertyNames()
                  .contains(masterKey)) {
            issues.add(subject + " from [" + declared.getFrom() + "] of model [" + via.getModel() + "] is not a collection of ["
                    + via.getTo() + "] - it declares no [" + masterKey + "] relation to it");
        }
        for (String source : declared.getMap()
                                     .values()) {
            if (!lines.propertyNames()
                      .contains(IntentNaming.pascalCase(source))) {
                issues.add(subject + " map source [" + source + "] is not a property of [" + declared.getFrom() + "] of model ["
                        + via.getModel() + "]");
            }
        }
        if (!issues.isEmpty()) {
            throw new org.eclipse.dirigible.components.intent.parser.IntentValidationException(issues);
        }
    }

    private static List<Map<String, Object>> buildGenerates(List<GeneratesIntent> declared, IntentModel model,
            Map<String, EntityIntent> byName, Map<String, String> compositionParents, IntentSettings settings,
            IntentGenerationContext context) {
        List<Map<String, Object>> out = new ArrayList<>();
        PermissionSupport.Gates gates = PermissionSupport.gates(model, settings);
        // The same project name the EDM generator prefixes the entities' convention roles with.
        String contextProject = context == null ? null : context.getProjectName();
        String projectName = contextProject != null && !contextProject.isBlank() ? contextProject : model.getName();
        for (GeneratesIntent g : declared) {
            if (g.getName() == null || g.getName()
                                        .isBlank()) {
                continue;
            }
            // A MUTUAL cross-model cycle has no first project (#6539): this create-from needs the
            // target model's .model, which holds a foreign key back here and so needs ours. Asked
            // before any resolution, because the answer decides whether this entry is emitted at all.
            GeneratesBootstrap.AbsentOwner absent = GeneratesBootstrap.absentOwner(g, model, context);
            if (absent != null) {
                if (context == null || !context.isBootstrap()) {
                    throw GeneratesBootstrap.required(g.getName(), absent);
                }
                reportDroppedGlue(context, GeneratesBootstrap.skipWarning(g.getName(), absent));
                continue;
            }
            // The SOURCE is normally a local entity; with `fromUses:` it is owned by another model and
            // resolved from that model's .model exactly as a cross-model TARGET is. Authoring the
            // create-from on the TARGET's module is what keeps the two modules' generated Java a DAG:
            // otherwise "A generates into B" puts a reference to B inside A while B already references
            // A, and neither can be compiled - or packaged as a jar - before the other.
            boolean crossModelSource = g.isCrossModelSource();
            UsesIntent fromUses = crossModelSource ? findUses(model, g.getFromUses()) : null;
            CrossModelSupport.TargetInfo sourceInfo = fromUses == null ? null : CrossModelSupport.resolve(context, fromUses, g.getFrom());
            EntityIntent source = crossModelSource ? null : byName.get(g.getFrom());
            if (source == null && !crossModelSource) {
                continue; // parser already reported the bad reference
            }
            // A one-hop map source needs the SOURCE's relations to know what to load. With `fromUses:`
            // they live in the owner's .model and nothing here can resolve them, so the hop is refused
            // instead of emitting a read that walks a foreign key as if it were an object.
            if (crossModelSource && firstHop(g.getMap()) != null) {
                reportDroppedGlue(context,
                        "generates [" + g.getName() + "] map [" + firstHop(g.getMap())
                                + "] is a relation.field of a cross-model source (fromUses [" + g.getFromUses()
                                + "]), whose relations are known only to that model - map a direct property of the source, or author the"
                                + " create-from in [" + g.getFromUses() + "] - the create-from was NOT generated");
                continue;
            }
            if (!settings.shouldGenerate("generates", g.getName())) {
                LOGGER.info("Settings opt-out: keeping existing controller for generates [{}] (not generated)",
                        LoggedValue.of(g.getName()));
                continue;
            }
            boolean crossModel = g.getUses() != null && !g.getUses()
                                                          .isBlank();
            UsesIntent uses = crossModel ? findUses(model, g.getUses()) : null;
            CrossModelSupport.TargetInfo target = uses == null ? null : CrossModelSupport.resolve(context, uses, g.getTo());
            String toPerspective =
                    target != null ? target.perspectiveName() : IntentEntities.resolvePerspective(g.getTo(), compositionParents, model);
            String toPk = target != null ? target.keyField() : IntentEntities.keyFieldName(byName.get(g.getTo()));
            String fromPerspective = sourceInfo != null ? sourceInfo.perspectiveName()
                    : IntentEntities.resolvePerspective(g.getFrom(), compositionParents, model);
            String fromPk = sourceInfo != null ? sourceInfo.keyField() : IntentEntities.keyFieldName(source);

            Map<String, Object> e = new LinkedHashMap<>();
            e.put("name", g.getName());
            e.put("className", IntentNaming.pascalIdentifier(g.getName()));
            e.put("crossModel", crossModel);
            e.put("fromEntity", g.getFrom());
            e.put("fromPerspective", fromPerspective);
            e.put("fromPk", fromPk);
            IntentEntities.putLongKey(e, "fromKeyType", sourceInfo != null ? sourceInfo.fkType() : IntentEntities.keySqlType(source));
            // The NEGATIVE of "has a button" on purpose: the template gates the @Controller half on
            // !$eventOnly, so a .glue written before this key existed keeps rendering the endpoint it
            // always did (a regeneration from an older glue file must not silently drop the button).
            e.put("eventOnly", !g.hasButton());
            putGeneratesEvent(g, e, fromPk, source, context);
            putWithdrawnSource(g, e, model, source, sourceInfo);
            putSupersededTarget(g, e, model, crossModel ? null : byName.get(g.getTo()), target, context);
            // Cross-model source: the gen folder and the project that owns the source's topics/views.
            e.put("crossModelSource", crossModelSource);
            e.put("fromModel", crossModelSource ? g.getFromUses() : "");
            e.put("fromProject", crossModelSource ? fromUses.resolveProject() : "");
            e.put("toEntity", g.getTo());
            e.put("toModel", crossModel ? g.getUses() : "");
            // The project publishing a cross-model target's topics - the one its reopen listens on (#7954).
            e.put("toProject", crossModel ? uses.resolveProject() : "");
            e.put("toPerspective", toPerspective);
            e.put("toPk", toPk);
            // What a refusal names a row by instead of its key (#9548): the entity's label property - a
            // document's number, a name - or "" to keep the key. Another model's entity is not known here.
            e.put("toLabelProperty", crossModel ? "" : IntentEntities.labelFieldOf(byName.get(g.getTo())));
            e.put("fromLabelProperty", crossModelSource ? "" : IntentEntities.labelFieldOf(source));
            // The role gate of the click (issue #7913): run() changes the source (its sourceStatus flip, a
            // back-link, a link row) and creates the target, so its caller must hold the WRITE gate of
            // both - exactly the roles their own generated controllers demand for the same writes. Without
            // it the endpoint was the one generated surface any signed-in user could call, a user holding
            // no role at all included.
            e.put("sourceWriteRoles", createFromWriteGate(g.getFrom(), fromUses, sourceInfo, gates, projectName, compositionParents));
            e.put("targetWriteRoles", createFromWriteGate(g.getTo(), uses, target, gates, projectName, compositionParents));
            // What the run answers is the created target, stripped as its controller strips it. Recorded only
            // when the target may withhold something: a field of this model's entity, or any target of another
            // model - what its owner withholds is asked of its entity at runtime, since the owner may restrict
            // a field after this model was generated.
            if (crossModel || IntentEntities.withholdsReads(byName.get(g.getTo()))) {
                e.put("targetWithholdsReads", true);
            }
            // A hop reads the related row, which the create-from must load first: the resolver renders the
            // null-guarded access and accumulates one load per distinct relation, and `relationLoads`
            // hands those to the template - the same pair a notification's relation.field recipient uses.
            NotificationSupport.Resolver hops = crossModelSource ? null
                    : NotificationSupport.resolver(source, byName, compositionParents, crossModelLookup(model, context));
            // One row per report row (#8329): its map reads the report's columns (ReportItemsSupport), so only
            // the literal defaults are assignments here.
            List<Map<String, Object>> fieldAssignments = assignments(g.hasReportRows() ? Map.of() : g.getMap(), g.getDefaults(), "source",
                    temporalKinds(crossModel ? null : byName.get(g.getTo()), target),
                    relationKeys(crossModel ? null : byName.get(g.getTo()), target, model, byName, context), hops);
            if (fieldAssignments == null) {
                reportDroppedGlue(context, "generates [" + g.getName() + "] map [" + firstHop(g.getMap())
                        + "] is not a resolvable one-hop relation.field of [" + g.getFrom() + "] - the create-from was NOT generated");
                continue;
            }
            List<NotificationSupport.RelationLoad> hopLoads = hops == null ? List.of() : hops.loads();
            String collision = collidingLocal(hopLoads);
            if (collision != null) {
                reportDroppedGlue(context,
                        "generates [" + g.getName() + "] hops through the relation [" + collision + "] of [" + g.getFrom()
                                + "], whose name is one the generated create-from already uses for a local of its own"
                                + " - rename the relation, or map a direct property instead - the create-from was NOT generated");
                continue;
            }
            e.put("fieldAssignments", fieldAssignments);
            e.put("relationLoads", relationLoads(hopLoads));
            // Completion hook: the SOURCE's EntityStatus FK is set to this seed id after the target
            // is created (empty = no hook). Pre-resolved to the PascalCase FK property - locally off
            // the relation, cross-model off the owner .model's DOCUMENT_STATUS widget.
            String sourceStatusProperty = "";
            if (g.getSourceStatus() != null) {
                if (crossModelSource) {
                    // Never guess the property name: the status FK is author-named (Status / Stage /
                    // State), so a wrong guess would emit an updateProperty against a column that does
                    // not exist - a failure visible only at run time, on the button's first click.
                    if (sourceInfo == null || sourceInfo.statusProperty() == null) {
                        throw new org.eclipse.dirigible.components.intent.parser.IntentValidationException(List.of("generates ["
                                + g.getName()
                                + "] declares sourceStatus but the function: EntityStatus relation of its cross-model source ["
                                + g.getFrom() + "] (model [" + g.getFromUses() + "]) could not be read: either the owner entity declares "
                                + "none, or its model was not resolvable here. Generate the [" + g.getFromUses()
                                + "] model first, or publish its module so its .model is in the registry."));
                    }
                    sourceStatusProperty = sourceInfo.statusProperty();
                } else {
                    sourceStatusProperty = entityStatusProperty(source);
                }
            }
            // The from-status guard (issue #7068): the click is refused with 409 unless the source
            // stands in a status the action accepts. Its property is the source's status FK, which the
            // completion hook resolved above when it declared one - otherwise resolve it here, because
            // an authored `fromStatus:` needs it with no hook in sight.
            String guardStatusProperty =
                    sourceStatusProperty.isEmpty() ? GeneratesGuardSupport.statusProperty(g, model, context) : sourceStatusProperty;
            GeneratesGuardSupport.Guard guard = GeneratesGuardSupport.of(g, guardStatusProperty);
            e.put("hasStatusGuard", guard != null);
            e.put("guardStatusProperty", guard == null ? "" : guard.statusProperty());
            e.put("guardStatusExpr", guard == null ? "" : guard.expression());
            e.put("guardStatusText", guard == null ? "" : guard.text(g.getFrom()));
            // Which refusal the guard answers with (#8775): an authored allow-list names the statuses, an
            // implied guard says the action already ran.
            e.put("guardStatusImplied", guard != null && guard.allowed()
                                                              .isEmpty());
            e.put("guardStatuses", guard == null ? "" : guard.statuses());
            putWhenGuard(g, e, source, byName);
            // The source's warnings gated on the status this button writes (#9050): the click asks them
            // before anything is created. Only a local source - another model's repository is the
            // owner's to generate - and only a button, an event-driven run having nobody to ask.
            e.put("hasSourceWarnings", guard != null && hasGatedSourceWarning(g, source));
            e.put("sourceStatusProperty", sourceStatusProperty);
            e.put("sourceStatusValue",
                    g.getSourceStatus() == null || sourceStatusProperty.isEmpty() ? "" : String.valueOf(g.getSourceStatus()));
            if (sourceStatusProperty.isEmpty()) {
                // No status FK resolved on the source, so there is no completion hook and nothing for a
                // retired target to return the source to. Emitting the reopen listener anyway would give
                // it a column to write that does not exist - a failure visible only at run time. Cleared
                // whole, so the .glue never records a reopen that cannot be generated.
                e.put("hasReopen", false);
                e.put("reopenStatusValue", "");
                e.put("reopenRetiredCondition", "");
            }

            GeneratesItemsIntent items = g.getItems();
            boolean hasItems = items != null && items.getFrom() != null && !items.getFrom()
                                                                                 .isBlank()
                    && items.getTo() != null && !items.getTo()
                                                      .isBlank();
            List<Map<String, String>> lineRows = g.getItemLines();
            // Computed-line form (issue #6555). Mutually exclusive with the mirror form - the parser
            // rejects declaring both; here the mirror wins defensively if both slipped through.
            boolean hasItemLines = !hasItems && lineRows != null && !lineRows.isEmpty();
            e.put("hasItems", hasItems);
            e.put("hasItemLines", hasItemLines);
            if (hasItems) {
                e.put("fromItemEntity", items.getFrom());
                e.put("toItemEntity", items.getTo());
                // The SOURCE item's own perspective: a composition child resolves to its master's
                // perspective (== fromPerspective, so this is a no-op for the common document-item
                // case), but a source item that is a SEPARATE primary entity referencing the source
                // by FK (e.g. an aggregate document whose per-line detail is its own entity) lives in
                // its OWN package - the template must qualify srcItem with this, not the source
                // document's perspective. (The TARGET item stays on toPerspective: a create-from
                // always writes into the target document's own composition-item table.)
                // A cross-model source's items are owned by the same foreign model as the source.
                CrossModelSupport.TargetInfo itemSource =
                        crossModelSource ? CrossModelSupport.resolve(context, fromUses, items.getFrom()) : null;
                // The source-row rule's status condition on a cross-model item (#7225): the item's
                // nomenclature is seeded in the owner model, so the parser's resolver left the rule
                // alone - and which condition even names the status is known only here, off the owner
                // .model's DOCUMENT_STATUS widget. A NAME left in it would render as a string compared
                // against the integer status FK, a rule that matches nothing on every click. Refused
                // the way every cross-model status site is: by seed id only.
                ScheduleConditionIntent namedStatus = crossModelItemStatusName(items, itemSource);
                if (namedStatus != null) {
                    throw new org.eclipse.dirigible.components.intent.parser.IntentValidationException(List.of("generates [" + g.getName()
                            + "] items where-condition on the status relation [" + itemSource.statusProperty() + "] names the status ["
                            + namedStatus.getValue() + "] of [" + items.getFrom() + "], which belongs to model [" + g.getFromUses()
                            + "] and is seeded there - a cross-model status must be referenced by its numeric seed id"));
                }
                // ... and its moments against the item's own columns (#7393), for the same reason the
                // schedule's where is checked: the two sites share the rule vocabulary, so a rule the
                // parser could not check here must be checked here.
                String itemMomentMismatch =
                        items.hasWhere() ? crossModelMomentMismatch(items.getWhere(), itemSource, items.getFrom(), g.getFromUses()) : null;
                if (itemMomentMismatch != null) {
                    throw new org.eclipse.dirigible.components.intent.parser.IntentValidationException(
                            List.of("generates [" + g.getName() + "] items " + itemMomentMismatch));
                }
                e.put("fromItemPerspective", itemSource != null ? itemSource.perspectiveName()
                        : IntentEntities.resolvePerspective(items.getFrom(), compositionParents, model));
                // The source line's own key, so a line the target refuses is reported with the row it came
                // from ("... from EmployeeTimesheet [7]") instead of the target property alone - which of a
                // hundred lines is missing a value is the whole question the caller has (#7069).
                e.put("fromItemPk", itemSource != null ? itemSource.keyField() : IntentEntities.keyFieldName(byName.get(items.getFrom())));
                e.put("fromItemLabelProperty", itemSource != null ? "" : IntentEntities.labelFieldOf(byName.get(items.getFrom())));
                // A document child's FK back to its master is, by convention, the master entity's name.
                e.put("srcFkProperty", IntentNaming.pascalCase(g.getFrom()));
                e.put("toFkProperty", IntentNaming.pascalCase(g.getTo()));
                // childAssignments (not assignments) so a numeric item default renders as BigDecimal -
                // line-item columns (quantity/price/amount) are decimal, and a bare int literal does
                // not convert to the generated BigDecimal field. The item target lives in the SAME
                // model as the header target, so a cross-model header implies a resolvable item.
                // A default naming a TO-ONE RELATION of the item target (a required classifier the map
                // has no source for, e.g. a SalesInvoiceItem's TaxRate) is a foreign-key id, not an
                // amount - it must stay an integer literal, so the relation names are passed alongside.
                CrossModelSupport.TargetInfo itemTarget = uses == null ? null : CrossModelSupport.resolve(context, uses, items.getTo());
                e.put("itemFieldAssignments",
                        childAssignments(items.getMap(), items.getDefaults(), "srcItem",
                                temporalKinds(crossModel ? null : byName.get(items.getTo()), itemTarget),
                                relationKeys(crossModel ? null : byName.get(items.getTo()), itemTarget, model, byName, context)));
                e.put("itemLines", new ArrayList<>());
                // The source-row rule (issue #7091), as the clauses the template layer appends to the
                // Criteria that already selects the source's item rows by their master foreign key - so
                // the rows the rule excludes are never loaded, and a rule of no conditions appends
                // nothing and therefore runs the query this always ran.
                e.put("itemCriteria", ScheduleSupport.conditions(items.getWhere()));
                e.put("itemRefuse", items.hasWhere() && items.hasRefuse() ? items.getRefuse() : "");
                // The mark each consumed source row receives (issue #7956): the template writes the created
                // target's key into it in the run's unit and selects only the rows still unmarked. A
                // cross-model source's item is read off the owner .model, where the parser could not look.
                String itemBackLink = items.hasBackLink() ? IntentNaming.pascalCase(items.getBackLink()) : "";
                if (!itemBackLink.isEmpty() && itemSource != null && itemSource.propertyNames() != null && !itemSource.propertyNames()
                                                                                                                      .contains(
                                                                                                                              itemBackLink)) {
                    throw new org.eclipse.dirigible.components.intent.parser.IntentValidationException(
                            List.of("generates [" + g.getName() + "] items backLink [" + items.getBackLink() + "] is not a property of ["
                                    + items.getFrom() + "], which belongs to model [" + g.getFromUses() + "]"));
                }
                e.put("itemBackLink", itemBackLink);
                if (itemSource == null && items.hasBackLink()) {
                    putLineRelease(e, items, byName.get(items.getFrom()));
                }
            } else if (hasItemLines) {
                // The synthetic lines write into the TARGET document's composition line-items child,
                // resolved automatically (never named in the intent): same-model from this model,
                // cross-model from the owner .model. Its perspective == the header target's (a document
                // renders its items there), so toJavaPerspective/toGenFolder/toPk carry over unchanged;
                // only the item ENTITY name and its per-cell field TYPES are new. Cells are expressions
                // over the loaded `source` master (Calc arithmetic / {} string interpolation / FK copy),
                // the postings item-cell conventions applied to a create-from.
                String itemEntityName;
                Map<String, CellMeta> itemMetas;
                if (crossModel) {
                    CrossModelSupport.ItemsChildInfo child = CrossModelSupport.resolveItemsChild(context, uses, g.getTo());
                    if (!child.resolved()) {
                        throw new org.eclipse.dirigible.components.intent.parser.IntentValidationException(
                                List.of("generates [" + g.getName() + "] declares computed item lines but the cross-model target ["
                                        + g.getTo() + "] (model [" + g.getUses() + "]) has no composition line-items child"));
                    }
                    itemEntityName = child.childEntity();
                    itemMetas = crossModelCellMetas(child);
                } else {
                    EntityIntent itemEntity = compositionChild(byName.get(g.getTo()), model);
                    if (itemEntity == null) {
                        throw new org.eclipse.dirigible.components.intent.parser.IntentValidationException(
                                List.of("generates [" + g.getName() + "] declares computed item lines but the target [" + g.getTo()
                                        + "] has no composition line-items child"));
                    }
                    itemEntityName = itemEntity.getName();
                    itemMetas = localCellMetas(itemEntity);
                }
                e.put("fromItemEntity", "");
                e.put("toItemEntity", itemEntityName);
                e.put("fromItemPerspective", "");
                e.put("fromItemPk", "");
                e.put("srcFkProperty", "");
                e.put("toFkProperty", IntentNaming.pascalCase(g.getTo()));
                e.put("itemFieldAssignments", new ArrayList<>());
                e.put("itemWhere", "");
                e.put("itemRefuse", "");
                e.put("itemBackLink", "");
                // Cell expressions are written over the SOURCE record, so the known-property set comes
                // from wherever the source is defined - locally, or the owner .model for a cross-model
                // source (an unresolved owner yields an empty set, i.e. no local name check).
                java.util.Set<String> knownSourceProperties = crossModelSource
                        ? (sourceInfo != null && sourceInfo.propertyNames() != null ? sourceInfo.propertyNames() : java.util.Set.of())
                        : sourceProperties(source);
                e.put("itemLines", computedItemLines("generates [" + g.getName() + "]", lineRows, itemMetas, knownSourceProperties,
                        (line, field) -> catalogKey(model, context, WrittenTexts.linePath(g.getName(), line, field))));
            } else {
                e.put("fromItemEntity", "");
                e.put("toItemEntity", "");
                e.put("fromItemPerspective", "");
                e.put("fromItemPk", "");
                e.put("srcFkProperty", "");
                e.put("toFkProperty", "");
                e.put("itemFieldAssignments", new ArrayList<>());
                e.put("itemLines", new ArrayList<>());
                e.put("itemWhere", "");
                e.put("itemRefuse", "");
                e.put("itemBackLink", "");
            }
            putRefusalNames(g, e, model, context, projectName, crossModelSource, crossModel);
            if (g.readsReport()) {
                ReportItemsSupport.put(g, e, source, byName, model, projectName);
            }
            if (g.hasReportItems()) {
                // The lines are a report's result rows (#8329), each cell read off the row; the items
                // `defaults` ride the same key as a mirror block's assignments, owner-less literals.
                EntityIntent line = byName.get(items.getTo());
                e.put("itemFieldAssignments", childAssignments(Map.of(), items.getDefaults(), "row", temporalKinds(line, null),
                        relationKeys(line, null, model, byName, context)));
            }
            e.put("hasPrompt", g.hasPrompt());
            e.put("promptFields", promptFields(g, crossModel ? null : byName.get(g.getTo()), target, source,
                    refusalCatalog(model, context, projectName), relation -> promptType(relation, model, byName, context)));
            putLink(g, e, byName, compositionParents, model, target);
            putReversal(g, e, source, byName);
            out.add(e);
        }
        return out;
    }

    /**
     * What a refused restart of the trigger's process is translated through (dirigible #9061), onto its
     * glue entry: the intent's model catalog ({@code refusalCatalog}) and the default-language labels
     * of the record's entity and of the process, each beside the catalog key the en-US catalog writes
     * it under ({@code ...LabelKey}).
     */
    private static void putRestartRefusalNames(Map<String, Object> trigger, ProcessIntent process, String entity, IntentModel model,
            IntentGenerationContext context) {
        String contextProject = context == null ? null : context.getProjectName();
        String projectName = contextProject != null && !contextProject.isBlank() ? contextProject : model.getName();
        String catalog = refusalCatalog(model, context, projectName);
        trigger.put("refusalCatalog", catalog);
        putEntityLabel(trigger, "entity", entity, catalog, IntentNaming.upperSnake(modelBaseName(model, context)));
        trigger.put("processLabel", IntentNaming.humanize(process.getName()));
        trigger.put("processLabelKey", catalog + ".processes." + process.getName());
    }

    /**
     * What a create-from's refusals are translated through (dirigible #8646), onto its glue entry: the
     * intent's model catalog ({@code refusalCatalog}), the default-language labels of the source, the
     * target, the source's item entity and the action, each beside the catalog key the en-US catalog
     * writes it under ({@code ...LabelKey}), and the key of an authored {@code items: refuse:}
     * sentence. An entity another model owns has its label in that model's catalog, which this one
     * cannot name: its key stays empty, and the refusal names it by its English label.
     */
    private static void putRefusalNames(GeneratesIntent g, Map<String, Object> e, IntentModel model, IntentGenerationContext context,
            String projectName, boolean crossModelSource, boolean crossModel) {
        String catalog = refusalCatalog(model, context, projectName);
        String tablePrefix = IntentNaming.upperSnake(modelBaseName(model, context));
        e.put("refusalCatalog", catalog);
        putEntityLabel(e, "fromEntity", g.getFrom(), crossModelSource ? null : catalog, tablePrefix);
        putEntityLabel(e, "toEntity", g.getTo(), crossModel ? null : catalog, tablePrefix);
        putEntityLabel(e, "fromItemEntity", String.valueOf(e.get("fromItemEntity")), crossModelSource ? null : catalog, tablePrefix);
        e.put("actionLabel", IntentNaming.customActionLabel(g.getName(), g.getLabel()));
        // Only an action with a button has a label in the catalog (EdmIntentGenerator's
        // customActionLabels); an event-only one is named by its label alone.
        e.put("actionLabelKey", g.hasButton() ? catalog + ".actions." + g.getName() : "");
        // The guard on the source's own values answers with its authored sentence, from the catalog
        // (#8775).
        e.put("whenMessageKey",
                g.hasWhen() && g.hasButton() ? catalog + ".checks." + IntentNaming.generateWhenRefusedKey(g.getName()) : "");
        e.put("itemRefuseKey", String.valueOf(e.get("itemRefuse"))
                                     .isEmpty() ? "" : catalog + ".checks." + IntentNaming.generateItemsRefusedKey(g.getName()));
    }

    private static void putEntityLabel(Map<String, Object> e, String role, String entity, String catalog, String tablePrefix) {
        boolean named = entity != null && !entity.isEmpty();
        e.put(role + "Label", named ? IntentNaming.humanize(entity) : "");
        e.put(role + "LabelKey", named && catalog != null ? catalog + ".t." + tablePrefix + "_" + IntentNaming.upperSnake(entity) : "");
    }

    /**
     * The intent's model catalog, {@code <project>:<model>-model} - the namespace the generated en-US
     * catalog of the {@code .model} is emitted under, the one an action's label is named in too
     * ({@link IntentNaming#customActionTranslationKey}).
     */
    static String refusalCatalog(IntentModel model, IntentGenerationContext context, String projectName) {
        return projectName + ":" + IntentNaming.catalogPrefix(modelBaseName(model, context));
    }

    /**
     * The fully qualified catalog key of one notify block's texts (#8787) -
     * {@code <project>:<model>-model.mail.<site>.<names>} - which the generated code resolves its
     * subject, body and marked-up alternative under, in the language the mail is delivered in.
     */
    private static String mailTextsKey(IntentModel model, IntentGenerationContext context, String site, String... names) {
        return catalogKey(model, context, NotifySupport.mailTextsPath(site, names));
    }

    /**
     * The fully qualified key of a path in the model catalog - {@code <project>:<model>-model.<path>}.
     */
    private static String catalogKey(IntentModel model, IntentGenerationContext context, String path) {
        String contextProject = context == null ? null : context.getProjectName();
        String projectName = contextProject != null && !contextProject.isBlank() ? contextProject : model.getName();
        return refusalCatalog(model, context, projectName) + "." + path;
    }

    /**
     * The language a notify block is delivered in (#8787), or {@code null} - the drop reported - when
     * the {@code languageFrom:} of a block without an attachment does not resolve: a mail must not go
     * out in a language its author did not choose. A block with an attachment is delivered in the
     * attachment's language, which the attachment resolves and reports itself.
     */
    private static NotifySupport.Language messageLanguage(NotificationIntent notify, EntityIntent entity, IntentModel model,
            Map<String, EntityIntent> byName, Map<String, String> compositionParents, IntentGenerationContext context, String subject) {
        try {
            return NotifySupport.messageLanguage(notify, entity, byName, compositionParents, crossModelLookup(model, context));
        } catch (IllegalArgumentException ex) {
            reportDroppedGlue(context, subject + " " + ex.getMessage() + " - the mail was NOT generated");
            return null;
        }
    }

    /**
     * The model's base name: {@link IntentNaming#baseName} where a context carries the model, else its
     * own name.
     */
    private static String modelBaseName(IntentModel model, IntentGenerationContext context) {
        if (context != null && context.getModel() != null) {
            return IntentNaming.baseName(context);
        }
        return model.getName() == null || model.getName()
                                               .isBlank() ? "intent" : model.getName();
    }

    /**
     * Whether the source declares a warning gated on the status this create-from's button writes
     * (#9050) - the warnings its click asks before it creates anything.
     */
    private static boolean hasGatedSourceWarning(GeneratesIntent g, EntityIntent source) {
        if (!g.hasButton() || g.getSourceStatus() == null || source == null || source.getChecks() == null) {
            return false;
        }
        for (org.eclipse.dirigible.components.intent.model.CheckIntent check : source.getChecks()) {
            if (check.isWarning() && g.getSourceStatus()
                                      .equals(check.getStatus())) {
                return true;
            }
        }
        return false;
    }

    /**
     * The guard of a create-from on the source's own values (issue #7992), onto its glue entry: the
     * {@code when:} terms re-owned onto the {@code source} local the click reads under its row lock,
     * and the authored refusal. Emitted only where the parser admits the guard - a local source and a
     * button to click - so a {@code .glue} written before the keys existed renders exactly the
     * create-from it always had.
     *
     * @param g the create-from
     * @param e the glue entry being built
     * @param source the source entity, {@code null} for a cross-model one
     * @param byName the local entities by name
     */
    private static void putWhenGuard(GeneratesIntent g, Map<String, Object> e, EntityIntent source, Map<String, EntityIntent> byName) {
        List<Map<String, Object>> terms = g.hasWhen() && g.hasButton() ? GeneratesGuardSupport.whenTerms(g, source, byName) : null;
        e.put("hasWhenGuard", terms != null);
        e.put("whenGuardTerms", terms == null ? new ArrayList<>() : terms);
        e.put("whenMessage", terms == null ? "" : g.getWhenMessage());
    }

    /**
     * The half of a create-from only a declared reversal has (issue #7886), onto its glue entry: the
     * declared amounts copied NEGATED (a line keeps its side - red storno), the refusals decided over
     * the original under a row lock, and the back-link written on the original once the twin exists. An
     * authored create-from carries none of it, and neither does a {@code .glue} written before the keys
     * existed - the template gates every part on its boolean.
     *
     * @param g the create-from, possibly expanded from a {@code reversals:} entry
     * @param e the glue entry being built
     * @param source the reversed entity (a reversal is always local)
     * @param byName the local entities by name
     */
    private static void putReversal(GeneratesIntent g, Map<String, Object> e, EntityIntent source, Map<String, EntityIntent> byName) {
        ReversalIntent reversal = g.getReversal();
        if (reversal == null) {
            e.put("hasRefusals", false);
            e.put("hasBackLink", false);
            e.put("backLinkProperty", "");
            e.put("refusals", new ArrayList<>());
            return;
        }
        java.util.Set<String> negated = new java.util.HashSet<>();
        for (String name : reversal.getNegate()) {
            negated.add(IntentNaming.pascalCase(name));
        }
        negate(e, "fieldAssignments", negated, "source");
        negate(e, "itemFieldAssignments", negated, "srcItem");
        List<Map<String, Object>> refusals = new ArrayList<>();
        int index = 0;
        for (ReversalRefusalIntent refusal : reversal.getRefuse()) {
            List<Map<String, Object>> terms = new ArrayList<>();
            // The terms read the record being written ("entity"); here that record is the loaded original.
            for (Map<String, Object> term : CheckSupport.conditionTerms(source, byName, refusal.getWhen())) {
                Map<String, Object> onSource = new LinkedHashMap<>(term);
                onSource.put("owner", "source");
                terms.add(onSource);
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("terms", terms);
            entry.put("message", refusal.getMessage());
            // Its catalog entry (#8775), the key the .model writes the sentence under.
            entry.put("messageKey", IntentNaming.generateReversalRefusedKey(g.getName(), index++));
            refusals.add(entry);
        }
        e.put("hasRefusals", !refusals.isEmpty());
        e.put("refusals", refusals);
        boolean backLink = reversal.getBackLink() != null && !reversal.getBackLink()
                                                                      .isBlank();
        e.put("hasBackLink", backLink);
        e.put("backLinkProperty", backLink ? IntentNaming.pascalCase(reversal.getBackLink()) : "");
    }

    /**
     * Replaces the copy of every negated property in the named assignments with its null-safe negation.
     */
    @SuppressWarnings("unchecked")
    private static void negate(Map<String, Object> e, String key, java.util.Set<String> negated, String owner) {
        for (Map<String, Object> assignment : (List<Map<String, Object>>) e.get(key)) {
            String property = String.valueOf(assignment.get("targetProp"));
            if (negated.contains(property)) {
                assignment.put("reading", Readings.negate(owner, property));
            }
        }
    }

    /**
     * The event half of a create-from (issues #6711, #6800), pre-rendered onto its glue entry: the
     * topic suffix the listener binds to (an {@code onCreate} the source's bare create topic, an
     * {@code onTransition} its {@code -transitioned} topic, an {@code onPhase} the declared phase's
     * topic, a step binding the step-scoped topic the generated emitter publishes to), the optional
     * status guard as a property/value pair evaluated against the event's payload (#8510), the
     * cardinality, and the back-reference.
     *
     * <p>
     * The back-reference is DERIVED from the {@code map} entry that copies the source's primary key
     * rather than declared a second time: the mapping already says which target property points back at
     * the source, and two ways to say it could only drift. A missing one fails loudly here because
     * without it the create-from has no way to recognize its own output (under {@code mode: once} an
     * event redelivery would mint a duplicate document; under {@code mode: append} the appended row
     * would not say what it is about) - the parser catches the local case earlier, with the fix in the
     * message.
     *
     * @param g the create-from
     * @param e the glue entry being built
     * @param fromPk the source's primary-key property name
     */
    private static void putGeneratesEvent(GeneratesIntent g, Map<String, Object> e, String fromPk, EntityIntent source,
            IntentGenerationContext context) {
        e.put("hasEvent", g.isEventDriven());
        if (!g.isEventDriven()) {
            e.put("isCreate", false);
            e.put("isStep", false);
            e.put("topicSuffix", "");
            e.put("appendMode", false);
            e.put("guardProperty", "");
            e.put("guardValue", "");
            e.put("guardCondition", "");
            // A BUTTON create-from may declare the reopen too (#7647), and GenerateReopen reads the source
            // back through this property in both shapes - left empty here it rendered `target.` (#7985).
            e.put("backRefProperty", g.hasReopen() ? backReference(g, fromPk) : "");
            return;
        }
        boolean isCreate = g.getEvent()
                            .get("onCreate") != null;
        e.put("isCreate", isCreate);
        StepEventSupport.Binding step = StepEventSupport.binding(g.getEvent());
        e.put("isStep", step != null);
        e.put("stepProcess", step == null ? "" : step.process());
        e.put("stepName", step == null ? "" : step.step());
        // One resolution for every axis the create-from can bind - the step suffix, a declared phase
        // (#6929), the bare create topic or "-transitioned" - so the listener and the moment's
        // publisher cannot disagree about the channel.
        e.put("topicSuffix", StepEventSupport.topicSuffix(g.getEvent()));
        // The cardinality (#6800): `append` drops the existing-target lookup in the create-from, so
        // every delivery of the event creates a row. It is the absence of a guard, not another guard.
        e.put("appendMode", g.isAppendMode());
        putGeneratesGuard(g, e, source, context);
        e.put("backRefProperty", backReference(g, fromPk));
    }

    /**
     * The source statuses that WITHDRAW an event-driven create-from's source (#8510): its status
     * nomenclature's seeds classified {@code stage: cancelled|void}. The listener judges the moment on
     * the event's payload, so a source moved on before the listener ran is still generated from - but
     * one cancelled or voided since is not, as a posting holds (#8505). A rule whose own moment IS a
     * withdrawal (its {@code when:} names such a status - a credit note minted on cancel) keeps no
     * veto, and neither does a source whose nomenclature classifies no stage. Emitted for event-driven
     * rules only; the template reads an absent key as no veto.
     *
     * @param g the create-from
     * @param e the glue entry being built, its event guard already put
     * @param model the model being generated
     * @param source the local source entity, {@code null} for a cross-model source
     * @param sourceInfo the cross-model source, {@code null} for a local one
     */
    private static void putWithdrawnSource(GeneratesIntent g, Map<String, Object> e, IntentModel model, EntityIntent source,
            CrossModelSupport.TargetInfo sourceInfo) {
        if (!g.isEventDriven()) {
            return;
        }
        String statusProperty = null;
        Map<String, List<Integer>> stages = Map.of();
        if (sourceInfo != null) {
            statusProperty = sourceInfo.statusProperty();
            stages = sourceInfo.statusStages();
        } else {
            RelationIntent status = LifecycleStages.statusRelation(source);
            if (status != null && !status.isCrossModel()) {
                statusProperty = IntentNaming.pascalCase(status.getName());
                stages = LifecycleStages.stagesOf(model, status.getTo());
            }
        }
        List<Integer> withdrawn = new ArrayList<>(stages.getOrDefault(LifecycleStages.CANCELLED, List.of()));
        withdrawn.addAll(stages.getOrDefault(LifecycleStages.VOID, List.of()));
        String guardValue = String.valueOf(e.get("guardValue"));
        boolean momentIsWithdrawal = guardValue.matches("\\d+") && withdrawn.contains(Integer.valueOf(guardValue));
        boolean vetoes = statusProperty != null && !withdrawn.isEmpty() && !momentIsWithdrawal;
        e.put("withdrawnStatusProperty", vetoes ? statusProperty : "");
        e.put("withdrawnStatusValues", vetoes ? String.join(",", withdrawn.stream()
                                                                          .map(String::valueOf)
                                                                          .toList())
                : "");
    }

    /**
     * What deleting a generated line does to the source row it carries (issue #8977): a row stays
     * consumed only while a line carries it, so the line's delete applies the mark's own
     * {@code whenTargetDeleted} to that one row - {@code nullify} frees it, {@code restrict} refuses
     * the delete - as the document's delete applies it to all of its rows. The line names its row
     * through the items map's copy of the row's key, which the parser requires beside
     * {@code backLink:}. Put only where it applies, so every other descriptor stays as it was: a
     * cascading or kept mark is left to the document's delete.
     *
     * @param e the glue entry being built
     * @param items the create-from's items block, declaring {@code backLink:}
     * @param itemSource the local entity the rows belong to
     */
    private static void putLineRelease(Map<String, Object> e, GeneratesItemsIntent items, EntityIntent itemSource) {
        String rule = itemSource.getRelations()
                                .stream()
                                .filter(relation -> items.getBackLink()
                                                         .equals(relation.getName()))
                                .map(RelationIntent::getTargetDeleteRule)
                                .findFirst()
                                .orElse("keep");
        String rowKey = IntentEntities.keyFieldName(itemSource);
        String lineSource = items.getMap()
                                 .entrySet()
                                 .stream()
                                 .filter(mapping -> rowKey.equals(IntentNaming.pascalCase(mapping.getValue())))
                                 .map(mapping -> IntentNaming.pascalCase(mapping.getKey()))
                                 .findFirst()
                                 .orElse("");
        if (lineSource.isEmpty() || !("nullify".equals(rule) || "restrict".equals(rule))) {
            return;
        }
        e.put("itemLineSource", lineSource);
        e.put("itemLineRelease", rule);
    }

    /**
     * The target property the {@code map} copies the source's primary key onto, refused when there is
     * none - an event-driven create-from guards on it and a reopen finds its source through it.
     */
    private static String backReference(GeneratesIntent g, String fromPk) {
        String backReference = "";
        for (Map.Entry<String, String> mapping : g.getMap()
                                                  .entrySet()) {
            if (fromPk.equals(IntentNaming.pascalCase(mapping.getValue()))) {
                backReference = IntentNaming.pascalCase(mapping.getKey());
            }
        }
        if (backReference.isEmpty()) {
            throw new org.eclipse.dirigible.components.intent.parser.IntentValidationException(
                    List.of("generates [" + g.getName() + "] " + (g.isEventDriven() ? "is event-driven" : "declares sourceStatusOnRetire")
                            + " but its map copies no source key onto a back-reference: add the target's to-one back to [" + g.getFrom()
                            + "] to the map (the source's [" + fromPk + "] as its value) - "
                            + (g.isEventDriven() ? "it is the at-most-once guard against an event redelivery"
                                    : "the reopen reaches the source it returns through it")));
        }
        return backReference;
    }

    /** One entry of a `when` guard: the numeric status comparison, or a string-field comparison. */
    private static final java.util.regex.Pattern WHEN_STATUS_TERM = java.util.regex.Pattern.compile("\\s*(\\w+)\\s*==\\s*(\\d+)\\s*");
    private static final java.util.regex.Pattern WHEN_STRING_TERM =
            java.util.regex.Pattern.compile("\\s*(\\w+)\\s*(==|!=)\\s*(?:'([^']*)'|\"([^\"]*)\"|([A-Za-z_][A-Za-z0-9_\\-]*))\\s*");

    /**
     * The event guard, rendered for the listener template (dirigible #6957). A scalar {@code when} is
     * the status comparison it always was; a LIST is an implicit AND of one status comparison plus
     * comparisons against the source's own string fields - which is how a consumer binds to one of two
     * paths that converge on a single status (the automatic route stamped by a lookup's {@code
     * outcome:} trace field versus the manual one).
     *
     * <p>
     * Emits {@code guardCondition} - the complete Java condition over a {@code source} local, which the
     * listener binds to the event's payload (#8510) - and keeps
     * {@code guardProperty}/{@code guardValue} (the status term) for the javadoc line and older
     * templates. A string term against a field the developer can edit gets an actionable warning (never
     * a refusal): a guard on an editable field means a UI edit silently changes which automations fire,
     * and the fix - {@code readOnly: true} on the trace field - is one line.
     */
    private static void putGeneratesGuard(GeneratesIntent g, Map<String, Object> e, EntityIntent source, IntentGenerationContext context) {
        String guardProperty = "";
        String guardValue = "";
        List<String> conditions = new ArrayList<>();
        Object whenValue = g.getEvent()
                            .get("when");
        List<?> terms = whenValue instanceof List<?> list ? list : whenValue == null ? List.of() : List.of(whenValue);
        for (Object term : terms) {
            java.util.regex.Matcher status = WHEN_STATUS_TERM.matcher(String.valueOf(term));
            if (status.matches()) {
                String property = IntentNaming.pascalCase(status.group(1));
                if (guardProperty.isEmpty()) {
                    guardProperty = property;
                    guardValue = status.group(2);
                }
                conditions.add("source." + property + " != null && source." + property + " == " + status.group(2));
                continue;
            }
            java.util.regex.Matcher text = WHEN_STRING_TERM.matcher(String.valueOf(term));
            if (!text.matches()) {
                continue; // parser already reported it
            }
            String property = IntentNaming.pascalCase(text.group(1));
            String literal = text.group(3) != null ? text.group(3) : text.group(4) != null ? text.group(4) : text.group(5);
            String equals = "java.util.Objects.equals(source." + property + ", " + NotificationSupport.quote(literal) + ")";
            conditions.add("==".equals(text.group(2)) ? equals : "!" + equals);
            warnIfGuardFieldIsEditable(g, text.group(1), source, context);
        }
        e.put("guardProperty", guardProperty);
        e.put("guardValue", guardValue);
        e.put("guardCondition", String.join(" && ", conditions));
    }

    /**
     * A string guard reads a trace the PLATFORM wrote (a lookup's {@code outcome:}); one the user can
     * edit turns "how did this record get here" into "what does the field say today". Actionable, not
     * fatal: {@code readOnly: true} on the field is the one-line fix.
     */
    private static void warnIfGuardFieldIsEditable(GeneratesIntent g, String fieldName, EntityIntent source,
            IntentGenerationContext context) {
        if (source == null || context == null) {
            return;
        }
        for (FieldIntent field : source.getFields()) {
            if (fieldName.equalsIgnoreCase(field.getName()) && !field.isReadOnly()) {
                String warning = "generates [" + g.getName() + "] event when guards [" + field.getName() + "] of [" + source.getName()
                        + "], which is not readOnly - a user edit of that field silently changes whether this rule fires;"
                        + " mark it `readOnly: true` so only the platform (a lookup's outcome:) writes it";
                LOGGER.warn(LoggedValue.of(warning));
                context.addIssue(warning);
            }
        }
    }

    /**
     * The state half of the at-most-once guard (issue #6814): which of the target's statuses mean the
     * document that already back-references the source no longer counts, so a replacement may be
     * minted.
     *
     * <p>
     * The guard as first shipped asked existence only - "is there a target for this source?" - and a
     * voided or cancelled target answers yes forever: it keeps existing and keeps back-referencing the
     * source, so the source's one-shot slot was consumed at the first creation and nothing that later
     * happened to the target released it. "Void and reissue" - an ordinary business flow - was
     * inexpressible for an event-driven create-from.
     *
     * <p>
     * What a status MEANS is already declared once, where the nomenclature is seeded: the
     * {@code stage:} classification (see {@link LifecycleStages}) the report scope resolves through. A
     * target whose status is classified {@code cancelled} or {@code void} is retired, and the guard
     * steps over it; {@code draft} and {@code live} ones still block, so a redelivered event keeps
     * finding the document it created. Reusing the classification rather than adding a second way to
     * say it is deliberate - two vocabularies for "this row no longer counts" could only drift.
     *
     * <p>
     * Nothing is emitted when the create-from appends (there is no guard to make state-aware) or when
     * the target carries no lifecycle at all (there is no state to read). A cross-model target's seeds
     * live in its owner model, which publishes their classification on the status property of its
     * {@code .model} ({@code statusStages}, #8243) - read here exactly as the local one is (#7954). A
     * target that DOES carry a lifecycle whose nomenclature nobody classified gets the warning - that
     * combination is the silent one, where the guard looks state-aware and is not - and a reopen of a
     * cross-model target that cannot be recognised as retired is refused, the parser having had no
     * owner model to refuse it against.
     *
     * <p>
     * The SAME resolution also drives the declared reopen (issue #6868), which reads the classification
     * from the other end: the guard asks whether the target that already exists is retired, the reopen
     * listener asks whether the transition it just saw is what retired it. Emitting both from one
     * resolution is what stops them disagreeing about what "retired" means - and the reason the reopen
     * introduces no vocabulary of its own to say it.
     *
     * @param g the create-from
     * @param e the glue entry being built
     * @param model the model being generated
     * @param target the local target entity, {@code null} for a cross-model target
     * @param crossModelTarget the cross-model target as its owner's {@code .model} describes it,
     *        {@code null} for a local one
     * @param context the generation context collecting the warnings, may be {@code null}
     */
    private static void putSupersededTarget(GeneratesIntent g, Map<String, Object> e, IntentModel model, EntityIntent target,
            CrossModelSupport.TargetInfo crossModelTarget, IntentGenerationContext context) {
        e.put("hasRetiredStatus", false);
        e.put("retiredStatusProperty", "");
        e.put("retiredStatusCondition", "");
        e.put("hasReopen", false);
        e.put("reopenStatusValue", "");
        e.put("reopenRetiredCondition", "");
        // An appending create-from (issue #6800) keeps no guard at all, so there is nothing for a
        // retired target to release - and warning about an unclassified nomenclature there would be
        // noise about a guard that does not exist. A reopen is refused on that shape by the parser, so
        // there is nothing to emit for it here either.
        if (g.isAppendMode()) {
            return;
        }
        // The at-most-once guard and its stage-aware step-over belong to the EVENT trigger. A button
        // create-from has neither - but it may still declare the reopen (#7647): its completion hook
        // flips the source off the status the button is offered from, and the implied fromStatus deny
        // (#7068) then refuses the second click, so the source is as stuck as a guarded one and the
        // declared inverse is the same move back. Only the reopen half is emitted for that shape.
        boolean guarded = g.isEventDriven();
        if (!guarded && !g.hasReopen()) {
            return; // a plain button create-from: no guard to make stage-aware, no reopen to emit
        }
        String property;
        String nomenclature;
        Map<String, List<Integer>> stages;
        if (crossModelTarget != null) {
            property = crossModelTarget.statusProperty();
            if (property == null) {
                if (g.hasReopen()) {
                    throw new org.eclipse.dirigible.components.intent.parser.IntentValidationException(List.of("generates [" + g.getName()
                            + "] declares sourceStatusOnRetire but its cross-model target [" + g.getTo() + "] (model [" + g.getUses()
                            + "]) declares no function: EntityStatus relation in its owner's .model - it can never be"
                            + " retired, so the reopen could never fire"));
                }
                return;
            }
            // The owner's nomenclature, in the `model:Entity` form a cross-model reference is written in.
            nomenclature = g.getUses() + ":" + crossModelTarget.propertyRelations()
                                                               .getOrDefault(property, property);
            stages = crossModelTarget.statusStages();
        } else {
            RelationIntent status = LifecycleStages.statusRelation(target);
            if (status == null || status.getTo() == null) {
                return;
            }
            property = IntentNaming.pascalCase(status.getName());
            nomenclature = status.getTo();
            stages = status.isCrossModel() ? Map.of() : LifecycleStages.stagesOf(model, status.getTo());
        }
        List<Integer> retired = new ArrayList<>(stages.getOrDefault(LifecycleStages.CANCELLED, List.of()));
        retired.addAll(stages.getOrDefault(LifecycleStages.VOID, List.of()));
        if (retired.isEmpty() && crossModelTarget != null && g.hasReopen()) {
            throw new org.eclipse.dirigible.components.intent.parser.IntentValidationException(
                    List.of("generates [" + g.getName() + "] declares sourceStatusOnRetire but no seed row of [" + nomenclature
                            + "] is classified `stage: cancelled` or `stage: void` - that classification is what makes a [" + g.getTo()
                            + "] retired; classify those seed rows with `stage:` in model [" + g.getUses() + "] and generate it first"));
        }
        if (retired.isEmpty()) {
            String warning = "generates [" + g.getName() + "] " + (guarded ? "is event-driven" : "declares sourceStatusOnRetire")
                    + " and its target [" + g.getTo() + "] carries a lifecycle status [" + property + "], but no seed row of ["
                    + nomenclature + "] is classified with `stage:` - "
                    + (guarded
                            ? "the at-most-once guard can only ask whether a [" + g.getTo()
                                    + "] exists, so a cancelled or voided one blocks its replacement forever."
                            : "nothing here can tell a retired [" + g.getTo() + "] from a live one, so the source is never returned.")
                    + " Classify the seed rows of [" + nomenclature
                    + "] with `stage:` (draft/live/cancelled/void) so a retired target can be superseded.";
            LOGGER.warn(LoggedValue.of(warning));
            if (context != null) {
                context.addIssue(warning);
            }
            return;
        }
        e.put("hasRetiredStatus", guarded);
        e.put("retiredStatusProperty", property);
        // Rendered against the template's loop variable: a retired candidate is stepped over, the first
        // one that is not is this source's document.
        e.put("retiredStatusCondition", retiredCondition("candidate", property, retired));
        // The declared reopen (issue #6868) reads the SAME classification from the other end: the guard
        // asks "is the document that exists retired?", the reopen listener asks "did this transition
        // retire it?". One resolution, so the two can never disagree about what retired means - which
        // is the whole reason the reopen adds no vocabulary of its own for it.
        if (!g.hasReopen()) {
            return;
        }
        e.put("hasReopen", true);
        e.put("reopenStatusValue", String.valueOf(g.getSourceStatusOnRetire()));
        e.put("reopenRetiredCondition", retiredCondition("target", property, retired));
    }

    /**
     * The retiring-status test as a Java disjunction over a named local - {@code cancelled} and
     * {@code void} ids in seed order.
     *
     * @param local the Java local the status is read off
     * @param property the status FK property
     * @param retired the retiring seed ids
     * @return the rendered condition
     */
    private static String retiredCondition(String local, String property, List<Integer> retired) {
        StringBuilder condition = new StringBuilder();
        for (Integer id : retired) {
            if (condition.length() > 0) {
                condition.append(" || ");
            }
            condition.append(local)
                     .append('.')
                     .append(property)
                     .append(" == ")
                     .append(id);
        }
        return condition.toString();
    }

    /**
     * The {@code link:} row of a create-from (issue #7748), pre-rendered onto its glue entry: the link
     * entity and its perspective (a composition child of the source, so the source's model and gen
     * folder), the foreign key set to the source's key, the one set to the created target's key, and
     * each mapped field as a link property / created-target property pair. A cross-model target's
     * mapped properties are checked here against the owner model, which the parser cannot read.
     */
    private static void putLink(GeneratesIntent g, Map<String, Object> e, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, IntentModel model, CrossModelSupport.TargetInfo crossModelTarget) {
        EntityIntent linkEntity = g.hasLink() ? byName.get(g.getLink()
                                                            .getEntity())
                : null;
        e.put("hasLink", linkEntity != null);
        if (linkEntity == null) {
            e.put("linkEntity", "");
            e.put("linkPerspective", "");
            e.put("linkParentFk", "");
            e.put("linkTargetFk", "");
            e.put("linkAssignments", new ArrayList<>());
            return;
        }
        String parentFk = null;
        String targetFk = null;
        for (RelationIntent relation : linkEntity.getRelations()) {
            if (relation.isComposition() && g.getFrom()
                                             .equals(relation.getTo())) {
                parentFk = IntentNaming.pascalCase(relation.getName());
            } else if (g.getTo()
                        .equals(relation.getTo())
                    && (g.getLink()
                         .getRelation() == null || g.getLink()
                                                    .getRelation()
                                                    .equals(relation.getName()))) {
                targetFk = IntentNaming.pascalCase(relation.getName());
            }
        }
        List<Map<String, Object>> assignments = new ArrayList<>();
        List<String> unknown = new ArrayList<>();
        for (Map.Entry<String, String> entry : g.getLink()
                                                .getMap()
                                                .entrySet()) {
            String targetProperty = IntentNaming.pascalCase(entry.getValue());
            if (crossModelTarget != null && crossModelTarget.propertyNames() != null && !crossModelTarget.propertyNames()
                                                                                                         .contains(targetProperty)) {
                unknown.add(entry.getValue());
            }
            Map<String, Object> assignment = new LinkedHashMap<>();
            assignment.put("linkProp", IntentNaming.pascalCase(entry.getKey()));
            assignment.put("targetProp", targetProperty);
            assignments.add(assignment);
        }
        if (!unknown.isEmpty()) {
            throw new org.eclipse.dirigible.components.intent.parser.IntentValidationException(
                    List.of("generates [" + g.getName() + "] link map reads " + unknown + ", which the target [" + g.getTo()
                            + "] of model [" + g.getUses() + "] does not declare"));
        }
        e.put("linkEntity", linkEntity.getName());
        e.put("linkPerspective", IntentEntities.resolvePerspective(linkEntity.getName(), compositionParents, model));
        e.put("linkParentFk", parentFk);
        e.put("linkTargetFk", targetFk);
        e.put("linkAssignments", assignments);
    }

    /**
     * The {@code prompt:} inputs of a generates action (issue #6685), pre-rendered for the template
     * (the expansions convention - the template stays shape-only): per prompted TARGET property its
     * PascalCase name, the required flag, the Java expression converting the posted JSON value (an
     * {@code Object raw} local - Gson delivers numbers as Double, everything else as String/Boolean) to
     * the generated entity field's Java type, and the PascalCase SOURCE property an input left empty
     * defaults to (issue #7748; empty for none). A to-one relation is its target's key, integer or
     * long. A local target was checked by the parser; a cross-model one (issue #7748) is typed - and
     * checked - here, against the owner model.
     */
    private static List<Map<String, Object>> promptFields(GeneratesIntent g, EntityIntent target,
            CrossModelSupport.TargetInfo crossModelTarget, EntityIntent source, String catalog,
            Function<RelationIntent, String> relationType) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (!g.hasPrompt() || (target == null && crossModelTarget == null)) {
            return out;
        }
        List<String> problems = new ArrayList<>();
        for (org.eclipse.dirigible.components.intent.model.PromptFieldIntent p : g.getPrompt()) {
            String field = p.getField();
            if (field == null || field.isBlank()) {
                continue; // parser already reported it
            }
            if (target != null) {
                Map<String, Object> entry = localPromptField(p, target, catalog, relationType);
                if (entry != null) {
                    out.add(entry);
                }
                continue;
            }
            String prop = IntentNaming.pascalCase(field);
            String type = crossModelPromptType(g, field, prop, crossModelTarget, problems);
            if (type == null) {
                continue;
            }
            if (p.hasDefault() && source != null) {
                checkCrossModelPromptDefault(g, p, prop, type, crossModelTarget, source, problems);
            }
            // A cross-model target's labels are in its own model's catalog, which this one cannot name:
            // the input is named by its humanized name.
            String read = "relation".equals(type) ? promptType(crossModelTarget.propertyTypes()
                                                                               .get(prop))
                    : type;
            out.add(promptField(p, prop, read, IntentNaming.humanize(field), ""));
        }
        if (!problems.isEmpty()) {
            throw new org.eclipse.dirigible.components.intent.parser.IntentValidationException(problems);
        }
        return out;
    }

    /**
     * One prompted property of an entity this model declares - a create-from's local target, or the
     * record a transition moves (#7909) - or {@code null} when it names neither a field nor a to-one
     * relation (the parser already reported it). Its label and catalog key are the ones a missing
     * required input is refused with (dirigible #8646).
     */
    private static Map<String, Object> localPromptField(org.eclipse.dirigible.components.intent.model.PromptFieldIntent p,
            EntityIntent entity, String catalog, Function<RelationIntent, String> relationType) {
        FieldIntent field = fieldNamed(entity, p.getField());
        RelationIntent relation = field == null ? toOneRelation(entity, p.getField()) : null;
        if (field == null && relation == null) {
            return null;
        }
        String authored = field != null ? field.getLabel() : relation.getLabel();
        String label = authored != null && !authored.isBlank() ? authored.trim() : IntentNaming.humanize(p.getField());
        String labelKey = catalog + ".t." + IntentNaming.upperSnake(entity.getName()) + "_"
                + IntentNaming.upperSnake(field != null ? field.getName() : relation.getName());
        return promptField(p, IntentNaming.pascalCase(p.getField()), field == null ? relationType.apply(relation) : field.getType(), label,
                labelKey);
    }

    /**
     * The type a prompted to-one relation is read as: {@code long} where the key of its target is one
     * (#9797), {@code relation} - an integer key - otherwise.
     */
    private static String promptType(RelationIntent relation, IntentModel model, Map<String, EntityIntent> byName,
            IntentGenerationContext context) {
        return promptType(CrossModelSupport.keySqlType(relation, model, byName, context));
    }

    /** The type a relation input is read as, by the SQL type of its target's key. */
    private static String promptType(String keySqlType) {
        return "BIGINT".equals(keySqlType) ? "long" : "relation";
    }

    private static Map<String, Object> promptField(org.eclipse.dirigible.components.intent.model.PromptFieldIntent p, String prop,
            String type, String label, String labelKey) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("prop", prop);
        entry.put("required", p.isRequired());
        // The conversion of the posted value to the field's type, as a reading (issue #7425).
        entry.put("reading", Readings.convert(type));
        entry.put("defaultProp", p.hasDefault() ? IntentNaming.pascalCase(p.getDefaultFrom()) : "");
        entry.put("label", label);
        entry.put("labelKey", labelKey);
        return entry;
    }

    /**
     * The intent type of a cross-model target's prompted property, read off the owner model: a to-one
     * relation is its key, a field its column's type. Null, with the problem recorded, for a property
     * the target does not declare, a timestamp the dialog cannot collect, or an owner model that is not
     * readable at all - a guessed type would convert the posted value into the wrong Java type.
     */
    private static String crossModelPromptType(GeneratesIntent g, String field, String prop, CrossModelSupport.TargetInfo target,
            List<String> problems) {
        String subject = "generates [" + g.getName() + "] prompt field [" + field + "]";
        if (!target.resolved() || target.propertyTypes() == null) {
            problems.add(
                    subject + " cannot be typed - the model [" + g.getUses() + "] owning the target [" + g.getTo() + "] could not be read");
            return null;
        }
        if (target.propertyRelations() != null && target.propertyRelations()
                                                        .containsKey(prop)) {
            return "relation";
        }
        String dataType = target.propertyTypes()
                                .get(prop);
        if (dataType == null) {
            problems.add(subject + " is not a property of the target [" + g.getTo() + "] of model [" + g.getUses() + "]");
            return null;
        }
        String kind = kindOfJdbcType(dataType);
        if ("timestamp".equals(kind)) {
            problems.add(subject + " has type timestamp, which the prompt dialog does not support yet");
            return null;
        }
        return kind;
    }

    /**
     * A cross-model target's prompt {@code default:} must name a SOURCE property able to hold the
     * value: a field of the same kind, or a to-one relation to the same entity for a prompted relation.
     */
    private static void checkCrossModelPromptDefault(GeneratesIntent g, org.eclipse.dirigible.components.intent.model.PromptFieldIntent p,
            String prop, String type, CrossModelSupport.TargetInfo target, EntityIntent source, List<String> problems) {
        String subject = "generates [" + g.getName() + "] prompt field [" + p.getField() + "] defaults to [" + p.getDefaultFrom() + "]";
        FieldIntent sourceField = fieldNamed(source, p.getDefaultFrom());
        RelationIntent sourceRelation = toOneRelation(source, p.getDefaultFrom());
        if ("relation".equals(type)) {
            String related = target.propertyRelations()
                                   .get(prop);
            if (sourceRelation == null || !related.equals(sourceRelation.getTo())) {
                problems.add(subject + ", which is not a to-one relation of the source [" + source.getName() + "] to [" + related + "]");
            }
        } else if (sourceField == null
                || !kindOfIntentType(sourceField.getType() == null ? "string" : sourceField.getType()).equals(type)) {
            problems.add(subject + ", which is not a field of the source [" + source.getName() + "] of the target's type [" + type + "]");
        }
    }

    /**
     * Transitions: one entry per {@code transitions} declaration - the guarded on-demand status flip.
     * The Velocity template contains no expression logic: the allowed-statuses check is a Java boolean
     * expression over an {@code int currentStatus} local, and the optional {@code when} guard travels
     * as a reading (issue #7425) the template layer renders into an SDK {@code Calc} comparison over
     * the loaded {@code source} entity (Calc semantics: a null field reads as 0 - identical to
     * calculated fields).
     */
    private static List<Map<String, Object>> buildTransitions(IntentModel model, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, IntentSettings settings, IntentGenerationContext context) {
        List<Map<String, Object>> out = new ArrayList<>();
        PermissionSupport.Gates gates = PermissionSupport.gates(model, settings);
        String contextProject = context == null ? null : context.getProjectName();
        String projectName = contextProject != null && !contextProject.isBlank() ? contextProject : model.getName();
        for (org.eclipse.dirigible.components.intent.model.TransitionIntent t : model.getTransitions()) {
            if (t.getName() == null || t.getName()
                                        .isBlank()
                    || t.getForEntity() == null || t.getSetStatus() == null || t.getFrom() == null || t.getFrom()
                                                                                                       .isEmpty()) {
                continue; // parser already reported the malformed declaration
            }
            EntityIntent entity = byName.get(t.getForEntity());
            if (entity == null) {
                continue; // parser already reported the bad reference
            }
            if (!settings.shouldGenerate("transitions", t.getName())) {
                LOGGER.info("Settings opt-out: keeping existing controller for transition [{}] (not generated)",
                        LoggedValue.of(t.getName()));
                continue;
            }
            String statusProperty = entityStatusProperty(entity);
            if (statusProperty.isEmpty()) {
                continue; // parser already reported the missing EntityStatus relation
            }
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("name", t.getName());
            e.put("className", IntentNaming.pascalIdentifier(t.getName()));
            e.put("entity", t.getForEntity());
            e.put("perspective", IntentEntities.resolvePerspective(t.getForEntity(), compositionParents, model));
            // The record's own PK: its notify reads the record again, in the language the mail is
            // delivered in (#9663), and a fan-out selects its rows by it.
            e.put("recordKeyProperty", IntentEntities.keyFieldName(entity));
            IntentEntities.putLongKey(e, "recordKeyType", IntentEntities.keySqlType(entity));
            e.put("statusProperty", statusProperty);
            e.put("setStatus", String.valueOf(t.getSetStatus()));
            // The role gate of the click (issue #7913): the flip writes the record, so its caller must hold
            // the record's WRITE gate - the roles its generated controller demands for the same write.
            e.put("writeRoles", createFromWriteGate(t.getForEntity(), null, null, gates, projectName, compositionParents));
            // The record is answered as its controller answers it: stripped of what it withholds from the
            // caller. Recorded only when it withholds something, so an entity without a visibleTo: field
            // generates what it always did.
            if (IntentEntities.withholdsReads(entity)) {
                e.put("withholdsReads", true);
            }
            List<String> terms = new ArrayList<>();
            List<String> fromIds = new ArrayList<>();
            for (Integer from : t.getFrom()) {
                terms.add("currentStatus == " + from);
                fromIds.add(String.valueOf(from));
            }
            e.put("allowedExpr", String.join(" || ", terms));
            e.put("fromStatuses", String.join(", ", fromIds));
            Map<String, Object> guardReading = Map.of();
            String guardText = "";
            if (t.getWhen() != null && !t.getWhen()
                                         .isBlank()) {
                java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("\\s*(\\w+)\\s*(==|!=)\\s*(-?\\d+(?:\\.\\d+)?)\\s*")
                                                                         .matcher(t.getWhen());
                if (matcher.matches()) {
                    // Calc reads the field with the calculated-field semantics (null -> 0); compareTo
                    // keeps the comparison exact for decimals.
                    guardReading = Readings.calcCompare("source", IntentNaming.pascalCase(matcher.group(1)), "==".equals(matcher.group(2)),
                            matcher.group(3));
                    guardText = t.getWhen()
                                 .trim();
                }
            }
            e.put("guardReading", guardReading);
            e.put("guardText", guardText);
            // What its refusals are translated through (#8775): the model catalog, the button's label and
            // the entity's, as a create-from's are.
            String catalog = refusalCatalog(model, context, projectName);
            e.put("refusalCatalog", catalog);
            e.put("actionLabel", IntentNaming.customActionLabel(t.getName(), t.getLabel()));
            e.put("actionLabelKey", catalog + ".actions." + t.getName());
            putEntityLabel(e, "entity", t.getForEntity(), catalog, IntentNaming.upperSnake(modelBaseName(model, context)));
            // Optional outbound mail after the flip commits ("on Void, mail the counterparty"),
            // resolved against the transitioned record - the same notify block a schedule or a
            // process step authors. Fail-soft in the generated controller: the flip is the contract.
            e.putAll(notifyFields(t.getNotify(), entity, model, byName, compositionParents, context,
                    "Transition [" + t.getName() + "] notify", mailTextsKey(model, context, NotifySupport.MAIL_TRANSITIONS, t.getName())));
            if (t.hasPrompt()) {
                // The record's own inputs (#7909), written with the status: converted and refused exactly as
                // a create-from's prompt is, in the model catalog's language.
                List<Map<String, Object>> prompted = new ArrayList<>();
                for (org.eclipse.dirigible.components.intent.model.PromptFieldIntent p : t.getPrompt()) {
                    Map<String, Object> field = p.getField() == null ? null
                            : localPromptField(p, entity, catalog, relation -> promptType(relation, model, byName, context));
                    if (field != null) {
                        prompted.add(field);
                    }
                }
                e.put("promptFields", prompted);
            }
            List<Map<String, Object>> tools = ToolSupport.transitionTools(t.getName(), model);
            if (!tools.isEmpty()) {
                // The move is offered to assistants (intent `tools:` with `action:`, #9353): a call of the
                // tool is a proposal the person confirms in the application, and only the confirmation
                // reaches this controller. Each input the move asks for is an argument, in the JSON type
                // its answer is posted in.
                List<Map<String, Object>> inputs = new ArrayList<>();
                for (org.eclipse.dirigible.components.intent.model.PromptFieldIntent p : t.getPrompt()) {
                    FieldIntent field = p.getField() == null ? null : fieldNamed(entity, p.getField());
                    RelationIntent relation = field == null && p.getField() != null ? toOneRelation(entity, p.getField()) : null;
                    if (field == null && relation == null) {
                        continue;
                    }
                    Map<String, Object> input = new LinkedHashMap<>();
                    input.put("prop", IntentNaming.pascalCase(p.getField()));
                    input.put("type", field == null ? promptType(relation, model, byName, context) : field.getType());
                    if (relation != null) {
                        putReviewLabel(input, relation, model, byName, compositionParents, gates, projectName, context);
                    }
                    inputs.add(input);
                }
                String recordLabel = IntentEntities.viewLabelFieldOf(entity, null);
                tools.forEach(tool -> {
                    tool.put("inputs", inputs);
                    if (!recordLabel.isEmpty()) {
                        tool.put("recordLabel", recordLabel);
                    }
                });
                e.put("tools", tools);
            }
            if (t.stampsNumber()) {
                // The move issues the document (#8493): its stampOn: issue number is drawn and written
                // with the status, as the NumberStamp delegate draws it at a process's issue step.
                e.put("stampNumbers", NumberingSupport.issueNumbers(entity));
            }
            if (t.isPersonal()) {
                // The owner's run from the personal surface (#8406): scoped to the caller's identity
                // record through the entity's personal relation, as its personal controller is.
                e.put("personal", true);
                putPersonalOwner(e, entity, model, byName, compositionParents, context);
            }
            out.add(e);
        }
        return out;
    }

    /**
     * The {@code notify*} keys of a descriptor whose call site may carry an embedded notify block (a
     * transition, a process step): the pre-rendered recipient / subject / body expressions, the
     * relation loads they need, and the attachment coordinates - or {@code notify: false} and empty
     * strings when no block was authored (or its recipient does not resolve, which is reported and
     * dropped rather than mailing garbage).
     */
    private static Map<String, Object> notifyFields(NotificationIntent notify, EntityIntent entity, IntentModel model,
            Map<String, EntityIntent> byName, Map<String, String> compositionParents, IntentGenerationContext context, String subject,
            String messageKey) {
        Map<String, Object> fields = new LinkedHashMap<>();
        // A fan-out sends one message PER ROW of a related entity, so every path - recipient,
        // placeholders, attached document - resolves against the ROW rather than the record the block
        // hangs on. An unresolvable forEach drops the whole block: mailing the record once instead of
        // each row would be a different message, quietly sent to the wrong party.
        NotifySupport.FanOut fanOut = NotifySupport.fanOut(notify, entity, byName, compositionParents);
        boolean fanOutRequested = notify != null && notify.getForEach() != null && !notify.getForEach()
                                                                                          .isBlank();
        if (fanOutRequested && fanOut == null) {
            reportDroppedGlue(context, subject + " forEach [" + notify.getForEach() + "] is not a declared entity with exactly one to-one"
                    + " relation back to [" + (entity == null ? "?" : entity.getName()) + "] - the mail was NOT generated");
        }
        EntityIntent about = fanOut == null ? entity : byName.get(fanOut.entity());
        // The record the rows hang off stays addressable inside a fan-out, but only through the explicit
        // `record.` placeholder scope - so which of the two entities a path reads is always authored.
        EntityIntent anchor = fanOut == null ? null : entity;
        boolean dropped = fanOutRequested && fanOut == null;
        NotificationSupport.Plan plan = notify == null || dropped ? null
                : NotificationSupport.plan(notify.getTo(), notify.getCc(), notify.getBcc(), notify.getSubject(), notify.getBody(),
                        notify.getHtml(), null, about, anchor, byName, compositionParents, crossModelLookup(model, context), messageKey,
                        model.getSeeds());
        if (notify != null && plan == null && !dropped) {
            reportDroppedGlue(context,
                    subject + " recipient [" + notify.getTo() + "]" + copyRecipients(notify)
                            + " is not a resolvable field or relation.field of [" + (about == null ? "?" : about.getName())
                            + "] - the mail was NOT generated");
        }
        // `attach: recordPrint` attaches the ANCHOR record's document instead of the row's - one
        // document, many recipients - so it is resolved (and later rendered) against the record.
        EntityIntent document = NotifySupport.attachesRecordPrint(notify) && fanOut != null ? entity : about;
        NotifySupport.PrintAttachment attachment =
                plan == null ? null : printAttachment(notify, document, model, byName, compositionParents, context, subject);
        // A report attachment is always scoped by the record the message is ABOUT (the ROW inside a
        // fan-out): its bindings are what make the report this recipient's, so there is no anchor-scoped
        // counterpart the way `recordPrint` is one for a document.
        NotifySupport.ReportAttachment reportAttachment =
                plan == null ? null : reportAttachment(notify, about, model, byName, compositionParents, context, subject);
        NotifySupport.Language messageLanguage =
                plan == null ? null : messageLanguage(notify, about, model, byName, compositionParents, context, subject);
        boolean send = plan != null && messageLanguage != null && (attachment != null || !NotifySupport.attachesPrint(notify))
                && (reportAttachment != null || !NotifySupport.attachesReport(notify));
        fields.put("notify", String.valueOf(send));
        fields.put("notifyRelationLoads", send ? relationLoads(plan, attachment, reportAttachment) : new ArrayList<>());
        fields.put("notifyToExpression", send ? plan.toExpression() : "null");
        fields.put("notifySubjectExpression", send ? plan.subjectExpression() : "\"\"");
        fields.put("notifyBodyExpression", send ? plan.bodyExpression() : "\"\"");
        if (send) {
            putHtmlExpression(fields, "notifyHtmlExpression", plan);
            putCopyExpressions(fields, "notifyCcExpression", "notifyBccExpression", plan);
            // An @var: recipient reads the process instance, so a fan-out's per-row send method needs the
            // execution handed in.
            if (plan.usesVariables()) {
                fields.put("notifyReadsVariables", "true");
            }
        }
        // Whether a per-row message quotes the anchor record - the fan-out templates then hand the
        // loaded record to their send method, and only then (an argument nothing reads is noise).
        fields.put("notifyRecordScoped", String.valueOf(send && fanOut != null && NotifySupport.usesRecordScope(notify)));
        fields.putAll(NotifySupport.fanOutFields(send ? fanOut : null));
        fields.putAll(
                NotifySupport.attachmentFields(send ? attachment : null, send ? reportAttachment : null, send ? messageLanguage : null));
        // The key the print feeder is fed with: the ROW's for `attach: print` (the loop variable is
        // named `entity` in the templates for exactly this reason, so one expression set serves both
        // shapes), the ANCHOR record's for `attach: recordPrint`.
        fields.put("attachKeyProperty", send && attachment != null ? IntentEntities.keyFieldName(document) : "");
        fields.putAll(NotifySupport.deepLinkFields(send ? plan : null, about));
        // Where this delivery attempt is recorded - on the record the message is about, so a fan-out
        // stamps each ROW rather than the record they hang off.
        fields.putAll(NotifySupport.outcomeFields(send ? notify : null, about, compositionParents,
                IntentEntities.settingEntities(byName.values())));
        return fields;
    }

    /**
     * One abort listener per process declaring {@code abortOn}: a {@code MessageHandler} on the trigger
     * entity's {@code -transitioned} topic that matches the abort statuses and correlates the
     * {@code <Process>Abort} message on the record's stamped {@code ProcessId} (fail-soft: no parked
     * instance is a no-op). The interrupting event subprocess the message fires is emitted by the BPMN
     * generator.
     */
    private static List<Map<String, Object>> buildAborts(IntentModel model, IntentSettings settings) {
        List<Map<String, Object>> aborts = new ArrayList<>();
        for (ProcessAbortSupport.Abort abort : ProcessAbortSupport.aborts(model)) {
            if (!settings.shouldGenerate("aborts", abort.process())) {
                LOGGER.info("Settings opt-out: keeping existing handler for abort [{}] (not generated)", LoggedValue.of(abort.process()));
                continue;
            }
            List<String> terms = new ArrayList<>();
            for (Integer status : abort.statuses()) {
                terms.add("entity." + abort.statusProperty() + " != null && entity." + abort.statusProperty() + " == " + status);
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("process", abort.process());
            entry.put("entity", abort.entity());
            entry.put("perspective", abort.perspective());
            entry.put("messageName", abort.messageName());
            entry.put("statusMatchExpression", String.join(" || ", terms));
            aborts.add(entry);
        }
        return aborts;
    }

    /**
     * One delete-abort listener per entity-triggered process: a {@code MessageHandler} on the trigger
     * entity's {@code -deleted} topic that cancels this process's own in-flight instance (read from the
     * deleted row's {@code ProcessIds} stamp) so no Inbox task points at a row that is gone (dirigible
     * #7074). Fail-soft: no stamp or an instance already ended is a no-op.
     */
    private static List<Map<String, Object>> buildDeleteAborts(IntentModel model, IntentSettings settings) {
        List<Map<String, Object>> aborts = new ArrayList<>();
        for (ProcessAbortSupport.DeleteAbort abort : ProcessAbortSupport.deleteAborts(model)) {
            if (!settings.shouldGenerate("deleteAborts", abort.process())) {
                LOGGER.info("Settings opt-out: keeping existing handler for delete abort [{}] (not generated)",
                        LoggedValue.of(abort.process()));
                continue;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("process", abort.process());
            entry.put("entity", abort.entity());
            entry.put("perspective", abort.perspective());
            aborts.add(entry);
        }
        return aborts;
    }

    /** Test hook: build the {@code triggers} glue collection without a repository. */
    static List<Map<String, Object>> buildTriggersForTest(IntentModel model) {
        IntentGenerationContext context =
                new IntentGenerationContext(model, "/" + model.getName(), model.getName(), "workspace", model.getName(), null);
        return buildTriggers(model, IntentEntities.byName(model), IntentEntities.compositionParents(model), IntentSettings.parse("{}"),
                context);
    }

    /** Test hook: build the {@code aborts} glue collection without a repository. */
    static List<Map<String, Object>> buildAbortsForTest(IntentModel model) {
        return buildAborts(model, IntentSettings.parse("{}"));
    }

    /** Test hook: build the {@code deleteAborts} glue collection without a repository. */
    static List<Map<String, Object>> buildDeleteAbortsForTest(IntentModel model) {
        return buildDeleteAborts(model, IntentSettings.parse("{}"));
    }

    /** Test hook: build the {@code setters} glue collection without a repository. */
    static List<Map<String, Object>> buildSettersForTest(IntentModel model) {
        return buildSetters(model, IntentSettings.parse("{}"));
    }

    /** Test hook: build the {@code expansions} glue collection without a repository. */
    static List<Map<String, Object>> buildExpansionsForTest(IntentModel model) {
        return buildExpansions(model, IntentEntities.byName(model), IntentEntities.compositionParents(model),
                IntentSettings.parse("{}")).reconciliations();
    }

    /** Test hook: build the {@code rollups} glue collection without a repository. */
    static List<Map<String, Object>> buildRollupsForTest(IntentModel model) {
        return buildRollupsForTest(model, null);
    }

    /**
     * Test hook: build the {@code rollups} glue collection against a context, so a cross-model child
     * can be resolved against a REAL owner model rather than the naming-convention fallback.
     *
     * @param model the parsed model
     * @param context the generation context (may be null)
     * @return the glue entries
     */
    static List<Map<String, Object>> buildRollupsForTest(IntentModel model, IntentGenerationContext context) {
        return buildRollups(model, IntentEntities.byName(model), IntentEntities.compositionParents(model), IntentSettings.parse("{}"),
                context);
    }

    /**
     * Test hook: build the {@code resolvers} glue collection, optionally against a context so a
     * cross-model {@code relation.field} resolves against a REAL owner model rather than the
     * naming-convention fallback.
     *
     * @param model the parsed model
     * @param context the generation context (may be null)
     * @return the glue entries
     */
    static List<Map<String, Object>> buildResolversForTest(IntentModel model, IntentGenerationContext context) {
        return buildResolvers(model, IntentSettings.parse("{}"), context);
    }

    /** Test hook: build the {@code settlementListeners} glue collection without a repository. */
    static List<Map<String, Object>> buildSettlementListenersForTest(IntentModel model) {
        return buildSettlementListenersForTest(model,
                new IntentGenerationContext(model, "/" + model.getName(), model.getName(), "workspace", model.getName(), null));
    }

    /** Test hook: build the {@code settlementListeners} glue collection against the given context. */
    static List<Map<String, Object>> buildSettlementListenersForTest(IntentModel model, IntentGenerationContext context) {
        return buildSettlementListeners(buildSettlements(model, IntentEntities.byName(model), IntentEntities.compositionParents(model),
                IntentSettings.parse("{}"), context));
    }

    /** Test hook: build the {@code settlementCleanups} glue collection without a repository. */
    static List<Map<String, Object>> buildSettlementCleanupsForTest(IntentModel model) {
        IntentGenerationContext context =
                new IntentGenerationContext(model, "/" + model.getName(), model.getName(), "workspace", model.getName(), null);
        return buildSettlementCleanups(buildSettlements(model, IntentEntities.byName(model), IntentEntities.compositionParents(model),
                IntentSettings.parse("{}"), context));
    }

    /** Test hook: build the {@code taskEnds} glue collection without a repository. */
    static List<Map<String, Object>> buildTaskEndsForTest(IntentModel model) {
        return buildTaskEnds(model, IntentSettings.parse("{}"));
    }

    /** Test hook: build the {@code waits} glue collection without a repository. */
    static List<Map<String, Object>> buildWaitsForTest(IntentModel model) {
        return buildWaits(model, IntentSettings.parse("{}"));
    }

    /** Test hook: build the {@code assignees} glue collection without a repository. */
    static List<Map<String, Object>> buildAssigneesForTest(IntentModel model) {
        return buildAssignees(model, IntentSettings.parse("{}"), null);
    }

    /** Test hook: build the {@code timerLoaders} glue collection without a repository. */
    static List<Map<String, Object>> buildTimerLoadersForTest(IntentModel model) {
        return buildTimerLoaders(model, IntentSettings.parse("{}"));
    }

    /** Test hook: build the {@code transitions} glue collection without a repository. */
    static List<Map<String, Object>> buildTransitionsForTest(IntentModel model) {
        return buildTransitions(model, IntentEntities.byName(model), IntentEntities.compositionParents(model), IntentSettings.parse("{}"),
                null);
    }

    /**
     * Sends: one entry per {@code serviceTask} that declares a {@code notify} block - the step whose
     * work IS to send a message about the process's trigger record, optionally with the record's
     * rendered document attached ({@code attach: print}). Everything is pre-rendered here (the
     * recipient / subject / body expressions, the relation loads, the attachment coordinates); the BPMN
     * generator binds the task to the generated {@code <Process><Step>Send} delegate this drives.
     */
    private static List<Map<String, Object>> buildSends(IntentModel model, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, IntentSettings settings, IntentGenerationContext context) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (NotifySupport.Sender sender : NotifySupport.senders(model)) {
            if (!settings.shouldGenerate("sends", sender.className())) {
                LOGGER.info("Settings opt-out: keeping existing delegate for send [{}] (not generated)",
                        LoggedValue.of(sender.className()));
                continue;
            }
            EntityIntent entity = byName.get(sender.entity());
            Map<String, Object> fields = notifyFields(sender.block(), entity, model, byName, compositionParents, context,
                    "Process [" + sender.process() + "] step [" + sender.step() + "] notify",
                    mailTextsKey(model, context, NotifySupport.MAIL_STEPS, sender.process(), sender.step()));
            if (!"true".equals(fields.get("notify"))) {
                continue; // unresolvable recipient / unrenderable attachment - reported by notifyFields
            }
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("process", sender.process());
            e.put("step", sender.step());
            e.put("className", sender.className());
            e.put("entity", sender.entity());
            e.put("perspective", IntentEntities.resolvePerspective(sender.entity(), compositionParents, model));
            e.put("keyProperty", sender.keyProperty());
            e.put("keyAccessor", sender.keyAccessor());
            // The record's own PK: a fan-out's message reads the record again, in the language the row's
            // mail is delivered in (#9663) - keyProperty names the process variable, not the property.
            e.put("recordKeyProperty", IntentEntities.keyFieldName(entity));
            e.putAll(fields);
            out.add(e);
        }
        return out;
    }

    /** Test hook: build the {@code sends} glue collection without a repository. */
    static List<Map<String, Object>> buildSendsForTest(IntentModel model) {
        return buildSends(model, IntentEntities.byName(model), IntentEntities.compositionParents(model), IntentSettings.parse("{}"), null);
    }

    /** Test hook: build the {@code notifications} glue collection without a repository. */
    static List<Map<String, Object>> buildNotificationsForTest(IntentModel model) {
        return buildNotifications(model, IntentEntities.byName(model), IntentEntities.compositionParents(model), IntentSettings.parse("{}"),
                null);
    }

    /** Test hook: build the {@code integrations} glue collection without a repository. */
    static List<Map<String, Object>> buildIntegrationsForTest(IntentModel model) {
        return buildIntegrations(model, IntentEntities.byName(model), IntentEntities.compositionParents(model), IntentSettings.parse("{}"),
                null);
    }

    /** Test hook: build the {@code stepEvents} glue collection without a repository. */
    static List<Map<String, Object>> buildStepEventsForTest(IntentModel model) {
        return buildStepEvents(model, IntentEntities.compositionParents(model), IntentSettings.parse("{}"));
    }

    /** Test hook: build the {@code inboundMessages} glue collection without a repository. */
    static List<Map<String, Object>> buildInboundMessagesForTest(IntentModel model) {
        return buildInboundMessages(model, IntentEntities.byName(model), IntentEntities.compositionParents(model),
                IntentSettings.parse("{}"), null);
    }

    /** Test hook: build the {@code exports} glue collection without a repository. */
    static List<Map<String, Object>> buildExportsForTest(IntentModel model) {
        return ExportSupport.build(model, IntentEntities.byName(model), IntentEntities.compositionParents(model),
                IntentSettings.parse("{}"), null);
    }

    /** Test hook: build the {@code inboundFiles} glue collection without a repository. */
    static List<Map<String, Object>> buildInboundFilesForTest(IntentModel model) {
        return buildInboundFiles(model, IntentEntities.byName(model), IntentEntities.compositionParents(model), IntentSettings.parse("{}"),
                null);
    }

    /** Test hook: build the {@code outbound} glue collection without a repository. */
    static List<Map<String, Object>> buildOutboundForTest(IntentModel model) {
        return buildOutbound(model, IntentEntities.byName(model), IntentEntities.compositionParents(model), IntentSettings.parse("{}"),
                null);
    }

    /** Test hook: build the {@code inbound} (HTTP webhook) glue collection without a repository. */
    static List<Map<String, Object>> buildInboundForTest(IntentModel model) {
        return buildInbound(model, IntentEntities.byName(model), IntentEntities.compositionParents(model), IntentSettings.parse("{}"),
                null);
    }

    /**
     * Build the {@code posts} glue collection: one descriptor per {@code posts:} rule
     * ({@link org.eclipse.dirigible.components.intent.model.PostIntent}). Each descriptor drives a
     * generated event handler that, on the source document's {@code event:} event, emits mapped rows
     * into the {@code into:} target (per {@code forEach:} line item), idempotently by
     * {@code idempotentBy}. This is the structural glue; the handler template + BPMN/listener wiring is
     * the next stage.
     */
    private static List<Map<String, Object>> buildPosts(IntentModel model, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, IntentGenerationContext context) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (org.eclipse.dirigible.components.intent.model.PostIntent p : model.getPosts()) {
            if (p.getName() == null || p.getName()
                                        .isBlank()
                    || p.getForEntity() == null || p.getInto() == null || p.getEvent() == null) {
                continue; // malformed: name/forEntity/into/event are required
            }
            EntityIntent source = byName.get(p.getForEntity());
            EntityIntent target = byName.get(p.getInto());
            if (source == null || target == null) {
                continue; // bad source/target reference (v1: same-model target)
            }
            // The trigger: `create` (fires on insert, no status guard) or a numeric status seed id
            // (fires on the -transitioned topic, guarded to that status - matches transitions/postings).
            boolean isCreate = "create".equalsIgnoreCase(p.getEvent()
                                                          .trim());
            Integer statusValue = null;
            String statusProperty = "";
            if (!isCreate) {
                try {
                    statusValue = Integer.valueOf(p.getEvent()
                                                   .trim());
                } catch (NumberFormatException nfe) {
                    LOGGER.warn("posts [{}]: event must be `create` or a numeric status seed id, was [{}] - skipped",
                            LoggedValue.of(p.getName()), LoggedValue.of(p.getEvent()));
                    continue;
                }
                statusProperty = entityStatusProperty(source);
                if (statusProperty.isEmpty()) {
                    LOGGER.warn("posts [{}]: source [{}] has no function: EntityStatus relation for a status-triggered post - skipped",
                            LoggedValue.of(p.getName()), LoggedValue.of(p.getForEntity()));
                    continue;
                }
            }
            // Per-item collection: forEach -> the composition child of the source (the entity whose
            // composition relation targets it). Absent -> one row from the source itself.
            String itemsEntity = "";
            String itemsFk = "";
            String itemsPerspective = "";
            boolean perItem = p.getForEach() != null && !p.getForEach()
                                                          .isBlank();
            if (perItem) {
                EntityIntent child = null;
                String fk = null;
                for (EntityIntent candidate : model.getEntities()) {
                    if (p.getForEntity()
                         .equals(compositionParents.get(candidate.getName()))) {
                        for (RelationIntent relation : candidate.getRelations()) {
                            if (relation.isComposition() && p.getForEntity()
                                                             .equals(relation.getTo())) {
                                child = candidate;
                                fk = IntentNaming.pascalCase(relation.getName());
                            }
                        }
                    }
                }
                if (child == null) {
                    LOGGER.warn("posts [{}]: forEach set but [{}] has no composition child - skipped", LoggedValue.of(p.getName()),
                            LoggedValue.of(p.getForEntity()));
                    continue;
                }
                itemsEntity = child.getName();
                itemsFk = fk;
                itemsPerspective = IntentEntities.resolvePerspective(child.getName(), compositionParents, model);
            }

            Map<String, Object> e = new LinkedHashMap<>();
            e.put("name", p.getName());
            e.put("className", IntentNaming.pascalIdentifier(p.getName()));
            e.put("entity", p.getForEntity());
            e.put("sourcePerspective", IntentEntities.resolvePerspective(p.getForEntity(), compositionParents, model));
            e.put("sourceKeyField", IntentEntities.keyFieldName(source));
            e.put("isCreate", isCreate);
            e.put("event", p.getEvent());
            e.put("statusProperty", statusProperty);
            e.put("statusValue", statusValue == null ? "" : String.valueOf(statusValue));
            e.put("perItem", perItem);
            e.put("itemsEntity", itemsEntity);
            e.put("itemsFk", itemsFk);
            e.put("itemsPerspective", itemsPerspective);
            e.put("into", p.getInto());
            e.put("targetPerspective", IntentEntities.resolvePerspective(p.getInto(), compositionParents, model));
            e.put("targetPk", IntentEntities.keyFieldName(target));
            e.put("backRef", p.getIdempotentBy() == null ? "" : IntentNaming.pascalCase(p.getIdempotentBy()));
            e.put("guard", p.getGuard() == null ? "" : p.getGuard());
            // Per-row assignments: target field -> the reading of a value over `source` / `item`.
            List<Map<String, Object>> assigns = new ArrayList<>();
            for (Map.Entry<String, String> f : p.getSet()
                                                .entrySet()) {
                Map<String, Object> pair = new LinkedHashMap<>();
                pair.put("field", IntentNaming.pascalCase(f.getKey()));
                pair.put("reading", PostSetSupport.reading(f.getValue(), PostSetSupport.targetType(target,
                        relation -> CrossModelSupport.keySqlType(relation, model, byName, context), f.getKey())));
                assigns.add(pair);
            }
            e.put("assigns", assigns);
            // The target's period lock (#8772): a row dated in a closed period is refused by the
            // target's repository inside this listener, after the source committed - redelivered
            // against a period that stays closed, and never offered again once it reopens. The same
            // keys a posting carries (#7703, #8755): the handler asks before it writes, and a sweep
            // re-runs the source when the period reopens. A post that writes nothing locked carries
            // none of them, so its descriptor is unchanged.
            putPostingPeriodLock(e, target, byName, compositionParents, model, assigns, "field");
            if (e.containsKey("periodRegisterEntity")) {
                // Where the post HOLDS, as for a posting (#8243): the status it fires on, then every
                // later `live` one - a source issued into a closed period may have moved on by the time
                // the period reopens.
                RelationIntent status = LifecycleStages.statusRelation(source);
                List<Integer> live = status == null || status.isCrossModel() ? List.of()
                        : LifecycleStages.stagesOf(model, status.getTo())
                                         .getOrDefault(LifecycleStages.LIVE, List.of());
                e.put("heldStatusValues",
                        heldStatusValues(statusProperty, statusValue == null ? "" : String.valueOf(statusValue), statusProperty, live));
            }
            out.add(e);
        }
        return out;
    }

    /**
     * The period-reopen sweeps of the {@code posts:} rows (#8772): one per row whose target carries
     * {@code immutableInPeriod} and whose rows back-reference their source - two for a register of this
     * model (its {@code -transitioned} and {@code -updated} channels), one for a register of another
     * model (the topic its model relays a reopening on). A row with no {@code idempotentBy} gets the
     * pre-check but no sweep: nothing would tell an offered source that is already posted from one that
     * is not, and a sweep would book it again on every reopening.
     *
     * @param posts the {@code posts:} descriptors
     * @return the descriptors that also render a sweep, in rule order
     */
    private static List<Map<String, Object>> buildPostReopens(List<Map<String, Object>> posts) {
        List<Map<String, Object>> reopens = new ArrayList<>();
        for (Map<String, Object> post : posts) {
            if (post.get("periodRegisterEntity") == null || String.valueOf(post.get("backRef"))
                                                                  .isEmpty()) {
                continue;
            }
            String className = String.valueOf(post.get("className"));
            if (post.get("periodRegisterModel") != null) {
                reopens.add(reopen(post, className + "PostReopen", ""));
            } else {
                reopens.add(reopen(post, className + "PostReopen", "-transitioned"));
                reopens.add(reopen(post, className + "PostReopenOnUpdate", "-updated"));
            }
        }
        return reopens;
    }

    /** Test hook: the {@code posts:} rows that also render a period-reopen sweep. */
    static List<Map<String, Object>> buildPostReopensForTest(IntentModel model) {
        return buildPostReopens(buildPostsForTest(model));
    }

    /**
     * The reopening relays of this model's period registers (#8755): two per register - one on its
     * {@code -transitioned}, one on its {@code -updated} channel - re-announcing every move of a period
     * into a status that is not closed on {@code PeriodRegisters.reopenedTopic}. A posting of ANOTHER
     * model whose target this register locks cannot name the register's own topics, nor read its typed
     * payload, and cannot {@code uses:} this model back; the relay is what lets its sweep hear the
     * reopening at all.
     *
     * @param model the intent
     * @param compositionParents composition-parent map
     * @return one descriptor per register and channel, in entity order
     */
    private static List<Map<String, Object>> buildPeriodReopenNotices(IntentModel model, Map<String, String> compositionParents) {
        List<Map<String, Object>> notices = new ArrayList<>();
        for (EntityIntent register : model.getEntities()) {
            PeriodIntent period = register.getPeriod();
            RelationIntent status = LifecycleStages.statusRelation(register);
            if (period == null || status == null || period.getStart() == null || period.getEnd() == null) {
                continue; // not a register, or one the parser already refused
            }
            for (String[] channel : new String[][] {{"PeriodReopened", "-transitioned"}, {"PeriodReopenedOnUpdate", "-updated"}}) {
                Map<String, Object> e = new LinkedHashMap<>();
                e.put("name", register.getName());
                e.put("className", IntentNaming.pascalIdentifier(register.getName()) + channel[0]);
                e.put("perspective", IntentEntities.resolvePerspective(register.getName(), compositionParents, model));
                e.put("keyField", IntentEntities.keyFieldName(register));
                e.put("startProperty", IntentNaming.pascalCase(period.getStart()));
                e.put("endProperty", IntentNaming.pascalCase(period.getEnd()));
                e.put("statusProperty", IntentNaming.pascalCase(status.getName()));
                e.put("closedValues", closedStatusIds(period.getClosedWhen()));
                e.put("topicSuffix", channel[1]);
                notices.add(e);
            }
        }
        return notices;
    }

    /** Test hook: the reopening relays of the model's period registers. */
    static List<Map<String, Object>> buildPeriodReopenNoticesForTest(IntentModel model) {
        return buildPeriodReopenNotices(model, IntentEntities.compositionParents(model));
    }

    /** Test hook: build the {@code posts} glue collection without a repository. */
    static List<Map<String, Object>> buildPostsForTest(IntentModel model) {
        return buildPosts(model, IntentEntities.byName(model), IntentEntities.compositionParents(model), null);
    }

    /**
     * Build the {@code aggregates} glue collection: one descriptor per {@code aggregates:} rule
     * ({@link org.eclipse.dirigible.components.intent.model.AggregateIntent}). Each drives a generated
     * handler that maintains a running sum/count of a source entity's field, grouped by its to-one
     * relations, upserted into a separate target entity keyed by that group. Structural glue; the
     * keyed-upsert handler template is the next stage.
     */
    private static List<Map<String, Object>> buildAggregates(IntentModel model, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (org.eclipse.dirigible.components.intent.model.AggregateIntent a : model.getAggregates()) {
            if (a.getName() == null || a.getName()
                                        .isBlank()
                    || a.getOf() == null || a.getInto() == null || a.getField() == null || a.getBy()
                                                                                            .isEmpty()) {
                continue; // malformed: name/of/into/field/by are required
            }
            EntityIntent source = byName.get(a.getOf());
            EntityIntent target = byName.get(a.getInto());
            if (source == null || target == null) {
                continue; // bad source/target reference (v1: same-model)
            }
            String op = a.getOp() == null || a.getOp()
                                              .isBlank() ? "sum"
                                                      : a.getOp()
                                                         .trim()
                                                         .toLowerCase(java.util.Locale.ROOT);
            // The grouping keys must be to-one relations of BOTH the source and the target (the target
            // is keyed by the same FKs). Emit the pascal FK names paired for the key match.
            List<Map<String, String>> keys = new ArrayList<>();
            boolean keysOk = true;
            for (String key : a.getBy()) {
                String fk = IntentNaming.pascalCase(key);
                boolean onSource = source.getRelations()
                                         .stream()
                                         .anyMatch(r -> fk.equals(IntentNaming.pascalCase(r.getName())));
                boolean onTarget = target.getRelations()
                                         .stream()
                                         .anyMatch(r -> fk.equals(IntentNaming.pascalCase(r.getName())));
                if (!onSource || !onTarget) {
                    LOGGER.warn("aggregate [{}]: key [{}] must be a to-one relation of both source [{}] and target [{}] - skipped",
                            LoggedValue.of(a.getName()), LoggedValue.of(key), LoggedValue.of(a.getOf()), LoggedValue.of(a.getInto()));
                    keysOk = false;
                    break;
                }
                Map<String, String> pair = new LinkedHashMap<>();
                pair.put("key", fk);
                keys.add(pair);
            }
            if (!keysOk) {
                continue;
            }
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("name", a.getName());
            e.put("className", IntentNaming.pascalIdentifier(a.getName()));
            e.put("op", op);
            e.put("sourceEntity", a.getOf());
            e.put("sourcePerspective", IntentEntities.resolvePerspective(a.getOf(), compositionParents, model));
            e.put("sourceKeyField", IntentEntities.keyFieldName(source));
            e.put("sumField", a.getSum() == null ? "" : IntentNaming.pascalCase(a.getSum()));
            e.put("keys", keys);
            e.put("targetEntity", a.getInto());
            e.put("targetPerspective", IntentEntities.resolvePerspective(a.getInto(), compositionParents, model));
            e.put("targetPk", IntentEntities.keyFieldName(target));
            e.put("targetField", IntentNaming.pascalCase(a.getField()));
            out.add(e);
        }
        return out;
    }

    /** Test hook: build the {@code aggregates} glue collection without a repository. */
    static List<Map<String, Object>> buildAggregatesForTest(IntentModel model) {
        return buildAggregates(model, IntentEntities.byName(model), IntentEntities.compositionParents(model));
    }

    /**
     * Build the {@code resolves} glue collection: one descriptor per effective-dated register lookup
     * ({@link org.eclipse.dirigible.components.intent.model.ResolveIntent}). Each drives a generated
     * handler that, on the record's create/update event, queries the register by the {@code match} keys
     * and keeps the rows whose validity period covers the record's date - then fills the to-one from
     * the single covering row, or leaves it unset and flags the record when there is none or more than
     * one.
     */
    private static List<Map<String, Object>> buildResolves(IntentModel model, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, IntentSettings settings, IntentGenerationContext context, boolean report) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (org.eclipse.dirigible.components.intent.model.ResolveIntent resolve : model.getResolves()) {
            if (resolve.getName() == null || resolve.getName()
                                                    .isBlank()) {
                continue; // malformed: the parser already reported it
            }
            if (!settings.shouldGenerate("resolves", resolve.getName())) {
                LOGGER.info("Settings opt-out: keeping existing handler for resolve [{}] (not generated)",
                        LoggedValue.of(resolve.getName()));
                continue;
            }
            String kind = EventBinding.kind(resolve.getEvent());
            EntityIntent record = byName.get(EventBinding.entity(resolve.getEvent()));
            EntityIntent register = byName.get(resolve.getFrom());
            if (kind == null || record == null || register == null) {
                continue;
            }
            RelationIntent filled = toOneRelation(record, resolve.getSet());
            if (filled == null) {
                continue;
            }
            // A record pointing at the REGISTER itself is resolved to the covering row's own key: the
            // row carries the value (a price-list item's price), so the row IS what the record links
            // to and there is no column to disambiguate.
            boolean registerIsTheValue = register.getName()
                                                 .equals(filled.getTo());
            RelationIntent value = registerIsTheValue ? null : soleToOneTo(register, filled.getTo());
            if (!registerIsTheValue && value == null) {
                continue;
            }
            // The paths of one lookup share their prefixes, so a line's header is loaded once for the
            // key AND the date it contributes. A bare property is NOT walked - it renders exactly as it
            // always did, so an existing model generates byte-identically.
            ResolvePathSupport.Walker walker =
                    ResolvePathSupport.walker(record, byName, compositionParents, crossModelLookup(model, context));
            List<Map<String, String>> matches = new ArrayList<>();
            boolean pathsResolved = true;
            for (Map.Entry<String, String> pair : resolve.getMatch()
                                                         .entrySet()) {
                ResolvePathSupport.Path path = operand(pair.getValue(), walker);
                if (path == null) {
                    reportDroppedGlue(report ? context : null, "resolve [" + resolve.getName() + "] match value [" + pair.getValue()
                            + "] is not a resolvable path off [" + record.getName() + "] - the lookup was NOT generated");
                    pathsResolved = false;
                    break;
                }
                Map<String, String> match = new LinkedHashMap<>();
                match.put("registerProperty", IntentNaming.pascalCase(pair.getKey()));
                match.put("recordProperty", path.label());
                match.put("recordExpression", path.expression());
                match.put("local", "key" + matches.size());
                matches.add(match);
            }
            if (!pathsResolved || matches.isEmpty()) {
                continue;
            }
            ResolvePathSupport.Path period = operand(resolve.getBetween()
                                                            .get("value"),
                    walker);
            if (period == null) {
                reportDroppedGlue(report ? context : null, "resolve [" + resolve.getName() + "] between.value [" + resolve.getBetween()
                                                                                                                          .get("value")
                        + "] is not a resolvable path off [" + record.getName() + "] - the lookup was NOT generated");
                continue;
            }
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("name", resolve.getName());
            e.put("className", IntentNaming.pascalIdentifier(resolve.getName()));
            e.put("entity", record.getName());
            e.put("perspective", IntentEntities.resolvePerspective(record.getName(), compositionParents, model));
            e.put("keyProperty", IntentEntities.keyFieldName(record));
            e.put("topicSuffix", EventBinding.topicSuffix(kind));
            e.put("guardTerms", NotificationSupport.guardTerms(stringArg(resolve.getEvent(), "when")));
            e.put("setProperty", IntentNaming.pascalCase(filled.getName()));
            e.put("registerEntity", register.getName());
            e.put("registerPerspective", IntentEntities.resolvePerspective(register.getName(), compositionParents, model));
            e.put("registerValueProperty",
                    registerIsTheValue ? IntentEntities.keyFieldName(register) : IntentNaming.pascalCase(value.getName()));
            e.put("matches", matches);
            // The static register narrowing, pre-rendered as Java literals: the template only chains
            // them onto the Criteria, so nothing about a value's type has to be decided in Velocity.
            List<Map<String, String>> filters = new ArrayList<>();
            for (Map.Entry<String, Object> pair : resolve.getWhere()
                                                         .entrySet()) {
                Map<String, String> filter = new LinkedHashMap<>();
                filter.put("property", IntentNaming.pascalCase(pair.getKey()));
                filter.put("literal", javaLiteral(pair.getValue()));
                filters.add(filter);
            }
            e.put("filters", filters);
            e.put("filterSummary", filters.stream()
                                          .map(filter -> filter.get("property") + " = " + filter.get("literal"))
                                          .collect(java.util.stream.Collectors.joining(", ")));
            e.put("matchSummary", matches.stream()
                                         .map(match -> match.get("registerProperty") + " = " + match.get("recordProperty"))
                                         .collect(java.util.stream.Collectors.joining(", ")));
            e.put("startProperty", property(resolve.getBetween()
                                                   .get("start")));
            e.put("endProperty", property(resolve.getBetween()
                                                 .get("end")));
            // As of the date (#7916): the newest row on or before it, queried with the date as the start
            // column's own type. Put only when set, so a period lookup's glue stays byte-identical.
            if ("true".equals(resolve.getBetween()
                                     .get("asOf"))) {
                e.put("asOf", fieldNamed(register, resolve.getBetween()
                                                          .get("start")).getType());
            }
            e.put("valueProperty", period.label());
            e.put("valueExpression", period.expression());
            // The hops EVERY path of this lookup needs, accumulated once - registered while the longer
            // path was still being walked, so a prefix always precedes what hangs off it.
            e.put("pathLoads", pathLoads(walker.hops()));
            List<Map<String, String>> copies = new ArrayList<>();
            for (Map.Entry<String, String> pair : resolve.getCopy()
                                                         .entrySet()) {
                Map<String, String> copy = new LinkedHashMap<>();
                copy.put("registerProperty", IntentNaming.pascalCase(pair.getKey()));
                copy.put("recordProperty", IntentNaming.pascalCase(pair.getValue()));
                copies.add(copy);
            }
            e.put("copies", copies);
            e.put("hasCopies", String.valueOf(!copies.isEmpty()));
            e.put("copySummary", copies.stream()
                                       .map(copy -> copy.get("registerProperty") + " -> " + copy.get("recordProperty"))
                                       .collect(java.util.stream.Collectors.joining(", ")));
            e.put("outcomeProperty", property(resolve.getOutcome()));
            String statusProperty = entityStatusProperty(record);
            String foundStatus = status(resolve.getFound());
            String notFoundStatus = status(resolve.getNotFound());
            String ambiguousStatus = status(resolve.getAmbiguous());
            e.put("statusProperty", statusProperty);
            e.put("foundStatus", foundStatus);
            e.put("notFoundStatus", notFoundStatus);
            e.put("ambiguousStatus", ambiguousStatus);
            // Whether the handler routes by status at all - a lookup that never sets one gets no status
            // parameter and no status branch, rather than dead code carried through every generated app.
            e.put("writesStatus", String.valueOf(
                    !statusProperty.isEmpty() && !(foundStatus.isEmpty() && notFoundStatus.isEmpty() && ambiguousStatus.isEmpty())));
            out.add(e);
        }
        return out;
    }

    /**
     * One authored operand of a lookup - a {@code match} value or {@code between.value}. A bare
     * property renders as the record's own column, exactly as before paths existed; a dotted one is
     * walked, and {@code null} reports a walk the generator could not complete (a cross-model owner
     * whose model is not resolvable here - the parser cannot see that far).
     *
     * @param authored the authored operand
     * @param walker the lookup's path walker
     * @return the resolved operand, or {@code null} when a path did not resolve
     */
    private static ResolvePathSupport.Path operand(String authored, ResolvePathSupport.Walker walker) {
        if (!ResolvePathSupport.isPath(authored)) {
            String pascal = IntentNaming.pascalCase(authored);
            return new ResolvePathSupport.Path(ResolvePathSupport.RECORD_LOCAL + "." + pascal, pascal, null,
                    ResolvePathSupport.RECORD_LOCAL, pascal, null);
        }
        ResolvePathSupport.Path path = walker.resolve(authored);
        return path.resolved() ? path : null;
    }

    /** The glue projection of a lookup's path hops - the records the handler loads before it reads. */
    private static List<Map<String, Object>> pathLoads(List<ResolvePathSupport.Hop> hops) {
        List<Map<String, Object>> loads = new ArrayList<>();
        for (ResolvePathSupport.Hop hop : hops) {
            Map<String, Object> load = new LinkedHashMap<>();
            load.put("local", hop.local());
            load.put("sourceExpression", hop.sourceExpression());
            load.put("entity", hop.entity());
            load.put("perspective", hop.perspective());
            load.put("crossModel", hop.crossModel());
            load.put("targetModel", hop.targetModel());
            load.put("targetProject", hop.targetProject());
            loads.add(load);
        }
        return loads;
    }

    /**
     * The entity's ONLY to-one relation pointing at {@code target}, or {@code null} when there is none
     * or more than one - a lookup with a choice of columns to copy is refused, not guessed.
     */
    private static RelationIntent soleToOneTo(EntityIntent entity, String target) {
        RelationIntent found = null;
        for (RelationIntent relation : entity.getRelations() == null ? List.<RelationIntent>of() : entity.getRelations()) {
            if (!target.equals(relation.getTo()) || !("manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind()))) {
                continue;
            }
            if (found != null) {
                return null;
            }
            found = relation;
        }
        return found;
    }

    /**
     * The {@code function: EntityStatus} relation's property of the entity, or {@code ""}. THE status
     * of an entity declaring two is the FIRST - the one rule, shared through
     * {@link LifecycleStages#statusRelation} with every other reader (the create-from guard, the abort
     * support, the lifecycle stages), so a server-side check and the client guard mirroring it can
     * never land on different columns (issue #7150).
     */
    private static String entityStatusProperty(EntityIntent entity) {
        RelationIntent status = LifecycleStages.statusRelation(entity);
        return status == null ? "" : IntentNaming.pascalCase(status.getName());
    }

    /** An authored property name as the generated Java field, or {@code ""} when absent. */
    private static String property(String authored) {
        return authored == null || authored.isBlank() ? "" : IntentNaming.pascalCase(authored);
    }

    /** An outcome block's {@code setStatus} seed id as a string, or {@code ""} when it sets none. */
    private static String status(Map<String, Object> outcome) {
        Object value = outcome == null ? null : outcome.get("setStatus");
        return value instanceof Number number ? String.valueOf(number.intValue()) : "";
    }

    /** A string argument of a free-form binding map, or {@code null}. */
    private static String stringArg(Map<String, Object> map, String key) {
        Object value = map == null ? null : map.get(key);
        return value == null ? null : value.toString();
    }

    /**
     * The guard keys of an event binding: the neutral terms (issue #7425) the template layer renders
     * into the Java condition, plus whether there is one at all - a template that only needs the record
     * in order to evaluate a guard must not parse it otherwise (a departure with no payload forwards
     * the message it received verbatim).
     *
     * @param event the {@code event:} binding map
     * @return the {@code guardTerms} / {@code hasGuard} keys
     */
    private static Map<String, Object> guardFields(Map<String, Object> event, EntityIntent entity, Map<String, EntityIntent> byName) {
        // The guard as authored - a comparison or the list form (an implicit AND, #6957) - rendered
        // against the guarded property's declared type, so a status guard compares the integer FK with
        // an integer (#7289). Passing the stringified map here instead is what left a list guard
        // rendering as `true`: the whole list never matched the scalar pattern.
        List<Map<String, Object>> guard = NotificationSupport.guardTerms(event == null ? null : event.get("when"), entity, byName);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("guardTerms", guard);
        fields.put("hasGuard", !guard.isEmpty());
        return fields;
    }

    /** Test hook: build the {@code resolves} glue collection without a repository. */
    static List<Map<String, Object>> buildResolvesForTest(IntentModel model) {
        return buildResolves(model, IntentEntities.byName(model), IntentEntities.compositionParents(model), IntentSettings.parse("{}"),
                null, true);
    }

    /**
     * The {@code resolves:} lookups that declare a {@code copy:}, by the record entity they copy onto -
     * the write-time half (#7911) the record's generated repository runs before it stores the record,
     * and the form asks before it shows a value. Built from the SAME descriptors the handler is, so the
     * two cannot disagree about the keys, the period or the register; trimmed to what the repository
     * reads. Nothing is reported from here - the glue pass reports a lookup it could not generate.
     *
     * @param model the intent model
     * @param settings the project settings
     * @param context the generation context, or {@code null} in a unit test
     * @return the copying lookups per record entity name
     */
    public static Map<String, List<Map<String, Object>>> resolveCopies(IntentModel model, IntentSettings settings,
            IntentGenerationContext context) {
        Map<String, List<Map<String, Object>>> byRecord = new LinkedHashMap<>();
        for (Map<String, Object> resolve : buildResolves(model, IntentEntities.byName(model), IntentEntities.compositionParents(model),
                settings, context, false)) {
            if (!"true".equals(resolve.get("hasCopies"))) {
                continue;
            }
            Map<String, Object> lookup = new LinkedHashMap<>();
            for (String key : List.of("name", "className", "guardTerms", "registerEntity", "registerPerspective", "matches", "filters",
                    "startProperty", "endProperty", "valueProperty", "valueExpression", "pathLoads", "copies")) {
                lookup.put(key, resolve.get(key));
            }
            if (resolve.containsKey("asOf")) {
                lookup.put("asOf", resolve.get("asOf"));
            }
            // The event the lookup is bound to: a create-bound one fills the create, an update-bound one the
            // update.
            lookup.put("event", "-updated".equals(resolve.get("topicSuffix")) ? "onUpdate" : "onCreate");
            byRecord.computeIfAbsent((String) resolve.get("entity"), entity -> new ArrayList<>())
                    .add(lookup);
        }
        return byRecord;
    }

    /**
     * Test hook: build the {@code generates} glue collection without a repository. With a null context
     * a cross-model target falls back to {@link CrossModelSupport}'s naming-convention defaults
     * (perspective = entity name, key = {@code Id}), which is deterministic and enough to assert the
     * mapping shape.
     */
    static List<Map<String, Object>> buildGeneratesForTest(IntentModel model) {
        return buildGeneratesForTest(model, null);
    }

    /**
     * The write gate one end of a create-from demands of the caller who clicks it (issue #7913): for a
     * local entity the gate its generated controller enforces, as
     * {@link PermissionSupport.Gates#writeGate} computes it - authored {@code can:} grants or the
     * convention role, the {@code access.extraRoles} appended. For an entity owned by another model it
     * is the gate THAT model recorded in its {@code .model} ({@code roleWrite}), because its grants and
     * extra roles are authored there; an owner model that could not be read, or one generated before
     * the key existed, falls back to the owner's convention role.
     *
     * @param entity the end's entity name
     * @param owner the {@code uses:} entry owning the entity, or {@code null} for a local entity
     * @param ownerInfo the entity as read from the owner's {@code .model}, or {@code null}
     * @param gates this intent's resolved gates
     * @param projectName the project the local convention roles are prefixed with
     * @param compositionParents the local composition parents, for a child gated by its root
     * @return the comma-separated write roles
     */
    private static String createFromWriteGate(String entity, UsesIntent owner, CrossModelSupport.TargetInfo ownerInfo,
            PermissionSupport.Gates gates, String projectName, Map<String, String> compositionParents) {
        if (owner == null) {
            return gates.writeGate(projectName, IntentEntities.compositionPerspective(entity, compositionParents), entity);
        }
        if (ownerInfo != null && ownerInfo.writeRoles() != null && !ownerInfo.writeRoles()
                                                                             .isBlank()) {
            return ownerInfo.writeRoles();
        }
        String perspective = ownerInfo != null ? ownerInfo.perspectiveName() : entity;
        return owner.resolveProject() + "." + perspective + "." + entity + "FullAccess";
    }

    /** Test hook: build the {@code createItems} glue collection (issue #9194). */
    static List<Map<String, Object>> buildCreateItemsForTest(IntentModel model, IntentGenerationContext context) {
        return buildCreateItems(model, IntentEntities.byName(model), IntentEntities.compositionParents(model), IntentSettings.parse("{}"),
                context);
    }

    /**
     * Test hook: build the {@code generates} glue collection against a context, so the warnings a
     * create-from collects (an event-driven one whose target lifecycle nobody classified) are readable.
     */
    static List<Map<String, Object>> buildGeneratesForTest(IntentModel model, IntentGenerationContext context) {
        return buildGenerates(model, IntentEntities.byName(model), IntentEntities.compositionParents(model), IntentSettings.parse("{}"),
                context);
    }

    /**
     * Postings: one entry per {@code postings} declaration, with EVERYTHING pre-rendered for the
     * shape-only template - the source topic + re-load coordinates, the status guard, the at-most-once
     * back-reference, the rule lookup, and per-row Java assignment expressions (a
     * {@code rule(<column>)} reference reads the resolved rule row; anything else runs through the SDK
     * {@code Calc} evaluator against the re-loaded source; string headers support
     * {@code {sourceProperty}} interpolation).
     */
    private static List<Map<String, Object>> buildPostings(IntentModel model, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, IntentSettings settings, IntentGenerationContext context) {
        List<Map<String, Object>> out = new ArrayList<>();
        // A reversal posting's storno link doubles as the discriminator between the reversed
        // sibling's own documents (link empty) and reversals (link set) - the SIBLING's handler
        // must filter its idempotency lookup by it too, so map: base posting name -> storno.
        Map<String, String> stornoOfReversed = new LinkedHashMap<>();
        for (org.eclipse.dirigible.components.intent.model.PostingIntent posting : model.getPostings()) {
            if (posting.getReverses() != null && !posting.getReverses()
                                                         .isBlank()
                    && posting.getStorno() != null) {
                stornoOfReversed.put(posting.getReverses(), IntentNaming.pascalCase(posting.getStorno()));
            }
        }
        for (org.eclipse.dirigible.components.intent.model.PostingIntent posting : model.getPostings()) {
            boolean isReverse = posting.getReverses() != null && !posting.getReverses()
                                                                         .isBlank();
            // Reversal mode: creates/backReference/rule/map/items come from the reversed sibling;
            // the reversal contributes its own event plus the storno link, and every item amount
            // expression is negated (same sides - red storno).
            org.eclipse.dirigible.components.intent.model.PostingIntent effective = posting;
            if (isReverse) {
                for (org.eclipse.dirigible.components.intent.model.PostingIntent candidate : model.getPostings()) {
                    if (candidate != posting && posting.getReverses()
                                                       .equals(candidate.getName())) {
                        effective = candidate;
                    }
                }
                if (effective == posting || posting.getStorno() == null) {
                    continue; // parser already reported it
                }
            }
            if (posting.getName() == null || posting.getName()
                                                    .isBlank()
                    || posting.getEvent() == null || effective.getCreates() == null) {
                continue; // parser already reported it
            }
            if (!settings.shouldGenerate("postings", posting.getName())) {
                LOGGER.info("Settings opt-out: keeping existing handler for posting [{}] (not generated)",
                        LoggedValue.of(posting.getName()));
                continue;
            }
            EntityIntent creates = byName.get(effective.getCreates());
            EntityIntent itemsEntity = creates == null ? null : compositionChild(creates, model);
            if (creates == null || itemsEntity == null) {
                continue; // parser already reported it
            }
            // The trigger: `onTransition` binds the -transitioned topic (status guard mandatory);
            // `onCreate` binds the source's CREATE topic (the bare entity topic - the platform
            // publishes creates unsuffixed) - the source with no status lifecycle (a booked
            // payment) whose only event is its insert; `onPhase` binds a declared enrichment phase
            // (#6929) - the moment the row is COMPLETE, which is the only one a posting reading an
            // enriched amount may observe. The guard stays optional on both of the latter two: each
            // names one moment already, where a transition is any status write.
            // `onDelete` binds the source's -deleted topic, and only a reversal may (#7634): a deleted
            // source has nothing left to post, only the entry posted for it to red-storno.
            String eventKind = EventBinding.kind(posting.getEvent());
            boolean isCreate = "onCreate".equals(eventKind);
            boolean isPhase = EventBinding.ON_PHASE.equals(eventKind);
            boolean isDelete = "onDelete".equals(eventKind);
            if (isDelete && !isReverse) {
                continue; // parser already reported it
            }
            String sourceEntity = String.valueOf(EventBinding.entity(posting.getEvent()));
            Object alias = posting.getEvent()
                                  .get("model");
            String sourceProject;
            String sourcePerspective;
            String sourceKeyField = "Id";
            String sourceGenFolder;
            // The source's status property and the stage: classification of its nomenclature, read off
            // the owner's .model for a cross-model source - what tells the posting which later statuses
            // still hold its post (#8243).
            String sourceStatusProperty = null;
            Map<String, List<Integer>> sourceStages = Map.of();
            if (alias != null) {
                UsesIntent uses = findUses(model, String.valueOf(alias));
                if (uses == null) {
                    continue; // parser already reported it
                }
                sourceProject = uses.getProject() == null || uses.getProject()
                                                                 .isBlank() ? uses.getModel() : uses.getProject();
                sourceGenFolder = uses.getModel();
                CrossModelSupport.TargetInfo info = CrossModelSupport.resolve(context, uses, sourceEntity);
                sourcePerspective = info.perspectiveName();
                sourceKeyField = info.keyField();
                sourceStatusProperty = info.statusProperty();
                sourceStages = info.statusStages();
            } else {
                sourceProject = ""; // resolved to the own project name at template time
                sourceGenFolder = "";
                sourcePerspective = IntentEntities.resolvePerspective(sourceEntity, compositionParents, model);
                EntityIntent local = byName.get(sourceEntity);
                if (local != null) {
                    sourceKeyField = IntentEntities.keyFieldName(local);
                }
                RelationIntent status = LifecycleStages.statusRelation(local);
                if (status != null && !status.isCrossModel()) {
                    sourceStatusProperty = IntentNaming.pascalCase(status.getName());
                    sourceStages = LifecycleStages.stagesOf(model, status.getTo());
                }
            }
            // The guard: "<Property> == <seed id>", evaluated against the RE-LOADED source.
            // Mandatory for onTransition (the status guard); optional for onCreate.
            String guardProperty = "";
            String guardValue = "";
            Object whenValue = posting.getEvent()
                                      .get("when");
            if (whenValue != null) {
                java.util.regex.Matcher when = java.util.regex.Pattern.compile("\\s*(\\w+)\\s*==\\s*(\\d+)\\s*")
                                                                      .matcher(String.valueOf(whenValue));
                if (!when.matches()) {
                    continue; // parser already reported it
                }
                guardProperty = IntentNaming.pascalCase(when.group(1));
                guardValue = when.group(2);
            } else if (!isCreate && !isPhase && !isDelete) {
                continue; // parser already reported it (onTransition requires the status guard)
            }
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("name", posting.getName());
            e.put("className", IntentNaming.pascalIdentifier(posting.getName()));
            e.put("isCreate", isCreate);
            // The channel and the sentence describing it, pre-rendered together so the template cannot
            // say one thing while binding another (the expansions convention - the template stays
            // shape-only).
            e.put("topicSuffix", EventBinding.topicSuffix(posting.getEvent()));
            e.put("moment", isPhase ? "reaches the " + EventBinding.phase(posting.getEvent()) + " phase"
                    : isCreate ? "is created" : isDelete ? "is deleted" : "transitions into status " + guardValue);
            // A deleted source can no longer be re-loaded: the handler reads it off the -deleted
            // payload, which carries the whole row as it was deleted (#7634).
            e.put("fromPayload", isDelete);
            e.put("crossModel", alias != null);
            e.put("sourceProject", sourceProject);
            e.put("sourceGenFolder", sourceGenFolder);
            e.put("sourcePerspective", sourcePerspective);
            e.put("sourceEntity", sourceEntity);
            e.put("sourceKeyField", sourceKeyField);
            e.put("guardProperty", guardProperty);
            e.put("guardValue", guardValue);
            e.put("heldStatusValues", heldStatusValues(guardProperty, guardValue, sourceStatusProperty,
                    sourceStages.getOrDefault(LifecycleStages.LIVE, List.of())));
            // The event decides whether to post, read off its payload (#8505) - but a source WITHDRAWN
            // before the listener ran (its status now classified cancelled or void) is the reversal's to
            // answer for, as the reopen sweep holds (#8243). Not for a reversal: withdrawing the source
            // is usually its very moment.
            List<Integer> withdrawn = new ArrayList<>(sourceStages.getOrDefault(LifecycleStages.CANCELLED, List.of()));
            withdrawn.addAll(sourceStages.getOrDefault(LifecycleStages.VOID, List.of()));
            boolean vetoesWithdrawn = !isReverse && sourceStatusProperty != null && !withdrawn.isEmpty();
            e.put("sourceStatusProperty", vetoesWithdrawn ? sourceStatusProperty : "");
            e.put("withdrawnStatusValues", vetoesWithdrawn ? String.join(",", withdrawn.stream()
                                                                                       .map(String::valueOf)
                                                                                       .toList())
                    : "");
            // The source properties the derivation reads (#8504): a derived write that moved none of them
            // is not an edit of anything the post says, and the follower skips it.
            e.put("derivationReads", derivationReads(guardProperty, effective.getMap(), effective.getItems(), itemsEntity));
            e.put("targetEntity", creates.getName());
            e.put("targetPerspective", IntentEntities.resolvePerspective(creates.getName(), compositionParents, model));
            e.put("targetPk", IntentEntities.keyFieldName(creates));
            // Amendment (#7071): a source that is rejected, edited and re-issued raises the SAME
            // moment again, and the post it already carries no longer describes it. The handler
            // therefore re-derives the content and rewrites the post - but only while nobody has
            // acted on the created document, i.e. while its status is still the one the posting's
            // own create wrote. A target with no status lifecycle at all is always rewritable; one
            // that has moved on is reported and left alone (unwinding a posted entry is a
            // correcting entry's job - `reverses:` - not a silent overwrite).
            e.put("amendableGuard", amendableGuard(creates));
            // "The" post is the LIVE one (#7959): an entry the accountant rejected or one a booked twin
            // reversed stays on file, and the source's next edit or re-issue drafts a new entry.
            e.put("deadEntryCondition", deadEntryCondition(creates, model));
            e.put("itemsEntity", itemsEntity.getName());
            e.put("itemsPerspective", IntentEntities.resolvePerspective(itemsEntity.getName(), compositionParents, model));
            e.put("itemsFk", IntentNaming.pascalCase(creates.getName()));
            e.put("backRefProperty", IntentNaming.pascalCase(effective.getBackReference()));
            // Reversal coordinates: the reversal handler locates the original through the empty
            // storno link and stamps it on its own creation; the reversed sibling's handler filters
            // reversals OUT of its idempotency lookup through the same property.
            e.put("stornoProperty", isReverse ? IntentNaming.pascalCase(posting.getStorno()) : "");
            e.put("stornoFilterProperty", isReverse ? "" : stornoOfReversed.getOrDefault(posting.getName(), ""));
            // Rule lookup: a single match selector, columns referenced from the items.
            boolean hasRule = effective.getRule() != null && effective.getRule()
                                                                      .get("entity") != null;
            e.put("hasRule", hasRule);
            java.util.Set<String> usedRuleColumns = new java.util.LinkedHashSet<>();
            // Conditional rule(by:...) cells (#6534): the selected column is a RUNTIME choice, so it
            // cannot join the static usedRuleColumns null-skip (that would skip whenever ANY case column
            // is null). Each collected expression is instead null-checked as a whole after the rule row
            // is resolved - an unmatched/undetermined account skips the posting fail-soft.
            if (hasRule) {
                String ruleEntityName = String.valueOf(effective.getRule()
                                                                .get("entity"));
                e.put("ruleEntity", ruleEntityName);
                // A setting rule entity (the normal case) lives under the global Settings perspective.
                e.put("rulePerspective", IntentEntities.resolvePerspective(ruleEntityName, compositionParents, model));
                Map<?, ?> match = (Map<?, ?>) effective.getRule()
                                                       .get("match");
                Map.Entry<?, ?> selector = match.entrySet()
                                                .iterator()
                                                .next();
                e.put("ruleMatchProperty", IntentNaming.pascalCase(String.valueOf(selector.getKey())));
                e.put("ruleMatchValueJava", javaLiteral(selector.getValue()));
            }
            // The lines the generated repository resums the created document's `aggregate: true` header
            // columns from on every write - resolved through the rule the document layout (and so the
            // DAO's documentMaster) is emitted by, which is NARROWER than the items resolution above: a
            // sole or first composition child the pipeline does not treat as a document leaves its
            // master's aggregates merely preserved on update (#7234). Null for such a master, and for
            // the lines themselves unless they are a document in their own right.
            Map<String, String> documentMasters = IntentEntities.documentMasters(model.getEntities(), compositionParents);
            EntityIntent headerLines = linesOf(creates, documentMasters, byName);
            EntityIntent itemLines = linesOf(itemsEntity, documentMasters, byName);
            // Header assignments: copy / literal / {placeholder} template - pre-rendered Java.
            List<Map<String, Object>> headerAssignments = new ArrayList<>();
            if (effective.getMap() != null) {
                for (Map.Entry<String, String> entry : effective.getMap()
                                                                .entrySet()) {
                    RelationIntent relation = relationOfProperty(creates, IntentNaming.pascalCase(entry.getKey()));
                    Map<String, Object> assignment = postingAssignment(entry.getKey(), entry.getValue(),
                            relation == null ? null : CrossModelSupport.keySqlType(relation, model, byName, context),
                            catalogKey(model, context, WrittenTexts.postingPath(effective.getName(), entry.getKey())));
                    // The local the handler evaluates the expression INTO, so the amend comparison and
                    // the assignment further down see one value rather than two evaluations of the same
                    // expression (#7131). Numbered, so no authored name can collide with it.
                    assignment.put("local", "header" + (headerAssignments.size() + 1));
                    // ... and what a null one will still end up carrying once stored - the target
                    // column's own default (see derivedDefaultValue), plus whatever save() - or, on a
                    // rewrite, update() - itself fills into the column afterwards (see putSaveTimeFill).
                    putDerivedDefault(assignment, creates, byName, entry.getKey());
                    putSaveTimeFill(assignment, creates, headerLines, true, entry.getKey(), posting.getName(), context);
                    headerAssignments.add(assignment);
                }
            }
            e.put("headerAssignments", headerAssignments);
            e.put("followingUnassigned", followingUnassigned(creates, headerAssignments));
            putPostingPeriodLock(e, creates, byName, compositionParents, model, headerAssignments, "targetProp");
            // Item rows: rule(...) refs read the rule row; expressions run through Calc on the source. Each
            // cell and each row guard is a READING (issue #7425) the template layer renders.
            List<Map<String, Object>> itemRows = new ArrayList<>();
            // The reversal of a DELETED source mirrors what the original entry STORES rather than
            // re-deriving it (#7634): the source may have been edited after the original was posted -
            // a divergence the handler logs and does not rewrite - and a storno that negates anything
            // but the original's own lines leaves the ledger off by the difference. Every assigned
            // cell is copied off the stored line, each amount (a cell the reversal negates) negated.
            Map<String, Map<String, Object>> mirrorAssigns = new LinkedHashMap<>();
            int itemNumber = 0;
            for (Map<String, String> row : effective.getItems() == null ? List.<Map<String, String>>of() : effective.getItems()) {
                itemNumber++;
                Map<String, Object> rendered = new LinkedHashMap<>();
                List<Map<String, Object>> assigns = new ArrayList<>();
                Map<String, Object> rowGuard = Map.of();
                // The rule columns THIS row reads. Where they are required is decided once the row's
                // own `when:` is known (#7649): a column only a guarded row reads must not gate a
                // document the guard excludes.
                java.util.Set<String> rowRuleColumns = new java.util.LinkedHashSet<>();
                for (Map.Entry<String, String> cell : row.entrySet()) {
                    String value = cell.getValue() == null ? ""
                            : cell.getValue()
                                  .trim();
                    if ("when".equals(cell.getKey())) {
                        // Calc reads the (possibly null) source field as BigDecimal - null-safe.
                        rowGuard = computedGuard("posting [" + effective.getName() + "] item " + itemNumber, value);
                        continue;
                    }
                    Map<String, Object> assign = new LinkedHashMap<>();
                    assign.put("targetProp", IntentNaming.pascalCase(cell.getKey()));
                    // The cell's authored key, kept alongside: it is what locates the field (or the
                    // to-one relation) whose `default:`/`init:` the comparison must apply (#7131).
                    assign.put("sourceCell", cell.getKey());
                    java.util.Optional<PostingRuleSelector> ruleSelector = PostingRuleSelector.parse(value);
                    java.util.regex.Matcher ruleRef = java.util.regex.Pattern.compile("rule\\((\\w+)\\)")
                                                                             .matcher(value);
                    if (ruleSelector.isPresent()) {
                        // Conditional rule column (#6534): a null-safe classifier ternary that reads the
                        // rule row's column chosen by the source's `by` value. Not a static usedRuleColumn
                        // (the choice is per-row at runtime); the template layer null-guards every cell
                        // carrying this reading before the post.
                        assign.put("reading", conditionalRuleReading(ruleSelector.get()));
                    } else if (ruleRef.matches()) {
                        String column = IntentNaming.pascalCase(ruleRef.group(1));
                        rowRuleColumns.add(column);
                        assign.put("reading", Readings.read("ruleRow", column));
                    } else if (toOneRelation(itemsEntity, cell.getKey()) != null) {
                        // Source-FK copy (issue #6533): the item cell's key is a to-one relation of the
                        // items entity, so the value names a source relation whose FK id is copied
                        // verbatim onto the line - the counterparty dimension (Customer/Supplier) that
                        // makes an auto-posted line show up in the subledger balances. The raw Long FK is
                        // copied (no re-resolution); a null source FK copies null (the line simply carries
                        // no dimension). NOT negated under reversal: a red-storno line must carry the SAME
                        // dimension as the original, or it would not net the counterparty's balance.
                        assign.put("reading", Readings.read("source", IntentNaming.pascalCase(value)));
                    } else {
                        FieldIntent target = fieldOf(itemsEntity, cell.getKey());
                        int scale = target != null && target.getScale() != null ? target.getScale() : 2;
                        // Reversal: the SAME expression negated on the SAME side (red storno).
                        String expr = isReverse ? "-(" + value + ")" : value;
                        assign.put("reading", Readings.calc(expr, "source", scale, null));
                    }
                    assigns.add(assign);
                    String property = String.valueOf(assign.get("targetProp"));
                    if (!mirrorAssigns.containsKey(property)) {
                        Map<String, Object> mirrored = new LinkedHashMap<>();
                        mirrored.put("targetProp", property);
                        boolean amount = ruleSelector.isEmpty() && !ruleRef.matches() && toOneRelation(itemsEntity, cell.getKey()) == null;
                        mirrored.put("reading",
                                amount ? Readings.negate("originalItem", property) : Readings.read("originalItem", property));
                        mirrorAssigns.put(property, mirrored);
                    }
                }
                rendered.put("guardReading", rowGuard);
                // WHERE this row's rule columns are required (#7649). An UNGUARDED row books on every
                // document of this type, so a null column of its own genuinely stops the posting and
                // joins the up-front gate. A GUARDED row books only on the documents its `when:`
                // selects, so its columns are required INSIDE that guard - otherwise adding an optional
                // line (a promotion account on the few invoices that carry one) stopped every document
                // of the type from posting on every tenant whose rule row predates the new column, the
                // ones the line does not apply to included, silently.
                if (rowGuard.isEmpty()) {
                    usedRuleColumns.addAll(rowRuleColumns);
                } else if (!rowRuleColumns.isEmpty()) {
                    rendered.put("ruleColumns", new ArrayList<>(rowRuleColumns));
                }
                rendered.put("assigns", assigns);
                itemRows.add(rendered);
            }
            e.put("itemRows", itemRows);
            boolean mirrorsOriginal = isReverse && isDelete;
            e.put("mirrorsOriginal", mirrorsOriginal);
            if (mirrorsOriginal) {
                Map<String, Object> mirrorRow = new LinkedHashMap<>();
                mirrorRow.put("guardReading", Map.of());
                mirrorRow.put("assigns", new ArrayList<>(mirrorAssigns.values()));
                e.put("mirrorRows", List.of(mirrorRow));
            }
            // The union of every property the rows assign - what a stored row is compared on to tell
            // a plain redelivery (nothing changed) from an amendment. A property no row assigns is
            // null on the derived side and says nothing about it, EXCEPT that saving the derived row
            // does not store that null: the repository applies the column's authored default first
            // (#7104/#7115), so each compared property carries the default its own derived side will
            // end up with (#7131) - without it a defaulted column read back off the stored row is a
            // difference no redelivery can ever clear. The defaults are not the only thing save() puts
            // there either: a calculated, aggregate, uuid or numbered column is filled by the write
            // itself, and a row assigning one of those is compared accordingly (#7177, #7234).
            Map<String, Map<String, Object>> comparedProperties = new LinkedHashMap<>();
            for (Map<String, Object> row : itemRows) {
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> assigns = (List<Map<String, Object>>) row.get("assigns");
                for (Map<String, Object> assign : assigns) {
                    String property = String.valueOf(assign.get("targetProp"));
                    if (comparedProperties.containsKey(property)) {
                        continue; // a column two rows assign is one comparison, and one report of it
                    }
                    String authoredCell = String.valueOf(assign.get("sourceCell"));
                    Map<String, Object> compared = new LinkedHashMap<>();
                    compared.put("name", property);
                    putDerivedDefault(compared, itemsEntity, byName, authoredCell);
                    // A line is never rewritten in place: a rewrite deletes the stored rows and saves the
                    // derived ones, so only the CREATE-time fills apply to it.
                    putSaveTimeFill(compared, itemsEntity, itemLines, false, authoredCell, posting.getName(), context);
                    comparedProperties.put(property, compared);
                }
            }
            e.put("itemComparedProps", new ArrayList<>(comparedProperties.values()));
            // Which of the two default-aware comparison helpers the handler needs at all - neither is
            // emitted into a generated file that has no use for it.
            boolean comparesAgainstDefaults = false;
            boolean comparesUnlessDerivedIsEmpty = false;
            List<Map<String, Object>> defaulted = new ArrayList<>(comparedProperties.values());
            defaulted.addAll(headerAssignments);
            for (Map<String, Object> compared : defaulted) {
                if (Boolean.TRUE.equals(compared.get("overwrittenOnSave"))) {
                    continue; // not compared at all, so it asks for neither helper
                }
                // A reading is present for every compared column and EMPTY where the column carries no
                // default - the glue's "nothing to compare against" (issue #7406).
                comparesAgainstDefaults =
                        comparesAgainstDefaults || compared.get("derivedDefaultValue") instanceof Map<?, ?> reading && !reading.isEmpty();
                comparesUnlessDerivedIsEmpty = comparesUnlessDerivedIsEmpty || Boolean.TRUE.equals(compared.get("compareOnlyWhenDerived"));
            }
            e.put("comparesAgainstDefaults", comparesAgainstDefaults);
            e.put("comparesUnlessDerivedIsEmpty", comparesUnlessDerivedIsEmpty);
            e.put("usedRuleColumns", new ArrayList<>(usedRuleColumns));
            out.add(e);
            if (isCreate && !isReverse) {
                out.add(follower(e));
            }
        }
        return out;
    }

    /**
     * The source properties a posting's derivation reads (#8504): its event guard, the properties its
     * {@code map:} copies or interpolates, and every property an {@code items:} cell or row
     * {@code when:} names - a rule selector's {@code by:} classifier and a copied foreign key included,
     * a plain {@code rule(<column>)} reference (a column of the rule row) not. A derived write that
     * touched none of them cannot change what the post says, which is what lets the follower tell it
     * from an edit. Over-inclusion only makes the follower act on a recompute it could have skipped, so
     * a quoted literal is dropped and every other identifier of an expression is kept.
     *
     * @param guardProperty the event guard's property, empty when the posting has none
     * @param map the header assignments as authored, may be null
     * @param items the item rows as authored, may be null
     * @param itemsEntity the items entity, which tells a copied foreign key from an expression
     * @return the PascalCase source properties, in first-read order
     */
    private static List<String> derivationReads(String guardProperty, Map<String, String> map, List<Map<String, String>> items,
            EntityIntent itemsEntity) {
        java.util.Set<String> reads = new java.util.LinkedHashSet<>();
        if (!guardProperty.isEmpty()) {
            reads.add(guardProperty);
        }
        for (String value : map == null ? List.<String>of() : map.values()) {
            String v = value == null ? "" : value.trim();
            if (v.matches("\\w+") && !v.matches("\\d+")) {
                reads.add(IntentNaming.pascalCase(v));
            } else if (v.contains("{")) {
                java.util.regex.Matcher placeholder = java.util.regex.Pattern.compile("\\{(\\w+)\\}")
                                                                             .matcher(v);
                while (placeholder.find()) {
                    reads.add(IntentNaming.pascalCase(placeholder.group(1)));
                }
            }
        }
        for (Map<String, String> row : items == null ? List.<Map<String, String>>of() : items) {
            for (Map.Entry<String, String> cell : row.entrySet()) {
                String value = cell.getValue() == null ? ""
                        : cell.getValue()
                              .trim();
                java.util.Optional<PostingRuleSelector> selector = PostingRuleSelector.parse(value);
                if (selector.isPresent()) {
                    reads.add(IntentNaming.pascalCase(selector.get()
                                                              .by()));
                } else if (value.matches("rule\\(\\w+\\)")) {
                    continue; // a column of the rule row, not of the source
                } else if (!"when".equals(cell.getKey()) && toOneRelation(itemsEntity, cell.getKey()) != null) {
                    reads.add(IntentNaming.pascalCase(value));
                } else {
                    java.util.regex.Matcher identifier = java.util.regex.Pattern.compile("[A-Za-z_]\\w*")
                                                                                .matcher(value.replaceAll("\"[^\"]*\"|'[^']*'", " "));
                    while (identifier.find()) {
                        reads.add(IntentNaming.pascalCase(identifier.group()));
                    }
                }
            }
        }
        return new ArrayList<>(reads);
    }

    /**
     * The handler that keeps an {@code onCreate} posting in step with its source (#7634). A source with
     * no status lifecycle raises its posting's moment once, at the insert, so the amendment rewrite
     * (#7071) - which only a second delivery of that moment reaches - never ran for it: an edit left
     * the DRAFT entry with the figures of the insert, and the accountant posted the stale amount. The
     * follower is the same handler bound to the source's {@code -updated} topic, so an edit re-derives
     * the post through the very path an amended re-issue takes - rewritten while the entry still holds
     * its {@code init:} status, the divergence logged once someone has acted on it.
     *
     * <p>
     * It also posts a source that has no live post (#9071): one that derived no item when it was
     * created - every row excluded by its {@code when:} - has no document for an edit to rewrite, and
     * no second create to post it. A create and an edit committed together (a create-from, a script)
     * deliver both topics at once, so the two handlers take turns on the source's row and the second
     * compares with what the first wrote instead of posting twice.
     *
     * @param posting the create handler's descriptor
     * @return the follower's descriptor
     */
    private static Map<String, Object> follower(Map<String, Object> posting) {
        Map<String, Object> follower = new LinkedHashMap<>(posting);
        follower.put("className", posting.get("className") + "OnUpdate");
        follower.put("isCreate", false);
        follower.put("topicSuffix", EventBinding.topicSuffix("onUpdate"));
        follower.put("moment", "is edited");
        follower.put("followsSource", true);
        return follower;
    }

    /**
     * The Java condition under which an ALREADY posted document may be rewritten from an amended source
     * (#7071), evaluated against the local {@code target}.
     *
     * <p>
     * The posting created the document, so the state it created it in is the one nobody has acted on
     * yet: its {@code function: EntityStatus} relation still holding the declared {@code init:} value,
     * or still empty when none is declared. An entity with no status lifecycle has nothing to act on
     * and is always rewritable - the empty guard, and so (reported) is one whose {@code init:} is not a
     * seed id, which no guard can compare against.
     *
     * @param creates the created (target) entity
     * @return the guard expression, or the empty string when the target is always rewritable
     */
    private static String amendableGuard(EntityIntent creates) {
        RelationIntent status = IntentEntities.entityStatusRelation(creates);
        if (status == null || status.getName() == null || status.getName()
                                                                .isBlank()) {
            return "";
        }
        String property = IntentNaming.pascalCase(status.getName());
        String init = status.getInit();
        if (init == null || init.isBlank()) {
            return "target." + property + " == null"; // created with no status: an empty one is untouched
        }
        if (!init.trim()
                 .matches("-?\\d+")) {
            // Unreachable through the parser - StatusSymbolResolver rewrites a status named by its
            // seeded name to that seed id on the raw tree, and refuses one that resolves to no seeded
            // status - so this is the belt on that braces. It used to fall back to "the status is still
            // empty", which is false for every document this posting creates (the create wrote the
            // init), so every legitimate amendment was refused with a log saying someone had acted on a
            // document nobody had touched. Refuse the GUARD instead - the target stays rewritable, as
            // one with no lifecycle is - and say so where the model can still be corrected.
            LOGGER.warn(
                    "Posting target [{}]: the EntityStatus relation's init [{}] is not a seed id of [{}] - it cannot tell a document"
                            + " this posting created from one someone acted on, so an amended source rewrites the post unguarded",
                    LoggedValue.of(creates.getName()), LoggedValue.of(init), LoggedValue.of(status.getTo()));
            return "";
        }
        return "target." + property + " != null && target." + property + " == " + init.trim();
    }

    /**
     * The Java condition under which a document the back-reference finds no longer stands for its
     * source (#7959), evaluated against the local {@code candidate} with {@code targetRepository} in
     * scope: one the accountant rejected (its status classified {@code stage: cancelled} or
     * {@code void}), a {@code reversals:} twin (its link set - it reverses another entry, it is not the
     * source's own), or one reversed by a BOOKED twin (its back-link names a twin standing in the
     * status the reversal is offered from). Such a document is history: the source it was posted for is
     * released, and its next edit or re-issue posts afresh.
     *
     * @param creates the created (target) entity
     * @param model the model, for the status seeds and the reversals of the target
     * @return the condition, or the empty string when nothing can retire a posted document
     */
    static String deadEntryCondition(EntityIntent creates, IntentModel model) {
        List<String> terms = new ArrayList<>();
        RelationIntent status = LifecycleStages.statusRelation(creates);
        String statusProperty = status == null ? null : IntentNaming.pascalCase(status.getName());
        if (status != null && status.getTo() != null && !status.isCrossModel()) {
            Map<String, List<Integer>> stages = LifecycleStages.stagesOf(model, status.getTo());
            List<Integer> retired = new ArrayList<>(stages.getOrDefault(LifecycleStages.CANCELLED, List.of()));
            retired.addAll(stages.getOrDefault(LifecycleStages.VOID, List.of()));
            if (!retired.isEmpty()) {
                terms.add("candidate." + statusProperty + " != null && (" + retiredCondition("candidate", statusProperty, retired) + ")");
            }
        }
        for (GeneratesIntent g : model.getGenerates()) {
            if (!g.isReversal() || !creates.getName()
                                           .equals(g.getTo())) {
                continue;
            }
            ReversalIntent reversal = g.getReversal();
            terms.add("candidate." + IntentNaming.pascalCase(reversal.getLink()) + " != null");
            if (reversal.getBackLink() == null || reversal.getBackLink()
                                                          .isBlank()
                    || statusProperty == null || g.getFromStatus() == null || g.getFromStatus()
                                                                               .isEmpty()) {
                continue; // no back-link, or no status that says the twin is booked
            }
            String backLink = "candidate." + IntentNaming.pascalCase(reversal.getBackLink());
            String booked = String.join(" || ", g.getFromStatus()
                                                 .stream()
                                                 .map(id -> "twinStatus == " + id)
                                                 .toList());
            terms.add(backLink + " != null && java.util.Optional.ofNullable(targetRepository.findById(" + backLink + ")).map(twin -> twin."
                    + statusProperty + ").filter(twinStatus -> " + booked + ").isPresent()");
        }
        return String.join(" || ", terms.stream()
                                        .map(term -> "(" + term + ")")
                                        .toList());
    }

    /**
     * What a DERIVED (not yet saved) posting row will end up carrying for one property when the rule
     * that builds it assigns nothing there: the column's authored default, which the generated
     * repository's {@code save()} applies BEFORE the insert (#7104/#7115). The stored row reads that
     * default back while the derived one still holds {@code null}, so the amend comparison has to apply
     * it too or a redelivery is misread as an amendment and the post is rewritten on every single event
     * (#7131).
     *
     * <p>
     * Two keys are written onto the assignment/comparison map:
     * <ul>
     * <li>{@code derivedDefaultValue} - the default READ against the column's kind, which the template
     * layer renders the literal {@code same()} compares against from (issue #7406). {@code same()}
     * compares numbers by VALUE, so a numeric default needs no knowledge of the column's own Java type
     * ({@code BigDecimal} stands in for all of them, exactly as the stored side is read back at
     * whatever scale the database chose). Empty when the column carries no default.</li>
     * <li>{@code compareOnlyWhenDerived} - {@code true} for a default with no Java literal to stand in
     * for it: a date/time or binary column, whose {@code DEFAULT} reaches the DDL verbatim as a SQL
     * expression such as {@code CURRENT_DATE}, which is why the DAO template's {@code #applyDefaults()}
     * excludes it as well. The DATABASE fills it, so what the stored row holds cannot be derived at all
     * and the property says nothing for a row that does not assign it.</li>
     * </ul>
     *
     * @param target the map to write the two keys onto
     * @param entity the entity the property belongs to (the items entity, or the created document for a
     *        header assignment)
     * @param byName the model's entities by name, for the key type a relation's FK column carries
     * @param authoredKey the cell/map key as authored - a field name or a to-one relation name
     */
    private static void putDerivedDefault(Map<String, Object> target, EntityIntent entity, Map<String, EntityIntent> byName,
            String authoredKey) {
        // The reading, not the Java (issue #7406): what the column would have held is a value of the
        // column's own kind, and the `new java.math.BigDecimal(...)` the comparison applies it through
        // is the template layer's rendering of it.
        target.put("derivedDefaultValue", Map.of());
        target.put("compareOnlyWhenDerived", false);
        String type = null;
        String defaultValue = null;
        FieldIntent field = fieldOf(entity, authoredKey);
        if (field != null) {
            type = field.getType();
            defaultValue = field.getDefaultValue();
        } else {
            RelationIntent relation = relationNamed(entity, authoredKey);
            if (relation != null) {
                // A relation's `init:` IS its FK column's default (that is how the EDM emits it), and
                // the column carries the REFERENCED key - so it is that key's type, not the relation's,
                // that says how the default compares. A target this model does not hold (a cross-model
                // relation) leaves only the init's own shape to go on.
                defaultValue = relation.getInit();
                EntityIntent referenced = byName.get(relation.getTo());
                FieldIntent key = referenced == null ? null : IntentEntities.primaryKeyOf(referenced);
                type = key != null ? key.getType()
                        : defaultValue != null && defaultValue.trim()
                                                              .matches("-?\\d+") ? "long" : "string";
            }
        }
        if (defaultValue == null || defaultValue.isBlank()) {
            return;
        }
        if (field != null && "now".equals(defaultValue.trim())) {
            // `defaultValue: now` (#7603) is the moment of the create, not a constant - a month / week
            // column holds it as text, so read as a literal it would compare against the string "now".
            target.put("compareOnlyWhenDerived", true);
            return;
        }
        // Branched on the SQL type the field's `type:` becomes, which is what decides the column's Java
        // class - the same test the DAO template's #applyDefaults() makes on dataTypeJavaClass.
        switch (IntentEntities.sqlType(type)) {
            case "DATE":
            case "TIMESTAMP":
                target.put("compareOnlyWhenDerived", true);
                return;
            case "DECIMAL":
            case "INTEGER":
            case "BIGINT":
                try {
                    target.put("derivedDefaultValue", reading("number", new java.math.BigDecimal(defaultValue.trim()).toString()));
                } catch (NumberFormatException ex) {
                    // Not a number on a numeric column: the model is wrong and the repository's own
                    // default assignment is what will say so, at the create. The comparison keeps out
                    // of it rather than emitting a literal that throws inside the handler.
                    LOGGER.warn("Entity [{}] property [{}]: default [{}] is not a number - the posting amend comparison ignores it",
                            LoggedValue.of(entity.getName()), LoggedValue.of(authoredKey), LoggedValue.of(defaultValue));
                }
                return;
            case "BOOLEAN":
                String flag = defaultValue.trim();
                target.put("derivedDefaultValue", reading("boolean", Boolean.toString("true".equalsIgnoreCase(flag) || "1".equals(flag))));
                return;
            default:
                // A string default is authored either bare (what the item dialog seeds) or SQL-quoted
                // (what a working DB DEFAULT needs, since the value reaches the DDL verbatim); both
                // stand for the same stored string - the DAO template's #defaultLiteral reads it the
                // same way.
                String text = defaultValue.trim();
                if (text.length() > 1 && text.startsWith("'") && text.endsWith("'")) {
                    text = text.substring(1, text.length() - 1);
                }
                // Always a QUOTED literal, even for a default that reads as a number: the column holds
                // a string, and `same()` would compare a bare 0 against the stored "0" as unequal.
                target.put("derivedDefaultValue", reading("string", text));
                return;
        }
    }

    /**
     * What the generated {@code save()} - and, on a rewrite, {@code update()} - fills into one column
     * ITSELF, after the defaults #7131 already accounts for. A rule cell (or a {@code map:} entry)
     * writing such a column derives one value while the stored row carries another, permanently - the
     * exact #7131 symptom, reached by a different route: every redelivery reads as an amendment and
     * rewrites the whole post (#7177, #7234).
     *
     * <p>
     * Two shapes, and they are not the same defect:
     * <ul>
     * <li>{@code overwrittenOnSave} - the column is filled UNCONDITIONALLY, so the derived value never
     * STAYS in it. On every write: a field's {@code calculatedOnCreate} /
     * {@code calculatedActionOnCreate}, and an {@code aggregate: true} column of a document master that
     * its lines also declare, which {@code recalculate()} sets to the sum over the lines (#7234 - the
     * item sum the write stored against the source value the map computed, differing by a rounding, a
     * sign convention or a partially posted line set). On every REWRITE, for the one entity the posting
     * rewrites in place through {@code update()} - the created document; its lines are deleted and
     * re-inserted instead: a {@code calculatedOnUpdate} / {@code calculatedActionOnUpdate} column,
     * recomputed by the rewrite, and an {@code aggregate} or {@code readOnly} column, which
     * {@code update()} preserves from the stored row (the #6226/#6306 lost-update family's user-update
     * edition) - the derived value is written once, on the create, and discarded by every rewrite after
     * it, so after one legitimate amendment the compared cell mismatches forever. Either way the
     * property is dropped from the comparison entirely and the discarded assignment is reported - what
     * the row really carries is derived from the entity's OTHER columns, which are compared. (The other
     * unconditional fill, an entity {@code label:} recomputing its {@code Name}, cannot be reached:
     * that property is synthesized rather than authored, and the parser refuses a cell or a
     * {@code map:} key naming anything but an authored field or to-one.)</li>
     * <li>{@code compareOnlyWhenDerived} - the column is filled only when the write leaves it empty: a
     * {@code uuid} field, or a {@code number:} field (a {@code stampOn: create} allocation, or the UUID
     * placeholder a {@code stampOn: issue} carries until the issue step). A value the rule does derive
     * is stored verbatim and still says what it always said; an empty one is answered by a value no
     * handler can derive - a fresh UUID, the next number in the series - so it asserts nothing. The
     * same treatment, and the same generated helper, as a default only the database can apply.</li>
     * </ul>
     *
     * @param target the map to write the keys onto - {@code compareOnlyWhenDerived} is raised on top of
     *        what {@link #putDerivedDefault} left there, so call this after it
     * @param entity the entity the property belongs to
     * @param lines the line-items entity the generated repository resums {@code entity}'s aggregate
     *        columns from, or {@code null} when the pipeline does not treat it as a document master
     *        (see {@link IntentEntities#documentMasters})
     * @param updatedOnRewrite whether the posting rewrites a stored row of {@code entity} in place
     *        through {@code update()} - the created document - rather than deleting and re-inserting it
     *        - its lines
     * @param authoredKey the cell/map key as authored
     * @param postingName the posting whose rule writes the column, for the report
     * @param context the generation context collecting the issue, may be {@code null}
     */
    private static void putSaveTimeFill(Map<String, Object> target, EntityIntent entity, EntityIntent lines, boolean updatedOnRewrite,
            String authoredKey, String postingName, IntentGenerationContext context) {
        target.put("overwrittenOnSave", false);
        FieldIntent field = fieldOf(entity, authoredKey);
        if (field == null) {
            return; // a to-one relation: its FK carries only the init: default putDerivedDefault read
        }
        String fill = null;
        if (isSet(field.getCalculatedOnCreate()) || isSet(field.getCalculatedActionOnCreate())) {
            fill = "computes itself on create - the assigned value is discarded by the write";
        } else if (field.isAggregate() && lines != null && fieldOf(lines, field.getName()) != null) {
            fill = "resums from its " + lines.getName() + " lines on every write - the assigned value is discarded by the write";
        } else if (updatedOnRewrite && (isSet(field.getCalculatedOnUpdate()) || isSet(field.getCalculatedActionOnUpdate()))) {
            fill = "recomputes itself on every rewrite of the post - the assigned value is kept only until the first amendment";
        } else if (updatedOnRewrite && (field.isAggregate() || field.isReadOnly())) {
            fill = "preserves from the stored row on every rewrite of the post - the assigned value is kept only until the first"
                    + " amendment";
        }
        if (fill != null) {
            target.put("overwrittenOnSave", true);
            String issue = "Posting [" + postingName + "] assigns [" + entity.getName() + "." + authoredKey + "], which the repository "
                    + fill + ", so the column is left out of the amend comparison";
            LOGGER.warn(LoggedValue.of(issue));
            if (context != null) {
                context.addIssue(issue);
            }
            return;
        }
        if ("uuid".equalsIgnoreCase(field.getType()) || field.getNumber() != null) {
            target.put("compareOnlyWhenDerived", true);
        }
    }

    /**
     * The following values ({@code follows:}) of the created document that the posting does not assign
     * (#9709). A rewrite reads the whole document and writes it back, and a following value it carries
     * back counts as the caller's own, so the handler leaves these out for the repository to keep or
     * follow again. A derived one ({@code readOnly}) is computed on every write and needs no such care.
     *
     * @param entity the created document
     * @param headerAssignments the assignments the posting makes
     * @return the PascalCase property names, in declaration order
     */
    private static List<String> followingUnassigned(EntityIntent entity, List<Map<String, Object>> headerAssignments) {
        java.util.Set<Object> assigned = headerAssignments.stream()
                                                          .map(assignment -> assignment.get("targetProp"))
                                                          .collect(java.util.stream.Collectors.toSet());
        return java.util.stream.Stream.concat(entity.getFields()
                                                    .stream()
                                                    .filter(field -> isSet(field.getFollows()))
                                                    .map(FieldIntent::getName),
                entity.getRelations()
                      .stream()
                      .filter(relation -> isSet(relation.getFollows()) && !relation.isReadOnly())
                      .map(RelationIntent::getName))
                                      .map(IntentNaming::pascalCase)
                                      .filter(property -> !assigned.contains(property))
                                      .toList();
    }

    /** Whether an authored string carries a value. */
    private static boolean isSet(String value) {
        return value != null && !value.isBlank();
    }

    /**
     * The entity's relation of that name, whatever its kind - a posting cell/map key naming a relation
     * writes its FK column, and it is that column's default the comparison needs.
     *
     * @param entity the owning entity
     * @param name the authored relation name
     * @return the relation, or {@code null}
     */
    private static RelationIntent relationNamed(EntityIntent entity, String name) {
        if (entity.getRelations() == null || name == null) {
            return null;
        }
        for (RelationIntent relation : entity.getRelations()) {
            if (name.equalsIgnoreCase(relation.getName())) {
                return relation;
            }
        }
        return null;
    }

    /**
     * Test hook: the postings that also render a period-reopen sweep.
     */
    static List<Map<String, Object>> buildPostingReopensForTest(IntentModel model) {
        return buildPostingReopens(buildPostingsForTest(model));
    }

    /**
     * Test hook: build the postings glue without a repository (convention fallbacks, deterministic).
     */
    static List<Map<String, Object>> buildPostingsForTest(IntentModel model) {
        return buildPostings(model, IntentEntities.byName(model), IntentEntities.compositionParents(model), IntentSettings.parse("{}"),
                null);
    }

    /**
     * The entity's document-items child - its LINES, through the one shared resolution every consumer
     * must agree on ({@code function: DocumentItem}, else the {@code *Item} name, else the sole child,
     * else the first declared). A hash-ordered scan for "some composition child" let a posting emit its
     * lines into a document's snapshot/allocation child instead (#7027).
     */
    private static EntityIntent compositionChild(EntityIntent entity, IntentModel model) {
        return entity == null ? null : IntentEntities.documentItemsChild(entity.getName(), model.getEntities());
    }

    /**
     * The line-items entity the generated repository resums {@code entity}'s {@code aggregate: true}
     * columns from on every write, or {@code null} when the pipeline does not treat it as a document
     * master. Resolved through {@link IntentEntities#documentMasters} - the rule the document layout,
     * and so the DAO's {@code documentMaster}, is emitted by - and deliberately NOT through
     * {@link #compositionChild}: that broader resolution also names a sole or first composition child
     * whose master keeps the master-detail layout, where nothing resums anything (#7234).
     *
     * @param entity the entity whose aggregates may be resummed, may be {@code null}
     * @param documentMasters the model's document masters, by name
     * @param byName the model's entities by name
     * @return the lines entity, or {@code null}
     */
    private static EntityIntent linesOf(EntityIntent entity, Map<String, String> documentMasters, Map<String, EntityIntent> byName) {
        String lines = entity == null ? null : documentMasters.get(entity.getName());
        return lines == null ? null : byName.get(lines);
    }

    /** The entity's field by authored name (case-insensitive), or null. */
    private static FieldIntent fieldOf(EntityIntent entity, String name) {
        if (entity.getFields() == null || name == null) {
            return null;
        }
        for (FieldIntent field : entity.getFields()) {
            if (name.equalsIgnoreCase(field.getName())) {
                return field;
            }
        }
        return null;
    }

    /**
     * A posting header assignment: a bare source property name copies it; a value containing
     * {@code {prop}} placeholders becomes a Java string concatenation; anything else is a literal.
     */
    /**
     * The reading of a conditional {@code rule(by: ..., cases: ..., default: ...)} account reference
     * (#6534), which the template layer renders into a null-safe classifier ternary reading the
     * resolved {@code ruleRow}'s column chosen by the source's {@code by} value. The classifier is read
     * through the SDK {@code Calc} evaluator (null-safe, the same reader the {@code when} guard uses),
     * each case key compared as a {@code BigDecimal}; an unmatched value falls to the {@code default}
     * column, or to {@code null} (which the generated handler null-guards → the posting skips to the
     * unposted worklist).
     */
    private static Map<String, Object> conditionalRuleReading(PostingRuleSelector selector) {
        List<Map<String, Object>> cases = new ArrayList<>();
        for (Map.Entry<String, String> caseEntry : selector.cases()
                                                           .entrySet()) {
            cases.add(Readings.ruleCaseOf(caseEntry.getKey(), IntentNaming.pascalCase(caseEntry.getValue())));
        }
        return Readings.ruleCase(IntentNaming.pascalCase(selector.by()), "source", cases,
                selector.defaultColumn() != null ? IntentNaming.pascalCase(selector.defaultColumn()) : null);
    }

    /**
     * The period lock of a posting's TARGET, carried onto the posting itself (issue #7703).
     *
     * <p>
     * {@code immutableInPeriod} is enforced in the target's generated repository (#7590), so a posting
     * dated inside a closed period was refused there - asynchronously, after the source had already
     * committed its transition. The issuer saw a 200, the handler's listener logged the refusal, and
     * the document stayed unposted for good: reopening the period published nothing the posting listens
     * to. A register of the TARGET's own model has all its facts local, and they travel with the
     * posting: the handler asks before it writes and says what it skipped, and the reopen sweep built
     * from the same keys re-runs it. A register of ANOTHER model ({@code immutableInPeriod.model},
     * #8687) travels as its model and name only ({@code periodRegisterModel}): the handler asks it at
     * runtime through {@code PeriodRegisters.isClosed}, and the sweep binds the topic the register's
     * model relays a reopening on, {@code PeriodRegisters.reopenedTopic} (#8755). The same keys serve a
     * {@code posts:} row (#8772).
     *
     * <p>
     * {@code periodSourceDateProperty} is the source column the locked date is copied FROM, emitted
     * only when the authored {@code map:} cell is a plain copy. That is what lets the sweep ask for
     * just the documents the reopened period covers; an expression leaves it empty and the sweep falls
     * back to the posting's own status guard.
     *
     * @param e the posting descriptor
     * @param creates the target entity
     * @param byName all local entities by name
     * @param compositionParents composition-parent map
     * @param model the intent
     * @param assignments the cells assigned on the target, already built
     * @param targetKey the key naming each cell's target property ({@code targetProp} for a posting's
     *        header, {@code field} for a {@code posts:} row)
     */
    private static void putPostingPeriodLock(Map<String, Object> e, EntityIntent creates, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, IntentModel model, List<Map<String, Object>> assignments, String targetKey) {
        PeriodLockIntent lock = creates == null ? null : creates.getImmutableInPeriod();
        if (lock != null && lock.getModel() != null && lock.getPeriod() != null && lock.getDate() != null) {
            // A register of another model (#8687, #8755): its facts are not readable from here, so the
            // posting asks it at runtime by model and name (PeriodRegisters.isClosed), exactly as the
            // target's own repository does, and its sweep binds the model-agnostic topic the register's
            // model relays a reopening on (PeriodRegisters.reopenedTopic).
            String dateProperty = IntentNaming.pascalCase(lock.getDate());
            e.put("periodRegisterEntity", lock.getPeriod());
            e.put("periodRegisterModel", lock.getModel());
            e.put("periodDateProperty", dateProperty);
            e.put("periodSourceDateProperty", sourceCopyOf(assignments, targetKey, dateProperty));
            return;
        }
        EntityIntent register = lock == null ? null : byName.get(lock.getPeriod());
        PeriodIntent period = register == null ? null : register.getPeriod();
        RelationIntent status = register == null ? null : LifecycleStages.statusRelation(register);
        if (period == null || status == null) {
            return; // no lock, or a register the parser already refused
        }
        String dateProperty = IntentNaming.pascalCase(lock.getDate());
        e.put("periodRegisterEntity", register.getName());
        e.put("periodRegisterPerspective", IntentEntities.resolvePerspective(register.getName(), compositionParents, model));
        e.put("periodRegisterKeyField", IntentEntities.keyFieldName(register));
        e.put("periodStartProperty", IntentNaming.pascalCase(period.getStart()));
        e.put("periodEndProperty", IntentNaming.pascalCase(period.getEnd()));
        e.put("periodStatusProperty", IntentNaming.pascalCase(status.getName()));
        e.put("periodClosedValues", closedStatusIds(period.getClosedWhen()));
        e.put("periodDateProperty", dateProperty);
        e.put("periodSourceDateProperty", sourceCopyOf(assignments, targetKey, dateProperty));
    }

    /**
     * The statuses a status-guarded posting HOLDS in (issue #8243), comma-joined: the one its event
     * fires on, then - when that status is classified {@code stage: live} - every {@code live} status
     * seeded after it.
     *
     * <p>
     * The event fires on the transition INTO the guard status, so a document that moved on while its
     * period was closed (issued, then sent and paid) stood in a later status when the period reopened,
     * and a sweep keyed on the guard status never offered it again. A posting that fires when a
     * document becomes live is meant to stand while it stays live, and a later live status is one the
     * document reached THROUGH the guard status - seed order is the flow order, as for the status
     * stepper. Nothing else is held: a draft (never issued, or sent back - its next arrival posts it),
     * a cancelled or a void one (the reversal's to answer for), a live status seeded before the guard
     * (a posting on PAID does not book an invoice that is only ISSUED), and every status of a
     * nomenclature nobody classified - nothing there says what the status means, so the guard status
     * alone is held. The classification is the source model's own: its seeds for a local source, its
     * {@code .model} for a cross-model one.
     *
     * @param guardProperty the guarded source property, empty when the posting has no guard
     * @param guardValue the seed id the event guard names, empty when the posting has no guard
     * @param statusProperty the source's status property, {@code null} when it has none
     * @param live the source nomenclature's {@code live} seed ids in seed order, empty when
     *        unclassified
     * @return the held seed ids, comma-joined, the guard status first
     */
    private static String heldStatusValues(String guardProperty, String guardValue, String statusProperty, List<Integer> live) {
        if (guardValue.isEmpty() || !guardProperty.equals(statusProperty)) {
            return guardValue;
        }
        int guard = live.indexOf(Integer.valueOf(guardValue));
        return guard < 0 ? guardValue
                : String.join(",", live.subList(guard, live.size())
                                       .stream()
                                       .map(String::valueOf)
                                       .toList());
    }

    /** The seeded ids a {@code closedWhen} expression names, in authored order. */
    private static String closedStatusIds(String expression) {
        List<String> ids = new ArrayList<>();
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("==\\s*(\\d+)")
                                                                 .matcher(expression == null ? "" : expression);
        while (matcher.find()) {
            ids.add(matcher.group(1));
        }
        return String.join(",", ids);
    }

    /**
     * The SOURCE property a cell copies verbatim into the given target column, or the empty string when
     * the cell is anything else - a literal, a template, an expression, an item's column. Only a plain
     * copy can be asked of the source as a query.
     */
    private static String sourceCopyOf(List<Map<String, Object>> assignments, String targetKey, String targetProperty) {
        for (Map<String, Object> assignment : assignments) {
            if (!targetProperty.equals(assignment.get(targetKey))) {
                continue;
            }
            if (assignment.get("reading") instanceof Map<?, ?> reading && "read".equals(reading.get("kind"))
                    && "source".equals(reading.get("owner"))) {
                return String.valueOf(reading.get("property"));
            }
            return "";
        }
        return "";
    }

    /**
     * The period-reopen sweeps: one per posting whose target carries {@code immutableInPeriod} (issue
     * #7703).
     *
     * <p>
     * A posting the lock refuses leaves the source on the unposted worklist, and nothing used to bring
     * it back - the register's reopening publishes on the REGISTER's topic, which the posting does not
     * listen to. The sweep does, and re-runs the posting for the documents that period covers. It is
     * the same descriptor the posting itself renders from, so the two can never disagree about which
     * documents qualify; the follower twin is left out, since an edit's rewrite is not what a reopening
     * is missing - the first post is.
     *
     * @param postings the posting descriptors
     * @return the descriptors that also render a sweep, in posting order
     */
    private static List<Map<String, Object>> buildPostingReopens(List<Map<String, Object>> postings) {
        List<Map<String, Object>> reopens = new ArrayList<>();
        for (Map<String, Object> posting : postings) {
            if (posting.get("periodRegisterEntity") == null || Boolean.TRUE.equals(posting.get("followsSource"))) {
                continue;
            }
            String className = String.valueOf(posting.get("className"));
            if (posting.get("periodRegisterModel") != null) {
                // A register of another model (#8755) moves on that model's topics, which nothing here
                // can name: its model relays every reopening onto ONE topic keyed by the model and the
                // register (PeriodRegisters.reopenedTopic), whichever channel moved it.
                reopens.add(reopen(posting, className + "PostingReopen", ""));
                continue;
            }
            // BOTH channels a register's status moves on, because the two are disjoint: a
            // `transitions:` button publishes -transitioned and nothing else, a plain REST update
            // publishes -updated and nothing else, and a period is legitimately reopened either way.
            // One sweep per channel, from the one descriptor (the settlementListeners fan-out), so
            // neither can drift; the sweep is a store-driven recompute, so a period edit that is not
            // a reopening costs one query and nothing else.
            reopens.add(reopen(posting, className + "PostingReopen", "-transitioned"));
            reopens.add(reopen(posting, className + "PostingReopenOnUpdate", "-updated"));
        }
        return reopens;
    }

    /**
     * One sweep of a posting: the posting's own descriptor plus the class and channel it renders as.
     */
    private static Map<String, Object> reopen(Map<String, Object> posting, String className, String topicSuffix) {
        Map<String, Object> reopen = new LinkedHashMap<>(posting);
        reopen.put("reopenClassName", className);
        reopen.put("reopenTopicSuffix", topicSuffix);
        return reopen;
    }

    /**
     * One header assignment of a posting: a copy of a source property, a text, or a literal. A text
     * (#9697) is a catalog message under {@code textKey}, written in the application's language. A
     * constant given to a relation is the key of its target, of the SQL type {@code keySqlType}.
     */
    private static Map<String, Object> postingAssignment(String targetProperty, String value, String keySqlType, String textKey) {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("targetProp", IntentNaming.pascalCase(targetProperty));
        String v = value == null ? "" : value.trim();
        if (v.matches("\\w+") && !v.matches("\\d+")) {
            a.put("reading", Readings.read("source", IntentNaming.pascalCase(v)));
        } else if (WrittenTexts.isText(v)) {
            a.put("reading", writtenText(textKey, v, token -> Readings.read("source", IntentNaming.pascalCase(token))));
        } else {
            a.put("reading", relationKey(literalReading(v), keySqlType));
        }
        return a;
    }

    /**
     * A text written into a record (#9697): the catalog message under {@code key}, each token's value
     * read by {@code value} as its named parameter.
     */
    private static Map<String, Object> writtenText(String key, String text,
            java.util.function.Function<String, Map<String, Object>> value) {
        List<Map<String, Object>> params = new ArrayList<>();
        for (String token : WrittenTexts.tokens(text)) {
            params.add(Readings.param(token, value.apply(token)));
        }
        return Readings.message(key, text, params);
    }

    /**
     * A bare constant as a reading (issue #7425): a whole number in its own spelling, else a string -
     * the same rule {@link #javaLiteral} applies where a literal is still written for a template that
     * appends it to a {@code Criteria}.
     */
    private static Map<String, Object> literalReading(String value) {
        return value.matches("-?\\d+") ? Readings.number(value) : Readings.string(value);
    }

    /**
     * The local variable names the two create-from templates declare around a one-hop load.
     *
     * <p>
     * A hop's load is declared in a local named after the RELATION - that is what the shared resolver
     * embeds in the read it renders, and seven templates already render it that way. So a relation
     * named like one of these would emit a second declaration of a name already in scope: a Java
     * compile error on the generated file, loud but with nothing explaining it. Naming the collision
     * here turns that into a message about the model.
     *
     * <p>
     * The list is AUTHORED against {@code Generate.java.template} and {@code Job.java.template}, and
     * comparison is case-SENSITIVE because Java locals are: a relation called {@code Status} does not
     * collide with a local called {@code status}. Drift is safe in one direction only, which is the
     * direction it can drift: a name missing here behaves exactly as it does today (the compile error),
     * while nothing that compiles is ever refused.
     */
    private static final Set<String> CREATE_FROM_LOCALS = Set.of("source", "sourceId", "sourceRepository", "target", "saved", "savedTarget",
            "existing", "candidate", "item", "raw", "values", "req", "id", "entity", "rows", "day", "monthEnd", "recordUrl", "inboxUrl",
            "subject", "body", "document", "part", "parts", "from", "to");

    /**
     * The extra locals a schedule's escalation ladder (issue #7276) declares in the same scope. Kept
     * apart from {@link #CREATE_FROM_LOCALS} deliberately: they exist only where an {@code escalate:}
     * block does, and folding them in would refuse a perfectly ordinary relation named {@code Level} on
     * every create-from that never declares one.
     */
    private static final Set<String> ESCALATION_LOCALS =
            Set.of(NotificationSupport.ESCALATION_LOCAL, "escalationCandidate", "overdueDays", "level");

    /**
     * The first one-hop load whose local would collide with a name the template already declares, or
     * {@code null} when none does.
     */
    private static String collidingLocal(List<NotificationSupport.RelationLoad> loads) {
        return collidingLocal(loads, CREATE_FROM_LOCALS);
    }

    /** The first load whose local is one of the given reserved names, or {@code null} when none is. */
    private static String collidingLocal(List<NotificationSupport.RelationLoad> loads, Set<String> reserved) {
        for (NotificationSupport.RelationLoad load : loads) {
            if (reserved.contains(load.local())) {
                return load.local();
            }
        }
        return null;
    }

    /**
     * Whether a {@code map} value is a one-hop {@code relation.field} path rather than a direct
     * property of the source. A property name never carries a dot, so the dot alone decides.
     */
    private static boolean isHop(String value) {
        return value != null && value.indexOf('.') >= 0;
    }

    /**
     * The first {@code map} entry whose source is a one-hop path, rendered for a message, or
     * {@code null} when every source is a direct property. Used to refuse a hop where the source entity
     * is not resolvable here at all - a cross-model source, whose relations live in the owner's
     * {@code .model}.
     */
    private static String firstHop(Map<String, String> map) {
        if (map == null) {
            return null;
        }
        for (Map.Entry<String, String> entry : map.entrySet()) {
            if (isHop(entry.getValue())) {
                return entry.getKey() + " -> " + entry.getValue();
            }
        }
        return null;
    }

    /** A YAML scalar as a Java literal: numbers bare, everything else a quoted string. */
    private static String javaLiteral(Object value) {
        // A Boolean written as a String would filter a boolean column with the text "true" and match
        // nothing. Statuses arrive already resolved to ids, so a lifecycle filter takes the bare integer
        // branch. The quoted branch goes through the ONE escape helper (dirigible #7287) - a local
        // backslash-then-quote pass survived a quote but not a newline, which closes the literal too.
        if (value instanceof Boolean) {
            return String.valueOf(value);
        }
        String v = String.valueOf(value);
        if (v.matches("-?\\d+")) {
            return v;
        }
        return '"' + JavaLiterals.escape(v) + '"';
    }

    /**
     * The target field assignments for a generate mapping, each as a READING (issue #7425): a
     * {@code map} entry copies a source property ({@code <sourceVar>.<Prop>}); a {@code defaults} entry
     * sets {@code now} (today's date, in the target field's own shape - see {@code literalReading}) or
     * a literal. The template layer renders the Java, so the Velocity template only emits
     * {@code target.<prop> = <expr>;} - no expression logic in the template.
     *
     * <p>
     * This overload takes no hop resolver, so a dotted {@code map} value keeps the reading it always
     * had. It serves the item / child mappings, whose source is the row being cloned - the parser
     * refuses a hop there, because one load per row is a different shape from the create-from's single
     * load.
     */
    private static List<Map<String, Object>> assignments(Map<String, String> map, Map<String, String> defaults, String sourceVar,
            Function<String, String> temporalKinds, Function<String, String> relationKeys) {
        return assignments(map, defaults, sourceVar, temporalKinds, relationKeys, null);
    }

    /**
     * The same pre-rendering, with a resolver that lets a {@code map} value be a one-hop
     * {@code relation.field} of the source. A direct property is read off the source row the generated
     * code already holds; a hop is read off the RELATED row, through the null-guarded access the
     * notification resolver renders - and registering it with that resolver is what puts the
     * load-by-foreign-key in the template's {@code relationLoads}. Both call sites therefore bind
     * {@code relationLoads} from {@code hops.loads()} right after calling this.
     *
     * @return the assignments, or {@code null} when a hop cannot be resolved - the caller reports that
     *         and skips the entry rather than emitting a read that does not compile
     */
    private static List<Map<String, Object>> assignments(Map<String, String> map, Map<String, String> defaults, String sourceVar,
            Function<String, String> temporalKinds, Function<String, String> relationKeys, NotificationSupport.Resolver hops) {
        List<Map<String, Object>> list = new ArrayList<>();
        if (map != null) {
            for (Map.Entry<String, String> entry : map.entrySet()) {
                if (entry.getValue() == null || entry.getValue()
                                                     .isBlank()) {
                    continue;
                }
                String value = entry.getValue()
                                    .trim();
                Map<String, Object> reading =
                        hops != null && isHop(value) ? hops.reading(value) : Readings.read(sourceVar, IntentNaming.pascalCase(value));
                if (reading == null) {
                    return null;
                }
                list.add(assignment(entry.getKey(), reading));
            }
        }
        if (defaults != null) {
            for (Map.Entry<String, String> entry : defaults.entrySet()) {
                if (entry.getValue() == null || entry.getValue()
                                                     .isBlank()) {
                    continue;
                }
                String property = IntentNaming.pascalCase(entry.getKey());
                list.add(assignment(entry.getKey(),
                        relationKey(literalReading(entry.getValue(), temporalKinds.apply(property)), relationKeys.apply(property))));
            }
        }
        return list;
    }

    /**
     * Like {@code assignments} but a NUMERIC literal default renders as a {@code BigDecimal} - the
     * child shapes (hours, amounts) are decimal columns, and a bare int literal does not convert to the
     * generated {@code BigDecimal} field.
     */
    private static List<Map<String, Object>> childAssignments(Map<String, String> map, Map<String, String> defaults, String sourceVar,
            Function<String, String> temporalKinds, Function<String, String> relationKeys) {
        Map<String, String> typedDefaults = new LinkedHashMap<>();
        if (defaults != null) {
            typedDefaults.putAll(defaults);
        }
        List<Map<String, Object>> list = assignments(map, java.util.Map.of(), sourceVar, temporalKinds, relationKeys);
        for (Map.Entry<String, String> entry : typedDefaults.entrySet()) {
            if (entry.getValue() == null || entry.getValue()
                                                 .isBlank()) {
                continue;
            }
            String property = IntentNaming.pascalCase(entry.getKey());
            Map<String, Object> reading = literalReading(entry.getValue(), temporalKinds.apply(property));
            // A to-one relation default is a foreign-key ID - the generated field is an Integer or a Long, so
            // the decimal-column reading below would not even compile against it.
            String keyType = relationKeys.apply(property);
            if (keyType != null) {
                reading = relationKey(reading, keyType);
            } else if ("number".equals(reading.get("kind")) && !reading.containsKey("type")) {
                reading = Readings.number(String.valueOf(reading.get("text")), "decimal");
            }
            list.add(assignment(entry.getKey(), reading));
        }
        return list;
    }

    /**
     * The SQL type of the key behind each to-one relation of a target, by the relation's pascal-cased
     * name; {@code null} for any other property. A target of this model is read off its intent
     * relations, one of another model off the owner {@code .model}'s widget types (the edm generator
     * gives every to-one FK the DROPDOWN - or, for the EntityStatus one, DOCUMENT_STATUS - widget, so
     * the owner model carries the fact without a new attribute). A relation is resolved only when it is
     * asked for.
     */
    private static Function<String, String> relationKeys(EntityIntent local, CrossModelSupport.TargetInfo target, IntentModel model,
            Map<String, EntityIntent> byName, IntentGenerationContext context) {
        return property -> {
            RelationIntent relation = relationOfProperty(local, property);
            if (relation != null) {
                return CrossModelSupport.keySqlType(relation, model, byName, context);
            }
            if (target == null || target.propertyWidgets() == null) {
                return null;
            }
            // MULTISELECT is deliberately excluded: a subset relation's property is a plain VARCHAR value
            // list, never an FK.
            String widget = target.propertyWidgets()
                                  .get(property);
            return "DROPDOWN".equals(widget) || "DOCUMENT_STATUS".equals(widget) ? target.propertyTypes()
                                                                                         .getOrDefault(property, "INTEGER")
                    : null;
        };
    }

    /**
     * The reading of a constant given to a relation: a whole number is typed where the key of the
     * relation's target is a {@code long} (#9827) - a bare one is an int, which a {@code Long} does not
     * take. Every other reading, and an integer key's, is left as it is.
     */
    private static Map<String, Object> relationKey(Map<String, Object> reading, String keySqlType) {
        boolean bareNumber = "number".equals(reading.get("kind")) && !reading.containsKey("type");
        return bareNumber && "BIGINT".equals(keySqlType) ? Readings.number(String.valueOf(reading.get("text")), "long") : reading;
    }

    /**
     * The rendering-relevant type of a target line-items cell: its logical {@code kind} ({@code string}
     * / {@code decimal} / {@code double} / {@code integer} / {@code long} / {@code boolean} /
     * {@code date} / {@code timestamp} / {@code month} / {@code week} / {@code unknown}), the decimal
     * {@code scale} (for the {@code Calc} rounding of a numeric cell) and whether the cell is a to-one
     * {@code relation} (a foreign-key copy, not an arithmetic value).
     */
    private record CellMeta(String kind, int scale, boolean relation) {
    }

    /**
     * The cell metas of a SAME-model target items child, read from its intent fields / to-one
     * relations.
     */
    private static Map<String, CellMeta> localCellMetas(EntityIntent itemEntity) {
        Map<String, CellMeta> metas = new LinkedHashMap<>();
        if (itemEntity.getRelations() != null) {
            for (RelationIntent relation : itemEntity.getRelations()) {
                boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
                if (toOne && relation.getName() != null) {
                    metas.put(IntentNaming.pascalCase(relation.getName()), new CellMeta("relation", 0, true));
                }
            }
        }
        if (itemEntity.getFields() != null) {
            for (FieldIntent field : itemEntity.getFields()) {
                if (field.getName() == null || field.getType() == null) {
                    continue;
                }
                int scale = field.getScale() != null ? field.getScale() : 2;
                metas.put(IntentNaming.pascalCase(field.getName()), new CellMeta(kindOfIntentType(field.getType()), scale, false));
            }
        }
        return metas;
    }

    /** The cell metas of a CROSS-model target items child, read from the owner {@code .model}. */
    private static Map<String, CellMeta> crossModelCellMetas(CrossModelSupport.ItemsChildInfo child) {
        Map<String, CellMeta> metas = new LinkedHashMap<>();
        for (Map.Entry<String, String> property : child.propertyTypes()
                                                       .entrySet()) {
            String name = property.getKey(); // owner .model property names are already PascalCase
            if (child.relationProperties()
                     .contains(name)) {
                metas.put(name, new CellMeta("relation", 0, true));
                continue;
            }
            String widget = child.propertyWidgets()
                                 .get(name);
            String kind;
            if ("MONTH".equals(widget)) {
                kind = "month";
            } else if ("WEEK".equals(widget)) {
                kind = "week";
            } else {
                kind = kindOfJdbcType(property.getValue());
            }
            int scale = child.propertyScales()
                             .getOrDefault(name, 2);
            metas.put(name, new CellMeta(kind, scale, false));
        }
        return metas;
    }

    /** Logical cell kind for an intent field type (same-model target). */
    private static String kindOfIntentType(String type) {
        return switch (type.toLowerCase(java.util.Locale.ROOT)) {
            case "string", "text", "uuid" -> "string";
            case "integer", "int" -> "integer";
            case "long" -> "long";
            case "decimal" -> "decimal";
            case "double" -> "double";
            case "boolean" -> "boolean";
            case "date" -> "date";
            case "timestamp" -> "timestamp";
            case "month" -> "month";
            case "week" -> "week";
            default -> "unknown";
        };
    }

    /**
     * Logical cell kind for a JDBC {@code dataType} (cross-model target, read from the owner .model).
     */
    private static String kindOfJdbcType(String dataType) {
        return switch (dataType == null ? "" : dataType.toUpperCase(java.util.Locale.ROOT)) {
            case "VARCHAR", "CHAR", "CLOB", "LONGVARCHAR", "NVARCHAR" -> "string";
            case "DECIMAL", "NUMERIC" -> "decimal";
            case "DOUBLE", "REAL", "FLOAT" -> "double";
            case "INTEGER", "SMALLINT", "TINYINT" -> "integer";
            case "BIGINT" -> "long";
            case "BOOLEAN", "BIT" -> "boolean";
            case "DATE" -> "date";
            case "TIMESTAMP", "TIME" -> "timestamp";
            default -> "unknown";
        };
    }

    /**
     * PascalCase names of the source entity's fields + to-one relations (drives string-cell
     * copy/interpolation).
     */
    private static java.util.Set<String> sourceProperties(EntityIntent source) {
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        if (source == null) {
            return names;
        }
        if (source.getFields() != null) {
            for (FieldIntent field : source.getFields()) {
                if (field.getName() != null) {
                    names.add(IntentNaming.pascalCase(field.getName()));
                }
            }
        }
        if (source.getRelations() != null) {
            for (RelationIntent relation : source.getRelations()) {
                if (relation.getName() != null) {
                    names.add(IntentNaming.pascalCase(relation.getName()));
                }
            }
        }
        return names;
    }

    /**
     * Render the computed line-items ({@code itemLines}, issue #6555): one entry per synthetic line,
     * each {@code {guardReading, assigns:[{targetProp, reading}]}} - the same shape a posting item row
     * uses, so the template stays logic-free. Every reading runs over the loaded {@code source} master.
     * A {@code when} cell becomes the row guard.
     */
    private static List<Map<String, Object>> computedItemLines(String subject, List<Map<String, String>> rows, Map<String, CellMeta> metas,
            java.util.Set<String> sourceProps, java.util.function.BiFunction<Integer, String, String> textKeys) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (rows == null) {
            return out;
        }
        int lineNumber = 0;
        for (Map<String, String> row : rows) {
            lineNumber++;
            Map<String, Object> rendered = new LinkedHashMap<>();
            List<Map<String, Object>> assigns = new ArrayList<>();
            Map<String, Object> guard = Map.of();
            for (Map.Entry<String, String> cell : row.entrySet()) {
                String value = cell.getValue() == null ? ""
                        : cell.getValue()
                              .trim();
                if ("when".equalsIgnoreCase(cell.getKey())) {
                    guard = computedGuard(subject + " item line " + lineNumber, value);
                    continue;
                }
                CellMeta meta = metas.get(IntentNaming.pascalCase(cell.getKey()));
                assigns.add(assignment(cell.getKey(),
                        computedCellReading(value, meta, sourceProps, textKeys.apply(lineNumber, cell.getKey()))));
            }
            rendered.put("guardReading", guard);
            rendered.put("assigns", assigns);
            out.add(rendered);
        }
        return out;
    }

    /**
     * A single computed-line cell as a reading over {@code source} (issue #7425): a to-one relation
     * copies the source foreign key ({@code source.<Prop>}, issue #6533 parity); a numeric field is a
     * {@code Calc} arithmetic expression rounded to its scale (integer/long narrowed off the
     * {@code BigDecimal}); a string field is a {@code {field}}-interpolated concatenation, a bare
     * source-property copy, or a quoted literal; a {@code month}/{@code week}/date/boolean field takes
     * {@code now} / a literal.
     */
    private static Map<String, Object> computedCellReading(String value, CellMeta meta, java.util.Set<String> sourceProps, String textKey) {
        String v = value == null ? "" : value.trim();
        if (meta != null && meta.relation()) {
            return Readings.read("source", IntentNaming.pascalCase(v));
        }
        String kind = meta == null ? "unknown" : meta.kind();
        int scale = meta == null ? 2 : meta.scale();
        switch (kind) {
            case "decimal":
                return Readings.calc(v, "source", scale, null);
            case "double":
                return Readings.calc(v, "source", scale, "double");
            case "integer":
                return Readings.calc(v, "source", 0, "int");
            case "long":
                return Readings.calc(v, "source", 0, "long");
            case "boolean":
            case "date":
            case "timestamp":
            case "month":
            case "week": {
                // A bare source property copies it (e.g. a date carried over from the source); otherwise
                // `now` / a literal in the field's own shape (month -> YYYY-MM, week -> YYYY-Www, else
                // LocalDate / boolean / quoted string).
                Map<String, Object> copy = bareSourceCopy(v, sourceProps);
                return copy != null ? copy : literalReading(v, kind);
            }
            case "string":
                return stringCellReading(v, sourceProps, textKey);
            default:
                // unknown: only when a cross-model item child is unresolved (null-context unit tests);
                // best effort - an arithmetic-looking value is numeric, otherwise a string.
                return v.matches("[\\w.]*[-+*/()][\\w.+\\-*/() ]*") ? Readings.calc(v, "source", scale, null)
                        : stringCellReading(v, sourceProps, textKey);
        }
    }

    /**
     * A string cell: a text with {@code {field}} placeholders is a catalog message under
     * {@code textKey} (#9697), the source values its parameters; a bare identifier that IS a source
     * property copies it ({@code source.<Prop>}); anything else is a literal (so a plain caption like
     * {@code "Consulting services"} is NOT read as a field).
     */
    private static Map<String, Object> stringCellReading(String v, java.util.Set<String> sourceProps, String textKey) {
        if (WrittenTexts.isText(v)) {
            return writtenText(textKey, v, token -> Readings.read("source", IntentNaming.pascalCase(token)));
        }
        Map<String, Object> copy = bareSourceCopy(v, sourceProps);
        return copy != null ? copy : Readings.string(v);
    }

    /**
     * {@code source.<Prop>} when {@code v} is a bare identifier naming a source property, else null.
     */
    private static Map<String, Object> bareSourceCopy(String v, java.util.Set<String> sourceProps) {
        if (v.matches("[A-Za-z_]\\w*") && sourceProps.contains(IntentNaming.pascalCase(v))) {
            return Readings.read("source", IntentNaming.pascalCase(v));
        }
        return null;
    }

    /**
     * A {@code when} row guard - a posting item row's or a computed line's - as the reading over
     * {@code source} of its terms, ANDed (dirigible #7993): a number term is a null-safe {@code Calc}
     * comparison, a string term an equality. A guard that does not read fails the Generate - the parser
     * refuses one, so reaching here means it was let through, and an unread guard must never become
     * "always".
     *
     * @param subject the message prefix naming the posting (or the generate) and the row
     * @param value the authored guard
     * @return the reading
     */
    private static Map<String, Object> computedGuard(String subject, String value) {
        List<CheckSupport.SourceTerm> terms = CheckSupport.sourceTerms(value);
        if (terms == null) {
            throw new IntentValidationException(List.of(subject + " when [" + value + "] does not read as a guard over the source"));
        }
        List<Map<String, Object>> readings = new ArrayList<>();
        for (CheckSupport.SourceTerm term : terms) {
            String property = IntentNaming.pascalCase(term.property());
            boolean equality = "==".equals(term.op()) || "!=".equals(term.op());
            readings.add(term.text() ? Readings.textCompare("source", property, "==".equals(term.op()), term.literal())
                    : equality ? Readings.calcCompare("source", property, "==".equals(term.op()), term.literal())
                            : Readings.calcOrder("source", property, term.op(), term.literal()));
        }
        return readings.size() == 1 ? readings.get(0) : Readings.all(readings);
    }

    /** The logical kinds a {@code now} default renders in the field's own shape. */
    private static final java.util.Set<String> TEMPORAL_KINDS = java.util.Set.of("date", "timestamp", "month", "week");

    /**
     * The widget an EDM property carries -> the logical temporal kind, or null for a non-temporal one.
     */
    private static String temporalKindOfWidget(String widget) {
        return switch (widget == null ? "" : widget) {
            case "MONTH" -> "month";
            case "WEEK" -> "week";
            case "DATE" -> "date";
            case "DATETIME-LOCAL" -> "timestamp";
            default -> null;
        };
    }

    /**
     * The logical temporal kind of the TARGET entity's fields, for the type-aware {@code now} default:
     * PascalCase property name -> {@code date} / {@code timestamp} / {@code month} / {@code week};
     * anything else absent (null). A same-model target reads its intent fields directly; a cross-model
     * target reads the owner model's widget types through
     * {@link CrossModelSupport.TargetInfo#propertyWidgets()} - the {@code .model} is the only
     * cross-model carrier of the LOGICAL type, since month/week are plain VARCHAR at the JDBC level.
     * Every temporal kind is carried, not only the two that render as a String: a {@code timestamp}
     * property is a {@code java.time.Instant} on the generated entity, so the untyped
     * {@code LocalDate.now()} does not compile against it either. An unresolved target (unit test /
     * convention fallback) keeps the untyped behavior.
     */
    private static java.util.function.Function<String, String> temporalKinds(EntityIntent local, CrossModelSupport.TargetInfo target) {
        Map<String, String> kinds = new LinkedHashMap<>();
        if (local != null && local.getFields() != null) {
            for (FieldIntent field : local.getFields()) {
                if (field.getName() == null || field.getType() == null) {
                    continue;
                }
                String kind = kindOfIntentType(field.getType());
                if (TEMPORAL_KINDS.contains(kind)) {
                    kinds.put(IntentNaming.pascalCase(field.getName()), kind);
                }
            }
        }
        if (target != null && target.propertyWidgets() != null) {
            for (Map.Entry<String, String> widget : target.propertyWidgets()
                                                          .entrySet()) {
                String kind = temporalKindOfWidget(widget.getValue());
                if (kind != null) {
                    kinds.put(widget.getKey(), kind);
                }
            }
        }
        return kinds::get;
    }

    private static Map<String, Object> assignment(String targetProperty, Map<String, Object> reading) {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("targetProp", IntentNaming.pascalCase(targetProperty));
        a.put("reading", reading);
        return a;
    }

    /**
     * The reading of a {@code defaults} value (issue #7425): {@code now} -> today's value in the TARGET
     * field's own shape - a {@code month} field gets the {@code YYYY-MM} string, a {@code week} field
     * the {@code YYYY-Www} ISO-week string, a {@code timestamp} field the {@code Instant} of the
     * moment, anything else today's {@code LocalDate}. The shape is not cosmetic: month/week are plain
     * {@code String} properties on the generated entity and a timestamp is a {@code java.time.Instant},
     * so the untyped {@code LocalDate.now()} would not even compile against any of them. An integer /
     * decimal / boolean literal -> its Java form; anything else -> a quoted Java string.
     */
    private static Map<String, Object> literalReading(String value, String temporalKind) {
        String v = value.trim();
        if ("now".equals(v)) {
            return Readings.now(TEMPORAL_KINDS.contains(temporalKind) ? temporalKind : "date");
        }
        if ("true".equals(v) || "false".equals(v)) {
            return Readings.bool(v);
        }
        if (v.matches("-?\\d+")) {
            return Readings.number(v);
        }
        if (v.matches("-?\\d+\\.\\d+")) {
            return Readings.number(v, "decimal");
        }
        return Readings.string(v);
    }

    /** The junction's to-one relation whose target is the given entity, or null. */
    private static RelationIntent relationTo(EntityIntent junction, String targetEntity) {
        if (junction.getRelations() == null || targetEntity == null) {
            return null;
        }
        for (RelationIntent relation : junction.getRelations()) {
            boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
            if (toOne && targetEntity.equals(relation.getTo())) {
                return relation;
            }
        }
        return null;
    }

    /** PascalCase each name in the list (the match relations become FK property names). */
    private static List<String> pascalList(List<String> names) {
        List<String> out = new ArrayList<>();
        if (names != null) {
            for (String n : names) {
                if (n != null && !n.isBlank()) {
                    out.add(IntentNaming.pascalCase(n));
                }
            }
        }
        return out;
    }

    /** A Java boolean expression testing {@code s} against the payable status ids, or {@code true}. */
    private static String payableCondition(List<Integer> statuses) {
        if (statuses == null || statuses.isEmpty()) {
            return "true";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < statuses.size(); i++) {
            if (i > 0) {
                sb.append(" || ");
            }
            sb.append("s == ")
              .append(statuses.get(i));
        }
        return sb.toString();
    }

    /**
     * Copies a descriptor into one per-event handler entry - the shape shared by every recompute-style
     * listener (roll-ups, expansions, settlements): the same descriptor rendered once per bound event,
     * distinguished only by its class name and the topic suffix it binds.
     *
     * @param base the descriptor
     * @param className the generated handler class name
     * @param topicSuffix the bound event's topic suffix
     * @return the entry
     */
    private static Map<String, Object> rollupEntry(Map<String, Object> base, String className, String topicSuffix) {
        Map<String, Object> entry = new LinkedHashMap<>(base);
        entry.put("className", className);
        entry.put("topicSuffix", topicSuffix);
        return entry;
    }

    /**
     * Period expansions: per expansion, three handlers - on the master's create and update events, that
     * reconcile the child rows for the span as a diff (insert the missing periods, delete the ones that
     * fell out of it, keep the rest), and on its delete event, that removes them again. Everything
     * type-dependent (the defaults literals, the count write-back) is pre-rendered here as Java lines
     * so the template stays shape-only; the child rows go through the child repository, so their
     * create/delete events fire and downstream roll-ups/guards run exactly as for hand-entered rows.
     */
    private static ExpansionHandlers buildExpansions(IntentModel model, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, IntentSettings settings) {
        List<Map<String, Object>> expansions = new ArrayList<>();
        List<Map<String, Object>> cleanups = new ArrayList<>();
        for (ExpansionIntent expansion : model.getExpansions()) {
            if (expansion.getName() == null || expansion.getName()
                                                        .isBlank()) {
                continue;
            }
            EntityIntent master = byName.get(expansion.getFrom());
            EntityIntent child = byName.get(expansion.getInto());
            if (master == null || child == null || expansion.getBetween() == null) {
                continue; // parser already reported the bad reference
            }
            if (!settings.shouldGenerate("expansions", expansion.getName())) {
                LOGGER.info("Settings opt-out: keeping existing handlers for expansion [{}] (not generated)",
                        LoggedValue.of(expansion.getName()));
                continue;
            }
            RelationIntent back = null;
            for (RelationIntent relation : child.getRelations()) {
                boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
                if (toOne && expansion.getFrom()
                                      .equals(relation.getTo())) {
                    back = relation;
                    break;
                }
            }
            if (back == null) {
                continue;
            }
            String mapProperty = null;
            for (Map.Entry<String, String> entry : expansion.getMap()
                                                            .entrySet()) {
                if ("period".equals(entry.getValue())) {
                    mapProperty = IntentNaming.pascalCase(entry.getKey());
                    break;
                }
            }
            if (mapProperty == null) {
                continue;
            }
            String fkProperty = IntentNaming.pascalCase(back.getName());
            Map<String, Object> base = new LinkedHashMap<>();
            base.put("masterEntity", expansion.getFrom());
            base.put("masterPerspective", IntentEntities.resolvePerspective(expansion.getFrom(), compositionParents, model));
            base.put("masterPk", IntentEntities.keyFieldName(master));
            base.put("childEntity", expansion.getInto());
            base.put("childPerspective", IntentEntities.resolvePerspective(expansion.getInto(), compositionParents, model));
            // The child's key: the reconciliation keeps the rows whose period survives a span change and
            // re-spreads their share by id, so it needs the primary key property to address them.
            base.put("childPk", IntentEntities.keyFieldName(child));
            base.put("fkProperty", fkProperty);
            base.put("startProperty", IntentNaming.pascalCase(expansion.getBetween()
                                                                       .getStart()));
            base.put("endProperty", IntentNaming.pascalCase(expansion.getBetween()
                                                                     .getEnd()));
            base.put("mapProperty", mapProperty);
            String unit = expansion.getUnit() == null || expansion.getUnit()
                                                                  .isBlank() ? "day"
                                                                          : expansion.getUnit()
                                                                                     .trim()
                                                                                     .toLowerCase();
            base.put("unit", unit);
            base.put("skipDays", expansion.getSkipDays()
                                          .stream()
                                          .map(String::valueOf)
                                          .collect(java.util.stream.Collectors.joining(",")));
            base.put("defaultsBlock", expansionDefaultsBlock(child, expansion));
            ExpansionIntent.Spread spread = expansion.getSpread();
            base.put("spreadTotalProperty", spread == null ? "" : IntentNaming.pascalCase(spread.getTotal()));
            base.put("spreadIntoProperty", spread == null ? "" : IntentNaming.pascalCase(spread.getInto()));
            base.put("spreadRound", spread == null || spread.getRound() == null ? "2"
                    : spread.getRound()
                            .toString());
            base.put("countProperty", expansionCountProperty(master, expansion));
            base.put("countValue", expansionCountValue(master, expansion));
            // The child set is queried by the master foreign key alone, which the descriptor already
            // carries alongside the master's own key - the template layer builds the `Criteria` from the
            // two rather than the glue carrying the builder call (issue #7406).
            String className = IntentNaming.pascalIdentifier(expansion.getName()) + "Expansion";
            expansions.add(rollupEntry(base, className + "OnCreate", ""));
            expansions.add(rollupEntry(base, className + "OnUpdate", "-updated"));
            cleanups.add(rollupEntry(base, className + "OnDelete", "-deleted"));
        }
        return new ExpansionHandlers(expansions, cleanups);
    }

    /**
     * The handlers an intent's expansions contribute, split by the template that renders them: the
     * reconciliation pair per expansion, and the cleanup that removes the generated rows when their
     * master is deleted. They are two collections rather than one because a template source renders
     * once per collection entry, and the cleanup's body shares nothing with the reconciliation's.
     *
     * @param reconciliations the create/update handlers
     * @param cleanups the master-delete handlers
     */
    private record ExpansionHandlers(List<Map<String, Object>> reconciliations, List<Map<String, Object>> cleanups) {
    }

    /** Pre-rendered Java assignment lines for the expansion's literal child defaults. */
    private static String expansionDefaultsBlock(EntityIntent child, ExpansionIntent expansion) {
        StringBuilder block = new StringBuilder();
        for (Map.Entry<String, Object> entry : expansion.getDefaults()
                                                        .entrySet()) {
            FieldIntent field = fieldNamed(child, entry.getKey());
            if (field == null) {
                continue;
            }
            String property = IntentNaming.pascalCase(entry.getKey());
            Object value = entry.getValue();
            String literal;
            String type = field.getType() == null ? "string" : field.getType();
            switch (type) {
                case "integer", "int" -> literal = "Integer.valueOf(" + integralLiteral(value) + ")";
                case "long" -> literal = "Long.valueOf(" + integralLiteral(value) + "L)";
                case "decimal", "double" -> literal = "new java.math.BigDecimal(\"" + value + "\")";
                case "boolean" -> literal = String.valueOf(Boolean.parseBoolean(String.valueOf(value)));
                default -> literal = "\"" + String.valueOf(value)
                                                  .replace("\"", "\\\"")
                        + "\"";
            }
            block.append("            child.")
                 .append(property)
                 .append(" = ")
                 .append(literal)
                 .append(";\n");
        }
        return block.toString();
    }

    /** An integral literal for a YAML number (Gson parses YAML integers as Long or Double). */
    private static String integralLiteral(Object value) {
        if (value instanceof Number number) {
            return String.valueOf(number.longValue());
        }
        return String.valueOf(value);
    }

    /** The PascalCase master property receiving the count write-back, or empty when not declared. */
    private static String expansionCountProperty(EntityIntent master, ExpansionIntent expansion) {
        if (expansion.getCount() == null || expansion.getCount()
                                                     .isBlank()) {
            return "";
        }
        if (fieldNamed(master, expansion.getCount()) == null) {
            return "";
        }
        return IntentNaming.pascalCase(expansion.getCount());
    }

    /**
     * The count write-back value expression, typed to the master field. Paired with
     * {@link #expansionCountProperty} so the template persists the count as a targeted single-column
     * {@code updateProperty} instead of a full-row merge.
     */
    private static String expansionCountValue(EntityIntent master, ExpansionIntent expansion) {
        if (expansion.getCount() == null || expansion.getCount()
                                                     .isBlank()) {
            return "";
        }
        FieldIntent field = fieldNamed(master, expansion.getCount());
        if (field == null) {
            return "";
        }
        String type = field.getType() == null ? "decimal" : field.getType();
        return switch (type) {
            case "integer", "int" -> "Integer.valueOf(periods.size())";
            case "long" -> "Long.valueOf(periods.size())";
            default -> "java.math.BigDecimal.valueOf(periods.size())";
        };
    }

    /** The child/master field with the given authored name, or null. */
    static FieldIntent fieldNamed(EntityIntent entity, String name) {
        for (FieldIntent field : entity.getFields()) {
            if (field.getName() != null && field.getName()
                                                .equals(name)) {
                return field;
            }
        }
        return null;
    }

    private static RelationIntent toOneRelation(EntityIntent owner, String name) {
        for (RelationIntent relation : owner.getRelations()) {
            boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
            if (toOne && name != null && name.equals(relation.getName())) {
                return relation;
            }
        }
        return null;
    }

    /** The to-one relation generated as a pascal-cased property, or {@code null} when it is none. */
    private static RelationIntent relationOfProperty(EntityIntent owner, String property) {
        if (owner == null) {
            return null;
        }
        for (RelationIntent relation : owner.getRelations()) {
            boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
            if (toOne && relation.getName() != null && property.equals(IntentNaming.pascalCase(relation.getName()))) {
                return relation;
            }
        }
        return null;
    }

    private static List<Map<String, Object>> buildInbound(IntentModel model, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, IntentSettings settings, IntentGenerationContext context) {
        List<Map<String, Object>> inbound = new ArrayList<>();
        for (InboundIntent webhook : model.getInbound()) {
            if (webhook.getSource() != null) {
                continue; // a non-HTTP source is its own collection (its own generated handler shape)
            }
            Map<String, Object> entry = inboundEntry(webhook, model, byName, compositionParents, settings, "controller", context);
            if (entry == null) {
                continue;
            }
            entry.put("path", webhook.getPath());
            inbound.add(entry);
        }
        return inbound;
    }

    /**
     * The queue / topic ingests: one self-describing {@code MessageHandler} each, consuming the JSON
     * record off the declared destination and saving it exactly as the webhook does with a posted body.
     */
    private static List<Map<String, Object>> buildInboundMessages(IntentModel model, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, IntentSettings settings, IntentGenerationContext context) {
        List<Map<String, Object>> messages = new ArrayList<>();
        for (InboundIntent ingest : model.getInbound()) {
            InboundSourceIntent source = ingest.getSource();
            boolean queue = source != null && source.getQueue() != null && !source.getQueue()
                                                                                  .isBlank();
            boolean topic = source != null && source.getTopic() != null && !source.getTopic()
                                                                                  .isBlank();
            if (!queue && !topic) {
                continue;
            }
            Map<String, Object> entry = inboundEntry(ingest, model, byName, compositionParents, settings, "consumer", context);
            if (entry == null) {
                continue;
            }
            entry.put("destination", queue ? source.getQueue() : source.getTopic());
            entry.put("listenerKind", queue ? "QUEUE" : "TOPIC");
            messages.add(entry);
        }
        return messages;
    }

    /**
     * The drop-folder ingests: one {@code JobHandler} each, polling the folder on the declared cron and
     * saving every record of every file that arrived.
     */
    private static List<Map<String, Object>> buildInboundFiles(IntentModel model, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, IntentSettings settings, IntentGenerationContext context) {
        List<Map<String, Object>> files = new ArrayList<>();
        for (InboundIntent ingest : model.getInbound()) {
            InboundSourceIntent source = ingest.getSource();
            if (source == null || source.getFolder() == null || source.getFolder()
                                                                      .isBlank()) {
                continue;
            }
            Map<String, Object> entry = inboundEntry(ingest, model, byName, compositionParents, settings, "job", context);
            if (entry == null) {
                continue;
            }
            entry.put("folder", source.getFolder());
            // In Quartz form (#8235): the day field the author left at * becomes the ? Quartz needs.
            entry.put("cron", CronSupport.toQuartz(source.getCron()));
            files.add(entry);
        }
        return files;
    }

    /**
     * The facts every inbound ingest shares, whatever it arrives on - or {@code null} when the entry is
     * unusable (no name, an unknown entity) or the developer opted out of generating it.
     *
     * <p>
     * The declared {@code accept:} gate and {@code map:} projection are shared too: what an arrival's
     * payload looks like has nothing to do with what it travelled on, so all three handler shapes read
     * it from the same plan. A mapping that cannot be resolved drops the whole arrival with the reason
     * - ingesting the raw payload instead would silently store something else.
     */
    private static Map<String, Object> inboundEntry(InboundIntent ingest, IntentModel model, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, IntentSettings settings, String handlerNoun, IntentGenerationContext context) {
        if (ingest.getName() == null || ingest.getName()
                                              .isBlank()) {
            return null;
        }
        String entity = ingest.getCreate();
        if (entity == null || !byName.containsKey(entity)) {
            return null;
        }
        if (!settings.shouldGenerate("inbound", ingest.getName())) {
            LOGGER.info("Settings opt-out: keeping existing {} for inbound [{}] (not generated)", handlerNoun,
                    LoggedValue.of(ingest.getName()));
            return null;
        }
        ArrivalSupport.Plan arrival;
        try {
            arrival = ArrivalSupport.plan(ingest, byName.get(entity), byName, compositionParents, model);
        } catch (IllegalArgumentException ex) {
            reportDroppedGlue(context, "Inbound [" + ingest.getName() + "]: " + ex.getMessage() + " - the arrival was NOT generated");
            return null;
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("name", ingest.getName());
        entry.put("className", IntentNaming.pascalCase(ingest.getName()));
        entry.put("entity", entity);
        entry.put("perspective", IntentEntities.resolvePerspective(entity, compositionParents, model));
        entry.putAll(ArrivalSupport.arrivalFields(arrival));
        return entry;
    }

    /**
     * The process-step event emitters: the {@code JavaDelegate} the BPMN generator inserts at each
     * observed step boundary to publish the process's trigger entity on the step topic. Deduplicated
     * per (process, step, moment) by {@link StepEventSupport}, so ten notifications on the same moment
     * still publish once.
     */
    private static List<Map<String, Object>> buildStepEvents(IntentModel model, Map<String, String> compositionParents,
            IntentSettings settings) {
        List<Map<String, Object>> stepEvents = new ArrayList<>();
        for (StepEventSupport.Emitter emitter : StepEventSupport.emitters(model)) {
            if (!settings.shouldGenerate("stepEvents", emitter.className())) {
                LOGGER.info("Settings opt-out: keeping existing delegate for step event [{}] (not generated)",
                        LoggedValue.of(emitter.className()));
                continue;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", emitter.className());
            entry.put("className", emitter.className());
            entry.put("process", emitter.process());
            entry.put("step", emitter.step());
            entry.put("entity", emitter.entity());
            entry.put("perspective", IntentEntities.resolvePerspective(emitter.entity(), compositionParents, model));
            entry.put("keyProperty", emitter.keyProperty());
            entry.put("keyAccessor", emitter.keyAccessor());
            entry.put("topicSuffix", StepEventSupport.topicSuffix(emitter.process(), emitter.step(), emitter.kind()));
            stepEvents.add(entry);
        }
        return stepEvents;
    }

    private static List<Map<String, Object>> buildIntegrations(IntentModel model, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, IntentSettings settings, IntentGenerationContext context) {
        List<Map<String, Object>> integrations = new ArrayList<>();
        for (IntegrationIntent integration : model.getIntegrations()) {
            if (integration.getName() == null || integration.getName()
                                                            .isBlank()) {
                continue;
            }
            // Either axis - see the notification builder: a step event forwards the trigger entity.
            String entity = StepEventSupport.eventEntity(model, integration.getEvent());
            if (entity == null || !byName.containsKey(entity)) {
                continue;
            }
            if (!settings.shouldGenerate("integrations", integration.getName())) {
                LOGGER.info("Settings opt-out: keeping existing listener for integration [{}] (not generated)",
                        LoggedValue.of(integration.getName()));
                continue;
            }
            // The declared envelope, when there is one. A value that cannot be resolved (a cross-model
            // relation.field the owner does not carry) drops the whole integration with the reason -
            // sending the record instead would silently substitute a different contract.
            PayloadSupport.Plan payload;
            try {
                payload = PayloadSupport.plan(integration.getPayload(), byName.get(entity), byName, compositionParents,
                        crossModelLookup(model, context));
            } catch (IllegalArgumentException ex) {
                reportDroppedGlue(context,
                        "Integration [" + integration.getName() + "]: " + ex.getMessage() + " - the integration was NOT generated");
                continue;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", integration.getName());
            entry.put("className", IntentNaming.pascalCase(integration.getName()));
            entry.put("entity", entity);
            entry.put("perspective", IntentEntities.resolvePerspective(entity, compositionParents, model));
            entry.put("topicSuffix", StepEventSupport.topicSuffix(integration.getEvent()));
            entry.put("clientMethod", IntegrationSupport.clientMethod(integration.getMethod()));
            entry.put("hasBody", IntegrationSupport.hasBody(integration.getMethod()));
            entry.put("urlExpression", IntegrationSupport.urlExpression(integration.getUrl()));
            // The event axis carries a `when` guard and every other consumer of the axis honours it -
            // an integration that ignored it forwarded records the author had excluded.
            entry.putAll(guardFields(integration.getEvent(), byName.get(entity), byName));
            entry.putAll(PayloadSupport.payloadFields(payload));
            entry.put("relationLoads", relationLoads(payload == null ? List.of() : payload.loads()));
            integrations.add(entry);
        }
        return integrations;
    }

    /**
     * The outbound departures: one self-describing {@code MessageHandler} each, subscribed to the event
     * topic the record is already published on and re-publishing it - as the record's JSON, or as the
     * declared envelope - on the queue or topic the entry names.
     *
     * <p>
     * The publisher is a subscriber, which is what gives the construct its stated semantics for free:
     * the write is already committed by the time the event message is delivered, so a failed departure
     * can never fail the write it reacts to.
     */
    private static List<Map<String, Object>> buildOutbound(IntentModel model, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, IntentSettings settings, IntentGenerationContext context) {
        List<Map<String, Object>> departures = new ArrayList<>();
        for (OutboundIntent outbound : model.getOutbound()) {
            if (outbound.getName() == null || outbound.getName()
                                                      .isBlank()) {
                continue;
            }
            // Either axis - see the notification builder: a step event carries the trigger entity.
            String entity = StepEventSupport.eventEntity(model, outbound.getEvent());
            if (entity == null || !byName.containsKey(entity)) {
                continue;
            }
            OutboundSupport.Target target = OutboundSupport.target(outbound.getTo());
            if (target == null) {
                continue; // parser already reported "exactly one of queue/topic"
            }
            if (!settings.shouldGenerate("outbound", outbound.getName())) {
                LOGGER.info("Settings opt-out: keeping existing publisher for outbound [{}] (not generated)",
                        LoggedValue.of(outbound.getName()));
                continue;
            }
            // The declared envelope, when there is one. A value that cannot be resolved (a cross-model
            // relation.field the owner does not carry) drops the whole departure with the reason -
            // emitting the record instead would silently put a different contract on the wire.
            PayloadSupport.Plan payload;
            try {
                payload = PayloadSupport.plan(outbound.getPayload(), byName.get(entity), byName, compositionParents,
                        crossModelLookup(model, context));
            } catch (IllegalArgumentException ex) {
                reportDroppedGlue(context,
                        "Outbound [" + outbound.getName() + "]: " + ex.getMessage() + " - the departure was NOT generated");
                continue;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", outbound.getName());
            entry.put("className", IntentNaming.pascalIdentifier(outbound.getName()));
            entry.put("entity", entity);
            entry.put("perspective", IntentEntities.resolvePerspective(entity, compositionParents, model));
            entry.put("topicSuffix", StepEventSupport.topicSuffix(outbound.getEvent()));
            entry.put("destination", target.destination());
            entry.put("channel", target.channel()
                                       .name());
            entry.put("producerMethod", target.producerMethod());
            entry.putAll(guardFields(outbound.getEvent(), byName.get(entity), byName));
            entry.putAll(PayloadSupport.payloadFields(payload));
            entry.put("relationLoads", relationLoads(payload == null ? List.of() : payload.loads()));
            departures.add(entry);
        }
        return departures;
    }

    /**
     * The glue facts of a schedule's days-past-due escalation ladder (issue #7276): which entity holds
     * the levels, which of its columns is the threshold, which date of the row the days are counted
     * from, and where the chosen level is written on the generated record.
     *
     * <p>
     * Everything here is resolved against LOCAL entities - the parser refuses a cross-model source and
     * a cross-model generate target for exactly that reason - so a miss is a model that reached
     * generation unvalidated, and the schedule is dropped loudly rather than emitting a ladder that
     * does not compile.
     *
     * @return the template keys, or {@code null} when the ladder cannot be resolved (reported)
     */
    private static Map<String, Object> escalationFields(ScheduleIntent schedule, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, IntentModel model, IntentGenerationContext context) {
        EscalateIntent escalate = schedule.getEscalate();
        EntityIntent ladder = escalate.getLadder() == null ? null : byName.get(escalate.getLadder());
        if (ladder == null || escalate.getAfter() == null || escalate.getSince() == null || escalate.getInto() == null) {
            reportDroppedGlue(context,
                    "Schedule [" + schedule.getName() + "] escalate does not resolve: ladder [" + escalate.getLadder() + "], after ["
                            + escalate.getAfter() + "], since [" + escalate.getSince() + "], into [" + escalate.getInto()
                            + "] - the schedule was NOT generated");
            return null;
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("escalationEntity", ladder.getName());
        // The local the generated loop holds the chosen level in - the SAME name an
        // {escalation.<field>} placeholder renders against, which is what keeps the two in step.
        fields.put("escalationLocal", NotificationSupport.ESCALATION_LOCAL);
        fields.put("escalationPerspective", IntentEntities.resolvePerspective(ladder.getName(), compositionParents, model));
        fields.put("escalationKeyProperty", IntentEntities.keyFieldName(ladder));
        fields.put("escalationAfterProperty", IntentNaming.pascalCase(escalate.getAfter()));
        fields.put("escalationSinceProperty", IntentNaming.pascalCase(escalate.getSince()));
        fields.put("escalationIntoProperty", IntentNaming.pascalCase(escalate.getInto()));
        return fields;
    }

    private static List<Map<String, Object>> buildSchedules(IntentModel model, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, IntentSettings settings, IntentGenerationContext context) {
        List<Map<String, Object>> schedules = new ArrayList<>();
        for (ScheduleIntent schedule : model.getSchedules()) {
            if (schedule.getName() == null || schedule.getName()
                                                      .isBlank()) {
                continue;
            }
            String entity = schedule.getEntity();
            boolean hasEntity = entity != null && !entity.isBlank();
            boolean delegates = schedule.getDelegate() != null && !schedule.getDelegate()
                                                                           .isBlank();
            // The source entity may live in another model (model: <uses alias>). It is resolved against
            // the owner's .model through CrossModelSupport (workspace first, registry fallback) - the
            // same two-tier, order-independent resolution relations / dependsOn / leafOnly use. A null
            // context (unit test) yields the naming-convention defaults so the shape can be asserted
            // without a repository.
            boolean sourceCrossModel = schedule.getModel() != null && !schedule.getModel()
                                                                               .isBlank();
            CrossModelSupport.TargetInfo sourceTarget = null;
            if (sourceCrossModel) {
                UsesIntent sourceUses = findUses(model, schedule.getModel());
                if (sourceUses == null) {
                    continue; // parser already reported the undeclared alias
                }
                try {
                    sourceTarget = CrossModelSupport.resolve(context, sourceUses, entity);
                } catch (IntentValidationException ex) {
                    reportDroppedGlue(context, "Schedule [" + schedule.getName() + "] source entity [" + entity + "] in model ["
                            + schedule.getModel() + "] cannot be resolved: " + ex.getMessage() + " - the schedule was NOT generated");
                    continue;
                }
            } else if (hasEntity ? !byName.containsKey(entity) : !delegates) {
                continue;
            }
            boolean generates = schedule.getGenerate() != null;
            boolean notifies = schedule.getNotify() != null;
            if (!generates && !notifies && !delegates) {
                continue; // parser already reported "no notify/generate/delegate action"
            }
            if (!settings.shouldGenerate("schedules", schedule.getName())) {
                LOGGER.info("Settings opt-out: keeping existing job for schedule [{}] (not generated)", LoggedValue.of(schedule.getName()));
                continue;
            }
            // Never emit a job that cannot compile: for a cross-model source, validate every reference
            // that resolves against the source row (where fields, generate.map sources, child match
            // sources) - and, for a cross-model forEach collection, its own match/map references -
            // against the owner's properties, dropping the schedule loudly on a miss. Skipped when the
            // owner model was not resolved (convention fallback), the same rule dependsOn uses.
            if (sourceCrossModel) {
                String missingRef = firstUnresolvableScheduleRef(model, schedule, sourceTarget, context);
                if (missingRef != null) {
                    reportDroppedGlue(context, "Schedule [" + schedule.getName() + "] " + missingRef + " does not resolve against the ["
                            + schedule.getModel() + "] source - the schedule was NOT generated");
                    continue;
                }
                // The row query's status condition on a cross-model source (#7288): the source's
                // nomenclature is seeded in the owner model, so the parser's resolver left the query
                // alone - and which condition even names the status is known only here, off the owner
                // .model's DOCUMENT_STATUS widget. A NAME left in it would render as a string compared
                // against the integer status FK, a query that matches nothing on every tick. Refused
                // the way every cross-model status site is: by seed id only.
                ScheduleConditionIntent namedStatus = crossModelStatusName(schedule.getWhere(), sourceTarget);
                if (namedStatus != null) {
                    throw new IntentValidationException(List.of("schedule [" + schedule.getName()
                            + "] where-condition on the status relation [" + sourceTarget.statusProperty() + "] names the status ["
                            + namedStatus.getValue() + "] of [" + entity + "], which belongs to model [" + schedule.getModel()
                            + "] and is seeded there - a cross-model status must be referenced by its numeric seed id"));
                }
                // The row query's moment against a cross-model column (#7393): the parser could not see
                // the field's type either, and a moment of the other shape than the column fails the
                // query's bind on every tick. Held to the same rule the same-model case is, off the
                // owner .model's own dataType.
                String momentMismatch = crossModelMomentMismatch(schedule.getWhere(), sourceTarget, entity, schedule.getModel());
                if (momentMismatch != null) {
                    throw new IntentValidationException(List.of("schedule [" + schedule.getName() + "] " + momentMismatch));
                }
            }

            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", schedule.getName());
            // pascalIdentifier (not pascalCase) so a hyphenated schedule name yields a valid Java class.
            entry.put("className", IntentNaming.pascalIdentifier(schedule.getName()));
            putCron(entry, schedule.getCron());
            if (delegates) {
                schedules.add(delegateSchedule(entry, schedule, hasEntity, sourceTarget, model, compositionParents, byName));
                continue;
            }
            entry.put("entity", entity);
            // A cross-model source's generated job imports the OWNER's gen classes (the leafOnly
            // precedent); sourceModel drives the sanitized gen folder in the template, and the
            // perspective / key come from the owner's .model.
            entry.put("sourceCrossModel", sourceCrossModel);
            entry.put("sourceModel", sourceCrossModel ? schedule.getModel() : "");
            entry.put("perspective", sourceCrossModel ? sourceTarget.perspectiveName()
                    : IntentEntities.resolvePerspective(entity, compositionParents, model));
            // The PK property an `attach: print` hands to the generated print feeder. Deliberately
            // NOT named keyProperty: that key marks a TRIGGER entry (its process variable), and the
            // engine IT keys "no trigger was generated" on trigger-only keys being absent.
            entry.put("attachKeyProperty", sourceCrossModel ? sourceTarget.keyField() : IntentEntities.keyFieldName(byName.get(entity)));
            // The tick's filter, as the CLAUSES it is (issue #7406) - the `Criteria` chain is rendered
            // from them by the template layer, so the process description carries no builder call and no
            // java.time.
            entry.put("criteria", ScheduleSupport.criteria(schedule));
            // The tick's bound (#9327); absent for an unbounded schedule so its glue stays byte-identical.
            if (schedule.getBatch() != null) {
                entry.put("batch", schedule.getBatch());
            }
            // The attachment and deep-link keys are always present (empty for a generate schedule): an
            // undefined Velocity variable renders as its own name, so a template must never rely on
            // absence.
            entry.putAll(NotifySupport.attachmentFields(null));
            entry.putAll(NotifySupport.deepLinkFields(null, null));
            entry.putAll(NotifySupport.outcomeFields(null, null, compositionParents, IntentEntities.settingEntities(byName.values())));
            // A tick may do BOTH (issue #7276) - create the record AND mail about it - so the two are
            // flags rather than one `action`, which stays for a .glue written before the combined form.
            entry.put("generates", generates);
            entry.put("notifies", notifies);
            entry.put("action", generates ? "generate" : "notify");
            // The one-hop loads of both halves share the loop's locals: a `Customer.email` recipient and
            // a `Customer: Customer` map source load the same row once.
            List<NotificationSupport.RelationLoad> allLoads = new ArrayList<>();
            // The escalation ladder (issue #7276): resolved BEFORE the generate, whose assignments and
            // natural key both carry the chosen level.
            EscalateIntent escalate = schedule.getEscalate();
            Map<String, Object> escalation = null;
            if (escalate != null) {
                if (!generates || sourceCrossModel) {
                    // The parser refuses both, precisely; a generation reached by another route drops the
                    // schedule rather than emitting a ladder with nowhere to record what it applied.
                    reportDroppedGlue(context,
                            "Schedule [" + schedule.getName() + "] declares escalate"
                                    + (generates
                                            ? " on the cross-model source [" + entity + "], whose properties belong to the ["
                                                    + schedule.getModel() + "] model"
                                            : " without a generate to record the level it applies")
                                    + " - the schedule was NOT generated");
                    continue;
                }
                escalation = escalationFields(schedule, byName, compositionParents, model, context);
                if (escalation == null) {
                    continue; // reported above
                }
                entry.putAll(escalation);
            }
            entry.put("hasEscalation", escalation != null);

            if (generates) {
                // Scheduled record generation: the queried row is the source, so its create-from maps the
                // loop variable (named "entity" in the job template) onto a fresh target and saves through
                // the target's repository. Item cloning is out of scope here (see parser validation).
                GeneratesIntent g = schedule.getGenerate();
                g.setFrom(entity);
                boolean crossModel = g.getUses() != null && !g.getUses()
                                                              .isBlank();
                UsesIntent uses = crossModel ? findUses(model, g.getUses()) : null;
                CrossModelSupport.TargetInfo target = uses == null ? null : CrossModelSupport.resolve(context, uses, g.getTo());
                String toPerspective =
                        target != null ? target.perspectiveName() : IntentEntities.resolvePerspective(g.getTo(), compositionParents, model);
                String toPk = target != null ? target.keyField() : IntentEntities.keyFieldName(byName.get(g.getTo()));
                entry.put("action", "generate");
                entry.put("genCrossModel", crossModel);
                entry.put("genToEntity", g.getTo());
                entry.put("genToModel", crossModel ? g.getUses() : "");
                entry.put("genToPerspective", toPerspective);
                entry.put("genToPk", toPk);
                // The row the job queried is the source, so a one-hop map source is loaded off it exactly
                // as the notify action loads a relation.field recipient - and `relationLoads` is what the
                // job template renders those loads from, for either action.
                EntityIntent rowEntity = sourceCrossModel ? null : byName.get(entity);
                if (rowEntity == null && firstHop(g.getMap()) != null) {
                    reportDroppedGlue(context,
                            "Schedule [" + schedule.getName() + "] generate map [" + firstHop(g.getMap())
                                    + "] is a relation.field of a source this model cannot resolve (model [" + schedule.getModel()
                                    + "]), whose relations are known only to its owner - map a direct property of the row"
                                    + " - the schedule was NOT generated");
                    continue;
                }
                NotificationSupport.Resolver hops = rowEntity == null ? null
                        : NotificationSupport.resolver(rowEntity, byName, compositionParents, crossModelLookup(model, context));
                List<Map<String, Object>> genFieldAssignments =
                        assignments(g.getMap(), g.getDefaults(), "entity", temporalKinds(crossModel ? null : byName.get(g.getTo()), target),
                                relationKeys(crossModel ? null : byName.get(g.getTo()), target, model, byName, context), hops);
                if (genFieldAssignments == null) {
                    reportDroppedGlue(context, "Schedule [" + schedule.getName() + "] generate map [" + firstHop(g.getMap())
                            + "] is not a resolvable one-hop relation.field of [" + entity + "] - the schedule was NOT generated");
                    continue;
                }
                List<NotificationSupport.RelationLoad> hopLoads = hops == null ? List.of() : hops.loads();
                String collision = collidingLocal(hopLoads);
                if (collision != null) {
                    reportDroppedGlue(context,
                            "Schedule [" + schedule.getName() + "] generate hops through the relation [" + collision + "] of [" + entity
                                    + "], whose name is one the generated job already uses for a local of its own"
                                    + " - rename the relation, or map a direct property instead - the schedule was NOT generated");
                    continue;
                }
                if (escalation != null) {
                    // The chosen level lands on the generated record. It is appended AFTER the authored
                    // map / defaults so the natural key below reads it like any other assigned property -
                    // which is what makes `unique: [Invoice, Level]` send each level exactly once.
                    genFieldAssignments.add(assignment(String.valueOf(escalation.get("escalationIntoProperty")),
                            Readings.read(NotificationSupport.ESCALATION_LOCAL, String.valueOf(escalation.get("escalationKeyProperty")))));
                }
                entry.put("genFieldAssignments", genFieldAssignments);
                allLoads.addAll(hopLoads);
                // The natural key that makes a SECOND run of this job a no-op (issue #7070). Every tick
                // used to create unconditionally, so a redeploy, a Quartz misfire recovery or an admin
                // pressing Run in Monitoring minted a duplicate project-month / recurring invoice /
                // payroll run - with duplicate children under it, and both would bill.
                List<Map<String, Object>> genUnique = uniqueTerms(g, genFieldAssignments);
                if (genUnique == null) {
                    reportDroppedGlue(context,
                            "Schedule [" + schedule.getName() + "] generate unique names a property this generate does not assign"
                                    + " through map or defaults, or a run: period over a target date it does not assign from now"
                                    + " (or assigns more than once, which of: answers) - the schedule was NOT generated");
                    continue;
                }
                entry.put("hasGenUnique", !genUnique.isEmpty());
                entry.put("genUnique", genUnique);
                if (genUnique.isEmpty()) {
                    // Advisory, not a refusal: every intent authored before the key existed keeps
                    // generating exactly what it did. But silence here is what the duplicate looked
                    // like on sta, so the generation says it out loud.
                    reportGenerationAdvice(context,
                            "Schedule [" + schedule.getName() + "] generate declares no unique: natural key, so a SECOND run of the job"
                                    + " (a redeploy, a Quartz misfire recovery, an admin pressing Run) creates another [" + g.getTo()
                                    + "] per matching [" + entity + "] - declare unique: with the target properties that identify one"
                                    + " tick's output to make a re-run a no-op");
                }
                if (g.getChildren() != null && !g.getChildren()
                                                 .isEmpty()) {
                    // Collection-driven children: one row per element of a source collection, saved
                    // under the just-generated parent. Everything is pre-rendered here (the
                    // expansions convention) - the job template stays shape-only.
                    entry.put("genChildren", buildGenerateChildren(g.getChildren(), uses, model, byName, compositionParents, context, 1));
                }
            }
            if (notifies) {
                // The per-row action reuses the notification machinery against the queried row entity.
                // For a cross-model source that entity is the OWNER's, so the row is projected from the
                // owner's .model facts (#7030) - which is what lets a statement mail live in the model
                // that owns the report rather than the one that owns the customer.
                EntityIntent rowEntity = sourceCrossModel ? crossModelRow(entity, sourceTarget) : byName.get(entity);
                // The chosen escalation level is an extra scope the message text may read - the per-level
                // wording ("a friendly reminder" vs "final notice") a flat schedule cannot express.
                EntityIntent ladderEntity = escalate == null ? null : byName.get(escalate.getLadder());
                NotificationSupport.Plan plan = NotificationSupport.plan(schedule.getNotify(), rowEntity, ladderEntity, byName,
                        compositionParents, crossModelLookup(model, context),
                        mailTextsKey(model, context, NotifySupport.MAIL_SCHEDULES, schedule.getName()), model.getSeeds());
                if (plan == null) {
                    reportDroppedGlue(context, "Schedule [" + schedule.getName() + "] notify recipient [" + schedule.getNotify()
                                                                                                                    .getTo()
                            + "]" + copyRecipients(schedule.getNotify()) + " is not a resolvable field or relation.field of [" + entity
                            + "] - the schedule was NOT generated");
                    continue;
                }
                if (sourceCrossModel && plan.usesRecordUrl()) {
                    // The record link is composed from THIS application's routes; the source row is a
                    // record of the owner's application, so the link would point at a page that is not
                    // there. The parser reports this too - a generation reached by another route drops it.
                    reportDroppedGlue(context,
                            "Schedule [" + schedule.getName() + "] notify uses {" + NotificationSupport.RECORD_URL_TOKEN
                                    + "} for the cross-model source [" + entity + "], whose record belongs to the [" + schedule.getModel()
                                    + "] application - the schedule was NOT generated");
                    continue;
                }
                if (sourceCrossModel && schedule.getNotify()
                                                .getOutcome() != null
                        && !schedule.getNotify()
                                    .getOutcome()
                                    .isBlank()) {
                    // The stamp writes through the row's own repository and publishes on its own
                    // failure topic - both generated in the model that owns the row. The parser reports
                    // this too; a generation reached by another route drops rather than stamps nothing.
                    reportDroppedGlue(context, "Schedule [" + schedule.getName() + "] notify declares outcome [" + schedule.getNotify()
                                                                                                                           .getOutcome()
                            + "] on the cross-model source [" + entity + "], whose repository and failure topic belong to the ["
                            + schedule.getModel() + "] model - the schedule was NOT generated");
                    continue;
                }
                NotifySupport.PrintAttachment attachment = printAttachment(schedule.getNotify(), rowEntity, model, byName,
                        compositionParents, context, "Schedule [" + schedule.getName() + "] notify");
                if (attachment == null && NotifySupport.attachesPrint(schedule.getNotify())) {
                    continue; // asked for the document but it cannot be rendered - reported above
                }
                NotifySupport.ReportAttachment reportAttachment = reportAttachment(schedule.getNotify(), rowEntity, model, byName,
                        compositionParents, context, "Schedule [" + schedule.getName() + "] notify");
                if (reportAttachment == null && NotifySupport.attachesReport(schedule.getNotify())) {
                    continue; // asked for the report but it cannot be scoped - reported above
                }
                NotifySupport.Language messageLanguage = messageLanguage(schedule.getNotify(), rowEntity, model, byName, compositionParents,
                        context, "Schedule [" + schedule.getName() + "] notify");
                if (messageLanguage == null) {
                    continue; // a languageFrom that does not resolve - reported above
                }
                allLoads.addAll(mergedLoads(plan, attachment, reportAttachment));
                entry.put("toExpression", plan.toExpression());
                putCopyExpressions(entry, "ccExpression", "bccExpression", plan);
                entry.put("subjectExpression", plan.subjectExpression());
                entry.put("bodyExpression", plan.bodyExpression());
                putHtmlExpression(entry, "htmlExpression", plan);
                entry.putAll(NotifySupport.attachmentFields(attachment, reportAttachment, messageLanguage));
                entry.putAll(NotifySupport.deepLinkFields(plan, rowEntity));
                // A schedule already runs once per matched row, so the row IS the record the message is
                // about and the stamp lands on it - which is what makes a dunning run auditable per
                // invoice instead of one aggregate line per tick. A cross-model row is stamped through
                // the OWNER's repository on the OWNER's failure topic, neither of which this model can
                // name, so the parser refuses that combination and this stays the local row.
                entry.putAll(NotifySupport.outcomeFields(schedule.getNotify(), byName.get(entity), compositionParents,
                        IntentEntities.settingEntities(byName.values())));
            }
            List<NotificationSupport.RelationLoad> loads = dedupeLoads(allLoads);
            if (escalation != null) {
                // The ladder block declares locals of its own in the loop's scope, so a relation hopped
                // through under one of those names would shadow it and not compile.
                String ladderCollision = collidingLocal(loads, ESCALATION_LOCALS);
                if (ladderCollision != null) {
                    reportDroppedGlue(context,
                            "Schedule [" + schedule.getName() + "] hops through the relation [" + ladderCollision + "] of [" + entity
                                    + "], whose name is one the escalation ladder already uses for a local of its own"
                                    + " - rename the relation, or reference a direct property instead - the schedule was NOT generated");
                    continue;
                }
            }
            entry.put("relationLoads", relationLoads(loads));
            schedules.add(entry);
        }
        return schedules;
    }

    /**
     * A schedule's cron as the job template reads it. An expression is emitted in Quartz form (#8235):
     * the generated {@code cron()} is handed to the scheduler unchanged, and the Spring-style
     * {@code "0 0 4 1 * *"} it would reject is emitted as {@code "0 0 4 1 * ?"}. A {@code @config:KEY}
     * cron (#9253) is emitted as its key, read by the job when it is registered - the value is the
     * deployment's, so it can be neither translated nor checked here. The key is present only when
     * authored, so every other job renders byte-identically.
     */
    private static void putCron(Map<String, Object> entry, String cron) {
        String configKey = CronSupport.configKey(cron);
        if (configKey == null) {
            entry.put("cron", CronSupport.toQuartz(cron));
        } else {
            entry.put("cron", "");
            entry.put(SCHEDULE_CRON_CONFIG_KEY, configKey);
        }
    }

    /**
     * The glue entry of a delegate schedule (#9253): the hand-written class its job injects and, when
     * the schedule queries an entity, the row query and the key its log lines name a row by. Without an
     * entity the class is called once per firing and the entry carries no query at all. A cross-model
     * source has already been resolved and its {@code where} checked by the caller, the same as for the
     * other actions.
     *
     * @param entry the entry carrying the schedule's name, class name and cron
     * @param schedule the schedule
     * @param hasEntity whether the schedule queries an entity
     * @param sourceTarget the owner's facts of a cross-model source, {@code null} for a local one
     * @param model the intent model
     * @param compositionParents the composition parents, for the source's perspective
     * @param byName the entities by name
     * @return the entry
     */
    private static Map<String, Object> delegateSchedule(Map<String, Object> entry, ScheduleIntent schedule, boolean hasEntity,
            CrossModelSupport.TargetInfo sourceTarget, IntentModel model, Map<String, String> compositionParents,
            Map<String, EntityIntent> byName) {
        entry.put(SCHEDULE_DELEGATE_CLASS, schedule.getDelegate()
                                                   .trim());
        entry.put("hasEntity", hasEntity);
        if (hasEntity) {
            String entity = schedule.getEntity();
            boolean sourceCrossModel = sourceTarget != null;
            entry.put("entity", entity);
            entry.put("sourceCrossModel", sourceCrossModel);
            entry.put("sourceModel", sourceCrossModel ? schedule.getModel() : "");
            entry.put("perspective", sourceCrossModel ? sourceTarget.perspectiveName()
                    : IntentEntities.resolvePerspective(entity, compositionParents, model));
            entry.put("rowKeyProperty", sourceCrossModel ? sourceTarget.keyField() : IntentEntities.keyFieldName(byName.get(entity)));
            entry.put("criteria", ScheduleSupport.criteria(schedule));
        }
        return entry;
    }

    /**
     * The cross-model source row of a schedule's {@code notify}, projected from the owner's
     * {@code .model} facts into the {@link EntityIntent} shape the notify machinery resolves paths
     * against (dirigible #7030). It carries the owner's property names and its primary key - enough for
     * a recipient, a placeholder, a bound report parameter and the default attachment name.
     *
     * <p>
     * Relations are deliberately absent: a foreign entity's relations are known only to its owner
     * model, which is the same reason a cross-model {@code generate map} refuses a
     * {@code relation.field} source. So such a path resolves to nothing here and the block is dropped
     * with that reason rather than emitting a load of a record this model cannot name. Each property is
     * registered under the owner's PascalCase name AND its lower-camel form, because the author names
     * it as the owner's intent authored it while the {@code .model} carries the PascalCase property -
     * both render the same access ({@code entity.<PascalName>}), so the alias is a lookup affordance
     * only, matching the tolerance {@code where} fields already have.
     *
     * @param entity the source entity name
     * @param target the owner's resolved facts ({@code propertyNames} null on a convention fallback,
     *        where only the key is known and every authored field is trusted)
     * @return the projected row entity
     */
    private static EntityIntent crossModelRow(String entity, CrossModelSupport.TargetInfo target) {
        EntityIntent row = new EntityIntent();
        row.setName(entity);
        String keyProperty = target == null ? "Id" : target.keyField();
        java.util.Set<String> properties = new java.util.LinkedHashSet<>();
        properties.add(keyProperty);
        if (target != null && target.propertyNames() != null) {
            properties.addAll(target.propertyNames());
        }
        List<FieldIntent> fields = new ArrayList<>();
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        for (String property : properties) {
            names.add(property);
            names.add(IntentNaming.camelCase(property));
        }
        for (String name : names) {
            FieldIntent field = new FieldIntent();
            field.setName(name);
            field.setPrimaryKey(keyProperty.equals(IntentNaming.pascalCase(name)));
            fields.add(field);
        }
        row.setFields(fields);
        return row;
    }

    /**
     * Test hook: build the {@code schedules} glue collection without a repository (a null context makes
     * a cross-model generate target fall back to naming-convention defaults, enough to assert the
     * mapping and action shape).
     */
    static List<Map<String, Object>> buildSchedulesForTest(IntentModel model) {
        return buildSchedulesForTest(model, null);
    }

    /**
     * Test hook: build the {@code schedules} glue collection against a context, so what the generation
     * reads off a cross-model source's owner {@code .model} - its perspective, its key, and which of
     * its properties is the status relation - is the real fact rather than a naming-convention default.
     */
    static List<Map<String, Object>> buildSchedulesForTest(IntentModel model, IntentGenerationContext context) {
        return buildSchedules(model, IntentEntities.byName(model), IntentEntities.compositionParents(model), IntentSettings.parse("{}"),
                context);
    }

    /**
     * The first cross-model schedule reference that does not resolve against its owner model, or
     * {@code null} when every reference resolves. Validates the references that read the source row
     * (each {@code where} field, each {@code generate.map} source, and recursively each child
     * {@code forEach.match} source) against the source's properties, and - for a cross-model
     * {@code forEach} collection - its own match-key + child-map references against the collection
     * owner's properties. Skips a source/collection whose owner model was not resolved
     * ({@code propertyNames() == null}, the convention fallback), the same tolerance {@code dependsOn}
     * uses.
     */
    private static String firstUnresolvableScheduleRef(IntentModel model, ScheduleIntent schedule,
            CrossModelSupport.TargetInfo sourceTarget, IntentGenerationContext context) {
        java.util.Set<String> sourceProps = sourceTarget == null ? null : sourceTarget.propertyNames();
        GeneratesIntent generate = schedule.getGenerate();
        if (sourceProps != null) {
            for (ScheduleConditionIntent condition : schedule.getWhere()) {
                if (isMissing(sourceProps, condition.getField())) {
                    return "where field [" + condition.getField() + "]";
                }
            }
            if (generate != null) {
                for (Map.Entry<String, String> mapping : generate.getMap()
                                                                 .entrySet()) {
                    if (isMissing(sourceProps, mapping.getValue())) {
                        return "generate map source [" + mapping.getValue() + "]";
                    }
                }
            } else if (schedule.getNotify() != null) {
                String notifyRef = firstUnresolvableNotifyRef(schedule.getNotify(), sourceProps);
                if (notifyRef != null) {
                    return notifyRef;
                }
            }
        }
        return generate == null ? null : firstUnresolvableChildRef(model, generate.getChildren(), sourceProps, context);
    }

    /**
     * The first reference of a cross-model source's {@code notify} that names no property of the owner
     * entity, or {@code null} when they all resolve (dirigible #7030). A direct path is emitted as a
     * plain field read without a local check, so a mistyped name would otherwise reach {@code javac};
     * and a placeholder that does not resolve degrades to its own literal text, which is a statement
     * mail quietly saying {@code {name}}. Both are checked here, against the owner's property names,
     * with the same PascalCase tolerance the {@code where} fields have.
     *
     * <p>
     * A path that hops through a relation is refused for what it is - the source's relations belong to
     * its owner - and the reserved link tokens are not paths at all.
     *
     * @param notify the notify block
     * @param sourceProps the owner entity's property names (never {@code null} here)
     * @return the offending reference, described for the drop message, or {@code null}
     */
    private static String firstUnresolvableNotifyRef(NotificationIntent notify, java.util.Set<String> sourceProps) {
        Map<String, String> paths = new LinkedHashMap<>();
        String to = notify.getTo();
        if (to != null && !to.isBlank() && !to.contains("@")) {
            paths.put("notify recipient", to.trim());
        }
        if (notify.getCc() != null && !notify.getCc()
                                             .isBlank()
                && !notify.getCc()
                          .contains("@")) {
            paths.put("notify cc", notify.getCc()
                                         .trim());
        }
        if (notify.getBcc() != null && !notify.getBcc()
                                              .isBlank()
                && !notify.getBcc()
                          .contains("@")) {
            paths.put("notify bcc", notify.getBcc()
                                          .trim());
        }
        collectNotifyPlaceholders(notify.getSubject(), paths);
        collectNotifyPlaceholders(notify.getBody(), paths);
        collectNotifyPlaceholders(notify.getHtml(), paths);
        NotificationIntent.ReportAttachment report = notify.getReportAttachment();
        if (report != null) {
            for (Map.Entry<String, String> bound : report.bind()
                                                         .entrySet()) {
                if (bound.getValue() != null && !bound.getValue()
                                                      .isBlank()) {
                    paths.put("notify attach bind [" + bound.getKey() + "]", bound.getValue()
                                                                                  .trim());
                }
            }
        }
        for (Map.Entry<String, String> path : paths.entrySet()) {
            String value = path.getValue();
            if (RESERVED_NOTIFY_TOKENS.contains(value)) {
                continue;
            }
            if (value.indexOf('.') >= 0) {
                return path.getKey() + " [" + value + "] (a relation of the source, known only to its owner model)";
            }
            if (isMissing(sourceProps, value)) {
                return path.getKey() + " [" + value + "]";
            }
        }
        return null;
    }

    /**
     * Adds the marked-up alternative of a notify block (dirigible #7488) under {@code key} - only when
     * one is declared, so a block without {@code html:} describes, and renders, exactly what it did
     * before the key existed.
     */
    /** The authored copy recipients, for a dropped-block report - empty when the block has none. */
    private static String copyRecipients(NotificationIntent notify) {
        String copies = "";
        if (notify.getCc() != null && !notify.getCc()
                                             .isBlank()) {
            copies += " / cc [" + notify.getCc() + "]";
        }
        if (notify.getBcc() != null && !notify.getBcc()
                                              .isBlank()) {
            copies += " / bcc [" + notify.getBcc() + "]";
        }
        return copies;
    }

    /**
     * The copy recipients (#7935, #7938), carried only when authored - so a block without them keeps
     * its descriptor, and the generated sender, byte-identical.
     */
    private static void putCopyExpressions(Map<String, Object> fields, String ccKey, String bccKey, NotificationSupport.Plan plan) {
        if (plan.ccExpression() != null) {
            fields.put(ccKey, plan.ccExpression());
        }
        if (plan.bccExpression() != null) {
            fields.put(bccKey, plan.bccExpression());
        }
    }

    private static void putHtmlExpression(Map<String, Object> fields, String key, NotificationSupport.Plan plan) {
        if (plan.htmlExpression() != null) {
            fields.put(key, plan.htmlExpression());
        }
    }

    /** The {@code {path}} placeholders of one text, keyed by the message they are reported under. */
    private static void collectNotifyPlaceholders(String text, Map<String, String> paths) {
        if (text == null || text.isEmpty()) {
            return;
        }
        java.util.regex.Matcher matcher = NOTIFY_PLACEHOLDER.matcher(text);
        while (matcher.find()) {
            paths.put("notify placeholder [{" + matcher.group(1) + "}]", matcher.group(1));
        }
    }

    /**
     * Recursive helper for {@link #firstUnresolvableScheduleRef}: validates every child's
     * {@code forEach.match} source against the (cross-model) source row, and - for a cross-model
     * {@code forEach} collection - its match-key + this child's {@code map} sources against the
     * collection owner's properties.
     */
    private static String firstUnresolvableChildRef(IntentModel model, List<GenerateChildIntent> children,
            java.util.Set<String> sourceProps, IntentGenerationContext context) {
        if (children == null) {
            return null;
        }
        for (GenerateChildIntent child : children) {
            Object matchObject = child.getForEach()
                                      .get("match");
            if (matchObject instanceof Map) {
                Map<?, ?> match = (Map<?, ?>) matchObject;
                if (sourceProps != null) {
                    for (Map.Entry<?, ?> condition : match.entrySet()) {
                        if (isMissing(sourceProps, String.valueOf(condition.getValue()))) {
                            return "generate child forEach match source [" + condition.getValue() + "]";
                        }
                    }
                }
                Object forEachModel = child.getForEach()
                                           .get("model");
                if (forEachModel != null && !String.valueOf(forEachModel)
                                                   .isBlank()) {
                    String collection = String.valueOf(child.getForEach()
                                                            .get("entity"));
                    UsesIntent collectionUses = findUses(model, String.valueOf(forEachModel));
                    if (collectionUses != null) {
                        CrossModelSupport.TargetInfo collectionTarget;
                        try {
                            collectionTarget = CrossModelSupport.resolve(context, collectionUses, collection);
                        } catch (IntentValidationException ex) {
                            return "forEach collection [" + collection + "] in model [" + forEachModel + "] (" + ex.getMessage() + ")";
                        }
                        java.util.Set<String> collectionProps = collectionTarget.propertyNames();
                        if (collectionProps != null) {
                            for (Map.Entry<?, ?> condition : match.entrySet()) {
                                if (isMissing(collectionProps, String.valueOf(condition.getKey()))) {
                                    return "generate child forEach match field [" + condition.getKey() + "]";
                                }
                            }
                            for (String mapSource : child.getMap()
                                                         .values()) {
                                if (isMissing(collectionProps, mapSource)) {
                                    return "generate child map source [" + mapSource + "]";
                                }
                            }
                            for (ScheduleConditionIntent condition : child.getWhere() == null ? List.<ScheduleConditionIntent>of()
                                    : child.getWhere()) {
                                // A hop is checked against its own target by putChildWhere; here only the
                                // relation it goes through is the collection's.
                                String head = condition.getField()
                                                       .split("\\.")[0];
                                if (isMissing(collectionProps, head)) {
                                    return "generate child where field [" + condition.getField() + "]";
                                }
                            }
                        }
                    }
                }
            }
            String nested = firstUnresolvableChildRef(model, child.getChildren(), sourceProps, context);
            if (nested != null) {
                return nested;
            }
        }
        return null;
    }

    /**
     * Whether an authored field reference is absent from a set of (PascalCase) owner property names,
     * applying the same PascalCase mapping the criteria / assignment renderers use.
     */
    private static boolean isMissing(java.util.Set<String> properties, String authoredName) {
        return authoredName != null && !authoredName.isBlank() && !properties.contains(IntentNaming.pascalCase(authoredName));
    }

    /**
     * A cross-model relation resolver for the notify machinery: reads the owner model's facts
     * (perspective / project / property names) through {@link CrossModelSupport} so a
     * {@code relation.field} recipient or placeholder can point at an entity owned by another model.
     * Returns {@code null} for a relation whose {@code uses} alias is not declared; a declared-but-
     * unresolvable owner fails loudly through {@code CrossModelSupport.resolve} (the same "generate the
     * leaf first" contract as generate targets and relation links). A {@code null} context (unit test)
     * yields a no-op lookup so same-model resolution is unaffected.
     */
    /**
     * The same lookup shaped for {@link ProcessAssigneeSupport}, which needs the target's identity
     * property (which login a record maps to) rather than its property names.
     */
    private static ProcessAssigneeSupport.CrossModelLookup assigneeCrossModelLookup(IntentModel model, IntentGenerationContext context) {
        if (context == null) {
            return relation -> null;
        }
        return relation -> {
            UsesIntent uses = findUses(model, relation.getModel());
            if (uses == null) {
                return null;
            }
            CrossModelSupport.TargetInfo target = CrossModelSupport.resolve(context, uses, relation.getTo());
            return new ProcessAssigneeSupport.CrossModelTarget(target.perspectiveName(), uses.resolveProject(), uses.getModel(),
                    target.identityProperty());
        };
    }

    /**
     * One assignee resolver per user task whose {@code assignee} is a relation walk: a
     * {@code JavaDelegate} inserted before the task (by the BPMN generator) that walks the trigger
     * record's to-one relations to the person the task belongs to and publishes their login into the
     * variable the task's {@code flowable:assignee} binds to (see {@link ProcessAssigneeSupport}).
     */
    private static List<Map<String, Object>> buildAssignees(IntentModel model, IntentSettings settings, IntentGenerationContext context) {
        List<Map<String, Object>> assignees = new ArrayList<>();
        for (ProcessAssigneeSupport.Assignee assignee : ProcessAssigneeSupport.assignees(model, assigneeCrossModelLookup(model, context))) {
            if (!settings.shouldGenerate("assignees", assignee.handler())) {
                LOGGER.info("Settings opt-out: keeping existing handler for assignee resolver [{}] (not generated)",
                        LoggedValue.of(assignee.handler()));
                continue;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("process", assignee.process());
            entry.put("step", assignee.step());
            entry.put("handler", assignee.handler());
            entry.put("variable", assignee.variable());
            entry.put("path", assignee.path());
            entry.put("ownerEntity", assignee.ownerEntity());
            entry.put("ownerPerspective", assignee.ownerPerspective());
            entry.put("ownerKeyProperty", assignee.ownerKeyProperty());
            entry.put("ownerKeyAccessor", assignee.ownerKeyAccessor());
            entry.put("firstFkProperty", assignee.firstFkProperty());
            entry.put("identityLocal", assignee.identityLocal());
            entry.put("identityProperty", assignee.identityProperty());
            entry.put("hops", hopEntries(assignee.hops()));
            assignees.add(entry);
        }
        return assignees;
    }

    private static List<Map<String, Object>> hopEntries(List<ProcessAssigneeSupport.Hop> walk) {
        List<Map<String, Object>> hops = new ArrayList<>();
        for (ProcessAssigneeSupport.Hop hop : walk) {
            Map<String, Object> entryHop = new LinkedHashMap<>();
            entryHop.put("local", hop.local());
            entryHop.put("entity", hop.entity());
            entryHop.put("perspective", hop.perspective());
            entryHop.put("nextFkProperty", hop.nextFkProperty());
            entryHop.put("crossModel", hop.crossModel());
            entryHop.put("targetModel", hop.targetModel());
            entryHop.put("targetProject", hop.targetProject());
            hops.add(entryHop);
        }
        return hops;
    }

    /**
     * One entry per user task asked once per row (#9891): the delegate that reads the rows and the
     * login each names right before the task, and the listener that withdraws a deleted row.
     */
    private static List<Map<String, Object>> buildTaskRows(IntentModel model, IntentSettings settings, IntentGenerationContext context) {
        List<Map<String, Object>> taskRows = new ArrayList<>();
        for (TaskForEachSupport.Rows rows : TaskForEachSupport.steps(model, assigneeCrossModelLookup(model, context))) {
            if (!settings.shouldGenerate("taskRows", rows.rowsHandler())) {
                LOGGER.info("Settings opt-out: keeping existing handlers for task rows [{}] (not generated)",
                        LoggedValue.of(rows.rowsHandler()));
                continue;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("process", rows.process());
            entry.put("step", rows.step());
            entry.put("variablePrefix", rows.variablePrefix());
            entry.put("handler", rows.rowsHandler());
            entry.put("deletedHandler", rows.deletedHandler());
            entry.put("ownerEntity", rows.owner()
                                         .getName());
            entry.put("ownerPerspective", rows.ownerPerspective());
            entry.put("ownerKeyProperty", IntentEntities.keyFieldName(rows.owner()));
            entry.put("ownerKeyAccessor", keyAccessor(rows.owner()));
            entry.put("rowEntity", rows.rowEntity()
                                       .getName());
            entry.put("rowPerspective", rows.rowPerspective());
            entry.put("rowKeyProperty", IntentEntities.keyFieldName(rows.rowEntity()));
            entry.put("rowFkProperty", rows.fkProperty());
            entry.put("path", rows.path());
            List<ProcessAssigneeSupport.Hop> hops = rows.walk()
                                                        .hops();
            entry.put("firstFkProperty", rows.walk()
                                             .firstFkProperty());
            entry.put("identityLocal", hops.get(hops.size() - 1)
                                           .local());
            entry.put("identityProperty", rows.walk()
                                              .identityProperty());
            entry.put("hops", hopEntries(hops));
            taskRows.add(entry);
        }
        return taskRows;
    }

    /**
     * One entry per chain run once per row (#9891): the delegate reading the rows, the one opening the
     * chain of a row - which names the row's record as a trigger names the document's - and the
     * listener ending the chain of a deleted row.
     */
    private static List<Map<String, Object>> buildRowFlows(IntentModel model, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, IntentSettings settings, IntentGenerationContext context) {
        List<Map<String, Object>> rowFlows = new ArrayList<>();
        List<Resolver> resolvers = ProcessResolverSupport.resolvers(model, resolverCrossModelLookup(model, context));
        for (RowFlowSupport.RowFlow flow : RowFlowSupport.rowFlows(model, resolvers)) {
            if (!settings.shouldGenerate("rowFlows", flow.rowsHandler())) {
                LOGGER.info("Settings opt-out: keeping existing handlers for row flow [{}] (not generated)",
                        LoggedValue.of(flow.rowsHandler()));
                continue;
            }
            EntityIntent owner = flow.owner();
            EntityIntent rows = flow.rowEntity();
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("process", flow.process());
            entry.put("step", flow.step());
            entry.put("variablePrefix", flow.variablePrefix());
            entry.put("handler", flow.rowsHandler());
            entry.put("openHandler", flow.openHandler());
            entry.put("deletedHandler", flow.deletedHandler());
            entry.put("ownerEntity", owner.getName());
            entry.put("ownerPerspective", IntentEntities.resolvePerspective(owner.getName(), compositionParents, model));
            entry.put("ownerKeyProperty", IntentEntities.keyFieldName(owner));
            entry.put("ownerKeyAccessor", keyAccessor(owner));
            entry.put("rowEntity", rows.getName());
            entry.put("rowPerspective", IntentEntities.resolvePerspective(rows.getName(), compositionParents, model));
            entry.put("rowKeyProperty", IntentEntities.keyFieldName(rows));
            entry.put("rowKeyAccessor", keyAccessor(rows));
            entry.put("rowFkProperty", IntentNaming.pascalCase(flow.relation()
                                                                   .getName()));
            entry.put("relationLinks", buildRelationLinks(rows, model, byName, compositionParents, context));
            entry.put("itemLinks", buildItemLinks(flow.scope(), rows.getName(), model, compositionParents));
            entry.put("subjectFields", TaskSubjectSupport.subjectFields(rows));
            putPersonalOwner(entry, rows, model, byName, compositionParents, context);
            entry.put("written", flow.written());
            rowFlows.add(entry);
        }
        return rowFlows;
    }

    /** The {@link Number} accessor matching the entity's primary-key type. */
    private static String keyAccessor(EntityIntent entity) {
        FieldIntent key = IntentEntities.primaryKeyOf(entity);
        return key != null && "long".equals(key.getType()) ? "longValue" : "intValue";
    }

    private static NotificationSupport.CrossModelLookup crossModelLookup(IntentModel model, IntentGenerationContext context) {
        if (context == null) {
            return relation -> null;
        }
        return relation -> {
            UsesIntent uses = findUses(model, relation.getModel());
            if (uses == null) {
                return null;
            }
            CrossModelSupport.TargetInfo target = CrossModelSupport.resolve(context, uses, relation.getTo());
            return new NotificationSupport.CrossModelTarget(target.perspectiveName(), uses.resolveProject(), uses.getModel(),
                    target.propertyNames());
        };
    }

    /**
     * Surface a piece of glue that could not be emitted (e.g. an unresolvable notify recipient) both in
     * the log AND as a generate-response issue, so the drop is not silent at the API level (dirigible
     * #6360). The generation itself still succeeds - the issue is a warning, not a 422.
     */
    /**
     * The condition of a cross-model items rule that compares the item's status relation with a NAME
     * rather than a seed id (#7225), or null when there is none - no rule, a rule that gives the id, or
     * an owner model that declares no status relation (or was not resolvable, the convention fallback
     * of a unit test), in which case nothing here can tell which condition is the status one.
     */
    private static ScheduleConditionIntent crossModelItemStatusName(GeneratesItemsIntent items, CrossModelSupport.TargetInfo itemSource) {
        return items == null || !items.hasWhere() ? null : crossModelStatusName(items.getWhere(), itemSource);
    }

    /**
     * The condition of a cross-model row query that compares the owner's status relation with a NAME
     * rather than a seed id, or null when there is none - no condition names the status, the one that
     * does gives the id, or the owner model declares no status relation (or was not resolvable, the
     * convention fallback of a unit test), in which case nothing here can tell which condition is the
     * status one.
     *
     * <p>
     * Shared by the two sites whose {@code { field, op, value }} triples run against a row this model
     * does not own, and whose status names the parser's resolver therefore had to leave alone: a
     * create-from's items rule (#7225) and a schedule's {@code where} (#7288).
     *
     * @param conditions the authored conditions
     * @param target the owner's resolved facts
     * @return the offending condition, or null
     */
    private static ScheduleConditionIntent crossModelStatusName(List<ScheduleConditionIntent> conditions,
            CrossModelSupport.TargetInfo target) {
        if (conditions == null || target == null || target.statusProperty() == null) {
            return null;
        }
        for (ScheduleConditionIntent condition : conditions) {
            // a null value is the presence test (#7984), not a status name
            if (condition.getField() != null && condition.getField()
                                                         .equalsIgnoreCase(target.statusProperty())
                    && condition.getValue() != null && !isSeedId(condition.getValue())) {
                return condition;
            }
        }
        return null;
    }

    /**
     * The message describing the first condition of a cross-model row query whose MOMENT value is of
     * another shape than the column it is compared against, or {@code null} when every moment matches
     * (issue #7393).
     *
     * <p>
     * The parser holds a same-model {@code where} to exactly this rule, but bails out when it cannot
     * see the field - which a cross-model source's fields never are, their properties living in the
     * owner model. The comment there promised the check happens at generation time; only EXISTENCE ever
     * did ({@link #firstUnresolvableScheduleRef}), so a {@code CURRENT_TIMESTAMP} compared with a
     * {@code date} column parsed, generated, published and compiled, and then threw
     * {@code QueryArgumentException} on every tick - the same bind failure #7384 removed for the
     * same-model case, reachable by the other route.
     *
     * <p>
     * A property this model does not resolve (an unresolved owner, the convention fallback of a unit
     * test) or that the owner does not declare is left alone: whether a reference exists at all is
     * {@link #firstUnresolvableScheduleRef}'s question, and answering it twice with two wordings helps
     * nobody.
     *
     * @param conditions the authored conditions
     * @param target the owner's resolved facts
     * @param entity the queried entity, for the message
     * @param modelAlias the owner model's alias, for the message
     * @return the message, or {@code null}
     */
    private static String crossModelMomentMismatch(List<ScheduleConditionIntent> conditions, CrossModelSupport.TargetInfo target,
            String entity, String modelAlias) {
        if (conditions == null || target == null || target.propertyTypes() == null) {
            return null;
        }
        for (ScheduleConditionIntent condition : conditions) {
            ScheduleSupport.Moment moment = ScheduleSupport.moment(condition.getValue());
            if (moment == null || condition.getField() == null) {
                continue; // an ordinary literal
            }
            String columnType = target.propertyTypes()
                                      .get(IntentNaming.pascalCase(condition.getField()));
            if (columnType == null) {
                continue; // not a property of the owner - an existence question, answered elsewhere
            }
            String owned = "] of [" + entity + "], which belongs to model [" + modelAlias + "], ";
            ScheduleSupport.Moment.Shape columnShape = ScheduleSupport.shapeOfColumn(columnType);
            if (columnShape == null) {
                return "where-condition compares the non-temporal field [" + condition.getField() + owned + "and whose column is ["
                        + columnType + "], with the moment [" + condition.getValue() + "]";
            }
            if (columnShape != moment.shape()) {
                return "where-condition compares the [" + columnType.toLowerCase(java.util.Locale.ROOT) + "] field [" + condition.getField()
                        + owned + "with a moment of the other shape - use "
                        + (columnShape == ScheduleSupport.Moment.Shape.DATE ? "CURRENT_DATE" : "CURRENT_TIMESTAMP");
            }
        }
        return null;
    }

    /** Whether a where value is a whole number - as an id, or as the text of one. */
    private static boolean isSeedId(Object value) {
        if (value instanceof Number number) {
            return number.longValue() == number.doubleValue();
        }
        if (value == null) {
            return false;
        }
        try {
            Long.parseLong(String.valueOf(value)
                                 .trim());
            return true;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private static void reportDroppedGlue(IntentGenerationContext context, String message) {
        LOGGER.warn(LoggedValue.of(message));
        if (context != null) {
            context.addIssue(message);
        }
    }

    /**
     * Report something the author should know about generated glue that WAS emitted - as opposed to
     * {@link #reportDroppedGlue}, which reports what was refused. Both land in the same generate
     * response; the wording is what tells them apart.
     *
     * @param context the generation context (null in a unit test)
     * @param message a human-readable description of what was generated and what it will do
     */
    private static void reportGenerationAdvice(IntentGenerationContext context, String message) {
        LOGGER.warn(LoggedValue.of(message));
        if (context != null) {
            context.addIssue(message);
        }
    }

    /**
     * The Java expression a {@code date} property assigned {@code now} renders as - the base every
     * {@code run:} period bound is built from, and the marker that identifies which of a generate's
     * assignments is the date the run writes.
     */
    /**
     * The periods a {@code run:} key term ranges over - a {@code day} is a single date, not a range.
     */
    private static final java.util.Set<String> RANGED_PERIODS = java.util.Set.of("week", "month", "quarter", "year");

    /**
     * The pre-rendered terms of a scheduled generation's natural key (issues #7070, #7106): one
     * {@code { property, expr }} per {@code generate.unique:} entry, the expression being the very one
     * the target property is about to be assigned from - or, for a {@code { run: <period> }} entry, one
     * {@code { kind: range, property, lower, upper }} over the date the run writes. The generated job
     * queries the target by these before it builds anything, so a tick that already ran finds its own
     * output and skips the row.
     *
     * <p>
     * Reusing the assignment expression rather than re-deriving one is what keeps the guard honest: the
     * value looked up and the value written cannot drift, including the shapes {@code now} renders per
     * target field ({@code YearMonth.now().toString()} for a {@code month}, which is exactly what makes
     * "the same month" comparable at all). A period term extends the same discipline: its bounds are
     * derived from the assignment's own {@code LocalDate.now()}, so the period the guard queries is by
     * construction the period the generated row is dated into.
     *
     * <p>
     * The {@code kind} key is deliberately absent from a property term: a {@code .glue} written before
     * #7106 carries none, Velocity evaluates the template's {@code #if($u.kind == "range")} as false
     * for a map without the key, and such a job therefore still renders byte-identically.
     *
     * @param g the create-from block
     * @param assignments the map/defaults assignments against the loop row, each carrying its reading
     * @return the key terms in declared order, empty when no key is declared, or null when an entry
     *         names a property nothing assigns (the parser reports this too; a generation reached by
     *         another route drops the schedule rather than emitting a guard on a null column)
     */
    private static List<Map<String, Object>> uniqueTerms(GeneratesIntent g, List<Map<String, Object>> assignments) {
        if (!g.hasUnique()) {
            return List.of();
        }
        Map<String, Object> byProperty = new LinkedHashMap<>();
        for (Map<String, Object> assignment : assignments) {
            byProperty.put(String.valueOf(assignment.get("targetProp")), assignment.get("reading"));
        }
        List<Map<String, Object>> terms = new ArrayList<>();
        for (UniqueKeyIntent entry : g.getUnique()) {
            if (entry == null) {
                return null;
            }
            if (entry.isRun()) {
                Map<String, Object> term = runTerm(entry, byProperty);
                if (term == null) {
                    return null;
                }
                terms.add(term);
                continue;
            }
            String property = entry.getProperty();
            if (property == null || property.isBlank()) {
                return null;
            }
            String targetProp = IntentNaming.pascalCase(property);
            Object reading = byProperty.get(targetProp);
            if (reading == null) {
                return null;
            }
            // The very reading the target is assigned from, so the value looked up and the value
            // written cannot drift (issue #7070); the template layer renders both from it (#7425).
            terms.add(term("property", targetProp, "reading", reading));
        }
        return terms;
    }

    /**
     * One period-of-the-run key term (issue #7106), as a range over the target date this generate
     * assigns from {@code now}. The recurring-template family has no period column to key on - a
     * monthly rent bill is a plain document with a {@code date} - and needs none: the document's own
     * date already carries the period, so the guard asks whether a target dated anywhere inside the
     * current period exists. That is what makes a re-run on the 14th find what the 1st created, and it
     * is why no hidden period column and no run ledger were introduced.
     *
     * @param entry the {@code { run: <period> }} entry, its {@code of:} carrying the date the parser
     *        resolved and pinned (issue #7229) - authored, or the single {@code date} default it chose
     * @param byProperty the assignment reading per target property
     * @return the term, or null when {@code of:} is unpinned (an unvalidated model reached by another
     *         route) or names a property this generate does not assign - either way the schedule is
     *         dropped rather than a guard emitted over the wrong column
     */
    private static Map<String, Object> runTerm(UniqueKeyIntent entry, Map<String, Object> byProperty) {
        // The date the run writes is the property the parser PINNED onto `of` (issue #7229): the single
        // `date` field this block assigns from `now`, chosen by a type check. Reusing that one resolution
        // is what keeps the two layers from each defining "the date assigned from now" - this method sees
        // only readings, and `now` on a timestamp field reads as the same `now` reading a
        // `date` field does, so the string scan this replaced counted a field the parser's check excludes.
        // An `of` that is blank means an unvalidated model reached here by another route; drop the guard
        // rather than range it over a guessed column.
        if (entry.getOf() == null || entry.getOf()
                                          .isBlank()) {
            return null;
        }
        String property = IntentNaming.pascalCase(entry.getOf());
        if (byProperty.get(property) == null) {
            return null;
        }
        String period = entry.getRun()
                             .trim()
                             .toLowerCase(java.util.Locale.ROOT);
        if ("day".equals(period)) {
            // A single day needs no range - and rendering it as one would make the generated guard say
            // `between(today, today)` where the author wrote `run: day`.
            return term("property", property, "period", "day");
        }
        if (!RANGED_PERIODS.contains(period)) {
            return null;
        }
        // The PERIOD, not where it begins and ends (issue #7406): a month is what the author declared,
        // and the calendar arithmetic that turns it into a range is the template layer's rendering of
        // it - which is also the only place the two bounds can be kept derived from one another.
        return term("kind", "range", "property", property, "period", period);
    }

    /**
     * One neutral value reading - a kind and the text of the value, in that order (issue #7406). The
     * glue carries these where it used to carry the Java literal rendered from them; the rendering
     * moved to the template layer, which is the only layer that knows what language it is generating.
     *
     * @param kind the reading's kind
     * @param text the value, as text - the spelling survives a JSON round-trip, a number's parsed value
     *        does not
     * @return the reading
     */
    private static Map<String, Object> reading(String kind, String text) {
        Map<String, Object> reading = new LinkedHashMap<>();
        reading.put("kind", kind);
        reading.put("text", text);
        return reading;
    }

    /**
     * One key term, in the order its keys are written here. The glue is a serialized artifact a regen
     * rewrites in place, so a term's byte order has to be a property of the intent and nothing else -
     * {@code Map.of} iterates in an order derived from a per-JVM random salt, which made the same
     * intent serialize {@code {property, expr}} on one container and {@code {expr, property}} on the
     * next (issue #7130). A hunk like that carries no meaning, has to be read and explained on every
     * regen sweep, and would defeat a byte-identity check between two generations of one intent.
     *
     * @param keysAndValues the term's keys and values, alternating, in declaration order
     * @return the term, iterating in that order
     */
    private static Map<String, Object> term(Object... keysAndValues) {
        if (keysAndValues.length % 2 != 0) {
            throw new IllegalArgumentException("a term is written as key/value pairs, got " + keysAndValues.length + " arguments");
        }
        Map<String, Object> term = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keysAndValues.length; i += 2) {
            term.put(String.valueOf(keysAndValues[i]), keysAndValues[i + 1]);
        }
        return term;
    }

    /**
     * Resolve a notify block's {@code attach: print} against the entity the message is about, reporting
     * the drop when the entity has no printable document shape. The parser rejects that combination up
     * front, so this is the generation-time backstop (the same belt-and-braces the notify recipient
     * gets): a mail must never go out claiming a document it could not render.
     *
     * @param notify the notify block, may be {@code null}
     * @param entity the entity the message is about
     * @param model the parsed model
     * @param context the generation context (to surface the drop as a response issue)
     * @param subject the call site, for the reported message
     * @return the attachment, or {@code null} when none was asked for or it cannot be rendered
     */
    private static NotifySupport.PrintAttachment printAttachment(NotificationIntent notify, EntityIntent entity, IntentModel model,
            Map<String, EntityIntent> byName, Map<String, String> compositionParents, IntentGenerationContext context, String subject) {
        NotifySupport.PrintAttachment attachment;
        try {
            attachment = NotifySupport.printAttachment(notify, entity, model, byName, compositionParents, crossModelLookup(model, context));
        } catch (IllegalArgumentException ex) {
            // A declared languageFrom that does not resolve - report the precise reason and drop.
            reportDroppedGlue(context, subject + " " + ex.getMessage() + " - the mail was NOT generated");
            return null;
        }
        if (attachment == null && NotifySupport.attachesPrint(notify)) {
            reportDroppedGlue(context, subject + " asks to attach the print of [" + (entity == null ? "?" : entity.getName())
                    + "], which is not a document (header + line-items child) and has no print template - NOT generated");
        }
        return attachment;
    }

    /**
     * The report attachment of a notify block, or {@code null} when none was asked for or it cannot be
     * resolved - in which case the drop is reported with the precise reason. A report attachment that
     * cannot be resolved must never degrade to a plain-text mail: the parameters are what scope the
     * report to its recipient, so a mail whose bindings did not resolve would carry the wrong rows.
     *
     * @param notify the notify block
     * @param entity the entity the message is about
     * @param model the parsed model
     * @param byName all local entities by name
     * @param compositionParents composition-parent map
     * @param context the generation context (to surface the drop as a response issue)
     * @param subject the call site, for the reported message
     * @return the attachment, or {@code null}
     */
    private static NotifySupport.ReportAttachment reportAttachment(NotificationIntent notify, EntityIntent entity, IntentModel model,
            Map<String, EntityIntent> byName, Map<String, String> compositionParents, IntentGenerationContext context, String subject) {
        try {
            return NotifySupport.reportAttachment(notify, entity, model, byName, compositionParents, crossModelLookup(model, context));
        } catch (IllegalArgumentException ex) {
            reportDroppedGlue(context, subject + " " + ex.getMessage() + " - the mail was NOT generated");
            return null;
        }
    }

    /**
     * The relation loads a notify-bearing handler must declare: the ones the message text needs, plus
     * the ones an authored {@code fileName:} pattern reads on top of them. Both sides name their local
     * after the relation, so a relation referenced by both is loaded ONCE - declaring it twice would
     * not compile.
     *
     * @param plan the translated notify block
     * @param attachment the resolved print attachment, or {@code null} for a plain-text message
     * @return the merged loads, message-text ones first
     */
    private static List<Map<String, Object>> relationLoads(NotificationSupport.Plan plan, NotifySupport.PrintAttachment attachment) {
        return relationLoads(plan, attachment, null);
    }

    /**
     * The same merge with a report attachment's loads folded in - the bindings and the file name of a
     * rendered report read the same one-hop relations the message text does, through the same locals.
     *
     * @param plan the translated notify block
     * @param attachment the resolved print attachment, or {@code null}
     * @param report the resolved report attachment, or {@code null}
     * @return the merged loads, message-text ones first
     */
    private static List<Map<String, Object>> relationLoads(NotificationSupport.Plan plan, NotifySupport.PrintAttachment attachment,
            NotifySupport.ReportAttachment report) {
        return relationLoads(mergedLoads(plan, attachment, report));
    }

    /**
     * The relation loads a notify block needs, in first-use order and deduplicated by local: the
     * message text's, then a print attachment's file-name ones, then a report attachment's bindings.
     * The order is what lets a further hop of a relation path read its foreign key off the local
     * declared before it: the resolver registers a prefix before its extensions, and a merge only ever
     * appends. Returned as the typed records (rather than the glue projection) so a caller that also
     * has loads of its own - a schedule that both generates and notifies (issue #7276) - can merge
     * before projecting: the generated loop declares each local ONCE, so the same relation reached by
     * both halves must not be loaded twice.
     *
     * @param plan the translated notify block
     * @param attachment the resolved print attachment, or {@code null}
     * @param report the resolved report attachment, or {@code null}
     * @return the merged loads, message-text ones first
     */
    private static List<NotificationSupport.RelationLoad> mergedLoads(NotificationSupport.Plan plan,
            NotifySupport.PrintAttachment attachment, NotifySupport.ReportAttachment report) {
        List<NotificationSupport.RelationLoad> merged = new ArrayList<>(plan.loads());
        Set<String> declared = new LinkedHashSet<>();
        for (NotificationSupport.RelationLoad load : merged) {
            declared.add(load.local());
        }
        if (attachment != null) {
            for (NotificationSupport.RelationLoad load : attachment.fileNameLoads()) {
                if (declared.add(load.local())) {
                    merged.add(load);
                }
            }
        }
        if (report != null) {
            for (NotificationSupport.RelationLoad load : report.loads()) {
                if (declared.add(load.local())) {
                    merged.add(load);
                }
            }
        }
        return merged;
    }

    /**
     * The loads with every repeated local dropped, keeping first-use order (a prefix before its
     * extensions).
     */
    private static List<NotificationSupport.RelationLoad> dedupeLoads(List<NotificationSupport.RelationLoad> loads) {
        List<NotificationSupport.RelationLoad> unique = new ArrayList<>();
        Set<String> declared = new LinkedHashSet<>();
        for (NotificationSupport.RelationLoad load : loads) {
            if (declared.add(load.local())) {
                unique.add(load);
            }
        }
        return unique;
    }

    private static List<Map<String, Object>> relationLoads(List<NotificationSupport.RelationLoad> resolved) {
        return NotificationSupport.loadFields(resolved);
    }

    private static List<Map<String, Object>> buildFieldLoaders(IntentModel model, IntentSettings settings) {
        List<Map<String, Object>> loaders = new ArrayList<>();
        for (FieldLoad load : ProcessFieldLoadSupport.fieldLoads(model)) {
            if (!settings.shouldGenerate("fieldLoaders", load.handler())) {
                LOGGER.info("Settings opt-out: keeping existing handler for field loader [{}] (not generated)",
                        LoggedValue.of(load.handler()));
                continue;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("process", load.process());
            entry.put("handler", load.handler());
            entry.put("ownerEntity", load.ownerEntity());
            entry.put("ownerPerspective", load.ownerPerspective());
            entry.put("ownerKeyProperty", load.ownerKeyProperty());
            entry.put("ownerKeyAccessor", load.ownerKeyAccessor());
            entry.put("fields", new ArrayList<>(load.fields()));
            loaders.add(entry);
        }
        return loaders;
    }

    /**
     * One expire date loader per user task with an {@code expire: { until: <date field> }} timer: a
     * {@code JavaDelegate} inserted before the task (by the BPMN generator) that re-reads the trigger
     * entity's date field at task entry and publishes the {@code java.util.Date} process variable the
     * boundary timer's {@code timeDate} binds to (see {@link ProcessTimerSupport}).
     */
    private static List<Map<String, Object>> buildTimerLoaders(IntentModel model, IntentSettings settings) {
        List<Map<String, Object>> loaders = new ArrayList<>();
        for (ProcessTimerSupport.TimerLoad load : ProcessTimerSupport.timerLoads(model)) {
            if (!settings.shouldGenerate("timerLoaders", load.handler())) {
                LOGGER.info("Settings opt-out: keeping existing handler for timer loader [{}] (not generated)",
                        LoggedValue.of(load.handler()));
                continue;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("process", load.process());
            entry.put("handler", load.handler());
            entry.put("ownerEntity", load.ownerEntity());
            entry.put("ownerPerspective", load.ownerPerspective());
            entry.put("ownerKeyProperty", load.ownerKeyProperty());
            entry.put("ownerKeyAccessor", load.ownerKeyAccessor());
            entry.put("variable", load.variable());
            entry.put("due", load.due());
            loaders.add(entry);
        }
        return loaders;
    }

    /**
     * One task-ending listener per {@code endOn} entry of a user task (#9247): a {@code MessageHandler}
     * on the event entity's topic that resolves the process-carrying record as a wait listener does and
     * correlates the message of the task's interrupting boundary event - only while the task waits (see
     * {@link UserTaskEndSupport}). The keys are the wait listener's, so both bind alike.
     */
    private static List<Map<String, Object>> buildTaskEnds(IntentModel model, IntentSettings settings) {
        List<Map<String, Object>> ends = new ArrayList<>();
        for (UserTaskEndSupport.TaskEnd end : UserTaskEndSupport.taskEnds(model)) {
            if (!settings.shouldGenerate("taskEnds", end.className())) {
                LOGGER.info("Settings opt-out: keeping existing handler for task end [{}] (not generated)",
                        LoggedValue.of(end.className()));
                continue;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("process", end.process());
            entry.put("task", end.task());
            entry.put("className", end.className());
            entry.put("messageName", end.messageName());
            entry.put("eventEntity", end.eventEntity());
            entry.put("eventPerspective", end.eventPerspective());
            entry.put("eventKeyProperty", end.eventKeyProperty());
            entry.put("topicSuffix", EventBinding.topicSuffix(end.eventKind()));
            // The trigger's guard reading: a scalar or a list of terms, ANDed.
            entry.put("guardTerms", NotificationSupport.guardTerms(end.when()));
            entry.put("viaFkProperty", end.viaFkProperty() == null ? "" : end.viaFkProperty());
            entry.put("parentEntity", end.parentEntity());
            entry.put("parentPerspective", end.parentPerspective());
            ends.add(entry);
        }
        return ends;
    }

    /**
     * One wait listener per {@code wait} step: a {@code MessageHandler} on the event entity's topic
     * that resolves the process-carrying record (through the {@code via:} back-reference, or the event
     * record itself), reads its stamped {@code ProcessId} and correlates the parked catch event's
     * message (see {@link ProcessWaitSupport}). Fail-soft: no parked instance is a no-op.
     */
    private static List<Map<String, Object>> buildWaits(IntentModel model, IntentSettings settings) {
        List<Map<String, Object>> waits = new ArrayList<>();
        for (ProcessWaitSupport.Wait wait : ProcessWaitSupport.waits(model)) {
            if (!settings.shouldGenerate("waits", wait.className())) {
                LOGGER.info("Settings opt-out: keeping existing handler for wait [{}] (not generated)", LoggedValue.of(wait.className()));
                continue;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("process", wait.process());
            entry.put("className", wait.className());
            entry.put("messageName", wait.messageName());
            entry.put("eventEntity", wait.eventEntity());
            entry.put("eventPerspective", wait.eventPerspective());
            entry.put("eventKeyProperty", wait.eventKeyProperty());
            entry.put("topicSuffix", EventBinding.topicSuffix(wait.eventKind()));
            entry.put("guardTerms", NotificationSupport.guardTerms(wait.when()));
            // Blank in the direct case (the event entity is the trigger entity itself, carrying its
            // own ProcessId); the template branches on it.
            entry.put("viaFkProperty", wait.viaFkProperty() == null ? "" : wait.viaFkProperty());
            entry.put("parentEntity", wait.parentEntity());
            entry.put("parentPerspective", wait.parentPerspective());
            waits.add(entry);
        }
        return waits;
    }

    private static List<Map<String, Object>> buildResolvers(IntentModel model, IntentSettings settings, IntentGenerationContext context) {
        List<Map<String, Object>> resolvers = new ArrayList<>();
        for (Resolver resolver : ProcessResolverSupport.resolvers(model, resolverCrossModelLookup(model, context))) {
            if (!settings.shouldGenerate("resolvers", resolver.handler())) {
                LOGGER.info("Settings opt-out: keeping existing handler for resolver [{}] (not generated)",
                        LoggedValue.of(resolver.handler()));
                continue;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("process", resolver.process());
            entry.put("handler", resolver.handler());
            entry.put("fkProperty", resolver.fkProperty());
            entry.put("targetEntity", resolver.targetEntity());
            entry.put("targetPerspective", resolver.targetPerspective());
            entry.put("targetField", resolver.targetField());
            entry.put("targetIdAccessor", resolver.targetIdAccessor());
            entry.put("variable", resolver.variable());
            // Owner = the trigger entity; the resolver loads it by its id (the only thing in the id-only
            // process context) to read the FK, then loads the target. See Resolver.java.template.
            entry.put("ownerEntity", resolver.ownerEntity());
            entry.put("ownerPerspective", resolver.ownerPerspective());
            entry.put("ownerKeyProperty", resolver.ownerKeyProperty());
            entry.put("ownerKeyAccessor", resolver.ownerKeyAccessor());
            // A cross-model target's Entity/Repository live in the OWNER model's generation folder - the
            // same registry-wide-compile mechanism a notify recipient's relation load uses.
            entry.put("crossModel", resolver.crossModel());
            entry.put("targetModel", resolver.targetModel());
            resolvers.add(entry);
        }
        return resolvers;
    }

    /**
     * The owner facts of a cross-model {@code relation.field} referenced by a task form or a decision
     * (dirigible #7093), read off the owner model's {@code .model}.
     */
    private static ProcessResolverSupport.CrossModelLookup resolverCrossModelLookup(IntentModel model, IntentGenerationContext context) {
        if (context == null) {
            return relation -> null;
        }
        return relation -> {
            UsesIntent uses = findUses(model, relation.getModel());
            if (uses == null) {
                return null;
            }
            CrossModelSupport.TargetInfo target = CrossModelSupport.resolve(context, uses, relation.getTo());
            return new ProcessResolverSupport.CrossModelTarget(target.perspectiveName(), uses.getModel(), target.propertyNames(),
                    target.fkType());
        };
    }

    private static List<Map<String, Object>> buildWriters(IntentModel model, IntentSettings settings) {
        List<Map<String, Object>> writers = new ArrayList<>();
        for (Writer writer : WriterSupport.writers(model)) {
            if (!settings.shouldGenerate("writers", writer.className())) {
                LOGGER.info("Settings opt-out: keeping existing handler for writer [{}] (not generated)",
                        LoggedValue.of(writer.className()));
                continue;
            }
            List<Map<String, Object>> fields = new ArrayList<>();
            for (WriteField field : writer.fields()) {
                Map<String, Object> f = new LinkedHashMap<>();
                f.put("property", field.property());
                f.put("coercion", field.coercion());
                fields.add(f);
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("process", writer.process());
            entry.put("userTask", writer.userTask());
            entry.put("className", writer.className());
            entry.put("entity", writer.entity());
            entry.put("perspective", writer.perspective());
            entry.put("keyProperty", writer.keyProperty());
            entry.put("keyAccessor", writer.keyAccessor());
            entry.put("fields", fields);
            writers.add(entry);
        }
        return writers;
    }

    private static List<Map<String, Object>> buildSetters(IntentModel model, IntentSettings settings) {
        Map<String, EntityIntent> byName = IntentEntities.byName(model);
        List<Map<String, Object>> setters = new ArrayList<>();
        for (Setter setter : SetFieldSupport.setters(model)) {
            if (!settings.shouldGenerate("setters", setter.className())) {
                LOGGER.info("Settings opt-out: keeping existing handler for setter [{}] (not generated)",
                        LoggedValue.of(setter.className()));
                continue;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("process", setter.process());
            entry.put("className", setter.className());
            entry.put("entity", setter.entity());
            entry.put("perspective", setter.perspective());
            entry.put("keyProperty", setter.keyProperty());
            entry.put("keyAccessor", setter.keyAccessor());
            // A set: map of several members (#8042) is one targeted write of all of them; a single
            // member keeps its own keys, so every single-member setter's descriptor stays byte-identical.
            if (setter.assignments()
                      .size() == 1) {
                putAssignment(entry, setter.assignments()
                                           .get(0));
            } else {
                List<Map<String, Object>> assignments = new ArrayList<>();
                for (SetFieldSupport.Assignment assignment : setter.assignments()) {
                    Map<String, Object> member = new LinkedHashMap<>();
                    putAssignment(member, assignment);
                    assignments.add(member);
                }
                entry.put("assignments", assignments);
            }
            // A one-hop setter (#7934) writes the record the trigger's FK points at, through that
            // record's own repository. Emitted only when used, so every other setter's descriptor stays
            // byte-identical.
            if (setter.via() != null) {
                entry.put("via", setter.via());
                entry.put("targetEntity", setter.targetEntity());
                entry.put("targetPerspective", setter.targetPerspective());
                entry.put("targetKeyAccessor", setter.targetKeyAccessor());
            }
            // A status a capacity roll-up holds while the row is settled (#7869): the setter then writes
            // the column the roll-up restores from instead, so it needs the statuses that mean "held".
            // Emitted only when used, so every other setter's descriptor stays byte-identical.
            for (SetFieldSupport.Assignment assignment : setter.assignments()) {
                List<String> owned =
                        assignment.relation() ? rollupOwnedStatuses(model, byName, setter.writtenEntity(), assignment.field()) : List.of();
                // ...unless every such roll-up leaves the status this step writes alone (#9883): a void the
                // roll-up must not undo is the row's status at once, not the one restored at a zero sum.
                // ...nor when two or more roll-ups decide the status together and the step writes one of their
                // own statuses (#9978): that is not the authored status to restore, which may hold only an
                // authored one - written there, the next recompute would clear it.
                if (!owned.isEmpty() && !rollupsLeaveAlone(model, byName, setter.writtenEntity(), assignment.field(), assignment.value())
                        && !writesAGroupSeed(model, byName, setter.writtenEntity(), assignment.field(), assignment.value(), owned)) {
                    entry.put("rollupStatus", assignment.field());
                    entry.put("rollupDisplacedStatus", IntentNaming.displacedStatusProperty(assignment.field()));
                    entry.put("rollupOwnedStatuses", String.join(", ", owned));
                    break;
                }
            }
            setters.add(entry);
        }
        return setters;
    }

    private static List<Map<String, Object>> buildClaimListeners(IntentModel model, IntentSettings settings) {
        List<Map<String, Object>> listeners = new ArrayList<>();
        for (ClaimSupport.Claim claim : ClaimSupport.claims(model)) {
            if (!settings.shouldGenerate("claimListeners", claim.className())) {
                LOGGER.info("Settings opt-out: keeping existing handler for claim listener [{}] (not generated)",
                        LoggedValue.of(claim.className()));
                continue;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("process", claim.process());
            entry.put("userTask", claim.step());
            entry.put("className", claim.className());
            entry.put("entity", claim.entity());
            entry.put("perspective", claim.perspective());
            entry.put("keyProperty", claim.keyProperty());
            entry.put("keyAccessor", claim.keyAccessor());
            entry.put("field", claim.field());
            entry.put("claimValue", claim.claimValue());
            entry.put("unclaimValue", claim.unclaimValue());
            listeners.add(entry);
        }
        return listeners;
    }

    private static List<Map<String, Object>> buildStampListeners(IntentModel model, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, IntentSettings settings, IntentGenerationContext context) {
        List<Map<String, Object>> listeners = new ArrayList<>();
        for (StampSupport.Stamp stamp : StampSupport.stamps(model)) {
            if (!settings.shouldGenerate("stampListeners", stamp.className())) {
                LOGGER.info("Settings opt-out: keeping existing handler for stamp listener [{}] (not generated)",
                        LoggedValue.of(stamp.className()));
                continue;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("process", stamp.process());
            entry.put("userTask", stamp.step());
            entry.put("className", stamp.className());
            entry.put("entity", stamp.entity());
            entry.put("perspective", stamp.perspective());
            entry.put("keyProperty", stamp.keyProperty());
            entry.put("keyAccessor", stamp.keyAccessor());
            entry.put("byField", stamp.byField() == null ? "" : stamp.byField());
            entry.put("atField", stamp.atField() == null ? "" : stamp.atField());
            RelationIntent byRelation = stamp.byRelation();
            if (byRelation != null) {
                entry.put("byFkProperty", IntentNaming.pascalCase(byRelation.getName()));
                entry.put("byTargetKey", putIdentityTarget(entry, "by", byRelation, model, byName, compositionParents, context));
            }
            // A step asked per row (#9891) stamps the person's rows, not the record.
            if (stamp.rowsOf() != null) {
                entry.put("rowsOf", stamp.rowsOf());
                entry.put("outcomeField", stamp.outcomeField() == null ? "" : stamp.outcomeField());
            }
            listeners.add(entry);
        }
        return listeners;
    }

    /**
     * The SQL type of the key the parent's status relation references - a cross-model target's as its
     * owner model types it - or {@code null} when the relation does not resolve (the parser reports
     * it).
     */
    private static String statusKeySqlType(IntentModel model, IntentGenerationContext context, Map<String, EntityIntent> byName,
            EntityIntent parent, String status) {
        RelationIntent relation = parent == null ? null : toOneRelation(parent, status);
        return relation == null ? null : CrossModelSupport.keySqlType(relation, model, byName, context);
    }

    /** The statuses a roll-up's status move leaves alone - see {@link RollupStatusSupport}. */
    private static void putStatusRestrictions(Map<String, Object> base, RollupIntent rollup, EntityIntent parent) {
        List<String> keeps = seeds(rollup.getStatusKeeps());
        if (!keeps.isEmpty()) {
            base.put("statusKeeps", keeps);
        }
        if (RollupStatusSupport.followsLifecycle(parent, rollup)) {
            base.put("statusFollowsLifecycle", true);
            base.put("statusDisplacesFull", seeds(RollupStatusSupport.displaceableInto(parent, rollup, rollup.getStatusWhenFull())));
            base.put("statusDisplacesPartial", seeds(RollupStatusSupport.displaceableInto(parent, rollup, rollup.getStatusWhenPartial())));
        }
    }

    private static List<String> seeds(List<Integer> ids) {
        return ids.stream()
                  .map(String::valueOf)
                  .toList();
    }

    /**
     * The statuses capacity roll-ups set on one status relation of an entity - their
     * {@code statusWhenFull} / {@code statusWhenPartial} seed ids, which the roll-up owns while its sum
     * keeps the row there (#7016). Empty when no roll-up drives that relation. The parent is resolved
     * as the EDM generator resolves the one it gives the displaced-status column: a cross-model child
     * names it, a local child reaches it through a local {@code via}.
     *
     * @param model the whole intent
     * @param byName the model's entities, by name
     * @param entity the entity whose status is written
     * @param statusProperty the PascalCase status relation property
     * @return the owned seed ids, in declaration order, without duplicates
     */
    private static List<String> rollupOwnedStatuses(IntentModel model, Map<String, EntityIntent> byName, String entity,
            String statusProperty) {
        Set<String> owned = new LinkedHashSet<>();
        for (RollupIntent rollup : rollupsDriving(model, byName, entity, statusProperty)) {
            for (Integer status : java.util.Arrays.asList(rollup.getStatusWhenFull(), rollup.getStatusWhenPartial())) {
                if (status != null) {
                    owned.add(status.toString());
                }
            }
        }
        return new ArrayList<>(owned);
    }

    /**
     * Whether every capacity roll-up driving the status relation leaves the written status alone - see
     * {@link RollupStatusSupport#leavesAlone}. A value that is not a seed id leaves nothing alone.
     */
    private static boolean rollupsLeaveAlone(IntentModel model, Map<String, EntityIntent> byName, String entity, String statusProperty,
            String value) {
        Integer status;
        try {
            status = value == null ? null : Integer.valueOf(value.trim());
        } catch (NumberFormatException notASeedId) {
            return false;
        }
        List<RollupIntent> rollups = rollupsDriving(model, byName, entity, statusProperty);
        return !rollups.isEmpty() && rollups.stream()
                                            .allMatch(rollup -> RollupStatusSupport.leavesAlone(byName.get(entity), rollup, status));
    }

    /**
     * Whether the value is a status of the roll-ups on the relation while two or more of them decide it
     * together (#9978).
     */
    private static boolean writesAGroupSeed(IntentModel model, Map<String, EntityIntent> byName, String entity, String statusProperty,
            String value, List<String> owned) {
        return value != null && owned.contains(value.trim()) && rollupsDriving(model, byName, entity, statusProperty).size() > 1;
    }

    /** The capacity roll-ups that set the given status relation of the entity. */
    private static List<RollupIntent> rollupsDriving(IntentModel model, Map<String, EntityIntent> byName, String entity,
            String statusProperty) {
        List<RollupIntent> driving = new ArrayList<>();
        for (RollupIntent rollup : model.getRollups()) {
            if (!"sum".equals(rollup.getOp()) || rollup.getCapacity() == null || rollup.getCapacity()
                                                                                       .isBlank()
                    || rollup.getStatus() == null || !statusProperty.equals(IntentNaming.pascalCase(rollup.getStatus()))) {
                continue;
            }
            String parent;
            if (rollup.isCrossModelChild()) {
                parent = rollup.getParent();
            } else {
                EntityIntent child = byName.get(rollup.getEntity());
                RelationIntent via = child == null ? null : toOneRelation(child, rollup.getVia());
                parent = via == null || (via.getModel() != null && !via.getModel()
                                                                       .isBlank()) ? null : via.getTo();
            }
            if (entity.equals(parent)) {
                driving.add(rollup);
            }
        }
        return driving;
    }

    /** The keys one member write carries - a single-member setter's, or one entry of a set: map's. */
    private static void putAssignment(Map<String, Object> entry, SetFieldSupport.Assignment assignment) {
        entry.put("field", assignment.field());
        entry.put("value", assignment.value());
        entry.put("relation", assignment.relation() ? "true" : "false");
        // A clearField setter assigns null instead of a literal (#7386). Emitted only when it is
        // one, so every other setter's descriptor stays byte-identical.
        if (assignment.clear()) {
            entry.put("clear", "true");
        }
        // The {error} token (whole-value, parser-enforced) reads the failure message the runtime
        // conversion published instead of assigning a literal. Emitted only when used, so every
        // other setter's descriptor stays byte-identical.
        if (!assignment.relation() && ProcessResilienceSupport.ERROR_TOKEN.equals(assignment.value()
                                                                                            .trim())) {
            entry.put("errorMessage", "true");
        }
        // The {now} token (whole-value, timestamp/date only - parser-enforced) stamps the moment
        // the step runs, in the Java type the entity declares for the column (#7873). Emitted only
        // when used, so every other setter's descriptor stays byte-identical.
        if (assignment.now()) {
            entry.put("now", "true");
            entry.put("nowExpression", "java.time." + assignment.javaType() + ".now()");
        }
    }
}
