/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.parser;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import javax.lang.model.SourceVersion;

import org.eclipse.dirigible.components.intent.generator.ArrivalSupport;
import org.eclipse.dirigible.components.intent.generator.EventBinding;
import org.eclipse.dirigible.components.intent.generator.CaptureSupport;
import org.eclipse.dirigible.components.intent.generator.CheckMessageParams;
import org.eclipse.dirigible.components.intent.generator.ImportSupport;
import org.eclipse.dirigible.components.intent.generator.IntegrationSupport;
import org.eclipse.dirigible.components.intent.generator.ExportSupport;
import org.eclipse.dirigible.components.intent.generator.IntentEntities;
import org.eclipse.dirigible.components.intent.generator.action.ActionPlaceholders;
import org.eclipse.dirigible.components.intent.generator.FileNameSupport;
import org.eclipse.dirigible.components.intent.generator.FollowsSupport;
import org.eclipse.dirigible.components.intent.generator.NotificationSupport;
import org.eclipse.dirigible.components.intent.generator.NotifySupport;
import org.eclipse.dirigible.components.intent.generator.PayloadSupport;
import org.eclipse.dirigible.components.intent.generator.PermissionSupport;
import org.eclipse.dirigible.components.intent.generator.PickableSupport;
import org.eclipse.dirigible.components.intent.generator.PostSetSupport;
import org.eclipse.dirigible.components.intent.generator.ProcessAssigneeSupport;
import org.eclipse.dirigible.components.intent.generator.ProcessParallelSupport;
import org.eclipse.dirigible.components.intent.generator.ProcessResilienceSupport;
import org.eclipse.dirigible.components.intent.generator.ClaimSupport;
import org.eclipse.dirigible.components.intent.generator.SetFieldSupport;
import org.eclipse.dirigible.components.intent.generator.CheckSupport;
import org.eclipse.dirigible.components.intent.generator.CronSupport;
import org.eclipse.dirigible.components.intent.generator.ReportItemsSupport;
import org.eclipse.dirigible.components.intent.generator.ResolvePathSupport;
import org.eclipse.dirigible.components.intent.generator.ProcessWaitSupport;
import org.eclipse.dirigible.components.intent.generator.IntentNaming;
import org.eclipse.dirigible.components.intent.generator.ScheduleSupport;
import org.eclipse.dirigible.components.intent.generator.StatementSupport;
import org.eclipse.dirigible.components.intent.generator.StepEventSupport;
import org.eclipse.dirigible.components.intent.generator.ToOneWalk;
import org.eclipse.dirigible.components.intent.generator.TriggerSupport;
import org.eclipse.dirigible.components.intent.model.ActionCallIntent;
import org.eclipse.dirigible.components.intent.model.ActionIntent;
import org.eclipse.dirigible.components.intent.model.BannerIntent;
import org.eclipse.dirigible.components.intent.model.BannerRelatedIntent;
import org.eclipse.dirigible.components.intent.model.ActionPromptIntent;
import org.eclipse.dirigible.components.intent.model.ActionPromptOptionIntent;
import org.eclipse.dirigible.components.intent.model.AggregateIntent;
import org.eclipse.dirigible.components.intent.model.CustomWidgetIntent;
import org.eclipse.dirigible.components.intent.model.DependsOnIntent;
import org.eclipse.dirigible.components.intent.model.DuplicateIntent;
import org.eclipse.dirigible.components.intent.model.NumberIntent;
import org.eclipse.dirigible.components.intent.model.CalendarIntent;
import org.eclipse.dirigible.components.intent.model.CheckIntent;
import org.eclipse.dirigible.components.intent.model.PostIntent;
import org.eclipse.dirigible.components.intent.model.PostingIntent;
import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.EscalateIntent;
import org.eclipse.dirigible.components.intent.model.FieldIntent;
import org.eclipse.dirigible.components.intent.model.FormActionIntent;
import org.eclipse.dirigible.components.intent.model.FormIntent;
import org.eclipse.dirigible.components.intent.model.FormItemsIntent;
import org.eclipse.dirigible.components.intent.model.GeneratesIntent;
import org.eclipse.dirigible.components.intent.model.CreateItemsIntent;
import org.eclipse.dirigible.components.intent.model.GeneratesItemsIntent;
import org.eclipse.dirigible.components.intent.model.GeneratesLinkIntent;
import org.eclipse.dirigible.components.intent.model.PromptFieldIntent;
import org.eclipse.dirigible.components.intent.model.InboundIntent;
import org.eclipse.dirigible.components.intent.model.InboundSourceIntent;
import org.eclipse.dirigible.components.intent.model.IntegrationIntent;
import org.eclipse.dirigible.components.intent.model.GenerateChildIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.LabelExpression;
import org.eclipse.dirigible.components.intent.model.LifecycleEdgeIntent;
import org.eclipse.dirigible.components.intent.model.LifecycleIntent;
import org.eclipse.dirigible.components.intent.model.LifecycleStages;
import org.eclipse.dirigible.components.intent.model.NotificationIntent;
import org.eclipse.dirigible.components.intent.model.OrderByIntent;
import org.eclipse.dirigible.components.intent.model.OutboundIntent;
import org.eclipse.dirigible.components.intent.model.OutboundTargetIntent;
import org.eclipse.dirigible.components.intent.model.PeriodIntent;
import org.eclipse.dirigible.components.intent.model.PeriodLockIntent;
import org.eclipse.dirigible.components.intent.model.PermissionIntent;
import org.eclipse.dirigible.components.intent.model.PickableIntent;
import org.eclipse.dirigible.components.intent.model.ProcessIntent;
import org.eclipse.dirigible.components.intent.model.ProcessVarIntent;
import org.eclipse.dirigible.components.intent.model.PostingRuleSelector;
import org.eclipse.dirigible.components.intent.model.RelatedIntent;
import org.eclipse.dirigible.components.intent.model.RefreshIntent;
import org.eclipse.dirigible.components.intent.model.RelationIntent;
import org.eclipse.dirigible.components.intent.model.ResolveIntent;
import org.eclipse.dirigible.components.intent.model.ShareIntent;
import org.eclipse.dirigible.components.intent.model.SlotsIntent;
import org.eclipse.dirigible.components.intent.model.ReportIntent;
import org.eclipse.dirigible.components.intent.model.ReportNotExistsIntent;
import org.eclipse.dirigible.components.intent.generator.report.ReportHaving;
import org.eclipse.dirigible.components.intent.generator.report.ReportMoments;
import org.eclipse.dirigible.components.intent.generator.report.ReportUnion;
import org.eclipse.dirigible.components.intent.model.ReportUnionMemberIntent;
import org.eclipse.dirigible.components.intent.model.ReportAgingIntent;
import org.eclipse.dirigible.components.intent.model.ReportParameterIntent;
import org.eclipse.dirigible.components.intent.model.ReportPeriodIntent;
import org.eclipse.dirigible.components.intent.model.StatementLineIntent;
import org.eclipse.dirigible.components.intent.model.ExpansionIntent;
import org.eclipse.dirigible.components.intent.model.RollupIntent;
import org.eclipse.dirigible.components.intent.model.ScheduleConditionIntent;
import org.eclipse.dirigible.components.intent.model.SettlementIntent;
import org.eclipse.dirigible.components.intent.model.ScheduleIntent;
import org.eclipse.dirigible.components.intent.model.SeedIntent;
import org.eclipse.dirigible.components.intent.model.SingleIntent;
import org.eclipse.dirigible.components.intent.model.StatusStampIntent;
import org.eclipse.dirigible.components.intent.model.StepIntent;
import org.eclipse.dirigible.components.intent.model.TransitionIntent;
import org.eclipse.dirigible.components.intent.model.UniqueIntent;
import org.eclipse.dirigible.components.intent.model.UniqueKeyIntent;
import org.eclipse.dirigible.components.intent.model.WidgetIntent;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.Mark;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.error.YAMLException;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonSyntaxException;
import com.google.gson.ToNumberPolicy;

/**
 * Parses the YAML payload of a {@code .intent} file into an {@link IntentModel} tree. SnakeYAML
 * loads the document into a generic map; that map is then round-tripped through a plain Gson
 * instance (see {@link #GSON}) so the typed-POJO mapping stays in a single place.
 *
 * <p>
 * SafeConstructor blocks the {@code !!type} / {@code !!new} tags - YAML deserialisation of intents
 * authored by an LLM or pasted from the web must never become a code-execution surface.
 *
 * <p>
 * Structural validation runs after deserialisation: duplicate names, dangling relation targets,
 * unknown field / relation / step kinds, and dangling form-entity references are surfaced via
 * {@link IntentValidationException}. The set of {@link IntentValidationException#getIssues()
 * issues} carries every problem found in one pass rather than failing fast - a usable error message
 * lists everything the author needs to fix.
 */
public final class IntentParser {

    private static final Set<String> FIELD_TYPES = Set.of("string", "text", "integer", "int", "long", "decimal", "double", "boolean",
            "date", "timestamp", "uuid", "month", "week");
    /**
     * Primary keys must be an integer type - the Dirigible model convention is integer identifiers
     * (auto-increment), and a non-integer auto-increment column is invalid SQL on most databases.
     */
    private static final Set<String> INTEGER_PK_TYPES = Set.of("integer", "int", "long");

    /** The comparisons a {@code checks: compare} entry may declare. */
    private static final Set<String> COMPARE_OPS = Set.of("ge", "gt", "le", "lt", "eq", "ne");

    /** Numeric field types a sum roll-up (its field / {@code of} / capacity / balance) may use. */
    private static final Set<String> NUMERIC_TYPES = Set.of("integer", "int", "long", "decimal", "double");
    private static final Set<String> RELATION_KINDS = Set.of("oneToMany", "manyToOne", "oneToOne", "manyToMany", "subset");
    /** Implemented entity {@code function} values (lower-cased), selecting the entity's UI template. */
    private static final Set<String> ENTITY_FUNCTIONS =
            Set.of("document", "documentitem", "master", "detail", "list", "setting", "calendar", "attachment", "snapshot");
    /**
     * Entity {@code function} values whose template is reserved but not yet shipped (gated with a
     * message).
     */
    private static final Set<String> ENTITY_FUNCTIONS_RESERVED = Set.of("board", "gantt", "timeline");
    /** Implemented field {@code function} values (lower-cased). */
    private static final Set<String> FIELD_FUNCTIONS = Set.of("documenttitle");
    /** Implemented relation {@code function} values (lower-cased). */
    private static final Set<String> RELATION_FUNCTIONS = Set.of("entitystatus");
    private static final Set<String> STEP_KINDS = Set.of("userTask", "serviceTask", "decision", "script", "wait", "parallel", "end");
    /**
     * The args each step kind reads - the vocabulary {@code validateStepArgs} enforces. AUTHORED, not
     * reflected: {@code args} is a map, so nothing can derive it. Every entry mirrors what the parser,
     * the BPMN generator and the glue supports actually consult for that kind, and {@code next} (an
     * explicit successor overriding the linear chain) is read on every step. A {@code script} shares
     * the service task's actions - {@code ServiceTaskHandlerGenerator} scaffolds both from the same
     * keys.
     */
    private static final Map<String, Set<String>> STEP_ARGS_BY_KIND = Map.of("userTask",
            Set.of("assignee", "form", "timeout", "expire", "setRelationField", "set", "value", "next", "separateFrom", "extraRoles",
                    "onClaim", "onUnclaim"),
            "serviceTask",
            Set.of("setField", "clearField", "setRelationField", "set", "value", "call", "delegate", "fields", "javaHandler", "notify",
                    "next", "retry", "onError", "produces", "uses"),
            "script",
            Set.of("setField", "clearField", "setRelationField", "set", "value", "call", "delegate", "fields", "javaHandler", "notify",
                    "next"),
            "decision", Set.of("if", "then", "else", "next"), "wait",
            Set.of("after", "onCreate", "onUpdate", "onTransition", "via", "when", "next"), "parallel", Set.of("branches", "next"), "end",
            Set.of("next"));
    /** Every arg the DSL knows, on any kind - anything else is a typo, not a misplacement. */
    private static final Set<String> KNOWN_STEP_ARGS = STEP_ARGS_BY_KIND.values()
                                                                        .stream()
                                                                        .flatMap(Set::stream)
                                                                        .collect(java.util.stream.Collectors.toUnmodifiableSet());
    /**
     * Args whose wrong-kind use is already reported, with a message that explains what the feature
     * needs, by the validator that owns it - so {@code validateStepArgs} stays quiet about them rather
     * than adding a second, blunter line.
     */
    private static final Set<String> STEP_ARGS_CHECKED_BY_KIND_ELSEWHERE =
            Set.of("setField", "clearField", "setRelationField", "set", "delegate", "notify", "timeout", "expire");
    /**
     * Entity events a declarative-glue item (notification, integration, departure, process trigger) can
     * bind to. {@code onTransition} is the STATUS axis - a workflow setter, a {@code transitions:}
     * button and a {@code generates} completion hook publish {@code -transitioned} and never
     * {@code -updated}, so without it the whole update half of the DSL was deaf to every status the
     * system itself writes. {@code onNotifyFailed} is the DELIVERY axis (#7023) - a notify block is
     * fail-soft, so a mail that never left was a server log line and nothing a construct could observe.
     */
    private static final Set<String> EVENT_KINDS =
            Set.of("onCreate", "onUpdate", "onDelete", "onTransition", EventBinding.ON_NOTIFY_FAILED);

    /**
     * What a step that declares {@code retry:} / {@code onError:} on an unsupported service-task shape
     * is told. Naming the two supported shapes matters more than naming the one that was used: the
     * author's next move is either to bind the work with {@code delegate:} or to accept that a status
     * write is refused synchronously on purpose - see {@link #validateStepResilience}.
     */
    private static final String STEP_RESILIENCE_SHAPE_ISSUE =
            " declares %s but is neither a `delegate:` nor a `notify:` service task - step resilience applies to those two"
                    + " shapes (a check-gated status write is refused synchronously to the person who acted, so its failure must"
                    + " not be routed away)";
    /**
     * What a fan-out send that declares {@code retry:} / {@code onError:} is told. The fan-out is
     * per-row fail-soft by construction, so neither key could ever fire - the delivery outcome is
     * observed instead.
     */
    private static final String STEP_RESILIENCE_FAN_OUT_ISSUE =
            " declares %s on a fan-out notify (forEach) - a fan-out sends per row and is fail-soft per row, so the step never"
                    + " fails and nothing would retry or route; observe the delivery with `outcome:` and an"
                    + " `event: { onNotifyFailed: <Entity> }` consumer";

    /** Topic suffixes the platform itself publishes - an entity phase may not shadow one (#6929). */
    private static final Set<String> RESERVED_PHASES = Set.of("updated", "deleted", "transitioned", "rekeyed");
    /**
     * The process-step half of the glue event axis - each names a <code>{ process, step }</code> pair
     * rather than an entity.
     */
    private static final Set<String> STEP_EVENT_KINDS = Set.of(StepEventSupport.ON_STEP_REACHED, StepEventSupport.ON_STEP_COMPLETED);
    /** Notification delivery channels supported today. */
    private static final Set<String> NOTIFICATION_CHANNELS = Set.of("email");
    /**
     * Documents a notify block may attach (compared lower-cased): {@code print} renders the print
     * template of the record the block is about - which inside a fan-out is the ROW - and
     * {@code recordPrint} renders the fan-out's ANCHOR record instead, once, for every recipient.
     */
    private static final Set<String> NOTIFY_ATTACHMENTS = Set.of("print", "recordprint");
    /** The {@code attach} value that attaches the fan-out's anchor record rather than the row. */
    private static final String ATTACH_RECORD_PRINT = "recordPrint";
    /** The reserved {@code separateFrom} name for the trigger record's personal owner (issue #8560). */
    private static final String SEPARATE_FROM_PERSONAL = "personal";
    /**
     * The reserved placeholder scope that addresses a fan-out's <b>anchor record</b>. Inside a fan-out
     * a bare path resolves against the ROW (unchanged); {@code {record.<field>}} is the only way to
     * reach the record the rows hang off, so which entity a placeholder reads is always written down
     * rather than inferred - implicit mixing is how a message ends up quoting the wrong party's data.
     */
    private static final String RECORD_SCOPE = NotifySupport.RECORD_SCOPE;
    /** The {@code {record.<path>}} placeholders of a subject / body. */
    /** One {@code action == '<value>'} term of a decision condition, optionally parenthesized. */
    private static final java.util.regex.Pattern ACTION_TERM =
            java.util.regex.Pattern.compile("^\\(?\\s*action\\s*==\\s*(['\"])([^'\"]+)\\1\\s*\\)?$");
    private static final java.util.regex.Pattern RECORD_PLACEHOLDER = placeholderOrCondition(RECORD_SCOPE + "\\.[A-Za-z0-9_.]*");
    /**
     * The {@code {escalation.<field>}} placeholders of a subject / body (issue #7276), and the
     * {@code {#if escalation.<field>}} blocks.
     */
    private static final java.util.regex.Pattern ESCALATION_PLACEHOLDER =
            placeholderOrCondition(NotificationSupport.ESCALATION_LOCAL + "\\.[A-Za-z0-9_.]*");
    /**
     * A {@code {path}} placeholder of a notify subject / body - a field or a relation path - or the
     * same path tested by a {@code {#if <path>}} block (#9252), which must resolve exactly as the
     * placeholder does.
     */
    private static final java.util.regex.Pattern NOTIFY_PLACEHOLDER =
            placeholderOrCondition("[A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*)*");
    /**
     * Any {@code {#...}} or {@code {/...}} tag of a notify text: a block's opening or its close
     * (#9252).
     */
    private static final java.util.regex.Pattern NOTIFY_BLOCK_TAG = java.util.regex.Pattern.compile("\\{([#/])([^{}]*)\\}");
    /** A notify path (a field, a relation path ending at a field, or a reserved link token). */
    private static final java.util.regex.Pattern NOTIFY_PATH =
            java.util.regex.Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*)*");
    /** One {@code {...}} interpolation of a {@code fileName:} pattern. */
    private static final java.util.regex.Pattern FILE_NAME_TOKEN = java.util.regex.Pattern.compile("\\{([^{}]*)\\}");
    /** A one-hop path inside a {@code fileName:} token: a field, or a to-one relation and one field. */
    private static final java.util.regex.Pattern FILE_NAME_PATH =
            java.util.regex.Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*)?");
    /** One {@code {...}} placeholder of a {@code call:} action's path or body. */
    private static final java.util.regex.Pattern CALL_PLACEHOLDER = java.util.regex.Pattern.compile("\\{([^{}]*)\\}");

    /** The methods a {@code call:} action may send. */
    private static final Set<String> CALL_METHODS = Set.of("POST", "PUT", "DELETE");
    /** The field types a {@code fileName:} token may carry a {@code :pattern} date format on. */
    private static final Set<String> FILE_NAME_DATE_TYPES = Set.of("date", "timestamp");
    /** Comparison operators a schedule's {@code where} condition may use. */
    private static final Set<String> SCHEDULE_OPERATORS = Set.of("eq", "ne", "gt", "ge", "lt", "le", "like");
    /** HTTP methods an outbound integration may use. */
    private static final Set<String> HTTP_METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE");
    /** Field types an effective-dated lookup may use as a period bound or as the covered date. */
    private static final Set<String> RESOLVE_DATE_TYPES = Set.of("date", "timestamp");

    /**
     * The calendar periods a scheduled generation's natural key may be partitioned by (issue #7106), in
     * coarsening order - the vocabulary of a {@code unique: [..., { run: <period> }]} term. A
     * {@code LinkedHashSet} rather than {@code Set.of} so a rejection message lists them in that order
     * instead of a hash order that changes between runs.
     */
    private static final Set<String> RUN_PERIODS = new LinkedHashSet<>(List.of("day", "week", "month", "quarter", "year"));

    /**
     * The shortest {@code notify: { outcome: }} field that can carry a reason worth reading -
     * {@code "failed: "} plus something of the mail server's message. Shorter and the column would
     * truncate the diagnosis at the database, where nothing reports it (dirigible #7023).
     */
    private static final int NOTIFY_OUTCOME_MIN_LENGTH = 64;
    /**
     * The shape a lookup's {@code event.when} guard must have - the one the generator can render
     * ({@code <Field> ==|!= <literal>}). Anything else would silently degrade to an always-open guard.
     */
    private static final java.util.regex.Pattern RESOLVE_WHEN =
            java.util.regex.Pattern.compile("\\s*([A-Za-z_][A-Za-z0-9_]*)\\s*(==|!=)\\s*(.+?)\\s*");

    /**
     * One entry of a create-from's {@code when} guard list (dirigible #6957) that carries the status:
     * the same numeric comparison the scalar form always was (a status NAME is already a seed id here -
     * {@code StatusSymbolResolver} runs before the typed mapping).
     */
    private static final java.util.regex.Pattern WHEN_STATUS_TERM = java.util.regex.Pattern.compile("\\s*(\\w+)\\s*==\\s*(\\d+)\\s*");

    /**
     * One entry of a create-from's {@code when} guard list comparing a STRING field of the source to a
     * literal - quoted, or a bare word (letters, digits, {@code _}, {@code -}; a lookup's outcome
     * values such as {@code found} or {@code notFound-notRouted} need no quotes).
     */
    private static final java.util.regex.Pattern WHEN_STRING_TERM =
            java.util.regex.Pattern.compile("\\s*(\\w+)\\s*(==|!=)\\s*(?:'([^']*)'|\"([^\"]*)\"|([A-Za-z_][A-Za-z0-9_\\-]*))\\s*");

    /**
     * Plain Gson for the YAML-Map -> JSON -> POJO round-trip. The platform's {@code JsonHelper} /
     * {@code GsonHelper} cannot be used here: they are configured with
     * {@code excludeFieldsWithoutExposeAnnotation()}, which silently maps every un-annotated model
     * field to null/empty - the parser then "succeeds" with an empty {@link IntentModel} and every
     * generator quietly skips its slice. {@code LONG_OR_DOUBLE} keeps YAML integers integral (seed row
     * {@code id: 1} must render as {@code 1} in the CSV, not {@code 1.0}).
     */
    private static final Gson GSON = new GsonBuilder().setObjectToNumberStrategy(ToNumberPolicy.LONG_OR_DOUBLE)
                                                      .create();

    private IntentParser() {}

    /**
     * Parse and validate the given YAML source.
     *
     * @param yaml the raw YAML content of an {@code .intent} file (may be null or blank)
     * @return the typed model, never null - an empty model is returned for blank input
     * @throws IntentValidationException if structural problems are found in the model
     */
    public static IntentModel parse(String yaml) {
        IntentModel model = parseTree(load(yaml));
        Set<String> optional = OptionalUses.aliases(model);
        if (!optional.isEmpty()) {
            // An optional uses: may be absent where the model is generated (#7979): the model must stand
            // without it too, so what the absent case could not generate is refused here, not there.
            try {
                parseWithout(yaml, optional, new ArrayList<>());
            } catch (IntentValidationException e) {
                List<String> issues = new ArrayList<>();
                e.getIssues()
                 .forEach(issue -> issues.add("without the optional uses " + optional + ": " + issue));
                issues.add("an optional uses: model may be absent - its relations, the checks, order/list/subtitle and form entries,"
                        + " roll-ups and reports that name them, and every list item naming the model (generates, rollups, schedules,"
                        + " related, report union members, exists checks) are then left out; nothing else may depend on it");
                throw new IntentValidationException(issues);
            }
        }
        return model;
    }

    /**
     * Parse the given YAML as it is generated where some of its optional {@code uses:} models are
     * absent (dirigible #7979): everything depending on them is taken out first - see
     * {@code OptionalUses}.
     *
     * @param yaml the raw YAML content of an {@code .intent} file
     * @param absent the optional {@code uses:} aliases whose models are absent
     * @param dropped collects what was taken out, one entry per construct
     * @return the typed model without them
     * @throws IntentValidationException if the model does not stand without them
     */
    public static IntentModel parseWithout(String yaml, Set<String> absent, List<String> dropped) {
        Object tree = load(yaml);
        dropped.addAll(OptionalUses.strip(tree, absent));
        return parseTree(tree);
    }


    private static IntentModel parseTree(Object tree) {
        if (tree == null) {
            return new IntentModel();
        }
        rejectRemovedNumberKeys(tree);
        rejectRemovedReportDashboard(tree);
        rejectEmptyVisibleTo(tree);
        rejectLifecycleOn(tree);
        rejectCheckOn(tree);
        rejectMessageMaps(tree);
        moveGeneratesItemLines(tree);
        joinRowGuardLists(tree);
        expandUniqueShorthand(tree);
        normalizeDuplicable(tree);
        normalizeSettlementOrder(tree);
        wrapScalarNormalize(tree);
        expandFieldFlagShorthands(tree);
        normalizeOrderBy(tree);
        normalizeMeasures(tree);
        normalizeActionPrompts(tree);
        normalizeFormActions(tree);
        // A key the typed model does not declare is dropped by the Gson mapping without a sound, so it
        // is collected here - on the raw tree, while the author's spelling still exists - and reported
        // together with the structural issues below.
        List<String> issues = new ArrayList<>();
        UnknownKeyValidator.collect(tree, issues);
        collectEmptyArrivalValues(tree, issues);
        collectBooleanLabelWords(tree, issues);
        List<RelationInitFlag> initFlags = liftRelationInitFlags(tree, issues);
        // Statuses may be referenced by their seeded NAME; resolve them to ids on the raw tree so the
        // typed mapping, every validator and every generator keep seeing the integers they always saw.
        StatusSymbolResolver.resolve(tree);
        String json = GSON.toJson(tree);
        IntentModel model;
        try {
            model = GSON.fromJson(json, IntentModel.class);
        } catch (JsonSyntaxException ex) {
            // A scalar with the wrong shape (commonly a {..} YAML flow-mapping where a string is
            // expected - e.g. an unquoted brace recipient like `to: {member.email}`) fails the typed
            // mapping here, before validate() runs. Surface it as a normal validation issue so the
            // editor shows a helpful message in its problem list instead of a raw 500.
            throw new IntentValidationException(List.of("intent has a value of the wrong type: " + rootMessage(ex)
                    + " - note that brace interpolation ({...}) is only valid inside quoted subject/body strings;"
                    + " a recipient/path field must be a plain scalar (e.g. `to: member.email`, not `to: {member.email}`)"));
        }
        if (model == null) {
            model = new IntentModel();
        }
        restoreSetMaps(tree, model);
        MembersValidator.restore(tree, model);
        restoreRelationInitFlags(initFlags, model);
        validate(model, issues);
        return model;
    }

    /** A to-one relation's {@code init: { flag: <field> }} (#8683), by its position in the raw tree. */
    private record RelationInitFlag(int entity, int relation, String flag) {
    }

    /**
     * A to-one relation's {@code init:} is a seed id or name, or - its object form (#8683) - the
     * target's {@code single:} flag it defaults from: {@code init: { flag: Base }}. The typed
     * {@code init} is a string, so the mapping is lifted off the raw tree before the typed mapping (and
     * before {@code StatusSymbolResolver}, which reads a scalar there) and restored onto the typed
     * relation afterwards by {@link #restoreRelationInitFlags}. The unknown-key walk has already held
     * the mapping to its one key.
     *
     * @param tree the SnakeYAML-loaded raw tree
     * @param issues the collecting issue list
     * @return the lifted flags, by entity and relation position
     */
    @SuppressWarnings("unchecked")
    private static List<RelationInitFlag> liftRelationInitFlags(Object tree, List<String> issues) {
        List<RelationInitFlag> flags = new ArrayList<>();
        if (!(tree instanceof Map<?, ?> root) || !(root.get("entities") instanceof List<?> entities)) {
            return flags;
        }
        for (int e = 0; e < entities.size(); e++) {
            if (!(entities.get(e) instanceof Map<?, ?> entity) || !(entity.get("relations") instanceof List<?> relations)) {
                continue;
            }
            for (int r = 0; r < relations.size(); r++) {
                if (!(relations.get(r) instanceof Map<?, ?> relation) || !(relation.get("init") instanceof Map<?, ?> init)) {
                    continue;
                }
                ((Map<Object, Object>) relation).remove("init");
                if (init.get("flag") instanceof String flag && !flag.isBlank()) {
                    flags.add(new RelationInitFlag(e, r, flag.trim()));
                } else {
                    issues.add("entity [" + entity.get("name") + "] relation [" + relation.get("name")
                            + "] init must name the target's single: boolean - write init: { flag: <field> }");
                }
            }
        }
        return flags;
    }

    /** Puts each lifted {@code init: { flag }} onto the typed relation it was written on. */
    private static void restoreRelationInitFlags(List<RelationInitFlag> flags, IntentModel model) {
        for (RelationInitFlag flag : flags) {
            if (flag.entity() < model.getEntities()
                                     .size()) {
                List<RelationIntent> relations = model.getEntities()
                                                      .get(flag.entity())
                                                      .getRelations();
                if (flag.relation() < relations.size()) {
                    relations.get(flag.relation())
                             .setInitFlag(flag.flag());
                }
            }
        }
    }

    /**
     * Load the raw YAML tree. A syntax error is the author's (the editor parses every half-typed
     * bracket), so it is reported as a validation issue naming the line and column rather than escaping
     * as the parser's multi-line exception (dirigible #8185).
     */
    private static Object load(String yaml) {
        if (yaml == null || yaml.isBlank()) {
            return null;
        }
        Yaml loader = new Yaml(new SafeConstructor(new LoaderOptions()));
        try {
            return loader.load(yaml);
        } catch (MarkedYAMLException ex) {
            throw new IntentValidationException(List.of(yamlSyntaxIssue(ex)));
        } catch (YAMLException ex) {
            throw new IntentValidationException(List.of("YAML syntax error: " + singleLine(ex.getMessage())));
        }
    }

    /**
     * The parser's problem and context on one line with 1-based positions, e.g. "YAML syntax error at
     * line 4, column 15: expected ',' or a closing brace, but got &lt;stream end&gt; (while parsing a
     * flow mapping that started at line 4, column 15)" - without the source snippet the parser's own
     * message embeds.
     */
    private static String yamlSyntaxIssue(MarkedYAMLException ex) {
        Mark problemMark = ex.getProblemMark() != null ? ex.getProblemMark() : ex.getContextMark();
        StringBuilder issue = new StringBuilder("YAML syntax error");
        if (problemMark != null) {
            issue.append(" at ")
                 .append(position(problemMark));
        }
        issue.append(": ")
             .append(ex.getProblem() != null ? singleLine(ex.getProblem()) : "malformed document");
        if (ex.getContext() != null) {
            issue.append(" (")
                 .append(singleLine(ex.getContext()));
            Mark contextMark = ex.getContextMark();
            if (contextMark != null && contextMark != problemMark) {
                issue.append(" that started at ")
                     .append(position(contextMark));
            }
            issue.append(')');
        }
        return issue.toString();
    }

    private static String position(Mark mark) {
        return "line " + (mark.getLine() + 1) + ", column " + (mark.getColumn() + 1);
    }

    private static String singleLine(String text) {
        return text == null ? ""
                : text.strip()
                      .replaceAll("\\s+", " ");
    }

    /**
     * The deepest cause message - Gson wraps the informative "Expected ... path $...." in its cause.
     */
    private static String rootMessage(Throwable ex) {
        Throwable cause = ex;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause.getMessage() == null ? ex.toString() : cause.getMessage();
    }

    /**
     * Run all structural checks. Collects every issue before throwing so authors get one complete error
     * message rather than playing whack-a-mole.
     *
     * @param model the typed model
     * @param issues the issues already found on the raw tree (unknown keys), appended to
     */
    private static void validate(IntentModel model, List<String> issues) {
        propagateSensitiveDerivations(model);
        propagateRestrictedDerivations(model);
        // An n:m is materialised into its intermediate (link) entity FIRST, so every validator and
        // generator below sees an ordinary composition + association pair - the DSL holds exactly one
        // representation of a many-to-many, and nothing is accepted and then silently dropped.
        ManyToManyExpander.expand(model, issues);
        // A report's period: shorthand becomes its from/to parameter pair before any report check
        // runs (#8506), so every validator and generator sees two ordinary parameters.
        expandReportPeriods(model, issues);
        Set<String> usesAliases = validateUses(model, issues);
        OptionalUses.validate(model, issues);
        Set<String> entityNames = validateEntities(model, usesAliases, issues);
        validateFunctions(model, issues);
        validateViews(model, issues);
        validateDocumentItemsLayout(model, issues);
        validateDuplicable(model, issues);
        validateOrders(model, issues);
        validateLists(model, issues);
        validateSubtitles(model, issues);
        validateOrderBy(model, issues);
        validateProcesses(model, entityNames, issues);
        validateSystemProperties(model, issues);
        validateForms(model, entityNames, issues);
        validateActions(model, entityNames, issues);
        // A reversal IS a create-from of its entity onto itself (issue #7886): expanded before the
        // create-froms are validated, so its expansion meets every rule an authored one does.
        ReversalExpander.expand(model, issues);
        validateGenerates(model, entityNames, usesAliases, issues);
        validateCreateItems(model, issues);
        validateTransitions(model, entityNames, issues);
        validateLifecycles(model, issues);
        validateStatusStamps(model, issues);
        validateSingleFlags(model, issues);
        validateRelationInitFlags(model, issues);
        validatePostings(model, usesAliases, issues);
        validateReports(model, entityNames, issues);
        validateWidgets(model, issues);
        validateSeeds(model, entityNames, issues);
        validateLanguages(model, issues);
        validateNotifications(model, entityNames, issues);
        validateSchedules(model, entityNames, usesAliases, issues);
        validateIntegrations(model, entityNames, issues);
        validateInbound(model, entityNames, issues);
        ImportSupport.validate(model, issues);
        CaptureSupport.validate(model, issues);
        validateOutbound(model, entityNames, issues);
        ExportSupport.validate(model, issues);
        validateRollups(model, usesAliases, issues);
        validateExpansions(model, issues);
        validateSettlements(model, issues);
        validateResolves(model, entityNames, issues);
        validatePostSets(model, issues);
        validateIdempotencyGuardOwnership(model, issues);
        validatePermissions(model, issues);
        if (!issues.isEmpty()) {
            throw new IntentValidationException(issues);
        }
    }

    /**
     * Validate the explicit {@code function} presentation role on entities, fields and relations: a
     * value known for its level, reserved-but-unimplemented values ({@code Calendar}, ...) gated with a
     * clear message, and the two consistency checks that keep the layout resolvable - a
     * {@code DocumentItem} must actually be a composition child, and a {@code Document} must resolve a
     * line-items child (a flagged / {@code *Item} child, or a single composition child).
     */
    private static void validateFunctions(IntentModel model, List<String> issues) {
        Map<String, String> compositionParent = compositionParentMap(model);
        for (EntityIntent entity : model.getEntities()) {
            String name = entity.getName();
            if (name == null) {
                continue;
            }
            String fn = entity.getFunction();
            if (fn != null && !fn.isBlank()) {
                String key = fn.trim()
                               .toLowerCase(Locale.ROOT);
                if (ENTITY_FUNCTIONS_RESERVED.contains(key)) {
                    issues.add("entity [" + name + "] function [" + fn
                            + "] is reserved for an upcoming template and is not yet available in this version");
                } else if (!ENTITY_FUNCTIONS.contains(key)) {
                    issues.add("entity [" + name + "] has unknown function [" + fn
                            + "] (valid: Document, DocumentItem, Master, Detail, List, Setting, Calendar)");
                } else if (entity.isDocumentItem() && !compositionParent.containsKey(name)) {
                    issues.add("entity [" + name
                            + "] function: DocumentItem must be a composition child (a manyToOne/oneToOne relation with composition: true)");
                } else if (entity.isDocument() && !hasItemsChild(model, compositionParent, name)) {
                    issues.add("entity [" + name
                            + "] function: Document has no line-items child - flag one composition child with function: DocumentItem"
                            + " (or give it a single composition child)");
                }
            }
            validateSnapshotLanguage(entity, model, compositionParent, issues);
            validateSnapshotFileName(entity, model, compositionParent, issues);
            validateLocksWithMaster(entity, model, compositionParent, issues);
            validateVisibleWhen(entity, model, compositionParent, issues);
            validatePlacement(entity, model, issues);
            validateBanners(entity, model, issues);
            for (FieldIntent field : entity.getFields()) {
                String ff = field.getFunction();
                if (ff != null && !ff.isBlank() && !FIELD_FUNCTIONS.contains(ff.trim()
                                                                               .toLowerCase(Locale.ROOT))) {
                    issues.add("entity [" + name + "] field [" + field.getName() + "] has unknown function [" + ff
                            + "] (valid: DocumentTitle)");
                }
            }
            List<String> statusRelations = new ArrayList<>();
            for (RelationIntent relation : entity.getRelations()) {
                if (relation.isLegacyDocumentStatus()) {
                    issues.add("entity [" + name + "] relation [" + relation.getName()
                            + "] uses documentStatus: true - the status role was renamed; use function: EntityStatus");
                }
                if (relation.isEntityStatus()) {
                    statusRelations.add(relation.getName());
                }
                String rf = relation.getFunction();
                if (rf == null || rf.isBlank()) {
                    continue;
                }
                if ("documentstatus".equals(rf.trim()
                                              .toLowerCase(Locale.ROOT))) {
                    issues.add("entity [" + name + "] relation [" + relation.getName()
                            + "] uses function: DocumentStatus - the status role was renamed; use function: EntityStatus");
                    continue;
                }
                if (!RELATION_FUNCTIONS.contains(rf.trim()
                                                   .toLowerCase(Locale.ROOT))) {
                    issues.add("entity [" + name + "] relation [" + relation.getName() + "] has unknown function [" + rf
                            + "] (valid: EntityStatus)");
                } else if (relation.isEntityStatus()
                        && !("manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind()))) {
                    issues.add("entity [" + name + "] relation [" + relation.getName()
                            + "] function: EntityStatus must be a manyToOne/oneToOne relation");
                }
            }
            if (statusRelations.size() > 1) {
                // The status role is singular, and every consumer of it resolves the FIRST such relation -
                // the lifecycle graph, a transitions: button, immutableWhen, abortOn:, a checks: rejection,
                // a report's scope:, a resolves: outcome. So a second one is not a second status axis: it is
                // invisible to all of that while still rendering as a status badge, which is the worst of
                // both readings. Name every one of them, since which is "the" status is exactly what the
                // author has to decide.
                issues.add("entity [" + name + "] declares more than one function: EntityStatus relation ["
                        + String.join(", ", statusRelations)
                        + "] - the status role is singular; every lifecycle, transition, check and report scope resolves the FIRST one,"
                        + " so the others would be silently ignored");
            }
        }
    }

    /**
     * Each entity's composition parent (the target of its first {@code composition: true} to-one
     * relation), which is what resolves a document master's line-items child.
     */
    private static Map<String, String> compositionParentMap(IntentModel model) {
        Map<String, String> compositionParent = new HashMap<>();
        for (EntityIntent entity : model.getEntities()) {
            if (entity.getName() == null) {
                continue;
            }
            for (RelationIntent relation : entity.getRelations()) {
                boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
                if (toOne && relation.isComposition() && relation.getTo() != null) {
                    compositionParent.put(entity.getName(), relation.getTo());
                    break;
                }
            }
        }
        return compositionParent;
    }

    /**
     * Whether {@code master} has a resolvable document line-items child: a composition child flagged
     * {@code function: DocumentItem} or named {@code *Item}, or a single composition child overall.
     */
    private static boolean hasItemsChild(IntentModel model, Map<String, String> compositionParent, String master) {
        int compositionChildren = 0;
        boolean flagged = false;
        for (EntityIntent entity : model.getEntities()) {
            String child = entity.getName();
            if (child == null || !master.equals(compositionParent.get(child))) {
                continue;
            }
            compositionChildren++;
            if (entity.isDocumentItem() || child.endsWith("Item")) {
                flagged = true;
            }
        }
        return flagged || compositionChildren == 1;
    }

    /**
     * The document line-items child of {@code master} (the composition child flagged
     * {@code function: DocumentItem} / named {@code *Item}, else the sole composition child), or
     * {@code null} when the master has no resolvable items child.
     */
    private static EntityIntent itemsChild(IntentModel model, Map<String, String> compositionParent, String master) {
        EntityIntent flagged = null;
        EntityIntent sole = null;
        int compositionChildren = 0;
        for (EntityIntent entity : model.getEntities()) {
            String child = entity.getName();
            if (child == null || !master.equals(compositionParent.get(child))) {
                continue;
            }
            compositionChildren++;
            sole = entity;
            if (entity.isDocumentItem() || child.endsWith("Item")) {
                flagged = entity;
            }
        }
        if (flagged != null) {
            return flagged;
        }
        return compositionChildren == 1 ? sole : null;
    }

    /** Whether the given value is present and not blank. */
    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    /**
     * Validate an entity's {@code duplicable} object form: every name it mentions must be a property of
     * the entity the copy is made of, must be one the copy actually carries, and must end up with a
     * value.
     *
     * <p>
     * The built-in drops (identity, audit, status, number, read-only, aggregate) were never authorable
     * and stay that way: naming one is refused rather than accepted and ignored, or an author would
     * believe they control something the Duplicate action decided long before reading this block.
     *
     * @param model the typed model
     * @param issues collected issues
     */
    private static void validateDuplicable(IntentModel model, List<String> issues) {
        for (EntityIntent entity : model.getEntities()) {
            DuplicateIntent duplicate = entity.getDuplicable();
            if (entity.getName() == null || duplicate == null) {
                continue;
            }
            String subject = "entity [" + entity.getName() + "] duplicable";
            Set<String> reset = new LinkedHashSet<>();
            for (String name : duplicate.getReset()) {
                if (name == null || name.isBlank()) {
                    issues.add(subject + ".reset has a blank entry");
                    continue;
                }
                reset.add(name.trim()
                              .toLowerCase(Locale.ROOT));
                validateDuplicableProperty(entity, subject + ".reset", name.trim(), true, null, issues);
            }
            for (Map.Entry<String, String> assignment : duplicate.getDefaults()
                                                                 .entrySet()) {
                String name = assignment.getKey();
                if (name == null || name.isBlank()) {
                    issues.add(subject + ".defaults has a blank key");
                    continue;
                }
                if (reset.contains(name.trim()
                                       .toLowerCase(Locale.ROOT))) {
                    issues.add(subject + " names [" + name.trim() + "] in both reset and defaults - a field is either handed back to the"
                            + " entity's create-time rule or assigned here, never both");
                    continue;
                }
                validateDuplicableProperty(entity, subject + ".defaults", name.trim(), false, assignment.getValue(), issues);
                validateDuplicableTemplate(entity, subject + ".defaults", name.trim(), assignment.getValue(), issues);
            }
            validateDuplicableUnique(entity, subject, duplicate, issues);
            if (duplicate.getFocus() != null) {
                String focus = duplicate.getFocus()
                                        .trim();
                FieldIntent field = duplicableField(entity, focus);
                if (focus.isEmpty() || field == null) {
                    issues.add(subject + ".focus names [" + focus + "] which is not a field of entity [" + entity.getName() + "]");
                } else if (field.isPrimaryKey() || field.isReadOnly() || field.isAggregate() || field.getNumber() != null
                        || "uuid".equalsIgnoreCase(field.getType())) {
                    issues.add(subject + ".focus names [" + focus + "], which the copy's form renders no input for");
                }
            }
        }
    }

    /** A {@code {field}} placeholder of a {@code duplicable.defaults} template (dirigible #8663). */
    private static final java.util.regex.Pattern DUPLICATE_PLACEHOLDER = java.util.regex.Pattern.compile("\\{([^{}]*)\\}");

    /**
     * Whether a {@code duplicable.defaults} value is a template of the source record - it holds at
     * least one {@code {field}} placeholder (dirigible #8663).
     *
     * @param value the authored value
     * @return true for a template
     */
    public static boolean isDuplicateTemplate(String value) {
        return value != null && DUPLICATE_PLACEHOLDER.matcher(value)
                                                     .find();
    }

    /**
     * A {@code {field}} template default (dirigible #8663): every placeholder names a field of the
     * entity - read from the SOURCE record - and the result is text, so it is only a value for a
     * {@code string}/{@code text} field.
     */
    private static void validateDuplicableTemplate(EntityIntent entity, String subject, String name, String value, List<String> issues) {
        if (!isDuplicateTemplate(value)) {
            return;
        }
        java.util.regex.Matcher placeholders = DUPLICATE_PLACEHOLDER.matcher(value);
        while (placeholders.find()) {
            String placeholder = placeholders.group(1)
                                             .trim();
            if (duplicableField(entity, placeholder) == null) {
                issues.add(subject + " assigns [" + name + "] the template [" + value + "], whose {" + placeholder
                        + "} is not a field of entity [" + entity.getName() + "] - a placeholder names a field of the record being copied");
            }
        }
        FieldIntent target = duplicableField(entity, name);
        String type = target == null || target.getType() == null ? ""
                : target.getType()
                        .toLowerCase(Locale.ROOT);
        if (target != null && !"string".equals(type) && !"text".equals(type)) {
            issues.add(subject + " assigns [" + name + "] the template [" + value + "], but a template builds text, so it is only a value"
                    + " for a string / text field");
        }
    }

    /**
     * {@code duplicable.unique} (dirigible #8663): the fields whose values the copy must not share with
     * an existing record. Each names a field or a to-one of the entity, and at least one of them must
     * be assigned a {@code {field}} template - that is the value the probe numbers; without one there
     * is nothing to vary and the probe could never succeed.
     */
    private static void validateDuplicableUnique(EntityIntent entity, String subject, DuplicateIntent duplicate, List<String> issues) {
        if (duplicate.getUnique()
                     .isEmpty()) {
            return;
        }
        boolean numbered = false;
        for (String name : duplicate.getUnique()) {
            String trimmed = name == null ? "" : name.trim();
            boolean relation = entity.getRelations()
                                     .stream()
                                     .anyMatch(r -> trimmed.equalsIgnoreCase(r.getName())
                                             && ("manyToOne".equals(r.getKind()) || "oneToOne".equals(r.getKind())));
            if (trimmed.isEmpty() || (duplicableField(entity, trimmed) == null && !relation)) {
                issues.add(subject + ".unique names [" + trimmed + "] which is not a field or a to-one relation of entity ["
                        + entity.getName() + "]");
                continue;
            }
            for (Map.Entry<String, String> assignment : duplicate.getDefaults()
                                                                 .entrySet()) {
                if (trimmed.equalsIgnoreCase(String.valueOf(assignment.getKey())
                                                   .trim())
                        && isDuplicateTemplate(assignment.getValue())) {
                    numbered = true;
                }
            }
        }
        if (!numbered) {
            issues.add(subject + ".unique names no field that defaults: assigns a {field} template - the copy is numbered through such a"
                    + " template (\"{name} (copy)\"), so one of " + duplicate.getUnique() + " needs one");
        }
    }

    /** The entity's field of that name, ignoring case, or null. */
    private static FieldIntent duplicableField(EntityIntent entity, String name) {
        for (FieldIntent field : entity.getFields()) {
            if (name.equalsIgnoreCase(field.getName())) {
                return field;
            }
        }
        return null;
    }

    /**
     * One {@code reset} entry or {@code defaults} key: it must be a field or a to-one relation of this
     * entity, must not be one of the built-in drops, and - for a {@code reset} - must be a value the
     * create it posts can supply on its own.
     *
     * @param entity the entity being duplicated
     * @param subject the message prefix (the block and key being checked)
     * @param name the authored property name
     * @param isReset whether this is a {@code reset} entry (else a {@code defaults} key)
     * @param value the authored default value, for a {@code defaults} key
     * @param issues collected issues
     */
    private static void validateDuplicableProperty(EntityIntent entity, String subject, String name, boolean isReset, String value,
            List<String> issues) {
        for (FieldIntent field : entity.getFields()) {
            if (!name.equalsIgnoreCase(field.getName())) {
                continue;
            }
            if (field.isPrimaryKey() || "uuid".equalsIgnoreCase(field.getType())) {
                issues.add(subject + " names [" + name + "] - the record's identity is minted by the server and never copied");
                return;
            }
            if (field.getNumber() != null) {
                issues.add(subject + " names [" + name + "] - the document number is minted by the server and never copied");
                return;
            }
            if (field.isAggregate()) {
                issues.add(subject + " names [" + name + "] - an aggregate is derived from the lines and never copied");
                return;
            }
            if (field.isReadOnly()) {
                issues.add(subject + " names [" + name + "] - a readOnly field is never copied");
                return;
            }
            if (isReset) {
                validateDuplicableReset(subject, name, field, issues);
            } else {
                validateDuplicableDefault(subject, name, field.getType(), value, issues);
            }
            return;
        }
        for (RelationIntent relation : entity.getRelations()) {
            if (!name.equalsIgnoreCase(relation.getName())) {
                continue;
            }
            if (!"manyToOne".equals(relation.getKind()) && !"oneToOne".equals(relation.getKind())) {
                issues.add(subject + " names [" + name + "] - only a field or a to-one relation is copied, so only one can be reset or"
                        + " defaulted");
                return;
            }
            if (relation.isEntityStatus()) {
                issues.add(subject + " names [" + name + "] - the status of a copy is the lifecycle's initial one and never copied");
                return;
            }
            if (isReset) {
                validateDuplicableReset(subject, name, relation, issues);
            } else {
                validateDuplicableDefault(subject, name, "integer", value, issues);
            }
            return;
        }
        issues.add(subject + " names [" + name + "] which is not a field or a to-one relation of entity [" + entity.getName() + "]");
    }

    /**
     * A {@code reset} hands the field back to the create path, so the create has to be able to fill it.
     * A required field with neither a {@code defaultValue} nor a create-time rule would make every
     * duplicate fail with the server's own "field is required" - at authoring time that is a mistake,
     * not a decision.
     */
    private static void validateDuplicableReset(String subject, String name, FieldIntent field, List<String> issues) {
        boolean filled =
                hasText(field.getDefaultValue()) || hasText(field.getCalculatedActionOnCreate()) || hasText(field.getCalculatedOnCreate());
        if (field.isRequired() && !filled) {
            issues.add(subject + " names required field [" + name + "], which has no defaultValue and no create-time rule - resetting it"
                    + " would make every duplicate fail; give it a defaults: value or a create-time rule");
        }
    }

    /**
     * The relation half of the same rule: a {@code reset} hands the relation back to the create path,
     * so a required to-one that declares no {@code init:} would make every duplicate fail with the
     * server's own "field is required".
     */
    private static void validateDuplicableReset(String subject, String name, RelationIntent relation, List<String> issues) {
        if (relation.isRequired() && !hasText(relation.getInit()) && relation.getInitFlag() == null) {
            issues.add(subject + " names required relation [" + name + "], which declares no init: - resetting it would make every"
                    + " duplicate fail; give it a defaults: value or an init:");
        }
    }

    /**
     * The field types a {@code now} default is meaningful on: the ones that HOLD the current moment,
     * each rendered in its own shape. A {@code timestamp} is one of them - it differs from a
     * {@code date} only in precision, and the copy of a document is made now in both cases (#7396).
     */
    private static final Set<String> NOW_FIELD_TYPES = Set.of("date", "timestamp", "month", "week");

    /**
     * Whether a field's own default is the {@code now} token (#7603) - the current moment in the
     * field's own shape, filled on create by the generated form and by the server, rather than a
     * literal handed to the column.
     *
     * @param field the field
     * @return true when the field declares {@code defaultValue: now}
     */
    private static boolean isNowDefault(FieldIntent field) {
        return field.getDefaultValue() != null && "now".equals(field.getDefaultValue()
                                                                    .trim());
    }

    /**
     * A field's {@code defaultValue: now} is only meaningful on a field that HOLDS a moment - the same
     * rule, and the same set, as a {@code duplicable.defaults} {@code now}. On any other type the token
     * would be stored as the literal text "now" (or refused as a number at generation), which is never
     * what was meant.
     */
    private static void validateNowDefault(String subject, FieldIntent field, List<String> issues) {
        String kind = field.getType() == null ? ""
                : field.getType()
                       .toLowerCase(Locale.ROOT);
        if (!NOW_FIELD_TYPES.contains(kind)) {
            issues.add(subject + " declares defaultValue: now, but a [" + field.getType() + "] field does not hold a moment - now is the"
                    + " current moment in the field's own shape, so it is only a default for a date / timestamp / month / week field");
        }
    }

    /**
     * A {@code defaults} value: {@code now} is the current moment in the field's own shape, so it is
     * only meaningful on a field that HOLDS one - the same rule and the same wording
     * {@code generates.defaults} uses. Anything else is a literal, coerced to the property's type at
     * generation.
     */
    private static void validateDuplicableDefault(String subject, String name, String type, String value, List<String> issues) {
        if (value == null || value.isBlank()) {
            issues.add(subject + " assigns [" + name + "] a blank value - give it a value or list it under reset:");
            return;
        }
        if (!"now".equals(value.trim())) {
            return;
        }
        String kind = type == null ? "" : type.toLowerCase(Locale.ROOT);
        if (!NOW_FIELD_TYPES.contains(kind)) {
            issues.add(subject + " assigns [" + name + "] the value now, but that property does not hold a moment - now is the current"
                    + " moment in the field's own shape, so it is only a value for a date / timestamp / month / week field");
        }
    }

    /**
     * Validate the optional {@code documentItemsLayout} selector on a document master: the only
     * supported value is {@code chat}; the entity must resolve a line-items child; and that child must
     * declare exactly one {@code messageBody} field plus {@code audit: true} (the bubble's author and
     * timestamp come from the audit columns). An optional {@code messageInternal} field must be
     * boolean.
     */
    private static void validateDocumentItemsLayout(IntentModel model, List<String> issues) {
        Map<String, String> compositionParent = new HashMap<>();
        for (EntityIntent entity : model.getEntities()) {
            if (entity.getName() == null) {
                continue;
            }
            for (RelationIntent relation : entity.getRelations()) {
                boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
                if (toOne && relation.isComposition() && relation.getTo() != null) {
                    compositionParent.put(entity.getName(), relation.getTo());
                    break;
                }
            }
        }
        for (EntityIntent entity : model.getEntities()) {
            String name = entity.getName();
            String layout = entity.getDocumentItemsLayout();
            if (name == null || layout == null || layout.isBlank()) {
                continue;
            }
            if (!"chat".equalsIgnoreCase(layout.trim())) {
                issues.add("entity [" + name + "] has unknown documentItemsLayout [" + layout + "] (supported: chat)");
                continue;
            }
            if (!hasItemsChild(model, compositionParent, name)) {
                issues.add("entity [" + name + "] declares documentItemsLayout: chat but is not a document master"
                        + " (no composition line-items child)");
                continue;
            }
            EntityIntent child = itemsChild(model, compositionParent, name);
            if (child == null) {
                continue;
            }
            long bodyFields = child.getFields()
                                   .stream()
                                   .filter(FieldIntent::isMessageBody)
                                   .count();
            if (bodyFields != 1) {
                issues.add("entity [" + name + "] documentItemsLayout: chat requires its items child [" + child.getName()
                        + "] to declare exactly one messageBody field (found " + bodyFields + ")");
            }
            if (!child.isAudited()) {
                issues.add("entity [" + name + "] documentItemsLayout: chat requires its items child [" + child.getName()
                        + "] to declare audit: true (message author and timestamp)");
            }
            for (FieldIntent field : child.getFields()) {
                if (field.isMessageInternal() && !"boolean".equalsIgnoreCase(field.getType())) {
                    issues.add("entity [" + name + "] items child [" + child.getName() + "] messageInternal field [" + field.getName()
                            + "] must be boolean");
                }
            }
            // Both claim the SAME pane: the chat thread and the items calendar (the child's own
            // `view: calendar`) are two renderings of the line items, so only one may be declared.
            if (child.isCalendar()) {
                issues.add("entity [" + name + "] declares documentItemsLayout: chat while its items child [" + child.getName()
                        + "] declares view: calendar - both render the line items; drop one of the two");
            }
        }
    }

    /**
     * Validate the optional entity {@code view} selector. Only {@code calendar} is supported today, and
     * it requires a {@code calendar.start} naming a declared date/timestamp field of the entity (the
     * timeline the events sit on). {@code end}/{@code title}/{@code color}, when present, must also
     * name declared properties.
     */
    private static void validateViews(IntentModel model, List<String> issues) {
        for (EntityIntent entity : model.getEntities()) {
            String view = entity.getView();
            String name = entity.getName();
            boolean functionCalendar = entity.getFunction() != null && "calendar".equalsIgnoreCase(entity.getFunction()
                                                                                                         .trim());
            if (view == null || view.isBlank()) {
                if (!functionCalendar) {
                    continue;
                }
                // function: Calendar is the role alias for view: calendar - same rendering, same
                // required calendar block, validated below with the effective view.
                view = "calendar";
            } else if (functionCalendar && !"calendar".equalsIgnoreCase(view.trim())) {
                issues.add("entity [" + name + "] declares function: Calendar together with view: " + view
                        + " - the role implies view: calendar; drop one of the two");
                continue;
            }
            String v = view.trim();
            if (!"calendar".equalsIgnoreCase(v) && !"range".equalsIgnoreCase(v) && !"slots".equalsIgnoreCase(v)) {
                issues.add("entity [" + name + "] has unknown view [" + view + "] (supported: calendar, range, slots)");
                continue;
            }
            Set<String> fieldNames = new HashSet<>();
            Set<String> dateFieldNames = new HashSet<>();
            for (FieldIntent field : entity.getFields()) {
                if (field.getName() == null) {
                    continue;
                }
                fieldNames.add(field.getName()
                                    .toLowerCase());
                String type = field.getType() == null ? ""
                        : field.getType()
                               .trim()
                               .toLowerCase();
                if ("date".equals(type) || "timestamp".equals(type)) {
                    dateFieldNames.add(field.getName()
                                            .toLowerCase());
                }
            }
            Set<String> relationNames = new HashSet<>();
            for (RelationIntent relation : entity.getRelations()) {
                if (relation.getName() != null) {
                    relationNames.add(relation.getName()
                                              .toLowerCase());
                }
            }
            if ("slots".equalsIgnoreCase(v)) {
                SlotsIntent slotsCfg = entity.getSlots();
                if (slotsCfg == null || slotsCfg.getStart() == null || slotsCfg.getStart()
                                                                               .isBlank()) {
                    issues.add("entity [" + name + "] view: slots requires slots.start naming a date/timestamp field");
                    continue;
                }
                if (!dateFieldNames.contains(slotsCfg.getStart()
                                                     .trim()
                                                     .toLowerCase())) {
                    issues.add("entity [" + name + "] slots.start [" + slotsCfg.getStart() + "] is not a declared date/timestamp field");
                }
                // The generated repository reads the window the picker draws (#8097): an hour it cannot
                // read, a step that never advances or a resource without a column would break it.
                for (String time : new String[] {slotsCfg.getOpen(), slotsCfg.getClose()}) {
                    if (time != null && !time.isBlank() && !time.trim()
                                                                .matches("\\d{1,2}:\\d{2}")) {
                        issues.add("entity [" + name + "] slots time [" + time + "] is not HH:MM");
                    }
                }
                if (slotsCfg.getStep() != null && slotsCfg.getStep() < 1) {
                    issues.add("entity [" + name + "] slots.step [" + slotsCfg.getStep() + "] must be at least 1 minute");
                }
                if (slotsCfg.getResource() != null && CheckSupport.toOne(entity, slotsCfg.getResource()) == null) {
                    issues.add(
                            "entity [" + name + "] slots.resource [" + slotsCfg.getResource() + "] is not a manyToOne/oneToOne relation");
                }
                // What a booked slot reads as (#8936): a field's value, or a to-one's referenced label.
                String slotTitle = slotsCfg.getTitle() == null ? ""
                        : slotsCfg.getTitle()
                                  .trim();
                if (!slotTitle.isEmpty() && !fieldNames.contains(slotTitle.toLowerCase())
                        && CheckSupport.toOne(entity, slotTitle) == null) {
                    issues.add(
                            "entity [" + name + "] slots.title [" + slotTitle + "] is not a declared field or manyToOne/oneToOne relation");
                }
                continue;
            }
            // calendar or range
            CalendarIntent cal = entity.getCalendar();
            if (cal == null || cal.getStart() == null || cal.getStart()
                                                            .isBlank()) {
                issues.add("entity [" + name + "] view: " + v + " requires calendar.start naming a date/timestamp field");
                continue;
            }
            if (!dateFieldNames.contains(cal.getStart()
                                            .trim()
                                            .toLowerCase())) {
                issues.add("entity [" + name + "] calendar.start [" + cal.getStart() + "] is not a declared date/timestamp field");
            }
            if (cal.getEnd() != null && !cal.getEnd()
                                            .isBlank()
                    && !dateFieldNames.contains(cal.getEnd()
                                                   .trim()
                                                   .toLowerCase())) {
                issues.add("entity [" + name + "] calendar.end [" + cal.getEnd() + "] is not a declared date/timestamp field");
            }
            for (String ref : new String[] {cal.getTitle(), cal.getColor()}) {
                if (ref != null && !ref.isBlank()) {
                    String key = ref.trim()
                                    .toLowerCase();
                    if (!fieldNames.contains(key) && !relationNames.contains(key)) {
                        issues.add("entity [" + name + "] calendar references [" + ref + "] which is not a declared field or relation");
                    }
                }
            }
            if (cal.getScope() != null && !cal.getScope()
                                              .isBlank()
                    && !relationNames.contains(cal.getScope()
                                                  .trim()
                                                  .toLowerCase())) {
                issues.add("entity [" + name + "] calendar.scope [" + cal.getScope() + "] is not a declared to-one relation");
            }
        }
    }

    /**
     * Each entity's optional {@code list} is the exact column set and order of its generated list
     * tables (issue #7614). Validated like {@code order}: no blank entry, no name twice, and every name
     * a property the list can show - a field, a to-one ({@code manyToOne} / {@code oneToOne}) or
     * {@code subset} relation, the {@code Name} a {@code label:} synthesizes, or an audit column of an
     * {@code audit: true} entity ({@code CreatedAt}, {@code CreatedBy}, {@code UpdatedAt},
     * {@code UpdatedBy} - issue #8376). A {@code oneToMany} relation has no column on the entity, so it
     * is listed as a collection path instead (issue #8295) - see {@link #validateCollectionColumn}.
     */
    private static void validateLists(IntentModel model, List<String> issues) {
        for (EntityIntent entity : model.getEntities()) {
            List<String> list = entity.getList();
            if (list == null || list.isEmpty() || entity.getName() == null) {
                continue;
            }
            Set<String> known = new HashSet<>();
            for (FieldIntent field : entity.getFields()) {
                if (field.getName() != null) {
                    known.add(field.getName()
                                   .toLowerCase(Locale.ROOT));
                }
            }
            for (RelationIntent relation : entity.getRelations()) {
                if (relation.getName() != null && ("manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind())
                        || "subset".equals(relation.getKind()))) {
                    known.add(relation.getName()
                                      .toLowerCase(Locale.ROOT));
                }
            }
            if (entity.getLabel() != null && !entity.getLabel()
                                                    .isBlank()) {
                known.add("name");
            }
            // An audit: true entity carries the four audit properties, and applyListColumns matches them like
            // any
            // other (issue #8376) - as a related: register's show: does since #8062.
            if (entity.isAudited()) {
                known.addAll(AUDIT_COLUMNS);
            }
            Set<String> seen = new HashSet<>();
            for (String token : list) {
                if (token == null || token.isBlank()) {
                    issues.add("entity [" + entity.getName() + "] list has a blank entry");
                    continue;
                }
                String key = token.trim()
                                  .toLowerCase(Locale.ROOT);
                if (!seen.add(key)) {
                    issues.add("entity [" + entity.getName() + "] list names [" + token + "] more than once");
                }
                if (known.contains(key)) {
                    continue;
                }
                if (key.contains(".") || isCollection(entity, key)) {
                    validateCollectionColumn(model, entity, token.trim(), known, issues);
                } else if (AUDIT_COLUMNS.contains(key)) {
                    issues.add("entity [" + entity.getName() + "] list: [" + token + "] is an audit column, and [" + entity.getName()
                            + "] is not audit: true");
                } else {
                    issues.add("entity [" + entity.getName() + "] list references [" + token
                            + "] which is not a field or to-one relation of the entity");
                }
            }
        }
    }

    /** How many values the record page's subtitle line holds (dirigible #8370). */
    private static final int SUBTITLE_MAX = 4;

    /**
     * Each entity's optional {@code subtitle} (dirigible #8370) is the line under its record page's
     * title, in order: own fields and to-one relations only - not the primary key, not a collection or
     * a to-many relation (the line prints one value per entry), not a field gated by
     * {@code visibleWhen} (the line has no per-status gate) - no name twice, and at most four, which is
     * what fits one line.
     */
    private static void validateSubtitles(IntentModel model, List<String> issues) {
        for (EntityIntent entity : model.getEntities()) {
            List<String> subtitle = entity.getSubtitle();
            if (subtitle == null || subtitle.isEmpty() || entity.getName() == null) {
                continue;
            }
            String prefix = "entity [" + entity.getName() + "] subtitle";
            if (subtitle.size() > SUBTITLE_MAX) {
                issues.add(prefix + " names " + subtitle.size() + " fields - at most " + SUBTITLE_MAX + " fit one line");
            }
            Set<String> seen = new HashSet<>();
            for (String token : subtitle) {
                if (token == null || token.isBlank()) {
                    issues.add(prefix + " has a blank entry");
                    continue;
                }
                String name = token.trim();
                if (!seen.add(name.toLowerCase(Locale.ROOT))) {
                    issues.add(prefix + " names [" + name + "] more than once");
                    continue;
                }
                FieldIntent field = fieldNamed(entity, name);
                if (field != null) {
                    if (field.isPrimaryKey()) {
                        issues.add(prefix + " names [" + name + "], the primary key - the line shows what the record is about, not its id");
                    } else if (field.getVisibleWhen() != null) {
                        issues.add(prefix + " names [" + name + "], which carries visibleWhen - the line has no per-status gate");
                    }
                    continue;
                }
                RelationIntent relation = relationNamed(entity, name);
                if (relation != null && ("manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind()))) {
                    continue;
                }
                if (relation != null || name.contains(".")) {
                    issues.add(
                            prefix + " names [" + name + "], a collection path or a to-many relation - the line shows one value per entry;"
                                    + " name an own field or a to-one relation");
                } else {
                    issues.add(prefix + " names [" + name + "], which is not a field or to-one relation of the entity");
                }
            }
        }
    }

    /** The entity's field of that name, matched case-insensitively, or null. */
    private static FieldIntent fieldNamed(EntityIntent entity, String name) {
        for (FieldIntent field : entity.getFields()) {
            if (field.getName() != null && field.getName()
                                                .equalsIgnoreCase(name)) {
                return field;
            }
        }
        return null;
    }

    /** The entity's relation of that name, of any kind, matched case-insensitively, or null. */
    private static RelationIntent relationNamed(EntityIntent entity, String name) {
        for (RelationIntent relation : entity.getRelations()) {
            if (relation.getName() != null && relation.getName()
                                                      .equalsIgnoreCase(name)) {
                return relation;
            }
        }
        return null;
    }

    /** Whether the entity's {@code list:} shows that collection - as a path, or bare. */
    private static boolean listsCollection(EntityIntent entity, RelationIntent collection) {
        if (entity.getList() == null) {
            return false;
        }
        for (String entry : entity.getList()) {
            if (entry != null && entry.trim()
                                      .split("\\.", -1)[0].trim()
                                                          .equalsIgnoreCase(collection.getName())) {
                return true;
            }
        }
        return false;
    }

    /** Whether the entity declares a {@code oneToMany} relation of that (lower-cased) name. */
    private static boolean isCollection(EntityIntent entity, String key) {
        return collectionNamed(entity, key) != null;
    }

    /** The entity's {@code oneToMany} relation of that name, matched case-insensitively, or null. */
    private static RelationIntent collectionNamed(EntityIntent entity, String name) {
        for (RelationIntent relation : entity.getRelations()) {
            if ("oneToMany".equals(relation.getKind()) && relation.getName() != null && relation.getName()
                                                                                                .equalsIgnoreCase(name)) {
                return relation;
            }
        }
        return null;
    }

    /**
     * A {@code list:} entry naming the entity's child rows (issue #8295):
     * {@code <collection>.<property>} shows each child's field, or the display text of its to-one, and
     * a bare {@code <collection>} means {@code <collection>.Name} - which needs the child to declare a
     * {@code label:}. A {@code manyToMany} reaches here as the {@code oneToMany} to its link entity the
     * expander turned it into. The collection must be a same-model {@code oneToMany} whose child
     * references this entity through exactly one to-one (the foreign key the rows are read by), the
     * path one hop deep, and the property a field or to-one of the child - never a collection itself.
     * The column is answered as a read-only property named after the path, which must not collide with
     * one the entity declares.
     */
    private static void validateCollectionColumn(IntentModel model, EntityIntent entity, String token, Set<String> known,
            List<String> issues) {
        String prefix = "entity [" + entity.getName() + "] list references [" + token + "]";
        String[] path = token.split("\\.", -1);
        if (path.length > 2) {
            issues.add(prefix + " - a collection path is one hop deep: <collection>.<property>");
            return;
        }
        RelationIntent collection = collectionNamed(entity, path[0].trim());
        if (collection == null) {
            issues.add(prefix + " whose [" + path[0] + "] is not a oneToMany relation of the entity");
            return;
        }
        EntityIntent child = collection.isCrossModel() || collection.getTo() == null ? null : entityByName(model, collection.getTo());
        if (child == null) {
            issues.add(prefix + " whose collection [" + collection.getName() + "] is not of an entity of this model");
            return;
        }
        int backReferences = backReferencesTo(child, entity.getName());
        if (backReferences != 1) {
            issues.add(prefix + " whose rows [" + child.getName() + "] reference [" + entity.getName() + "] through " + backReferences
                    + " to-one relations - exactly one is the foreign key the rows are read by");
            return;
        }
        boolean childLabelled = child.getLabel() != null && !child.getLabel()
                                                                  .isBlank();
        if (path.length == 1) {
            if (!childLabelled) {
                issues.add(prefix + ", a collection whose entity [" + child.getName()
                        + "] declares no label: - name the property to show, as " + collection.getName() + ".<property>");
                return;
            }
        } else if (!isListableChildProperty(child, path[1].trim(), childLabelled, prefix, issues)) {
            return;
        }
        if (known.contains(IntentNaming.collectionColumnName(token)
                                       .toLowerCase(Locale.ROOT))) {
            issues.add(prefix + " whose column [" + IntentNaming.collectionColumnName(token)
                    + "] has the name of a property the entity declares");
        }
    }

    /**
     * Whether the property a collection path names is one its child row can show: a field, a to-one
     * relation, or the {@code Name} a {@code label:} synthesizes. A refusal is recorded otherwise,
     * naming the token.
     */
    private static boolean isListableChildProperty(EntityIntent child, String property, boolean childLabelled, String prefix,
            List<String> issues) {
        for (FieldIntent field : child.getFields()) {
            if (property.equalsIgnoreCase(field.getName())) {
                return true;
            }
        }
        for (RelationIntent relation : child.getRelations()) {
            if (property.equalsIgnoreCase(relation.getName())) {
                if ("manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind())) {
                    return true;
                }
                issues.add(prefix + " whose [" + relation.getName() + "] is itself a collection of [" + child.getName()
                        + "] - a collection path ends at a field or a to-one relation");
                return false;
            }
        }
        if (childLabelled && "name".equalsIgnoreCase(property)) {
            return true;
        }
        issues.add(prefix + " whose [" + property + "] is not a field or to-one relation of [" + child.getName() + "]");
        return false;
    }

    /**
     * Each entity's optional {@code orderBy} (issue #7727) names the properties its rows are sorted by
     * - fields and to-one relations, matched case-insensitively against the authored names - each
     * optionally with {@code dir: asc|desc}. Every name must resolve, no name may repeat (a second term
     * over the same property can never break a tie the first one did not), and a direction other than
     * asc/desc is a typo rather than a default worth guessing at.
     */
    private static void validateOrderBy(IntentModel model, List<String> issues) {
        for (EntityIntent entity : model.getEntities()) {
            List<OrderByIntent> orderBy = entity.getOrderBy();
            if (orderBy == null || orderBy.isEmpty() || entity.getName() == null) {
                continue;
            }
            Set<String> known = new HashSet<>();
            for (FieldIntent field : entity.getFields()) {
                if (field.getName() != null) {
                    known.add(field.getName()
                                   .toLowerCase(Locale.ROOT));
                }
            }
            for (RelationIntent relation : entity.getRelations()) {
                if (relation.getName() != null && ("manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind())
                        || "subset".equals(relation.getKind()))) {
                    known.add(relation.getName()
                                      .toLowerCase(Locale.ROOT));
                }
            }
            Set<String> seen = new HashSet<>();
            for (OrderByIntent term : orderBy) {
                String field = term == null ? null : term.getField();
                if (field == null || field.isBlank()) {
                    issues.add("entity [" + entity.getName() + "] orderBy has an entry without a field");
                    continue;
                }
                String key = field.trim()
                                  .toLowerCase(Locale.ROOT);
                if (!seen.add(key)) {
                    issues.add("entity [" + entity.getName() + "] orderBy names [" + field + "] more than once");
                }
                if (!known.contains(key)) {
                    issues.add("entity [" + entity.getName() + "] orderBy references [" + field
                            + "] which is not a field or to-one relation of the entity");
                }
                String dir = term.getDir();
                if (dir != null && !"asc".equalsIgnoreCase(dir.trim()) && !"desc".equalsIgnoreCase(dir.trim())) {
                    issues.add("entity [" + entity.getName() + "] orderBy [" + field + "] has dir [" + dir + "] - it is asc or desc");
                }
            }
        }
    }

    /**
     * Each entity's optional {@code order} lists property names (fields or to-one relations, matched
     * case-insensitively against the authored names) to sequence the generated UI controls. Every
     * listed name must resolve to a declared field or relation of that entity, and no name may repeat.
     * A partial order is fine - unlisted properties keep their default position.
     */
    private static void validateOrders(IntentModel model, List<String> issues) {
        for (EntityIntent entity : model.getEntities()) {
            List<String> order = entity.getOrder();
            if (order == null || order.isEmpty() || entity.getName() == null) {
                continue;
            }
            Set<String> known = new HashSet<>();
            for (FieldIntent field : entity.getFields()) {
                if (field.getName() != null) {
                    known.add(field.getName()
                                   .toLowerCase(Locale.ROOT));
                }
            }
            for (RelationIntent relation : entity.getRelations()) {
                if (relation.getName() != null) {
                    known.add(relation.getName()
                                      .toLowerCase(Locale.ROOT));
                }
            }
            Set<String> seen = new HashSet<>();
            for (String token : order) {
                if (token == null || token.isBlank()) {
                    issues.add("entity [" + entity.getName() + "] order has a blank entry");
                    continue;
                }
                String key = token.trim()
                                  .toLowerCase(Locale.ROOT);
                if (!seen.add(key)) {
                    issues.add("entity [" + entity.getName() + "] order lists [" + token + "] more than once");
                }
                if (!known.contains(key)) {
                    issues.add(
                            "entity [" + entity.getName() + "] order references [" + token + "] which is not a declared field or relation");
                }
            }
        }
    }

    /**
     * Each settlement must reference declared junction / invoice / payment entities; the junction must
     * have a to-one relation to each of them; the named amount / total / paid / pot / order fields must
     * exist; and each {@code match} must be a to-one relation of both the invoice and the payment.
     */
    private static void validateSettlements(IntentModel model, List<String> issues) {
        Map<String, EntityIntent> byName = new HashMap<>();
        for (EntityIntent entity : model.getEntities()) {
            if (entity.getName() != null) {
                byName.put(entity.getName(), entity);
            }
        }
        Set<String> names = new HashSet<>();
        for (SettlementIntent s : model.getSettlements()) {
            String label = s.getName() == null ? "<unnamed>" : s.getName();
            if (s.getName() == null || s.getName()
                                        .isBlank()) {
                issues.add("settlement has no name");
                continue;
            }
            if (!names.add(s.getName())) {
                issues.add("duplicate settlement [" + s.getName() + "]");
            }
            EntityIntent junction = byName.get(s.getJunction());
            EntityIntent invoice = byName.get(s.getInvoice());
            if (junction == null) {
                issues.add("settlement [" + label + "] references unknown junction entity [" + s.getJunction() + "]");
            }
            if (invoice == null) {
                issues.add("settlement [" + label + "] references unknown invoice entity [" + s.getInvoice() + "]");
            }
            if (s.getPayment() == null || s.getPayment()
                                           .isBlank()) {
                issues.add("settlement [" + label + "] must name a payment entity");
            }
            if (junction != null) {
                if (toOneRelationTo(junction, s.getInvoice()) == null) {
                    issues.add("settlement [" + label + "] junction [" + s.getJunction() + "] has no to-one relation to [" + s.getInvoice()
                            + "]");
                }
                if (toOneRelationTo(junction, s.getPayment()) == null) {
                    issues.add("settlement [" + label + "] junction [" + s.getJunction() + "] has no to-one relation to [" + s.getPayment()
                            + "]");
                }
                if (s.getAmount() == null || fieldByName(junction, s.getAmount()) == null) {
                    issues.add("settlement [" + label + "] amount [" + s.getAmount() + "] is not a field of the junction ["
                            + s.getJunction() + "]");
                }
            }
            if (invoice != null) {
                requireField(invoice, s.getTotal(), label, "total", issues);
                requireField(invoice, s.getPaid(), label, "paid", issues);
                if (s.getOrder()
                     .isEmpty()) {
                    issues.add(
                            "settlement [" + label + "] must name at least one order field (e.g. order: date, or order: [date, number])");
                }
                for (String order : s.getOrder()) {
                    requireField(invoice, order, label, "order", issues);
                }
                if (s.getStatus() != null && !s.getStatus()
                                               .isBlank()
                        && toOneRelationByName(invoice, s.getStatus()) == null) {
                    issues.add("settlement [" + label + "] status [" + s.getStatus() + "] is not a to-one relation of [" + s.getInvoice()
                            + "]");
                }
                for (String m : s.getMatch()) {
                    if (toOneRelationByName(invoice, m) == null) {
                        issues.add("settlement [" + label + "] match [" + m + "] is not a to-one relation of the invoice [" + s.getInvoice()
                                + "]");
                    }
                }
            }
        }
    }

    private static void requireField(EntityIntent entity, String field, String label, String role, List<String> issues) {
        if (field == null || fieldByName(entity, field) == null) {
            issues.add("settlement [" + label + "] " + role + " [" + field + "] is not a field of [" + entity.getName() + "]");
        }
    }

    /** The entity's to-one relation whose target is {@code targetEntity}, or null. */
    private static RelationIntent toOneRelationTo(EntityIntent entity, String targetEntity) {
        if (entity.getRelations() == null || targetEntity == null) {
            return null;
        }
        for (RelationIntent relation : entity.getRelations()) {
            if (targetEntity.equals(relation.getTo())
                    && ("manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind()))) {
                return relation;
            }
        }
        return null;
    }

    /**
     * Each schedule must have a unique name, a cron expression, an entity to query, supported
     * {@code where} operators, and a notify action with a valid recipient.
     */
    private static void validateSchedules(IntentModel model, Set<String> entityNames, Set<String> usesAliases, List<String> issues) {
        Map<String, EntityIntent> byName = new HashMap<>();
        for (EntityIntent entity : model.getEntities()) {
            if (entity.getName() != null) {
                byName.put(entity.getName(), entity);
            }
        }
        Set<String> names = new HashSet<>();
        for (ScheduleIntent schedule : model.getSchedules()) {
            String name = schedule.getName();
            if (name == null || name.isBlank()) {
                issues.add("schedule has no name");
                continue;
            }
            if (!names.add(name)) {
                issues.add("duplicate schedule [" + name + "]");
            }
            if (schedule.getCron() == null || schedule.getCron()
                                                      .isBlank()) {
                issues.add("schedule [" + name + "] has no cron expression");
            } else {
                // Checked with the scheduler's own parser (#8235): a cron Quartz cannot run used to
                // generate and publish clean and be listed as an enabled job that never fired.
                String cronProblem = CronSupport.problem(schedule.getCron());
                if (cronProblem != null) {
                    issues.add("schedule [" + name + "] cron [" + schedule.getCron() + "] cannot be scheduled: " + cronProblem);
                }
            }
            // A cross-model source (model: <uses alias>) lives in another model; its existence and its
            // where/map/match field references are validated at GENERATION time against the owner's
            // .model (the same design-time split relations / dependsOn / leafOnly already use), so the
            // local entity/field checks are skipped and source stays null.
            boolean crossModelSource = schedule.getModel() != null && !schedule.getModel()
                                                                               .isBlank();
            EntityIntent source = null;
            if (crossModelSource) {
                if (!usesAliases.contains(schedule.getModel())) {
                    issues.add("schedule [" + name + "] source model [" + schedule.getModel()
                            + "] is not a declared uses: alias (declare it under the model's uses:)");
                }
                if (schedule.getEntity() == null || schedule.getEntity()
                                                            .isBlank()) {
                    issues.add("schedule [" + name + "] queries unknown entity [" + schedule.getEntity() + "]");
                }
            } else if (schedule.getEntity() == null || !entityNames.contains(schedule.getEntity())) {
                issues.add("schedule [" + name + "] queries unknown entity [" + schedule.getEntity() + "]");
            } else {
                source = byName.get(schedule.getEntity());
            }
            for (ScheduleConditionIntent condition : schedule.getWhere()) {
                if (condition.getField() == null || condition.getField()
                                                             .isBlank()) {
                    issues.add("schedule [" + name + "] has a where-condition with no field");
                }
                if (!SCHEDULE_OPERATORS.contains(condition.getOp())) {
                    issues.add("schedule [" + name + "] where-condition uses unsupported operator [" + condition.getOp()
                            + "] (supported: eq/ne/gt/ge/lt/le/like)");
                }
                validateScheduleMoment(condition, source, "schedule [" + name + "]", issues);
                validateWhereStatusValue(condition, source, "schedule [" + name + "]", issues);
            }
            // A schedule performs at least one per-row action: notify (mail), generate (create-from), or
            // BOTH (issue #7276) - one tick that records what it sent, which is what a reminder history
            // needs to be a record of the automated sends and not only of manual clicks.
            boolean hasNotify = schedule.getNotify() != null;
            boolean hasGenerate = schedule.getGenerate() != null;
            if (!hasNotify && !hasGenerate) {
                issues.add("schedule [" + name + "] has no action (add a notify or a generate)");
            }
            if (hasNotify) {
                if (crossModelSource) {
                    // The source's own properties are the OWNER's, resolved at GENERATION time against
                    // its .model (dirigible #7030) - the same split validation the where / map / generate
                    // references already use, so the local path checks below are skipped here. What stays
                    // refused is only what the owner alone can supply, checked next.
                    validateCrossModelScheduleNotify(schedule.getNotify(), "schedule [" + name + "] notify", schedule.getEntity(), issues);
                    validateNotifyBlock(schedule.getNotify(), "schedule [" + name + "] notify", null, model, false, issues);
                } else {
                    validateNotifyBlock(schedule.getNotify(), "schedule [" + name + "] notify", schedule.getEntity(), model, false, issues);
                }
            }
            if (hasGenerate) {
                validateScheduleGenerate(schedule, source, byName, entityNames, usesAliases, issues);
            }
            if (hasNotify && hasGenerate && !schedule.getGenerate()
                                                     .hasUnique()) {
                // The natural key is ADVISORY for a generate-only schedule (every intent authored before
                // it keeps generating what it did), but a combined tick has no such history: without it
                // the same row is mailed again on every single tick, forever, and the record written
                // beside each send says it was a new one. That is the failure the combined form exists to
                // remove, so it is refused rather than advised.
                issues.add("schedule [" + name + "] declares both notify and generate but no generate unique: natural key"
                        + " - the key is what makes one (row, level) send once; without it every tick re-mails every matched ["
                        + schedule.getEntity() + "] and writes another record beside it");
            }
            validateScheduleEscalate(schedule, source, byName, crossModelSource, issues);
            validateEscalationPlaceholders(schedule, byName, issues);
        }
    }

    /**
     * The {@code {escalation.<field>}} placeholders of a schedule's message (issue #7276) - the
     * per-level wording the ladder exists to make possible.
     *
     * <p>
     * An unresolvable placeholder degrades to its own literal text at generation, which for a dunning
     * mail means the customer is sent the characters {@code {escalation.Name}} where the level's name
     * should be. That is the silent failure this parser refuses everywhere else, so both ways of
     * getting there - no ladder at all, and a field the ladder does not declare - are errors here.
     */
    private static void validateEscalationPlaceholders(ScheduleIntent schedule, Map<String, EntityIntent> byName, List<String> issues) {
        NotificationIntent notify = schedule.getNotify();
        if (notify == null) {
            return;
        }
        List<String> paths = new ArrayList<>();
        collectEscalationScopedPaths(notify.getSubject(), paths);
        collectEscalationScopedPaths(notify.getBody(), paths);
        collectEscalationScopedPaths(notify.getHtml(), paths);
        if (paths.isEmpty()) {
            return;
        }
        String subject = "schedule [" + schedule.getName() + "] notify";
        EscalateIntent escalate = schedule.getEscalate();
        if (escalate == null) {
            issues.add(subject + " uses the " + NotificationSupport.ESCALATION_LOCAL + ". scope in [{" + paths.get(0)
                    + "}] but the schedule declares no escalate: ladder - there is no level to read");
            return;
        }
        EntityIntent ladder = escalate.getLadder() == null ? null : byName.get(escalate.getLadder());
        if (ladder == null) {
            return; // the ladder itself is already reported
        }
        for (String path : paths) {
            String field = path.substring(NotificationSupport.ESCALATION_LOCAL.length() + 1);
            if (field.isEmpty() || field.indexOf('.') >= 0 || fieldByName(ladder, field) == null) {
                issues.add(subject + " placeholder [{" + path + "}] is not a field of the escalate ladder [" + ladder.getName()
                        + "] - one field of the level, never a walk on");
            }
        }
    }

    /** The {@code {escalation.<field>}} placeholder paths of a subject / body. */
    private static void collectEscalationScopedPaths(String text, List<String> paths) {
        if (text == null || text.isEmpty()) {
            return;
        }
        java.util.regex.Matcher matcher = ESCALATION_PLACEHOLDER.matcher(text);
        while (matcher.find()) {
            paths.add(placeholderPath(matcher));
        }
    }

    /**
     * The days-past-due escalation ladder of a schedule (issue #7276): a row is placed at the HIGHEST
     * level whose {@code after} threshold it has passed, that level lands on the generated record
     * through {@code into}, and the record's natural key is what sends each level once.
     *
     * <p>
     * The rules are the ones that make the ladder mean what it reads as. It needs a {@code generate}:
     * without a record there is nothing that distinguishes a level already sent from one still due, so
     * a {@code notify}-only escalation would re-send its top level on every tick - the exact behaviour
     * the ladder is there to replace. It needs a LOCAL source, because the days are counted off a date
     * of the queried row and a cross-model row's properties are the owner's. And {@code into} must be
     * part of the {@code unique:} key: a key without the level identifies the FIRST reminder of a
     * document and then skips it forever, so the second and final notices are seeded but never sent -
     * which is precisely the symptom reported.
     */
    private static void validateScheduleEscalate(ScheduleIntent schedule, EntityIntent source, Map<String, EntityIntent> byName,
            boolean crossModelSource, List<String> issues) {
        EscalateIntent escalate = schedule.getEscalate();
        if (escalate == null) {
            return;
        }
        String subject = "schedule [" + schedule.getName() + "] escalate";
        GeneratesIntent g = schedule.getGenerate();
        if (g == null) {
            issues.add(subject + " has no generate - an escalation records the level it applied on the generated record,"
                    + " which is what sends each level once; add a generate with a unique: key naming the into: property");
            return;
        }
        if (crossModelSource) {
            issues.add(subject + " counts days off [" + escalate.getSince() + "] of the cross-model source [" + schedule.getEntity()
                    + "], whose properties belong to the [" + schedule.getModel() + "] model - keep an escalating schedule"
                    + " in the model that owns the row it ages");
            return;
        }
        String ladder = escalate.getLadder();
        EntityIntent ladderEntity = ladder == null ? null : byName.get(ladder);
        if (ladderEntity == null) {
            issues.add(subject + " ladder [" + ladder + "] is not an entity of this model");
        }
        FieldIntent after = ladderEntity == null || escalate.getAfter() == null ? null : fieldByName(ladderEntity, escalate.getAfter());
        if (ladderEntity != null && after == null) {
            issues.add(subject + " after [" + escalate.getAfter() + "] is not a field of the ladder [" + ladder + "]");
        } else if (after != null && !"integer".equals(after.getType())) {
            issues.add(subject + " after [" + escalate.getAfter() + "] is a [" + after.getType()
                    + "] field - the threshold is a whole number of days, so it must be an integer");
        }
        FieldIntent since = source == null || escalate.getSince() == null ? null : fieldByName(source, escalate.getSince());
        if (source != null && since == null) {
            issues.add(subject + " since [" + escalate.getSince() + "] is not a field of the queried entity [" + schedule.getEntity()
                    + "] - the days are counted off a date of the row");
        } else if (since != null && !"date".equals(since.getType())) {
            issues.add(subject + " since [" + escalate.getSince() + "] is a [" + since.getType()
                    + "] field - the ladder counts whole days, so it is measured from a date");
        }
        String into = escalate.getInto();
        if (into == null || into.isBlank()) {
            issues.add(subject + " has no into - name the property of [" + g.getTo() + "] the chosen level is written to");
            return;
        }
        boolean crossModelTarget = g.getUses() != null && !g.getUses()
                                                            .isBlank();
        EntityIntent target = crossModelTarget || g.getTo() == null ? null : byName.get(g.getTo());
        if (crossModelTarget) {
            issues.add(subject + " writes into [" + into + "] of the cross-model target [" + g.getTo()
                    + "] - whether that property points at this model's ladder is known only to the [" + g.getUses()
                    + "] model, so keep the history entity local");
            return;
        }
        if (target != null) {
            RelationIntent relation = toOneRelationNamed(target, into);
            if (relation == null) {
                issues.add(subject + " into [" + into + "] is not a to-one relation of [" + g.getTo() + "]");
            } else if (ladder != null && !ladder.equals(relation.getTo())) {
                issues.add(subject + " into [" + into + "] points at [" + relation.getTo() + "], not at the ladder [" + ladder + "]");
            }
        }
        if (assignsProperty(g, into)) {
            issues.add(subject + " into [" + into + "] is also assigned by the generate's map or defaults"
                    + " - the escalation is what picks the level, so remove the other assignment");
        }
        if (!uniqueNames(g, into)) {
            issues.add(subject + " into [" + into + "] is not part of the generate unique: key - without the level in the key"
                    + " the first reminder of a row is what the guard finds forever, so no row is ever escalated;"
                    + " key on the row's back-reference AND [" + into + "]");
        }
    }

    /** Whether a generate block's {@code map} or {@code defaults} already writes the named property. */
    private static boolean assignsProperty(GeneratesIntent g, String property) {
        String target = IntentNaming.pascalCase(property);
        return namesProperty(g.getMap(), target) || namesProperty(g.getDefaults(), target);
    }

    /** Whether a map's keys, read as target properties, include the given PascalCase property. */
    private static boolean namesProperty(Map<String, String> assignments, String target) {
        if (assignments == null) {
            return false;
        }
        for (String key : assignments.keySet()) {
            if (key != null && target.equals(IntentNaming.pascalCase(key))) {
                return true;
            }
        }
        return false;
    }

    /** Whether the generate's {@code unique:} natural key names the given target property. */
    private static boolean uniqueNames(GeneratesIntent g, String property) {
        if (!g.hasUnique()) {
            return false;
        }
        for (UniqueKeyIntent entry : g.getUnique()) {
            if (entry != null && !entry.isRun() && entry.getProperty() != null && IntentNaming.pascalCase(property)
                                                                                              .equals(IntentNaming.pascalCase(
                                                                                                      entry.getProperty()))) {
                return true;
            }
        }
        return false;
    }

    /**
     * The extra rules a {@code notify} carries when the schedule's SOURCE lives in another model
     * ({@code model: <uses alias>}, dirigible #7030). Everything about the source row - its properties,
     * the recipient, the placeholders, a bound report parameter - is resolved at generation time
     * against the owner's {@code .model}, exactly as the {@code where} / {@code map} / {@code generate}
     * references are. Three things cannot be, and are refused here rather than emitted as a job that
     * cannot compile or a mail that points somewhere wrong:
     *
     * <ul>
     * <li><b>A {@code relation.field} path on the source.</b> A foreign entity's relations are known
     * only to its owner model (the same rule a cross-model {@code generate map} states) - so a hop off
     * the source row has no target to load. Name a direct field of the row.</li>
     * <li><b>The {@code recordUrl} deep link.</b> The route it composes is this application's; the
     * record it would link lives in the owner's. A message that needs to point at it says so with
     * {@code appUrl} plus the owner's own path. The {@code shareUrl} share link likewise: only the
     * owner declares the record's {@code share:} and generates the code that mints it.</li>
     * <li><b>{@code attach: print} / {@code recordPrint}.</b> The rendered document's print feeder is
     * generated in the model that owns the entity, so only the owner can attach the source's own
     * document. A report ({@code attach: { report, bind }}) is this model's and is the point of the
     * lift.</li>
     * </ul>
     *
     * @param notify the block, may be {@code null}
     * @param subject the message prefix identifying the call site
     * @param sourceEntity the cross-model source entity name, for the messages
     * @param issues the collected issues
     */
    private static void validateCrossModelScheduleNotify(NotificationIntent notify, String subject, String sourceEntity,
            List<String> issues) {
        if (notify == null) {
            return;
        }
        Map<String, String> paths = new LinkedHashMap<>();
        addSourcePath(paths, "recipient", notify.getTo());
        addSourcePath(paths, "cc", notify.getCc());
        addSourcePath(paths, "bcc", notify.getBcc());
        addSourcePath(paths, "languageFrom", notify.getLanguageFrom());
        collectNotifyPlaceholders(notify.getSubject(), paths);
        collectNotifyPlaceholders(notify.getBody(), paths);
        collectNotifyPlaceholders(notify.getHtml(), paths);
        collectFileNamePaths(notify.getFileName(), paths);
        NotificationIntent.ReportAttachment report = notify.getReportAttachment();
        if (report != null) {
            for (Map.Entry<String, String> bound : report.bind()
                                                         .entrySet()) {
                addSourcePath(paths, "attach bind [" + bound.getKey() + "]", bound.getValue());
            }
        }
        for (Map.Entry<String, String> path : paths.entrySet()) {
            if (path.getValue()
                    .indexOf('.') >= 0) {
                issues.add(subject + " " + path.getKey() + " [" + path.getValue() + "] hops through a relation of the cross-model source ["
                        + sourceEntity + "], whose relations are known only to the [" + sourceEntity
                        + "] owner model - name a direct field of the source row, or keep the schedule in that model");
            }
        }
        if (paths.containsValue(NotificationSupport.RECORD_URL_TOKEN)) {
            issues.add(subject + " uses {" + NotificationSupport.RECORD_URL_TOKEN
                    + "}, which links a record of THIS application - the cross-model source [" + sourceEntity
                    + "] is a record of its own owner's application, so compose that link with {appUrl} and the owner's path");
        }
        if (paths.containsValue(NotificationSupport.SHARE_URL_TOKEN)) {
            issues.add(subject + " uses {" + NotificationSupport.SHARE_URL_TOKEN + "} on the cross-model source [" + sourceEntity
                    + "] - a share link is minted by the model that owns the record and declares its share:; keep the schedule there");
        }
        String outcome = notify.getOutcome();
        if (outcome != null && !outcome.isBlank()) {
            issues.add(subject + " declares outcome [" + outcome.trim() + "] on the cross-model source [" + sourceEntity
                    + "] - the stamp is written through that record's own repository and announced on its own failure topic, both of"
                    + " which are generated in the [" + sourceEntity + "] owner model; record the attempt where the record lives");
        }
        String attach = notify.getAttach();
        if (attach != null && !attach.isBlank() && !NotificationIntent.ATTACH_REPORT.equals(attach)) {
            issues.add(subject + " attaches [" + attach.trim() + "], the print of the cross-model source [" + sourceEntity
                    + "] - a document's print feeder is generated in the model that owns it, so only [" + sourceEntity
                    + "]'s own model can attach it; attach a report of this model instead");
        }
    }

    /**
     * Records a non-blank, path-shaped value under its call-site label (a literal address is not one).
     */
    private static void addSourcePath(Map<String, String> paths, String label, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        String trimmed = value.trim();
        if (NOTIFY_PATH.matcher(trimmed)
                       .matches()) {
            paths.put(label, trimmed);
        }
    }

    /** The {@code {path}} placeholders of one subject / body, appended under their own labels. */
    private static void collectNotifyPlaceholders(String text, Map<String, String> paths) {
        if (text == null || text.isEmpty()) {
            return;
        }
        java.util.regex.Matcher matcher = NOTIFY_PLACEHOLDER.matcher(text);
        while (matcher.find()) {
            paths.put("placeholder [{" + placeholderPath(matcher) + "}]", placeholderPath(matcher));
        }
    }

    /** The operand paths of a {@code fileName:} pattern's {@code {...}} tokens (formats stripped). */
    private static void collectFileNamePaths(String pattern, Map<String, String> paths) {
        if (pattern == null || pattern.isBlank()) {
            return;
        }
        java.util.regex.Matcher matcher = FILE_NAME_TOKEN.matcher(pattern);
        while (matcher.find()) {
            for (String operand : matcher.group(1)
                                         .split("\\|")) {
                int colon = operand.indexOf(':');
                addSourcePath(paths, "fileName token [" + operand.trim() + "]", colon < 0 ? operand : operand.substring(0, colon));
            }
        }
    }

    /**
     * A schedule's {@code generate} action creates one target record per matching row. The row is the
     * source, so {@code from} is implicit (the schedule's {@code entity}); the author declares
     * {@code to} (this model, or another via {@code uses:}), a {@code map} (target property -> a field,
     * a to-one relation, or a one-hop {@code relation.field} of the row) and {@code defaults}.
     * Composition-item cloning is out of scope here - it needs a selected document, so it belongs to an
     * on-demand {@code generates} action.
     */
    private static void validateScheduleGenerate(ScheduleIntent schedule, EntityIntent source, Map<String, EntityIntent> byName,
            Set<String> entityNames, Set<String> usesAliases, List<String> issues) {
        String name = schedule.getName();
        GeneratesIntent g = schedule.getGenerate();
        if (g.getTo() == null || g.getTo()
                                  .isBlank()) {
            issues.add("schedule [" + name + "] generate has no to entity");
        }
        boolean crossModel = g.getUses() != null && !g.getUses()
                                                      .isBlank();
        if (crossModel) {
            if (!usesAliases.contains(g.getUses())) {
                issues.add("schedule [" + name + "] generate uses unknown model alias [" + g.getUses()
                        + "] (declare it under the model's uses:)");
            }
        } else if (g.getTo() != null && !g.getTo()
                                          .isBlank()
                && !entityNames.contains(g.getTo())) {
            issues.add("schedule [" + name + "] generate to references unknown entity [" + g.getTo()
                    + "] (add a uses: alias if the target lives in another model)");
        }
        validateMapSource(source, byName, g.getMap(), "schedule [" + name + "]", "generate map", true, issues);
        validateMapTarget(crossModel || g.getTo() == null ? null : byName.get(g.getTo()), g.getMap(), "schedule [" + name + "]",
                "generate map", issues);
        if (g.getItems() != null || (g.getItemLines() != null && !g.getItemLines()
                                                                   .isEmpty())) {
            issues.add("schedule [" + name + "] generate declares items - item cloning is not supported for a scheduled generation;"
                    + " use an on-demand generates action for document-to-document cloning");
        }
        if (g.hasUndo() || g.hasReportRows() || g.getBackReference() != null || g.getWhere() != null || !g.getParameters()
                                                                                                          .isEmpty()) {
            issues.add("schedule [" + name + "] generate declares undo or a report's rows (fromReport, parameters, where, backReference)"
                    + " - those are a click on the record an on-demand generates runs from");
        }
        if (g.hasWhen() || g.getWhenMessage() != null) {
            issues.add("schedule [" + name + "] generate declares when - the guard of a click on the source record (#7992);"
                    + " a schedule selects the rows it generates from with its where: conditions");
        }
        // The escalation writes its chosen level onto the target too (issue #7276), so the natural key
        // may - and must - name it, although no map / defaults entry does.
        validateScheduleGenerateUnique(name, g, crossModel, byName, schedule.getEscalate() == null ? null
                : schedule.getEscalate()
                          .getInto(),
                issues);
        if (g.getChildren() != null) {
            validateGenerateChildren(name, g.getChildren(), 1, source, byName, entityNames, usesAliases, issues);
        }
    }

    /**
     * The natural key that makes a second run of a scheduled generation a no-op (issues #7070 and
     * #7106): {@code unique: [Project, period]} names the TARGET properties whose values identify the
     * output of one tick, and the generated job skips a source row whose target already exists with
     * those values. An entry may instead be {@code { run: month }} - the calendar period of the run,
     * for a target that has no period column to name.
     *
     * <p>
     * Every PROPERTY entry must be one this same block assigns through {@code map} or {@code defaults},
     * because the guard queries the target by the values it is about to write - a key column nothing
     * writes is queried as null, which either matches every row the schedule ever created (nothing is
     * ever generated again) or none of them (the duplicate this feature exists to stop). Naming it here
     * and not assigning it is therefore never what the author meant, and the mistake is silent at
     * runtime in both directions.
     *
     * <p>
     * A {@code run:} term stores nothing: it ranges over the target's own date property - the one this
     * block assigns from {@code now} - so a re-run on any day of the same month finds the document the
     * first tick wrote. That property is what makes the period comparable at all, so it must exist and
     * be unambiguous: a block that assigns no date from {@code now} is refused, and a block that
     * assigns more than one is refused until {@code of:} names which. A run term also never stands
     * alone - a key that is only a period identifies one target per period for the WHOLE schedule, so
     * the first matching row would generate and every other row be skipped as if it had already run.
     */
    private static void validateScheduleGenerateUnique(String name, GeneratesIntent g, boolean crossModel, Map<String, EntityIntent> byName,
            String escalatedInto, List<String> issues) {
        if (!g.hasUnique()) {
            return;
        }
        EntityIntent target = crossModel || g.getTo() == null ? null : byName.get(g.getTo());
        Set<String> seen = new HashSet<>();
        Set<String> assigned = new HashSet<>();
        for (String key : g.getMap()
                           .keySet()) {
            if (key != null) {
                assigned.add(key.toLowerCase(Locale.ROOT));
            }
        }
        for (String key : g.getDefaults()
                           .keySet()) {
            if (key != null) {
                assigned.add(key.toLowerCase(Locale.ROOT));
            }
        }
        if (escalatedInto != null && !escalatedInto.isBlank()) {
            assigned.add(escalatedInto.toLowerCase(Locale.ROOT));
        }
        int properties = 0;
        boolean run = false;
        for (UniqueKeyIntent entry : g.getUnique()) {
            String property = entry == null ? null : entry.getProperty();
            boolean named = property != null && !property.isBlank();
            if (entry == null || !named && !entry.isRun()) {
                issues.add("schedule [" + name + "] generate unique has a blank entry - each entry is either a target property or"
                        + " a period of the run (run: day | week | month | quarter | year)");
                continue;
            }
            if (named && entry.isRun()) {
                issues.add("schedule [" + name + "] generate unique entry names both the property [" + property + "] and the run period ["
                        + entry.getRun() + "] - one term per entry");
                continue;
            }
            if (entry.isRun()) {
                if (run) {
                    issues.add("schedule [" + name + "] generate unique declares run more than once - one tick fires in exactly one"
                            + " period");
                    continue;
                }
                run = true;
                validateScheduleGenerateUniqueRun(name, g, entry, target, issues);
                continue;
            }
            properties++;
            if (entry.getOf() != null) {
                issues.add("schedule [" + name + "] generate unique [" + property
                        + "] declares of - of names the target date a run: period ranges over, and a property term is compared"
                        + " to its own assigned value");
            }
            String key = property.toLowerCase(Locale.ROOT);
            if (!seen.add(key)) {
                issues.add("schedule [" + name + "] generate unique repeats [" + property + "]");
                continue;
            }
            if (!assigned.contains(key)) {
                issues.add("schedule [" + name + "] generate unique [" + property
                        + "] is not assigned by this generate's map or defaults - the guard queries the target by the values it"
                        + " is about to write, so a key the generation never sets is queried as null and can only match everything"
                        + " or nothing");
                continue;
            }
            if (target != null && !hasPropertyIgnoreCase(target, property)) {
                issues.add("schedule [" + name + "] generate unique [" + property + "] is not a field or to-one relation of ["
                        + target.getName() + "]");
            }
        }
        if (run && properties == 0) {
            issues.add("schedule [" + name + "] generate unique declares only the run period - that key identifies one [" + g.getTo()
                    + "] per period for the WHOLE schedule, so the first matching row would generate and every other row be skipped as"
                    + " if it had already run; name the target properties that identify the ROW as well");
        }
    }

    /**
     * The period-of-the-run term of a natural key (issue #7106). The recurring-template family - a
     * monthly rent bill, a quarterly retainer invoice - generates a plain document with a {@code date}
     * and no period column, so #7070's property-only key could not be declared there at all; on sta
     * `base-purchase-invoices` {@code monthly-recurring-bills}, run twice on the same day, created
     * three more DRAFT invoices with no key to name. The period needs no storage: the document's own
     * date carries it, so the guard ranges over that date and a re-run anywhere in the same period
     * finds what the first tick wrote.
     *
     * <p>
     * Which date is therefore the whole contract. It must be one this block assigns from {@code now} -
     * only then is the period the guard queries the period the row is written into - and there must be
     * exactly one, or {@code of:} must say which.
     */
    private static void validateScheduleGenerateUniqueRun(String name, GeneratesIntent g, UniqueKeyIntent entry, EntityIntent target,
            List<String> issues) {
        String period = entry.getRun()
                             .trim()
                             .toLowerCase(Locale.ROOT);
        if (!RUN_PERIODS.contains(period)) {
            issues.add("schedule [" + name + "] generate unique run [" + entry.getRun() + "] is not a period - one of "
                    + String.join(", ", RUN_PERIODS));
        }
        List<String> candidates = datesAssignedNow(g, target);
        String of = entry.getOf();
        if (of != null && !of.isBlank()) {
            if (candidates.stream()
                          .noneMatch(of::equalsIgnoreCase)) {
                issues.add("schedule [" + name + "] generate unique run of [" + of + "] is not a date property this generate assigns from"
                        + " now - the period the guard queries is the period the generated row is dated into, so the date it ranges"
                        + " over has to be the one the run itself writes (defaults: { " + of + ": now })");
            }
            return;
        }
        if (candidates.isEmpty()) {
            issues.add("schedule [" + name + "] generate unique declares run [" + period + "] but this generate assigns no date property"
                    + " from now - a period-of-the-run key needs no period column, it ranges over the date the run writes on the target,"
                    + " so add it (defaults: { date: now })");
            return;
        }
        if (candidates.size() > 1) {
            issues.add("schedule [" + name + "] generate unique declares run [" + period + "] and this generate assigns more than one date"
                    + " from now (" + String.join(", ", candidates) + ") - name the one the period ranges over with of:");
            return;
        }
        // Pin the single resolved date onto `of` so the generator ranges the run period over exactly the
        // property this type check chose. Parser and generator must not each define "the date assigned
        // from now" (issue #7229): the generator sees only rendered expressions, which carry the field's
        // type and not the AUTHORED type this check reads, so a string scan there counted fields this
        // check excludes and refused a valid generate with a misleading message.
        entry.setOf(candidates.get(0));
    }

    /**
     * The target date properties this create-from assigns from {@code now}, in declared order - the
     * candidates a {@code run:} period may range over. A {@code month} / {@code week} field is not one:
     * it already HOLDS the period as a string and is keyed on directly as an ordinary property entry.
     * An unresolvable (cross-model) target keeps every {@code now} assignment, since only its owner
     * knows the types - the ambiguity is then reported the same way and answered with {@code of:}.
     */
    private static List<String> datesAssignedNow(GeneratesIntent g, EntityIntent target) {
        List<String> dates = new ArrayList<>();
        for (Map.Entry<String, String> assignment : g.getDefaults()
                                                     .entrySet()) {
            String property = assignment.getKey();
            if (property == null || assignment.getValue() == null || !"now".equals(assignment.getValue()
                                                                                             .trim())) {
                continue;
            }
            if (target == null) {
                dates.add(property);
                continue;
            }
            for (FieldIntent field : target.getFields()) {
                if (property.equalsIgnoreCase(field.getName()) && "date".equals(field.getType())) {
                    dates.add(property);
                }
            }
        }
        return dates;
    }

    /**
     * Child blocks of a scheduled generation: each creates one child row of the just-generated parent
     * per element of a source collection. Two collection kinds - {@code forEach: &#123;
     * entity, match &#125;} (rows of a LOCAL entity whose field equals a source-row field) and
     * {@code forEach: &#123; days: workingDays &#125;} (the working days of the month, the date written
     * to {@code dayField}). {@code parent} names the child's to-one back to the generated parent
     * (resolved in the target's model at generation). Depth is capped at two levels.
     */
    private static void validateGenerateChildren(String name, List<GenerateChildIntent> children, int depth, EntityIntent source,
            Map<String, EntityIntent> byName, Set<String> entityNames, Set<String> usesAliases, List<String> issues) {
        if (depth > 2) {
            issues.add("schedule [" + name + "] generate children nest deeper than two levels - flatten the shape");
            return;
        }
        for (GenerateChildIntent child : children) {
            String subject = "schedule [" + name + "] generate child [" + (child.getTo() == null ? "?" : child.getTo()) + "]";
            if (child.getTo() == null || child.getTo()
                                              .isBlank()) {
                issues.add("schedule [" + name + "] generate has a child with no to entity");
                continue;
            }
            if (child.getParent() == null || child.getParent()
                                                  .isBlank()) {
                issues.add(subject + " has no parent relation (the child's to-one back to the generated record)");
            }
            Object forEachEntity = child.getForEach()
                                        .get("entity");
            Object forEachDays = child.getForEach()
                                      .get("days");
            if ((forEachEntity == null) == (forEachDays == null)) {
                issues.add(subject + " forEach must declare exactly one of entity (a local collection) or days: workingDays");
                continue;
            }
            if (forEachDays != null) {
                if (!"workingDays".equals(String.valueOf(forEachDays))) {
                    issues.add(subject + " forEach days [" + forEachDays + "] is not supported - only workingDays");
                }
                if (child.getDayField() == null || child.getDayField()
                                                        .isBlank()) {
                    issues.add(subject + " uses forEach days but declares no dayField to receive each date");
                }
                if (!child.getMap()
                          .isEmpty()) {
                    issues.add(subject + " a days child cannot map from a collection row - use defaults for literals");
                }
                if (child.getWhere() != null && !child.getWhere()
                                                      .isEmpty()) {
                    issues.add(subject + " a days child has no collection row to filter - where needs forEach entity");
                }
            } else {
                String collection = String.valueOf(forEachEntity);
                // The forEach collection may itself live in another model (forEach.model: <uses alias>);
                // its existence and match-key field are then validated at generation time.
                Object forEachModel = child.getForEach()
                                           .get("model");
                boolean forEachCrossModel = forEachModel != null && !String.valueOf(forEachModel)
                                                                           .isBlank();
                if (forEachCrossModel) {
                    if (!usesAliases.contains(String.valueOf(forEachModel))) {
                        issues.add(subject + " forEach model [" + forEachModel
                                + "] is not a declared uses: alias (declare it under the model's uses:)");
                    }
                } else if (!entityNames.contains(collection)) {
                    issues.add(subject + " forEach entity [" + collection + "] is not a local entity of this model");
                }
                Object match = child.getForEach()
                                    .get("match");
                if (!(match instanceof Map) || ((Map<?, ?>) match).isEmpty()) {
                    issues.add(subject + " forEach entity requires a match: { <collection field>: <source field> } condition");
                }
                validateGenerateChildWhere(child, subject, forEachCrossModel ? null : byName.get(collection), forEachCrossModel, byName,
                        issues);
            }
            if (child.getOnRefused() != null && !"skip".equals(child.getOnRefused())) {
                issues.add(subject + " onRefused [" + child.getOnRefused()
                        + "] is not supported - only skip (omit it to roll the whole source row back on a refusal)");
            }
            if (child.getChildren() != null) {
                validateGenerateChildren(name, child.getChildren(), depth + 1, source, byName, entityNames, usesAliases, issues);
            }
        }
    }

    /**
     * The row rule of an {@code entity} child (#8491): the {@code schedules[].where} triples, checked
     * by the same validators, over a field of the collection row or ONE relation hop
     * ({@code Employee.active}) - the hop is pushed into the row query as an {@code in} over the
     * relation's foreign key. A cross-model collection's fields and relations, and a cross-model hop
     * target's fields, belong to their owner models: they are checked where the owners' {@code .model}
     * files are read, at generation.
     */
    private static void validateGenerateChildWhere(GenerateChildIntent child, String subject, EntityIntent collection,
            boolean crossModelCollection, Map<String, EntityIntent> byName, List<String> issues) {
        if (child.getWhere() == null) {
            return;
        }
        for (ScheduleConditionIntent condition : child.getWhere()) {
            String field = condition.getField();
            if (field == null || field.isBlank()) {
                issues.add(subject + " has a where-condition with no field");
                continue;
            }
            if (!SCHEDULE_OPERATORS.contains(condition.getOp())) {
                issues.add(subject + " where-condition uses unsupported operator [" + condition.getOp()
                        + "] (supported: eq/ne/gt/ge/lt/le/like)");
            }
            String[] path = field.split("\\.", -1);
            if (path.length > 2) {
                issues.add(subject + " where-condition [" + field + "] goes deeper than one relation hop");
                continue;
            }
            EntityIntent owner = collection;
            ScheduleConditionIntent own = condition;
            if (path.length == 2) {
                if (crossModelCollection) {
                    // Its relations - and the model their targets live in - are in its owner's .model,
                    // read at generation; the operator check above is all that can be said here.
                    continue;
                }
                RelationIntent relation = collection == null ? null : toOneRelationByName(collection, path[0]);
                if (relation == null) {
                    issues.add(
                            subject + " where-condition [" + field + "] names no to-one relation [" + path[0] + "] of the forEach entity");
                    continue;
                }
                boolean crossModelTarget = relation.getModel() != null && !relation.getModel()
                                                                                   .isBlank();
                // A cross-model target's fields are the owner's: checked at generation against its .model.
                owner = crossModelTarget ? null : byName.get(relation.getTo());
                if (owner != null && fieldByName(owner, path[1]) == null) {
                    issues.add(subject + " where-condition [" + field + "] reads [" + path[1] + "], which is not a field of ["
                            + relation.getTo() + "]");
                    continue;
                }
                own = new ScheduleConditionIntent();
                own.setField(path[1]);
                own.setOp(condition.getOp());
                own.setValue(condition.getValue());
            } else if (collection != null && !hasPropertyIgnoreCase(collection, field)) {
                issues.add(subject + " where-condition reads [" + field + "], which is not a field or to-one relation of ["
                        + collection.getName() + "]");
                continue;
            }
            validateScheduleMoment(own, owner, subject, issues);
            validateWhereStatusValue(own, owner, subject, issues);
        }
    }

    /**
     * Each roll-up must have a unique name, a child entity, a {@code via} to-one relation of that child
     * pointing at a parent, and an integer {@code field} on the parent to maintain.
     *
     * <p>
     * A roll-up whose CHILD is owned by another model ({@code model: <uses alias>}) is checked against
     * that alias and its local {@code parent:} only - the foreign child's own relations and fields are
     * not in this document, so {@code via} / {@code of} / {@code by} are resolved at GENERATION time
     * against the owner's {@code .model}, the same design-time split every cross-model reference uses.
     */
    private static void validateRollups(IntentModel model, Set<String> usesAliases, List<String> issues) {
        java.util.Map<String, EntityIntent> byName = new java.util.HashMap<>();
        for (EntityIntent entity : model.getEntities()) {
            if (entity.getName() != null) {
                byName.put(entity.getName(), entity);
            }
        }
        Set<String> names = new HashSet<>();
        for (RollupIntent rollup : model.getRollups()) {
            String name = rollup.getName();
            if (name == null || name.isBlank()) {
                issues.add("rollup has no name");
                continue;
            }
            if (!names.add(name)) {
                issues.add("duplicate rollup [" + name + "]");
            }
            validateRollupMembershipAndTiming(rollup, name, byName, issues);
            validateRollupEnforce(rollup, name, byName, issues);
            if (rollup.isCrossModelChild()) {
                validateCrossModelChildRollup(rollup, name, byName, usesAliases, issues);
                continue;
            }
            if (rollup.getParent() != null && !rollup.getParent()
                                                     .isBlank()) {
                issues.add("rollup [" + name + "] declares parent [" + rollup.getParent()
                        + "], which belongs to a cross-model child only - a local roll-up's parent is the target of its via relation ["
                        + rollup.getVia() + "]");
            }
            EntityIntent child = byName.get(rollup.getEntity());
            if (child == null) {
                issues.add("rollup [" + name + "] counts unknown entity [" + rollup.getEntity()
                        + "] (add model: <alias> when it is owned by another model)");
                continue;
            }
            RelationIntent via = null;
            for (RelationIntent relation : child.getRelations()) {
                boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
                if (toOne && relation.getName() != null && relation.getName()
                                                                   .equals(rollup.getVia())) {
                    via = relation;
                }
            }
            if (via == null) {
                issues.add("rollup [" + name + "] via [" + rollup.getVia() + "] is not a to-one relation of [" + rollup.getEntity() + "]");
                continue;
            }
            boolean sum = "sum".equals(rollup.getOp());
            boolean latest = "latest".equals(rollup.getOp());
            if (via.getModel() != null && !via.getModel()
                                              .isBlank()) {
                // A CROSS-MODEL parent (the roll-up maintains a field on an entity another model owns).
                // Its properties are not in this document, so they are validated at GENERATION time
                // against the owner's model - the same split every cross-model reference uses. That now
                // covers `capacity` and `balance` too: both are pure arithmetic on the parent's own
                // numeric fields, and the guard they install is emitted into the CHILD's repository,
                // which this model owns (#7410). Only `status` stays local-only - it names seeds of the
                // owner's status nomenclature and moves the parent through them, which is the owner's
                // lifecycle to declare.
                if (rollup.getStatus() != null && !rollup.getStatus()
                                                         .isBlank()) {
                    issues.add("rollup [" + name + "] maintains a cross-model parent [" + via.getModel() + ":" + via.getTo()
                            + "], so status is not supported - it moves the parent through the owner's own status seeds;"
                            + " keep the status move in the model that owns the parent (capacity / balance are supported)");
                }
                // `balance` is written only where the capacity is known, so a lone one is a column
                // nothing ever fills. Refused on this direction only: it is new surface, so no model can
                // already carry it (the local direction has ignored it since the roll-up shipped).
                if (rollup.getBalance() != null && !rollup.getBalance()
                                                          .isBlank()
                        && (rollup.getCapacity() == null || rollup.getCapacity()
                                                                  .isBlank())) {
                    issues.add("rollup [" + name + "] declares balance [" + rollup.getBalance()
                            + "] on a cross-model parent without a capacity - the balance is capacity minus the sum,"
                            + " so declare the capacity field too");
                }
                if (sum && (rollup.getOf() == null || rollup.getOf()
                                                            .isBlank())) {
                    issues.add("rollup [" + name + "] with op: sum requires `of`");
                }
                if (latest && (rollup.getOf() == null || rollup.getOf()
                                                               .isBlank()
                        || rollup.getBy() == null || rollup.getBy()
                                                           .isBlank())) {
                    issues.add("rollup [" + name + "] with op: latest requires both `of` and `by`");
                }
                continue;
            }
            EntityIntent parent = byName.get(via.getTo());
            FieldIntent counter = parent == null ? null : fieldByName(parent, rollup.getField());
            if (counter == null) {
                issues.add("rollup [" + name + "] field [" + rollup.getField() + "] is not a field of parent [" + via.getTo() + "]");
            } else if (sum && !NUMERIC_TYPES.contains(counter.getType())) {
                issues.add("rollup [" + name + "] field [" + rollup.getField() + "] must be a numeric type to hold a sum");
            } else if (!sum && !latest && !INTEGER_PK_TYPES.contains(counter.getType())) {
                issues.add("rollup [" + name + "] field [" + rollup.getField() + "] must be an integer type to hold a count");
            }
            refuseRequiredRollupTarget(counter, name, "field", issues);
            if (latest) {
                // latest copies the child `of` value from the row with the greatest `by` date onto the
                // parent field; `of`+`by` required, `by` must be date/timestamp, and the parent field
                // should hold the same type as `of` (checked leniently: same logical type).
                FieldIntent of = rollupChildField(child, rollup.getOf());
                FieldIntent by = rollupChildField(child, rollup.getBy());
                if (rollup.getOf() == null || rollup.getOf()
                                                    .isBlank()) {
                    issues.add("rollup [" + name + "] with op latest must declare `of` (the child field to copy)");
                } else if (of == null) {
                    issues.add("rollup [" + name + "] of [" + rollup.getOf() + "] is not a field of [" + rollup.getEntity() + "]");
                }
                if (rollup.getBy() == null || rollup.getBy()
                                                    .isBlank()) {
                    issues.add(
                            "rollup [" + name + "] with op latest must declare `by` (the child date/timestamp field that orders the rows)");
                } else if (by == null) {
                    issues.add("rollup [" + name + "] by [" + rollup.getBy() + "] is not a field of [" + rollup.getEntity() + "]");
                } else if (!"date".equals(by.getType()) && !"timestamp".equals(by.getType())) {
                    issues.add("rollup [" + name + "] by [" + rollup.getBy() + "] must be a date/timestamp field");
                }
                if (of != null && counter != null && of.getType() != null && !of.getType()
                                                                                .equals(counter.getType())) {
                    issues.add("rollup [" + name + "] field [" + rollup.getField() + "] type [" + counter.getType()
                            + "] must match the copied `of` field type [" + of.getType() + "]");
                }
            }
            if (sum) {
                // sum needs a numeric child field to add up; capacity / balance (optional) are numeric parent
                // fields and status (optional) a to-one relation of the parent - see the balance/status roll-up.
                FieldIntent of = rollupChildField(child, rollup.getOf());
                if (rollup.getOf() == null || rollup.getOf()
                                                    .isBlank()) {
                    issues.add("rollup [" + name + "] with op sum must declare `of` (the child field to sum)");
                } else if (of == null) {
                    issues.add("rollup [" + name + "] of [" + rollup.getOf() + "] is not a field of [" + rollup.getEntity() + "]");
                } else if (!NUMERIC_TYPES.contains(of.getType())) {
                    issues.add("rollup [" + name + "] of [" + rollup.getOf() + "] must be a numeric field to sum");
                }
                requireNumericParentField(parent, rollup.getCapacity(), name, "capacity", via.getTo(), issues);
                requireNumericParentField(parent, rollup.getBalance(), name, "balance", via.getTo(), issues);
                if (!isBlank(rollup.getCapacity()) && parent != null) {
                    refuseRequiredRollupTarget(fieldByName(parent, rollup.getBalance()), name, "balance", issues);
                }
                if (rollup.getStatus() != null && !rollup.getStatus()
                                                         .isBlank()
                        && (parent == null || toOneRelationByName(parent, rollup.getStatus()) == null)) {
                    issues.add(
                            "rollup [" + name + "] status [" + rollup.getStatus() + "] is not a to-one relation of [" + via.getTo() + "]");
                }
                requireRollupStatusSeed(rollup, name, issues);
            }
        }
    }

    /**
     * A roll-up over a FOREIGN child: the link rows are owned by another model, the total lands on a
     * local parent. Only what is in this document can be checked here - the alias, the local
     * {@code parent:} and its target {@code field:}; {@code via} / {@code of} / {@code by} name
     * properties of the foreign child and are resolved against the owner's {@code .model} at generation
     * time, where a miss drops the roll-up loudly rather than emitting a handler that cannot compile.
     *
     * @param rollup the roll-up
     * @param name the roll-up name (already validated as present)
     * @param byName the local entities by name
     * @param usesAliases the declared {@code uses:} aliases
     * @param issues the collecting issue list
     */
    private static void validateCrossModelChildRollup(RollupIntent rollup, String name, java.util.Map<String, EntityIntent> byName,
            Set<String> usesAliases, List<String> issues) {
        if (!usesAliases.contains(rollup.getModel())) {
            issues.add("rollup [" + name + "] counts entity [" + rollup.getEntity() + "] of model [" + rollup.getModel()
                    + "], which is not a declared uses: alias (declare it under the model's uses:)");
        }
        if (isBlank(rollup.getEntity())) {
            issues.add("rollup [" + name + "] declares model [" + rollup.getModel() + "] but no entity to count");
        }
        if (isBlank(rollup.getVia())) {
            issues.add("rollup [" + name + "] with a cross-model child requires via - the [" + rollup.getEntity()
                    + "] to-one relation that points at [" + rollup.getParent() + "]");
        }
        // The parent cannot be derived from `via` here (the foreign child's relations are elsewhere), so
        // it is authored - and it must be LOCAL: a total that lands in a third model is that model's
        // roll-up to declare, and writing it from here would invert the dependency edge.
        EntityIntent parent = isBlank(rollup.getParent()) ? null : byName.get(rollup.getParent());
        if (isBlank(rollup.getParent())) {
            issues.add("rollup [" + name + "] counts the cross-model child [" + rollup.getModel() + ":" + rollup.getEntity()
                    + "], so it must declare parent: <local entity> - the entity its [" + rollup.getField() + "] field belongs to");
            return;
        }
        if (parent == null) {
            issues.add("rollup [" + name + "] parent [" + rollup.getParent()
                    + "] is not an entity of this model - the parent of a cross-model roll-up must be local");
            return;
        }
        boolean sum = "sum".equals(rollup.getOp());
        boolean latest = "latest".equals(rollup.getOp());
        FieldIntent counter = fieldByName(parent, rollup.getField());
        if (counter == null) {
            issues.add("rollup [" + name + "] field [" + rollup.getField() + "] is not a field of parent [" + rollup.getParent() + "]");
        } else if (sum && !NUMERIC_TYPES.contains(counter.getType())) {
            issues.add("rollup [" + name + "] field [" + rollup.getField() + "] must be a numeric type to hold a sum");
        } else if (!sum && !latest && !INTEGER_PK_TYPES.contains(counter.getType())) {
            issues.add("rollup [" + name + "] field [" + rollup.getField() + "] must be an integer type to hold a count");
        }
        refuseRequiredRollupTarget(counter, name, "field", issues);
        if (sum && isBlank(rollup.getOf())) {
            issues.add("rollup [" + name + "] with op sum must declare `of` (the child field to sum)");
        }
        if (latest && (isBlank(rollup.getOf()) || isBlank(rollup.getBy()))) {
            issues.add("rollup [" + name + "] with op latest must declare both `of` (the child field to copy) and `by` (the child"
                    + " date/timestamp field that orders the rows)");
        }
        // capacity / balance / status are all writes on the LOCAL parent (the balance a payment still has
        // unapplied, the status it reaches when it is fully applied), so they are validated here exactly
        // as for a local child. What a foreign child cannot carry is the capacity GUARD - it lives in the
        // child's own DAO, which the owner model generates - and the generator says so out loud rather
        // than letting a capacity look like an enforced limit.
        if (sum) {
            requireNumericParentField(parent, rollup.getCapacity(), name, "capacity", rollup.getParent(), issues);
            requireNumericParentField(parent, rollup.getBalance(), name, "balance", rollup.getParent(), issues);
            if (!isBlank(rollup.getCapacity())) {
                refuseRequiredRollupTarget(fieldByName(parent, rollup.getBalance()), name, "balance", issues);
            }
            if (!isBlank(rollup.getStatus()) && toOneRelationByName(parent, rollup.getStatus()) == null) {
                issues.add("rollup [" + name + "] status [" + rollup.getStatus() + "] is not a to-one relation of [" + rollup.getParent()
                        + "]");
            }
            requireRollupStatusSeed(rollup, name, issues);
        }
    }

    /**
     * A derived field that sums or copies a {@code sensitive:} child field re-exposes on its target
     * exactly what the child hides whenever the target entity has a personal (my) surface - the leak
     * class where the leaf value is scrubbed from the personal wire but its total still travels it.
     * Close it by construction: before validation, every rollup target field ({@code op: sum} /
     * {@code latest}), every {@code aggregate: true} master field, and every {@code aggregates:} target
     * field fed by a sensitive source becomes {@code sensitive} automatically when the target entity is
     * personal-surfaced (an own personal owner relation, or the scope inherited through a composition
     * parent chain). A target without a personal surface keeps the authored visibility - there is
     * nothing to leak there.
     */
    private static void propagateSensitiveDerivations(IntentModel model) {
        java.util.Map<String, EntityIntent> byName = new java.util.HashMap<>();
        for (EntityIntent entity : model.getEntities()) {
            if (entity.getName() != null) {
                byName.put(entity.getName(), entity);
            }
        }
        // rollups: the child's `of` field feeds the parent's `field`
        for (RollupIntent rollup : model.getRollups()) {
            // A cross-model child's fields are not in this document, so its flags cannot be read (nor
            // could a same-named local entity stand in for it) - the local target field carries whatever
            // its author declared.
            EntityIntent child = rollup.isCrossModelChild() ? null : byName.get(rollup.getEntity());
            if (child == null) {
                continue;
            }
            RelationIntent via = toOneRelationByName(child, rollup.getVia());
            EntityIntent parent = via == null ? null : byName.get(via.getTo());
            FieldIntent of = rollup.getOf() == null || parent == null ? null : fieldByName(child, rollup.getOf());
            FieldIntent target = parent == null ? null : fieldByName(parent, rollup.getField());
            if (of != null && target != null && of.isSensitive() && !target.isSensitive()
                    && hasPersonalSurface(byName, parent, new HashSet<>())) {
                target.setSensitive(true);
            }
        }
        // aggregate: true master fields recomputed from the same-named field of a composition child
        for (EntityIntent parent : model.getEntities()) {
            if (!hasPersonalSurface(byName, parent, new HashSet<>())) {
                continue;
            }
            for (FieldIntent target : parent.getFields()) {
                if (!target.isAggregate() || target.isSensitive()) {
                    continue;
                }
                for (EntityIntent child : model.getEntities()) {
                    for (RelationIntent relation : child.getRelations()) {
                        if (relation.isComposition() && parent.getName() != null && parent.getName()
                                                                                          .equals(relation.getTo())) {
                            FieldIntent source = fieldByName(child, target.getName());
                            if (source != null && source.isSensitive()) {
                                target.setSensitive(true);
                            }
                        }
                    }
                }
            }
        }
        // aggregates: the source entity's `sum` field feeds the target entity's `field`, keyed by the
        // shared FKs. Same leak shape one entity further out - the keyed aggregate materialises the total
        // of a hidden figure into a SEPARATE entity, which is exactly what a personal surface over that
        // target would then serve.
        for (AggregateIntent aggregate : model.getAggregates()) {
            EntityIntent source = byName.get(aggregate.getOf());
            EntityIntent target = byName.get(aggregate.getInto());
            if (source == null || target == null || aggregate.getSum() == null) {
                continue;
            }
            FieldIntent of = fieldByName(source, aggregate.getSum());
            FieldIntent field = aggregate.getField() == null ? null : fieldByName(target, aggregate.getField());
            if (of != null && field != null && of.isSensitive() && !field.isSensitive()
                    && hasPersonalSurface(byName, target, new HashSet<>())) {
                field.setSensitive(true);
            }
        }
    }

    /**
     * The same leak one hop out, for the role allow-list: a field that sums or copies a
     * {@code visibleTo:} field re-serves on its own entity exactly the figure the source restricts, and
     * there it is an ordinary column every reader gets. So a derived field fed by a restricted source
     * inherits its allow-list - across the three derivation shapes
     * {@code propagateSensitiveDerivations} covers (a rollup target, an {@code aggregate: true} master
     * field, an {@code aggregates:} target).
     *
     * <p>
     * Unconditional, unlike the sensitive propagation: {@code sensitive} only matters where a personal
     * surface exists, while {@code visibleTo} scopes the power surface itself, which every entity has.
     * A target that declares its own {@code visibleTo} is left alone - the author has already said who
     * may see the total, and inheriting on top of that could only widen or narrow it behind their back.
     */
    private static void propagateRestrictedDerivations(IntentModel model) {
        java.util.Map<String, EntityIntent> byName = new java.util.HashMap<>();
        for (EntityIntent entity : model.getEntities()) {
            if (entity.getName() != null) {
                byName.put(entity.getName(), entity);
            }
        }
        for (RollupIntent rollup : model.getRollups()) {
            // A cross-model child's fields are not in this document, so its flags cannot be read (nor
            // could a same-named local entity stand in for it) - the local target field carries whatever
            // its author declared.
            EntityIntent child = rollup.isCrossModelChild() ? null : byName.get(rollup.getEntity());
            if (child == null) {
                continue;
            }
            RelationIntent via = toOneRelationByName(child, rollup.getVia());
            EntityIntent parent = via == null ? null : byName.get(via.getTo());
            FieldIntent of = rollup.getOf() == null || parent == null ? null : fieldByName(child, rollup.getOf());
            FieldIntent target = parent == null ? null : fieldByName(parent, rollup.getField());
            inheritVisibleTo(of, target);
        }
        for (EntityIntent parent : model.getEntities()) {
            for (FieldIntent target : parent.getFields()) {
                if (!target.isAggregate()) {
                    continue;
                }
                for (EntityIntent child : model.getEntities()) {
                    for (RelationIntent relation : child.getRelations()) {
                        if (relation.isComposition() && parent.getName() != null && parent.getName()
                                                                                          .equals(relation.getTo())) {
                            inheritVisibleTo(fieldByName(child, target.getName()), target);
                        }
                    }
                }
            }
        }
        for (AggregateIntent aggregate : model.getAggregates()) {
            EntityIntent source = byName.get(aggregate.getOf());
            EntityIntent target = byName.get(aggregate.getInto());
            if (source == null || target == null || aggregate.getSum() == null) {
                continue;
            }
            inheritVisibleTo(fieldByName(source, aggregate.getSum()),
                    aggregate.getField() == null ? null : fieldByName(target, aggregate.getField()));
        }
    }

    /** Copy a restricted source's allow-list onto a derived field that declares none of its own. */
    private static void inheritVisibleTo(FieldIntent source, FieldIntent derived) {
        if (source == null || derived == null || source.getVisibleTo()
                                                       .isEmpty()
                || !derived.getVisibleTo()
                           .isEmpty()) {
            return;
        }
        derived.setVisibleTo(new ArrayList<>(source.getVisibleTo()));
    }

    /**
     * Whether the entity gets a personal (my) surface: it declares a personal owner relation of its
     * own, or inherits the scope through a composition parent chain (cycle-guarded).
     */
    private static boolean hasPersonalSurface(java.util.Map<String, EntityIntent> byName, EntityIntent entity, Set<String> seen) {
        if (entity == null || entity.getName() == null || !seen.add(entity.getName())) {
            return false;
        }
        for (RelationIntent relation : entity.getRelations()) {
            if (relation.isPersonal()) {
                return true;
            }
        }
        for (RelationIntent relation : entity.getRelations()) {
            if (relation.isComposition() && hasPersonalSurface(byName, byName.get(relation.getTo()), seen)) {
                return true;
            }
        }
        return false;
    }

    /**
     * A period expansion must name a declared master ({@code from}) and child ({@code into}) entity,
     * where the child has a to-one relation back to the master; {@code between.start}/{@code end} are
     * {@code date} fields of the master; {@code unit} is day / week / month; {@code skipDays} (day unit
     * only) are weekday indexes 0..6; {@code map} assigns the {@code period} token to a {@code date}
     * field of the child; {@code defaults} name child fields; {@code spread} divides a numeric master
     * field over a numeric child field; {@code count} names a numeric master field for the row count.
     */
    private static void validateExpansions(IntentModel model, List<String> issues) {
        java.util.Map<String, EntityIntent> byName = new java.util.HashMap<>();
        for (EntityIntent entity : model.getEntities()) {
            if (entity.getName() != null) {
                byName.put(entity.getName(), entity);
            }
        }
        Set<String> names = new HashSet<>();
        for (ExpansionIntent expansion : model.getExpansions()) {
            String name = expansion.getName();
            if (name == null || name.isBlank()) {
                issues.add("expansion has no name");
                continue;
            }
            if (!names.add(name)) {
                issues.add("duplicate expansion [" + name + "]");
            }
            String subject = "expansion [" + name + "]";
            EntityIntent master = byName.get(expansion.getFrom());
            if (master == null) {
                issues.add(subject + " expands unknown entity [" + expansion.getFrom() + "]");
                continue;
            }
            EntityIntent child = byName.get(expansion.getInto());
            if (child == null) {
                issues.add(subject + " generates into unknown entity [" + expansion.getInto() + "]");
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
                issues.add(
                        subject + " requires a to-one relation from [" + expansion.getInto() + "] back to [" + expansion.getFrom() + "]");
            }
            String unit = expansion.getUnit() == null || expansion.getUnit()
                                                                  .isBlank() ? "day"
                                                                          : expansion.getUnit()
                                                                                     .trim()
                                                                                     .toLowerCase(Locale.ROOT);
            if (!"day".equals(unit) && !"week".equals(unit) && !"month".equals(unit)) {
                issues.add(subject + " has unknown unit [" + expansion.getUnit() + "] (supported: day, week, month)");
            }
            if (!expansion.getSkipDays()
                          .isEmpty()) {
                if (!"day".equals(unit)) {
                    issues.add(subject + " skipDays applies to unit day only");
                }
                for (Integer d : expansion.getSkipDays()) {
                    if (d == null || d < 0 || d > 6) {
                        issues.add(subject + " skipDays entries must be weekday indexes 0 (Sunday) .. 6 (Saturday)");
                        break;
                    }
                }
            }
            if (expansion.getBetween() == null) {
                issues.add(subject + " requires between: { start, end } naming date fields of [" + expansion.getFrom() + "]");
            } else {
                requireDateField(master, expansion.getBetween()
                                                  .getStart(),
                        subject, "between.start", issues);
                requireDateField(master, expansion.getBetween()
                                                  .getEnd(),
                        subject, "between.end", issues);
            }
            if (expansion.getMap()
                         .isEmpty()) {
                issues.add(subject + " requires map: { <childDateField>: period }");
            }
            for (java.util.Map.Entry<String, String> entry : expansion.getMap()
                                                                      .entrySet()) {
                if (!"period".equals(entry.getValue())) {
                    issues.add(subject + " map value [" + entry.getValue() + "] is not supported (only the `period` token)");
                }
                requireDateField(child, entry.getKey(), subject, "map field", issues);
            }
            for (String field : expansion.getDefaults()
                                         .keySet()) {
                if (fieldByName(child, field) == null) {
                    issues.add(subject + " defaults field [" + field + "] is not a field of [" + expansion.getInto() + "]");
                }
            }
            if (expansion.getSpread() != null) {
                ExpansionIntent.Spread spread = expansion.getSpread();
                requireNumericFieldOf(master, spread.getTotal(), subject, "spread.total", expansion.getFrom(), issues);
                requireNumericFieldOf(child, spread.getInto(), subject, "spread.into", expansion.getInto(), issues);
                if (spread.getRound() != null && (spread.getRound() < 0 || spread.getRound() > 6)) {
                    issues.add(subject + " spread.round must be between 0 and 6");
                }
            }
            if (expansion.getCount() != null && !expansion.getCount()
                                                          .isBlank()) {
                requireNumericFieldOf(master, expansion.getCount(), subject, "count", expansion.getFrom(), issues);
            }
        }
    }

    /** Validate a required {@code date} field reference on an expansion. */
    private static void requireDateField(EntityIntent entity, String field, String subject, String role, List<String> issues) {
        if (field == null || field.isBlank()) {
            issues.add(subject + " requires " + role);
            return;
        }
        FieldIntent resolved = fieldByName(entity, field);
        if (resolved == null || !"date".equals(resolved.getType())) {
            issues.add(subject + " " + role + " [" + field + "] is not a date field of [" + entity.getName() + "]");
        }
    }

    /** Validate a numeric field reference on an expansion (spread total/into, count). */
    private static void requireNumericFieldOf(EntityIntent entity, String field, String subject, String role, String entityName,
            List<String> issues) {
        if (field == null || field.isBlank()) {
            issues.add(subject + " requires " + role);
            return;
        }
        FieldIntent resolved = fieldByName(entity, field);
        if (resolved == null || !NUMERIC_TYPES.contains(resolved.getType())) {
            issues.add(subject + " " + role + " [" + field + "] is not a numeric field of [" + entityName + "]");
        }
    }

    /**
     * A roll-up {@code status:} moves the parent to the seed of the band its sum is in, so it needs at
     * least one: {@code statusWhenFull} (the sum reached the capacity) and/or {@code statusWhenPartial}
     * (the sum is positive but below it). Naming only one is valid - the roll-up then owns only that
     * band (#7941) - but naming neither leaves it nothing to set.
     */
    private static void requireRollupStatusSeed(RollupIntent rollup, String name, List<String> issues) {
        if (!isBlank(rollup.getStatus()) && rollup.getStatusWhenFull() == null && rollup.getStatusWhenPartial() == null) {
            issues.add("rollup [" + name + "] declares status [" + rollup.getStatus()
                    + "] but neither statusWhenFull nor statusWhenPartial - name the status seed the roll-up sets when the sum"
                    + " reaches the capacity, the one it sets while the sum is below it, or both");
        }
    }

    /** Validate an optional numeric parent field named on a roll-up (capacity / balance). */
    private static void requireNumericParentField(EntityIntent parent, String field, String rollup, String role, String parentName,
            List<String> issues) {
        if (field == null || field.isBlank()) {
            return;
        }
        FieldIntent f = parent == null ? null : fieldByName(parent, field);
        if (f == null || !NUMERIC_TYPES.contains(f.getType())) {
            issues.add("rollup [" + rollup + "] " + role + " [" + field + "] must be a numeric field of [" + parentName + "]");
        }
    }

    /**
     * A roll-up target is derived, so it is read-only (#8442): a REST create drops it and the first
     * child event writes it. Declared {@code required} with no server-side source (a
     * {@code defaultValue}, a {@code calculatedOnCreate}), it would refuse every create of its parent,
     * which cannot supply it.
     */
    private static void refuseRequiredRollupTarget(FieldIntent target, String rollup, String role, List<String> issues) {
        if (target != null && target.isRequired() && !hasServerSideSource(target)) {
            issues.add("rollup [" + rollup + "] " + role + " [" + target.getName() + "] is required, but the roll-up writes it"
                    + " only once a child exists and a create cannot supply it - give it a defaultValue (e.g. 0) or a"
                    + " calculatedOnCreate, or drop `required`");
        }
    }

    private static FieldIntent fieldByName(EntityIntent entity, String name) {
        for (FieldIntent field : entity.getFields()) {
            if (name != null && name.equals(field.getName())) {
                return field;
            }
        }
        return null;
    }

    /**
     * A field a roll-up reads off its child (#7947): a declared one, or a column the EDM generator
     * injects - a file child's metadata ({@code EdmIntentGenerator.attachmentProperties}, a snapshot's
     * {@code Version}) and the audit columns of an audited or file child - typed as its column is.
     * Without these, a roll-up could not mirror the newest upload's path onto its parent.
     */
    private static FieldIntent rollupChildField(EntityIntent child, String name) {
        FieldIntent declared = fieldByName(child, name);
        if (declared != null || name == null) {
            return declared;
        }
        Map<String, String> injected = new HashMap<>();
        if (child.isFileChild()) {
            injected.putAll(
                    Map.of("filename", "string", "contenttype", "string", "filesize", "long", "storagepath", "string", "uuid", "string"));
            if (child.isSnapshot()) {
                injected.put("version", "integer");
            }
        }
        if (child.isFileChild() || child.isAudited()) {
            injected.putAll(Map.of("createdat", "timestamp", "createdby", "string", "updatedat", "timestamp", "updatedby", "string"));
        }
        String type = injected.get(name.toLowerCase(Locale.ROOT));
        if (type == null) {
            return null;
        }
        FieldIntent column = new FieldIntent();
        column.setName(name);
        column.setType(type);
        return column;
    }

    /**
     * Each inbound ingest must have a unique name, a declared entity to create from the payload, and
     * exactly one arrival: an HTTP {@code path} or a {@code source} naming exactly one of a queue, a
     * topic or a polled folder. Declaring both (or neither) is ambiguous about what gets generated, so
     * it fails at parse rather than silently generating one of them.
     *
     * <p>
     * An entry may additionally declare how the arrival is READ - an {@code accept:} gate and a
     * {@code map:} projection onto the entity, including the business-key lookups that fill its
     * relations. {@link ArrivalSupport} owns those rules; they apply to all three arrivals, since what
     * the payload looks like has nothing to do with what it travelled on.
     */
    private static void validateInbound(IntentModel model, Set<String> entityNames, List<String> issues) {
        Set<String> names = new HashSet<>();
        Map<String, EntityIntent> byName = IntentEntities.byName(model);
        for (InboundIntent inbound : model.getInbound()) {
            String name = inbound.getName();
            if (name == null || name.isBlank()) {
                issues.add("inbound has no name");
                continue;
            }
            if (!names.add(name)) {
                issues.add("duplicate inbound [" + name + "]");
            }
            String subject = "inbound [" + name + "]";
            boolean http = inbound.getPath() != null && !inbound.getPath()
                                                                .isBlank();
            InboundSourceIntent source = inbound.getSource();
            if (http && source != null) {
                issues.add(subject + " declares both a path and a source - an ingest arrives one way");
            } else if (!http && source == null) {
                issues.add(subject + " has no path and no source (queue/topic/folder)");
            } else if (source != null) {
                validateInboundSource(source, subject, issues);
            }
            if (inbound.getCreate() == null || !entityNames.contains(inbound.getCreate())) {
                issues.add(subject + " creates unknown entity [" + inbound.getCreate() + "]");
            }
            ArrivalSupport.validate(inbound, byName.get(inbound.getCreate()), byName, subject, issues);
        }
    }

    /**
     * A non-HTTP inbound source names exactly one arrival channel; a polled folder additionally needs
     * the cron that polls it (there is no file-system watch - the drop folder is scanned on a
     * schedule).
     */
    private static void validateInboundSource(InboundSourceIntent source, String subject, List<String> issues) {
        int declared = 0;
        boolean folder = source.getFolder() != null && !source.getFolder()
                                                              .isBlank();
        if (source.getQueue() != null && !source.getQueue()
                                                .isBlank()) {
            declared++;
        }
        if (source.getTopic() != null && !source.getTopic()
                                                .isBlank()) {
            declared++;
        }
        if (folder) {
            declared++;
        }
        if (declared != 1) {
            issues.add(subject + " source must declare exactly one of queue/topic/folder");
            return;
        }
        boolean cron = source.getCron() != null && !source.getCron()
                                                          .isBlank();
        if (folder && !cron) {
            issues.add(subject + " source folder [" + source.getFolder() + "] has no cron to poll it on");
        }
        if (folder && cron) {
            String cronProblem = CronSupport.problem(source.getCron());
            if (cronProblem != null) {
                issues.add(subject + " source cron [" + source.getCron() + "] cannot be scheduled: " + cronProblem);
            }
        }
        if (!folder && cron) {
            issues.add(subject + " source declares a cron, which only a folder source polls on");
        }
    }

    /**
     * A {@code where} value that names a moment - the current date or timestamp, optionally offset by
     * an ISO-8601 duration ({@code CURRENT_TIMESTAMP-PT30M}, {@code CURRENT_DATE+P7D}) - must be a
     * moment the comparison can actually make.
     *
     * <p>
     * Three ways it cannot, all of which would otherwise be a query that silently never matches: an
     * offset that is not a single ISO-8601 amount the token's shape can carry (a date has no time
     * component); a moment compared against a field that is not temporal at all; and a moment of the
     * other shape than the field's - a timestamp handed to a date column. The last is checked for a
     * bare token too, since "compared in the queried field's own shape" is the rule for the whole value
     * form rather than a rule the offset introduced.
     *
     * <p>
     * A field the source does not declare is left alone: it may be one of the {@code audit: true}
     * columns (which is where a staleness sweep most often looks) or a field of a cross-model source,
     * whose properties are only resolvable at generation time.
     */
    private static void validateScheduleMoment(ScheduleConditionIntent condition, EntityIntent source, String subject,
            List<String> issues) {
        ScheduleSupport.Moment moment = ScheduleSupport.moment(condition.getValue());
        if (moment == null) {
            return; // an ordinary literal
        }
        if (!moment.offsetValid()) {
            issues.add(subject + " where-condition on [" + condition.getField() + "] has an offset [" + moment.duration()
                    + "] that is not a single ISO-8601 duration this shape can carry"
                    + (moment.shape() == ScheduleSupport.Moment.Shape.DATE
                            ? " - a date takes a date-only amount (P7D / P1M / P1Y), not a time one"
                            : " - use e.g. PT30M, PT12H, P7D or P1M"));
            return;
        }
        FieldIntent field = source == null ? null : fieldByName(source, condition.getField());
        if (field == null) {
            return; // an audit column, or a cross-model source - resolved at generation time
        }
        ScheduleSupport.Moment.Shape fieldShape = ScheduleSupport.shapeOf(field.getType());
        if (fieldShape == null) {
            issues.add(subject + " where-condition compares the non-temporal field [" + condition.getField() + "] (type [" + field.getType()
                    + "]) with the moment [" + condition.getValue() + "]");
            return;
        }
        if (fieldShape != moment.shape() && moment.start() != null) {
            // A period start (#8664) is the first DAY of the run's month / quarter / year.
            issues.add(subject + " where-condition compares the [" + field.getType() + "] field [" + condition.getField() + "] with ["
                    + condition.getValue() + "] - a period start is a date, so it compares only with a date field");
        } else if (fieldShape != moment.shape()) {
            issues.add(subject + " where-condition compares the [" + field.getType() + "] field [" + condition.getField()
                    + "] with a moment of the other shape - use "
                    + (fieldShape == ScheduleSupport.Moment.Shape.DATE ? "CURRENT_DATE" : "CURRENT_TIMESTAMP"));
        }
    }

    /**
     * A {@code where} condition on the queried entity's own {@code function: EntityStatus} relation
     * must carry a status ID.
     *
     * <p>
     * A status may be referenced by its seeded NAME, and that rewrite ({@code StatusSymbolResolver},
     * issue #7251) runs on the raw tree before this validation - so a name never arrives here: it has
     * already become the seed id, or been refused as an unknown one. What can still arrive is a value
     * no status can ever equal (a stage word, a blank, a moment token), which renders as
     * {@code .eq("Status", "OVERDUE")} into the generated query and then matches nothing for as long as
     * the schedule keeps ticking. Refusing it here also keeps the invariant checkable independently of
     * the resolver's site list - the drift that left {@code schedules[].where} behind when the sibling
     * {@code items: where:} gained the rewrite.
     *
     * <p>
     * Only the status condition is checked: every other condition compares an ordinary column, where a
     * string literal is just a literal. A cross-model source has no local relations to check against -
     * neither its nomenclature nor even WHICH of the conditions names its status is knowable here - so
     * it keeps the numeric-id form the same way every other cross-model status site does, and a name
     * written there is refused where the owner's {@code .model} is in hand: at generation time, by
     * {@code GlueIntentGenerator} (issue #7288), rather than left to render as a string compared
     * against the integer status FK. A {@code null} value is the presence test (#7984) - "no status
     * yet" - not a status to resolve.
     */
    private static void validateWhereStatusValue(ScheduleConditionIntent condition, EntityIntent source, String subject,
            List<String> issues) {
        if (source == null || source.getRelations() == null || condition.getField() == null || condition.getValue() == null) {
            return;
        }
        for (RelationIntent relation : source.getRelations()) {
            if (!relation.isEntityStatus() || relation.getName() == null || !relation.getName()
                                                                                     .equalsIgnoreCase(condition.getField())) {
                continue;
            }
            if (!isIntegerLiteral(condition.getValue())) {
                issues.add(subject + " where-condition on the status relation [" + relation.getName() + "] compares it with ["
                        + condition.getValue() + "], which is not a status - a status is an integer FK, so name the seeded status"
                        + " (resolved to its id at parse) or give the numeric seed id");
            }
            return;
        }
    }

    /** Whether a {@code where} value is a whole number - as an id, or as the text of one. */
    private static boolean isIntegerLiteral(Object value) {
        if (value instanceof Number number) {
            return number.longValue() == number.doubleValue();
        }
        if (value == null) {
            return false;
        }
        String text = String.valueOf(value)
                            .trim();
        if (text.isEmpty()) {
            return false;
        }
        try {
            Long.parseLong(text);
            return true;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    /**
     * Each outbound departure must have a unique name, bind to exactly one event of the glue event
     * axis, and name exactly one channel to leave on. A departure declaring no channel is a promise
     * with nowhere to land, and one declaring two is two departures wearing one name - both fail here
     * rather than generating a publisher that picks a channel for the author.
     */
    private static void validateOutbound(IntentModel model, Set<String> entityNames, List<String> issues) {
        Set<String> names = new HashSet<>();
        for (OutboundIntent outbound : model.getOutbound()) {
            String name = outbound.getName();
            if (name == null || name.isBlank()) {
                issues.add("outbound has no name");
                continue;
            }
            if (!names.add(name)) {
                issues.add("duplicate outbound [" + name + "]");
            }
            String subject = "outbound [" + name + "]";
            String eventEntity = validateEventBinding(outbound.getEvent(), subject, entityNames, model, issues);
            validateOutboundTarget(outbound.getTo(), subject, issues);
            // A message always carries a body, so - unlike an integration - there is no method to
            // check the payload against; only the value forms need validating.
            if (!outbound.getPayload()
                         .isEmpty()) {
                EntityIntent record = eventEntity == null ? null : entityByName(model, eventEntity);
                PayloadSupport.validate(outbound.getPayload(), record, IntentEntities.byName(model), subject, issues);
            }
        }
    }

    /** A departure leaves on exactly one channel: a queue or a topic. */
    private static void validateOutboundTarget(OutboundTargetIntent target, String subject, List<String> issues) {
        boolean queue = target != null && target.getQueue() != null && !target.getQueue()
                                                                              .isBlank();
        boolean topic = target != null && target.getTopic() != null && !target.getTopic()
                                                                              .isBlank();
        if (queue == topic) {
            issues.add(subject + " to must declare exactly one of queue/topic");
        }
    }

    /**
     * Each effective-dated register lookup must bind to exactly one create/update event of a declared
     * entity, fill a to-one of that entity, read a register declared in this model, and name the match
     * keys and the validity period. The register must carry exactly one to-one to the same target as
     * the filled relation - that is the value the lookup copies - and the period bounds must be date
     * fields, so a lookup that cannot possibly resolve fails at Generate rather than at run time.
     */
    private static void validateResolves(IntentModel model, Set<String> entityNames, List<String> issues) {
        Map<String, EntityIntent> byName = new HashMap<>();
        for (EntityIntent entity : model.getEntities()) {
            if (entity.getName() != null) {
                byName.put(entity.getName(), entity);
            }
        }
        Set<String> names = new HashSet<>();
        for (ResolveIntent resolve : model.getResolves()) {
            String name = resolve.getName();
            if (name == null || name.isBlank()) {
                issues.add("resolve has no name");
                continue;
            }
            String subject = "resolve [" + name + "]";
            if (!names.add(name)) {
                issues.add("duplicate " + subject);
            }
            EntityIntent record = resolveEventEntity(resolve, subject, entityNames, byName, issues);
            EntityIntent register = null;
            if (resolve.getFrom() == null || resolve.getFrom()
                                                    .isBlank()) {
                issues.add(subject + " has no from - the register entity to look the value up in");
            } else if (!entityNames.contains(resolve.getFrom())) {
                issues.add(subject + " from references unknown entity [" + resolve.getFrom()
                        + "] - a register must be declared in this model");
            } else {
                register = byName.get(resolve.getFrom());
            }
            RelationIntent filled = validateResolveSet(resolve, subject, record, register, issues);
            // One walker per lookup: the paths of a lookup share their prefixes (a line's header is
            // read once), and the parser only needs the failures - it walks with no cross-model lookup,
            // so a hop that leaves this model stops the check rather than guessing at the owner.
            ResolvePathSupport.Walker walker =
                    record == null ? null : ResolvePathSupport.walker(record, byName, IntentEntities.compositionParents(model), null);
            validateResolveMatch(resolve, subject, record, register, walker, issues);
            validateResolveWhere(resolve, subject, register, issues);
            validateResolveBetween(resolve, subject, record, register, walker, issues);
            validateResolveCopy(resolve, subject, record, register, filled, issues);
            validateResolveOutcomes(resolve, subject, record, issues);
            if (record != null && filled != null && filled.getName()
                                                          .equals(resolve.getOutcome())) {
                issues.add(subject + " outcome [" + resolve.getOutcome() + "] is the relation it fills - name a separate string field");
            }
        }
    }

    /**
     * The record entity a lookup fires for: exactly one {@code onCreate}/{@code onUpdate} naming a
     * declared entity. {@code onDelete} is refused - there is nothing left to fill.
     *
     * @param resolve the lookup
     * @param subject the message prefix
     * @param entityNames the declared entity names
     * @param byName the declared entities by name
     * @param issues the collected issues
     * @return the record entity, or {@code null} when it did not resolve
     */
    private static EntityIntent resolveEventEntity(ResolveIntent resolve, String subject, Set<String> entityNames,
            Map<String, EntityIntent> byName, List<String> issues) {
        if (resolve.getEvent()
                   .get("onDelete") != null) {
            issues.add(subject + " cannot bind to onDelete - a lookup fills a relation on a record that still exists");
            return null;
        }
        EntityIntent record = null;
        int eventCount = 0;
        for (String kind : List.of("onCreate", "onUpdate")) {
            Object target = resolve.getEvent()
                                   .get(kind);
            if (target == null) {
                continue;
            }
            eventCount++;
            if (entityNames.contains(target.toString())) {
                record = byName.get(target.toString());
            } else {
                issues.add(subject + " " + kind + " references unknown entity [" + target + "]");
            }
        }
        if (eventCount != 1) {
            issues.add(subject + " must declare exactly one of onCreate/onUpdate");
        }
        Object when = resolve.getEvent()
                             .get("when");
        if (when instanceof List) {
            issues.add(subject + " when does not take a list here - the ANDed list form (dirigible #6957) is available"
                    + " on generates events and process triggers");
        } else if (when != null) {
            java.util.regex.Matcher matcher = RESOLVE_WHEN.matcher(when.toString());
            if (!matcher.matches()) {
                issues.add(subject + " when [" + when + "] must be `<Field> == <value>` or `<Field> != <value>`");
            } else if (record != null && !hasPropertyIgnoreCase(record, matcher.group(1))) {
                issues.add(subject + " when references [" + matcher.group(1) + "] which is not a field or to-one relation of ["
                        + record.getName() + "]");
            }
        }
        return record;
    }

    /**
     * {@code set} must name a to-one of the record. When it points at the REGISTER itself the resolved
     * value is the covering row's own key - a value-bearing register, where the row IS what the record
     * needs a link to. Otherwise the register must carry exactly one to-one to the same target: zero
     * means the register holds nothing to resolve, and two would make the copied value a coin toss,
     * which this construct exists to refuse.
     *
     * @param resolve the lookup
     * @param subject the message prefix
     * @param record the record entity, or {@code null} when unknown
     * @param register the register entity, or {@code null} when unknown
     * @param issues the collected issues
     * @return the filled relation, or {@code null} when it did not resolve
     */
    private static RelationIntent validateResolveSet(ResolveIntent resolve, String subject, EntityIntent record, EntityIntent register,
            List<String> issues) {
        if (resolve.getSet() == null || resolve.getSet()
                                               .isBlank()) {
            issues.add(subject + " has no set - the to-one relation to fill");
            return null;
        }
        if (record == null) {
            return null;
        }
        RelationIntent filled = toOneRelationByName(record, resolve.getSet());
        if (filled == null) {
            issues.add(subject + " set [" + resolve.getSet() + "] is not a to-one relation of [" + record.getName() + "]");
            return null;
        }
        if (register == null) {
            return filled;
        }
        if (register.getName()
                    .equals(filled.getTo())) {
            // The record points at the REGISTER ROW itself - the invoice line references the price-list
            // item it was priced from - so the resolved value is that row's own key and there is no
            // column to disambiguate. This is the shape a value-bearing register takes: the row carries
            // the price, so what the line needs a link to is the row, not something it points at.
            return filled;
        }
        List<RelationIntent> candidates = new ArrayList<>();
        for (RelationIntent relation : register.getRelations()) {
            if (filled.getTo()
                      .equals(relation.getTo())
                    && ("manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind()))) {
                candidates.add(relation);
            }
        }
        if (candidates.isEmpty()) {
            issues.add(subject + " register [" + register.getName() + "] has no to-one relation to [" + filled.getTo()
                    + "] - there is nothing for it to resolve");
        } else if (candidates.size() > 1) {
            issues.add(subject + " register [" + register.getName() + "] has " + candidates.size() + " to-one relations to ["
                    + filled.getTo() + "] - a lookup must have exactly one, so the resolved value is unambiguous");
        }
        return filled;
    }

    /**
     * Every {@code match} pair must name a property of the register on the left and of the record on
     * the right; without at least one the lookup would scan the whole register.
     *
     * @param resolve the lookup
     * @param subject the message prefix
     * @param record the record entity, or {@code null} when unknown
     * @param register the register entity, or {@code null} when unknown
     * @param issues the collected issues
     */
    private static void validateResolveMatch(ResolveIntent resolve, String subject, EntityIntent record, EntityIntent register,
            ResolvePathSupport.Walker walker, List<String> issues) {
        if (resolve.getMatch()
                   .isEmpty()) {
            issues.add(subject + " has no match keys - a lookup without one would scan the whole register");
            return;
        }
        for (Map.Entry<String, String> pair : resolve.getMatch()
                                                     .entrySet()) {
            if (register != null && !hasPropertyIgnoreCase(register, pair.getKey())) {
                issues.add(subject + " match key [" + pair.getKey() + "] is not a field or to-one relation of register ["
                        + register.getName() + "]");
            }
            validateResolveOperand(pair.getValue(), record, walker, subject + " match value", null, issues);
        }
    }

    /**
     * One operand read off the record: a property of it, or a to-one PATH off it whose terminal segment
     * carries the value. A bare property keeps the case-insensitive check it always had, so an existing
     * model neither becomes invalid nor changes what it generates; a path is walked.
     *
     * @param authored the authored operand
     * @param record the record entity, or {@code null} when unknown (already reported)
     * @param walker the path walker of this lookup, or {@code null} when the record is unknown
     * @param subject the message prefix
     * @param requiredTypes the declared types the terminal must have, or {@code null} for any
     * @param issues the collected issues
     */
    private static void validateResolveOperand(String authored, EntityIntent record, ResolvePathSupport.Walker walker, String subject,
            Set<String> requiredTypes, List<String> issues) {
        if (record == null) {
            return;
        }
        if (!ResolvePathSupport.isPath(authored)) {
            if (requiredTypes == null) {
                if (!hasPropertyIgnoreCase(record, authored)) {
                    issues.add(subject + " [" + authored + "] is not a field or to-one relation of [" + record.getName() + "]");
                }
            } else {
                validateResolveDateField(record, authored, subject, issues);
            }
            return;
        }
        ResolvePathSupport.Path path = walker.resolve(authored);
        if (!path.resolved()) {
            issues.add(subject + " " + path.failure());
            return;
        }
        // A cross-model terminal carries no declared type here - its owner model is not read at parse
        // time - so the type check is the generator's, exactly as for a cross-model status nomenclature.
        if (requiredTypes != null && path.terminalType() != null && !requiredTypes.contains(path.terminalType())) {
            issues.add(subject + " [" + authored + "] must end at a date or timestamp field, was [" + path.terminalType() + "]");
        }
    }

    /**
     * The optional static register filter: each {@code <register property>: <literal>} pair must name a
     * property of the register and carry a scalar.
     *
     * <p>
     * A pair that repeats a {@code match} key is refused rather than ANDed: {@code match} already binds
     * that column to a column of the record, so a literal on top of it either says the same thing twice
     * or contradicts it, and a contradiction silently makes the lookup match nothing at all. Which of
     * the two it is depends on data the parser cannot see, so neither is worth guessing between.
     *
     * @param resolve the lookup
     * @param subject the message prefix
     * @param register the register entity, or {@code null} when unknown
     * @param issues the collected issues
     */
    private static void validateResolveWhere(ResolveIntent resolve, String subject, EntityIntent register, List<String> issues) {
        Set<String> matchKeys = new HashSet<>();
        for (String key : resolve.getMatch()
                                 .keySet()) {
            matchKeys.add(key.toLowerCase(Locale.ROOT));
        }
        for (Map.Entry<String, Object> pair : resolve.getWhere()
                                                     .entrySet()) {
            String key = pair.getKey();
            if (register != null && !hasPropertyIgnoreCase(register, key)) {
                issues.add(subject + " where key [" + key + "] is not a field or to-one relation of register [" + register.getName() + "]");
            }
            Object value = pair.getValue();
            if (value == null || value instanceof java.util.Collection || value instanceof Map) {
                issues.add(subject + " where [" + key + "] value must be a scalar literal");
            }
            if (matchKeys.contains(key.toLowerCase(Locale.ROOT))) {
                issues.add(subject + " where [" + key + "] is already a match key - a literal on a column already bound to the record"
                        + " either repeats the match or contradicts it into matching nothing");
            }
        }
    }

    /**
     * The validity period: {@code start} and {@code end} are date fields of the register, {@code value}
     * a date field of the record. A non-date on any of the three would compare as text.
     *
     * @param resolve the lookup
     * @param subject the message prefix
     * @param record the record entity, or {@code null} when unknown
     * @param register the register entity, or {@code null} when unknown
     * @param issues the collected issues
     */
    private static void validateResolveBetween(ResolveIntent resolve, String subject, EntityIntent record, EntityIntent register,
            ResolvePathSupport.Walker walker, List<String> issues) {
        Map<String, String> between = resolve.getBetween();
        if (between.get("start") == null && between.get("end") == null) {
            issues.add(subject + " has no between.start or between.end - an effective-dated lookup needs at least one period bound");
        }
        String value = between.get("value");
        if (value == null || value.isBlank()) {
            issues.add(subject + " has no between.value - the record's date the period must cover");
        } else {
            validateResolveOperand(value, record, walker, subject + " between.value", RESOLVE_DATE_TYPES, issues);
        }
        validateResolveDateField(register, between.get("start"), subject + " between.start", issues);
        validateResolveDateField(register, between.get("end"), subject + " between.end", issues);
    }

    /**
     * The scalar copies from the covering row: each {@code <register field>: <record field>} pair names
     * a plain field on both sides, and the two must have the same declared type.
     *
     * <p>
     * A copy is a SCALAR of the found row - the price the price-list row names, the rate the contract
     * names - so a relation on either side is refused: the relation the row points at is what
     * {@code set:} fills, and a second mechanism writing it would fight the first. The types must match
     * because the mismatch is otherwise invisible until the write reaches the database, where a string
     * landing in a decimal column fails inside a listener nobody is watching. Two register columns
     * copied onto one field is refused for the same reason a {@code where:} pair repeating a
     * {@code match} key is: which of the two wins depends on nothing an author can see.
     *
     * @param resolve the lookup
     * @param subject the message prefix
     * @param record the record entity, or {@code null} when unknown
     * @param register the register entity, or {@code null} when unknown
     * @param filled the relation the lookup fills, or {@code null} when unknown
     * @param issues the collected issues
     */
    private static void validateResolveCopy(ResolveIntent resolve, String subject, EntityIntent record, EntityIntent register,
            RelationIntent filled, List<String> issues) {
        Set<String> targets = new HashSet<>();
        for (Map.Entry<String, String> pair : resolve.getCopy()
                                                     .entrySet()) {
            String source = pair.getKey();
            String target = pair.getValue();
            FieldIntent from = register == null ? null : fieldByName(register, source);
            if (register != null && from == null) {
                issues.add(subject + " copy source [" + source + "] is not a field of register [" + register.getName()
                        + "] - a copy takes a SCALAR of the covering row; the relation it points at is what set: fills");
            }
            FieldIntent into = record == null ? null : fieldByName(record, target);
            if (record != null && into == null) {
                issues.add(subject + " copy target [" + target + "] is not a field of [" + record.getName() + "]");
            }
            if (filled != null && filled.getName()
                                        .equals(target)) {
                issues.add(subject + " copy target [" + target + "] is the relation it fills - set: already writes it");
            }
            if (target != null && target.equals(resolve.getOutcome())) {
                issues.add(subject + " copy target [" + target + "] is the outcome trace field - it records the attempt, not a value");
            }
            if (into != null && into.isPrimaryKey()) {
                issues.add(subject + " copy target [" + target + "] is the primary key of [" + record.getName() + "]");
            }
            if (target != null && !targets.add(target)) {
                issues.add(subject + " copies two register columns onto [" + target + "] - only one of them could ever win");
            }
            if (from != null && into != null && !java.util.Objects.equals(from.getType(), into.getType())) {
                issues.add(subject + " copy [" + source + "] is type [" + from.getType() + "] but [" + target + "] is type ["
                        + into.getType() + "] - a copy writes the value through unchanged");
            }
        }
    }

    /**
     * One period bound: a declared field of its entity, of a date type.
     *
     * @param entity the owning entity, or {@code null} when unknown (already reported)
     * @param field the field name, or {@code null} when the bound is open by declaration
     * @param subject the message prefix
     * @param issues the collected issues
     */
    private static void validateResolveDateField(EntityIntent entity, String field, String subject, List<String> issues) {
        if (entity == null || field == null || field.isBlank()) {
            return;
        }
        FieldIntent declared = fieldByName(entity, field);
        if (declared == null) {
            issues.add(subject + " [" + field + "] is not a field of [" + entity.getName() + "]");
        } else if (!RESOLVE_DATE_TYPES.contains(declared.getType())) {
            issues.add(subject + " [" + field + "] must be a date or timestamp field, was [" + declared.getType() + "]");
        }
    }

    /**
     * The three outcomes: each may carry a {@code setStatus}, which needs the record to declare a
     * {@code function: EntityStatus} relation to write it to. The {@code outcome} field, when named,
     * must be a string field the handler can stamp.
     *
     * @param resolve the lookup
     * @param subject the message prefix
     * @param record the record entity, or {@code null} when unknown
     * @param issues the collected issues
     */
    private static void validateResolveOutcomes(ResolveIntent resolve, String subject, EntityIntent record, List<String> issues) {
        boolean anyStatus = false;
        // Listed, not Map.of: the reported issues come out in this order on every JVM (issue #7130).
        for (Map.Entry<String, Map<String, Object>> outcome : List.of(Map.entry("found", resolve.getFound()),
                Map.entry("notFound", resolve.getNotFound()), Map.entry("ambiguous", resolve.getAmbiguous()))) {
            Object status = outcome.getValue()
                                   .get("setStatus");
            if (status == null) {
                continue;
            }
            anyStatus = true;
            if (!(status instanceof Number) || ((Number) status).intValue() <= 0) {
                issues.add(subject + " " + outcome.getKey() + " setStatus [" + status + "] must be a positive status seed id or name");
            }
        }
        if (record == null) {
            return;
        }
        if (anyStatus && !hasEntityStatus(record)) {
            issues.add(
                    subject + " sets a status but [" + record.getName() + "] declares no function: EntityStatus relation to write it to");
        }
        String field = resolve.getOutcome();
        if (field == null || field.isBlank()) {
            return;
        }
        FieldIntent declared = fieldByName(record, field);
        if (declared == null) {
            issues.add(subject + " outcome [" + field + "] is not a field of [" + record.getName() + "]");
        } else if (!"string".equals(declared.getType())) {
            issues.add(subject + " outcome [" + field + "] must be a string field, was [" + declared.getType() + "]");
        } else if (declared.getLength() != null && declared.getLength() < outcomeLength(anyStatus)) {
            // The trace is the one field whose whole job is to be readable afterwards, so a length that
            // truncates it is worse than useless - and it truncates at the DB, where nothing reports it.
            // Routing widens the set the handler writes: a status the record cannot take leaves it
            // amended (`ambiguous-notRouted`) so a routed-but-rejected record is not indistinguishable
            // from a fully processed one.
            issues.add(subject + " outcome [" + field + "] is length [" + declared.getLength() + "], too short for the values written - "
                    + "at least [" + outcomeLength(anyStatus) + "]"
                    + (anyStatus ? " once an outcome routes by setStatus (a rejected route amends the trace)" : ""));
        }
    }

    /** The longest trace value the generated handler can write, with and without status routing. */
    private static int outcomeLength(boolean routesByStatus) {
        return routesByStatus ? "ambiguous-notRouted".length() : "ambiguous".length();
    }

    /** Whether the entity declares a {@code function: EntityStatus} relation. */
    private static boolean hasEntityStatus(EntityIntent entity) {
        if (entity.getRelations() == null) {
            return false;
        }
        for (RelationIntent relation : entity.getRelations()) {
            if (relation.isEntityStatus()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Each integration must have a unique name, bind to exactly one event of the glue event axis (an
     * entity lifecycle event or a process step event), use a supported HTTP method, and name a target
     * URL.
     */
    private static void validateIntegrations(IntentModel model, Set<String> entityNames, List<String> issues) {
        Set<String> names = new HashSet<>();
        for (IntegrationIntent integration : model.getIntegrations()) {
            String name = integration.getName();
            if (name == null || name.isBlank()) {
                issues.add("integration has no name");
                continue;
            }
            if (!names.add(name)) {
                issues.add("duplicate integration [" + name + "]");
            }
            String subject = "integration [" + name + "]";
            String eventEntity = validateEventBinding(integration.getEvent(), subject, entityNames, model, issues);
            String method = integration.getMethod();
            if (method != null && !method.isBlank() && !HTTP_METHODS.contains(method.trim()
                                                                                    .toUpperCase(Locale.ROOT))) {
                issues.add("integration [" + name + "] has unsupported HTTP method [" + method + "]");
            }
            if (integration.getUrl() == null || integration.getUrl()
                                                           .isBlank()) {
                issues.add("integration [" + name + "] has no url");
            }
            validateIntegrationPayload(integration, subject, eventEntity, model, issues);
        }
    }

    /**
     * The declared {@code payload:} of an integration - the envelope it sends instead of the record as
     * stored. The value forms and the closed context-token set are checked by {@link PayloadSupport};
     * what belongs here is the transport rule: a method that carries no body has nowhere to put a
     * payload, and accepting one there would generate a listener that resolves an envelope and throws
     * it away.
     */
    private static void validateIntegrationPayload(IntegrationIntent integration, String subject, String eventEntity, IntentModel model,
            List<String> issues) {
        if (integration.getPayload()
                       .isEmpty()) {
            return;
        }
        if (!IntegrationSupport.hasBody(integration.getMethod())) {
            issues.add(subject + " declares a payload, but its method [" + integration.getMethod()
                    + "] sends no request body - a payload needs POST, PUT or PATCH");
            return;
        }
        EntityIntent record = eventEntity == null ? null : entityByName(model, eventEntity);
        PayloadSupport.validate(integration.getPayload(), record, IntentEntities.byName(model), subject, issues);
    }

    /**
     * Each notification must have a unique name, bind to exactly one event of the glue event axis (an
     * entity lifecycle event or a process step event), use a supported channel, and name a recipient.
     * The {@code when} guard and the {@code to} resolver path are carried through to the generator,
     * which validates the path against the entity at generation time.
     */
    private static void validateNotifications(IntentModel model, Set<String> entityNames, List<String> issues) {
        Set<String> names = new HashSet<>();
        for (NotificationIntent notification : model.getNotifications()) {
            String name = notification.getName();
            if (name == null || name.isBlank()) {
                issues.add("notification has no name");
                continue;
            }
            if (!names.add(name)) {
                issues.add("duplicate notification [" + name + "]");
            }
            String subject = "notification [" + name + "]";
            // The event entity is what the recipient path resolves against and what an `attach: print`
            // renders - for a step event it is the process's trigger entity, the record it runs on.
            String eventEntity = validateEventBinding(notification.getEvent(), subject, entityNames, model, issues);
            validateNotifyBlock(notification, subject, eventEntity, model, false, issues);
        }
    }

    /**
     * The <b>event axis</b> of the declarative glue, shared by notifications and integrations: exactly
     * one of an entity lifecycle event ({@code onCreate}/{@code onUpdate}/{@code onDelete}: an entity)
     * or a process step event ({@code onStepReached}/{@code onStepCompleted}:
     * <code>{ process, step }</code>).
     *
     * <p>
     * A step event is delivered as a message about the process's <b>trigger entity</b> - the record the
     * process runs on - so the whole action vocabulary (recipient paths, placeholders, forwarded
     * bodies) reads exactly as it does for a lifecycle event. A process with no trigger has no such
     * record, and a step kind that occupies no moment in the flow (a decision, a wait, the end) has no
     * boundary to emit at: both are rejected here rather than generating glue nothing ever fires.
     *
     * @return the entity the bound event is about, or {@code null} when the binding does not resolve
     */
    private static String validateEventBinding(Map<String, Object> event, String subject, Set<String> entityNames, IntentModel model,
            List<String> issues) {
        String entity = null;
        int declared = 0;
        for (String kind : EVENT_KINDS) {
            Object target = event.get(kind);
            if (target != null) {
                declared++;
                entity = target.toString();
                if (!entityNames.contains(entity)) {
                    issues.add(subject + " " + kind + " references unknown entity [" + target + "]");
                    entity = null;
                }
            }
        }
        for (String kind : STEP_EVENT_KINDS) {
            if (event.get(kind) != null) {
                declared++;
                entity = validateStepEventBinding(event, kind, subject, model, issues);
            }
        }
        Object phased = event.get(EventBinding.ON_PHASE);
        if (phased != null) {
            declared++;
            entity = phased.toString();
            if (!entityNames.contains(entity)) {
                issues.add(subject + " " + EventBinding.ON_PHASE + " references unknown entity [" + phased + "]");
                entity = null;
            }
        }
        validatePhaseBinding(event, subject, entity == null ? null : entityByName(model, entity), issues);
        validateEventGuard(event, subject, entity == null ? null : entityByName(model, entity), model, issues);
        if (declared != 1) {
            issues.add(
                    subject + " must declare exactly one of onCreate/onUpdate/onDelete/onTransition/onPhase/onStepReached/onStepCompleted");
        }
        return entity;
    }

    /**
     * The {@code when} guard of an event binding (issue #7289) - the moment qualifier of a
     * {@code notifications}, {@code integrations} or {@code outbound} entry: one
     * {@code <Property> ==|!= <literal>} comparison over the event entity's own properties, or the list
     * form meaning their AND (#6957), with a status named by its seeded name resolved to the id before
     * this runs.
     *
     * <p>
     * It is refused rather than degraded, for the reason {@code requiredWhen} refuses its own
     * condition: the renderer answered {@code true} for anything its pattern did not match, so a guard
     * with a typo ({@code Status = ISSUED}, {@code status == 'ISSUED' and channel == 'mail'}) switched
     * itself off and the notification fired on EVERY update - a guard nobody authored, and silent all
     * the way through generation, compile and publish. A guard on a property the record does not carry
     * or against a literal of the wrong type is the same failure with a boxed comparison that never
     * holds.
     *
     * @param event the binding map (may be {@code null})
     * @param subject the issue prefix naming the consumer
     * @param entity the bound entity when it resolved, else {@code null} - the grammar is still held
     *        to, the property cannot be
     * @param model the model, for the entities a to-one's key type is read from
     * @param issues the collecting issue list
     */
    private static void validateEventGuard(Map<String, Object> event, String subject, EntityIntent entity, IntentModel model,
            List<String> issues) {
        if (event == null || event.get("when") == null) {
            return;
        }
        List<String> terms = CheckSupport.terms(event.get("when"));
        if (terms.isEmpty()) {
            issues.add(subject + " event when must not be an empty list");
            return;
        }
        java.util.Map<String, EntityIntent> byName = IntentEntities.byName(model);
        for (String term : terms) {
            validateGuardTerm(entity, byName, term, subject + " event", issues);
        }
    }

    /**
     * The {@code onPhase} half of an event binding (#6929): the phase the consumer observes must be one
     * the entity DECLARES, and {@code phase:} belongs to that kind alone.
     *
     * <p>
     * A phase is the channel of an enrichment a listener computes and writes back event-silently - the
     * only moment at which a consumer of that value may read the row. Both halves are checked here
     * because both fail the same silent way: a {@code phase:} on an {@code onCreate} binding would be
     * dropped and the consumer would keep racing the enrichment, and an undeclared phase name would
     * bind a topic nothing ever publishes to, so the consumer would simply never fire.
     *
     * @param event the binding map (may be {@code null})
     * @param subject the issue prefix naming the consumer
     * @param entity the bound entity when it is LOCAL, else {@code null} - a cross-model entity
     *        declares its phases in its own model, so the name cannot be resolved from here (the same
     *        limit a cross-model status nomenclature has)
     * @param issues the collecting issue list
     */
    private static void validatePhaseBinding(Map<String, Object> event, String subject, EntityIntent entity, List<String> issues) {
        if (event == null) {
            return;
        }
        Object phase = event.get(EventBinding.PHASE_KEY);
        if (event.get(EventBinding.ON_PHASE) == null) {
            if (phase != null) {
                issues.add(subject + " event declares `phase: " + phase + "` without `onPhase:` - a phase is the channel of"
                        + " an enrichment write and only an onPhase binding observes it");
            }
            return;
        }
        String name = phase == null ? ""
                : String.valueOf(phase)
                        .trim();
        if (name.isEmpty()) {
            issues.add(subject + " event onPhase requires `phase: <name>` naming one of the entity's declared phases");
            return;
        }
        if (entity != null && !entity.getPhases()
                                     .contains(name)) {
            issues.add(subject + " event binds phase [" + name + "] which entity [" + entity.getName()
                    + "] does not declare - add it to that entity's `phases:`");
        }
    }

    /** One {@code onStepReached}/{@code onStepCompleted} binding: the process, the step, the record. */
    private static String validateStepEventBinding(Map<String, Object> event, String kind, String subject, IntentModel model,
            List<String> issues) {
        StepEventSupport.Binding binding = StepEventSupport.binding(event);
        if (binding == null || !kind.equals(binding.kind())) {
            issues.add(subject + " " + kind + " must name a process and a step, e.g. { process: <Process>, step: <step> }");
            return null;
        }
        ProcessIntent process = StepEventSupport.process(model, binding.process());
        if (process == null) {
            issues.add(subject + " " + kind + " references unknown process [" + binding.process() + "]");
            return null;
        }
        StepIntent step = StepEventSupport.step(process, binding.step());
        if (step == null) {
            issues.add(subject + " " + kind + " references unknown step [" + binding.step() + "] of process [" + binding.process() + "]");
            return null;
        }
        String stepKind = step.getKind() == null ? "userTask" : step.getKind();
        if (!StepEventSupport.EVENTABLE_STEP_KINDS.contains(stepKind)) {
            issues.add(subject + " " + kind + " references step [" + binding.step() + "] of kind [" + stepKind
                    + "] - only a userTask or a serviceTask has a moment to observe");
            return null;
        }
        String triggerEntity = TriggerSupport.triggerEntity(process);
        if (triggerEntity == null) {
            issues.add(subject + " " + kind + " references process [" + binding.process()
                    + "], which has no trigger entity - a step event is about the record the process runs on");
            return null;
        }
        return triggerEntity;
    }

    /**
     * The reusable <b>notify block</b> - the one shape authored by a {@code notifications[]} entry, a
     * {@code schedules[].notify}, a {@code transitions[].notify} and a {@code serviceTask}'s
     * {@code args.notify}. Checks the channel, the recipient rule (a literal address, an
     * {@code @config:KEY} reference read at send time, a direct field or a one-hop
     * {@code relation.field} - the generator resolves a single to-one relation by FK id), and the
     * {@code attach} switch: {@code print} renders the {@code .print} template of the record the block
     * is about (inside a fan-out, the ROW), {@code recordPrint} renders the fan-out's anchor record
     * instead - one document mailed to many recipients. Whichever is rendered must be a printable
     * document master (a line-items child, hence a generated print feeder); anything else would
     * generate a mail that claims an attachment it cannot produce.
     *
     * @param notify the block, may be {@code null} (nothing to validate)
     * @param subject the message prefix identifying the call site
     * @param aboutEntity the entity the message is about, or {@code null} when it is already unknown
     * @param model the parsed model (to resolve the document-master shape)
     * @param fanOutSupported whether this call site generates a {@code forEach} fan-out
     * @param issues the collected issues
     */
    private static void validateNotifyBlock(NotificationIntent notify, String subject, String aboutEntity, IntentModel model,
            boolean fanOutSupported, List<String> issues) {
        validateNotifyBlock(notify, subject, aboutEntity, model, fanOutSupported, null, issues);
    }

    /**
     * The notify block of a call site that may read process variables - a process step's, where
     * {@code vars} names what the step may read through {@code @var:}. Everywhere else ({@code vars}
     * {@code null}) an {@code @var:} recipient is refused: the block runs outside any process instance.
     *
     * @param notify the block, may be {@code null} (nothing to validate)
     * @param subject the message prefix identifying the call site
     * @param aboutEntity the entity the message is about, or {@code null} when it is already unknown
     * @param model the parsed model (to resolve the document-master shape)
     * @param fanOutSupported whether this call site generates a {@code forEach} fan-out
     * @param vars the process variables the step may read, or {@code null} outside a process step
     * @param issues the collected issues
     */
    private static void validateNotifyBlock(NotificationIntent notify, String subject, String aboutEntity, IntentModel model,
            boolean fanOutSupported, NotifyVars vars, List<String> issues) {
        if (notify == null) {
            return;
        }
        String channel = notify.getChannel();
        if (channel != null && !channel.isBlank() && !NOTIFICATION_CHANNELS.contains(channel)) {
            issues.add(subject + " has unsupported channel [" + channel + "] (supported: email)");
        }
        String to = notify.getTo();
        // A copy recipient is enough (#7935, #7938): a mail to an archive mailbox needs no addressee of its
        // own.
        boolean copies = !isBlank(notify.getCc()) || !isBlank(notify.getBcc());
        if ((to == null || to.isBlank()) && !copies) {
            issues.add(subject + " has no recipient (to)");
        }
        validateNotifyRecipient(to, subject + " recipient", vars, issues);
        validateNotifyRecipient(notify.getCc(), subject + " cc", vars, issues);
        validateNotifyRecipient(notify.getBcc(), subject + " bcc", vars, issues);
        validateNotifyHtml(notify, subject, issues);
        // A fan-out sends one message per row of a related entity instead of one about the record, so
        // from here on every path (the recipient, the placeholders, the attachment) is about the ROW -
        // which is what `aboutEntity` becomes. The record itself stays reachable, but only through the
        // explicit `record.` scope, so no path is ambiguous about which of the two it reads.
        String anchorEntity = aboutEntity;
        String forEach = notify.getForEach();
        boolean fansOut = forEach != null && !forEach.isBlank();
        if (fansOut && !fanOutSupported) {
            issues.add(subject + " declares forEach, which is generated only on a transitions[].notify and a serviceTask's args.notify"
                    + " - a schedules[].notify already runs once per matched row, and a notifications[] entry is about the event record");
            return;
        }
        if (fansOut) {
            String rows = forEach.trim();
            EntityIntent rowEntity = entityByName(model, rows);
            if (rowEntity == null) {
                issues.add(subject + " forEach references unknown entity [" + rows + "]");
                return;
            }
            if (aboutEntity != null && backReferencesTo(rowEntity, aboutEntity) != 1) {
                issues.add(subject + " forEach [" + rows + "] must have exactly ONE to-one relation back to [" + aboutEntity
                        + "] - that relation is what selects the rows to send about");
                return;
            }
            if (toOneRelationNamed(rowEntity, RECORD_SCOPE) != null) {
                issues.add(subject + " forEach [" + rows + "] declares a to-one relation named [" + RECORD_SCOPE
                        + "], which is the reserved scope a fan-out addresses the anchor record with - rename the relation");
                return;
            }
            aboutEntity = rows;
        }
        validateRecordScope(notify, subject, fansOut, anchorEntity, model, issues);
        validateNotifyPaths(notify, subject, aboutEntity, model, issues);
        validateNotifyConditions(notify, subject, aboutEntity, model, issues);
        validateShareUrl(notify, subject, fansOut, aboutEntity, model, issues);
        // The delivery outcome is stamped on the record the message is ABOUT - the ROW inside a
        // fan-out, which is the record that carries the recipient and therefore the one whose delivery
        // succeeded or failed. Validated here, after the fan-out has moved `aboutEntity`.
        validateNotifyOutcome(notify, subject, aboutEntity, model, issues);
        String attach = notify.getAttach();
        boolean hasLanguage = notify.getLanguage() != null && !notify.getLanguage()
                                                                     .isBlank();
        boolean hasLanguageFrom = notify.getLanguageFrom() != null && !notify.getLanguageFrom()
                                                                             .isBlank();
        boolean hasFileName = notify.getFileName() != null && !notify.getFileName()
                                                                     .isBlank();
        if (NotificationIntent.ATTACH_REPORT.equals(attach)) {
            // The report shape renders a REPORT, not the record's own document - so none of the
            // document-master rules below apply, and every path (the bindings, the language, the name)
            // resolves against the record the message is about.
            validateReportAttachment(notify, subject, aboutEntity, model, issues);
            if (hasLanguage && hasLanguageFrom) {
                issues.add(subject + " declares both language and languageFrom - they are mutually exclusive");
            } else if (hasLanguageFrom && aboutEntity != null) {
                validateLanguageFromPath(notify.getLanguageFrom(), aboutEntity, subject + " languageFrom", model, issues);
            }
            if (hasFileName && aboutEntity != null) {
                validateFileNamePattern(notify.getFileName(), aboutEntity, subject + " fileName", model, issues, true, false);
            }
            return;
        }
        if (attach == null || attach.isBlank()) {
            // Without an attachment the language is the message's own (#8787): its subject and body are
            // resolved in it, read off the record the message is about.
            if (hasLanguage && hasLanguageFrom) {
                issues.add(subject + " declares both language and languageFrom - they are mutually exclusive");
            } else if (hasLanguageFrom && aboutEntity != null) {
                validateLanguageFromPath(notify.getLanguageFrom(), aboutEntity, subject + " languageFrom", model, issues);
            }
            if (hasFileName) {
                issues.add(subject + " declares fileName without attach: print - it names the attached render, and a plain-text"
                        + " message has no file to name");
            }
            return;
        }
        String kind = attach.trim();
        boolean recordPrint = ATTACH_RECORD_PRINT.equalsIgnoreCase(kind);
        // Which record the attachment renders: the one the block is about (the ROW inside a fan-out)
        // for `print`, the fan-out's anchor for `recordPrint` - one document, many recipients.
        String documentEntity = recordPrint ? anchorEntity : aboutEntity;
        if (!NOTIFY_ATTACHMENTS.contains(kind.toLowerCase(Locale.ROOT))) {
            issues.add(subject + " has unsupported attach [" + attach
                    + "] (supported: print, recordPrint, or { report: <name>, bind: { <parameter>: <field> } })");
        } else if (recordPrint && !fansOut) {
            issues.add(subject + " attach: recordPrint attaches the anchor record of a fan-out, so it needs a forEach"
                    + " - without one, attach: print already renders this very record");
        } else if (documentEntity != null && !isPrintableDocument(model, documentEntity)) {
            issues.add(subject + " attach: " + kind + " needs [" + documentEntity
                    + "] to be a document (header + line-items child) - only a document has a print template to render");
        }
        if (hasLanguage && hasLanguageFrom) {
            issues.add(subject + " declares both language and languageFrom - they are mutually exclusive");
        } else if (hasLanguageFrom && documentEntity != null) {
            // The language belongs to whatever is rendered, so a recordPrint reads it off the anchor.
            validateLanguageFromPath(notify.getLanguageFrom(), documentEntity, subject + " languageFrom", model, issues);
        }
        if (hasFileName && documentEntity != null) {
            // The name belongs to whatever is rendered, like the language. A recordPrint renders the
            // anchor ONCE, before the per-row loop, where the block's relation locals do not exist yet -
            // so only fields of the anchor itself are readable there, exactly as the `record.` scope is
            // limited to one field of it.
            validateFileNamePattern(notify.getFileName(), documentEntity, subject + " fileName", model, issues, !recordPrint, false);
        }
    }

    /**
     * The process variables a process step's notify block may read through {@code @var:} (#7935): the
     * names the process declares under {@code vars:}, and the ones the step lists in {@code uses:}.
     * Both are required - the declaration is what makes step data written down, and {@code uses:} is
     * what says this step reads it.
     */
    private record NotifyVars(Set<String> declared, Set<String> used) {

        static NotifyVars of(ProcessIntent process, StepIntent step) {
            Set<String> declared = new HashSet<>();
            for (ProcessVarIntent var : process.getVars()) {
                if (var.getName() != null) {
                    declared.add(var.getName()
                                    .trim());
                }
            }
            Set<String> used = new HashSet<>();
            if (step.getArgs() != null && step.getArgs()
                                              .get("uses") instanceof List<?> list) {
                for (Object entry : list) {
                    if (entry != null) {
                        used.add(entry.toString()
                                      .trim());
                    }
                }
            }
            return new NotifyVars(declared, used);
        }
    }

    /**
     * One recipient key of a notify block - {@code to}, {@code cc} or {@code bcc}, each taking the same
     * forms: a literal address, an {@code @config:KEY} reference read at send time, a direct field, a
     * relation path ending at a field (walked by {@link #validateNotifyPaths}), or on a process step an
     * {@code @var:<name>} process variable.
     *
     * @param value the authored value, may be blank (nothing to check)
     * @param where the message prefix naming the call site and the key
     * @param vars the process variables the step may read, or {@code null} outside a process step
     * @param issues the collected issues
     */
    private static void validateNotifyRecipient(String value, String where, NotifyVars vars, List<String> issues) {
        if (isBlank(value)) {
            return;
        }
        String trimmed = value.trim();
        if (trimmed.startsWith(NotificationSupport.CONFIG_PREFIX)) {
            // An operations mailbox differs per environment, so the address may name a configuration
            // KEY read at send time (#7385). An empty one is refused here: it would resolve to nothing
            // on every environment, which reads exactly like a record with nobody to mail.
            if (trimmed.substring(NotificationSupport.CONFIG_PREFIX.length())
                       .isBlank()) {
                issues.add(where + " [" + trimmed + "] has an empty @config: key - name the configuration key the address is read from");
            }
        } else if (trimmed.startsWith(NotificationSupport.VAR_PREFIX)) {
            // A list an earlier step computed (#7935) - the approvers of a document - which no field of
            // the record carries. Only a process step runs inside an instance that holds it.
            String name = trimmed.substring(NotificationSupport.VAR_PREFIX.length())
                                 .trim();
            if (vars == null) {
                issues.add(where + " [" + trimmed + "] reads a process variable, which only a process step's notify can - this block"
                        + " runs outside any process instance");
            } else if (name.isEmpty()) {
                issues.add(where + " [" + trimmed + "] has an empty @var: name - name the process var the address is read from");
            } else if (!vars.declared()
                            .contains(name)) {
                issues.add(where + " [" + trimmed + "] names undeclared var [" + name + "] - declare it under the process `vars:`");
            } else if (!vars.used()
                            .contains(name)) {
                issues.add(where + " [" + trimmed + "] reads var [" + name + "], which the step does not list in `uses:` - add it there");
            }
        }
    }

    /**
     * The relation paths of a notify block that walk MORE than one to-one relation (#8030) - every
     * {@code {placeholder}} of the subject / body / html and every recipient such as
     * {@code subscription.customer.name}. Every segment but the last names a to-one relation - the
     * first of the entity the block is about (the ROW inside a fan-out), each further one of the
     * previous segment's target - and the last is a field of the last target; a cross-model relation
     * may only be the last relation, and its field is checked at generation against the owner's model.
     * The walk is {@link ToOneWalk}, the one an assignee path takes. Checked here because a placeholder
     * the generator cannot resolve is sent as its own literal text, with nothing reporting it.
     *
     * <p>
     * A one-hop path keeps the rules it always had, and the {@code record.} and {@code escalation.}
     * scopes keep theirs (one field, no walk). The generated listener loads every relation prefix into
     * a local named after its segments joined by {@code _}, so a prefix landing on the name of a to-one
     * relation of the record, or on the local of another prefix, would be declared twice - refused,
     * naming both.
     *
     * @param notify the block
     * @param subject the message prefix identifying the call site
     * @param aboutEntity the entity the block is about (the row inside a fan-out), or {@code null} when
     *        it is unknown (already reported)
     * @param model the parsed model
     * @param issues the collected issues
     */
    private static void validateNotifyPaths(NotificationIntent notify, String subject, String aboutEntity, IntentModel model,
            List<String> issues) {
        EntityIntent about = aboutEntity == null ? null : entityByName(model, aboutEntity);
        if (about == null) {
            return;
        }
        Map<String, String> paths = new LinkedHashMap<>();
        addNotifyRecipientPath(paths, subject + " recipient", notify.getTo());
        addNotifyRecipientPath(paths, subject + " cc", notify.getCc());
        addNotifyRecipientPath(paths, subject + " bcc", notify.getBcc());
        for (String text : new String[] {notify.getSubject(), notify.getBody(), notify.getHtml()}) {
            if (text != null) {
                java.util.regex.Matcher matcher = NOTIFY_PLACEHOLDER.matcher(text);
                while (matcher.find()) {
                    paths.put(subject + " placeholder [{" + placeholderPath(matcher) + "}]", placeholderPath(matcher));
                }
            }
        }
        Map<String, EntityIntent> byName = IntentEntities.byName(model);
        Map<String, String> prefixByLocal = new HashMap<>();
        for (Map.Entry<String, String> entry : paths.entrySet()) {
            String where = entry.getKey();
            String[] segments = entry.getValue()
                                     .split("\\.");
            if (segments.length < 3 || RECORD_SCOPE.equals(segments[0]) || NotificationSupport.ESCALATION_LOCAL.equals(segments[0])) {
                continue;
            }
            List<String> relations = Arrays.asList(segments)
                                           .subList(0, segments.length - 1);
            ToOneWalk.Result walk = ToOneWalk.walk(about, relations, byName);
            List<ToOneWalk.Link> links = walk.links();
            if (!walk.resolved()) {
                switch (walk.failure()) {
                    case NOT_TO_ONE -> issues.add(where + ": [" + walk.segment() + "] is not a to-one relation of [" + walk.at()
                                                                                                                           .getName()
                            + "]");
                    case PAST_CROSS_MODEL -> issues.add(where + ": cross-model relation [" + links.get(links.size() - 1)
                                                                                                  .segment()
                            + "] must be the last relation of the path - its target carries no relations to walk on");
                    // A dangling relation target is reported by the relations check, and a matched path has
                    // no empty segment.
                    default -> {
                    }
                }
                continue;
            }
            ToOneWalk.Link last = links.get(links.size() - 1);
            String field = segments[segments.length - 1];
            if (!last.crossModel() && fieldByName(last.target(), field) == null) {
                EntityIntent target = last.target();
                issues.add(where + ": [" + field + "] is not a field of [" + target.getName() + "]");
                continue;
            }
            for (int i = 1; i < relations.size(); i++) {
                String prefix = String.join(".", relations.subList(0, i + 1));
                String local = String.join("_", relations.subList(0, i + 1));
                if (toOneRelationNamed(about, local) != null) {
                    issues.add(where + ": the relation path [" + prefix + "] is loaded into the local [" + local
                            + "], which is also the name of the relation [" + local + "] of [" + about.getName()
                            + "] - rename the relation");
                }
                String other = prefixByLocal.putIfAbsent(local, prefix);
                if (other != null && !other.equals(prefix)) {
                    issues.add(where + ": the relation paths [" + other + "] and [" + prefix + "] would both be loaded into the local ["
                            + local + "] - rename one of the relations");
                }
            }
        }
    }

    /**
     * A placeholder of the given path shape, or the same path tested by a {@code {#if <path>}} block
     * (#9252) - read back through {@link #placeholderPath}.
     */
    private static java.util.regex.Pattern placeholderOrCondition(String path) {
        return java.util.regex.Pattern.compile("\\{(?:#if\\s+(" + path + ")\\s*|(" + path + "))\\}");
    }

    /** The path a {@link #placeholderOrCondition} pattern matched, whichever of its two forms. */
    private static String placeholderPath(java.util.regex.Matcher matcher) {
        return matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
    }

    /**
     * The conditional blocks of a notify block's subject, body and html (#9252): {@code {#if
     * <condition>}...{/if}}, kept or left out by the generated sender on a condition it computes. A
     * block is not nested and is always closed, and {@code #if} is its only directive - a text the
     * renderer cannot read as blocks would mail its tags as they are.
     *
     * <p>
     * The condition is either a PATH, which holds when its value is set - a field, a to-one relation, a
     * relation path, or a {@code record.} / {@code escalation.} field, read exactly as the placeholder
     * of that path is and checked with the placeholders (a walk, a scope) - or the comparison a
     * {@code when} guard takes: {@code <Property> ==|!= <literal>} over the record's own property,
     * typed by it, a seeded relation's row NAME standing for its id. A condition the generator cannot
     * compile would leave its block out on every message, so each is refused here.
     *
     * @param notify the block
     * @param subject the message prefix identifying the call site
     * @param aboutEntity the entity the block is about (the row inside a fan-out), or {@code null} when
     *        it is unknown - the block grammar is still held to, the properties cannot be
     * @param model the parsed model
     * @param issues the collected issues
     */
    private static void validateNotifyConditions(NotificationIntent notify, String subject, String aboutEntity, IntentModel model,
            List<String> issues) {
        EntityIntent about = aboutEntity == null ? null : entityByName(model, aboutEntity);
        Map<String, EntityIntent> byName = IntentEntities.byName(model);
        String[][] texts = {{"subject", notify.getSubject()}, {"body", notify.getBody()}, {"html", notify.getHtml()}};
        for (String[] text : texts) {
            if (text[1] == null) {
                continue;
            }
            String where = subject + " " + text[0];
            boolean open = false;
            java.util.regex.Matcher tag = NOTIFY_BLOCK_TAG.matcher(text[1]);
            while (tag.find()) {
                String content = tag.group(2);
                if ("/".equals(tag.group(1))) {
                    if (!"if".equals(content)) {
                        issues.add(where + " closes a block with [" + tag.group() + "] - a block is closed by {/if}");
                    } else if (!open) {
                        issues.add(where + " has a {/if} that closes no block");
                    }
                    open = false;
                    continue;
                }
                if (!content.startsWith("if") || content.length() < 3 || !Character.isWhitespace(content.charAt(2)) || content.substring(3)
                                                                                                                              .isBlank()) {
                    issues.add(where + " has the tag [" + tag.group() + "] - a block is {#if <condition>}...{/if}, its only directive");
                    continue;
                }
                if (open) {
                    issues.add(where + " opens [" + tag.group() + "] inside another block - blocks do not nest; test the conditions"
                            + " in separate blocks");
                }
                open = true;
                validateNotifyCondition(content.substring(3)
                                               .trim(),
                        where + " block [" + tag.group() + "]", about, byName, model, issues);
            }
            if (open) {
                issues.add(where + " opens a block that is never closed - end it with {/if}");
            }
        }
    }

    /**
     * One block condition: a set-test path or a {@code when}-guard comparison (see
     * {@link #validateNotifyConditions}). A path in the {@code record.} or {@code escalation.} scope,
     * and one that walks more than one relation, is checked with the placeholders that read it.
     */
    private static void validateNotifyCondition(String condition, String where, EntityIntent about, Map<String, EntityIntent> byName,
            IntentModel model, List<String> issues) {
        CheckSupport.Comparison comparison = CheckSupport.parse(condition);
        if (comparison != null) {
            if (about == null) {
                return;
            }
            RelationIntent relation =
                    CheckSupport.field(about, comparison.property()) == null ? CheckSupport.toOne(about, comparison.property()) : null;
            String literal = comparison.literal();
            String term = condition;
            if (relation != null && !CheckSupport.isNullTest(comparison) && Character.isLetter(literal.charAt(0))) {
                Map<String, Integer> ids = IntentEntities.seededIds(model.getSeeds(), byName.get(relation.getTo()));
                Integer id = IntentEntities.seededId(ids, literal);
                if (id == null) {
                    issues.add(where + " compares [" + comparison.property() + "] with [" + literal + "], which is not a row of ["
                            + relation.getTo() + "] seeded in this model" + (ids.isEmpty() ? "" : " - known: " + ids.keySet()));
                    return;
                }
                term = comparison.property() + (comparison.equal() ? " == " : " != ") + id;
            }
            validateGuardTerm(about, byName, term, where, issues);
            return;
        }
        if (!NOTIFY_PATH.matcher(condition)
                        .matches()) {
            issues.add(where + " tests [" + condition + "] - a condition is a field or relation path, set or not, or"
                    + " `<Property> ==|!= <literal>`");
            return;
        }
        if (Set.of(NotificationSupport.APP_URL_TOKEN, NotificationSupport.RECORD_URL_TOKEN, NotificationSupport.INBOX_URL_TOKEN,
                NotificationSupport.SHARE_URL_TOKEN)
               .contains(condition)) {
            issues.add(where + " tests the link [" + condition + "], which is always there - a condition tests a value of the record");
            return;
        }
        String[] segments = condition.split("\\.");
        if (about == null || segments.length > 2 || RECORD_SCOPE.equals(segments[0])
                || NotificationSupport.ESCALATION_LOCAL.equals(segments[0])) {
            return;
        }
        if (segments.length == 1) {
            if (CheckSupport.field(about, condition) == null && CheckSupport.toOne(about, condition) == null) {
                issues.add(where + ": [" + condition + "] is not a field or to-one relation of [" + about.getName() + "]");
            }
            return;
        }
        ToOneWalk.Result walk = ToOneWalk.walk(about, List.of(segments[0]), byName);
        if (!walk.resolved()) {
            issues.add(where + ": [" + segments[0] + "] is not a to-one relation of [" + about.getName() + "]");
            return;
        }
        ToOneWalk.Link link = walk.links()
                                  .get(0);
        if (!link.crossModel() && fieldByName(link.target(), segments[1]) == null) {
            issues.add(where + ": [" + segments[1] + "] is not a field of [" + link.target()
                                                                                   .getName()
                    + "]");
        }
    }

    /**
     * Records a recipient that is a path - not blank, not a literal address, not an {@code @...}
     * reference.
     */
    private static void addNotifyRecipientPath(Map<String, String> paths, String where, String value) {
        if (value == null || value.isBlank() || value.contains("@")) {
            return;
        }
        String trimmed = value.trim();
        if (NOTIFY_PATH.matcher(trimmed)
                       .matches()) {
            paths.put(where + " [" + trimmed + "]", trimmed);
        }
    }

    /**
     * The optional {@code html:} alternative of a notify block (dirigible #7488). It is the SAME
     * message marked up, sent beside {@code body} as one {@code multipart/alternative} - so it can
     * never stand alone: a text-only client, a preview pane and a search index all read the plain part,
     * and a block carrying only markup would send them nothing. A blank one is refused rather than sent
     * as an empty HTML part, which a client that prefers HTML renders as an empty mail.
     *
     * @param notify the block
     * @param subject the message prefix identifying the call site
     * @param issues the collected issues
     */
    private static void validateNotifyHtml(NotificationIntent notify, String subject, List<String> issues) {
        String html = notify.getHtml();
        if (html == null) {
            return;
        }
        if (html.isBlank()) {
            issues.add(subject + " declares a blank html - write the marked-up message, or drop the key to send plain text only");
        }
        String body = notify.getBody();
        if (body == null || body.isBlank()) {
            issues.add(subject + " declares html without body - body is required, html is only its marked-up alternative"
                    + " (a text-only client reads the body)");
        }
    }

    /**
     * The reserved {@code {shareUrl}} placeholder (#8616): the generated sender mints a share link to
     * the issued copy of the record the message is about and mails it. A link is a bearer credential,
     * so it exists only for an entity that declares {@code share:} - the same opt-in a user's Share
     * action needs - and it travels in the body or the marked-up alternative, never in the subject
     * every mail list and preview shows. A fan-out is refused rather than given a meaning: there the
     * message is about the ROW, while the document a fan-out mails belongs to its anchor.
     *
     * @param notify the block
     * @param subject the message prefix identifying the call site
     * @param fansOut whether the block declares a {@code forEach}
     * @param aboutEntity the entity the message is about, or {@code null} when it is unknown (already
     *        reported, or a cross-model source - refused on its own)
     * @param model the parsed model
     * @param issues the collected issues
     */
    private static void validateShareUrl(NotificationIntent notify, String subject, boolean fansOut, String aboutEntity, IntentModel model,
            List<String> issues) {
        String token = "{" + NotificationSupport.SHARE_URL_TOKEN + "}";
        if (notify.getSubject() != null && notify.getSubject()
                                                 .contains(token)) {
            issues.add(subject + " uses " + token + " in its subject - a share link is a bearer credential, and a subject is shown in"
                    + " every mail list and preview; carry it in the body");
        }
        boolean used = notify.getBody() != null && notify.getBody()
                                                         .contains(token)
                || notify.getHtml() != null && notify.getHtml()
                                                     .contains(token);
        if (!used) {
            return;
        }
        if (fansOut) {
            issues.add(subject + " uses " + token + " in a forEach - each message there is about a row, while the document belongs to"
                    + " the record the rows hang off; mail the link from a notify without forEach");
            return;
        }
        EntityIntent about = aboutEntity == null ? null : entityByName(model, aboutEntity);
        if (about != null && about.getShare() == null) {
            issues.add(subject + " uses " + token + ", but [" + aboutEntity + "] declares no share: - a link to a record's issued copy"
                    + " exists only for an entity that declares one");
        }
    }

    /**
     * The optional {@code outcome:} field of a notify block: a string field of the record the message
     * is about, stamped with {@code sent} or {@code failed: <reason>} by the generated sender.
     *
     * <p>
     * It must be a plain string field, and long enough to hold a reason worth reading. The length rule
     * is the one {@code resolves:} learned the hard way: the trace is the one column whose whole job is
     * to be readable afterwards, and a length that truncates it away truncates at the DATABASE, where
     * nothing reports it - so a delivery that failed for a nameable reason would read as a bare
     * {@code failed}. A relation is refused rather than coerced: a status the failure should route to
     * is what {@code event: { onNotifyFailed: ... }} is for, and two writers of one status column is
     * the collision this layer exists to prevent.
     *
     * @param notify the block
     * @param subject the message prefix identifying the call site
     * @param aboutEntity the entity the message is about (a fan-out's row), or {@code null} when
     *        unknown
     * @param model the parsed model
     * @param issues the collected issues
     */
    private static void validateNotifyOutcome(NotificationIntent notify, String subject, String aboutEntity, IntentModel model,
            List<String> issues) {
        String field = notify.getOutcome();
        if (field == null || field.isBlank()) {
            return;
        }
        EntityIntent about = aboutEntity == null ? null : entityByName(model, aboutEntity);
        if (about == null) {
            return;
        }
        FieldIntent declared = fieldByName(about, field.trim());
        if (declared == null) {
            if (toOneRelationByName(about, field.trim()) != null) {
                issues.add(subject + " outcome [" + field + "] is a relation of [" + about.getName()
                        + "] - the delivery trace is a string field; route a status with event: { onNotifyFailed: " + about.getName()
                        + " } instead");
                return;
            }
            issues.add(subject + " outcome [" + field + "] is not a field of [" + about.getName() + "]");
            return;
        }
        if (!"string".equals(declared.getType())) {
            issues.add(subject + " outcome [" + field + "] must be a string field, was [" + declared.getType() + "]");
            return;
        }
        if (declared.isPrimaryKey()) {
            issues.add(subject + " outcome [" + field + "] is the primary key of [" + about.getName() + "]");
            return;
        }
        if (declared.getLength() != null && declared.getLength() < NOTIFY_OUTCOME_MIN_LENGTH) {
            issues.add(subject + " outcome [" + field + "] is length [" + declared.getLength()
                    + "], too short for a delivery reason - at least [" + NOTIFY_OUTCOME_MIN_LENGTH + "]");
        }
    }

    /**
     * The report shape of {@code attach}: {@code { report: <name>, bind: { <parameter>: <field> } }}
     * renders a declared report and attaches the PDF, each bound parameter resolved against the record
     * the message is about - the customer statement, where what is mailed is a period's rows rather
     * than one record's own document.
     *
     * <p>
     * Two rules carry the weight, both of them ways a statement mail is quietly wrong rather than
     * broken:
     *
     * <ul>
     * <li><b>A parameter that declares an {@code initial} must be bound.</b> A parameter is bound on
     * every call (#6911) and an unbound one rides its {@code initial} - one FIXED slice, identical for
     * every recipient. That is the "whole ledger to one customer" failure mode: the mail goes out, the
     * PDF is a report, and nothing about it says it is the wrong customer's. A parameter with no
     * {@code initial} is one whose comparison has a neutral any-value default (a date window bound, a
     * {@code like} search), so leaving it unbound legitimately means "the whole range".</li>
     * <li><b>Every bound name must be a declared parameter of that report</b> - a typo would otherwise
     * land in the request map as a key the generated repository never reads, and the report would mail
     * unfiltered.</li>
     * </ul>
     *
     * @param notify the notify block (its {@code attach} is the report shape)
     * @param subject the message prefix identifying the call site
     * @param aboutEntity the entity the message is about (a fan-out's ROW), or {@code null} when
     *        unknown
     * @param model the parsed model
     * @param issues the collected issues
     */
    private static void validateReportAttachment(NotificationIntent notify, String subject, String aboutEntity, IntentModel model,
            List<String> issues) {
        NotificationIntent.ReportAttachment attachment = notify.getReportAttachment();
        if (attachment == null || attachment.report() == null || attachment.report()
                                                                           .isBlank()) {
            issues.add(subject + " attach must name the report to render - attach: { report: <name>, bind: { <parameter>: <field> } }");
            return;
        }
        ReportIntent report = null;
        for (ReportIntent candidate : model.getReports()) {
            if (attachment.report()
                          .equals(candidate.getName())) {
                report = candidate;
            }
        }
        if (report == null) {
            issues.add(subject + " attach references unknown report [" + attachment.report() + "]");
            return;
        }
        // What the generated repository actually binds: the report's authored parameters, plus the
        // window a balance report declares on its own behalf.
        Map<String, ReportParameterIntent> declared = new LinkedHashMap<>();
        for (ReportParameterIntent parameter : report.getParameters()) {
            if (parameter.getName() != null && !parameter.getName()
                                                         .isBlank()) {
                declared.put(parameter.getName()
                                      .trim(),
                        parameter);
            }
        }
        Set<String> bindable = new LinkedHashSet<>(declared.keySet());
        if (report.isLedgerKind()) {
            bindable.addAll(BALANCE_REPORT_PARAMETERS);
        }
        if (report.isLedger()) {
            bindable.add(LEDGER_ACCOUNT_PARAMETER);
        }
        if (bindable.isEmpty()) {
            issues.add(subject + " attaches report [" + report.getName()
                    + "], which declares no parameters - a report with nothing to bind renders the same PDF for every recipient,"
                    + " so declare the parameters that scope it (reports[].parameters) or attach it to a schedule that runs once");
            return;
        }
        for (Map.Entry<String, String> bound : attachment.bind()
                                                         .entrySet()) {
            String parameter = bound.getKey();
            String path = bound.getValue();
            String where = subject + " attach bind [" + parameter + "]";
            if (!bindable.contains(parameter)) {
                issues.add(where + " is not a parameter of report [" + report.getName() + "]"
                        + UnknownKeyValidator.suggestion(parameter, bindable));
                continue;
            }
            if (path == null || path.isBlank()) {
                issues.add(where + " has no source - name a field of [" + aboutEntity + "] or a one-hop relation.field path");
                continue;
            }
            validateReportBindSource(path.trim(), where, aboutEntity, model, issues);
        }
        for (Map.Entry<String, ReportParameterIntent> parameter : declared.entrySet()) {
            String initial = parameter.getValue()
                                      .getInitial();
            boolean fixed = initial != null && !initial.isBlank();
            if (fixed && !attachment.bind()
                                    .containsKey(parameter.getKey())) {
                issues.add(subject + " attaches report [" + report.getName() + "] without binding its parameter [" + parameter.getKey()
                        + "] - it is bound on every call, so unbound it stays at its initial [" + initial.trim()
                        + "] and every recipient is mailed that same slice");
            }
        }
    }

    /**
     * A {@code bind:} source: a direct field of the record the message is about, or a one-hop
     * {@code relation.field} path on it - the same vocabulary a {@code {field}} placeholder resolves.
     * The {@code record.} scope is deliberately not one of them: a fan-out's rows are the recipients
     * and the report is scoped by the row, so reaching the anchor would be a report about something
     * other than what the message is about.
     */
    private static void validateReportBindSource(String path, String where, String aboutEntity, IntentModel model, List<String> issues) {
        if (aboutEntity == null) {
            return; // an unresolvable call-site entity is reported by the caller
        }
        EntityIntent about = entityByName(model, aboutEntity);
        if (about == null) {
            return; // the dangling entity is reported by the structural checks
        }
        if (path.startsWith(RECORD_SCOPE + ".")) {
            issues.add(where + " reads the [" + RECORD_SCOPE
                    + "] scope, which a bind source cannot - the attached report is scoped by the record this message is about");
            return;
        }
        int dot = path.indexOf('.');
        if (dot < 0) {
            if (fieldByName(about, path) == null) {
                issues.add(where + " [" + path + "] is not a field of [" + aboutEntity + "]");
            }
            return;
        }
        if (dot == 0 || dot == path.length() - 1 || path.indexOf('.', dot + 1) >= 0) {
            issues.add(where + " [" + path + "] must be a field or a one-hop relation.field path on [" + aboutEntity + "]");
            return;
        }
        String relationName = path.substring(0, dot);
        String fieldName = path.substring(dot + 1);
        RelationIntent relation = relationByName(about, relationName);
        if (relation == null || !("manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind()))) {
            issues.add(where + " [" + path + "]: [" + relationName + "] is not a to-one relation of [" + aboutEntity + "]");
            return;
        }
        if (relation.getModel() != null && !relation.getModel()
                                                    .isBlank()) {
            return; // cross-model target: the field is checked at generation against the owner's model
        }
        EntityIntent target = entityByName(model, relation.getTo() == null ? "" : relation.getTo());
        if (target == null) {
            return; // the dangling relation target is reported by the relations check
        }
        if (fieldByName(target, fieldName) == null) {
            issues.add(where + " [" + path + "]: [" + fieldName + "] is not a field of [" + relation.getTo() + "]");
        }
    }

    /**
     * The {@code record.} scope: inside a fan-out, {@code {record.<field>}} in the subject or the body
     * reads a field of the <b>anchor record</b> the rows hang off, while every bare path keeps
     * resolving against the ROW. One hop only - the record is loaded, but walking on from it would need
     * a second load per message, and the composed value belongs in a field of the record instead.
     * <p>
     * The recipient may never be record-scoped: a fan-out's recipients ARE its rows, so a record-scoped
     * address would mail the same person once per row - a bug that looks like a working configuration.
     */
    private static void validateRecordScope(NotificationIntent notify, String subject, boolean fansOut, String anchorEntity,
            IntentModel model, List<String> issues) {
        String to = notify.getTo() == null ? ""
                : notify.getTo()
                        .trim();
        if (to.startsWith(RECORD_SCOPE + ".")) {
            issues.add(subject + " recipient [" + to + "] is record-scoped - a fan-out sends to its ROWS, so a record-scoped"
                    + " address would mail the same recipient once per row");
        }
        for (String[] copy : new String[][] {{"cc", notify.getCc()}, {"bcc", notify.getBcc()}}) {
            if (copy[1] != null && copy[1].trim()
                                          .startsWith(RECORD_SCOPE + ".")) {
                issues.add(subject + " " + copy[0] + " [" + copy[1].trim() + "] is record-scoped - a copy recipient resolves per ROW"
                        + " like the recipient, so a record-scoped address would be copied once per row");
            }
        }
        List<String> paths = new ArrayList<>();
        collectRecordScopedPaths(notify.getSubject(), paths);
        collectRecordScopedPaths(notify.getBody(), paths);
        collectRecordScopedPaths(notify.getHtml(), paths);
        if (paths.isEmpty()) {
            return;
        }
        if (!fansOut) {
            issues.add(subject + " uses the record. scope in [{" + paths.get(0) + "}] without a forEach - outside a fan-out every"
                    + " path already resolves against the record, so the bare placeholder is the same thing");
            return;
        }
        EntityIntent anchor = anchorEntity == null ? null : entityByName(model, anchorEntity);
        for (String path : paths) {
            String field = path.substring(RECORD_SCOPE.length() + 1);
            if (field.isEmpty() || field.indexOf('.') >= 0) {
                issues.add(subject + " record-scoped placeholder [{" + path + "}] must name ONE field of the anchor record [" + anchorEntity
                        + "] - a walk from the record is not supported");
            } else if (anchor != null && fieldByName(anchor, field) == null) {
                issues.add(subject + " record-scoped placeholder [{" + path + "}]: [" + field + "] is not a field of the anchor record ["
                        + anchorEntity + "]");
            }
        }
    }

    /** The {@code record.*} placeholder paths of one text, appended to {@code paths}. */
    private static void collectRecordScopedPaths(String text, List<String> paths) {
        if (text == null || text.isEmpty()) {
            return;
        }
        java.util.regex.Matcher matcher = RECORD_PLACEHOLDER.matcher(text);
        while (matcher.find()) {
            paths.add(placeholderPath(matcher));
        }
    }

    /** The entity's to-one relation with that exact name, or {@code null}. */
    private static RelationIntent toOneRelationNamed(EntityIntent entity, String name) {
        if (entity.getRelations() == null) {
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
     * The render-language knob of a {@code function: Snapshot} child: a literal {@code language:} code
     * or a {@code languageFrom: relation.field} path resolved on the snapshot's composition MASTER (the
     * document whose copy is minted) - mutually exclusive, meaningless anywhere else. Absent both, the
     * mint falls back to the first entry of the tenant-resolved application language set at run time.
     */
    /**
     * Validate {@code locksWithMaster: false} - the declaration that a child collection does NOT freeze
     * when its master becomes immutable (the settlement case: an issued invoice's lines are frozen, its
     * payment allocations are not). It is only meaningful on a composition child OF a master that
     * actually locks, so both are required rather than silently ignored: an inert declaration reads as
     * a working one, and the author only finds out when the affordance is still missing in production.
     */
    private static void validateLocksWithMaster(EntityIntent entity, IntentModel model, Map<String, String> compositionParent,
            List<String> issues) {
        if (entity.locksWithMaster()) {
            return;
        }
        String name = entity.getName();
        String master = compositionParent.get(name);
        if (master == null) {
            issues.add("entity [" + name + "] declares locksWithMaster: false but is not a composition child"
                    + " - only a child collection can outlive its master's lock");
            return;
        }
        // A lock reaches down the whole composition chain (#7550), so the declaration is meaningful when
        // ANY ancestor locks - up to one that itself outlives its own master's lock, where the chain stops.
        boolean masterLocks = false;
        Set<String> visited = new HashSet<>();
        for (String ancestor = master; ancestor != null && visited.add(ancestor); ancestor = compositionParent.get(ancestor)) {
            EntityIntent candidate = entityByName(model, ancestor);
            if (candidate == null || locksItself(candidate)) {
                masterLocks = true;
                break;
            }
            if (!candidate.locksWithMaster()) {
                break;
            }
        }
        if (!masterLocks) {
            issues.add("entity [" + name + "] declares locksWithMaster: false but its master [" + master
                    + "] never locks (no immutableWhen / immutable on it or on its composition ancestors)"
                    + " - the declaration would have no effect");
        }
    }

    /** The variants a record-page banner takes (dirigible #8371). */
    private static final List<String> BANNER_VARIANTS = List.of("information", "warning", "negative");

    /** A {@code {field}} placeholder in a banner's text. */
    private static final java.util.regex.Pattern BANNER_PLACEHOLDER = java.util.regex.Pattern.compile("\\{([^{}]*)\\}");

    /**
     * An entity's {@code banners:} (dirigible #8371): each needs a {@code text}, a known variant and a
     * {@code when}, a {@code related}, or both. {@code when} reads the record in the
     * {@code visibleWhen} grammar; {@code related} names one of the entity's same-model
     * {@code related:} registers (matched on {@code entity}, and {@code via} where the entity declares
     * several), a {@code row} of {@code latest} or {@code any}, and a {@code when} over the source. The
     * text's placeholders and the {@code action} speak about the subject row - the related row, or the
     * record - so a placeholder must name one of its own fields, and the action must be one declared
     * for its entity.
     */
    private static void validateBanners(EntityIntent entity, IntentModel model, List<String> issues) {
        if (entity.getBanners() == null || entity.getBanners()
                                                 .isEmpty()
                || entity.getName() == null) {
            return;
        }
        Map<String, EntityIntent> byName = IntentEntities.byName(model);
        int index = 0;
        for (BannerIntent banner : entity.getBanners()) {
            index++;
            String subject = "entity [" + entity.getName() + "] banners[" + index + "]";
            if (banner == null) {
                issues.add(subject + " is empty");
                continue;
            }
            if (banner.getText() == null || banner.getText()
                                                  .isBlank()) {
                issues.add(subject + " needs a text");
            }
            if (!BANNER_VARIANTS.contains(banner.variantOrDefault())) {
                issues.add(subject + " variant [" + banner.getVariant() + "] - variant must be information, warning or negative");
            }
            if (banner.getWhen() == null && banner.getRelated() == null) {
                issues.add(subject + " needs a when, a related, or both - a banner with no condition would show on every record");
            }
            if (banner.getWhen() != null) {
                validateVisibleWhenTerms(entity, byName, banner.getWhen(), subject + " when", issues);
            }
            EntityIntent subjectEntity = entity;
            BannerRelatedIntent related = banner.getRelated();
            if (related != null) {
                subjectEntity = validateBannerRelated(entity, related, byName, subject + " related", issues);
            }
            if (subjectEntity == null) {
                continue;
            }
            if (banner.getText() != null) {
                java.util.regex.Matcher placeholder = BANNER_PLACEHOLDER.matcher(banner.getText());
                while (placeholder.find()) {
                    String name = placeholder.group(1)
                                             .trim();
                    if (fieldNamed(subjectEntity, name) != null) {
                        continue;
                    }
                    issues.add(subject + " text names {" + name + "}, which is not a field of [" + subjectEntity.getName() + "]"
                            + (relationNamed(subjectEntity, name) != null ? " - a relation has no text of its own; name a field" : "")
                            + " - a placeholder names one of the subject row's own fields");
                }
            }
            if (banner.getAction() != null && !banner.getAction()
                                                     .isBlank()) {
                validateBannerAction(model, banner.getAction()
                                                  .trim(),
                        subjectEntity.getName(), subject + " action", issues);
            }
        }
    }

    /**
     * A banner's {@code related}: one of the entity's own registers, in this model, with a {@code row}
     * and a {@code when} over the source.
     *
     * @return the source entity - the banner's subject - or null when it cannot be resolved
     */
    private static EntityIntent validateBannerRelated(EntityIntent entity, BannerRelatedIntent related, Map<String, EntityIntent> byName,
            String subject, List<String> issues) {
        if (related.getEntity() == null || related.getEntity()
                                                  .isBlank()) {
            issues.add(subject + " needs an entity - one of [" + entity.getName() + "]'s related: registers");
            return null;
        }
        String source = related.getEntity()
                               .trim();
        List<RelatedIntent> registers = new ArrayList<>();
        for (RelatedIntent register : entity.getRelated()) {
            if (register != null && source.equals(register.getEntity()) && (related.getVia() == null || related.getVia()
                                                                                                               .isBlank()
                    || (register.getVia() != null && register.getVia()
                                                             .trim()
                                                             .equalsIgnoreCase(related.getVia()
                                                                                      .trim())))) {
                registers.add(register);
            }
        }
        if (registers.isEmpty()) {
            issues.add(subject + " entity [" + source + "] is not one of [" + entity.getName() + "]'s related: registers"
                    + (related.getVia() != null ? " (via [" + related.getVia() + "])" : "") + " - declare it under related: first");
            return null;
        }
        if (registers.size() > 1) {
            issues.add(subject + " entity [" + source + "] matches " + registers.size() + " related: registers - name the one with via:");
            return null;
        }
        if (registers.get(0)
                     .isCrossModel()) {
            issues.add(
                    subject + " entity [" + source + "] is a register from another model - its statuses and actions are not in this model");
            return null;
        }
        String row = related.getRow() == null ? null
                : related.getRow()
                         .trim();
        if (!"latest".equals(row) && !"any".equals(row)) {
            issues.add(subject + " row [" + related.getRow() + "] - row must be latest or any");
        }
        EntityIntent sourceEntity = byName.get(source);
        if (sourceEntity == null) {
            issues.add(subject + " entity [" + source + "] is not an entity of this model");
            return null;
        }
        if (related.getWhen() == null) {
            issues.add(subject + " needs a when - the condition a row of [" + source + "] must meet");
        } else {
            validateVisibleWhenTerms(sourceEntity, byName, related.getWhen(), subject + " when", issues);
        }
        return sourceEntity;
    }

    /**
     * A banner's {@code action}: an action, transition or generates declared for the subject's entity.
     */
    private static void validateBannerAction(IntentModel model, String action, String subjectEntity, String subject, List<String> issues) {
        List<String> owners = new ArrayList<>();
        for (ActionIntent candidate : model.getActions()) {
            if (action.equals(candidate.getName())) {
                owners.add(candidate.getForEntity());
            }
        }
        for (TransitionIntent candidate : model.getTransitions()) {
            if (action.equals(candidate.getName())) {
                owners.add(candidate.getForEntity());
            }
        }
        for (GeneratesIntent candidate : model.getGenerates()) {
            if (action.equals(candidate.getName())) {
                owners.add(candidate.getForEntity());
            }
        }
        if (owners.contains(subjectEntity)) {
            return;
        }
        if (owners.isEmpty()) {
            issues.add(subject + " [" + action + "] is no action, transition or generates of this model");
        } else {
            issues.add(subject + " [" + action + "] is declared for [" + String.join(", ", owners) + "], not for the banner's subject ["
                    + subjectEntity + "] - the button acts on the row the banner speaks about");
        }
    }

    /** The values a field's {@code placement:} takes (dirigible #8369). */
    private static final List<String> PLACEMENTS = List.of("main", "details", "hidden");

    /**
     * A field's {@code placement:} (dirigible #8369) says where it sits on the generated record page:
     * {@code main}, {@code details} (the Details rail) or {@code hidden} (no generated page). The rail
     * shows values, never inputs, so {@code details} needs a read-only field. A hidden field is never
     * an input and never a column, so it cannot be the primary key, cannot be required unless the
     * server supplies the value, and cannot be asked for anywhere a page would show it:
     * {@code major: true}, {@code visibleWhen:}, the entity's {@code list:} or a {@code related:}
     * register's {@code show:}.
     */
    private static void validatePlacement(EntityIntent entity, IntentModel model, List<String> issues) {
        for (FieldIntent field : entity.getFields()) {
            if (field.getPlacement() == null || field.getName() == null) {
                continue;
            }
            String subject = "entity [" + entity.getName() + "] field [" + field.getName() + "] placement";
            String value = field.getPlacement()
                                .trim()
                                .toLowerCase(Locale.ROOT);
            if (!PLACEMENTS.contains(value)) {
                issues.add(subject + " [" + field.getPlacement() + "] - placement must be main, details or hidden");
                continue;
            }
            if ("details".equals(value) && !isReadOnlyField(field)) {
                issues.add(subject + ": details - the Details rail shows values, not inputs, so it takes a read-only field;"
                        + " declare `readOnly: true` or drop the placement");
            }
            if (!"hidden".equals(value)) {
                continue;
            }
            if (field.isPrimaryKey()) {
                issues.add(subject + ": hidden conflicts with primaryKey - the primary key is how every page opens the record");
            }
            if (field.isRequired() && !field.isPrimaryKey() && !hasServerSideSource(field)) {
                issues.add(subject
                        + ": hidden conflicts with required - a hidden field is never an input, so nothing can supply the required ["
                        + field.getName() + "]; give it a defaultValue, a calculatedOnCreate or a number:, or drop `required`");
            }
            if (Boolean.TRUE.equals(field.getMajor())) {
                issues.add(subject + ": hidden conflicts with major: true - a hidden field is no list column");
            }
            if (field.getVisibleWhen() != null) {
                issues.add(subject + ": hidden conflicts with visibleWhen - a hidden field is shown under no condition");
            }
            if (namesField(entity.getList(), field.getName())) {
                issues.add(subject + ": hidden conflicts with the entity's list: - a hidden field is no list column");
            }
            for (EntityIntent owner : model.getEntities()) {
                for (RelatedIntent related : owner.getRelated()) {
                    if (related != null && !related.isCrossModel() && entity.getName()
                                                                            .equals(related.getEntity())
                            && namesField(related.getShow(), field.getName())) {
                        issues.add(subject + ": hidden conflicts with the related: register on [" + owner.getName()
                                + "], whose show: names it - a hidden field is no register column");
                    }
                }
            }
        }
    }

    /**
     * Whether the field is read-only on the generated pages - the predicate the EDM generator emits
     * {@code isReadOnlyProperty} by: an author's {@code readOnly}, a {@code uuid}, a status stamp, a
     * document number.
     */
    private static boolean isReadOnlyField(FieldIntent field) {
        return field.isReadOnly() || "uuid".equalsIgnoreCase(field.getType()) || field.getStampOn() != null || field.getNumber() != null;
    }

    /** Whether the server fills the field on a create that omits it. */
    private static boolean hasServerSideSource(FieldIntent field) {
        return (field.getDefaultValue() != null && !field.getDefaultValue()
                                                         .isBlank())
                || (field.getCalculatedOnCreate() != null && !field.getCalculatedOnCreate()
                                                                   .isBlank())
                || (field.getCalculatedActionOnCreate() != null && !field.getCalculatedActionOnCreate()
                                                                         .isBlank())
                || field.getNumber() != null || "uuid".equalsIgnoreCase(field.getType());
    }

    /** Whether a list of property names (a {@code list:}, a {@code show:}) names the field. */
    private static boolean namesField(List<String> names, String field) {
        if (names == null) {
            return false;
        }
        for (String name : names) {
            if (name != null && name.trim()
                                    .equalsIgnoreCase(field)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Validate {@code visibleWhen} (dirigible #7502), the status gate on what the generated views show.
     *
     * <p>
     * On a field, the condition reads the record's own fields and to-one relations - the terms the form
     * holds. On an entity, it gates that entity's detail panel on its composition MASTER's page, so it
     * is only meaningful on a composition child, is read against the master record the page holds, and
     * its terms are the master's. The line-items table of a document master is the document itself, not
     * a detail panel, so it cannot carry one either. Each term is held to the {@code requiredWhen}
     * grammar ({@code ==} / {@code !=}, ANDed in the list form) by the same validator: a condition the
     * page cannot evaluate would hide the field or panel for good, or never - with every step green.
     *
     * <p>
     * A {@code required} field cannot carry one: until the condition holds, the create form would
     * demand a value from an input it does not show. The status-gated form of "required" is a
     * {@code requiredWhen} check, which is also what enforces it.
     */
    private static void validateVisibleWhen(EntityIntent entity, IntentModel model, Map<String, String> compositionParent,
            List<String> issues) {
        String name = entity.getName();
        Map<String, EntityIntent> byName = IntentEntities.byName(model);
        for (FieldIntent field : entity.getFields()) {
            if (field.getVisibleWhen() == null) {
                continue;
            }
            String subject = "entity [" + name + "] field [" + field.getName() + "] visibleWhen";
            if (field.isPrimaryKey()) {
                issues.add(subject + " - the primary key is never rendered as an input, so there is nothing to hide");
                continue;
            }
            if (field.isRequired()) {
                issues.add(subject + " - the field is required, so the create form would demand a value from an input it hides;"
                        + " drop `required` and declare a status-gated `checks: requiredWhen` instead");
            }
            validateVisibleWhenTerms(entity, byName, field.getVisibleWhen(), subject, issues);
        }
        if (entity.getVisibleWhen() == null) {
            return;
        }
        String subject = "entity [" + name + "] visibleWhen";
        String master = compositionParent.get(name);
        if (master == null) {
            issues.add(subject + " gates a detail panel on its master's page, but [" + name + "] is not a composition child"
                    + " - declare it on the child collection, or put visibleWhen on a field");
            return;
        }
        EntityIntent parent = entityByName(model, master);
        if (parent == null) {
            issues.add(subject + " reads its composition master [" + master + "], which is not an entity of this model");
            return;
        }
        if (name.equals(IntentEntities.documentMasters(model.getEntities(), compositionParent)
                                      .get(master))) {
            issues.add(subject + " - [" + name + "] is the line items of document [" + master
                    + "], which the document page renders as the document itself, not as a detail panel");
            return;
        }
        validateVisibleWhenTerms(parent, byName, entity.getVisibleWhen(), subject, issues);
    }

    private static void validateVisibleWhenTerms(EntityIntent record, Map<String, EntityIntent> byName, Object when, String subject,
            List<String> issues) {
        if (!(when instanceof String) && !(when instanceof List<?>)) {
            issues.add(subject + " must be a condition string or a list of them, e.g. `visibleWhen: \"Status != DRAFT\"`");
            return;
        }
        List<String> terms = CheckSupport.terms(when);
        if (terms.isEmpty()) {
            issues.add(subject + " must not be an empty list");
        }
        for (String term : terms) {
            validateGuardTerm(record, byName, term, subject, issues);
        }
    }

    private static boolean locksItself(EntityIntent entity) {
        return Boolean.TRUE.equals(entity.getImmutable()) || (entity.getImmutableWhen() != null && !entity.getImmutableWhen()
                                                                                                          .isBlank());
    }

    private static void validateSnapshotLanguage(EntityIntent entity, IntentModel model, Map<String, String> compositionParent,
            List<String> issues) {
        boolean hasLanguage = entity.getLanguage() != null && !entity.getLanguage()
                                                                     .isBlank();
        boolean hasLanguageFrom = entity.getLanguageFrom() != null && !entity.getLanguageFrom()
                                                                             .isBlank();
        if (!hasLanguage && !hasLanguageFrom) {
            return;
        }
        String name = entity.getName();
        if (!entity.isSnapshot()) {
            issues.add("entity [" + name + "] declares language/languageFrom, which apply to function: Snapshot children only");
            return;
        }
        if (hasLanguage && hasLanguageFrom) {
            issues.add("entity [" + name + "] declares both language and languageFrom - they are mutually exclusive");
            return;
        }
        if (hasLanguageFrom) {
            String master = compositionParent.get(name);
            if (master == null) {
                issues.add("entity [" + name + "] languageFrom needs a composition master (the document) to resolve against");
                return;
            }
            validateLanguageFromPath(entity.getLanguageFrom(), master, "entity [" + name + "] languageFrom", model, issues);
        }
    }

    /**
     * The {@code fileName:} knob of a {@code function: Snapshot} child: the name its minted copies are
     * stored under, a pattern resolved on the snapshot's composition MASTER (the document whose copy is
     * minted - the copy row itself carries only the stored file's coordinates). Meaningless anywhere
     * else. Absent, the name is the document's own number plus the version.
     */
    private static void validateSnapshotFileName(EntityIntent entity, IntentModel model, Map<String, String> compositionParent,
            List<String> issues) {
        String pattern = entity.getFileName();
        if (pattern == null || pattern.isBlank()) {
            return;
        }
        String name = entity.getName();
        if (!entity.isSnapshot()) {
            issues.add("entity [" + name + "] declares fileName, which applies to function: Snapshot children only");
            return;
        }
        String master = compositionParent.get(name);
        if (master == null) {
            issues.add("entity [" + name + "] fileName needs a composition master (the document) to resolve against");
            return;
        }
        validateFileNamePattern(pattern, master, "entity [" + name + "] fileName", model, issues, true, true);
    }

    /**
     * A {@code fileName:} pattern is literals plus {@code {token}} interpolations - the smallest
     * grammar a self-describing archive name needs, and no expression language. Each token is one path,
     * or {@code |}-separated alternative paths of which the first non-blank one wins; a path is a field
     * or a one-hop {@code relation.field} of the rendered entity; and a {@code date}/{@code timestamp}
     * field may carry a {@code :pattern} date format.
     *
     * <p>
     * Every part of it is checked here rather than left to render time: a token that resolved to
     * nothing would produce a name indistinguishable from every other copy's, which is the exact
     * failure the knob exists to fix.
     *
     * @param relationsAllowed whether a one-hop hop may be used at this call site
     * @param versionAllowed whether the reserved {@code Version} token is addressable (a snapshot only)
     */
    private static void validateFileNamePattern(String pattern, String aboutEntity, String subject, IntentModel model, List<String> issues,
            boolean relationsAllowed, boolean versionAllowed) {
        String authored = pattern.trim();
        if (authored.indexOf('{') < 0 || authored.indexOf('}') < 0) {
            issues.add(subject + " [" + pattern + "] interpolates nothing - it would name every copy alike");
            return;
        }
        // Balance first: an unmatched or nested brace makes every position below meaningless, and the
        // token scan would silently skip the malformed part instead of reporting it.
        int depth = 0;
        for (char character : authored.toCharArray()) {
            if (character == '{') {
                depth++;
            } else if (character == '}') {
                depth--;
            }
            if (depth < 0 || depth > 1) {
                issues.add(subject + " [" + pattern + "] has unbalanced or nested braces");
                return;
            }
        }
        if (depth != 0) {
            issues.add(subject + " [" + pattern + "] has an unclosed { token");
            return;
        }
        EntityIntent about = entityByName(model, aboutEntity);
        if (about == null) {
            return; // the dangling entity is reported by the structural checks
        }
        java.util.regex.Matcher matcher = FILE_NAME_TOKEN.matcher(authored);
        while (matcher.find()) {
            validateFileNameToken(matcher.group(1), pattern, about, subject, model, issues, relationsAllowed, versionAllowed);
        }
    }

    /** One {@code {...}} body: the reserved version token, or one or more alternative operands. */
    private static void validateFileNameToken(String body, String pattern, EntityIntent about, String subject, IntentModel model,
            List<String> issues, boolean relationsAllowed, boolean versionAllowed) {
        if (FileNameSupport.VERSION_TOKEN.equals(body.trim())) {
            if (!versionAllowed) {
                issues.add(subject + " [" + pattern + "] uses {" + FileNameSupport.VERSION_TOKEN
                        + "}, which only a snapshot copy has - a sent document carries no version");
            }
            return;
        }
        String[] operands = body.split("\\|");
        if (operands.length == 0) {
            issues.add(subject + " [" + pattern + "] has an empty {} token");
            return;
        }
        for (String operand : operands) {
            validateFileNameOperand(operand.trim(), pattern, about, subject, model, issues, relationsAllowed);
        }
    }

    /** One operand: {@code Path} or {@code Path:dateFormat}. */
    private static void validateFileNameOperand(String operand, String pattern, EntityIntent about, String subject, IntentModel model,
            List<String> issues, boolean relationsAllowed) {
        int colon = operand.indexOf(':');
        String path = colon < 0 ? operand
                : operand.substring(0, colon)
                         .trim();
        String format = colon < 0 ? null
                : operand.substring(colon + 1)
                         .trim();
        if (path.isEmpty() || !FILE_NAME_PATH.matcher(path)
                                             .matches()) {
            issues.add(subject + " [" + pattern + "]: [" + operand + "] is not a field or a one-hop relation.field path on ["
                    + about.getName() + "]");
            return;
        }
        int dot = path.indexOf('.');
        FieldIntent field;
        if (dot < 0) {
            field = fieldByName(about, path);
            if (field == null) {
                issues.add(subject + " [" + pattern + "]: [" + path + "] is not a field of [" + about.getName() + "]");
                return;
            }
        } else {
            if (!relationsAllowed) {
                issues.add(subject + " [" + pattern + "]: [" + path + "] is a relation hop, and this document is rendered once for the"
                        + " whole fan-out - only fields of [" + about.getName() + "] itself are readable here");
                return;
            }
            String relationName = path.substring(0, dot);
            String fieldName = path.substring(dot + 1);
            RelationIntent relation = toOneRelationNamed(about, relationName);
            if (relation == null) {
                issues.add(subject + " [" + pattern + "]: [" + relationName + "] is not a to-one relation of [" + about.getName() + "]");
                return;
            }
            if (relation.getModel() != null && !relation.getModel()
                                                        .isBlank()) {
                return; // cross-model target: field checked at generation against the owner's model
            }
            EntityIntent target = entityByName(model, relation.getTo() == null ? "" : relation.getTo());
            if (target == null) {
                return; // the dangling relation target is reported by the relations check
            }
            field = fieldByName(target, fieldName);
            if (field == null) {
                issues.add(subject + " [" + pattern + "]: [" + fieldName + "] is not a field of [" + relation.getTo() + "]");
                return;
            }
        }
        validateFileNameDateFormat(format, field, path, pattern, subject, issues);
    }

    /**
     * The optional {@code :pattern} date format: only on a date-typed field (formatting anything else
     * is a no-op the author would never see), and only a pattern {@code DateTimeFormatter} accepts.
     */
    private static void validateFileNameDateFormat(String format, FieldIntent field, String path, String pattern, String subject,
            List<String> issues) {
        if (format == null) {
            return;
        }
        if (format.isEmpty()) {
            issues.add(subject + " [" + pattern + "]: [" + path + "] declares an empty date pattern after the colon");
            return;
        }
        String type = field.getType() == null ? "string" : field.getType();
        if (!FILE_NAME_DATE_TYPES.contains(type)) {
            issues.add(subject + " [" + pattern + "]: the [" + format + "] format applies to a date or timestamp field, and [" + path
                    + "] is of type [" + type + "]");
            return;
        }
        try {
            java.time.format.DateTimeFormatter.ofPattern(format);
        } catch (IllegalArgumentException ex) {
            issues.add(subject + " [" + pattern + "]: [" + format + "] is not a valid date format - " + ex.getMessage());
        }
    }

    /**
     * A {@code languageFrom} path is a one-hop {@code relation.field}: the relation a to-one of the
     * entity the render is about, the field a string-typed field (a language code) of its target. A
     * cross-model target's field is validated at generation against the owner's model, like every other
     * cross-model reference.
     */
    private static void validateLanguageFromPath(String path, String aboutEntity, String subject, IntentModel model, List<String> issues) {
        String trimmed = path.trim();
        int dot = trimmed.indexOf('.');
        if (dot <= 0 || dot == trimmed.length() - 1 || trimmed.indexOf('.', dot + 1) >= 0) {
            issues.add(subject + " [" + path + "] must be a one-hop relation.field path on [" + aboutEntity + "]");
            return;
        }
        String relationName = trimmed.substring(0, dot)
                                     .trim();
        String fieldName = trimmed.substring(dot + 1)
                                  .trim();
        EntityIntent about = entityByName(model, aboutEntity);
        if (about == null) {
            return; // the dangling entity is reported by the structural checks
        }
        RelationIntent relation = null;
        for (RelationIntent candidate : about.getRelations()) {
            boolean toOne = "manyToOne".equals(candidate.getKind()) || "oneToOne".equals(candidate.getKind());
            if (toOne && relationName.equals(candidate.getName())) {
                relation = candidate;
            }
        }
        if (relation == null) {
            issues.add(subject + " [" + path + "]: [" + relationName + "] is not a to-one relation of [" + aboutEntity + "]");
            return;
        }
        if (relation.getModel() != null && !relation.getModel()
                                                    .isBlank()) {
            return; // cross-model target: field checked at generation against the owner's model
        }
        EntityIntent target = entityByName(model, relation.getTo() == null ? "" : relation.getTo());
        if (target == null) {
            return; // the dangling relation target is reported by the relations check
        }
        FieldIntent field = null;
        for (FieldIntent candidate : target.getFields()) {
            if (fieldName.equals(candidate.getName())) {
                field = candidate;
            }
        }
        if (field == null) {
            issues.add(subject + " [" + path + "]: [" + fieldName + "] is not a field of [" + relation.getTo() + "]");
            return;
        }
        String type = field.getType() == null ? "string" : field.getType();
        if (!"string".equals(type) && !"text".equals(type) && !"uuid".equals(type)) {
            issues.add(subject + " [" + path + "]: [" + fieldName + "] must be a string field holding a language code, not [" + type + "]");
        }
    }

    /** The declared entity with that exact name, or {@code null}. */
    /**
     * A date that follows another date plus a number of days ({@code follows: addDays(Date,
     * Customer.DueDays)}, #9210): a date field the user may still set, following a date field of the
     * same entity, the days an integer field of the entity or of one of its to-one relations' targets.
     * A days field on a cross-model target is not known here and is trusted, as for every other path.
     */
    private static void validateFollows(EntityIntent entity, FieldIntent field, java.util.Map<String, EntityIntent> byName, String subject,
            List<String> issues) {
        if (!"date".equalsIgnoreCase(field.getType())) {
            issues.add(subject + " follows applies to a date field - got type [" + field.getType() + "]");
            return;
        }
        String owned = followsOwner(field);
        if (owned != null) {
            issues.add(subject + " declares follows but " + owned + " - a following field is one the user may still set");
            return;
        }
        FollowsSupport.Follows follows = FollowsSupport.parse(field.getFollows());
        if (follows == null) {
            issues.add(subject + " follows [" + field.getFollows() + "] must be `addDays(<date field>, <days>)` - the days an integer"
                    + " field of the entity or of one of its to-one relations' targets (e.g. `addDays(Date, Customer.DueDays)`)");
            return;
        }
        FieldIntent date = null;
        for (FieldIntent candidate : entity.getFields()) {
            if (follows.date()
                       .equals(candidate.getName())) {
                date = candidate;
            }
        }
        if (date == null) {
            issues.add(subject + " follows date [" + follows.date() + "] is not a field of [" + entity.getName() + "]");
        } else if (date == field) {
            issues.add(subject + " follows cannot add days to itself");
        } else if (!"date".equalsIgnoreCase(date.getType())) {
            issues.add(subject + " follows date [" + follows.date() + "] must be a date field - got type [" + date.getType() + "]");
        }
        ResolvePathSupport.Path days = ResolvePathSupport.walker(entity, byName, java.util.Map.of(), null)
                                                         .resolve(follows.days());
        if (!days.resolved()) {
            issues.add(subject + " follows days " + days.failure());
        } else if (days.terminalType() != null && !Set.of("integer", "int", "long")
                                                      .contains(days.terminalType()
                                                                    .toLowerCase(java.util.Locale.ROOT))) {
            issues.add(subject + " follows days [" + follows.days() + "] must be an integer field - got "
                    + (ResolvePathSupport.RELATION_TERMINAL.equals(days.terminalType()) ? "a to-one relation"
                            : "type [" + days.terminalType() + "]"));
        }
    }

    /**
     * Why the platform, not the user, owns a field's value - or {@code null} when the user may set it.
     */
    private static String followsOwner(FieldIntent field) {
        if (field.isPrimaryKey() || field.isGenerated()) {
            return "the platform assigns a primary key or a generated field";
        }
        if (field.isReadOnly()) {
            return "a readOnly field is never written by a caller";
        }
        if (field.isAggregate()) {
            return "an aggregate is a derived total";
        }
        if (!isBlank(field.getCalculatedOnCreate()) || !isBlank(field.getCalculatedOnUpdate())
                || !isBlank(field.getCalculatedActionOnCreate()) || !isBlank(field.getCalculatedActionOnUpdate())) {
            return "a calculated field is computed by its expression or action";
        }
        if (field.getDependsOn() != null) {
            return "a dependsOn field is copied from its relation's record";
        }
        if (field.getStampOn() != null) {
            return "a stampOn: field is stamped on a status move";
        }
        if (!isBlank(field.getDefaultValue())) {
            return "its defaultValue fills it first, so it would never follow";
        }
        return null;
    }

    /**
     * A money field rounded to its currency's minor units ({@code roundTo: Invoice.Currency.rounding},
     * #8307 / #8327): a decimal, not the key, and the path a walk of to-one relations off the record to
     * an integer field. A terminal on a cross-model target is not known here and is trusted, as for
     * every other path; the generator reads it as a number either way.
     */
    private static void validateRoundTo(EntityIntent entity, FieldIntent field, java.util.Map<String, EntityIntent> byName, String subject,
            List<String> issues) {
        if (!"decimal".equalsIgnoreCase(field.getType())) {
            issues.add(subject + " roundTo applies to a decimal field - got type [" + field.getType() + "]");
            return;
        }
        if (field.isPrimaryKey()) {
            issues.add(subject + " is the primary key so it cannot declare roundTo");
            return;
        }
        ResolvePathSupport.Path path = ResolvePathSupport.walker(entity, byName, java.util.Map.of(), null)
                                                         .resolve(field.getRoundTo()
                                                                       .trim());
        if (!path.resolved()) {
            issues.add(subject + " roundTo " + path.failure());
        } else if (path.terminalType() != null && !Set.of("integer", "int", "long")
                                                      .contains(path.terminalType()
                                                                    .toLowerCase(java.util.Locale.ROOT))) {
            issues.add(subject + " roundTo [" + field.getRoundTo() + "] must end in an integer field - the currency's minor units"
                    + " (e.g. `Currency.rounding`) - got "
                    + (ResolvePathSupport.RELATION_TERMINAL.equals(path.terminalType()) ? "a to-one relation"
                            : "type [" + path.terminalType() + "]"));
        }
    }

    private static EntityIntent entityByName(IntentModel model, String name) {
        for (EntityIntent entity : model.getEntities()) {
            if (name.equals(entity.getName())) {
                return entity;
            }
        }
        return null;
    }

    /**
     * How many to-one relations of {@code rows} point at the entity named {@code target}. A fan-out
     * needs exactly one: zero means the rows are not related to the record at all, and two or more make
     * the intended collection ambiguous - guessing would silently mail about the wrong set.
     */
    private static int backReferencesTo(EntityIntent rows, String target) {
        int count = 0;
        if (rows.getRelations() != null) {
            for (RelationIntent relation : rows.getRelations()) {
                boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
                if (toOne && target.equals(relation.getTo())) {
                    count++;
                }
            }
        }
        return count;
    }

    /**
     * Whether the entity is a <b>document master</b> in the print sense - it has a line-items child, so
     * a {@code .print} template and a print feeder are generated for it and its records can be
     * rendered.
     * <p>
     * This deliberately mirrors the print generator's own resolution: a composition child flagged
     * {@code function: DocumentItem} (or legacy-named {@code *Item}), or - for a master explicitly
     * flagged {@code function: Document} - its single composition child. It is intentionally STRICTER
     * than {@link #hasItemsChild} (which accepts any sole composition child, for the
     * {@code function: Document} consistency check): accepting more here would let a notify block
     * declare an attachment the generator cannot produce, and the mail would go out without the
     * document it promised.
     */
    private static boolean isPrintableDocument(IntentModel model, String master) {
        Map<String, String> compositionParent = compositionParentMap(model);
        int compositionChildren = 0;
        for (EntityIntent entity : model.getEntities()) {
            String child = entity.getName();
            if (child == null || !master.equals(compositionParent.get(child))) {
                continue;
            }
            compositionChildren++;
            if (entity.isDocumentItem() || child.endsWith("Item")) {
                return true;
            }
        }
        EntityIntent entity = null;
        for (EntityIntent candidate : model.getEntities()) {
            if (master.equals(candidate.getName())) {
                entity = candidate;
            }
        }
        return entity != null && entity.isDocument() && compositionChildren == 1;
    }

    /**
     * Each {@code uses[]} entry must name a non-blank, unique model alias. Returns the set of declared
     * aliases so {@link #validateEntities} can resolve cross-model relation targets against it.
     */
    private static Set<String> validateUses(IntentModel model, List<String> issues) {
        Set<String> aliases = new HashSet<>();
        for (org.eclipse.dirigible.components.intent.model.UsesIntent uses : model.getUses()) {
            String alias = uses.getModel();
            if (alias == null || alias.isBlank()) {
                issues.add("uses entry has no model");
                continue;
            }
            if (!aliases.add(alias)) {
                issues.add("duplicate uses model [" + alias + "]");
            }
        }
        return aliases;
    }

    private static Set<String> validateEntities(IntentModel model, Set<String> usesAliases, List<String> issues) {
        Set<String> entityNames = new HashSet<>();
        java.util.Map<String, EntityIntent> byName = new java.util.HashMap<>();
        for (EntityIntent entity : model.getEntities()) {
            if (entity.getName() != null) {
                byName.put(entity.getName(), entity);
            }
        }
        Set<String> declaredRoles = declaredRoles(model);
        for (EntityIntent entity : model.getEntities()) {
            String name = entity.getName();
            if (name == null || name.isBlank()) {
                issues.add("entity has no name");
                continue;
            }
            if (!entityNames.add(name)) {
                issues.add("duplicate entity [" + name + "]");
            }
            validateSchemaEvolution(entity, issues);
            Set<String> fieldNames = new HashSet<>();
            int idCount = 0;
            for (FieldIntent field : entity.getFields()) {
                if (field.getName() == null || field.getName()
                                                    .isBlank()) {
                    issues.add("entity [" + name + "] has a field with no name");
                    continue;
                }
                if (!fieldNames.add(field.getName())) {
                    issues.add("entity [" + name + "] declares field [" + field.getName() + "] twice");
                }
                if (field.getType() != null && !FIELD_TYPES.contains(field.getType()
                                                                          .toLowerCase(Locale.ROOT))) {
                    issues.add("entity [" + name + "] field [" + field.getName() + "] has unknown type [" + field.getType() + "]");
                }
                if (field.isPrimaryKey()) {
                    idCount++;
                    String type = field.getType() == null ? null
                            : field.getType()
                                   .toLowerCase(Locale.ROOT);
                    if (!INTEGER_PK_TYPES.contains(type)) {
                        issues.add("entity [" + name + "] primary-key field [" + field.getName()
                                + "] must be an integer type (integer/int/long) - identifiers are integer by convention"
                                + (type == null ? "" : ", got [" + field.getType() + "]"));
                    }
                }
                if (field.getSize() != null && (field.getSize() < 1 || field.getSize() > 12)) {
                    issues.add("entity [" + name + "] field [" + field.getName() + "] size [" + field.getSize()
                            + "] must be a 12-column grid span between 1 and 12 (typically 3/4/6/12)");
                }
                if (field.getDependsOn() != null) {
                    String subject = "entity [" + name + "] field [" + field.getName() + "]";
                    if (field.isPrimaryKey()) {
                        issues.add(subject + " is a primary key so it cannot declare dependsOn");
                    } else {
                        validateDependsOn(entity, subject, field.getDependsOn(), null, byName, issues);
                    }
                }
                if (field.getNumber() != null) {
                    validateNumber(entity, "entity [" + name + "] field [" + field.getName() + "]", field, issues);
                }
                if (!isBlank(field.getPattern())) {
                    validatePattern("entity [" + name + "] field [" + field.getName() + "]", field, issues);
                }
                if (field.getPatternMessage() != null) {
                    validatePatternMessage("entity [" + name + "] field [" + field.getName() + "]", field, issues);
                }
                if (!isBlank(field.getFormat())) {
                    validateFormat("entity [" + name + "] field [" + field.getName() + "]", field, issues);
                }
                if (field.getNormalize() != null) {
                    validateNormalize("entity [" + name + "] field [" + field.getName() + "]", field, issues);
                }
                if (field.isUniqueIgnoringCase() && !"string".equalsIgnoreCase(field.getType())
                        && !"text".equalsIgnoreCase(field.getType())) {
                    issues.add("entity [" + name + "] field [" + field.getName()
                            + "] unique ignoreCase applies to a string/text field - got type [" + field.getType() + "]");
                }
                if (isNowDefault(field)) {
                    validateNowDefault("entity [" + name + "] field [" + field.getName() + "]", field, issues);
                }
                if (field.getLabel() != null || !field.getCountryLabels()
                                                      .isEmpty()) {
                    validateLabels("entity [" + name + "] field [" + field.getName() + "]", field, issues);
                }
                if (field.getLabels() != null) {
                    validateBooleanLabels("entity [" + name + "] field [" + field.getName() + "]", field, issues);
                }
                if (field.getEmptyText() != null) {
                    validateEmptyText("entity [" + name + "] field [" + field.getName() + "]", field, issues);
                }
                if (field.getTranslatable() != null) {
                    validateTranslatable(entity, "entity [" + name + "] field [" + field.getName() + "]", field, issues);
                }
                if (field.isSensitive()) {
                    if (field.isPrimaryKey()) {
                        issues.add("entity [" + name + "] field [" + field.getName()
                                + "] is the primary key so it cannot be sensitive (the personal surface needs it)");
                    }
                    if (field.getName()
                             .equals(entity.getIdentity())) {
                        issues.add("entity [" + name + "] field [" + field.getName() + "] is the identity field so it cannot be sensitive");
                    }
                }
                if (!field.getVisibleTo()
                          .isEmpty()) {
                    validateVisibleTo(entity, field, declaredRoles, issues);
                }
                if (field.isFixedAfterCreate()) {
                    validateFixedField(entity, field, "fixedAfterCreate", issues);
                }
                if (field.getRoundTo() != null) {
                    validateRoundTo(entity, field, byName, "entity [" + name + "] field [" + field.getName() + "]", issues);
                }
                if (field.getFollows() != null) {
                    validateFollows(entity, field, byName, "entity [" + name + "] field [" + field.getName() + "]", issues);
                }
                if (field.isFixedWhenReferenced()) {
                    validateFixedField(entity, field, "fixedWhenReferenced", issues);
                    if (field.isFixedAfterCreate()) {
                        issues.add("entity [" + name + "] field [" + field.getName() + "] declares both fixedAfterCreate and"
                                + " fixedWhenReferenced - fixedAfterCreate already refuses every change after create; keep one");
                    }
                }
            }
            if (idCount > 1) {
                issues.add("entity [" + name + "] declares " + idCount + " primary-key fields - exactly one is allowed");
            }
        }
        for (EntityIntent entity : model.getEntities()) {
            if (entity.getName() == null) {
                continue;
            }
            int personalCount = 0;
            int partnerCount = 0;
            int ownerCount = 0;
            for (RelationIntent relation : entity.getRelations()) {
                if (relation.getName() == null || relation.getName()
                                                          .isBlank()) {
                    issues.add("entity [" + entity.getName() + "] has a relation with no name");
                    continue;
                }
                if (relation.getKind() != null && !RELATION_KINDS.contains(relation.getKind())) {
                    issues.add("entity [" + entity.getName() + "] relation [" + relation.getName() + "] has unknown kind ["
                            + relation.getKind() + "]");
                }
                // A subset relation holds the selected target keys as ONE value - neither a to-one FK
                // nor a row set - so it gets its own validation block and none of the association-shaped
                // checks below (composition, cross-model, dependsOn, leafOnly, personal/partner).
                if ("subset".equals(relation.getKind())) {
                    validateSubset(entity, relation, entityNames, byName, issues);
                    if (relation.getLabel() != null || !relation.getCountryLabels()
                                                                .isEmpty()) {
                        validateLabels("entity [" + entity.getName() + "] relation [" + relation.getName() + "]", relation.getLabel(),
                                relation.getCountryLabels(), issues);
                    }
                    continue;
                }
                // ManyToManyExpander consumed every n:m before this ran, so a surviving manyToMany is one
                // it already refused, with a message naming what the author wrote. The association-shaped
                // checks below would only pile contradictory advice (a composition kind, a target FK, a
                // cross-model restriction) onto a relation that never becomes a column.
                if ("manyToMany".equals(relation.getKind())) {
                    continue;
                }
                if (relation.getSize() != null && (relation.getSize() < 1 || relation.getSize() > 12)) {
                    issues.add("entity [" + entity.getName() + "] relation [" + relation.getName() + "] size [" + relation.getSize()
                            + "] must be a 12-column grid span between 1 and 12 (typically 3/4/6/12)");
                }
                // through: names the link entity a manyToMany materialises into (the expander cleared it
                // on the relations it rewrote, so a survivor was authored on a kind that has no link).
                if (!isBlank(relation.getThrough())) {
                    issues.add("entity [" + entity.getName() + "] relation [" + relation.getName()
                            + "] declares through: but only a manyToMany materialises an intermediate entity");
                }
                if (relation.isComposition() && !"manyToOne".equals(relation.getKind()) && !"oneToOne".equals(relation.getKind())) {
                    issues.add("entity [" + entity.getName() + "] relation [" + relation.getName()
                            + "] is marked composition but only a manyToOne/oneToOne relation can be a composition");
                }
                validateWhenMasterDeleted(entity, relation, issues);
                validateInheritedPersonalReadOnly(entity, relation, byName, issues);
                boolean crossModel = relation.isCrossModel();
                if (crossModel) {
                    // A cross-model relation references an entity owned by another intent model declared in
                    // uses:. It can only be a to-one association (the FK + dropdown live on this side); it
                    // cannot compose a detail that lives in another model, and its target is validated
                    // against the referenced .model at generation time, not here.
                    if (!usesAliases.contains(relation.getModel())) {
                        issues.add("entity [" + entity.getName() + "] relation [" + relation.getName() + "] references undeclared model ["
                                + relation.getModel() + "] - add it to uses:");
                    }
                    if (!"manyToOne".equals(relation.getKind()) && !"oneToOne".equals(relation.getKind())) {
                        issues.add("entity [" + entity.getName() + "] relation [" + relation.getName() + "] is cross-model (model: "
                                + relation.getModel() + ") so it must be a manyToOne/oneToOne association");
                    }
                    if (relation.isComposition()) {
                        issues.add("entity [" + entity.getName() + "] relation [" + relation.getName()
                                + "] is cross-model so it cannot be a composition - a detail cannot be owned across models");
                    }
                    if (relation.getTo() == null || relation.getTo()
                                                            .isBlank()) {
                        issues.add("entity [" + entity.getName() + "] relation [" + relation.getName() + "] has no target");
                    }
                } else if (relation.getTo() == null || relation.getTo()
                                                               .isBlank()) {
                    issues.add("entity [" + entity.getName() + "] relation [" + relation.getName() + "] has no target");
                } else if (!entityNames.contains(relation.getTo())) {
                    issues.add("entity [" + entity.getName() + "] relation [" + relation.getName() + "] points to unknown entity ["
                            + relation.getTo() + "]");
                }
                validateWhenTargetDeleted(entity, relation, issues);
                if (relation.getDependsOn() != null) {
                    String subject = "entity [" + entity.getName() + "] relation [" + relation.getName() + "]";
                    boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
                    if (!toOne) {
                        issues.add(subject + " declares dependsOn but only a manyToOne/oneToOne relation can depend on another");
                    } else if (relation.isEntityStatus()) {
                        issues.add(subject + " is an EntityStatus (a read-only badge) so it cannot declare dependsOn");
                    } else {
                        validateDependsOn(entity, subject, relation.getDependsOn(), relation, byName, issues);
                    }
                }
                // The picker's caption (#7650) - a to-one FK property or a subset's multiselect column.
                // A collection relation emits no property at all (the FK lives on the child), so a label
                // authored there would be carried nowhere: refused rather than silently dropped - unless
                // the entity's list: shows the collection (#8295), whose column the label then heads.
                if (relation.getLabel() != null || !relation.getCountryLabels()
                                                            .isEmpty()) {
                    String labelSubject = "entity [" + entity.getName() + "] relation [" + relation.getName() + "]";
                    if ("oneToMany".equals(relation.getKind())) {
                        if (relation.getCountryLabels()
                                    .isEmpty()
                                && listsCollection(entity, relation)) {
                            validateLabels(labelSubject, relation.getLabel(), relation.getCountryLabels(), issues);
                        } else {
                            issues.add(labelSubject + " declares a `label`, but a collection relation renders no control of its own -"
                                    + " label the field or relation the generated page actually shows (a plain label heads the"
                                    + " column of a collection the entity's list: shows)");
                        }
                    } else {
                        validateLabels(labelSubject, relation.getLabel(), relation.getCountryLabels(), issues);
                    }
                }
                if (relation.getWhere() != null) {
                    validateWhere(entity, relation, byName, issues);
                }
                if (relation.getPickable() != null) {
                    validatePickable(entity, relation, byName, issues);
                }
                if (relation.getInlineCreate() != null && "oneToMany".equals(relation.getKind())) {
                    // The inline create is a to-one picker's affordance; a collection renders none (#7748).
                    issues.add("entity [" + entity.getName() + "] relation [" + relation.getName() + "] declares `inlineCreate`, but a"
                            + " collection relation has no picker - declare it on the to-one relation whose dropdown offers the New button");
                }
                if (relation.isLeafOnly()) {
                    validateLeafOnly(entity, relation, byName, issues);
                }
                if (relation.isTree() || relation.getTreeMessage() != null) {
                    validateTree(entity, relation, issues);
                }
                if (relation.isCalculated()) {
                    validateRelationCalculatedAction(entity, relation, issues);
                }
                if (relation.isFixedAfterCreate()) {
                    validateFixedRelation(entity, relation, "fixedAfterCreate", issues);
                }
                if (relation.isFixedWhenReferenced()) {
                    validateFixedRelation(entity, relation, "fixedWhenReferenced", issues);
                    if (relation.isFixedAfterCreate()) {
                        issues.add(
                                "entity [" + entity.getName() + "] relation [" + relation.getName() + "] declares both fixedAfterCreate and"
                                        + " fixedWhenReferenced - fixedAfterCreate already refuses every change after create; keep one");
                    }
                }
                if (relation.isReadOnly()) {
                    validateReadOnlyRelation(entity, relation, issues);
                }
                if (relation.isPersonal()) {
                    personalCount++;
                    validatePersonal(entity, relation, byName, issues);
                }
                if (relation.isPartner()) {
                    partnerCount++;
                    validatePartner(entity, relation, byName, issues);
                }
                if (relation.isOwner()) {
                    ownerCount++;
                    validateOwner(entity, relation, byName, issues);
                }
            }
            if (personalCount > 1) {
                issues.add("entity [" + entity.getName() + "] declares " + personalCount
                        + " personal relations - exactly one owner is allowed");
            }
            if (partnerCount > 1) {
                issues.add(
                        "entity [" + entity.getName() + "] declares " + partnerCount + " partner relations - exactly one owner is allowed");
            }
            if (ownerCount > 1) {
                issues.add("entity [" + entity.getName() + "] declares " + ownerCount
                        + " owner relations - the Mine list filters by exactly one");
            }
            if (entity.getHierarchy() != null && !entity.getHierarchy()
                                                        .isBlank()) {
                validateHierarchy(entity, issues);
            }
            if (entity.getIdentity() != null && !entity.getIdentity()
                                                       .isBlank()) {
                validateIdentity(entity, issues);
            }
            MembersValidator.validate(entity, issues);
            if (entity.getLabel() != null && !entity.getLabel()
                                                    .isBlank()) {
                validateLabel(entity, byName, issues);
            }
            if (entity.getImmutableIn() != null && !entity.getImmutableIn()
                                                          .isEmpty()) {
                issues.add("entity [" + entity.getName()
                        + "] uses immutableIn - renamed; author immutableWhen: \"<Status> == <seed id>\" (terms joined with ||)");
            }
            if (Boolean.TRUE.equals(entity.getImmutable()) && entity.getImmutableWhen() != null && !entity.getImmutableWhen()
                                                                                                          .isBlank()) {
                issues.add("entity [" + entity.getName()
                        + "] declares both immutable: true and immutableWhen - always-immutable subsumes any status scope; keep one");
            } else if (entity.getImmutableWhen() != null && !entity.getImmutableWhen()
                                                                   .isBlank()) {
                validateImmutableWhen(entity, issues);
            }
            if (entity.isSystemWritten() && entity.isDocumentItem()) {
                issues.add("entity [" + entity.getName() + "] declares systemWritten: true and function: DocumentItem - a document's"
                        + " line items are what its users add and edit, and nobody may write a system-written entity over REST;"
                        + " drop one (a system-written child renders as a read-only detail panel)");
            }
            if (entity.getPeriod() != null) {
                validatePeriod(entity, issues);
            }
            if (entity.getRefresh() != null) {
                validateRefresh(model, entity, issues);
            }
            if (entity.getShare() != null) {
                validateShare(model, entity, byName, issues);
            }
            if (entity.getImmutableInPeriod() != null) {
                validateImmutableInPeriod(entity, byName, issues);
            }
            if (entity.getChecks() != null) {
                Set<String> checkIds = new java.util.HashSet<>();
                for (CheckIntent check : entity.getChecks()) {
                    validateCheck(entity, check, byName, model.getEntities(), model.getAggregates(), usesAliases, issues);
                    validateSeverity(entity, check, model.getGenerates(), issues);
                    String checkSubject =
                            "entity [" + entity.getName() + "] check [" + (check.getKind() == null ? "?" : check.getKind()) + "]";
                    validateCheckId(checkSubject, check, checkIds, issues);
                }
            }
            if (!entity.getUnique()
                       .isEmpty()) {
                validateUnique(entity, issues);
            }
            if (!entity.getRelated()
                       .isEmpty()) {
                validateRelated(entity, byName, usesAliases, issues);
            }
            if (!entity.getPhases()
                       .isEmpty()) {
                validatePhases(entity, issues);
            }
            if (!entity.getWebhooks()
                       .isEmpty()) {
                validateWebhooks(entity, issues);
            }
            validateWidgetSizes(entity, issues);
        }
        return entityNames;
    }

    /**
     * A field's or a to-one relation's {@code size:} is a column count on the form's 12-column grid -
     * emitted as the property's {@code widgetSize} and rendered by the Harmonia form as
     * {@code sm:col-span-<n>}. Only 1..12 exist there: any other number renders a class Harmonia never
     * ships, so the control silently falls back to the grid's default width while the intent looks
     * authored.
     */
    private static void validateWidgetSizes(EntityIntent entity, List<String> issues) {
        for (FieldIntent field : entity.getFields()) {
            validateWidgetSize(entity, "field [" + field.getName() + "]", field.getSize(), issues);
        }
        for (RelationIntent relation : entity.getRelations()) {
            validateWidgetSize(entity, "relation [" + relation.getName() + "]", relation.getSize(), issues);
        }
    }

    private static void validateWidgetSize(EntityIntent entity, String subject, Integer size, List<String> issues) {
        if (size != null && (size < 1 || size > 12)) {
            issues.add("entity [" + entity.getName() + "] " + subject + " declares size " + size
                    + " - a form width is a column count between 1 and 12");
        }
    }

    /**
     * An entity's declared enrichment {@code phases:} (#6929) - the names its listeners announce and a
     * consumer binds with {@code event: { onPhase: <Entity>, phase: <name> }}.
     *
     * <p>
     * A phase name becomes both a topic suffix and the tail of the generated repository's
     * {@code announce<Phase>} method, so it has to be a plain lower-camel identifier. The reserved
     * names are the platform's OWN channels: announcing {@code updated} would publish {@code -updated}
     * and re-fire every onUpdate consumer of a write the user never made, which is the exact loop the
     * silent enrichment write exists to avoid.
     */
    private static void validatePhases(EntityIntent entity, List<String> issues) {
        String subject = "entity [" + entity.getName() + "]";
        Set<String> seen = new LinkedHashSet<>();
        for (String phase : entity.getPhases()) {
            String name = phase == null ? "" : phase.trim();
            if (name.isEmpty()) {
                issues.add(subject + " declares an empty phase name");
                continue;
            }
            if (!name.matches("[a-z][A-Za-z0-9]*")) {
                issues.add(subject + " phase [" + name + "] must be a lower-camel identifier (e.g. costed, priced, enriched)");
                continue;
            }
            if (RESERVED_PHASES.contains(name)) {
                issues.add(subject + " phase [" + name + "] is a platform channel - a phase must be a name of its own,"
                        + " or announcing it would re-fire the consumers of that channel");
                continue;
            }
            if (!seen.add(name)) {
                issues.add(subject + " declares phase [" + name + "] more than once");
            }
        }
    }

    /** The entity events an entity may expose as webhooks (#8689). */
    private static final List<String> WEBHOOK_ACTIONS = List.of("created", "updated", "deleted", "transitioned");

    /**
     * An entity's {@code webhooks:} (#8689) - the events a tenant's external system may subscribe to.
     * Each is one of {@link #WEBHOOK_ACTIONS}, once; {@code transitioned} only on an entity with a
     * {@code function: EntityStatus} relation, the only one a transition or a workflow setter moves.
     */
    private static void validateWebhooks(EntityIntent entity, List<String> issues) {
        String subject = "entity [" + entity.getName() + "]";
        Set<String> seen = new LinkedHashSet<>();
        for (String action : entity.getWebhooks()) {
            String name = action == null ? "" : action.trim();
            if (!WEBHOOK_ACTIONS.contains(name)) {
                issues.add(subject + " webhooks names [" + name + "] - an exposed event is one of " + WEBHOOK_ACTIONS);
                continue;
            }
            if (!seen.add(name)) {
                issues.add(subject + " webhooks names [" + name + "] more than once");
            }
        }
        if (seen.contains("transitioned") && entity.getRelations()
                                                   .stream()
                                                   .noneMatch(RelationIntent::isEntityStatus)) {
            issues.add(subject + " webhooks names [transitioned], but the entity has no `function: EntityStatus` relation for a"
                    + " transition to move");
        }
    }

    /**
     * A {@code subset} relation is a set-valued reference to a small lookup entity: the record holds a
     * subset of the target's rows as a single value (the selected keys, comma-separated, ascending,
     * de-duplicated; empty selection = null), never as rows. It lowers to a plain column plus a
     * multi-select widget - no FK, no link entity - so everything that describes a to-one FK or
     * consumes rows is rejected here rather than carried nowhere. The target must be an entity of this
     * model: the stored value is the target's seed keys, which belong to the owner model's seeds, so a
     * cross-model target is refused naming the limit (the same locality rule status stages follow).
     *
     * @param entity the declaring entity
     * @param relation the subset relation
     * @param entityNames the declared entity names of this model
     * @param byName the declared entities of this model, by name
     * @param issues the collecting issue list
     */
    private static void validateSubset(EntityIntent entity, RelationIntent relation, Set<String> entityNames,
            Map<String, EntityIntent> byName, List<String> issues) {
        String subject = "entity [" + entity.getName() + "] relation [" + relation.getName() + "]";
        if (relation.isCrossModel()) {
            issues.add(subject + " is a subset relation so it cannot be cross-model (model: " + relation.getModel()
                    + ") - the stored value is the target's seed keys, which belong to the owner model. A subset relation"
                    + " resolves against this model only. Seed the lookup here, or author an explicit intermediate entity"
                    + " (manyToMany supports a cross-model target)");
        } else if (isBlank(relation.getTo())) {
            issues.add(subject + " has no target");
        } else if (!entityNames.contains(relation.getTo())) {
            issues.add(subject + " points to unknown entity [" + relation.getTo() + "]");
        }
        List<String> unsupported = new ArrayList<>();
        if (relation.isComposition()) {
            unsupported.add("composition");
        }
        if (!isBlank(relation.getInit()) || relation.getInitFlag() != null) {
            unsupported.add("init");
        }
        if (!isBlank(relation.getFunction())) {
            unsupported.add("function");
        }
        if (relation.getDependsOn() != null) {
            unsupported.add("dependsOn");
        }
        if (!isBlank(relation.getThrough())) {
            unsupported.add("through");
        }
        if (relation.isPersonal() || relation.isPersonalReadOnly()) {
            unsupported.add("personal");
        }
        if (relation.isPartner()) {
            unsupported.add("partner");
        }
        if (relation.isOwner()) {
            unsupported.add("owner");
        }
        if (relation.isCalculated()) {
            unsupported.add("calculatedAction");
        }
        if (relation.isFixedAfterCreate()) {
            unsupported.add("fixedAfterCreate");
        }
        if (relation.isFixedWhenReferenced()) {
            unsupported.add("fixedWhenReferenced");
        }
        if (relation.isReadOnly()) {
            unsupported.add("readOnly");
        }
        if (relation.getShow() != null && !relation.getShow()
                                                   .isEmpty()) {
            unsupported.add("show");
        }
        if (relation.isLeafOnly()) {
            unsupported.add("leafOnly");
        }
        if (relation.isTree()) {
            unsupported.add("tree");
        }
        if (!isBlank(relation.getWhenMasterDeleted())) {
            unsupported.add("whenMasterDeleted");
        }
        if (!isBlank(relation.getWhenTargetDeleted())) {
            unsupported.add("whenTargetDeleted");
        }
        if (relation.getPickable() != null) {
            unsupported.add("pickable");
        }
        if (relation.getInlineCreate() != null) {
            unsupported.add("inlineCreate");
        }
        if (!unsupported.isEmpty()) {
            issues.add(subject + " is a subset relation so it cannot declare " + unsupported
                    + " - a subset relation holds the selected target keys as ONE value; those describe a to-one FK or a"
                    + " row set. For rows (bridge data, reverse navigation, forEach/related/rollups/reports), use manyToMany"
                    + " or author the intermediate entity");
        }
        if (relation.getSize() != null && (relation.getSize() < 1 || relation.getSize() > 12)) {
            issues.add(subject + " size [" + relation.getSize() + "] must be a 12-column grid span between 1 and 12 (typically 3/4/6/12)");
        }
        if (relation.getWhere() != null) {
            validateWhere(entity, relation, byName, issues);
        }
    }

    /**
     * {@code unique:} declares the business keys spanning more than one column - what a row IS when no
     * single field says it. Every name must resolve to an own field or an own <b>to-one</b> relation of
     * the entity: a to-one contributes its foreign-key column, which is what a pair like
     * {@code (tenant, application)} means, while a to-many has no column on this side to constrain. A
     * cross-model to-one qualifies exactly like a same-model one (#7092): the consumer stores the
     * target's id in its own {@code <ENTITY>_<RELATION>} column - the projection is only the read-side
     * copy that feeds the dropdown - and that column is what the natural key of most transactional rows
     * in a modular fleet spans ({@code (projectMonth, Employee)}, {@code (payrollRun, Employee)},
     * {@code (Customer, period)}): the master data is owned elsewhere by design. And a single-name key
     * is rejected naming the field attribute it duplicates, because two ways to say the same thing is
     * how the two drift apart.
     *
     * @param entity the entity carrying the keys
     * @param issues the collecting issue list
     */
    private static void validateUnique(EntityIntent entity, List<String> issues) {
        Map<String, RelationIntent> relations = new HashMap<>();
        for (RelationIntent relation : entity.getRelations()) {
            if (!isBlank(relation.getName())) {
                relations.put(relation.getName(), relation);
            }
        }
        Set<String> fields = new HashSet<>();
        for (FieldIntent field : entity.getFields()) {
            if (!isBlank(field.getName())) {
                fields.add(field.getName());
            }
        }
        Set<String> keys = new HashSet<>();
        for (UniqueIntent unique : entity.getUnique()) {
            String subject = "entity [" + entity.getName() + "] unique";
            List<String> names = unique.getFields();
            if (names.isEmpty()) {
                issues.add(subject + " names no fields");
                continue;
            }
            if (names.size() == 1) {
                issues.add(subject + " [" + names.get(0) + "] spans a single field - declare unique: true on the field itself");
                continue;
            }
            if (!keys.add(String.join(",", names))) {
                issues.add(subject + " [" + String.join(", ", names) + "] is declared twice");
            }
            Set<String> seen = new HashSet<>();
            for (String name : names) {
                if (isBlank(name)) {
                    issues.add(subject + " names a blank field");
                    continue;
                }
                if (!seen.add(name)) {
                    issues.add(subject + " names [" + name + "] twice - a key constrains each column once");
                    continue;
                }
                RelationIntent relation = relations.get(name);
                if (relation != null) {
                    if ("subset".equals(relation.getKind())) {
                        issues.add(subject + " names the subset relation [" + name
                                + "] - its column holds a normalized set of the target's keys, not an identity. A uniqueness key over it"
                                + " is not supported");
                    } else if (!("manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind()))) {
                        issues.add(subject + " names [" + name + "], which is a " + relation.getKind()
                                + " relation - only a field or a to-one relation has a column on this entity to constrain");
                    }
                    // A to-one passes whether or not its target is cross-model: both store the target id in
                    // this entity's own FK column, which is the column the key constrains.
                    continue;
                }
                if (!fields.contains(name)) {
                    issues.add(subject + " names [" + name + "], which is not a field or to-one relation of [" + entity.getName() + "]");
                }
            }
        }
    }

    /**
     * {@code related:} declares read-only registers of the records REFERENCING this entity. Each entry
     * must name a referencing entity; a cross-model one must name a declared {@code uses:} alias and is
     * resolved against the owner's {@code .model} at generation time (like every other cross-model
     * reference), so only its shape is checked here. A same-model entry is checked in full: the source
     * must be declared, must not be a composition child of this entity (that collection is already
     * rendered as an editable detail / items pane, and a second read-only copy of it is a modelling
     * mistake, not a view), it must have a to-one relation pointing here - named by {@code via:} when
     * it has several - and every {@code show:} name must be one of the source's own fields / relations.
     *
     * @param entity the referenced entity carrying the registers
     * @param byName every entity of this model, by name
     * @param usesAliases the declared {@code uses:} aliases
     * @param issues the collecting issue list
     */
    private static void validateRelated(EntityIntent entity, Map<String, EntityIntent> byName, Set<String> usesAliases,
            List<String> issues) {
        Set<String> seen = new HashSet<>();
        for (RelatedIntent related : entity.getRelated()) {
            String subject = "entity [" + entity.getName() + "] related";
            if (isBlank(related.getEntity())) {
                issues.add(subject + " has an entry without an entity");
                continue;
            }
            subject = subject + " [" + related.getEntity() + "]";
            if (!seen.add(related.getEntity() + "#" + (related.getVia() == null ? "" : related.getVia()))) {
                issues.add(subject + " is declared more than once - a second register of the same reference shows the same rows twice");
            }
            if (related.isCrossModel()) {
                if (!usesAliases.contains(related.getModel())) {
                    issues.add(subject + " references undeclared model [" + related.getModel() + "] - add it to uses:");
                }
                continue;
            }
            EntityIntent source = byName.get(related.getEntity());
            if (source == null) {
                issues.add(subject + " is not a declared entity (add model: <alias> when it is owned by another model)");
                continue;
            }
            List<RelationIntent> pointingHere = new ArrayList<>();
            for (RelationIntent relation : source.getRelations()) {
                if (!relation.isCrossModel() && entity.getName()
                                                      .equals(relation.getTo())
                        && ("manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind()))) {
                    pointingHere.add(relation);
                }
            }
            RelationIntent via = resolveRelatedVia(subject, related, pointingHere, issues);
            if (via == null) {
                continue;
            }
            if (via.isComposition()) {
                issues.add(subject + " is a composition child of [" + entity.getName()
                        + "] - it is already rendered as an editable detail / items collection, which a read-only register would duplicate");
            }
            validateRelatedShow(subject, related, source, issues);
        }
    }

    /**
     * Picks the referencing relation a register lists through: the one named by {@code via:}, or - when
     * the source points here exactly once - that single relation. Anything else is an error rather than
     * a guess: a source referencing this entity twice (an invoice's issuer and recipient company) has
     * no defensible default.
     *
     * @param subject the message prefix
     * @param related the register
     * @param pointingHere the source's to-one relations targeting the referenced entity
     * @param issues the collecting issue list
     * @return the relation to filter by, or null when it could not be resolved
     */
    private static RelationIntent resolveRelatedVia(String subject, RelatedIntent related, List<RelationIntent> pointingHere,
            List<String> issues) {
        if (!isBlank(related.getVia())) {
            for (RelationIntent relation : pointingHere) {
                if (related.getVia()
                           .equals(relation.getName())) {
                    return relation;
                }
            }
            issues.add(subject + " via [" + related.getVia() + "] is not a to-one relation of [" + related.getEntity()
                    + "] targeting this entity");
            return null;
        }
        if (pointingHere.isEmpty()) {
            issues.add(subject + " declares no to-one relation targeting this entity, so there is nothing to list");
            return null;
        }
        if (pointingHere.size() > 1) {
            List<String> names = new ArrayList<>();
            for (RelationIntent relation : pointingHere) {
                names.add(relation.getName());
            }
            issues.add(subject + " references this entity through " + pointingHere.size() + " relations " + names
                    + " - name the one to list through with via:");
            return null;
        }
        return pointingHere.get(0);
    }

    /**
     * The four columns {@code audit: true} adds to an entity, lower-cased for the case-insensitive
     * {@code show:} match.
     */
    private static final Set<String> AUDIT_COLUMNS = Set.of("createdat", "createdby", "updatedat", "updatedby");

    /**
     * Every {@code show:} name must be one of the source's own fields or relations - or, on an
     * {@code audit: true} source, one of its audit columns - matched case-insensitively like
     * {@code order:}, and may be listed only once.
     *
     * @param subject the message prefix
     * @param related the register
     * @param source the referencing entity
     * @param issues the collecting issue list
     */
    private static void validateRelatedShow(String subject, RelatedIntent related, EntityIntent source, List<String> issues) {
        if (related.getShow()
                   .isEmpty()) {
            return;
        }
        Set<String> known = new HashSet<>();
        for (FieldIntent field : source.getFields()) {
            if (field.getName() != null) {
                known.add(field.getName()
                               .toLowerCase(Locale.ROOT));
            }
        }
        for (RelationIntent relation : source.getRelations()) {
            if (relation.getName() != null) {
                known.add(relation.getName()
                                  .toLowerCase(Locale.ROOT));
            }
        }
        if (source.isAudited()) {
            known.addAll(AUDIT_COLUMNS);
        }
        Set<String> seen = new HashSet<>();
        for (String token : related.getShow()) {
            if (isBlank(token)) {
                issues.add(subject + " show has a blank entry");
                continue;
            }
            String key = token.trim()
                              .toLowerCase(Locale.ROOT);
            if (!seen.add(key)) {
                issues.add(subject + " show lists [" + token + "] more than once");
            }
            if (known.contains(key)) {
                continue;
            }
            if (AUDIT_COLUMNS.contains(key)) {
                issues.add(subject + " show: [" + token + "] is an audit column, and [" + related.getEntity() + "] is not audit: true");
            } else {
                issues.add(subject + " show references [" + token + "] which is not a field or relation of [" + related.getEntity() + "]");
            }
        }
    }

    /**
     * An entity's {@code share:} (#8613) lets an anonymous reader open a document, so everything that
     * decides WHAT is served and WHO may hand it out has to be declared, and is refused when it is not:
     *
     * <ul>
     * <li>{@code when:} - the state a record can get a link in. Without it a draft would be as
     * shareable as an issued document.</li>
     * <li>{@code copy:} - a {@code function: Snapshot} child of this entity, on a document the platform
     * can print. A link serves that stored file and nothing else, so what the reader sees is what was
     * issued; an entity nobody mints a copy for could never get a link.</li>
     * <li>{@code roles:} - who may create and revoke links, each declared under {@code permissions}.
     * The key is required and an empty list is legal: it admits nobody, exactly like an empty print
     * feeder gate. Left out, the gate would have to be guessed.</li>
     * <li>no personal scope - a link is a bearer credential, so a record that belongs to the signed-in
     * person (its own {@code personal: true} relation, or one on a composition ancestor) stays behind
     * sign-in.</li>
     * </ul>
     */
    private static void validateShare(IntentModel model, EntityIntent entity, Map<String, EntityIntent> byName, List<String> issues) {
        ShareIntent share = entity.getShare();
        String subject = "entity [" + entity.getName() + "] share";
        if (share.getWhen() == null) {
            issues.add(subject + " needs a when - only a record in a declared state can get a link, e.g. `when: \"Status == ISSUED\"`");
        } else {
            validateVisibleWhenTerms(entity, byName, share.getWhen(), subject + " when", issues);
        }
        validateShareCopy(model, entity, share, byName, subject, issues);
        if (share.getRoles() == null) {
            issues.add(subject + " needs roles - who may create and revoke links, e.g. `roles: [" + entity.getName()
                    + "Share]`; an empty list admits nobody");
        } else {
            Set<String> declaredRoles = declaredRoles(model);
            for (String role : share.getRoles()) {
                if (role == null || role.isBlank()) {
                    issues.add(subject + " roles lists a blank role");
                } else if (!declaredRoles.contains(role)) {
                    List<String> known = new ArrayList<>(declaredRoles);
                    known.sort(null);
                    issues.add(subject + " roles names role [" + role + "], which the intent does not declare - add it to `permissions`"
                            + (known.isEmpty() ? " (the intent declares no roles at all)"
                                    : " (declared: " + String.join(", ", known) + ")"));
                }
            }
        }
        Integer days = share.expiresAfterDaysOrNull();
        if (days == null || days < 0 || days > ShareIntent.MAX_EXPIRES_AFTER_DAYS) {
            issues.add(subject + " expiresAfterDays [" + share.getExpiresAfterDays()
                    + "] must be a whole number of days from 0 (permanent) to " + ShareIntent.MAX_EXPIRES_AFTER_DAYS);
        }
        validateShareExpiry(entity, share, byName, subject, issues);
        String personal = personalScope(entity, byName);
        if (personal != null) {
            issues.add(subject + " is not allowed on a personal entity - " + personal + ", and a link is a bearer credential: whoever holds"
                    + " it reads the document. A personal document stays behind sign-in; a notification may carry {recordUrl}");
        }
    }

    /**
     * The {@code expiry:} of a {@code share:} (#8620) - a link's life by record, the first entry whose
     * {@code when} holds when the link is created. Each condition is read like a {@code forbidWhen}'s:
     * the record's own property or a one-hop {@code Relation.field} (the customer's kind), so a term
     * the generator could not compile - an unknown relation, a literal of the wrong type - is refused
     * here rather than leaving a private individual's link permanent while looking authored.
     */
    private static void validateShareExpiry(EntityIntent entity, ShareIntent share, Map<String, EntityIntent> byName, String subject,
            List<String> issues) {
        if (share.getExpiry() == null) {
            return;
        }
        if (share.getExpiry()
                 .isEmpty()) {
            issues.add(subject + " expiry must not be an empty list - leave it out, and every link lives expiresAfterDays");
        }
        int index = 0;
        for (ShareIntent.Expiry rule : share.getExpiry()) {
            index++;
            String ruleSubject = subject + " expiry[" + index + "]";
            if (rule == null || rule.getWhen() == null) {
                issues.add(ruleSubject + " needs a when - the record condition that gives a link this life, e.g."
                        + " `{ when: \"Customer.Kind == 2\", days: 30 }`");
            } else if (!(rule.getWhen() instanceof String) && !(rule.getWhen() instanceof List<?>)) {
                issues.add(ruleSubject + " when must be a condition string or a list of them");
            } else {
                List<String> terms = CheckSupport.terms(rule.getWhen());
                if (terms.isEmpty()) {
                    issues.add(ruleSubject + " when must not be an empty list");
                }
                for (String term : terms) {
                    validateForbidWhenTerm(entity, byName, term, ruleSubject, issues);
                }
            }
            Integer days = rule == null ? null : rule.daysOrNull();
            if (days == null || days < 0 || days > ShareIntent.MAX_EXPIRES_AFTER_DAYS) {
                issues.add(ruleSubject + " days [" + (rule == null ? null : rule.getDays())
                        + "] must be a whole number of days from 0 (permanent) to " + ShareIntent.MAX_EXPIRES_AFTER_DAYS);
            }
        }
    }

    /** The {@code copy:} of a {@code share:} - see {@link #validateShare}. */
    private static void validateShareCopy(IntentModel model, EntityIntent entity, ShareIntent share, Map<String, EntityIntent> byName,
            String subject, List<String> issues) {
        if (share.getCopy() == null || share.getCopy()
                                            .isBlank()) {
            issues.add(subject + " needs a copy - the `function: Snapshot` child whose stored file a link serves; a link never renders"
                    + " the live record");
            return;
        }
        EntityIntent copy = byName.get(share.getCopy());
        if (copy == null) {
            issues.add(subject + " copy [" + share.getCopy() + "] is not an entity of this model");
            return;
        }
        if (!copy.isSnapshot()) {
            issues.add(subject + " copy [" + share.getCopy() + "] is not a `function: Snapshot` entity - a link serves only an immutable"
                    + " stored copy, never an attachment or a record");
            return;
        }
        boolean ofThisEntity = false;
        for (RelationIntent relation : copy.getRelations()) {
            boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
            if (toOne && relation.isComposition() && entity.getName()
                                                           .equals(relation.getTo())) {
                ofThisEntity = true;
            }
        }
        if (!ofThisEntity) {
            issues.add(subject + " copy [" + share.getCopy() + "] is not a composition child of [" + entity.getName()
                    + "] - a link serves the copy of the record it is created on");
            return;
        }
        if (!isPrintableDocument(model, entity.getName())) {
            issues.add(subject + " copy [" + share.getCopy() + "] is never minted - [" + entity.getName()
                    + "] is not a printable document (a master with a `function: DocumentItem` child), so no copy would ever exist to share");
        }
    }

    /**
     * Why an entity's records belong to the signed-in person: its own {@code personal: true} relation,
     * or one on a composition ancestor (a child inherits the scope).
     *
     * @return the reason, or {@code null} when the entity is not personal
     */
    private static String personalScope(EntityIntent entity, Map<String, EntityIntent> byName) {
        Set<String> seen = new HashSet<>();
        EntityIntent current = entity;
        while (current != null && current.getName() != null && seen.add(current.getName())) {
            EntityIntent parent = null;
            for (RelationIntent relation : current.getRelations()) {
                if (relation.isPersonal()) {
                    return "[" + current.getName() + "] belongs to the signed-in person through its relation [" + relation.getName() + "]";
                }
                boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
                if (toOne && relation.isComposition() && parent == null) {
                    parent = byName.get(relation.getTo());
                }
            }
            current = parent;
        }
        return null;
    }

    /** The shortest poll interval a {@code refresh: every:} may declare (#8375). */
    private static final java.time.Duration REFRESH_EVERY_MIN = java.time.Duration.ofSeconds(5);

    /** The longest poll interval a {@code refresh: every:} may declare (#8375). */
    private static final java.time.Duration REFRESH_EVERY_MAX = java.time.Duration.ofMinutes(5);

    /**
     * An entity's {@code refresh:} (#8375) polls while a record is in one of {@code while:}'s statuses,
     * so it needs the entity's own {@code function: EntityStatus} relation over a nomenclature seeded
     * in this model (a cross-model one cannot be resolved here - the #6645 boundary), a non-empty
     * {@code while:} of its seeded names or ids (the names were resolved on the raw tree), and an
     * {@code every:} that is an ISO-8601 duration between PT5S and PT5M. An unknown key under
     * {@code refresh:} is reported by the unknown-key pass.
     */
    private static void validateRefresh(IntentModel model, EntityIntent entity, List<String> issues) {
        String subject = "entity [" + entity.getName() + "] refresh";
        RefreshIntent refresh = entity.getRefresh();
        RelationIntent status = LifecycleStages.statusRelation(entity);
        if (status == null || status.getTo() == null) {
            issues.add(subject + " polls while a record is in a status, but [" + entity.getName()
                    + "] has no `function: EntityStatus` relation - declare its status first");
        } else if (status.isCrossModel()) {
            issues.add(subject + " polls on the status [" + status.getTo() + "], which belongs to model [" + status.getModel()
                    + "] and is seeded there - refresh needs a status nomenclature seeded in this model");
        } else if (refresh.getStatuses() == null || refresh.getStatuses()
                                                           .isEmpty()) {
            issues.add(subject + " `while` lists no status - name the statuses a record moves on its own in (e.g. while: [IN_TRANSIT])");
        } else {
            java.util.Map<Integer, String> seeded = LifecycleStages.seededStatuses(model, status.getTo());
            for (Object token : refresh.getStatuses()) {
                Integer id = RefreshIntent.idOf(token);
                if (id == null || !seeded.containsKey(id)) {
                    issues.add(subject + " `while` names [" + (token instanceof Number number ? RefreshIntent.idOf(number) : token)
                            + "], which is not a seeded status of [" + status.getTo() + "] - known: " + seeded.values());
                }
            }
        }
        String every = refresh.getEvery();
        if (every != null) {
            java.time.Duration duration = null;
            try {
                duration = java.time.Duration.parse(every.trim());
            } catch (java.time.format.DateTimeParseException ex) {
                issues.add(subject + " `every` [" + every + "] is not an ISO-8601 duration (e.g. PT10S, PT1M)");
            }
            if (duration != null && (duration.compareTo(REFRESH_EVERY_MIN) < 0 || duration.compareTo(REFRESH_EVERY_MAX) > 0)) {
                issues.add(subject + " `every` [" + every + "] must lie between PT5S and PT5M");
            }
        }
    }

    /** The compiled shape of one {@code immutableWhen} term: {@code <Status> == <seed id>}. */
    private static final java.util.regex.Pattern IMMUTABLE_WHEN_TERM = java.util.regex.Pattern.compile("\\s*(\\w+)\\s*==\\s*(\\d+)\\s*");

    /**
     * Upper bound for an authored field {@code pattern} - a compile-time guard against pathological
     * regexes.
     */
    private static final int PATTERN_MAX_LENGTH = 512;

    /**
     * {@code immutableWhen: "<Status> == <seed id> [|| ...]"} makes the record read-only for USER
     * writes while its EntityStatus satisfies the expression (workflow/system writes through the
     * repository stay possible - corrections are reversals, not edits). It therefore requires the
     * entity to declare a {@code function: EntityStatus} relation, every term must reference THAT
     * relation by its authored name, and the seed ids must be positive integers.
     */
    private static void validateImmutableWhen(EntityIntent entity, List<String> issues) {
        validateStatusExpression(entity, "entity [" + entity.getName() + "] immutableWhen", entity.getImmutableWhen(), issues);
    }

    /**
     * A {@code period:} marker makes the entity a period register: its rows are the dated windows other
     * entities are locked by. The two bounds must be its own {@code date} fields - a timestamp would
     * make "the period covering this date" depend on a time of day nobody authored - and
     * {@code closedWhen} must be a status expression over its own {@code function: EntityStatus}
     * relation, since closing a period is a status transition like any other.
     */
    private static void validatePeriod(EntityIntent entity, List<String> issues) {
        String subject = "entity [" + entity.getName() + "] period";
        PeriodIntent period = entity.getPeriod();
        validatePeriodBound(entity, subject, "start", period.getStart(), issues);
        validatePeriodBound(entity, subject, "end", period.getEnd(), issues);
        if (period.getClosedWhen() == null || period.getClosedWhen()
                                                    .isBlank()) {
            issues.add(subject + " declares no closedWhen - nothing would ever close the period");
            return;
        }
        validateStatusExpression(entity, subject + " closedWhen", period.getClosedWhen(), issues);
    }

    /** One bound of a period register: a declared {@code date} field of the register itself. */
    private static void validatePeriodBound(EntityIntent entity, String subject, String key, String name, List<String> issues) {
        if (name == null || name.isBlank()) {
            issues.add(subject + " declares no " + key + " - a period is bounded on both sides");
            return;
        }
        FieldIntent bound = fieldByName(entity, name);
        if (bound == null) {
            issues.add(subject + " " + key + " [" + name + "] is not a field of [" + entity.getName() + "]");
        } else if (!"date".equals(bound.getType())) {
            issues.add(subject + " " + key + " [" + name + "] must be a date field - it is [" + bound.getType() + "]");
        }
    }

    /**
     * {@code immutableInPeriod: { period: <Register>, date: <own date field> }} refuses USER writes
     * while the register row covering that date is closed. The register must be an entity of THIS model
     * declaring {@code period:} - the guard is generated into this model's controllers, which can only
     * query a repository generated alongside them - and the date must be this entity's own {@code date}
     * field, matching the register's own bounds. With {@code model:} the register belongs to that model
     * instead and is asked at runtime (#8687), so it cannot be checked here: only its name is required.
     */
    private static void validateImmutableInPeriod(EntityIntent entity, Map<String, EntityIntent> byName, List<String> issues) {
        String subject = "entity [" + entity.getName() + "] immutableInPeriod";
        PeriodLockIntent lock = entity.getImmutableInPeriod();
        if (lock.getModel() != null && lock.getModel()
                                           .isBlank()) {
            issues.add(subject + " model is blank - name the model that owns the period register, or leave model: out");
        }
        if (lock.getPeriod() == null || lock.getPeriod()
                                            .isBlank()) {
            issues.add(subject + " declares no period - name the entity that declares period:");
        } else if (lock.getModel() == null) {
            // Another model's register is resolved at runtime by model + name, never against this model.
            EntityIntent register = byName.get(lock.getPeriod());
            if (register == null) {
                issues.add(subject + " period [" + lock.getPeriod()
                        + "] is not an entity of this model - a period register must be generated alongside what it locks,"
                        + " or named with model: when another model owns it");
            } else if (register.getPeriod() == null) {
                issues.add(subject + " period [" + lock.getPeriod() + "] does not declare period: - it is not a period register");
            }
        }
        if (lock.getDate() == null || lock.getDate()
                                          .isBlank()) {
            issues.add(subject + " declares no date - name the field whose value decides the period");
            return;
        }
        FieldIntent date = fieldByName(entity, lock.getDate());
        if (date == null) {
            issues.add(subject + " date [" + lock.getDate() + "] is not a field of [" + entity.getName() + "]");
        } else if (!"date".equals(date.getType())) {
            issues.add(subject + " date [" + lock.getDate() + "] must be a date field - it is [" + date.getType() + "]");
        }
    }

    /**
     * A boolean expression over an entity's own {@code function: EntityStatus} relation - the
     * {@code immutableWhen} grammar, reused wherever a status condition is authored as text.
     */
    private static void validateStatusExpression(EntityIntent entity, String subject, String expression, List<String> issues) {
        RelationIntent status = null;
        for (RelationIntent relation : entity.getRelations()) {
            if (relation.isEntityStatus()) {
                status = relation;
                break;
            }
        }
        if (status == null) {
            issues.add(subject + " requires a `function: EntityStatus` relation on [" + entity.getName() + "]");
            return;
        }
        for (String term : expression.split("\\|\\|")) {
            java.util.regex.Matcher matcher = IMMUTABLE_WHEN_TERM.matcher(term);
            if (!matcher.matches()) {
                issues.add(subject + " term [" + term.trim() + "] must be `<Status relation> == <seed id>` (terms joined with ||)");
                continue;
            }
            if (!matcher.group(1)
                        .equals(status.getName())) {
                issues.add(subject + " term [" + term.trim() + "] must reference the EntityStatus relation [" + status.getName() + "]");
            }
            if (Integer.parseInt(matcher.group(2)) <= 0) {
                issues.add(subject + " seed ids must be positive");
            }
        }
    }

    /**
     * A {@code hierarchy} declaration names the entity's own to-one SELF-relation that forms the tree
     * edge. It must resolve to a declared to-one relation targeting the entity itself, and it cannot be
     * a composition (a composition parent is the master-detail owner, a different concept) or required
     * (a required parent leaves no way to author a root node).
     */
    private static void validateHierarchy(EntityIntent entity, List<String> issues) {
        String subject = "entity [" + entity.getName() + "] hierarchy [" + entity.getHierarchy() + "]";
        RelationIntent edge = toOneRelationByName(entity, entity.getHierarchy());
        if (edge == null) {
            issues.add(subject + " does not name a to-one relation of the entity");
            return;
        }
        if (!entity.getName()
                   .equals(edge.getTo())
                || edge.isCrossModel()) {
            issues.add(subject + " must target the entity itself (a self-relation) - it targets [" + edge.getTo() + "]");
        }
        if (edge.isComposition()) {
            issues.add(subject + " cannot be a composition (the tree edge is a plain optional self-association)");
        }
        if (edge.isRequired()) {
            issues.add(subject + " must be optional - a required parent leaves no way to author a root node");
        }
    }

    /**
     * {@code identity: <field>} names the field of this entity matched against the logged-in username
     * (the personal-surface mapping). It must be an own string field - the natural shape is a unique
     * e-mail/username column - and is stored trimmed and lower-cased, so its {@code normalize:} may not
     * fold to upper case or strip characters.
     */
    private static void validateIdentity(EntityIntent entity, List<String> issues) {
        String subject = "entity [" + entity.getName() + "] identity [" + entity.getIdentity() + "]";
        FieldIntent field = null;
        if (entity.getFields() != null) {
            for (FieldIntent f : entity.getFields()) {
                if (entity.getIdentity()
                          .equals(f.getName())) {
                    field = f;
                    break;
                }
            }
        }
        if (field == null) {
            issues.add(subject + " does not name a field of the entity");
            return;
        }
        String type = field.getType() == null ? "string"
                : field.getType()
                       .toLowerCase(Locale.ROOT);
        if (!"string".equals(type) && !"text".equals(type)) {
            issues.add(subject + " must be a string field (it is matched against the login username), got [" + field.getType() + "]");
        }
        // The identity is stored trimmed and lower-cased, the form the login is compared in; a
        // transform that leaves another form would store a value no login can match.
        if ("upper".equals(field.normalizeCase()) || field.normalizeStrip() != null) {
            issues.add(subject + " is stored trimmed and lower-cased to match the login - its normalize may not list upper or strip");
        }
    }

    /**
     * {@code personal: true} marks the to-one relation whose target record IS the logged-in user - the
     * owner the personal surface scopes by. The target must declare {@code identity}; a same-model
     * target is checked here, a cross-model one at generation against the resolved owner model (like
     * the relation target itself).
     */
    private static void validatePersonal(EntityIntent entity, RelationIntent relation, java.util.Map<String, EntityIntent> byName,
            List<String> issues) {
        String subject = "entity [" + entity.getName() + "] relation [" + relation.getName() + "]";
        boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
        if (!toOne) {
            issues.add(subject + " declares personal but only a manyToOne/oneToOne relation can own the record");
            return;
        }
        if (relation.isComposition()) {
            issues.add(subject + " is a composition parent - a child inherits the personal scope through it; mark the parent's relation");
            return;
        }
        if (!relation.isCrossModel()) {
            EntityIntent target = byName.get(relation.getTo());
            if (target != null && (target.getIdentity() == null || target.getIdentity()
                                                                         .isBlank())) {
                issues.add(subject + " declares personal but its target [" + relation.getTo() + "] declares no identity");
            }
        }
    }

    /**
     * {@code owner: true} (#8499) - the to-one whose FK the standard list's Mine filter compares with
     * the caller's identity record, so its target must declare {@code identity}. A same-model target's
     * identity is checked here; a cross-model one at generation. Unlike {@code personal:} nothing is
     * inherited through it, so a composition parent may be the owner too.
     */
    private static void validateOwner(EntityIntent entity, RelationIntent relation, java.util.Map<String, EntityIntent> byName,
            List<String> issues) {
        String subject = "entity [" + entity.getName() + "] relation [" + relation.getName() + "]";
        if (!"manyToOne".equals(relation.getKind()) && !"oneToOne".equals(relation.getKind())) {
            issues.add(subject + " declares owner but only a manyToOne/oneToOne relation can own the record");
            return;
        }
        if (!relation.isCrossModel()) {
            EntityIntent target = byName.get(relation.getTo());
            if (target != null && isBlank(target.getIdentity())) {
                issues.add(subject + " declares owner but its target [" + relation.getTo() + "] declares no identity");
            }
        }
    }

    /**
     * {@code partner: true} - the exact mirror of {@link #validatePersonal} for the external Partner
     * shell: a to-one owner relation whose target declares {@code identity}, not a composition parent
     * (children inherit the scope). A same-model target's identity is checked here; a cross-model one
     * at generation.
     */
    private static void validatePartner(EntityIntent entity, RelationIntent relation, java.util.Map<String, EntityIntent> byName,
            List<String> issues) {
        String subject = "entity [" + entity.getName() + "] relation [" + relation.getName() + "]";
        boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
        if (!toOne) {
            issues.add(subject + " declares partner but only a manyToOne/oneToOne relation can own the record");
            return;
        }
        if (relation.isComposition()) {
            issues.add(subject + " is a composition parent - a child inherits the partner scope through it; mark the parent's relation");
            return;
        }
        if (!relation.isCrossModel()) {
            EntityIntent target = byName.get(relation.getTo());
            if (target != null && (target.getIdentity() == null || target.getIdentity()
                                                                         .isBlank())) {
                issues.add(subject + " declares partner but its target [" + relation.getTo() + "] declares no identity");
            }
        }
    }

    /**
     * The {@code permissions} block: every grant needs a role name, and every {@code can:} token must
     * be a {@code Resource:action} pair. Only the SHAPE is enforced here - the resource and action
     * halves are bound to the generated gates by {@code PermissionSupport}, which reports an undeclared
     * resource and an action outside the read/write vocabulary at Generate, where the entity and report
     * inventory is the one the generators actually emit. A malformed token belongs here instead,
     * because there is nothing to bind it to and no reading of it that could be right. So does an entry
     * that is both {@code additive} and {@code exclusive}: the one keeps the convention roles of its
     * resources and the other gates them by the authored roles only (issue #8852).
     *
     * @param model the typed model
     * @param issues the issues collected so far, appended to
     */
    private static void validatePermissions(IntentModel model, List<String> issues) {
        for (PermissionIntent permission : model.getPermissions()) {
            String role = permission.getRole();
            if (isBlank(role)) {
                issues.add("permission has no role name");
                continue;
            }
            if (permission.isAdditive() && permission.isExclusive()) {
                issues.add("permission [" + role.trim() + "] declares both additive and exclusive - additive keeps the convention roles"
                        + " of the resources it names and exclusive gates them by the authored roles only, so an entry is one or the"
                        + " other (split the tokens into two entries of the role)");
            }
            for (String token : permission.getCan()) {
                String subject = "permission [" + role.trim() + "] can [" + token + "]";
                if (isBlank(token)) {
                    issues.add("permission [" + role.trim() + "] lists a blank can token");
                    continue;
                }
                int colon = token.indexOf(':');
                if (colon < 0) {
                    issues.add(subject + " is not a Resource:action pair");
                    continue;
                }
                if (token.indexOf(':', colon + 1) >= 0) {
                    issues.add(subject + " carries more than one colon - a token is exactly Resource:action");
                    continue;
                }
                if (isBlank(token.substring(0, colon)) || isBlank(token.substring(colon + 1))) {
                    issues.add(subject + " has an empty half - a token is exactly Resource:action");
                }
            }
        }
    }

    /** The role names the intent declares in its {@code permissions} block. */
    private static Set<String> declaredRoles(IntentModel model) {
        Set<String> roles = new HashSet<>();
        for (PermissionIntent permission : model.getPermissions()) {
            if (permission.getRole() != null && !permission.getRole()
                                                           .isBlank()) {
                roles.add(permission.getRole());
            }
        }
        return roles;
    }

    /**
     * {@code systemProperties: { processId: { visibleTo: [Role, ...] } }} (dirigible #8692) - who the
     * generated pages show the generator's own {@code ProcessId} / {@code ProcessIds} to. The roles
     * must be declared in {@code permissions}, as a field's {@code visibleTo:} must, and the list must
     * name at least one: a setting that names nobody hides the value from every reader, which is not
     * what an allow-list says.
     */
    private static void validateSystemProperties(IntentModel model, List<String> issues) {
        if (model.getSystemProperties() == null || model.getSystemProperties()
                                                        .getProcessId() == null) {
            return;
        }
        String subject = "systemProperties.processId visibleTo";
        List<String> roles = model.getSystemProperties()
                                  .getProcessId()
                                  .getVisibleTo();
        if (roles.isEmpty()) {
            issues.add(subject + " lists no role - list the roles the pages show ProcessId to, or remove systemProperties.processId");
            return;
        }
        Set<String> declaredRoles = declaredRoles(model);
        for (String role : roles) {
            if (role == null || role.isBlank()) {
                issues.add(subject + " lists a blank role");
            } else if (!declaredRoles.contains(role)) {
                List<String> known = new ArrayList<>(declaredRoles);
                known.sort(null);
                issues.add(subject + " names role [" + role + "], which the intent does not declare - add it to `permissions`"
                        + (known.isEmpty() ? " (the intent declares no roles at all)" : " (declared: " + String.join(", ", known) + ")"));
            }
        }
    }

    /**
     * {@code visibleTo: [Role, ...]} - the field's role allow-list. Every listed role must be declared
     * in {@code permissions}: a role no permission grants is either a typo or a role the application
     * never issues, and in both cases the field would silently be invisible to everybody - the
     * authored-but-unconsumed failure mode, with nothing to see anywhere.
     *
     * <p>
     * The scoping is refused on the three fields the surfaces themselves need: the primary key (every
     * response is addressed by it), the entity's {@code identity} field (the personal surface resolves
     * the logged-in user through it) and the document number rendered as the form's title. Hiding any
     * of them does not produce a restricted field, it produces a broken page.
     */
    private static void validateVisibleTo(EntityIntent entity, FieldIntent field, Set<String> declaredRoles, List<String> issues) {
        String subject = "entity [" + entity.getName() + "] field [" + field.getName() + "] visibleTo";
        for (String role : field.getVisibleTo()) {
            if (role == null || role.isBlank()) {
                issues.add(subject + " lists a blank role");
                continue;
            }
            if (!declaredRoles.contains(role)) {
                List<String> known = new ArrayList<>(declaredRoles);
                known.sort(null);
                issues.add(subject + " names role [" + role + "], which the intent does not declare - add it to `permissions`"
                        + (known.isEmpty() ? " (the intent declares no roles at all)" : " (declared: " + String.join(", ", known) + ")"));
            }
        }
        if (field.isPrimaryKey()) {
            issues.add(subject + " is not allowed on the primary key - every response is addressed by it");
        }
        if (field.getName()
                 .equals(entity.getIdentity())) {
            issues.add(subject + " is not allowed on the identity field - the personal surface resolves the logged-in user through it");
        }
        if (field.isDocumentTitle() || "DocumentTitle".equalsIgnoreCase(field.getFunction())) {
            issues.add(subject + " is not allowed on the document title - it is the document form's heading, not a field");
        }
    }

    /**
     * {@code label: "..."} - a display-label expression generating the stored read-only {@code Name}
     * property. Tokens are own fields or one-hop to-one relation properties; a same-model target
     * property is checked here (the target's own generated {@code Name} counts), a cross-model one at
     * generation. A label is redundant next to an authored {@code name} field, and it must never embed
     * a sensitive field (the Name is visible on the personal surface).
     */
    private static void validateLabel(EntityIntent entity, java.util.Map<String, EntityIntent> byName, List<String> issues) {
        String subject = "entity [" + entity.getName() + "] label";
        if (entity.getFields() != null && entity.getFields()
                                                .stream()
                                                .anyMatch(f -> "name".equalsIgnoreCase(f.getName()))) {
            issues.add(subject + " is redundant - the entity already declares a name field");
            return;
        }
        java.util.List<LabelExpression.Part> parts;
        try {
            parts = LabelExpression.parse(entity.getLabel());
        } catch (IllegalArgumentException e) {
            issues.add(subject + " is malformed: " + e.getMessage());
            return;
        }
        for (LabelExpression.Part part : parts) {
            if (part.isLiteral()) {
                continue;
            }
            if (part.relation() == null) {
                FieldIntent field = fieldByName(entity, part.property());
                if (field == null) {
                    issues.add(subject + " token [" + part.property() + "] does not name a field of the entity");
                } else if (field.isSensitive()) {
                    issues.add(subject + " token [" + part.property()
                            + "] is a sensitive field - the generated Name is visible on the personal surface");
                } else if (!field.getVisibleTo()
                                 .isEmpty()) {
                    issues.add(subject + " token [" + part.property()
                            + "] is restricted by visibleTo - the generated Name is a plain column every reader of the entity gets");
                }
                continue;
            }
            RelationIntent relation = toOneRelationByName(entity, part.relation());
            if (relation == null) {
                issues.add(
                        subject + " token [" + part.relation() + "." + part.property() + "] does not name a to-one relation of the entity");
                continue;
            }
            if (relation.isCrossModel()) {
                continue; // resolved against the owner model at generation
            }
            EntityIntent target = byName.get(relation.getTo());
            if (target == null) {
                continue;
            }
            boolean targetHasIt = fieldByName(target, part.property()) != null
                    || ("name".equalsIgnoreCase(part.property()) && target.getLabel() != null && !target.getLabel()
                                                                                                        .isBlank());
            if (!targetHasIt) {
                issues.add(subject + " token [" + part.relation() + "." + part.property() + "] does not name a field of ["
                        + relation.getTo() + "]");
            } else {
                FieldIntent targetField = fieldByName(target, part.property());
                if (targetField != null && targetField.isSensitive()) {
                    issues.add(subject + " token [" + part.relation() + "." + part.property() + "] is a sensitive field of ["
                            + relation.getTo() + "] - it must not leak into a label");
                }
                if (targetField != null && !targetField.getVisibleTo()
                                                       .isEmpty()) {
                    issues.add(subject + " token [" + part.relation() + "." + part.property() + "] is restricted by visibleTo on ["
                            + relation.getTo() + "] - it must not leak into a label");
                }
            }
        }
    }

    /**
     * A relation's {@code calculatedActionOnCreate}/{@code calculatedActionOnUpdate} assigns the FK
     * column, so it needs a single FK to assign: a to-one relation that is not a composition parent
     * (the parent is preset by the layout, never derived) and not an EntityStatus badge (whose value
     * belongs to the workflow's transitions, not to a create-time default).
     */
    private static void validateRelationCalculatedAction(EntityIntent entity, RelationIntent relation, List<String> issues) {
        String subject = "entity [" + entity.getName() + "] relation [" + relation.getName() + "]";
        boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
        if (!toOne) {
            issues.add(subject + " declares a calculated action but only a manyToOne/oneToOne relation has an FK column to assign");
            return;
        }
        if (relation.isComposition()) {
            issues.add(subject + " is a composition parent (preset by the layout) so it cannot declare a calculated action");
        }
        if (relation.isEntityStatus()) {
            issues.add(subject + " is an EntityStatus (owned by the workflow transitions) so it cannot declare a calculated action"
                    + " - use init: for its starting value");
        }
    }

    /**
     * {@code fixedAfterCreate: true} (dirigible #7903) fixes a user-picked FK once the record exists,
     * so it needs a single FK a user picks: a to-one relation that is not an EntityStatus badge (moved
     * by its workflow by design) and not recomputed by a {@code calculatedActionOnUpdate} (which owns
     * the value on every update already). On a composition parent it is accepted and redundant: a
     * composition is fixed after create by default (dirigible #8306). {@code fixedWhenReferenced: true}
     * (dirigible #8194) fixes the FK once another record references this one, so it needs the same, and
     * is refused on a composition parent, which that default already fixes more strictly.
     *
     * @param entity the entity declaring the relation
     * @param relation the relation
     * @param key the key being validated, {@code fixedAfterCreate} or {@code fixedWhenReferenced}
     * @param issues the issue list to add to
     */
    private static void validateFixedRelation(EntityIntent entity, RelationIntent relation, String key, List<String> issues) {
        String subject = "entity [" + entity.getName() + "] relation [" + relation.getName() + "]";
        boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
        if (!toOne) {
            issues.add(subject + " declares " + key + " but only a manyToOne/oneToOne relation has an FK a user picks");
            return;
        }
        if (relation.isComposition() && !"fixedAfterCreate".equals(key)) {
            issues.add(subject + " is a composition parent, which is fixed after create already (#8306), so it cannot declare " + key);
        }
        if (relation.isEntityStatus()) {
            issues.add(subject + " is an EntityStatus (moved by the workflow) so it cannot declare " + key);
        }
        if (!isBlank(relation.getCalculatedActionOnUpdate())) {
            issues.add(subject + " declares both " + key + " and calculatedActionOnUpdate - the update action recomputes the"
                    + " value on every update, so it cannot also be fixed; keep one");
        }
    }

    /**
     * {@code readOnly: true} on a relation (dirigible #8662): a to-one only the system sets - a
     * storno's link to the order it reverses. It needs a single FK no user picks anyway on some other
     * ground: a plain {@code manyToOne}/{@code oneToOne} that is not an EntityStatus (moved by its
     * workflow), not a composition parent (set by the master's detail panel), not the
     * personal/partner/owner relation (filled from the caller), not computed by a calculated action,
     * and not fixed by {@code fixedAfterCreate}/{@code fixedWhenReferenced}, which only make sense for
     * a value a user picks. It is not {@code required} either (#8751) unless the entity is
     * {@code systemWritten}: a NOT NULL FK no user create can fill fails every user create.
     *
     * @param entity the entity declaring the relation
     * @param relation the relation
     * @param issues the issue list to add to
     */
    private static void validateReadOnlyRelation(EntityIntent entity, RelationIntent relation, List<String> issues) {
        String subject = "entity [" + entity.getName() + "] relation [" + relation.getName() + "]";
        boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
        if (!toOne) {
            issues.add(subject + " declares readOnly but only a manyToOne/oneToOne relation has an FK the system sets");
            return;
        }
        List<String> conflicting = new ArrayList<>();
        if (relation.isEntityStatus()) {
            conflicting.add("function: EntityStatus");
        }
        if (relation.isComposition()) {
            conflicting.add("composition");
        }
        if (relation.isPersonal() || relation.isPersonalReadOnly()) {
            conflicting.add("personal");
        }
        if (relation.isPartner()) {
            conflicting.add("partner");
        }
        if (relation.isOwner()) {
            conflicting.add("owner");
        }
        if (relation.isCalculated()) {
            conflicting.add("calculatedAction");
        }
        if (relation.isFixedAfterCreate()) {
            conflicting.add("fixedAfterCreate");
        }
        if (relation.isFixedWhenReferenced()) {
            conflicting.add("fixedWhenReferenced");
        }
        if (!conflicting.isEmpty()) {
            issues.add(subject + " declares readOnly (only the system sets it) beside " + String.join(", ", conflicting)
                    + ", which describe a value the platform or a user chooses - keep readOnly or drop it");
        }
        if (relation.isRequired() && !entity.isSystemWritten()) {
            // #8751: a NOT NULL FK no user create can fill - the forms render no picker and the
            // controllers drop a sent value - so every create through the form or REST would fail on
            // the constraint. Only an entity whose rows the system alone creates may carry it.
            issues.add(subject + " declares both required and readOnly - the column is NOT NULL but no user create can set it, so"
                    + " every create through the form or REST would fail; drop required, or declare the entity systemWritten: true"
                    + " if only the system (a create-from, a delegate, a reaction) creates its rows");
        }
    }

    /**
     * {@code fixedAfterCreate: true} on a field (dirigible #8363) - the field twin of the relation's
     * key - fixes a value the caller sets on create. It is refused where no caller writes the field at
     * all (the primary key, a generated, uuid, numbered or status-stamped field, a {@code readOnly} or
     * derived one, an aggregate) and where an unchanged Edit form would not send back the stored value:
     * a {@code dependsOn} field (rewritten when its relation is re-picked), a {@code timestamp} (the
     * datetime input holds a local wall clock to the minute, so seconds, milliseconds and a
     * daylight-saving fold do not survive the round trip) and a translatable string of a
     * {@code multilingual} entity (the read overlay hands back a translation, not the base column). A
     * create-time default ({@code calculatedActionOnCreate}, #6696) stays caller-editable and may be
     * fixed. {@code fixedWhenReferenced: true} (dirigible #8194) fixes the value once another record
     * references this one; the controllers compare the payload with the stored row the same way, so it
     * is refused in the same places - a calculated field above all, which no user update changes.
     *
     * @param entity the entity declaring the field
     * @param field the field
     * @param key the key being validated, {@code fixedAfterCreate} or {@code fixedWhenReferenced}
     * @param issues the issue list to add to
     */
    private static void validateFixedField(EntityIntent entity, FieldIntent field, String key, List<String> issues) {
        String subject = "entity [" + entity.getName() + "] field [" + field.getName() + "] declares " + key + " but ";
        String type = field.getType() == null ? "string"
                : field.getType()
                       .toLowerCase(Locale.ROOT);
        if (field.isPrimaryKey() || field.isGenerated()) {
            issues.add(subject + "the platform assigns a primary key or a generated field - no caller sets it");
        }
        if ("uuid".equals(type)) {
            issues.add(subject + "a uuid is assigned by the platform - no caller sets it");
        }
        if (field.getNumber() != null) {
            issues.add(subject + "a number: field is stamped by the platform - no caller sets it");
        }
        if (field.getStampOn() != null) {
            issues.add(subject + "a stampOn: field is stamped on a status move - no caller sets it");
        }
        if (field.isReadOnly()) {
            issues.add(subject + "a readOnly field is never written by a caller already");
        }
        if (!isBlank(field.getCalculatedOnCreate()) || !isBlank(field.getCalculatedOnUpdate())
                || !isBlank(field.getCalculatedActionOnUpdate())) {
            issues.add(subject + "a calculatedOnCreate, calculatedOnUpdate or calculatedActionOnUpdate field is derived"
                    + " (read-only on the New form too) - only calculatedActionOnCreate, a create-time default, may be fixed");
        }
        if (field.isAggregate()) {
            issues.add(subject + "an aggregate is a derived total - no caller sets it");
        }
        if (field.getDependsOn() != null) {
            issues.add(subject + "a dependsOn field is rewritten by the form whenever its relation is re-picked");
        }
        if (field.getFollows() != null) {
            issues.add(subject + "a follows field is rewritten by the form whenever one of its inputs changes");
        }
        if ("timestamp".equals(type)) {
            issues.add(subject + "a timestamp does not survive the form round trip (the input holds a local time to the minute),"
                    + " so an unchanged edit would be refused - a key is not a moment; use a string, a date or a number");
        }
        if (entity.isMultilingual() && field.hasLanguageColumn()) {
            issues.add(subject + "it is translatable in a multilingual entity (a reader gets a translation back, not the stored value)"
                    + " - add translatable: false, as any key should");
        }
    }

    /**
     * A composition's {@code whenMasterDeleted: cascade | refuse} says what a DELETE of the MASTER does
     * to the children the relation owns (dirigible #7100). Omitted means {@code cascade}: the master's
     * repository deletes them with it, in the same transaction and through their own repository, so the
     * roll-ups over the child relinquish what they counted. {@code refuse} rejects the master's delete
     * while any child exists. Anything else is an issue, as is the key on a relation that is not a
     * composition - only an owning edge has children whose fate a delete could decide.
     *
     * @param entity the entity declaring the relation
     * @param relation the relation
     * @param issues the issue list to add to
     */
    private static void validateWhenMasterDeleted(EntityIntent entity, RelationIntent relation, List<String> issues) {
        String whenMasterDeleted = relation.getWhenMasterDeleted();
        if (whenMasterDeleted == null) {
            return;
        }
        String subject = "entity [" + entity.getName() + "] relation [" + relation.getName() + "]";
        String value = whenMasterDeleted.trim();
        if (!"cascade".equals(value) && !"refuse".equals(value)) {
            issues.add(subject + " whenMasterDeleted [" + whenMasterDeleted
                    + "] must be `cascade` (delete the children with the master - the default) or `refuse` (reject the master's delete while children exist)");
            return;
        }
        if (!relation.isComposition()) {
            issues.add(subject
                    + " declares whenMasterDeleted but only a composition owns children whose fate a delete of the master decides - add composition: true, or drop the key");
            return;
        }
        // Only the entity's FIRST composition carries the ownership edge into the model - every later one
        // is emitted as a plain association, so the key would ask for a cascade nothing would run.
        for (RelationIntent candidate : entity.getRelations()) {
            if (candidate.isComposition()) {
                if (candidate != relation) {
                    issues.add(subject + " declares whenMasterDeleted but the entity's owning composition is [" + candidate.getName()
                            + "] - only the first composition is the ownership edge, so declare it there");
                }
                return;
            }
        }
    }

    /** The values {@code whenTargetDeleted} accepts. */
    private static final Set<String> TARGET_DELETE_RULES = Set.of("restrict", "nullify", "cascade", "keep");

    /**
     * {@code whenTargetDeleted} on a to-one association = what a DELETE of the TARGET does to the
     * records still pointing at it (#7547): {@code restrict} refuses it (the default, also when the key
     * is absent), {@code nullify} clears their foreign key, {@code cascade} deletes them with it.
     * Same-model or cross-model alike - the referencing repository contributes the rule the target's
     * delete applies. Valid only on a manyToOne/oneToOne that is NOT a composition - composition
     * already answers "what happens to my children when I, the master, am deleted" through
     * {@link #validateWhenMasterDeleted}, and this key is the opposite direction: what happens to ME
     * when the entity I POINT AT is deleted. {@code nullify} needs a column that may be empty, so it is
     * refused on a required relation. {@code keep} (#7634) leaves the reference in place - a historical
     * link that outlives its target by design, such as a journal entry's link to the payment it booked,
     * which the entry's red storno still follows after the payment is deleted. It is refused on a
     * same-model relation, whose column is a database foreign key that refuses the delete itself.
     *
     * @param entity the entity declaring the relation
     * @param relation the relation
     * @param issues the issue list to add to
     */
    private static void validateWhenTargetDeleted(EntityIntent entity, RelationIntent relation, List<String> issues) {
        String whenTargetDeleted = relation.getWhenTargetDeleted();
        if (whenTargetDeleted == null) {
            return;
        }
        String subject = "entity [" + entity.getName() + "] relation [" + relation.getName() + "]";
        String value = whenTargetDeleted.trim();
        if (!TARGET_DELETE_RULES.contains(value)) {
            issues.add(subject + " whenTargetDeleted [" + whenTargetDeleted
                    + "] must be `restrict` (refuse the target's delete while this relation references it, the default), `nullify`"
                    + " (clear this relation), `cascade` (delete this record with it) or `keep` (leave it pointing at the deleted record)");
            return;
        }
        if (!"manyToOne".equals(relation.getKind()) && !"oneToOne".equals(relation.getKind())) {
            issues.add(subject + " declares whenTargetDeleted but only a manyToOne/oneToOne association points at a target whose"
                    + " delete this could restrict");
            return;
        }
        if (relation.isComposition()) {
            issues.add(subject
                    + " is a composition so its master's delete is whenMasterDeleted's question, not whenTargetDeleted's - the target here is the PARENT this entity is a detail of");
            return;
        }
        if ("nullify".equals(value) && relation.isRequired()) {
            issues.add(subject + " is required, so whenTargetDeleted: nullify cannot clear it - use `restrict` or `cascade`");
        }
        if ("keep".equals(value) && !relation.isCrossModel()) {
            issues.add(subject + " declares whenTargetDeleted: keep, but a same-model relation is a database foreign key that refuses the"
                    + " target's delete itself - keep is for a cross-model (`model:`) reference");
        }
    }

    /**
     * {@code personalReadOnly: true} on a relation that does NOT declare {@code personal: true}: the
     * composition edge a child inherits its personal scope through, opting that child's personal
     * surface out of writes while the parent's own stays writable (dirigible #7340). The scope still
     * comes from the parent; the writes do not - which is what a user-authored header whose lines only
     * an engine writes needs (a leave request whose day rows a delegate charges against an
     * entitlement). Anywhere else the key would be carried nowhere, so it is refused rather than
     * silently dropped: it must sit on a composition, on the entity's FIRST one (every later
     * composition is emitted as a plain association, so nothing would read it), and on a child that
     * really does inherit a personal surface through that parent.
     *
     * @param entity the entity declaring the relation
     * @param relation the relation
     * @param byName the declared entities of this model, by name
     * @param issues the issue list to add to
     */
    private static void validateInheritedPersonalReadOnly(EntityIntent entity, RelationIntent relation,
            java.util.Map<String, EntityIntent> byName, List<String> issues) {
        if (!relation.isPersonalReadOnly() || relation.isPersonal()) {
            return;
        }
        String subject = "entity [" + entity.getName() + "] relation [" + relation.getName() + "]";
        if (!relation.isComposition()) {
            issues.add(subject + " declares personalReadOnly but neither personal: true nor composition: true - declare it alongside"
                    + " personal: true to make this entity's own personal surface see-only, or on the composition relation the entity"
                    + " inherits its personal scope through to make the inherited one see-only");
            return;
        }
        for (RelationIntent candidate : entity.getRelations()) {
            if (candidate.isComposition()) {
                if (candidate != relation) {
                    issues.add(subject + " declares personalReadOnly but the entity's owning composition is [" + candidate.getName()
                            + "] - only the first composition carries the inherited personal scope, so declare it there");
                    return;
                }
                break;
            }
        }
        if (!hasPersonalSurface(byName, byName.get(relation.getTo()), new HashSet<>())) {
            issues.add(subject + " declares personalReadOnly but its master [" + relation.getTo()
                    + "] has no personal surface to inherit - there is no personal surface here to make see-only");
        }
    }

    /**
     * {@code tree: true} declares a self-reference a tree edge (#7988): the generated repository walks
     * the submitted value's ancestors and refuses the row itself among them. Only a plain, optional
     * {@code manyToOne} onto the declaring entity is such an edge - another target has no ancestors of
     * this row to walk, a composition parent is preset rather than picked, and a required edge leaves
     * no way to create the first row, a root. {@code treeMessage} is checked beside it.
     */
    private static void validateTree(EntityIntent entity, RelationIntent relation, List<String> issues) {
        String subject = "entity [" + entity.getName() + "] relation [" + relation.getName() + "]";
        if (relation.getTreeMessage() != null && !relation.isTree()) {
            issues.add(subject
                    + " declares `treeMessage` without `tree: true` - the message is what a cycle on the tree edge is refused with");
            return;
        }
        if (relation.getTreeMessage() != null && relation.getTreeMessage()
                                                         .isBlank()) {
            issues.add(subject + " `treeMessage` is blank - remove it to keep the generated cycle message");
        }
        if (!"manyToOne".equals(relation.getKind())) {
            issues.add(subject + " declares `tree: true` but only a manyToOne self-reference is a tree edge");
        } else if (relation.isCrossModel() || !entity.getName()
                                                     .equals(relation.getTo())) {
            issues.add(subject + " declares `tree: true` but points to [" + relation.getTo() + "] - a tree edge points to its own entity ["
                    + entity.getName() + "]");
        } else if (relation.isComposition()) {
            issues.add(subject + " declares `tree: true` but is a composition parent - a tree edge is an ordinary, picked reference");
        } else if (relation.isRequired()) {
            issues.add(subject + " declares `tree: true` but is required - a tree needs roots, rows without a parent");
        }
    }

    /**
     * {@code leafOnly: true} restricts a to-one relation to leaf nodes of its target's hierarchy, so
     * the target must declare one. A same-model target is checked here; a cross-model target is
     * validated at generation against the resolved owner model (like the relation target itself).
     */
    private static void validateLeafOnly(EntityIntent entity, RelationIntent relation, java.util.Map<String, EntityIntent> byName,
            List<String> issues) {
        String subject = "entity [" + entity.getName() + "] relation [" + relation.getName() + "]";
        boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
        if (!toOne) {
            issues.add(subject + " declares leafOnly but only a manyToOne/oneToOne relation has a picker to restrict");
            return;
        }
        if (relation.isComposition()) {
            issues.add(subject + " is a composition parent (preset by the layout, never picked) so it cannot declare leafOnly");
            return;
        }
        if (!relation.isCrossModel()) {
            EntityIntent target = byName.get(relation.getTo());
            if (target != null && (target.getHierarchy() == null || target.getHierarchy()
                                                                          .isBlank())) {
                issues.add(subject + " declares leafOnly but its target [" + relation.getTo() + "] declares no hierarchy");
            }
        }
    }

    /**
     * A {@code checks} entry is one of several kinds. {@code exactlyOne} is row-level: at least two own
     * fields, no status gate (it must hold on every write); {@code compare} is row-level too - two own
     * fields and an operator. {@code itemsSumEqual}/{@code itemsMin} are document-level: the entity
     * must own a composition child (the items), the {@code over} fields must be two numeric fields OF
     * THE ITEMS entity, and a {@code status} gate (an EntityStatus seed id) is mandatory - without it
     * the check would forbid drafting the document item by item.
     */
    /**
     * A guard's {@code outcome} decides what a violation does, and each outcome needs its own companion
     * key: {@code block} (the default) throws and takes neither; {@code task} needs a boolean
     * {@code marker} field to stamp as the process's branch input; {@code reject} needs a
     * {@code setStatus} seed id and an {@code function: EntityStatus} relation to write it to. A
     * companion key belonging to another outcome is an authoring mistake, not something to ignore
     * silently - the write would appear guarded and do nothing.
     */
    private static void validateGuardOutcome(EntityIntent entity, CheckIntent check, String subject, List<String> issues) {
        String outcome = check.getOutcome() == null || check.getOutcome()
                                                            .isBlank() ? "block"
                                                                    : check.getOutcome()
                                                                           .trim()
                                                                           .toLowerCase(java.util.Locale.ROOT);
        if (!"block".equals(outcome) && !"task".equals(outcome) && !"reject".equals(outcome)) {
            issues.add(subject + " has unknown `outcome` [" + check.getOutcome() + "] - expected block, task or reject");
            return;
        }
        if (!"task".equals(outcome) && check.getMarker() != null) {
            issues.add(subject + " declares `marker` but its outcome is [" + outcome + "] - marker applies to outcome: task");
        }
        if (!"reject".equals(outcome) && check.getSetStatus() != null) {
            issues.add(subject + " declares `setStatus` but its outcome is [" + outcome + "] - setStatus applies to outcome: reject");
        }
        if ("task".equals(outcome)) {
            if (check.getMarker() == null || check.getMarker()
                                                  .isBlank()) {
                issues.add(subject + " with `outcome: task` requires `marker`: a boolean field of this entity to stamp");
                return;
            }
            FieldIntent marker = fieldByName(entity, check.getMarker());
            if (marker == null) {
                issues.add(subject + " marker [" + check.getMarker() + "] does not name a field of [" + entity.getName() + "]");
            } else if (!"boolean".equalsIgnoreCase(marker.getType())) {
                issues.add(subject + " marker [" + check.getMarker() + "] must be a boolean field, not [" + marker.getType() + "]");
            }
        }
        if ("reject".equals(outcome)) {
            if (check.getSetStatus() == null) {
                issues.add(subject + " with `outcome: reject` requires `setStatus`: the EntityStatus seed id to force");
                return;
            }
            boolean hasStatus = entity.getRelations()
                                      .stream()
                                      .anyMatch(r -> "EntityStatus".equalsIgnoreCase(r.getFunction()));
            if (!hasStatus) {
                issues.add(subject + " with `outcome: reject` requires a `function: EntityStatus` relation on [" + entity.getName()
                        + "] to write the status to");
            }
        }
    }

    /**
     * A {@code requiredWhen} check: a value that is required only under a condition - the rule a plain
     * {@code required} cannot express, because the value is needed for one way of handling the record
     * and meaningless for the others (an e-mailed invoice needs the customer's address; a printed one
     * does not).
     *
     * <p>
     * The value is the record's own field or a one-hop {@code Relation.field} over a to-one, walked
     * with the same resolver every other path in the DSL uses - so a cross-model target reads too, and
     * a path walking on past one is refused there. The condition is closed to the equality comparisons
     * every other {@code when} guard takes, over the record's own properties or - like the value - a
     * one-hop {@code Relation.property} (issue #7495: which of a customer's identifiers an invoice
     * needs depends on the CUSTOMER's kind): a condition the generator cannot compile would leave the
     * value required unconditionally, which is a {@code required} nobody authored. The {@code status}
     * gate is optional here, unlike on the document-level kinds - a rule about the row can hold from
     * the first save, and a rule about the moment the value is finally needed (the transition that
     * sends the document) names the status it is needed at.
     */
    private static void validateRequiredWhen(EntityIntent entity, CheckIntent check, java.util.Map<String, EntityIntent> byName,
            java.util.List<EntityIntent> entities, String subject, List<String> issues) {
        if (check.getField() == null || check.getField()
                                             .isBlank()) {
            issues.add(subject + " requires `field`: the value that must be present - a field of [" + entity.getName()
                    + "] or a one-hop `Relation.field`");
        } else {
            ResolvePathSupport.Path path = ResolvePathSupport.walker(entity, byName, java.util.Map.of(), null)
                                                             .resolve(check.getField());
            if (!path.resolved()) {
                issues.add(subject + " field " + path.failure());
            }
        }
        boolean anyItem = check.getWhenAnyItem() != null;
        if (anyItem) {
            validateRequiredWhenAnyItem(entity, check, byName, entities, subject, issues);
        }
        if (check.getWhen() == null && !anyItem) {
            issues.add(subject + " requires `when`: the condition under which the value is required, e.g. `when: \"SentMethod == 1\"`"
                    + " - or `whenAnyItem`, a condition over the document's lines");
        } else if (check.getWhen() != null) {
            List<String> terms = CheckSupport.terms(check.getWhen());
            if (terms.isEmpty()) {
                issues.add(subject + " when must not be an empty list");
            }
            for (String term : terms) {
                // A bare property keeps the record-local check (and its case-insensitive lookup), so a
                // condition naming no hop is accepted exactly as before; a path is walked like the value.
                CheckSupport.Comparison comparison = CheckSupport.parse(term);
                if (comparison != null && ResolvePathSupport.isPath(comparison.property())) {
                    validateForbidWhenTerm(entity, byName, term, subject, issues);
                } else {
                    validateGuardTerm(entity, byName, term, subject, issues);
                }
            }
        }
        if (check.getStatus() != null && entityStatusRelationOf(entity) == null) {
            issues.add(subject + " carries a `status` gate but [" + entity.getName()
                    + "] declares no `function: EntityStatus` relation to read it from");
        }
    }

    /**
     * The {@code whenAnyItem} half of a {@code requiredWhen} (issue #7560): a header value required
     * when ANY line satisfies a condition - the legal ground a zero-rated line calls for (ЗДДС чл.
     * 114).
     *
     * <p>
     * Refused where it could only be inert or wrong: an entity owning no items (nothing to read the
     * lines of); no {@code status} gate (the lines are read where the document is persisted, so an
     * ungated rule would have to read them on every REST write, where the generated controllers read
     * only the row - and a draft assembled line by line would be refused mid-way); a term naming a hop
     * (a line condition reads the line itself); a property the items entity does not declare; a type an
     * equality is not exact on; a literal that is not a value of that type.
     */
    private static void validateRequiredWhenAnyItem(EntityIntent entity, CheckIntent check, java.util.Map<String, EntityIntent> byName,
            java.util.List<EntityIntent> entities, String subject, List<String> issues) {
        EntityIntent items = compositionChildOf(entity, entities);
        if (items == null) {
            issues.add(subject + " whenAnyItem requires the entity to own a composition child (the document's items)");
            return;
        }
        if (check.getStatus() == null || check.getStatus() <= 0) {
            issues.add(subject + " whenAnyItem requires a `status` gate (an EntityStatus seed id) - the lines are read where the"
                    + " document is persisted carrying it, not on every user write");
        }
        List<String> terms = CheckSupport.terms(check.getWhenAnyItem());
        if (terms.isEmpty()) {
            issues.add(subject + " whenAnyItem must not be an empty list");
        }
        for (String term : terms) {
            CheckSupport.Comparison comparison = CheckSupport.parse(term);
            if (comparison == null) {
                issues.add(subject + " whenAnyItem [" + term + "] must be `<Property> ==|!= <literal>` - a number, a quoted string or a"
                        + " bare word, read off each line");
                continue;
            }
            if (ResolvePathSupport.isPath(comparison.property())) {
                issues.add(subject + " whenAnyItem [" + term + "] walks a relation - a line condition reads the line itself; put the"
                        + " value on the line");
                continue;
            }
            FieldIntent field = CheckSupport.field(items, comparison.property());
            RelationIntent relation = field == null ? CheckSupport.toOne(items, comparison.property()) : null;
            if (field == null && relation == null) {
                issues.add(subject + " whenAnyItem [" + term + "] reads [" + comparison.property()
                        + "], which is not a field or to-one relation of the items entity [" + items.getName() + "]");
                continue;
            }
            if (CheckSupport.isNullTest(comparison)) {
                continue;
            }
            String type = CheckSupport.guardType(field != null ? field.getType() : CheckSupport.relationKeyType(relation, byName));
            if (!CheckSupport.GUARD_TYPES.contains(type) && !CheckSupport.DECIMAL_TYPES.contains(type)) {
                issues.add(subject + " whenAnyItem [" + term + "] compares [" + comparison.property() + "], a [" + type
                        + "] - a line condition compares a string, a number, a boolean or a to-one");
                continue;
            }
            String literalType = CheckSupport.DECIMAL_TYPES.contains(type) ? "decimal" : relation != null ? "long" : type;
            if (CheckSupport.javaLiteral(literalType, comparison.literal()) == null) {
                issues.add(subject + " whenAnyItem [" + term + "] compares [" + comparison.property() + "], a [" + type + "], with ["
                        + comparison.literal() + "], which is not a value of that type");
            }
        }
    }

    /**
     * One comparison of a typed {@code when} guard - a {@code requiredWhen} condition or the
     * {@code event.when} of the declarative glue axis: the property must be the record's own (the
     * condition is read off the row, nothing is loaded to evaluate it) and the literal must be a value
     * of that property's type. Both refusals are about a guard that would otherwise be silently
     * always-false - a boxed comparison across types never holds - which switches the rule off while
     * looking authored.
     *
     * <p>
     * The property is looked up through {@link CheckSupport}, i.e. exactly as the renderer of the same
     * guard looks it up ({@link CheckSupport#condition}), so a guard the generator compiles cannot be
     * refused here and a guard refused here cannot compile there.
     *
     * @param entity the entity the guard is read off, or {@code null} when the binding did not resolve
     *        (the grammar is still held to, the property cannot be)
     */
    private static void validateGuardTerm(EntityIntent entity, java.util.Map<String, EntityIntent> byName, String term, String subject,
            List<String> issues) {
        CheckSupport.Comparison comparison = CheckSupport.parse(term);
        if (comparison == null) {
            issues.add(subject + " when [" + term + "] must be `<Property> ==|!= <literal>` - a number, a status name, a quoted"
                    + " string or a bare word");
            return;
        }
        if (entity == null) {
            return;
        }
        FieldIntent field = CheckSupport.field(entity, comparison.property());
        RelationIntent relation = field == null ? CheckSupport.toOne(entity, comparison.property()) : null;
        if (field == null && relation == null) {
            issues.add(subject + " when [" + term + "] guards [" + comparison.property() + "], which is not a field or to-one relation of ["
                    + entity.getName() + "] - the condition is read off the record itself");
            return;
        }
        // Normalised before anything looks at it: a field without a `type:` is a string here as it is
        // everywhere else in the parser, and `Integer` is the `integer` the rest of the DSL accepts.
        // The raw value also must not reach GUARD_TYPES.contains, which throws on a null.
        String declared = field != null ? field.getType() : CheckSupport.relationKeyType(relation, byName);
        String type = CheckSupport.guardType(declared);
        if (field != null && !CheckSupport.GUARD_TYPES.contains(type)) {
            issues.add(subject + " when [" + term + "] compares [" + comparison.property() + "], which is a [" + declared
                    + "] field - a condition compares a string, an integer or a boolean, the types an equality is exact on");
            return;
        }
        if (CheckSupport.javaLiteral(type, comparison.literal()) == null) {
            issues.add(subject + " when [" + term + "] compares [" + comparison.property() + "], a [" + type + "], with ["
                    + comparison.literal() + "], which is not a value of that type");
        }
    }

    /**
     * A {@code forbidWhen} check: the reject-twin of {@code requiredWhen} (dirigible #7275). It rejects
     * the write while its condition holds, carrying no {@code field}/value - only the condition and the
     * message. A {@code when} term may name a one-hop {@code Relation.field}, as a
     * {@code requiredWhen}'s may, so a composition child can refuse a write based on its parent's state
     * (a payment allocation cannot be added to an already PAID invoice). The {@code status} gate is
     * optional and routes enforcement exactly as {@code requiredWhen}'s does: without one, every user
     * write; with one, the repository at that status.
     */
    private static void validateForbidWhen(EntityIntent entity, CheckIntent check, java.util.Map<String, EntityIntent> byName,
            String subject, List<String> issues) {
        if (check.getField() != null && !check.getField()
                                              .isBlank()) {
            issues.add(subject + " carries a `field` - a forbidWhen rejects a write on its condition alone and reads no value");
        }
        if (check.getMessage() == null || check.getMessage()
                                               .isBlank()) {
            issues.add(subject + " requires `message`: the reason the write is refused, shown to the user");
        }
        if (check.getWhen() == null) {
            issues.add(subject + " requires `when`: the condition under which the write is refused, e.g."
                    + " `when: \"SalesInvoice.Status == PAID\"`");
        } else {
            List<String> terms = CheckSupport.terms(check.getWhen());
            if (terms.isEmpty()) {
                issues.add(subject + " when must not be an empty list");
            }
            for (String term : terms) {
                validateForbidWhenTerm(entity, byName, term, subject, issues);
            }
        }
        if (check.getStatus() != null && entityStatusRelationOf(entity) == null) {
            issues.add(subject + " carries a `status` gate but [" + entity.getName()
                    + "] declares no `function: EntityStatus` relation to read it from");
        }
    }

    /**
     * One comparison of a {@code forbidWhen} condition, or a one-hop term of a {@code requiredWhen}'s:
     * the property is the record's own field / to-one OR a one-hop {@code Relation.field}, walked with
     * the same resolver every other path uses (a cross-model to-one may be the last hop). The literal
     * must be a value of the compared type - a to-one is compared by its foreign key, an integer, so a
     * status name has been resolved to its seed id by now; a comparison the generator could not compile
     * would switch the rule off while looking authored, the silent failure this module refuses
     * everywhere.
     */
    private static void validateForbidWhenTerm(EntityIntent entity, java.util.Map<String, EntityIntent> byName, String term, String subject,
            List<String> issues) {
        CheckSupport.Comparison comparison = CheckSupport.parse(term);
        if (comparison == null) {
            issues.add(subject + " when [" + term + "] must be `<Property> ==|!= <literal>` or `<Relation>.<field> ==|!= <literal>`"
                    + " - a number, a status name, a quoted string, a bare word or null");
            return;
        }
        ResolvePathSupport.Path path = ResolvePathSupport.walker(entity, byName, java.util.Map.of(), null)
                                                         .resolve(comparison.property());
        if (!path.resolved()) {
            issues.add(subject + " when " + path.failure());
            return;
        }
        if (CheckSupport.isNullTest(comparison)) {
            return; // `<property> ==|!= null` - whether it is set at all, meaningful for any type (#7555)
        }
        String terminal = path.terminalType();
        if (terminal == null) {
            return; // a cross-model terminal's type is not known here - trusted, as a cross-model value is
        }
        // A to-one terminal is compared by its foreign key, an integer (a status id); a field terminal by
        // its own declared type, normalised the same way the record-local guard is
        // (CheckSupport.guardType).
        String declared = ResolvePathSupport.RELATION_TERMINAL.equals(terminal) ? "integer" : terminal;
        String type = CheckSupport.guardType(declared);
        if (!CheckSupport.GUARD_TYPES.contains(type)) {
            issues.add(subject + " when [" + term + "] compares [" + comparison.property() + "], a [" + declared
                    + "] - a condition compares a string, an integer or a boolean, the types an equality is exact on");
            return;
        }
        if (CheckSupport.javaLiteral(type, comparison.literal()) == null) {
            issues.add(subject + " when [" + term + "] compares [" + comparison.property() + "], a [" + type + "], with ["
                    + comparison.literal() + "], which is not a value of that type");
        }
    }

    /**
     * Validate a roll-up's row filter and its capacity-guard gate (issue #7542).
     *
     * <p>
     * {@code where:} says WHICH of the child's rows the roll-up counts at all - without it a cancelled
     * or voided document keeps consuming the parent's capacity for ever and its replacement can never
     * be issued. {@code guardAt:} says WHEN the capacity guard runs: a row carrying its own typed
     * amount is guarded on every write, but one whose amount is a DOCUMENT TOTAL is recomputed from its
     * lines after the header is written, so an ungated guard only ever sees the 0 the header was
     * created with.
     *
     * <p>
     * Both are refused on a CROSS-MODEL child: its rows are written by the owner's repository, which is
     * also where its capacity guard would have to be emitted, so a filter or a gate declared here would
     * narrow nothing and gate nothing - the same reason {@code capacity:} itself is refused on that
     * direction.
     *
     * <p>
     * The operator set is deliberately narrower than a schedule's: only {@code eq} / {@code ne}. The
     * filter is applied twice - to the asynchronous recompute, as a query, and to the synchronous
     * guard, where the row being written has to be tested IN JAVA before its amount is added to the sum
     * - and an exact equality is the only comparison whose two renderings cannot disagree. It is also
     * all the motivating case needs (exclude the statuses that no longer count).
     *
     * <p>
     * A {@code null} value is the presence test (#7984), as in every other {@code where:}: {@code eq}
     * keeps the rows whose property is empty, {@code ne} the rows where it is set - "not a reversal",
     * "not reversed yet". Under three-valued logic no other comparison can say it.
     */
    private static void validateRollupMembershipAndTiming(RollupIntent rollup, String name, Map<String, EntityIntent> byName,
            List<String> issues) {
        boolean hasWhere = rollup.getWhere() != null && !rollup.getWhere()
                                                               .isEmpty();
        boolean hasGuardAt = rollup.getGuardAt() != null && !rollup.getGuardAt()
                                                                   .isBlank();
        if (!hasWhere && !hasGuardAt) {
            return;
        }
        if (rollup.isCrossModelChild()) {
            issues.add("rollup [" + name + "] counts a cross-model child [" + rollup.getModel() + ":" + rollup.getEntity()
                    + "], so where / guardAt are not supported - the rows are written by the owner's repository, which is where"
                    + " the filter and the capacity guard would have to be emitted; declare them in the model that owns the child");
            return;
        }
        EntityIntent child = byName.get(rollup.getEntity());
        if (hasWhere) {
            for (ScheduleConditionIntent condition : rollup.getWhere()) {
                if (condition.getField() == null || condition.getField()
                                                             .isBlank()) {
                    issues.add("rollup [" + name + "] has a where-condition with no field");
                    continue;
                }
                String op = condition.getOp();
                if (!"eq".equals(op) && !"ne".equals(op)) {
                    issues.add("rollup [" + name + "] where-condition uses operator [" + op
                            + "] (supported: eq/ne) - the filter is applied both as a query and, for the row being written, as a Java"
                            + " comparison, and an exact equality is the only one whose two renderings cannot disagree");
                }
                if (child != null && !hasPropertyIgnoreCase(child, condition.getField())
                        && rollupChildField(child, condition.getField()) == null) {
                    issues.add("rollup [" + name + "] where-condition reads [" + condition.getField()
                            + "], which is not a field or to-one relation of [" + rollup.getEntity() + "]");
                }
                validateWhereStatusValue(condition, child, "rollup [" + name + "]", issues);
            }
        }
        if (hasGuardAt) {
            if (rollup.getCapacity() == null || rollup.getCapacity()
                                                      .isBlank()) {
                issues.add("rollup [" + name + "] declares guardAt [" + rollup.getGuardAt()
                        + "] with no capacity - guardAt names the status the CAPACITY guard is enforced at, so there is nothing to gate");
            }
            if (child != null && entityStatusRelationOf(child) == null) {
                issues.add("rollup [" + name + "] declares guardAt [" + rollup.getGuardAt() + "], but [" + rollup.getEntity()
                        + "] declares no function: EntityStatus relation to read the gate from");
            }
            if (!isIntegerLiteral(rollup.getGuardAt())) {
                issues.add("rollup [" + name + "] guardAt [" + rollup.getGuardAt() + "] is not a status - name the seeded status of ["
                        + rollup.getEntity() + "] (resolved to its id at parse) or give the numeric seed id");
            }
        }
    }

    /** The entity's {@code function: EntityStatus} relation, or {@code null}. */
    private static RelationIntent entityStatusRelationOf(EntityIntent entity) {
        if (entity.getRelations() != null) {
            for (RelationIntent relation : entity.getRelations()) {
                if (relation.isEntityStatus()) {
                    return relation;
                }
            }
        }
        return null;
    }

    /**
     * Validate {@code enforce:} (issue #7904): it switches the capacity guard, so it needs a
     * {@code capacity:}; {@code enforce: false} leaves no guard for {@code guardAt:} to gate or
     * {@code message:} to word; and it needs a LOCAL parent, because the balance follows an edit of the
     * capacity in the parent's own repository, which a cross-model parent's owner generates.
     */
    private static void validateRollupEnforce(RollupIntent rollup, String name, Map<String, EntityIntent> byName, List<String> issues) {
        if (rollup.getEnforce() == null) {
            return;
        }
        if (isBlank(rollup.getCapacity())) {
            issues.add("rollup [" + name + "] declares enforce [" + rollup.getEnforce()
                    + "] with no capacity - enforce switches the CAPACITY guard, so there is nothing to switch");
            return;
        }
        if (rollup.isEnforced()) {
            return;
        }
        if (!isBlank(rollup.getGuardAt()) || !isBlank(rollup.getMessage())) {
            issues.add("rollup [" + name + "] declares enforce: false with guardAt / message - both belong to the capacity guard,"
                    + " which enforce: false does not emit");
        }
        EntityIntent child = rollup.isCrossModelChild() ? null : byName.get(rollup.getEntity());
        RelationIntent via = child == null ? null : toOneRelationByName(child, rollup.getVia());
        if (via != null && !isBlank(via.getModel())) {
            issues.add("rollup [" + name + "] declares enforce: false on a cross-model parent [" + via.getModel() + ":" + via.getTo()
                    + "] - the balance follows an edit of the capacity in the parent's own repository, which the owner model generates");
        }
    }

    private static void validateCheck(EntityIntent entity, CheckIntent check, java.util.Map<String, EntityIntent> byName,
            java.util.List<EntityIntent> entities, List<org.eclipse.dirigible.components.intent.model.AggregateIntent> aggregates,
            Set<String> usesAliases, List<String> issues) {
        String subject = "entity [" + entity.getName() + "] check [" + (check.getKind() == null ? "?" : check.getKind()) + "]";
        String kind = check.getKind();
        validateVerbs(check, subject, issues);
        // A message may name the record's values (#8665): each {field} / {Relation.field} must resolve.
        for (String placeholder : CheckMessageParams.placeholders(check.getMessage())) {
            String failure = CheckMessageParams.failure(entity, byName, placeholder);
            if (failure != null) {
                issues.add(subject + " message names " + failure);
            }
        }
        if ("duplicate".equals(kind)) {
            validateDuplicateCheck(entity, check, subject, issues);
            return;
        }
        if (check.getAmong() != null) {
            issues.add(subject + " carries `among` - only a duplicate check with a `status` gate counts the statuses of other rows");
        }
        if (check.getExcept() != null) {
            issues.add(subject + " carries `except` - only a duplicate check leaves values out of its comparison");
        }
        if ("itemsCompare".equals(kind)) {
            validateItemsCompareCheck(entity, check, entities, subject, issues);
            return;
        }
        if ("guard".equals(kind)) {
            // An aggregate guard names an aggregates: entry whose `of` is THIS entity (v1: the guarded
            // entity is the aggregate source, so the sum is recomputed race-free from the local store).
            if (check.getAggregate() == null || check.getAggregate()
                                                     .isBlank()) {
                issues.add(subject + " requires `aggregate`: the name of an aggregates: entry over this entity");
                return;
            }
            org.eclipse.dirigible.components.intent.model.AggregateIntent agg = null;
            if (aggregates != null) {
                for (org.eclipse.dirigible.components.intent.model.AggregateIntent a : aggregates) {
                    if (check.getAggregate()
                             .equals(a.getName())) {
                        agg = a;
                        break;
                    }
                }
            }
            if (agg == null) {
                issues.add(subject + " references unknown aggregate [" + check.getAggregate() + "]");
                return;
            }
            if (!entity.getName()
                       .equals(agg.getOf())) {
                issues.add(subject + " aggregate [" + check.getAggregate() + "] is over [" + agg.getOf()
                        + "], not this entity - v1 supports only a guard on the aggregate's own source entity");
            }
            if (agg.getSum() == null || agg.getSum()
                                           .isBlank()) {
                issues.add(subject + " aggregate [" + check.getAggregate() + "] must be a `sum` aggregate to guard");
            }
            validateGuardOutcome(entity, check, subject, issues);
            return;
        }
        if ("requiredWhen".equals(kind)) {
            validateRequiredWhen(entity, check, byName, entities, subject, issues);
            return;
        }
        if ("forbidWhen".equals(kind)) {
            validateForbidWhen(entity, check, byName, subject, issues);
            return;
        }
        if ("exactlyOne".equals(kind)) {
            if (check.getFields() == null || check.getFields()
                                                  .size() < 2) {
                issues.add(subject + " requires `fields`: at least two of the entity's own fields");
                return;
            }
            if (check.getStatus() != null) {
                issues.add(subject + " is row-level and cannot carry a `status` gate - it must hold on every write");
            }
            for (String field : check.getFields()) {
                if (fieldByName(entity, field) == null) {
                    issues.add(subject + " field [" + field + "] is not a field of [" + entity.getName() + "]");
                }
            }
            return;
        }
        if ("compare".equals(kind)) {
            validateCompareCheck(entity, check, byName, subject, issues);
            return;
        }
        if ("agree".equals(kind)) {
            validateAgreeCheck(entity, check, byName, subject, issues);
            return;
        }
        if ("exists".equals(kind) || "notExists".equals(kind)) {
            validateExistsCheck(entity, check, byName, usesAliases, subject, issues);
            return;
        }
        if ("itemsSumEqual".equals(kind) || "itemsMin".equals(kind)) {
            EntityIntent items = compositionChildOf(entity, entities);
            if (items == null) {
                issues.add(subject + " requires the entity to own a composition child (the document's items)");
                return;
            }
            if (check.getStatus() == null || check.getStatus() <= 0) {
                issues.add(subject + " requires a `status` gate (an EntityStatus seed id) - without one the check would"
                        + " forbid drafting the document item by item");
            }
            boolean hasStatus = false;
            if (entity.getRelations() != null) {
                for (RelationIntent relation : entity.getRelations()) {
                    if (relation.isEntityStatus()) {
                        hasStatus = true;
                        break;
                    }
                }
            }
            if (!hasStatus) {
                issues.add(subject + " requires the entity to declare a `function: EntityStatus` relation for the gate");
            }
            if ("itemsSumEqual".equals(kind)) {
                if (check.getOver() == null || check.getOver()
                                                    .size() != 2) {
                    issues.add(subject + " requires `over`: exactly two numeric fields of the items entity");
                } else {
                    for (String field : check.getOver()) {
                        FieldIntent itemsField = fieldByName(items, field);
                        if (itemsField == null) {
                            issues.add(subject + " over [" + field + "] is not a field of the items entity [" + items.getName() + "]");
                        }
                    }
                }
            } else if (check.getCount() == null || check.getCount() < 1) {
                issues.add(subject + " requires `count`: the minimum number of items (>= 1)");
            }
            return;
        }
        issues.add(subject + " has unknown kind - expected exactlyOne, compare, agree, requiredWhen, forbidWhen, exists, notExists, guard,"
                + " itemsSumEqual, itemsMin, duplicate or itemsCompare");
    }

    /** The verbs a {@code forbidWhen} scope may name (#7710). */
    private static final Set<String> FORBID_WHEN_VERBS = Set.of("create", "update", "delete");

    /**
     * {@code verbs:} (#7710) scopes a {@code forbidWhen} to the writes it is about - omitted, it covers
     * create, update and delete (#7372). Refused, each because the declaration would not mean what it
     * says: a scope on any other kind (only forbidWhen reaches the delete verb at all), an empty scope
     * (a rule that refuses nothing), an unknown verb, a scope on a warning (a warning never reaches the
     * delete verb, so it has nothing to narrow), and {@code create} without {@code update} or the other
     * way round - the generated controllers, the process write-back and the repository read one check
     * on both, so the pair is one scope.
     */
    private static void validateVerbs(CheckIntent check, String subject, List<String> issues) {
        List<String> verbs = check.getVerbs();
        if (verbs == null) {
            return;
        }
        boolean exists = "exists".equals(check.getKind());
        if (!"forbidWhen".equals(check.getKind()) && !exists) {
            issues.add(subject + " carries `verbs` - only a forbidWhen is scoped by verb; every other check is about the values a"
                    + " create or update carries");
            return;
        }
        if (exists && verbs.contains("delete")) {
            issues.add(subject + " names delete in `verbs` - an exists check reads the values a create or update carries, and a"
                    + " delete carries none");
        }
        if (verbs.isEmpty()) {
            issues.add(subject + " has an empty `verbs` - a forbidWhen that covers no verb refuses nothing; drop the rule, or"
                    + " name create, update and/or delete");
            return;
        }
        for (String verb : verbs) {
            if (!FORBID_WHEN_VERBS.contains(verb)) {
                issues.add(subject + " has unknown verb [" + verb + "] in `verbs` - expected create, update or delete");
            }
        }
        if (verbs.contains("create") != verbs.contains("update")) {
            issues.add(subject + " names only one of create and update in `verbs` - the generated checks read the same rule on"
                    + " both, so name both (`verbs: [create, update]`) or neither (`verbs: [delete]`)");
        }
        if (check.isWarning()) {
            issues.add(subject + " carries both `severity: warn` and `verbs` - a warning is asked on a create or update only and"
                    + " never reaches the delete verb, so there is nothing to scope");
        }
    }

    /** The row-level kinds a {@code severity: warn} may soften - the ones the controllers enforce. */
    private static final Set<String> WARNABLE_KINDS = Set.of("compare", "requiredWhen", "forbidWhen", "exactlyOne", "agree");

    /**
     * {@code severity:} (#7466) is {@code error} (the default, a refusal) or {@code warn} (the soft
     * tier: the person writing is told and confirms). A warning is asked of a PERSON, so it lives where
     * a person writes - the generated controllers - which is why only the row-level kinds take it: a
     * gated check fires inside a workflow transition, where there is nobody to answer a prompt, and a
     * guard already has its own soft outcomes ({@code task}, {@code reject}).
     *
     * <p>
     * The one gated warning (#9050) is the one whose status a create-from BUTTON writes: a
     * {@code generates:} action of this model, from this entity, whose {@code sourceStatus} is the
     * gate. A person clicks that button, so its endpoint asks the question before it creates anything.
     */
    private static void validateSeverity(EntityIntent entity, CheckIntent check, List<GeneratesIntent> generates, List<String> issues) {
        String subject = "entity [" + entity.getName() + "] check [" + (check.getKind() == null ? "?" : check.getKind()) + "]";
        String severity = check.getSeverity();
        if (severity == null) {
            return;
        }
        if (!"error".equals(severity) && !"warn".equals(severity)) {
            issues.add(subject + " has unknown `severity` [" + severity + "] - expected error (the default) or warn");
            return;
        }
        String kind = check.getKind();
        if ("duplicate".equals(kind) && check.getStatus() != null) {
            // The gated duplicate (#7750) is a refusal at a transition, where nobody can confirm a warning.
            if ("warn".equals(severity)) {
                issues.add(subject + " carries both `severity: warn` and a `status` gate - a gated duplicate refuses the move into"
                        + " that status, where there is nobody to confirm a warning; drop the gate or the severity");
            }
            return;
        }
        if ("duplicate".equals(kind) || "itemsCompare".equals(kind)) {
            if ("error".equals(severity)) {
                issues.add(subject + " exists only as a warning and cannot carry `severity: error` - "
                        + ("duplicate".equals(kind)
                                ? "a hard refusal of a second record with the same values is `unique:`, and a refusal at a"
                                        + " transition is a duplicate with a `status` gate and `among`"
                                : "a hard per-line rule is a `compare` check on the items entity"));
            }
            return;
        }
        if ("warn".equals(severity)) {
            if (!WARNABLE_KINDS.contains(kind)) {
                issues.add(subject + " cannot carry `severity: warn` - only the row-level kinds compare, requiredWhen, forbidWhen,"
                        + " exactlyOne and agree (and duplicate, itemsCompare) are warnings a person can confirm");
            } else if (check.getStatus() != null) {
                validateGatedWarning(entity, check, generates, subject, issues);
            }
        }
    }

    /** The kinds a gated warning (#9050) may be: the ones read off the record alone, and gateable. */
    private static final Set<String> GATED_WARNABLE_KINDS = Set.of("compare", "requiredWhen", "forbidWhen");

    /**
     * A {@code severity: warn} check carrying a {@code status} gate (#9050) is asked on the click of
     * the create-from button that moves the record into that status, so one must exist: a
     * {@code generates:} entry of this model with this entity as its {@code from}, the gate as its
     * {@code sourceStatus}, and a button. Any other writer of the status - a transition, a process
     * step, an event-driven create-from - has nobody to ask.
     */
    private static void validateGatedWarning(EntityIntent entity, CheckIntent check, List<GeneratesIntent> generates, String subject,
            List<String> issues) {
        if (!GATED_WARNABLE_KINDS.contains(check.getKind())) {
            issues.add(subject + " carries both `severity: warn` and a `status` gate - only compare, requiredWhen and forbidWhen are"
                    + " warnings a create-from button can ask at the status it writes; drop the gate or the severity");
            return;
        }
        if (ResolvePathSupport.isPath(check.getThan())) {
            issues.add(subject + " carries `severity: warn` and compares with [" + check.getThan() + "], a value of another record -"
                    + " a warning compares the record's own fields or a literal; drop the severity");
            return;
        }
        boolean asked = generates != null && generates.stream()
                                                      .anyMatch(g -> !g.isCrossModelSource() && entity.getName()
                                                                                                      .equals(g.getFrom())
                                                              && check.getStatus()
                                                                      .equals(g.getSourceStatus())
                                                              && g.hasButton());
        if (!asked) {
            issues.add(subject + " carries both `severity: warn` and a `status` gate no create-from button writes - a gated warning"
                    + " is asked on the click of a `generates:` action from [" + entity.getName() + "] whose `sourceStatus` is ["
                    + check.getStatus() + "]; anywhere else a gated check runs inside the workflow transition, where there is nobody"
                    + " to confirm a warning; drop the gate or the severity");
        }
    }

    /**
     * A {@code duplicate} check (#7466): warn when another record already carries the same values in
     * {@code fields} - the rule for which a hard {@code unique:} is wrong because two legitimate
     * records may share them (two companies with the same registered name under different registration
     * numbers). Each field is the entity's own field or to-one relation.
     *
     * <p>
     * With a {@code status} gate it is the hard twin (#7750): the move into that status is refused
     * while another row with the same values holds one of {@code among} - two draft bills with one
     * supplier invoice number may coexist, the second may not be approved. {@code among} is required
     * with the gate rather than defaulted: every default reads a status nobody named (a cancelled bill
     * refusing the approval of its replacement, or a paid one not refusing it), and the refusal is
     * hard.
     */
    private static void validateDuplicateCheck(EntityIntent entity, CheckIntent check, String subject, List<String> issues) {
        if (check.getFields() == null || check.getFields()
                                              .isEmpty()) {
            issues.add(subject + " requires `fields`: the fields of [" + entity.getName() + "] a second record must not repeat");
            return;
        }
        if (check.getStatus() != null) {
            if (entityStatusRelationOf(entity) == null) {
                issues.add(subject + " with a `status` gate requires a `function: EntityStatus` relation on [" + entity.getName()
                        + "] to read the gate from");
            }
            if (check.getAmong() == null || check.getAmong()
                                                 .isEmpty()) {
                issues.add(subject + " with a `status` gate requires `among`: the statuses another [" + entity.getName()
                        + "] must hold to refuse the move (e.g. [APPROVED, PAID]) - a row in any other status is not a duplicate");
            } else if (check.getAmong()
                            .contains(null)) {
                issues.add(subject + " has an empty entry in `among`");
            }
        } else if (check.getAmong() != null) {
            issues.add(subject + " carries `among` without a `status` gate - `among` names the statuses that refuse the move into the"
                    + " gate; an ungated duplicate is a warning about every other record");
        }
        for (String field : check.getFields()) {
            if (field == null || !hasPropertyIgnoreCase(entity, field)) {
                issues.add(subject + " field [" + field + "] is not a field or to-one relation of [" + entity.getName() + "]");
            }
        }
        if (check.getWhen() != null) {
            issues.add(subject + " carries `when` - a duplicate check takes no condition; the values it must not ask about are"
                    + " listed in `except` (except: ['<value>'])");
        }
        validateDuplicateExcept(entity, check, subject, issues);
    }

    /**
     * {@code except:} on a {@code duplicate} (#9195): the values of its ONE text field that repeat
     * nothing - a placeholder many records share. Refused on a check over several fields (the list
     * would not say whose values it holds), on a field that is not text (the values are compared as
     * text, ignoring case and surrounding spaces), when empty, and for an entry that is not quoted
     * text: YAML reads a bare {@code 999999999999999} as a number, which no longer is the text typed.
     */
    private static void validateDuplicateExcept(EntityIntent entity, CheckIntent check, String subject, List<String> issues) {
        List<Object> except = check.getExcept();
        if (except == null) {
            return;
        }
        if (check.getFields()
                 .size() != 1) {
            issues.add(subject + " carries `except` over " + check.getFields()
                                                                  .size()
                    + " fields - `except` lists the values of the one field a duplicate compares");
            return;
        }
        String name = check.getFields()
                           .get(0);
        FieldIntent field = name == null || entity.getFields() == null ? null
                : entity.getFields()
                        .stream()
                        .filter(candidate -> name.equalsIgnoreCase(candidate.getName()))
                        .findFirst()
                        .orElse(null);
        String type = field == null || field.getType() == null ? null
                : field.getType()
                       .trim()
                       .toLowerCase(java.util.Locale.ROOT);
        if (field != null && !"string".equals(type) && !"text".equals(type)) {
            issues.add(subject + " carries `except` on [" + name + "], a [" + field.getType()
                    + "] - `except` lists text values, compared ignoring case and surrounding spaces");
        } else if (field == null && name != null && hasPropertyIgnoreCase(entity, name)) {
            issues.add(subject + " carries `except` on the relation [" + name + "] - `except` lists the values of a text field");
        }
        if (except.isEmpty()) {
            issues.add(subject + " has an empty `except` - list the values that repeat nothing, or drop the key");
        }
        for (Object value : except) {
            if (!(value instanceof String text)) {
                issues.add(subject + " `except` entry [" + value + "] is not text - quote it (except: ['999']), a bare number is"
                        + " not the text a person types");
            } else if (text.isBlank()) {
                issues.add(subject + " has a blank entry in `except` - an unset value already repeats nothing");
            }
        }
    }

    /**
     * An {@code itemsCompare} check (#7466): document-level, declared on the master - every ITEM's
     * {@code field} compared with {@code op} to the {@code value} literal, and the lines that break it
     * reported in ONE warning when the document is saved, not one prompt per line (the reviewer's "at
     * the end, when the whole document is saved"). The comparison is exactly a literal {@code compare}
     * read off the items entity, so it is validated as one.
     */
    private static void validateItemsCompareCheck(EntityIntent entity, CheckIntent check, java.util.List<EntityIntent> entities,
            String subject, List<String> issues) {
        EntityIntent items = compositionChildOf(entity, entities);
        if (items == null) {
            issues.add(subject + " requires the entity to own a composition child (the document's items)");
            return;
        }
        if (check.getStatus() != null) {
            issues.add(subject + " cannot carry a `status` gate - it is asked of the person saving the document");
        }
        if (check.getThan() != null) {
            issues.add(subject + " compares each item with a `value` literal, not `than` another field");
            return;
        }
        if (check.getValue() == null) {
            issues.add(subject + " requires `value`: the literal each item's field is compared with");
            return;
        }
        CheckIntent comparison = new CheckIntent();
        comparison.setField(check.getField());
        comparison.setOp(check.getOp());
        comparison.setValue(check.getValue());
        validateCompareCheck(items, comparison, java.util.Map.of(), subject + " on items [" + items.getName() + "]", issues);
    }

    /**
     * An {@code agree} check relates the two records a JUNCTION row links: both must point at the same
     * third thing (dirigible #7409). An allocation carries a {@code SalesInvoice} and a
     * {@code CustomerPayment}; nothing in the DSL could say that the payment's customer must be the
     * invoice's, so a EUR payment of customer B was allocated against a USD invoice of customer A and
     * the write answered 200. {@code compare} relates two values of ONE row and the parent-child kinds
     * relate a child to its own parent - neither reaches across two different relations, which is why
     * every module carrying this shape had to write the rule as a Java guard class instead.
     *
     * <p>
     * {@code relations} names exactly two DISTINCT to-one relations of this entity, and
     * {@code onProperty} the property BOTH their targets declare - resolved as the path
     * {@code <relation>.<onProperty>} through the same walker every other path in the DSL uses, so a
     * cross-model target reads too. The two terminals must be the same KIND of value: two foreign keys
     * (the same customer, the same currency) or two fields of one exactly-comparable type. A decimal, a
     * double or a date is deliberately not comparable here for the reason a condition does not compare
     * them either - an equality on them is held by nobody who means it - and a terminal type that
     * differs between the two sides is refused rather than compared across types, where the boxed
     * comparison is silently always-false.
     */
    /**
     * The entity one side of an {@code agree} ultimately points at, when both hops are local: the
     * target of {@code <relation>.<onProperty>}, or - for a side reading the record's own to-one - that
     * relation's own target. {@code null} when the side ends on a scalar or leaves this model, where
     * nothing here can say.
     */
    private static String agreedTarget(EntityIntent entity, java.util.Map<String, EntityIntent> byName, String relation,
            String onProperty) {
        RelationIntent own = CheckSupport.toOne(entity, relation);
        if (own == null) {
            return null;
        }
        EntityIntent target = byName.get(own.getTo());
        RelationIntent shared = target == null ? null : CheckSupport.toOne(target, onProperty);
        if (shared != null) {
            return shared.getTo(); // the hop's own to-one - the usual junction shape
        }
        return target == null || CheckSupport.field(target, onProperty) != null ? null : own.getTo();
    }

    private static void validateAgreeCheck(EntityIntent entity, CheckIntent check, java.util.Map<String, EntityIntent> byName,
            String subject, List<String> issues) {
        List<String> relations = check.getRelations();
        if (relations == null || relations.size() != 2) {
            issues.add(subject + " requires `relations`: exactly two to-one relations of [" + entity.getName() + "]");
            return;
        }
        String on = check.getOnProperty();
        if (on == null || on.isBlank()) {
            issues.add(subject + " requires `onProperty`: the property both targets declare and must agree on");
            return;
        }
        if (relations.get(0) != null && relations.get(0)
                                                 .equalsIgnoreCase(relations.get(1))) {
            issues.add(subject + " names [" + relations.get(0) + "] twice - a relation always agrees with itself");
            return;
        }
        if (check.getStatus() != null) {
            issues.add(subject + " is row-level and cannot carry a `status` gate - two relations either agree or they do not,"
                    + " from the first save");
        }
        String whenNull = whenNullOf(check);
        if (!"skip".equals(whenNull) && !"refuse".equals(whenNull)) {
            issues.add(subject + " has unknown `whenNull` [" + check.getWhenNull() + "] - expected skip or refuse");
        }
        // Both operands are walked as one path each, so an `onProperty` a target does not declare is
        // reported by the walker in the vocabulary every other path failure uses.
        ResolvePathSupport.Walker walker = ResolvePathSupport.walker(entity, byName, java.util.Map.of(), null);
        String[] terminals = new String[2];
        String[] agreedOn = new String[2];
        for (int i = 0; i < 2; i++) {
            if (relations.get(i) == null || relations.get(i)
                                                     .isBlank()) {
                issues.add(subject + " relations[" + i + "] is blank");
                return;
            }
        }
        ResolvePathSupport.Path[] sides = CheckSupport.agreeSides(walker, entity, relations.get(0), relations.get(1), on);
        for (int i = 0; i < 2; i++) {
            if (!sides[i].resolved()) {
                issues.add(subject + " " + sides[i].failure());
                return;
            }
            terminals[i] = sides[i].terminalType();
            agreedOn[i] = agreedTarget(entity, byName, relations.get(i), on);
        }
        // Both sides must name the same third thing. A side reading the record's OWN to-one (#7631)
        // compares a foreign key, and a key of the wrong nomenclature is the one mistake this widening
        // makes reachable - comparing a Company id with a Customer id is the "two foreign keys mean
        // nothing" refusal #7095 draws, one construct over.
        if (agreedOn[0] != null && agreedOn[1] != null && !agreedOn[0].equals(agreedOn[1])) {
            issues.add(subject + " compares a [" + agreedOn[0] + "] with a [" + agreedOn[1]
                    + "] - both sides must point at the same entity, or the keys are from different nomenclatures and the"
                    + " comparison is always false");
            return;
        }
        for (int i = 0; i < 2; i++) {
            if (terminals[i] == null || ResolvePathSupport.RELATION_TERMINAL.equals(terminals[i])) {
                continue; // a foreign key, or a cross-model terminal whose type is not known here
            }
            String type = CheckSupport.guardType(terminals[i]);
            if (!CheckSupport.GUARD_TYPES.contains(type)) {
                issues.add(subject + " agrees on [" + relations.get(i) + "." + on + "], a [" + terminals[i]
                        + "] - two relations agree on a reference, a string, an integer or a boolean,"
                        + " the values an equality is exact on");
                return;
            }
        }
        if (terminals[0] != null && terminals[1] != null && !CheckSupport.guardType(terminals[0])
                                                                         .equals(CheckSupport.guardType(terminals[1]))) {
            issues.add(subject + " compares [" + relations.get(0) + "." + on + "], a [" + terminals[0] + "], with [" + relations.get(1)
                    + "." + on + "], a [" + terminals[1]
                    + "] - both sides must be the same kind of value, or the comparison is always false");
        }
    }

    /**
     * An {@code exists} check (dirigible #8338): the write is refused unless a row of ANOTHER entity
     * carries the values the record names - a billable expense line needs the employee's assignment to
     * the project, a row neither of the line's targets holds. {@code entity} is this model's own, or -
     * with {@code model} - one a {@code uses:} entry owns; {@code match} maps each target property to a
     * path on the record (its own field or to-one, or a one-hop {@code Relation.field}) walked by the
     * shared resolver. A local target's properties are checked here, and each pair must compare the
     * same kind of value - a foreign key with a foreign key, a field with a field of its type - or no
     * row ever matches; a cross-model target is checked against its owner's {@code .model} at
     * generation, where that model is read. {@code when} takes the forbidWhen grammar, and the
     * {@code status} gate routes the check as it routes a requiredWhen.
     */
    private static void validateExistsCheck(EntityIntent entity, CheckIntent check, java.util.Map<String, EntityIntent> byName,
            Set<String> usesAliases, String subject, List<String> issues) {
        boolean inverse = "notExists".equals(check.getKind());
        if (isBlank(check.getMessage())) {
            issues.add(subject + " requires `message`: the reason the write is refused, shown to the user");
        }
        if (inverse && check.getStatus() == null) {
            issues.add(subject + " requires a `status` gate: a notExists check refuses the MOVE into that status while a matching"
                    + " row exists - name the status it guards (status: CLOSED)");
        }
        if (!inverse && check.getWhere() != null) {
            issues.add(subject + " carries `where` - only a notExists check filters the target's rows; an exists check names them"
                    + " by `match`");
        }
        if (isBlank(check.getEntity())) {
            issues.add(subject + " requires `entity`: the entity a matching row must " + (inverse ? "not " : "") + "exist in");
            return;
        }
        EntityIntent target = null;
        if (!isBlank(check.getModel())) {
            // A notExists may name a model this one does not use (#8623): the target's model usually uses
            // THIS one - a quotation names its opportunity - so it cannot be used back; its rows are
            // counted by name at runtime, and none are counted while it is not deployed.
            if (!inverse && !usesAliases.contains(check.getModel())) {
                issues.add(subject + " references undeclared model [" + check.getModel() + "] - add it to uses:");
            }
        } else {
            target = byName.get(check.getEntity());
            if (target == null) {
                issues.add(subject + " entity [" + check.getEntity()
                        + "] is not a declared entity (add model: <alias> when another model owns it)");
                return;
            }
            if (target == entity) {
                issues.add(subject + " reads its own entity [" + entity.getName()
                        + "] - an update always matches the row it writes; name another entity");
            }
        }
        boolean noMatch = check.getMatch() == null || check.getMatch()
                                                           .isEmpty();
        List<String> whereTerms = CheckSupport.terms(check.getWhere());
        if (inverse && noMatch && whereTerms.isEmpty()) {
            issues.add(subject + " requires `match` and/or `where`: the rows of " + check.getEntity()
                    + " that refuse the move - with neither, any row at all would");
        } else if (!inverse && noMatch) {
            issues.add(subject + " requires `match`: { <property of " + check.getEntity() + ">: <path on this record> }");
        }
        ResolvePathSupport.Walker walker = ResolvePathSupport.walker(entity, byName, java.util.Map.of(), null);
        if (!noMatch) {
            for (Map.Entry<String, String> pair : check.getMatch()
                                                       .entrySet()) {
                ResolvePathSupport.Path path = walker.resolve(pair.getValue());
                if (!path.resolved()) {
                    issues.add(subject + " match [" + pair.getKey() + "] " + path.failure());
                    continue;
                }
                if (target == null) {
                    continue; // a cross-model target is read from its owner's .model at generation
                }
                FieldIntent field = CheckSupport.field(target, pair.getKey());
                RelationIntent toOne = field == null ? CheckSupport.toOne(target, pair.getKey()) : null;
                if (field == null && toOne == null) {
                    issues.add(subject + " match [" + pair.getKey() + "] is not a field or to-one relation of [" + target.getName() + "]");
                    continue;
                }
                if (toOne != null && entity.getName()
                                           .equals(toOne.getTo())
                        && isOwnPrimaryKey(entity, pair.getValue())) {
                    continue; // the target's reference to THIS record, matched by the record's own key (#8623)
                }
                String keyType = field == null ? ResolvePathSupport.RELATION_TERMINAL : CheckSupport.guardType(field.getType());
                String valueType = path.terminalType() == null || ResolvePathSupport.RELATION_TERMINAL.equals(path.terminalType())
                        ? path.terminalType()
                        : CheckSupport.guardType(path.terminalType());
                if (valueType != null && !keyType.equals(valueType)) {
                    issues.add(subject + " match [" + pair.getKey() + "] compares a [" + keyType + "] with [" + pair.getValue() + "], a ["
                            + valueType + "] - both sides must be the same kind of value, or no row ever matches");
                }
            }
        }
        if (check.getWhere() != null && whereTerms.isEmpty()) {
            issues.add(subject + " where must not be an empty list");
        }
        if (inverse) {
            for (String term : whereTerms) {
                validateNotExistsWhereTerm(target, walker, term, subject, issues);
            }
        }
        List<String> terms = CheckSupport.terms(check.getWhen());
        if (check.getWhen() != null && terms.isEmpty()) {
            issues.add(subject + " when must not be an empty list");
        }
        for (String term : terms) {
            validateForbidWhenTerm(entity, byName, term, subject, issues);
        }
        if (check.getStatus() != null && entityStatusRelationOf(entity) == null) {
            issues.add(subject + " carries a `status` gate but [" + entity.getName()
                    + "] declares no `function: EntityStatus` relation to read it from");
        }
    }

    /** Whether a match path names the record's own primary key ({@code id}). */
    private static boolean isOwnPrimaryKey(EntityIntent entity, String path) {
        FieldIntent field = path == null || path.contains(".") ? null : CheckSupport.field(entity, path);
        return field != null && field.isPrimaryKey();
    }

    /**
     * One {@code where:} term of a {@code notExists} check (dirigible #8002, #8623): a property of the
     * TARGET compared with a literal or with a path on the record ({@code date >= fromDate}), or an
     * {@code in [..]} list of literals. A local target's property is checked here: an ordering needs a
     * date, a timestamp or a number on both sides, and a literal must read as the property's type; a
     * cross-model target's properties are its owner's, checked at generation when that model is read.
     */
    private static void validateNotExistsWhereTerm(EntityIntent target, ResolvePathSupport.Walker walker, String term, String subject,
            List<String> issues) {
        CheckSupport.TargetTerm parsed = CheckSupport.targetTerm(term);
        if (parsed == null) {
            issues.add(subject + " where [" + term + "] is not `<property of the target> <op> <value or path on this record>` (op one of"
                    + " == != >= <= > <) nor `<property> in [<value>, ...]`");
            return;
        }
        boolean ordering = !"==".equals(parsed.op()) && !"!=".equals(parsed.op()) && !CheckSupport.IN.equals(parsed.op());
        FieldIntent field = target == null ? null : CheckSupport.field(target, parsed.property());
        if (target != null && field == null && CheckSupport.toOne(target, parsed.property()) == null) {
            issues.add(subject + " where [" + term + "] names [" + parsed.property() + "], which is not a field or to-one relation of ["
                    + target.getName() + "]");
            return;
        }
        String family = field == null ? null : CheckSupport.compareFamily(CheckSupport.guardType(field.getType()));
        if (target != null && ordering && family == null) {
            issues.add(subject + " where [" + term + "] orders [" + parsed.property()
                    + "], which is not a date, a timestamp or a number - compare it with == or !=");
            return;
        }
        for (String operand : parsed.operands()) {
            if (CheckSupport.isLiteral(operand)) {
                validateNotExistsLiteral(target != null, field, parsed, operand, ordering, family, term, subject, issues);
                continue;
            }
            if (CheckSupport.IN.equals(parsed.op())) {
                issues.add(subject + " where [" + term + "] lists [" + operand + "], which is not a value - an `in` list holds numbers,"
                        + " quoted strings or booleans");
                continue;
            }
            ResolvePathSupport.Path path = walker.resolve(operand);
            if (!path.resolved()) {
                issues.add(subject + " where [" + term + "] " + path.failure()
                        + (target == null ? " (a status of another model is named by its numeric seed id)" : ""));
                continue;
            }
            if (field == null || path.terminalType() == null || ResolvePathSupport.RELATION_TERMINAL.equals(path.terminalType())) {
                continue;
            }
            String valueType = CheckSupport.guardType(path.terminalType());
            boolean comparable = ordering ? family.equals(CheckSupport.compareFamily(valueType))
                    : CheckSupport.guardType(field.getType())
                                  .equals(valueType);
            if (!comparable) {
                issues.add(subject + " where [" + term + "] compares a [" + CheckSupport.guardType(field.getType()) + "] with [" + operand
                        + "], a [" + valueType + "] - both sides must be the same kind of value, or no row ever matches");
            }
        }
    }

    /**
     * A literal operand of a {@code notExists} {@code where:} term, read against the target property.
     */
    private static void validateNotExistsLiteral(boolean localTarget, FieldIntent field, CheckSupport.TargetTerm parsed, String operand,
            boolean ordering, String family, String term, String subject, List<String> issues) {
        if ("null".equals(operand)) {
            if (!"==".equals(parsed.op()) && !"!=".equals(parsed.op())) {
                issues.add(subject + " where [" + term + "] uses null with [" + parsed.op() + "] - only == null and != null test for"
                        + " an empty value");
            }
            return;
        }
        if (ordering) {
            if (field != null && !"number".equals(family)) {
                issues.add(subject + " where [" + term + "] orders a [" + CheckSupport.guardType(field.getType())
                        + "] against a literal - compare it with a path on this record (date >= fromDate)");
            } else if (!operand.matches("-?\\d+(\\.\\d+)?")) {
                issues.add(subject + " where [" + term + "] orders against [" + operand + "], which is not a number");
            }
            return;
        }
        if (field != null && CheckSupport.javaLiteral(CheckSupport.guardType(field.getType()), operand) == null) {
            issues.add(subject + " where [" + term + "] compares a [" + CheckSupport.guardType(field.getType()) + "] with [" + operand
                    + "], which is not a value of that type");
        } else if (localTarget && field == null && !operand.matches("-?\\d+")) {
            // A to-one is compared by its key - a status by its seed id, resolved from its name when the
            // nomenclature is this model's.
            issues.add(subject + " where [" + term + "] compares the relation [" + parsed.property() + "] with [" + operand
                    + "] - a relation is compared by its numeric key");
        }
    }

    /** An {@code agree} check's {@code whenNull}, normalised, defaulting to {@code skip}. */
    private static String whenNullOf(CheckIntent check) {
        return check.getWhenNull() == null || check.getWhenNull()
                                                   .isBlank() ? "skip"
                                                           : check.getWhenNull()
                                                                  .trim()
                                                                  .toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * A {@code compare} check relates a value of the row to a second value - the shape a plain
     * {@code required}/{@code unique} cannot express and the reason a document could be saved with a
     * due date behind its own date (dirigible #7095). The right-hand side is either another of the
     * entity's own fields ({@code than}: never a relation - a comparison of two foreign keys means
     * nothing) or a LITERAL ({@code value}, issue #7338 - the commonest business validation of all: "a
     * quantity is positive", "a percentage is at most 100"), never both and never neither, since a
     * comparison has exactly one right-hand side. The operator is explicit, and the right-hand side
     * must land in the left field's own comparison family so the generated comparison compiles and
     * means what it says.
     *
     * <p>
     * Row-level by default, like {@code exactlyOne}: a rule about the values of one row holds from the
     * first save. The optional {@code status} gate is the routing, as on {@code requiredWhen} - with
     * one, the rule holds when the record is persisted carrying that status (the transition), so "days
     * &gt; 0 before SUBMITTED" is declarable without forbidding the draft that is still being filled
     * in.
     */
    private static void validateCompareCheck(EntityIntent entity, CheckIntent check, java.util.Map<String, EntityIntent> byName,
            String subject, List<String> issues) {
        String field = check.getField();
        String than = check.getThan();
        boolean hasThan = than != null && !than.isBlank();
        boolean hasValue = check.getValue() != null;
        if (field == null || field.isBlank() || hasThan == hasValue) {
            issues.add(subject + " requires `field` and exactly one right-hand side: `than` (another own field of [" + entity.getName()
                    + "]) or `value` (a literal)");
            return;
        }
        if (check.getStatus() != null) {
            if (check.getStatus() <= 0) {
                issues.add(subject + " status gate [" + check.getStatus() + "] is not an EntityStatus seed id");
            } else if (!hasEntityStatusRelation(entity)) {
                issues.add(subject + " requires the entity to declare a `function: EntityStatus` relation for the gate");
            }
        }
        String op = check.getOp() == null ? null
                : check.getOp()
                       .trim()
                       .toLowerCase(java.util.Locale.ROOT);
        if (op == null || !COMPARE_OPS.contains(op)) {
            issues.add(subject + " requires `op`: one of ge, gt, le, lt, eq, ne (got [" + check.getOp() + "])");
        }
        FieldIntent left = fieldByName(entity, field);
        if (left == null) {
            issues.add(subject + " field [" + field + "] is not a field of [" + entity.getName() + "]");
            return;
        }
        if (hasValue) {
            // The literal is typed by the field it is compared with, by the one rule the generator
            // renders with - so nothing is refused here that would have generated, and nothing generates
            // that was not refused here.
            CheckSupport.CompareLiteral literal = CheckSupport.compareLiteral(left.getType(), check.getValue());
            if (!literal.valid()) {
                issues.add(subject + " " + literal.problem());
            }
            return;
        }
        if (ResolvePathSupport.isPath(than)) {
            validateHopCompare(entity, check, left, byName, subject, issues);
            return;
        }
        if (field.equalsIgnoreCase(than)) {
            issues.add(subject + " compares [" + field + "] with itself - the outcome cannot depend on the record");
        }
        FieldIntent right = fieldByName(entity, than);
        if (right == null) {
            issues.add(subject + " than [" + than + "] is not a field of [" + entity.getName() + "]");
            return;
        }
        String leftFamily = compareFamily(left);
        String rightFamily = compareFamily(right);
        if (leftFamily == null) {
            issues.add(subject + " field [" + field + "] is a [" + left.getType() + "] - only dates, timestamps and numbers compare");
        }
        if (rightFamily == null) {
            issues.add(subject + " than [" + than + "] is a [" + right.getType() + "] - only dates, timestamps and numbers compare");
        }
        if (leftFamily != null && rightFamily != null && !leftFamily.equals(rightFamily)) {
            issues.add(subject + " compares a [" + left.getType() + "] with a [" + right.getType()
                    + "] - both fields must be dates, both timestamps or both numbers");
        }
    }

    /**
     * A {@code compare} whose {@code than} reads ANOTHER record (#8494): a formula over the fields of
     * one to-one relation - {@code than: "PurchaseInvoice.net - PurchaseInvoice.credited"} - so "the
     * figure this document stored is still what its source says" is declarable at the move that relies
     * on it. The {@code status} gate is required: the related record changes on its own, so the rule is
     * about the moment the document is written carrying that status (the transition into it), never
     * every edit of the draft before. Numbers only, since the formula is arithmetic; a term on a
     * cross-model record is trusted here, as every cross-model terminal is, and checked by the
     * generator against the owner's properties.
     */
    private static void validateHopCompare(EntityIntent entity, CheckIntent check, FieldIntent left,
            java.util.Map<String, EntityIntent> byName, String subject, List<String> issues) {
        String than = check.getThan();
        if (check.getStatus() == null) {
            issues.add(subject + " than [" + than + "] reads another record - declare the `status` it is checked at");
        }
        if (!"number".equals(compareFamily(left))) {
            issues.add(subject + " field [" + check.getField() + "] is a [" + left.getType() + "] - a formula over another record"
                    + " compares with a number");
        }
        CheckSupport.HopFormula formula = CheckSupport.hopFormula(than);
        if (formula.failure() != null) {
            issues.add(subject + " than " + formula.failure());
            return;
        }
        ResolvePathSupport.Walker walker = ResolvePathSupport.walker(entity, byName, java.util.Map.of(), null);
        for (String term : formula.fields()) {
            ResolvePathSupport.Path path = walker.resolve(formula.relation() + "." + term);
            if (!path.resolved()) {
                issues.add(subject + " than " + path.failure());
            } else if (path.terminalType() != null && !"number".equals(CheckSupport.compareFamily(path.terminalType()))) {
                issues.add(subject + " than [" + path.label() + "] is a [" + path.terminalType() + "] - a formula reads numbers");
            }
        }
    }

    /** The comparison family of a field, or null when its type does not compare. */
    private static String compareFamily(FieldIntent field) {
        return CheckSupport.compareFamily(field.getType());
    }

    /** Whether the name matches (case-insensitively) a field or to-one relation of the entity. */
    private static boolean hasPropertyIgnoreCase(EntityIntent entity, String name) {
        if (entity.getFields() != null) {
            for (FieldIntent field : entity.getFields()) {
                if (name.equalsIgnoreCase(field.getName())) {
                    return true;
                }
            }
        }
        if (entity.getRelations() != null) {
            for (RelationIntent relation : entity.getRelations()) {
                boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
                if (toOne && name.equalsIgnoreCase(relation.getName())) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Whether a posting {@code rule(<column>)} reference names a field or a relation of the rule entity
     * (authored lower-camel matched case-insensitively against the PascalCase property).
     */
    private static boolean isRuleColumn(EntityIntent ruleEntity, String column) {
        if (column == null || column.isBlank()) {
            return false;
        }
        if (ruleEntity.getFields() != null) {
            for (FieldIntent field : ruleEntity.getFields()) {
                if (column.equalsIgnoreCase(field.getName())) {
                    return true;
                }
            }
        }
        if (ruleEntity.getRelations() != null) {
            for (RelationIntent relation : ruleEntity.getRelations()) {
                if (column.equalsIgnoreCase(relation.getName())) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * The entity's document-items child - its LINES, through the one shared resolution every consumer
     * must agree on ({@code function: DocumentItem}, else the {@code *Item} name, else the sole child,
     * else the first declared). Scanning a hash-ordered index for "some composition child" gave a
     * multi-child document a different answer here than the document layout got, so a check's `over`
     * fields were validated against a printed-snapshot child (#7027).
     */
    private static EntityIntent compositionChildOf(EntityIntent entity, java.util.List<EntityIntent> entities) {
        return entity == null ? null : IntentEntities.documentItemsChild(entity.getName(), entities);
    }

    /**
     * A {@code where} declaration (a static dropdown option filter) is a single
     * {@code <target property>: <scalar literal>} pair on a user-picked to-one relation. The property
     * must exist on the relation's target (same-model targets checked here; cross-model at generation
     * time, like the relation target itself). A composition parent FK is preset by the layout - never
     * picked - so a filter there is authoring noise and rejected.
     */
    /**
     * A {@code pickable:} rule (issue #7496) decides which TARGET rows a to-one's picker offers, so it
     * sits only where a user picks: a manyToOne/oneToOne that is neither the composition parent (preset
     * by the layout) nor the EntityStatus badge. Each term reads a property of the target - checked
     * here for a same-model target, at generation against the owner's {@code .model} for a cross-model
     * one - and a comparison with a value is held to the same types every other {@code when} guard is,
     * because a picker that silently offers everything is the failure the rule exists to remove.
     * {@code leafOnly} builds its options through the hierarchy path, which a rule would not reach, so
     * the two are refused together rather than one quietly ignored.
     */
    private static void validatePickable(EntityIntent entity, RelationIntent relation, java.util.Map<String, EntityIntent> byName,
            List<String> issues) {
        String subject = "entity [" + entity.getName() + "] relation [" + relation.getName() + "] pickable";
        boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
        if (!toOne) {
            issues.add(subject + " is declared on a [" + relation.getKind() + "] relation - only a manyToOne/oneToOne has a picker");
            return;
        }
        if (relation.isComposition()) {
            issues.add(subject + " is declared on a composition parent, which the layout presets and nobody picks");
            return;
        }
        if (relation.isEntityStatus()) {
            issues.add(subject + " is declared on an EntityStatus relation, which renders as a read-only badge");
            return;
        }
        if (relation.isLeafOnly()) {
            issues.add(subject + " cannot be combined with leafOnly - the hierarchy picker is built without it");
        }
        PickableIntent pickable = relation.getPickable();
        String otherwise = pickable.getOtherwise();
        if (otherwise != null && !PickableSupport.MARK.equals(otherwise) && !PickableSupport.HIDE.equals(otherwise)) {
            issues.add(subject + " else [" + otherwise + "] must be `mark` (listed, disabled, with the message) or `hide` (not listed)");
        }
        List<String> terms = CheckSupport.terms(pickable.getWhen());
        if (terms.isEmpty()) {
            issues.add(subject + " requires `when`: the condition a " + relation.getTo() + " must meet to be picked, e.g."
                    + " `when: [registrationNumber != null, active == true]`");
            return;
        }
        EntityIntent target = relation.isCrossModel() ? null : byName.get(relation.getTo());
        for (String term : terms) {
            validatePickableTerm(subject, term, relation.getTo(), target, byName, issues);
        }
    }

    /**
     * One term of a {@code pickable:} rule, read over the target entity - or, with {@code target}
     * {@code null} (a cross-model target), held to the grammar only.
     */
    private static void validatePickableTerm(String subject, String term, String targetName, EntityIntent target,
            java.util.Map<String, EntityIntent> byName, List<String> issues) {
        PickableSupport.Term parsed = PickableSupport.parse(term);
        if (parsed == null) {
            issues.add(subject + " when [" + term + "] must be `<property> ==|!= <literal>` or `<property> ==|!= null` - several"
                    + " conditions are written as a list, which is their AND");
            return;
        }
        if (parsed.property()
                  .contains(".")) {
            issues.add(subject + " when [" + term + "] names a path - the rule reads the " + targetName + " row itself");
            return;
        }
        if (target == null) {
            return;
        }
        FieldIntent field = CheckSupport.field(target, parsed.property());
        RelationIntent relation = field == null ? CheckSupport.toOne(target, parsed.property()) : null;
        if (field == null && relation == null) {
            issues.add(subject + " when [" + term + "] reads [" + parsed.property() + "], which is not a field or to-one relation of ["
                    + targetName + "]");
            return;
        }
        if (parsed.presence()) {
            return;
        }
        String declared = field != null ? field.getType() : CheckSupport.relationKeyType(relation, byName);
        String type = CheckSupport.guardType(declared);
        if (field != null && !CheckSupport.GUARD_TYPES.contains(type)) {
            issues.add(subject + " when [" + term + "] compares [" + parsed.property() + "], which is a [" + declared
                    + "] field - a value comparison is on a string, an integer or a boolean; test any field for presence with"
                    + " `!= null`");
            return;
        }
        if (CheckSupport.javaLiteral(type, parsed.literal()) == null) {
            issues.add(subject + " when [" + term + "] compares [" + parsed.property() + "], a [" + type + "], with [" + parsed.literal()
                    + "], which is not a value of that type");
        }
    }

    private static void validateWhere(EntityIntent entity, RelationIntent relation, java.util.Map<String, EntityIntent> byName,
            List<String> issues) {
        String subject = "entity [" + entity.getName() + "] relation [" + relation.getName() + "]";
        boolean optionList =
                "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind()) || "subset".equals(relation.getKind());
        if (!optionList) {
            issues.add(subject + " declares where but only a manyToOne/oneToOne/subset relation has an option list to filter");
            return;
        }
        if (relation.isComposition()) {
            issues.add(subject + " is a composition parent (preset by the layout, never picked) so it cannot declare where");
            return;
        }
        if (relation.isEntityStatus()) {
            issues.add(subject + " is an EntityStatus (a read-only badge) so it cannot declare where");
            return;
        }
        if (relation.getWhere()
                    .size() != 1) {
            issues.add(subject + " where must be a single `<target property>: <literal>` pair (multiple conditions are not supported yet)");
            return;
        }
        java.util.Map.Entry<String, Object> condition = relation.getWhere()
                                                                .entrySet()
                                                                .iterator()
                                                                .next();
        Object value = condition.getValue();
        if (value == null || value instanceof java.util.Collection || value instanceof java.util.Map) {
            issues.add(subject + " where [" + condition.getKey() + "] value must be a scalar literal");
            return;
        }
        if (!relation.isCrossModel()) {
            EntityIntent target = byName.get(relation.getTo());
            if (target != null && fieldByName(target, condition.getKey()) == null
                    && toOneRelationByName(target, condition.getKey()) == null) {
                issues.add(subject + " where [" + condition.getKey() + "] is not a field or to-one relation of [" + relation.getTo() + "]");
            }
        }
    }

    /**
     * A {@code dependsOn} declaration (on a field or a to-one relation) must name a sibling to-one
     * relation as its trigger, and its {@code valueFrom}/{@code filterBy} must resolve to properties of
     * the trigger's / the owning relation's target entity. Cross-model targets are validated against
     * the referenced {@code .model} at generation time, not here (same contract as the relation target
     * itself); a same-model target is checked immediately so a typo fails at parse time.
     */
    /**
     * A {@code number:} declaration must sit on a non-key <b>string</b> field, name a {@code series},
     * use a known {@code stampOn} ({@code create}/{@code issue}), and an optional {@code per} must name
     * a non-status to-one relation of the entity (the series partition, e.g. {@code Company}). The
     * removed keys ({@code format}/{@code scope}/{@code resetOn}) are rejected on the raw YAML tree in
     * {@code rejectRemovedNumberKeys} - the typed mapping would silently drop them.
     */
    /**
     * Rejects the REMOVED {@code number:} keys ({@code format}, {@code scope}, {@code resetOn}) on the
     * raw YAML tree, before the typed Gson mapping silently drops them. An intent still carrying
     * {@code format:} would otherwise "parse fine" and quietly lose the author's shape - the exact
     * silent failure this feature forbids everywhere else.
     *
     * @param tree the SnakeYAML-loaded raw tree
     * @throws IntentValidationException naming every removed key found, with the migration target
     */
    /**
     * A {@code generates[].items} may be EITHER an object (the mirror form ->
     * {@link GeneratesItemsIntent}) or a LIST of computed line rows (issue #6555 ->
     * {@code GeneratesIntent.itemLines}). Gson maps a field by its static type, so a list-valued
     * {@code items:} would fail the typed mapping against the object-typed {@code items} field. Rehome
     * a list-valued {@code items:} to the {@code itemLines} key on the raw tree, BEFORE the typed
     * mapping, so the two shapes stay in distinct typed fields. A mapping-valued {@code items:} is left
     * untouched.
     *
     * @param tree the SnakeYAML-loaded raw tree
     */
    private static void moveGeneratesItemLines(Object tree) {
        if (!(tree instanceof Map<?, ?> root)) {
            return;
        }
        if (root.get("generates") instanceof List<?> generates) {
            for (Object generateNode : generates) {
                rehomeItemLines(generateNode);
            }
        }
        // A schedule's generate rejects items entirely (validated below); rehome a list-valued items:
        // here too, so the invalid combination surfaces as that clear message rather than a Gson crash.
        if (root.get("schedules") instanceof List<?> schedules) {
            for (Object scheduleNode : schedules) {
                if (scheduleNode instanceof Map<?, ?> schedule) {
                    rehomeItemLines(schedule.get("generate"));
                }
            }
        }
    }

    /**
     * The {@code when} of a posting item row or a computed line may be a LIST of terms, ANDed
     * (dirigible #7993). A row is typed as a map of strings, so a list there would fail the typed
     * mapping; it is joined with {@code &&} on the raw tree instead, and read back by
     * {@link CheckSupport#sourceTerms}.
     *
     * @param tree the SnakeYAML-loaded raw tree
     */
    @SuppressWarnings("unchecked")
    private static void joinRowGuardLists(Object tree) {
        if (!(tree instanceof Map<?, ?> root)) {
            return;
        }
        List<Object> rowLists = new ArrayList<>();
        if (root.get("postings") instanceof List<?> postings) {
            postings.forEach(posting -> rowLists.add(posting instanceof Map<?, ?> p ? p.get("items") : null));
        }
        if (root.get("generates") instanceof List<?> generates) {
            generates.forEach(generate -> rowLists.add(generate instanceof Map<?, ?> g ? g.get("itemLines") : null));
        }
        for (Object rows : rowLists) {
            if (!(rows instanceof List<?> list)) {
                continue;
            }
            for (Object row : list) {
                if (row instanceof Map<?, ?> cells && cells.get("when") instanceof List<?> terms) {
                    ((Map<Object, Object>) cells).put("when", String.join(" && ", terms.stream()
                                                                                       .map(String::valueOf)
                                                                                       .toList()));
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void rehomeItemLines(Object generateNode) {
        if (!(generateNode instanceof Map<?, ?> generate) || !(generate.get("items") instanceof List<?> itemLines)) {
            return;
        }
        Map<Object, Object> mutable = (Map<Object, Object>) generate;
        mutable.put("itemLines", itemLines);
        mutable.remove("items");
    }

    /**
     * A {@code generate.unique:} entry is EITHER a plain target property ({@code unique: [Project,
     * period]}, issue #7070) or the period of the run ({@code unique: [Supplier, { run: month }]},
     * issue #7106). Both are one typed {@code UniqueKeyIntent}, so the shorthand string form is
     * expanded to {@code { property: <string> }} on the raw tree here - BEFORE the unknown-key walk and
     * the typed mapping, which is what lets the two shapes share one list without Gson failing on the
     * string and without {@code run} reading as an invented key.
     *
     * @param tree the SnakeYAML-loaded raw tree
     */
    /**
     * Normalize an entity's {@code duplicable} key to the object form the typed model maps:
     * {@code true} becomes the empty mapping (no resets, no defaults - today's behaviour exactly) and
     * {@code false} is removed, so nothing downstream has to know that the key was ever a boolean.
     *
     * <p>
     * Done on the raw tree, before the unknown-key walk, for the reason {@link #expandUniqueShorthand}
     * is: a shorthand and a full form share ONE typed class, and Gson maps a boolean onto an object
     * with an exception rather than a message an author can act on. The walk then sees {@code defaults}
     * / {@code reset} as declared fields of that class.
     *
     * @param tree the SnakeYAML-loaded raw tree
     */
    @SuppressWarnings("unchecked")
    private static void normalizeDuplicable(Object tree) {
        if (!(tree instanceof Map<?, ?> root) || !(root.get("entities") instanceof List<?> entities)) {
            return;
        }
        List<String> issues = new ArrayList<>();
        for (Object entityNode : entities) {
            if (!(entityNode instanceof Map<?, ?> entity) || !entity.containsKey("duplicable")) {
                continue;
            }
            Object declared = entity.get("duplicable");
            Map<Object, Object> writable = (Map<Object, Object>) entity;
            if (declared == null || Boolean.FALSE.equals(declared)) {
                writable.remove("duplicable");
            } else if (Boolean.TRUE.equals(declared)) {
                writable.put("duplicable", new LinkedHashMap<>());
            } else if (!(declared instanceof Map)) {
                issues.add("entity [" + entity.get("name") + "] duplicable [" + declared
                        + "] is neither true/false nor a mapping - the object form takes defaults: and reset:");
            }
        }
        if (!issues.isEmpty()) {
            throw new IntentValidationException(issues);
        }
    }

    /**
     * A {@code call:} action's prompt input (#8296) may list a {@code multiselect}'s options as bare
     * strings - a bare option is its value and its label - and may write a {@code date} default
     * unquoted, which SnakeYAML reads as a {@link java.util.Date}. Both are brought to the typed shape
     * on the raw tree here, before the typed mapping, where Gson would refuse a bare option and mangle
     * a date.
     *
     * @param tree the SnakeYAML-loaded raw tree
     */
    @SuppressWarnings("unchecked")
    private static void normalizeActionPrompts(Object tree) {
        if (!(tree instanceof Map<?, ?> root) || !(root.get("actions") instanceof List<?> actions)) {
            return;
        }
        for (Object actionNode : actions) {
            if (!(actionNode instanceof Map<?, ?> action) || !(action.get("prompt") instanceof List<?> prompt)) {
                continue;
            }
            for (Object inputNode : prompt) {
                if (!(inputNode instanceof Map<?, ?> input)) {
                    continue;
                }
                Map<Object, Object> writable = (Map<Object, Object>) input;
                if (input.get("default") instanceof java.util.Date date) {
                    writable.put("default", date.toInstant()
                                                .atZone(ZoneOffset.UTC)
                                                .toLocalDate()
                                                .toString());
                }
                if (input.get("options") instanceof List<?> options) {
                    List<Object> expanded = new ArrayList<>();
                    for (Object option : options) {
                        expanded.add(option == null || option instanceof Map ? option
                                : new LinkedHashMap<>(Map.of("value", String.valueOf(option))));
                    }
                    writable.put("options", expanded);
                }
            }
        }
    }

    /** The keys the object form of a {@code forms[].actions} entry takes (#9196). */
    private static final Set<String> FORM_ACTION_KEYS = Set.of("name", "label", "help", "when", "primary");

    /**
     * A form's action may be written as an object - {@code { name, label, help, when, primary }}
     * (#9196) - where it was a bare name. The object form is reduced to its name on the raw tree, for
     * the reason {@link #normalizeMeasures} reduces a captioned measure: {@code actions} stays the list
     * of names every validator and generator reads, and what the object said about the button moves to
     * the form's {@code actionOptions}. A key the object form does not take and a value of the wrong
     * shape are refused here, where the typed mapping would drop the one and fail on the other.
     *
     * @param tree the SnakeYAML-loaded raw tree
     */
    @SuppressWarnings("unchecked")
    private static void normalizeFormActions(Object tree) {
        if (!(tree instanceof Map<?, ?> root) || !(root.get("forms") instanceof List<?> forms)) {
            return;
        }
        List<String> issues = new ArrayList<>();
        for (Object formNode : forms) {
            if (!(formNode instanceof Map<?, ?> form)) {
                continue;
            }
            String prefix = "form [" + form.get("name") + "] ";
            if (form.containsKey("actionOptions")) {
                issues.add(prefix + "declares actionOptions, which is not authored - write an action as"
                        + " `{ name, label, help, when, primary }` under actions:");
                continue;
            }
            if (!(form.get("actions") instanceof List<?> actions)) {
                continue;
            }
            List<Object> names = new ArrayList<>(actions.size());
            List<Object> options = new ArrayList<>();
            for (Object action : actions) {
                if (!(action instanceof Map<?, ?> declared)) {
                    names.add(action);
                    continue;
                }
                if (!(declared.get("name") instanceof String name) || name.isBlank()) {
                    issues.add(prefix + "action " + declared + " needs name: - the action the button completes the task with");
                    continue;
                }
                String subject = prefix + "action [" + name + "]";
                for (Map.Entry<?, ?> entry : declared.entrySet()) {
                    String key = String.valueOf(entry.getKey());
                    Object value = entry.getValue();
                    if (!FORM_ACTION_KEYS.contains(key)) {
                        issues.add(subject + " has unknown key [" + key + "]" + UnknownKeyValidator.suggestion(key, FORM_ACTION_KEYS)
                                + " - the object form takes name:, label:, help:, when: and primary:");
                    } else if (("label".equals(key) || "help".equals(key)) && (!(value instanceof String text) || text.isBlank())) {
                        issues.add(subject + " " + key + " must be a non-blank text");
                    } else if ("primary".equals(key) && !(value instanceof Boolean)) {
                        issues.add(subject + " primary must be true or false");
                    } else if ("when".equals(key) && !isConditionShape(value)) {
                        issues.add(subject + " when must be a condition string or a list of them, e.g. `when: \"Method == 1\"`");
                    }
                }
                names.add(name);
                options.add(declared);
            }
            Map<Object, Object> writable = (Map<Object, Object>) form;
            writable.put("actions", names);
            if (!options.isEmpty()) {
                writable.put("actionOptions", options);
            }
        }
        if (!issues.isEmpty()) {
            throw new IntentValidationException(issues);
        }
    }

    /** Whether a raw {@code when} is a string or a non-empty list of strings. */
    private static boolean isConditionShape(Object when) {
        if (when instanceof String) {
            return true;
        }
        return when instanceof List<?> terms && !terms.isEmpty() && terms.stream()
                                                                         .allMatch(String.class::isInstance);
    }

    /**
     * A field's {@code normalize:} is a list of transforms, and one transform may be written without
     * the list ({@code normalize: upper}, {@code normalize: {strip: " "}}, issue #7726). The scalar
     * form is wrapped on the raw tree here, before the typed mapping, where Gson would refuse anything
     * but a list; an explicit null is dropped.
     *
     * @param tree the SnakeYAML-loaded raw tree
     */
    @SuppressWarnings("unchecked")
    private static void wrapScalarNormalize(Object tree) {
        if (!(tree instanceof Map<?, ?> root) || !(root.get("entities") instanceof List<?> entities)) {
            return;
        }
        for (Object entityNode : entities) {
            if (!(entityNode instanceof Map<?, ?> entity) || !(entity.get("fields") instanceof List<?> fields)) {
                continue;
            }
            for (Object fieldNode : fields) {
                if (!(fieldNode instanceof Map<?, ?> field) || !field.containsKey("normalize")) {
                    continue;
                }
                Object declared = field.get("normalize");
                Map<Object, Object> writable = (Map<Object, Object>) field;
                if (declared == null) {
                    writable.remove("normalize");
                } else if (!(declared instanceof List)) {
                    writable.put("normalize", new ArrayList<>(List.of(declared)));
                }
            }
        }
    }

    /**
     * A field's {@code single: true} (#8101) and {@code unique: true} (#8095) are the empty mapping -
     * fleet-wide and demoting, a plain UNIQUE column - and {@code false} removes the key, so the typed
     * mapping and the unknown-key walk only ever see the object form, as {@link #normalizeDuplicable}
     * does for an entity's {@code duplicable}.
     *
     * @param tree the SnakeYAML-loaded raw tree
     */
    private static void expandFieldFlagShorthands(Object tree) {
        if (!(tree instanceof Map<?, ?> root) || !(root.get("entities") instanceof List<?> entities)) {
            return;
        }
        List<String> issues = new ArrayList<>();
        for (Object entityNode : entities) {
            if (!(entityNode instanceof Map<?, ?> entity) || !(entity.get("fields") instanceof List<?> fields)) {
                continue;
            }
            for (Object fieldNode : fields) {
                if (fieldNode instanceof Map<?, ?> field) {
                    expandFlagShorthand(entity, field, "single", "per:, onConflict: and required:", issues);
                    expandFlagShorthand(entity, field, "unique", "ignoreCase:", issues);
                }
            }
        }
        if (!issues.isEmpty()) {
            throw new IntentValidationException(issues);
        }
    }

    /**
     * Expands one field key of {@link #expandFieldFlagShorthands}; {@code objectKeys} names its
     * mapping's keys.
     */
    @SuppressWarnings("unchecked")
    private static void expandFlagShorthand(Map<?, ?> entity, Map<?, ?> field, String key, String objectKeys, List<String> issues) {
        if (!field.containsKey(key)) {
            return;
        }
        Object declared = field.get(key);
        Map<Object, Object> writable = (Map<Object, Object>) field;
        if (declared == null || Boolean.FALSE.equals(declared)) {
            writable.remove(key);
        } else if (Boolean.TRUE.equals(declared)) {
            writable.put(key, new LinkedHashMap<>());
        } else if (!(declared instanceof Map)) {
            issues.add("entity [" + entity.get("name") + "] field [" + field.get("name") + "] " + key + " [" + declared
                    + "] is neither true/false nor a mapping - the object form takes " + objectKeys);
        }
    }

    /**
     * A settlement's {@code order:} is EITHER one field ({@code order: date}) or a list of them
     * ({@code order: [date, number]}, issue #7556). Both map to the one typed list, so the scalar form
     * is wrapped on the raw tree here - before the typed mapping, where Gson would refuse a string for
     * a list - and an explicit null is dropped so the typed default (empty, reported by the validator)
     * applies.
     *
     * @param tree the SnakeYAML-loaded raw tree
     */
    @SuppressWarnings("unchecked")
    private static void normalizeSettlementOrder(Object tree) {
        if (!(tree instanceof Map<?, ?> root) || !(root.get("settlements") instanceof List<?> settlements)) {
            return;
        }
        for (Object settlementNode : settlements) {
            if (!(settlementNode instanceof Map<?, ?> settlement) || !settlement.containsKey("order")) {
                continue;
            }
            Object declared = settlement.get("order");
            Map<Object, Object> writable = (Map<Object, Object>) settlement;
            if (declared == null) {
                writable.remove("order");
            } else if (declared instanceof String field) {
                writable.put("order", new ArrayList<>(List.of(field)));
            }
        }
    }

    /**
     * An entity's {@code orderBy:} (issue #7727) names its properties either bare
     * ({@code orderBy: [number]}) or with a direction ({@code orderBy: [{ field: date, dir: desc }]}),
     * and a single property may be written without the list ({@code orderBy: number}). All three map to
     * the one typed list of {@code { field, dir }}, so the scalar and the string entries are expanded
     * on the raw tree here - before the unknown-key walk and the typed mapping, for the reason
     * {@link #expandUniqueShorthand} is: Gson maps a string onto an object with an exception rather
     * than with a message an author can act on.
     *
     * @param tree the SnakeYAML-loaded raw tree
     */
    @SuppressWarnings("unchecked")
    private static void normalizeOrderBy(Object tree) {
        if (!(tree instanceof Map<?, ?> root)) {
            return;
        }
        // A report's orderBy (dirigible #8435) takes the same three spellings.
        for (String section : List.of("entities", "reports")) {
            if (root.get(section) instanceof List<?> nodes) {
                normalizeOrderByOf(nodes);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void normalizeOrderByOf(List<?> entities) {
        for (Object entityNode : entities) {
            if (!(entityNode instanceof Map<?, ?> entity) || !entity.containsKey("orderBy")) {
                continue;
            }
            Map<Object, Object> writable = (Map<Object, Object>) entity;
            Object declared = entity.get("orderBy");
            if (declared == null) {
                writable.remove("orderBy");
                continue;
            }
            List<?> terms = declared instanceof List<?> list ? list : List.of(declared);
            List<Object> expanded = new ArrayList<>(terms.size());
            for (Object term : terms) {
                expanded.add(term instanceof String field ? new LinkedHashMap<>(Map.of("field", field)) : term);
            }
            writable.put("orderBy", expanded);
        }
    }

    /**
     * A report measure may be captioned (dirigible #8671, #8621): {@code { of: "sum(residual)", label:
     * Carrying amount }} beside the bare {@code "sum(residual)"}. Done on the raw tree, before the
     * typed mapping, for the reason {@link #normalizeOrderBy} is: the object form is reduced to its
     * expression, so {@code measures} stays the list of strings every validator and generator reads,
     * and its caption moves to the report's {@code measureLabels}, keyed by that expression.
     *
     * @param tree the SnakeYAML-loaded raw tree
     */
    @SuppressWarnings("unchecked")
    private static void normalizeMeasures(Object tree) {
        if (!(tree instanceof Map<?, ?> root) || !(root.get("reports") instanceof List<?> reports)) {
            return;
        }
        List<String> issues = new ArrayList<>();
        for (Object reportNode : reports) {
            if (!(reportNode instanceof Map<?, ?> report) || !(report.get("measures") instanceof List<?> measures)) {
                continue;
            }
            String prefix = "report [" + report.get("name") + "] measure ";
            List<Object> expressions = new ArrayList<>(measures.size());
            Map<String, String> labels = new LinkedHashMap<>();
            for (Object measure : measures) {
                if (!(measure instanceof Map<?, ?> captioned)) {
                    expressions.add(measure);
                    continue;
                }
                Object of = captioned.get("of");
                Object label = captioned.get("label");
                for (Object key : captioned.keySet()) {
                    if (!"of".equals(key) && !"label".equals(key)) {
                        issues.add(prefix + captioned + " has unknown key [" + key + "] - the object form takes of: and label:");
                    }
                }
                if (!(of instanceof String expression) || expression.isBlank()) {
                    issues.add(prefix + captioned + " needs of: - the measure expression, e.g. of: \"sum(total)\"");
                    continue;
                }
                if (!(label instanceof String caption) || caption.isBlank()) {
                    issues.add(prefix + "[" + expression + "] needs a non-blank label: - or write it as the bare expression");
                    continue;
                }
                expressions.add(expression);
                labels.put(expression.trim(), caption.trim());
            }
            Map<Object, Object> writable = (Map<Object, Object>) report;
            writable.put("measures", expressions);
            if (!labels.isEmpty()) {
                writable.put("measureLabels", labels);
            }
        }
        if (!issues.isEmpty()) {
            throw new IntentValidationException(issues);
        }
    }

    private static void expandUniqueShorthand(Object tree) {
        if (!(tree instanceof Map<?, ?> root)) {
            return;
        }
        if (root.get("generates") instanceof List<?> generates) {
            for (Object generateNode : generates) {
                expandUniqueEntries(generateNode);
            }
        }
        // An on-demand `generates` refuses unique: outright (its cardinality is its event mode), but the
        // shorthand is expanded there too so that mistake surfaces as that clear message rather than a
        // Gson type crash.
        if (root.get("schedules") instanceof List<?> schedules) {
            for (Object scheduleNode : schedules) {
                if (scheduleNode instanceof Map<?, ?> schedule) {
                    expandUniqueEntries(schedule.get("generate"));
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void expandUniqueEntries(Object generateNode) {
        if (!(generateNode instanceof Map<?, ?> generate) || !(generate.get("unique") instanceof List<?> unique)) {
            return;
        }
        List<Object> expanded = new ArrayList<>();
        for (Object entry : unique) {
            expanded.add(entry instanceof String property ? new LinkedHashMap<>(Map.of("property", property)) : entry);
        }
        ((Map<Object, Object>) generate).put("unique", expanded);
    }

    /**
     * A {@code lifecycle:} block names no status column: the graph is always over the entity's
     * {@code function: EntityStatus} relation. Rejecting an {@code on:} key is not pedantry - YAML 1.1
     * resolves a bare {@code on} to the boolean {@code true}, so the key would arrive as {@code true}
     * and bind to nothing at all. Authored in good faith, ignored in silence: exactly the class of
     * failure this parser refuses to ship.
     *
     * @param tree the SnakeYAML-loaded raw tree
     */
    private static void rejectLifecycleOn(Object tree) {
        if (!(tree instanceof Map<?, ?> root) || !(root.get("entities") instanceof List<?> entities)) {
            return;
        }
        List<String> issues = new ArrayList<>();
        for (Object entityNode : entities) {
            if (!(entityNode instanceof Map<?, ?> entity) || !(entity.get("lifecycle") instanceof Map<?, ?> lifecycle)) {
                continue;
            }
            if (lifecycle.containsKey("on") || lifecycle.containsKey(Boolean.TRUE)) {
                issues.add("entity [" + entity.get("name")
                        + "] lifecycle declares `on` - the graph is always over the entity's function: EntityStatus relation; remove it");
            }
        }
        if (!issues.isEmpty()) {
            throw new IntentValidationException(issues);
        }
    }

    /**
     * An {@code agree} check names the shared property with {@code onProperty}, never {@code on}: YAML
     * 1.1 resolves a bare {@code on} key to the boolean {@code true}, so the declaration would arrive
     * as the key {@code true}, bind to nothing, and the check would generate with no property to agree
     * on. The proposal that opened #7409 spelled it {@code on}, so authors and the assistant will write
     * it - it is refused by name here, on the raw tree while the spelling still exists, rather than
     * dropped silently.
     *
     * @param tree the raw parsed YAML
     */
    private static void rejectCheckOn(Object tree) {
        if (!(tree instanceof Map<?, ?> root) || !(root.get("entities") instanceof List<?> entities)) {
            return;
        }
        List<String> issues = new ArrayList<>();
        for (Object entityNode : entities) {
            if (!(entityNode instanceof Map<?, ?> entity) || !(entity.get("checks") instanceof List<?> checks)) {
                continue;
            }
            for (Object checkNode : checks) {
                if (checkNode instanceof Map<?, ?> check && (check.containsKey("on") || check.containsKey(Boolean.TRUE))) {
                    issues.add("entity [" + entity.get("name") + "] check [" + check.get("kind")
                            + "] declares `on` - YAML reads a bare `on` as the boolean true, so the key never arrives;"
                            + ("forbidWhen".equals(check.get("kind")) ? " a forbidWhen's verb scope is spelled `verbs`"
                                    : " spell it `onProperty`"));
                }
            }
        }
        if (!issues.isEmpty()) {
            throw new IntentValidationException(issues);
        }
    }

    /**
     * A check's or a picker rule's {@code message:} is ONE text, in the module's default language
     * (issue #7611). Translations live in the module's catalogs
     * ({@code i18n/<locale>/<model>.model.json}, under {@code checks.<key>}) exactly like a label's -
     * never as a per-language map inside the model: that would make every check an N-language block of
     * UI copy, put a translator's edits behind a regen, and leave two sources of truth for one key.
     */
    private static void rejectMessageMaps(Object tree) {
        if (!(tree instanceof Map<?, ?> root) || !(root.get("entities") instanceof List<?> entities)) {
            return;
        }
        List<String> issues = new ArrayList<>();
        for (Object entityNode : entities) {
            if (!(entityNode instanceof Map<?, ?> entity)) {
                continue;
            }
            if (entity.get("checks") instanceof List<?> checks) {
                for (Object checkNode : checks) {
                    if (checkNode instanceof Map<?, ?> check && check.get("message") instanceof Map<?, ?>) {
                        issues.add(messageMapIssue("entity [" + entity.get("name") + "] check [" + check.get("kind") + "]"));
                    }
                }
            }
            if (entity.get("relations") instanceof List<?> relations) {
                for (Object relationNode : relations) {
                    if (relationNode instanceof Map<?, ?> relation && relation.get("pickable") instanceof Map<?, ?> pickable
                            && pickable.get("message") instanceof Map<?, ?>) {
                        issues.add(messageMapIssue("entity [" + entity.get("name") + "] relation [" + relation.get("name") + "] pickable"));
                    }
                }
            }
        }
        if (!issues.isEmpty()) {
            throw new IntentValidationException(issues);
        }
    }

    private static String messageMapIssue(String subject) {
        return subject + " message is a map - a message is one text in the module's default language;"
                + " translate it in the module's catalog `i18n/<locale>/<model>.model.json` under `checks.<key>`"
                + " (the key the generated en-US catalog writes it under), like a label";
    }

    private static void rejectRemovedNumberKeys(Object tree) {
        if (!(tree instanceof Map<?, ?> root)) {
            return;
        }
        List<String> issues = new ArrayList<>();
        if (root.get("entities") instanceof List<?> entities) {
            for (Object entityNode : entities) {
                if (!(entityNode instanceof Map<?, ?> entity) || !(entity.get("fields") instanceof List<?> fields)) {
                    continue;
                }
                for (Object fieldNode : fields) {
                    if (!(fieldNode instanceof Map<?, ?> field) || !(field.get("number") instanceof Map<?, ?> number)) {
                        continue;
                    }
                    String subject = "entity [" + entity.get("name") + "] field [" + field.get("name") + "]";
                    if (number.containsKey("format")) {
                        issues.add(subject + " number declares `format` - removed: a number is prefix + zero-padded sequence, and its"
                                + " shape (prefix, size) is declared in the module's `.numbers` artefact and configured per tenant in"
                                + " the Document Numbering settings, never in the model");
                    }
                    if (number.containsKey("scope")) {
                        issues.add(subject + " number declares `scope` - removed: partition a series with `per: <to-one relation>`"
                                + " (e.g. `per: Company`) instead");
                    }
                    if (number.containsKey("resetOn")) {
                        issues.add(subject + " number declares `resetOn` - removed: sequences are continuous and never auto-reset;"
                                + " a jurisdiction that restarts numbering is an administrator setting the prefix and the next value"
                                + " in the Document Numbering settings");
                    }
                }
            }
        }
        if (!issues.isEmpty()) {
            throw new IntentValidationException(issues);
        }
    }

    /**
     * A report's {@code dashboard:} flag is retired (#8916): a report reaches the dashboard only
     * through its {@code widget:}, and only with a {@code section:} on it, so there is nothing left for
     * the flag to say. It is named here, on the raw tree, rather than left to the generic unknown-key
     * message, so the author is told what replaces it.
     */
    private static void rejectRemovedReportDashboard(Object tree) {
        if (!(tree instanceof Map<?, ?> root) || !(root.get("reports") instanceof List<?> reports)) {
            return;
        }
        List<String> issues = new ArrayList<>();
        for (Object reportNode : reports) {
            if (reportNode instanceof Map<?, ?> report && report.containsKey("dashboard")) {
                issues.add("report [" + report.get("name") + "] declares `dashboard` - removed in #8916: a report reaches the dashboard"
                        + " only through `widget:` with a `section:`; delete the key");
            }
        }
        if (!issues.isEmpty()) {
            throw new IntentValidationException(issues);
        }
    }

    /**
     * A valueless key inside an arrival's {@code accept:} or {@code map:}, or inside a collection's
     * element map, is reported from the raw tree, because the typed mapping drops it: Gson omits a null
     * value, so {@code accept: { type: }} arrives as an EMPTY gate - every message accepted - and
     * {@code map: { email: }} as a field nobody fills. Both are the exact "authored, then silently
     * dropped" outcome this parser refuses everywhere else, and neither is visible once the key is
     * gone.
     *
     * @param tree the raw YAML tree
     * @param issues the collecting issue list
     */
    private static void collectEmptyArrivalValues(Object tree, List<String> issues) {
        if (!(tree instanceof Map<?, ?> root) || !(root.get("inbound") instanceof List<?> arrivals)) {
            return;
        }
        for (Object arrivalNode : arrivals) {
            if (!(arrivalNode instanceof Map<?, ?> arrival)) {
                continue;
            }
            String subject = "inbound [" + arrival.get("name") + "]";
            for (String block : List.of("accept", "map")) {
                if (!(arrival.get(block) instanceof Map<?, ?> declared)) {
                    continue;
                }
                for (Map.Entry<?, ?> entry : declared.entrySet()) {
                    if (entry.getValue() == null) {
                        issues.add(subject + " " + block + " [" + entry.getKey() + "] has no value"
                                + ("accept".equals(block) ? " to gate on" : " - name the envelope key it is filled from"));
                    } else if ("map".equals(block) && entry.getValue() instanceof Map<?, ?> collection
                            && collection.get("map") instanceof Map<?, ?> elementMap) {
                        // A collection's element map is dropped the same way one level down.
                        for (Map.Entry<?, ?> element : elementMap.entrySet()) {
                            if (element.getValue() == null) {
                                issues.add(subject + " map [" + entry.getKey() + "] element [" + element.getKey()
                                        + "] has no value - name the element key it is filled from, or [.] for the element itself");
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * An empty {@code visibleTo: []} is refused on the raw tree: the typed mapping cannot tell it from
     * an absent key, so it would parse into "no restriction at all" - the opposite of what an author
     * who wrote the key meant, and silent. Either list the roles or drop the key.
     *
     * @param tree the raw YAML tree
     */
    private static void rejectEmptyVisibleTo(Object tree) {
        if (!(tree instanceof Map<?, ?> root) || !(root.get("entities") instanceof List<?> entities)) {
            return;
        }
        List<String> issues = new ArrayList<>();
        for (Object entityNode : entities) {
            if (!(entityNode instanceof Map<?, ?> entity) || !(entity.get("fields") instanceof List<?> fields)) {
                continue;
            }
            for (Object fieldNode : fields) {
                if (!(fieldNode instanceof Map<?, ?> field) || !field.containsKey("visibleTo")) {
                    continue;
                }
                Object roles = field.get("visibleTo");
                if (roles == null || (roles instanceof List<?> list && list.isEmpty())) {
                    issues.add("entity [" + entity.get("name") + "] field [" + field.get("name")
                            + "] declares an empty `visibleTo` - list the roles that may see the field, or remove the key"
                            + " (an empty allow-list would leave the field visible to everyone)");
                }
            }
        }
        if (!issues.isEmpty()) {
            throw new IntentValidationException(issues);
        }
    }

    private static void validateNumber(EntityIntent entity, String subject, FieldIntent field, List<String> issues) {
        NumberIntent number = field.getNumber();
        if (field.isPrimaryKey()) {
            issues.add(subject + " is a primary key so it cannot declare number");
            return;
        }
        if (!"string".equalsIgnoreCase(field.getType())) {
            issues.add(subject + " declares number but only a string field can carry a document number (got [" + field.getType() + "])");
        }
        if (isBlank(number.getSeries())) {
            issues.add(subject + " number requires `series`: the series this field draws from (several fields may reference the same"
                    + " series to share one running sequence). Its prefix and width are defined in the module's `.numbers` artefact.");
        }
        String stampOn = number.getStampOn();
        if (!isBlank(stampOn) && !"create".equals(stampOn) && !"issue".equals(stampOn)) {
            issues.add(subject + " number `stampOn` must be `create` or `issue`, got [" + stampOn + "]");
        }
        // `per` partitions the series - each value of the named to-one gets its own sequence. It must be a
        // relation, not a field: the partition identifies a RECORD (the company that owes the range), and a
        // scalar would silently change the partition when someone edits it.
        if (!isBlank(number.getPer())) {
            RelationIntent partition = toOneRelationByName(entity, number.getPer());
            if (partition == null) {
                issues.add(subject + " number `per` [" + number.getPer() + "] is not a to-one relation of [" + entity.getName()
                        + "] - it names the relation whose value partitions the series (e.g. `per: Company`)");
            } else if (partition.isEntityStatus()) {
                issues.add(subject + " number `per` [" + number.getPer() + "] is an EntityStatus - a status must not partition a number"
                        + " series, or the number would depend on the document's state");
            }
        }
    }

    /**
     * The named field formats (#6463). A preset over `pattern`, so each maps to a canonical regex -
     * {@code iban} (#8302) also to the check of its check digits, which no regex can express, and
     * {@code url} (#9249) also to a link wherever the value is shown.
     */
    private static final Set<String> FIELD_FORMATS = Set.of("email", "iban", "url");

    /** The ISO 3166-1 alpha-2 codes a field's {@code countryLabels} may be keyed by. */
    private static final Set<String> ISO_COUNTRIES = Set.of(Locale.getISOCountries());

    /**
     * A field's named {@code format} (#6463): a preset over {@link FieldIntent#getPattern()}. String
     * fields only, for the same reason a raw pattern is - on a numeric property the emitted
     * {@code widgetPattern} is read as the DISPLAY format. Declaring both {@code format} and
     * {@code pattern} is rejected rather than silently resolved: which one wins would be invisible to
     * the author, and both land on the same attribute.
     */
    private static void validateFormat(String subject, FieldIntent field, List<String> issues) {
        String format = field.getFormat()
                             .trim()
                             .toLowerCase();
        if (!FIELD_FORMATS.contains(format)) {
            issues.add(subject + " unknown `format` [" + field.getFormat() + "] - supported: " + FIELD_FORMATS);
            return;
        }
        String type = field.getType() == null ? ""
                : field.getType()
                       .toLowerCase();
        if (!"string".equals(type)) {
            issues.add(subject + " `format` applies to a string field - got type [" + field.getType() + "]");
        }
        if (!isBlank(field.getPattern())) {
            issues.add(subject + " declares both `format` and `pattern` - they set the same validation, so declare one");
        }
    }

    /** The two values a boolean field's {@code labels} name (#8564). */
    private static final List<String> BOOLEAN_LABEL_VALUES = List.of("true", "false");

    /**
     * A boolean field's own words for its two values (#8564): a boolean field only - the words name its
     * {@code true} and {@code false} - and both of them, because a value without a word would read as
     * the shared Yes / No beside a field-specific word for the other. Any other key is refused by the
     * unknown-key walk.
     */
    private static void validateBooleanLabels(String subject, FieldIntent field, List<String> issues) {
        if (!"boolean".equalsIgnoreCase(field.getType())) {
            issues.add(subject + " declares `labels` - they name a boolean's two values, so they apply to a boolean field only - got type ["
                    + field.getType() + "]");
            return;
        }
        for (String value : BOOLEAN_LABEL_VALUES) {
            if (isBlank(field.getLabels()
                             .get(value))) {
                issues.add(subject + " `labels` has no word for [" + value
                        + "] - declare both values, e.g. `labels: { true: Active, false: Inactive }`");
            }
        }
    }

    /**
     * A word in a boolean field's {@code labels} that YAML reads as a boolean itself (#8564): unquoted,
     * {@code Yes}, {@code No}, {@code On}, {@code Off}, {@code True} and {@code False} load as
     * {@code true} / {@code false}, and the typed mapping would turn them into the lower-case words -
     * so the author is asked to quote them, on the raw tree, where the spelling is still known to be
     * lost.
     *
     * @param tree the SnakeYAML-loaded raw tree
     * @param issues the collecting issue list
     */
    private static void collectBooleanLabelWords(Object tree, List<String> issues) {
        if (!(tree instanceof Map<?, ?> root) || !(root.get("entities") instanceof List<?> entities)) {
            return;
        }
        for (Object entityNode : entities) {
            if (!(entityNode instanceof Map<?, ?> entity) || !(entity.get("fields") instanceof List<?> fields)) {
                continue;
            }
            for (Object fieldNode : fields) {
                if (!(fieldNode instanceof Map<?, ?> field) || !(field.get("labels") instanceof Map<?, ?> labels)) {
                    continue;
                }
                for (Map.Entry<?, ?> word : labels.entrySet()) {
                    if (word.getValue() instanceof Boolean) {
                        issues.add("entity [" + entity.get("name") + "] field [" + field.get("name") + "] `labels` word for ["
                                + word.getKey() + "] reads as a YAML boolean - quote it, e.g. `" + word.getKey() + ": \"Yes\"`");
                    }
                }
            }
        }
    }

    /**
     * A field's display {@code label} and its country-scoped variants (#6424).
     *
     * <p>
     * A variant is keyed by an ISO 3166-1 alpha-2 country code, because what resolves it is the
     * tenant's country, not the reader's language - an unknown or misspelled code would simply never
     * match any tenant, so it is refused here rather than silently rendering the base label forever.
     */
    private static void validateLabels(String subject, FieldIntent field, List<String> issues) {
        validateLabels(subject, field.getLabel(), field.getCountryLabels(), issues);
    }

    /**
     * A field's {@code emptyText} (#8605): the text every generated surface prints in place of an empty
     * value. Refused where it could never show, or where it would show in place of something else: a
     * blank text; a boolean (a checkbox reads Yes or No, it is never empty); a uuid (the server issues
     * it on create); the primary key; a required field (the controllers refuse an empty value); a
     * document number (an unstamped one reads as the draft marker); a hidden field (shown nowhere); an
     * aggregate (the totals footer is not a surface the key covers); and the document title or a chat
     * message body (they print as the heading or a bubble, not as a field value).
     */
    private static void validateEmptyText(String subject, FieldIntent field, List<String> issues) {
        String head = subject + " emptyText";
        if (field.getEmptyText()
                 .isBlank()) {
            issues.add(head + " is blank - remove it to keep the em dash");
            return;
        }
        String type = field.getType() == null ? "string"
                : field.getType()
                       .toLowerCase(Locale.ROOT);
        if ("boolean".equals(type)) {
            issues.add(head + " is not allowed on a boolean - a checkbox is never empty, it reads Yes or No");
        }
        if ("uuid".equals(type)) {
            issues.add(head + " is not allowed on a uuid - the server issues it on create, so it is never empty");
        }
        if (field.isPrimaryKey()) {
            issues.add(head + " is not allowed on the primary key - it is never empty");
        }
        if (field.isRequired()) {
            issues.add(head + " is not allowed on a required field - the controllers refuse an empty value, so the text could never show");
        }
        if (field.getNumber() != null) {
            issues.add(head + " is not allowed on a document number - an unstamped number reads as the draft marker");
        }
        if (field.isPlacement("hidden")) {
            issues.add(head + " is not allowed with placement: hidden - the field is shown nowhere");
        }
        if (field.isAggregate()) {
            issues.add(head + " is not allowed on an aggregate - the document totals footer is not a surface emptyText covers");
        }
        if (field.isDocumentTitle() || "DocumentTitle".equalsIgnoreCase(field.getFunction())) {
            issues.add(head + " is not allowed on the document title - it prints as the document's heading, not as a field value");
        }
        if (field.isMessageBody()) {
            issues.add(head + " is not allowed on a chat message body - it prints as a chat bubble, not as a field value");
        }
    }

    /**
     * The same rule for a RELATION's picker caption (#7650): a relation renders a control of its own -
     * the picker, its list column and its details row - and the humanized relation name is as wrong
     * there as a humanized field name is, for the same reason (the identifier was chosen for the model,
     * and a picklist that cannot be named after what it picks reads as the identifier).
     */
    private static void validateLabels(String subject, String label, java.util.Map<String, String> countryLabels, List<String> issues) {
        if (label != null && label.isBlank()) {
            issues.add(subject + " declares a blank `label` - remove it to keep the humanized name");
        }
        for (java.util.Map.Entry<String, String> variant : (countryLabels == null ? java.util.Map.<String, String>of()
                : countryLabels).entrySet()) {
            String country = variant.getKey() == null ? ""
                    : variant.getKey()
                             .trim()
                             .toUpperCase(Locale.ROOT);
            if (!ISO_COUNTRIES.contains(country)) {
                issues.add(subject + " countryLabels declares [" + variant.getKey()
                        + "] which is not an ISO 3166-1 alpha-2 country code (e.g. BG, DE)");
            }
            if (isBlank(variant.getValue())) {
                issues.add(subject + " countryLabels [" + variant.getKey() + "] has no label");
            }
        }
    }

    /**
     * A field's input-format {@code pattern} (#6336): a compilable regex on a string-typed field. The
     * type restriction is not cosmetic - on a numeric property the emitted {@code widgetPattern} is
     * read as the DISPLAY format, so a regex there would silently corrupt how the number renders.
     */
    private static void validatePattern(String subject, FieldIntent field, List<String> issues) {
        String type = field.getType() == null ? ""
                : field.getType()
                       .toLowerCase();
        if (!"string".equals(type) && !"text".equals(type)) {
            issues.add(subject + " `pattern` applies to a string/text field - got type [" + field.getType()
                    + "] (on a numeric field the pattern is the display format, not a regex)");
            return;
        }
        if (field.getPattern()
                 .length() > PATTERN_MAX_LENGTH) {
            issues.add(subject + " `pattern` exceeds " + PATTERN_MAX_LENGTH + " characters");
            return;
        }
        try {
            // Compiled ONLY to validate the developer-authored model source at parse time; the result is
            // discarded and never matched against runtime input, so there is no injection surface here.
            java.util.regex.Pattern.compile(field.getPattern()); // lgtm[java/regex-injection]
        } catch (java.util.regex.PatternSyntaxException ex) {
            issues.add(subject + " `pattern` is not a valid regular expression: " + ex.getDescription());
        }
    }

    /**
     * A field's {@code patternMessage} (#7749): what a value off its {@code pattern} is refused with,
     * instead of the generic sentence that quotes the regex. Refused blank, and without a
     * {@code pattern} to refuse by - it would never be shown.
     */
    private static void validatePatternMessage(String subject, FieldIntent field, List<String> issues) {
        if (field.getPatternMessage()
                 .isBlank()) {
            issues.add(subject + " `patternMessage` is blank - remove it to keep the generic pattern message");
        }
        if (isBlank(field.getPattern())) {
            issues.add(subject
                    + " declares `patternMessage` without a `pattern` - the message is what a value off the pattern is refused with");
        }
    }

    /**
     * The transforms a field's {@code normalize:} may list (#7726); {@code strip} takes its characters.
     */
    private static final Set<String> NORMALIZE_TRANSFORMS = Set.of("trim", "strip", "upper", "lower", "emptyToNull");

    /**
     * A field's {@code normalize:} (#7726). String/text fields only - it rewrites the text the user
     * typed, and nothing else has text to rewrite. Each entry is a bare transform ({@code trim},
     * {@code upper}, {@code lower}, {@code emptyToNull}) or {@code strip:} with the characters it
     * removes; a transform listed twice, both case folds, or a {@code strip} without characters is
     * refused rather than resolved, since which one wins would be invisible to the author.
     * {@code emptyToNull} (#8492) always runs last, wherever it is listed; on a required field it is
     * refused - a required field refuses a blank already (#7719), so the transform could never store
     * the NULL it promises.
     */
    private static void validateNormalize(String subject, FieldIntent field, List<String> issues) {
        String type = field.getType() == null ? ""
                : field.getType()
                       .toLowerCase();
        if (!"string".equals(type) && !"text".equals(type)) {
            issues.add(subject + " `normalize` applies to a string/text field - got type [" + field.getType() + "]");
            return;
        }
        if (field.getNormalize()
                 .isEmpty()) {
            issues.add(subject + " declares an empty `normalize` - list a transform (" + NORMALIZE_TRANSFORMS + ") or remove it");
            return;
        }
        Set<String> seen = new HashSet<>();
        for (Object entry : field.getNormalize()) {
            String transform;
            if (entry instanceof String name) {
                transform = name.trim();
                if ("strip".equals(transform)) {
                    issues.add(subject + " `normalize` lists `strip` without the characters to remove - write `strip: \" -\"`");
                    continue;
                }
            } else if (entry instanceof Map<?, ?> map && map.size() == 1) {
                transform = String.valueOf(map.keySet()
                                              .iterator()
                                              .next());
                Object argument = map.get(transform);
                if (!"strip".equals(transform)) {
                    issues.add(subject + " `normalize` transform [" + transform + "] takes no argument - write it bare");
                    continue;
                }
                if (!(argument instanceof String chars) || chars.isEmpty()) {
                    issues.add(
                            subject + " `normalize` `strip` needs the characters to remove as a non-empty string, e.g. `strip: \" -()\"`");
                    continue;
                }
            } else {
                issues.add(subject + " `normalize` entry [" + entry + "] is neither a transform name nor `strip: <characters>`");
                continue;
            }
            if (!NORMALIZE_TRANSFORMS.contains(transform)) {
                issues.add(subject + " unknown `normalize` transform [" + transform + "] - supported: " + NORMALIZE_TRANSFORMS);
                continue;
            }
            if (!seen.add(transform)) {
                issues.add(subject + " `normalize` lists [" + transform + "] twice");
            }
        }
        if (seen.contains("upper") && seen.contains("lower")) {
            issues.add(subject + " `normalize` lists both `upper` and `lower` - declare one case fold");
        }
        if (seen.contains("emptyToNull") && field.isRequired()) {
            issues.add(subject + " `normalize` lists `emptyToNull` on a required field - a blank is refused there, never stored as NULL;"
                    + " drop `emptyToNull` or `required`");
        }
    }

    /**
     * The determination rule's {@code match} value must be an authored literal that says something.
     *
     * <p>
     * The selector is rendered into the generated posting handler AS a Java literal, so a blank one
     * emits {@code .eq("<Column>", "")} - a lookup that matches no rule row and therefore leaves every
     * source document silently on the unposted worklist, with the intent, the generation and the
     * publish all green. Refused here so the accident is named where it is authored (#7180). A value
     * omitted outright ({@code documentType:} with nothing after it) never reaches this method: the
     * typed mapping drops the null entry, so the empty selector is caught by the single-selector rule
     * above.
     *
     * @param subject the message prefix naming the posting
     * @param match the single-entry match selector
     * @param issues collected validation issues
     */
    private static void validateRuleMatchHasALiteral(String subject, java.util.Map<?, ?> match, List<String> issues) {
        Map.Entry<?, ?> selector = match.entrySet()
                                        .iterator()
                                        .next();
        Object value = selector.getValue();
        if (value == null || String.valueOf(value)
                                   .isBlank()) {
            issues.add(subject + " rule.match [" + selector.getKey()
                    + "] has no value - a determination rule selects on a literal, and an empty one matches no rule row");
        }
    }

    /**
     * The determination rule's {@code match} column must not be a translated one. The selector is a
     * literal authored in the model and compared against the rule row's own column, so the moment that
     * column carries per-language values the match is on a moving target: the read overlay hands the UI
     * the translated value, saving the rule row writes it back into the base column, and from then on
     * the posting silently stops firing - no error, no half-posted document, just nothing (#6545). The
     * column is a key, so it is marked {@code translatable: false} - which is also the fix this message
     * names.
     *
     * @param subject the message prefix identifying the posting
     * @param ruleEntity the determination-rule entity
     * @param match the single-entry match selector
     * @param issues the collected issues, appended to
     */
    private static void validateRuleMatchIsNotTranslated(String subject, EntityIntent ruleEntity, java.util.Map<?, ?> match,
            List<String> issues) {
        if (!ruleEntity.isMultilingual()) {
            return;
        }
        String column = String.valueOf(match.keySet()
                                            .iterator()
                                            .next());
        FieldIntent field = fieldByName(ruleEntity, column);
        if (field != null && field.hasLanguageColumn()) {
            issues.add(subject + " rule.match selects on [" + column + "], a translated property of the multilingual rule entity ["
                    + ruleEntity.getName()
                    + "] - a translated value would silently stop matching the literal; declare `translatable: false` on it");
        }
    }

    /**
     * A field's {@code translatable} marker: the escape hatch that keeps a <b>key</b> out of a
     * multilingual entity's language table (a code a determination rule matches on, a business key an
     * arrival resolves a relation by - #6545). Two ways it cannot mean anything, both refused rather
     * than accepted and ignored: on an entity that keeps no per-language values there is no language
     * table to be left out of, and on a non-character field there is no column in it either. The
     * default is {@code true}, so declaring it explicitly true is a no-op and left alone.
     *
     * @param entity the owning entity
     * @param subject the message prefix identifying the field
     * @param field the field carrying the marker
     * @param issues the collected issues, appended to
     */
    /**
     * The expand/contract declarations of an entity's table (#7635): {@code dropped:} names the former
     * fields and relations whose columns a publish removes, a field's {@code renamedFrom:} the former
     * name whose column it takes over. Both are compared by the COLUMN the name maps to, because that
     * is what would collide in the table: a dropped name or a rename source that is still a field or a
     * relation would drop or move a column the entity still declares, and two fields renamed from one
     * name would both claim its data.
     *
     * @param entity the entity
     * @param issues the issue list to append to
     */
    private static void validateSchemaEvolution(EntityIntent entity, List<String> issues) {
        String subject = "entity [" + entity.getName() + "]";
        Map<String, String> declared = new HashMap<>();
        for (FieldIntent field : entity.getFields()) {
            if (!isBlank(field.getName())) {
                declared.put(IntentNaming.upperSnake(field.getName()), field.getName());
            }
        }
        for (RelationIntent relation : entity.getRelations()) {
            if (!isBlank(relation.getName())) {
                declared.put(IntentNaming.upperSnake(relation.getName()), relation.getName());
            }
        }
        Set<String> dropped = new HashSet<>();
        for (String name : entity.getDropped()) {
            if (isBlank(name)) {
                issues.add(subject + " lists an empty name under `dropped`");
                continue;
            }
            String column = IntentNaming.upperSnake(name.trim());
            if (declared.containsKey(column)) {
                issues.add(subject + " lists [" + name + "] under `dropped` but still declares [" + declared.get(column)
                        + "] - a dropped column is one the entity no longer has");
            } else if (!dropped.add(column)) {
                issues.add(subject + " lists [" + name + "] under `dropped` twice");
            }
        }
        Map<String, String> renameSources = new HashMap<>();
        for (FieldIntent field : entity.getFields()) {
            String renamedFrom = field.getRenamedFrom();
            if (renamedFrom == null || isBlank(field.getName())) {
                continue;
            }
            String fieldSubject = subject + " field [" + field.getName() + "]";
            if (isBlank(renamedFrom)) {
                issues.add(fieldSubject + " declares an empty `renamedFrom`");
                continue;
            }
            String column = IntentNaming.upperSnake(renamedFrom.trim());
            if (column.equals(IntentNaming.upperSnake(field.getName()))) {
                issues.add(fieldSubject + " is `renamedFrom` its own name");
            } else if (declared.containsKey(column)) {
                issues.add(fieldSubject + " is `renamedFrom` [" + renamedFrom + "], which the entity still declares as ["
                        + declared.get(column) + "] - a rename takes over a column no field owns any more");
            } else if (dropped.contains(column)) {
                issues.add(fieldSubject + " is `renamedFrom` [" + renamedFrom + "], which is also listed under `dropped`"
                        + " - the rename would keep the data the drop removes");
            } else if (renameSources.putIfAbsent(column, field.getName()) != null) {
                issues.add(fieldSubject + " is `renamedFrom` [" + renamedFrom + "], as is field [" + renameSources.get(column)
                        + "] - only one field can take over its column");
            }
        }
    }

    private static void validateTranslatable(EntityIntent entity, String subject, FieldIntent field, List<String> issues) {
        if (field.isTranslatable()) {
            return;
        }
        if (!entity.isMultilingual()) {
            issues.add(subject + " declares `translatable: false` but [" + entity.getName()
                    + "] is not multilingual - there is no language table to keep the field out of");
        }
        String type = field.getType() == null ? "string"
                : field.getType()
                       .toLowerCase(Locale.ROOT);
        if (!"string".equals(type) && !"text".equals(type)) {
            issues.add(subject + " declares `translatable: false` on a [" + field.getType()
                    + "] field - only a string/text property is ever translated");
        }
    }

    private static void validateDependsOn(EntityIntent entity, String subject, DependsOnIntent dependsOn, RelationIntent ownRelation,
            java.util.Map<String, EntityIntent> byName, List<String> issues) {
        String triggerName = dependsOn.getRelation();
        if (triggerName == null || triggerName.isBlank()) {
            issues.add(subject + " dependsOn requires `relation`: the sibling to-one relation that triggers it");
            return;
        }
        // A dotted `relation` is the header-mediated form (#6358): the trigger is not a sibling of this
        // entity but a to-one of the open document header, reached through the composition parent.
        if (triggerName.indexOf('.') >= 0) {
            validateHeaderMediatedDependsOn(entity, subject, dependsOn, ownRelation, triggerName, byName, issues);
            return;
        }
        if (ownRelation != null && triggerName.equals(ownRelation.getName())) {
            issues.add(subject + " dependsOn cannot reference itself as the trigger");
            return;
        }
        RelationIntent trigger = toOneRelationByName(entity, triggerName);
        if (trigger == null) {
            issues.add(subject + " dependsOn relation [" + triggerName + "] is not a to-one relation of [" + entity.getName() + "]");
            return;
        }
        if (trigger.isEntityStatus()) {
            issues.add(subject + " dependsOn relation [" + triggerName + "] is an EntityStatus (a read-only badge) so it cannot trigger");
        }
        if (ownRelation == null) {
            // A scalar field is auto-populated - it needs the source property and has no option list.
            if (!dependsOn.hasValueFrom()) {
                issues.add(subject + " dependsOn requires `valueFrom`: the trigger target's property to copy the value from");
            }
            if (dependsOn.getFilterBy() != null && !dependsOn.getFilterBy()
                                                             .isBlank()) {
                issues.add(subject + " dependsOn `filterBy` applies only to a relation (a dropdown) - a field has no option list");
            }
        } else if (!dependsOn.hasValueFrom() && isBlank(dependsOn.getFilterBy())) {
            issues.add(subject + " dependsOn requires `valueFrom` and/or `filterBy` - with neither, the filter would compare the target's"
                    + " primary key against the trigger's primary key");
        }
        // The conditional valueFrom form (#6358): { by, cases, default? } - fields only.
        java.util.Map<String, Object> conditional = dependsOn.getValueFromConditional();
        if (conditional != null) {
            if (ownRelation != null) {
                issues.add(subject + " dependsOn conditional valueFrom is supported on a field (auto-populate), not on a relation");
            } else {
                validateConditionalValueFrom(entity, subject, conditional, trigger, byName, issues);
            }
        }
        // valueFrom lives on the TRIGGER's target entity; filterBy on the OWNING relation's target.
        validateDependsOnProperty(subject, "valueFrom", dependsOn.getValueFrom(), trigger, byName, issues);
        if (ownRelation != null) {
            validateDependsOnProperty(subject, "filterBy", dependsOn.getFilterBy(), ownRelation, byName, issues);
        }
    }

    /**
     * The header-mediated trigger form (#6358): {@code relation: <composition parent>.<header to-one>}
     * on a document ITEM field, so the line defaults a value from a record the DOCUMENT points at (the
     * canonical case: a line discount defaulting from the header partner's standard discount). The
     * trigger lives on the header, so there is no option list to cascade - fields only, and
     * {@code valueFrom} is mandatory exactly as for a sibling-triggered field.
     */
    private static void validateHeaderMediatedDependsOn(EntityIntent entity, String subject, DependsOnIntent dependsOn,
            RelationIntent ownRelation, String triggerName, java.util.Map<String, EntityIntent> byName, List<String> issues) {
        if (ownRelation != null) {
            issues.add(subject + " dependsOn header-mediated `relation` [" + triggerName
                    + "] is supported on a field (auto-populate), not on a relation - the header's selection cannot filter this dropdown");
            return;
        }
        String[] segments = triggerName.split("\\.");
        if (segments.length != 2) {
            issues.add(subject + " dependsOn `relation` [" + triggerName
                    + "] must be `<composition parent relation>.<header to-one relation>`");
            return;
        }
        RelationIntent compositionParent = compositionParentRelation(entity, segments[0]);
        if (compositionParent == null) {
            issues.add(subject + " dependsOn `relation` [" + triggerName + "]: [" + segments[0]
                    + "] is not the composition parent relation of [" + entity.getName() + "]");
            return;
        }
        if (!dependsOn.hasValueFrom()) {
            issues.add(subject + " dependsOn requires `valueFrom`: the property to copy from the header's [" + segments[1] + "] record");
        }
        if (!isBlank(dependsOn.getFilterBy())) {
            issues.add(subject + " dependsOn `filterBy` applies only to a relation (a dropdown) - a field has no option list");
        }
        if (compositionParent.isCrossModel()) {
            return; // the header lives in another model - resolved at generation time
        }
        EntityIntent header = byName.get(compositionParent.getTo());
        if (header == null) {
            return; // the dangling composition target is reported separately
        }
        RelationIntent trigger = toOneRelationByName(header, segments[1]);
        if (trigger == null) {
            issues.add(subject + " dependsOn `relation` [" + triggerName + "]: [" + segments[1] + "] is not a to-one relation of ["
                    + compositionParent.getTo() + "]");
            return;
        }
        if (trigger.isEntityStatus()) {
            issues.add(subject + " dependsOn relation [" + triggerName + "] is an EntityStatus (a read-only badge) so it cannot trigger");
        }
        java.util.Map<String, Object> conditional = dependsOn.getValueFromConditional();
        if (conditional != null) {
            validateConditionalValueFrom(entity, subject, conditional, trigger, byName, issues);
        }
        validateDependsOnProperty(subject, "valueFrom", dependsOn.getValueFrom(), trigger, byName, issues);
    }

    /**
     * The composition parent relation of an item entity by name, or null when the entity has no such
     * relation - i.e. the name does not denote the open document header.
     */
    private static RelationIntent compositionParentRelation(EntityIntent entity, String name) {
        for (RelationIntent relation : entity.getRelations()) {
            if (relation.isComposition() && name.equals(relation.getName())) {
                return relation;
            }
        }
        return null;
    }

    /**
     * The conditional {@code valueFrom: { by, cases, default? }} form (#6358): {@code by} is a 1-3
     * segment classifier path - an own property, a one-hop {@code <OwnRelation>.<property>}, or (on a
     * composition item) a path starting at the composition parent relation, i.e. the open document
     * header; {@code cases} maps classifier literals to properties of the TRIGGER's target (validated
     * like a plain {@code valueFrom}); {@code default} is the optional no-match property.
     */
    private static void validateConditionalValueFrom(EntityIntent entity, String subject, java.util.Map<String, Object> conditional,
            RelationIntent trigger, java.util.Map<String, EntityIntent> byName, List<String> issues) {
        for (Object key : conditional.keySet()) {
            if (!"by".equals(key) && !"cases".equals(key) && !"default".equals(key)) {
                issues.add(subject + " dependsOn conditional valueFrom supports `by`, `cases` and `default` - got [" + key + "]");
            }
        }
        Object casesValue = conditional.get("cases");
        if (!(casesValue instanceof java.util.Map) || ((java.util.Map<?, ?>) casesValue).isEmpty()) {
            issues.add(subject + " dependsOn conditional valueFrom requires `cases`: a non-empty `<classifier literal>: <property>` map");
        } else {
            for (Object property : ((java.util.Map<?, ?>) casesValue).values()) {
                validateDependsOnProperty(subject, "cases", String.valueOf(property), trigger, byName, issues);
            }
        }
        Object defaultValue = conditional.get("default");
        if (defaultValue != null) {
            validateDependsOnProperty(subject, "default", String.valueOf(defaultValue), trigger, byName, issues);
        }
        Object by = conditional.get("by");
        if (!(by instanceof String) || ((String) by).isBlank()) {
            issues.add(subject + " dependsOn conditional valueFrom requires `by`: the classifier path");
            return;
        }
        String[] segments = ((String) by).split("\\.");
        // Resolve the path start: an own property (1 segment), an own to-one (2 segments), or the
        // composition parent relation - the open document header (2-3 segments, items only).
        String first = segments[0];
        RelationIntent compositionParent = compositionParentRelation(entity, first);
        if (compositionParent != null) {
            EntityIntent header = compositionParent.isCrossModel() ? null : byName.get(compositionParent.getTo());
            if (segments.length == 2) {
                requirePathProperty(subject, by, segments[1], header, compositionParent.getTo(), issues);
            } else if (segments.length == 3) {
                RelationIntent headerRelation = header == null ? null : toOneRelationByName(header, segments[1]);
                if (header != null && headerRelation == null) {
                    issues.add(subject + " dependsOn `by` [" + by + "]: [" + segments[1] + "] is not a to-one relation of ["
                            + compositionParent.getTo() + "]");
                } else if (headerRelation != null && !headerRelation.isCrossModel()) {
                    requirePathProperty(subject, by, segments[2], byName.get(headerRelation.getTo()), headerRelation.getTo(), issues);
                }
            } else {
                issues.add(subject + " dependsOn `by` [" + by + "]: a header-started path needs a header property" + " (`" + first
                        + ".<property>` or `" + first + ".<Relation>.<property>`)");
            }
            return;
        }
        if (segments.length == 1) {
            if (fieldByName(entity, first) == null && toOneRelationByName(entity, first) == null) {
                issues.add(subject + " dependsOn `by` [" + by + "] is not a field or to-one relation of [" + entity.getName() + "]");
            }
        } else if (segments.length == 2) {
            RelationIntent hop = toOneRelationByName(entity, first);
            if (hop == null) {
                issues.add(subject + " dependsOn `by` [" + by + "]: [" + first + "] is not a to-one relation of [" + entity.getName()
                        + "] (or the composition parent relation of an item)");
            } else if (!hop.isCrossModel()) {
                requirePathProperty(subject, by, segments[1], byName.get(hop.getTo()), hop.getTo(), issues);
            }
        } else {
            issues.add(subject + " dependsOn `by` [" + by + "]: a 3-segment path must start at the composition parent relation");
        }
    }

    private static void requirePathProperty(String subject, Object path, String property, EntityIntent target, String targetName,
            List<String> issues) {
        if (target == null) {
            return; // dangling/cross-model target reported (or validated) elsewhere
        }
        if (fieldByName(target, property) == null && toOneRelationByName(target, property) == null) {
            issues.add(subject + " dependsOn `by` [" + path + "]: [" + property + "] is not a field or to-one relation of [" + targetName
                    + "]");
        }
    }

    private static void validateDependsOnProperty(String subject, String attribute, String property, RelationIntent targetRelation,
            java.util.Map<String, EntityIntent> byName, List<String> issues) {
        if (property == null || property.isBlank() || targetRelation.isCrossModel()) {
            return;
        }
        EntityIntent target = byName.get(targetRelation.getTo());
        if (target == null) {
            return; // the dangling relation target is reported separately
        }
        if (fieldByName(target, property) == null && toOneRelationByName(target, property) == null) {
            issues.add(subject + " dependsOn " + attribute + " [" + property + "] is not a field or to-one relation of ["
                    + targetRelation.getTo() + "]");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static void validateProcesses(IntentModel model, Set<String> entityNames, List<String> issues) {
        Set<String> processNames = new HashSet<>();
        java.util.Map<String, EntityIntent> byName = new java.util.HashMap<>();
        for (EntityIntent entity : model.getEntities()) {
            if (entity.getName() != null) {
                byName.put(entity.getName(), entity);
            }
        }
        for (ProcessIntent process : model.getProcesses()) {
            if (process.getName() == null || process.getName()
                                                    .isBlank()) {
                issues.add("process has no name");
                continue;
            }
            if (!processNames.add(process.getName())) {
                issues.add("duplicate process [" + process.getName() + "]");
            }
            int triggerEvents = 0;
            String triggerEntity = null;
            for (String kind : EVENT_KINDS) {
                Object target = process.getTrigger()
                                       .get(kind);
                if (target != null) {
                    triggerEvents++;
                    triggerEntity = target.toString();
                    if (!entityNames.contains(target.toString())) {
                        issues.add("process [" + process.getName() + "] trigger " + kind + " references unknown entity [" + target + "]");
                    }
                }
            }
            if (triggerEvents > 1) {
                issues.add("process [" + process.getName()
                        + "] trigger must declare at most one of onCreate/onUpdate/onDelete/onTransition/onNotifyFailed");
            }
            // An optional businessKey flags which trigger-entity field becomes the started process
            // instance's BPM business key; it must be a field of the triggered entity.
            Object businessKey = process.getTrigger()
                                        .get("businessKey");
            FieldIntent businessKeyField = null;
            if (businessKey != null) {
                if (triggerEntity == null) {
                    issues.add("process [" + process.getName()
                            + "] trigger declares businessKey but no onCreate/onUpdate/onDelete/onTransition event to start on");
                } else {
                    EntityIntent triggered = byName.get(triggerEntity);
                    businessKeyField = triggered == null ? null : fieldByName(triggered, businessKey.toString());
                    if (triggered != null && businessKeyField == null) {
                        issues.add("process [" + process.getName() + "] trigger businessKey [" + businessKey + "] is not a field of ["
                                + triggerEntity + "]");
                    }
                }
            }
            // An optional businessKeyStrategy mints the businessKey field's value when blank. Only
            // "timestamp" (a yyyyMMddHHmmss string) is supported today, and it needs a string field.
            Object strategy = process.getTrigger()
                                     .get("businessKeyStrategy");
            if (strategy != null) {
                if (!"timestamp".equals(strategy.toString())) {
                    issues.add("process [" + process.getName() + "] trigger businessKeyStrategy [" + strategy
                            + "] is not supported (supported: timestamp)");
                } else if (businessKey == null) {
                    issues.add("process [" + process.getName() + "] trigger businessKeyStrategy needs a businessKey field to populate");
                } else if (businessKeyField != null && businessKeyField.getType() != null && !"string".equals(businessKeyField.getType())
                        && !"text".equals(businessKeyField.getType())) {
                    issues.add("process [" + process.getName() + "] trigger businessKey field [" + businessKey
                            + "] must be a string/text field to hold a generated timestamp");
                }
            }
            Set<String> stepNames = new HashSet<>();
            for (StepIntent step : process.getSteps()) {
                if (step.getName() == null || step.getName()
                                                  .isBlank()) {
                    issues.add("process [" + process.getName() + "] has a step with no name");
                    continue;
                }
                if (!stepNames.add(step.getName())) {
                    issues.add("process [" + process.getName() + "] declares step [" + step.getName() + "] twice");
                }
                if (step.getKind() != null && !STEP_KINDS.contains(step.getKind())) {
                    issues.add(
                            "process [" + process.getName() + "] step [" + step.getName() + "] has unknown kind [" + step.getKind() + "]");
                }
                validateStepArgs(process, step, issues);
            }
            validateDecisionTargets(process, issues);
            validateSetFieldSteps(process, triggerEntity, byName, model, issues);
            validateWaitSteps(process, triggerEntity, byName, issues);
            validateUserTaskTimers(process, triggerEntity, byName, issues);
            validateStepResilience(process, issues);
            validateProcessVars(process, issues);
            validateAbortOn(process, triggerEntity, byName, issues);
            validateWhenDeleted(process, triggerEntity, byName, issues);
            validateParallelSteps(process, issues);
            validateTaskFormActions(process, model, issues);
            validateTaskAssigneePaths(process, triggerEntity, byName, model, issues);
            validateTaskSeparation(process, model, issues);
            validateTaskClaim(process, triggerEntity, byName, issues);
        }
    }

    /**
     * A user task's {@code separateFrom} names the user tasks of the same process whose completer may
     * not complete it (a name or a list, {@code []} for none), and {@code extraRoles: true} lets the
     * deployment's {@code access.extraRoles} take it (issue #8111). A name that is not another user
     * task would separate the task from nothing, so it is refused rather than dropped. The reserved
     * name {@code personal} is the record's owner, resolved as for {@code assignee: personal} - who the
     * record is for, kept off its approval when no task before it was theirs (issue #8560) - and is
     * refused when the trigger entity has no personal relation to resolve that owner from.
     */
    private static void validateTaskSeparation(ProcessIntent process, IntentModel model, List<String> issues) {
        Set<String> userTasks = new HashSet<>();
        for (StepIntent step : process.getSteps()) {
            if ((step.getKind() == null || "userTask".equals(step.getKind())) && step.getName() != null) {
                userTasks.add(step.getName());
            }
        }
        for (StepIntent step : process.getSteps()) {
            if (step.getArgs() == null || !userTasks.contains(step.getName())) {
                continue;
            }
            String subject = "process [" + process.getName() + "] step [" + step.getName() + "]";
            Object extraRoles = step.getArgs()
                                    .get("extraRoles");
            if (extraRoles != null && !(extraRoles instanceof Boolean)) {
                issues.add(subject + " extraRoles must be true or false");
            }
            Object separateFrom = step.getArgs()
                                      .get("separateFrom");
            List<?> names = separateFrom instanceof List<?> list ? list : separateFrom == null ? List.of() : List.of(separateFrom);
            for (Object name : names) {
                String other = String.valueOf(name)
                                     .trim();
                if (SEPARATE_FROM_PERSONAL.equals(other)) {
                    if (!triggerHasPersonalOwner(process, model)) {
                        issues.add(subject + " separateFrom names [" + SEPARATE_FROM_PERSONAL
                                + "] but the trigger entity has no personal relation to resolve the owner from");
                    }
                } else if (other.equals(step.getName()) || !userTasks.contains(other)) {
                    issues.add(subject + " separateFrom names [" + other + "], which is not another user task of the process");
                }
            }
        }
    }

    /** Whether the process's trigger entity has a {@code personal: true} relation naming its owner. */
    private static boolean triggerHasPersonalOwner(ProcessIntent process, IntentModel model) {
        String triggerEntity = triggerEntityName(process);
        EntityIntent target = triggerEntity == null ? null : entityByNameInsensitive(model, triggerEntity);
        return target != null && target.getRelations() != null && target.getRelations()
                                                                        .stream()
                                                                        .anyMatch(RelationIntent::isPersonal);
    }

    /**
     * A user task's {@code onClaim} / {@code onUnclaim} (issue #8461) move the trigger record into a
     * status while the task is claimed and back when it is unclaimed, so a {@code forbidWhen} on the
     * record's lines freezes them while the approver decides. Each is {@code { setRelationField, value
     * }} on a to-one relation of the trigger record itself, and the two come together: a claim with no
     * unclaim would leave an unclaimed record in the claim status with nobody deciding it, and an
     * unclaim alone writes a status nothing ever left.
     */
    private static void validateTaskClaim(ProcessIntent process, String triggerEntity, Map<String, EntityIntent> byName,
            List<String> issues) {
        EntityIntent trigger = triggerEntity == null ? null : byName.get(triggerEntity);
        for (StepIntent step : process.getSteps()) {
            if (step.getArgs() == null || (step.getKind() != null && !"userTask".equals(step.getKind()))) {
                continue;
            }
            Object onClaim = step.getArgs()
                                 .get(ClaimSupport.ON_CLAIM);
            Object onUnclaim = step.getArgs()
                                   .get(ClaimSupport.ON_UNCLAIM);
            if (onClaim == null && onUnclaim == null) {
                continue;
            }
            String subject = "process [" + process.getName() + "] step [" + step.getName() + "]";
            if (onClaim == null || onUnclaim == null) {
                issues.add(subject + " declares " + (onClaim == null ? ClaimSupport.ON_UNCLAIM : ClaimSupport.ON_CLAIM) + " without "
                        + (onClaim == null ? ClaimSupport.ON_CLAIM : ClaimSupport.ON_UNCLAIM)
                        + " - a claim moves the record and an unclaim moves it back, so both are declared");
                continue;
            }
            if (trigger == null) {
                issues.add(subject + " declares onClaim/onUnclaim but the process has no trigger entity to write them on");
                continue;
            }
            String claimRelation = validateClaimWrite(subject, ClaimSupport.ON_CLAIM, onClaim, trigger, issues);
            String unclaimRelation = validateClaimWrite(subject, ClaimSupport.ON_UNCLAIM, onUnclaim, trigger, issues);
            if (claimRelation != null && unclaimRelation != null && !claimRelation.equals(unclaimRelation)) {
                issues.add(subject + " onClaim writes [" + claimRelation + "] but onUnclaim writes [" + unclaimRelation
                        + "] - an unclaim moves back the relation the claim moved");
            } else if (claimRelation != null && unclaimRelation != null && String.valueOf(((Map<?, ?>) onClaim).get("value"))
                                                                                 .equals(String.valueOf(
                                                                                         ((Map<?, ?>) onUnclaim).get("value")))) {
                issues.add(subject + " onClaim and onUnclaim set the same value - a claim holds the record in another status than the"
                        + " one it waits in");
            }
        }
    }

    /**
     * One half of a claim declaration: a map naming a to-one relation of the trigger record and the
     * integer seed id it is set to (a seeded name is already resolved to its id).
     *
     * @return the relation written, or null when the half is refused
     */
    private static String validateClaimWrite(String subject, String key, Object write, EntityIntent trigger, List<String> issues) {
        if (!(write instanceof Map<?, ?> map)) {
            issues.add(subject + " " + key + " must be a map { setRelationField: <relation>, value: <status> }");
            return null;
        }
        Object relation = map.get("setRelationField");
        Object value = map.get("value");
        if (relation == null || String.valueOf(relation)
                                      .isBlank()) {
            issues.add(subject + " " + key + " must name the relation it writes (setRelationField)");
            return null;
        }
        String name = String.valueOf(relation)
                            .trim();
        boolean valid = true;
        if (toOneRelationByName(trigger, name) == null) {
            issues.add(subject + " " + key + " setRelationField [" + name + "] is not a manyToOne/oneToOne relation of ["
                    + trigger.getName() + "]");
            valid = false;
        }
        if (value == null || parseSeedId(String.valueOf(value)) == null) {
            issues.add(subject + " " + key + " value [" + value + "] must be a seeded status name or an integer record id");
            valid = false;
        }
        return valid ? name : null;
    }

    /**
     * A step's {@code args:} is a map, so - unlike every typed node - its keys cannot be reflected off
     * a model class: they are AUTHORED per kind in {@link #STEP_ARGS_BY_KIND}, and anything else is an
     * error rather than a silent drop. Both shapes are caught: a key no kind knows ({@code assigne})
     * and a key that belongs to another kind ({@code timeout} on a serviceTask, {@code if} on a user
     * task) - the second is the same silent drop, since the step simply does not read it.
     *
     * <p>
     * Keys whose wrong-kind use already has a dedicated, better-worded check ({@code setField} and
     * friends, whose validators explain what they need) are not re-reported here; they stay in the
     * vocabulary so they are never called unknown.
     *
     * <p>
     * The three authored maps nested inside {@code args} are checked too: a boundary timer's {@code {
     * after|until, then }} and the reusable notify block, whose vocabulary is
     * {@link NotificationIntent#BLOCK_KEYS} - the set its own reader consults. A delegate's
     * {@code fields:} stays opaque: those keys are the delegate's field names, not the DSL's.
     */
    private static void validateStepArgs(ProcessIntent process, StepIntent step, List<String> issues) {
        Map<String, Object> args = step.getArgs();
        if (args == null || args.isEmpty()) {
            return;
        }
        String kind = step.getKind() == null ? "userTask" : step.getKind();
        Set<String> allowed = STEP_ARGS_BY_KIND.get(kind);
        if (allowed == null) {
            return; // an unknown kind is reported on its own; every arg would be noise on top of it
        }
        String subject = "process [" + process.getName() + "] step [" + step.getName() + "]";
        for (Map.Entry<String, Object> arg : args.entrySet()) {
            String key = arg.getKey();
            if (allowed.contains(key)) {
                validateNestedStepArg(subject, key, arg.getValue(), issues);
                continue;
            }
            if (!KNOWN_STEP_ARGS.contains(key)) {
                issues.add(subject + " declares unknown arg [" + key + "]" + UnknownKeyValidator.suggestion(key, allowed));
            } else if (!STEP_ARGS_CHECKED_BY_KIND_ELSEWHERE.contains(key)) {
                issues.add(subject + " declares arg [" + key + "] but is a " + kind + " - " + key + " is " + kindsAccepting(key)
                        + " argument");
            }
        }
    }

    /**
     * The kinds an arg is valid on, as the tail of "... is a userTask / a decision or a wait argument".
     */
    private static String kindsAccepting(String key) {
        List<String> kinds = new ArrayList<>();
        for (Map.Entry<String, Set<String>> entry : STEP_ARGS_BY_KIND.entrySet()) {
            if (entry.getValue()
                     .contains(key)) {
                kinds.add(entry.getKey());
            }
        }
        java.util.Collections.sort(kinds);
        return kinds.size() == 1 ? "a " + kinds.get(0) : "a " + String.join(" / ", kinds);
    }

    /**
     * The authored maps nested in a step's args: the two boundary timers, the retry cycle and the
     * notify block.
     */
    private static void validateNestedStepArg(String subject, String key, Object value, List<String> issues) {
        if (!(value instanceof Map<?, ?> map)) {
            return; // shape is the business of the feature's own validator
        }
        Set<String> vocabulary = switch (key) {
            case "timeout" -> Set.of("after", "then");
            case "expire" -> Set.of("until", "then");
            case "retry" -> Set.of("count", "every");
            case "notify" -> NotificationIntent.BLOCK_KEYS;
            case "onClaim", "onUnclaim" -> Set.of("setRelationField", "value");
            default -> null;
        };
        if (vocabulary == null) {
            return;
        }
        for (Object nested : map.keySet()) {
            String name = String.valueOf(nested);
            if (!vocabulary.contains(name)) {
                issues.add(subject + " " + key + " declares unknown key [" + name + "]" + UnknownKeyValidator.suggestion(name, vocabulary));
            }
        }
    }

    /**
     * A user task is a <b>decision point</b> exactly when its form offers more than one completing
     * action (e.g. Approve / Reject - the auto-added {@code close} button never completes the task). In
     * that case the task must be <b>immediately followed by a decision</b> that branches on the chosen
     * {@code action}, or the extra buttons would all funnel into the same linear successor and do
     * nothing different - almost always an authoring mistake. A single-action task (e.g. {@code issue})
     * needs no decision: it flows on linearly (typically to a status {@code setField} and the next user
     * task). Enforced so the author sees, at parse time, what the chosen actions actually do.
     */
    /**
     * A {@code kind: parallel} step forks over {@code args.branches} (at least two declared steps, run
     * concurrently) and joins before {@code args.next}. Each branch is a <b>chain</b>: it continues
     * through its steps' own routing ({@code next}, a decision's {@code then}/{@code else}, a boundary
     * timer's {@code then}) and may itself be a nested {@code parallel}. Everything reachable that way
     * is the branch <b>region</b> ({@link ProcessParallelSupport#regions}), and the rules make the
     * region a closed sub-flow:
     *
     * <ul>
     * <li>a step with no routing at all is a branch terminal and joins implicitly; the literal
     * {@code join} converges on the join explicitly, and means nothing outside a branch;
     * <li>{@code end} is not reachable from inside a branch - a token that ends there never arrives at
     * the join, and the instance hangs on it forever;
     * <li>no step belongs to two branches - a step entered by two concurrent tokens would run twice and
     * still leave the join waiting;
     * <li>nothing outside a branch may route into one, which is also how "a branch routed to the fork's
     * own {@code next} instead of converging on {@code join}" surfaces;
     * <li>a top-level fork needs a {@code next} (a declared step or {@code end}) on the main flow; a
     * nested fork may omit it, and then joins into its own enclosing join.
     * </ul>
     */
    private static void validateParallelSteps(ProcessIntent process, List<String> issues) {
        Map<String, StepIntent> byName = new HashMap<>();
        for (StepIntent step : process.getSteps()) {
            if (step.getName() != null) {
                byName.put(step.getName(), step);
            }
        }
        ProcessParallelSupport.Regions regions = ProcessParallelSupport.regions(process.getSteps());
        String prefix = "process [" + process.getName() + "] ";
        for (StepIntent step : process.getSteps()) {
            if (!ProcessParallelSupport.isParallel(step)) {
                continue;
            }
            String subject = prefix + "parallel [" + step.getName() + "]";
            Map<String, Object> args = step.getArgs() == null ? Map.of() : step.getArgs();
            List<?> branches = args.get("branches") instanceof List<?> list ? list : List.of();
            if (branches.size() < 2) {
                issues.add(subject + " needs a `branches` list of at least two step names");
            }
            boolean nested = regions.contains(step.getName());
            String nextStep = trimmedOrNull(args.get("next"));
            if (nextStep == null && !nested) {
                issues.add(subject + " needs a `next` step to join into");
            } else if (nextStep != null && !nested && !"end".equalsIgnoreCase(nextStep) && !byName.containsKey(nextStep)) {
                issues.add(subject + " next [" + nextStep + "] is not a declared step or `end`");
            }
            Set<String> declared = new HashSet<>();
            for (Object branchRaw : branches) {
                String branch = String.valueOf(branchRaw);
                if (!declared.add(branch)) {
                    issues.add(subject + " lists branch [" + branch + "] twice");
                }
                if (branch.equals(step.getName())) {
                    issues.add(subject + " lists itself as a branch");
                } else if (!byName.containsKey(branch)) {
                    issues.add(subject + " branch [" + branch + "] is not a declared step");
                }
            }
        }
        for (String shared : regions.shared()) {
            issues.add(prefix + "step [" + shared + "] is reachable from more than one parallel branch - a step run by two"
                    + " concurrent tokens runs twice and still leaves the join waiting");
        }
        validateParallelRouting(process, byName, regions, issues);
    }

    /**
     * Validate every step's routing against the parallel branch regions: {@code join} is meaningful
     * only inside a branch, a branch may never reach the process end event, and nothing outside a
     * branch may point into one (see {@link #validateParallelSteps} for why).
     */
    private static void validateParallelRouting(ProcessIntent process, Map<String, StepIntent> byName,
            ProcessParallelSupport.Regions regions, List<String> issues) {
        String prefix = "process [" + process.getName() + "] ";
        for (StepIntent step : process.getSteps()) {
            if (step.getName() == null) {
                continue;
            }
            String join = regions.joinOf(step.getName());
            String subject = prefix + "step [" + step.getName() + "]";
            if (ProcessParallelSupport.JOIN_TARGET.equalsIgnoreCase(step.getName())) {
                issues.add(subject + " uses the reserved name `join` - that is the routing literal for a parallel branch's join gateway");
            }
            if (join != null && "end".equalsIgnoreCase(step.getKind())) {
                issues.add(subject + " is an `end` step inside a parallel branch - a branch must reach its join, so route to"
                        + " `join` and end after the fork instead");
            }
            for (String target : ProcessParallelSupport.routingTargets(step)) {
                if (ProcessParallelSupport.JOIN_TARGET.equalsIgnoreCase(target)) {
                    if (join == null) {
                        issues.add(subject + " routes to `join`, which is only valid inside a parallel branch");
                    }
                } else if (join == null && regions.contains(target)) {
                    // A branch absorbs whatever its steps route to, so a step still on the main flow
                    // pointing into a branch means the two claims collide. The fork's own `next` is the
                    // common case (a branch routed to it instead of converging on `join`) - and reporting
                    // it from the fork names both halves of the mistake.
                    issues.add(ProcessParallelSupport.isParallel(step)
                            ? prefix + "parallel [" + step.getName() + "] next [" + target + "] is also reachable from inside one of its"
                                    + " branches - a branch converges on `join`, it must not route to the fork's own `next`"
                            : subject + " routes to [" + target + "], which is inside a parallel branch - a branch is entered through its"
                                    + " fork only");
                } else if (join != null && isEndStep(target, byName)) {
                    issues.add(subject + " routes to `end` from inside a parallel branch - the join would wait for a token that"
                            + " never arrives; route to `join` instead");
                }
            }
        }
    }

    /** Whether a routing target is the process end event: the literal {@code end} or an `end` step. */
    private static boolean isEndStep(String target, Map<String, StepIntent> byName) {
        StepIntent step = byName.get(target);
        return "end".equalsIgnoreCase(target) || (step != null && "end".equalsIgnoreCase(step.getKind()));
    }

    /**
     * A routing target that names no step: the literal {@code end} (the process end event) or
     * {@code join} (the enclosing parallel branch's join gateway). Where {@code join} is actually
     * allowed is checked by {@link #validateParallelRouting} - it is only meaningful inside a branch.
     */
    private static boolean isRoutingLiteral(String target) {
        return "end".equalsIgnoreCase(target) || ProcessParallelSupport.JOIN_TARGET.equalsIgnoreCase(target);
    }

    /** A trimmed non-empty string form of a raw arg value, or {@code null}. */
    private static String trimmedOrNull(Object value) {
        if (value == null) {
            return null;
        }
        String text = value.toString()
                           .trim();
        return text.isEmpty() ? null : text;
    }

    /** The entity a process trigger starts on (onCreate/onUpdate/onDelete target), or null. */
    private static String triggerEntityName(ProcessIntent process) {
        if (process.getTrigger() == null) {
            return null;
        }
        for (String kind : EVENT_KINDS) {
            Object target = process.getTrigger()
                                   .get(kind);
            if (target != null) {
                return target.toString();
            }
        }
        return null;
    }

    private static EntityIntent entityByNameInsensitive(IntentModel model, String name) {
        for (EntityIntent entity : model.getEntities()) {
            if (name.equalsIgnoreCase(entity.getName())) {
                return entity;
            }
        }
        return null;
    }

    /**
     * A map-shaped {@code assignee: { path: employee.manager, fallback: manager }} routes a user task
     * to the person a relation walk off the trigger record names. Every hop is checked here so a
     * dangling segment fails Generate rather than the running process: each segment must be a to-one
     * relation (the first of the trigger entity, each further one of the previous target), a
     * cross-model relation may only be the last hop (a projection carries no relations to walk on), and
     * the walk must end at an entity declaring {@code identity} - the same mapping the personal
     * surfaces use to turn a record into a login. A cross-model terminal target's identity lives in the
     * owner's {@code .model} and is checked at generation time instead, exactly as a cross-model
     * {@code personal} owner relation is.
     * <p>
     * {@code fallback} is required: it names the candidate group that keeps the task claimable when the
     * walk resolves to nobody, which is what stops an unresolvable path from minting a task no one can
     * see.
     */
    private static void validateTaskAssigneePaths(ProcessIntent process, String triggerEntity, Map<String, EntityIntent> byName,
            IntentModel model, List<String> issues) {
        Map<String, String> compositionParents = IntentEntities.compositionParents(model);
        Set<String> settingEntities = IntentEntities.settingEntities(byName.values());
        for (StepIntent step : process.getSteps()) {
            ProcessAssigneeSupport.PathAssignee declared = ProcessAssigneeSupport.pathAssignee(step);
            if (declared == null) {
                continue;
            }
            String subject = "process [" + process.getName() + "] step [" + step.getName() + "] ";
            List<String> unknown = ProcessAssigneeSupport.unknownAssigneeKeys(step);
            if (!unknown.isEmpty()) {
                issues.add(subject + "declares unknown assignee key(s) " + unknown + " (supported: path, fallback)");
            }
            if (declared.fallback() == null) {
                issues.add(subject + "declares an assignee path but no fallback candidate group - an unresolvable"
                        + " path would leave a task nobody can claim");
            }
            EntityIntent owner = triggerEntity == null ? null : byName.get(triggerEntity);
            if (owner == null) {
                issues.add(subject + "declares an assignee path but the process has no trigger entity to walk it off");
                continue;
            }
            ProcessAssigneeSupport.Walk walk =
                    ProcessAssigneeSupport.walk(declared.path(), owner, byName, compositionParents, settingEntities, null);
            if (!walk.resolved()) {
                issues.add(subject + walk.failure());
            }
        }
    }

    private static void validateTaskFormActions(ProcessIntent process, IntentModel model, List<String> issues) {
        Map<String, FormIntent> formsByName = new HashMap<>();
        for (FormIntent form : model.getForms()) {
            if (form.getName() != null) {
                formsByName.put(form.getName(), form);
            }
        }
        List<StepIntent> steps = process.getSteps();
        for (int i = 0; i < steps.size(); i++) {
            StepIntent step = steps.get(i);
            if (!"userTask".equals(step.getKind()) || step.getArgs() == null) {
                continue;
            }
            Object assignee = step.getArgs()
                                  .get("assignee");
            if ("personal".equals(assignee)) {
                // The per-user assignment resolves through the trigger entity's personal owner - the
                // trigger listener seeds __personalUser from the identity mapping at start time.
                if (!triggerHasPersonalOwner(process, model)) {
                    issues.add("process [" + process.getName() + "] step [" + step.getName()
                            + "] declares assignee: personal but the trigger entity has no personal relation to resolve the owner from");
                }
            }
            Object formArg = step.getArgs()
                                 .get("form");
            FormIntent form = formArg == null ? null : formsByName.get(formArg.toString());
            if (form == null) {
                continue;
            }
            List<String> completing = new ArrayList<>();
            for (String action : form.getActions()) {
                if (action != null && !action.isBlank() && !"close".equalsIgnoreCase(action)) {
                    completing.add(action);
                }
            }
            if (completing.size() <= 1) {
                continue; // single (or no) completing action -> linear flow, no decision required
            }
            StepIntent successor = successorStep(step, steps, i);
            if (successor == null || !"decision".equals(successor.getKind())) {
                issues.add("user task [" + step.getName() + "] in process [" + process.getName() + "] uses form [" + form.getName()
                        + "] with multiple actions " + completing + " but is not immediately followed by a decision - a multi-option"
                        + " task must branch on the chosen action via a decision (e.g. `kind: decision, args: { if: \"action == '"
                        + completing.get(0) + "'\", then: ..., else: ... }`), or reduce the form to a single action");
            } else {
                validateActionDecisions(process, step, form, completing, successor, issues);
            }
        }
    }

    /**
     * The decisions a form task branches through must account for every action its form completes it
     * with (issue #7551). A decision is an if/then/else, so an action none of them tests lands in the
     * last {@code else} - which is that action's branch only while it is the ONE action left. Two or
     * more there make the {@code else} a catch-all that silently takes an action the process never
     * decided about (a "hold" cancelling a ticket, because only "confirm" was tested), and a decision
     * testing an action the form does not offer is a branch no completion can reach. Walks the chain of
     * action decisions from the task's successor through each {@code else}; a decision whose condition
     * is anything but {@code action == '...'} terms joined by {@code ||} ends the chain (and, as the
     * first one, leaves the task unchecked - its routing is not about the chosen action).
     */
    private static void validateActionDecisions(ProcessIntent process, StepIntent task, FormIntent form, List<String> completing,
            StepIntent first, List<String> issues) {
        List<StepIntent> steps = process.getSteps();
        Set<String> tested = new LinkedHashSet<>();
        Set<String> visited = new HashSet<>();
        String subject = "user task [" + task.getName() + "] in process [" + process.getName() + "] uses form [" + form.getName() + "]";
        StepIntent decision = first;
        while (decision != null && "decision".equals(decision.getKind()) && visited.add(decision.getName())) {
            List<String> values = actionValues(stringArgOf(decision, "if"));
            if (values == null) {
                break;
            }
            for (String value : values) {
                if (!completing.contains(value)) {
                    issues.add(subject + " whose actions are " + completing + ", but decision [" + decision.getName()
                            + "] tests the action [" + value + "] the form does not offer - no completion can take that branch");
                }
                tested.add(value);
            }
            String elseTarget = stringArgOf(decision, "else");
            decision = elseTarget == null ? successorStep(decision, steps, steps.indexOf(decision)) : stepNamed(steps, elseTarget);
        }
        if (tested.isEmpty()) {
            return;
        }
        List<String> untested = new ArrayList<>(completing);
        untested.removeAll(tested);
        if (untested.size() > 1) {
            issues.add(subject + " whose actions " + untested + " are tested by none of the decisions after it - they all fall"
                    + " into one else, a catch-all that takes an action the process never decided about; test each action the form"
                    + " offers (only one may be left to else, which then means exactly that action)");
        }
    }

    /**
     * The actions a decision condition tests, when it is nothing but {@code action == '...'} terms
     * joined by {@code ||} (an expression wrapper {@code ${...}} tolerated) - null for any other
     * condition, which this check cannot reason about.
     */
    private static List<String> actionValues(String condition) {
        if (condition == null) {
            return null;
        }
        String expression = condition.trim();
        if (expression.startsWith("${") && expression.endsWith("}")) {
            expression = expression.substring(2, expression.length() - 1);
        }
        List<String> values = new ArrayList<>();
        for (String term : expression.split("\\|\\|")) {
            java.util.regex.Matcher matcher = ACTION_TERM.matcher(term.trim());
            if (!matcher.matches()) {
                return null;
            }
            values.add(matcher.group(2));
        }
        return values;
    }

    private static String stringArgOf(StepIntent step, String key) {
        Object value = step.getArgs() == null ? null
                : step.getArgs()
                      .get(key);
        return value == null || value.toString()
                                     .isBlank() ? null : value.toString();
    }

    private static StepIntent stepNamed(List<StepIntent> steps, String name) {
        for (StepIntent candidate : steps) {
            if (name.equals(candidate.getName())) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * The step a user task flows to: its {@code next} arg when set, otherwise the next declared step.
     */
    private static StepIntent successorStep(StepIntent step, List<StepIntent> steps, int index) {
        Object next = step.getArgs() == null ? null
                : step.getArgs()
                      .get("next");
        if (next != null && !next.toString()
                                 .isBlank()) {
            for (StepIntent candidate : steps) {
                if (next.toString()
                        .equals(candidate.getName())) {
                    return candidate;
                }
            }
            return null; // next names `end` or an unknown step (the latter is reported elsewhere)
        }
        return index + 1 < steps.size() ? steps.get(index + 1) : null;
    }

    /**
     * The value a {@code setField} may assign depends on the field's type (#7873): a
     * {@code timestamp}/{@code date} field takes only the {@code {now}} token - a literal would have to
     * be parsed into a {@code java.time} value - and a {@code string}/{@code text} field takes any
     * literal except {@code {now}}, which there would store the token's own text, never what was meant.
     * A value merely containing the token is the whole-value check's to report.
     */
    private static void validateSetFieldValueType(ProcessIntent process, StepIntent step, String setField, FieldIntent field,
            List<String> issues) {
        validateSetFieldValueType("process [" + process.getName() + "] step [" + step.getName() + "] setField [" + setField + "]", field,
                stepArg(step, "value"), issues);
    }

    /**
     * {@link #validateSetFieldValueType(ProcessIntent, StepIntent, String, FieldIntent, List)} for one
     * value.
     */
    private static void validateSetFieldValueType(String subject, FieldIntent field, String value, List<String> issues) {
        boolean blank = value == null || value.isBlank();
        boolean now = !blank && SetFieldSupport.NOW_TOKEN.equals(value.trim());
        if (SetFieldSupport.isNowFieldType(field.getType())) {
            if (!blank && !now && !value.contains(SetFieldSupport.NOW_TOKEN)) {
                issues.add(subject + " on a [" + field.getType() + "] field takes only the value " + SetFieldSupport.NOW_TOKEN);
            }
        } else if (field.getType() != null && !"string".equals(field.getType()) && !"text".equals(field.getType())) {
            issues.add(subject + " must be a string/text field (only literal string values are supported)");
        } else if (now) {
            issues.add(subject + " value " + SetFieldSupport.NOW_TOKEN
                    + " needs a timestamp or date field - a string field would store the text \"" + SetFieldSupport.NOW_TOKEN + "\"");
        }
    }

    /**
     * The record a setter path writes ({@link SetFieldSupport#hop}): the trigger itself for a plain
     * name, or - for {@code <relation>.<member>} (#7934) - the local target of a to-one relation of the
     * trigger. A dotted path that does not resolve is refused here, naming why; the member itself is
     * then held to the plain setter's rules by the caller, with the plain setter's messages.
     *
     * @return the resolved hop, or {@code null} when the path is refused
     */
    private static SetFieldSupport.Hop setterHop(ProcessIntent process, StepIntent step, String key, String path, EntityIntent trigger,
            Map<String, EntityIntent> byName, List<String> issues) {
        SetFieldSupport.Hop hop = SetFieldSupport.hop(trigger, path, byName);
        if (hop != null) {
            return hop;
        }
        String subject = "process [" + process.getName() + "] step [" + step.getName() + "] " + key + " [" + path + "]";
        int dot = path.indexOf('.');
        String via = path.substring(0, dot);
        String member = path.substring(dot + 1);
        if (member.indexOf('.') >= 0) {
            issues.add(subject + " is more than one hop - a setter reaches through at most one to-one relation of [" + trigger.getName()
                    + "] (<relation>.<member>)");
            return null;
        }
        if (via.isEmpty() || member.isEmpty()) {
            issues.add(subject + " must be <relation>.<member> - a to-one relation of [" + trigger.getName()
                    + "] and a member of the record it points at");
            return null;
        }
        RelationIntent relation = toOneRelationByName(trigger, via);
        if (relation == null) {
            issues.add(subject + " goes through [" + via + "], " + whatIsNotAToOne(trigger, via)
                    + " - the first segment must be a manyToOne/oneToOne relation, so the step writes exactly one record");
        } else if (relation.isCrossModel()) {
            issues.add(subject + " goes through [" + via + "] to [" + relation.getModel() + ":" + relation.getTo()
                    + "], an entity of another model - a setter writes through this model's own repositories; move the status from a"
                    + " process of that model");
        } else {
            issues.add(subject + " goes through [" + via + "] to [" + relation.getTo() + "], which is not an entity of this model");
        }
        return null;
    }

    /** What a name that is not a to-one relation of the entity is, for a one-hop setter's refusal. */
    private static String whatIsNotAToOne(EntityIntent entity, String name) {
        for (RelationIntent relation : entity.getRelations()) {
            if (name.equals(relation.getName())) {
                return "a " + relation.getKind() + " relation of [" + entity.getName() + "]";
            }
        }
        if (fieldByName(entity, name) != null) {
            return "a field of [" + entity.getName() + "]";
        }
        return "which is not a relation of [" + entity.getName() + "]";
    }

    /**
     * A {@code set:} map's {@code null} is the {@code clearField} erasure of its key (#8042), and the
     * Gson round trip of the tree drops a {@code null} map value - so each step's map is put back from
     * the raw tree, where its {@code null}s still stand (and its seed names are already resolved).
     */
    private static void restoreSetMaps(Object tree, IntentModel model) {
        if (!(tree instanceof Map<?, ?> root) || !(root.get("processes") instanceof List<?> processes)) {
            return;
        }
        for (int p = 0; p < processes.size() && p < model.getProcesses()
                                                         .size(); p++) {
            if (!(processes.get(p) instanceof Map<?, ?> process) || !(process.get("steps") instanceof List<?> steps)) {
                continue;
            }
            List<StepIntent> typed = model.getProcesses()
                                          .get(p)
                                          .getSteps();
            for (int s = 0; s < steps.size() && s < typed.size(); s++) {
                if (steps.get(s) instanceof Map<?, ?> step && step.get("args") instanceof Map<?, ?> args
                        && args.get(SetFieldSupport.SET_ARG) instanceof Map<?, ?> set && typed.get(s)
                                                                                              .getArgs() != null) {
                    typed.get(s)
                         .getArgs()
                         .put(SetFieldSupport.SET_ARG, new LinkedHashMap<Object, Object>(set));
                }
            }
        }
    }

    /**
     * A {@code set:} map writes several members of ONE record in one statement (#8042). Each key is
     * held to the single-member setter of its kind - a field to {@code setField}'s value rules (or, as
     * {@code null}, to {@code clearField}'s), a to-one relation to {@code setRelationField}'s - with
     * that setter's messages, and every key must address the record the first one does: the trigger's
     * members, or one relation's. A step is one write, so the map stands alone among the setter args.
     */
    private static void validateSetMap(ProcessIntent process, StepIntent step, Object setArg, EntityIntent trigger,
            Map<String, EntityIntent> byName, List<String> issues) {
        String subject = "process [" + process.getName() + "] step [" + step.getName() + "] set";
        boolean serviceTask = "serviceTask".equals(step.getKind());
        if (!serviceTask && !"userTask".equals(step.getKind())) {
            issues.add("process [" + process.getName() + "] step [" + step.getName() + "] uses set but is not a serviceTask or userTask");
            return;
        }
        if (!(setArg instanceof Map<?, ?> set)) {
            issues.add(subject + " must be a map of member: value (e.g. `set: { slotKey: null, Status: DONE }`)");
            return;
        }
        if (trigger == null) {
            issues.add("process [" + process.getName() + "] step [" + step.getName()
                    + "] uses set but the process has no trigger entity to write");
            return;
        }
        if (set.isEmpty()) {
            issues.add(subject + " names no member - write at least one, or drop the step");
        }
        for (String other : List.of("setField", "clearField", "setRelationField", "value", "delegate", "call", "javaHandler", "notify")) {
            if (step.getArgs()
                    .get(other) != null) {
                issues.add(subject + " cannot be combined with " + other
                        + " - a step does one thing; name every member in the set: map, or give the other work its own step");
            }
        }
        SetFieldSupport.Hop record = null;
        String recordPath = null;
        for (Map.Entry<?, ?> entry : set.entrySet()) {
            String path = String.valueOf(entry.getKey());
            String keySubject = subject + " [" + path + "]";
            SetFieldSupport.Hop hop = setterHop(process, step, "set", path, trigger, byName, issues);
            if (hop == null) {
                continue;
            }
            if (record == null) {
                record = hop;
                recordPath = path;
            } else if (!SetFieldSupport.sameRecord(record, hop)) {
                issues.add(keySubject + " writes another record than [" + recordPath + "] - a set: map writes one record, the trigger's"
                        + " members or those of one relation's target; give the other record its own step");
            }
            Object value = entry.getValue();
            String target = hop.target()
                               .getName();
            FieldIntent field = fieldByName(hop.target(), hop.member());
            if (toOneRelationByName(hop.target(), hop.member()) != null) {
                if (value == null) {
                    issues.add(keySubject + " is a relation of [" + target + "] and cannot be cleared - set it to a seeded name or id");
                } else if (parseSeedId(value.toString()) == null) {
                    issues.add(keySubject + " value [" + value + "] must be an integer record id");
                }
            } else if (field == null) {
                issues.add(keySubject + " is not a field or a manyToOne/oneToOne relation of [" + target + "]");
            } else if (!serviceTask) {
                issues.add(keySubject + " is a field of [" + target + "] - a userTask writes only to-one relations; write the field from a"
                        + " serviceTask");
            } else if (value == null) {
                if (field.getType() != null && !"string".equals(field.getType()) && !"text".equals(field.getType())) {
                    issues.add(keySubject + " must be a string/text field (an erasure is the counterpart of a literal write)");
                }
            } else if (value.toString()
                            .isBlank()) {
                issues.add(keySubject + " must declare a value - null clears the field");
            } else {
                validateSetFieldValueType(keySubject, field, value.toString(), issues);
            }
        }
    }

    /**
     * A {@code serviceTask} declaring {@code setField} must name a {@code string}/{@code text} field of
     * the process's trigger entity and carry a {@code value} (the literal to assign), or a
     * {@code timestamp}/{@code date} field with the whole value {@code {now}} (the moment the step
     * runs); its erasure twin {@code clearField} names the same kind of field and takes no value. Any
     * step may carry a {@code next} that routes its outgoing flow to a declared step or {@code end}
     * (used to make two decision branches converge). Without these checks a typo would surface only at
     * runtime. A {@code serviceTask} may instead declare a {@code notify} block - the step SENDS (see
     * {@link #validateNotifyBlock}) - which is its whole work and therefore stands alone.
     */
    private static void validateSetFieldSteps(ProcessIntent process, String triggerEntity, Map<String, EntityIntent> byName,
            IntentModel model, List<String> issues) {
        Set<String> stepNames = new HashSet<>();
        for (StepIntent step : process.getSteps()) {
            if (step.getName() != null) {
                stepNames.add(step.getName());
            }
        }
        EntityIntent trigger = triggerEntity == null ? null : byName.get(triggerEntity);
        for (StepIntent step : process.getSteps()) {
            if (step.getName() == null) {
                continue;
            }
            String setField = stepArg(step, "setField");
            if (setField != null && !setField.isBlank()) {
                if (!"serviceTask".equals(step.getKind())) {
                    issues.add("process [" + process.getName() + "] step [" + step.getName() + "] uses setField but is not a serviceTask");
                } else if (trigger == null) {
                    issues.add("process [" + process.getName() + "] step [" + step.getName()
                            + "] uses setField but the process has no trigger entity to set it on");
                } else {
                    SetFieldSupport.Hop hop = setterHop(process, step, "setField", setField, trigger, byName, issues);
                    FieldIntent field = hop == null ? null : fieldByName(hop.target(), hop.member());
                    if (hop != null && field == null) {
                        issues.add("process [" + process.getName() + "] step [" + step.getName() + "] setField [" + setField
                                + "] is not a field of [" + hop.target()
                                                               .getName()
                                + "]");
                    } else if (field != null) {
                        validateSetFieldValueType(process, step, setField, field, issues);
                    }
                    if (stepArg(step, "value") == null || stepArg(step, "value").isBlank()) {
                        issues.add("process [" + process.getName() + "] step [" + step.getName() + "] setField [" + setField
                                + "] must declare a value");
                    }
                }
            }
            // The erasure twin (#7386). A blank `value` reads as "I forgot to fill this in" and is
            // refused, so a process that had written a field - the error route's failure text is the
            // case this comes from - could not take it back: re-driving a failed instance to success
            // left the record in a success status still carrying the previous failure's explanation.
            // The only erasure was a `delegate:` step whose whole body was one updateProperty(id,
            // field, null) - Java for something the model otherwise expresses completely.
            String clearField = stepArg(step, "clearField");
            if (clearField != null && !clearField.isBlank()) {
                if (!"serviceTask".equals(step.getKind())) {
                    issues.add(
                            "process [" + process.getName() + "] step [" + step.getName() + "] uses clearField but is not a serviceTask");
                } else if (trigger == null) {
                    issues.add("process [" + process.getName() + "] step [" + step.getName()
                            + "] uses clearField but the process has no trigger entity to clear it on");
                } else {
                    SetFieldSupport.Hop hop = setterHop(process, step, "clearField", clearField, trigger, byName, issues);
                    FieldIntent field = hop == null ? null : fieldByName(hop.target(), hop.member());
                    if (hop != null && field == null) {
                        issues.add("process [" + process.getName() + "] step [" + step.getName() + "] clearField [" + clearField
                                + "] is not a field of [" + hop.target()
                                                               .getName()
                                + "]");
                    } else if (field != null && field.getType() != null && !"string".equals(field.getType())
                            && !"text".equals(field.getType())) {
                        issues.add("process [" + process.getName() + "] step [" + step.getName() + "] clearField [" + clearField
                                + "] must be a string/text field (an erasure is the counterpart of a literal write)");
                    }
                    if (stepArg(step, "value") != null) {
                        issues.add("process [" + process.getName() + "] step [" + step.getName() + "] clearField [" + clearField
                                + "] takes no value - it erases the field; write one with setField");
                    }
                    if ((setField != null && !setField.isBlank())
                            || (stepArg(step, "setRelationField") != null && !stepArg(step, "setRelationField").isBlank())) {
                        issues.add("process [" + process.getName() + "] step [" + step.getName()
                                + "] clearField cannot be combined with setField/setRelationField - a step writes one field, one way");
                    }
                }
            }
            String setRelationField = stepArg(step, "setRelationField");
            if (setRelationField != null && !setRelationField.isBlank()) {
                if (!"serviceTask".equals(step.getKind()) && !"userTask".equals(step.getKind())) {
                    issues.add("process [" + process.getName() + "] step [" + step.getName()
                            + "] uses setRelationField but is not a serviceTask or userTask");
                } else if (trigger == null) {
                    issues.add("process [" + process.getName() + "] step [" + step.getName()
                            + "] uses setRelationField but the process has no trigger entity to set it on");
                } else {
                    SetFieldSupport.Hop hop = setterHop(process, step, "setRelationField", setRelationField, trigger, byName, issues);
                    if (hop != null && toOneRelationByName(hop.target(), hop.member()) == null) {
                        issues.add("process [" + process.getName() + "] step [" + step.getName() + "] setRelationField [" + setRelationField
                                + "] is not a manyToOne/oneToOne relation of [" + hop.target()
                                                                                     .getName()
                                + "]");
                    }
                    String value = stepArg(step, "value");
                    if (value == null || value.isBlank()) {
                        issues.add("process [" + process.getName() + "] step [" + step.getName() + "] setRelationField [" + setRelationField
                                + "] must declare a value (the related record id)");
                    } else if (parseSeedId(value) == null) {
                        // Digits alone are not enough: a run too long to be an int is no record id
                        // either, and accepting it here would hand every consumer a number nothing can
                        // hold.
                        issues.add("process [" + process.getName() + "] step [" + step.getName() + "] setRelationField [" + setRelationField
                                + "] value [" + value + "] must be an integer record id");
                    }
                }
            }
            Object set = step.getArgs() == null ? null
                    : step.getArgs()
                          .get(SetFieldSupport.SET_ARG);
            if (set != null) {
                validateSetMap(process, step, set, trigger, byName, issues);
            }
            String delegate = stepArg(step, "delegate");
            if (delegate != null && !delegate.isBlank()) {
                if (!"serviceTask".equals(step.getKind())) {
                    issues.add("process [" + process.getName() + "] step [" + step.getName() + "] uses delegate but is not a serviceTask");
                }
                boolean hasCall = stepArg(step, "call") != null && !stepArg(step, "call").isBlank();
                if ((setField != null && !setField.isBlank()) || (clearField != null && !clearField.isBlank())
                        || (setRelationField != null && !setRelationField.isBlank()) || hasCall) {
                    issues.add("process [" + process.getName() + "] step [" + step.getName()
                            + "] delegate cannot be combined with setField/clearField/setRelationField/call");
                }
                Object fields = step.getArgs() == null ? null
                        : step.getArgs()
                              .get("fields");
                if (fields != null && !(fields instanceof Map)) {
                    issues.add("process [" + process.getName() + "] step [" + step.getName()
                            + "] delegate `fields` must be a map of name: value pairs");
                } else if (fields instanceof Map<?, ?> map) {
                    for (Map.Entry<?, ?> entry : map.entrySet()) {
                        if (entry.getValue() instanceof Map || entry.getValue() instanceof List) {
                            issues.add("process [" + process.getName() + "] step [" + step.getName() + "] delegate field [" + entry.getKey()
                                    + "] must be a scalar value");
                        }
                    }
                }
            }
            // A sending step: the reusable notify block, about the process's trigger entity ("after
            // Issue, mail the invoice to its customer"). It IS the step's work, so it stands alone.
            Object notifyArg = step.getArgs() == null ? null
                    : step.getArgs()
                          .get("notify");
            if (notifyArg != null) {
                String stepSubject = "process [" + process.getName() + "] step [" + step.getName() + "] notify";
                if (!"serviceTask".equals(step.getKind())) {
                    issues.add(stepSubject + " is only available on a serviceTask");
                } else if (!(notifyArg instanceof Map)) {
                    issues.add(stepSubject + " must be a map of to/subject/body (optionally attach: print)");
                } else if (trigger == null) {
                    issues.add(stepSubject + " needs a trigger entity - the record the message is about");
                } else {
                    boolean hasCall = stepArg(step, "call") != null && !stepArg(step, "call").isBlank();
                    if ((setField != null && !setField.isBlank()) || (clearField != null && !clearField.isBlank())
                            || (setRelationField != null && !setRelationField.isBlank()) || hasCall
                            || (delegate != null && !delegate.isBlank())) {
                        issues.add(stepSubject + " cannot be combined with setField/clearField/setRelationField/call/delegate - give the"
                                + " send its own serviceTask");
                    }
                    validateNotifyBlock(NotificationIntent.fromMap(notifyArg), stepSubject, triggerEntity, model, true,
                            NotifyVars.of(process, step), issues);
                }
            }
            String next = stepArg(step, "next");
            if (next != null && !next.isBlank() && !isRoutingLiteral(next)) {
                if (next.equals(step.getName())) {
                    // A step whose `next` is itself emits a self-targeting sequence flow the engine spins on.
                    issues.add("process [" + process.getName() + "] step [" + step.getName()
                            + "] `next` targets itself - a self-loop that never advances");
                } else if (!stepNames.contains(next)) {
                    issues.add("process [" + process.getName() + "] step [" + step.getName() + "] `next` references unknown step [" + next
                            + "]");
                }
            }
        }
    }

    /**
     * A {@code wait} step parks the process either for a declared time ({@code after:} a positive
     * ISO-8601 duration, the pause of a polling loop) or on an entity event: exactly one of
     * {@code onCreate}/{@code onUpdate}/{@code onTransition} naming a declared entity; when that entity
     * is not the trigger entity itself, {@code via:} must name the to-one relation of the <b>event</b>
     * entity that walks to the trigger entity (the record carrying the parked instance's
     * {@code ProcessId}). The two forms exclude each other, and only the event form needs a trigger
     * entity. Without these checks a typo would leave the process parked forever instead of failing at
     * parse time.
     */
    private static void validateWaitSteps(ProcessIntent process, String triggerEntity, Map<String, EntityIntent> byName,
            List<String> issues) {
        for (StepIntent step : process.getSteps()) {
            if (!"wait".equals(step.getKind()) || step.getName() == null) {
                continue;
            }
            if (stepArg(step, "onDelete") != null) {
                issues.add("process [" + process.getName() + "] wait [" + step.getName()
                        + "] cannot bind onDelete - a deleted record cannot resume a wait (use onCreate/onUpdate/onTransition)");
            }
            int events = 0;
            String eventEntity = null;
            // The generator's own list, so the vocabulary a wait accepts and the topic it subscribes
            // to cannot drift apart.
            for (String kind : ProcessWaitSupport.EVENT_KINDS) {
                String target = stepArg(step, kind);
                if (target != null) {
                    events++;
                    eventEntity = target;
                }
            }
            String after = stepArg(step, ProcessWaitSupport.AFTER);
            if (after != null) {
                validateTimedWait(process, step, after, events, issues);
                continue;
            }
            if (events != 1) {
                issues.add("process [" + process.getName() + "] wait [" + step.getName()
                        + "] must declare exactly one of onCreate/onUpdate/onTransition naming the resuming entity event, or"
                        + " `after: <ISO-8601 duration>` for a timed wait");
                continue;
            }
            if (!byName.containsKey(eventEntity)) {
                issues.add("process [" + process.getName() + "] wait [" + step.getName() + "] references unknown entity [" + eventEntity
                        + "]");
                continue;
            }
            if (triggerEntity == null) {
                issues.add("process [" + process.getName() + "] wait [" + step.getName()
                        + "] needs a process trigger entity - its ProcessId identifies the parked instance to resume");
                continue;
            }
            String via = stepArg(step, "via");
            if (eventEntity.equals(triggerEntity)) {
                if (via != null && !via.isBlank()) {
                    issues.add("process [" + process.getName() + "] wait [" + step.getName() + "] must not declare via - the event entity ["
                            + eventEntity + "] is the trigger entity itself");
                }
                continue;
            }
            if (via == null || via.isBlank()) {
                issues.add("process [" + process.getName() + "] wait [" + step.getName() + "] must declare via - the to-one relation of ["
                        + eventEntity + "] that walks to the trigger entity [" + triggerEntity + "]");
                continue;
            }
            RelationIntent relation = toOneRelationByName(byName.get(eventEntity), via);
            if (relation == null) {
                issues.add("process [" + process.getName() + "] wait [" + step.getName() + "] via [" + via
                        + "] is not a manyToOne/oneToOne relation of [" + eventEntity + "]");
            } else if (relation.isCrossModel()) {
                issues.add("process [" + process.getName() + "] wait [" + step.getName() + "] via [" + via
                        + "] must be a same-model relation (cross-model waits are not supported)");
            } else if (!triggerEntity.equals(relation.getTo())) {
                issues.add("process [" + process.getName() + "] wait [" + step.getName() + "] via [" + via + "] targets ["
                        + relation.getTo() + "] but must target the trigger entity [" + triggerEntity + "]");
            }
        }
    }

    /**
     * A timed {@code wait} ({@code after:}) resumes on its duration alone: no record correlates it, so
     * an event key, {@code via:} or {@code when:} beside it would be a second, contradicting answer to
     * "what resumes this wait" - refused rather than silently ignored.
     */
    private static void validateTimedWait(ProcessIntent process, StepIntent step, String after, int events, List<String> issues) {
        String subject = "process [" + process.getName() + "] wait [" + step.getName() + "]";
        if (!isPositiveIso8601Duration(after)) {
            issues.add(subject + " `after` [" + after + "] is not a positive ISO-8601 duration (e.g. PT10S, PT5M, P1D)");
        }
        if (events > 0) {
            issues.add(subject + " declares both `after` and an entity event - a wait resumes either after a duration or on"
                    + " onCreate/onUpdate/onTransition, not both");
        }
        for (String eventQualifier : List.of("via", "when")) {
            if (stepArg(step, eventQualifier) != null) {
                issues.add(subject + " declares `after` with `" + eventQualifier + "` - " + eventQualifier
                        + " qualifies an entity-event wait, a timed wait resumes on its duration alone");
            }
        }
    }

    /**
     * Boundary timers on a user task: {@code timeout: { after: <ISO-8601 duration>, then: <step> }}
     * (non-cancelling reminder/escalation) and {@code expire: { until: <date field>, then: <step> }}
     * (cancelling, date-field-driven expiry). {@code then} must reference a declared step or the
     * literal {@code end}, exactly like a decision branch; {@code until} must name a
     * {@code date}/{@code timestamp} field of the trigger entity, re-read at task entry.
     */
    private static void validateUserTaskTimers(ProcessIntent process, String triggerEntity, Map<String, EntityIntent> byName,
            List<String> issues) {
        Set<String> stepNames = new HashSet<>();
        for (StepIntent step : process.getSteps()) {
            if (step.getName() != null) {
                stepNames.add(step.getName());
            }
        }
        EntityIntent trigger = triggerEntity == null ? null : byName.get(triggerEntity);
        for (StepIntent step : process.getSteps()) {
            if (step.getName() == null || step.getArgs() == null) {
                continue;
            }
            for (String timer : List.of("timeout", "expire")) {
                Object raw = step.getArgs()
                                 .get(timer);
                if (raw == null) {
                    continue;
                }
                if (!"userTask".equals(step.getKind())) {
                    issues.add("process [" + process.getName() + "] step [" + step.getName() + "] declares " + timer
                            + " but is not a userTask - boundary timers attach to user tasks only");
                    continue;
                }
                if (!(raw instanceof Map<?, ?> map)) {
                    issues.add("process [" + process.getName() + "] step [" + step.getName() + "] " + timer + " must be a map (e.g. `"
                            + timer + ": { " + ("timeout".equals(timer) ? "after: P3D" : "until: validUntil") + ", then: <step> }`)");
                    continue;
                }
                Object then = map.get("then");
                if (then == null || then.toString()
                                        .isBlank()) {
                    issues.add("process [" + process.getName() + "] step [" + step.getName() + "] " + timer + " must declare `then`");
                } else if (!isRoutingLiteral(then.toString()) && !stepNames.contains(then.toString())) {
                    issues.add("process [" + process.getName() + "] step [" + step.getName() + "] " + timer
                            + " `then` references unknown step [" + then + "]");
                }
                if ("timeout".equals(timer)) {
                    Object after = map.get("after");
                    if (after == null || after.toString()
                                              .isBlank()) {
                        issues.add("process [" + process.getName() + "] step [" + step.getName()
                                + "] timeout must declare `after` (an ISO-8601 duration, e.g. PT4H or P3D)");
                    } else if (!isIso8601Duration(after.toString())) {
                        issues.add("process [" + process.getName() + "] step [" + step.getName() + "] timeout `after` [" + after
                                + "] is not an ISO-8601 duration (e.g. PT4H, P3D)");
                    }
                } else {
                    Object until = map.get("until");
                    if (until == null || until.toString()
                                              .isBlank()) {
                        issues.add("process [" + process.getName() + "] step [" + step.getName()
                                + "] expire must declare `until` (a date/timestamp field of the trigger entity)");
                    } else if (trigger == null) {
                        issues.add("process [" + process.getName() + "] step [" + step.getName()
                                + "] expire needs a process trigger entity to read `until` from");
                    } else {
                        FieldIntent field = fieldByName(trigger, until.toString());
                        if (field == null) {
                            issues.add("process [" + process.getName() + "] step [" + step.getName() + "] expire `until` [" + until
                                    + "] is not a field of [" + triggerEntity + "]");
                        } else if (!"date".equals(field.getType()) && !"timestamp".equals(field.getType())) {
                            issues.add("process [" + process.getName() + "] step [" + step.getName() + "] expire `until` [" + until
                                    + "] must be a date/timestamp field");
                        }
                    }
                }
            }
        }
    }

    /**
     * Declarative step resilience: {@code retry: { count: <n>, every: <ISO-8601 duration> }}
     * re-attempts a failed step n further times, and {@code onError: <step | end>} routes the exhausted
     * (or non-retried) failure like a decision branch. A {@code setField} value of {@code {error}} (the
     * whole value, nothing else) reads the failure message and is therefore only resolvable on a step
     * reachable from some {@code onError} route.
     *
     * <p>
     * Both keys apply to a {@code delegate:} or a {@code notify:} service task - the two shapes whose
     * work is a call that can fail transiently and whose failure nobody is synchronously waiting on.
     * The send was added in dirigible #7056: its generated handler already failed the task on a
     * delivery error, so before the runtime conversion reached the {@code delegateExpression} path it
     * was the one step in a process whose failure had nowhere to go but a dead-letter incident.
     *
     * <p>
     * The other service-task shapes are refused, each for its own reason. A {@code setField} /
     * {@code setRelationField} step writes through the model's own gates, and a check-gated status
     * write is deliberately emitted <em>without</em> the async boundary (#7014 / #7063) so its refusal
     * reaches the person who acted - converting it into a routed BPMN error would take that 400 away
     * from the Inbox, and re-attempting a deterministic refusal recovers nothing. A {@code call:} step
     * and the bare {@code custom.<Step>} fallback are simply not covered yet; a hand-written handler
     * that wants resilience is bound with {@code delegate:}. And a <em>fan-out</em> send
     * ({@code notify.forEach}) is per-row fail-soft by construction - it never fails the task - so a
     * declared cycle could not fire and a boundary could not be reached; its outcome is observed with
     * {@code outcome:} and an {@code event: { onNotifyFailed: <Entity> }} consumer instead (#7023).
     */
    private static void validateStepResilience(ProcessIntent process, List<String> issues) {
        Set<String> stepNames = new HashSet<>();
        for (StepIntent step : process.getSteps()) {
            if (step.getName() != null) {
                stepNames.add(step.getName());
            }
        }
        Set<String> errorReachable = null; // computed on first {error} use only
        for (StepIntent step : process.getSteps()) {
            if (step.getName() == null || step.getArgs() == null) {
                continue;
            }
            String subject = "process [" + process.getName() + "] step [" + step.getName() + "]";
            String delegate = stepArg(step, "delegate");
            boolean hasDelegate = delegate != null && !delegate.isBlank();
            NotificationIntent notify = NotifySupport.stepNotify(step);
            boolean hasFanOutNotify = notify != null && notify.getForEach() != null && !notify.getForEach()
                                                                                              .isBlank();
            boolean resilienceApplies = hasDelegate || notify != null;
            Object retryRaw = step.getArgs()
                                  .get("retry");
            // A misplaced retry/onError (a non-serviceTask kind) is already reported by the by-kind
            // vocabulary gate; the shape checks below would only be noise on top of it.
            if (retryRaw != null && "serviceTask".equals(step.getKind())) {
                if (!(retryRaw instanceof Map<?, ?> retry)) {
                    issues.add(subject + " retry must be a map (e.g. `retry: { count: 3, every: PT30S }`)");
                } else {
                    if (!resilienceApplies) {
                        issues.add(subject + STEP_RESILIENCE_SHAPE_ISSUE.formatted("retry"));
                    } else if (hasFanOutNotify) {
                        issues.add(subject + STEP_RESILIENCE_FAN_OUT_ISSUE.formatted("retry"));
                    }
                    Object count = retry.get("count");
                    if (count == null) {
                        issues.add(subject + " retry must declare `count` (how many further attempts, an integer >= 1)");
                    } else {
                        Integer parsed = ProcessResilienceSupport.retryCount(step);
                        if (parsed == null || parsed < 1) {
                            issues.add(subject + " retry `count` [" + count + "] must be an integer >= 1");
                        }
                    }
                    Object every = retry.get("every");
                    if (every == null || every.toString()
                                              .isBlank()) {
                        issues.add(subject + " retry must declare `every` (the ISO-8601 spacing between attempts, e.g. PT30S)");
                    } else if (!isIso8601Duration(every.toString()
                                                       .trim())) {
                        issues.add(subject + " retry `every` [" + every + "] is not an ISO-8601 duration (e.g. PT30S, PT1M)");
                    }
                }
            }
            String onError = ProcessResilienceSupport.onError(step);
            if (onError != null && "serviceTask".equals(step.getKind())) {
                if (!resilienceApplies) {
                    issues.add(subject + STEP_RESILIENCE_SHAPE_ISSUE.formatted("onError"));
                } else if (hasFanOutNotify) {
                    issues.add(subject + STEP_RESILIENCE_FAN_OUT_ISSUE.formatted("onError"));
                }
                if (!isRoutingLiteral(onError) && !stepNames.contains(onError)) {
                    issues.add(subject + " `onError` references unknown step [" + onError + "]");
                }
            }
            // {error} rides a setField value only; a setRelationField value is already forced to be an
            // integer record id, so the token can never silently land there.
            String value = stepArg(step, "value");
            String setField = stepArg(step, "setField");
            // {now} likewise (#7873), and only as the whole value: a stamp is a java.time value, not text.
            boolean nowInsideValue = value != null && setField != null && !setField.isBlank() && value.contains(SetFieldSupport.NOW_TOKEN)
                    && !SetFieldSupport.NOW_TOKEN.equals(value.trim());
            if (nowInsideValue) {
                issues.add(subject + " setField value [" + value + "] may use " + SetFieldSupport.NOW_TOKEN + " only as the whole value");
            }
            if (value != null && value.contains(ProcessResilienceSupport.ERROR_TOKEN) && setField != null && !setField.isBlank()) {
                if (!value.trim()
                          .equals(ProcessResilienceSupport.ERROR_TOKEN)) {
                    issues.add(subject + " setField value [" + value + "] may use {error} only as the whole value");
                } else {
                    if (errorReachable == null) {
                        errorReachable = ProcessResilienceSupport.errorReachableSteps(process);
                    }
                    if (!errorReachable.contains(step.getName())) {
                        issues.add(subject + " setField value {error} is only resolvable on a step reachable from an onError route");
                    }
                }
            }
            // The same two whole-value tokens on each value of a set: map (#8042).
            Map<?, ?> set = SetFieldSupport.setMap(step);
            if (set != null) {
                errorReachable = validateSetMapTokens(process, subject, step, set, errorReachable, issues);
            }
        }
    }

    /**
     * The whole-value {@code {now}} and {@code {error}} rules of a {@code setField} value, on each
     * value of a {@code set:} map.
     *
     * @return the steps reachable from an onError route, computed on first {@code {error}} use
     */
    private static Set<String> validateSetMapTokens(ProcessIntent process, String subject, StepIntent step, Map<?, ?> set,
            Set<String> errorReachable, List<String> issues) {
        Set<String> reachable = errorReachable;
        for (Map.Entry<?, ?> entry : set.entrySet()) {
            if (!(entry.getValue() instanceof String text)) {
                continue;
            }
            String keySubject = subject + " set [" + entry.getKey() + "] value [" + text + "]";
            if (text.contains(SetFieldSupport.NOW_TOKEN) && !SetFieldSupport.NOW_TOKEN.equals(text.trim())) {
                issues.add(keySubject + " may use " + SetFieldSupport.NOW_TOKEN + " only as the whole value");
            }
            if (!text.contains(ProcessResilienceSupport.ERROR_TOKEN)) {
                continue;
            }
            if (!ProcessResilienceSupport.ERROR_TOKEN.equals(text.trim())) {
                issues.add(keySubject + " may use {error} only as the whole value");
                continue;
            }
            if (reachable == null) {
                reachable = ProcessResilienceSupport.errorReachableSteps(process);
            }
            if (!reachable.contains(step.getName())) {
                issues.add(keySubject + " is only resolvable on a step reachable from an onError route");
            }
        }
        return reachable;
    }

    /**
     * Declared step data: {@code vars: [{ name, clearAfter? }]} on the process, referenced by the
     * steps' {@code produces:}/{@code uses:} lists - an undeclared name in either is a parse error, so
     * step data is always written down. A var name must be a plain identifier (it becomes a process
     * variable and is cleared through an expression), and {@code clearAfter} must name a declared
     * serviceTask/userTask step (the element the clearing end-listener attaches to).
     */
    private static void validateProcessVars(ProcessIntent process, List<String> issues) {
        Map<String, StepIntent> stepsByName = new HashMap<>();
        for (StepIntent step : process.getSteps()) {
            if (step.getName() != null) {
                stepsByName.put(step.getName(), step);
            }
        }
        Set<String> varNames = new HashSet<>();
        for (ProcessVarIntent var : process.getVars()) {
            if (var.getName() == null || var.getName()
                                            .isBlank()) {
                issues.add("process [" + process.getName() + "] declares a var with no name");
                continue;
            }
            String name = var.getName()
                             .trim();
            if (!name.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                issues.add("process [" + process.getName() + "] var [" + name + "] must be a plain identifier (letters, digits, _)");
            }
            if (!varNames.add(name)) {
                issues.add("process [" + process.getName() + "] declares var [" + name + "] twice");
            }
            String clearAfter = var.getClearAfter();
            if (clearAfter != null && !clearAfter.isBlank()) {
                StepIntent step = stepsByName.get(clearAfter.trim());
                if (step == null) {
                    issues.add("process [" + process.getName() + "] var [" + name + "] clearAfter references unknown step [" + clearAfter
                            + "]");
                } else if (!"serviceTask".equals(step.getKind()) && !"script".equals(step.getKind())
                        && !"userTask".equals(step.getKind())) {
                    // A gateway / wait / end step emits no listener-bearing task element, so a clearAfter
                    // there would be authored and silently never fire - the failure mode this module
                    // refuses everywhere.
                    issues.add("process [" + process.getName() + "] var [" + name + "] clearAfter [" + clearAfter
                            + "] must name a serviceTask or userTask - the step whose completion clears the value");
                }
            }
        }
        for (StepIntent step : process.getSteps()) {
            if (step.getName() == null || step.getArgs() == null) {
                continue;
            }
            for (String listKey : List.of("produces", "uses")) {
                Object raw = step.getArgs()
                                 .get(listKey);
                if (raw == null) {
                    continue;
                }
                String subject = "process [" + process.getName() + "] step [" + step.getName() + "] " + listKey;
                if (!(raw instanceof List<?> list)) {
                    issues.add(subject + " must be a list of declared var names (e.g. `" + listKey + ": [dbPassword]`)");
                    continue;
                }
                for (Object entry : list) {
                    String varName = entry == null ? ""
                            : entry.toString()
                                   .trim();
                    if (varName.isEmpty() || !varNames.contains(varName)) {
                        issues.add(subject + " names undeclared var [" + entry + "] - declare it under the process `vars:`");
                    }
                }
            }
        }
    }

    /**
     * A process {@code abortOn: { status: [ids] | id, then: <step> }} cancels the in-flight instance
     * when the trigger entity transitions into a listed EntityStatus seed id. Requires a trigger entity
     * carrying a {@code function: EntityStatus} relation; {@code status} is a non-empty list of integer
     * ids (a bare integer is accepted); the optional {@code then} names the literal {@code end}
     * (terminate, the default) or a declared {@code serviceTask} cleanup carrying a {@code setField} /
     * {@code clearField} / {@code setRelationField} (a non-interactive abort-only step - it must not be
     * routed to from the main flow).
     */
    private static void validateAbortOn(ProcessIntent process, String triggerEntity, Map<String, EntityIntent> byName,
            List<String> issues) {
        Map<String, Object> abortOn = process.getAbortOn();
        if (abortOn == null || abortOn.isEmpty()) {
            return;
        }
        Object statusRaw = abortOn.get("status");
        if (statusRaw == null) {
            issues.add("process [" + process.getName() + "] abortOn must declare `status` (an EntityStatus seed id or a list of ids)");
            return;
        }
        List<Object> statusItems = statusRaw instanceof List<?> list ? new ArrayList<>(list) : List.of(statusRaw);
        if (statusItems.isEmpty()) {
            issues.add("process [" + process.getName() + "] abortOn `status` must not be empty");
        }
        for (Object item : statusItems) {
            if (item == null || !item.toString()
                                     .trim()
                                     .matches("-?\\d+")) {
                issues.add("process [" + process.getName() + "] abortOn `status` [" + item + "] must be an integer EntityStatus seed id");
            }
        }
        EntityIntent trigger = triggerEntity == null ? null : byName.get(triggerEntity);
        if (trigger == null) {
            issues.add("process [" + process.getName()
                    + "] abortOn needs a process trigger entity - its transition and ProcessId identify the instance to abort");
        } else if (!hasEntityStatusRelation(trigger)) {
            issues.add("process [" + process.getName() + "] abortOn requires the trigger entity [" + triggerEntity
                    + "] to declare a function: EntityStatus relation to match the abort statuses against");
        }
        Object thenRaw = abortOn.get("then");
        if (thenRaw != null) {
            String then = thenRaw.toString()
                                 .trim();
            if (!then.isEmpty() && !"end".equalsIgnoreCase(then)) {
                StepIntent thenStep = null;
                for (StepIntent step : process.getSteps()) {
                    if (then.equals(step.getName())) {
                        thenStep = step;
                    }
                }
                if (thenStep == null) {
                    issues.add("process [" + process.getName() + "] abortOn `then` references unknown step [" + then + "]");
                } else if (!"serviceTask".equals(thenStep.getKind())) {
                    issues.add("process [" + process.getName() + "] abortOn `then` [" + then
                            + "] must be a serviceTask cleanup (setField/clearField/setRelationField) or the literal `end` - an abort handler cannot wait on a user task");
                } else if (!SetFieldSupport.isSetterStep(thenStep)) {
                    issues.add("process [" + process.getName() + "] abortOn `then` [" + then
                            + "] must set or clear a field/relation (setField/clearField/setRelationField) - it runs unattended on the abort path");
                } else if (isRoutedToFromMainFlow(process, then)) {
                    issues.add("process [" + process.getName() + "] abortOn `then` step [" + then
                            + "] is abort-only and must not be reachable from the main flow (remove it from the step chain / any next/then/else)");
                }
            }
        }
    }

    /**
     * A process {@code whenDeleted: abort | refuse} says what a DELETE of the trigger entity's row does
     * to the in-flight instance (dirigible #7074). Omitted means {@code abort}: the generated
     * {@code -deleted} listener cancels the instance, so no Inbox task points at a row that is gone.
     * {@code refuse} makes the generated REST delete answer 409 while the instance runs. Anything else
     * is an issue, as is either value on a process without an entity trigger - a scheduled or
     * message-started flow has no row whose deletion could mean anything.
     */
    private static void validateWhenDeleted(ProcessIntent process, String triggerEntity, Map<String, EntityIntent> byName,
            List<String> issues) {
        String whenDeleted = process.getWhenDeleted();
        if (whenDeleted == null) {
            return;
        }
        String value = whenDeleted.trim();
        if (!"abort".equals(value) && !"refuse".equals(value)) {
            issues.add("process [" + process.getName() + "] whenDeleted [" + whenDeleted
                    + "] must be `abort` (cancel the in-flight instance - the default) or `refuse` (reject the delete while the instance runs)");
            return;
        }
        if (triggerEntity == null || byName.get(triggerEntity) == null) {
            issues.add("process [" + process.getName()
                    + "] whenDeleted needs a process trigger entity - it is that entity's DELETE the instance reacts to");
        }
    }

    /** Whether the entity declares a {@code function: EntityStatus} to-one relation. */
    private static boolean hasEntityStatusRelation(EntityIntent entity) {
        if (entity == null || entity.getRelations() == null) {
            return false;
        }
        for (RelationIntent relation : entity.getRelations()) {
            if (relation.isEntityStatus()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a step is EXPLICITLY routed to from the process's main flow - the target of some
     * {@code next} / {@code then} / {@code else}. An {@code abortOn.then} cleanup must be abort-only,
     * so it must fail this (the BPMN generator pulls it out of the linear chain, so mere positional
     * adjacency is harmless - only an explicit reference would leave a dangling edge to a removed
     * node).
     */
    private static boolean isRoutedToFromMainFlow(ProcessIntent process, String stepName) {
        for (StepIntent step : process.getSteps()) {
            if (stepName.equals(stepArg(step, "next")) || stepName.equals(stepArg(step, "then")) || stepName.equals(stepArg(step, "else"))
                    || stepName.equals(stepArg(step, "onError"))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the value parses as an ISO-8601 duration ({@code PT10S}) or period ({@code P1D}) that is
     * longer than zero.
     */
    private static boolean isPositiveIso8601Duration(String value) {
        try {
            return java.time.Duration.parse(value)
                                     .isPositive();
        } catch (java.time.format.DateTimeParseException ignoredDuration) {
            try {
                java.time.Period period = java.time.Period.parse(value);
                return !period.isNegative() && !period.isZero();
            } catch (java.time.format.DateTimeParseException ignoredPeriod) {
                return false;
            }
        }
    }

    /** Whether the value parses as an ISO-8601 duration ({@code PT4H}) or period ({@code P3D}). */
    private static boolean isIso8601Duration(String value) {
        try {
            java.time.Duration.parse(value);
            return true;
        } catch (java.time.format.DateTimeParseException ignoredDuration) {
            try {
                java.time.Period.parse(value);
                return true;
            } catch (java.time.format.DateTimeParseException ignoredPeriod) {
                return false;
            }
        }
    }

    /**
     * The to-one ({@code manyToOne}/{@code oneToOne}) relation of the entity with the given name, or
     * null.
     */
    private static RelationIntent toOneRelationByName(EntityIntent entity, String name) {
        if (entity.getRelations() == null) {
            return null;
        }
        for (RelationIntent relation : entity.getRelations()) {
            if (name.equals(relation.getName()) && ("manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind()))) {
                return relation;
            }
        }
        return null;
    }

    /**
     * Decision steps must declare {@code if} and {@code then}; {@code then} and the optional
     * {@code else} must reference a declared step of the same process (or the literal {@code end}), and
     * neither may name the decision itself. Without this check a typo silently produces BPMN that
     * Flowable rejects on the next synchronization cycle.
     */
    private static void validateDecisionTargets(ProcessIntent process, List<String> issues) {
        Set<String> stepNames = new HashSet<>();
        for (StepIntent step : process.getSteps()) {
            if (step.getName() != null) {
                stepNames.add(step.getName());
            }
        }
        for (StepIntent step : process.getSteps()) {
            if (!"decision".equals(step.getKind()) || step.getName() == null) {
                continue;
            }
            String condition = stepArg(step, "if");
            String thenTarget = stepArg(step, "then");
            if (condition == null || condition.isBlank() || thenTarget == null || thenTarget.isBlank()) {
                issues.add("process [" + process.getName() + "] decision [" + step.getName() + "] must declare both `if` and `then`");
                continue;
            }
            checkDecisionTarget(process, step, "then", thenTarget, stepNames, issues);
            String elseTarget = stepArg(step, "else");
            if (elseTarget != null && !elseTarget.isBlank()) {
                checkDecisionTarget(process, step, "else", elseTarget, stepNames, issues);
            }
        }
    }

    private static void checkDecisionTarget(ProcessIntent process, StepIntent step, String arg, String target, Set<String> stepNames,
            List<String> issues) {
        if (isRoutingLiteral(target)) {
            return;
        }
        if (target.equals(step.getName())) {
            // An exclusive gateway has no wait state, so a branch back to the gateway emits a
            // self-targeting sequence flow the engine spins on - the `next: <self>` spin one key over
            // (dirigible #7226 / #7292). A cycle THROUGH a wait state stays legal.
            issues.add("process [" + process.getName() + "] decision [" + step.getName() + "] `" + arg
                    + "` targets itself - a self-loop that never advances");
        } else if (!stepNames.contains(target)) {
            issues.add("process [" + process.getName() + "] decision [" + step.getName() + "] `" + arg + "` references unknown step ["
                    + target + "]");
        }
    }

    private static String stepArg(StepIntent step, String key) {
        Object value = step.getArgs() == null ? null
                : step.getArgs()
                      .get(key);
        return value == null ? null : value.toString();
    }

    private static void validateForms(IntentModel model, Set<String> entityNames, List<String> issues) {
        Map<String, EntityIntent> byName = new HashMap<>();
        for (EntityIntent entity : model.getEntities()) {
            if (entity.getName() != null) {
                byName.put(entity.getName(), entity);
            }
        }
        Set<String> formNames = new HashSet<>();
        Map<String, Set<String>> taskFormTriggers = taskFormTriggers(model);
        for (FormIntent form : model.getForms()) {
            if (form.getName() == null || form.getName()
                                              .isBlank()) {
                issues.add("form has no name");
                continue;
            }
            if (!formNames.add(form.getName())) {
                issues.add("duplicate form [" + form.getName() + "]");
            }
            EntityIntent bound = null;
            if (form.getForEntity() != null && !form.getForEntity()
                                                    .isBlank()) {
                if (!entityNames.contains(form.getForEntity())) {
                    issues.add("form [" + form.getName() + "] references unknown entity [" + form.getForEntity() + "]");
                } else {
                    bound = byName.get(form.getForEntity());
                }
            }
            validateFormRelationFields(form, bound, byName, issues);
            validateFormEditable(form, bound, taskFormTriggers, issues);
            validateFormItems(form, bound, byName, taskFormTriggers, issues);
            validateFormActionOptions(form, bound, byName, issues);
        }
    }

    /**
     * What the object form of a form's action declares (#9196). An action written twice would be two
     * buttons completing the task with one value, so the name the process branches on stays one button.
     * A {@code when} is held to the {@code forbidWhen} grammar over the form's record - its own field
     * or to-one relation, or a one-hop {@code relation.field} - because the form evaluates it against
     * the values it holds: a term it could not read would hide the button for good, or never. A one-hop
     * term is therefore one of the form's own {@code fields:}, the only hops the form is handed.
     */
    private static void validateFormActionOptions(FormIntent form, EntityIntent bound, Map<String, EntityIntent> byName,
            List<String> issues) {
        if (form.getActionOptions()
                .isEmpty()) {
            return;
        }
        String prefix = "form [" + form.getName() + "] action [";
        Set<String> seen = new HashSet<>();
        for (String action : form.getActions()) {
            if (action != null && !seen.add(action)) {
                issues.add(prefix + action + "] is declared twice - one action is one button");
            }
        }
        for (FormActionIntent option : form.getActionOptions()) {
            if (option.getWhen() == null) {
                continue;
            }
            String subject = prefix + option.getName() + "]";
            if ("close".equalsIgnoreCase(option.getName())) {
                issues.add(subject + " carries a `when` - close only leaves the form, and a form is always left");
                continue;
            }
            if (bound == null) {
                issues.add(subject + " carries a `when`, which reads the form's record - declare the form's forEntity");
                continue;
            }
            for (String term : CheckSupport.terms(option.getWhen())) {
                int before = issues.size();
                validateForbidWhenTerm(bound, byName, term, subject, issues);
                CheckSupport.Comparison comparison = CheckSupport.parse(term);
                if (issues.size() == before && comparison != null && comparison.property()
                                                                               .indexOf('.') > 0
                        && form.getFields()
                               .stream()
                               .noneMatch(comparison.property()::equalsIgnoreCase)) {
                    issues.add(subject + " when [" + term + "] reads [" + comparison.property()
                            + "], which the form does not hold - list it in the form's fields:");
                }
            }
        }
    }

    /**
     * A task form's {@code items:} lines table (issue #7907): the rows of a composition child of the
     * form's {@code forEntity}, listed by the record the task is about. The table is loaded from the
     * child's controller, which the process trigger hands the form as a locator, so - as for an
     * {@code editable} relation - the form must be a task form of processes triggered on its
     * {@code forEntity}. The columns are the child's own fields.
     */
    private static void validateFormItems(FormIntent form, EntityIntent bound, Map<String, EntityIntent> byName,
            Map<String, Set<String>> taskFormTriggers, List<String> issues) {
        FormItemsIntent items = form.getItems();
        if (items == null) {
            return;
        }
        String subject = "form [" + form.getName() + "] items";
        if (bound == null) {
            issues.add(subject + " needs the form's forEntity - the lines are the rows of one of its composition children");
            return;
        }
        EntityIntent child = isBlank(items.getEntity()) ? null : byName.get(items.getEntity());
        if (child == null) {
            issues.add(subject + " entity [" + items.getEntity() + "] is not a declared entity");
            return;
        }
        RelationIntent master = masterRelation(child);
        if (master == null || child.isSetting() || !bound.getName()
                                                         .equals(master.getTo())
                || !"manyToOne".equals(master.getKind()) || !isBlank(master.getModel())) {
            issues.add(subject + " entity [" + child.getName() + "] is not a composition child of [" + bound.getName()
                    + "] - declare a manyToOne relation to it with composition: true");
            return;
        }
        Set<String> triggers = taskFormTriggers.get(form.getName());
        if (triggers == null || !triggers.equals(Set.of(bound.getName()))) {
            issues.add(subject + " can only be shown on a TASK form whose forEntity [" + bound.getName()
                    + "] is the trigger entity of every process that uses it - the lines are located through that trigger");
        }
        if (items.getFields()
                 .isEmpty()) {
            issues.add(subject + " lists no fields - name the columns of the lines table");
        }
        for (String field : items.getFields()) {
            if (field == null || fieldByName(child, field) == null) {
                issues.add(subject + " field [" + field + "] is not a field of [" + child.getName() + "] - a column is one of the"
                        + " line's own fields");
            }
        }
    }

    /**
     * The child's composition relation - the first to-one one, as
     * {@link IntentEntities#compositionParents} reads it.
     */
    private static RelationIntent masterRelation(EntityIntent child) {
        for (RelationIntent relation : child.getRelations()) {
            if (relation.isComposition() && ("manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind()))) {
                return relation;
            }
        }
        return null;
    }

    /**
     * For every form referenced by a {@code userTask}, the trigger entities of the processes that
     * reference it. A form nobody uses as a task form is absent; a form used by two processes maps to
     * both their trigger entities (only a single, agreeing one lets a relation be editable - see
     * {@link #validateFormEditable}).
     *
     * @param model the parsed model
     * @return form name to the trigger entities of its task usages
     */
    private static Map<String, Set<String>> taskFormTriggers(IntentModel model) {
        Map<String, Set<String>> triggers = new HashMap<>();
        for (ProcessIntent process : model.getProcesses()) {
            String triggerEntity = triggerEntityName(process);
            for (StepIntent step : process.getSteps()) {
                if (!"userTask".equals(step.getKind())) {
                    continue;
                }
                String form = stepArg(step, "form");
                if (form != null && !form.isBlank()) {
                    triggers.computeIfAbsent(form, key -> new HashSet<>())
                            .add(triggerEntity == null ? "" : triggerEntity);
                }
            }
        }
        return triggers;
    }

    /**
     * Validate the {@code actions} block: each on-demand action needs a unique name, a known
     * {@code forEntity}, a {@code scope} of {@code entity} or {@code page}, and either a same-origin
     * {@code page} to open or a {@code call:} to send (issue #8090). The generator contributes each
     * into the app's {@code <project>-custom-action} extension point so it renders on the entity's view
     * (see the ActionIntentGenerator).
     */
    private static void validateActions(IntentModel model, Set<String> entityNames, List<String> issues) {
        Set<String> actionNames = new HashSet<>();
        Map<String, EntityIntent> byName = IntentEntities.byName(model);
        for (ActionIntent action : model.getActions()) {
            if (action.getName() == null || action.getName()
                                                  .isBlank()) {
                issues.add("action has no name");
                continue;
            }
            String name = action.getName();
            if (!actionNames.add(name)) {
                issues.add("duplicate action [" + name + "]");
            }
            if (action.getForEntity() == null || action.getForEntity()
                                                       .isBlank()) {
                issues.add("action [" + name + "] has no forEntity");
            } else if (!entityNames.contains(action.getForEntity())) {
                issues.add("action [" + name + "] references unknown entity [" + action.getForEntity() + "]");
            }
            String scope = action.getScope();
            if (!"entity".equals(scope) && !"page".equals(scope)) {
                issues.add("action [" + name + "] has invalid scope [" + scope + "] (expected 'entity' or 'page')");
            }
            if (action.isPrimary() && "page".equals(scope)) {
                issues.add("action [" + name
                        + "] declares primary but has scope [page] - the filled button is a record's, so primary needs scope: entity");
            }
            if (action.isDestructive() && action.isPrimary()) {
                issues.add("action [" + name
                        + "] declares destructive and primary - a destructive action is never the record's filled button");
            }
            if (action.isDestructive() && "page".equals(scope)) {
                issues.add("action [" + name + "] declares destructive but has scope [page] - the destructive group is a record menu's");
            }
            boolean hasPage = action.getPage() != null && !action.getPage()
                                                                 .isBlank();
            if (action.getCall() != null) {
                if (hasPage) {
                    issues.add("action [" + name + "] declares both page and call - a button either opens a page or calls an endpoint");
                }
                validateActionCall(action, byName.get(action.getForEntity()), model, issues);
            } else if (!hasPage) {
                issues.add("action [" + name + "] has no page (a same-origin path to open) or call (an endpoint to send a request to)");
            } else {
                rejectCallOnlyKeys(action, issues);
            }
        }
    }

    /**
     * A page action opens a page and nothing else: the dialog, the guard, the role binding and the
     * toast are a {@code call:}'s, and authored on a page they would be silently unconsumed.
     */
    private static void rejectCallOnlyKeys(ActionIntent action, List<String> issues) {
        List<String> keys = new ArrayList<>();
        if (!action.getPrompt()
                   .isEmpty()) {
            keys.add("prompt");
        }
        if (action.getConfirm() != null) {
            keys.add("confirm");
        }
        if (!action.getFromStatus()
                   .isEmpty()) {
            keys.add("fromStatus");
        }
        if (action.getCan() != null) {
            keys.add("can");
        }
        if (action.getSuccess() != null) {
            keys.add("success");
        }
        if (action.getDescription() != null) {
            keys.add("description");
        }
        if (action.getSubmit() != null) {
            keys.add("submit");
        }
        if (!keys.isEmpty()) {
            issues.add("action [" + action.getName() + "] declares " + keys
                    + ", which only a call: action uses - a page action opens its page");
        }
    }

    /**
     * A {@code call:} action (issue #8090): the request it sends to the application's own endpoint, the
     * dialog that collects its inputs, the advisory from-status guard and the role binding.
     */
    private static void validateActionCall(ActionIntent action, EntityIntent entity, IntentModel model, List<String> issues) {
        String subject = "action [" + action.getName() + "]";
        ActionCallIntent call = action.getCall();
        String method = call.getMethod();
        if (method == null || !CALL_METHODS.contains(method)) {
            issues.add(subject + " call method [" + method + "] is not one of " + new TreeSet<>(CALL_METHODS));
        }
        String path = call.getPath();
        if (path == null || path.isBlank()) {
            issues.add(subject + " call has no path");
        } else {
            if (!path.startsWith("/services/") || path.contains("..") || path.contains("://")) {
                issues.add(subject + " call path [" + path + "] must be an absolute same-origin path under /services/");
            }
            java.util.regex.Matcher placeholder = CALL_PLACEHOLDER.matcher(path);
            while (placeholder.find()) {
                if (!"id".equals(placeholder.group(1))) {
                    issues.add(subject + " call path names [{" + placeholder.group(1)
                            + "}] - {id} (the clicked record's key) is the only placeholder a path may carry");
                } else if (!"entity".equals(action.getScope())) {
                    issues.add(subject + " call path names {id} but the action has scope [" + action.getScope()
                            + "] - only a per-record (scope: entity) action has a record");
                }
            }
        }
        Set<String> inputs = new HashSet<>();
        for (ActionPromptIntent input : action.getPrompt()) {
            if (input.getName() == null || !SourceVersion.isIdentifier(input.getName())) {
                issues.add(subject + " prompt input [" + input.getName() + "] needs a name that is an identifier");
                continue;
            }
            if (!inputs.add(input.getName())) {
                issues.add(subject + " prompt declares [" + input.getName() + "] twice");
            }
            if (!ActionPromptIntent.TYPES.contains(input.getType())) {
                issues.add(subject + " prompt input [" + input.getName() + "] has type [" + input.getType() + "] - expected one of "
                        + new TreeSet<>(ActionPromptIntent.TYPES));
                continue;
            }
            validatePromptOptions(input, subject, issues);
            validatePromptEntity(input, model, subject, issues);
            validatePromptDefault(input, action, entity, subject, issues);
        }
        for (String name : ActionPlaceholders.in(action.getDescription())) {
            validateRecordPlaceholder("description", name, action, entity, subject, issues);
        }
        for (String name : ActionPlaceholders.in(action.getConfirm())) {
            validateRecordPlaceholder("confirm", name, action, entity, subject, issues);
        }
        if (call.getBody() != null) {
            validateCallBody(call.getBody(), inputs, subject, issues);
        }
        if (!action.getPrompt()
                   .isEmpty()
                && action.getConfirm() != null) {
            issues.add(subject + " declares both prompt and confirm - the prompt dialog IS the confirmation");
        }
        if (!action.getFromStatus()
                   .isEmpty()) {
            if (!"entity".equals(action.getScope())) {
                issues.add(subject + " declares fromStatus but has scope [" + action.getScope()
                        + "] - only a per-record (scope: entity) action has a status to check");
            } else if (entity != null && LifecycleStages.statusRelation(entity) == null) {
                issues.add(subject + " declares fromStatus but [" + entity.getName()
                        + "] has no `function: EntityStatus` relation to read the status from");
            }
        }
        if (action.getCan() != null && PermissionSupport.rolesListing(model, action.getCan())
                                                        .isEmpty()) {
            issues.add(subject + " can [" + action.getCan()
                    + "] is listed by no role under permissions - the button would be shown to nobody");
        }
    }

    /**
     * A {@code multiselect} (#8296) or a {@code select} (#8366) input chooses from its {@code options:}
     * - required, each a unique, non-blank value - and no other input type has any.
     */
    private static void validatePromptOptions(ActionPromptIntent input, String subject, List<String> issues) {
        String prefix = subject + " prompt input [" + input.getName() + "]";
        if (!input.choosesFromOptions()) {
            if (!input.getOptions()
                      .isEmpty()) {
                issues.add(prefix + " declares options but has type [" + input.getType()
                        + "] - only a multiselect or a select chooses from options");
            }
            return;
        }
        if (input.getOptions()
                 .isEmpty()) {
            issues.add(prefix + " is a " + input.getType() + " without options - list the values it chooses from under options:");
            return;
        }
        Set<String> values = new HashSet<>();
        for (ActionPromptOptionIntent option : input.getOptions()) {
            if (option == null || option.getValue() == null || option.getValue()
                                                                     .isBlank()) {
                issues.add(prefix + " has an option without a value");
            } else if (!values.add(option.getValue())) {
                issues.add(prefix + " lists the option [" + option.getValue() + "] twice");
            }
        }
    }

    /**
     * A {@code lookup} input (#8366) picks one record of an {@code entity:} of this model, and no other
     * input type names one. An entity of a {@code uses:} model is not one of this model's.
     */
    private static void validatePromptEntity(ActionPromptIntent input, IntentModel model, String subject, List<String> issues) {
        String prefix = subject + " prompt input [" + input.getName() + "]";
        String entity = input.getEntity();
        boolean named = entity != null && !entity.isBlank();
        if (!input.isLookup()) {
            if (named) {
                issues.add(prefix + " declares entity but has type [" + input.getType() + "] - only a lookup picks a record of an entity");
            }
            return;
        }
        if (!named) {
            issues.add(prefix + " is a lookup without an entity - name the entity whose record it picks under entity:");
        } else if (!IntentEntities.byName(model)
                                  .containsKey(entity)) {
            issues.add(prefix + " names entity [" + entity
                    + "], which is not an entity of this model - a lookup picks a record of its own model");
        }
    }

    /**
     * A prompt input's {@code default:} (#8296) is a literal of its type - a list of option values for
     * a multiselect - or a whole {@code "{property}"} of the clicked record. A listed collection path
     * (#8323) holds a list of texts, so only a multiselect takes it as its default.
     */
    private static void validatePromptDefault(ActionPromptIntent input, ActionIntent action, EntityIntent entity, String subject,
            List<String> issues) {
        Object value = input.getDefaultValue();
        if (value == null) {
            return;
        }
        if (input.isLookup()) {
            // A literal key differs per environment, and a record default would need the key rather than
            // the display text the dialog reads (#8366).
            issues.add(subject + " prompt input [" + input.getName() + "] is a lookup, and a lookup takes no default");
            return;
        }
        String key = "prompt input [" + input.getName() + "] default";
        String property = ActionPlaceholders.ofDefault(value);
        if (property != null) {
            validateRecordPlaceholder(key, property, action, entity, subject, issues);
            if (!input.isMultiselect() && ActionPlaceholders.namesCollection(entity, property)) {
                issues.add(subject + " " + key + " names [{" + property + "}] - a collection path default fits a multiselect only - input ["
                        + input.getName() + "] has type [" + input.getType() + "]");
            }
            return;
        }
        String expected = promptDefaultMismatch(input, value);
        if (expected != null) {
            issues.add(subject + " " + key + " [" + value + "] does not fit its type [" + input.getType() + "] - expected " + expected
                    + " or \"{property}\" of the clicked record");
            return;
        }
        if (input.choosesFromOptions()) {
            Set<String> options = input.getOptions()
                                       .stream()
                                       .filter(option -> option != null && option.getValue() != null)
                                       .map(ActionPromptOptionIntent::getValue)
                                       .collect(Collectors.toCollection(LinkedHashSet::new));
            for (Object chosen : input.isSelect() ? List.of(value) : (List<?>) value) {
                if (!options.contains(chosen)) {
                    issues.add(subject + " " + key + " names [" + chosen + "], which is not one of its options " + options);
                }
            }
        }
    }

    /** What a literal default of the input's type looks like, or {@code null} when the value is one. */
    private static String promptDefaultMismatch(ActionPromptIntent input, Object value) {
        return switch (input.getType()) {
            case "integer" -> value instanceof Long ? null : "a whole number";
            case "decimal" -> value instanceof Number ? null : "a number";
            case "boolean" -> value instanceof Boolean ? null : "true or false";
            case "date" -> value instanceof String text && isIsoDate(text) ? null : "a date (yyyy-MM-dd)";
            case ActionPromptIntent.EMAIL -> value instanceof String text && isEmailAddress(text.trim()) ? null : "an email address";
            case ActionPromptIntent.MULTISELECT -> value instanceof List<?> list && list.stream()
                                                                                        .allMatch(String.class::isInstance) ? null
                                                                                                : "a list of its option values";
            default -> value instanceof String ? null : "a string";
        };
    }

    /**
     * An email address as the shell's forms check it - the {@code email} rule of
     * {@code formValidation.js}, {@code ^[^\s@]+@[^\s@]+\.[^\s@]+$} - so a literal default the parser
     * accepts is one the dialog accepts. Checked by hand rather than by that pattern, whose two
     * overlapping runs around the dot backtrack polynomially on a long input.
     */
    static boolean isEmailAddress(String text) {
        int at = text.indexOf('@');
        if (at <= 0 || at != text.lastIndexOf('@') || text.chars()
                                                          .anyMatch(Character::isWhitespace)) {
            return false;
        }
        String domain = text.substring(at + 1);
        int dot = domain.indexOf('.', 1);
        return dot > 0 && dot < domain.length() - 1;
    }

    private static boolean isIsoDate(String text) {
        try {
            LocalDate.parse(text);
            return true;
        } catch (DateTimeParseException ex) {
            return false;
        }
    }

    /**
     * A {@code {property}} a call action's dialog reads off the clicked record (#8296): only a
     * per-record action has one, and the property must be a field or to-one relation of the
     * {@code forEntity}, the {@code Name} its {@code label:} generates, or a collection path its
     * {@code list:} shows (#8323) - an unlisted one is a column the record never carries.
     */
    private static void validateRecordPlaceholder(String key, String name, ActionIntent action, EntityIntent entity, String subject,
            List<String> issues) {
        if (!"entity".equals(action.getScope())) {
            issues.add(subject + " " + key + " names [{" + name + "}] but the action has scope [" + action.getScope()
                    + "] - only a per-record (scope: entity) action has a record to read it from");
        } else if (entity != null && ActionPlaceholders.namesCollection(entity, name)
                && ActionPlaceholders.listedCollection(entity, name) == null) {
            issues.add(subject + " " + key + " names [{" + name + "}], a collection path [" + entity.getName()
                    + "] does not list - add it to `list:`");
        } else if (entity != null && ActionPlaceholders.property(entity, name) == null) {
            issues.add(
                    subject + " " + key + " names [{" + name + "}], which is not a field or to-one relation of [" + entity.getName() + "]");
        }
    }

    /** Every {@code {name}} in a call's body - at any depth - must be a declared prompt input. */
    private static void validateCallBody(Object value, Set<String> inputs, String subject, List<String> issues) {
        if (value instanceof Map<?, ?> map) {
            for (Object nested : map.values()) {
                validateCallBody(nested, inputs, subject, issues);
            }
        } else if (value instanceof List<?> list) {
            for (Object nested : list) {
                validateCallBody(nested, inputs, subject, issues);
            }
        } else if (value instanceof String text) {
            java.util.regex.Matcher placeholder = CALL_PLACEHOLDER.matcher(text);
            while (placeholder.find()) {
                if (!inputs.contains(placeholder.group(1))) {
                    issues.add(subject + " call body names [{" + placeholder.group(1) + "}], which is not a prompt input - declared: "
                            + new TreeSet<>(inputs));
                }
            }
        }
    }

    /**
     * Validate the {@code generates} block: each create-from action needs a unique name, a known
     * {@code from} entity in this model, a {@code to} target (in this model, or in a declared
     * {@code uses} model), a {@code forEntity} that renders the button, and a {@code scope} of
     * {@code entity} or {@code page}. Every {@code map} value must be a field or to-one relation of the
     * source entity (one-hop {@code relation.field} paths are not yet supported); {@code items} follow
     * the same rules against the source child entity. Target property names are resolved (and, when the
     * target model is available, validated) at generation time by the {@code GlueIntentGenerator}.
     */
    /**
     * A {@code postings} entry: the trigger names a source entity ({@code model:} alias for a
     * cross-model source, which must be in {@code uses:}) - {@code onTransition} with a mandatory
     * {@code when} status guard ({@code <Property> == <seed id>}), or {@code onCreate} for a source
     * with no status lifecycle (the guard is optional there); {@code creates} is a LOCAL document
     * entity owning a composition items child; {@code backReference} its to-one relation to the source
     * (the at-most-once guard); {@code rule.entity} a local entity with a single {@code match}
     * selector; item rows assign fields/relations of the items entity from {@code rule(<column>)}
     * references or source expressions, with an optional {@code when} row guard.
     */
    /**
     * A reversal bound to {@code onDelete} (#7634) red-stornos the entry its sibling posted for a
     * source that is then DELETED. Two things must hold for it to ever run. It must watch the sibling's
     * own source - a delete of anything else has no original to find. And the back-reference the
     * original carries must survive that delete: the reversal finds the original through it, AFTER the
     * delete committed, so a {@code restrict} (the default) refuses the delete outright, a
     * {@code nullify} clears the link before the reversal can follow it and a {@code cascade} deletes
     * the original with it. Only {@code whenTargetDeleted: keep} leaves it in place, and only on a
     * cross-model relation, whose column is not a database foreign key.
     *
     * @param posting the reversal
     * @param sibling the posting it reverses
     * @param byName the model's entities by name
     * @param subject the message prefix naming the reversal
     * @param issues the issue list to add to
     */
    private static void validateDeleteReversal(PostingIntent posting, PostingIntent sibling, java.util.Map<String, EntityIntent> byName,
            String subject, List<String> issues) {
        Object deleted = posting.getEvent()
                                .get("onDelete");
        Object siblingSource = sibling.getEvent() == null ? null : EventBinding.entity(sibling.getEvent());
        Object alias = posting.getEvent()
                              .get("model");
        Object siblingAlias = sibling.getEvent() == null ? null
                : sibling.getEvent()
                         .get("model");
        if (siblingSource != null && (!String.valueOf(siblingSource)
                                             .equals(String.valueOf(deleted))
                || !java.util.Objects.equals(alias, siblingAlias))) {
            issues.add(subject + " onDelete [" + deleted + "] must name the source of [" + sibling.getName() + "] (" + siblingSource
                    + ") - only its delete leaves an entry of that posting to reverse");
        }
        EntityIntent reversed = sibling.getCreates() == null ? null : byName.get(sibling.getCreates());
        RelationIntent backReference =
                reversed == null || sibling.getBackReference() == null ? null : toOneRelationByName(reversed, sibling.getBackReference());
        if (backReference != null && (!backReference.isCrossModel() || !"keep".equals(backReference.getTargetDeleteRule()))) {
            issues.add(subject + " reverses a deleted source, so [" + reversed.getName() + "." + backReference.getName()
                    + "] must be a cross-model relation declaring `whenTargetDeleted: keep` - the reversal finds the original through it"
                    + " after the delete, which `restrict` (the default) refuses, `nullify` clears and `cascade` deletes it with");
        }
    }

    private static void validatePostings(IntentModel model, Set<String> usesAliases, List<String> issues) {
        java.util.Map<String, EntityIntent> byName = new java.util.HashMap<>();
        for (EntityIntent entity : model.getEntities()) {
            if (entity.getName() != null) {
                byName.put(entity.getName(), entity);
            }
        }
        for (PostingIntent posting : model.getPostings()) {
            if (posting.getName() == null || posting.getName()
                                                    .isBlank()) {
                issues.add("posting has no name");
                continue;
            }
            String subject = "posting [" + posting.getName() + "]";
            // event: exactly one trigger - `onTransition` (a status write; requires the `when`
            // status guard), `onCreate` (the source's insert - the trigger for a source with no
            // status lifecycle at all, e.g. a booked payment whose only event is being created;
            // `when` stays optional there as a plain `<Property> == <number>` guard) or `onPhase`
            // (a declared enrichment phase - the moment a value a listener computes has been
            // written, which is the only moment a posting reading that value may observe; the
            // guard is optional there too, the phase already being one moment).
            Object onTransition = posting.getEvent() == null ? null
                    : posting.getEvent()
                             .get("onTransition");
            Object onCreate = posting.getEvent() == null ? null
                    : posting.getEvent()
                             .get("onCreate");
            Object onPhase = posting.getEvent() == null ? null
                    : posting.getEvent()
                             .get(EventBinding.ON_PHASE);
            // ...or `onDelete` (#7634), on a reversal only: a deleted source has nothing left to post,
            // only the entry posted for it to red-storno.
            Object onDelete = posting.getEvent() == null ? null
                    : posting.getEvent()
                             .get("onDelete");
            int triggers =
                    (onTransition == null ? 0 : 1) + (onCreate == null ? 0 : 1) + (onPhase == null ? 0 : 1) + (onDelete == null ? 0 : 1);
            if (triggers == 0) {
                issues.add(subject + " requires `event: { onTransition: <SourceEntity>, ... }`,"
                        + " `event: { onCreate: <SourceEntity>, ... }` or `event: { onPhase: <SourceEntity>, phase: <name> }`");
            } else if (triggers > 1) {
                issues.add(subject
                        + " event declares more than one of onTransition/onCreate/onPhase/onDelete - exactly one trigger is allowed");
            } else {
                String source = String.valueOf(
                        onTransition != null ? onTransition : onCreate != null ? onCreate : onPhase != null ? onPhase : onDelete);
                if (onDelete != null && (posting.getReverses() == null || posting.getReverses()
                                                                                 .isBlank())) {
                    issues.add(subject + " binds onDelete, which only a reversal (`reverses:`) may - a deleted source has nothing to post,"
                            + " only the entry posted for it to red-storno");
                }
                Object alias = posting.getEvent()
                                      .get("model");
                if (alias != null && !usesAliases.contains(String.valueOf(alias))) {
                    issues.add(subject + " event model [" + alias + "] is not declared in uses:");
                }
                if (alias == null && !byName.containsKey(source)) {
                    issues.add(subject + " event source [" + source
                            + "] is not a declared entity (declare `model:` for a cross-model source)");
                }
                validatePhaseBinding(posting.getEvent(), subject, alias != null ? null : byName.get(source), issues);
                Object when = posting.getEvent()
                                     .get("when");
                if (when instanceof List) {
                    issues.add(subject + " event when does not take a list here - the ANDed list form (dirigible #6957) is available"
                            + " on generates events and process triggers");
                } else if (onTransition != null) {
                    if (when == null || !String.valueOf(when)
                                               .matches("\\s*\\w+\\s*==\\s*\\d+\\s*")) {
                        issues.add(subject + " event requires `when: \"<Property> == <status seed id>\"`");
                    }
                } else if (when != null && !String.valueOf(when)
                                                  .matches("\\s*\\w+\\s*==\\s*\\d+\\s*")) {
                    issues.add(subject + " event when [" + when + "] must be `<Property> == <numeric value>`");
                }
            }
            // Reversal mode: creates/backReference/rule/map/items are inherited from the reversed
            // sibling; the reversal declares only its own event + the storno self-link.
            if (posting.getReverses() != null && !posting.getReverses()
                                                         .isBlank()) {
                PostingIntent sibling = null;
                for (PostingIntent candidate : model.getPostings()) {
                    if (candidate != posting && posting.getReverses()
                                                       .equals(candidate.getName())) {
                        sibling = candidate;
                    }
                }
                if (sibling == null) {
                    issues.add(subject + " reverses unknown posting [" + posting.getReverses() + "] - it must name a sibling"
                            + " posting in this block");
                    continue;
                }
                if (onDelete != null) {
                    validateDeleteReversal(posting, sibling, byName, subject, issues);
                }
                if (posting.getCreates() != null || posting.getBackReference() != null || posting.getRule() != null
                        || posting.getMap() != null || (posting.getItems() != null && !posting.getItems()
                                                                                              .isEmpty())) {
                    issues.add(subject + " is a reversal - creates/backReference/rule/map/items are inherited from ["
                            + posting.getReverses() + "] and must not be declared");
                }
                EntityIntent reversed = sibling.getCreates() == null ? null : byName.get(sibling.getCreates());
                if (posting.getStorno() == null || posting.getStorno()
                                                          .isBlank()) {
                    issues.add(subject + " requires `storno: <self relation>` - the created entity's link to the reversed document");
                } else if (reversed != null) {
                    RelationIntent storno = toOneRelationByName(reversed, posting.getStorno());
                    if (storno == null || !reversed.getName()
                                                   .equals(storno.getTo())
                            || storno.isCrossModel()) {
                        issues.add(subject + " storno [" + posting.getStorno() + "] must be a to-one SELF-relation of ["
                                + reversed.getName() + "]");
                    }
                }
                continue;
            }
            if (posting.getStorno() != null && !posting.getStorno()
                                                       .isBlank()) {
                issues.add(subject + " declares storno without reverses - the storno link belongs to the reversal posting");
            }
            // creates + items child + backReference
            EntityIntent creates = posting.getCreates() == null ? null : byName.get(posting.getCreates());
            if (creates == null) {
                issues.add(subject + " `creates` must name a local entity");
                continue;
            }
            EntityIntent itemsEntity = compositionChildOf(creates, model.getEntities());
            if (itemsEntity == null) {
                issues.add(subject + " `creates` entity [" + creates.getName() + "] must own a composition items child");
                continue;
            }
            if (posting.getBackReference() == null || toOneRelationByName(creates, posting.getBackReference()) == null) {
                issues.add(subject + " `backReference` must name a to-one relation of [" + creates.getName()
                        + "] pointing at the source document");
            }
            if (posting.getMap() != null) {
                for (String key : posting.getMap()
                                         .keySet()) {
                    if (!hasPropertyIgnoreCase(creates, key)) {
                        issues.add(subject + " map [" + key + "] is not a field or to-one relation of [" + creates.getName() + "]");
                    }
                }
            }
            // rule
            EntityIntent ruleEntity = null;
            if (posting.getRule() != null) {
                ruleEntity = byName.get(String.valueOf(posting.getRule()
                                                              .get("entity")));
                Object match = posting.getRule()
                                      .get("match");
                if (ruleEntity == null) {
                    issues.add(subject + " rule.entity must name a local entity");
                } else if (!(match instanceof java.util.Map) || ((java.util.Map<?, ?>) match).size() != 1) {
                    issues.add(subject + " rule.match must be a single `column: literal` selector");
                } else {
                    validateRuleMatchIsNotTranslated(subject, ruleEntity, (java.util.Map<?, ?>) match, issues);
                    validateRuleMatchHasALiteral(subject, (java.util.Map<?, ?>) match, issues);
                }
            }
            // items
            if (posting.getItems() == null || posting.getItems()
                                                     .isEmpty()) {
                issues.add(subject + " requires at least one items row");
                continue;
            }
            // The event source entity - resolvable here only for a LOCAL source; a cross-model source
            // (event.model alias) is resolved at generation time via CrossModelSupport, so its relations
            // cannot be deep-checked at parse time. The FK-copy item cell (issue #6533) is therefore
            // shape-validated always, and target-entity-matched only when the source is local.
            Object eventAlias = posting.getEvent() == null ? null
                    : posting.getEvent()
                             .get("model");
            EntityIntent postingSource =
                    eventAlias == null ? byName.get(String.valueOf(onTransition != null ? onTransition : onCreate)) : null;
            int itemNumber = 0;
            for (java.util.Map<String, String> row : posting.getItems()) {
                itemNumber++;
                for (java.util.Map.Entry<String, String> cell : row.entrySet()) {
                    String key = cell.getKey();
                    String value = cell.getValue() == null ? "" : cell.getValue();
                    if ("when".equals(key)) {
                        validateRowGuard(subject + " item " + itemNumber, value, postingSource, issues);
                        continue;
                    }
                    if (!hasPropertyIgnoreCase(itemsEntity, key)) {
                        issues.add(subject + " item [" + key + "] is not a field or to-one relation of [" + itemsEntity.getName() + "]");
                    }
                    // Conditional rule column (#6534): the rule-row column is chosen by a source
                    // classifier - `rule(by: <field>, cases: { <id>: <column>, ... }, default: <column>? )`.
                    // The by/cases selector already branches the account, so it replaces the when:-gated
                    // row pair; a when: on the same row is redundant and rejected.
                    java.util.Optional<PostingRuleSelector> selector = PostingRuleSelector.parse(value);
                    if (selector.isPresent()) {
                        PostingRuleSelector sel = selector.get();
                        if (ruleEntity == null) {
                            issues.add(subject + " item [" + key + "] references rule(by: ...) but the posting declares no rule");
                        }
                        if (row.containsKey("when")) {
                            issues.add(subject + " item [" + key + "] combines a conditional rule(by: ...) with a when: guard"
                                    + " - the by/cases selector already branches the account; drop the when:");
                        }
                        if (sel.cases()
                               .isEmpty()) {
                            issues.add(subject + " item [" + key + "] rule(by: ...) declares no cases");
                        }
                        // `by` reads the source at runtime (Calc, as a number); deep-check it only for a
                        // LOCAL source - a cross-model source is resolved at generation time.
                        if (postingSource != null && !hasPropertyIgnoreCase(postingSource, sel.by())) {
                            issues.add(subject + " rule(by: " + sel.by() + ") is not a field or to-one relation of the source ["
                                    + postingSource.getName() + "]");
                        }
                        for (java.util.Map.Entry<String, String> caseEntry : sel.cases()
                                                                                .entrySet()) {
                            if (!caseEntry.getKey()
                                          .matches("-?\\d+(\\.\\d+)?")) {
                                issues.add(subject + " rule(by: ...) case key [" + caseEntry.getKey()
                                        + "] must be a number (the classifier's seed id)");
                            }
                            if (ruleEntity != null && !isRuleColumn(ruleEntity, caseEntry.getValue())) {
                                issues.add(subject + " rule(by: ...) case column [" + caseEntry.getValue()
                                        + "] is not a field or to-one relation of [" + ruleEntity.getName() + "]");
                            }
                        }
                        if (sel.defaultColumn() != null && ruleEntity != null && !isRuleColumn(ruleEntity, sel.defaultColumn())) {
                            issues.add(subject + " rule(by: ...) default column [" + sel.defaultColumn()
                                    + "] is not a field or to-one relation of [" + ruleEntity.getName() + "]");
                        }
                        continue;
                    }
                    java.util.regex.Matcher ruleRef = java.util.regex.Pattern.compile("\\s*rule\\((\\w+)\\)\\s*")
                                                                             .matcher(value);
                    if (ruleRef.matches()) {
                        if (ruleEntity == null) {
                            issues.add(subject + " item [" + key + "] references rule(...) but the posting declares no rule");
                        } else if (!isRuleColumn(ruleEntity, ruleRef.group(1))) {
                            issues.add(subject + " rule(" + ruleRef.group(1) + ") is not a field or to-one relation of ["
                                    + ruleEntity.getName() + "]");
                        }
                    } else if (toOneRelationByName(itemsEntity, key) != null) {
                        // Source-FK copy (issue #6533): a to-one relation item cell copies a source
                        // to-one FK onto the line (the counterparty dimension). Its value must be a bare
                        // source relation name, not a Calc expression - you cannot arithmetic-evaluate a
                        // FK. When the source is local, the copied relation must exist on it and be
                        // to-one to the SAME entity as the item relation.
                        String rhs = value.trim();
                        if (!rhs.matches("\\w+")) {
                            issues.add(subject + " item [" + key + "] is a to-one relation - its value must copy a source"
                                    + " to-one relation (a bare source relation name), not an expression [" + value + "]");
                        } else if (postingSource != null) {
                            RelationIntent itemRelation = toOneRelationByName(itemsEntity, key);
                            RelationIntent sourceRelation = toOneRelationByName(postingSource, rhs);
                            if (sourceRelation == null) {
                                issues.add(subject + " item [" + key + "] copies [" + rhs + "] which is not a to-one relation of the"
                                        + " source entity [" + postingSource.getName() + "]");
                            } else if (!java.util.Objects.equals(itemRelation.getTo(), sourceRelation.getTo())
                                    || !java.util.Objects.equals(itemRelation.getModel(), sourceRelation.getModel())) {
                                issues.add(subject + " item [" + key + "] and its copied source [" + rhs + "] must be to-one to the same"
                                        + " entity (item -> [" + itemRelation.getTo() + "], source -> [" + sourceRelation.getTo() + "])");
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * The {@code when} of a posting item row or a computed line (dirigible #7993): one
     * {@link CheckSupport#SOURCE_TERM} or several ANDed. A guard that does not read is refused - the
     * generator has nothing to render for it. Over a LOCAL source each term must also read a field or a
     * to-one of it, and a string term a string field, because both mistakes would be silent: the
     * arithmetic evaluator reads a missing field as zero, and a string never equals a number. A
     * cross-model source is resolved at generation, where only the shape is known.
     *
     * @param subject the message prefix naming the posting (or the generate) and the row
     * @param when the authored guard
     * @param source the local source entity, or {@code null} when it is not resolvable here
     * @param issues the issues, appended to
     */
    private static void validateRowGuard(String subject, String when, EntityIntent source, List<String> issues) {
        List<CheckSupport.SourceTerm> terms = CheckSupport.sourceTerms(when);
        if (terms == null) {
            issues.add(subject + " when [" + when + "] must be `<SourceField> <op> <value>` or a list of them (ANDed) - `==`/`!=`"
                    + " against a quoted string, or `==`/`!=`/`<`/`<=`/`>`/`>=` against a number");
            return;
        }
        if (source == null) {
            return;
        }
        for (CheckSupport.SourceTerm term : terms) {
            FieldIntent field = CheckSupport.field(source, term.property());
            if (field == null && CheckSupport.toOne(source, term.property()) == null) {
                issues.add(subject + " when [" + when + "] reads [" + term.property() + "], which is not a field or to-one relation of the"
                        + " source [" + source.getName() + "]");
            } else if (term.text() && (field == null || !Set.of("string", "text")
                                                            .contains(CheckSupport.guardType(field.getType())))) {
                issues.add(subject + " when [" + when + "] compares [" + term.property() + "] with a string, but it is not a string field"
                        + " of the source [" + source.getName() + "]");
            }
        }
    }

    /**
     * The value vocabulary of a {@code posts:} {@code set:} entry: a per-item or source copy, a number,
     * a boolean, {@code null}, or a plain constant. A value that reads as an expression the renderer
     * cannot compile - a dotted path off anything but {@code item} / {@code source}, or a negation of
     * anything but a per-item copy - is refused here.
     *
     * <p>
     * It is refused rather than rendered because both other outcomes are silent: passing the text
     * through emits a bare Java identifier and breaks the compile of the whole generated module
     * (dirigible #7246), and rendering it as a string constant would put the text of the path into the
     * ledger cell instead of the value it names. An author who really means the text quotes it - in the
     * one spelling that survives YAML, which the refusal now prints ({@code '"Receipt.Store"'}: YAML
     * strips a single level of quoting, so the earlier remedy {@code "Receipt.Store"} arrived back as
     * the same bare path and earned the same refusal, dirigible #7287).
     *
     * <p>
     * The second refusal here is a TYPE one: a constant the target column cannot hold - a text into a
     * {@code decimal}, a fraction into a {@code long}, anything into a date - reaches {@code javac} as
     * a literal of the wrong type and breaks the same compile the first refusal exists to protect.
     *
     * @param model the model
     * @param issues the collected issues
     */
    private static void validatePostSets(IntentModel model, List<String> issues) {
        Map<String, EntityIntent> byName = IntentEntities.byName(model);
        for (PostIntent post : model.getPosts()) {
            String subject = "posts [" + post.getName() + "]";
            EntityIntent target = post.getInto() == null ? null : byName.get(post.getInto());
            for (Map.Entry<String, String> assignment : post.getSet()
                                                            .entrySet()) {
                String field = assignment.getKey();
                String value = assignment.getValue();
                if (PostSetSupport.isUnsupportedExpression(value)) {
                    issues.add(subject + " set [" + field + "]: value [" + value
                            + "] is not a value this rule can render - write item.<Field>, source.<Field>,"
                            + " -item.<Field>, a number, or a plain constant; write it as " + PostSetSupport.quotedSpelling(value)
                            + " to mean that text (YAML strips a single level of quoting, so the double quotes"
                            + " need the single ones around them to survive).");
                    continue;
                }
                String mismatch = PostSetSupport.typeMismatch(value, PostSetSupport.targetType(target, byName, field));
                if (mismatch != null) {
                    issues.add(subject + " set [" + field + "]: value [" + value + "] does not fit [" + post.getInto() + "." + field
                            + "] - " + mismatch + ".");
                }
            }
        }
    }

    /**
     * One rule per at-most-once guard: no two event-driven {@code generates:} / {@code posts:} rules
     * may share a target entity AND the back-reference relation their guard queries.
     *
     * <p>
     * The generated guard is {@code findAll(eq(<backReference>, sourceId))} - it asks whether the
     * source already has a row through that relation, and is indifferent to WHICH rule wrote it. So two
     * rules sharing both silently divide into a winner and a loser: whichever fires first claims the
     * source forever, and the other returns that row instead of writing anything - for this source and
     * for every future one. Nothing shows up at runtime; the loser looks like a rule whose condition
     * never matched. And disjoint {@code when} guards do not save it, because the collision is decided
     * by the target's EXISTENCE, not by the condition that led to it.
     *
     * <p>
     * Both are static in the model, so this is an authoring-time message instead. A
     * {@code mode: append} rule has no guard of its own, so two of them cannot collide - but the rows
     * it appends still carry the back-reference, which is enough to permanently satisfy a guarded
     * sibling's lookup, so that pairing is reported too.
     *
     * @param model the model
     * @param issues the collected issues
     */
    private static void validateIdempotencyGuardOwnership(IntentModel model, List<String> issues) {
        Map<String, EntityIntent> byName = new HashMap<>();
        for (EntityIntent entity : model.getEntities()) {
            if (entity.getName() != null) {
                byName.put(entity.getName(), entity);
            }
        }
        Map<String, List<GuardClaim>> claims = new LinkedHashMap<>();
        for (GeneratesIntent g : model.getGenerates()) {
            // A cross-model target or source is resolved from the owner's .model at generation time, so
            // neither its key nor its back-reference is knowable here.
            if (!g.isEventDriven() || g.getTo() == null || g.getUses() != null || g.isCrossModelSource()) {
                continue;
            }
            EntityIntent source = g.getFrom() == null ? null : byName.get(g.getFrom());
            String sourceKey = source == null ? null : IntentEntities.keyFieldName(source);
            String backReference = sourceKey == null ? null : backReferenceOf(g.getMap(), sourceKey);
            if (backReference == null) {
                // An event-driven rule with no back-reference in its map is already refused, with a
                // message about the missing guard rather than about sharing one.
                continue;
            }
            claim(claims, g.getTo(), backReference, "generates [" + g.getName() + "]", !g.isAppendMode());
        }
        for (PostIntent p : model.getPosts()) {
            if (p.getInto() == null || p.getIdempotentBy() == null || p.getIdempotentBy()
                                                                       .isBlank()) {
                continue;
            }
            claim(claims, p.getInto(), p.getIdempotentBy(), "posts [" + p.getName() + "]", true);
        }
        for (List<GuardClaim> sharing : claims.values()) {
            reportGuardCollision(sharing, issues);
        }
    }

    /** The target's to-one back to the source: the {@code map:} key whose value is the source's key. */
    private static String backReferenceOf(Map<String, String> map, String sourceKey) {
        for (Map.Entry<String, String> mapping : map.entrySet()) {
            if (mapping.getValue() != null && mapping.getValue()
                                                     .equalsIgnoreCase(sourceKey)) {
                return mapping.getKey();
            }
        }
        return null;
    }

    private static void claim(Map<String, List<GuardClaim>> claims, String target, String backReference, String subject, boolean guarded) {
        String key = target.toLowerCase(Locale.ROOT) + "#" + backReference.toLowerCase(Locale.ROOT);
        claims.computeIfAbsent(key, k -> new ArrayList<>())
              .add(new GuardClaim(subject, target, backReference, guarded));
    }

    /**
     * Reports one shared guard. Two rules that both append are left alone - neither reads the other's
     * rows - so a collision needs at least one guarded claimant, and the message names it as the loser
     * because it is the one that stops writing.
     */
    private static void reportGuardCollision(List<GuardClaim> sharing, List<String> issues) {
        if (sharing.size() < 2) {
            return;
        }
        List<GuardClaim> guarded = sharing.stream()
                                          .filter(GuardClaim::guarded)
                                          .toList();
        if (guarded.isEmpty()) {
            return;
        }
        GuardClaim first = guarded.get(0);
        String others = sharing.stream()
                               .filter(claim -> claim != first)
                               .map(claim -> claim.subject() + (claim.guarded() ? "" : " (mode: append)"))
                               .collect(java.util.stream.Collectors.joining(", "));
        issues.add(first.subject() + " shares its at-most-once guard on [" + first.target() + "] through back-reference ["
                + first.backReference() + "] with " + others
                + " - that guard asks whether the source already has a row through that relation and cannot tell which rule wrote it,"
                + " so whichever fires first claims the source permanently and the rest silently never write again."
                + " Give them separate back-references or separate targets, or declare `mode: append` on every one of them if each"
                + " event should add a row.");
    }

    /** One rule's claim on a (target, back-reference) guard. */
    private record GuardClaim(String subject, String target, String backReference, boolean guarded) {
    }

    private static void validateGenerates(IntentModel model, Set<String> entityNames, Set<String> usesAliases, List<String> issues) {
        Map<String, EntityIntent> byName = new HashMap<>();
        for (EntityIntent entity : model.getEntities()) {
            if (entity.getName() != null) {
                byName.put(entity.getName(), entity);
            }
        }
        Set<String> names = new HashSet<>();
        for (GeneratesIntent g : model.getGenerates()) {
            if (g.getName() == null || g.getName()
                                        .isBlank()) {
                issues.add("generates action has no name");
                continue;
            }
            String name = g.getName();
            if (!names.add(name)) {
                issues.add("duplicate generates action [" + name + "]");
            }
            if (g.isPrimary() && "page".equals(g.getScope())) {
                issues.add("generates action [" + name
                        + "] declares primary but has scope [page] - the filled button is a record's, so primary needs scope: entity");
            }
            // A cross-model SOURCE (fromUses:) is resolved from the OWNER's .model at generation time,
            // exactly as a cross-model target is - nothing about it is checkable against this model's
            // entities, so every local check below is skipped for it (the glue generator fails loudly
            // if the owner model cannot be resolved).
            boolean crossModelSource = g.isCrossModelSource();
            if (crossModelSource && !usesAliases.contains(g.getFromUses())) {
                issues.add("generates [" + name + "] fromUses unknown model alias [" + g.getFromUses()
                        + "] (declare it under the model's uses:)");
            }
            if (g.getSourceStatus() != null && !crossModelSource) {
                // The completion hook flips the SOURCE's status after the target is created - it
                // needs the EntityStatus relation to write to.
                EntityIntent from = g.getFrom() == null ? null : byName.get(g.getFrom());
                boolean hasStatus = false;
                if (from != null) {
                    for (RelationIntent relation : from.getRelations()) {
                        if (relation.isEntityStatus()) {
                            hasStatus = true;
                        }
                    }
                }
                if (from != null && !hasStatus) {
                    issues.add("generates [" + name + "] sourceStatus requires the from entity [" + g.getFrom()
                            + "] to declare a function: EntityStatus relation");
                }
            }
            EntityIntent source = null;
            if (g.getFrom() == null || g.getFrom()
                                        .isBlank()) {
                issues.add("generates [" + name + "] has no from entity");
            } else if (crossModelSource) {
                source = null; // owned elsewhere - resolved against the owner's .model, not this one
            } else if (!entityNames.contains(g.getFrom())) {
                issues.add("generates [" + name + "] from references unknown entity [" + g.getFrom()
                        + "] (add a fromUses: alias if the source lives in another model)");
            } else {
                source = byName.get(g.getFrom());
            }
            if (g.getTo() == null || g.getTo()
                                      .isBlank()) {
                issues.add("generates [" + name + "] has no to entity");
            }
            boolean crossModel = g.getUses() != null && !g.getUses()
                                                          .isBlank();
            if (crossModel) {
                if (!usesAliases.contains(g.getUses())) {
                    issues.add(
                            "generates [" + name + "] uses unknown model alias [" + g.getUses() + "] (declare it under the model's uses:)");
                }
            } else if (g.getTo() != null && !g.getTo()
                                              .isBlank()
                    && !entityNames.contains(g.getTo())) {
                issues.add("generates [" + name + "] to references unknown entity [" + g.getTo()
                        + "] (add a uses: alias if the target lives in another model)");
            }
            String forEntity = g.getForEntity();
            if (forEntity == null || forEntity.isBlank()) {
                issues.add("generates [" + name + "] has no forEntity");
            } else if (crossModelSource) {
                // The button is contributed onto the SOURCE's view, which the owner model generates and
                // which lives in the owner's project. Hosting it on some other view would need a record
                // of that view to carry the source id - there is none.
                if (!forEntity.equals(g.getFrom())) {
                    issues.add("generates [" + name + "] has a cross-model source (fromUses [" + g.getFromUses()
                            + "]), so forEntity must be the source entity [" + g.getFrom() + "] - the button is contributed onto "
                            + "the owner model's view; it cannot be hosted on a local view [" + forEntity + "]");
                }
            } else if (!entityNames.contains(forEntity)) {
                issues.add("generates [" + name + "] forEntity references unknown entity [" + forEntity + "]");
            }
            String scope = g.getScope();
            if (!"entity".equals(scope) && !"page".equals(scope)) {
                issues.add("generates [" + name + "] has invalid scope [" + scope + "] (expected 'entity' or 'page')");
            }
            validateGeneratesEvent(g, name, source, crossModelSource, model, issues);
            // One row per report row (#8329) maps the report's columns, checked by ReportItemsSupport below.
            validateMapSource(source, byName, g.hasReportRows() ? Map.of() : g.getMap(), "generates [" + name + "]", "map", true, issues);
            validateMapTarget(crossModel || g.getTo() == null ? null : byName.get(g.getTo()), g.getMap(), "generates [" + name + "]", "map",
                    issues);
            // Lines read from a report (#8329) are checked by ReportItemsSupport, below.
            if (g.getItems() != null && !g.getItems()
                                          .isFromReport()) {
                GeneratesItemsIntent items = g.getItems();
                EntityIntent itemSource = null;
                if (items.getFrom() == null || items.getFrom()
                                                    .isBlank()) {
                    issues.add("generates [" + name + "] items has no from entity");
                } else if (crossModelSource) {
                    // The source's items belong to the source - i.e. to the owner model, resolved there.
                    itemSource = null;
                } else if (!entityNames.contains(items.getFrom())) {
                    issues.add("generates [" + name + "] items from references unknown entity [" + items.getFrom() + "]");
                } else {
                    itemSource = byName.get(items.getFrom());
                }
                if (items.getTo() == null || items.getTo()
                                                  .isBlank()) {
                    issues.add("generates [" + name + "] items has no to entity");
                }
                validateMapSource(itemSource, byName, items.getMap(), "generates [" + name + "]", "items map", false, issues);
                // The item target lives in the SAME model as the header target, so a cross-model header
                // implies a cross-model item - resolved in the owner's .model, not here.
                validateMapTarget(crossModel || items.getTo() == null ? null : byName.get(items.getTo()), items.getMap(),
                        "generates [" + name + "]", "items map", issues);
                validateGeneratesItemsWhere(items, "generates [" + name + "]", itemSource, issues);
                validateGeneratesItemsBackLink(g, itemSource, crossModel, issues);
            }
            if (g.hasUnique()) {
                // The natural key is a SCHEDULE's idempotency guard (issue #7070). An on-demand
                // create-from already has a cardinality of its own - the event mode, guarded by the
                // back-reference to the one source record it was triggered from - and accepting a
                // second, differently-shaped guard here would leave two answers to "may this run
                // again".
                issues.add("generates [" + name + "] declares unique - the natural key is a scheduled generation's idempotency guard;"
                        + " an on-demand create-from's cardinality is its event mode (once / append)");
            }
            validateGeneratesFromStatus(g, name, byName, crossModelSource, issues);
            validateGeneratesWhen(g, name, byName, crossModelSource, issues);
            validateGeneratesItemLines(g, name, source, byName, model.getEntities(), crossModel, issues);
            validateGeneratesPrompt(g, name, byName, crossModel, crossModelSource, issues);
            validateGeneratesDialogTexts(g, name, byName, crossModelSource, issues);
            validateGeneratesLink(g, name, byName, crossModel, crossModelSource, issues);
            validateGeneratesReopen(g, name, source, crossModelSource, byName, crossModel, model, issues);
            ReportItemsSupport.validate(g, source, byName, model, crossModel, issues);
        }
    }

    /**
     * Validate every entity's {@code createItems:} block (issue #9194): the lines of the document a
     * to-one relation names, copied on a plain create. It is a create-from's {@code items:} mirror, so
     * its maps are held to the same rules; what is checked additionally is what a create-from states
     * and this block implies - that {@code via} is a to-one of the entity, that {@code from} is a
     * collection of the document it points at, and that {@code to} is the entity's own line collection.
     * A cross-model source's lines live in the owner model and are checked at generation.
     */
    private static void validateCreateItems(IntentModel model, List<String> issues) {
        Map<String, EntityIntent> byName = new HashMap<>();
        for (EntityIntent entity : model.getEntities()) {
            if (entity.getName() != null) {
                byName.put(entity.getName(), entity);
            }
        }
        for (EntityIntent entity : model.getEntities()) {
            CreateItemsIntent declared = entity.getCreateItems();
            if (declared == null || entity.getName() == null) {
                continue;
            }
            String subject = "entity [" + entity.getName() + "] createItems";
            RelationIntent via = null;
            if (isBlank(declared.getVia())) {
                issues.add(subject + " has no via relation - the to-one of [" + entity.getName() + "] naming the source document");
            } else {
                via = toOneRelationByName(entity, declared.getVia());
                if (via == null) {
                    issues.add(subject + " via [" + declared.getVia() + "] is not a manyToOne/oneToOne relation of [" + entity.getName()
                            + "]");
                } else if (via.isComposition()) {
                    issues.add(subject + " via [" + declared.getVia() + "] is the composition to the master of [" + entity.getName()
                            + "] - name the relation to the source document whose lines are copied");
                    via = null;
                }
            }
            EntityIntent lineSource = null;
            if (isBlank(declared.getFrom())) {
                issues.add(subject + " has no from entity");
            } else if (via != null && !via.isCrossModel()) {
                lineSource = byName.get(declared.getFrom());
                if (lineSource == null) {
                    issues.add(subject + " from references unknown entity [" + declared.getFrom() + "]");
                } else if (toOneRelationTo(lineSource, via.getTo(), false) == null) {
                    issues.add(subject + " from [" + declared.getFrom() + "] is not a collection of [" + via.getTo()
                            + "] - it declares no to-one relation [" + via.getTo() + "] to it");
                    lineSource = null;
                }
            }
            EntityIntent line = null;
            if (isBlank(declared.getTo())) {
                issues.add(subject + " has no to entity");
            } else {
                line = byName.get(declared.getTo());
                if (line == null) {
                    issues.add(subject + " to references unknown entity [" + declared.getTo() + "]");
                } else if (toOneRelationTo(line, entity.getName(), true) == null) {
                    issues.add(subject + " to [" + declared.getTo() + "] is not a line collection of [" + entity.getName()
                            + "] - it declares no composition relation [" + entity.getName() + "] to it");
                    line = null;
                }
            }
            if (declared.getMap()
                        .isEmpty()) {
                issues.add(subject + " has no map - name the line properties the copy carries over");
            }
            if (line != null && declared.getMap()
                                        .keySet()
                                        .stream()
                                        .anyMatch(entity.getName()::equalsIgnoreCase)) {
                issues.add(subject + " map writes [" + entity.getName() + "] - the line's reference to its [" + entity.getName()
                        + "] is set by the copy");
            }
            validateMapSource(lineSource, byName, declared.getMap(), subject, "map", false, issues);
            validateMapTarget(line, declared.getMap(), subject, "map", issues);
            validateMapTarget(line, declared.getDefaults(), subject, "defaults", issues);
        }
    }

    /**
     * The to-one relation of {@code entity} named after {@code target} and pointing at it - the foreign
     * key a create-from reads a line's document through. With {@code composition}, only the composition
     * that makes the entity a line of that document.
     */
    private static RelationIntent toOneRelationTo(EntityIntent entity, String target, boolean composition) {
        if (entity.getRelations() == null) {
            return null;
        }
        for (RelationIntent relation : entity.getRelations()) {
            boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
            if (toOne && relation.getName() != null && IntentNaming.pascalCase(relation.getName())
                                                                   .equals(IntentNaming.pascalCase(target))
                    && target.equals(relation.getTo()) && !relation.isCrossModel() && (!composition || relation.isComposition())) {
                return relation;
            }
        }
        return null;
    }

    /**
     * Validate the source-row rule of a create-from's mirror items block (issue #7091): which rows of
     * the source document become lines of the target, and what an unqualified one costs.
     *
     * <p>
     * The conditions are the field/op/value triples a {@code schedules[].where} carries, checked the
     * same way - a supported operator, and a moment value ({@code CURRENT_DATE} and friends) whose
     * shape the compared field can carry. What is checked additionally is the {@code field} itself:
     * unlike a schedule's query, whose source may be a cross-model row or an {@code audit:} column this
     * model cannot see, an items rule reads a LOCAL row being cloned, so a name it does not declare
     * could only ever be a condition the database rejects on the first click. The items of a
     * cross-model source ({@code fromUses:}) are the exception: they live in the owner model, so their
     * fields - and the status condition, which there may only give the seed id (#7225) - are checked at
     * generation time against the owner's {@code .model}.
     *
     * <p>
     * {@code refuse:} requires the rule: without conditions no row is ever unqualified, so the message
     * is a promise nothing can keep - the class of authored-but-unconsumed key this module refuses
     * everywhere else.
     */
    private static void validateGeneratesItemsWhere(GeneratesItemsIntent items, String subject, EntityIntent itemSource,
            List<String> issues) {
        if (items.hasRefuse() && !items.hasWhere()) {
            issues.add(subject + " items declares refuse with no where - nothing can be unqualified without a source-row rule;"
                    + " add the where conditions the refused rows fail");
        }
        if (!items.hasWhere()) {
            return;
        }
        for (ScheduleConditionIntent condition : items.getWhere()) {
            if (condition.getField() == null || condition.getField()
                                                         .isBlank()) {
                issues.add(subject + " items has a where-condition with no field");
                continue;
            }
            if (!SCHEDULE_OPERATORS.contains(condition.getOp())) {
                issues.add(subject + " items where-condition uses unsupported operator [" + condition.getOp()
                        + "] (supported: eq/ne/gt/ge/lt/le/like)");
            }
            if (itemSource != null && !hasPropertyIgnoreCase(itemSource, condition.getField())) {
                issues.add(subject + " items where-condition reads [" + condition.getField()
                        + "], which is not a field or to-one relation of [" + itemSource.getName() + "]");
            }
            validateScheduleMoment(condition, itemSource, subject + " items", issues);
            validateWhereStatusValue(condition, itemSource, subject + " items", issues);
        }
    }

    /**
     * The mark a create-from writes on each source row it consumed (issue #7956): a to-one of the item
     * source to the TARGET, so the row names the document it became a line of and a later run can tell
     * it is spent. A cross-model source's items live in the owner model and are checked at generation.
     */
    private static void validateGeneratesItemsBackLink(GeneratesIntent g, EntityIntent itemSource, boolean crossModel,
            List<String> issues) {
        String backLink = g.getItems()
                           .getBackLink();
        if (!g.getItems()
              .hasBackLink() || itemSource == null) {
            return;
        }
        RelationIntent relation = toOneRelationByName(itemSource, backLink);
        if (relation == null || relation.isComposition() || !java.util.Objects.equals(relation.getTo(), g.getTo())
                || !java.util.Objects.equals(relation.isCrossModel() ? relation.getModel() : null, crossModel ? g.getUses() : null)) {
            issues.add("generates [" + g.getName() + "] items backLink [" + backLink + "] must be a manyToOne/oneToOne of ["
                    + itemSource.getName() + "] to the target [" + g.getTo() + "]" + (crossModel ? " (model [" + g.getUses() + "])" : "")
                    + " - each consumed row is marked with the document it became a line of");
        }
        // A row stays consumed only while a line carries it (#8977), and a line names the row it carries
        // through the items map's copy of the row's key - as the header names its source.
        if (!g.getItems()
              .getMap()
              .containsValue(seedIdField(itemSource))) {
            issues.add("generates [" + g.getName() + "] items backLink [" + backLink + "] needs the items map to copy the ["
                    + itemSource.getName() + "]'s [" + seedIdField(itemSource) + "] onto the line (e.g. `map: { " + itemSource.getName()
                    + ": " + seedIdField(itemSource) + " }`) - deleting a line frees the row it carried through that reference");
        }
    }

    /**
     * Validate the from-status guard of a create-from (issue #7068): the statuses the SOURCE may stand
     * in for the action to run at all.
     *
     * <p>
     * It is refused where it could not be evaluated or could not mean anything: a source with no
     * {@code function: EntityStatus} relation has no column to read, a {@code page}-scoped action has
     * no record to read it from, and an allow-list containing the {@code sourceStatus} the action
     * itself writes re-opens exactly the duplicate the guard exists to refuse - the second click would
     * find the source in an allowed status again and mint a second document.
     */
    private static void validateGeneratesFromStatus(GeneratesIntent g, String name, Map<String, EntityIntent> byName,
            boolean crossModelSource, List<String> issues) {
        if (!g.hasFromStatus()) {
            return;
        }
        if (!"entity".equals(g.getScope())) {
            issues.add("generates [" + name + "] declares fromStatus but its scope is [" + g.getScope()
                    + "] - a status guard reads the status of the record the action runs on, and a page-scoped action has none");
        }
        if (!g.hasButton()) {
            issues.add("generates [" + name + "] declares fromStatus but contributes no button (it is event-driven only)"
                    + " - the guard is on the click; qualify the moment with the event's when: guard instead,"
                    + " or add button: true to keep the click and its guard");
        }
        for (Integer status : g.getFromStatus()) {
            if (status == null) {
                issues.add("generates [" + name + "] fromStatus has an empty entry - list the status seed ids (or their seeded names)"
                        + " the source may stand in");
            }
        }
        if (g.getSourceStatus() != null && g.getFromStatus()
                                            .contains(g.getSourceStatus())) {
            issues.add("generates [" + name + "] lists its own sourceStatus [" + g.getSourceStatus()
                    + "] among the allowed fromStatus values - the completion hook moves the source there once the target exists,"
                    + " so allowing it back is a second document from the same source; drop it from fromStatus");
        }
        if (crossModelSource) {
            return; // the source's relations live in the owner .model - resolved at generation time
        }
        EntityIntent from = g.getFrom() == null ? null : byName.get(g.getFrom());
        if (from == null) {
            return; // the bad reference is already reported
        }
        boolean hasStatus = false;
        for (RelationIntent relation : from.getRelations()) {
            if (relation.isEntityStatus()) {
                hasStatus = true;
            }
        }
        if (!hasStatus) {
            issues.add("generates [" + name + "] fromStatus requires the from entity [" + g.getFrom()
                    + "] to declare a function: EntityStatus relation");
        }
    }

    /**
     * Validate the guard of a create-from on the source's own values (issue #7992): {@code when:} with
     * its {@code whenMessage:}, the {@code forbidWhen} vocabulary read off the source record.
     *
     * <p>
     * Refused where it would be silent: a condition with no message (the message is all a refused
     * caller is told), a message with no condition (a promise nothing keeps), a term that does not read
     * against the source, and - like {@code fromStatus} - a page-scoped action (no record to read) and
     * an event-driven one with no button (the guard is on the click; the event qualifies its moment
     * with its own {@code when:}). A cross-model source is refused too: its fields live in the owner's
     * {@code .model}, where nothing here can type the comparison.
     */
    private static void validateGeneratesWhen(GeneratesIntent g, String name, Map<String, EntityIntent> byName, boolean crossModelSource,
            List<String> issues) {
        String subject = "generates [" + name + "]";
        if (!g.hasWhen()) {
            if (g.getWhenMessage() != null && !g.getWhenMessage()
                                                .isBlank()) {
                issues.add(subject + " declares whenMessage with no when - nothing can refuse the click; add the when condition"
                        + " the message explains");
            }
            return;
        }
        if (g.getWhenMessage() == null || g.getWhenMessage()
                                           .isBlank()) {
            issues.add(subject + " declares when with no whenMessage - the message is what the refused caller is told");
        }
        if (!"entity".equals(g.getScope())) {
            issues.add(subject + " declares when but its scope is [" + g.getScope()
                    + "] - the guard reads the record the action runs on, and a page-scoped action has none");
        }
        if (!g.hasButton()) {
            issues.add(subject + " declares when but contributes no button (it is event-driven only) - the guard is on the click;"
                    + " qualify the moment with the event's when: guard instead, or add button: true to keep the click and its guard");
        }
        if (crossModelSource) {
            issues.add(subject + " declares when on a cross-model source (fromUses) - the source's fields live in the owner model,"
                    + " where the comparison cannot be typed; guard it with fromStatus, or declare the action in the owner model");
            return;
        }
        EntityIntent from = g.getFrom() == null ? null : byName.get(g.getFrom());
        if (from != null && CheckSupport.conditionTerms(from, byName, g.getWhen()) == null) {
            issues.add(subject + " when [" + g.getWhen() + "] does not read: each term is \"<field or to-one of " + from.getName()
                    + "> ==|!= <value | null>\"");
        }
    }

    /**
     * Validate the declared reopen of a create-from (issue #6868): {@code sourceStatusOnRetire}, the
     * INVERSE of the {@code sourceStatus} completion hook - the status the SOURCE returns to when the
     * target generated from it is retired, which is what makes "void and reissue" reachable without a
     * click.
     *
     * <p>
     * Everything here refuses a combination in which the reopen could never fire, because a reopen that
     * cannot fire is exactly the silence this feature exists to remove: the at-most-once guard steps
     * over a retired target (issue #6814) and frees the source's slot, and if nothing can refill it the
     * author is left with a model that reads as automatic and is not. So the hook must exist to be
     * inverted, the inverse must be a different status, the map must copy the source's key onto the
     * back-reference the reopen reads the source through, a local target must be one whose nomenclature
     * classifies a retiring {@code stage:} (a cross-model target's classification is its owner's, read
     * off the owner's {@code .model} at generation - #7954), and an appending create-from - which keeps
     * no guard and no slot - is refused outright.
     *
     * <p>
     * The remaining check is the source's own state machine, and it lives with the other status writes
     * in {@link #validateStatusWritesAgainstLifecycle}: the source stands at {@code sourceStatus} when
     * the retirement arrives, so the graph must declare that exact edge back.
     */
    private static void validateGeneratesReopen(GeneratesIntent g, String name, EntityIntent source, boolean crossModelSource,
            Map<String, EntityIntent> byName, boolean crossModel, IntentModel model, List<String> issues) {
        if (!g.hasReopen()) {
            return;
        }
        String subject = "generates [" + name + "]";
        if (g.getSourceStatus() == null) {
            issues.add(subject + " declares sourceStatusOnRetire but no sourceStatus - the reopen is the INVERSE of the completion"
                    + " hook, and with no flip forward the source never leaves the status its own trigger qualifies on, so there is"
                    + " nothing to return it from");
            return;
        }
        if (g.getSourceStatusOnRetire()
             .equals(g.getSourceStatus())) {
            issues.add(subject + " returns the source to [" + g.getSourceStatus()
                    + "], the very status sourceStatus flips it to - a write that leaves the status where it stands is no transition,"
                    + " so nothing would be published and nothing would re-fire; name the status the source qualified on before the"
                    + " target existed");
            return;
        }
        if (g.isAppendMode()) {
            issues.add(subject + " declares sourceStatusOnRetire with mode: append - an appending create-from keeps no at-most-once"
                    + " guard, so no slot is ever consumed for a retired target to free, and returning the source would simply append"
                    + " another " + g.getTo() + "; drop the reopen, or use mode: once");
            return;
        }
        // A BUTTON create-from used to be refused here, on the reasoning that nothing blocks a second
        // click so the button already reissues. That holds only without a completion hook: a declared
        // `sourceStatus` flips the source off the status the button is offered from, and the implied
        // `fromStatus` deny of exactly that status (#7068) then refuses the second click with a 409 -
        // so the source is stuck, `immutableWhen` locks it, and nothing can move it back (#7647). The
        // hook blocks the button exactly as the guard blocks the trigger, and the declared inverse is
        // the move back in both shapes. What stays refused is a button create-from with no hook at all,
        // which the sourceStatus check above has already returned on.
        // In both shapes the reopen reaches its source through the map's back-reference (#7985). An
        // event-driven rule without one is refused with its event; a button one is refused here, or its
        // reopen rendered an empty `target.`. A cross-model source's key is checked at generation.
        if (!g.isEventDriven() && !crossModelSource && source != null && !g.getMap()
                                                                           .containsValue(seedIdField(source))) {
            issues.add(subject + " declares sourceStatusOnRetire, so its map must copy the source's [" + seedIdField(source)
                    + "] onto the target's back-reference to it (e.g. `map: { " + g.getFrom() + ": " + seedIdField(source)
                    + " }`) - the reopen reaches the source it returns through that back-reference");
        }
        if (crossModel) {
            // What retires a cross-model target is the `stage:` classification its owner seeds and
            // publishes on the target's status property in its .model (#7954) - read, and refused when
            // it classifies no retiring stage, by the generator.
            return;
        }
        EntityIntent target = g.getTo() == null ? null : byName.get(g.getTo());
        if (target == null) {
            return; // an unknown target is already reported
        }
        RelationIntent status = LifecycleStages.statusRelation(target);
        if (status == null || status.getTo() == null) {
            issues.add(subject + " declares sourceStatusOnRetire but its target [" + g.getTo()
                    + "] declares no function: EntityStatus relation - it can never be retired, so the reopen could never fire");
            return;
        }
        if (status.isCrossModel()) {
            issues.add(subject + " target [" + g.getTo() + "] takes its lifecycle from [" + status.getModel() + ":" + status.getTo()
                    + "], a nomenclature seeded in another model, so no `stage:` classification is resolvable here - the retirement"
                    + " that would trigger the reopen cannot be recognised");
            return;
        }
        Map<String, List<Integer>> stages = LifecycleStages.stagesOf(model, status.getTo());
        if (stages.getOrDefault(LifecycleStages.CANCELLED, List.of())
                  .isEmpty()
                && stages.getOrDefault(LifecycleStages.VOID, List.of())
                         .isEmpty()) {
            issues.add(subject + " declares sourceStatusOnRetire but no seed row of [" + status.getTo()
                    + "] is classified `stage: cancelled` or `stage: void` - that classification is what makes a [" + g.getTo()
                    + "] retired, so classify the seed rows of [" + status.getTo() + "] with `stage:` (draft/live/cancelled/void)");
        }
    }

    /**
     * Validate the {@code link:} row of a generates action (issue #7748): a row of a composition child
     * of the SOURCE, written in the create-from's unit of work and pointing at the source and at the
     * created target. The link entity lives in this model and declares the composition to-one to the
     * source and exactly one to-one to the target ({@code relation:} disambiguates several); its
     * {@code map} copies created-target fields onto link fields of the same type. A cross-model
     * target's properties are checked at generation, against the owner model.
     */
    private static void validateGeneratesLink(GeneratesIntent g, String name, Map<String, EntityIntent> byName, boolean crossModel,
            boolean crossModelSource, List<String> issues) {
        if (g.getLink() == null) {
            return;
        }
        String subject = "generates [" + name + "] link";
        GeneratesLinkIntent link = g.getLink();
        if (!g.hasLink()) {
            issues.add(subject + " has no entity - name the composition child of [" + g.getFrom() + "] the row is written into");
            return;
        }
        if (crossModelSource) {
            issues.add(subject + " requires a local source - the link row is a composition child of the source, so it belongs to the"
                    + " model owning [" + g.getFrom() + "] (fromUses [" + g.getFromUses() + "])");
            return;
        }
        EntityIntent linkEntity = byName.get(link.getEntity());
        if (linkEntity == null) {
            issues.add(subject + " names unknown entity [" + link.getEntity() + "]");
            return;
        }
        boolean childOfSource = false;
        List<RelationIntent> toTarget = new ArrayList<>();
        for (RelationIntent relation : linkEntity.getRelations() == null ? List.<RelationIntent>of() : linkEntity.getRelations()) {
            boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
            if (!toOne || relation.getTo() == null) {
                continue;
            }
            boolean sameModel = isBlank(relation.getModel());
            if (relation.isComposition() && sameModel && relation.getTo()
                                                                 .equals(g.getFrom())) {
                childOfSource = true;
            } else if (relation.getTo()
                               .equals(g.getTo())
                    && (crossModel ? g.getUses()
                                      .equals(relation.getModel())
                            : sameModel)) {
                toTarget.add(relation);
            }
        }
        if (!childOfSource) {
            issues.add(subject + " entity [" + link.getEntity() + "] must declare a composition to-one relation to the source ["
                    + g.getFrom() + "] - the row is written as a child of the record the action runs on");
        }
        if (!isBlank(link.getRelation())) {
            if (toTarget.stream()
                        .noneMatch(r -> link.getRelation()
                                            .equals(r.getName()))) {
                issues.add(subject + " relation [" + link.getRelation() + "] is not a to-one relation of [" + link.getEntity()
                        + "] to the target [" + g.getTo() + "]");
            }
        } else if (toTarget.isEmpty()) {
            issues.add(subject + " entity [" + link.getEntity() + "] declares no to-one relation to the target [" + g.getTo()
                    + "] - the row must point at the record the action creates");
        } else if (toTarget.size() > 1) {
            issues.add(subject + " entity [" + link.getEntity() + "] declares several to-one relations to the target [" + g.getTo()
                    + "] - name the one the row is linked through with relation:");
        }
        EntityIntent target = crossModel || g.getTo() == null ? null : byName.get(g.getTo());
        for (Map.Entry<String, String> entry : link.getMap()
                                                   .entrySet()) {
            FieldIntent linkField = fieldByName(linkEntity, entry.getKey());
            if (linkField == null || linkField.isPrimaryKey()) {
                issues.add(subject + " map key [" + entry.getKey() + "] is not a field of [" + link.getEntity() + "]");
                continue;
            }
            if (target == null) {
                continue; // a cross-model target is resolved, and its property checked, at generation
            }
            FieldIntent targetField = entry.getValue() == null ? null : fieldByName(target, entry.getValue());
            if (targetField == null) {
                issues.add(subject + " map value [" + entry.getValue() + "] is not a field of the target [" + g.getTo() + "]");
            } else if (!sameValueType(linkField.getType(), targetField.getType())) {
                issues.add(subject + " map copies [" + entry.getValue() + "] (" + targetField.getType() + ") into [" + entry.getKey()
                        + "] (" + linkField.getType() + ") - the two fields must have the same type");
            }
        }
    }

    /**
     * Whether a value of one field type can be assigned to a field of the other as it is: the same
     * type, or two of the text types that all generate a Java {@code String}.
     */
    private static boolean sameValueType(String a, String b) {
        String left = a == null ? "string" : a;
        String right = b == null ? "string" : b;
        Set<String> text = Set.of("string", "text", "uuid");
        return left.equals(right) || (text.contains(left) && text.contains(right));
    }

    /**
     * Validate the {@code prompt:} input form of a generates action (issue #6685). Entries name
     * properties of the TARGET entity, so the dialog is typed from the target's own definitions. The
     * scope must be {@code entity} (the input is collected for the selected record), an event-driven
     * create-from has nobody to answer it, and a prompted property must not also be mapped or defaulted
     * - a value with two writers is ambiguous. A target registered as a composition child of
     * {@code forEntity} is rendered from that detail registration (its {@code dependsOn:} cascade
     * included); any other target - a standalone or a cross-model one (issue #7748) - from the controls
     * the action descriptor itself carries, so its properties are checked here when local and at
     * generation, against the owner model, when not. A {@code default:} names a SOURCE property of the
     * same type, which the dialog pre-fills and the controller applies to an input left empty.
     */
    private static void validateGeneratesPrompt(GeneratesIntent g, String name, Map<String, EntityIntent> byName, boolean crossModel,
            boolean crossModelSource, List<String> issues) {
        if (!g.hasPrompt()) {
            return;
        }
        String subject = "generates [" + name + "]";
        if (!"entity".equals(g.getScope())) {
            issues.add(subject + " prompt requires scope 'entity' - the input is collected for the selected record");
        }
        if (g.isEventDriven()) {
            issues.add(subject + " prompt cannot be combined with event: - an event-driven create-from runs with nobody"
                    + " there to answer the input form");
        }
        EntityIntent target = crossModel || g.getTo() == null ? null : byName.get(g.getTo());
        if (!crossModel && target == null) {
            return; // an unknown target is already reported
        }
        EntityIntent source = crossModelSource || g.getFrom() == null ? null : byName.get(g.getFrom());
        Set<String> seen = new HashSet<>();
        for (PromptFieldIntent p : g.getPrompt()) {
            String field = p.getField();
            if (field == null || field.isBlank()) {
                issues.add(subject + " prompt entry has no field");
                continue;
            }
            if (!seen.add(field)) {
                issues.add(subject + " prompt names [" + field + "] more than once");
            }
            if (g.getMap()
                 .containsKey(field)
                    || g.getDefaults()
                        .containsKey(field)) {
                issues.add(subject + " prompt field [" + field + "] is also mapped or defaulted - a prompted value must have exactly one"
                        + " writer");
            }
            if (p.hasDefault() && crossModelSource) {
                issues.add(subject + " prompt field [" + field + "] defaults to [" + p.getDefaultFrom() + "], but the source ["
                        + g.getFrom() + "] belongs to model [" + g.getFromUses() + "] - a prompt default reads a local source");
            }
            if (target == null) {
                continue; // a cross-model target's properties are checked at generation, against the owner model
            }
            FieldIntent targetField = fieldByName(target, field);
            RelationIntent targetRelation = toOneRelationByName(target, field);
            if (targetField == null && targetRelation == null) {
                issues.add(subject + " prompt field [" + field + "] is not a field or to-one relation of the target [" + g.getTo() + "]");
                continue;
            }
            if (targetField != null && "timestamp".equals(targetField.getType())) {
                issues.add(subject + " prompt field [" + field + "] has type timestamp, which the prompt dialog does not support yet");
            }
            if (p.hasDefault() && source != null) {
                validatePromptDefault(subject, p, targetField, targetRelation, source, issues);
            }
        }
    }

    /**
     * The texts of a create-from's dialog (issue #9197): {@code description:}, {@code submit:} and a
     * prompt input's {@code help:} belong to the button's dialog, so a create-from without a button has
     * nowhere to show them. A {@code {property}} of the description is read off the record the button
     * is on - a field, a to-one relation, the {@code Name} its {@code label:} generates or a listed
     * collection path of {@code forEntity} - which only a per-record action of a local entity has.
     */
    private static void validateGeneratesDialogTexts(GeneratesIntent g, String name, Map<String, EntityIntent> byName,
            boolean crossModelSource, List<String> issues) {
        if (!g.hasDialogTexts()) {
            return;
        }
        String subject = "generates [" + name + "]";
        if (!g.hasButton()) {
            issues.add(subject + " declares description:, submit: or a prompt help: with button: false - they are the texts of the"
                    + " button's dialog, and an event-driven create-from without a button opens none");
            return;
        }
        EntityIntent entity = crossModelSource || g.getForEntity() == null ? null : byName.get(g.getForEntity());
        for (String placeholder : ActionPlaceholders.in(g.getDescription())) {
            String named = subject + " description names [{" + placeholder + "}]";
            if (!"entity".equals(g.getScope())) {
                issues.add(named + " but the action has scope [" + g.getScope()
                        + "] - only a per-record (scope: entity) action has a record to read it from");
            } else if (crossModelSource) {
                issues.add(named + ", but the source [" + g.getFrom() + "] belongs to model [" + g.getFromUses()
                        + "] - a description reads a local record");
            } else if (entity != null && ActionPlaceholders.namesCollection(entity, placeholder)
                    && ActionPlaceholders.listedCollection(entity, placeholder) == null) {
                issues.add(named + ", a collection path [" + entity.getName() + "] does not list - add it to `list:`");
            } else if (entity != null && ActionPlaceholders.property(entity, placeholder) == null) {
                issues.add(named + ", which is not a field or to-one relation of [" + entity.getName() + "]");
            }
        }
    }

    /**
     * A prompt {@code default:} (issue #7748) names a property of the SOURCE whose value the input
     * takes: a field of the same type as a prompted field, or a to-one relation to the same entity as a
     * prompted relation - anything else would assign a value the target property cannot hold.
     */
    private static void validatePromptDefault(String subject, PromptFieldIntent p, FieldIntent targetField, RelationIntent targetRelation,
            EntityIntent source, List<String> issues) {
        String from = p.getDefaultFrom();
        FieldIntent sourceField = fieldByName(source, from);
        RelationIntent sourceRelation = toOneRelationByName(source, from);
        if (sourceField == null && sourceRelation == null) {
            issues.add(subject + " prompt field [" + p.getField() + "] defaults to [" + from + "], which is not a field or to-one relation"
                    + " of the source [" + source.getName() + "]");
        } else if (targetField != null && (sourceField == null || !sameValueType(sourceField.getType(), targetField.getType()))) {
            issues.add(subject + " prompt field [" + p.getField() + "] (" + targetField.getType() + ") defaults to [" + from + "] ("
                    + (sourceField == null ? "a relation" : sourceField.getType()) + ") - the two must have the same type");
        } else if (targetRelation != null
                && (sourceRelation == null || !java.util.Objects.equals(sourceRelation.getTo(), targetRelation.getTo())
                        || !java.util.Objects.equals(sourceRelation.getModel(), targetRelation.getModel()))) {
            issues.add(subject + " prompt relation [" + p.getField() + "] defaults to [" + from + "], which is not a to-one relation of the"
                    + " source to the same entity [" + targetRelation.getTo() + "]");
        }
    }

    /**
     * Validate the optional {@code event} trigger of a create-from (issues #6711, #6800): exactly one
     * of the source's lifecycle ({@code onTransition} - a status write, the {@code when} status guard
     * is mandatory - {@code onCreate} - the source's insert, the guard optional - or {@code onPhase} -
     * a declared enrichment phase of it, the guard optional), naming the SAME entity {@code from}
     * declares, or a process step ({@code onStepReached}/{@code onStepCompleted}:
     * <code>{ process, step }</code>) whose process runs ON that entity. The owning model is never
     * repeated here, {@code fromUses} declares it.
     *
     * <p>
     * The {@code map} must copy the source's primary key onto the target's back-reference in BOTH
     * cardinalities: it is the at-most-once guard of the default {@code mode: once}, and the row's
     * provenance under {@code mode: append}. Without an event, {@code button: false} is rejected: a
     * create-from with neither trigger generates nothing at all.
     */
    private static void validateGeneratesEvent(GeneratesIntent g, String name, EntityIntent source, boolean crossModelSource,
            IntentModel model, List<String> issues) {
        String subject = "generates [" + name + "]";
        if (!g.isEventDriven()) {
            if (Boolean.FALSE.equals(g.getButton())) {
                issues.add(subject + " declares button: false and no event: - it would generate nothing;"
                        + " add `event: { onTransition: <SourceEntity>, when: \"<Property> == <status> }` or drop button: false");
            }
            return;
        }
        Map<String, Object> event = g.getEvent();
        if (event.get("model") != null) {
            issues.add(subject + " event must not declare model: - the source and its owning model are declared by from:/fromUses:");
        }
        validateGeneratesEventMode(g, subject, issues);
        Object onTransition = event.get("onTransition");
        Object onCreate = event.get("onCreate");
        Object onPhase = event.get(EventBinding.ON_PHASE);
        validatePhaseBinding(event, subject, crossModelSource ? null : source, issues);
        String stepKind = null;
        for (String kind : STEP_EVENT_KINDS) {
            if (event.get(kind) != null) {
                stepKind = kind;
            }
        }
        int lifecycleTriggers = (onTransition == null ? 0 : 1) + (onCreate == null ? 0 : 1) + (onPhase == null ? 0 : 1);
        if (stepKind != null) {
            validateGeneratesStepEvent(g, subject, stepKind, lifecycleTriggers > 0, crossModelSource, model, issues);
        } else if (lifecycleTriggers == 0) {
            issues.add(subject + " event requires `onTransition: " + g.getFrom() + "` (a status write), `onCreate: " + g.getFrom()
                    + "` (the source's insert), `onPhase: " + g.getFrom() + "` with `phase: <name>` (a declared enrichment phase)"
                    + " or `onStepReached`/`onStepCompleted: { process: <Process>, step: <step> }`"
                    + " (a moment in a process that runs on it)");
        } else if (lifecycleTriggers > 1) {
            issues.add(subject + " event declares more than one of onTransition/onCreate/onPhase - exactly one trigger is allowed");
        } else {
            String declared = String.valueOf(onTransition != null ? onTransition : onCreate != null ? onCreate : onPhase)
                                    .trim();
            if (g.getFrom() != null && !g.getFrom()
                                         .isBlank()
                    && !declared.equals(g.getFrom())) {
                issues.add(subject + " event source [" + declared + "] is not the from entity [" + g.getFrom()
                        + "] - a create-from reads the source from:, the event only says when");
            }
            validateGeneratesWhen(event.get("when"), onTransition != null, subject, crossModelSource ? null : source, issues);
        }
        // The back-reference: the target's own to-one back to the source, written from the source's
        // primary key. Required in BOTH cardinalities - the at-most-once guard under `once`, the row's
        // provenance under `append` (a log row nothing points back at cannot be read). A cross-model
        // source's key field is read from the owner .model at generation time, so only the local case
        // is checkable here - the glue generator fails loudly for the rest.
        if (!crossModelSource && source != null && !g.getMap()
                                                     .containsValue(seedIdField(source))) {
            issues.add(subject + " is event-driven, so its map must copy the source's [" + seedIdField(source)
                    + "] onto the target's back-reference to it (e.g. `map: { " + g.getFrom() + ": " + seedIdField(source)
                    + " }`) - that back-reference is the at-most-once guard against an event redelivery under mode: once,"
                    + " and the created row's provenance under mode: append");
        }
    }

    /**
     * The {@code mode} of an event trigger (issue #6800): {@code once} (the default - at most one
     * target row per source) or {@code append} (a row per delivered event). Anything else is refused
     * rather than silently read as the default, which would turn a typo into a cardinality nobody
     * authored.
     */
    private static void validateGeneratesEventMode(GeneratesIntent g, String subject, List<String> issues) {
        Object mode = g.getEvent()
                       .get("mode");
        if (mode == null) {
            return;
        }
        String declared = String.valueOf(mode)
                                .trim();
        if (!GeneratesIntent.MODE_ONCE.equals(declared) && !GeneratesIntent.MODE_APPEND.equals(declared)) {
            issues.add(subject + " event has invalid mode [" + declared + "] (expected '" + GeneratesIntent.MODE_ONCE + "' - at most one "
                    + g.getTo() + " per " + g.getFrom() + " - or '" + GeneratesIntent.MODE_APPEND + "' - one per delivered event)");
        }
    }

    /**
     * A create-from bound to a process step: the step must be an observable moment of a process that
     * runs ON the source (the step event is delivered as a message about the process's trigger entity,
     * which is what the create-from then reads by id), and the source must be local - a process and its
     * steps belong to the model that declares them, so a cross-model source has none to bind to here.
     * The {@code when} guard stays optional: the step already IS the moment.
     */
    private static void validateGeneratesStepEvent(GeneratesIntent g, String subject, String kind, boolean lifecycleToo,
            boolean crossModelSource, IntentModel model, List<String> issues) {
        if (lifecycleToo) {
            issues.add(subject + " event declares " + kind + " next to onTransition/onCreate - exactly one trigger is allowed");
            return;
        }
        if (crossModelSource) {
            issues.add(subject + " event binds " + kind + " on a cross-model source (fromUses [" + g.getFromUses()
                    + "]) - a process and its steps are local to the model that declares them; bind to onTransition/onCreate instead");
            return;
        }
        String triggerEntity = validateStepEventBinding(g.getEvent(), kind, subject, model, issues);
        if (triggerEntity == null) {
            return; // already reported
        }
        if (g.getFrom() != null && !g.getFrom()
                                     .isBlank()
                && !triggerEntity.equals(g.getFrom())) {
            issues.add(subject + " event " + kind + " names a process that runs on [" + triggerEntity + "], not on the from entity ["
                    + g.getFrom() + "] - a step event is about the record its process runs on, which is the record the create-from reads");
        }
        validateGeneratesWhen(g.getEvent()
                               .get("when"),
                false, subject, entityByName(model, g.getFrom()), issues);
    }

    /**
     * A create-from's {@code when} guard (dirigible #6957): a single comparison string - the status
     * guard {@code <Property> == <seed id>} exactly as before - or a LIST of comparison strings,
     * implicitly ANDed. A list carries at most one status/numeric comparison plus any number of
     * comparisons against the source's own STRING fields ({@code ==} or {@code !=}, the literal quoted
     * or a bare word), which is what lets a consumer tell apart two paths that converge on one status:
     * the {@code resolves:} lookup stamps its {@code outcome:} trace field, and
     * {@code ["Status == DRIVER_IDENTIFIED", "resolution == found"]} fires only on the automatic one.
     *
     * <p>
     * The list is deliberately AND-only and equality-only - encoding the restriction in the shape
     * instead of growing an expression grammar - and duplicate properties are refused, since a second
     * comparison on the same property is either redundant or always-false.
     */
    private static void validateGeneratesWhen(Object when, boolean requireStatusGuard, String subject, EntityIntent source,
            List<String> issues) {
        if (when == null) {
            if (requireStatusGuard) {
                issues.add(subject + " event requires `when: \"<Property> == <status seed id or name>\"`");
            }
            return;
        }
        if (when instanceof String scalar) {
            if (!scalar.matches("\\s*\\w+\\s*==\\s*\\d+\\s*")) {
                issues.add(requireStatusGuard ? subject + " event requires `when: \"<Property> == <status seed id or name>\"`"
                        : subject + " event when [" + when + "] must be `<Property> == <status seed id or name>`");
            }
            return;
        }
        if (!(when instanceof List<?> terms)) {
            issues.add(subject + " event when must be a comparison string or a list of them");
            return;
        }
        if (terms.isEmpty()) {
            issues.add(subject + " event when list must not be empty");
            return;
        }
        int statusTerms = 0;
        Set<String> guarded = new HashSet<>();
        for (Object term : terms) {
            if (!(term instanceof String comparison)) {
                issues.add(subject + " event when list entries must be comparison strings, not [" + term + "]");
                continue;
            }
            java.util.regex.Matcher numeric = WHEN_STATUS_TERM.matcher(comparison);
            java.util.regex.Matcher text = WHEN_STRING_TERM.matcher(comparison);
            String property;
            if (numeric.matches()) {
                statusTerms++;
                property = numeric.group(1);
            } else if (text.matches()) {
                property = text.group(1);
                FieldIntent field = source == null ? null : fieldByName(source, property);
                if (source != null && field == null) {
                    issues.add(subject + " event when [" + comparison + "] references [" + property + "], which is not a field of ["
                            + source.getName() + "] - a string comparison guards one of the source's own fields (a lookup's `outcome:`"
                            + " trace field, typically)");
                    continue;
                }
                if (field != null && field.getType() != null && !"string".equals(field.getType()) && !"text".equals(field.getType())) {
                    issues.add(subject + " event when [" + comparison + "] compares [" + property + "] to a string, but it is a ["
                            + field.getType() + "] field - only the source's string/text fields can carry a literal guard");
                    continue;
                }
            } else {
                issues.add(subject + " event when [" + comparison
                        + "] must be `<Property> == <status seed id or name>` or `<StringField> ==|!= <literal>`");
                continue;
            }
            if (!guarded.add(property.toLowerCase(Locale.ROOT))) {
                issues.add(subject + " event when guards [" + property + "] twice - a second comparison on the same property is either"
                        + " redundant or can never hold");
            }
        }
        if (requireStatusGuard && statusTerms == 0) {
            issues.add(subject + " event when list must include the status guard `<Property> == <status seed id or name>`");
        }
        if (statusTerms > 1) {
            issues.add(subject + " event when declares more than one numeric comparison - one status guard plus string-field"
                    + " comparisons are supported");
        }
    }

    /**
     * Validate the computed line-items form ({@code itemLines}, issue #6555): a fixed set of synthetic
     * target lines whose cells are expressions over the SOURCE record. The two item forms are mutually
     * exclusive. For a SAME-model target the cell keys must be fields / to-one relations of the target
     * document's composition line-items child (resolved automatically, never named), a to-one relation
     * cell copies a bare source relation, a {@code {field}} placeholder / bare-identifier string cell
     * references a real source property, and a {@code when} guard has the {@code <field> ==|!= <n>}
     * shape. A CROSS-model target's items child lives in the owner model (not loaded here), so only the
     * always-checkable shapes are validated - the cell keys are checked at generation, the same
     * deferral the mirror form's cross-model {@code map} uses.
     */
    private static void validateGeneratesItemLines(GeneratesIntent g, String name, EntityIntent source, Map<String, EntityIntent> byName,
            java.util.List<EntityIntent> entities, boolean crossModel, List<String> issues) {
        List<Map<String, String>> itemLines = g.getItemLines();
        if (itemLines == null || itemLines.isEmpty()) {
            return;
        }
        String subject = "generates [" + name + "]";
        if (g.getItems() != null) {
            issues.add(subject + " declares both an items mapping (object) and computed item lines (list) - use exactly one");
        }
        EntityIntent itemsChild = null;
        if (!crossModel && g.getTo() != null && byName.get(g.getTo()) != null) {
            itemsChild = compositionChildOf(byName.get(g.getTo()), entities);
            if (itemsChild == null) {
                issues.add(
                        subject + " declares computed item lines but the target [" + g.getTo() + "] has no composition line-items child");
            }
        }
        Set<String> sourceProperties = new HashSet<>();
        if (source != null) {
            if (source.getFields() != null) {
                for (FieldIntent field : source.getFields()) {
                    if (field.getName() != null) {
                        sourceProperties.add(field.getName()
                                                  .toLowerCase(Locale.ROOT));
                    }
                }
            }
            if (source.getRelations() != null) {
                for (RelationIntent relation : source.getRelations()) {
                    if (relation.getName() != null) {
                        sourceProperties.add(relation.getName()
                                                     .toLowerCase(Locale.ROOT));
                    }
                }
            }
        }
        int lineNumber = 0;
        for (Map<String, String> row : itemLines) {
            lineNumber++;
            boolean hasCell = false;
            for (Map.Entry<String, String> cell : row.entrySet()) {
                String key = cell.getKey();
                String value = cell.getValue() == null ? ""
                        : cell.getValue()
                              .trim();
                if ("when".equalsIgnoreCase(key)) {
                    validateRowGuard(subject + " item line " + lineNumber, value, source, issues);
                    continue;
                }
                hasCell = true;
                if (itemsChild != null && !hasPropertyIgnoreCase(itemsChild, key)) {
                    issues.add(subject + " item line cell [" + key + "] is not a field or to-one relation of the target items child ["
                            + itemsChild.getName() + "]");
                    continue;
                }
                if (itemsChild != null && toOneRelationByName(itemsChild, key) != null) {
                    // A to-one relation cell copies a bare source foreign key (issue #6533 parity) - it
                    // cannot be arithmetic-evaluated. Its value must name a to-one relation of the source.
                    if (!value.matches("\\w+")) {
                        issues.add(subject + " item line cell [" + key + "] is a to-one relation - its value must copy a source to-one"
                                + " relation (a bare source relation name), not an expression [" + value + "]");
                    } else if (source != null && toOneRelationByName(source, value) == null) {
                        issues.add(subject + " item line cell [" + key + "] copies [" + value + "] which is not a to-one relation of the"
                                + " source entity [" + source.getName() + "]");
                    }
                } else if (source != null) {
                    // A string {field} placeholder / bare-identifier copy must reference a real source
                    // property; a numeric Calc expression's identifiers are validated at runtime (a null
                    // field reads as 0, the calculated-field contract), so only the string refs are checked.
                    java.util.regex.Matcher placeholders = java.util.regex.Pattern.compile("\\{(\\w+)\\}")
                                                                                  .matcher(value);
                    while (placeholders.find()) {
                        if (!sourceProperties.contains(placeholders.group(1)
                                                                   .toLowerCase(Locale.ROOT))) {
                            issues.add(subject + " item line cell [" + key + "] interpolates {" + placeholders.group(1)
                                    + "} which is not a property of the source entity ["
                                    + (source.getName() == null ? g.getFrom() : source.getName()) + "]");
                        }
                    }
                }
            }
            if (!hasCell) {
                issues.add(subject + " has a computed item line with no cells");
            }
        }
    }

    /**
     * The declarative state machine ({@code lifecycle:}) and everything that has to agree with it.
     *
     * <p>
     * The graph itself must be well-formed: it is over the entity's {@code function: EntityStatus}
     * relation, whose nomenclature must be seeded IN THIS MODEL (a cross-model status entity is seeded
     * in its owner model, where its lifecycle belongs), one edge entry per source status, and every id
     * on either side a seeded status.
     *
     * <p>
     * Then every OTHER site that writes a status is checked against it, which is the point of declaring
     * the graph: a {@code transitions:} button is presentation over an edge (each of its {@code from}
     * statuses must actually reach its {@code setStatus}), and a status written by a workflow step
     * ({@code setRelationField}) or forced by a {@code checks:} rejection must be a status the graph
     * can enter at all. Catching these here is what stops a reject path transiting through an approved
     * status - the class of bug the graph exists to make impossible.
     */
    private static void validateLifecycles(IntentModel model, List<String> issues) {
        for (EntityIntent entity : model.getEntities()) {
            LifecycleIntent lifecycle = entity.getLifecycle();
            if (lifecycle == null || entity.getName() == null) {
                continue;
            }
            String subject = "entity [" + entity.getName() + "] lifecycle";
            RelationIntent status = LifecycleStages.statusRelation(entity);
            if (status == null) {
                issues.add(subject + " requires the entity to declare a function: EntityStatus relation - the graph is over its statuses");
                continue;
            }
            if (status.isCrossModel()) {
                issues.add(subject + " is over [" + status.getModel() + ":" + status.getTo()
                        + "], a nomenclature seeded in another model - declare the lifecycle there, on the entity that owns it");
                continue;
            }
            Map<Integer, String> statuses = LifecycleStages.seededStatuses(model, status.getTo());
            if (statuses.isEmpty()) {
                issues.add(subject + " needs [" + status.getTo()
                        + "] to be seeded in this model - the graph is validated against the seeded statuses");
                continue;
            }
            Map<Integer, Set<Integer>> edges = validateLifecycleEdges(lifecycle, statuses, subject, issues);
            String init = status.getInit();
            Integer initStatus = parseSeedId(init);
            if (init != null && !statuses.containsKey(initStatus)) {
                issues.add(subject + " starts at init [" + init + "], which is not a seeded status of [" + status.getTo() + "] - known: "
                        + statusNames(statuses));
            }
            Set<Integer> reachable = new LinkedHashSet<>();
            for (Set<Integer> targets : edges.values()) {
                reachable.addAll(targets);
            }
            validateTransitionsAgainstLifecycle(model, entity, edges, statuses, issues);
            validateStatusWritesAgainstLifecycle(model, entity, status, edges, reachable, statuses, issues);
        }
    }

    /**
     * Status stamps ({@code stampOn: { status: X }}, #7874): a field the generated repository writes
     * with the moment of every move into {@code X}. The repository is then the field's ONLY writer, so
     * everything else that would write it is refused - a {@code defaultValue}, a {@code number:}, a
     * calculation, an aggregate footer, a {@code dependsOn} copy - and so is {@code required: true},
     * since the field is empty until the status is first reached. The status is always one of the
     * record's own {@code function: EntityStatus} relation, and one field records one arrival: two
     * fields stamping the same status would be two names for one fact.
     */
    private static void validateStatusStamps(IntentModel model, List<String> issues) {
        for (EntityIntent entity : model.getEntities()) {
            Map<Integer, String> stampedBy = new LinkedHashMap<>();
            for (FieldIntent field : entity.getFields()) {
                StatusStampIntent stamp = field.getStampOn();
                if (stamp == null) {
                    continue;
                }
                String subject = "entity [" + entity.getName() + "] field [" + field.getName() + "] stampOn";
                validateStatusStampWriters(field, subject, issues);
                Integer status = validateStatusStampStatus(model, entity, stamp, subject, issues);
                String other = status == null ? null : stampedBy.putIfAbsent(status, field.getName());
                if (other != null) {
                    issues.add(subject + " stamps the same status as field [" + other + "] - one field records one arrival");
                }
            }
        }
    }

    /**
     * Single flags ({@code single:}, #8101): a boolean at most one row holds, fleet-wide or per the
     * value of one of the entity's own to-one relations. The flag is a boolean, the scope is a to-one
     * (a collection has no column on this row to scope by), and a conflict either demotes the holder or
     * is refused.
     */
    private static void validateSingleFlags(IntentModel model, List<String> issues) {
        for (EntityIntent entity : model.getEntities()) {
            for (FieldIntent field : entity.getFields()) {
                SingleIntent single = field.getSingle();
                if (single == null) {
                    continue;
                }
                String subject = "entity [" + entity.getName() + "] field [" + field.getName() + "] single";
                if (!"boolean".equals(field.getType())) {
                    issues.add(subject + " needs a boolean field, not [" + (field.getType() == null ? "string" : field.getType())
                            + "] - it is the flag at most one row holds");
                }
                if (single.getPer() != null && CheckSupport.toOne(entity, single.getPer()) == null) {
                    issues.add(subject + " per [" + single.getPer() + "] is not a manyToOne/oneToOne relation of [" + entity.getName()
                            + "] - the scope is the record a holder belongs to");
                }
                if (single.getOnConflict() != null && !"demote".equals(single.getOnConflict()) && !single.isRefuse()) {
                    issues.add(subject + " onConflict [" + single.getOnConflict() + "] is not one of: demote, refuse");
                }
            }
        }
    }

    /**
     * A to-one relation's {@code init: { flag: <field> }} (#8683): the target's fleet-wide
     * {@code single:} boolean, whose holder a new row defaults to. A same-model target is checked here;
     * a cross-model one is checked against its owner model at generation, as its other properties are.
     * A {@code single: { per: }} flag has a holder per scope, and the scope value of the record being
     * created is not resolved in this cut - refused rather than read fleet-wide. A status starts at a
     * seed, never at a flag.
     */
    private static void validateRelationInitFlags(IntentModel model, List<String> issues) {
        for (EntityIntent entity : model.getEntities()) {
            for (RelationIntent relation : entity.getRelations()) {
                String flag = relation.getInitFlag();
                if (flag == null) {
                    continue;
                }
                String subject = "entity [" + entity.getName() + "] relation [" + relation.getName() + "] init flag [" + flag + "]";
                if (!"manyToOne".equals(relation.getKind()) && !"oneToOne".equals(relation.getKind())) {
                    issues.add(subject + " needs a manyToOne or oneToOne relation - the flag's holder is one record");
                    continue;
                }
                if (relation.isEntityStatus()) {
                    issues.add(subject + " cannot default a function: EntityStatus relation - a status starts at a seed (init: <status>)");
                    continue;
                }
                if (relation.isCrossModel()) {
                    continue;
                }
                EntityIntent target = relation.getTo() == null ? null : entityByName(model, relation.getTo());
                if (target != null) {
                    validateInitFlagField(target, flag, subject, issues);
                }
            }
        }
    }

    /** The named field of the target is a boolean carrying a fleet-wide {@code single:}. */
    private static void validateInitFlagField(EntityIntent target, String flag, String subject, List<String> issues) {
        for (FieldIntent field : target.getFields()) {
            if (!IntentNaming.pascalCase(flag)
                             .equals(IntentNaming.pascalCase(field.getName()))) {
                continue;
            }
            if (!"boolean".equals(field.getType()) || field.getSingle() == null) {
                issues.add(subject + " names [" + target.getName() + "." + field.getName()
                        + "], which is not a boolean with single: - the default is the one row holding that flag");
            } else if (field.getSingle()
                            .getPer() != null) {
                issues.add(subject
                        + " names [" + target.getName() + "." + field.getName() + "], whose single: is scoped per [" + field.getSingle()
                                                                                                                            .getPer()
                        + "] - a per-scope holder cannot be a default yet; use a fleet-wide single: flag");
            }
            return;
        }
        issues.add(subject + " is not a field of [" + target.getName() + "] - name its single: boolean");
    }

    /** A stamped field takes the moment of the move and nothing else writes it. */
    private static void validateStatusStampWriters(FieldIntent field, String subject, List<String> issues) {
        if (field.getType() == null || !SetFieldSupport.isNowFieldType(field.getType())) {
            issues.add(subject + " needs a timestamp or date field, not [" + (field.getType() == null ? "string" : field.getType())
                    + "] - the stamp is the moment the record entered the status");
        }
        if (field.isRequired()) {
            issues.add(subject + " cannot be required: true - the field stays empty until the record first enters the status");
        }
        if (field.getDefaultValue() != null) {
            issues.add(subject + " cannot declare a defaultValue - the status move is the field's only writer");
        }
        if (field.getNumber() != null) {
            issues.add(subject + " cannot declare number: - the status move is the field's only writer");
        }
        if (field.isCalculated()) {
            issues.add(subject + " cannot be calculated - the status move is the field's only writer");
        }
        if (field.isAggregate()) {
            issues.add(subject + " cannot be an aggregate - the status move is the field's only writer");
        }
        if (field.getDependsOn() != null) {
            issues.add(subject + " cannot declare dependsOn - the status move is the field's only writer");
        }
    }

    /**
     * The stamped status: a status of the entity's own {@code function: EntityStatus} relation, and a
     * seeded one when the nomenclature is seeded in this model (a cross-model one is seeded in its
     * owner model, where its ids cannot be checked).
     *
     * @return the status id when it may be stamped, otherwise {@code null} with the issue recorded
     */
    private static Integer validateStatusStampStatus(IntentModel model, EntityIntent entity, StatusStampIntent stamp, String subject,
            List<String> issues) {
        Integer id = stamp.getStatus();
        if (id == null) {
            issues.add(subject + " names no status - declare stampOn: { status: <seed name | id> }");
            return null;
        }
        RelationIntent relation = LifecycleStages.statusRelation(entity);
        if (relation == null) {
            issues.add(subject + " requires the entity to declare a function: EntityStatus relation - the stamp records a move of it");
            return null;
        }
        if (relation.isCrossModel()) {
            return id;
        }
        Map<Integer, String> statuses = LifecycleStages.seededStatuses(model, relation.getTo());
        if (!statuses.containsKey(id)) {
            issues.add(subject + " names [" + id + "], which is not a seeded status of [" + relation.getTo() + "] - known: "
                    + statusNames(statuses));
            return null;
        }
        return id;
    }

    /**
     * The graph's own well-formedness: one entry per source status, every id seeded, no self-edge, no
     * duplicate source.
     *
     * @return source status to the statuses it reaches
     */
    private static Map<Integer, Set<Integer>> validateLifecycleEdges(LifecycleIntent lifecycle, Map<Integer, String> statuses,
            String subject, List<String> issues) {
        Map<Integer, Set<Integer>> edges = new LinkedHashMap<>();
        if (lifecycle.getEdges()
                     .isEmpty()) {
            issues.add(subject + " declares no edges - list the legal status moves, one entry per source status");
            return edges;
        }
        for (LifecycleEdgeIntent edge : lifecycle.getEdges()) {
            Integer from = edge.getFrom();
            if (from == null) {
                issues.add(subject + " has an edge with no from status");
                continue;
            }
            String edgeSubject = subject + " edge [" + statusLabel(from, statuses) + "]";
            if (!statuses.containsKey(from)) {
                issues.add(edgeSubject + " from is not a seeded status - known: " + statusNames(statuses));
                continue;
            }
            if (edges.containsKey(from)) {
                issues.add(edgeSubject + " is declared more than once - list every target of a status in ONE entry");
                continue;
            }
            if (edge.getTo()
                    .isEmpty()) {
                issues.add(edgeSubject + " has no to statuses - drop the edge instead, a status with no target is terminal");
                continue;
            }
            Set<Integer> targets = new LinkedHashSet<>();
            for (Integer to : edge.getTo()) {
                if (to == null || !statuses.containsKey(to)) {
                    issues.add(edgeSubject + " to [" + to + "] is not a seeded status - known: " + statusNames(statuses));
                } else if (to.equals(from)) {
                    issues.add(edgeSubject + " lists itself as a target - an edge moves the record to another status");
                } else {
                    targets.add(to);
                }
            }
            edges.put(from, targets);
        }
        return edges;
    }

    /**
     * A user task's {@code onClaim} / {@code onUnclaim} (issue #8461) move the record between exactly
     * two statuses - the claim from the unclaim status, the unclaim back - so the graph is asked for
     * both edges, not for reachability: a missing one would fail every claim, or strand a claimed
     * record.
     */
    private static void validateClaimAgainstLifecycle(ProcessIntent process, StepIntent step, EntityIntent trigger, EntityIntent entity,
            RelationIntent status, Map<Integer, Set<Integer>> edges, Map<Integer, String> statuses, List<String> issues) {
        if (!trigger.getName()
                    .equals(entity.getName())
                || step.getArgs() == null || !(step.getArgs()
                                                   .get(ClaimSupport.ON_CLAIM) instanceof Map<?, ?> onClaim)
                || !(step.getArgs()
                         .get(ClaimSupport.ON_UNCLAIM) instanceof Map<?, ?> onUnclaim)
                || !status.getName()
                          .equalsIgnoreCase(String.valueOf(onClaim.get("setRelationField")))) {
            return;
        }
        Integer claimed = parseSeedId(String.valueOf(onClaim.get("value")));
        Integer unclaimed = parseSeedId(String.valueOf(onUnclaim.get("value")));
        if (claimed == null || unclaimed == null) {
            return; // reported by the claim's own validation
        }
        if (claimed.equals(unclaimed)) {
            return; // reported by the claim's own validation
        }
        String subject = "process [" + process.getName() + "] step [" + step.getName() + "]";
        for (Integer[] move : new Integer[][] {{unclaimed, claimed}, {claimed, unclaimed}}) {
            if (!edges.getOrDefault(move[0], Set.of())
                      .contains(move[1])) {
                issues.add(subject + " " + (move[1].equals(claimed) ? "onClaim" : "onUnclaim") + " moves the record from ["
                        + statusLabel(move[0], statuses) + "] to [" + statusLabel(move[1], statuses) + "], which the [" + entity.getName()
                        + "] lifecycle does not allow - add the edge");
            }
        }
    }

    /**
     * A {@code transitions:} button is PRESENTATION over an edge: every one of its {@code from}
     * statuses must actually reach its {@code setStatus}, so the buttons and the graph cannot disagree.
     */
    private static void validateTransitionsAgainstLifecycle(IntentModel model, EntityIntent entity, Map<Integer, Set<Integer>> edges,
            Map<Integer, String> statuses, List<String> issues) {
        for (TransitionIntent transition : model.getTransitions()) {
            if (!entity.getName()
                       .equals(transition.getForEntity())
                    || transition.getSetStatus() == null || transition.getFrom() == null) {
                continue;
            }
            for (Integer from : transition.getFrom()) {
                if (from == null || from.equals(transition.getSetStatus())) {
                    continue; // already reported by the transition's own validation
                }
                if (!edges.getOrDefault(from, Set.of())
                          .contains(transition.getSetStatus())) {
                    issues.add("transition [" + transition.getName() + "] moves [" + statusLabel(from, statuses) + "] to ["
                            + statusLabel(transition.getSetStatus(), statuses) + "], which entity [" + entity.getName()
                            + "] lifecycle does not allow - add the edge or drop the source status from the button");
                }
            }
        }
    }

    /**
     * The status writes with no declared source: a workflow step's {@code setRelationField} on the
     * status FK, the status a {@code checks:} rejection forces, a create-from's {@code sourceStatus}
     * completion flip, and the status a {@code resolves:} outcome routes the record to. The graph
     * cannot say where the record will be standing when they run, but it can say whether the target is
     * a status anything may ever move INTO - a target no edge reaches is unreachable by construction.
     *
     * <p>
     * Every one of these writes the lifecycle FK, so every one of them is enforced by the generated
     * repository at run time. Checking them here is what turns an unmodeled move from a runtime
     * {@code ValidationException} into a message the author reads - and for {@code sourceStatus} that
     * matters twice over, because its flip runs AFTER the target document has already been committed.
     *
     * <p>
     * One of them CAN be pinned to an exact edge: a create-from's {@code sourceStatusOnRetire} (issue
     * #6868) runs while the source stands at the {@code sourceStatus} the same rule flipped it to, so
     * the graph is asked for that one edge rather than for reachability.
     */
    private static void validateStatusWritesAgainstLifecycle(IntentModel model, EntityIntent entity, RelationIntent status,
            Map<Integer, Set<Integer>> edges, Set<Integer> reachable, Map<Integer, String> statuses, List<String> issues) {
        Map<String, EntityIntent> byName = IntentEntities.byName(model);
        for (ProcessIntent process : model.getProcesses()) {
            EntityIntent trigger = byName.get(triggerEntityName(process));
            if (trigger == null) {
                continue;
            }
            for (StepIntent step : process.getSteps()) {
                // A setRelationField, or a relation key of a set: map (#8042).
                for (Map.Entry<String, String> write : SetFieldSupport.relationWrites(step)
                                                                      .entrySet()) {
                    Integer target = parseSeedId(write.getValue());
                    // The write may be one hop away (#7934): `order.Status` moves the order, so it faces
                    // the order's graph exactly as the order's own setter does.
                    SetFieldSupport.Hop hop = SetFieldSupport.hop(trigger, write.getKey(), byName);
                    if (hop == null || !entity.getName()
                                              .equals(hop.target()
                                                         .getName())
                            || !hop.member()
                                   .equalsIgnoreCase(status.getName())
                            || target == null) {
                        continue; // a non-numeric or unresolvable value is reported by the step's own validation
                    }
                    if (!reachable.contains(target)) {
                        issues.add("process [" + process.getName() + "] step [" + step.getName() + "] sets the status to ["
                                + statusLabel(target, statuses) + "], which no edge of the [" + entity.getName()
                                + "] lifecycle reaches - add the edge or set a status the graph can enter");
                    }
                }
                validateClaimAgainstLifecycle(process, step, trigger, entity, status, edges, statuses, issues);
            }
        }
        for (GeneratesIntent generates : model.getGenerates()) {
            // A cross-model source is owned elsewhere, so its lifecycle is declared there too - this graph
            // has nothing to say about it, exactly as the generates block's own checks skip it.
            if (generates.isCrossModelSource() || !entity.getName()
                                                         .equals(generates.getFrom())) {
                continue;
            }
            Integer flipped = generates.getSourceStatus();
            if (flipped != null && !reachable.contains(flipped)) {
                issues.add("generates [" + generates.getName() + "] flips the source status to [" + statusLabel(flipped, statuses)
                        + "], which no edge of the [" + entity.getName()
                        + "] lifecycle reaches - add the edge or set a status the graph can enter (the flip runs AFTER the target"
                        + " document is created, so a rejected one leaves the document behind)");
            }
            Integer reopened = generates.getSourceStatusOnRetire();
            if (flipped == null || reopened == null || reopened.equals(flipped)) {
                continue; // the reopen's own validation owns both of those
            }
            if (!edges.getOrDefault(flipped, Set.of())
                      .contains(reopened)) {
                issues.add("generates [" + generates.getName() + "] returns the source to [" + statusLabel(reopened, statuses)
                        + "] when its target is retired, but the [" + entity.getName() + "] lifecycle declares no edge from ["
                        + statusLabel(flipped, statuses) + "] to it - that is exactly where the source stands when the retirement"
                        + " arrives, so the reopen would be rejected the moment it ran; add the edge, or return to a status ["
                        + statusLabel(flipped, statuses) + "] reaches");
            }
        }
        for (ResolveIntent resolve : model.getResolves()) {
            if (!entity.getName()
                       .equals(resolveRecordName(resolve))) {
                continue;
            }
            for (Map.Entry<String, Map<String, Object>> outcome : List.of(Map.entry("found", resolve.getFound()),
                    Map.entry("notFound", resolve.getNotFound()), Map.entry("ambiguous", resolve.getAmbiguous()))) {
                Object routed = outcome.getValue()
                                       .get("setStatus");
                if (!(routed instanceof Number) || reachable.contains(((Number) routed).intValue())) {
                    continue; // a non-numeric value is reported by the lookup's own validation
                }
                issues.add("resolve [" + resolve.getName() + "] " + outcome.getKey() + " routes the record to ["
                        + statusLabel(((Number) routed).intValue(), statuses) + "], which no edge of the [" + entity.getName()
                        + "] lifecycle reaches - add the edge or route to a status the graph can enter");
            }
        }
        if (entity.getChecks() == null) {
            return;
        }
        for (CheckIntent check : entity.getChecks()) {
            Integer forced = check.getSetStatus();
            if (forced != null && !reachable.contains(forced)) {
                issues.add("entity [" + entity.getName() + "] check [" + check.getKind() + "] files the record as ["
                        + statusLabel(forced, statuses) + "], which no edge of its lifecycle reaches - add the edge or reject to a"
                        + " status the graph can enter");
            }
        }
    }

    /**
     * The record entity a lookup fires for, by name only - the lookup's own validation owns every issue
     * about a malformed or unknown binding, so this reports nothing and simply resolves nothing when
     * the event is not the single well-formed one.
     *
     * @param resolve the lookup
     * @return the record entity's name, or {@code null}
     */
    private static String resolveRecordName(ResolveIntent resolve) {
        Object onCreate = resolve.getEvent()
                                 .get("onCreate");
        Object onUpdate = resolve.getEvent()
                                 .get("onUpdate");
        if (onCreate != null && onUpdate != null) {
            return null;
        }
        Object target = onCreate != null ? onCreate : onUpdate;
        return target == null ? null : target.toString();
    }

    /**
     * An authored record / seed id as an int, or {@code null} when the token is not one. Digits alone
     * are not enough: a run too long to fit an int is no id either, and parsing it unguarded would fail
     * the whole parse where the author deserves a validation message. Statuses reach here already
     * resolved to their seed ids, so a leftover word is likewise simply not an id - and no stored id
     * ever matches {@code null}.
     *
     * @param value the authored token
     * @return the id, or {@code null}
     */
    private static Integer parseSeedId(String value) {
        if (value == null || !value.matches("-?\\d+")) {
            return null;
        }
        try {
            return Integer.valueOf(value);
        } catch (NumberFormatException ex) {
            return null; // more digits than an int holds - no seed id looks like that
        }
    }

    /** A status as the author reads it: its seeded name when it has one, else the bare id. */
    private static String statusLabel(Integer id, Map<Integer, String> statuses) {
        String name = statuses.get(id);
        return name == null || name.isBlank() ? String.valueOf(id) : name;
    }

    /** Every seeded status, for a "known: ..." hint. */
    private static List<String> statusNames(Map<Integer, String> statuses) {
        List<String> names = new ArrayList<>(statuses.size());
        for (Integer id : statuses.keySet()) {
            names.add(statusLabel(id, statuses));
        }
        return names;
    }

    /** The compiled shape of a transition {@code when} guard: {@code <Field> ==|!= <number>}. */
    private static final java.util.regex.Pattern TRANSITION_WHEN =
            java.util.regex.Pattern.compile("\\s*(\\w+)\\s*(==|!=)\\s*(-?\\d+(?:\\.\\d+)?)\\s*");

    /**
     * A {@code transitions} declaration is a guarded on-demand status flip: it requires the entity to
     * declare a {@code function: EntityStatus} relation (the column it writes), a non-empty
     * {@code from} list of allowed source seed ids, and a positive {@code setStatus} target outside
     * that list. The optional {@code when} guard is a single {@code <Field> ==|!= <number>} comparison
     * over an own field of the entity (the postings row-guard grammar - evaluated with the Calc
     * semantics, where a null field reads as 0).
     */
    private static void validateTransitions(IntentModel model, Set<String> entityNames, List<String> issues) {
        Map<String, EntityIntent> byName = new HashMap<>();
        for (EntityIntent entity : model.getEntities()) {
            if (entity.getName() != null) {
                byName.put(entity.getName(), entity);
            }
        }
        Set<String> names = new HashSet<>();
        for (TransitionIntent t : model.getTransitions()) {
            if (t.getName() == null || t.getName()
                                        .isBlank()) {
                issues.add("transition has no name");
                continue;
            }
            String subject = "transition [" + t.getName() + "]";
            if (!names.add(t.getName())) {
                issues.add("duplicate " + subject);
            }
            if (t.isDestructive() && t.isPrimary()) {
                issues.add(subject + " declares destructive and primary - a destructive action is never the record's filled button");
            }
            EntityIntent entity = null;
            if (t.getForEntity() == null || t.getForEntity()
                                             .isBlank()) {
                issues.add(subject + " has no forEntity");
            } else if (!entityNames.contains(t.getForEntity())) {
                issues.add(subject + " forEntity references unknown entity [" + t.getForEntity() + "]");
            } else {
                entity = byName.get(t.getForEntity());
            }
            if (entity != null) {
                boolean hasStatus = false;
                if (entity.getRelations() != null) {
                    for (RelationIntent relation : entity.getRelations()) {
                        if (relation.isEntityStatus()) {
                            hasStatus = true;
                        }
                    }
                }
                if (!hasStatus) {
                    issues.add(subject + " requires the entity [" + entity.getName()
                            + "] to declare a function: EntityStatus relation - the transition writes the status");
                }
                if (t.isPersonal()) {
                    validatePersonalTransition(subject, entity, issues);
                }
                if (t.getStamp() != null) {
                    validateTransitionStamp(subject, t, entity, issues);
                }
                if (t.hasPrompt()) {
                    validateTransitionPrompt(subject, t, entity, issues);
                }
            }
            if (t.getFrom() == null || t.getFrom()
                                        .isEmpty()) {
                issues.add(subject + " has no from statuses - list the seed ids the transition is allowed from");
            } else {
                for (Integer from : t.getFrom()) {
                    if (from == null || from <= 0) {
                        issues.add(subject + " from seed ids must be positive");
                        break;
                    }
                }
            }
            if (t.getSetStatus() == null || t.getSetStatus() <= 0) {
                issues.add(subject + " has no setStatus - the target status seed id");
            } else if (t.getFrom() != null && t.getFrom()
                                               .contains(t.getSetStatus())) {
                issues.add(subject + " setStatus [" + t.getSetStatus() + "] is also in from - a transition must change the status");
            }
            if (t.getWhen() != null && !t.getWhen()
                                         .isBlank()) {
                java.util.regex.Matcher matcher = TRANSITION_WHEN.matcher(t.getWhen());
                if (!matcher.matches()) {
                    issues.add(subject + " when [" + t.getWhen() + "] must be `<Field> == <number>` or `<Field> != <number>`");
                } else if (entity != null && !hasPropertyIgnoreCase(entity, matcher.group(1))) {
                    // The identifier follows the Calc convention (PascalCase entity property), while
                    // the field is authored camelCase - resolve case-insensitively.
                    issues.add(subject + " when references [" + matcher.group(1) + "] which is not a field or to-one relation of ["
                            + entity.getName() + "]");
                }
            }
            // Optional outbound mail after the flip ("on Void, mail the counterparty"), about the
            // transitioned record itself.
            validateNotifyBlock(t.getNotify(), subject + " notify", entity == null ? null : entity.getName(), model, true, issues);
        }
    }

    /**
     * A transition's {@code prompt:} (#7909) names the record's OWN fields and to-one relations, once
     * each - the generates prompt grammar. Not its status (the move writes it), nor a column the
     * platform writes (its key, a document number, a status stamp), nor a {@code timestamp} the dialog
     * cannot collect; and no {@code default:} - the record an input would default from is the one it
     * writes.
     */
    private static void validateTransitionPrompt(String subject, TransitionIntent t, EntityIntent entity, List<String> issues) {
        Set<String> seen = new HashSet<>();
        for (PromptFieldIntent p : t.getPrompt()) {
            String field = p.getField();
            if (field == null || field.isBlank()) {
                issues.add(subject + " prompt entry has no field");
                continue;
            }
            String prefix = subject + " prompt field [" + field + "]";
            if (!seen.add(field)) {
                issues.add(subject + " prompt names [" + field + "] more than once");
            }
            if (p.hasHelp()) {
                issues.add(prefix + " declares help: - a help line is a generates prompt's; a transition's input has none");
            }
            if (p.hasDefault()) {
                issues.add(prefix + " declares default: - a transition's input has no source to default from;"
                        + " a date stamped with the move is the field's stampOn: { status }");
            }
            FieldIntent own = fieldByName(entity, field);
            RelationIntent relation = toOneRelationByName(entity, field);
            if (own == null && relation == null) {
                issues.add(prefix + " is not a field or to-one relation of [" + entity.getName() + "]");
            } else if (relation != null && relation.isEntityStatus()) {
                issues.add(prefix + " is the status the transition writes - setStatus decides it");
            } else if (own != null && (own.isPrimaryKey() || own.getNumber() != null || own.getStampOn() != null)) {
                issues.add(prefix + " is written by the platform (its key, a document number or a status stamp), not asked for");
            } else if (own != null && "timestamp".equals(own.getType())) {
                issues.add(prefix + " has type timestamp, which the prompt dialog does not support yet");
            }
        }
    }

    /**
     * {@code stamp: number} on a transition (#8493) issues the entity's {@code stampOn: issue} number
     * with the move, so the entity must declare one - and a number is the only thing a move stamps.
     */
    private static void validateTransitionStamp(String subject, TransitionIntent t, EntityIntent entity, List<String> issues) {
        if (!t.stampsNumber()) {
            issues.add(subject + " stamp [" + t.getStamp() + "] must be `number` - the entity's stampOn: issue document number");
            return;
        }
        for (FieldIntent field : entity.getFields()) {
            if (field.getNumber() != null && "issue".equals(field.getNumber()
                                                                 .getStampOn())) {
                return;
            }
        }
        issues.add(subject + " declares stamp: number but [" + entity.getName()
                + "] has no `number: { stampOn: issue }` field - there is no number for the move to issue");
    }

    /**
     * {@code personal: true} on a transition (#8406) runs it from the owner's personal surface, scoped
     * by the entity's own {@code personal: true} relation - so the entity must declare one, and its
     * surface must accept writes: a {@code personalReadOnly} owner may see the record, never move it.
     */
    private static void validatePersonalTransition(String subject, EntityIntent entity, List<String> issues) {
        RelationIntent owner = null;
        if (entity.getRelations() != null) {
            for (RelationIntent relation : entity.getRelations()) {
                if (relation.isPersonal()) {
                    owner = relation;
                    break;
                }
            }
        }
        if (owner == null) {
            issues.add(subject + " declares personal but the entity [" + entity.getName()
                    + "] has no personal: true relation - the personal surface is scoped by its owner relation");
        } else if (owner.isPersonalReadOnly()) {
            issues.add(subject + " declares personal but the personal surface of [" + entity.getName()
                    + "] is personalReadOnly - its owner may see the record, never change its status");
        }
    }

    /**
     * Each {@code map} value names a field or a to-one relation of the source entity, or - where the
     * call site supports it - a one-hop {@code relation.field} path: one to-one relation of the source,
     * then a FIELD of the entity it points at. The generated create-from loads that related row by its
     * foreign key exactly as a notification's {@code relation.field} recipient does, and reads the
     * field off it, so the mapped value is a <b>snapshot</b> taken when the target was created. That is
     * the whole reason to map it rather than hold the relation and display through it: a log or an
     * invoice line must keep the value that was true at the time, not follow the related record when it
     * is later corrected.
     *
     * <p>
     * Two limits are deliberate. The last step must be a field, never a second relation: copying a
     * foreign key one hop out would land a key from a DIFFERENT entity's numbering space in a column
     * whose relation points somewhere else, which no target can read back. And the hop is refused for
     * an {@code items} map, whose source is the ITEM row being cloned - the load would have to happen
     * once per row inside the clone loop, a different shape from the one-load-per-create-from the
     * generator emits.
     *
     * <p>
     * Skipped when the source is unknown - that error is already reported. A hop off a CROSS-MODEL
     * relation is not checked here (the target's fields live in the owner's {@code .model}); the glue
     * generator resolves it and fails loudly, the convention every cross-model reference follows.
     */
    private static void validateMapSource(EntityIntent source, Map<String, EntityIntent> byName, Map<String, String> map, String subject,
            String role, boolean oneHopSupported, List<String> issues) {
        if (source == null || map == null) {
            return;
        }
        for (Map.Entry<String, String> entry : map.entrySet()) {
            String sourceProp = entry.getValue();
            if (sourceProp == null || sourceProp.isBlank()) {
                issues.add(subject + " " + role + " [" + entry.getKey() + "] has no source property");
                continue;
            }
            int dot = sourceProp.indexOf('.');
            if (dot < 0) {
                if (fieldByName(source, sourceProp) == null && toOneRelationByName(source, sourceProp) == null) {
                    issues.add(subject + " " + role + " source [" + sourceProp + "] is not a field or to-one relation of ["
                            + source.getName() + "]");
                }
                continue;
            }
            if (!oneHopSupported) {
                issues.add(subject + " " + role + " [" + entry.getKey() + "] maps a relation.field path [" + sourceProp + "] - an " + role
                        + " does not support a hop, because its source is the row being cloned; map a direct field or to-one relation of ["
                        + source.getName() + "]");
                continue;
            }
            validateMapHop(source, byName, sourceProp, dot, subject + " " + role + " [" + entry.getKey() + "]", issues);
        }
    }

    /**
     * The other half of a {@code map} entry (issue #6953): each <b>key</b> names a field or a to-one
     * relation of the TARGET being created. The generator pascal-cases the key and emits
     * {@code target.<Key> = ...}, so a key the target does not declare is not a mis-mapping that
     * degrades at run time - it is Java that does not compile, and because client Java compiles as one
     * registry-wide batch the failure takes every module's beans down with it.
     *
     * <p>
     * {@code postings:} has always checked its {@code map} keys against its {@code creates} target; a
     * {@code generates:} (and a schedule's {@code generate:}) checked only the value side. This closes
     * that asymmetry, with the same message shape and the same case-insensitive match - the key is
     * authored PascalCase by convention, the target's field camelCase.
     *
     * <p>
     * Skipped when the target is unknown or CROSS-MODEL ({@code uses:}): a foreign target's property
     * names live in the owner's {@code .model} and are resolved at generation time, the convention
     * every cross-model reference follows.
     *
     * @param target the entity the map writes into, or {@code null} when it is not resolvable here
     * @param map the authored {@code target property -> source property} map
     * @param subject the message prefix naming the offending block
     * @param role the map's role in that block ({@code map} / {@code items map} / {@code generate map})
     * @param issues the collected issues
     */
    private static void validateMapTarget(EntityIntent target, Map<String, String> map, String subject, String role, List<String> issues) {
        if (target == null || map == null) {
            return;
        }
        for (String key : map.keySet()) {
            if (key == null || key.isBlank()) {
                continue;
            }
            if (!hasPropertyIgnoreCase(target, key)) {
                issues.add(subject + " " + role + " [" + key + "] is not a field or to-one relation of [" + target.getName() + "]");
            }
        }
    }

    /**
     * One {@code relation.field} map source: the head must be a to-one relation of the mapping source,
     * the tail a field of the entity that relation points at. Anything deeper, or a tail that is itself
     * a relation, is refused with the reason rather than the rule.
     *
     * @param source the entity the path is read from
     * @param byName all LOCAL entities by name (a cross-model hop target is not among them)
     * @param path the authored {@code relation.field} value
     * @param dot the index of its first dot
     * @param subject the message prefix naming the offending map entry
     * @param issues the collected issues
     */
    private static void validateMapHop(EntityIntent source, Map<String, EntityIntent> byName, String path, int dot, String subject,
            List<String> issues) {
        String relationName = path.substring(0, dot);
        String fieldName = path.substring(dot + 1);
        if (fieldName.indexOf('.') >= 0) {
            issues.add(subject + " maps a multi-hop path [" + path + "], which is not supported - use a direct property of ["
                    + source.getName() + "] or a one-hop relation.field of it");
            return;
        }
        if (relationName.isEmpty() || fieldName.isEmpty()) {
            issues.add(subject + " maps [" + path + "], which is not a relation.field path - both halves are required");
            return;
        }
        RelationIntent relation = toOneRelationByName(source, relationName);
        if (relation == null) {
            issues.add(subject + " maps [" + path + "] but [" + relationName + "] is not a to-one relation of [" + source.getName() + "]");
            return;
        }
        if (relation.getModel() != null && !relation.getModel()
                                                    .isBlank()) {
            return; // a cross-model hop: the target's fields are known only to the owner's .model
        }
        EntityIntent target = byName == null ? null : byName.get(relation.getTo());
        if (target == null) {
            return; // the unresolvable relation target is already reported
        }
        if (fieldByName(target, fieldName) != null) {
            return;
        }
        if (toOneRelationByName(target, fieldName) != null) {
            issues.add(subject + " maps [" + path + "] whose last step [" + fieldName + "] is a relation of [" + target.getName()
                    + "], not a field - a hop copies a VALUE, and a foreign key out of [" + target.getName()
                    + "] means nothing on a column of this target");
            return;
        }
        issues.add(subject + " maps [" + path + "] but [" + fieldName + "] is not a field of [" + target.getName() + "]");
    }

    /**
     * An {@code editable} field (the per-field opt-out of a BPM task form's read-only default) must be
     * a plain, displayed field of the bound entity, or a displayed <b>to-one relation</b> of it. Any
     * field type is allowed: the generated Writer coerces the form's process variable to the field's
     * Java type ({@code date}/{@code timestamp}/{@code number}/{@code boolean}/{@code string}); a
     * relation is written as the target's integer key, which is that same coercion. A
     * {@code relation.field} can never be editable (editing it would not write back to the related
     * record).
     * <p>
     * A relation carries one further requirement the plain fields do not: the picker's option list is
     * loaded at runtime from the {@code __<Fk>EntityUrl} process variable the trigger seeds for every
     * to-one relation of its TRIGGER entity. So the form must be a task form of a process whose trigger
     * entity is the form's own {@code forEntity} - which is also the entity the generated Writer writes
     * back to. Both facts come from the same place, so a form that satisfies one satisfies the other.
     */
    private static void validateFormEditable(FormIntent form, EntityIntent bound, Map<String, Set<String>> taskFormTriggers,
            List<String> issues) {
        Set<String> displayed = new HashSet<>(form.getFields());
        for (String field : form.getEditable()) {
            if (field == null || field.isBlank()) {
                continue;
            }
            if (field.indexOf('.') >= 0) {
                issues.add("form [" + form.getName() + "] editable [" + field + "] is a relation.field, which cannot be edited");
                continue;
            }
            if (!displayed.contains(field)) {
                issues.add("form [" + form.getName() + "] editable [" + field + "] is not in the form's fields - only a displayed field"
                        + " can be made editable");
                continue;
            }
            if (bound == null) {
                continue; // the unknown-forEntity issue is already reported above
            }
            FieldIntent bf = fieldByName(bound, field);
            if (bf != null) {
                // Any plain entity field type is editable: the generated Writer coerces the form's process
                // variable to the field's Java type (LocalDate / Instant / Integer / Long / BigDecimal /
                // Double / Boolean / String).
                continue;
            }
            RelationIntent relation = toOneRelationByName(bound, field);
            if (relation == null) {
                issues.add("form [" + form.getName() + "] editable [" + field + "] is not a field or to-one relation of ["
                        + form.getForEntity() + "]");
                continue;
            }
            validateEditableRelation(form, bound, relation, taskFormTriggers, issues);
        }
    }

    /**
     * The extra conditions a to-one relation must meet to be picked on a task form. Each rejects a
     * shape whose picker could only render empty or write a value the model forbids, and says which.
     */
    private static void validateEditableRelation(FormIntent form, EntityIntent bound, RelationIntent relation,
            Map<String, Set<String>> taskFormTriggers, List<String> issues) {
        String subject = "form [" + form.getName() + "] editable [" + relation.getName() + "]";
        if (relation.isEntityStatus()) {
            issues.add(subject + " is the function: EntityStatus relation - a status is moved along the lifecycle by a"
                    + " setRelationField step or a transitions: button, never picked from a list");
            return;
        }
        if (relation.isComposition()) {
            issues.add(subject + " is the composition parent - it is the record's filing, set by the context the record was"
                    + " created in, and re-pointing it mid-flow would move the record to another master");
            return;
        }
        if (relation.isCrossModel()) {
            issues.add(subject + " targets [" + relation.getTo() + "] in model [" + relation.getModel()
                    + "] - a cross-model target's key is only known to its owner model, so the picker cannot say what value to"
                    + " submit; keep it read-only and set it with a delegate");
            return;
        }
        Set<String> triggers = taskFormTriggers.get(form.getName());
        if (triggers == null) {
            issues.add(subject + " is a relation, which can only be picked on a TASK form - no userTask references this form,"
                    + " so there is no process context to load the options from");
            return;
        }
        if (!triggers.equals(Set.of(bound.getName()))) {
            issues.add(subject + " is a relation, but this form's forEntity [" + bound.getName()
                    + "] is not the trigger entity of every process that uses it as a task form " + new TreeSet<>(triggers)
                    + " - the option list rides the trigger's own relations, and the write-back targets the trigger entity");
        }
    }

    /**
     * A {@code relation.field} form field must be a one-hop to-one relation of the form's bound entity
     * with the field present on the target - so it can be resolved into a process variable at runtime
     * (the same one-hop scope as decision conditions). Multi-hop paths are not supported.
     * <p>
     * A CROSS-MODEL to-one is resolved at GENERATION, against the owner model's {@code .model}, like
     * every other cross-model reference (a {@code notify} recipient, a {@code languageFrom}): the
     * target's fields are unknown here, and refusing the path at parse time is what kept a billing
     * document's form from showing a field of its counterparty (dirigible #7093).
     */
    private static void validateFormRelationFields(FormIntent form, EntityIntent bound, Map<String, EntityIntent> byName,
            List<String> issues) {
        for (String field : form.getFields()) {
            if (field == null || field.indexOf('.') < 0) {
                continue;
            }
            if (bound == null) {
                issues.add("form [" + form.getName() + "] field [" + field
                        + "] uses a relation.field path but the form has no (valid) forEntity to resolve it against");
                continue;
            }
            int dot = field.indexOf('.');
            String relationName = field.substring(0, dot);
            String fieldName = field.substring(dot + 1);
            if (fieldName.indexOf('.') >= 0) {
                issues.add("form [" + form.getName() + "] field [" + field
                        + "] uses a multi-hop path, which is not supported - use a direct field or a one-hop relation.field");
                continue;
            }
            RelationIntent relation = toOneRelation(bound, relationName);
            if (relation == null) {
                issues.add("form [" + form.getName() + "] field [" + field + "] is not a to-one relation.field of [" + form.getForEntity()
                        + "]");
                continue;
            }
            if (relation.isCrossModel()) {
                continue; // like every cross-model reference, resolved at generation against the owner model
            }
            EntityIntent target = byName.get(relation.getTo());
            if (target == null || fieldByName(target, fieldName) == null) {
                issues.add("form [" + form.getName() + "] field [" + field + "] references unknown field [" + fieldName + "] on ["
                        + relation.getTo() + "]");
            }
        }
    }

    private static RelationIntent toOneRelation(EntityIntent owner, String name) {
        for (RelationIntent relation : owner.getRelations()) {
            boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
            if (toOne && name.equals(relation.getName())) {
                return relation;
            }
        }
        return null;
    }

    private static void validateReports(IntentModel model, Set<String> entityNames, List<String> issues) {
        Set<String> reportNames = new HashSet<>();
        for (ReportIntent report : model.getReports()) {
            if (report.getName() == null || report.getName()
                                                  .isBlank()) {
                issues.add("report has no name");
                continue;
            }
            if (!reportNames.add(report.getName())) {
                issues.add("duplicate report [" + report.getName() + "]");
            }
            if (report.isUnion()) {
                validateReportUnion(model, report, entityNames, issues);
            } else if (report.getSource() == null || report.getSource()
                                                           .isBlank()) {
                issues.add("report [" + report.getName() + "] has no source");
            } else if (!entityNames.contains(report.getSource())) {
                issues.add("report [" + report.getName() + "] sources from unknown entity [" + report.getSource() + "]");
            }
            if (report.getWidget() != null) {
                validateReportWidget(report, issues);
            }
            if (report.getChart() != null && !report.getChart()
                                                    .isBlank()
                    && !REPORT_CHART_KINDS.contains(report.getChart()
                                                          .trim())) {
                issues.add("report [" + report.getName() + "] has unknown chart [" + report.getChart() + "] - expected one of "
                        + REPORT_CHART_KINDS);
            }
            validateAgeingDimensions(model, report, issues);
            validateReportParameters(model, report, issues);
            validateReportPeriodTarget(model, report, issues);
            validateBalanceReport(model, report, issues);
            validateAgingReport(model, report, issues);
            validateReportScope(model, report, issues);
            validateSubsetReportReferences(model, report, issues);
            validateReportOrderBy(report, issues);
            validateReportHaving(model, report, issues);
            validateReportNotExists(model, report, entityNames, issues);
            for (String problem : ReportMoments.problems(report.getFilter())) {
                issues.add("report [" + report.getName() + "] filter " + problem);
            }
        }
    }

    /**
     * A report's {@code having:} (dirigible #7914) filters the GROUPS of an aggregating report, after
     * its {@code GROUP BY}: so the report must aggregate, and it must not be a ledger kind, whose fixed
     * columns are computed in their own query. Every aggregate call's argument is a path the report's
     * source resolves, and nothing else in the clause may name a column - a group has no single value
     * of a field it is not grouped by.
     */
    private static void validateReportHaving(IntentModel model, ReportIntent report, List<String> issues) {
        if (!report.hasHaving()) {
            return;
        }
        String subject = "report [" + report.getName() + "] having [" + report.getHaving()
                                                                              .trim()
                + "]";
        if (report.isLedgerKind()) {
            issues.add(subject + " cannot be combined with kind [" + report.getKind()
                                                                           .trim()
                    + "] - a ledger kind computes its own fixed columns");
            return;
        }
        if (!report.isAggregated()) {
            issues.add(subject + " filters the report's groups, so the report must aggregate - declare its measures");
            return;
        }
        if (!ReportHaving.AGGREGATE_CALL.matcher(report.getHaving())
                                        .find()) {
            issues.add(subject + " compares no aggregate - write e.g. \"count(*) > 1\"; a row condition belongs in filter:");
        }
        for (String stray : ReportHaving.strayIdentifiers(report.getHaving())) {
            issues.add(subject + " names [" + stray
                    + "] outside an aggregate call - a group has no single value of it; aggregate it (count/sum/avg/min/max)"
                    + " or move the row condition to filter:");
        }
        EntityIntent source = reportSource(model, report);
        if (source != null) {
            for (String path : ReportHaving.aggregatedPaths(report.getHaving())) {
                reportPathField(model, source, subject + " aggregate", path, issues);
            }
        }
    }

    /**
     * A report's {@code notExists:} (dirigible #7914) - the source rows no row of another entity
     * matches. The target is an entity of this model or of a {@code uses:} model (whose properties are
     * checked against its owner at generation, like a cross-model union member); {@code match} pairs a
     * target field or to-one with a source path, {@code between} names the target's period bounds and
     * the source date they must cover, and at least one of the two is declared - an anti-join with no
     * condition would test whether the target is empty at all. A union or a ledger kind reads no single
     * source row to correlate with, so neither takes one.
     */
    private static void validateReportNotExists(IntentModel model, ReportIntent report, Set<String> entityNames, List<String> issues) {
        ReportNotExistsIntent notExists = report.getNotExists();
        if (notExists == null) {
            return;
        }
        String subject = "report [" + report.getName() + "] notExists";
        if (report.isUnion()) {
            issues.add(subject + " cannot be combined with union: - it correlates with one source entity's rows");
            return;
        }
        if (report.isLedgerKind()) {
            issues.add(subject + " cannot be combined with kind [" + report.getKind()
                                                                           .trim()
                    + "] - a ledger kind computes its own fixed rows");
            return;
        }
        if (isBlank(notExists.getEntity())) {
            issues.add(subject + " has no entity - name the entity whose matching rows must be absent");
            return;
        }
        String name = notExists.getEntity()
                               .trim();
        EntityIntent target = null;
        if (notExists.isCrossModel()) {
            String alias = notExists.getModel()
                                    .trim();
            boolean known = model.getUses()
                                 .stream()
                                 .anyMatch(uses -> alias.equals(uses.getModel()));
            if (!known) {
                issues.add(subject + " uses unknown model alias [" + alias + "] - declare it under uses:");
            }
        } else if (!entityNames.contains(name)) {
            issues.add(subject + " entity [" + name + "] is not an entity of this model - name its model: when it lives in another one");
        } else {
            target = entityByName(model, name);
        }
        if (notExists.getMatch()
                     .isEmpty()
                && notExists.getBetween()
                            .isEmpty()) {
            issues.add(subject + " declares neither match: nor between: - name what correlates the [" + name
                    + "] rows with the report's rows");
        }
        EntityIntent source = isBlank(report.getSource()) ? null : entityByName(model, report.getSource());
        for (Map.Entry<String, String> pair : notExists.getMatch()
                                                       .entrySet()) {
            String key = pair.getKey() == null ? ""
                    : pair.getKey()
                          .trim();
            String value = pair.getValue() == null ? ""
                    : pair.getValue()
                          .trim();
            if (key.isEmpty() || value.isEmpty()) {
                issues.add(subject + " match has an empty pair - write { <" + name + " property>: <report source property> }");
                continue;
            }
            if (target != null && fieldByName(target, key) == null && toOneRelationByName(target, key) == null) {
                issues.add(subject + " match [" + key + "] is not a field or to-one relation of [" + name + "]");
            }
            if (source != null) {
                validateNotExistsSourcePath(model, source, subject + " match [" + key + "]", value, issues);
            }
        }
        Map<String, String> between = notExists.getBetween();
        if (!between.isEmpty()) {
            for (String bound : List.of("start", "end", "value")) {
                if (isBlank(between.get(bound))) {
                    issues.add(subject + " between has no " + bound + " - it is { start: <" + name + " field>, end: <" + name
                            + " field>, value: <report source date> }");
                }
            }
            for (String bound : List.of("start", "end")) {
                String field = between.get(bound);
                if (target != null && !isBlank(field)) {
                    validateAgingDate(model, target, subject + " between " + bound, field.trim(), issues);
                }
            }
            if (source != null && !isBlank(between.get("value"))) {
                validateAgingDate(model, source, subject + " between value", between.get("value")
                                                                                    .trim(),
                        issues);
            }
        }
        for (String problem : ReportMoments.problems(notExists.getFilter())) {
            issues.add(subject + " filter " + problem);
        }
    }

    /**
     * The source side of a {@code notExists.match} pair: the source's own field or to-one (compared by
     * its foreign key), or ONE hop to a field or to-one of the entity a source to-one points at.
     */
    private static void validateNotExistsSourcePath(IntentModel model, EntityIntent source, String subject, String path,
            List<String> issues) {
        String[] segments = path.split("\\.");
        if (segments.length > 2) {
            issues.add(subject + " [" + path + "] may reference the report source or ONE relation hop");
            return;
        }
        if (segments.length == 1) {
            if (fieldByName(source, path) == null && toOneRelationByName(source, path) == null) {
                issues.add(subject + " [" + path + "] is not a field or to-one relation of [" + source.getName() + "]");
            }
            return;
        }
        RelationIntent hop = toOneRelationByName(source, segments[0]);
        if (hop == null) {
            issues.add(subject + " [" + segments[0] + "] is not a to-one relation of [" + source.getName() + "]");
            return;
        }
        EntityIntent owner = hop.isCrossModel() || hop.getTo() == null ? null : entityByName(model, hop.getTo());
        if (owner != null && fieldByName(owner, segments[1]) == null && toOneRelationByName(owner, segments[1]) == null) {
            issues.add(subject + " [" + path + "] is not a field or to-one relation of [" + owner.getName() + "]");
        }
    }

    /**
     * A report's {@code orderBy:} (dirigible #8435) names its own output: each term must be one of the
     * report's dimensions or measures as authored (compared ignoring case and whitespace), no term may
     * repeat, and the direction is asc or desc. A statement or an account analysis carries its own
     * order - line order, the running balance - so neither takes one.
     */
    private static void validateReportOrderBy(ReportIntent report, List<String> issues) {
        List<OrderByIntent> orderBy = report.getOrderBy();
        if (orderBy == null || orderBy.isEmpty()) {
            return;
        }
        String prefix = "report [" + report.getName() + "]";
        if (report.isStatement() || report.isLedger()) {
            issues.add(prefix + " declares orderBy but a " + report.getKind()
                                                                   .trim()
                    + " report carries its own row order");
            return;
        }
        Set<String> known = new LinkedHashSet<>();
        List<String> authored = new ArrayList<>();
        for (List<String> expressions : List.of(report.getDimensions(), report.getMeasures())) {
            for (String expression : expressions) {
                if (expression != null && !expression.isBlank()) {
                    known.add(normalizeExpression(expression));
                    authored.add(expression.trim());
                }
            }
        }
        Set<String> seen = new HashSet<>();
        for (OrderByIntent term : orderBy) {
            String field = term == null ? null : term.getField();
            if (field == null || field.isBlank()) {
                issues.add(prefix + " orderBy has an entry without a field");
                continue;
            }
            String key = normalizeExpression(field);
            if (!seen.add(key)) {
                issues.add(prefix + " orderBy names [" + field + "] more than once");
            }
            if (!known.contains(key)) {
                issues.add(
                        prefix + " orderBy references [" + field + "] which is not one of the report's dimensions or measures " + authored);
            }
            String dir = term.getDir();
            if (dir != null && !"asc".equalsIgnoreCase(dir.trim()) && !"desc".equalsIgnoreCase(dir.trim())) {
                issues.add(prefix + " orderBy [" + field + "] has dir [" + dir + "] - it is asc or desc");
            }
        }
    }

    /**
     * A report cannot reference a {@code subset} relation: the stored value is the selected keys as ONE
     * column ({@code "1,3"}), so a dimension over it would {@code GROUP BY} the literal list, a filter
     * over it would compare against it and an aggregate over it would fold a comma-separated string -
     * all well-formed SQL computing the wrong thing, with nothing at runtime to say so. Rejected at
     * parse instead, naming the row-shaped alternative.
     *
     * <p>
     * The reach matches the generator's: a {@code dimension}, a {@code measure} and every
     * {@code filter} token resolve against the source's own relations AND, for a one-hop
     * {@code relation.field} path, against the relations of the entity that relation points at
     * (dirigible #6895). A cross-model target's relations live in the owner model, so such a path is
     * left alone.
     */
    private static void validateSubsetReportReferences(IntentModel model, ReportIntent report, List<String> issues) {
        EntityIntent source = isBlank(report.getSource()) ? null : entityByName(model, report.getSource());
        if (source == null) {
            return; // a missing / unknown source is reported separately
        }
        String rowAlternative = " - the stored value is the selected keys as one column, so it cannot group, join or compare;"
                + " author an explicit intermediate entity (manyToMany) when the set must be reported on";
        for (String dimension : report.getDimensions()) {
            if (isBlank(dimension)) {
                continue;
            }
            SubsetReference reference = subsetReferenced(model, source, referencedPath(dimension));
            if (reference != null) {
                issues.add("report [" + report.getName() + "] dimension [" + dimension.trim() + "] "
                        + (reference.joinedEntity() == null ? "is a subset relation"
                                : "references the subset relation [" + reference.name() + "]" + reference.on())
                        + rowAlternative);
            }
        }
        for (String measure : report.getMeasures()) {
            if (isBlank(measure)) {
                continue;
            }
            SubsetReference reference = subsetReferenced(model, source, referencedPath(measure));
            if (reference != null) {
                issues.add("report [" + report.getName() + "] measure [" + measure.trim() + "] references the subset relation ["
                        + reference.name() + "]" + reference.on() + rowAlternative);
            }
        }
        if (!isBlank(report.getCorrespondence())) {
            // The correspondence bucket is a dimension read off a sibling line, so a subset relation is
            // as wrong there as it is on a dimension - it would GROUP BY the stored key list.
            SubsetReference reference = subsetReferenced(model, source, referencedPath(report.getCorrespondence()));
            if (reference != null) {
                issues.add("report [" + report.getName() + "] correspondence [" + report.getCorrespondence()
                                                                                        .trim()
                        + "] " + (reference.joinedEntity() == null ? "is a subset relation"
                                : "references the subset relation [" + reference.name() + "]" + reference.on())
                        + rowAlternative);
            }
        }
        if (!isBlank(report.getFilter())) {
            // Identifier tokens not preceded by a dot are the first segments the generator rewrites; the
            // optional second segment is the one-hop path it resolves against the joined entity.
            java.util.regex.Matcher matcher =
                    java.util.regex.Pattern.compile("(?<![.\\w])([A-Za-z_][A-Za-z0-9_]*)(?:\\.([A-Za-z_][A-Za-z0-9_]*))?")
                                           .matcher(report.getFilter());
            while (matcher.find()) {
                String path = matcher.group(2) == null ? matcher.group(1) : matcher.group(1) + "." + matcher.group(2);
                SubsetReference reference = subsetReferenced(model, source, path);
                if (reference != null) {
                    issues.add("report [" + report.getName() + "] filter references the subset relation [" + reference.name() + "]"
                            + reference.on() + rowAlternative);
                }
            }
        }
    }

    /**
     * A subset relation a report expression reaches: its name, and the joined entity it lives on -
     * {@code null} when it is the report source's own relation.
     */
    private record SubsetReference(String name, String joinedEntity) {

        /** The {@code on [Entity]} suffix naming where the relation lives, empty for the source's own. */
        String on() {
            return joinedEntity == null ? "" : " on [" + joinedEntity + "]";
        }
    }

    /**
     * The property path a report dimension or measure references: a function form ({@code month(x)},
     * {@code ageing(x, [...])}, {@code sum(x)}) unwraps to its first argument, anything else is the
     * expression itself.
     */
    private static String referencedPath(String expression) {
        String token = expression.trim();
        int open = token.indexOf('(');
        if (open >= 0) {
            token = token.substring(open + 1);
        }
        int cut = indexOfAny(token, ',', ')');
        return (cut >= 0 ? token.substring(0, cut) : token).trim();
    }

    /**
     * The subset relation a property path names, or {@code null} when it names none: the first segment
     * against {@code source}'s own relations, then - for a {@code relation.field} path - the second
     * segment against the relations of the entity {@code relation} points at.
     */
    private static SubsetReference subsetReferenced(IntentModel model, EntityIntent source, String path) {
        if (isBlank(path)) {
            return null;
        }
        int dot = path.indexOf('.');
        String first = (dot > 0 ? path.substring(0, dot) : path).trim();
        if (isSubsetRelation(source, first)) {
            return new SubsetReference(first, null);
        }
        if (dot <= 0) {
            return null;
        }
        RelationIntent hop = relationByName(source, first);
        if (hop == null || isBlank(hop.getTo())) {
            return null;
        }
        EntityIntent target = entityByName(model, hop.getTo());
        if (target == null) {
            return null; // a cross-model target's relations live in the owner model
        }
        String leaf = path.substring(dot + 1)
                          .trim();
        int next = leaf.indexOf('.');
        String field = (next > 0 ? leaf.substring(0, next) : leaf).trim();
        return isSubsetRelation(target, field) ? new SubsetReference(field, target.getName()) : null;
    }

    /** Whether the entity declares a {@code subset} relation under that name. */
    private static boolean isSubsetRelation(EntityIntent entity, String name) {
        RelationIntent relation = relationByName(entity, name);
        return relation != null && "subset".equals(relation.getKind());
    }

    /** The entity's relation with that name, case-insensitively, or {@code null}. */
    private static RelationIntent relationByName(EntityIntent entity, String name) {
        if (entity.getRelations() == null || isBlank(name)) {
            return null;
        }
        for (RelationIntent relation : entity.getRelations()) {
            if (relation.getName() != null && relation.getName()
                                                      .equalsIgnoreCase(name.trim())) {
                return relation;
            }
        }
        return null;
    }

    /** The first index of any of the given characters, or -1 when none occurs. */
    private static int indexOfAny(String value, char... chars) {
        for (int i = 0; i < value.length(); i++) {
            for (char c : chars) {
                if (value.charAt(i) == c) {
                    return i;
                }
            }
        }
        return -1;
    }

    /**
     * A report's {@code scope} restricts the query to the lifecycle rows that a stage classifies, so
     * "economically live only" stops being a hand-written predicate over positional seed ids. It is
     * therefore only meaningful over a source carrying a {@code function: EntityStatus}, and a stage
     * scope needs that nomenclature's seed rows to be classified <em>in this model</em> - a cross-model
     * status entity is seeded elsewhere and nothing here can resolve its ids, which must fail loudly
     * rather than emit a query missing its predicate.
     */
    private static void validateReportScope(IntentModel model, ReportIntent report, List<String> issues) {
        String scope = report.getNormalizedScope();
        if (scope == null) {
            return;
        }
        String subject = "report [" + report.getName() + "] scope [" + report.getScope()
                                                                             .trim()
                + "]";
        if (!LifecycleStages.SCOPE_ALL.equals(scope) && !LifecycleStages.STAGES.contains(scope)) {
            issues.add(subject + " is unknown - expected `" + LifecycleStages.SCOPE_ALL + "` or one of "
                    + new java.util.TreeSet<>(LifecycleStages.STAGES));
            return;
        }
        EntityIntent source = null;
        for (EntityIntent entity : model.getEntities()) {
            if (entity.getName() != null && entity.getName()
                                                  .equals(report.getSource())) {
                source = entity;
            }
        }
        if (source == null) {
            return; // a missing / unknown source is reported separately
        }
        RelationIntent status = LifecycleStages.statusRelation(source);
        if (status == null) {
            issues.add(subject + " requires the source [" + source.getName() + "] to declare a `function: EntityStatus` relation"
                    + " - a scope restricts the query by the lifecycle status");
            return;
        }
        if (LifecycleStages.SCOPE_ALL.equals(scope)) {
            return;
        }
        if (status.isCrossModel()) {
            issues.add(subject + " cannot resolve: the status nomenclature [" + status.getTo() + "] belongs to model [" + status.getModel()
                    + "], so its stages are not declared here - use an explicit `filter` instead");
            return;
        }
        Map<String, List<Integer>> stages = LifecycleStages.stagesOf(model, status.getTo());
        if (stages.isEmpty()) {
            issues.add(subject + " requires the seed rows of [" + status.getTo() + "] to declare `stage:` - without the"
                    + " classification there is nothing to resolve the scope against");
        } else if (!stages.containsKey(scope)) {
            issues.add(subject + " matches no seed row - none of [" + status.getTo() + "] declares `stage: " + scope + "`");
        }
    }

    /** {@code ageing(field, [30, 60, 90])} - the date field in group 1, the thresholds in group 2. */
    private static final java.util.regex.Pattern REPORT_AGEING = java.util.regex.Pattern.compile(
            "\\s*ageing\\s*\\(([^,\\[]+),\\s*\\[([^\\]]+)\\]\\s*\\)\\s*", java.util.regex.Pattern.CASE_INSENSITIVE);

    /**
     * An {@code ageing(field, [30, 60, 90])} dimension: the thresholds must be ascending positive day
     * counts, and the bucketed field must be a {@code date}/{@code timestamp} - the generated SQL
     * compares it against {@code CURRENT_DATE - INTERVAL 'n' DAY}, so a non-temporal column would fail
     * at query time instead of at authoring time.
     */
    private static void validateAgeingDimensions(IntentModel model, ReportIntent report, List<String> issues) {
        for (String dimension : report.getDimensions()) {
            if (dimension == null || dimension.isBlank()) {
                continue;
            }
            java.util.regex.Matcher matcher = REPORT_AGEING.matcher(dimension.trim());
            if (!matcher.matches()) {
                continue;
            }
            String subject = "report [" + report.getName() + "] ageing dimension [" + dimension.trim() + "]";
            int previous = 0;
            for (String token : matcher.group(2)
                                       .split(",")) {
                String raw = token.trim();
                int value;
                try {
                    value = Integer.parseInt(raw);
                } catch (NumberFormatException ex) {
                    issues.add(subject + " threshold [" + raw + "] is not an integer number of days");
                    continue;
                }
                if (value <= 0) {
                    issues.add(subject + " thresholds must be positive day counts - got [" + value + "]");
                } else if (value <= previous) {
                    issues.add(subject + " thresholds must ascend - got [" + value + "] after [" + previous + "]");
                } else {
                    previous = value;
                }
            }
            validateAgeingField(model, report, subject, matcher.group(1)
                                                               .trim(),
                    issues);
        }
    }

    /**
     * The bucketed field: an own {@code date}/{@code timestamp} of the source, or a one-hop relation's.
     */
    private static void validateAgeingField(IntentModel model, ReportIntent report, String subject, String path, List<String> issues) {
        EntityIntent source = reportSource(model, report);
        if (source == null) {
            return; // an unknown source is reported separately
        }
        FieldIntent field = reportPathField(model, source, subject, path, issues);
        if (field == null) {
            return;
        }
        String type = fieldType(field);
        if (!"date".equals(type) && !"timestamp".equals(type)) {
            issues.add(subject + " buckets by age, so [" + path + "] must be a date/timestamp field - got [" + field.getType() + "]");
        }
    }

    /** The report's source entity, or null when it is missing or unknown (reported separately). */
    private static EntityIntent reportSource(IntentModel model, ReportIntent report) {
        if (report.isUnion()) {
            // The union's logical entity, so dimensions, measures and parameters are checked against the
            // columns its members map (#7946), its to-one columns included (#8619).
            Map<String, ReportUnion.Target> targets = new LinkedHashMap<>();
            for (String column : ReportUnion.toOneColumns(report)) {
                RelationIntent relation = ReportUnion.sameModelRelation(model, report, column);
                if (relation != null) {
                    targets.put(column, new ReportUnion.Target(relation.getTo(), relation.getModel()));
                }
            }
            return ReportUnion.entity(report, targets);
        }
        return report.getSource() == null ? null : entityByName(model, report.getSource());
    }

    /**
     * A report's {@code union:} (dirigible #7946) - several member entities read as one source. It
     * replaces {@code source:}, and a ledger kind computes its own fixed columns over one ledger, so
     * neither combines with it. Every member names its entity (a same-model one, or one of a
     * {@code uses:} model) and its signed {@code amount}; {@code counterparty}, {@code date} and
     * {@code due} are each declared by every member or by none, since a column one member leaves out
     * would read as empty for exactly that document type. A same-model member is checked here in full -
     * the dates are date/timestamp fields, the amount sums numeric ones, the counterparty is a to-one
     * relation pointing at the same entity as every other member's; a member of another model names
     * only its own fields, which are checked against its owner at generation.
     */
    private static void validateReportUnion(IntentModel model, ReportIntent report, Set<String> entityNames, List<String> issues) {
        String subject = "report [" + report.getName() + "] union";
        if (!isBlank(report.getSource())) {
            issues.add(subject + " replaces source: - declare one or the other");
        }
        if (report.isLedgerKind()) {
            issues.add(subject + " cannot be combined with kind [" + report.getKind()
                                                                           .trim()
                    + "] - a ledger kind reads one ledger source");
        }
        Set<String> aliases = new HashSet<>();
        for (org.eclipse.dirigible.components.intent.model.UsesIntent uses : model.getUses()) {
            aliases.add(uses.getModel());
        }
        List<String> passThrough = ReportUnion.toOneColumns(report)
                                              .stream()
                                              .filter(column -> !ReportUnion.COUNTERPARTY.equals(column))
                                              .toList();
        for (String column : passThrough) {
            if (!REPORT_PARAMETER_NAME.matcher(column)
                                      .matches()
                    || UNION_LOGICAL_COLUMNS.contains(column.toLowerCase(Locale.ROOT))) {
                issues.add(subject + " column [" + column + "] must be a plain name other than " + UNION_LOGICAL_COLUMNS
                        + " - it is the name the report reads the column under");
            }
        }
        List<String> mapped = new ArrayList<>(List.of(ReportUnion.COUNTERPARTY, ReportUnion.DATE, ReportUnion.DUE));
        mapped.addAll(passThrough);
        for (String column : mapped) {
            long declaring = report.getUnion()
                                   .stream()
                                   .filter(member -> member != null && !isBlank(unionMemberColumn(member, column)))
                                   .count();
            if (declaring > 0 && declaring < report.getUnion()
                                                   .size()) {
                issues.add(subject + " " + column + " is mapped by " + declaring + " of " + report.getUnion()
                                                                                                  .size()
                        + " members - map it on every member or on none");
            }
        }
        for (ReportUnionMemberIntent member : report.getUnion()) {
            if (member == null || isBlank(member.getSource())) {
                issues.add(subject + " has a member with no source");
                continue;
            }
            String name = member.getSource()
                                .trim();
            String memberSubject = subject + " member [" + name + "]";
            List<ReportAgingIntent.AmountTerm> terms = ReportAgingIntent.amountTerms(member.getAmount());
            if (isBlank(member.getAmount())) {
                issues.add(memberSubject + " has no amount - name its signed amount, e.g. \"total - paid\"");
            } else if (terms == null) {
                issues.add(memberSubject + " amount [" + member.getAmount()
                        + "] must be a numeric field or numeric fields joined by + and - (e.g. \"total - paid\")");
            }
            for (String problem : ReportMoments.problems(member.getFilter())) {
                issues.add(memberSubject + " filter " + problem);
            }
            if (member.isCrossModel()) {
                if (!aliases.contains(member.getModel()
                                            .trim())) {
                    issues.add(memberSubject + " uses unknown model alias [" + member.getModel()
                                                                                     .trim()
                            + "] - declare it under uses:");
                }
                for (String path : unionMemberPaths(member, terms)) {
                    if (path.contains(".")) {
                        issues.add(memberSubject + " field [" + path + "] must be an own field of a member of another model");
                    }
                }
                continue;
            }
            if (!entityNames.contains(name)) {
                issues.add(memberSubject + " is not an entity of this model - name its model: when it lives in another one");
                continue;
            }
            EntityIntent entity = entityByName(model, name);
            if (!isBlank(member.getDate())) {
                validateAgingDate(model, entity, memberSubject + " date", member.getDate()
                                                                                .trim(),
                        issues);
            }
            if (!isBlank(member.getDue())) {
                validateAgingDate(model, entity, memberSubject + " due", member.getDue()
                                                                               .trim(),
                        issues);
            }
            if (terms != null) {
                for (ReportAgingIntent.AmountTerm term : terms) {
                    FieldIntent field = reportPathField(model, entity, memberSubject + " amount", term.path(), issues);
                    if (field != null && !AGING_AMOUNT_TYPES.contains(fieldType(field))) {
                        issues.add(memberSubject + " amount sums [" + term.path() + "], a [" + field.getType()
                                + "] field - it must be numeric");
                    }
                }
            }
            for (String column : ReportUnion.toOneColumns(report)) {
                String path = ReportUnion.mapping(member, column);
                if (path == null) {
                    continue;
                }
                // The member's own to-one, or one hop away - an allocation row reaches its customer
                // through its invoice (#8619).
                RelationIntent relation = ReportUnion.toOnePath(model, entity, path);
                RelationIntent first = ReportUnion.sameModelRelation(model, report, column);
                if (relation == null) {
                    issues.add(memberSubject + " " + column + " [" + path + "] is not a to-one relation of [" + name
                            + "], nor a to-one of an entity a to-one relation of it points at in this model");
                } else if (first != null && (!java.util.Objects.equals(relation.getTo(), first.getTo())
                        || !java.util.Objects.equals(relation.getModel(), first.getModel()))) {
                    issues.add(memberSubject + " " + column + " points at [" + relation.getTo() + "], but another member's points at ["
                            + first.getTo() + "] - every member must name the same entity");
                }
            }
        }
    }

    /** The logical columns of a union a pass-through {@code columns:} entry may not be named after. */
    private static final Set<String> UNION_LOGICAL_COLUMNS =
            Set.of(ReportUnion.SOURCE, ReportUnion.COUNTERPARTY, ReportUnion.DATE, ReportUnion.DUE, ReportUnion.AMOUNT);

    /**
     * A member's mapping of one of the logical columns {@code counterparty}, {@code date}, {@code due}.
     */
    private static String unionMemberColumn(ReportUnionMemberIntent member, String column) {
        return switch (column) {
            case ReportUnion.DATE -> member.getDate();
            case ReportUnion.DUE -> member.getDue();
            default -> ReportUnion.mapping(member, column);
        };
    }

    /** Every field path a member names - its dates, its amount's terms and its counterparty. */
    private static List<String> unionMemberPaths(ReportUnionMemberIntent member, List<ReportAgingIntent.AmountTerm> terms) {
        List<String> paths = new ArrayList<>();
        for (String path : new String[] {member.getCounterparty(), member.getDate(), member.getDue()}) {
            if (!isBlank(path)) {
                paths.add(path.trim());
            }
        }
        for (String path : member.getColumns()
                                 .values()) {
            if (!isBlank(path)) {
                paths.add(path.trim());
            }
        }
        if (terms != null) {
            terms.forEach(term -> paths.add(term.path()));
        }
        return paths;
    }

    /** A field's declared type, lower-cased, or the empty string when it declares none. */
    private static String fieldType(FieldIntent field) {
        return field.getType() == null ? ""
                : field.getType()
                       .toLowerCase(Locale.ROOT);
    }

    /**
     * The field a report path names: a field of the report's source, or a field of the entity ONE
     * to-one relation hop away - the same reach a dimension and a measure resolve against.
     *
     * @param model the intent model
     * @param source the report's source entity
     * @param subject the authoring site, for the issue message
     * @param path the authored field path
     * @param issues the collecting issue list
     * @return the field, or null when the path does not resolve here - either an issue was reported, or
     *         the hop crosses into another model, where the field is resolved at generation time
     */
    private static FieldIntent reportPathField(IntentModel model, EntityIntent source, String subject, String path, List<String> issues) {
        String[] segments = path.split("\\.");
        if (segments.length > 2) {
            issues.add(subject + " field [" + path + "] may reference the source or ONE relation hop");
            return null;
        }
        EntityIntent owner = source;
        if (segments.length == 2) {
            RelationIntent hop = toOneRelationByName(source, segments[0]);
            if (hop == null) {
                issues.add(subject + " [" + segments[0] + "] is not a to-one relation of [" + source.getName() + "]");
                return null;
            }
            if (hop.isCrossModel()) {
                return null; // resolved at generation against the owner model
            }
            owner = hop.getTo() == null ? null : entityByName(model, hop.getTo());
            if (owner == null) {
                return null; // the dangling relation target is reported separately
            }
        }
        FieldIntent field = fieldByName(owner, segments[segments.length - 1]);
        if (field == null) {
            issues.add(subject + " field [" + path + "] is not a field of [" + owner.getName() + "]");
        }
        return field;
    }

    /** The comparisons an authored report parameter may bind with. */
    private static final Set<String> REPORT_PARAMETER_OPS = Set.of("ge", "le", "eq", "like");

    /** The types an authored report parameter may declare - the families the report page renders. */
    private static final Set<String> REPORT_PARAMETER_TYPES = Set.of("date", "timestamp", "number", "string");

    /** A target field's own type as the parameter family it belongs to. */
    private static final Map<String, String> REPORT_PARAMETER_FAMILIES = Map.ofEntries(Map.entry("date", "date"),
            Map.entry("timestamp", "timestamp"), Map.entry("integer", "number"), Map.entry("int", "number"), Map.entry("long", "number"),
            Map.entry("decimal", "number"), Map.entry("double", "number"), Map.entry("string", "string"), Map.entry("uuid", "string"));

    /** A parameter name is a SQL named marker and a request key, so it stays a plain identifier. */
    private static final java.util.regex.Pattern REPORT_PARAMETER_NAME = java.util.regex.Pattern.compile("[A-Za-z][A-Za-z0-9_]*");

    /**
     * Names a report parameter cannot take. {@code language} is the multilingual overlay's own bound
     * parameter; the others are the identifiers the generated report controller declares around it -
     * its {@code repository} field, the {@code filter} map it fills and its paging locals - which a
     * same-named parameter would shadow into code that does not compile.
     */
    private static final Set<String> RESERVED_REPORT_PARAMETERS = Set.of("language", "limit", "offset", "filter", "repository");

    /** The window bounds {@code kind: balance} declares on its own behalf. */
    private static final Set<String> BALANCE_REPORT_PARAMETERS = Set.of("fromDate", "toDate");

    /** The account {@code kind: ledger} lists, declared on its own behalf beside the window. */
    private static final String LEDGER_ACCOUNT_PARAMETER = "account";

    /**
     * A report's authored {@code parameters:} - the user-set inputs bound into its {@code WHERE}.
     *
     * <p>
     * A parameter is bound on EVERY call: when the request carries no value the generated repository
     * binds the declared {@code initial}, which is therefore what the report shows unparameterized.
     * That is why {@code initial} is required unless the comparison has a neutral "any value" default -
     * a date window bound (widened to all time) and a {@code like} search (the empty pattern, which
     * matches every value). An {@code eq} selector and a numeric bound have none: without a declared
     * default they would silently show an empty or arbitrarily narrowed report, so they are refused
     * here instead.
     *
     * <p>
     * The target is a field of the source or a field one to-one relation hop away, and its own type
     * types the parameter - an authored {@code type:} is a declaration checked against it, never a
     * conversion. A relation itself is not a target: the value would be its raw foreign key and the
     * report page has no picker to choose one, so the message points at the report's own per-column
     * filters instead.
     */
    private static void validateReportParameters(IntentModel model, ReportIntent report, List<String> issues) {
        EntityIntent source = reportSource(model, report);
        Set<String> names = new HashSet<>();
        for (ReportParameterIntent parameter : report.getParameters()) {
            String name = parameter.getName() == null ? null
                    : parameter.getName()
                               .trim();
            if (name == null || name.isEmpty()) {
                issues.add("report [" + report.getName() + "] has a parameter with no name");
                continue;
            }
            String subject = "report [" + report.getName() + "] parameter [" + name + "]";
            if (!REPORT_PARAMETER_NAME.matcher(name)
                                      .matches()
                    || SourceVersion.isKeyword(name)) {
                // The generated report controller declares the parameter as a Java method parameter and
                // binds it as a SQL named marker, so a name that is not an identifier in both - or is a
                // Java keyword - is caught here rather than as a javac error in generated code.
                issues.add(subject + " must be named as a plain identifier - letters, digits and underscore, starting with a letter,"
                        + " and not a Java keyword");
            }
            if (!names.add(name)) {
                issues.add(subject + " is declared twice");
            }
            if (RESERVED_REPORT_PARAMETERS.contains(name)) {
                issues.add(subject + " uses the reserved name [" + name
                        + "] - the platform binds it itself or the generated report controller declares it");
            }
            if (report.isLedgerKind() && BALANCE_REPORT_PARAMETERS.contains(name)) {
                // A statement declares the same window on its own behalf as a balance report does.
                issues.add(subject + " collides with the balance window parameter of the same name");
            }
            if (report.isLedger() && LEDGER_ACCOUNT_PARAMETER.equals(name)) {
                issues.add(subject + " collides with the account parameter a ledger report declares on its own behalf");
            }
            String op = parameter.getNormalizedOp();
            if (op == null) {
                issues.add(subject + " has no op - expected one of " + REPORT_PARAMETER_OPS);
            } else if (!REPORT_PARAMETER_OPS.contains(op)) {
                issues.add(subject + " has unknown op [" + parameter.getOp() + "] - expected one of " + REPORT_PARAMETER_OPS);
                op = null;
            }
            String declared = parameter.getNormalizedType();
            if (declared != null && !REPORT_PARAMETER_TYPES.contains(declared)) {
                issues.add(subject + " has unknown type [" + parameter.getType() + "] - expected one of " + REPORT_PARAMETER_TYPES);
                declared = null;
            }
            String family = validateReportParameterTarget(model, source, parameter, subject, declared, issues);
            String kind = family != null ? family : declared;
            if ("like".equals(op) && kind != null && !"string".equals(kind)) {
                issues.add(subject + " compares with op: like, which matches text - [" + parameter.getNormalizedTarget() + "] is a [" + kind
                        + "] field");
            }
            validateReportParameterInitial(parameter, subject, kind, issues);
            boolean neutral =
                    "like".equals(op) || (("date".equals(kind) || "timestamp".equals(kind)) && ("ge".equals(op) || "le".equals(op)));
            // A target in another model is typed at generation, from its owner's .model, and whether
            // its bound has a neutral default is decided there (#9076).
            if (!neutral && op != null && !crossesModel(source, parameter.getNormalizedTarget())
                    && (parameter.getInitial() == null || parameter.getInitial()
                                                                   .isBlank())) {
                issues.add(subject + " needs an initial value - it is bound on every call and [" + op
                        + "] has no neutral default, so declare what the report shows before the user sets it");
            }
        }
    }

    /** Whether a report path reaches its field through a cross-model to-one relation of the source. */
    private static boolean crossesModel(EntityIntent source, String path) {
        int dot = path == null ? -1 : path.indexOf('.');
        RelationIntent hop = source == null || dot <= 0 ? null : toOneRelationByName(source, path.substring(0, dot));
        return hop != null && hop.isCrossModel();
    }

    /**
     * A report's {@code period:} (dirigible #8506): checks its presets and appends the from/to
     * parameter pair it stands for - {@code { name: <from>, target, op: ge, initial: <default's from
     * moment> }} and {@code { name: <to>, target, op: le, initial: <default's to moment> }}. A
     * {@code custom} default declares no initials, so the report opens on all time. The pair is then
     * validated like any authored parameter (a name collision, a reserved name, a ledger window clash).
     */
    private static void expandReportPeriods(IntentModel model, List<String> issues) {
        for (ReportIntent report : model.getReports()) {
            ReportPeriodIntent period = report.getPeriod();
            if (period == null) {
                continue;
            }
            String subject = "report [" + report.getName() + "] period";
            if (report.isLedgerKind() || report.isLedger()) {
                issues.add(subject + " cannot be combined with kind [" + report.getKind()
                                                                               .trim()
                        + "] - a ledger kind declares its own fromDate/toDate window");
                continue;
            }
            if (period.getTarget() == null || period.getTarget()
                                                    .isBlank()) {
                issues.add(subject + " has no target - name the date field the window filters, e.g. period: { target: orderedOn }");
                continue;
            }
            List<String> presets = period.getEffectivePresets();
            Set<String> seen = new HashSet<>();
            for (String preset : presets) {
                if (ReportPeriodIntent.CUSTOM.equals(preset)) {
                    issues.add(subject + " lists [custom] among its presets - the custom window is always offered, so leave it out");
                } else if (!ReportPeriodIntent.PRESETS.containsKey(preset)) {
                    issues.add(subject + " has unknown preset [" + preset + "] - expected one of " + ReportPeriodIntent.PRESETS.keySet()
                            + UnknownKeyValidator.suggestion(preset, ReportPeriodIntent.PRESETS.keySet()));
                } else if (!seen.add(preset)) {
                    issues.add(subject + " lists preset [" + preset + "] twice");
                }
            }
            String preset = period.getEffectiveDefault();
            ReportPeriodIntent.Window window = ReportPeriodIntent.PRESETS.get(preset);
            if (!ReportPeriodIntent.CUSTOM.equals(preset) && !presets.contains(preset)) {
                issues.add(subject + " default [" + preset + "] is not one of its presets " + presets + " - add it there, or use custom");
            }
            if (period.getFromName()
                      .equals(period.getToName())) {
                issues.add(subject + " names both bounds [" + period.getFromName() + "] - from and to must differ");
                continue;
            }
            report.getParameters()
                  .add(periodBound(period.getFromName(), period.getTarget(), "ge", window == null ? null : window.from()));
            report.getParameters()
                  .add(periodBound(period.getToName(), period.getTarget(), "le", window == null ? null : window.to()));
        }
    }

    private static ReportParameterIntent periodBound(String name, String target, String op, String initial) {
        ReportParameterIntent parameter = new ReportParameterIntent();
        parameter.setName(name);
        parameter.setTarget(target.trim());
        parameter.setOp(op);
        parameter.setInitial(initial);
        return parameter;
    }

    /**
     * A period filters a date: its target must be a {@code date}/{@code timestamp} field of the source
     * or one relation hop away (an unresolvable path is reported by the expanded parameters).
     */
    private static void validateReportPeriodTarget(IntentModel model, ReportIntent report, List<String> issues) {
        ReportPeriodIntent period = report.getPeriod();
        EntityIntent source = reportSource(model, report);
        if (period == null || source == null || period.getTarget() == null || period.getTarget()
                                                                                    .isBlank()) {
            return;
        }
        String target = period.getTarget()
                              .trim();
        if (relationByName(source, target) != null) {
            return; // reported by the expanded parameters
        }
        FieldIntent field = reportPathField(model, source, "report [" + report.getName() + "] period", target, new ArrayList<>());
        if (field != null && !"date".equals(fieldType(field)) && !"timestamp".equals(fieldType(field))) {
            issues.add("report [" + report.getName() + "] period target [" + target + "] is a [" + field.getType()
                    + "] field - a period filters a date or timestamp");
        }
    }

    /**
     * A parameter's {@code initial} that names a day (dirigible #8506): a date parameter's initial is a
     * fixed ISO date ({@code 2026-01-01}) or one relative moment - {@code CURRENT_DATE},
     * {@code START_OF_YEAR}/{@code _QUARTER}/{@code _MONTH}, each optionally with signed ISO-8601 date
     * periods ({@code CURRENT_DATE-P30D}, {@code START_OF_MONTH+P1M-P1D}) - checked by the same
     * {@link ReportMoments#problems} a {@code filter:} moment is. A moment is resolved by the generated
     * repository on every request, so the window moves with the calendar without a regen. A moment on a
     * parameter that does not filter a date is refused: it names a day, not a number or a text.
     */
    private static void validateReportParameterInitial(ReportParameterIntent parameter, String subject, String kind, List<String> issues) {
        String initial = parameter.getInitial() == null ? null
                : parameter.getInitial()
                           .trim();
        if (initial == null || initial.isEmpty()) {
            return;
        }
        boolean dated = "date".equals(kind) || "timestamp".equals(kind);
        String upper = initial.toUpperCase(Locale.ROOT);
        boolean momentLike = upper.startsWith("CURRENT_DATE") || upper.startsWith("START_OF_");
        if (momentLike) {
            if (kind != null && !dated) {
                issues.add(subject + " has the moment initial [" + initial + "] but filters a [" + kind
                        + "] field - a moment names a day, so only a date or timestamp parameter takes one");
                return;
            }
            List<String> problems = ReportMoments.problems(initial);
            for (String problem : problems) {
                issues.add(subject + " initial " + problem);
            }
            if (problems.isEmpty() && !ReportMoments.isMoment(initial)) {
                issues.add(subject + " initial [" + initial + "] must be one moment - CURRENT_DATE or START_OF_YEAR / START_OF_QUARTER /"
                        + " START_OF_MONTH, optionally followed by signed date periods such as -P30D or +P1M-P1D");
            }
            return;
        }
        if (dated) {
            try {
                java.time.LocalDate.parse(initial);
            } catch (java.time.format.DateTimeParseException notADate) {
                issues.add(subject + " has initial [" + initial + "], which is neither a date (yyyy-MM-dd) nor a relative moment such as"
                        + " CURRENT_DATE-P30D, START_OF_MONTH or START_OF_YEAR");
            }
        }
    }

    /**
     * The parameter target's field family, or null when the target does not resolve to a field of this
     * model (a cross-model hop, or an issue already reported).
     */
    private static String validateReportParameterTarget(IntentModel model, EntityIntent source, ReportParameterIntent parameter,
            String subject, String declared, List<String> issues) {
        String target = parameter.getNormalizedTarget();
        if (target == null) {
            issues.add(subject + " has no target field to filter");
            return null;
        }
        if (source == null) {
            return null; // an unknown source is reported separately
        }
        if (relationByName(source, target) != null) {
            issues.add(subject + " targets the relation [" + target
                    + "] - a parameter filters a field, so name one of it (<relation>.<field>) or filter by the related column on the report itself");
            return null;
        }
        FieldIntent field = reportPathField(model, source, subject, target, issues);
        if (field == null) {
            return null;
        }
        String family = REPORT_PARAMETER_FAMILIES.get(fieldType(field));
        if (family == null) {
            issues.add(subject + " filters [" + target + "], a [" + field.getType()
                    + "] field - a parameter binds a date, timestamp, number or string");
            return null;
        }
        if (declared != null && !declared.equals(family)) {
            issues.add(subject + " declares type [" + declared + "] but [" + target + "] is a [" + field.getType() + "] field");
        }
        return family;
    }

    /** The field types an aging report's open amount may sum. */
    private static final Set<String> AGING_AMOUNT_TYPES = Set.of("integer", "int", "long", "decimal", "double");

    /**
     * A report's {@code aging:} block (dirigible #7888) - open documents bucketed by days past due as
     * of a report date. The {@code due} (and optional document {@code date}) field must be a
     * {@code date}/{@code timestamp}, the {@code amount} a sum and difference of numeric fields, the
     * {@code buckets} ascending positive day counts, and the as-of parameter a free plain identifier:
     * the report declares it on its own behalf, so an authored parameter of the same name would bind
     * twice. A ledger kind computes its own fixed columns and cannot be aged.
     */
    private static void validateAgingReport(IntentModel model, ReportIntent report, List<String> issues) {
        ReportAgingIntent aging = report.getAging();
        if (aging == null) {
            return;
        }
        String subject = "report [" + report.getName() + "] aging";
        if (report.isLedgerKind()) {
            issues.add(subject + " cannot be combined with kind [" + report.getKind()
                                                                           .trim()
                    + "] - an aging report sums open documents, a ledger kind computes its own columns");
        }
        if (report.isUnion()) {
            // The members map their own due, amount and document date onto the union's columns (#7946).
            if (!isBlank(aging.getDue()) || !isBlank(aging.getAmount()) || !isBlank(aging.getDate())) {
                issues.add(subject + " over a union reads each member's due, amount and date - declare them on the members, not here");
            }
            if (!ReportUnion.declares(report, ReportUnionMemberIntent::getDue)) {
                issues.add(subject + " needs every union member to map its due date (due:)");
            }
        } else {
            validateAgingInputs(model, report, aging, subject, issues);
        }
        validateAgingBuckets(report, aging, subject, issues);
    }

    /** The {@code due}, {@code date} and {@code amount} of a single-source aging block. */
    private static void validateAgingInputs(IntentModel model, ReportIntent report, ReportAgingIntent aging, String subject,
            List<String> issues) {
        EntityIntent source = reportSource(model, report);
        if (aging.getDue() == null || aging.getDue()
                                           .isBlank()) {
            issues.add(subject + " has no due field - name the date the document falls due on");
        } else if (source != null) {
            validateAgingDate(model, source, subject + " due", aging.getDue()
                                                                    .trim(),
                    issues);
        }
        if (aging.getDate() != null && !aging.getDate()
                                             .isBlank()
                && source != null) {
            validateAgingDate(model, source, subject + " date", aging.getDate()
                                                                     .trim(),
                    issues);
        }
        List<ReportAgingIntent.AmountTerm> terms = aging.getAmountTerms();
        if (aging.getAmount() == null || aging.getAmount()
                                              .isBlank()) {
            issues.add(subject + " has no amount - name the document's open amount, e.g. \"total - paid\"");
        } else if (terms == null) {
            issues.add(subject + " amount [" + aging.getAmount()
                    + "] must be a numeric field or numeric fields joined by + and - (e.g. \"total - paid\")");
        } else if (source != null) {
            for (ReportAgingIntent.AmountTerm term : terms) {
                FieldIntent field = reportPathField(model, source, subject + " amount", term.path(), issues);
                if (field != null && !AGING_AMOUNT_TYPES.contains(fieldType(field))) {
                    issues.add(subject + " amount sums [" + term.path() + "], a [" + field.getType() + "] field - it must be numeric");
                }
            }
        }
    }

    /** The bucket thresholds and the as-of parameter of an aging block. */
    private static void validateAgingBuckets(ReportIntent report, ReportAgingIntent aging, String subject, List<String> issues) {
        if (aging.getBuckets()
                 .contains(null)) {
            issues.add(subject + " buckets must be whole day counts");
        }
        List<Integer> thresholds = aging.getThresholds();
        if (thresholds.isEmpty()) {
            issues.add(subject + " needs at least one bucket threshold in days, e.g. buckets: [30, 60, 90]");
        }
        int previous = 0;
        for (Integer threshold : thresholds) {
            if (threshold <= 0) {
                issues.add(subject + " buckets must be positive day counts - got [" + threshold + "]");
            } else if (threshold <= previous) {
                issues.add(subject + " buckets must ascend - got [" + threshold + "] after [" + previous + "]");
            } else {
                previous = threshold;
            }
        }
        String asOf = aging.getAsOfName();
        if (!REPORT_PARAMETER_NAME.matcher(asOf)
                                  .matches()
                || SourceVersion.isKeyword(asOf) || RESERVED_REPORT_PARAMETERS.contains(asOf)) {
            issues.add(subject + " asOf [" + asOf + "] must name the as-of parameter as a plain identifier that is not reserved");
        }
        for (ReportParameterIntent parameter : report.getParameters()) {
            if (parameter.getName() != null && asOf.equals(parameter.getName()
                                                                    .trim())) {
                issues.add(subject + " declares the as-of parameter [" + asOf
                        + "] on its own behalf - remove the parameter of the same name from parameters:");
            }
        }
    }

    /** An aging date: an own {@code date}/{@code timestamp} of the source, or a one-hop relation's. */
    private static void validateAgingDate(IntentModel model, EntityIntent source, String subject, String path, List<String> issues) {
        FieldIntent field = reportPathField(model, source, subject, path, issues);
        if (field == null) {
            return;
        }
        String type = fieldType(field);
        if (!"date".equals(type) && !"timestamp".equals(type)) {
            issues.add(subject + " [" + path + "] must be a date/timestamp field - got [" + field.getType() + "]");
        }
    }

    /**
     * {@code kind: balance} - the accounting balance report. Requires {@code date} (the window field),
     * {@code debit} and {@code credit} (the summed amounts) and at least one dimension; forbids ad-hoc
     * {@code measures} because the six opening / period / closing totals ARE the measures.
     */
    private static void validateBalanceReport(IntentModel model, ReportIntent report, List<String> issues) {
        boolean balanceInputs =
                report.getDate() != null || report.getDebit() != null || report.getCredit() != null || report.getCorrespondence() != null;
        boolean statementInputs = report.getAccount() != null || report.getCashAccounts() != null || !report.getLines()
                                                                                                            .isEmpty();
        boolean ledgerColumns = report.getColumns()
                                      .stream()
                                      .anyMatch(column -> column != null && !column.isBlank());
        if (report.getKind() == null || report.getKind()
                                              .isBlank()) {
            if (balanceInputs) {
                issues.add("report [" + report.getName()
                        + "] declares date/debit/credit/correspondence but is not kind: balance, statement or ledger");
            }
            if (statementInputs) {
                issues.add("report [" + report.getName() + "] declares account/lines/cashAccounts but is not kind: statement or ledger");
            }
            if (ledgerColumns) {
                issues.add("report [" + report.getName() + "] declares columns but is not kind: ledger");
            }
            return;
        }
        if (!report.isLedgerKind()) {
            issues.add("report [" + report.getName() + "] has unknown kind [" + report.getKind()
                    + "] - expected balance, statement or ledger");
            return;
        }
        if (ledgerColumns && !report.isLedger()) {
            issues.add("report [" + report.getName() + "] declares columns - those are the per-line columns of kind: ledger");
        }
        if (report.isLedger()) {
            validateLedgerReport(model, report, issues);
            return;
        }
        String prefix = (report.isStatement() ? "statement" : "balance") + " report [" + report.getName() + "]";
        if (!report.getMeasures()
                   .isEmpty()) {
            issues.add(prefix + " must not declare measures - it computes the opening/period/closing debit and credit totals");
        }
        if (report.isStatement()) {
            // A statement's output rows are its lines; a dimension would multiply every line by the
            // dimension's values and the line codes would stop being unique - which is the one thing a
            // statement guarantees.
            if (report.getDimensions()
                      .stream()
                      .anyMatch(d -> d != null && !d.isBlank())) {
                issues.add(prefix + " must not declare dimensions - its rows are the declared lines");
            }
            if (report.getCorrespondence() != null) {
                // Correspondence buckets one account's turnover by the accounts it faced; a statement has
                // no account axis to bucket - its rows are the declared lines.
                issues.add(prefix + " must not declare correspondence - the general ledger axis belongs to kind: balance");
            }
        } else {
            if (report.getDimensions()
                      .stream()
                      .noneMatch(d -> d != null && !d.isBlank())) {
                issues.add(prefix + " needs at least one dimension to balance by");
            }
            if (statementInputs) {
                issues.add(prefix + " declares account/lines/cashAccounts - those belong to kind: statement");
            }
        }
        EntityIntent source = null;
        for (EntityIntent entity : model.getEntities()) {
            if (entity.getName() != null && entity.getName()
                                                  .equals(report.getSource())) {
                source = entity;
            }
        }
        if (source == null) {
            return; // the missing/unknown source is already reported
        }
        validateBalanceDate(model, source, report, issues, prefix);
        if (!report.isStatement()) {
            validateBalanceCorrespondence(model, source, report, issues, prefix);
        }
        requireNumericBalanceField(source, report.getDebit(), "debit", issues, prefix);
        requireNumericBalanceField(source, report.getCredit(), "credit", issues, prefix);
        if (report.isStatement()) {
            validateStatementAccount(model, source, report, issues, prefix);
            validateStatementLines(report, issues, prefix);
            validateStatementCashBasis(source, report, issues, prefix);
        }
    }

    /**
     * {@code kind: ledger} - the account analysis: the posted lines of ONE account in date order with a
     * running balance. Its rows are the lines themselves, so it takes neither dimensions nor measures
     * nor statement lines; it needs the balance report's {@code date}/{@code debit}/{@code credit}, an
     * {@code account} naming the to-one relation the lines are selected by, and a primary key on the
     * source - the running balance accumulates in date, entry and LINE order, and without a unique last
     * key two lines of one entry would share a running total. {@code columns} resolve like a dimension.
     */
    private static void validateLedgerReport(IntentModel model, ReportIntent report, List<String> issues) {
        String prefix = "ledger report [" + report.getName() + "]";
        if (!report.getMeasures()
                   .isEmpty()) {
            issues.add(prefix + " must not declare measures - its rows are the account's lines, with debit, credit and running balance");
        }
        if (report.getDimensions()
                  .stream()
                  .anyMatch(d -> d != null && !d.isBlank())) {
            issues.add(
                    prefix + " must not declare dimensions - its rows are the account's lines; name the per-line columns under columns:");
        }
        if (report.getCashAccounts() != null || !report.getLines()
                                                       .isEmpty()) {
            issues.add(prefix + " declares lines/cashAccounts - those belong to kind: statement");
        }
        if (report.getWidget() != null || (report.getChart() != null && !report.getChart()
                                                                               .isBlank())) {
            // Both read the rows as aggregated groups; a ledger's rows are one account's lines framed by
            // its opening and closing balance, which no tile or chart series can stand for.
            issues.add(prefix + " must not declare widget/chart - its rows are the account's lines, not aggregated groups");
        }
        EntityIntent source = reportSource(model, report);
        if (source == null) {
            return; // the missing/unknown source is already reported
        }
        validateBalanceDate(model, source, report, issues, prefix);
        validateBalanceCorrespondence(model, source, report, issues, prefix);
        requireNumericBalanceField(source, report.getDebit(), "debit", issues, prefix);
        requireNumericBalanceField(source, report.getCredit(), "credit", issues, prefix);
        if (source.getFields()
                  .stream()
                  .noneMatch(FieldIntent::isPrimaryKey)) {
            issues.add(prefix + " needs a primaryKey on [" + source.getName()
                    + "] - the running balance accumulates line by line in key order");
        }
        String account = report.getAccount();
        if (account == null || account.isBlank()) {
            issues.add(prefix + " needs account: the to-one relation of [" + source.getName() + "] to the account whose lines it lists");
        } else if (toOneRelation(source, account.trim()) == null) {
            issues.add(prefix + " account [" + account.trim() + "] is not a to-one relation of [" + source.getName()
                    + "] - name the relation to the account (e.g. account: Account), not one of its fields");
        }
        for (String column : report.getColumns()) {
            if (column == null || column.isBlank()) {
                continue;
            }
            String path = column.trim();
            if (path.indexOf('.') < 0 && toOneRelation(source, path) != null) {
                continue; // a bare to-one relation shows the related row's label
            }
            reportPathField(model, source, prefix + " column [" + path + "]", path, issues);
        }
    }

    /**
     * {@code cashAccounts} - the cash basis of a statement, the direct-method cash-flow statement. Its
     * lines read the cash each counter-account's postings carried, which is a fact about the ENTRY the
     * posting belongs to, so the source must reach that entry: the first hop of {@code date}, as for a
     * balance report's correspondence. The selector is the line selectors' own grammar, and every leaf
     * line takes a {@code period} measure - an opening or a closing cash flow does not exist, and
     * accepting one would render a figure nobody can reconcile.
     */
    private static void validateStatementCashBasis(EntityIntent source, ReportIntent report, List<String> issues, String prefix) {
        String cashAccounts = report.getCashAccounts();
        if (cashAccounts == null) {
            return;
        }
        if (cashAccounts.isBlank()) {
            issues.add(
                    prefix + " cashAccounts is empty - name the cash accounts the cash-flow statement reads, e.g. cashAccounts: \"50*\"");
            return;
        }
        StatementSupport.selector(cashAccounts, issues, prefix + " cashAccounts:");
        String date = report.getDate() == null ? ""
                : report.getDate()
                        .trim();
        int dot = date.indexOf('.');
        if (dot <= 0 || toOneRelation(source, date.substring(0, dot)) == null) {
            issues.add(prefix + " cashAccounts needs the entry its lines share, which is the first hop of date - so date ["
                    + report.getDate() + "] must be a <relation>.<field> path over a to-one relation of [" + source.getName()
                    + "] to its journal entry / voucher");
        }
        for (StatementLineIntent line : report.getLines()) {
            StatementSupport.Measure measure = line.isLeaf() ? StatementSupport.measure(line.getMeasure()) : null;
            if (measure != null && !measure.isPeriod()) {
                issues.add(prefix + " line [" + line.getCode() + "] takes [" + measure.authored()
                        + "], but a cash-basis statement reads movements within the window - expected one of "
                        + StatementSupport.periodMeasureNames());
            }
        }
    }

    /**
     * A statement's {@code account} must resolve to a {@code string} field - directly on the source or
     * through a one-hop to-one {@code relation.field} path, exactly like the balance {@code date}. It
     * is the code the line selectors match with, so a numeric or date field cannot carry it, and a
     * cross-model target is checked at generation like every cross-model reference.
     */
    /**
     * {@code correspondence} - the general ledger's "in correspondence with" axis. The bucket is read
     * off a SIBLING line of the same document, so two things have to hold that a plain dimension never
     * needs: the source must reach its document (the first hop of {@code date}, which is where the
     * sibling grouping key comes from) and it must have a primary key (a line does not correspond with
     * itself, and self-exclusion is by key). The path itself resolves against the source entity - the
     * sibling is another row of it - so it is checked exactly like a dimension.
     */
    private static void validateBalanceCorrespondence(IntentModel model, EntityIntent source, ReportIntent report, List<String> issues,
            String prefix) {
        String reference = report.getCorrespondence();
        if (reference == null) {
            return;
        }
        if (reference.isBlank()) {
            issues.add(prefix + " correspondence is empty - name the path bucketing the counter-side lines,"
                    + " e.g. correspondence: Account.number");
            return;
        }
        reference = reference.trim();
        String date = report.getDate() == null ? ""
                : report.getDate()
                        .trim();
        int dateDot = date.indexOf('.');
        if (dateDot <= 0 || toOneRelation(source, date.substring(0, dateDot)) == null) {
            issues.add(prefix + " correspondence needs the document its lines share, which is the first hop of date - so date ["
                    + report.getDate() + "] must be a <relation>.<field> path over a to-one relation of [" + source.getName()
                    + "] to its journal entry / voucher");
        }
        if (source.getFields()
                  .stream()
                  .noneMatch(FieldIntent::isPrimaryKey)) {
            issues.add(prefix + " correspondence needs a primaryKey on [" + source.getName()
                    + "] - a line is excluded from its own correspondent bucket by key");
        }
        int dot = reference.indexOf('.');
        if (dot > 0) {
            String relationName = reference.substring(0, dot);
            RelationIntent relation = toOneRelation(source, relationName);
            if (relation == null) {
                issues.add(
                        prefix + " correspondence [" + reference + "] does not start with a to-one relation of [" + source.getName() + "]");
                return;
            }
            if (relation.isCrossModel()) {
                return; // like every cross-model reference, resolved at generation
            }
            EntityIntent target = entityByName(model, relation.getTo());
            if (target != null && fieldByName(target, reference.substring(dot + 1)) == null) {
                issues.add(prefix + " correspondence [" + reference + "] does not resolve to a field of [" + relation.getTo() + "]");
            }
            return;
        }
        if (fieldByName(source, reference) == null && toOneRelation(source, reference) == null) {
            issues.add(
                    prefix + " correspondence [" + reference + "] is neither a field nor a to-one relation of [" + source.getName() + "]");
        }
    }

    private static void validateStatementAccount(IntentModel model, EntityIntent source, ReportIntent report, List<String> issues,
            String prefix) {
        String reference = report.getAccount();
        if (reference == null || reference.isBlank()) {
            issues.add(prefix + " needs account: the account-code field the lines select on");
            return;
        }
        reference = reference.trim();
        FieldIntent field;
        int dot = reference.indexOf('.');
        if (dot > 0) {
            RelationIntent relation = toOneRelation(source, reference.substring(0, dot));
            if (relation == null) {
                issues.add(prefix + " account [" + reference + "] does not start with a to-one relation of [" + source.getName() + "]");
                return;
            }
            if (relation.isCrossModel()) {
                return;
            }
            EntityIntent target = null;
            for (EntityIntent entity : model.getEntities()) {
                if (entity.getName() != null && entity.getName()
                                                      .equals(relation.getTo())) {
                    target = entity;
                }
            }
            field = target == null ? null : fieldByName(target, reference.substring(dot + 1));
        } else {
            field = fieldByName(source, reference);
        }
        if (field == null) {
            issues.add(prefix + " account [" + reference + "] does not resolve to a field");
        } else if (!"string".equalsIgnoreCase(field.getType() == null ? "" : field.getType())) {
            issues.add(prefix + " account [" + reference + "] must be a string field holding the account code (found [" + field.getType()
                    + "])");
        }
    }

    /**
     * The statement's lines: every line is either a leaf reading the ledger ({@code accounts} +
     * {@code measure}) or arithmetic over other lines ({@code sum} / {@code less}), never both and
     * never neither. Line codes are unique, every referenced code exists, and the reference graph is
     * acyclic - a cycle would flatten forever in the generator, and a code that resolves to nothing
     * would render a line reading zero with nothing to say why.
     */
    private static void validateStatementLines(ReportIntent report, List<String> issues, String prefix) {
        List<StatementLineIntent> lines = report.getLines();
        if (lines.isEmpty()) {
            issues.add(prefix + " needs lines: the statement's fixed line structure");
            return;
        }
        Map<String, StatementLineIntent> byCode = new LinkedHashMap<>();
        for (StatementLineIntent line : lines) {
            String code = line.getCode() == null ? null
                    : line.getCode()
                          .trim();
            if (code == null || code.isEmpty()) {
                issues.add(prefix + " has a line without a code");
                continue;
            }
            String linePrefix = prefix + " line [" + code + "]";
            if (byCode.put(code, line) != null) {
                issues.add(prefix + " declares the line code [" + code + "] twice");
            }
            if (!statementLiteral(code)) {
                issues.add(linePrefix + " has a code carrying a quote or a control character - a line code is rendered"
                        + " into the statement query as a literal");
            }
            if (line.getLabel() == null || line.getLabel()
                                               .isBlank()) {
                issues.add(linePrefix + " has no label");
            } else if (!statementLiteral(line.getLabel())) {
                issues.add(linePrefix + " has a label carrying a control character");
            }
            if (line.isLeaf() && line.isComputed()) {
                issues.add(linePrefix + " both selects accounts and sums other lines - a line does one or the other,"
                        + " else the same amount is counted twice");
                continue;
            }
            if (line.isLeaf()) {
                StatementSupport.selector(line.getAccounts(), issues, linePrefix);
                if (line.getMeasure() == null || line.getMeasure()
                                                     .isBlank()) {
                    issues.add(linePrefix + " needs measure: which balance of the selected accounts the line takes - one of "
                            + StatementSupport.measureNames());
                } else if (StatementSupport.measure(line.getMeasure()) == null) {
                    issues.add(linePrefix + " has unknown measure [" + line.getMeasure()
                                                                           .trim()
                            + "] - expected one of " + StatementSupport.measureNames());
                }
            } else if (line.isComputed()) {
                if (line.getMeasure() != null && !line.getMeasure()
                                                      .isBlank()) {
                    issues.add(linePrefix + " is computed from other lines and cannot declare a measure -"
                            + " each referenced line carries its own");
                }
            } else {
                issues.add(linePrefix + " neither selects accounts (accounts + measure) nor sums other lines (sum / less)");
            }
        }
        validateStatementReferences(byCode, issues, prefix);
    }

    /**
     * Every {@code sum}/{@code less} code names a declared line, and the graph they form is acyclic.
     */
    private static void validateStatementReferences(Map<String, StatementLineIntent> byCode, List<String> issues, String prefix) {
        for (Map.Entry<String, StatementLineIntent> entry : byCode.entrySet()) {
            String linePrefix = prefix + " line [" + entry.getKey() + "]";
            for (String reference : statementReferences(entry.getValue())) {
                if (reference.equals(entry.getKey())) {
                    issues.add(linePrefix + " references itself");
                } else if (!byCode.containsKey(reference)) {
                    issues.add(linePrefix + " references the line [" + reference + "], which the statement does not declare");
                }
            }
        }
        for (String code : byCode.keySet()) {
            List<String> path = new ArrayList<>();
            if (statementCycle(code, byCode, new HashSet<>(), path)) {
                issues.add(prefix + " has a cycle in its line arithmetic: " + String.join(" -> ", path));
                return; // one cycle report is enough - every line on it would repeat the same message
            }
        }
    }

    /** The codes a line references, in the authored order, ignoring blanks. */
    private static List<String> statementReferences(StatementLineIntent line) {
        List<String> references = new ArrayList<>();
        for (String reference : line.getSum()) {
            if (!isBlank(reference)) {
                references.add(reference.trim());
            }
        }
        for (String reference : line.getLess()) {
            if (!isBlank(reference)) {
                references.add(reference.trim());
            }
        }
        return references;
    }

    /** Depth-first cycle search over the line references, recording the offending path. */
    private static boolean statementCycle(String code, Map<String, StatementLineIntent> byCode, Set<String> onPath, List<String> path) {
        if (!onPath.add(code)) {
            path.add(code);
            return true;
        }
        path.add(code);
        StatementLineIntent line = byCode.get(code);
        if (line != null) {
            for (String reference : statementReferences(line)) {
                if (byCode.containsKey(reference) && statementCycle(reference, byCode, onPath, path)) {
                    return true;
                }
            }
        }
        onPath.remove(code);
        path.remove(path.size() - 1);
        return false;
    }

    /**
     * Whether a value may be rendered into the statement query as a SQL string literal. Quotes and
     * control characters are refused rather than escaped: a line code and a label are authored
     * captions, and refusing them here keeps the generator's literal rendering trivially correct.
     */
    private static boolean statementLiteral(String value) {
        for (int i = 0; i < value.length(); i++) {
            char character = value.charAt(i);
            if (character == '\'' || character == '\\' || Character.isISOControl(character)) {
                return false;
            }
        }
        return true;
    }

    /**
     * The balance {@code date} must resolve to a {@code date}-typed field - directly on the source or
     * through a one-hop to-one {@code relation.field} path (a cross-model target is checked at
     * generation, like every cross-model reference). A {@code timestamp} is rejected deliberately: the
     * window parameters are dates, and comparing a timestamp against the {@code toDate} midnight would
     * silently exclude that day's intra-day entries.
     */
    private static void validateBalanceDate(IntentModel model, EntityIntent source, ReportIntent report, List<String> issues,
            String prefix) {
        String reference = report.getDate();
        if (reference == null || reference.isBlank()) {
            issues.add(prefix + " needs date: the date field driving the period window");
            return;
        }
        reference = reference.trim();
        FieldIntent field;
        int dot = reference.indexOf('.');
        if (dot > 0) {
            RelationIntent relation = toOneRelation(source, reference.substring(0, dot));
            if (relation == null) {
                issues.add(prefix + " date [" + reference + "] does not start with a to-one relation of [" + source.getName() + "]");
                return;
            }
            if (relation.isCrossModel()) {
                return;
            }
            EntityIntent target = null;
            for (EntityIntent entity : model.getEntities()) {
                if (entity.getName() != null && entity.getName()
                                                      .equals(relation.getTo())) {
                    target = entity;
                }
            }
            field = target == null ? null : fieldByName(target, reference.substring(dot + 1));
        } else {
            field = fieldByName(source, reference);
        }
        if (field == null) {
            issues.add(prefix + " date [" + reference + "] does not resolve to a field");
        } else if (!"date".equalsIgnoreCase(field.getType() == null ? "" : field.getType())) {
            issues.add(prefix + " date [" + reference + "] must be a date field (found [" + field.getType() + "])");
        }
    }

    /** The balance {@code debit}/{@code credit} must be a numeric field of the source entity itself. */
    private static void requireNumericBalanceField(EntityIntent source, String value, String role, List<String> issues, String prefix) {
        if (value == null || value.isBlank()) {
            issues.add(prefix + " needs " + role + ": the numeric field holding the " + role + " amount");
            return;
        }
        FieldIntent field = fieldByName(source, value.trim());
        if (field == null) {
            issues.add(prefix + " " + role + " [" + value + "] is not a field of [" + source.getName() + "]");
        } else if (!NUMERIC_TYPES.contains(field.getType())) {
            issues.add(prefix + " " + role + " [" + value + "] must be numeric (found [" + field.getType() + "])");
        }
    }

    /** Chart types a report page can render (Chart.js). */
    private static final Set<String> REPORT_CHART_KINDS = Set.of("bar", "line", "pie", "doughnut", "polarArea", "radar");
    private static final Set<String> WIDGET_KINDS = Set.of("count", "value", "list", "chart");
    private static final Set<String> CUSTOM_WIDGET_KINDS = Set.of("kpi", "page");

    /**
     * Top-level {@code widgets:} — custom dashboard widgets: {@code kind: kpi} fetches {@code {value,
     * description?}} from the developer's REST endpoint, {@code kind: page} embeds the developer's HTML
     * page. The URL is the developer's own contract (typically code under {@code custom/}), so only its
     * shape is checked: same-origin (an absolute or relative path, no scheme/host) to keep the
     * dashboard's fetch/iframe inside the application.
     */
    private static void validateWidgets(IntentModel model, List<String> issues) {
        Set<String> widgetNames = new HashSet<>();
        for (CustomWidgetIntent widget : model.getWidgets()) {
            if (widget.getName() == null || widget.getName()
                                                  .isBlank()) {
                issues.add("widget has no name");
                continue;
            }
            String prefix = "widget [" + widget.getName() + "]";
            if (!widgetNames.add(widget.getName())) {
                issues.add("duplicate widget [" + widget.getName() + "]");
            }
            String kind = widget.getKind() == null ? "kpi"
                    : widget.getKind()
                            .trim();
            if (!CUSTOM_WIDGET_KINDS.contains(kind)) {
                issues.add(prefix + " has unknown kind [" + widget.getKind() + "] - expected one of " + CUSTOM_WIDGET_KINDS);
            }
            String url = widget.getUrl();
            if (url == null || url.isBlank()) {
                issues.add(prefix + " has no url");
            } else if (url.contains("://") || url.startsWith("//")) {
                issues.add(prefix + " url must be a same-origin path (no scheme/host): [" + url + "]");
            }
            validateWidgetPlacement(prefix, "page".equals(kind), widget.getSize(), widget.getSection(), issues);
        }
    }

    /**
     * The placement keys a dashboard tile carries, on a report {@code widget:} and on a custom
     * {@code widgets:} entry alike: {@code size} is one of {@link WidgetIntent#SIZES}, {@code section}
     * a non-blank name. A blank {@code section} is refused because it would read as "no section" and
     * silently keep the tile off the dashboard.
     */
    private static void validateWidgetPlacement(String prefix, boolean sizable, String size, String section, List<String> issues) {
        if (size != null && !sizable) {
            issues.add(
                    prefix + " declares `size`, which applies to list, chart and page widgets - a number tile fills its share of the row");
        }
        if (size != null && !WidgetIntent.SIZES.contains(size.trim())) {
            issues.add(prefix + " has unknown size [" + size + "] - expected one of " + new java.util.TreeSet<>(WidgetIntent.SIZES));
        }
        if (section != null && section.isBlank()) {
            issues.add(prefix + " has a blank section - name the dashboard section it belongs to, or drop the key");
        }
    }

    /**
     * A report {@code widget:} block turns the report into a dashboard tile. {@code kind: count}
     * (default) shows the report's record count - the {@code count(*)} measure summed over the rows
     * when the report aggregates, which it must then declare; {@code kind: value} shows one aggregate
     * cell - {@code value} names a declared measure and {@code at} pins declared dimensions to a token
     * ({@code now}) or a literal; {@code kind: list} shows the report's first {@code limit} rows;
     * {@code kind: chart} shows the report's chart, so the report must declare {@code chart:}.
     * Alias/type resolution happens in the report generator (same leniency as report filters).
     */
    private static void validateReportWidget(ReportIntent report, List<String> issues) {
        WidgetIntent widget = report.getWidget();
        String prefix = "report [" + report.getName() + "] widget";
        String kind = widget.getKind() == null ? (widget.getValue() != null ? "value" : "count")
                : widget.getKind()
                        .trim();
        if (!WIDGET_KINDS.contains(kind)) {
            issues.add(prefix + " has unknown kind [" + widget.getKind() + "] - expected one of " + WIDGET_KINDS);
            return;
        }
        validateWidgetPlacement(prefix, !"count".equals(kind) && !"value".equals(kind), widget.getSize(), widget.getSection(), issues);
        if ("chart".equals(kind)) {
            if (report.getChart() == null || report.getChart()
                                                   .isBlank()) {
                issues.add(prefix + " of kind [chart] needs the report to declare `chart:` - there is no chart to show");
            }
            if (!widget.getAt()
                       .isEmpty()) {
                issues.add(prefix + " of kind [chart] must not declare `at` - it applies to kind [value] only");
            }
        }
        if ("value".equals(kind)) {
            if (widget.getValue() == null || widget.getValue()
                                                   .isBlank()) {
                issues.add(prefix + " of kind [value] requires `value` naming a declared measure");
            } else if (report.getMeasures()
                             .stream()
                             .noneMatch(m -> m != null && normalizeExpression(m).equals(normalizeExpression(widget.getValue())))) {
                issues.add(prefix + " value [" + widget.getValue() + "] does not name a declared measure");
            }
        } else if (widget.getValue() != null) {
            issues.add(prefix + " of kind [" + kind + "] must not declare `value` - use kind [value]");
        }
        // An aggregating report yields one row per group, so its record count is the SUM of a
        // `count(*)` measure over those rows - never the number of rows, which is the number of groups
        // (dirigible #7102). Without such a measure the tile has nothing honest to show, so the report
        // is refused here rather than silently displaying the group count. A ledger kind is exempt: its
        // rows ARE its unit (one per account / statement line) and it declares no measures.
        if ("count".equals(kind) && report.isAggregated() && !report.isLedgerKind() && report.getCountMeasure() == null) {
            issues.add(prefix + " of kind [count] needs a `count(*)` measure to sum - the report aggregates, so counting its rows"
                    + " would show the number of groups; declare `count(*)` in `measures:` or use kind [value]");
        }
        for (Map.Entry<String, Object> pin : widget.getAt()
                                                   .entrySet()) {
            String dimension = pin.getKey();
            if (report.getDimensions()
                      .stream()
                      .noneMatch(d -> d != null && normalizeExpression(d).equals(normalizeExpression(dimension)))) {
                issues.add(prefix + " pins unknown dimension [" + dimension + "]");
            }
            Object value = pin.getValue();
            if (!(value instanceof String || value instanceof Number || value instanceof Boolean)) {
                issues.add(prefix + " pin [" + dimension + "] must be a scalar token or literal");
            }
        }
        if (widget.getLimit() != null) {
            if (!"list".equals(kind)) {
                issues.add(prefix + " of kind [" + kind + "] must not declare `limit` - it applies to kind [list] only");
            } else if (widget.getLimit() < 1) {
                issues.add(prefix + " limit must be a positive number");
            }
        }
        // The dashboard runs the tile's report with no parameter of its own, so the report binds each
        // parameter's declared initial (#8749). A parameter without one - an authored one, or a period
        // whose default is custom - would leave the tile's value to whatever an empty input means, so
        // the tile must say what it runs with. Runs after the period expansion, so the period's
        // from/to pair is among the parameters here.
        // A chart tile embeds the report's own page, which shows its parameter inputs and runs the
        // report itself, so it has no such constraint.
        for (ReportParameterIntent parameter : "chart".equals(kind) ? List.<ReportParameterIntent>of() : report.getParameters()) {
            if (parameter.getName() != null && (parameter.getInitial() == null || parameter.getInitial()
                                                                                           .isBlank())) {
                issues.add(prefix + " runs the report on the dashboard without its parameters, but parameter [" + parameter.getName()
                                                                                                                           .trim()
                        + "] has no initial - declare the initial the tile runs with, a period default other than custom, or drop the widget");
            }
        }
    }

    /** Whitespace/case-insensitive compare key for measure and dimension expressions. */
    private static String normalizeExpression(String expression) {
        return expression.replaceAll("\\s+", "")
                         .toLowerCase(Locale.ROOT);
    }

    private static void validateSeeds(IntentModel model, Set<String> entityNames, List<String> issues) {
        java.util.Map<String, EntityIntent> byName = new java.util.HashMap<>();
        for (EntityIntent entity : model.getEntities()) {
            if (entity.getName() != null) {
                byName.put(entity.getName(), entity);
            }
        }
        Set<String> nomenclatures = statusNomenclatures(model);
        Set<String> seedNames = new HashSet<>();
        for (SeedIntent seed : model.getSeeds()) {
            if (seed.getName() == null || seed.getName()
                                              .isBlank()) {
                issues.add("seed has no name");
                continue;
            }
            if (!seedNames.add(seed.getName())) {
                issues.add("duplicate seed [" + seed.getName() + "]");
            }
            if (seed.getEntity() == null || seed.getEntity()
                                                .isBlank()) {
                issues.add("seed [" + seed.getName() + "] has no entity");
            } else if (!entityNames.contains(seed.getEntity())) {
                issues.add("seed [" + seed.getName() + "] targets unknown entity [" + seed.getEntity() + "]");
            }
            if (seed.isFileSeed()) {
                // The seed data lives in an authored CSV: inline rows are mutually exclusive, and the
                // file must sit in a subfolder - root-level .csv files are owned and scrubbed by the
                // intent regeneration, which would delete the authored data.
                if (!seed.getRows()
                         .isEmpty()) {
                    issues.add("seed [" + seed.getName() + "] declares both `file` and inline `rows` - use exactly one");
                }
                String file = seed.getFile()
                                  .trim();
                if (file.startsWith("/") || file.contains("..")) {
                    issues.add("seed [" + seed.getName() + "] file [" + file + "] must be a project-relative path");
                } else if (!file.contains("/")) {
                    issues.add("seed [" + seed.getName() + "] file [" + file + "] must live in a subfolder (e.g. data/" + file
                            + ") - root-level .csv files are owned and scrubbed by the intent regeneration");
                }
            } else if (seed.getRows()
                           .isEmpty()) {
                issues.add("seed [" + seed.getName() + "] has no rows");
            }
            if (seed.isLanguageSeed()) {
                validateLanguageSeed(seed, byName.get(seed.getEntity()), issues);
            } else {
                validateSeedStages(seed, byName.get(seed.getEntity()), nomenclatures, issues);
                validateSeedVariants(seed, byName.get(seed.getEntity()), nomenclatures, issues);
                validateSeedRowKeys(seed, byName.get(seed.getEntity()), issues);
            }
        }
    }

    /**
     * The names of the entities this model uses as a status nomenclature - the same-model targets of a
     * {@code function: EntityStatus} relation. A cross-model status entity is excluded: its seeds live
     * in the owning model, so nothing here can classify them.
     */
    private static Set<String> statusNomenclatures(IntentModel model) {
        Set<String> nomenclatures = new HashSet<>();
        for (EntityIntent entity : model.getEntities()) {
            RelationIntent status = LifecycleStages.statusRelation(entity);
            if (status != null && status.getTo() != null && !status.isCrossModel()) {
                nomenclatures.add(status.getTo());
            }
        }
        return nomenclatures;
    }

    /**
     * A seed row's optional {@code stage:} marker classifies what that status MEANS to the lifecycle
     * ({@code draft} / {@code live} / {@code cancelled} / {@code void}) so consumers - chiefly a
     * report's {@code scope} - stop expressing "economically live" as a hand-written predicate over
     * positional seed ids. It is metadata, never a column, so it must carry the row's {@code id} (what
     * it classifies) and stay inside the vocabulary. A status nomenclature that declares its OWN
     * {@code stage} property collides with the marker and is rejected: the row key cannot be both data
     * and classification.
     */
    private static void validateSeedStages(SeedIntent seed, EntityIntent entity, Set<String> statusNomenclatures, List<String> issues) {
        String subject = "seed [" + seed.getName() + "]";
        boolean anyStage = false;
        String idField = entity == null ? "id" : seedIdField(entity);
        for (Map<String, Object> row : seed.getRows()) {
            if (!row.containsKey(LifecycleStages.STAGE_KEY)) {
                continue;
            }
            anyStage = true;
            Object raw = row.get(LifecycleStages.STAGE_KEY);
            String stage = raw == null ? ""
                    : String.valueOf(raw)
                            .trim()
                            .toLowerCase(Locale.ROOT);
            if (!LifecycleStages.STAGES.contains(stage)) {
                issues.add(
                        subject + " row declares stage [" + raw + "] - expected one of " + new java.util.TreeSet<>(LifecycleStages.STAGES));
            }
            if (row.get(idField) == null) {
                issues.add(subject + " row declares a stage but no [" + idField + "] - the stage classifies a status seed id");
            }
        }
        if (anyStage && entity != null && LifecycleStages.declaresStageProperty(entity) && statusNomenclatures.contains(entity.getName())) {
            issues.add(subject + " uses the lifecycle stage marker but entity [" + entity.getName()
                    + "] declares its own `stage` property - rename that property, the seed key cannot be both data and"
                    + " lifecycle classification");
        }
    }

    /**
     * A seed row's optional {@code variant:} marker (#8373) names the badge colour its status renders
     * with ({@code success} / {@code info} / {@code warning} / {@code destructive} / {@code neutral} /
     * {@code muted}), winning over the row's {@code stage:}. Like {@code stage} it is metadata, never a
     * column: it must carry the row's {@code id} (what it colours), stay inside the vocabulary, and sit
     * on a status nomenclature of this model - a badge colour means nothing on a seed no status
     * relation reads. An entity that declares its OWN {@code variant} property keeps the key as data: a
     * status nomenclature doing so collides with the marker and is rejected, any other entity is left
     * alone.
     */
    private static void validateSeedVariants(SeedIntent seed, EntityIntent entity, Set<String> statusNomenclatures, List<String> issues) {
        String subject = "seed [" + seed.getName() + "]";
        boolean anyVariant = seed.getRows()
                                 .stream()
                                 .anyMatch(row -> row.containsKey(LifecycleStages.VARIANT_KEY));
        if (!anyVariant || entity == null) {
            return; // the unknown entity is reported separately
        }
        boolean declared = LifecycleStages.declaresProperty(entity, LifecycleStages.VARIANT_KEY);
        if (!statusNomenclatures.contains(entity.getName())) {
            if (!declared) {
                issues.add(subject + " declares variant, but [" + entity.getName()
                        + "] is no entity's status - variant colours a status badge");
            }
            return;
        }
        if (declared) {
            issues.add(subject + " uses the badge variant marker but entity [" + entity.getName()
                    + "] declares its own `variant` property - rename that property, the seed key cannot be both data and"
                    + " badge colour");
            return;
        }
        String idField = seedIdField(entity);
        for (Map<String, Object> row : seed.getRows()) {
            if (!row.containsKey(LifecycleStages.VARIANT_KEY)) {
                continue;
            }
            Object raw = row.get(LifecycleStages.VARIANT_KEY);
            String variant = raw == null ? ""
                    : String.valueOf(raw)
                            .trim()
                            .toLowerCase(Locale.ROOT);
            if (!LifecycleStages.VARIANTS.containsKey(variant)) {
                issues.add(subject + " row declares variant [" + raw + "] - expected one of "
                        + new java.util.TreeSet<>(LifecycleStages.VARIANTS.keySet()));
            }
            if (row.get(idField) == null) {
                issues.add(subject + " row declares a variant but no [" + idField + "] - the variant colours a status seed id");
            }
        }
    }

    /**
     * A seed row's keys are the entity's own declared names: a field, a to-one relation carrying the
     * FK, or a subset relation carrying its value column. The CSV generator emits a column per declared
     * field plus one per referenced relation and reads each cell by that exact name, so a key matching
     * neither - a typo, a case slip ({@code contributionScheme} for the relation
     * {@code ContributionScheme}), a collection relation that has no column - contributes nothing. That
     * drop used to be silent, and when the missing column was a NOT NULL FK the import then skipped
     * EVERY row, leaving an empty nomenclature behind a fully green pipeline. It is an error naming the
     * key, the entity and the nearest declared name. A subset relation's value is additionally checked
     * against the normative shape (comma-separated ids) - CSVIM imports bypass the REST controller, so
     * the generated pattern guard never sees a seed.
     */
    private static void validateSeedRowKeys(SeedIntent seed, EntityIntent entity, List<String> issues) {
        if (entity == null) {
            return; // the unknown entity is reported separately
        }
        Set<String> declared = new java.util.LinkedHashSet<>();
        for (FieldIntent field : entity.getFields()) {
            if (field.getName() != null) {
                declared.add(field.getName());
            }
        }
        Set<String> subsets = new HashSet<>();
        for (RelationIntent relation : entity.getRelations()) {
            boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
            boolean subset = "subset".equals(relation.getKind());
            if (relation.getName() != null && (toOne || subset)) {
                declared.add(relation.getName());
                if (subset) {
                    subsets.add(relation.getName());
                }
            }
        }
        for (Map<String, Object> row : seed.getRows()) {
            for (String key : row.keySet()) {
                // `stage` is the lifecycle classification marker - metadata about the row, never a column;
                // `variant` is the badge colour marker (#8373) - the same kind of metadata.
                if (LifecycleStages.STAGE_KEY.equals(key) || LifecycleStages.VARIANT_KEY.equals(key)) {
                    continue;
                }
                if (!declared.contains(key)) {
                    issues.add("seed [" + seed.getName() + "] row references [" + key + "] which is not a field or a to-one relation of ["
                            + entity.getName() + "]" + UnknownKeyValidator.suggestion(key, declared));
                    continue;
                }
                Object value = row.get(key);
                if (subsets.contains(key) && value != null && !String.valueOf(value)
                                                                     .matches("\\d+(,\\d+)*")) {
                    issues.add("seed [" + seed.getName() + "] row sets the subset relation [" + key + "] to [" + value
                            + "] - the value is the selected target ids, comma-separated (e.g. \"1,3\"). Selecting by seeded name"
                            + " is not supported yet");
                }
            }
        }
    }

    /** The field name a seed row keys the entity's primary key by ({@code id} by convention). */
    private static String seedIdField(EntityIntent entity) {
        for (FieldIntent field : entity.getFields()) {
            if (field.isPrimaryKey() && field.getName() != null) {
                return field.getName();
            }
        }
        return "id";
    }

    /**
     * A data-language code - a translation seed's {@code language:} and a {@code languages:} entry: two
     * lower-case letters (ISO 639-1), the code the language table's {@code VARCHAR(2)} column stores
     * and a reader's {@code Accept-Language} is reduced to. A three-letter code passed the parser and
     * failed only when the seed was imported (#8795).
     */
    private static final java.util.regex.Pattern LANGUAGE_CODE = java.util.regex.Pattern.compile("[a-z]{2}");

    /**
     * A translation seed ({@code language: bg}) targets a multilingual entity's language table: the
     * code is a {@link #LANGUAGE_CODE}, and its rows carry only the base row's {@code id} plus
     * translatable (string/text, non-PK) fields of the entity.
     */
    private static void validateLanguageSeed(SeedIntent seed, EntityIntent entity, List<String> issues) {
        if (!LANGUAGE_CODE.matcher(seed.getLanguage())
                          .matches()) {
            issues.add("seed [" + seed.getName() + "] language [" + seed.getLanguage()
                    + "] must be a two-letter lowercase language code (e.g. bg)");
        }
        if (entity == null) {
            return; // the unknown entity is reported separately
        }
        if (!entity.isMultilingual()) {
            issues.add("seed [" + seed.getName() + "] carries translations but entity [" + entity.getName()
                    + "] is not multilingual - add `multilingual: true` to the entity");
            return;
        }
        Set<String> allowed = new HashSet<>();
        for (FieldIntent field : entity.getFields()) {
            if (field.getName() == null) {
                continue;
            }
            // A field marked `translatable: false` has no column in the language table, so a row
            // setting it would seed a column that does not exist - the CSVIM fails on the import, which
            // is a runtime symptom for something the model already says.
            if (field.isPrimaryKey() || field.hasLanguageColumn()) {
                allowed.add(field.getName());
            }
        }
        for (java.util.Map<String, Object> row : seed.getRows()) {
            for (String key : row.keySet()) {
                if (!allowed.contains(key)) {
                    issues.add("seed [" + seed.getName() + "] row references [" + key
                            + "] which is not the id or a translatable (string/text) field of [" + entity.getName() + "]"
                            + UnknownKeyValidator.suggestion(key, allowed));
                }
            }
        }
    }

    /** The shape of a check's {@code id:} - it becomes part of a translation catalog key (#7611). */
    private static final java.util.regex.Pattern CHECK_ID = java.util.regex.Pattern.compile("[A-Za-z][A-Za-z0-9_]*");

    /**
     * A check's optional {@code id:} (issue #7611): an identifier, unique within its entity, since it
     * names the check's message in the translation catalogs.
     */
    private static void validateCheckId(String subject, CheckIntent check, Set<String> seen, List<String> issues) {
        if (check.getId() == null) {
            return;
        }
        String id = check.getId()
                         .trim();
        if (!CHECK_ID.matcher(id)
                     .matches()) {
            issues.add(subject + " id [" + check.getId() + "] must be an identifier (letters, digits, underscore; a letter first)");
        } else if (!seen.add(id)) {
            issues.add(subject + " id [" + id + "] is declared by another check of the same entity - a check id names one message");
        }
    }

    private static void validateLanguages(IntentModel model, List<String> issues) {
        for (String language : model.getLanguages()) {
            if (language == null || !LANGUAGE_CODE.matcher(language)
                                                  .matches()) {
                issues.add("languages entry [" + language + "] must be a two-letter lowercase language code (e.g. en, bg)");
            }
        }
    }
}
