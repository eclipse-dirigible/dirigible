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

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.eclipse.dirigible.components.base.helpers.JsonHelper;
import org.eclipse.dirigible.components.intent.model.ActionIntent;
import org.eclipse.dirigible.components.intent.generator.action.ActionIntentGenerator;
import org.eclipse.dirigible.components.intent.LoggedValue;
import org.eclipse.dirigible.components.intent.generator.CreateItemsSupport;
import org.eclipse.dirigible.components.intent.generator.WrittenTexts;
import org.eclipse.dirigible.components.intent.generator.ExportSupport;
import org.eclipse.dirigible.components.intent.generator.GlueIntentGenerator;
import org.eclipse.dirigible.components.intent.generator.RollupStatusSupport;
import org.eclipse.dirigible.components.intent.generator.CaptureSupport;
import org.eclipse.dirigible.components.intent.generator.capture.CaptureIntentGenerator;
import org.eclipse.dirigible.components.intent.generator.ImportSupport;
import org.eclipse.dirigible.components.intent.generator.IntentEntities;
import org.eclipse.dirigible.components.intent.generator.DashboardPlacement;
import org.eclipse.dirigible.components.intent.generator.IntentGenerationContext;
import org.eclipse.dirigible.components.intent.generator.ReportItemsSupport;
import org.eclipse.dirigible.components.intent.generator.CheckMessageParams;
import org.eclipse.dirigible.components.intent.generator.CheckSupport;
import org.eclipse.dirigible.components.intent.generator.RowFlowSupport;
import org.eclipse.dirigible.components.intent.generator.SetFieldSupport;
import org.eclipse.dirigible.components.intent.generator.IntentNaming;
import org.eclipse.dirigible.components.intent.generator.NotificationSupport;
import org.eclipse.dirigible.components.intent.generator.NotifySupport;
import org.eclipse.dirigible.components.intent.generator.FollowsSupport;
import org.eclipse.dirigible.components.intent.generator.ResolvePathSupport;
import org.eclipse.dirigible.components.intent.generator.ScheduleSupport;
import org.eclipse.dirigible.components.intent.model.CheckKeys;
import org.eclipse.dirigible.components.intent.model.GeneratesIntent;
import org.eclipse.dirigible.components.intent.model.GeneratesItemsIntent;
import org.eclipse.dirigible.components.intent.model.TransitionIntent;
import org.eclipse.dirigible.components.intent.generator.IntentSettings;
import org.eclipse.dirigible.components.intent.generator.IntentTargetGenerator;
import org.eclipse.dirigible.components.intent.generator.PermissionSupport;
import org.eclipse.dirigible.components.intent.generator.PickableSupport;
import org.eclipse.dirigible.components.intent.generator.ProcessAbortSupport;
import org.eclipse.dirigible.components.intent.generator.StatusStepsSupport;
import org.eclipse.dirigible.components.intent.generator.ToolSupport;
import org.eclipse.dirigible.components.intent.generator.TriggerSupport;
import org.eclipse.dirigible.components.intent.generator.report.ReportIntentGenerator;
import org.eclipse.dirigible.components.intent.model.AggregateIntent;
import org.eclipse.dirigible.components.intent.model.CalendarIntent;
import org.eclipse.dirigible.components.intent.model.CustomWidgetIntent;
import org.eclipse.dirigible.components.intent.model.DependsOnIntent;
import org.eclipse.dirigible.components.intent.model.BannerIntent;
import org.eclipse.dirigible.components.intent.model.BannerRelatedIntent;
import org.eclipse.dirigible.components.intent.model.CaptureIntent;
import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.LabelExpression;
import org.eclipse.dirigible.components.intent.model.FieldIntent;
import org.eclipse.dirigible.components.intent.model.ImportIntent;
import org.eclipse.dirigible.components.intent.model.NumberIntent;
import org.eclipse.dirigible.components.intent.model.OrderByIntent;
import org.eclipse.dirigible.components.intent.model.ProcessIntent;
import org.eclipse.dirigible.components.intent.model.PromptFieldIntent;
import org.eclipse.dirigible.components.intent.model.StepIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.NotificationIntent;
import org.eclipse.dirigible.components.intent.model.ScheduleIntent;
import org.eclipse.dirigible.components.intent.model.LifecycleEdgeIntent;
import org.eclipse.dirigible.components.intent.model.LifecycleIntent;
import org.eclipse.dirigible.components.intent.model.LifecycleStages;
import org.eclipse.dirigible.components.intent.model.PeriodIntent;
import org.eclipse.dirigible.components.intent.model.PeriodLockIntent;
import org.eclipse.dirigible.components.intent.model.PostIntent;
import org.eclipse.dirigible.components.intent.model.PostingIntent;
import org.eclipse.dirigible.components.intent.model.RelatedIntent;
import org.eclipse.dirigible.components.intent.model.RelationIntent;
import org.eclipse.dirigible.components.intent.model.ReversalRefusalIntent;
import org.eclipse.dirigible.components.intent.model.ShareIntent;
import org.eclipse.dirigible.components.intent.model.RollupIntent;
import org.eclipse.dirigible.components.intent.model.SettlementIntent;
import org.eclipse.dirigible.components.intent.model.SingleIntent;
import org.eclipse.dirigible.components.intent.model.SlotsIntent;
import org.eclipse.dirigible.components.intent.model.UsesIntent;
import org.eclipse.dirigible.components.intent.model.UniqueIntent;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.components.intent.parser.IntentValidationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Emits {@code <intent>.edm} (XML) and its JSON twin {@code <intent>.model} for every intent that
 * declares one or more entities. The pair is the canonical entity-data-model file consumed by the
 * EDM editor in the IDE and by the downstream "Generate from EDM" template engine, which turns the
 * model into UI / Java / SQL artefacts in a second step. The intent layer never emits those
 * second-stage artefacts itself - that contract belongs to the existing template generators.
 *
 * <p>
 * Conventions mirrored from real EDM documents (see
 * {@code tests-integrations/.../DependsOnScenariosTestProject/sales-order.edm}):
 * <ul>
 * <li>{@code dataName} is prefixed with the intent name: {@code <INTENT>_<ENTITY>} (e.g.
 * {@code ORDERS_COUNTRY}). This keeps physical table names unique across projects and away from SQL
 * reserved words like {@code ORDER}; the {@code .report} and {@code .csvim} generators use the same
 * convention so all three artefacts agree on the table name.</li>
 * <li>A {@code manyToOne}/{@code oneToOne} relation marked {@code composition: true} is a
 * <b>composition</b>: the FK property carries the {@code relationship*} attributes, the owning
 * entity becomes {@code DEPENDENT} with {@code MANAGE_DETAILS} layout and inherits the perspective
 * of its (transitively resolved) composition parent (and the FK is NOT NULL). Every other relation
 * is an <b>association</b>: a plain DROPDOWN property whose FK is NOT NULL when {@code required},
 * and the entity stays {@code PRIMARY} with its own perspective. Composition is opt-in (matching
 * the Dirigible convention, where it is an explicit {@code relationshipType="COMPOSITION"});
 * {@code required} alone only means the FK column is NOT NULL.</li>
 * <li>Dropdown key / value and the relation's {@code referencedProperty} are derived from the
 * target entity's actual fields (its primary key and its {@code name}-like field), never
 * hardcoded.</li>
 * <li>The {@code .model} JSON carries {@code entities} / {@code perspectives} /
 * {@code navigations}; relations appear only in the XML as {@code <relation>} elements interleaved
 * with their owning {@code <entity>}.</li>
 * </ul>
 * An {@code mxGraphModel} diagram block IS emitted with a deterministic grid layout: the EDM editor
 * renders the canvas exclusively by decoding {@code mxGraphModel}, so without it the editor opens
 * empty. See {@link #appendMxGraphModel}.
 *
 * <p>
 * Idempotent: identical input always produces byte-identical output.
 */
@Component
@Order(200)
public class EdmIntentGenerator implements IntentTargetGenerator {

    private static final Logger LOGGER = LoggerFactory.getLogger(EdmIntentGenerator.class);

    private static final String DEFAULT_ICON = "/services/web/resources/unicons/file.svg";

    /** Id of the shell-provided perspective every {@code SETTING} entity is grouped under. */
    private static final String SETTINGS_PERSPECTIVE = "Settings";

    /**
     * Length of a {@code text} field's column. It is a wide {@code VARCHAR} rather than a {@code CLOB}
     * on purpose: the generated entity declares the same length, so the entity layer's Hibernate
     * mapping agrees with the column and leaves it alone - it maps a {@code String} to a large-text
     * type only past the dialect's maximum {@code VARCHAR} (a million characters and up), and otherwise
     * rewrites the column to match its own idea of it. A bounded {@code VARCHAR} is also the type CSVIM
     * can seed and every supported database renders the same way.
     */
    private static final int TEXT_LENGTH = 4000;

    @Override
    public String name() {
        return "edm";
    }

    @Override
    public void generate(IntentGenerationContext context) {
        IntentModel model = context.getModel();
        // Before the entities guard: an intent of nothing but custom widgets has no model to write, and
        // its widgets still owe the author the word that they are not shown.
        DashboardPlacement.advisories(model)
                          .forEach(context::addAdvisory);
        if (model.getEntities()
                 .isEmpty()) {
            return;
        }
        String baseName = IntentNaming.baseName(context);
        IntentSettings settings = context.getSettings() != null ? context.getSettings() : new IntentSettings();
        EdmDocument document = buildDocument(context, model, baseName, settings);
        context.writeModelFile(baseName + ".model", JsonHelper.toJson(document.modelJson));
        context.writeModelFile(baseName + ".edm", renderEdmXml(document));
    }

    /**
     * Test seam: build the {@code .model} JSON for the given model without a repository. With a null
     * context, cross-model targets resolve via {@link CrossModelSupport} convention fallbacks (the
     * owner-model-reading path is exercised by the integration test). Never use in production code.
     */
    static Map<String, Object> buildModelJsonForTest(IntentModel model, String intentName) {
        return buildModelJsonForTest(model, intentName, new IntentSettings());
    }

    /**
     * Test seam: {@link #buildModelJsonForTest(IntentModel, String)} under the given project settings.
     * Never use in production code.
     */
    static Map<String, Object> buildModelJsonForTest(IntentModel model, String intentName, IntentSettings settings) {
        return buildDocument(null, model, intentName, settings).modelJson;
    }

    /**
     * Test seam: build the {@code .model} JSON within the given context - the one path that also
     * carries what needs the project, such as the report manifest. Never use in production code.
     */
    static Map<String, Object> buildModelJsonForTest(IntentGenerationContext context) {
        return buildDocument(context, context.getModel(), IntentNaming.baseName(context), new IntentSettings()).modelJson;
    }

    /**
     * Test seam: render the {@code .edm} XML (including the {@code mxGraphModel} diagram) without a
     * repository - so a test can assert the XML twin, not just the {@code .model} JSON. Never use in
     * production code.
     */
    static String buildEdmXmlForTest(IntentModel model, String intentName) {
        return renderEdmXml(buildDocument(null, model, intentName, new IntentSettings()));
    }

    /** The two views over one model tree: the {@code .model} JSON root and the XML extras. */
    private static final class EdmDocument {
        /** Root of the {@code .model} JSON: {@code {model: {entities, perspectives, navigations}}}. */
        final Map<String, Object> modelJson = new LinkedHashMap<>();
        /** Top-level {@code <relation>} elements per owning entity name, XML-only. */
        final Map<String, List<Map<String, Object>>> relationsByEntity = new LinkedHashMap<>();
    }

    private static EdmDocument buildDocument(IntentGenerationContext context, IntentModel model, String intentName,
            IntentSettings settings) {
        List<EntityIntent> entities = model.getEntities();
        Map<String, EntityIntent> byName = indexEntities(entities);
        Map<String, String> compositionParents = computeCompositionParents(entities);
        Set<String> settingEntities = settingEntities(entities);
        Set<String> triggerTargets = TriggerSupport.triggerTargetEntities(model);
        // The entities declared exports record their runs on (#7855): their columns are injected below.
        Set<String> exportLedgers = ExportSupport.ledgerEntities(model);
        Set<String> normalisingLedgers = ExportSupport.normalisingLedgers(model);
        Set<String> languageLedgers = ExportSupport.languageLedgers(model);
        Map<String, List<String>> displacedStatuses = displacedStatusProperties(model, byName);
        Map<String, List<String>> keptFromRollups = keptRollupStatusProperties(model, byName);
        Map<String, List<String>> sharedByRollups = sharedRollupStatusProperties(model, byName);
        Map<String, Set<String>> rollupTargets = rollupTargetProperties(model, byName);
        Map<String, Set<String>> systemBackReferences = systemBackReferences(model, byName);
        Map<String, Map<String, RollupIntent>> measuredBalances = measuredBalanceProperties(model, byName);
        // The status ids a button or a workflow step moves each entity to - what an ungated, status-
        // conditioned requiredWhen takes its gate from (#7595), read through the same rule the BPMN
        // generator reads it through.
        Map<String, Set<Integer>> systemStatusTargets = CheckSupport.systemStatusTargets(model, SetFieldSupport.setters(model));
        Map<String, UsesIntent> usesByAlias = new LinkedHashMap<>();
        for (UsesIntent uses : model.getUses()) {
            if (uses.getModel() != null) {
                usesByAlias.put(uses.getModel(), uses);
            }
        }
        // Cross-model targets become read-only PROJECTION entities (dedup by target name;
        // ModelParameterProcessor
        // links a consuming FK to its projection by matching relationshipEntityName == projection name).
        Map<String, Map<String, Object>> projectionEntities = new LinkedHashMap<>();

        EdmDocument document = new EdmDocument();
        List<Map<String, Object>> entityList = new ArrayList<>();
        // The built map of every entity, by name - read back by the related-register sweep below.
        Map<String, Map<String, Object>> builtByName = new LinkedHashMap<>();
        List<Map<String, Object>> perspectiveList = new ArrayList<>();
        String tablePrefix = IntentNaming.upperSnake(intentName);
        String projectName = context != null && notBlank(context.getProjectName()) ? context.getProjectName() : intentName;
        // Document (header-items) layout: a master that owns a composition child whose name ends in
        // "Item" (SalesInvoice -> SalesInvoiceItem) renders as a document - header form, inline items
        // table, totals footer - rather than the default master-detail. Maps master -> its items entity.
        Map<String, String> documentItems = documentMasters(entities, compositionParents);
        // Capacity guard: a child of a capacity-bearing (balance-pattern) roll-up rejects a create/update
        // that would drive the parent's balance negative. Stamp the guard metadata onto the child so its
        // generated DAO enforces it synchronously (the DAO is generated from this .model, which otherwise
        // does not see the roll-ups - those live in the .glue).
        Map<String, List<Map<String, Object>>> rollupGuards = buildRollupGuards(context, model, byName, compositionParents, usesByAlias);
        // The `resolves:` lookups that copy a scalar onto their record (#7911) - a price-list price onto a
        // line - run in the record's generated DAO at write time, so they are stamped onto the record
        // the same way: the copy is in the stored row before its calculated fields and checks read it,
        // whichever path wrote it, and the form asks the same lookup before it shows the value.
        Map<String, List<Map<String, Object>>> resolveCopies = GlueIntentGenerator.resolveCopies(model, settings, context);
        // The read / write gates the intent's `permissions[].can:` tokens authorize. An entity a token
        // names is gated by the roles the author declared instead of the convention-derived names,
        // which nothing else in the intent mentions. Every gate, either kind, also admits the roles the
        // project's .settings append for the deployment (access.extraRoles).
        PermissionSupport.Gates gates = PermissionSupport.gates(model, settings);
        Set<String> importTargets = ImportSupport.targets(model);
        Set<String> captureTargets = CaptureSupport.targets(model);
        int perspectiveOrder = 1;

        for (EntityIntent entity : entities) {
            String name = entity.getName();
            if (name == null || name.isBlank()) {
                LOGGER.warn("Skipping unnamed entity in intent");
                continue;
            }
            boolean setting = settingEntities.contains(name);
            boolean dependent = !setting && compositionParents.containsKey(name);
            // An EXTENSION entity contributes its fields to a base entity owned by another model; it
            // owns no table/UI of its own. It is marked type=EXTENSION with the base reference below;
            // the model-to-code layer folds its fields into the base table (the generation pipeline's extension
            // merge). The
            // base model must be listed in uses: for the reference to resolve (unless same-model).
            boolean extension = entity.getExtend() != null && notBlank(entity.getExtend()
                                                                             .getEntity());
            // A setting lives under the global Settings perspective (provided by the shell); it does not
            // own a generated perspective.
            String perspective = perspectiveFor(name, compositionParents, settingEntities);
            String rolePerspective = IntentEntities.compositionPerspective(name, compositionParents);
            Map<String, Object> entityMap = entityDefaults(name, entity.getDescription(), entity.getIcon(), dependent, setting, perspective,
                    tablePrefix, perspectiveOrder, projectName, rolePerspective, gates);
            if (extension) {
                // No table, no perspective/nav: type EXTENSION + the base reference the merge keys on.
                // extensionReferencedModel is the base model's plain name (its project) - what the
                // model-to-code cross-project scan matches against; blank model = same-model base.
                entityMap.put("type", "EXTENSION");
                entityMap.put("layoutType", "");
                entityMap.put("perspectiveName", "");
                entityMap.put("perspectiveLabel", "");
                entityMap.put("perspectiveNavId", "");
                entityMap.put("generateReport", "false");
                entityMap.put("generateDefaultRoles", "false");
                entityMap.put("extensionReferencedModel", notBlank(entity.getExtend()
                                                                         .getModel()) ? entity.getExtend()
                                                                                              .getModel()
                                                                                 : projectName);
                entityMap.put("extensionReferencedEntity", entity.getExtend()
                                                                 .getEntity());
            }
            // A navigation-group id makes the generated perspective nest under that group in the shared
            // application shell (the standalone shell is unaffected). Defaults to empty (top-level).
            if (notBlank(entity.getGroup())) {
                entityMap.put("perspectiveNavId", entity.getGroup());
            }
            if (rollupGuards.containsKey(name)) {
                // A LIST: a junction entity is capacity-bearing on BOTH its parents (an allocation may
                // not exceed the invoice's payable AND may not exceed the payment's amount), so each
                // capacity-bearing roll-up contributes its own guard and the DAO renders one check per
                // guard. A single-valued attribute silently dropped every guard but the first (#7448).
                entityMap.put("rollupGuards", rollupGuards.get(name));
            }
            if (resolveCopies.containsKey(name)) {
                entityMap.put("resolveCopies", resolveCopies.get(name));
            }
            // A calendar entity renders its records as events on a Harmonia x-h-calendar. The calendar is
            // an ADDITIONAL page, not a replacement: the entity keeps its own layout (MANAGE /
            // MANAGE_MASTER / MANAGE_DOCUMENT resolved below) with every page that layout brings, and the
            // calendar becomes its landing browse route while that layout's list moves to
            // /<Entity>/list (see the Harmonia shell template). So a document master browsed on a
            // calendar still edits on the document page - Print, line items and inline process tasks
            // included. The property names are PascalCased to match the .model property (and the
            // Jackson-serialized controller row) the calendar page reads.
            // refresh: (#8375) - the pages re-read themselves while a record is in one of these
            // statuses: the seed ids, comma-joined, and the interval in seconds. Nothing without the
            // key, so the pages of a model that does not use it generate byte-identically.
            if (entity.getRefresh() != null) {
                entityMap.put("refreshWhile", entity.getRefresh()
                                                    .statusIds()
                                                    .stream()
                                                    .map(String::valueOf)
                                                    .collect(Collectors.joining(",")));
                entityMap.put("refreshEvery", String.valueOf(entity.getRefresh()
                                                                   .everySeconds()));
            }
            if (entity.isCalendar()) {
                CalendarIntent cal = entity.getCalendar();
                if (dependent) {
                    // A composition child stays a DETAIL of its master (MANAGE_DETAILS layout, the
                    // detail registry, the master-filtered controller) - the calendar is HOW the
                    // master page renders this child's panel: an embedded x-h-calendar instead of
                    // the detail table. The flag + the calendar* properties ride the .model into
                    // detail-register.js; no standalone calendar page is generated.
                    entityMap.put("detailCalendar", "true");
                } else {
                    // Drives the additional calendar page + its routes; the layout stays the natural one.
                    entityMap.put("calendarView", "true");
                }
                if (cal != null) {
                    if (notBlank(cal.getStart())) {
                        entityMap.put("calendarStartProperty", IntentNaming.pascalCase(cal.getStart()));
                    }
                    if (notBlank(cal.getEnd())) {
                        entityMap.put("calendarEndProperty", IntentNaming.pascalCase(cal.getEnd()));
                    }
                    if (notBlank(cal.getTitle())) {
                        entityMap.put("calendarTitleProperty", IntentNaming.pascalCase(cal.getTitle()));
                    }
                    if (notBlank(cal.getColor())) {
                        entityMap.put("calendarColorProperty", IntentNaming.pascalCase(cal.getColor()));
                    }
                    if (notBlank(cal.getScope())) {
                        entityMap.put("calendarScopeProperty", IntentNaming.pascalCase(cal.getScope()));
                    }
                    entityMap.put("calendarInitialView", notBlank(cal.getInitialView()) ? cal.getInitialView()
                                                                                             .trim()
                                                                                             .toLowerCase()
                            : "month");
                } else {
                    entityMap.put("calendarInitialView", "month");
                }
                // A range entity is a span (start..end) - events render as all-day multi-day bars.
                if (entity.isRange()) {
                    entityMap.put("calendarRange", "true");
                }
            }
            // A slots entity renders as a Harmonia x-h-slot-picker for appointment/booking: free time
            // slots are bookable and open the create form prefilled with the chosen datetime. Reuses the
            // generated controller (existing records mark their slots taken) and the shared form. Like the
            // calendar above it is an ADDITIONAL page - the entity keeps its own layout and every page
            // that brings, the picker takes over the landing route, and the layout's browse page moves to
            // /<Entity>/list. A picker is how you CREATE a booking; the document/list is how you work
            // with one afterwards, and an author needs both.
            if (entity.isSlots()) {
                SlotsIntent slotsCfg = entity.getSlots();
                entityMap.put("slotsView", "true");
                if (slotsCfg != null) {
                    if (notBlank(slotsCfg.getStart())) {
                        entityMap.put("slotStartProperty", IntentNaming.pascalCase(slotsCfg.getStart()));
                    }
                    // A slot is booked per value of this to-one (#8097): the FK the server's check
                    // matches alongside the start.
                    RelationIntent slotResource = CheckSupport.toOne(entity, slotsCfg.getResource());
                    if (slotResource != null) {
                        entityMap.put("slotResourceProperty", IntentNaming.pascalCase(slotResource.getName()));
                    }
                    // What a booked slot reads as (#8936) - the picker labelled every booking
                    // "<Entity> #<id>". A to-one's FK is resolved to its referenced label by the page.
                    String slotTitle = slotTitle(entity, slotsCfg, slotResource);
                    if (slotTitle != null) {
                        entityMap.put("slotTitleProperty", IntentNaming.pascalCase(slotTitle));
                    }
                    entityMap.put("slotOpen", notBlank(slotsCfg.getOpen()) ? slotsCfg.getOpen()
                                                                                     .trim()
                            : "08:00");
                    entityMap.put("slotClose", notBlank(slotsCfg.getClose()) ? slotsCfg.getClose()
                                                                                       .trim()
                            : "18:00");
                    entityMap.put("slotStep", Integer.toString(slotsCfg.getStep() == null ? 30 : slotsCfg.getStep()));
                    if (slotsCfg.getDisabledDays() != null && !slotsCfg.getDisabledDays()
                                                                       .isEmpty()) {
                        StringBuilder days = new StringBuilder();
                        for (Integer d : slotsCfg.getDisabledDays()) {
                            if (days.length() > 0) {
                                days.append(",");
                            }
                            days.append(d);
                        }
                        entityMap.put("slotDisabledDays", days.toString());
                    }
                } else {
                    entityMap.put("slotOpen", "08:00");
                    entityMap.put("slotClose", "18:00");
                    entityMap.put("slotStep", "30");
                }
            }
            // A document master keeps its own perspective/nav but swaps the master-detail layout for the
            // document layout; it names its line-items entity so the document page renders that child as
            // the inline table (and any other composition children as ordinary detail panels). Resolved
            // independently of the calendar / slots views above, which are additional pages now.
            if (documentItems.containsKey(name)) {
                String itemsEntity = documentItems.get(name);
                entityMap.put("layoutType", "MANAGE_DOCUMENT");
                entityMap.put("documentItemsEntity", itemsEntity);
                // Humanized labels for the document editor: the master's singular ("Sales Invoice") and
                // the line-items' humanized + pluralized label ("Sales Invoice Items").
                entityMap.put("documentLabel", IntentNaming.humanize(name));
                entityMap.put("documentItemsLabel", IntentNaming.pluralize(IntentNaming.humanize(itemsEntity)));
                // duplicable: the document view offers a built-in Duplicate action that clones the
                // current document (header + line items) into a new draft (see the document template).
                if (entity.isDuplicable()) {
                    entityMap.put("duplicable", "true");
                    // What the copy must NOT carry over from the source (#7358): the fields handed back
                    // to the entity's own create-time rule, and the constants written into the clone.
                    // Without them every ordinary user field rides along, so "same invoice as last
                    // month" opens dated last month, due last month, with last month's tax event.
                    List<String> resets = duplicateResets(entity);
                    if (!resets.isEmpty()) {
                        entityMap.put("duplicateReset", resets);
                    }
                    List<Map<String, Object>> constants = duplicateDefaults(entity);
                    if (!constants.isEmpty()) {
                        entityMap.put("duplicateDefaults", constants);
                    }
                    // The copy's name probe and focus (#8663): scalars, so the .edm carries them as it is.
                    List<String> unique = duplicateUnique(entity);
                    if (!unique.isEmpty()) {
                        entityMap.put("duplicateUnique", String.join(",", unique));
                    }
                    if (notBlank(entity.getDuplicable()
                                       .getFocus())) {
                        entityMap.put("duplicateFocus", IntentNaming.pascalCase(entity.getDuplicable()
                                                                                      .getFocus()
                                                                                      .trim()));
                    }
                }
                // Chat items: render the line-items pane as a conversation thread instead of the editable
                // table. Resolve which child property is the message body (and the optional internal
                // flag) from the items child's field roles; author + timestamp come from its audit
                // columns. The Harmonia document template branches on documentItemsLayout == "chat".
                if (entity.isChatItems()) {
                    entityMap.put("documentItemsLayout", "chat");
                    EntityIntent itemsChild = byName.get(itemsEntity);
                    if (itemsChild != null) {
                        for (FieldIntent itemField : itemsChild.getFields()) {
                            if (itemField.isMessageBody()) {
                                entityMap.put("chatBodyProperty", IntentNaming.pascalCase(itemField.getName()));
                            }
                            if (itemField.isMessageInternal()) {
                                entityMap.put("chatInternalProperty", IntentNaming.pascalCase(itemField.getName()));
                            }
                        }
                    }
                }
                // Calendar items: the line-items child itself declares `view: calendar`, so the items
                // pane renders as an embedded x-h-calendar instead of the row grid - a day-grained line
                // (a booked day, an allocated hour) is entered on a calendar. The child is the document's
                // items entity, so it is deliberately NOT a secondary detail panel; without this the
                // child's calendar declaration was emitted and then filtered out, rendering nothing.
                // The calendar's own configuration rides the child's detail registration
                // (detail-register.js `calendar: {...}`), which the document page reads at runtime.
                else if (isCalendarItemsChild(byName.get(itemsEntity))) {
                    entityMap.put("documentItemsLayout", "calendar");
                }
            }
            // A plain PRIMARY entity with NO composition children of its own is standalone, not a
            // master-detail. Give it the fuller MANAGE list layout (search / sort / per-column filter,
            // humanized title) rather than the default MANAGE_MASTER, which is meant for entities that
            // actually own detail children (a value in compositionParents).
            else if (!extension && !dependent && !setting && !compositionParents.containsValue(name)) {
                entityMap.put("layoutType", "MANAGE");
            }
            // A document master (owns a *Item / DocumentItem composition child) gets a generated .print
            // template + feeder, so its edit surface can offer a Print button. Flag it independently of
            // the layout - the MANAGE_DOCUMENT layout renders Print in the document view, and the flag is
            // what lets the shared manage form show Print too for a master whose edit surface is that
            // form. (Neither the calendar nor the slots view overrides the layout any more, so a document
            // browsed on either still edits on its document page.)
            if (documentItems.containsKey(name)) {
                entityMap.put("hasPrint", "true");
            }
            // multilingual: the entity keeps per-language values in a sibling <TABLE>_LANG table. The
            // schema template generates that table and the Java DAO template overlays translated values
            // on every read for the caller's Accept-Language (same attribute the EDM editor writes).
            if (entity.isMultilingual()) {
                entityMap.put("multilingual", "true");
            }
            // history: every write through the generated repository is recorded as field-level deltas in
            // a sibling <TABLE>_HISTORY table. The schema template generates that table, the Java DAO
            // template appends to it, and the generated form shows it as a read-only History panel.
            // Where audit: true keeps only the last writer in four columns of the row, this keeps the
            // whole trail - which is what a regulated domain has to be able to answer.
            if (entity.isHistorized()) {
                entityMap.put("history", "true");
            }
            // importLedger: a file import writes this entity's rows, and every attempt - imported,
            // refused as a duplicate, rejected - is recorded in a sibling <TABLE>_IMPORTS table the
            // schema template generates and the generated import appends to.
            if (importTargets.contains(name)) {
                entityMap.put("importLedger", "true");
            }
            // captureLedger: a document capture creates this entity's records, and every attempt -
            // captured, rejected, failed - is recorded in a sibling <TABLE>_CAPTURES table the schema
            // template generates and the generated capture appends to, with the provider, the model, the
            // tokens and what it flagged for review.
            if (captureTargets.contains(name)) {
                entityMap.put("captureLedger", "true");
            }
            // captureUnderMaster: the capture creates a line of an existing record (#8626), so the line's
            // controller lends it the master lock its own create applies (requireCaptureMasterMutable).
            if (captureTargets.contains(name) && compositionParents.containsKey(name)) {
                entityMap.put("captureUnderMaster", "true");
            }
            // dropped (#7635): the columns of former fields and relations a publish removes, data
            // included. A field simply deleted from the intent keeps its column and its values; this
            // list is the explicit contract step. Comma-separated, so it survives the scalar-only .edm.
            if (!entity.getDropped()
                       .isEmpty()) {
                entityMap.put("dataDropped", entity.getDropped()
                                                   .stream()
                                                   .map(dropped -> IntentNaming.upperSnake(name) + "_"
                                                           + IntentNaming.upperSnake(dropped.trim()))
                                                   .collect(Collectors.joining(",")));
            }
            // A file-child: mark it so the generated controller emits the download (and, when editable,
            // upload/delete) verbs and the Harmonia master/document view renders it as a Files panel
            // (a composition detail already, so the master-detail wiring is unchanged). A Snapshot is
            // read-only - copies are generated server-side, never uploaded or deleted by the user - so
            // it also carries attachmentReadOnly, which suppresses the upload verb and the panel's
            // upload/remove controls (download + list only).
            if (entity.isFileChild()) {
                entityMap.put("attachmentEntity", "true");
                if (entity.isSnapshot()) {
                    entityMap.put("attachmentReadOnly", "true");
                }
            }
            // An export ledger stores each run's file the way a snapshot stores its copy - written by the
            // generated export, never uploaded - so it takes the same read-only download surface, and it
            // is append-only: a run record is the evidence of what was filed, not an editable row.
            boolean exportLedger = exportLedgers.contains(name);
            if (exportLedger) {
                entityMap.put("attachmentEntity", "true");
                entityMap.put("attachmentReadOnly", "true");
                entityMap.put("immutableAlways", "true");
            }
            // A child collection that does NOT freeze with its master. The master's immutability locks
            // the document's own content; this child is a different entity with its own controller,
            // which already accepts the writes - only the generated UI was extending the master's lock
            // over it. Emitted (and consumed by the detail registration) only when false, so a model
            // that says nothing keeps byte-identical output.
            if (!entity.locksWithMaster()) {
                entityMap.put("locksWithMaster", "false");
            }
            // A status-gated detail panel (intent `visibleWhen:` on a composition child, #7502): the
            // condition over the MASTER the panel is rendered under. The detail registration carries it
            // to the shared panel, which stays absent until it holds - UI-only, the rows are untouched.
            if (entity.getVisibleWhen() != null) {
                entityMap.put("visibleWhen", visibleWhenCondition(entity.getVisibleWhen()));
            }
            // Declared enrichment phases (#6929): the moments between "the row was inserted" and "the row
            // is complete". The Java DAO template turns each into an announce<Phase> method - the
            // enriching listener writes its values through that one call, so the value and the notice
            // commit together and a consumer bound to the phase reads the ENRICHED row instead of
            // racing the write, which publishes nothing on its own.
            if (!entity.getPhases()
                       .isEmpty()) {
                entityMap.put("phases", String.join(",", entity.getPhases()));
            }
            // The events a tenant's external system may subscribe to as webhooks (#8689): the DAO template
            // renders them, with the three properties a thin event carries, into the descriptor the
            // webhook registry validates subscriptions against. Emitted only when declared, so a model
            // that exposes nothing generates byte-identically.
            if (!entity.getWebhooks()
                       .isEmpty()) {
                putWebhooks(entityMap, entity, exportLedger);
            }
            // The tools the application offers to assistants over this entity (#9351): the REST template
            // renders each into the entity's controller, so it reads through the controller's own gate.
            // Emitted only when declared, so a model that offers nothing generates byte-identically.
            List<Map<String, Object>> tools =
                    ToolSupport.entityTools(entity, model, relation -> readRules(context, usesByAlias.get(relation.getModel()), relation));
            if (!tools.isEmpty()) {
                entityMap.put(ToolSupport.MODEL_KEY, tools);
                if (context != null) {
                    ToolSupport.unscopedAggregates(entity, model)
                               .forEach(context::addIssue);
                }
            }
            // What no tool may answer of this entity, for a model that answers a relation to it by its label
            // (#9558). Emitted only when something is kept out.
            String keptOutOfTools = ToolSupport.keptOutProperties(entity, byName);
            if (!keptOutOfTools.isEmpty()) {
                entityMap.put(CrossModelSupport.KEPT_OUT_OF_TOOLS, keptOutOfTools);
            }
            // Custom Java imports for the generated entity Repository (e.g. a calculated-field action's
            // CalculatedField class). Base64-encoded to match the EDM editor's serialization, which the
            // generation pipeline decodes before emitting them into the import block.
            if (notBlank(entity.getImports())) {
                entityMap.put("importsCode", Base64.getEncoder()
                                                   .encodeToString(entity.getImports()
                                                                         .getBytes(StandardCharsets.UTF_8)));
            }
            if (!extension && !dependent && !setting) {
                perspectiveList.add(perspectiveEntry(name, perspectiveOrder, iconUrl(entity.getIcon())));
                perspectiveOrder++;
            }

            List<Map<String, Object>> properties = new ArrayList<>();
            // A file-child (function: Attachment or Snapshot) is a first-class entity, but the author
            // declares no fields at all (the file-metadata columns are injected below), so synthesize
            // the generated integer primary key it still needs.
            if ((entity.isFileChild() || exportLedger) && entity.getFields()
                                                                .stream()
                                                                .noneMatch(FieldIntent::isPrimaryKey)) {
                FieldIntent id = new FieldIntent();
                id.setName("id");
                id.setType("integer");
                id.setPrimaryKey(true);
                id.setGenerated(true);
                properties.add(propertyMap(name, id));
            }
            for (FieldIntent field : entity.getFields()) {
                if (field.getName() == null || field.getName()
                                                    .isBlank()) {
                    continue;
                }
                Map<String, Object> property = propertyMap(name, field);
                // A value the platform issues - a uuid, a document number - is no label to translate
                // (#9614): without the marker the schema gave it a language column nobody fills, and
                // every condition on it read coalesce(translation, base), past the column's index.
                if (entity.isMultilingual() && field.isPlatformIssued()) {
                    property.put("translatable", "false");
                }
                // The identity is stored in its LoginIdentity canonical form - trimmed and lower-cased -
                // by the repository's normalize, the one writer of every write path, so the login,
                // brought to the same form, is matched exactly, and a plain unique key refuses the
                // same address typed in another case.
                if (field.getName()
                         .equals(entity.getIdentity())) {
                    property.put("normalizeTrim", "true");
                    property.put("normalizeCase", "lower");
                }
                // A roll-up target is derived whether or not the author wrote readOnly (#8442): the flag
                // is what keeps it out of a REST create and preserves it on a full-row update, while the
                // roll-up handler writes it through the targeted updateDerived.
                if (rollupTargets.getOrDefault(name, Set.of())
                                 .contains(IntentNaming.pascalCase(field.getName()))) {
                    property.put("isReadOnlyProperty", "true");
                }
                // The balance of an unenforced capacity roll-up (#7904) is also recomputed by the
                // parent's own repository, so an edit of the capacity moves it without a child event.
                RollupIntent measured = measuredBalances.getOrDefault(name, Map.of())
                                                        .get(IntentNaming.pascalCase(field.getName()));
                if (measured != null) {
                    property.put("balanceCapacity", IntentNaming.pascalCase(measured.getCapacity()));
                    property.put("balanceSum", IntentNaming.pascalCase(measured.getField()));
                    putIfPresent(property, "balanceCapacityType", integralFieldClass(entity, measured.getCapacity()));
                    putIfPresent(property, "balanceSumType", integralFieldClass(entity, measured.getField()));
                }
                // A scalar field with dependsOn is auto-populated from the trigger's target record
                // (no filterBy - there is no option list to narrow).
                putDependsOn(property, entity, field.getDependsOn(), null, null, byName, usesByAlias, context);
                properties.add(property);
            }
            // A label expression (intent `label:`) synthesizes a stored, read-only Name property -
            // recomputed by the generated repository on every write, so lookups and dropdowns show
            // a meaningful display name everywhere (the platform's label resolution prefers "Name").
            if (entity.getLabel() != null && !entity.getLabel()
                                                    .isBlank()) {
                properties.add(untranslatedOn(entity, labelNameProperty(name)));
            }
            // An entity a process starts on create carries a ProcessId back-reference (the runtime
            // listener/handler writes the started process-instance id here). See TriggerSupport.
            if (triggerTargets.contains(name)) {
                Map<String, Object> processId = processIdProperty(name);
                Map<String, Object> processIds = processIdsProperty(name);
                // `systemProperties.processId.visibleTo` (#8692): the pages show the pair only to those
                // roles. Display only - unlike a field's roleRead, the REST responses keep serving the
                // value, because the page correlates the record's process tasks on ProcessId.
                String processIdRoles = processIdDisplayRoles(model);
                if (processIdRoles != null) {
                    processId.put("roleDisplay", processIdRoles);
                    processIds.put("roleDisplay", processIdRoles);
                }
                properties.add(untranslatedOn(entity, processId));
                properties.add(untranslatedOn(entity, processIds));
            }
            // The parent of a capacity roll-up with a status remembers the status that roll-up displaced,
            // so a sum back at zero can restore it (#7016). See displacedStatusProperty.
            for (String statusProperty : displacedStatuses.getOrDefault(name, List.of())) {
                properties.add(displacedStatusProperty(name, statusProperty));
            }
            // A file-child (function: Attachment or Snapshot) gets the standard file-metadata columns
            // injected (like audit:) - the author never hand-writes plumbing; the upload (attachment) or
            // the generator (snapshot) sets them server-side. FileName is the row's display title;
            // StoragePath is the CMS reference. Implicitly audited (who created it when). A Snapshot also
            // carries a Version - the copy's sequence within its master (DOCUMENT_VERSION widget).
            boolean audited = entity.isAudited();
            if (entity.isFileChild()) {
                properties.addAll(attachmentProperties(name));
                if (entity.isSnapshot()) {
                    properties.add(versionProperty(name));
                }
                audited = true;
            }
            // An export ledger: what ran, with which inputs, how it ended, and the file it produced.
            // Implicitly audited, so every run says who started it and when.
            if (exportLedger) {
                properties.addAll(exportLedgerProperties(name, normalisingLedgers.contains(name), languageLedgers.contains(name)));
                properties.addAll(attachmentProperties(name));
                audited = true;
            }
            // The four standard audit columns, populated by the platform's audit annotations downstream.
            if (audited) {
                properties.addAll(auditProperties(name));
            }
            List<Map<String, Object>> relations = new ArrayList<>();
            boolean compositionAssigned = false;
            for (RelationIntent relation : entity.getRelations()) {
                if (!"manyToOne".equals(relation.getKind()) && !"oneToOne".equals(relation.getKind())
                        && !"subset".equals(relation.getKind())) {
                    continue;
                }
                if (relation.getName() == null || relation.getTo() == null) {
                    continue;
                }
                // A subset relation lowers to ONE plain VARCHAR property on the declaring entity - the
                // MULTISELECT widget over the target's rows - never an FK: no relationship* attributes
                // (the schema template emits a foreign key gated solely on relationshipEntityName) and
                // no <relation> element, so no diagram edge and no FK constraint can appear. The where:
                // option filter rides the same optionsFilter scalars the to-one dropdowns use.
                if ("subset".equals(relation.getKind())) {
                    Map<String, Object> subsetProperty = subsetProperty(name, relation, byName.get(relation.getTo()),
                            perspectiveFor(relation.getTo(), compositionParents, settingEntities));
                    putOptionsFilter(subsetProperty, relation, null);
                    properties.add(subsetProperty);
                    continue;
                }
                // A cross-model relation references an entity owned by another intent model: emit a
                // PROJECTION to that model plus a local integer FK + dropdown. The owner owns the table /
                // DAO / controller. The FK relation is still emitted as a <relation> link (below), exactly
                // like a same-model one, so the EDM modeler draws the arrow from the FK to the projection
                // box (the diagram edge is generated from document.relationsByEntity); the intent pipeline
                // generates downstream code from the .model twin, which carries no relations, so this link
                // only affects the .edm diagram.
                if (relation.isCrossModel()) {
                    UsesIntent uses = usesByAlias.get(relation.getModel());
                    if (uses == null) {
                        LOGGER.warn("Skipping cross-model relation [{}] of [{}] - model [{}] is not in uses:",
                                LoggedValue.of(relation.getName()), LoggedValue.of(name), LoggedValue.of(relation.getModel()));
                        continue;
                    }
                    CrossModelSupport.TargetInfo info = CrossModelSupport.resolve(context, uses, relation.getTo());
                    Map<String, Object> fkProperty = crossModelRelationProperty(name, relation, info);
                    putSystemBackReference(fkProperty, relation, systemBackReferences.getOrDefault(name, Set.of()));
                    putDependsOn(fkProperty, entity, relation.getDependsOn(), info.keyField(), info.propertyNames(), byName, usesByAlias,
                            context);
                    putDependsOnMore(fkProperty, entity, relation, info.keyField(), info.propertyNames(), byName, usesByAlias, context);
                    putOptionsFilter(fkProperty, relation, info.propertyNames());
                    putPickable(fkProperty, name, relation, info.propertyNames());
                    putInlineCreate(fkProperty, relation, null);
                    putLeafOnly(fkProperty, relation, info.hierarchyProperty(), info.resolved());
                    putPersonal(fkProperty, relation, info.identityProperty(), info.labelField(), info.resolved());
                    putPartner(fkProperty, relation, info.identityProperty(), info.labelField(), info.resolved());
                    putOwner(fkProperty, relation, info.identityProperty(), info.resolved());
                    properties.add(fkProperty);
                    projectionEntities.computeIfAbsent(relation.getTo(), target -> projectionEntity(uses, target, info));
                    // Draw the FK arrow to the projection the same way a same-model relation draws it: this
                    // link feeds document.relationsByEntity, from which appendMxGraphModel emits the mxGraph
                    // edge (owner FK cell -> projection PK cell). The target lives in another model, so
                    // relationLink's target is null and referencedProperty defaults to the projection's "Id".
                    relations.add(relationLink(name, relation, null, info.perspectiveName()));
                    continue;
                }
                boolean composition = !compositionAssigned && relation.isComposition();
                compositionAssigned |= composition;
                EntityIntent target = byName.get(relation.getTo());
                String targetPerspective = perspectiveFor(relation.getTo(), compositionParents, settingEntities);
                Map<String, Object> fkProperty = relationProperty(name, relation, target, composition, targetPerspective);
                putSystemBackReference(fkProperty, relation, systemBackReferences.getOrDefault(name, Set.of()));
                putDependsOn(fkProperty, entity, relation.getDependsOn(), target == null ? "Id" : keyFieldName(target), null, byName,
                        usesByAlias, context);
                putDependsOnMore(fkProperty, entity, relation, target == null ? "Id" : keyFieldName(target), null, byName, usesByAlias,
                        context);
                putOptionsFilter(fkProperty, relation, null);
                putPickable(fkProperty, name, relation, null);
                putInlineCreate(fkProperty, relation, target);
                putStatusSteps(fkProperty, model, entity, relation);
                putStatusVariants(fkProperty, model, relation);
                putStatusStages(fkProperty, model, relation);
                putLeafOnly(fkProperty, relation,
                        target == null || target.getHierarchy() == null ? null : IntentNaming.pascalCase(target.getHierarchy()), true);
                putTree(fkProperty, entity, relation);
                putPersonal(fkProperty, relation,
                        target == null || target.getIdentity() == null ? null : IntentNaming.pascalCase(target.getIdentity()),
                        target == null ? null : labelFieldName(target, relation), true);
                putPartner(fkProperty, relation,
                        target == null || target.getIdentity() == null ? null : IntentNaming.pascalCase(target.getIdentity()),
                        target == null ? null : labelFieldName(target, relation), true);
                putOwner(fkProperty, relation,
                        target == null || target.getIdentity() == null ? null : IntentNaming.pascalCase(target.getIdentity()), true);
                putInheritedPersonalReadOnly(fkProperty, relation, composition);
                // The target declares a row order (#7727), so this picker lists its options in it
                // rather than re-sorting them by display text - the default since #7464.
                if (target != null && !target.getOrderBy()
                                             .isEmpty()) {
                    fkProperty.put("widgetOptionsOrdered", "true");
                }
                properties.add(fkProperty);
                relations.add(relationLink(name, relation, target, targetPerspective));
            }
            // Explicit UI control order (intent `order:`): reorder the properties so the generated
            // form/list controls follow the author's sequence (fields and to-one relations interleaved)
            // instead of the default fields-then-relations layout. Unlisted properties keep their
            // relative position, appended after the listed ones.
            properties = applyOrder(properties, entity.getOrder());
            // List-only columns (intent `list:`, #7614): the named properties are the exact list column
            // set - major on, every other property's major off - and their sequence rides the entity as
            // `listOrder`, which the templates read so the list order no longer follows `order:`.
            applyListColumns(entityMap, properties, entity);
            // The line under the record page's title (intent `subtitle:`, #8370), as `list:` rides as
            // `listOrder`: the resolved property names, comma-separated, in the authored sequence.
            applySubtitle(entityMap, properties, entity);
            // Default row order (intent `orderBy:`, #7727): the sequence rides the entity as a single
            // scalar the generation pipeline turns into the list endpoint's ORDER BY.
            applyOrderBy(entityMap, entity.getOrderBy());
            if (CreateItemsSupport.isGenerated(entity, model, context)) {
                // The create copies the lines of the document it names (intent `createItems:`, #9194): the
                // controllers hand their save to this handler, generated beside the model's glue.
                entityMap.put("createItemsHandler", CreateItemsSupport.handlerName(entity));
            }
            if (entity.isSystemWritten()) {
                // Written by the application only (intent `systemWritten: true`, #8503): the controllers
                // refuse every REST write and the pages offer none; the repository is untouched.
                entityMap.put("systemWritten", "true");
            }
            if (Boolean.TRUE.equals(entity.getImmutable())) {
                // Append-only (intent `immutable: true`): every record is read-only for user writes from
                // the moment it is created - e.g. the snapshot stored when a document is sent.
                entityMap.put("immutableAlways", "true");
            } else if (entity.getImmutableWhen() != null && !entity.getImmutableWhen()
                                                                   .isBlank()) {
                // Status-scoped (intent `immutableWhen: "<Status> == <id> [|| ...]"`): compiled here into
                // the status property + the seed-id list the controller template consumes - user writes
                // are rejected while the EntityStatus FK holds one of these ids (system writes stay
                // possible).
                RelationIntent status = entityStatusRelation(entity);
                if (status != null) {
                    java.util.List<String> ids = new java.util.ArrayList<>();
                    java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("==\\s*(\\d+)")
                                                                             .matcher(entity.getImmutableWhen());
                    while (matcher.find()) {
                        ids.add(matcher.group(1));
                    }
                    entityMap.put("immutableStatusProperty", IntentNaming.pascalCase(status.getName()));
                    entityMap.put("immutableStatusValues", String.join(",", ids));
                }
            }
            putPeriod(entityMap, entity);
            putProcessDeleteGuards(entityMap, entity, model);
            putWorkflowStatus(entityMap, entity, model, displacedStatuses);
            putLifecycle(entityMap, entity, model);
            putStatusStamps(entityMap, entity);
            putSingleFlags(entityMap, entity);
            if (entity.getHierarchy() != null && !entity.getHierarchy()
                                                        .isBlank()) {
                // The tree edge: the FK property of the entity's self-relation named by `hierarchy`.
                // The Harmonia list renders a tree off it and pickers indent/leaf-filter by it.
                entityMap.put("hierarchyProperty", IntentNaming.pascalCase(entity.getHierarchy()));
            }
            if (entity.getIdentity() != null && !entity.getIdentity()
                                                       .isBlank()) {
                // The current-user mapping: the field of THIS entity matched against the logged-in
                // username. Consumers referencing this entity (incl. cross-model, via TargetInfo)
                // read it to scope their personal surfaces.
                entityMap.put("identityProperty", IntentNaming.pascalCase(entity.getIdentity()));
            }
            if (entity.getLabel() != null && !entity.getLabel()
                                                    .isBlank()) {
                // Template-ready label parts (a List - .model twin only): literals interleaved with
                // field / one-hop relation tokens, property names PascalCased to the generated model.
                // A relation token's `relation` is the FK PROPERTY name; the DAO template loads the
                // target through the repository ModelParameterProcessor derives for that FK.
                entityMap.put("labelExpression", entity.getLabel());
                entityMap.put("labelParts", buildLabelParts(entity, byName));
            }
            // An entity whose rows are GROUPED by something maintained asynchronously - the keys of every
            // aggregate over it, and the parent FK of every roll-up it feeds - carries those columns plus
            // its pk, so the DAO can notice that a write MOVED the row between groups. A move has two
            // sides and only one of them has an event of its own, so the DAO publishes the row on the
            // dedicated "-rekeyed" topic for the aggregate / roll-up handlers to repair the other.
            List<Map<String, String>> groupingKeys = new ArrayList<>();
            Set<String> seenGroupingKeys = new LinkedHashSet<>();
            if (model.getAggregates() != null) {
                for (AggregateIntent a : model.getAggregates()) {
                    if (a.getOf() == null || !a.getOf()
                                               .equals(entity.getName())) {
                        continue;
                    }
                    for (String key : a.getBy()) {
                        addGroupingKey(groupingKeys, seenGroupingKeys, key);
                    }
                }
            }
            // A roll-up groups its child rows by ONE column - the `via` relation's FK - and re-parenting a
            // child is the ordinary way that column moves. Without it here, only aggregate sources were
            // tracked and a re-parented roll-up child left its former parent's total stale forever (#6819).
            for (RollupIntent rollup : model.getRollups()) {
                // A CROSS-MODEL child's grouping column belongs to the owner model's own .model - this
                // one must not claim it off a local entity that merely shares the foreign child's name.
                if (rollup.isCrossModelChild()) {
                    continue;
                }
                if (rollup.getVia() != null && entity.getName()
                                                     .equals(rollup.getEntity())) {
                    addGroupingKey(groupingKeys, seenGroupingKeys, rollup.getVia());
                }
            }
            // A settlement pairs a payment and an invoice by their match columns (Customer, Company), so a
            // correction that moves one of them on EITHER side re-targets the allocation - that side's
            // rekey handler releases and re-settles from the store. Without these keys the DAO never
            // notices the move and the junction rows keep paying the OLD counterparty's invoices
            // (payment side #6864, invoice side #8964).
            for (SettlementIntent settlement : model.getSettlements()) {
                if ((entity.getName()
                           .equals(settlement.getPayment())
                        || entity.getName()
                                 .equals(settlement.getInvoice()))
                        && settlement.getMatch() != null) {
                    for (String matchColumn : settlement.getMatch()) {
                        addGroupingKey(groupingKeys, seenGroupingKeys, matchColumn);
                    }
                }
            }
            if (!groupingKeys.isEmpty()) {
                entityMap.put("groupingKeys", groupingKeys);
                FieldIntent groupingPk = primaryKeyOf(entity);
                entityMap.put("groupingSourcePk", groupingPk == null ? "Id" : IntentNaming.pascalCase(groupingPk.getName()));
            }
            List<Map<String, Object>> checkMaps =
                    buildChecks(entity, entities, model.getAggregates(), byName, compositionParents, crossModelLookup(context, usesByAlias),
                            systemStatusTargets.getOrDefault(entity.getName(), Set.of()), usesByAlias.keySet());
            typeRejectedStatuses(properties, checkMaps);
            if (!checkMaps.isEmpty()) {
                // Declarative validations. A List, so it lives only in the .model twin (the scalar-only
                // .edm XML skips it via the Iterable guard), consumed by the DAO/REST templates.
                entityMap.put("checks", checkMaps);
            }
            // Composite business keys. Like checks, a List living only in the .model twin - read by the
            // schema template (which emits the constraint) and by the REST template (which turns the
            // database's violation back into the authored message).
            List<Map<String, Object>> uniqueMaps = buildUniqueConstraints(entity, model);
            if (!uniqueMaps.isEmpty()) {
                entityMap.put("uniqueConstraints", uniqueMaps);
            }
            // Money fields rounded to the minor units of the currency they are stated in (#8307 / #8327).
            buildRoundTo(entity, entityMap, properties, byName, compositionParents, crossModelLookup(context, usesByAlias));
            // Dates that follow another date plus a number of days until the user edits them (#9210).
            buildFollows(entity, entityMap, properties, byName, compositionParents, crossModelLookup(context, usesByAlias));
            typeDisplacedStatuses(properties, displacedStatuses.getOrDefault(name, List.of()));
            // The status relations a roll-up keeps a status of (#9896): the repository announces every
            // authored move of them with the row as it stood before, so the roll-up can take a parent over
            // that leaves a status it was kept from.
            List<String> keptStatuses = keptFromRollups.getOrDefault(name, List.of());
            if (!keptStatuses.isEmpty()) {
                entityMap.put("rollupStatuses", String.join(",", keptStatuses));
            }
            // ...and those two or more roll-ups move (#9978): there a roll-up's own derived write announces
            // its move too, since it can leave a status the other roll-up was kept from.
            List<String> sharedStatuses = sharedByRollups.getOrDefault(name, List.of());
            if (!sharedStatuses.isEmpty()) {
                entityMap.put("rollupSharedStatuses", String.join(",", sharedStatuses));
            }
            entityMap.put("properties", properties);
            entityList.add(entityMap);
            builtByName.put(name, entityMap);
            if (!relations.isEmpty()) {
                document.relationsByEntity.put(name, relations);
            }
        }
        // Read-only registers of the records REFERENCING an entity, resolved in their own sweep: a
        // same-model source may be declared after the entity that lists it, so every entity has to be
        // built before any register can read one. The collection columns go first: a register
        // reproduces its source's list columns, and they are some of them.
        buildCollectionColumns(entities, builtByName, byName, compositionParents, settingEntities,
                relation -> readRules(context, usesByAlias.get(relation.getModel()), relation));
        buildRelatedRegisters(context, entities, builtByName, usesByAlias);
        // Record-page banners (#8371) read the registers just built, for the foreign key and the key of
        // the rows they test.
        buildBanners(entities, builtByName);
        // share: (#8613) - the declaration that an entity's issued copy may be handed out through a link.
        buildShare(entities, builtByName, byName, compositionParents, settingEntities, crossModelLookup(context, usesByAlias));
        // The reverse link of a scoped calendar: the record the calendar filters by gets a way to open
        // it. Same sweep reason as the registers above - the scope target may be declared after the
        // calendar entity that names it.
        buildScopedCalendars(entities, builtByName);
        // The reverse index of checks: agree - each record a junction row links must know which of its
        // properties the junction's rows rely on, so a write to the parent cannot re-point what the
        // check holds the pairing to (#7589). Same sweep reason as the two above.
        buildAgreeGuards(entities, builtByName, byName, compositionParents, crossModelLookup(context, usesByAlias));
        // Append the synthesized PROJECTION entities (read-only cross-model references). They carry no
        // perspective so they stay out of this app's navigation, and downstream filters skip them for
        // table / DAO / controller / role generation.
        entityList.addAll(projectionEntities.values());

        Map<String, Object> body = new LinkedHashMap<>();
        // Model-level caption for the generated app (the Harmonia shell title / sidebar header). The
        // intent's `name` (humanised) is more meaningful than the raw project name; the `description`
        // rides along as a subtitle/tooltip. Both are ignored by tooling that only reads entities.
        // Branding precedence: .settings branding (developer-owned, per-deployment) wins over the
        // intent's own name/description/icon, which win over the defaults. So one model can be
        // rebranded per deployment by editing .settings, without touching the intent.
        IntentSettings.Branding branding = settings.getBranding();
        String title = notBlank(branding.getTitle()) ? branding.getTitle() : IntentNaming.humanize(model.getName());
        body.put("title", title);
        String description = notBlank(branding.getDescription()) ? branding.getDescription() : model.getDescription();
        if (notBlank(description)) {
            body.put("description", description);
        }
        // Optional brand icon (Lucide name or image URL) for the shell header; the UI template
        // defaults it when absent.
        String icon = notBlank(branding.getIcon()) ? branding.getIcon() : model.getIcon();
        if (notBlank(icon)) {
            body.put("icon", icon);
        }
        // Data-language codes the app offers (intent `languages:`). Carried on the .model root, and as a
        // JSON-string attribute of the .edm's <model> element so a diagram save cannot drop it (#6882);
        // the Harmonia shell's Region & Language setting lists them and sends the choice as
        // Accept-Language on every request.
        if (!model.getLanguages()
                  .isEmpty()) {
            body.put("languages", new ArrayList<>(model.getLanguages()));
        }
        // Custom dashboard widgets (top-level `widgets:`): developer-supplied REST KPIs (kind kpi -
        // the url returns {value, description?}) and embedded pages (kind page - the url is iframed).
        // Carried on the .model root; the Harmonia shell template bakes them into the dashboard.
        List<Map<String, Object>> customWidgets = buildCustomWidgets(model);
        if (!customWidgets.isEmpty()) {
            body.put("widgets", customWidgets);
        }
        // Custom per-record action labels (transitions + generates): the descriptors reference
        // <project>:<model>-model.actions.<name> translation keys, and the template engine's
        // translate action folds this map into the generated en catalog - so a Void/Save-as-Template
        // button localizes like every other label instead of staying hardcoded English.
        Map<String, String> customActionLabels = buildCustomActionLabels(model);
        if (!customActionLabels.isEmpty()) {
            body.put("customActionLabels", customActionLabels);
        }
        // A create-from dialog's own texts (#9197) - its description, its run button's caption and its
        // inputs' help lines - by action name: the translate action folds them into the en catalog's
        // actionTexts section, beside the labels, so the dialog is translated like its button.
        Map<String, Object> customActionTexts = buildCustomActionTexts(model);
        if (!customActionTexts.isEmpty()) {
            body.put("customActionTexts", customActionTexts);
        }
        // A create-from's authored `items: refuse:` sentences (#8646), by their key under the catalog's
        // checks: the translate action folds them into the en catalog, so the refusal a run answers is
        // translated like a check's.
        Map<String, String> generateRefusals = buildGenerateRefusals(model);
        if (!generateRefusals.isEmpty()) {
            body.put("generateRefusals", generateRefusals);
        }
        // BPM user-task labels (the processes' userTask steps), keyed by the authored step name -
        // the same convention as customActionLabels. The translate action folds this map into the
        // generated en catalog's processes section; the process declares that catalog, so a task's key
        // is the catalog plus its BPMN id (ProcessLabelKeys), and an Approve/Issue/Send button
        // localizes instead of always showing the English BPMN task name.
        Map<String, String> processTaskLabels = buildProcessTaskLabels(model);
        if (!processTaskLabels.isEmpty()) {
            body.put("processTaskLabels", processTaskLabels);
        }
        // Every notify block's subject, body and marked-up alternative (#8787), by the path the
        // generated sender resolves them under: the translate action folds them into the en catalog's
        // mail section, so a mail is translated per recipient like any other message.
        Map<String, Object> mailTexts = buildMailTexts(model);
        if (!mailTexts.isEmpty()) {
            body.put("mailTexts", mailTexts);
        }
        // Every text a posting or a create-from writes into a record (#9697), by the path its generated
        // code resolves it under: the translate action folds them into the en catalog, so the text is
        // written in the application's language like any other message.
        List<GeneratesIntent> creates = new ArrayList<>(model.getGenerates());
        creates.addAll(CreateItemsSupport.declared(model));
        Map<String, Object> writtenTexts = WrittenTexts.of(model, creates);
        if (!writtenTexts.isEmpty()) {
            body.put("writtenTexts", writtenTexts);
        }
        // The application's reports, for the Harmonia shell to bake into config.js: its Reports
        // section and dashboard tiles then need no runtime discovery through the core repository API,
        // which only ADMINISTRATOR and OPERATOR may call (#8277). A model without the key keeps the
        // shell's discovery, for the reports a developer generated outside the intent. The
        // context-less test seams build no report.
        if (context != null) {
            List<Map<String, Object>> reports = ReportIntentGenerator.shellManifest(context);
            if (!reports.isEmpty()) {
                body.put("reports", reports);
            }
        }
        body.put("entities", entityList);
        body.put("perspectives", perspectiveList);
        body.put("navigations", new ArrayList<>());
        // Process glue (triggers, decision resolvers) is NOT part of the EDM - it lives in the
        // sibling <intent>.glue file (GlueIntentGenerator). The EDM keeps only the persisted
        // ProcessId column it adds to a trigger-target entity.
        document.modelJson.put("model", body);
        return document;
    }

    /**
     * The display labels of the per-record custom actions ({@code transitions:} + {@code generates:}),
     * keyed by action name - one derivation shared with the descriptor generators
     * ({@link IntentNaming#customActionLabel}), so the catalog entry always matches the button's
     * fallback label.
     */
    private static Map<String, String> buildCustomActionLabels(IntentModel model) {
        Map<String, String> labels = new LinkedHashMap<>();
        for (TransitionIntent transition : model.getTransitions()) {
            if (transition.getName() != null && !transition.getName()
                                                           .isBlank()) {
                labels.put(transition.getName(), IntentNaming.customActionLabel(transition.getName(), transition.getLabel()));
            }
        }
        for (GeneratesIntent generates : model.getGenerates()) {
            // An event-driven create-from with no button contributes no action, so it needs no label -
            // a catalog entry for it would be a translation nothing ever renders.
            if (generates.getName() != null && !generates.getName()
                                                         .isBlank()
                    && generates.hasButton()) {
                labels.put(generates.getName(), IntentNaming.customActionLabel(generates.getName(), generates.getLabel()));
            }
            if (generates.hasUndo() && generates.readsReport()) {
                labels.put(ReportItemsSupport.undoName(generates), ReportItemsSupport.undoLabel(generates));
            }
        }
        for (CaptureIntent capture : model.getCaptures()) {
            // A capture contributes two buttons: the upload on the list and the review on a record.
            if (capture.getName() != null && !capture.getName()
                                                     .isBlank()) {
                labels.put(capture.getName(), CaptureSupport.label(capture));
                labels.put(capture.getName() + CaptureIntentGenerator.REVIEW_SUFFIX, CaptureSupport.reviewLabel(capture));
            }
        }
        return labels;
    }

    /**
     * The texts of the create-froms' dialogs (#9197), by action name: {@code description},
     * {@code submit} and, per prompted property (PascalCase, as the descriptor names the input), its
     * {@code help} line - the paths the descriptor's {@code texts} key is read with. Only what is
     * declared, and only for a create-from that has a button.
     */
    private static Map<String, Object> buildCustomActionTexts(IntentModel model) {
        Map<String, Object> texts = new LinkedHashMap<>();
        for (GeneratesIntent generates : model.getGenerates()) {
            if (generates.getName() == null || generates.getName()
                                                        .isBlank()
                    || !generates.hasButton() || !generates.hasDialogTexts()) {
                continue;
            }
            Map<String, Object> own = new LinkedHashMap<>();
            if (generates.hasDescription()) {
                own.put("description", generates.getDescription());
            }
            if (generates.hasSubmit()) {
                own.put("submit", generates.getSubmit());
            }
            Map<String, Object> help = new LinkedHashMap<>();
            if (generates.hasPrompt()) {
                for (PromptFieldIntent input : generates.getPrompt()) {
                    if (input.hasHelp() && input.getField() != null) {
                        help.put(IntentNaming.pascalCase(input.getField()), input.getHelp());
                    }
                }
            }
            if (!help.isEmpty()) {
                own.put("help", help);
            }
            texts.put(generates.getName(), own);
        }
        // A call action's dialog texts (#9495), under its own name beside the create-froms'.
        for (ActionIntent action : model.getActions()) {
            Map<String, Object> own = ActionIntentGenerator.dialogTexts(action);
            if (action.getName() != null && !action.getName()
                                                   .isBlank()
                    && !own.isEmpty()) {
                texts.put(action.getName(), own);
            }
        }
        return texts;
    }

    /**
     * The authored {@code items: refuse:} sentences of the create-froms, by the key the generated run
     * resolves them under ({@link IntentNaming#generateItemsRefusedKey}) - only for a rule that
     * refuses, the same condition {@code GlueIntentGenerator} emits the sentence on - and the authored
     * {@code refuse:} sentences of the reversals, under
     * {@link IntentNaming#generateReversalRefusedKey}, and the authored {@code whenMessage:} of a
     * source guard, under {@link IntentNaming#generateWhenRefusedKey} (#8775).
     */
    private static Map<String, String> buildGenerateRefusals(IntentModel model) {
        Map<String, String> refusals = new LinkedHashMap<>();
        for (GeneratesIntent generates : model.getGenerates()) {
            GeneratesItemsIntent items = generates.getItems();
            if (generates.getName() != null && !generates.getName()
                                                         .isBlank()
                    && items != null && items.hasWhere() && items.hasRefuse()) {
                refusals.put(IntentNaming.generateItemsRefusedKey(generates.getName()), items.getRefuse());
            }
            // The authored refusal of the guard on the source's own values (#8775, the when: of #7992).
            if (generates.getName() != null && !generates.getName()
                                                         .isBlank()
                    && generates.hasWhen() && generates.hasButton()) {
                refusals.put(IntentNaming.generateWhenRefusedKey(generates.getName()), generates.getWhenMessage());
            }
            // A reversal's authored refusals (#8775), each under its position in the refuse: list.
            if (generates.getName() != null && !generates.getName()
                                                         .isBlank()
                    && generates.getReversal() != null) {
                List<ReversalRefusalIntent> refuse = generates.getReversal()
                                                              .getRefuse();
                for (int index = 0; index < refuse.size(); index++) {
                    refusals.put(IntentNaming.generateReversalRefusedKey(generates.getName(), index), refuse.get(index)
                                                                                                            .getMessage());
                }
            }
        }
        return refusals;
    }

    /**
     * The authored texts of every notify block, nested as the catalog's {@code mail} section holds them
     * ({@link NotifySupport#MAIL_CATALOG}): {@code notifications} / {@code transitions} /
     * {@code schedules} by the block's name, {@code steps} by process and step - each with its
     * {@code subject}, {@code body} and {@code html} where authored.
     */
    private static Map<String, Object> buildMailTexts(IntentModel model) {
        Map<String, Object> mail = new LinkedHashMap<>();
        for (NotificationIntent notification : model.getNotifications()) {
            putMailTexts(mail, notification, NotifySupport.MAIL_NOTIFICATIONS, notification.getName());
        }
        for (TransitionIntent transition : model.getTransitions()) {
            putMailTexts(mail, transition.getNotify(), NotifySupport.MAIL_TRANSITIONS, transition.getName());
        }
        for (ScheduleIntent schedule : model.getSchedules()) {
            putMailTexts(mail, schedule.getNotify(), NotifySupport.MAIL_SCHEDULES, schedule.getName());
        }
        for (NotifySupport.Sender sender : NotifySupport.senders(model)) {
            putMailTexts(mail, sender.block(), NotifySupport.MAIL_STEPS, sender.process(), sender.step());
        }
        return mail;
    }

    /** One block's authored texts under {@code <site>.<names>} of the mail section. */
    @SuppressWarnings("unchecked")
    private static void putMailTexts(Map<String, Object> mail, NotificationIntent notify, String site, String... names) {
        if (notify == null || Arrays.stream(names)
                                    .anyMatch(name -> name == null || name.isBlank())) {
            return;
        }
        Map<String, Object> texts = new LinkedHashMap<>();
        putText(texts, "subject", notify.getSubject());
        putText(texts, "body", notify.getBody());
        putText(texts, "html", notify.getHtml());
        if (texts.isEmpty()) {
            return;
        }
        Map<String, Object> node = (Map<String, Object>) mail.computeIfAbsent(site, key -> new LinkedHashMap<String, Object>());
        for (int i = 0; i < names.length - 1; i++) {
            node = (Map<String, Object>) node.computeIfAbsent(names[i], key -> new LinkedHashMap<String, Object>());
        }
        node.put(names[names.length - 1], texts);
    }

    private static void putText(Map<String, Object> texts, String part, String text) {
        if (text != null && !text.isEmpty()) {
            texts.put(part, text);
        }
    }

    /**
     * The display labels of the processes' BPM user tasks, keyed by the authored step name (the
     * {@code customActionLabels} convention), which is the task's BPMN id. The value is the humanized
     * task name, the English the catalog falls back to. A generated process declares its module's
     * catalog ({@code <project>:<model>-model.processes}), so the platform hands every task its key -
     * the catalog plus the task's id ({@code ProcessLabelKeys}) - and the Inbox, the bell and the
     * in-record buttons translate it by that key, whatever its runtime name.
     */
    private static Map<String, String> buildProcessTaskLabels(IntentModel model) {
        Map<String, String> labels = new LinkedHashMap<>();
        for (ProcessIntent process : model.getProcesses()) {
            // The process' own name too: the Inbox names a task "<process> - <task>", so translating
            // only the task half would leave every row half-English. Keyed by the process name, which
            // is its BPMN id - the same by-id convention the steps below use.
            if (process.getName() != null && !process.getName()
                                                     .isBlank()) {
                labels.put(process.getName(), IntentNaming.humanize(process.getName()));
            }
            for (StepIntent step : process.getSteps()) {
                if ("userTask".equals(step.getKind()) && step.getName() != null && !step.getName()
                                                                                        .isBlank()) {
                    labels.put(step.getName(), IntentNaming.humanize(step.getName()));
                }
            }
        }
        return labels;
    }

    /** Names of entities declared as settings / nomenclature ({@code kind: setting}). */
    private static Set<String> settingEntities(List<EntityIntent> entities) {
        return IntentEntities.settingEntities(entities);
    }

    /**
     * The perspective an entity (or relation target) lives under: the global {@code Settings}
     * perspective for a setting entity, otherwise its composition-resolved perspective.
     */
    /**
     * Build the capacity-guard metadata per child entity from the model's roll-ups. A guard applies to
     * a child of a capacity-bearing sum roll-up (one carrying {@code capacity} + {@code of}); it
     * rejects a create/update that would push the parent's balance below zero. Keyed by child entity
     * name; the DAO template ({@code #rollupGuardCheck}) reads {@code rollupGuards} off the entity.
     *
     * <p>
     * A child may carry SEVERAL guards. The case the feature exists for is a junction entity whose BOTH
     * parents are capacities - an allocation that may exceed neither the invoice's payable nor the
     * payment's amount - so every capacity-bearing roll-up naming the entity contributes a guard and
     * the value is a list. Capping it at one silently generated the roll-up while dropping its declared
     * guard, leaving the model reading as guarded and the runtime unguarded (#7448).
     *
     * <p>
     * Every sum roll-up onto a LOCAL parent also stamps a fit guard ({@code fitField}, no capacity):
     * the asynchronous recompute writes the sum into the parent's column, and a sum the column cannot
     * hold killed that handler for good while every child write answered 200 (#8096). The child's
     * repository re-sums synchronously and asks the parent's {@code requireFits} before it stores
     * anything. A foreign parent's column is bounded by its owner's repository, so it gets none.
     */
    private static Map<String, List<Map<String, Object>>> buildRollupGuards(IntentGenerationContext context, IntentModel model,
            Map<String, EntityIntent> byName, Map<String, String> compositionParents, Map<String, UsesIntent> usesByAlias) {
        Map<String, List<Map<String, Object>>> guards = new LinkedHashMap<>();
        for (RollupIntent rollup : model.getRollups()) {
            // A cross-model child cannot carry a guard - the rows are written by the owner's repository,
            // not by anything this model generates - and must not be confused with a local entity of the
            // same name.
            if (rollup.isCrossModelChild()) {
                continue;
            }
            if (!"sum".equals(rollup.getOp()) || rollup.getOf() == null || rollup.getOf()
                                                                                 .isBlank()) {
                continue;
            }
            boolean withCapacity = notBlank(rollup.getCapacity());
            EntityIntent child = byName.get(rollup.getEntity());
            RelationIntent via = child == null ? null : toOneRelationByName(child, rollup.getVia());
            if (via == null || (!withCapacity && notBlank(via.getModel()))) {
                continue;
            }
            // A cross-model PARENT carries the guard just the same (#7410): the check is a READ of the
            // parent's capacity plus a re-sum of THIS model's own child rows, and it is emitted into the
            // child's repository, which this model generates. Only the parent's coordinates come from
            // the owner's .model - and the guard addresses it by its fully-qualified generated type, so
            // no import of this DAO can collide with it.
            String parentEntity;
            String parentPerspective;
            String parentGenFolder = "";
            String capacityType;
            if (notBlank(via.getModel())) {
                UsesIntent uses = usesByAlias.get(via.getModel());
                if (uses == null) {
                    continue; // the parser already reported the undeclared alias
                }
                CrossModelSupport.TargetInfo target = CrossModelSupport.resolve(context, uses, via.getTo());
                if (target.resolved() && target.propertyNames() != null && !target.propertyNames()
                                                                                  .contains(
                                                                                          IntentNaming.pascalCase(rollup.getCapacity()))) {
                    continue; // the glue generator reports the missing capacity column and drops the roll-up
                }
                parentEntity = via.getTo();
                parentPerspective = target.perspectiveName();
                parentGenFolder = via.getModel();
                capacityType = withCapacity && target.propertyTypes() != null ? IntentEntities.integralJavaClass(target.propertyTypes()
                                                                                                                       .get(IntentNaming.pascalCase(
                                                                                                                               rollup.getCapacity())))
                        : "";
            } else {
                EntityIntent parent = byName.get(via.getTo());
                if (parent == null) {
                    continue;
                }
                parentEntity = parent.getName();
                parentPerspective = IntentEntities.resolvePerspective(parent.getName(), compositionParents, model);
                capacityType = withCapacity ? integralFieldClass(parent, rollup.getCapacity()) : "";
            }
            // Integral columns are converted to the BigDecimal the guards compute in (#7944); the keys are
            // put only for one, so a decimal roll-up's guard renders exactly as before.
            String ofType = integralFieldClass(child, rollup.getOf());
            List<Map<String, Object>> forChild = guards.computeIfAbsent(rollup.getEntity(), ignored -> new ArrayList<>());
            List<Map<String, Object>> filter = ScheduleSupport.conditions(rollup.getWhere());
            if (parentGenFolder.isEmpty()) {
                Map<String, Object> fit = new LinkedHashMap<>();
                fit.put("parentEntity", parentEntity);
                fit.put("parentPerspective", parentPerspective);
                fit.put("parentGenFolder", "");
                fit.put("fkProperty", IntentNaming.pascalCase(rollup.getVia()));
                fit.put("fitField", IntentNaming.pascalCase(rollup.getField()));
                fit.put("ofField", IntentNaming.pascalCase(rollup.getOf()));
                putIfPresent(fit, "ofFieldType", ofType);
                fit.put("childIdField", "Id");
                if (!filter.isEmpty()) {
                    fit.put("filter", filter);
                }
                if (!forChild.contains(fit)) {
                    forChild.add(fit);
                }
            }
            // enforce: false (#7904) measures the sum against the capacity and never refuses: the fit
            // guard above bounds the column, but no capacity guard is emitted.
            if (!withCapacity || !rollup.isEnforced()) {
                continue;
            }
            Map<String, Object> guard = new LinkedHashMap<>();
            guard.put("parentEntity", parentEntity);
            guard.put("parentPerspective", parentPerspective);
            // Empty for a local parent - the DAO then imports it from this project's own gen folder, so
            // a local guard renders exactly as before.
            guard.put("parentGenFolder", parentGenFolder);
            guard.put("fkProperty", IntentNaming.pascalCase(rollup.getVia()));
            guard.put("capacityField", IntentNaming.pascalCase(rollup.getCapacity()));
            guard.put("ofField", IntentNaming.pascalCase(rollup.getOf()));
            putIfPresent(guard, "ofFieldType", ofType);
            putIfPresent(guard, "capacityFieldType", capacityType);
            guard.put("childIdField", "Id");
            // WHICH rows count (#7542). The very clauses the asynchronous recompute queries by, so the
            // stored balance and the enforced ceiling are one authored definition - the guard re-sums
            // synchronously from the child's own store, and a row the filter excludes must be excluded
            // from that sum too, or the two disagree by exactly the rows the author retired.
            if (!filter.isEmpty()) {
                guard.put("filter", filter);
            }
            // WHEN the check runs. Without a gate it runs on every write of the child, which is right
            // for a row carrying its own typed amount and useless for one whose amount is a DOCUMENT
            // TOTAL - that is recomputed from the lines after the header is written, so the guard would
            // only ever see the 0 the header was created with.
            RelationIntent guardStatus = notBlank(rollup.getGuardAt()) ? entityStatusRelation(child) : null;
            if (guardStatus != null) {
                guard.put("guardStatusProperty", IntentNaming.pascalCase(guardStatus.getName()));
                guard.put("guardStatusValue", rollup.getGuardAt()
                                                    .trim());
            }
            if (notBlank(rollup.getMessage())) {
                guard.put("message", rollup.getMessage());
            }
            // Two roll-ups may name the same relation and capacity column (a sum and a count of the same
            // allocation, say). The guard they describe is one and the same check, so it is emitted once -
            // twice would refuse nothing extra and only duplicate the parent's import.
            if (!forChild.contains(guard)) {
                forChild.add(guard);
            }
        }
        return guards;
    }

    private static String perspectiveFor(String entityName, Map<String, String> compositionParents, Set<String> settingEntities) {
        return IntentEntities.resolvePerspective(entityName, compositionParents, settingEntities);
    }

    private static Map<String, EntityIntent> indexEntities(List<EntityIntent> entities) {
        Map<String, EntityIntent> index = new HashMap<>();
        for (EntityIntent entity : entities) {
            if (entity.getName() != null) {
                index.put(entity.getName(), entity);
            }
        }
        return index;
    }

    /**
     * Document masters: each entity that is the composition parent of a line-items child (explicit
     * {@code function: DocumentItem}, the legacy {@code *Item} naming, or the sole child of a
     * {@code function: Document} master) maps to that child. Such a master renders with the document
     * (header-items) layout instead of master-detail. The rule itself lives in
     * {@link IntentEntities#documentMasters}: the glue generator has to know which header columns the
     * generated repository resums, and it must answer that through the SAME rule this layout - and so
     * the DAO's {@code documentMaster} - is emitted by (dirigible #7234).
     */
    private static Map<String, String> documentMasters(List<EntityIntent> entities, Map<String, String> compositionParents) {
        return IntentEntities.documentMasters(entities, compositionParents);
    }

    /**
     * Map each entity to its composition parent: the target of its first {@code composition: true}
     * {@code manyToOne} / {@code oneToOne} relation. Entities present as keys are DEPENDENT; their
     * perspective is the parent's, resolved transitively by
     * {@code IntentEntities.compositionPerspective}.
     */
    private static Map<String, String> computeCompositionParents(List<EntityIntent> entities) {
        Map<String, String> parents = new LinkedHashMap<>();
        for (EntityIntent entity : entities) {
            if (entity.getName() == null) {
                continue;
            }
            for (RelationIntent relation : entity.getRelations()) {
                boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
                if (toOne && relation.isComposition() && relation.getTo() != null) {
                    parents.put(entity.getName(), relation.getTo());
                    break;
                }
            }
        }
        return parents;
    }


    private static final String UNICONS_BASE = "/services/web/resources/unicons/";

    /**
     * Resolve an intent icon name to a unicons SVG URL (for the AngularJS perspective); blank →
     * default.
     */
    private static String iconUrl(String icon) {
        if (icon == null || icon.isBlank()) {
            return DEFAULT_ICON;
        }
        String n = icon.trim();
        return (n.startsWith("/") || n.startsWith("http")) ? n : UNICONS_BASE + n + ".svg";
    }

    /** The raw icon name (a Lucide icon name for the Harmonia sidebar); blank → a neutral default. */
    private static String iconName(String icon) {
        return (icon == null || icon.isBlank()) ? "list" : icon.trim();
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    /**
     * Whether a document's line-items child asks for the calendar items pane - it declares
     * {@code view: calendar} (or {@code range} / {@code function: Calendar}). The parser guarantees
     * such a child also names its {@code calendar.start} date field.
     */
    private static boolean isCalendarItemsChild(EntityIntent itemsChild) {
        return itemsChild != null && itemsChild.isCalendar();
    }

    /**
     * The custom dashboard widgets for the {@code .model} root: name, kind ({@code kpi} default /
     * {@code page}), the developer's same-origin URL, presentation defaults, and a {@code tId} that
     * lands in the model's translation catalog. Unnamed/duplicate widgets are skipped with a warning
     * (the parser already reports them as validation issues).
     */
    private static List<Map<String, Object>> buildCustomWidgets(IntentModel model) {
        List<Map<String, Object>> widgets = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (CustomWidgetIntent widget : model.getWidgets()) {
            if (widget.getName() == null || widget.getName()
                                                  .isBlank()
                    || !seen.add(widget.getName())) {
                LOGGER.warn("Skipping unnamed or duplicate custom widget in intent [{}]", LoggedValue.of(model.getName()));
                continue;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", widget.getName());
            entry.put("kind", notBlank(widget.getKind()) ? widget.getKind()
                                                                 .trim()
                    : "kpi");
            entry.put("url", widget.getUrl());
            entry.put("label", notBlank(widget.getLabel()) ? widget.getLabel() : IntentNaming.humanize(widget.getName()));
            entry.put("tId", "widget" + widget.getName()
                                              .replace(" ", "")
                                              .replace("_", "")
                                              .replace(".", "")
                                              .replace(":", ""));
            entry.put("icon", notBlank(widget.getIcon()) ? widget.getIcon() : "gauge");
            DashboardPlacement.put(entry, widget.getOrder(), widget.getSize(), widget.getSection());
            if (notBlank(widget.getDescription())) {
                entry.put("description", widget.getDescription());
            }
            widgets.add(entry);
        }
        return widgets;
    }

    private static Map<String, Object> perspectiveEntry(String name, int order, String icon) {
        Map<String, Object> perspective = new LinkedHashMap<>();
        perspective.put("name", name);
        perspective.put("label", name);
        perspective.put("icon", icon);
        perspective.put("order", Integer.toString(order));
        return perspective;
    }

    /**
     * The entity's default {@code .edm} attributes, including its read / write GATES.
     *
     * <p>
     * The gates are the authored ones whenever a {@code permissions[].can:} token names this entity -
     * or, for a composition child, names the master it is managed under - so the role the author
     * declared is the role the generated controller checks. Both halves then come from the tokens and
     * the convention roles are neither emitted nor declared ({@code generateDefaultRoles=false}): a
     * covered entity that no grant may WRITE keeps a write gate no declared role satisfies, which is
     * what an allow-list of read-only grants says. An entity no token names keeps the convention
     * behaviour unchanged, and one only {@code additive: true} entries name keeps its convention roles
     * as the gate's first roles, still declared, with the added roles after them (issue #8852).
     *
     * @param name the entity's declared name
     * @param description the entity description
     * @param icon the entity icon
     * @param dependent whether the entity is a composition child
     * @param setting whether the entity lives under the shared Settings perspective
     * @param perspective the perspective the entity is managed under
     * @param tablePrefix the physical table prefix
     * @param order the perspective order
     * @param projectName the project name (the convention roles' prefix)
     * @param rolePerspective the composition-root name the convention roles key on
     * @param gates the authored read / write role sets
     * @return the entity's attribute map
     */
    private static Map<String, Object> entityDefaults(String name, String description, String icon, boolean dependent, boolean setting,
            String perspective, String tablePrefix, int order, String projectName, String rolePerspective, PermissionSupport.Gates gates) {
        String dataName = tablePrefix + "_" + IntentNaming.upperSnake(name);
        Map<String, Object> entity = new LinkedHashMap<>();
        entity.put("name", name);
        entity.put("dataName", dataName);
        entity.put("dataCount", "SELECT COUNT(*) AS COUNT FROM \"${tablePrefix}" + dataName + "\"");
        entity.put("dataQuery", "");
        entity.put("type", setting ? "SETTING" : (dependent ? "DEPENDENT" : "PRIMARY"));
        entity.put("title", name);
        entity.put("caption", "Manage entity " + name);
        entity.put("description", description != null && !description.isBlank() ? description : "Manage entity " + name);
        entity.put("tooltip", name);
        entity.put("icon", iconUrl(icon));
        // Raw icon name for the Harmonia sidebar (Lucide). Defaults to "list" when unset.
        entity.put("iconName", iconName(icon));
        entity.put("menuKey", name.toLowerCase(Locale.ROOT));
        // Navigation label: humanized + pluralized so the menu reads naturally
        // (SalesInvoice -> "Sales Invoices", Book -> "Books").
        entity.put("menuLabel", IntentNaming.pluralize(IntentNaming.humanize(name)));
        // Singular humanized label for in-page UI text (titles, "New X", "Delete X", "X #id").
        entity.put("entityLabel", IntentNaming.humanize(name));
        entity.put("menuIndex", "100");
        entity.put("layoutType", dependent ? "MANAGE_DETAILS" : "MANAGE_MASTER");
        entity.put("perspectiveName", perspective);
        entity.put("perspectiveLabel", perspective);
        entity.put("perspectiveHeader", "");
        entity.put("perspectiveIcon", iconUrl(icon));
        entity.put("perspectiveOrder", Integer.toString(order));
        entity.put("perspectiveNavId", "");
        entity.put("perspectiveRole", "");
        entity.put("generateReport", "false");
        // A composition child is managed under its master, so it is gated by the master's grants when
        // it carries none of its own - otherwise granting write on a document would not extend to its
        // line items and the generated app would refuse the very edits the grant describes.
        // An entity only `additive: true` entries name is not covered: its convention roles stay the
        // gate's first roles and stay declared, the additive role joining them (#8852).
        String gateName = gates.covers(name) ? name : rolePerspective;
        entity.put("generateDefaultRoles", gates.covers(gateName) ? "false" : "true");
        // The deployment's extra roles (.settings access.extraRoles) are appended AFTER the gate's own
        // roles and never suppress them: a convention gate keeps its roles declared (the template layer
        // declares a gate's first role), so assignments made in the Security perspective keep working.
        // An `exclusive` grant takes none of them (#8112).
        entity.put("roleRead", gates.readGate(projectName, rolePerspective, name));
        entity.put("roleWrite", gates.writeGate(projectName, rolePerspective, name));
        return entity;
    }

    /**
     * Apply an entity's list-only column set (intent {@code list:}, issue #7614). Each named property
     * (matched case-insensitively against its model name) becomes a list column and every other one
     * stops being one, whatever its {@code major}; the resolved names, in the authored sequence, are
     * put on the entity as the comma-separated {@code listOrder} the list templates iterate by. The
     * property list itself keeps the control order, so the form and the detail rows are unaffected. A
     * collection path (issue #8295) has no property: its column's name takes its place in
     * {@code listOrder}, and {@link #buildCollectionColumns} emits the column itself. A blank/empty
     * list leaves everything as it was.
     *
     * @param entityMap the entity being emitted
     * @param properties the entity's properties, in control order
     * @param entity the authored entity, whose {@code list:} (may be empty) names the columns
     */
    private static void applyListColumns(Map<String, Object> entityMap, List<Map<String, Object>> properties, EntityIntent entity) {
        List<String> list = entity.getList();
        if (list == null || list.isEmpty()) {
            return;
        }
        List<String> listOrder = new ArrayList<>();
        Set<Map<String, Object>> listed = Collections.newSetFromMap(new IdentityHashMap<>());
        for (String wanted : list) {
            if (wanted == null) {
                continue;
            }
            boolean matched = false;
            for (Map<String, Object> property : properties) {
                if (!listed.contains(property) && wanted.trim()
                                                        .equalsIgnoreCase(String.valueOf(property.get("name")))) {
                    listed.add(property);
                    listOrder.add(String.valueOf(property.get("name")));
                    matched = true;
                    break;
                }
            }
            if (!matched && collectionOf(entity, wanted) != null) {
                listOrder.add(IntentNaming.collectionColumnName(wanted));
            }
        }
        for (Map<String, Object> property : properties) {
            property.put("widgetIsMajor", listed.contains(property) ? "true" : "false");
        }
        entityMap.put("listOrder", String.join(",", listOrder));
    }

    /**
     * Emit an entity's record-page subtitle (intent {@code subtitle:}, issue #8370) as the
     * comma-separated {@code subtitleOrder} - each authored name matched case-insensitively against the
     * model's property names, so a field and a to-one relation both resolve to the property the form
     * renders. A scalar, like {@code listOrder}, so it survives the {@code .edm} twin;
     * {@code ModelParameterProcessor} resolves it into the property maps the record page iterates. No
     * subtitle leaves no attribute.
     *
     * @param entityMap the entity being emitted
     * @param properties the entity's properties
     * @param entity the authored entity
     */
    private static void applySubtitle(Map<String, Object> entityMap, List<Map<String, Object>> properties, EntityIntent entity) {
        List<String> subtitle = entity.getSubtitle();
        if (subtitle == null || subtitle.isEmpty()) {
            return;
        }
        List<String> order = new ArrayList<>();
        for (String wanted : subtitle) {
            if (wanted == null) {
                continue;
            }
            for (Map<String, Object> property : properties) {
                if (wanted.trim()
                          .equalsIgnoreCase(String.valueOf(property.get("name")))) {
                    order.add(String.valueOf(property.get("name")));
                    break;
                }
            }
        }
        if (!order.isEmpty()) {
            entityMap.put("subtitleOrder", String.join(",", order));
        }
    }

    /**
     * Emit an entity's default row order (intent {@code orderBy:}, issue #7727) as the {@code orderBy}
     * attribute - {@code "<Property> asc,<Property> desc"} in the authored sequence, property names in
     * model (PascalCase) notation. A scalar, like {@code listOrder}, so it survives the {@code .edm}
     * twin; {@code ModelParameterProcessor} turns it into the ORDER BY the generated list endpoint
     * runs, which is what also orders a {@code hierarchy:} tree's siblings and every picker's options.
     *
     * @param entityMap the entity being emitted
     * @param orderBy the authored terms; empty leaves no attribute, so nothing orders
     */
    private static void applyOrderBy(Map<String, Object> entityMap, List<OrderByIntent> orderBy) {
        if (orderBy == null || orderBy.isEmpty()) {
            return;
        }
        List<String> terms = new ArrayList<>(orderBy.size());
        for (OrderByIntent term : orderBy) {
            terms.add(IntentNaming.pascalCase(term.getField()) + " " + term.direction());
        }
        entityMap.put("orderBy", String.join(",", terms));
    }

    /**
     * Whether a property is a column of the entity's list (#8374) - the rule {@link #applyListColumns}
     * and the {@code major} flag apply when the entity is emitted: with a {@code list:} the properties
     * it names, otherwise every field and relation not marked {@code major: false}. Read where another
     * generator needs the list's columns without building the {@code .model} (the report generator,
     * which the model build itself calls for its manifest).
     *
     * @param entity the authored entity
     * @param name the property's authored name
     * @return whether the list shows the property as a column
     */
    public static boolean isListColumn(EntityIntent entity, String name) {
        if (entity == null || name == null) {
            return false;
        }
        String property = IntentNaming.pascalCase(name.trim());
        List<String> list = entity.getList();
        if (list != null && !list.isEmpty()) {
            return list.stream()
                       .anyMatch(wanted -> wanted != null && wanted.trim()
                                                                   .equalsIgnoreCase(property));
        }
        for (FieldIntent field : entity.getFields()) {
            if (name.trim()
                    .equals(field.getName())) {
                return field.isMajor();
            }
        }
        for (RelationIntent relation : entity.getRelations()) {
            if (name.trim()
                    .equals(relation.getName())) {
                return relation.isMajor();
            }
        }
        return false;
    }

    /**
     * The app-shell route an entity's records are browsed on (#8374): {@code /<Entity>}, or
     * {@code /<Entity>/list} when a calendar or slots view takes over the landing route - the routes
     * the Harmonia shell registers. {@code null} for an entity with no browse route of its own: a
     * composition child (listed inside its master's panels) or an extension.
     *
     * @param model the model the entity belongs to
     * @param entity the authored entity
     * @return the browse route, or {@code null}
     */
    public static String browseRoute(IntentModel model, EntityIntent entity) {
        if (entity == null || entity.getName() == null || entity.getExtend() != null) {
            return null;
        }
        boolean setting = settingEntities(model.getEntities()).contains(entity.getName());
        if (!setting && computeCompositionParents(model.getEntities()).containsKey(entity.getName())) {
            return null;
        }
        return "/" + entity.getName() + (!setting && (entity.isCalendar() || entity.isSlots()) ? "/list" : "");
    }

    /**
     * An entity's properties in its list column order: the ones its {@code listOrder} names first, in
     * that sequence, then the rest in control order. Without a {@code listOrder} the list is returned
     * as it is. Used where another entity's list columns are reproduced (a related register).
     *
     * @param properties the entity's properties, in control order
     * @param listOrder the entity's comma-separated {@code listOrder}, or {@code null}
     * @return the properties in list order
     */
    static List<Map<String, Object>> listOrdered(List<Map<String, Object>> properties, Object listOrder) {
        if (listOrder == null || String.valueOf(listOrder)
                                       .isBlank()) {
            return properties;
        }
        return applyOrder(properties, List.of(String.valueOf(listOrder)
                                                    .split(",")));
    }

    /**
     * An entity's list columns, in list order: its properties and the collection columns its
     * {@code list:} names (issue #8295), each where the author wrote it. Used where another entity's
     * list columns are reproduced (a related register), so a collection column is one of them too.
     *
     * @param entity the built entity map - this model's, or one read from another model's
     *        {@code .model}
     * @return the properties and collection columns, in list order
     */
    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> listColumnsOf(Map<String, Object> entity) {
        List<Map<String, Object>> columns = new ArrayList<>();
        if (entity.get("properties") instanceof List<?> properties) {
            columns.addAll((List<Map<String, Object>>) properties);
        }
        if (entity.get("collectionColumns") instanceof List<?> collectionColumns) {
            columns.addAll((List<Map<String, Object>>) collectionColumns);
        }
        return listOrdered(columns, entity.get("listOrder"));
    }

    /**
     * The entity's {@code oneToMany} relation a {@code list:} entry is a collection path of (issue
     * #8295) - {@code <collection>.<property>}, or a bare {@code <collection>} - or {@code null} when
     * the entry names something else.
     */
    private static RelationIntent collectionOf(EntityIntent entity, String entry) {
        String collection = entry.trim()
                                 .split("\\.", -1)[0].trim();
        for (RelationIntent relation : entity.getRelations()) {
            if ("oneToMany".equals(relation.getKind()) && collection.equalsIgnoreCase(relation.getName())) {
                return relation;
            }
        }
        return null;
    }

    /**
     * Emits the collection columns each entity's {@code list:} names (issue #8295) as the
     * {@code collectionColumns} model attribute - one entry per path, carrying FACTS the generation
     * pipeline turns into the controller's batched read and the list cells: the column's name, header
     * and catalog key, the child entity and its perspective, the child's foreign key back to this
     * entity, the child property shown, and - when that property is a to-one - its target's display
     * property, the text its dropdown shows. A target of another model brings the roles that may read
     * it ({@code collectionTargetGate}, issue #9825), which this model does not hold. Each entry is
     * also shaped as a list column ({@code widgetIsMajor}, {@code collectionColumn}), so wherever the
     * list columns are reproduced it takes the place {@code listOrder} gives it.
     *
     * <p>
     * A sweep after every entity is built: the child may be declared after its parent.
     *
     * @param entities the authored entities
     * @param builtByName every built entity map, by name
     * @param byName every authored entity, by name
     * @param compositionParents the composition parent of each child entity
     * @param settingEntities the entities rendered under the settings perspective
     * @param otherModels who may read a relation's target of another model, or {@code null} unknown
     */
    private static void buildCollectionColumns(List<EntityIntent> entities, Map<String, Map<String, Object>> builtByName,
            Map<String, EntityIntent> byName, Map<String, String> compositionParents, Set<String> settingEntities,
            Function<RelationIntent, ToolSupport.ReadRules> otherModels) {
        for (EntityIntent entity : entities) {
            Map<String, Object> entityMap = builtByName.get(entity.getName());
            if (entityMap == null || entity.getList() == null) {
                continue;
            }
            List<Map<String, Object>> columns = new ArrayList<>();
            for (String entry : entity.getList()) {
                Map<String, Object> column = entry == null || propertyNamed(propertiesOf(entityMap), entry.trim()) != null ? null
                        : collectionColumn(entity, entry.trim(), builtByName, byName, compositionParents, settingEntities, otherModels);
                if (column != null) {
                    columns.add(column);
                }
            }
            if (!columns.isEmpty()) {
                entityMap.put("collectionColumns", columns);
            }
        }
    }

    /** One collection column, or {@code null} when the entry is not one (the parser reported why). */
    private static Map<String, Object> collectionColumn(EntityIntent entity, String entry, Map<String, Map<String, Object>> builtByName,
            Map<String, EntityIntent> byName, Map<String, String> compositionParents, Set<String> settingEntities,
            Function<RelationIntent, ToolSupport.ReadRules> otherModels) {
        RelationIntent collection = collectionOf(entity, entry);
        Map<String, Object> child = collection == null ? null : builtByName.get(collection.getTo());
        if (child == null) {
            return null;
        }
        String[] path = entry.split("\\.", -1);
        Map<String, Object> shown = propertyNamed(propertiesOf(child), path.length > 1 ? path[1].trim() : "Name");
        Map<String, Object> foreignKey = null;
        for (Map<String, Object> property : propertiesOf(child)) {
            if (entity.getName()
                      .equals(property.get("relationshipEntityName"))) {
                foreignKey = property;
                break;
            }
        }
        if (shown == null || foreignKey == null) {
            return null;
        }
        String name = IntentNaming.collectionColumnName(entry);
        Map<String, Object> column = new LinkedHashMap<>();
        column.put("name", name);
        column.put("widgetLabel", notBlank(collection.getLabel()) ? collection.getLabel()
                                                                              .trim()
                : IntentNaming.humanize(collection.getName()));
        column.put("dataName", IntentNaming.upperSnake(entity.getName()) + "_" + IntentNaming.upperSnake(name));
        column.put("widgetIsMajor", "true");
        column.put("collectionColumn", "true");
        column.put("collectionEntity", collection.getTo());
        column.put("collectionEntityPerspectiveName", perspectiveFor(collection.getTo(), compositionParents, settingEntities));
        column.put("collectionForeignKey", foreignKey.get("name"));
        column.put("collectionProperty", shown.get("name"));
        if (shown.get("relationshipEntityName") != null) {
            column.put("collectionToOne", "true");
            column.put("collectionDisplayProperty", shown.get("widgetDropDownValue"));
            ToolSupport.ReadRules rules = byName.get(collection.getTo())
                                                .getRelations()
                                                .stream()
                                                .filter(relation -> relation.isCrossModel() && relation.getName() != null
                                                        && IntentNaming.pascalCase(relation.getName())
                                                                       .equals(shown.get("name")))
                                                .findFirst()
                                                .map(otherModels)
                                                .orElse(null);
            if (rules != null) {
                Map<String, Object> gate = new LinkedHashMap<>();
                gate.put("roleRead", rules.roleRead());
                gate.put("roleWrite", rules.roleWrite());
                gate.put("perspectiveRole", rules.perspectiveRole());
                column.put("collectionTargetGate", gate);
            }
        }
        return column;
    }

    /** The property of that name, matched case-insensitively, or {@code null}. */
    private static Map<String, Object> propertyNamed(List<Map<String, Object>> properties, String name) {
        for (Map<String, Object> property : properties) {
            if (name.equalsIgnoreCase(String.valueOf(property.get("name")))) {
                return property;
            }
        }
        return null;
    }

    /**
     * Reorder an entity's generated properties by the intent's explicit {@code order} (a list of
     * property names, matched case-insensitively against each property's model name). Listed properties
     * come first in the given order; every property not named keeps its relative order and is appended
     * after. A blank/empty order returns the list unchanged. A name that matches no property is skipped
     * (the parser already validates order names, so this only guards system properties like audit
     * columns that the author never lists).
     *
     * @param properties the properties in their default order (fields, then to-one relations)
     * @param order the authored property-name sequence (may be empty)
     * @return a new list in the requested order, or {@code properties} when no order is given
     */
    private static List<Map<String, Object>> applyOrder(List<Map<String, Object>> properties, List<String> order) {
        if (order == null || order.isEmpty()) {
            return properties;
        }
        List<Map<String, Object>> ordered = new ArrayList<>(properties.size());
        Set<Integer> placed = new HashSet<>();
        for (String wanted : order) {
            if (wanted == null) {
                continue;
            }
            String token = wanted.trim();
            for (int i = 0; i < properties.size(); i++) {
                if (placed.contains(i)) {
                    continue;
                }
                if (token.equalsIgnoreCase(String.valueOf(properties.get(i)
                                                                    .get("name")))) {
                    ordered.add(properties.get(i));
                    placed.add(i);
                    break;
                }
            }
        }
        for (int i = 0; i < properties.size(); i++) {
            if (!placed.contains(i)) {
                ordered.add(properties.get(i));
            }
        }
        return ordered;
    }

    /**
     * A field's country-scoped labels, canonicalized to upper-case ISO 3166-1 alpha-2 keys - the shape
     * the runtime compares the tenant's configured country against. The parser has already refused a
     * code that is not a country, so this only normalizes the case the author happened to write.
     *
     * @param field the authored field
     * @return the variants by country code, empty when none are declared
     */
    /**
     * The authored caption of the control a RELATION renders (#7650) - the picker, its list column and
     * its details row - plus its country variants, written exactly as a field's are (#6424) so every
     * generated surface and the en-US catalog read one attribute whatever the property came from.
     * Absent, the pipeline derives the humanized relation name as before.
     *
     * @param property the property map being built
     * @param relation the relation it was built from
     */
    private static void putRelationLabel(Map<String, Object> property, RelationIntent relation) {
        if (notBlank(relation.getLabel())) {
            property.put("widgetLabel", relation.getLabel()
                                                .trim());
        }
        Map<String, String> variants = countryLabels(relation.getCountryLabels());
        if (!variants.isEmpty()) {
            property.put("widgetCountryLabels", variants);
        }
    }

    private static Map<String, String> countryLabels(FieldIntent field) {
        return countryLabels(field.getCountryLabels());
    }

    /** The canonical country-variant map - keys upper-cased, blank variants dropped. */
    private static Map<String, String> countryLabels(Map<String, String> authored) {
        Map<String, String> canonical = new LinkedHashMap<>();
        for (Map.Entry<String, String> variant : (authored == null ? Map.<String, String>of() : authored).entrySet()) {
            if (variant.getKey() == null || !notBlank(variant.getValue())) {
                continue;
            }
            canonical.put(variant.getKey()
                                 .trim()
                                 .toUpperCase(java.util.Locale.ROOT),
                    variant.getValue()
                           .trim());
        }
        return canonical;
    }

    private static Map<String, Object> propertyMap(String entityName, FieldIntent field) {
        String column = IntentNaming.upperSnake(entityName) + "_" + IntentNaming.upperSnake(field.getName());
        String dataType = mapDataType(field.getType());
        Map<String, Object> p = new LinkedHashMap<>();
        // Property names are PascalCase (Dirigible convention); the physical column dataName
        // stays UPPER_SNAKE, derived from the authored field name above.
        p.put("name", IntentNaming.pascalCase(field.getName()));
        // The authored display label (#6424): the model's own widgetLabel, which every generated
        // surface renders and which seeds the property's en-US catalog entry - so an acronym or a unit
        // is expressed in the intent instead of hand-edited into a catalog the next Generate rewrites.
        // Absent, the pipeline derives the humanized field name exactly as before.
        if (notBlank(field.getLabel())) {
            p.put("widgetLabel", field.getLabel()
                                      .trim());
        }
        // The text an empty value reads as (#8605): a scalar, so it rides both the `.model` and the
        // `.edm` twin; emitted only when authored, so a model without it is byte-identical.
        if (notBlank(field.getEmptyText())) {
            p.put("widgetEmptyText", field.getEmptyText()
                                          .trim());
        }
        // Country-scoped label variants (#6424). A Map, so it lives only in the `.model` twin (the
        // scalar-only `.edm` XML skips it via the Iterable guard); the UI generation turns it into the
        // application's country overlay, which the shared i18n runtime prefers over the language
        // catalogs for the tenant's own country.
        Map<String, String> countryLabels = countryLabels(field);
        if (!countryLabels.isEmpty()) {
            p.put("widgetCountryLabels", countryLabels);
        }
        // A boolean's own words for its two values (#8564): two scalars, so they survive the `.edm`, and
        // seed the en-US catalog's <COLUMN>_TRUE / _FALSE beside the field's label. Absent, the value
        // reads as the shared Yes / No, as before.
        if (field.getLabels() != null) {
            p.put("widgetLabelTrue", field.getLabels()
                                          .get("true")
                                          .trim());
            p.put("widgetLabelFalse", field.getLabels()
                                           .get("false")
                                           .trim());
        }
        p.put("description", field.getDescription() == null ? "" : field.getDescription());
        p.put("tooltip", "");
        p.put("dataName", column);
        // The column this one was (#7635): the schema template carries it as the column's renamedFrom,
        // and the publish renames the live column in place, values included. Emitted only when
        // authored, so a model that does not rename anything generates byte-identically.
        if (notBlank(field.getRenamedFrom())) {
            p.put("dataRenamedFrom", IntentNaming.upperSnake(entityName) + "_" + IntentNaming.upperSnake(field.getRenamedFrom()
                                                                                                              .trim()));
        }
        p.put("dataType", dataType);
        p.put("dataNullable", field.isRequired() || field.isPrimaryKey() ? "false" : "true");
        // Read-only in generated forms (rendered in the read-only details block, not an editable input):
        // an author-marked field, a uuid (a system/business key, not user input), or a status stamp
        // (#7874), which the repository writes on the status move - the same flag is what drops it from
        // a REST create and keeps the stored value on a full update.
        if (field.isReadOnly() || "uuid".equalsIgnoreCase(field.getType()) || field.getStampOn() != null) {
            p.put("isReadOnlyProperty", "true");
        }
        // Set on create, fixed afterwards (#8363): the same two scalars as a fixed to-one relation
        // (#7903, putFixedRelation) - the controllers refuse a changed value with a 409 under
        // checks.<Entity>_fixed_<Field>, the forms render the input read-only on edit.
        if (field.isFixedAfterCreate()) {
            p.put("fixedAfterCreate", "true");
            p.put("fixedAfterCreateMessage",
                    "'" + IntentNaming.pascalCase(field.getName()) + "' cannot change once the " + entityName + " is created");
        }
        // Fixed while referenced (#8194): the same two-scalar shape - the controllers refuse a changed
        // value with a 409 under checks.<Entity>_fixedWhenReferenced_<Field> once another record
        // references the row.
        if (field.isFixedWhenReferenced()) {
            p.put("fixedWhenReferenced", "true");
            p.put("fixedWhenReferencedMessage",
                    "'" + IntentNaming.pascalCase(field.getName()) + "' cannot change while other records reference this " + entityName);
        }
        // A uuid field is platform-generated: the generated repository assigns a random UUID on create
        // when the value is empty (no hand-written calculatedActionOnCreate needed). The author can
        // still seed/import an explicit value - it is only filled when blank.
        if ("uuid".equalsIgnoreCase(field.getType())) {
            p.put("generatedUuid", "true");
        }
        // First-class document numbering (intent `number: {}`): the platform maintains a per-series
        // counter and stamps the formatted number. stampOn:create stamps the real number on insert
        // (the generated repository calls sdk.numbering.DocumentNumbers); stampOn:issue holds a UUID
        // placeholder on create (reusing the uuid auto-fill above) until the generated stamp step runs.
        if (field.getNumber() != null) {
            NumberIntent number = field.getNumber();
            p.put("numberSeries", number.getSeries() == null ? entityName : number.getSeries());
            // `per` names the to-ones whose values partition the series; the generated code reads those FK
            // properties off the entity, comma-joined in the order of `per:`, and - for a partition new to
            // the series - the columns where the numbers of that partition are already stored (#9322).
            // Empty = one sequence for the whole tenant.
            p.put("numberPer", number.getPer()
                                     .stream()
                                     .map(IntentNaming::pascalCase)
                                     .collect(Collectors.joining(",")));
            if (!number.getPer()
                       .isEmpty()) {
                p.put("numberPartitionColumns", number.getPer()
                                                      .stream()
                                                      .map(per -> IntentNaming.upperSnake(entityName) + "_" + IntentNaming.upperSnake(per))
                                                      .collect(Collectors.joining(",")));
            }
            p.put("isReadOnlyProperty", "true");
            // Only the marker a generated artefact READS is emitted: `generatedUuid` for the
            // placeholder path, `numberStampOnCreate` for the stamp-on-insert path. The documentary
            // `numberStampOn` twin that used to accompany them was read by no template and no
            // generation stage - exactly the unconsumed attribute the audit now reports (#6543).
            if ("issue".equalsIgnoreCase(number.getStampOn())) {
                p.put("generatedUuid", "true"); // UUID placeholder on create; stamped at the issue step
                // Distinguishes this placeholder from a plain `type: uuid` field, which shares the same
                // generatedUuid fill-when-blank mechanism but - unlike a numbering placeholder - may
                // legitimately be seeded/imported with an explicit value (dirigible #7548).
                p.put("numberStampOnIssue", "true");
            } else {
                p.put("numberStampOnCreate", "true"); // real number allocated + formatted on insert
            }
        }
        if (field.isSensitive()) {
            // Hidden from the personal (my) surface: absent from its pages and stripped from the
            // personal REST controller's responses. The power surface ignores this attribute.
            p.put("sensitiveProperty", "true");
        }
        if (!field.getVisibleTo()
                  .isEmpty()) {
            // Role-scoped field (intent `visibleTo:`), emitted as the model's own property-level read
            // and write roles - the pair the generated controllers already enforce, so a hand-modeled
            // .edm carrying them behaves identically. The list is comma-separated: the caller needs ANY
            // of the roles. Read and write get the SAME list on purpose - a caller who may not see the
            // value must not be able to set it either, and splitting them is a modeler-level refinement
            // the intent deliberately does not offer.
            String roles = String.join(",", field.getVisibleTo());
            p.put("roleRead", roles);
            p.put("roleWrite", roles);
        }
        if (field.getVisibleWhen() != null) {
            // Status-gated field (intent `visibleWhen:`, #7502): the condition the generated form and
            // document views fold into the field's x-show, read against the record they show. A scalar,
            // so it round-trips through the .edm like any other attribute.
            p.put("visibleWhen", visibleWhenCondition(field.getVisibleWhen()));
        }
        if (field.isPrimaryKey()) {
            p.put("dataPrimaryKey", "true");
        } else if (field.isRequired()) {
            // The generated REST controller's required-value validation keys on isRequiredProperty
            // (not dataNullable); set it so a required field is actually validated. PKs are excluded
            // (auto-generated).
            p.put("isRequiredProperty", "true");
        }
        // Auto-increment is a DB identity/sequence - valid only on integer columns (a VARCHAR/uuid
        // AUTO_INCREMENT is rejected by the database). The parser already enforces integer primary keys;
        // this keeps the generator correct on its own.
        if (field.isPrimaryKey() && field.isGenerated() && ("INTEGER".equals(dataType) || "BIGINT".equals(dataType))) {
            p.put("dataAutoIncrement", "true");
            // The floor of the generated keys (`generated: { from: N }`, #9275): the table's identity
            // starts there, and a seed import never moves it lower. A string, so it renders as written.
            if (field.getGeneratedFrom() != null) {
                p.put("dataIdentityStart", field.getGeneratedFrom()
                                                .toString());
            }
        }
        Integer length = fieldLength(field);
        if (length != null && length > 0) {
            p.put("dataLength", length.toString());
        }
        if ("DECIMAL".equals(dataType)) {
            p.put("dataPrecision", field.getPrecision() != null ? field.getPrecision()
                                                                       .toString()
                    : "16");
            p.put("dataScale", field.getScale() != null ? field.getScale()
                                                               .toString()
                    : "2");
        }
        // A partitioned document number (`number: { per: Company }`) is unique WITHIN its partition, by
        // contract - identical numbers across partitions are correct. A single-column UNIQUE on the number
        // would contradict that: the second company's first document renders the same string as the
        // first company's and dies on the index (#7015). So `unique: true` on such a field is folded into
        // the composite key over (partition, number) that buildUniqueConstraints synthesizes instead.
        if (field.isUnique() && !isPartitionedNumber(field)) {
            p.put("dataUnique", "true");
            // A case-insensitive key (#8095): the column's UNIQUE still refuses an exact repeat, and the
            // generated repository refuses a value another row holds in another letter case - the
            // schema has no way to index LOWER(column), and H2 none to build one.
            if (field.isUniqueIgnoringCase()) {
                p.put("dataUniqueIgnoreCase", "true");
            }
        }
        if (field.getDefaultValue() != null && !field.getDefaultValue()
                                                     .isBlank()) {
            p.put("dataDefaultValue", field.getDefaultValue());
        }
        // A calculated property is assigned by the generated repository on insert/update - either from
        // the authored expression (emitted verbatim into the chosen runtime) or, when an action class is
        // given, by a server-side call-out to that CalculatedField implementation (which the DAO template
        // gives precedence over the expression).
        if (field.isCalculated()) {
            p.put("isCalculatedProperty", "true");
            if (notBlank(field.getCalculatedOnCreate())) {
                p.put("calculatedPropertyExpressionCreate", field.getCalculatedOnCreate());
            }
            if (notBlank(field.getCalculatedOnUpdate())) {
                p.put("calculatedPropertyExpressionUpdate", field.getCalculatedOnUpdate());
            }
            if (notBlank(field.getCalculatedActionOnCreate())) {
                p.put("calculatedActionOnCreate", field.getCalculatedActionOnCreate());
            }
            if (notBlank(field.getCalculatedActionOnUpdate())) {
                p.put("calculatedActionOnUpdate", field.getCalculatedActionOnUpdate());
            }
        }
        // A key, not a label: kept out of the multilingual language table, so nothing overlays it on a
        // read and the value a match compares stays the authored one. Emitted only when authored, so a
        // model that does not use the marker generates byte-identically.
        if (!field.isTranslatable()) {
            p.put("translatable", "false");
        }
        // Render hint for the document (header-items) layout: show this property in the totals footer
        // under the items table rather than in the header form. Presentational only.
        if (field.isAggregate()) {
            p.put("aggregate", "true");
        }
        p.put("auditType", "NONE");
        // Document role: the number/title field renders in the document form's title, not as an input.
        p.put("widgetType", field.isDocumentTitle() ? "DOCUMENT_NUMBER" : widgetForField(field, dataType));
        p.put("widgetSize", field.getSize() == null ? ""
                : field.getSize()
                       .toString());
        p.put("widgetLength", length == null ? "20" : length.toString());
        // Whether the field is a column in the entity list table; `major: false` keeps it off the list
        // (still shown in forms + the details pane). Defaults to true when unset.
        p.put("widgetIsMajor", field.isMajor() ? "true" : "false");
        // Where the field sits on the record page (intent `placement:`, #8369). `main` takes a read-only
        // field out of the Details rail into the main column, shown as a value; `hidden` keeps it off
        // every generated page in the shape the generator gives its own bookkeeping columns - hidden,
        // read-only (so a REST create drops it and an update keeps the stored value) and no list column.
        // `details` is the default for a read-only field and emits nothing, and so does an absent key,
        // so a model without placement generates byte-identically.
        if (field.isPlacement("main")) {
            p.put("widgetPlacement", "MAIN");
        } else if (field.isPlacement("hidden")) {
            p.put("isHiddenProperty", "true");
            p.put("isReadOnlyProperty", "true");
            p.put("widgetIsMajor", "false");
        }
        if (notBlank(field.getPattern())) {
            // Input-format regex (#6336): the generated controller rejects a non-matching value and the
            // form input carries it as an HTML pattern. String fields only - see validatePattern.
            p.put("widgetPattern", field.getPattern());
            // What a value off it is refused with (#7749): a scalar, so it rides both the `.model` and the
            // `.edm` twin; emitted only when authored, so a model without it is byte-identical.
            if (notBlank(field.getPatternMessage())) {
                p.put("widgetPatternMessage", field.getPatternMessage()
                                                   .trim());
            }
        } else if ("email".equalsIgnoreCase(field.getFormat())) {
            // format: email (#6463) is a preset over the same attribute - so the server-side check and the
            // client-side feedback are the ones the pattern machinery already provides, not a second path.
            p.put("widgetPattern", EMAIL_PATTERN);
        } else if ("iban".equalsIgnoreCase(field.getFormat())) {
            // format: iban (#8302): the shape rides widgetPattern, so the form tells the user before
            // submitting; inputFormat makes the controllers check the ISO 7064 check digits as well,
            // which a regex cannot, and refuse with the IBAN sentence instead of one quoting the regex.
            p.put("widgetPattern", IBAN_PATTERN);
            p.put("inputFormat", "IBAN");
        } else if ("url".equalsIgnoreCase(field.getFormat())) {
            // format: url (#9249): the address shape rides the same pattern machinery, refused with a
            // sentence that says what is expected instead of one quoting the regex.
            p.put("widgetPattern", URL_PATTERN);
            p.put("widgetPatternMessage", URL_PATTERN_MESSAGE);
        }
        // Input normalization (#7726): applied by the generated repository and controllers before the
        // pattern and the checks, and by the form on blur. Scalars rather than the authored list,
        // so they survive the scalar-only .edm, and emitted only when authored, so a model that
        // normalizes nothing generates byte-identically.
        if (field.normalizeTrim()) {
            p.put("normalizeTrim", "true");
        }
        if (field.normalizeStrip() != null) {
            p.put("normalizeStrip", field.normalizeStrip());
        }
        if (field.normalizeCase() != null) {
            p.put("normalizeCase", field.normalizeCase());
        }
        if (field.normalizeEmptyToNull()) {
            p.put("normalizeEmptyToNull", "true");
        }
        if (field.normalizePhone() != null) {
            p.put("normalizePhone", field.normalizePhone());
        }
        return p;
    }

    /**
     * The {@code ProcessIds} bookkeeping property added next to {@code ProcessId}: which processes this
     * record has already started, and with which instance, as {@code Process=instanceId} pairs (see
     * {@code org.eclipse.dirigible.sdk.bpm.ProcessStamps}).
     *
     * <p>
     * {@code ProcessId} cannot answer that question. It holds ONE instance - the most recent, which is
     * what the UI correlates a record's tasks on - so reading it as "has this process run" makes every
     * process indistinguishable from every other, and a record stamped by an earlier flow silently
     * skipped its follow-up: exactly what an {@code onTransition} trigger composes ("on create
     * identify; when identified, run dunning"). A wait and an abort have the same need, for their own
     * instance rather than whichever process stamped last.
     *
     * <p>
     * Wider than {@code ProcessId} because it holds several of them, and system-managed the same way:
     * read-only, never a major widget, and excluded from the generated forms and lists.
     */
    private static Map<String, Object> processIdsProperty(String entityName) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("name", "ProcessIds");
        p.put("description", "Processes started for this record, as Process=instanceId pairs");
        p.put("tooltip", "");
        p.put("dataName", IntentNaming.upperSnake(entityName) + "_" + IntentNaming.upperSnake("ProcessIds"));
        p.put("dataType", "VARCHAR");
        p.put("dataNullable", "true");
        p.put("dataLength", "1000");
        p.put("auditType", "NONE");
        p.put("isReadOnlyProperty", "true");
        p.put("widgetType", "TEXTBOX");
        p.put("widgetSize", "");
        p.put("widgetLength", "1000");
        p.put("widgetIsMajor", "false");
        return p;
    }

    /**
     * The status properties of each LOCAL parent that a capacity roll-up drives ({@code status:} with
     * {@code capacity:}, {@code op: sum}), by parent entity name - the parents that need a
     * {@link #displacedStatusProperty(String, String) displaced-status column}. A cross-model parent is
     * refused a status by the parser; a cross-model CHILD names its local parent with {@code parent:}.
     * One column per status relation, however many roll-ups drive it.
     */
    private static Map<String, List<String>> displacedStatusProperties(IntentModel model, Map<String, EntityIntent> byName) {
        Map<String, List<String>> byParent = new LinkedHashMap<>();
        for (RollupIntent rollup : model.getRollups()) {
            if (!"sum".equals(rollup.getOp()) || !notBlank(rollup.getCapacity()) || !notBlank(rollup.getStatus())) {
                continue;
            }
            String parentName = localRollupParent(rollup, byName);
            if (parentName == null) {
                continue; // the parser already reported the bad reference
            }
            List<String> statuses = byParent.computeIfAbsent(parentName, ignored -> new ArrayList<>());
            String statusProperty = IntentNaming.pascalCase(rollup.getStatus());
            if (!statuses.contains(statusProperty)) {
                statuses.add(statusProperty);
            }
        }
        return byParent;
    }

    /**
     * The status properties of each LOCAL parent that a capacity roll-up keeps a status of - a
     * {@code statusKeeps} entry or a restricting lifecycle (#9896), by parent entity name: the parents
     * whose authored status moves the roll-up must hear about. One entry per status relation.
     */
    private static Map<String, List<String>> keptRollupStatusProperties(IntentModel model, Map<String, EntityIntent> byName) {
        Map<String, List<String>> byParent = new LinkedHashMap<>();
        for (RollupIntent rollup : model.getRollups()) {
            if (!"sum".equals(rollup.getOp()) || !notBlank(rollup.getCapacity()) || !notBlank(rollup.getStatus())) {
                continue;
            }
            String parentName = localRollupParent(rollup, byName);
            if (parentName == null || !RollupStatusSupport.keepsAStatus(byName.get(parentName), rollup,
                    RollupStatusSupport.othersStatuses(model, byName, rollup))) {
                continue;
            }
            List<String> statuses = byParent.computeIfAbsent(parentName, ignored -> new ArrayList<>());
            String statusProperty = IntentNaming.pascalCase(rollup.getStatus());
            if (!statuses.contains(statusProperty)) {
                statuses.add(statusProperty);
            }
        }
        return byParent;
    }

    /**
     * The status properties of each LOCAL parent that two or more status roll-ups move (#9978), by
     * parent entity name: a roll-up handing such a status back can leave a status the other roll-up was
     * kept from, so the parent announces the roll-ups' own derived moves of it too. One entry per
     * status relation.
     */
    private static Map<String, List<String>> sharedRollupStatusProperties(IntentModel model, Map<String, EntityIntent> byName) {
        Map<String, List<String>> byParent = new LinkedHashMap<>();
        for (RollupIntent rollup : model.getRollups()) {
            if (RollupStatusSupport.othersStatuses(model, byName, rollup)
                                   .isEmpty()) {
                continue;
            }
            String parentName = RollupStatusSupport.statusParent(rollup, byName);
            List<String> statuses = byParent.computeIfAbsent(parentName, ignored -> new ArrayList<>());
            String statusProperty = IntentNaming.pascalCase(rollup.getStatus());
            if (!statuses.contains(statusProperty)) {
                statuses.add(statusProperty);
            }
        }
        return byParent;
    }

    /**
     * The fields of each LOCAL parent that a roll-up writes, by parent entity name (#8442): its
     * {@code field:} (every op) and, for a capacity sum, its {@code balance:} - the columns the roll-up
     * handler's {@code updateDerived} maintains. They are derived, so they are read-only whether or not
     * the author declared {@code readOnly: true}; a cross-model parent's fields belong to the model
     * that owns it.
     */
    private static Map<String, Set<String>> rollupTargetProperties(IntentModel model, Map<String, EntityIntent> byName) {
        Map<String, Set<String>> byParent = new LinkedHashMap<>();
        for (RollupIntent rollup : model.getRollups()) {
            String parentName = localRollupParent(rollup, byName);
            if (parentName == null) {
                continue; // a cross-model parent, or a bad reference the parser already reported
            }
            Set<String> targets = byParent.computeIfAbsent(parentName, ignored -> new LinkedHashSet<>());
            if (notBlank(rollup.getField())) {
                targets.add(IntentNaming.pascalCase(rollup.getField()));
            }
            if ("sum".equals(rollup.getOp()) && notBlank(rollup.getCapacity()) && notBlank(rollup.getBalance())) {
                targets.add(IntentNaming.pascalCase(rollup.getBalance()));
            }
        }
        return byParent;
    }

    /**
     * The back-references the generated handlers find their own rows by, per LOCAL target entity (by
     * entity name, then relation name in PascalCase): a posting's {@code backReference} (the post it
     * rewrites while DRAFT) and a {@code posts:} rule's {@code idempotentBy} (the rows that make it
     * skip). Each is the system's to write (#7825): a user who could set one on a hand-written row
     * would hand that row to the handler, which adopts and rewrites it, or skips the post because of
     * it. A report-rows create-from's {@code backReference} is deliberately not one of them: it is a
     * dimension of the row (the year an opening balance belongs to) that a hand-entered row carries
     * too. A target in another model is that model's to emit.
     */
    private static Map<String, Set<String>> systemBackReferences(IntentModel model, Map<String, EntityIntent> byName) {
        Map<String, Set<String>> byTarget = new LinkedHashMap<>();
        for (PostingIntent posting : model.getPostings()) {
            addSystemBackReference(byTarget, byName, posting.getCreates(), posting.getBackReference());
        }
        for (PostIntent post : model.getPosts()) {
            addSystemBackReference(byTarget, byName, post.getInto(), post.getIdempotentBy());
        }
        return byTarget;
    }

    private static void addSystemBackReference(Map<String, Set<String>> byTarget, Map<String, EntityIntent> byName, String target,
            String backReference) {
        if (notBlank(target) && notBlank(backReference) && byName.containsKey(target)) {
            byTarget.computeIfAbsent(target, ignored -> new LinkedHashSet<>())
                    .add(IntentNaming.pascalCase(backReference));
        }
    }

    /**
     * Mark a to-one a generated handler finds its own rows by (see {@link #systemBackReferences}) as
     * system-owned, the {@code isReadOnlyProperty} flag a {@code readOnly: true} relation carries
     * (#8662): the controllers drop it from a user create, {@code update()} keeps the stored value, the
     * forms show it read-only - and the handler's own {@code save()} still writes it, so only a row the
     * handler created carries it (#7825). Left as written where readOnly would contradict what the
     * author declared: a {@code required} FK no user create could fill any more (#8751), and the
     * relations whose value the platform or the user chooses ({@code validateReadOnlyRelation}).
     */
    private static void putSystemBackReference(Map<String, Object> p, RelationIntent relation, Set<String> backReferences) {
        if (backReferences.contains(IntentNaming.pascalCase(relation.getName())) && !relation.isRequired() && !relation.isComposition()
                && !relation.isEntityStatus() && !relation.isPersonal() && !relation.isPersonalReadOnly() && !relation.isPartner()
                && !relation.isOwner() && !relation.isCalculated()) {
            p.put("isReadOnlyProperty", "true");
        }
    }

    /**
     * The balance fields of each LOCAL parent kept by an {@code enforce: false} capacity sum (#7904),
     * by parent entity name and then balance property. With no guard behind it the balance is a
     * measurement, so it must follow the capacity too, not only the sum: the parent's repository
     * recomputes it on every write of the row, where the capacity is edited.
     */
    private static Map<String, Map<String, RollupIntent>> measuredBalanceProperties(IntentModel model, Map<String, EntityIntent> byName) {
        Map<String, Map<String, RollupIntent>> byParent = new LinkedHashMap<>();
        for (RollupIntent rollup : model.getRollups()) {
            String parentName = rollup.isEnforced() || !"sum".equals(rollup.getOp()) || !notBlank(rollup.getCapacity())
                    || !notBlank(rollup.getBalance()) ? null : localRollupParent(rollup, byName);
            if (parentName != null) {
                byParent.computeIfAbsent(parentName, ignored -> new LinkedHashMap<>())
                        .put(IntentNaming.pascalCase(rollup.getBalance()), rollup);
            }
        }
        return byParent;
    }

    /**
     * The roll-up's parent when this model owns it: the target of the child's {@code via} relation, or
     * the {@code parent:} a cross-model child names. Null for a parent in another model and for a
     * reference that does not resolve.
     */
    private static String localRollupParent(RollupIntent rollup, Map<String, EntityIntent> byName) {
        String parentName;
        if (rollup.isCrossModelChild()) {
            parentName = rollup.getParent();
        } else {
            EntityIntent child = byName.get(rollup.getEntity());
            RelationIntent via = child == null ? null : toOneRelationByName(child, rollup.getVia());
            parentName = via == null || notBlank(via.getModel()) ? null : via.getTo();
        }
        return parentName != null && byName.containsKey(parentName) ? parentName : null;
    }

    /**
     * Writes the status an aggregate guard's {@code outcome: reject} files the record with as a literal
     * of the status key's type (#9897): with a status entity keyed by {@code long} the status is a
     * {@code Long}, which an {@code int} literal cannot be assigned to - the repository did not
     * compile, and with it the whole client-Java batch. Read off the status relation's own foreign key
     * once the relations are built, so a cross-model status target is typed as its owner model types
     * it.
     */
    private static void typeRejectedStatuses(List<Map<String, Object>> properties, List<Map<String, Object>> checks) {
        for (Map<String, Object> check : checks) {
            if ("reject".equals(check.get("outcome"))
                    && "BIGINT".equals(dataTypeOf(properties, String.valueOf(check.get("statusProperty"))))) {
                check.put("statusValue", check.get("statusValue") + "L");
            }
        }
    }

    /** The data type of the named property, or {@code null} when the entity has none of that name. */
    private static Object dataTypeOf(List<Map<String, Object>> properties, String name) {
        return properties.stream()
                         .filter(property -> name.equals(property.get("name")))
                         .map(property -> property.get("dataType"))
                         .findFirst()
                         .orElse(null);
    }

    /**
     * Gives each displaced-status column the type of the status key it holds (#9897): the roll-up
     * copies the status into it and back, so a status entity keyed by {@code long} needs a
     * {@code BIGINT} column - an {@code INTEGER} one made the roll-up handler fail to compile, and with
     * it the whole client-Java batch. Read off the status relation's own foreign key once the relations
     * are built, so a cross-model status target is typed as its owner model types it.
     */
    private static void typeDisplacedStatuses(List<Map<String, Object>> properties, List<String> statusProperties) {
        for (String statusProperty : statusProperties) {
            if (!"BIGINT".equals(dataTypeOf(properties, statusProperty))) {
                continue;
            }
            String displaced = IntentNaming.displacedStatusProperty(statusProperty);
            properties.stream()
                      .filter(property -> displaced.equals(property.get("name")))
                      .forEach(property -> property.put("dataType", "BIGINT"));
        }
    }

    /**
     * The column a capacity roll-up keeps the status it DISPLACED in. The roll-up moves the parent's
     * status to {@code statusWhenFull} / {@code statusWhenPartial} as the summed children arrive; the
     * first such move records the status the parent held until then, and a sum that returns to zero
     * puts that status back - so an invoice whose only allocation is deleted is CONFIRMED (or ISSUED,
     * if it was paid straight from there) again rather than PAID with nothing paid (#7016). Remembering
     * beats a declared "empty" status, which is wrong for every parent that entered the roll-up's
     * region from a different status than the declared one.
     *
     * <p>
     * System-managed like {@code ProcessIds}: read-only (so a full-row form save preserves it), never a
     * major column, and hidden from every generated form, list and details block - it is bookkeeping
     * the roll-up handler alone reads and writes.
     */
    private static Map<String, Object> displacedStatusProperty(String entityName, String statusProperty) {
        String name = IntentNaming.displacedStatusProperty(statusProperty);
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("name", name);
        p.put("description", "The " + statusProperty + " a roll-up displaced, restored when its sum returns to zero");
        p.put("tooltip", "");
        p.put("dataName", IntentNaming.upperSnake(entityName) + "_" + IntentNaming.upperSnake(name));
        p.put("dataType", "INTEGER");
        p.put("dataNullable", "true");
        p.put("dataLength", "");
        p.put("auditType", "NONE");
        p.put("isReadOnlyProperty", "true");
        p.put("isHiddenProperty", "true");
        p.put("widgetType", "NUMBER");
        p.put("widgetSize", "");
        p.put("widgetLength", "");
        p.put("widgetIsMajor", "false");
        return p;
    }

    /**
     * The roles {@code systemProperties.processId.visibleTo} shows the generated {@code ProcessId} /
     * {@code ProcessIds} to, comma-separated as a property's role attributes are - or null, the
     * default, when the intent does not restrict them (dirigible #8692).
     */
    private static String processIdDisplayRoles(IntentModel model) {
        if (model.getSystemProperties() == null || model.getSystemProperties()
                                                        .getProcessId() == null
                || model.getSystemProperties()
                        .getProcessId()
                        .getVisibleTo()
                        .isEmpty()) {
            return null;
        }
        return String.join(",", model.getSystemProperties()
                                     .getProcessId()
                                     .getVisibleTo());
    }

    /**
     * The {@code ProcessId} back-reference property added to an entity that a process starts on create.
     * A plain VARCHAR holding the started process-instance id; the runtime trigger handler writes it.
     * Not a major widget - it is system-managed, not user input. The per-process bookkeeping lives in
     * the sibling {@code ProcessIds} column ({@link #processIdsProperty(String)}).
     */
    private static Map<String, Object> processIdProperty(String entityName) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("name", "ProcessId");
        p.put("description", "Process instance started for this record");
        p.put("tooltip", "");
        p.put("dataName", IntentNaming.upperSnake(entityName) + "_" + IntentNaming.upperSnake("ProcessId"));
        p.put("dataType", "VARCHAR");
        p.put("dataNullable", "true");
        p.put("dataLength", "100");
        p.put("auditType", "NONE");
        // System-managed back-reference: read-only in forms (shown in the details block, not editable).
        p.put("isReadOnlyProperty", "true");
        p.put("widgetType", "TEXTBOX");
        p.put("widgetSize", "");
        p.put("widgetLength", "100");
        p.put("widgetIsMajor", "false");
        return p;
    }

    /**
     * FK property added to the owning entity for a {@code manyToOne}/{@code oneToOne} relation. Renders
     * as a DROPDOWN keyed by the target entity's actual primary-key field and labelled by its
     * {@code name}-like field. Only the entity's composition relation (its first
     * {@code composition: true} to-one) carries the {@code relationship*} attributes that make the EDM
     * editor treat the owner as a detail of the target - every other relation stays a plain association
     * (NOT NULL when {@code required}), mirroring how the EDM editor writes multi-FK entities.
     */
    private static Map<String, Object> relationProperty(String ownerEntity, RelationIntent relation, EntityIntent target,
            boolean composition, String targetPerspective) {
        String column = IntentNaming.upperSnake(ownerEntity) + "_" + IntentNaming.upperSnake(relation.getName());
        FieldIntent targetPk = primaryKeyOf(target);
        String fkType = targetPk == null ? "INTEGER" : mapDataType(targetPk.getType());
        boolean oneToOne = "oneToOne".equals(relation.getKind());
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("name", IntentNaming.pascalCase(relation.getName()));
        putRelationLabel(p, relation);
        p.put("description", relation.getDescription() == null ? "" : relation.getDescription());
        p.put("tooltip", "");
        p.put("dataName", column);
        p.put("dataType", fkType);
        // A composition FK is always NOT NULL (the detail cannot exist without its parent), even if
        // `required` was not also set; otherwise nullability follows `required`.
        boolean notNull = relation.isRequired() || composition;
        p.put("dataNullable", notNull ? "false" : "true");
        if (notNull) {
            p.put("isRequiredProperty", "true");
        }
        if ("VARCHAR".equals(fkType) && targetPk != null) {
            Integer length = fieldLength(targetPk);
            if (length != null && length > 0) {
                p.put("dataLength", length.toString());
            }
        }
        // init: the FK's database-level default (a target seed id) - a new row gets this FK on insert
        // when the column is left unset (e.g. an initial document status, race-free vs a process step).
        if (relation.getInit() != null && !relation.getInit()
                                                   .isBlank()) {
            p.put("dataDefaultValue", relation.getInit());
        }
        putInitFlag(p, relation, null);
        putInitFrom(p, relation);
        p.put("auditType", "NONE");
        // Relationship metadata the generation reads (Dirigible .model convention): composition vs
        // association + cardinality (composition 1_n; association n_1 for manyToOne, 1_1 for oneToOne);
        // relationshipName is the relationship's identity (see relationshipName); relationshipEntityName
        // and relationshipEntityPerspectiveName drive the dropdown's data-service URL
        // (api/<perspective>/<entity>Service.ts) and the create-detail dialog.
        p.put("relationshipType", composition ? "COMPOSITION" : "ASSOCIATION");
        p.put("relationshipCardinality", composition ? "1_n" : (oneToOne ? "1_1" : "n_1"));
        p.put("relationshipName", relationshipName(ownerEntity, relation));
        p.put("relationshipEntityName", relation.getTo());
        p.put("relationshipEntityPerspectiveName", targetPerspective);
        p.put("relationshipEntityPerspectiveLabel", "Entities");
        // whenMasterDeleted: refuse - the master's generated repository rejects its own delete while
        // children exist instead of cascading into them (the default). Emitted only for the refusal:
        // absent means cascade, which is what owning a detail means when nothing says otherwise.
        if (composition && relation.isMasterDeleteRefused()) {
            p.put("relationshipMasterDeleteRefused", "true");
        }
        if (!composition) {
            putTargetDeleteRule(p, relation);
        }
        // Document role: a status FK renders as a read-only coloured pill in the document title bar; it
        // keeps the dropdown lookup metadata so the UI can resolve the status name to display.
        p.put("widgetType", relation.isEntityStatus() ? "DOCUMENT_STATUS" : "DROPDOWN");
        p.put("widgetSize", relation.getSize() == null ? ""
                : relation.getSize()
                          .toString());
        p.put("widgetLength", "20");
        p.put("widgetIsMajor", relation.isMajor() ? "true" : "false");
        p.put("widgetDropDownKey", keyFieldName(target));
        p.put("widgetDropDownValue", labelFieldName(target, relation));
        putDraftNumberLabel(p, labelIsDraftNumber(target, relation));
        putCalculatedAction(p, relation);
        putFixedRelation(p, ownerEntity, relation);
        putLookupColumns(p, relation, draftNumberProperties(target));
        return p;
    }

    /**
     * Plain value property added to the owning entity for a {@code subset} relation: the record holds a
     * subset of the target's rows as ONE comma-separated key list ({@code "1,3"}, ascending,
     * de-duplicated; empty selection = null), rendered as a MULTISELECT over the target's rows. It is
     * deliberately NOT an FK property: it carries no {@code relationship*} attributes (the schema
     * template emits a foreign key gated solely on {@code relationshipEntityName}) and no
     * {@code <relation>} element - the option source is the dedicated {@code widgetOptionsEntityName}
     * plus the same {@code widgetDropDownKey}/{@code widgetDropDownValue} pair every option-loading
     * template block already reads. {@code widgetPattern} is the server-side shape guard - the only
     * one, since no FK constrains the column; ascending order and de-duplication stay the client's
     * normalization.
     *
     * <p>
     * {@code widgetOptionsEntityPerspectiveName} completes the option source the way
     * {@code relationshipEntityPerspectiveName} completes a dropdown's: a consumer that cannot resolve
     * the target itself - a {@code related:} register whose source entity is owned by ANOTHER model -
     * needs the perspective to build the options controller's URL, and the target's own model is the
     * only place that knows it (dirigible #6896).
     */
    private static Map<String, Object> subsetProperty(String ownerEntity, RelationIntent relation, EntityIntent target,
            String targetPerspective) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("name", IntentNaming.pascalCase(relation.getName()));
        putRelationLabel(p, relation);
        p.put("description", relation.getDescription() == null ? "" : relation.getDescription());
        p.put("tooltip", "");
        p.put("dataName", IntentNaming.upperSnake(ownerEntity) + "_" + IntentNaming.upperSnake(relation.getName()));
        p.put("dataType", "VARCHAR");
        // The length is deliberately not authorable (the value shape is normative), so headroom is the
        // only safety valve: 512 holds ~100 four-digit keys - a "small lookup" by any measure - while
        // an overflow would fail at the DB with nothing at authoring time to warn.
        p.put("dataLength", "512");
        boolean notNull = relation.isRequired();
        p.put("dataNullable", notNull ? "false" : "true");
        if (notNull) {
            // "At least one selected": an empty selection stores null, so NOT NULL is the whole rule.
            p.put("isRequiredProperty", "true");
        }
        p.put("auditType", "NONE");
        p.put("widgetType", "MULTISELECT");
        p.put("widgetSize", relation.getSize() == null ? ""
                : relation.getSize()
                          .toString());
        p.put("widgetLength", "20");
        p.put("widgetIsMajor", relation.isMajor() ? "true" : "false");
        p.put("widgetOptionsEntityName", relation.getTo());
        p.put("widgetOptionsEntityPerspectiveName", targetPerspective);
        p.put("widgetDropDownKey", keyFieldName(target));
        p.put("widgetDropDownValue", labelFieldName(target, relation));
        putDraftNumberLabel(p, labelIsDraftNumber(target, relation));
        p.put("widgetPattern", "^\\d+(,\\d+)*$");
        return p;
    }

    /**
     * FK property for a cross-model {@code manyToOne}/{@code oneToOne} relation. Like
     * {@link #relationProperty} but the target lives in another model: the dropdown is sourced from the
     * owner's REST service (via the sibling {@code PROJECTION} entity, matched by
     * {@code relationshipEntityName}), the FK type / key / label / perspective come from the resolved
     * owner model, and there is never a composition (the parser forbids cross-model ownership).
     */
    private static Map<String, Object> crossModelRelationProperty(String ownerEntity, RelationIntent relation,
            CrossModelSupport.TargetInfo info) {
        String column = IntentNaming.upperSnake(ownerEntity) + "_" + IntentNaming.upperSnake(relation.getName());
        boolean oneToOne = "oneToOne".equals(relation.getKind());
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("name", IntentNaming.pascalCase(relation.getName()));
        putRelationLabel(p, relation);
        p.put("description", relation.getDescription() == null ? "" : relation.getDescription());
        p.put("tooltip", "");
        p.put("dataName", column);
        p.put("dataType", info.fkType());
        boolean notNull = relation.isRequired();
        p.put("dataNullable", notNull ? "false" : "true");
        if (notNull) {
            p.put("isRequiredProperty", "true");
        }
        // init: FK database-level default (a target seed id), as in relationProperty.
        if (relation.getInit() != null && !relation.getInit()
                                                   .isBlank()) {
            p.put("dataDefaultValue", relation.getInit());
        }
        putInitFlag(p, relation, info);
        putInitFrom(p, relation);
        p.put("auditType", "NONE");
        p.put("relationshipType", "ASSOCIATION");
        p.put("relationshipCardinality", oneToOne ? "1_1" : "n_1");
        p.put("relationshipName", relationshipName(ownerEntity, relation));
        p.put("relationshipEntityName", relation.getTo());
        // The owner's perspective for the target drives the dropdown's REST URL
        // (api/<perspective>/<Entity>Controller). Settings live under "Settings", primaries under their
        // own name - resolved from the owner model when present.
        p.put("relationshipEntityPerspectiveName", info.perspectiveName());
        p.put("relationshipEntityPerspectiveLabel", "Entities");
        p.put("widgetType", relation.isEntityStatus() ? "DOCUMENT_STATUS" : "DROPDOWN");
        p.put("widgetSize", relation.getSize() == null ? ""
                : relation.getSize()
                          .toString());
        p.put("widgetLength", "20");
        p.put("widgetIsMajor", relation.isMajor() ? "true" : "false");
        p.put("widgetDropDownKey", info.keyField());
        String label = crossModelLabelField(info, relation);
        p.put("widgetDropDownValue", label);
        putDraftNumberLabel(p, info.draftNumberProperties()
                                   .contains(label));
        putTargetDeleteRule(p, relation);
        putCalculatedAction(p, relation);
        putFixedRelation(p, ownerEntity, relation);
        putLookupColumns(p, relation, info.draftNumberProperties());
        return p;
    }

    /**
     * Emit a {@code fixedAfterCreate: true} relation (#7903) as two scalars: {@code fixedAfterCreate} -
     * which the REST controllers refuse a changed value of on update and the forms render read-only on
     * edit - and {@code fixedAfterCreateMessage}, the default-language text of that refusal, which the
     * model's en-US catalog carries under {@code checks.<Entity>_fixed_<Relation>} so a language
     * catalog translates it like any check message. A composition parent is fixed without declaring it
     * (#8306): a PUT naming another master would move the line and its amounts there, so its refusal
     * says how a line does move. A {@code fixedWhenReferenced: true} relation (#8194) is emitted the
     * same way as {@code fixedWhenReferenced} + {@code fixedWhenReferencedMessage}, under
     * {@code checks.<Entity>_fixedWhenReferenced_<Relation>}, as the field key is. A
     * {@code readOnly: true} relation (#8662) - one only the system sets - carries the
     * {@code isReadOnlyProperty} flag a {@code readOnly} field does, so the same templates keep it off
     * the New/Edit inputs, show a set value in the read-only details, drop it from a user create and
     * keep the stored value on a user update. A {@code readOnly} relation that {@code follows:} (#9475)
     * is not system-owned in that sense - its value is derived, not kept - so it carries
     * {@code followsDerived} instead (see {@code buildFollows}). Nothing is emitted for an ordinary
     * relation.
     */
    private static void putFixedRelation(Map<String, Object> p, String ownerEntity, RelationIntent relation) {
        String name = IntentNaming.pascalCase(relation.getName());
        if (relation.isReadOnly() && relation.getFollows() == null) {
            p.put("isReadOnlyProperty", "true");
        }
        if (relation.isFixedOnceCreated()) {
            p.put("fixedAfterCreate", "true");
            p.put("fixedAfterCreateMessage",
                    relation.isComposition()
                            ? "This " + ownerEntity + " belongs to its " + relation.getTo()
                                    + " - to move it, delete it and add it to the other " + relation.getTo()
                            : "'" + name + "' cannot change once the " + ownerEntity + " is created");
        }
        if (relation.isFixedWhenReferenced()) {
            p.put("fixedWhenReferenced", "true");
            p.put("fixedWhenReferencedMessage", "'" + name + "' cannot change while other records reference this " + ownerEntity);
        }
    }

    /**
     * Emit what a DELETE of the record a plain to-one points at does to this one (#7547): the authored
     * {@code whenTargetDeleted}, else {@code restrict}. Always written, the default included, so the
     * {@code .model} says what the generated repository enforces. The target's repository cannot know
     * which entities reference it - another model may - so the rule is applied from THIS side: the
     * referencing repository contributes it to the delete (see {@code TargetDeleteRule}).
     */
    private static void putTargetDeleteRule(Map<String, Object> p, RelationIntent relation) {
        p.put("whenTargetDeleted", relation.getTargetDeleteRule());
    }

    /**
     * Emit a to-one relation's server-side calculated-action call-out, the same three keys the field
     * branch emits ({@code isCalculatedProperty} plus the create/update action classes). A relation is
     * already an ordinary property in the {@code .model} - the FK column, typed to the target's key -
     * so the DAO template's property loop picks this up unchanged and emits
     * {@code entity.<Relation> = Beans.get(<class>.class).calculate(entity);} against the FK field.
     * Nothing is emitted when no action is declared.
     */
    private static void putCalculatedAction(Map<String, Object> p, RelationIntent relation) {
        if (!relation.isCalculated()) {
            return;
        }
        p.put("isCalculatedProperty", "true");
        if (notBlank(relation.getCalculatedActionOnCreate())) {
            p.put("calculatedActionOnCreate", relation.getCalculatedActionOnCreate());
        }
        if (notBlank(relation.getCalculatedActionOnUpdate())) {
            p.put("calculatedActionOnUpdate", relation.getCalculatedActionOnUpdate());
        }
    }

    /**
     * Emit the relation's {@code show} target fields as {@code lookupColumns} (PascalCase name +
     * humanized label) so the Harmonia detail table renders them as extra read-only columns resolved
     * from the already-fetched lookup row. Nothing is emitted when {@code show} is absent/empty. A
     * column showing one of {@code draftNumbers} - the target's {@code number: { stampOn: issue }}
     * fields - is marked {@code documentNumber}, so it reads as the draft marker until the number is
     * stamped (issue #7722).
     */
    private static void putLookupColumns(Map<String, Object> p, RelationIntent relation, Set<String> draftNumbers) {
        if (relation.getShow() == null || relation.getShow()
                                                  .isEmpty()) {
            return;
        }
        List<Map<String, Object>> columns = new ArrayList<>();
        for (String field : relation.getShow()) {
            if (field == null || field.isBlank()) {
                continue;
            }
            Map<String, Object> column = new LinkedHashMap<>();
            column.put("name", IntentNaming.pascalCase(field));
            column.put("label", IntentNaming.humanize(field));
            if (draftNumbers.contains(IntentNaming.pascalCase(field))) {
                column.put("documentNumber", "true");
            }
            columns.add(column);
        }
        if (!columns.isEmpty()) {
            p.put("lookupColumns", columns);
        }
    }

    /**
     * Emit the Depends-On widget attributes for a property that declares {@code dependsOn}: the trigger
     * (a sibling to-one relation), the value source on the trigger's target ({@code valueFrom},
     * defaulting to its primary key - the cascade case), and for a dropdown the option filter on its
     * own target ({@code filterBy}, defaulting to that target's primary key - the narrow-to-referenced
     * case). All four are scalar strings, so they flow into the {@code .edm} XML and the mxGraph
     * property cells like any other widget attribute. Same-model property references were validated by
     * the parser; a cross-model reference is validated here against the resolved owner model's property
     * names ({@code null} when unresolved - convention fallback in unit tests - where the check is
     * skipped).
     *
     * @param ownTargetKeyField the dependent's own target PK property (the {@code filterBy} default);
     *        {@code null} for a scalar field, which has no option list and gets no {@code filterBy}
     * @param ownTargetPropertyNames the dependent's own target property names when it is a resolved
     *        cross-model target (for {@code filterBy} validation), else {@code null}
     */
    /**
     * The composition parent relation of an item entity by name, or null when the entity has no such
     * relation - i.e. the name does not denote the open document header.
     *
     * @param entity the entity
     * @param name the relation name
     * @return the composition parent relation, or null
     */
    private static RelationIntent compositionParentRelation(EntityIntent entity, String name) {
        for (RelationIntent relation : entity.getRelations()) {
            if (relation.isComposition() && name.equals(relation.getName())) {
                return relation;
            }
        }
        return null;
    }

    private static void putDependsOn(Map<String, Object> p, EntityIntent owner, DependsOnIntent dependsOn, String ownTargetKeyField,
            Set<String> ownTargetPropertyNames, Map<String, EntityIntent> byName, Map<String, UsesIntent> usesByAlias,
            IntentGenerationContext context) {
        if (dependsOn == null) {
            return;
        }
        // A dotted `relation` is the header-mediated trigger (#6358): the trigger is a to-one of the
        // open document header, reached through this item's composition parent relation. The resolved
        // relation is a HEADER property, so the runtime watches the header form instead of a sibling.
        RelationIntent compositionParent = null;
        RelationIntent trigger;
        String triggerName = dependsOn.getRelation();
        if (triggerName != null && triggerName.indexOf('.') >= 0) {
            String[] segments = triggerName.split("\\.");
            compositionParent = compositionParentRelation(owner, segments[0]);
            EntityIntent header = compositionParent == null ? null : byName.get(compositionParent.getTo());
            trigger = header == null || segments.length != 2 ? null : toOneRelationByName(header, segments[1]);
        } else {
            trigger = toOneRelationByName(owner, triggerName);
        }
        if (trigger == null) {
            // The parser already reported the dangling trigger; stay lenient here.
            return;
        }
        String triggerKeyField = "Id";
        Set<String> triggerPropertyNames = null;
        if (trigger.isCrossModel()) {
            UsesIntent uses = usesByAlias.get(trigger.getModel());
            if (uses != null) {
                // The same resolve the trigger's own FK property performs - no new failure mode.
                CrossModelSupport.TargetInfo triggerInfo = CrossModelSupport.resolve(context, uses, trigger.getTo());
                triggerKeyField = triggerInfo.keyField();
                triggerPropertyNames = triggerInfo.propertyNames();
            }
        } else {
            EntityIntent triggerTarget = byName.get(trigger.getTo());
            if (triggerTarget != null) {
                triggerKeyField = keyFieldName(triggerTarget);
            }
        }
        p.put("widgetDependsOnProperty", IntentNaming.pascalCase(trigger.getName()));
        p.put("widgetDependsOnEntity", trigger.getTo());
        if (compositionParent != null) {
            // The trigger property is read off the DOCUMENT header, not off this row.
            p.put("widgetDependsOnHeader", "true");
            p.put("widgetDependsOnHeaderEntity", compositionParent.getTo());
        }
        java.util.Map<String, Object> conditional = dependsOn.getValueFromConditional();
        if (conditional != null) {
            // The conditional form (#6358): the copied trigger-target property is picked by a
            // classifier resolved from the `by` path. Everything is emitted as scalar attributes so
            // it flows into the .edm and the .model like the plain form: the PascalCased path, a
            // header-start flag (the path begins at the item's composition parent - the open
            // document), the entity whose record the path FETCHES for its hop (the URL is derived at
            // template-parameter time, like the trigger's), the cases map as a JSON string with
            // PascalCased property values, and the optional no-match default.
            String[] segments = String.valueOf(conditional.get("by"))
                                      .split("\\.");
            RelationIntent byCompositionParent = compositionParentRelation(owner, segments[0]);
            StringBuilder path = new StringBuilder();
            for (String segment : segments) {
                path.append(path.length() == 0 ? "" : ".")
                    .append(IntentNaming.pascalCase(segment));
            }
            p.put("widgetDependsOnValueBy", path.toString());
            if (byCompositionParent != null) {
                p.put("widgetDependsOnValueByHeader", "true");
                p.put("widgetDependsOnValueByHeaderEntity", byCompositionParent.getTo());
                if (segments.length == 3) {
                    EntityIntent header = byName.get(byCompositionParent.getTo());
                    RelationIntent headerHop = header == null ? null : toOneRelationByName(header, segments[1]);
                    if (headerHop != null) {
                        p.put("widgetDependsOnValueByEntity", headerHop.getTo());
                    }
                }
            } else if (segments.length == 2) {
                RelationIntent hop = toOneRelationByName(owner, segments[0]);
                if (hop != null) {
                    p.put("widgetDependsOnValueByEntity", hop.getTo());
                }
            }
            StringBuilder cases = new StringBuilder("{");
            for (java.util.Map.Entry<?, ?> entry : ((java.util.Map<?, ?>) conditional.get("cases")).entrySet()) {
                String property = IntentNaming.pascalCase(String.valueOf(entry.getValue()));
                requireTargetProperty(property, triggerPropertyNames, "cases", trigger.getTo());
                // A whole-number classifier literal renders without the Gson double suffix (1, not 1.0).
                String literal = String.valueOf(entry.getKey());
                if (literal.endsWith(".0")) {
                    literal = literal.substring(0, literal.length() - 2);
                }
                cases.append(cases.length() == 1 ? "" : ",")
                     .append('"')
                     .append(literal)
                     .append("\":\"")
                     .append(property)
                     .append('"');
            }
            p.put("widgetDependsOnValueCases", cases.append('}')
                                                    .toString());
            if (conditional.get("default") != null) {
                String defaultProperty = IntentNaming.pascalCase(String.valueOf(conditional.get("default")));
                requireTargetProperty(defaultProperty, triggerPropertyNames, "default", trigger.getTo());
                p.put("widgetDependsOnValueDefault", defaultProperty);
            }
        } else {
            String valueFrom = notBlank(dependsOn.getValueFrom()) ? IntentNaming.pascalCase(dependsOn.getValueFrom()) : triggerKeyField;
            requireTargetProperty(valueFrom, triggerPropertyNames, "valueFrom", trigger.getTo());
            p.put("widgetDependsOnValueFrom", valueFrom);
        }
        if (ownTargetKeyField != null) {
            String filterBy = notBlank(dependsOn.getFilterBy()) ? IntentNaming.pascalCase(dependsOn.getFilterBy()) : ownTargetKeyField;
            requireTargetProperty(filterBy, ownTargetPropertyNames, "filterBy", String.valueOf(p.get("relationshipEntityName")));
            p.put("widgetDependsOnFilterBy", filterBy);
        }
    }

    /**
     * The triggers after the first of a relation narrowed by several (#9619), as the property's
     * {@code widgetDependsOnMore} list of {@code { property, valueFrom, filterBy }}. Each one is
     * resolved and checked as {@link #putDependsOn} resolves the first, whose attributes stay as they
     * are - so a relation with one trigger is emitted exactly as before.
     */
    private static void putDependsOnMore(Map<String, Object> p, EntityIntent owner, RelationIntent relation, String ownTargetKeyField,
            Set<String> ownTargetPropertyNames, Map<String, EntityIntent> byName, Map<String, UsesIntent> usesByAlias,
            IntentGenerationContext context) {
        List<DependsOnIntent> triggers = relation.getDependsOnTriggers();
        List<Map<String, Object>> more = new ArrayList<>();
        for (DependsOnIntent dependsOn : triggers.subList(Math.min(1, triggers.size()), triggers.size())) {
            Map<String, Object> resolved = new LinkedHashMap<>();
            resolved.put("relationshipEntityName", p.get("relationshipEntityName"));
            putDependsOn(resolved, owner, dependsOn, ownTargetKeyField, ownTargetPropertyNames, byName, usesByAlias, context);
            if (resolved.containsKey("widgetDependsOnProperty")) {
                Map<String, Object> trigger = new LinkedHashMap<>();
                trigger.put("property", resolved.get("widgetDependsOnProperty"));
                trigger.put("valueFrom", resolved.get("widgetDependsOnValueFrom"));
                trigger.put("filterBy", resolved.get("widgetDependsOnFilterBy"));
                more.add(trigger);
            }
        }
        if (!more.isEmpty()) {
            p.put("widgetDependsOnMore", more);
        }
    }

    /**
     * Emit the static option-filter attributes for a relation that declares {@code where}: a single
     * constant {@code <target property> = <literal>} condition narrowing the dropdown's option list
     * (e.g. a stock line's Product picker showing only real products, never services). Two scalar
     * attributes ({@code widgetOptionsFilterBy} / {@code widgetOptionsFilterValue}), so they flow into
     * the {@code .edm} XML and the {@code .model} like any other widget attribute; the Harmonia chooser
     * dropdowns consume them via the controller's {@code /search}, while label-resolution lookups keep
     * the full set so historical rows still resolve. The parser validated the shape and same-model
     * property; a cross-model property is validated here against the resolved owner model (skipped when
     * unresolved - the unit-test convention fallback).
     */
    private static void putOptionsFilter(Map<String, Object> p, RelationIntent relation, Set<String> targetPropertyNames) {
        if (relation.getWhere() == null || relation.getWhere()
                                                   .size() != 1) {
            return;
        }
        Map.Entry<String, Object> condition = relation.getWhere()
                                                      .entrySet()
                                                      .iterator()
                                                      .next();
        String by = IntentNaming.pascalCase(condition.getKey());
        requireTargetProperty(by, targetPropertyNames, "where", relation.getTo());
        Object value = condition.getValue();
        String literal = value instanceof Number ? stripTrailingZero((Number) value) : String.valueOf(value);
        p.put("widgetOptionsFilterBy", by);
        p.put("widgetOptionsFilterValue", literal);
    }

    /**
     * Emit the document page's status stepper as the {@code widgetStatusSteps} attribute of the
     * {@code DOCUMENT_STATUS} property: the seed ids of the steps, comma-joined in seed order
     * ({@link StatusStepsSupport#lifecycleStepIds} - the statuses the entity's flows walk, terminals
     * dropped). The page builds its stepper from these ids, so neither the order nor the choice of
     * steps depends on the label a status renders with: read from the status picker's options, which
     * are sorted by their translated label, the stepper listed the statuses alphabetically in whichever
     * language the user had chosen, with a DRAFT document showing APPROVED and CONFIRMED as done (issue
     * #7592). Same-model status entities only - a cross-model one's seeds are not on this model, and
     * its page falls back to the nomenclature's id order.
     */
    private static void putStatusSteps(Map<String, Object> p, IntentModel model, EntityIntent entity, RelationIntent relation) {
        if (!relation.isEntityStatus()) {
            return;
        }
        List<Integer> steps = StatusStepsSupport.lifecycleStepIds(model, entity, relation);
        if (!steps.isEmpty()) {
            p.put("widgetStatusSteps", steps.stream()
                                            .map(String::valueOf)
                                            .collect(Collectors.joining(",")));
        }
    }

    /**
     * Emit the status badge's colours (#8373) as the {@code widgetStatusVariants} attribute of the
     * {@code DOCUMENT_STATUS} property: a JSON object of seed id to Harmonia badge variant
     * ({@link LifecycleStages#badgeVariantsOf} - a row's {@code variant:} over its {@code stage:}),
     * which every page carrying the badge reads as its {@code statusVariants} map before guessing from
     * the status name. Nothing is written when no row classifies a colour, or for a cross-model status
     * whose seeds are not on this model, so such a model generates as before.
     */
    private static void putStatusVariants(Map<String, Object> p, IntentModel model, RelationIntent relation) {
        if (!relation.isEntityStatus() || relation.isCrossModel()) {
            return;
        }
        Map<Integer, String> variants = LifecycleStages.badgeVariantsOf(model, relation.getTo());
        if (!variants.isEmpty()) {
            p.put("widgetStatusVariants", variants.entrySet()
                                                  .stream()
                                                  .map(e -> "\"" + e.getKey() + "\":\"" + e.getValue() + "\"")
                                                  .collect(Collectors.joining(",", "{", "}")));
        }
    }

    /**
     * Emit what each status MEANS to the lifecycle (#8243) as the {@code statusStages} attribute of the
     * {@code DOCUMENT_STATUS} property: each declared stage with its seed ids in seed order,
     * {@code live:3,4;void:9} ({@link LifecycleStages#stagesOf}). The {@code stage:} rows are seeds of
     * THIS model, so a model that books the entity from another one can learn them only here - which is
     * how a cross-model posting knows that a SENT invoice still holds the post its ISSUED status raised
     * ({@code CrossModelSupport} reads it back). Nothing is written when no row declares a stage, or
     * for a cross-model status whose seeds are not on this model, so such a model generates as before.
     */
    private static void putStatusStages(Map<String, Object> p, IntentModel model, RelationIntent relation) {
        if (!relation.isEntityStatus() || relation.isCrossModel()) {
            return;
        }
        Map<String, List<Integer>> stages = LifecycleStages.stagesOf(model, relation.getTo());
        if (!stages.isEmpty()) {
            p.put("statusStages", stages.entrySet()
                                        .stream()
                                        .map(e -> e.getKey() + ":" + e.getValue()
                                                                      .stream()
                                                                      .map(String::valueOf)
                                                                      .collect(Collectors.joining(",")))
                                        .collect(Collectors.joining(";")));
        }
    }

    /**
     * Emit {@code inlineCreate: false} (issue #7748) as {@code widgetInlineCreate="false"}: the
     * Harmonia templates then render the picker without its "New &lt;Entity&gt;" button in the form,
     * the document header and the document item dialog. A same-model target that is
     * {@code systemWritten: true} (#8503) gets the same: its controller refuses every create. Nothing
     * is emitted otherwise, so a model authored without either key is byte-identical.
     */
    private static void putInlineCreate(Map<String, Object> p, RelationIntent relation, EntityIntent target) {
        if (relation.isInlineCreateDisabled() || (target != null && target.isSystemWritten())) {
            p.put("widgetInlineCreate", "false");
        }
    }

    /**
     * Emit the picker rule of a relation that declares {@code pickable:} (issue #7496) as the
     * {@code widgetPickable} attribute: the rule as JSON ({@link PickableSupport#rule}), a scalar so it
     * rides the {@code .edm} and the {@code .model} like every other widget attribute, and which every
     * generated picker hands verbatim to the shared runtime as an object literal. The parser checked a
     * same-model target's properties; a resolved cross-model target is checked here against the owner's
     * {@code .model}, an unresolved one (the unit-test convention fallback) is not.
     */
    private static void putPickable(Map<String, Object> p, String entityName, RelationIntent relation, Set<String> targetPropertyNames) {
        if (relation.getPickable() == null) {
            return;
        }
        if (targetPropertyNames != null) {
            List<String> missing = PickableSupport.properties(relation.getPickable())
                                                  .stream()
                                                  .filter(property -> !targetPropertyNames.contains(property))
                                                  .toList();
            if (!missing.isEmpty()) {
                throw new IntentValidationException(List.of("relation [" + relation.getName() + "] pickable reads " + missing
                        + ", which the cross-model target [" + relation.getTo() + "] does not declare"));
            }
        }
        // The message's catalog key (#7611): the relation is unique within its entity, so it names the
        // rule's message as stably as a check id names a check's.
        p.put("widgetPickable", PickableSupport.rule(relation.getPickable(), entityName + "_" + relation.getName() + "_pickable"));
    }

    /**
     * Emit the leaf-only attributes for a relation that declares {@code leafOnly: true}: the picker
     * offers only childless nodes of the (hierarchical) target and the generated REST validation
     * rejects an FK to a node with children. Two scalar attrs: {@code widgetLeafOnly} plus
     * {@code widgetHierarchyProperty} - the TARGET's tree-edge FK property, which both the picker (to
     * compute depth/leaves client-side) and the validation (to count children) key on. The parser
     * checked a same-model target declares a hierarchy; a resolved cross-model target without one fails
     * loudly here, while an unresolved target (the unit-test convention fallback) is skipped.
     */
    private static void putLeafOnly(Map<String, Object> p, RelationIntent relation, String targetHierarchyProperty, boolean resolved) {
        if (!relation.isLeafOnly()) {
            return;
        }
        if (targetHierarchyProperty == null || targetHierarchyProperty.isBlank()) {
            if (resolved) {
                throw new IntentValidationException(java.util.List.of("relation [" + relation.getName()
                        + "] declares leafOnly but its target [" + relation.getTo() + "] declares no hierarchy"));
            }
            return;
        }
        p.put("widgetLeafOnly", "true");
        p.put("widgetHierarchyProperty", targetHierarchyProperty);
    }

    /**
     * Emit a tree edge (#7988) as two scalars: {@code treeEdge}, which makes the generated repository
     * refuse a value that is the row itself or one of its descendants, and {@code treeEdgeMessage}, the
     * default-language text of that refusal - the authored {@code treeMessage}, else a generated
     * sentence - which the model's en-US catalog carries under {@code checks.<Entity>_tree_<Relation>}.
     * A relation is a tree edge when it declares {@code tree: true} or is the edge the entity names in
     * {@code hierarchy:} (a hierarchy is a tree by definition). Nothing is emitted for any other
     * relation.
     */
    private static void putTree(Map<String, Object> p, EntityIntent entity, RelationIntent relation) {
        String name = IntentNaming.pascalCase(relation.getName());
        boolean hierarchyEdge = entity.getHierarchy() != null && name.equals(IntentNaming.pascalCase(entity.getHierarchy()));
        if (!relation.isTree() && !hierarchyEdge) {
            return;
        }
        p.put("treeEdge", "true");
        p.put("treeEdgeMessage", notBlank(relation.getTreeMessage()) ? relation.getTreeMessage()
                                                                               .trim()
                : "'" + name + "' cannot be this " + entity.getName() + " itself or one of its descendants - the " + entity.getName()
                        + " hierarchy would become a cycle");
    }

    /**
     * Emit the personal-owner attributes for a relation that declares {@code personal: true}: the
     * generated personal (my) REST controller scopes reads by this FK and forces it on writes, and the
     * personal UI renders it as a locked value. Two scalar attrs: {@code relationshipPersonal} plus
     * {@code relationshipIdentityProperty} - the TARGET's identity field (PascalCase), which the
     * generated current-user resolution matches against the logged-in username. The parser checked a
     * same-model target declares an identity; a resolved cross-model target without one fails loudly
     * here, while an unresolved target (the unit-test convention fallback) is skipped.
     */
    private static void putPersonal(Map<String, Object> p, RelationIntent relation, String targetIdentityProperty,
            String targetIdentityLabel, boolean resolved) {
        if (!relation.isPersonal()) {
            return;
        }
        if (targetIdentityProperty == null || targetIdentityProperty.isBlank()) {
            if (resolved) {
                throw new IntentValidationException(java.util.List.of("relation [" + relation.getName()
                        + "] declares personal but its target [" + relation.getTo() + "] declares no identity"));
            }
            return;
        }
        p.put("relationshipPersonal", "true");
        if (relation.isPersonalReadOnly()) {
            // The personal surface is see-only for the owner: the my controller's write methods
            // 405 and the my pages drop New/Edit/Delete (ModelParameterProcessor -> the rest/UI templates).
            p.put("relationshipPersonalReadOnly", "true");
        }
        p.put("relationshipIdentityProperty", targetIdentityProperty);
        // The identity entity's display/label field - the personal controller's /me returns it so the
        // personal pages can show "New/Edit <Doc> for <owner>". Falls back to the identity match field.
        p.put("relationshipIdentityLabel",
                (targetIdentityLabel == null || targetIdentityLabel.isBlank()) ? targetIdentityProperty : targetIdentityLabel);
    }

    /**
     * {@code init: { flag: <field> }} (issue #8683): {@code relationshipInitFlag} names the target's
     * {@code single:} boolean, so a create defaults the FK to the row holding it - read when the record
     * is created, never a column DEFAULT, which can only be a fixed id. The parser checked a same-model
     * target; a resolved cross-model one ({@code target} non-null) is checked here against its owner
     * model's {@code singleFlags}, and an unresolved one (the unit-test convention fallback) is taken
     * as written.
     */
    private static void putInitFlag(Map<String, Object> p, RelationIntent relation, CrossModelSupport.TargetInfo target) {
        if (relation.getInitFlag() == null) {
            return;
        }
        String flag = IntentNaming.pascalCase(relation.getInitFlag());
        if (target != null && target.resolved() && target.singleFlags() != null) {
            String per = target.singleFlags()
                               .get(flag);
            if (per == null) {
                throw new IntentValidationException(java.util.List.of("relation [" + relation.getName() + "] init flag ["
                        + relation.getInitFlag() + "] is not a single: boolean of [" + relation.getTo() + "] in its owner model"));
            }
            if (!per.isEmpty()) {
                throw new IntentValidationException(java.util.List.of("relation [" + relation.getName() + "] init flag ["
                        + relation.getInitFlag() + "] of [" + relation.getTo() + "] is scoped per [" + per
                        + "] - a per-scope holder cannot be a default yet; use a fleet-wide single: flag"));
            }
        }
        p.put("relationshipInitFlag", flag);
    }

    /**
     * {@code init: { from: <to-one>, valueFrom: <its to-one> }} (issue #9305): a create defaults the FK
     * to the value the record {@code relationshipInitFrom} points at holds in
     * {@code relationshipInitValueFrom} - read when the record is created, never a column DEFAULT. The
     * parser checked both relations.
     */
    private static void putInitFrom(Map<String, Object> p, RelationIntent relation) {
        if (relation.getInitFrom() != null) {
            p.put("relationshipInitFrom", IntentNaming.pascalCase(relation.getInitFrom()));
            p.put("relationshipInitValueFrom", IntentNaming.pascalCase(relation.getInitValueFrom()));
        }
    }

    /**
     * Emit the standard-surface owner attributes for a relation that declares {@code owner: true}
     * (#8499): the generated controller narrows its list, count and search to the caller's own rows on
     * {@code ?mine=true}, and the manage list offers the All / Mine toggle. {@code relationshipOwner}
     * plus the {@code relationshipIdentityProperty} {@link #putPersonal} emits too - the same target's
     * identity field, so a relation carrying both keys carries one value. A resolved cross-model target
     * without an identity fails loudly; an unresolved one (the unit-test convention fallback) is
     * skipped.
     */
    private static void putOwner(Map<String, Object> p, RelationIntent relation, String targetIdentityProperty, boolean resolved) {
        if (!relation.isOwner()) {
            return;
        }
        if (targetIdentityProperty == null || targetIdentityProperty.isBlank()) {
            if (resolved) {
                throw new IntentValidationException(java.util.List.of("relation [" + relation.getName()
                        + "] declares owner but its target [" + relation.getTo() + "] declares no identity"));
            }
            return;
        }
        p.put("relationshipOwner", "true");
        p.put("relationshipIdentityProperty", targetIdentityProperty);
    }

    /**
     * Emit the see-only marker on the composition edge a child inherits its personal scope through
     * ({@code personalReadOnly: true} without {@code personal: true} - dirigible #7340). The parent's
     * own personal surface stays writable; the child's generated {@code MyController} refuses every
     * write with 403 and its personal pages render no write affordance. Only the entity's OWNING
     * composition carries it - a later composition is emitted as a plain association, which is exactly
     * what the {@code composition} flag here says, and the parser refuses the key on any other edge.
     *
     * @param p the FK property being emitted
     * @param relation the relation
     * @param composition whether this relation is the entity's owning composition edge
     */
    private static void putInheritedPersonalReadOnly(Map<String, Object> p, RelationIntent relation, boolean composition) {
        if (composition && relation.isPersonalReadOnly() && !relation.isPersonal()) {
            p.put("relationshipPersonalReadOnly", "true");
        }
    }

    /**
     * Emit the partner-owner attributes for a relation that declares {@code partner: true} - the exact
     * mirror of {@link #putPersonal} for the external Partner shell. The generated partner REST
     * controller scopes reads by this FK against the logged-in partner's identity record and forces it
     * on writes; the partner perspective registers on {@code application-partner-perspectives}. Reuses
     * the target's {@code identity} field (Customer / Supplier carry {@code email}).
     */
    private static void putPartner(Map<String, Object> p, RelationIntent relation, String targetIdentityProperty,
            String targetIdentityLabel, boolean resolved) {
        if (!relation.isPartner()) {
            return;
        }
        if (targetIdentityProperty == null || targetIdentityProperty.isBlank()) {
            if (resolved) {
                throw new IntentValidationException(java.util.List.of("relation [" + relation.getName()
                        + "] declares partner but its target [" + relation.getTo() + "] declares no identity"));
            }
            return;
        }
        p.put("relationshipPartner", "true");
        p.put("relationshipPartnerIdentityProperty", targetIdentityProperty);
        p.put("relationshipPartnerIdentityLabel",
                (targetIdentityLabel == null || targetIdentityLabel.isBlank()) ? targetIdentityProperty : targetIdentityLabel);
    }

    /**
     * YAML integers arrive as Long/Double - render {@code 1} not {@code 1.0} for whole numbers. The
     * whole number is rendered through {@link BigDecimal} rather than a {@code long} cast, so an
     * authored magnitude beyond the long range renders as its own digits instead of silently
     * saturating.
     */
    private static String stripTrailingZero(Number value) {
        double d = value.doubleValue();
        return d == Math.rint(d) && !Double.isInfinite(d) ? BigDecimal.valueOf(d)
                                                                      .toBigInteger()
                                                                      .toString()
                : String.valueOf(d);
    }

    /**
     * The entity's business keys, resolved to the physical columns they constrain - composite, or one
     * to-one relation's foreign-key column ("one shop per company", #9306).
     *
     * <p>
     * A name is either an own field or an own to-one relation, and both take the same column form -
     * {@code <ENTITY>_<NAME>} - so the two need no distinction here; the parser has already rejected
     * anything with no column on this entity. The constraint is named
     * {@code <Entity>_<Field1>_<Field2>}, the same descriptive concatenation the foreign keys use, so a
     * regenerated model produces the identical name and the schema layer sees no change. That name is
     * also the only handle the database gives back on a violation, which is how the generated
     * controller finds the authored message again.
     *
     * @param entity the entity
     * @param model the parsed intent, for the imports whose {@code duplicateKey} becomes a key here
     * @return one map per declared key: its constraint name, its columns in order, and its message
     */
    private static List<Map<String, Object>> buildUniqueConstraints(EntityIntent entity, IntentModel model) {
        List<Map<String, Object>> constraints = new ArrayList<>();
        Set<Set<String>> declared = new HashSet<>();
        for (UniqueIntent unique : entity.getUnique()) {
            List<String> names = unique.getFields();
            if (names.isEmpty()) {
                continue; // reported by the parser
            }
            declared.add(keyOf(names));
            constraints.add(uniqueConstraint(entity, names, unique.getMessage()));
        }
        // An import's `duplicateKey` is a uniqueness requirement on its target. Without a database
        // constraint the generated import's check-then-insert races a concurrent upload of the same
        // file and stores every row twice (#8190), so the key the author already declared becomes a
        // unique index the database enforces. Deduped against a hand-authored `unique:` and against
        // another import of the same entity carrying the same key (two imports into one table commonly
        // share it).
        for (ImportIntent declaredImport : model.getImports()) {
            if (!entity.getName()
                       .equals(declaredImport.getInto())) {
                continue;
            }
            List<String> names = declaredImport.getDuplicateKey();
            if (names.isEmpty()) {
                continue; // an import without a duplicate key does not dedupe, so nothing to enforce
            }
            if (declared.add(keyOf(names))) {
                constraints.add(uniqueConstraint(entity, names, null));
            }
        }
        // A partitioned document number is unique per partition (see propertyMap): the key the author
        // means is (partition, number), synthesized here unless the author already spelled it out - in
        // either column order, so a hand-written key is never doubled.
        for (FieldIntent field : entity.getFields()) {
            if (!isPartitionedNumber(field)) {
                continue;
            }
            List<String> names = new ArrayList<>(field.getNumber()
                                                      .getPer());
            names.add(field.getName());
            if (declared.add(keyOf(names))) {
                constraints.add(uniqueConstraint(entity, names, null));
            }
        }
        return constraints;
    }

    /** A {@code number:} field whose series is partitioned by a to-one ({@code per:}). */
    private static boolean isPartitionedNumber(FieldIntent field) {
        return field.getNumber() != null && !field.getNumber()
                                                  .getPer()
                                                  .isEmpty();
    }

    /**
     * The identity of a key - its member names, order-insensitive and in the property's canonical case.
     */
    private static Set<String> keyOf(List<String> names) {
        Set<String> key = new HashSet<>();
        for (String name : names) {
            key.add(IntentNaming.pascalCase(name));
        }
        return key;
    }

    /**
     * One composite key over the given fields / to-one relations, in the authored order.
     *
     * @param entity the entity
     * @param names the member names (a field or a to-one relation each)
     * @param message the authored violation message, or {@code null} for the default
     * @return the constraint map the schema and REST templates consume
     */
    private static Map<String, Object> uniqueConstraint(EntityIntent entity, List<String> names, String message) {
        List<Map<String, Object>> columns = new ArrayList<>(names.size());
        StringBuilder constraintName = new StringBuilder(entity.getName());
        for (String name : names) {
            Map<String, Object> column = new LinkedHashMap<>();
            column.put("name", IntentNaming.upperSnake(entity.getName()) + "_" + IntentNaming.upperSnake(name));
            columns.add(column);
            constraintName.append('_')
                          .append(IntentNaming.pascalCase(name));
        }
        Map<String, Object> constraint = new LinkedHashMap<>();
        constraint.put("name", constraintName.toString());
        constraint.put("columns", columns);
        // The PROPERTY names, for the .edm twin: the modeler declares a key over properties (so a
        // later dataName change follows it), and resolves them to columns when it rebuilds the
        // .model. The columns above are what the schema template emits.
        constraint.put("properties", names.stream()
                                          .map(IntentNaming::pascalCase)
                                          .collect(Collectors.joining(",")));
        constraint.put("columnsCsv", columns.stream()
                                            .map(column -> String.valueOf(column.get("name")))
                                            .collect(Collectors.joining(",")));
        constraint.put("message", notBlank(message) ? message
                : "A " + IntentNaming.humanize(entity.getName())
                                     .toLowerCase(Locale.ROOT)
                        + " with the same " + humanizeJoin(names) + " already exists");
        return constraint;
    }

    /** {@code [tenant, application]} → {@code "tenant and application"}, for a default message. */
    private static String humanizeJoin(List<String> names) {
        List<String> humanized = new ArrayList<>(names.size());
        for (String name : names) {
            humanized.add(IntentNaming.humanize(name)
                                      .toLowerCase(Locale.ROOT));
        }
        if (humanized.size() == 1) {
            return humanized.get(0);
        }
        return String.join(", ", humanized.subList(0, humanized.size() - 1)) + " and " + humanized.get(humanized.size() - 1);
    }

    /**
     * The code a caller confirms a warning by (#9126), from the check's key ({@link CheckKeys}):
     * {@code <Entity>_<key>} for an authored {@code id:} or a key naming what the check is about
     * (#9492) - so adding, removing or reordering the entity's checks leaves it alone - and
     * {@code <Entity>.<kind>.<index>} for a positional key {@code <kind>_<index>}, whether derived or
     * pinned by an optional-uses strip.
     */
    private static String warningCode(EntityIntent entity, String kind, String id) {
        String positionalPrefix = kind + "_";
        if (id.startsWith(positionalPrefix) && id.length() > positionalPrefix.length() && id.substring(positionalPrefix.length())
                                                                                            .chars()
                                                                                            .allMatch(Character::isDigit)) {
            return entity.getName() + "." + kind + "." + id.substring(positionalPrefix.length());
        }
        return entity.getName() + "_" + id;
    }

    /**
     * The entity's {@code checks} as template-ready maps: {@code exactlyOne} carries the PascalCased
     * own fields; the document-level kinds additionally carry the resolved items entity, the items'
     * back-reference FK property, and the EntityStatus gate property - everything the DAO/REST
     * templates need without re-deriving model structure.
     */
    private static List<Map<String, Object>> buildChecks(EntityIntent entity, List<EntityIntent> entities, List<AggregateIntent> aggregates,
            Map<String, EntityIntent> byName, Map<String, String> compositionParents, NotificationSupport.CrossModelLookup crossModel,
            Set<Integer> systemTargets, Set<String> usesAliases) {
        List<Map<String, Object>> checkMaps = new ArrayList<>();
        if (entity.getChecks() == null) {
            return checkMaps;
        }
        // The messages' translation keys (#7611): the catalog entry the generated en-US catalog writes
        // each under and the language catalogs translate it under - the authored `id:`, else what the
        // check is about, else its kind and position in the entity's list (#9492).
        List<CheckKeys.Shape> shapes = new ArrayList<>();
        for (org.eclipse.dirigible.components.intent.model.CheckIntent check : entity.getChecks()) {
            shapes.add(new CheckKeys.Shape(check.getId(), check.getKind(), CheckKeys.subject(check)));
        }
        List<String> messageKeys = CheckKeys.keys(shapes);
        int index = -1;
        for (org.eclipse.dirigible.components.intent.model.CheckIntent check : entity.getChecks()) {
            index++;
            Map<String, Object> checkMap = new LinkedHashMap<>();
            checkMap.put("kind", check.getKind());
            checkMap.put("message", check.getMessage() == null ? "Validation failed" : check.getMessage());
            checkMap.put("messageKey", entity.getName() + "_" + messageKeys.get(index));
            // The record's values the message names (#8665), filled in after translation like {count}.
            List<Map<String, Object>> messageParams =
                    CheckMessageParams.params(entity, byName, compositionParents, crossModel, check.getMessage());
            if (!messageParams.isEmpty()) {
                checkMap.put("messageParams", messageParams);
            }
            if (check.isWarning()) {
                // The soft tier (#7466): the check is asked of the person writing instead of refusing
                // the write. The code is what a caller echoes back to confirm it.
                checkMap.put("severity", "warn");
                checkMap.put("code", warningCode(entity, check.getKind(), messageKeys.get(index)));
            }
            if ("duplicate".equals(check.getKind())) {
                // Another record already carrying the same values (#7466) - a warning, never a
                // refusal: that is `unique:`. Each field is an own field or a to-one (compared by FK).
                // With a status gate it is the refusal of the move into that status while another row
                // with the same values holds one of `among` (#7750) - the repository's, like every
                // other gated check.
                if (check.getFields() == null || check.getFields()
                                                      .isEmpty()) {
                    continue; // the parser already reported it
                }
                if (check.getStatus() != null) {
                    RelationIntent gate = entityStatusRelation(entity);
                    if (gate == null || check.getAmong() == null || check.getAmong()
                                                                         .isEmpty()) {
                        continue; // the parser already reported it
                    }
                    checkMap.put("status", String.valueOf(check.getStatus()));
                    checkMap.put("statusProperty", IntentNaming.pascalCase(gate.getName()));
                    checkMap.put("among", check.getAmong()
                                               .stream()
                                               .map(String::valueOf)
                                               .toList());
                }
                checkMap.put("fields", check.getFields()
                                            .stream()
                                            .map(IntentNaming::pascalCase)
                                            .toList());
                // A text member is compared ignoring case and surrounding spaces (#7524): the rule is
                // "the same name typed again", which differs in case or a trailing space far more often
                // than byte for byte - and a false positive only costs a confirmation.
                checkMap.put("normalizedFields", check.getFields()
                                                      .stream()
                                                      .filter(field -> isTextType(fieldOf(entity, field)))
                                                      .map(IntentNaming::pascalCase)
                                                      .toList());
                // The values of the one text field that repeat nothing (#9195): a shared placeholder.
                if (check.getExcept() != null && !check.getExcept()
                                                       .isEmpty()) {
                    checkMap.put("except", check.getExcept()
                                                .stream()
                                                .map(value -> String.valueOf(value)
                                                                    .trim())
                                                .toList());
                }
                // `{match}` in the message names the record collided with: its label, or its id.
                String label = IntentEntities.namedLabelOf(entity);
                FieldIntent pk = IntentEntities.primaryKeyOf(entity);
                if (!label.isEmpty() || pk != null) {
                    checkMap.put("matchProperty", label.isEmpty() ? IntentNaming.pascalCase(pk.getName()) : label);
                }
                if (check.getMessage() == null || check.getMessage()
                                                       .isBlank()) {
                    checkMap.put("message", "Another " + IntentNaming.humanize(entity.getName()) + " with the same "
                            + String.join(", ", check.getFields()
                                                     .stream()
                                                     .map(IntentNaming::humanize)
                                                     .toList())
                            + " already exists");
                }
                checkMaps.add(checkMap);
                continue;
            }
            if ("itemsCompare".equals(check.getKind())) {
                // Every LINE compared with a literal (#7466), reported once per document save for all
                // the lines that break it. The literal is rendered exactly as a literal `compare`'s,
                // typed by the item field it is compared with.
                EntityIntent items = IntentEntities.documentItemsChild(entity.getName(), entities);
                String comparison = compareOperator(check.getOp());
                FieldIntent itemField = items == null ? null : fieldOf(items, check.getField());
                if (itemField == null || comparison == null || check.getValue() == null) {
                    continue; // the parser already reported it
                }
                CheckSupport.CompareLiteral literal = CheckSupport.compareLiteral(itemField.getType(), check.getValue());
                if (!literal.valid()) {
                    continue; // the parser already reported it
                }
                checkMap.put("itemsEntity", items.getName());
                checkMap.put("itemsFk", IntentEntities.itemsBackReference(items, entity.getName()));
                checkMap.put("field", IntentNaming.pascalCase(check.getField()));
                checkMap.put("op", comparison);
                checkMap.put("value", literal.reading());
                checkMap.put("numeric", isNumericType(itemField.getType()) ? "true" : "false");
                if (check.getMessage() == null || check.getMessage()
                                                       .isBlank()) {
                    // `{count}` is the one placeholder the generated check fills: how many lines break it.
                    checkMap.put("message", "{count} line(s) where " + IntentNaming.humanize(check.getField()) + " is not "
                            + compareWords(check.getOp()) + " " + check.getValue());
                }
                checkMaps.add(checkMap);
                continue;
            }
            if ("guard".equals(check.getKind())) {
                // Aggregate guard: recompute the named aggregate's keyed sum from THIS entity's store
                // (the aggregate's `of` must be this entity - v1 self-referential) and block a write
                // whose post-state would drop the sum below `minimum`. Race-free: recomputed from the
                // source rows, not the async-maintained target.
                AggregateIntent agg = null;
                if (aggregates != null) {
                    for (AggregateIntent a : aggregates) {
                        if (a.getName() != null && a.getName()
                                                    .equals(check.getAggregate())) {
                            agg = a;
                            break;
                        }
                    }
                }
                if (agg == null || agg.getOf() == null || !agg.getOf()
                                                              .equals(entity.getName())
                        || agg.getSum() == null || agg.getBy()
                                                      .isEmpty()) {
                    continue; // unresolved / not self-referential / no sum - skip (v1 scope)
                }
                List<Map<String, String>> keys = new ArrayList<>();
                for (String key : agg.getBy()) {
                    Map<String, String> pair = new LinkedHashMap<>();
                    pair.put("key", IntentNaming.pascalCase(key));
                    keys.add(pair);
                }
                checkMap.put("keys", keys);
                // The guard names the aggregate it protects, so the skip it logs for a row belonging to
                // no key-tuple can be traced back to a declaration (#7180).
                checkMap.put("aggregate", check.getAggregate());
                checkMap.put("sumField", IntentNaming.pascalCase(agg.getSum()));
                FieldIntent guardPk = primaryKeyOf(entity);
                checkMap.put("pk", guardPk == null ? "Id" : IntentNaming.pascalCase(guardPk.getName()));
                checkMap.put("minimum", check.getMinimum() == null ? "0"
                        : check.getMinimum()
                               .toPlainString());
                checkMap.put("enabledBy", check.getEnabledBy() == null ? "" : check.getEnabledBy());
                // What a violation DOES. block (the default) throws; task stamps the boolean marker so
                // the entity's process decision can route to a hold step; reject forces the
                // EntityStatus FK. Both non-blocking outcomes still persist the row.
                String outcome = check.getOutcome() == null || check.getOutcome()
                                                                    .isBlank() ? "block"
                                                                            : check.getOutcome()
                                                                                   .trim()
                                                                                   .toLowerCase(java.util.Locale.ROOT);
                checkMap.put("outcome", outcome);
                if ("task".equals(outcome)) {
                    if (check.getMarker() == null) {
                        continue; // parser-rejected: nothing to stamp, so emit no guard at all
                    }
                    checkMap.put("marker", IntentNaming.pascalCase(check.getMarker()));
                }
                if ("reject".equals(outcome)) {
                    RelationIntent guardStatus = entityStatusRelation(entity);
                    if (guardStatus == null || check.getSetStatus() == null) {
                        continue; // parser-rejected: nowhere to write the status
                    }
                    checkMap.put("statusProperty", IntentNaming.pascalCase(guardStatus.getName()));
                    checkMap.put("statusValue", String.valueOf(check.getSetStatus()));
                }
                checkMaps.add(checkMap);
                continue;
            }
            if ("requiredWhen".equals(check.getKind())) {
                // A conditionally required value (#7094): the value as a null-guarded expression and the
                // condition as typed terms - each the record's own property, or a one-hop Relation.field
                // (#7495: the customer's registration number is required when the CUSTOMER is a
                // business), in which case the hops the reader must load ride along. Both go through ONE
                // walker, so a hop the value and the condition share is loaded once. Resolving the paths
                // HERE is what lets the check reach an entity owned by another model: the .model twin
                // cannot re-derive the owner's generation folder, but the relation's `model:` alias
                // travels with the hop.
                ResolvePathSupport.Walker walker = ResolvePathSupport.walker(entity, byName, compositionParents, crossModel);
                ResolvePathSupport.Path path = walker.resolve(check.getField());
                if (!path.resolved()) {
                    continue; // the parser already reported it
                }
                checkMap.put("valueExpression", path.expression());
                checkMap.put("label", path.label());
                if (!check.getField()
                          .contains(".")) {
                    // The record's own property (#8597): its refusal names it, so a form marks the field.
                    checkMap.put("field", IntentNaming.pascalCase(check.getField()));
                }
                List<Map<String, Object>> when = CheckSupport.conditionTerms(entity, byName, walker, check.getWhen());
                if (when == null && check.getWhenAnyItem() == null) {
                    continue; // the parser already reported it
                }
                if (when != null) {
                    checkMap.put("when", when);
                }
                if (check.getWhenAnyItem() != null) {
                    // ...and the condition over the LINES (#7560): the value is required when ANY item
                    // satisfies it. The items are the document's own, resolved the one way every other
                    // document check resolves them, and the terms read off the generated loop's local.
                    EntityIntent items = IntentEntities.documentItemsChild(entity.getName(), entities);
                    List<Map<String, Object>> itemWhen = CheckSupport.itemConditionTerms(items, byName, check.getWhenAnyItem());
                    if (items == null || itemWhen == null) {
                        continue; // the parser already reported it
                    }
                    checkMap.put("itemsEntity", items.getName());
                    checkMap.put("itemsFk", IntentEntities.itemsBackReference(items, entity.getName()));
                    checkMap.put("whenAnyItem", itemWhen);
                }
                List<Map<String, Object>> pathLoads = pathLoadsOf(walker);
                if (!pathLoads.isEmpty()) {
                    checkMap.put("pathLoads", pathLoads);
                }
                // The gate is optional here: without one the rule holds on every user write (the REST
                // surfaces enforce it, like exactlyOne), with one it is enforced by the repository when
                // the record is persisted carrying that status - the moment the value is finally needed.
                // A condition naming a status a button or a workflow step writes gates the rule on it
                // (#7595): those writers never reach the controllers, so ungated it would never run
                // at the moment it is about.
                Integer gateStatus = CheckSupport.effectiveGate(entity, check, systemTargets);
                if (gateStatus != null) {
                    RelationIntent gate = entityStatusRelation(entity);
                    if (gate == null) {
                        continue; // the parser already reported it
                    }
                    checkMap.put("status", String.valueOf(gateStatus));
                    checkMap.put("statusProperty", IntentNaming.pascalCase(gate.getName()));
                }
                checkMaps.add(checkMap);
                continue;
            }
            if ("agree".equals(check.getKind())) {
                // A junction row's two relations must point at the same third thing (#7409). Both sides
                // are ONE path each off the record - `<relation>.<onProperty>` - resolved through the
                // shared walker, so the two loads are accumulated once per relation and a cross-model
                // target reads like any other hop. No gate: two relations either agree or they do not,
                // from the first save.
                List<String> relations = check.getRelations();
                if (relations == null || relations.size() != 2 || check.getOnProperty() == null) {
                    continue; // the parser already reported it
                }
                ResolvePathSupport.Walker walker = ResolvePathSupport.walker(entity, byName, compositionParents, crossModel);
                // ...and a side may be the record's OWN to-one carrying the shared target directly
                // (#7631), which the same walker resolves from the bare relation name.
                ResolvePathSupport.Path[] sides =
                        CheckSupport.agreeSides(walker, entity, relations.get(0), relations.get(1), check.getOnProperty());
                ResolvePathSupport.Path left = sides[0];
                ResolvePathSupport.Path right = sides[1];
                if (!left.resolved() || !right.resolved()) {
                    continue; // the parser already reported it
                }
                checkMap.put("leftExpression", left.expression());
                checkMap.put("rightExpression", right.expression());
                checkMap.put("leftLabel", left.label());
                checkMap.put("rightLabel", right.label());
                // A side that is the record's own to-one (#7631) is the field the person changes to
                // satisfy the rule, so the refusal names it and the form marks it (#8911). Two sides one
                // hop away each leave no single field of this record: the banner.
                for (ResolvePathSupport.Path side : sides) {
                    if (isOwnSide(side)) {
                        checkMap.put("field", side.property());
                        break;
                    }
                }
                checkMap.put("whenNull", check.getWhenNull() == null || check.getWhenNull()
                                                                             .isBlank() ? "skip"
                                                                                     : check.getWhenNull()
                                                                                            .trim()
                                                                                            .toLowerCase(java.util.Locale.ROOT));
                List<Map<String, Object>> pathLoads = pathLoadsOf(walker);
                if (!pathLoads.isEmpty()) {
                    checkMap.put("pathLoads", pathLoads);
                }
                // A check with no authored message still has to say something the person who pressed
                // Save can act on, and only the declaration knows what disagreed.
                checkMap.put("message", agreeMessage(check));
                List<Map<String, Object>> crossModelParents = crossModelAgreeParents(entity, check, sides);
                if (!crossModelParents.isEmpty()) {
                    checkMap.put("crossModelParents", crossModelParents);
                }
                checkMaps.add(checkMap);
                continue;
            }
            boolean inverse = "notExists".equals(check.getKind());
            if ("exists".equals(check.getKind()) || inverse) {
                // A row of ANOTHER entity must carry the values the record names (#8338) - or, inverted, a
                // move is refused while one does (#8002, #8623). Each match value is a path off the record
                // through the shared walker - its own property, or one hop loaded by FK as requiredWhen's
                // value is - and the condition reads through the same walker. The target is addressed by
                // its generated repository, resolved like a cross-model hop.
                java.util.Map<String, String> authoredMatch = check.getMatch() == null ? java.util.Map.of() : check.getMatch();
                if (check.getEntity() == null || (!inverse && authoredMatch.isEmpty()) || (inverse && check.getStatus() == null)) {
                    continue; // the parser already reported it
                }
                ResolvePathSupport.Walker walker = ResolvePathSupport.walker(entity, byName, compositionParents, crossModel);
                List<Map<String, Object>> match = new ArrayList<>();
                for (Map.Entry<String, String> pair : authoredMatch.entrySet()) {
                    ResolvePathSupport.Path path = walker.resolve(pair.getValue());
                    if (path.resolved()) {
                        Map<String, Object> pairMap = new LinkedHashMap<>();
                        pairMap.put("property", IntentNaming.pascalCase(pair.getKey()));
                        pairMap.put("expression", path.expression());
                        match.add(pairMap);
                    }
                }
                List<Map<String, Object>> when =
                        check.getWhen() == null ? null : CheckSupport.conditionTerms(entity, byName, walker, check.getWhen());
                List<Map<String, Object>> where = inverse ? notExistsWhere(entity, check, byName, walker) : List.of();
                List<Map<String, Object>> having = inverse ? notExistsHaving(check) : List.of();
                if (match.size() != authoredMatch.size() || (check.getWhen() != null && when == null) || where == null || having == null
                        || (inverse && match.isEmpty() && where.isEmpty())) {
                    continue; // the parser already reported it
                }
                checkMap.put("match", match);
                if (!where.isEmpty()) {
                    checkMap.put("where", where);
                }
                if (!having.isEmpty()) {
                    // The rows refuse the move only while an aggregate of them holds (#9106): one
                    // statement computes the count and the sums the terms name.
                    checkMap.put("having", having);
                    checkMap.put("havingSums", having.stream()
                                                     .map(term -> term.get("property"))
                                                     .filter(java.util.Objects::nonNull)
                                                     .distinct()
                                                     .toList());
                }
                checkMap.put("target", existsTarget(entity, check, byName, compositionParents, crossModel, usesAliases));
                if (when != null) {
                    checkMap.put("when", when);
                }
                List<Map<String, Object>> pathLoads = pathLoadsOf(walker);
                if (!pathLoads.isEmpty()) {
                    checkMap.put("pathLoads", pathLoads);
                }
                // The optional gate, as on requiredWhen: no gate = every user write (the controllers), a
                // gate = the repository when the record is persisted carrying that status.
                if (check.getStatus() != null) {
                    RelationIntent gate = entityStatusRelation(entity);
                    if (gate == null) {
                        continue; // the parser already reported it
                    }
                    checkMap.put("status", String.valueOf(check.getStatus()));
                    checkMap.put("statusProperty", IntentNaming.pascalCase(gate.getName()));
                }
                checkMaps.add(checkMap);
                continue;
            }
            if ("forbidWhen".equals(check.getKind())) {
                // The reject-twin of requiredWhen (#7275): the condition compiled to a Java boolean, but
                // now a term may read a value ONE HOP away (`SalesInvoice.Status == PAID`) so a child can
                // refuse a write based on its parent - the hops the reader must load ride along exactly
                // as requiredWhen's value path does. No value expression: the check rejects on the
                // condition alone. The condition is read by requiredWhen's reader, so a to-one term is
                // compared by value there as here (#7509, the #7237 class).
                ResolvePathSupport.Walker walker = ResolvePathSupport.walker(entity, byName, compositionParents, crossModel);
                List<Map<String, Object>> when = CheckSupport.conditionTerms(entity, byName, walker, check.getWhen());
                if (when == null) {
                    continue; // the parser already reported it
                }
                checkMap.put("when", when);
                String field = forbidWhenField(entity, compositionParents, check.getWhen());
                if (field != null) {
                    checkMap.put("field", field);
                }
                List<Map<String, Object>> pathLoads = pathLoadsOf(walker);
                if (!pathLoads.isEmpty()) {
                    checkMap.put("pathLoads", pathLoads);
                }
                // Same optional gate as requiredWhen: no gate = every user write (the controllers), a
                // gate = the repository when the record carries that status.
                if (check.getStatus() != null) {
                    RelationIntent gate = entityStatusRelation(entity);
                    if (gate == null) {
                        continue; // the parser already reported it
                    }
                    checkMap.put("status", String.valueOf(check.getStatus()));
                    checkMap.put("statusProperty", IntentNaming.pascalCase(gate.getName()));
                }
                // The UI half: when every term reads the composition MASTER the detail panel already
                // holds, a descriptor lets the generated view hide the child's Add/edit/delete affordance
                // while the condition holds - the fromStatus (#7068) mechanism, no extra fetch. Absent
                // (a record-local or non-master term), the server 400/ValidationException still holds.
                // A WARNING hides nothing (#7466): the write it asks about stays possible, so the panel
                // must keep offering it - the confirmation is asked when the person saves.
                // The verbs it covers (#7710), only when the author narrowed them: absent = create, update
                // and delete (#7372), so every module that does not scope its rule keeps a byte-identical
                // .model. Canonical order, so the attribute does not churn with the authored order.
                if (check.getVerbs() != null && !(check.coversVerb("create") && check.coversVerb("update") && check.coversVerb("delete"))) {
                    checkMap.put("verbs", java.util.stream.Stream.of("create", "update", "delete")
                                                                 .filter(check::coversVerb)
                                                                 .toList());
                }
                List<Map<String, Object>> masterGuard =
                        check.isWarning() ? null : forbidWhenMasterGuard(entity, byName, compositionParents, check.getWhen());
                if (masterGuard != null) {
                    checkMap.put("masterGuard", masterGuard);
                }
                checkMaps.add(checkMap);
                continue;
            }
            if ("exactlyOne".equals(check.getKind())) {
                checkMap.put("fields", check.getFields()
                                            .stream()
                                            .map(IntentNaming::pascalCase)
                                            .toList());
            } else if ("compare".equals(check.getKind())) {
                // A value of the row compared with a second one (#7095) - another PascalCased property,
                // or a LITERAL rendered as the Java expression the comparison evaluates (#7338). The
                // template also gets the Java comparison operator the compareTo result is tested with and
                // whether the comparison is numeric - a temporal compares through compareTo, a number by
                // value through BigDecimal so a decimal and a long still compare exactly.
                String comparison = compareOperator(check.getOp());
                FieldIntent left = fieldOf(entity, check.getField());
                if (check.getField() == null || comparison == null || left == null) {
                    continue; // the parser already reported it
                }
                if (check.getValue() != null) {
                    CheckSupport.CompareLiteral literal = CheckSupport.compareLiteral(left.getType(), check.getValue());
                    if (!literal.valid()) {
                        continue; // the parser already reported it
                    }
                    checkMap.put("value", literal.reading());
                    checkMap.put("numeric", isNumericType(left.getType()) ? "true" : "false");
                } else if (ResolvePathSupport.isPath(check.getThan())) {
                    // A right-hand side read off ANOTHER record (#8494): a Calc formula over the one to-one
                    // relation its terms walk, local or cross-model, evaluated against that record once
                    // the repository has loaded it - so the comparison sees the source as it stands at
                    // the move. Neutral here: the hop local, the formula and the left field's scale (the
                    // value the column could hold); the template layer renders the Java.
                    CheckSupport.HopFormula formula = CheckSupport.hopFormula(check.getThan());
                    ResolvePathSupport.Walker walker = ResolvePathSupport.walker(entity, byName, compositionParents, crossModel);
                    String owner = null;
                    for (String term : formula.fields()) {
                        ResolvePathSupport.Path path = walker.resolve(formula.relation() + "." + term);
                        owner = path.resolved() ? path.owner() : null;
                        if (owner == null) {
                            break;
                        }
                    }
                    if (owner == null || check.getStatus() == null) {
                        continue; // the parser already reported it
                    }
                    checkMap.put("thanFormula", formula.formula());
                    checkMap.put("thanOwner", owner);
                    checkMap.put("thanScale",
                            left.getScale() != null ? String.valueOf(left.getScale())
                                    : CheckSupport.DECIMAL_TYPES.contains(left.getType()
                                                                              .trim()
                                                                              .toLowerCase(java.util.Locale.ROOT)) ? "2" : "0");
                    checkMap.put("pathLoads", pathLoadsOf(walker));
                    checkMap.put("numeric", "true");
                } else {
                    Boolean numeric = isNumericCompare(entity, check);
                    if (check.getThan() == null || numeric == null) {
                        continue; // the parser already reported it
                    }
                    checkMap.put("than", IntentNaming.pascalCase(check.getThan()));
                    checkMap.put("numeric", numeric ? "true" : "false");
                }
                checkMap.put("field", IntentNaming.pascalCase(check.getField()));
                checkMap.put("op", comparison);
                // The optional gate, as on requiredWhen: with one, the comparison is the repository's and
                // holds when the record is persisted carrying that status, not on the draft before it.
                if (check.getStatus() != null) {
                    RelationIntent gate = entityStatusRelation(entity);
                    if (gate == null) {
                        continue; // the parser already reported it
                    }
                    checkMap.put("status", String.valueOf(check.getStatus()));
                    checkMap.put("statusProperty", IntentNaming.pascalCase(gate.getName()));
                }
            } else {
                // The document's LINES - the shared resolution, so the guard counts the rows the
                // document layout renders. Scanning for "some composition child" made a multi-child
                // document (an invoice also owns allocations, promotions and printed snapshots) bind
                // to whichever child the hash order yielded (#7027).
                EntityIntent items = IntentEntities.documentItemsChild(entity.getName(), entities);
                if (items == null) {
                    continue; // the parser already reported it
                }
                String itemsFk = IntentEntities.itemsBackReference(items, entity.getName());
                checkMap.put("itemsEntity", items.getName());
                checkMap.put("itemsFk", itemsFk);
                checkMap.put("status", String.valueOf(check.getStatus()));
                RelationIntent status = entityStatusRelation(entity);
                if (status == null) {
                    continue; // the parser already reported it
                }
                checkMap.put("statusProperty", IntentNaming.pascalCase(status.getName()));
                if ("itemsSumEqual".equals(check.getKind())) {
                    checkMap.put("overA", IntentNaming.pascalCase(check.getOver()
                                                                       .get(0)));
                    checkMap.put("overB", IntentNaming.pascalCase(check.getOver()
                                                                       .get(1)));
                } else {
                    checkMap.put("count", String.valueOf(check.getCount()));
                }
            }
            checkMaps.add(checkMap);
        }
        return checkMaps;
    }

    /** A comparison operator as the words a default warning message reads it in. */
    private static String compareWords(String op) {
        return switch (op == null ? ""
                : op.trim()
                    .toLowerCase(java.util.Locale.ROOT)) {
            case "gt" -> "greater than";
            case "ge" -> "at least";
            case "lt" -> "less than";
            case "le" -> "at most";
            case "eq" -> "equal to";
            default -> "different from";
        };
    }

    /** The Java comparison the {@code compareTo} result is tested with, or null for an unknown op. */
    private static String compareOperator(String op) {
        if (op == null) {
            return null;
        }
        return switch (op.trim()
                         .toLowerCase(java.util.Locale.ROOT)) {
            case "ge" -> ">=";
            case "gt" -> ">";
            case "le" -> "<=";
            case "lt" -> "<";
            case "eq" -> "==";
            case "ne" -> "!=";
            default -> null;
        };
    }

    /**
     * Whether a {@code compare} check's two fields are numbers (rather than temporals), or null when
     * either field or its type does not resolve - the parser has already reported that.
     */
    private static Boolean isNumericCompare(EntityIntent entity, org.eclipse.dirigible.components.intent.model.CheckIntent check) {
        FieldIntent left = fieldOf(entity, check.getField());
        FieldIntent right = fieldOf(entity, check.getThan());
        if (left == null || right == null) {
            return null;
        }
        boolean leftNumeric = isNumericType(left.getType());
        if (leftNumeric != isNumericType(right.getType())) {
            return null;
        }
        return leftNumeric;
    }

    private static boolean isNumericType(String type) {
        return type != null && NUMERIC_FIELD_TYPES.contains(type.trim()
                                                                .toLowerCase(java.util.Locale.ROOT));
    }

    private static boolean isTextType(FieldIntent field) {
        if (field == null || field.getType() == null) {
            return false;
        }
        String type = field.getType()
                           .trim()
                           .toLowerCase(java.util.Locale.ROOT);
        return "string".equals(type) || "text".equals(type);
    }

    /**
     * The integral Java class of the entity's named field ({@link IntentEntities#integralJavaClass}),
     * or "".
     */
    private static String integralFieldClass(EntityIntent entity, String name) {
        FieldIntent field = fieldOf(entity, name);
        return field == null ? "" : IntentEntities.integralJavaClass(IntentEntities.sqlType(field.getType()));
    }

    /**
     * Puts a value only when it is not empty, so a descriptor that does not need the key stays
     * unchanged.
     */
    private static void putIfPresent(Map<String, Object> target, String key, String value) {
        if (!value.isEmpty()) {
            target.put(key, value);
        }
    }

    private static FieldIntent fieldOf(EntityIntent entity, String name) {
        if (name == null || entity.getFields() == null) {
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
     * The {@code where:} terms of a {@code notExists} check (#8002, #8623) as the criteria the
     * generated count applies to the TARGET's rows: each names the {@code method} of the store's
     * {@code Criteria} and the target {@code property}, and carries either the Java of a literal
     * ({@code valueJava}, typed by a local target's declared field - a whole number for a relation's
     * key) or the {@code expression} of a path on the record, read through the same walker as the match
     * values. An {@code == null} / {@code != null} carries neither.
     *
     * @return the terms, or {@code null} when one does not read (the parser reported it)
     */
    private static List<Map<String, Object>> notExistsWhere(EntityIntent entity,
            org.eclipse.dirigible.components.intent.model.CheckIntent check, Map<String, EntityIntent> byName,
            ResolvePathSupport.Walker walker) {
        EntityIntent target = check.getModel() == null || check.getModel()
                                                               .isBlank() ? byName.get(check.getEntity()) : null;
        List<Map<String, Object>> terms = new ArrayList<>();
        for (String authored : CheckSupport.terms(check.getWhere())) {
            CheckSupport.TargetTerm parsed = CheckSupport.targetTerm(authored);
            if (parsed == null) {
                return null;
            }
            FieldIntent field = target == null ? null : CheckSupport.field(target, parsed.property());
            String type = field == null ? null : CheckSupport.guardType(field.getType());
            Map<String, Object> term = new LinkedHashMap<>();
            term.put("property", IntentNaming.pascalCase(parsed.property()));
            String operand = parsed.operands()
                                   .get(0);
            if (CheckSupport.IN.equals(parsed.op())) {
                List<String> values = new ArrayList<>();
                for (String value : parsed.operands()) {
                    String java = notExistsLiteral(type, value);
                    if (java == null) {
                        return null;
                    }
                    values.add(java);
                }
                term.put("method", "in");
                term.put("valueJava", "java.util.List.of(" + String.join(", ", values) + ")");
            } else if ("null".equals(operand)) {
                term.put("method", "==".equals(parsed.op()) ? "isNull" : "isNotNull");
            } else {
                term.put("method", switch (parsed.op()) {
                    case "==" -> "eq";
                    case "!=" -> "ne";
                    case ">=" -> "ge";
                    case "<=" -> "le";
                    case ">" -> "gt";
                    default -> "lt";
                });
                if (CheckSupport.isLiteral(operand)) {
                    String java = notExistsLiteral(type, operand);
                    if (java == null) {
                        return null;
                    }
                    term.put("valueJava", java);
                } else {
                    ResolvePathSupport.Path path = walker.resolve(operand);
                    if (!path.resolved()) {
                        return null;
                    }
                    term.put("expression", path.expression());
                }
            }
            terms.add(term);
        }
        return terms;
    }

    /**
     * The {@code having:} terms of a {@code notExists} check (#9106): each the target {@code property}
     * it sums (absent for {@code count(*)}), the Java {@code op} and the number it is compared with.
     *
     * @return the terms, or {@code null} when one does not read (the parser reported it)
     */
    private static List<Map<String, Object>> notExistsHaving(org.eclipse.dirigible.components.intent.model.CheckIntent check) {
        List<Map<String, Object>> terms = new ArrayList<>();
        for (String authored : CheckSupport.terms(check.getHaving())) {
            CheckSupport.HavingTerm parsed = CheckSupport.havingTerm(authored);
            if (parsed == null || !parsed.computed()) {
                return null;
            }
            Map<String, Object> term = new LinkedHashMap<>();
            if (parsed.property() != null) {
                term.put("property", IntentNaming.pascalCase(parsed.property()));
            }
            term.put("op", parsed.op());
            term.put("value", parsed.value());
            terms.add(term);
        }
        return terms;
    }

    /**
     * The Java of a {@code notExists} literal: typed by the local target field it is compared with,
     * else read off its own shape - a whole number as an {@code Integer} (a relation's key, a status
     * seed id), a fraction as a {@code BigDecimal}, a quoted string, a boolean.
     */
    private static String notExistsLiteral(String type, String literal) {
        if (type != null) {
            return CheckSupport.javaLiteral(type, literal);
        }
        if (literal.matches("-?\\d+")) {
            return literal;
        }
        if (literal.matches("-?\\d+\\.\\d+")) {
            return "new java.math.BigDecimal(\"" + literal + "\")";
        }
        if ("true".equals(literal) || "false".equals(literal)) {
            return literal;
        }
        return CheckSupport.javaLiteral("string", literal);
    }

    /**
     * Where an {@code exists} check's target lives (#8338), in the coordinates a path hop carries, so
     * the template layer resolves its generated repository the way it resolves a hop's: this model's
     * own entity, or the {@code uses:} owner's - whose {@code .model} names the perspective and the
     * properties, so a match property the owner does not declare is refused here rather than failing
     * the generated query on every write.
     */
    private static Map<String, Object> existsTarget(EntityIntent entity, org.eclipse.dirigible.components.intent.model.CheckIntent check,
            Map<String, EntityIntent> byName, Map<String, String> compositionParents, NotificationSupport.CrossModelLookup crossModel,
            Set<String> usesAliases) {
        boolean isCrossModel = check.getModel() != null && !check.getModel()
                                                                 .isBlank();
        String perspective;
        if (isCrossModel && !usesAliases.contains(check.getModel())) {
            // A notExists target in a model this one does not use (#8623) - typically one that uses THIS
            // model, so neither its .model nor its classes can be referenced: its rows are counted by
            // model and entity name at runtime, and a model that is not deployed holds none.
            Map<String, Object> target = new LinkedHashMap<>();
            target.put("entity", check.getEntity());
            target.put("lateBound", true);
            target.put("targetModel", check.getModel());
            return target;
        }
        if (isCrossModel) {
            RelationIntent relation = new RelationIntent();
            relation.setTo(check.getEntity());
            relation.setModel(check.getModel());
            NotificationSupport.CrossModelTarget owner = crossModel.resolve(relation);
            perspective = owner == null || owner.perspectiveName() == null ? check.getEntity() : owner.perspectiveName();
            if (owner != null && owner.propertyNames() != null) {
                java.util.Set<String> named = new java.util.LinkedHashSet<>();
                if (check.getMatch() != null) {
                    named.addAll(check.getMatch()
                                      .keySet());
                }
                for (String term : CheckSupport.terms(check.getWhere())) {
                    CheckSupport.TargetTerm parsed = CheckSupport.targetTerm(term);
                    if (parsed != null) {
                        named.add(parsed.property());
                    }
                }
                for (String term : CheckSupport.terms(check.getHaving())) {
                    CheckSupport.HavingTerm parsed = CheckSupport.havingTerm(term);
                    if (parsed != null && parsed.property() != null) {
                        named.add(parsed.property());
                    }
                }
                List<String> missing = named.stream()
                                            .map(IntentNaming::pascalCase)
                                            .filter(property -> !owner.propertyNames()
                                                                      .contains(property))
                                            .toList();
                if (!missing.isEmpty()) {
                    throw new IntentValidationException(List.of("entity [" + entity.getName() + "] check [" + check.getKind() + "] reads "
                            + missing + ", which [" + check.getModel() + ":" + check.getEntity() + "] does not declare"));
                }
            }
        } else {
            perspective = IntentEntities.resolvePerspective(check.getEntity(), compositionParents,
                    IntentEntities.settingEntities(byName.values()));
        }
        Map<String, Object> target = new LinkedHashMap<>();
        target.put("entity", check.getEntity());
        target.put("perspective", perspective);
        target.put("crossModel", isCrossModel);
        target.put("targetModel", isCrossModel ? check.getModel() : "");
        return target;
    }

    /**
     * The currency a money field is rounded to ({@code roundTo: Invoice.Currency.rounding}, #8307 /
     * #8327). Each such property carries the authored path ({@code roundTo}) and the null-guarded Java
     * read of the minor units off the last loaded hop ({@code roundToExpression}); the entity carries
     * the hops every path needs, resolved by ONE walker, so the lines' Net, Vat and Total reading the
     * same header's currency load the header and the currency once ({@code roundToLoads}, coordinates
     * only - the generation pass knows the generated classes). A model without the key emits nothing.
     */
    private static void buildRoundTo(EntityIntent entity, Map<String, Object> entityMap, List<Map<String, Object>> properties,
            Map<String, EntityIntent> byName, Map<String, String> compositionParents, NotificationSupport.CrossModelLookup crossModel) {
        ResolvePathSupport.Walker walker = null;
        for (FieldIntent field : entity.getFields()) {
            if (!notBlank(field.getRoundTo())) {
                continue;
            }
            if (walker == null) {
                walker = ResolvePathSupport.walker(entity, byName, compositionParents, crossModel);
            }
            ResolvePathSupport.Path path = walker.resolve(field.getRoundTo()
                                                               .trim());
            if (!path.resolved()) {
                continue; // the parser already reported it
            }
            String propertyName = IntentNaming.pascalCase(field.getName());
            for (Map<String, Object> property : properties) {
                if (propertyName.equals(property.get("name"))) {
                    property.put("roundTo", path.label());
                    property.put("roundToExpression", path.expression());
                }
            }
        }
        if (walker != null && !walker.hops()
                                     .isEmpty()) {
            entityMap.put("roundToLoads", pathLoadsOf(walker));
        }
    }

    /**
     * The dates that follow another date plus a number of days ({@code follows: addDays(Date,
     * Customer.DueDays)}, #9210). Each such property carries the expression in generated names
     * ({@code follows}), the date it follows ({@code followsDate}), the null-guarded Java read of the
     * days ({@code followsDaysExpression}) and, for the form, where the days are - the property holding
     * them ({@code followsDaysProperty}) and the to-one they are read through
     * ({@code followsDaysRelation}, absent for a field of the record itself). The entity carries the
     * records to load for the days ({@code followsLoads}), resolved by one walker, so two dates reading
     * the same customer load it once. A to-one that follows a lookup (#9326) carries
     * {@code followsKind} ({@code longestPrefix}, {@code lookup} or {@code path}) and what the
     * repository and the form read it by - the typed text field ({@code followsInput}), the target
     * field compared with it ({@code followsTargetProperty} and its Java class), the part of the text
     * taken ({@code followsFrom}, {@code followsLength}, as text so the model keeps them whole numbers)
     * - or, for a path, the null-guarded read of the other to-one's target
     * ({@code followsPathExpression}) and where the form reads it. A model without the key emits
     * nothing.
     */
    private static void buildFollows(EntityIntent entity, Map<String, Object> entityMap, List<Map<String, Object>> properties,
            Map<String, EntityIntent> byName, Map<String, String> compositionParents, NotificationSupport.CrossModelLookup crossModel) {
        ResolvePathSupport.Walker walker = null;
        for (FieldIntent field : entity.getFields()) {
            FollowsSupport.Follows follows = FollowsSupport.parse(field.getFollows());
            if (follows == null) {
                continue; // absent, or the parser already reported it
            }
            if (walker == null) {
                walker = ResolvePathSupport.walker(entity, byName, compositionParents, crossModel);
            }
            ResolvePathSupport.Path days = walker.resolve(follows.days());
            if (!days.resolved()) {
                continue; // the parser already reported it
            }
            String propertyName = IntentNaming.pascalCase(field.getName());
            String date = IntentNaming.pascalCase(follows.date());
            for (Map<String, Object> property : properties) {
                if (propertyName.equals(property.get("name"))) {
                    property.put("follows", FollowsSupport.ADD_DAYS + "(" + date + ", " + days.label() + ")");
                    property.put("followsKind", FollowsSupport.ADD_DAYS);
                    property.put("followsDate", date);
                    property.put("followsDaysExpression", days.expression());
                    property.put("followsDaysProperty", days.property());
                    if (follows.daysRelation() != null) {
                        property.put("followsDaysRelation", IntentNaming.pascalCase(follows.daysRelation()));
                    }
                }
            }
        }
        for (RelationIntent relation : entity.getRelations()) {
            FollowsSupport.RelationFollows follows = FollowsSupport.parseRelation(relation.getFollows());
            if (follows == null || relation.getName() == null) {
                continue; // absent, or the parser already reported it
            }
            Map<String, Object> property = propertyNamed(properties, IntentNaming.pascalCase(relation.getName()));
            EntityIntent target = byName.get(relation.getTo());
            if (property == null || target == null) {
                continue;
            }
            property.put("followsKind", follows.kind());
            if (FollowsSupport.PATH.equals(follows.kind())) {
                if (walker == null) {
                    walker = ResolvePathSupport.walker(entity, byName, compositionParents, crossModel);
                }
                ResolvePathSupport.Path path = walker.resolve(follows.relation() + "." + follows.through());
                if (!path.resolved()) {
                    property.remove("followsKind");
                    continue; // the parser already reported it
                }
                property.put("follows", path.label());
                property.put("followsPathExpression", path.expression());
                property.put("followsPathRelation", IntentNaming.pascalCase(follows.relation()));
                property.put("followsPathProperty", path.property());
                putFollowsWriter(property, relation);
                continue;
            }
            FieldIntent compared = target.getFields()
                                         .stream()
                                         .filter(field -> follows.targetField()
                                                                 .equalsIgnoreCase(field.getName()))
                                         .findFirst()
                                         .orElse(null);
            if (compared == null) {
                property.remove("followsKind");
                continue; // the parser already reported it
            }
            property.put("follows",
                    FollowsSupport.LONGEST_PREFIX.equals(follows.kind())
                            ? FollowsSupport.LONGEST_PREFIX + "(" + IntentNaming.pascalCase(follows.input()) + ")"
                            : FollowsSupport.LOOKUP + "(" + IntentNaming.pascalCase(follows.targetField()) + ", "
                                    + (follows.partial()
                                            ? "substring(" + IntentNaming.pascalCase(follows.input()) + ", " + follows.from() + ", "
                                                    + follows.length() + ")"
                                            : IntentNaming.pascalCase(follows.input()))
                                    + ")");
            property.put("followsInput", IntentNaming.pascalCase(follows.input()));
            property.put("followsTargetProperty", IntentNaming.pascalCase(follows.targetField()));
            property.put("followsTargetJavaClass", followsJavaClass(compared.getType()));
            if (follows.partial()) {
                property.put("followsFrom", String.valueOf(follows.from()));
                property.put("followsLength", String.valueOf(follows.length()));
            }
            putFollowsWriter(property, relation);
        }
        if (walker != null && !walker.hops()
                                     .isEmpty()) {
            entityMap.put("followsLoads", pathLoadsOf(walker));
        }
    }

    /**
     * Who writes a following to-one (#9475): {@code followsOtherwise} is the key of the record it takes
     * when what it follows gives none (as text, the model turns a number into a double), and
     * {@code followsDerived} marks a {@code readOnly} one - never a caller's, computed again by the
     * repository on every create and full-row update and shown disabled by the forms.
     */
    private static void putFollowsWriter(Map<String, Object> property, RelationIntent relation) {
        if (relation.getFollowsOtherwise() != null) {
            property.put("followsOtherwise", relation.getFollowsOtherwise());
        }
        if (relation.isReadOnly()) {
            property.put("followsDerived", "true");
        }
    }

    /** The Java type a target field compared by a following to-one holds: a text, or a whole number. */
    private static String followsJavaClass(String type) {
        return switch (type == null ? "" : type.toLowerCase(java.util.Locale.ROOT)) {
            case "integer", "int" -> "Integer";
            case "long" -> "Long";
            default -> "String";
        };
    }

    /**
     * The generated loads a check's resolved paths need, in load order - a prefix always precedes what
     * hangs off it. Shared by {@code requiredWhen} (its value path and its condition's one-hop terms)
     * and {@code forbidWhen} (its condition's), which all read a {@code Relation.field} the reader must
     * fetch first.
     */
    private static List<Map<String, Object>> pathLoadsOf(ResolvePathSupport.Walker walker) {
        List<Map<String, Object>> pathLoads = new ArrayList<>();
        for (ResolvePathSupport.Hop hop : walker.hops()) {
            Map<String, Object> load = new LinkedHashMap<>();
            load.put("local", hop.local());
            load.put("sourceExpression", hop.sourceExpression());
            load.put("entity", hop.entity());
            load.put("perspective", hop.perspective());
            load.put("crossModel", hop.crossModel());
            load.put("targetModel", hop.targetModel());
            pathLoads.add(load);
        }
        return pathLoads;
    }

    /**
     * The one property of the record a {@code forbidWhen} condition is about (#8911): every term reads
     * it - the record's own field or to-one, or one hop through that to-one ({@code Store.Status}) - so
     * changing it is what clears the refusal, and the refusal names it for the form to mark. A
     * condition over two properties names none, and neither does one over the composition master: a
     * line's form cannot move the line to another document.
     *
     * @param entity the entity the check is declared on
     * @param compositionParents each child's composition-master entity name
     * @param when the authored condition, which {@link CheckSupport#conditionTerms} has already read
     *        (so every term parses, and names a property exactly as it is declared)
     * @return the PascalCased property, or {@code null} when the condition has no single one
     */
    private static String forbidWhenField(EntityIntent entity, Map<String, String> compositionParents, Object when) {
        Set<String> properties = new HashSet<>();
        for (String term : CheckSupport.terms(when)) {
            properties.add(CheckSupport.parse(term)
                                       .property()
                                       .split("\\.", -1)[0]);
        }
        if (properties.size() != 1) {
            return null;
        }
        String property = properties.iterator()
                                    .next();
        RelationIntent relation = toOneOf(entity, property);
        if (relation != null && relation.getTo()
                                        .equals(compositionParents.get(entity.getName()))) {
            return null;
        }
        return IntentNaming.pascalCase(property);
    }

    /**
     * The UI descriptor for a {@code forbidWhen} whose every term reads the composition MASTER of this
     * child (#7275): the master-detail panel already holds that record, so the generated view can hide
     * the child's Add/edit/delete affordance while the condition holds, with no extra fetch - the same
     * way {@code fromStatus} (#7068) stops a create-from button offering itself. Returns {@code null}
     * (server-side only) unless the entity IS a composition child and EVERY term is a one-hop
     * {@code <Master>.<field>} over that master - a record-local term is about the row being added, and
     * a term over some other relation names a record the panel does not hold.
     *
     * @param entity the composition child carrying the check
     * @param byName the local entities by name
     * @param compositionParents each child's composition-master entity name
     * @param when the authored condition
     * @return the term descriptors ({@code property}/{@code equal}/{@code value}), or {@code null}
     */
    private static List<Map<String, Object>> forbidWhenMasterGuard(EntityIntent entity, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, Object when) {
        String master = compositionParents.get(entity.getName());
        if (master == null) {
            return null;
        }
        List<Map<String, Object>> terms = new ArrayList<>();
        for (String term : CheckSupport.terms(when)) {
            CheckSupport.Comparison comparison = CheckSupport.parse(term);
            // A null test (#7555) stays server-side: the panel compares the master's values with the
            // authored literal as text, which would read `null` as the four-letter word.
            if (comparison == null || CheckSupport.isNullTest(comparison) || !ResolvePathSupport.isPath(comparison.property())) {
                return null;
            }
            String[] segments = comparison.property()
                                          .split("\\.", -1);
            if (segments.length != 2) {
                return null;
            }
            RelationIntent relation = toOneOf(entity, segments[0]);
            if (relation == null || !master.equals(relation.getTo())) {
                return null;
            }
            Map<String, Object> descriptor = new LinkedHashMap<>();
            descriptor.put("property", IntentNaming.pascalCase(segments[1]));
            descriptor.put("equal", comparison.equal());
            descriptor.put("value", CheckSupport.unquote(comparison.literal()));
            terms.add(descriptor);
        }
        return terms.isEmpty() ? null : terms;
    }

    /**
     * The model form of a {@code visibleWhen} condition (#7502): its terms, ANDed, each rewritten to
     * the model's property name - {@code Status != 1 && Paid == true}. Status names are seed ids by now
     * and the parser has held every term to the {@link CheckSupport#TERM} grammar, so the one scalar
     * carries exactly what the authored condition said and the template layer re-reads it with that
     * grammar.
     *
     * @param when the authored condition, a string or a list
     * @return the condition, one scalar
     */
    private static String visibleWhenCondition(Object when) {
        List<String> terms = new ArrayList<>();
        for (String term : CheckSupport.terms(when)) {
            CheckSupport.Comparison comparison = CheckSupport.parse(term);
            if (comparison != null) {
                terms.add(IntentNaming.pascalCase(comparison.property()) + (comparison.equal() ? " == " : " != ") + comparison.literal());
            }
        }
        return String.join(" && ", terms);
    }

    /** The entity's to-one relation of that name, or {@code null}. */
    private static RelationIntent toOneOf(EntityIntent entity, String name) {
        for (RelationIntent relation : entity.getRelations()) {
            boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
            if (toOne && name != null && name.equals(relation.getName())) {
                return relation;
            }
        }
        return null;
    }

    /**
     * Resolves a cross-model to-one relation's owner facts, so a path walked here can end on an entity
     * another model owns - the same lookup the glue generator hands its walkers, reading the owner's
     * {@code .model} through {@link CrossModelSupport}.
     *
     * @param context the generation context (null in a unit test, which then resolves nothing)
     * @param usesByAlias the declared {@code uses:} entries, by alias
     * @return the lookup
     */
    private static NotificationSupport.CrossModelLookup crossModelLookup(IntentGenerationContext context,
            Map<String, UsesIntent> usesByAlias) {
        if (context == null) {
            return relation -> null;
        }
        return relation -> {
            UsesIntent uses = usesByAlias.get(relation.getModel());
            if (uses == null) {
                return null;
            }
            CrossModelSupport.TargetInfo target = CrossModelSupport.resolve(context, uses, relation.getTo());
            return new NotificationSupport.CrossModelTarget(target.perspectiveName(), uses.resolveProject(), uses.getModel(),
                    target.propertyNames());
        };
    }

    /**
     * Compiles the declarative state machine ({@code lifecycle:}) into the three scalars the generated
     * repository enforces it with: the status property, the legal edges as {@code 1&gt;2} id pairs, and
     * the seeded status names so a rejection reads "cannot move from ISSUED to DRAFT" rather than
     * quoting positional ids at the user. The graph guards the REPOSITORY - the one choke point every
     * status write passes through, whoever writes it - so the {@code init:} status also rides along:
     * with a declared start, a record cannot be CREATED mid-lifecycle either.
     *
     * <p>
     * Scalars, so they reach the {@code .edm} twin as attributes like {@code immutableStatusValues}
     * does; the parser has already rejected an unseeded or self-referencing edge, so what is emitted
     * here is a valid graph.
     */
    /**
     * The processes whose {@code whenDeleted: refuse} guards this entity's REST delete (dirigible
     * #7074): {@code processDeleteGuards} = {@code <Process>:<Process label>} pairs, comma-separated -
     * the controller template reads the row's {@code ProcessIds} stamp for each and answers 409 while
     * that instance is still running. A scalar, so it reaches the {@code .edm} twin as an attribute
     * like {@code immutableStatusValues}. Emitted only when some process refuses; the default
     * ({@code abort}) is a listener under {@code gen/events} and needs nothing on the entity.
     *
     * @param entityMap the entity's model map
     * @param entity the authored entity
     * @param model the whole intent - the processes are declared beside the entities, not on them
     */
    private static void putProcessDeleteGuards(Map<String, Object> entityMap, EntityIntent entity, IntentModel model) {
        List<String> guards = new ArrayList<>();
        for (ProcessIntent process : model.getProcesses()) {
            boolean triggeredByThis = entity.getName() != null && entity.getName()
                                                                        .equals(TriggerSupport.triggerEntity(process));
            if (process.getName() != null && triggeredByThis && ProcessAbortSupport.refusesDelete(process)) {
                guards.add(process.getName() + ":" + IntentNaming.humanize(process.getName()));
            }
        }
        if (!guards.isEmpty()) {
            entityMap.put("processDeleteGuards", String.join(",", guards));
        }
    }

    /**
     * The status column a SYSTEM WRITER owns (dirigible #7339, widened by #7553):
     * {@code workflowStatusProperty} = the {@code function: EntityStatus} FK, emitted when a
     * {@code processes:} step, a capacity roll-up's {@code status:}, or a {@code transitions:} button
     * is what moves it, and {@code workflowStatusInitial} = the status a record may still be CREATED in
     * ({@code init:}).
     *
     * <p>
     * Without it the generated controllers treat that FK as an ordinary writable column, so a plain
     * {@code PUT} carrying {@code "Status": 3} moves a document straight into APPROVED with the whole
     * flow bypassed - no check ran, no task was ever raised, nothing the flow charges was charged, and
     * the document reads approved. A roll-up-owned status has the same hole from the other direction: a
     * PUT can move an untouched account straight to PAID, and a PUT that simply omits the column NULLS
     * it (the ordinary "absent = preserve" rule this guard already gives every other system-owned
     * status). And a {@code transitions:} button's target was, until #7553, left OUT on the reasoning
     * that the button is a user action over the status rather than a flow computing it - which is true
     * of the DECISION to transition, but not of the WRITE: nobody types the target seed id, the button
     * carries it, so a plain PUT of that same value is not a parallel, equally legitimate way to reach
     * it, only a bypass of the button's own {@code from:}/{@code when:} guards. All three writers reach
     * the repository through the targeted {@code updateProperty}/{@code updateProperties} primitives,
     * never through this controller, so refusing the column here costs none of them anything.
     *
     * <p>
     * Derived rather than declared: a model that states which mechanism moves the status has already
     * said who owns it. Scalars, so both reach the {@code .edm} twin as attributes like
     * {@code immutableStatusValues}.
     *
     * @param entityMap the entity's model map
     * @param entity the authored entity
     * @param model the whole intent - the processes/rollups/transitions are declared beside the
     *        entities, not on them
     * @param rollupOwnedStatuses the roll-up-displaced status properties per LOCAL parent entity name
     *        ({@link #displacedStatusProperties(IntentModel, Map)})
     */
    private static void putWorkflowStatus(Map<String, Object> entityMap, EntityIntent entity, IntentModel model,
            Map<String, List<String>> rollupOwnedStatuses) {
        RelationIntent status = entityStatusRelation(entity);
        if (status == null || entity.getName() == null) {
            return;
        }
        boolean ownsColumn = writesStatus(entity, status, model, rollupOwnedStatuses);
        Set<Integer> buttonTargets = transitionTargets(entity, model);
        if (!ownsColumn && buttonTargets.isEmpty()) {
            return;
        }
        entityMap.put("workflowStatusProperty", IntentNaming.pascalCase(status.getName()));
        if (!ownsColumn) {
            // Only buttons move it: what they own is the VALUES they set, not the column. A move to any
            // other status stays an ordinary edit - the model declares no other writer for it, so refusing
            // it would leave that status reachable from nowhere.
            entityMap.put("workflowStatusValues", buttonTargets.stream()
                                                               .map(String::valueOf)
                                                               .collect(Collectors.joining(",")));
        }
        if (status.getInit() != null && status.getInit()
                                              .matches("-?\\d+")) {
            // The one value a create may still carry: the status the record starts in. Anything else is
            // a jump into the middle of the flow, and so is a create that names a status with no start
            // declared at all.
            entityMap.put("workflowStatusInitial", status.getInit());
        }
    }

    /**
     * Whether a declared system writer owns this entity's WHOLE status column: a
     * {@code setRelationField} step of a process THIS entity triggers, a one-hop
     * {@code setRelationField: <relation>.<status>} step of a process another entity triggers, or a
     * capacity roll-up's {@code status:} (the entity is the roll-up's LOCAL parent). A
     * {@code transitions:} button owns only the values it sets ({@link #transitionTargets}). The state
     * machine, {@code lifecycle:}, is unaffected either way - it is enforced in the repository, which
     * every one of these writers still reaches.
     *
     * @param entity the authored entity
     * @param status its {@code function: EntityStatus} relation
     * @param model the whole intent
     * @param rollupOwnedStatuses the roll-up-displaced status properties per LOCAL parent entity name
     *        ({@link #displacedStatusProperties(IntentModel, Map)})
     * @return true when the whole status column is a system writer's to write
     */
    private static boolean writesStatus(EntityIntent entity, RelationIntent status, IntentModel model,
            Map<String, List<String>> rollupOwnedStatuses) {
        String statusProperty = IntentNaming.pascalCase(status.getName());
        for (ProcessIntent process : RowFlowSupport.scopes(model)) {
            if (!entity.getName()
                       .equals(TriggerSupport.triggerEntity(process))) {
                continue;
            }
            for (StepIntent step : process.getSteps()) {
                // A set: map writes the status beside other members of the record (#8042).
                for (String written : SetFieldSupport.relationWrites(step)
                                                     .keySet()) {
                    if (statusProperty.equals(IntentNaming.pascalCase(written.trim()))) {
                        return true;
                    }
                }
            }
        }
        // A step of ANOTHER entity's flow writes it too when it moves this status one hop away (#7934):
        // `setRelationField: order.Status` in an approval request's process owns the order's status.
        for (SetFieldSupport.Setter setter : SetFieldSupport.setters(model)) {
            if (setter.via() != null && entity.getName()
                                              .equals(setter.targetEntity())
                    && setter.relationValue(statusProperty) != null) {
                return true;
            }
        }
        return rollupOwnedStatuses.getOrDefault(entity.getName(), List.of())
                                  .contains(statusProperty);
    }

    /**
     * The status values a {@code transitions:} button targeting this entity sets (#7553). A button
     * carries its target seed id itself, so a plain PUT of that same value is a bypass of the button's
     * own {@code from:}/{@code when:} guards, not a parallel legitimate write. A button owns only the
     * value it sets: a Cancel button says nothing about who moves the record to POSTED.
     *
     * @param entity the authored entity
     * @param model the whole intent
     * @return the target seed ids, ascending; empty when no button targets the entity
     */
    private static Set<Integer> transitionTargets(EntityIntent entity, IntentModel model) {
        Set<Integer> targets = new TreeSet<>();
        for (TransitionIntent transition : model.getTransitions()) {
            if (entity.getName()
                      .equals(transition.getForEntity())
                    && transition.getSetStatus() != null) {
                targets.add(transition.getSetStatus());
            }
        }
        return targets;
    }

    /**
     * The two halves of date-based immutability, each emitted on the entity that DECLARES it.
     *
     * <p>
     * A period register contributes its own shape - the two bounds, the status property and the seed
     * ids that mean closed; a guarded entity contributes the register's name and which of its own dates
     * decides the window. Scalars, like {@code immutableStatusValues}, so both reach the {@code .edm}
     * twin as attributes; joining them into the guard the controller emits is
     * {@code ModelParameterProcessor}'s job, exactly as for a master's inherited lock - it is the pass
     * that already knows every entity's generated package.
     *
     * @param entityMap the entity's model map
     * @param entity the authored entity
     */
    private static void putPeriod(Map<String, Object> entityMap, EntityIntent entity) {
        PeriodIntent period = entity.getPeriod();
        if (period != null) {
            RelationIntent status = entityStatusRelation(entity);
            if (status != null) {
                entityMap.put("periodStartProperty", IntentNaming.pascalCase(period.getStart()));
                entityMap.put("periodEndProperty", IntentNaming.pascalCase(period.getEnd()));
                entityMap.put("periodStatusProperty", IntentNaming.pascalCase(status.getName()));
                entityMap.put("periodClosedValues", statusIds(period.getClosedWhen()));
            }
        }
        PeriodLockIntent lock = entity.getImmutableInPeriod();
        if (lock != null) {
            entityMap.put("periodLockEntity", lock.getPeriod());
            entityMap.put("periodLockDateProperty", IntentNaming.pascalCase(lock.getDate()));
            if (lock.getModel() != null) {
                // A register of another model (#8687), asked at runtime by model + name.
                entityMap.put("periodLockModel", lock.getModel());
            }
        }
    }

    /**
     * The seed ids of a status expression, in authored order, as the comma-separated list templates
     * read.
     */
    private static String statusIds(String expression) {
        List<String> ids = new ArrayList<>();
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("==\\s*(\\d+)")
                                                                 .matcher(expression == null ? "" : expression);
        while (matcher.find()) {
            ids.add(matcher.group(1));
        }
        return String.join(",", ids);
    }

    /**
     * The status stamps ({@code stampOn: { status }}, #7874) the generated repository applies on every
     * write that moves the record INTO a stamped status: {@code statusStamps} lists one {@code {
     * property, statusId, nowExpression }} per stamped field and {@code statusStampProperty} names the
     * status property the moves are read off. Both are absent when no field stamps, so a model without
     * the key generates byte-identically. The status id travels as a string: the parameter graph types
     * every JSON number as a {@code Double}, which would render as {@code 2.0}.
     */
    private static void putStatusStamps(Map<String, Object> entityMap, EntityIntent entity) {
        RelationIntent status = entityStatusRelation(entity);
        if (status == null) {
            return; // the parser already refused a stamp without a status relation
        }
        List<Map<String, Object>> stamps = new ArrayList<>();
        for (FieldIntent field : entity.getFields()) {
            String nowExpression = SetFieldSupport.nowExpression(field.getType());
            if (field.getStampOn() == null || field.getStampOn()
                                                   .getStatus() == null
                    || nowExpression == null) {
                continue;
            }
            Map<String, Object> stamp = new LinkedHashMap<>();
            stamp.put("property", IntentNaming.pascalCase(field.getName()));
            stamp.put("statusId", String.valueOf(field.getStampOn()
                                                      .getStatus()));
            stamp.put("nowExpression", nowExpression);
            stamps.add(stamp);
        }
        if (stamps.isEmpty()) {
            return;
        }
        entityMap.put("statusStampProperty", IntentNaming.pascalCase(status.getName()));
        entityMap.put("statusStamps", stamps);
    }

    /**
     * The single flags ({@code single:}, #8101) the generated repository keeps at one holder per scope:
     * {@code singleFlags} lists one {@code { property, per, refuse, required }} per flagged boolean,
     * {@code per} (the scoping relation's FK property) only when scoped, {@code refuse} only for
     * {@code onConflict: refuse} and {@code required} only for {@code required: true} (#8700). Their
     * refusals are the shared {@code fieldSingleTaken} / {@code fieldSingleTakenInScope} and
     * {@code fieldSingleRequired} sentences, naming the entity, the flag and the scope by their catalog
     * labels. Absent when no field declares one, so a model without the key generates byte-identically.
     */
    private static void putSingleFlags(Map<String, Object> entityMap, EntityIntent entity) {
        List<Map<String, Object>> flags = new ArrayList<>();
        for (FieldIntent field : entity.getFields()) {
            SingleIntent single = field.getSingle();
            if (single == null) {
                continue;
            }
            Map<String, Object> flag = new LinkedHashMap<>();
            flag.put("property", IntentNaming.pascalCase(field.getName()));
            RelationIntent per = single.getPer() == null ? null : CheckSupport.toOne(entity, single.getPer());
            if (per != null) {
                flag.put("per", IntentNaming.pascalCase(per.getName()));
            }
            if (single.isRefuse()) {
                flag.put("refuse", "true");
            }
            if (single.isRequired()) {
                flag.put("required", "true");
            }
            flags.add(flag);
        }
        if (!flags.isEmpty()) {
            entityMap.put("singleFlags", flags);
        }
    }

    private static void putLifecycle(Map<String, Object> entityMap, EntityIntent entity, IntentModel model) {
        LifecycleIntent lifecycle = entity.getLifecycle();
        RelationIntent status = lifecycle == null ? null : entityStatusRelation(entity);
        if (status == null) {
            return;
        }
        List<String> edges = new ArrayList<>();
        for (LifecycleEdgeIntent edge : lifecycle.getEdges()) {
            if (edge.getFrom() == null) {
                continue;
            }
            for (Integer to : edge.getTo()) {
                if (to != null) {
                    edges.add(edge.getFrom() + ">" + to);
                }
            }
        }
        if (edges.isEmpty()) {
            return; // the parser already reported an empty graph
        }
        entityMap.put("lifecycleStatusProperty", IntentNaming.pascalCase(status.getName()));
        entityMap.put("lifecycleEdges", String.join(",", edges));
        // The seeded names a refusal quotes, as a STRUCTURED list rather than the `id=name,` join this
        // used to carry (#7295): a name is authored prose, and a comma in one silently mis-parsed the
        // join while a quote or a backslash broke the Java literal the template writes it into. A
        // `.model` written before this still carries the join, which the parameter pass reads back.
        List<Map<String, Object>> names = new ArrayList<>();
        for (Map.Entry<Integer, String> seeded : LifecycleStages.seededStatuses(model, status.getTo())
                                                                .entrySet()) {
            if (seeded.getValue() != null && !seeded.getValue()
                                                    .isBlank()) {
                Map<String, Object> name = new LinkedHashMap<>();
                name.put("id", String.valueOf(seeded.getKey()));
                name.put("name", seeded.getValue());
                names.add(name);
            }
        }
        if (!names.isEmpty()) {
            entityMap.put("lifecycleStatusNameList", names);
        }
        if (status.getInit() != null && status.getInit()
                                              .matches("-?\\d+")) {
            entityMap.put("lifecycleInitialStatus", status.getInit());
        }
    }

    /**
     * Emits the {@code scopedCalendars} model attribute on the entity a calendar is SCOPED BY - the
     * reverse of {@code calendar.scope}.
     *
     * <p>
     * A scoped calendar filters its events to one parent through {@code /<Calendar>?<Scope>=<id>}, but
     * nothing pointed there: the URL was knowledge the author had to type. Each entry gives the scope
     * target's record surfaces (form, document, master detail pane) the facts to render an "open the
     * calendar for this record" affordance - which calendar entity, which foreign key filters it, and
     * how to caption it.
     *
     * <p>
     * Same-model only, and deliberately so: the entry is consumed by pages the OWNING model generates,
     * and a cross-model scope target's pages belong to another application's registry entirely (the
     * reason {@code related:} is declared on the referenced side instead). A cross-model scope keeps
     * working - it is only the generated link that cannot exist - so it is logged, not failed.
     *
     * @param entities the authored entities
     * @param builtByName every built entity map, by name
     */
    private static void buildScopedCalendars(List<EntityIntent> entities, Map<String, Map<String, Object>> builtByName) {
        for (EntityIntent entity : entities) {
            CalendarIntent cal = entity.getCalendar();
            if (cal == null || !notBlank(cal.getScope())) {
                continue;
            }
            Map<String, Object> calendarMap = builtByName.get(entity.getName());
            // Only a calendar that HAS a page of its own to link to: a composition child renders as its
            // master's embedded panel (detailCalendar) and has no calendar route.
            if (calendarMap == null || !"true".equals(calendarMap.get("calendarView"))) {
                continue;
            }
            RelationIntent scope = toOneNamed(entity, cal.getScope());
            if (scope == null) {
                continue; // reported by the parser
            }
            if (scope.isCrossModel()) {
                LOGGER.warn("No calendar link generated on [{}] - calendar.scope [{}] of [{}] targets model [{}]",
                        LoggedValue.of(scope.getTo()), LoggedValue.of(cal.getScope()), LoggedValue.of(entity.getName()),
                        LoggedValue.of(scope.getModel()));
                continue;
            }
            Map<String, Object> targetMap = builtByName.get(scope.getTo());
            if (targetMap == null) {
                LOGGER.warn("No calendar link generated on [{}] - the scope target of [{}] was not generated",
                        LoggedValue.of(scope.getTo()), LoggedValue.of(entity.getName()));
                continue;
            }
            Map<String, Object> link = new LinkedHashMap<>();
            link.put("entity", entity.getName());
            link.put("label", str(calendarMap.get("menuLabel")));
            // The calendar's table name keys its label catalog, so the button caption translates through
            // the entry that entity's own navigation already contributes.
            link.put("dataName", str(calendarMap.get("dataName")));
            link.put("scopeProperty", IntentNaming.pascalCase(cal.getScope()));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> links =
                    (List<Map<String, Object>>) targetMap.computeIfAbsent("scopedCalendars", key -> new ArrayList<Map<String, Object>>());
            links.add(link);
        }
    }

    /**
     * Emits the {@code agreeGuards} model attribute on each record a {@code checks: agree} junction
     * links (#7589) - the reverse of the declaration, same reason {@link #buildScopedCalendars} runs
     * its own sweep: only the junction authors the check, and its targets may be declared before or
     * after it.
     *
     * <p>
     * The junction's own check runs only when the junction row is written, so without this a parent
     * could change the agreed property afterwards and stand in exactly the pairing the check refuses at
     * create - an allocated payment re-pointed to another customer, currency or company. Each guard
     * tells the parent's repository to refuse a change of that property while a junction row still
     * references it, with the check's own message.
     *
     * <p>
     * A warning ({@code severity: warn}) carries no guard: it never refuses the junction's own write,
     * so it must not refuse the parent's either. A cross-model target carries none either - its
     * repository is generated by the model that owns it, which never reads this one's declarations; the
     * junction's check names it in {@code crossModelParents} instead, and the junction's own repository
     * contributes the guard (#7701, see {@link #crossModelAgreeParents}). Nor does the record's OWN
     * to-one side (#7631): it relies on no property of its target, so there is nothing there to guard
     * (#7989, see {@link #isOwnSide}). Facts only: the junction's generated coordinates are resolved by
     * {@code ModelParameterProcessor}.
     *
     * @param entities the authored entities
     * @param builtByName every built entity map, by name
     * @param byName the authored entities, by name
     * @param compositionParents the composition-parent map
     * @param crossModel the cross-model owner facts, so the sides resolve exactly as the check's own
     */
    private static void buildAgreeGuards(List<EntityIntent> entities, Map<String, Map<String, Object>> builtByName,
            Map<String, EntityIntent> byName, Map<String, String> compositionParents, NotificationSupport.CrossModelLookup crossModel) {
        for (EntityIntent entity : entities) {
            if (builtByName.get(entity.getName()) == null || entity.getChecks() == null) {
                continue; // an unnamed / skipped entity, or one with no checks
            }
            for (org.eclipse.dirigible.components.intent.model.CheckIntent check : entity.getChecks()) {
                if (!"agree".equals(check.getKind()) || check.isWarning() || check.getRelations() == null || check.getRelations()
                                                                                                                  .size() != 2
                        || check.getOnProperty() == null) {
                    continue; // not a refusing agree check, or one the parser already reported
                }
                ResolvePathSupport.Path[] sides = CheckSupport.agreeSides(
                        ResolvePathSupport.walker(entity, byName, compositionParents, crossModel), entity, check.getRelations()
                                                                                                                .get(0),
                        check.getRelations()
                             .get(1),
                        check.getOnProperty());
                for (int i = 0; i < 2; i++) {
                    RelationIntent relation = toOneNamed(entity, check.getRelations()
                                                                      .get(i));
                    if (relation == null || relation.isCrossModel() || isOwnSide(sides[i])) {
                        continue;
                    }
                    Map<String, Object> targetMap = builtByName.get(relation.getTo());
                    if (targetMap == null) {
                        continue; // unknown target, reported by the parser
                    }
                    Map<String, Object> guard = new LinkedHashMap<>();
                    guard.put("referencingEntity", entity.getName());
                    guard.put("fkProperty", IntentNaming.pascalCase(relation.getName()));
                    guard.put("property", IntentNaming.pascalCase(check.getOnProperty()));
                    guard.put("message", agreeMessage(check));
                    @SuppressWarnings("unchecked")
                    List<Map<String, Object>> guards = (List<Map<String, Object>>) targetMap.computeIfAbsent("agreeGuards",
                            key -> new ArrayList<Map<String, Object>>());
                    guards.add(guard);
                }
            }
        }
    }

    /**
     * The parents of a refusing {@code agree} check that another model owns (#7701) - the ones
     * {@link #buildAgreeGuards} cannot guard, because their repository is generated by that model. For
     * each, the junction's own repository contributes the guard instead (see
     * {@code TargetAgreementRule}): the foreign key it references the parent through and the parent's
     * property its rows rely on. A warning carries none, as it carries no same-model guard, and the
     * record's own to-one side carries none either (#7989, see {@link #isOwnSide}).
     *
     * @param entity the junction
     * @param check its agree check
     * @param sides the check's two resolved sides, in the authored order
     * @return one entry per cross-model parent; empty when there is none
     */
    private static List<Map<String, Object>> crossModelAgreeParents(EntityIntent entity,
            org.eclipse.dirigible.components.intent.model.CheckIntent check, ResolvePathSupport.Path[] sides) {
        List<Map<String, Object>> parents = new ArrayList<>();
        if (check.isWarning()) {
            return parents;
        }
        for (int i = 0; i < 2; i++) {
            RelationIntent relation = toOneNamed(entity, check.getRelations()
                                                              .get(i));
            if (relation == null || !relation.isCrossModel() || isOwnSide(sides[i])) {
                continue;
            }
            Map<String, Object> parent = new LinkedHashMap<>();
            parent.put("fkProperty", IntentNaming.pascalCase(relation.getName()));
            parent.put("property", IntentNaming.pascalCase(check.getOnProperty()));
            parents.add(parent);
        }
        return parents;
    }

    /**
     * Whether an {@code agree} side is the record's OWN to-one (#7631) - read off the record itself
     * rather than off the record its relation points at. Such a side relies on no property of that
     * target: the value it agrees with is the target's own identity, which no write re-points. A
     * reverse guard keyed on the agreed property there would name a property the target does not have -
     * {@code ProjectEntity.Project} for a task agreeing with its parent on its project - and break the
     * compile of the whole module (#7989).
     */
    private static boolean isOwnSide(ResolvePathSupport.Path side) {
        return CheckSupport.RECORD.equals(side.owner());
    }

    /**
     * An {@code agree} check's refusal: the authored message, else one naming what has to agree - read
     * by the junction's own check and by the guards on its parents, so the two say the same thing.
     */
    private static String agreeMessage(org.eclipse.dirigible.components.intent.model.CheckIntent check) {
        if (check.getMessage() != null && !check.getMessage()
                                                .isBlank()) {
            return check.getMessage();
        }
        List<String> relations = check.getRelations();
        return "The " + IntentNaming.humanize(relations.get(0)) + " and the " + IntentNaming.humanize(relations.get(1))
                + " must have the same " + IntentNaming.humanize(check.getOnProperty());
    }

    /**
     * The authored name of what a booked slot reads as (#8936): {@code slots.title} - a field or a
     * to-one, as declared - and, when that is unset, the entity's one required to-one relation other
     * than the {@code resource} (an appointment's customer). Null when there is no such single choice:
     * the picker then keeps its "&lt;Entity&gt; #&lt;id&gt;" label.
     */
    private static String slotTitle(EntityIntent entity, SlotsIntent slots, RelationIntent resource) {
        if (notBlank(slots.getTitle())) {
            String title = slots.getTitle()
                                .trim();
            RelationIntent relation = CheckSupport.toOne(entity, title);
            if (relation != null) {
                return relation.getName();
            }
            for (FieldIntent field : entity.getFields()) {
                if (title.equalsIgnoreCase(field.getName())) {
                    return field.getName();
                }
            }
            return title;
        }
        String candidate = null;
        for (RelationIntent relation : entity.getRelations()) {
            if (relation == resource || !relation.isRequired() || relation.getName() == null
                    || CheckSupport.toOne(entity, relation.getName()) != relation) {
                continue;
            }
            if (candidate != null) {
                return null;
            }
            candidate = relation.getName();
        }
        return candidate;
    }

    /** The entity's to-one relation with the given authored name, or null when there is none. */
    private static RelationIntent toOneNamed(EntityIntent entity, String name) {
        for (RelationIntent relation : entity.getRelations()) {
            if (relation.getName() != null && relation.getName()
                                                      .trim()
                                                      .equalsIgnoreCase(name.trim())
                    && ("manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind()))) {
                return relation;
            }
        }
        return null;
    }

    /** The property keys a related register's column carries into the {@code .model}. */
    private static final List<String> RELATED_COLUMN_KEYS = List.of("name", "widgetLabel", "dataName", "dataType", "dataScale",
            "widgetType", "widgetPattern", "widgetDropDownKey", "widgetDropDownValue", "relationshipEntityName",
            "relationshipEntityPerspectiveName", "widgetOptionsEntityName", "widgetOptionsEntityPerspectiveName", "sensitiveProperty",
            "referencedModel", "numberStampOnIssue", "widgetDropDownDocumentNumber", "collectionColumn", "widgetEmptyText");

    /**
     * Emits each entity's {@code related:} declarations as the {@code relatedEntities} model attribute
     * - a read-only register of the records that reference it, filtered to the open record.
     *
     * <p>
     * A List, so it lives only in the {@code .model} twin (the scalar-only {@code .edm} XML skips it
     * via the Iterable guard). The entry carries FACTS, never URLs: which entity, where it lives, its
     * key, the foreign key back here, and the property metadata its columns render from. The generation
     * parameters turn those into the controller / application URLs, exactly as they do for a dropdown -
     * an intent generator must stay ignorant of the paths a downstream template publishes.
     *
     * @param context the generation context, for resolving a cross-model source
     * @param entities the authored entities
     * @param builtByName every built entity map, by name
     * @param usesByAlias the declared {@code uses:} entries, by alias
     */
    private static void buildRelatedRegisters(IntentGenerationContext context, List<EntityIntent> entities,
            Map<String, Map<String, Object>> builtByName, Map<String, UsesIntent> usesByAlias) {
        for (EntityIntent entity : entities) {
            if (entity.getRelated()
                      .isEmpty()) {
                continue;
            }
            Map<String, Object> entityMap = builtByName.get(entity.getName());
            if (entityMap == null) {
                continue; // an unnamed / skipped entity
            }
            List<Map<String, Object>> registers = new ArrayList<>();
            for (RelatedIntent related : entity.getRelated()) {
                Map<String, Object> register =
                        related.isCrossModel() ? crossModelRelatedRegister(context, entity, related, usesByAlias.get(related.getModel()))
                                : localRelatedRegister(entity, related, builtByName.get(related.getEntity()));
                if (register != null) {
                    registers.add(register);
                }
            }
            if (!registers.isEmpty()) {
                entityMap.put("relatedEntities", registers);
            }
        }
    }

    /**
     * A register whose source entity is declared in this same model - every fact is already built, so
     * nothing is read from disk.
     */
    private static Map<String, Object> localRelatedRegister(EntityIntent entity, RelatedIntent related, Map<String, Object> source) {
        if (source == null) {
            LOGGER.warn("Skipping related register [{}] of [{}] - the source entity was not generated", LoggedValue.of(related.getEntity()),
                    LoggedValue.of(entity.getName()));
            return null;
        }
        List<Map<String, Object>> properties = listColumnsOf(source);
        String fkProperty = relatedForeignKey(properties, entity.getName(), related);
        if (fkProperty == null) {
            return null; // reported by the parser
        }
        String perspectiveName = notBlank(str(source.get("perspectiveName"))) ? str(source.get("perspectiveName")) : related.getEntity();
        String dataName = notBlank(str(source.get("dataName"))) ? str(source.get("dataName")) : null;
        Map<String, Object> register = relatedRegister(related, perspectiveName, dataName, relatedPrimaryKey(properties), fkProperty);
        register.put("properties", relatedColumns(properties, related.getShow(), fkProperty));
        return register;
    }

    /**
     * A register whose source entity is owned by another model: its facts are read from that model's
     * generated {@code .model} (workspace or registry), the same resolution every other cross-model
     * reference uses - and failing as loudly when it is not there.
     */
    private static Map<String, Object> crossModelRelatedRegister(IntentGenerationContext context, EntityIntent entity,
            RelatedIntent related, UsesIntent uses) {
        if (uses == null) {
            LOGGER.warn("Skipping related register [{}] of [{}] - model [{}] is not in uses:", LoggedValue.of(related.getEntity()),
                    LoggedValue.of(entity.getName()), LoggedValue.of(related.getModel()));
            return null;
        }
        CrossModelSupport.RelatedSourceInfo info =
                CrossModelSupport.resolveRelatedSource(context, uses, related.getEntity(), entity.getName(), related.getVia());
        if (info == null) {
            // No repository to resolve against (a unit-test harness). The register is still declared, with
            // the columns the author named and no type metadata - there is nothing else to know here.
            Map<String, Object> register = relatedRegister(related, related.getEntity(), null, "Id", null);
            register.put("referencedModel", "/" + uses.resolveProject() + "/" + uses.getModel() + ".model");
            register.put("properties", relatedColumns(List.of(), related.getShow(), null));
            return register;
        }
        Map<String, Object> register =
                relatedRegister(related, info.perspectiveName(), info.dataName(), info.primaryKey(), info.fkProperty());
        register.put("referencedModel", "/" + uses.resolveProject() + "/" + uses.getModel() + ".model");
        register.put("properties", relatedColumns(info.properties(), related.getShow(), info.fkProperty()));
        return register;
    }

    /** A {@code {field}} placeholder in a banner's text. */
    private static final java.util.regex.Pattern BANNER_PLACEHOLDER = java.util.regex.Pattern.compile("\\{([^{}]*)\\}");

    /**
     * An entity's {@code share:} (#8613), as the {@code share} map its templates read: the state a
     * record can get a link in - both as the scalar the pages test and as the typed terms the server
     * guards with -, the snapshot child whose stored file a link serves (with the foreign key that
     * finds a record's copies), the declared life and the roles that may create and revoke links.
     * Nothing without the block, so an entity that does not declare it generates no share code at all.
     * The life by record ({@code expiry}, #8620) rides along as typed terms per entry, its one-hop
     * reads as {@code pathLoads} - one walker for all entries, so a relation two entries read is loaded
     * once. {@code servesLatest} is there only for {@code serves: latest} (#9566), so a declaration
     * without it generates exactly what it did before.
     *
     * @param entities the model's entities
     * @param builtByName the entity maps built so far, by name
     * @param byName the entities by name
     * @param compositionParents each child's composition master
     * @param settingEntities the setting entities (perspective resolution)
     * @param crossModel the owner facts of a cross-model hop an expiry condition reads
     */
    private static void buildShare(List<EntityIntent> entities, Map<String, Map<String, Object>> builtByName,
            Map<String, EntityIntent> byName, Map<String, String> compositionParents, Set<String> settingEntities,
            NotificationSupport.CrossModelLookup crossModel) {
        for (EntityIntent entity : entities) {
            Map<String, Object> entityMap = builtByName.get(entity.getName());
            ShareIntent declared = entity.getShare();
            if (entityMap == null || declared == null) {
                continue;
            }
            EntityIntent copy = byName.get(declared.getCopy());
            List<Map<String, Object>> terms = CheckSupport.conditionTerms(entity, byName, declared.getWhen());
            String masterFk = null;
            for (RelationIntent relation : copy == null ? List.<RelationIntent>of() : copy.getRelations()) {
                if (relation.isComposition() && entity.getName()
                                                      .equals(relation.getTo())) {
                    masterFk = IntentNaming.pascalCase(relation.getName());
                }
            }
            ResolvePathSupport.Walker walker = ResolvePathSupport.walker(entity, byName, compositionParents, crossModel);
            List<Map<String, Object>> expiry = new ArrayList<>();
            for (ShareIntent.Expiry rule : declared.getExpiry() == null ? List.<ShareIntent.Expiry>of() : declared.getExpiry()) {
                List<Map<String, Object>> ruleTerms =
                        rule == null ? null : CheckSupport.conditionTerms(entity, byName, walker, rule.getWhen());
                Integer days = rule == null ? null : rule.daysOrNull();
                if (ruleTerms == null || days == null) {
                    expiry = null;
                    break;
                }
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("whenTerms", ruleTerms);
                entry.put("days", String.valueOf(days));
                expiry.add(entry);
            }
            if (terms == null || masterFk == null || declared.getRoles() == null || expiry == null) {
                continue; // reported by the parser - never emitted as a weaker gate
            }
            Map<String, Object> share = new LinkedHashMap<>();
            share.put("when", visibleWhenCondition(declared.getWhen()));
            share.put("whenTerms", terms);
            share.put("copyEntity", copy.getName());
            share.put("copyPerspective", perspectiveFor(copy.getName(), compositionParents, settingEntities));
            share.put("copyMasterFk", masterFk);
            if (declared.servesLatest()) {
                share.put("servesLatest", "true");
            }
            share.put("expiresAfterDays", String.valueOf(declared.expiresAfterDaysOrNull()));
            share.put("roles", String.join(",", declared.getRoles()));
            if (!expiry.isEmpty()) {
                share.put("expiry", expiry);
            }
            if (!walker.hops()
                       .isEmpty()) {
                share.put("pathLoads", pathLoadsOf(walker));
            }
            entityMap.put("share", share);
        }
    }

    /**
     * Emits each entity's {@code banners:} (dirigible #8371) as the {@code banners} model attribute. A
     * List, so it lives only in the {@code .model} twin. Each entry carries its catalog {@code key}
     * ({@code <Entity><n>}), its {@code text} with the placeholders in the model's property names, its
     * {@code variant}, its conditions as the {@code visibleWhen} scalar (status names already resolved
     * to seed ids), the register it reads - the source, the foreign key back here and the source's key,
     * read off the register entry - its {@code subject} entity, and its {@code action}.
     *
     * @param entities the authored entities
     * @param builtByName every built entity map, by name
     */
    private static void buildBanners(List<EntityIntent> entities, Map<String, Map<String, Object>> builtByName) {
        for (EntityIntent entity : entities) {
            Map<String, Object> entityMap = builtByName.get(entity.getName());
            if (entityMap == null || entity.getBanners() == null || entity.getBanners()
                                                                          .isEmpty()) {
                continue;
            }
            List<Map<String, Object>> banners = new ArrayList<>();
            int index = 0;
            for (BannerIntent banner : entity.getBanners()) {
                index++;
                if (banner == null) {
                    continue;
                }
                Map<String, Object> b = new LinkedHashMap<>();
                b.put("key", entity.getName() + index);
                b.put("text", bannerText(banner.getText()));
                b.put("variant", banner.variantOrDefault());
                if (banner.getWhen() != null) {
                    b.put("when", visibleWhenCondition(banner.getWhen()));
                }
                String subject = entity.getName();
                BannerRelatedIntent related = banner.getRelated();
                if (related != null && notBlank(related.getEntity())) {
                    Map<String, Object> register = bannerRegister(entityMap, related);
                    if (register == null) {
                        continue; // reported by the parser
                    }
                    subject = related.getEntity()
                                     .trim();
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("entity", subject);
                    r.put("fkProperty", register.get("fkProperty"));
                    r.put("primaryKey", register.get("primaryKey"));
                    r.put("row", related.getRow() == null ? "latest"
                            : related.getRow()
                                     .trim());
                    if (related.getWhen() != null) {
                        r.put("when", visibleWhenCondition(related.getWhen()));
                    }
                    b.put("related", r);
                }
                b.put("subject", subject);
                if (notBlank(banner.getAction())) {
                    b.put("action", banner.getAction()
                                          .trim());
                }
                banners.add(b);
            }
            if (!banners.isEmpty()) {
                entityMap.put("banners", banners);
            }
        }
    }

    /** A banner's text with each {@code {field}} placeholder in the model's property name. */
    private static String bannerText(String text) {
        if (text == null) {
            return "";
        }
        java.util.regex.Matcher placeholder = BANNER_PLACEHOLDER.matcher(text);
        StringBuilder out = new StringBuilder();
        while (placeholder.find()) {
            placeholder.appendReplacement(out, java.util.regex.Matcher.quoteReplacement("{" + IntentNaming.pascalCase(placeholder.group(1)
                                                                                                                                 .trim())
                    + "}"));
        }
        placeholder.appendTail(out);
        return out.toString();
    }

    /**
     * The register entry a banner's {@code related} names: its source, and its foreign key when
     * {@code via} picks one.
     */
    private static Map<String, Object> bannerRegister(Map<String, Object> entityMap, BannerRelatedIntent related) {
        Object registers = entityMap.get("relatedEntities");
        if (!(registers instanceof List<?> list)) {
            return null;
        }
        String wantedFk = notBlank(related.getVia()) ? IntentNaming.pascalCase(related.getVia()
                                                                                      .trim())
                : null;
        Map<String, Object> found = null;
        for (Object node : list) {
            if (node instanceof Map<?, ?> raw && related.getEntity()
                                                        .trim()
                                                        .equals(str(raw.get("entity")))
                    && raw.get("referencedModel") == null && (wantedFk == null || wantedFk.equals(str(raw.get("fkProperty"))))) {
                @SuppressWarnings("unchecked")
                Map<String, Object> register = (Map<String, Object>) raw;
                found = register;
                break;
            }
        }
        return found;
    }

    /** The shared scalar part of a register entry. */
    private static Map<String, Object> relatedRegister(RelatedIntent related, String perspectiveName, String dataName, String primaryKey,
            String fkProperty) {
        Map<String, Object> register = new LinkedHashMap<>();
        register.put("entity", related.getEntity());
        register.put("label",
                notBlank(related.getLabel()) ? related.getLabel() : IntentNaming.pluralize(IntentNaming.humanize(related.getEntity())));
        register.put("perspectiveName", perspectiveName);
        if (dataName != null) {
            // The source's table name keys its label catalog, so a same-project register can translate
            // its heading through the entry the source's own navigation already contributes.
            register.put("dataName", dataName);
        }
        register.put("primaryKey", primaryKey);
        if (fkProperty != null) {
            register.put("fkProperty", fkProperty);
        }
        return register;
    }

    /**
     * The source property holding the foreign key back at the referenced entity - the one named by
     * {@code via:}, else its only relation pointing here. The parser has already reported both failure
     * modes for a same-model source, so this returns null rather than raising a second voice.
     */
    private static String relatedForeignKey(List<Map<String, Object>> properties, String referencedEntity, RelatedIntent related) {
        List<String> candidates = new ArrayList<>();
        for (Map<String, Object> property : properties) {
            if (referencedEntity.equals(str(property.get("relationshipEntityName")))) {
                candidates.add(str(property.get("name")));
            }
        }
        if (notBlank(related.getVia())) {
            String wanted = IntentNaming.pascalCase(related.getVia());
            return candidates.contains(wanted) ? wanted : null;
        }
        return candidates.size() == 1 ? candidates.get(0) : null;
    }

    /** The source's primary-key property name. */
    private static String relatedPrimaryKey(List<Map<String, Object>> properties) {
        for (Map<String, Object> property : properties) {
            if ("true".equals(String.valueOf(property.get("dataPrimaryKey")))) {
                return str(property.get("name"));
            }
        }
        return "Id";
    }

    /**
     * The register's columns: the properties the author named in {@code show:}, in that order, else the
     * source's own list columns. The default drops what a list drops anyway - the generated identifier,
     * the audit trail, the process back-reference, a property kept off list tables - plus the foreign
     * key back to the record the register already belongs to.
     */
    private static List<Map<String, Object>> relatedColumns(List<Map<String, Object>> properties, List<String> show, String fkProperty) {
        List<Map<String, Object>> columns = new ArrayList<>();
        if (!show.isEmpty()) {
            for (String wanted : show) {
                Map<String, Object> property = null;
                for (Map<String, Object> candidate : properties) {
                    if (wanted.trim()
                              .equalsIgnoreCase(str(candidate.get("name")))) {
                        property = candidate;
                        break;
                    }
                }
                columns.add(property != null ? relatedColumn(property) : namedRelatedColumn(wanted));
            }
            return columns;
        }
        for (Map<String, Object> property : properties) {
            String name = str(property.get("name"));
            String auditType = str(property.get("auditType"));
            boolean excluded =
                    "true".equals(String.valueOf(property.get("dataAutoIncrement"))) || name.equals(fkProperty) || "ProcessId".equals(name)
                            || "ProcessIds".equals(name) || "true".equals(String.valueOf(property.get("isHiddenProperty")))
                            || "false".equals(String.valueOf(property.get("widgetIsMajor")))
                            || (auditType != null && !auditType.isEmpty() && !"NONE".equals(auditType));
            if (!excluded) {
                columns.add(relatedColumn(property));
            }
        }
        return columns;
    }

    /** One column: the property metadata a register's cell renders from, and nothing else. */
    private static Map<String, Object> relatedColumn(Map<String, Object> property) {
        Map<String, Object> column = new LinkedHashMap<>();
        for (String key : RELATED_COLUMN_KEYS) {
            Object value = property.get(key);
            if (value != null && !String.valueOf(value)
                                        .isEmpty()) {
                column.put(key, value);
            }
        }
        return column;
    }

    /**
     * A column known only by the name the author wrote - the no-repository fallback, where the source's
     * property metadata was never read. It renders as plain text.
     */
    private static Map<String, Object> namedRelatedColumn(String name) {
        Map<String, Object> column = new LinkedHashMap<>();
        column.put("name", IntentNaming.pascalCase(name.trim()));
        return column;
    }

    /** A map value as a string, empty when absent. */
    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    /** The entity's {@code function: EntityStatus} relation, or null. */
    /**
     * The webhook declaration of an entity (#8689): the exposed actions, and the identifier,
     * {@code Uuid} and status properties a thin event carries. The identifier of a file child or an
     * export ledger without a declared key is the synthesized {@code Id}; {@code Uuid} is the injected
     * attachment column or an authored {@code uuid} field.
     */
    private static void putWebhooks(Map<String, Object> entityMap, EntityIntent entity, boolean exportLedger) {
        entityMap.put("webhooks", String.join(",", entity.getWebhooks()
                                                         .stream()
                                                         .map(String::trim)
                                                         .toList()));
        String idProperty = entity.getFields()
                                  .stream()
                                  .filter(FieldIntent::isPrimaryKey)
                                  .map(field -> IntentNaming.pascalCase(field.getName()))
                                  .findFirst()
                                  .orElse("Id");
        entityMap.put("webhookIdProperty", idProperty);
        boolean uuid = entity.isFileChild() || exportLedger || entity.getFields()
                                                                     .stream()
                                                                     .anyMatch(field -> field.getName() != null
                                                                             && "Uuid".equals(IntentNaming.pascalCase(field.getName())));
        if (uuid) {
            entityMap.put("webhookUuidProperty", "Uuid");
        }
        RelationIntent status = entityStatusRelation(entity);
        if (status != null) {
            entityMap.put("webhookStatusProperty", IntentNaming.pascalCase(status.getName()));
        }
    }

    private static RelationIntent entityStatusRelation(EntityIntent entity) {
        if (entity.getRelations() == null) {
            return null;
        }
        for (RelationIntent relation : entity.getRelations()) {
            if (relation.isEntityStatus()) {
                return relation;
            }
        }
        return null;
    }

    /** The to-one relation of the entity with the given name, or null. */
    private static RelationIntent toOneRelationByName(EntityIntent entity, String name) {
        if (name == null || entity.getRelations() == null) {
            return null;
        }
        for (RelationIntent relation : entity.getRelations()) {
            boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
            if (toOne && name.equals(relation.getName())) {
                return relation;
            }
        }
        return null;
    }

    /**
     * Generation-time check of a {@code dependsOn} property reference against a resolved cross-model
     * target's property names - the cross-model counterpart of the parser's same-model validation
     * (which cannot see another model's entities). Skipped when the names are unavailable (convention
     * fallback).
     */
    private static void requireTargetProperty(String property, Set<String> targetPropertyNames, String attribute, String targetEntity) {
        if (targetPropertyNames == null || targetPropertyNames.contains(property)) {
            return;
        }
        throw new IntentValidationException(List.of(
                "dependsOn " + attribute + " [" + property + "] is not a property of the cross-model target [" + targetEntity + "]"));
    }

    /**
     * A read-only {@code PROJECTION} entity standing in for a cross-model target. It generates no table
     * / DAO / controller (downstream filters skip {@code type=PROJECTION}); it carries the owner's
     * table name and primary-key column so the {@code .schema} foreign key resolves to the owner's
     * table, and a blank {@code perspectiveName} so it never shows up in this app's navigation. The
     * {@code projectionReferencedModel} path is {@code /<project>/<model>.model} - the owner project
     * plus its model file, which is all {@code ModelParameterProcessor} reads out of it (the owner
     * project + gen folder). It deliberately carries NO workspace segment: generated model files are
     * committed, so an environment detail in them would make the artefact depend on whose IDE produced
     * it (#6423).
     */
    private static Map<String, Object> projectionEntity(UsesIntent uses, String targetEntity, CrossModelSupport.TargetInfo info) {
        String project = uses.resolveProject();
        String alias = uses.getModel();
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("name", targetEntity);
        e.put("dataName", info.tableDataName());
        e.put("dataCount", "");
        e.put("dataQuery", "");
        e.put("type", "PROJECTION");
        e.put("title", targetEntity);
        e.put("caption", "Projection of " + targetEntity);
        e.put("description", "Cross-model reference to " + targetEntity + " owned by " + project);
        e.put("tooltip", targetEntity);
        e.put("icon", DEFAULT_ICON);
        e.put("iconName", "list");
        e.put("menuKey", targetEntity.toLowerCase(Locale.ROOT));
        e.put("menuLabel", IntentNaming.pluralize(IntentNaming.humanize(targetEntity)));
        e.put("menuIndex", "100");
        e.put("layoutType", "");
        // No perspective: keeps the projection out of the pipeline's perspective/navigation building.
        e.put("perspectiveName", "");
        e.put("perspectiveLabel", "");
        e.put("perspectiveHeader", "");
        e.put("perspectiveIcon", DEFAULT_ICON);
        e.put("perspectiveOrder", "0");
        e.put("perspectiveNavId", "");
        e.put("perspectiveRole", "");
        e.put("generateReport", "false");
        e.put("generateDefaultRoles", "false");
        e.put("projectionReferencedModel", "/" + project + "/" + alias + ".model");
        e.put("projectionReferencedEntity", targetEntity);
        List<Map<String, Object>> properties = new ArrayList<>();
        Map<String, Object> key = new LinkedHashMap<>();
        key.put("name", info.keyField());
        key.put("description", "");
        key.put("tooltip", "");
        key.put("dataName", info.keyColumn());
        key.put("dataType", info.fkType());
        key.put("dataNullable", "false");
        key.put("dataPrimaryKey", "true");
        key.put("auditType", "NONE");
        key.put("widgetType", widgetForType(info.fkType()));
        key.put("widgetIsMajor", "false");
        properties.add(key);
        Map<String, Object> label = new LinkedHashMap<>();
        label.put("name", info.labelField());
        label.put("description", "");
        label.put("tooltip", "");
        label.put("dataName", IntentNaming.upperSnake(targetEntity) + "_" + IntentNaming.upperSnake(info.labelField()));
        label.put("dataType", "VARCHAR");
        label.put("dataNullable", "true");
        label.put("auditType", "NONE");
        label.put("widgetType", "TEXTBOX");
        label.put("widgetIsMajor", "true");
        properties.add(label);
        e.put("properties", properties);
        return e;
    }

    /**
     * The four standard audit columns (populated downstream by the {@code @CreatedAt}/etc.
     * annotations).
     */
    /**
     * The standard file-metadata columns injected into a {@code function: Attachment} child. The upload
     * sets them server-side (so all read-only); FileName is the row's display title, StoragePath is the
     * CMS reference the download route reads, Uuid is the per-upload folder key.
     */
    private static List<Map<String, Object>> attachmentProperties(String entityName) {
        List<Map<String, Object>> props = new ArrayList<>();
        props.add(attachmentProperty(entityName, "FileName", "VARCHAR", 255, true));
        props.add(attachmentProperty(entityName, "ContentType", "VARCHAR", 255, false));
        props.add(attachmentProperty(entityName, "FileSize", "BIGINT", 0, false));
        props.add(attachmentProperty(entityName, "StoragePath", "VARCHAR", 1000, false));
        props.add(attachmentProperty(entityName, "Uuid", "VARCHAR", 36, false));
        return props;
    }

    /**
     * One injected attachment metadata column: read-only (upload-set), {@code auditType=NONE};
     * {@code major} controls whether it shows on the entity list (FileName does, the rest don't).
     */
    private static Map<String, Object> attachmentProperty(String entityName, String fieldName, String dataType, int length, boolean major) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("name", fieldName);
        p.put("description", "");
        p.put("tooltip", "");
        p.put("dataName", IntentNaming.upperSnake(entityName) + "_" + IntentNaming.upperSnake(fieldName));
        p.put("dataType", dataType);
        p.put("dataNullable", "true");
        if (length > 0) {
            p.put("dataLength", Integer.toString(length));
        }
        p.put("auditType", "NONE");
        p.put("isReadOnlyProperty", "true");
        p.put("widgetType", widgetForType(dataType));
        p.put("widgetSize", "");
        p.put("widgetLength", length > 0 ? Integer.toString(length) : "20");
        p.put("widgetIsMajor", major ? "true" : "false");
        return p;
    }

    /**
     * The run columns injected into an export ledger (#7855), ahead of the stored file's metadata. The
     * generated export sets every one of them, so all are read-only; the list shows which export ran,
     * how it ended and how many rows it wrote. A ledger of an export that normalises a field's text
     * also records every value the normalisation changed (#7925); one of an export written in a chosen
     * language records the language of each run (#9159).
     */
    private static List<Map<String, Object>> exportLedgerProperties(String entityName, boolean normalises, boolean languages) {
        List<Map<String, Object>> props = new ArrayList<>();
        props.add(attachmentProperty(entityName, "Export", "VARCHAR", 128, true));
        props.add(attachmentProperty(entityName, "Format", "VARCHAR", 32, false));
        props.add(attachmentProperty(entityName, "Parameters", "VARCHAR", 4000, false));
        props.add(attachmentProperty(entityName, "Outcome", "VARCHAR", 16, true));
        props.add(attachmentProperty(entityName, "RecordCount", "INTEGER", 0, true));
        props.add(attachmentProperty(entityName, "Checksum", "VARCHAR", 64, false));
        props.add(attachmentProperty(entityName, "ErrorMessage", "VARCHAR", 2000, false));
        if (normalises) {
            props.add(attachmentProperty(entityName, "Normalised", "CLOB", 0, false));
        }
        if (languages) {
            props.add(attachmentProperty(entityName, "Language", "VARCHAR", 16, true));
        }
        return props;
    }

    /**
     * The {@code Version} column injected into a {@code function: Snapshot} child - the copy's sequence
     * within its master (1, 2, 3 as a document is re-issued after amendment). Read-only (the generator
     * sets it), shown on the list/panel (major), and carries the {@code DOCUMENT_VERSION} widget so
     * forms and print templates can treat it specifically (e.g. a version badge).
     */
    private static Map<String, Object> versionProperty(String entityName) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("name", "Version");
        p.put("description", "");
        p.put("tooltip", "");
        p.put("dataName", IntentNaming.upperSnake(entityName) + "_VERSION");
        p.put("dataType", "INTEGER");
        p.put("dataNullable", "true");
        p.put("auditType", "NONE");
        p.put("isReadOnlyProperty", "true");
        p.put("widgetType", "DOCUMENT_VERSION");
        p.put("widgetSize", "");
        p.put("widgetLength", "20");
        p.put("widgetIsMajor", "true");
        return p;
    }

    private static List<Map<String, Object>> auditProperties(String entityName) {
        List<Map<String, Object>> audit = new ArrayList<>();
        audit.add(auditProperty(entityName, "CreatedAt", "TIMESTAMP", "CREATED_AT", 0));
        audit.add(auditProperty(entityName, "CreatedBy", "VARCHAR", "CREATED_BY", 128));
        audit.add(auditProperty(entityName, "UpdatedAt", "TIMESTAMP", "UPDATED_AT", 0));
        audit.add(auditProperty(entityName, "UpdatedBy", "VARCHAR", "UPDATED_BY", 128));
        return audit;
    }

    private static Map<String, Object> auditProperty(String entityName, String fieldName, String dataType, String auditType, int length) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("name", fieldName);
        p.put("description", "");
        p.put("tooltip", "");
        p.put("dataName", IntentNaming.upperSnake(entityName) + "_" + IntentNaming.upperSnake(fieldName));
        p.put("dataType", dataType);
        p.put("dataNullable", "true");
        if (length > 0) {
            p.put("dataLength", Integer.toString(length));
        }
        p.put("auditType", auditType);
        // Audit values are system-managed, not user input: read-only in forms (shown in the details block).
        p.put("isReadOnlyProperty", "true");
        p.put("widgetType", widgetForType(dataType));
        p.put("widgetSize", "");
        p.put("widgetLength", length > 0 ? Integer.toString(length) : "20");
        p.put("widgetIsMajor", "false");
        return p;
    }

    /**
     * The relationship's identity, and the ONLY place it is computed: {@code <owner>_<PascalCase
     * relation name>}. Both writers of the {@code .edm} - the {@code <property>} element
     * ({@link #relationProperty} / {@link #crossModelRelationProperty}) and the {@code <relation>}
     * element ({@link #relationLink}) - derive it from here, so the two cannot disagree by construction
     * (#6883).
     *
     * <p>
     * It is derived from the RELATION's name rather than the target entity's because it must be unique
     * within the owner: an entity with several relations to the same target (a posting rule naming a
     * dozen accounts, a document with both a customer and a delivery address) collapses onto one name
     * under the target form, and the {@code .schema}'s foreign keys then all claim the same
     * {@code constraintName}.
     */
    private static String relationshipName(String ownerEntity, RelationIntent relation) {
        return ownerEntity + "_" + IntentNaming.pascalCase(relation.getName());
    }

    /**
     * Top-level {@code <relation>} element interleaved with its owning {@code <entity>} in the XML.
     *
     * <p>
     * Its naming attributes restate what the FK {@code <property>} element already carries, so both are
     * taken from the property's own inputs: {@link #relationshipName} for the identity, and the
     * perspective the caller ALREADY resolved for the property - for a same-model target the resolved
     * one (a dependent target's is its composition parent's, mirroring how the EDM editor writes these
     * links), for a cross-model one the perspective its OWNER model publishes it under. Resolving it
     * here instead, against this model, cannot see an external target at all and used to fall back to
     * the entity's own name - which the save then wrote over the property, pointing the generated
     * lookup URL at a controller that does not exist (#6883).
     */
    private static Map<String, Object> relationLink(String ownerEntity, RelationIntent relation, EntityIntent target,
            String targetPerspective) {
        Map<String, Object> link = new LinkedHashMap<>();
        String linkName = relationshipName(ownerEntity, relation);
        link.put("name", linkName);
        link.put("type", "relation");
        link.put("entity", ownerEntity);
        link.put("relationName", linkName);
        link.put("relationshipEntityPerspectiveName", targetPerspective);
        link.put("relationshipEntityPerspectiveLabel", "Entities");
        link.put("property", IntentNaming.pascalCase(relation.getName()));
        link.put("referenced", relation.getTo());
        link.put("referencedProperty", keyFieldName(target));
        return link;
    }

    /**
     * Records one grouping column of an entity, de-duplicated: an aggregate key and a roll-up's
     * {@code via} FK can name the same relation, and the DAO must compare it once.
     *
     * @param keys the collected grouping columns
     * @param seen the property names already collected
     * @param name the authored relation / field name
     */
    private static void addGroupingKey(List<Map<String, String>> keys, Set<String> seen, String name) {
        String property = IntentNaming.pascalCase(name);
        if (seen.add(property)) {
            Map<String, String> pair = new LinkedHashMap<>();
            pair.put("key", property);
            keys.add(pair);
        }
    }

    /** The target entity's primary-key field, or null when the target is unknown or has no PK. */
    private static FieldIntent primaryKeyOf(EntityIntent entity) {
        if (entity == null) {
            return null;
        }
        for (FieldIntent field : entity.getFields()) {
            if (field.isPrimaryKey() && field.getName() != null) {
                return field;
            }
        }
        return null;
    }

    /**
     * The dropdown key: the target's actual PK field name (PascalCase); {@code Id} as a last resort.
     */
    private static String keyFieldName(EntityIntent target) {
        FieldIntent pk = primaryKeyOf(target);
        return pk == null ? "Id" : IntentNaming.pascalCase(pk.getName());
    }

    /**
     * A platform-owned property of a multilingual entity - the {@code label:} Name the repository
     * recomputes, the process back-references - marked {@code translatable: false} (#9614), so the
     * schema gives it no language column and the entity does not read it through the overlay. A
     * property of an entity that is not multilingual is returned as it is, so its model is unchanged.
     */
    private static Map<String, Object> untranslatedOn(EntityIntent entity, Map<String, Object> property) {
        if (entity.isMultilingual()) {
            property.put("translatable", "false");
        }
        return property;
    }

    /**
     * The synthesized {@code Name} property for an entity with a {@code label:} expression: a stored
     * VARCHAR the generated repository recomputes on every write. Read-only and shown on lists so the
     * display name is first-class everywhere.
     */
    private static Map<String, Object> labelNameProperty(String entityName) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("name", "Name");
        p.put("description", "");
        p.put("tooltip", "");
        p.put("dataName", IntentNaming.upperSnake(entityName) + "_NAME");
        p.put("dataType", "VARCHAR");
        p.put("dataLength", "512");
        p.put("dataNullable", "true");
        p.put("isReadOnlyProperty", "true");
        p.put("widgetType", "TEXTBOX");
        p.put("widgetLength", "512");
        p.put("widgetIsMajor", "true");
        p.put("auditType", "NONE");
        return p;
    }

    /**
     * The template-ready parts of a {@code label:} expression. Property names are PascalCased to the
     * generated model; a relation part's {@code relation} is the FK property name and {@code property}
     * the target's property - {@code name} resolves to the target's own display label (its authored
     * name field or its synthesized {@code Name}).
     */
    private static List<Map<String, Object>> buildLabelParts(EntityIntent entity, Map<String, EntityIntent> byName) {
        List<Map<String, Object>> parts = new ArrayList<>();
        for (LabelExpression.Part part : LabelExpression.parse(entity.getLabel())) {
            Map<String, Object> map = new LinkedHashMap<>();
            if (part.isLiteral()) {
                map.put("kind", "literal");
                map.put("text", part.literal());
            } else if (part.relation() == null) {
                map.put("kind", "field");
                map.put("property", IntentNaming.pascalCase(part.property()));
            } else {
                map.put("kind", "relation");
                map.put("relation", IntentNaming.pascalCase(part.relation()));
                map.put("property", IntentNaming.pascalCase(part.property()));
            }
            if (part.format() != null && !part.format()
                                              .isBlank()) {
                map.put("format", part.format());
            }
            parts.add(map);
        }
        return parts;
    }

    /**
     * Mark a dropdown / subset property whose label ({@code widgetDropDownValue}) is a {@code number: {
     * stampOn: issue }} field: until the target document is issued that label is a UUID placeholder, so
     * every picker, lookup cell and register over it shows the draft marker instead (issue #7722).
     * Emitted only when true, like every other boolean widget attribute.
     */
    private static void putDraftNumberLabel(Map<String, Object> p, boolean draftNumber) {
        if (draftNumber) {
            p.put("widgetDropDownDocumentNumber", "true");
        }
    }

    /** Whether the target's label field is a {@code number: { stampOn: issue }} field. */
    private static boolean labelIsDraftNumber(EntityIntent target, RelationIntent relation) {
        return target != null && draftNumberProperties(target).contains(labelFieldName(target, relation));
    }

    /**
     * The target's {@code number: { stampOn: issue }} property names (PascalCase) - the fields whose
     * value is a UUID placeholder until their document is issued.
     */
    private static Set<String> draftNumberProperties(EntityIntent target) {
        Set<String> names = new LinkedHashSet<>();
        if (target == null) {
            return names;
        }
        for (FieldIntent field : target.getFields()) {
            if (field.getName() != null && field.getNumber() != null && "issue".equalsIgnoreCase(field.getNumber()
                                                                                                      .getStampOn())) {
                names.add(IntentNaming.pascalCase(field.getName()));
            }
        }
        return names;
    }

    /**
     * The dropdown label of a relation's picker:
     * {@link IntentEntities#labelFieldOf(EntityIntent, RelationIntent)} - the one rule the print
     * scaffold and feeder share - and, only where nothing resolves, the target's key.
     */
    private static String labelFieldName(EntityIntent target, RelationIntent relation) {
        if (target == null) {
            return "Name";
        }
        String label = IntentEntities.viewLabelFieldOf(target, relation);
        return label.isEmpty() ? keyFieldName(target) : label;
    }

    /** Who may read a relation's target of another model by the label it is shown by, or null. */
    private static ToolSupport.ReadRules readRules(IntentGenerationContext context, UsesIntent uses, RelationIntent relation) {
        if (uses == null) {
            return null;
        }
        return CrossModelSupport.readRules(context, uses, relation.getTo(),
                crossModelLabelField(CrossModelSupport.resolve(context, uses, relation.getTo()), relation));
    }

    /**
     * The label of a cross-model relation's picker: the resolved target's own label, but for a target
     * without a {@code Name} the first {@code show:} entry that is one of its properties (#9320).
     */
    public static String crossModelLabelField(CrossModelSupport.TargetInfo info, RelationIntent relation) {
        Set<String> properties = info.propertyNames();
        if (properties == null || relation.getShow() == null || properties.stream()
                                                                          .anyMatch("Name"::equalsIgnoreCase)) {
            return info.labelField();
        }
        for (String name : relation.getShow()) {
            for (String property : properties) {
                if (name != null && property.equalsIgnoreCase(IntentNaming.pascalCase(name.trim()))) {
                    return property;
                }
            }
        }
        return info.labelField();
    }

    /**
     * Declared length, with type-derived defaults ({@code text} -> 4000, {@code uuid} -> 36,
     * {@code month} -> 7, {@code week} -> 8).
     */
    private static Integer fieldLength(FieldIntent field) {
        if (field.getLength() != null) {
            return field.getLength();
        }
        if (field.getType() != null) {
            switch (field.getType()
                         .toLowerCase(Locale.ROOT)) {
                case "text":
                    return TEXT_LENGTH;
                case "uuid":
                    return 36;
                case "month": // YYYY-MM
                    return 7;
                case "week": // YYYY-Www
                    return 8;
                default:
                    break;
            }
        }
        return defaultLength(mapDataType(field.getType()));
    }

    private static String mapDataType(String type) {
        return IntentEntities.sqlType(type); // the one mapping the pipeline shares - see IntentEntities.sqlType
    }

    /**
     * Widget for a field. {@code text}, {@code month} and {@code week} are all stored as
     * {@code VARCHAR}, so they are indistinguishable at the JDBC-type level - their widget is chosen
     * from the logical type (the same reason {@code documentTitle} is special-cased at the call site).
     */
    /**
     * The canonical e-mail regex behind {@code format: email} (#6463). Deliberately pragmatic rather
     * than RFC-complete: one local part, one domain with a dot and a 2+ letter TLD, no whitespace. It
     * is emitted as {@code widgetPattern}, so it must be valid as a Java regex (the generated
     * controller's {@code matches()}) AND as an HTML {@code pattern} - both anchor the whole value.
     */
    private static final String EMAIL_PATTERN = "^[^@\\s]+@[^@\\s]+\\.[A-Za-z]{2,}$";

    /**
     * The shape behind {@code format: iban} (#8302): the electronic form, as the SDK's
     * {@code FieldFormats.IBAN_PATTERN} checks it server-side together with the check digits.
     */
    private static final String IBAN_PATTERN = "^[A-Z]{2}[0-9]{2}[A-Z0-9]{11,30}$";

    /**
     * The shape behind {@code format: url} (#9249): an absolute {@code http} or {@code https} address
     * with a host and no whitespace. Valid as a Java regex and as an HTML {@code pattern}, which the
     * browser compiles with the {@code v} flag - so the slash inside the class is escaped.
     */
    private static final String URL_PATTERN = "^https?://[^\\s\\/?#]+\\S*$";

    /**
     * What a value off {@link #URL_PATTERN} is refused with, seeded into the catalog like an authored
     * one.
     */
    private static final String URL_PATTERN_MESSAGE = "Enter a web address that starts with http:// or https://";

    private static String widgetForField(FieldIntent field, String dataType) {
        // A named format selects the widget (an EMAIL field renders as a type="email" control).
        if ("email".equalsIgnoreCase(field.getFormat())) {
            return "EMAIL";
        }
        if ("url".equalsIgnoreCase(field.getFormat())) {
            return "URL";
        }
        String type = field.getType() == null ? ""
                : field.getType()
                       .toLowerCase(Locale.ROOT);
        switch (type) {
            case "text":
                return "TEXTAREA";
            case "month":
                return "MONTH";
            case "week":
                return "WEEK";
            default:
                return widgetForType(dataType);
        }
    }

    private static String widgetForType(String dataType) {
        switch (dataType) {
            case "INTEGER":
            case "BIGINT":
            case "DECIMAL":
                return "NUMBER";
            case "DATE":
                return "DATE";
            case "TIMESTAMP":
                return "DATETIME-LOCAL";
            case "BOOLEAN":
                return "CHECKBOX";
            case "CLOB":
                return "TEXTAREA";
            case "VARCHAR":
            default:
                return "TEXTBOX";
        }
    }

    private static Integer defaultLength(String dataType) {
        switch (dataType) {
            case "VARCHAR":
                return 100;
            case "DECIMAL":
                return 16;
            case "INTEGER":
            case "BIGINT":
                return 20;
            default:
                return null;
        }
    }

    /**
     * Render the EDM XML shape: entities with their relations interleaved, the perspectives and
     * navigations blocks, then the {@code mxGraphModel} diagram. The mxGraphModel is mandatory, not
     * optional: the EDM editor renders the canvas <b>exclusively</b> by decoding {@code mxGraphModel}
     * (see {@code editor-entity/js/editor.js} - {@code codec.decode(... getElementsByTagName(
     * 'mxGraphModel')[0] ...)}); without it the editor opens to an empty canvas. The diagram is laid
     * out deterministically in a grid so re-generation is byte-stable.
     */
    @SuppressWarnings("unchecked")
    /**
     * The generated property names a Duplicate drops from the cloned header, in authored order. Each is
     * handed back to the create path, which fills it exactly as it would on a hand-made document (a
     * {@code calculatedActionOnCreate}, a {@code defaultValue}).
     *
     * @param entity the duplicable document master
     * @return the PascalCase property names, never null
     */
    private static List<String> duplicateResets(EntityIntent entity) {
        List<String> resets = new ArrayList<>();
        for (String name : entity.getDuplicable()
                                 .getReset()) {
            if (notBlank(name)) {
                resets.add(IntentNaming.pascalCase(name.trim()));
            }
        }
        return resets;
    }

    /** The authored field types a {@code now} default renders in their own shape. */
    private static final Set<String> NOW_SHAPES = Set.of("date", "timestamp", "month", "week");

    /**
     * The constants a Duplicate writes into the cloned header, as {@code {name, shape, js}} entries in
     * authored order. {@code shape} is {@code date} / {@code timestamp} / {@code month} / {@code week}
     * for the {@code now} token - the current moment in the field's own shape, rendered by the shared
     * shell runtime's {@code App.utils.todayAs} against the LOCAL clock - and {@code literal}
     * otherwise, where {@code js} carries the value already coerced to the property's type as a
     * JavaScript literal. The shape is the AUTHORED type, not a narrowing of it: a {@code timestamp}
     * property binds a {@code java.time.Instant} on the server, which the {@code YYYY-MM-DD} a
     * {@code date} shape produces does not fill (#7396).
     *
     * @param entity the duplicable document master
     * @return the entries, never null
     */
    private static List<Map<String, Object>> duplicateDefaults(EntityIntent entity) {
        List<Map<String, Object>> defaults = new ArrayList<>();
        for (Map.Entry<String, String> assignment : entity.getDuplicable()
                                                          .getDefaults()
                                                          .entrySet()) {
            String name = assignment.getKey();
            String value = assignment.getValue();
            if (!notBlank(name) || !notBlank(value)) {
                continue;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", IntentNaming.pascalCase(name.trim()));
            String type = duplicateDefaultType(entity, name.trim());
            if ("now".equals(value.trim())) {
                entry.put("shape", NOW_SHAPES.contains(type) ? type : "date");
                entry.put("js", "");
            } else if (IntentParser.isDuplicateTemplate(value)) {
                // A {field} template of the SOURCE record (#8663): `src` is the record the page copies.
                entry.put("shape", "template");
                entry.put("js", duplicateTemplate(value));
                if (duplicateUnique(entity).contains(entry.get("name"))) {
                    entry.put("unique", "true");
                }
            } else {
                entry.put("shape", "literal");
                entry.put("js", duplicateLiteral(value.trim(), type));
            }
            defaults.add(entry);
        }
        return defaults;
    }

    /**
     * The generated property names of {@code duplicable.unique} (#8663), in authored order: the copy's
     * values for all of them must not be held by an existing record.
     *
     * @param entity the duplicable document master
     * @return the PascalCase property names, never null
     */
    private static List<String> duplicateUnique(EntityIntent entity) {
        List<String> unique = new ArrayList<>();
        for (String name : entity.getDuplicable()
                                 .getUnique()) {
            if (notBlank(name)) {
                unique.add(IntentNaming.pascalCase(name.trim()));
            }
        }
        return unique;
    }

    /** A {@code {field}} placeholder of a {@code duplicable.defaults} template (#8663). */
    private static final java.util.regex.Pattern DUPLICATE_PLACEHOLDER = java.util.regex.Pattern.compile("\\{([^{}]*)\\}");

    /**
     * A {@code duplicable.defaults} template as the JavaScript expression the document page assigns:
     * the literal parts quoted, each {@code {field}} read from the SOURCE record ({@code src}) - an
     * empty value reads as nothing - joined into one string. {@code "{name} (copy)"} becomes
     * {@code (src['Name'] ?? '') + " (copy)"}.
     *
     * @param template the authored template
     * @return the JavaScript expression
     */
    private static String duplicateTemplate(String template) {
        List<String> parts = new ArrayList<>();
        java.util.regex.Matcher placeholder = DUPLICATE_PLACEHOLDER.matcher(template);
        int at = 0;
        while (placeholder.find()) {
            if (placeholder.start() > at) {
                parts.add(STRUCTURED_JSON.toJson(template.substring(at, placeholder.start())));
            }
            parts.add("String(src['" + IntentNaming.pascalCase(placeholder.group(1)
                                                                          .trim())
                    + "'] ?? '')");
            at = placeholder.end();
        }
        if (at < template.length()) {
            parts.add(STRUCTURED_JSON.toJson(template.substring(at)));
        }
        return String.join(" + ", parts);
    }

    /**
     * The authored type of the named field, or {@code integer} for a to-one relation (a default on a
     * relation assigns its raw foreign key). Blank when the name resolves to neither - the parser has
     * already refused that, so generation never has to.
     */
    private static String duplicateDefaultType(EntityIntent entity, String name) {
        for (FieldIntent field : entity.getFields()) {
            if (name.equalsIgnoreCase(field.getName())) {
                return field.getType() == null ? ""
                        : field.getType()
                               .toLowerCase(Locale.ROOT);
            }
        }
        for (RelationIntent relation : entity.getRelations()) {
            if (name.equalsIgnoreCase(relation.getName())) {
                return "integer";
            }
        }
        return "";
    }

    /**
     * A literal {@code duplicable.defaults} value as the JavaScript source the document page assigns: a
     * number for a numeric property, {@code true} / {@code false} for a boolean, a quoted string
     * otherwise. The property's declared type decides, not the value's shape - a string field holding
     * {@code "01"} must stay the string it was authored as.
     */
    private static String duplicateLiteral(String value, String type) {
        switch (type) {
            case "integer":
            case "long":
            case "double":
            case "decimal":
                return value;
            case "boolean":
                return Boolean.toString(Boolean.parseBoolean(value));
            default:
                return STRUCTURED_JSON.toJson(value);
        }
    }

    private static String renderEdmXml(EdmDocument document) {
        Map<String, Object> body = (Map<String, Object>) document.modelJson.get("model");
        List<Map<String, Object>> entities = (List<Map<String, Object>>) body.get("entities");
        List<Map<String, Object>> perspectives = (List<Map<String, Object>>) body.get("perspectives");

        StringBuilder sb = new StringBuilder(8192);
        sb.append("<model");
        appendDocumentAttributes(sb, body);
        sb.append(">\n");
        sb.append(" <entities>\n");
        for (Map<String, Object> entity : entities) {
            sb.append("  <entity");
            List<Map<String, Object>> properties = (List<Map<String, Object>>) entity.getOrDefault("properties", List.of());
            for (Map.Entry<String, Object> attr : entity.entrySet()) {
                if ("properties".equals(attr.getKey())) {
                    continue;
                }
                appendModelAttribute(sb, attr.getKey(), attr.getValue());
            }
            sb.append(">\n");
            for (Map<String, Object> property : properties) {
                sb.append("   <property");
                for (Map.Entry<String, Object> attr : property.entrySet()) {
                    appendModelAttribute(sb, attr.getKey(), attr.getValue());
                }
                sb.append("></property>\n");
            }
            sb.append("  </entity>\n");
            List<Map<String, Object>> relations = document.relationsByEntity.get(entity.get("name"));
            if (relations != null) {
                for (Map<String, Object> relation : relations) {
                    sb.append("  <relation");
                    for (Map.Entry<String, Object> attr : relation.entrySet()) {
                        appendAttribute(sb, attr.getKey(), attr.getValue());
                    }
                    sb.append(">\n  </relation>\n");
                }
            }
        }
        sb.append(" </entities>\n");
        appendUniqueKeys(sb, entities);
        sb.append(" <perspectives>\n");
        for (Map<String, Object> perspective : perspectives) {
            sb.append("  <perspective><name>")
              .append(escapeXmlText(perspective.get("name")))
              .append("</name><label>")
              .append(escapeXmlText(perspective.get("label")))
              .append("</label><icon>")
              .append(escapeXmlText(perspective.get("icon")))
              .append("</icon><order>")
              .append(escapeXmlText(perspective.get("order")))
              .append("</order></perspective>\n");
        }
        sb.append(" </perspectives>\n");
        sb.append(" <navigations>\n");
        sb.append(" </navigations>\n");
        appendMxGraphModel(sb, document, entities);
        sb.append("</model>\n");
        return sb.toString();
    }

    /**
     * The {@code .model} root keys that have their own ELEMENT in the {@code .edm} and so are not also
     * written as an attribute of {@code <model>}.
     */
    /**
     * The field types a {@code checks: compare} entry compares by numeric value rather than as a
     * temporal.
     */
    private static final Set<String> NUMERIC_FIELD_TYPES = Set.of("integer", "int", "long", "decimal", "double");

    private static final Set<String> DOCUMENT_ELEMENT_KEYS = Set.of("entities", "perspectives", "navigations");

    /**
     * Emit the DOCUMENT-level metadata as attributes of the {@code <model>} element: the identity
     * scalars ({@code title}, {@code description}, {@code icon}) verbatim, and the structured values
     * ({@code languages}, {@code widgets}, {@code customActionLabels}, {@code customActionTexts},
     * {@code processTaskLabels}, {@code reports}) as JSON strings - the same flat-attribute mechanism
     * the entity/property level uses, for the same reason: a flat attribute survives both the mxGraph
     * cell round-trip of a live editor save and the {@code .edm}-to-{@code .model} regeneration, which
     * a nested element would not.
     *
     * <p>
     * Without this the {@code <model>} element carried NO attributes at all, so everything the
     * {@code .model} said above its entities had no representation in the {@code .edm} and a save
     * simply deleted it (#6882) - the entity/property half of the same defect was #6826. The loss was
     * silent and the worst of it invisible: {@code languages} gone downgrades a multilingual
     * application to monolingual, and the two label maps gone replaces every custom-action and
     * user-task caption with its raw identifier.
     *
     * <p>
     * A non-scalar with no entry in {@link #STRUCTURED_ATTRIBUTES} cannot be written and is REPORTED
     * rather than dropped quietly - that silence is what let this ship. {@code EdmModelRoundTripIT}
     * enumerates the whole document, so it fails on such a key too.
     *
     * @param sb the buffer
     * @param body the {@code .model} root
     */
    private static void appendDocumentAttributes(StringBuilder sb, Map<String, Object> body) {
        for (Map.Entry<String, Object> attr : body.entrySet()) {
            String key = attr.getKey();
            if (DOCUMENT_ELEMENT_KEYS.contains(key)) {
                continue;
            }
            Object value = attr.getValue();
            if ((value instanceof Iterable || value instanceof Map) && !STRUCTURED_ATTRIBUTES.contains(key)) {
                LOGGER.warn(
                        "Document-level model value [{}] has no .edm representation and is lost when a diagram is saved -"
                                + " add it to STRUCTURED_ATTRIBUTES (and to EdmModelTransformation's MODEL_STRUCTURED)",
                        LoggedValue.of(key));
                continue;
            }
            appendModelAttribute(sb, key, value);
        }
    }

    /**
     * The composite business keys, as {@code <uniqueKey>} entries of the top-level
     * {@code <constraints>} section.
     *
     * <p>
     * The section is named for constraints rather than for keys so that a later constraint kind is a
     * new entry beside {@code <uniqueKey>}, not a second section. Top-level, beside
     * {@code <perspectives>} and {@code <navigations>}, rather than nested in the entity - which is
     * what lets the EDM modeler carry them at all. The modeler renders the canvas by decoding
     * {@code <mxGraphModel>} and never reads the {@code <entities>} section, so a key nested there
     * would have to live on an entity CELL, where it would be the first non-scalar value on a path
     * whose generic codec has only ever seen attributes. The perspectives take the other route - an
     * array on the graph model, loaded from the raw XML - and so does this.
     *
     * <p>
     * Without this section a model authored from an intent, opened in the modeler and saved for any
     * unrelated reason, would come back with its keys gone: the save regenerates the {@code .model}
     * from the {@code .edm}, and what the {@code .edm} cannot say is simply lost.
     *
     * @param sb the buffer
     * @param entities the built entities
     */
    private static void appendUniqueKeys(StringBuilder sb, List<Map<String, Object>> entities) {
        List<Map<String, Object>> keys = new ArrayList<>();
        for (Map<String, Object> entity : entities) {
            Object declared = entity.get("uniqueConstraints");
            if (declared instanceof List<?> list) {
                for (Object element : list) {
                    if (element instanceof Map<?, ?> constraint) {
                        Map<String, Object> key = new LinkedHashMap<>();
                        key.put("entity", entity.get("name"));
                        key.put("name", constraint.get("name"));
                        key.put("properties", constraint.get("properties"));
                        key.put("message", constraint.get("message"));
                        keys.add(key);
                    }
                }
            }
        }
        if (keys.isEmpty()) {
            return; // an .edm without keys stays byte-identical to one generated before they existed
        }
        sb.append(" <constraints>\n");
        for (Map<String, Object> key : keys) {
            sb.append("  <uniqueKey><entity>")
              .append(escapeXmlText(key.get("entity")))
              .append("</entity><name>")
              .append(escapeXmlText(key.get("name")))
              .append("</name><properties>")
              .append(escapeXmlText(key.get("properties")))
              .append("</properties><message>")
              .append(escapeXmlText(key.get("message")))
              .append("</message></uniqueKey>\n");
        }
        sb.append(" </constraints>\n");
    }

    /** Entity box width and row heights for the deterministic grid layout. */
    private static final int CELL_WIDTH = 200;
    private static final int TITLE_HEIGHT = 28;
    private static final int ROW_HEIGHT = 26;
    private static final int GRID_COLUMNS = 3;
    private static final int COLUMN_GAP = 80;
    private static final int ROW_GAP = 40;
    private static final int GRID_ORIGIN = 20;

    /**
     * Append the {@code mxGraphModel} the EDM editor decodes to render the canvas: one
     * {@code style="entity"} vertex per entity carrying an {@code <Entity>} value, a child vertex per
     * property carrying a {@code <Property>} value, and one edge per foreign-key relation linking the
     * owner's FK property to the target entity's primary-key property. Entities are placed in a fixed
     * grid so the output is deterministic across regenerations.
     */
    private static void appendMxGraphModel(StringBuilder sb, EdmDocument document, List<Map<String, Object>> entities) {
        // Pre-compute cell ids and the per-entity primary-key property cell id (edge targets).
        Map<String, String> entityCellId = new HashMap<>();
        Map<String, Map<String, String>> propertyCellId = new HashMap<>();
        Map<String, String> pkCellIdByEntity = new HashMap<>();
        for (Map<String, Object> entity : entities) {
            String name = (String) entity.get("name");
            String entCell = "ent_" + sanitizeId(name);
            entityCellId.put(name, entCell);
            Map<String, String> props = new LinkedHashMap<>();
            List<Map<String, Object>> properties = propertiesOf(entity);
            for (Map<String, Object> property : properties) {
                String propName = (String) property.get("name");
                String propCell = entCell + "_p_" + sanitizeId(propName);
                props.put(propName, propCell);
                if ("true".equals(property.get("dataPrimaryKey")) && !pkCellIdByEntity.containsKey(name)) {
                    pkCellIdByEntity.put(name, propCell);
                }
            }
            propertyCellId.put(name, props);
        }

        // Placement pass: pick an entity order that clusters FK-related entities, then pack each into
        // the currently shortest column. Emission below still walks `entities` in declaration order (so
        // the XML element order stays stable across regenerations); positions come from this map.
        Map<String, int[]> placement = placeEntities(entities, document);

        sb.append(" <mxGraphModel>\n  <root>\n");
        sb.append("   <mxCell id=\"0\"/>\n");
        sb.append("   <mxCell id=\"1\" parent=\"0\"/>\n");

        for (Map<String, Object> entity : entities) {
            String name = (String) entity.get("name");
            List<Map<String, Object>> properties = propertiesOf(entity);
            int[] pos = placement.get(name);
            int x = pos[0];
            int y = pos[1];
            int height = pos[2];

            String cellStyle = entityCellStyle(entity.get("type"));
            sb.append("   <mxCell id=\"")
              .append(entityCellId.get(name))
              .append("\" style=\"")
              .append(cellStyle)
              .append("\" parent=\"1\" vertex=\"1\">\n");
            appendEntityValue(sb, entity);
            sb.append("    <mxGeometry x=\"")
              .append(x)
              .append("\" y=\"")
              .append(y)
              .append("\" width=\"")
              .append(CELL_WIDTH)
              .append("\" height=\"")
              .append(height)
              .append("\" as=\"geometry\"><mxRectangle width=\"")
              .append(CELL_WIDTH)
              .append("\" height=\"")
              .append(TITLE_HEIGHT)
              .append("\" as=\"alternateBounds\"/></mxGeometry>\n");
            sb.append("   </mxCell>\n");

            // A PROJECTION entity's property rows carry the dedicated projectionproperty style, exactly
            // as the EDM editor serializes them; PRIMARY/DEPENDENT/SETTING children keep the default
            // vertex style (the editor does not restyle their children either).
            String propStyleAttr = "projection".equals(cellStyle) ? " style=\"projectionproperty\"" : "";
            int propIndex = 0;
            for (Map<String, Object> property : properties) {
                sb.append("   <mxCell id=\"")
                  .append(propertyCellId.get(name)
                                        .get(property.get("name")))
                  .append("\"")
                  .append(propStyleAttr)
                  .append(" parent=\"")
                  .append(entityCellId.get(name))
                  .append("\" vertex=\"1\" connectable=\"0\">\n");
                appendPropertyValue(sb, property);
                sb.append("    <mxGeometry y=\"")
                  .append(TITLE_HEIGHT + propIndex * ROW_HEIGHT)
                  .append("\" width=\"")
                  .append(CELL_WIDTH)
                  .append("\" height=\"")
                  .append(ROW_HEIGHT)
                  .append("\" as=\"geometry\"/>\n");
                sb.append("   </mxCell>\n");
                propIndex++;
            }
        }

        // Edges: owner FK property -> target entity primary-key property.
        for (Map.Entry<String, List<Map<String, Object>>> entry : document.relationsByEntity.entrySet()) {
            String owner = entry.getKey();
            for (Map<String, Object> relation : entry.getValue()) {
                String property = (String) relation.get("property");
                String referenced = (String) relation.get("referenced");
                String source = propertyCellId.getOrDefault(owner, Map.of())
                                              .get(property);
                String target = pkCellIdByEntity.get(referenced);
                if (source == null || target == null) {
                    continue;
                }
                sb.append("   <mxCell id=\"edge_")
                  .append(sanitizeId(owner))
                  .append("_")
                  .append(sanitizeId(property))
                  .append("\" parent=\"1\" source=\"")
                  .append(source)
                  .append("\" target=\"")
                  .append(target)
                  .append("\" edge=\"1\"><mxGeometry relative=\"1\" as=\"geometry\"/></mxCell>\n");
            }
        }

        sb.append("  </root>\n </mxGraphModel>\n");
    }

    /**
     * Compute the {@code [x, y, height]} grid position of every entity. Entities are visited in a
     * relationship-aware order - a breadth-first walk over the (undirected) FK graph seeded in
     * declaration order - so connected entities are laid out consecutively and land near each other;
     * each is then packed into the currently shortest of the {@link #GRID_COLUMNS} columns so the
     * columns stay balanced regardless of how tall individual cards are. Deterministic: the seed order
     * and the shortest-column tie-break (lowest index) are both stable.
     */
    private static Map<String, int[]> placeEntities(List<Map<String, Object>> entities, EdmDocument document) {
        Map<String, List<Map<String, Object>>> byName = new LinkedHashMap<>();
        for (Map<String, Object> entity : entities) {
            byName.put((String) entity.get("name"), propertiesOf(entity));
        }
        List<String> order = relationshipOrder(byName.keySet(), document);

        int[] columnBottom = new int[GRID_COLUMNS];
        for (int i = 0; i < GRID_COLUMNS; i++) {
            columnBottom[i] = GRID_ORIGIN;
        }
        Map<String, int[]> placement = new HashMap<>();
        for (String name : order) {
            int column = shortestColumn(columnBottom);
            int x = GRID_ORIGIN + column * (CELL_WIDTH + COLUMN_GAP);
            int y = columnBottom[column];
            int height = TITLE_HEIGHT + ROW_HEIGHT * Math.max(byName.get(name)
                                                                    .size(),
                    1);
            columnBottom[column] = y + height + ROW_GAP;
            placement.put(name, new int[] {x, y, height});
        }
        return placement;
    }

    /**
     * A breadth-first ordering of the entities over the undirected FK graph, seeded in declaration
     * order, so each connected cluster of entities comes out contiguously (and any entity with no
     * relations still appears, in declaration order).
     */
    private static List<String> relationshipOrder(Set<String> names, EdmDocument document) {
        Map<String, List<String>> adjacency = new LinkedHashMap<>();
        for (String name : names) {
            adjacency.put(name, new ArrayList<>());
        }
        for (Map.Entry<String, List<Map<String, Object>>> entry : document.relationsByEntity.entrySet()) {
            String owner = entry.getKey();
            for (Map<String, Object> relation : entry.getValue()) {
                String referenced = (String) relation.get("referenced");
                if (adjacency.containsKey(owner) && adjacency.containsKey(referenced)) {
                    adjacency.get(owner)
                             .add(referenced);
                    adjacency.get(referenced)
                             .add(owner);
                }
            }
        }
        List<String> order = new ArrayList<>(names.size());
        Set<String> seen = new HashSet<>();
        for (String seed : names) {
            if (seen.contains(seed)) {
                continue;
            }
            Queue<String> queue = new java.util.ArrayDeque<>();
            queue.add(seed);
            seen.add(seed);
            while (!queue.isEmpty()) {
                String current = queue.poll();
                order.add(current);
                for (String neighbour : adjacency.get(current)) {
                    if (seen.add(neighbour)) {
                        queue.add(neighbour);
                    }
                }
            }
        }
        return order;
    }

    /** Index of the column whose stacked cards currently reach the smallest Y (ties: lowest index). */
    private static int shortestColumn(int[] columnBottom) {
        int best = 0;
        for (int i = 1; i < columnBottom.length; i++) {
            if (columnBottom[i] < columnBottom[best]) {
                best = i;
            }
        }
        return best;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> propertiesOf(Map<String, Object> entity) {
        return (List<Map<String, Object>>) entity.getOrDefault("properties", List.of());
    }

    /**
     * The mxGraph cell style string the EDM editor colors an entity by. The editor keys the cell colour
     * on the {@code style} attribute alone (blue {@code entity} / darker-blue {@code dependent} / grey
     * {@code setting} / purple {@code projection}), reconciling it from {@code entityType} only when
     * the entity dialog re-saves - never on load. So an intent-generated {@code .edm} must emit the
     * same per-type style a hand-modeled one carries, or every entity loads as the default blue
     * {@code entity}.
     */
    private static String entityCellStyle(Object entityType) {
        if ("DEPENDENT".equals(entityType)) {
            return "dependent";
        }
        if ("SETTING".equals(entityType)) {
            return "setting";
        }
        if ("PROJECTION".equals(entityType)) {
            return "projection";
        }
        return "entity";
    }

    /**
     * The {@code <Entity>} cell value. {@code type="Entity"} is the constant cell-kind marker the
     * editor keys on; the PRIMARY/DEPENDENT/SETTING/PROJECTION distinction is carried in
     * {@code entityType} (omitted only for PRIMARY, the editor's default), matching the editor's own
     * serializer.
     */
    private static void appendEntityValue(StringBuilder sb, Map<String, Object> entity) {
        sb.append("    <Entity");
        appendAttribute(sb, "name", entity.get("name"));
        // PRIMARY is the editor's default (omitted); DEPENDENT, SETTING and PROJECTION are carried
        // explicitly so the EDM editor restyles the cell and the template engine routes the entity
        // correctly. Without the PROJECTION marker a cross-model reference (e.g. PaymentMethod) rendered
        // as a plain PRIMARY entity box - indistinguishable from an owned entity, and the editor would
        // treat it as manageable local state.
        Object entityType = entity.get("type");
        if ("DEPENDENT".equals(entityType) || "SETTING".equals(entityType) || "PROJECTION".equals(entityType)) {
            appendAttribute(sb, "entityType", entityType);
        }
        // Every remaining entity attribute rides the cell value, so a live EDM-editor open->save preserves
        // it: serializer.js re-serializes the DECODED cell, not the <entities> block, and would otherwise
        // drop any attribute the cell did not carry (the intent-era attributes "wholesale" of #6826) -
        // scalars verbatim, the structured values (rollupGuards, checks, ...) as JSON attributes (a flat
        // attribute survives mxGraph's codec, a nested element would not). 'name' is already emitted above;
        // 'type' is the mxObjectCodec class marker emitted below (the entity's own type rides as
        // 'entityType'); 'properties' are child cells, not attributes.
        for (Map.Entry<String, Object> attr : entity.entrySet()) {
            String key = attr.getKey();
            if ("name".equals(key) || "type".equals(key) || "properties".equals(key)) {
                continue;
            }
            appendModelAttribute(sb, key, attr.getValue());
        }
        appendAttribute(sb, "type", "Entity");
        sb.append(" as=\"value\"/>\n");
    }

    /** The {@code <Property>} cell value - the property's scalar attributes verbatim. */
    private static void appendPropertyValue(StringBuilder sb, Map<String, Object> property) {
        sb.append("    <Property");
        for (Map.Entry<String, Object> attr : property.entrySet()) {
            appendModelAttribute(sb, attr.getKey(), attr.getValue());
        }
        // The EDM editor's "Not null" checkbox binds to dataNotNull, not dataNullable (dataNullable is
        // only the checkbox's derived serializer output). A NOT NULL column must therefore carry
        // dataNotNull="true" in the mxGraph cell exactly as a hand-modeled .edm does, or the editor loads
        // the checkbox unchecked and a re-save recomputes dataNullable="true", silently dropping the NOT
        // NULL constraint (#6332). Emit it for every not-null property (required fields, primary keys,
        // required / composition foreign keys - all carry dataNullable="false").
        if ("false".equals(property.get("dataNullable"))) {
            appendAttribute(sb, "dataNotNull", "true");
        }
        sb.append(" as=\"value\"/>\n");
    }

    /** mxGraph cell ids must be attribute-safe and stable; keep only word characters. */
    private static String sanitizeId(String raw) {
        return raw == null ? "" : raw.replaceAll("[^A-Za-z0-9_]", "_");
    }

    /**
     * The document/entity/property attributes whose value is a List/Map. They are emitted into the
     * {@code .edm} as a JSON string in a flat attribute (never dropped, never a nested element) so the
     * {@code .edm} stays a lossless source for the derived {@code .model}: a flat attribute survives
     * both the mxGraph cell-value round-trip of a live editor save and the
     * {@code .edm}-to-{@code .model} regeneration, which a nested element would not - #6826, and #6882
     * for the document level. {@code EdmModelTransformation} (ide-template) parses these keys back into
     * objects.
     *
     * <p>
     * {@code uniqueConstraints} is deliberately NOT here: the composite-unique-key modeler feature owns
     * it, emitting a top-level {@code <constraints>}/{@code <uniqueKey>} section that
     * {@code EdmModelTransformation} rebuilds into {@code uniqueConstraints}. Emitting it here too
     * would write it twice and round-trip it as a duplicate.
     */
    // The singular "rollupGuard" is no longer emitted (#7448 made it a list) but stays here so an .edm
    // authored before that keeps round-tripping as an object rather than a JSON string.
    private static final Set<String> STRUCTURED_ATTRIBUTES = Set.of("rollupGuards", "rollupGuard", "checks", "labelParts", "aggregateKeys",
            "groupingKeys", "relatedEntities", "scopedCalendars", "agreeGuards", "lifecycleStatusNameList", "duplicateReset",
            "duplicateDefaults", "lookupColumns", "languages", "widgets", "customActionLabels", "customActionTexts", "generateRefusals",
            "processTaskLabels", "mailTexts", "writtenTexts", "singleFlags", "reports", "collectionColumns", "roundToLoads",
            "resolveCopies", "share", "tools", "widgetDependsOnMore");

    /**
     * Compact, non-HTML-escaping JSON for the structured {@code .edm} attributes. Compact so the value
     * carries no structural newlines (XML attribute-value normalization would turn them into spaces),
     * and HTML-escaping is off so the {@code .edm} reads cleanly - {@code EdmModelTransformation}
     * accepts either form, and the round-trip is asserted on parsed structure, not bytes.
     */
    private static final Gson STRUCTURED_JSON = new GsonBuilder().disableHtmlEscaping()
                                                                 .create();

    /**
     * Emit one model attribute: a known structured value as a JSON string, an unknown non-scalar
     * skipped (kept {@code .model}-only, defensively), and a scalar verbatim - matching the pre-#6826
     * scalar behaviour (a null scalar still renders as an empty attribute).
     */
    private static void appendModelAttribute(StringBuilder sb, String key, Object value) {
        if (STRUCTURED_ATTRIBUTES.contains(key)) {
            if (value != null) {
                appendStructuredAttribute(sb, key, value);
            }
            return;
        }
        if (value instanceof Iterable || value instanceof Map) {
            return;
        }
        appendAttribute(sb, key, value);
    }

    /** Emit a structured value as a JSON string attribute (XML-escaped by {@link #appendAttribute}). */
    private static void appendStructuredAttribute(StringBuilder sb, String key, Object value) {
        appendAttribute(sb, key, STRUCTURED_JSON.toJson(value));
    }

    private static void appendAttribute(StringBuilder sb, String key, Object value) {
        sb.append(' ')
          .append(key)
          .append("=\"")
          .append(escapeXml(value == null ? "" : value.toString()))
          .append("\"");
    }

    private static String escapeXmlText(Object value) {
        return escapeXml(value == null ? "" : value.toString());
    }

    private static String escapeXml(String raw) {
        StringBuilder sb = new StringBuilder(raw.length() + 8);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '&':
                    sb.append("&amp;");
                    break;
                case '<':
                    sb.append("&lt;");
                    break;
                case '>':
                    sb.append("&gt;");
                    break;
                case '"':
                    sb.append("&quot;");
                    break;
                case '\'':
                    sb.append("&apos;");
                    break;
                default:
                    sb.append(c);
                    break;
            }
        }
        return sb.toString();
    }

}
