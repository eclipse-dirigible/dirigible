/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator.report;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BinaryOperator;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.eclipse.dirigible.components.intent.LoggedValue;
import org.eclipse.dirigible.components.intent.generator.IntentEntities;
import org.eclipse.dirigible.components.intent.generator.IntentGenerationContext;
import org.eclipse.dirigible.components.intent.generator.StatementSupport;
import org.eclipse.dirigible.components.intent.generator.edm.CrossModelSupport;
import org.eclipse.dirigible.components.intent.generator.edm.EdmIntentGenerator;
import org.eclipse.dirigible.components.intent.generator.DashboardPlacement;
import org.eclipse.dirigible.components.intent.generator.IntentNaming;
import org.eclipse.dirigible.components.intent.generator.PermissionSupport;
import org.eclipse.dirigible.components.intent.generator.ToolSupport;
import org.eclipse.dirigible.components.intent.generator.NotifySupport;
import org.eclipse.dirigible.components.intent.generator.print.ReportPrintTemplate;
import org.eclipse.dirigible.components.intent.generator.IntentTargetGenerator;
import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.FieldIntent;
import org.eclipse.dirigible.components.intent.model.GeneratesIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.LifecycleStages;
import org.eclipse.dirigible.components.intent.model.RelationIntent;
import org.eclipse.dirigible.components.intent.model.ReportAgingIntent;
import org.eclipse.dirigible.components.intent.model.UsesIntent;
import org.eclipse.dirigible.components.intent.model.OrderByIntent;
import org.eclipse.dirigible.components.intent.model.ReportIntent;
import org.eclipse.dirigible.components.intent.model.ReportNotExistsIntent;
import org.eclipse.dirigible.components.intent.model.ReportParameterIntent;
import org.eclipse.dirigible.components.intent.model.ReportPeriodIntent;
import org.eclipse.dirigible.components.intent.model.ReportUnionMemberIntent;
import org.eclipse.dirigible.components.intent.parser.IntentValidationException;
import org.eclipse.dirigible.components.intent.model.StatementLineIntent;
import org.eclipse.dirigible.components.intent.model.WidgetIntent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Emits one {@code <report>.report} per {@link ReportIntent}, in the JSON shape the report editor
 * and the report runtime consume (the Dirigible convention): an outer record with {@code name} /
 * {@code alias} (base-table alias) / {@code table} (physical base table) / {@code columns} / a
 * fully materialised SQL {@code query} / {@code conditions} / {@code security}.
 *
 * <p>
 * The report is rooted at {@link ReportIntent#getSource()}. Each dimension and measure resolves to
 * a physical column:
 * <ul>
 * <li>a plain field ({@code dueOn}) -&gt; a column on the source table;</li>
 * <li>a {@code relation.field} path ({@code member.name}) -&gt; a {@code JOIN} to the related
 * entity plus a column on it - this is how a report shows columns from a parent/related entity. The
 * join is {@code INNER} for a relation the row cannot lack ({@code required: true} or a
 * composition) and {@code LEFT} for an optional one, so a row without the relation keeps its place
 * in the report (and in the count tile fed by it) with the dimension empty - see
 * {@link #joinType(EntityIntent, RelationIntent)};</li>
 * <li>a bare to-one relation name ({@code book}) -&gt; the foreign-key column on the source;</li>
 * <li>a measure {@code count(*)} / {@code sum(total)} / {@code avg(price)} /
 * {@code min}/{@code max} -&gt; an aggregate column (and the dimensions become the
 * {@code GROUP BY}).</li>
 * </ul>
 * {@link ReportIntent#getFilter()} becomes the {@code WHERE} predicate, with the intent's field
 * names rewritten to their qualified physical columns (so {@code dueOn <= CURRENT_DATE} ->
 * {@code Loan."LOAN_DUE_ON" <= CURRENT_DATE}); non-field tokens (operators, {@code CURRENT_DATE},
 * literals) pass through untouched.
 *
 * <p>
 * {@link ReportIntent#getParameters()} are the report's <b>user-set</b> inputs: each one is
 * rendered above the report and bound into the same {@code WHERE} as a named marker, so a from/to
 * window bound, an amount threshold or a name search is a report definition rather than a
 * hand-written query - see {@link #parameterConditions}.
 *
 * <p>
 * {@link ReportIntent#getScope()} adds the <b>lifecycle</b> predicate on top of that - see
 * {@link #scopeCondition}: an aggregation over an entity carrying a {@code function: EntityStatus}
 * counts only the statuses classified {@code stage: live} unless it says otherwise, so a draft or a
 * voided document cannot silently inflate a total.
 *
 * <p>
 * Physical table and column identifiers in the generated {@code query} are double-quoted (table
 * aliases are not) so the SQL runs on PostgreSQL, which folds unquoted identifiers to lower case
 * and would otherwise never match the quoted UPPER_SNAKE objects the platform creates; H2 accepts
 * the quoted form too.
 *
 * <p>
 * The document carries the query <b>twice</b> - as this structured model and as the materialised
 * {@code query} - and the report editor rebuilds the query from the model on open to decide whether
 * its visual builder may own it. So the two must agree: {@link #buildQuery} emits the query
 * <i>from</i> the {@code columns} / {@code joins} / {@code conditions} it also writes out, and
 * anything the builder cannot represent is deliberately left out of the model rather than
 * half-emitted, which parks the report in the editor's free-style mode instead of corrupting it on
 * save (dirigible #6675).
 *
 * <p>
 * A dimension bound to a translatable property of a {@code multilingual} entity is read through its
 * sibling <code>&lt;TABLE&gt;_LANG</code> table for the caller's language - see {@link #translate}.
 * Only the SELECT list is overlaid; {@code filter} and the lifecycle scope compile against the base
 * table.
 *
 * <p>
 * Column physical names and the base table mirror what {@code EdmIntentGenerator} emits
 * ({@code <ENTITY>_<FIELD>} columns, {@code <INTENT>_<ENTITY>} table) so the report can never drift
 * from the model. Generation is idempotent - identical input yields byte-identical output.
 */
@Component
@Order(500)
public class ReportIntentGenerator implements IntentTargetGenerator {

    private static final Logger LOGGER = LoggerFactory.getLogger(ReportIntentGenerator.class);

    /**
     * Pretty-printed JSON with HTML-escaping OFF so the SQL {@code query} keeps literal {@code =} /
     * {@code >} / {@code <} operators (the platform's {@code JsonHelper} escapes them to
     * {@code \\u003d} etc.; valid JSON, but unreadable and unlike the standard {@code .report} files).
     * Maps only - no {@code @Expose} concern.
     */
    private static final Gson REPORT_JSON = new GsonBuilder().setPrettyPrinting()
                                                             .disableHtmlEscaping()
                                                             .create();

    /** {@code aggregate(field)} pattern - aggregate in group 1, field in group 2. */
    private static final Pattern AGGREGATE_EXPRESSION = Pattern.compile("\\s*(\\w+)\\s*\\(([^)]*)\\)\\s*");
    private static final Set<String> KNOWN_AGGREGATES = Set.of("COUNT", "SUM", "AVG", "MIN", "MAX");
    private static final Pattern SIMPLE_CONDITION = Pattern.compile("^\\s*([^\\s<>=!]+)\\s*(<=|>=|<>|!=|=|<|>)(.+)$");
    /**
     * {@code month(field)} / {@code year(field)} dimension - the bucket function in group 1, field in
     * group 2.
     */
    private static final Pattern DATE_BUCKET = Pattern.compile("\\s*(month|year)\\s*\\(([^)]+)\\)\\s*", Pattern.CASE_INSENSITIVE);

    /**
     * {@code ageing(field, [30, 60, 90])} dimension - the date field in group 1, the comma-separated
     * day thresholds in group 2.
     */
    private static final Pattern AGEING_BUCKET =
            Pattern.compile("\\s*ageing\\s*\\(([^,\\[]+),\\s*\\[([^\\]]+)\\]\\s*\\)\\s*", Pattern.CASE_INSENSITIVE);

    /** The sibling translation table of a multilingual entity, and its bookkeeping columns. */
    private static final String LANGUAGE_TABLE_SUFFIX = "_LANG";
    private static final String LANGUAGE_ID_COLUMN = "Id";
    private static final String LANGUAGE_CODE_COLUMN = "Language";

    /**
     * The named parameter the generated report repository binds from the caller's
     * {@code Accept-Language}. It is the only runtime input the query has that is not a declared report
     * parameter, so its name is fixed on both sides.
     */
    private static final String LANGUAGE_PARAMETER = ":language";

    /** Disqualifies a filter term from the structured decomposition - see {@link #conditions}. */
    private static final Pattern OR_OPERATOR = Pattern.compile("\\bOR\\b", Pattern.CASE_INSENSITIVE);

    /**
     * The join to an entity the row cannot lack - a {@code required: true} relation or a composition
     * parent. Its FK column is NOT NULL (the EDM generator's rule), so an inner join drops nothing.
     */
    private static final String REQUIRED_JOIN_TYPE = "INNER";

    /**
     * The join to an entity the row may lack - an optional to-one relation. A report over
     * {@code PurchaseOrder} with {@code Store} among its dimensions used to INNER JOIN the store, so
     * every order without one vanished from the report and from its {@code count} widget (dirigible
     * #7105). A left join keeps the row and renders the dimension empty.
     */
    private static final String OPTIONAL_JOIN_TYPE = "LEFT";

    /** A translation table is joined leniently - a row without a translation keeps its base value. */
    private static final String LANGUAGE_JOIN_TYPE = "LEFT";

    /**
     * The alias suffix of every table the {@code correspondence} axis joins - the counter-side line
     * itself and whatever its bucket path resolves through. The same entity is joined twice in such a
     * query (the line's own account AND the account it corresponded with), so without the suffix the
     * second join would collide with the first on its alias and be dropped.
     */
    private static final String CORRESPONDENT_SUFFIX = "Correspondent";
    /** What a reserved-word entity name is suffixed with to become a legal unquoted alias (#8234). */
    private static final String RESERVED_ALIAS_SUFFIX = "_";

    /**
     * The alias suffix of the lines the per-document totals of a correspondence view are summed over.
     */
    private static final String DOCUMENT_TOTAL_SUFFIX = "DocumentTotal";

    /**
     * The correspondence axis is joined leniently - a line whose document has nothing on the counter
     * side keeps its row (and its turnover) in one empty bucket.
     */
    private static final String CORRESPONDENCE_JOIN_TYPE = "LEFT";

    /**
     * The type the proportional allocation computes in. The cast is what makes the share a fraction:
     * with {@code integer} debit/credit columns, {@code counter / total} would be integer division and
     * truncate every allocated amount to zero.
     */
    private static final String ALLOCATION_TYPE = "DECIMAL(34,12)";

    /** The decimals below which a total of floating amounts is what their rounding left behind. */
    private static final int REMAINDER_DECIMALS = 6;

    /** The SQL type of a date-valued report parameter - a date picker on the report page. */
    private static final String DATE_TYPE = "DATE";

    /** The all-time window bounds a date parameter falls back to when the request carries no value. */
    private static final String NEUTRAL_FROM_DATE = "1900-01-01";
    private static final String NEUTRAL_TO_DATE = "9999-12-31";

    private static final String LIKE_OPERATION = "LIKE";

    /**
     * The initial value that binds a date parameter to the day the report is run - resolved per request
     * by the generated report repository, never a fixed date baked into the generated code.
     */
    private static final String CURRENT_DATE_INITIAL = "CURRENT_DATE";

    /** The aging report's column labels - see {@link #addAgingMeasures}. */
    private static final String AGING_NOT_YET_DUE = "Not Yet Due";
    private static final String AGING_OVERDUE = "Overdue";
    private static final String AGING_OPEN_AMOUNT = "Open Amount";

    /** The report types a parameter binds as a number. */
    private static final Set<String> NUMERIC_TYPES = Set.of("INTEGER", "BIGINT", "DECIMAL");

    /**
     * An owner model's JDBC {@code dataType} as the report type of a column read from it. The intent
     * pipeline writes the first seven; the rest are what a hand-modelled owner may carry.
     */
    private static final Map<String, String> CROSS_MODEL_REPORT_TYPES = Map.ofEntries(Map.entry("INTEGER", "INTEGER"),
            Map.entry("BIGINT", "BIGINT"), Map.entry("DECIMAL", "DECIMAL"), Map.entry("BOOLEAN", "BOOLEAN"), Map.entry("DATE", DATE_TYPE),
            Map.entry("TIMESTAMP", "TIMESTAMP"), Map.entry("VARCHAR", "CHARACTER VARYING"), Map.entry("CHAR", "CHARACTER VARYING"),
            Map.entry("NVARCHAR", "CHARACTER VARYING"), Map.entry("SMALLINT", "INTEGER"), Map.entry("TINYINT", "INTEGER"),
            Map.entry("NUMERIC", "DECIMAL"), Map.entry("DOUBLE", "DECIMAL"), Map.entry("REAL", "DECIMAL"), Map.entry("FLOAT", "DECIMAL"),
            Map.entry("CLOB", "CHARACTER LARGE OBJECT"));

    /** An authored parameter's {@code op} as its SQL operator. */
    private static final Map<String, String> SQL_OPERATIONS = Map.of("ge", ">=", "le", "<=", "eq", "=", "like", LIKE_OPERATION);

    @Override
    public String name() {
        return "report";
    }

    @Override
    public void generate(IntentGenerationContext context) {
        IntentModel model = context.getModel();
        if (model.getReports()
                 .isEmpty()) {
            return;
        }
        Set<String> seenFiles = new HashSet<>();
        // Which reports something MAILS. Only those need a print template to render through, so the
        // scaffold appears exactly where an attachment renders it rather than beside every report.
        Set<String> mailed = NotifySupport.attachedReports(model);
        for (ReportIntent report : model.getReports()) {
            if (report.getName() == null || report.getName()
                                                  .isBlank()) {
                LOGGER.warn("Skipping unnamed report in intent [{}]", LoggedValue.of(IntentNaming.baseName(context)));
                continue;
            }
            String fileName = report.getName() + ".report";
            if (!seenFiles.add(fileName)) {
                LOGGER.warn("Duplicate report [{}] in intent [{}] - keeping the first occurrence", LoggedValue.of(report.getName()),
                        LoggedValue.of(IntentNaming.baseName(context)));
                continue;
            }
            Emission emission = build(context, report);
            Map<String, Object> document = emission.document();
            context.writeModelFile(fileName, REPORT_JSON.toJson(document));
            // The report's structural views ride NEXT TO it: generator-owned .view artifacts the
            // ViewsSynchronizer provisions per tenant (after the tables - SynchronizersOrder), holding
            // the parameter-free SQL the .report query reads. Regenerated with the report, scrubbed
            // with it (.view is an intent-owned extension).
            for (ViewArtifact view : emission.views()) {
                if (seenFiles.add(view.fileName())) {
                    context.writeModelFile(view.fileName(), viewJson(view));
                }
            }
            if (mailed.contains(report.getName())) {
                // The template is written from the columns THIS pass just resolved - the aliases the
                // query actually SELECTs - so no placeholder in it can be dead. Written once and
                // developer-owned afterwards, like the document scaffold: a mailed statement is a
                // formatted artifact, and a later Generate must not overwrite a designed one.
                String templateFile = ReportPrintTemplate.fileName(report.getName());
                context.writeModelFileIfAbsent(templateFile, ReportPrintTemplate.build(report, columnsOf(document)));
                LOGGER.debug("Generated standard report print template [{}]", LoggedValue.of(templateFile));
            }
        }
    }

    /**
     * The columns the assembled {@code .report} document SELECTs, empty when it declares none - a
     * grouping-only key (#8102) is no column of the report's rows.
     */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> columnsOf(Map<String, Object> document) {
        Object columns = document.get("columns");
        return columns instanceof List<?> list ? ((List<Map<String, Object>>) list).stream()
                                                                                   .filter(column -> !Boolean.FALSE.equals(
                                                                                           column.get("select")))
                                                                                   .toList()
                : List.of();
    }

    /**
     * The reports a generated application's shell lists, in the intent's order: one entry per report
     * this generator writes, carrying what the shell's reports store needs to render the Reports
     * section and the dashboard tiles - the display metadata exactly as the {@code .report} carries it,
     * plus the URLs of the report's page and controller (#8277).
     *
     * <p>
     * The shell used to discover its reports at runtime through the core repository API, which only
     * {@code ADMINISTRATOR} and {@code OPERATOR} may call, so a business user holding just the
     * application's roles saw neither. The manifest makes that walk unnecessary: everything in it is
     * known at generation time. It skips the reports {@link #generate} skips (an unnamed one, a
     * repeated name), so it never lists a report that has no page.
     *
     * @param context the generation context
     * @return the manifest, empty when the intent declares no report
     */
    public static List<Map<String, Object>> shellManifest(IntentGenerationContext context) {
        List<Map<String, Object>> manifest = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ReportIntent report : context.getModel()
                                          .getReports()) {
            String name = report.getName();
            if (name == null || name.isBlank() || !seen.add(name)) {
                continue;
            }
            manifest.add(shellManifestEntry(context.getProjectName(), build(context, report).document()));
        }
        return manifest;
    }

    /** One report's shell manifest entry, projected from its assembled {@code .report} document. */
    private static Map<String, Object> shellManifestEntry(String project, Map<String, Object> document) {
        String name = (String) document.get("name");
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("name", name);
        entry.put("label", document.get("label"));
        for (String key : List.of("description", "chart", "tId", "descriptionTId", "period")) {
            if (document.containsKey(key)) {
                entry.put(key, document.get(key));
            }
        }
        // Only a KPI tile reads the columns (a list widget shows the report's selected ones), so a
        // report without a widget does not carry them into every page of the shell.
        if (document.containsKey("widget")) {
            entry.put("widget", document.get("widget"));
            entry.put("columns", columnsOf(document));
        }
        // A list tile links each row to the records it counts (#8374).
        if (document.containsKey("drill")) {
            entry.put("drill", document.get("drill"));
        }
        entry.put("url", IntentNaming.reportPageFolderUrl(project, name) + "/index.html");
        entry.put("apiBase", IntentNaming.reportControllerUrl(project, name));
        return entry;
    }

    /** Test hook: the assembled {@code .report} document for one report. */
    static Map<String, Object> buildForTest(IntentGenerationContext context, ReportIntent report) {
        return build(context, report).document();
    }

    /**
     * Test hook: the structural views one report emits, database view name to view SQL, in emission
     * order. Empty for the kinds whose whole query stays on the {@code .report}.
     */
    static Map<String, String> buildViewsForTest(IntentGenerationContext context, ReportIntent report) {
        Map<String, String> views = new LinkedHashMap<>();
        for (ViewArtifact view : build(context, report).views()) {
            views.put(view.viewName(), view.query());
        }
        return views;
    }

    /**
     * One generated {@code .view} artifact riding with a report: the file it is written to, the
     * database object it declares, what it says about itself (null for nothing), and the parameter-free
     * SQL that object holds. No generated view reads another one: the database refuses to drop a view
     * that is read, so a changed one could not be replaced on a later publish (dirigible #9840).
     */
    private record ViewArtifact(String fileName, String viewName, String description, String query) {

        ViewArtifact(String fileName, String viewName, String query) {
            this(fileName, viewName, null, query);
        }
    }

    /** Everything one report emits: its {@code .report} document and the structural views it reads. */
    private record Emission(Map<String, Object> document, List<ViewArtifact> views) {
    }

    /**
     * The {@code .view} file content of one structural view - the shape {@code ViewsSynchronizer}
     * parses.
     */
    private static String viewJson(ViewArtifact view) {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("name", view.viewName());
        document.put("type", "VIEW");
        if (view.description() != null) {
            document.put("description", view.description());
        }
        document.put("query", view.query());
        return REPORT_JSON.toJson(document);
    }

    private static Emission build(IntentGenerationContext context, ReportIntent report) {
        IntentModel model = context.getModel();
        boolean balance = report.isBalance();
        boolean statement = report.isStatement();
        boolean aggregated = balance || statement || report.isAging() || report.getMeasures()
                                                                               .stream()
                                                                               .anyMatch(m -> m != null && !m.isBlank());

        // A union report (dirigible #7946) is an ordinary report over its logical entity, whose table is
        // the generated UNION ALL view of its members.
        UnionPrepared union = report.isUnion() ? prepareUnion(context, model, report, aggregated || report.isLedger()) : null;
        EntityIntent source = union != null ? union.entity() : entityByName(model, report.getSource());
        String baseAlias = tableAlias(report.getSource() == null ? report.getName() : report.getSource());
        String baseTable;
        if (union != null) {
            baseTable = balance && report.hasCorrespondence() ? UNION_ROWS
                    : union.view()
                           .viewName();
        } else {
            baseTable = report.getSource() == null ? "" : IntentNaming.tableName(context, report.getSource());
        }

        Map<String, Join> joins = new LinkedHashMap<>();
        List<Map<String, Object>> columns = new ArrayList<>();
        // Widget resolution inputs: the column each authored dimension/measure expression produced
        // (keyed by the whitespace/case-insensitive expression), plus the date-bucket function of a
        // month(x)/year(x) dimension so the KPI runtime can resolve the `now` token type-aware.
        Map<String, WidgetDimension> dimensionColumns = new LinkedHashMap<>();
        Map<String, Map<String, Object>> measureColumns = new LinkedHashMap<>();
        List<ViewArtifact> views = new ArrayList<>();
        // A general ledger reads its union inside its own view (prepareCorrespondence).
        if (union != null && !(balance && report.hasCorrespondence())) {
            views.add(union.view());
        }

        warnOnRestrictedColumns(context, model, source, report);

        // The two heavy ledger kinds split their query at the PARAMETER BOUNDARY (dirigible #6938):
        // everything static - the statement's line classification, the correspondence self-join and
        // its allocation arithmetic, the report filter and lifecycle scope - is emitted as a generated
        // .view artifact, and the .report keeps a thin SELECT binding the runtime inputs
        // (:fromDate/:toDate, the authored parameters, :language) over that view. The giant Java
        // literal the generated repository used to carry (the #6936 class) stops existing, and the
        // structure becomes a named database object other reports and external tools can read.
        CorrespondencePrepared correspondence = null;
        if (balance && report.hasCorrespondence()) {
            correspondence = prepareCorrespondence(context, model, source, baseAlias, baseTable, report, aggregated,
                    union == null ? null : union.view());
        }

        StatementQuery statementQuery = null;
        // A plain aggregation's resolved dimensions and whether a lifecycle scope narrows it - what
        // decides whether its rows drill down to the source's list (#8374).
        List<ResolvedDimension> plainDimensions = List.of();
        boolean scoped = false;
        HavingClause having = null;
        List<Map<String, Object>> parameters;
        List<Map<String, Object>> conditions;
        List<Map<String, Object>> joinRows;
        String query;
        if (report.isLedger()) {
            // The account analysis is a union of the opening row, the lines and the closing row - a
            // shape the editor's visual builder cannot own, so, like a statement, it carries neither
            // joins nor conditions and opens free-style with the query as its source of truth.
            LedgerPrepared ledger = prepareLedger(context, model, source, baseAlias, baseTable, report);
            columns = ledger.columns();
            joinRows = List.of();
            parameters = ledger.parameters();
            conditions = null;
            query = ledger.query();
            views.addAll(ledger.views());
        } else if (correspondence != null) {
            columns = correspondence.columns();
            dimensionColumns = correspondence.dimensionColumns();
            joinRows = correspondence.joinRows();
            parameters = correspondence.parameters();
            conditions = correspondence.conditions();
            query = correspondence.query();
            views.add(correspondence.view());
        } else {
            plainDimensions = resolveDimensions(context, model, source, baseAlias, report, joins, aggregated);
            for (ResolvedDimension dimension : plainDimensions) {
                columns.add(dimension.column());
                dimensionColumns.put(expressionKey(dimension.declared()), new WidgetDimension(dimension.column(), dimension.bucket()));
            }
            if (balance) {
                addBalanceMeasures(context, model, source, baseAlias, report, joins, columns);
            } else if (statement) {
                // The ledger references are resolved (and their joins registered) BEFORE the filter's, so
                // the emitted FROM introduces the statement's own tables first - the order the balance
                // report already establishes.
                statementQuery = prepareStatement(context, model, source, baseAlias, baseTable, report, joins, columns,
                        union == null ? null : union.view());
                if (statementQuery.accounts()
                                  .unionCodes() != null) {
                    // Before #9840 the lines view read this one, so the database refused its changes and it
                    // may be older than its file. The description changes the file once: it is published again.
                    ViewArtifact rows = union.view();
                    views.set(views.indexOf(rows), new ViewArtifact(rows.fileName(), rows.viewName(),
                            "The rows of the members of report [" + report.getName() + "], read by its query only", rows.query()));
                }
                views.add(new ViewArtifact(report.getName() + "Lines.view", statementQuery.viewName(), statementQuery.linesViewSql()));
                if (statementQuery.cashBasis() != null) {
                    views.add(statementQuery.cashBasis()
                                            .totalsView());
                }
            } else {
                for (String measure : report.getMeasures()) {
                    if (measure == null || measure.isBlank()) {
                        continue;
                    }
                    int before = columns.size();
                    addMeasure(context, model, source, baseAlias, measure.trim(), joins, columns);
                    if (columns.size() > before) {
                        // An authored caption (#8671, #8621) is the column's label only: the alias (the
                        // row key) and the translation id stay derived from the expression, so the REST
                        // rows and an existing catalog entry keep their key.
                        String caption = report.getMeasureLabels()
                                               .get(measure.trim());
                        if (caption != null) {
                            columns.get(before)
                                   .put("label", caption);
                        }
                        measureColumns.put(expressionKey(measure), columns.get(before));
                    }
                }
            }
            AgingQuery aging = report.isAging() ? addAgingMeasures(context, model, source, baseAlias, report, joins, columns) : null;
            // Last, so every output column keeps its place: the keys are grouped by, and selected only
            // where a generation reads one.
            boolean readKeys = readByGeneration(model, report);
            for (ResolvedDimension dimension : plainDimensions) {
                ColumnRef ref = dimension.ref();
                if (readKeys && ref.via != null) {
                    // A generation reads a relation path's key, not the label shown under its alias (#9321).
                    Map<String, Object> key = ref.key != null ? ref.key
                            : column(ref.tableAlias, relationPathKeyAlias(dimension.declared()
                                                                                   .trim()),
                                    ref.physicalColumn, ref.reportType, "NONE", aggregated);
                    key.put("select", Boolean.TRUE);
                    columns.add(key);
                } else if (aggregated && dimension.bucket() == null && ref.key != null) {
                    columns.add(ref.key);
                }
            }

            String filter = buildWhere(context, model, source, baseAlias, joins, report.getFilter());
            Map<String, Object> scope = scopeCondition(context, model, source, baseAlias, report, aggregated);
            scoped = scope != null;
            // The integrity-check conditions (#7914): an anti-join narrows the rows, a HAVING the groups.
            // Both resolve before the joins are emitted - a one-hop path registers its join here.
            String absent = report.getNotExists() == null ? null : notExists(context, model, source, baseAlias, report, joins);
            having = report.hasHaving() ? having(context, model, source, baseAlias, report.getHaving(), joins) : null;
            // A statement takes the balance window too: its ledger reduction is the balance report's,
            // and the authored `parameters:` are appended to the same list below.
            parameters = report.isLedgerKind() ? balanceParameters() : new ArrayList<>();
            List<Map<String, Object>> parameterConditions = new ArrayList<>();
            if (aging != null) {
                parameters.add(reportParameter(aging.asOfName(), DATE_TYPE, CURRENT_DATE_INITIAL));
                parameterConditions.addAll(aging.conditions());
            }
            if (balance) {
                parameterConditions.add(balanceReadCondition(resolve(context, model, source, baseAlias, report.getDate()
                                                                                                              .trim()).qualified()));
            }
            parameterConditions.addAll(parameterConditions(context, model, source, baseAlias, report, joins, parameters));
            // A NOT EXISTS is no comparison the editor's condition rows can hold, so a report carrying one
            // keeps its predicate in the query alone and opens free-style.
            conditions = absent != null ? null : conditions(filter, scope);
            String readWindow = statementQuery == null ? null : statementQuery.readWindow();
            String where;
            if (conditions == null) {
                String bound = and(parameterConditions.isEmpty() ? null : predicate(parameterConditions), absent);
                where = rawWhere(filter, scope, and(bound, readWindow));
            } else {
                conditions.addAll(parameterConditions);
                where = and(predicate(conditions), readWindow);
            }
            joinRows = joinRows(joins);
            query = statementQuery == null ? buildQuery(baseTable, baseAlias, joinRows, columns, where)
                    : statementQuery.sql(baseTable, baseAlias, joinRows, where);
            if (having != null) {
                // After the GROUP BY and before the ORDER BY appended below - the editor's own order.
                query = query + "\nHAVING " + having.sql();
            }
        }

        // The row order (dirigible #8435), on every report whose query buildQuery() produced - a
        // statement and an account analysis end in their own ORDER BY.
        List<Map<String, Object>> orderings = List.of();
        if (!report.isLedger() && statementQuery == null) {
            orderings = orderings(report, columns, dimensionColumns, measureColumns);
            query = orderBy(query, orderings);
        }

        Map<String, Object> document = new LinkedHashMap<>();
        document.put("name", report.getName());
        document.put("alias", baseAlias);
        // A correspondence report's base "table" is its own structural view: the ledger, the
        // self-join and the allocation live inside it, so the .report reads the view like any table -
        // which is also what keeps the editor's visual builder owning the thin query.
        document.put("table", correspondence != null ? correspondence.view()
                                                                     .viewName()
                : baseTable);
        String tId = translationId(report.getName());
        document.put("tId", tId);
        document.put("label", humanize(report.getName()));
        if (report.getDescription() != null && !report.getDescription()
                                                      .isBlank()) {
            document.put("description", report.getDescription());
            // Externalize the description as its own catalog key so it localizes alongside the label.
            document.put("descriptionTId", tId + "Description");
        }
        // chart: bar (or line/pie/...) makes the report page render the aggregated rows as that chart
        // type instead of a table (the grouping dimension labels the axis, one dataset per measure).
        if (report.getChart() != null && !report.getChart()
                                                .isBlank()) {
            document.put("chart", report.getChart()
                                        .trim());
        }
        if (report.getWidget() != null) {
            document.put("widget", widget(report, dimensionColumns, measureColumns));
        }
        // A union's rows come from several entities, so no single list can repeat what a row counts.
        Map<String, Object> drill = union != null ? null : drill(context, model, source, report, plainDimensions, scoped);
        if (drill != null) {
            document.put("drill", drill);
        }
        if (balance) {
            // The report kind rides on the .report so the generated page knows to render the
            // balance affordances (window pickers, totals row).
            document.put("kind", "balance");
        } else if (statement) {
            document.put("kind", "statement");
        } else if (report.isLedger()) {
            document.put("kind", "ledger");
        }
        document.put("columns", columns);
        // A statement's joins and filter live inside its own subquery, not in a SELECT the report
        // editor's visual builder could rebuild - so they are deliberately NOT emitted as the
        // builder-owned model. The builder's round-trip check then fails to reproduce the query and
        // the report opens free-style, where the query string is the source of truth: the honest
        // outcome, and the one that keeps the editor from rewriting the statement into a flat SELECT
        // on save (dirigible #6675).
        if (!statement && !joinRows.isEmpty()) {
            document.put("joins", joinRows);
        }
        document.put("query", query);
        if (!parameters.isEmpty()) {
            document.put("parameters", parameters);
        }
        // The movable window (#8506): its two parameters are already above; the report page reads the
        // presets to offer them beside the inputs and to name the active window in its title. Not part
        // of the query model, so the editor round trip is untouched (the editor keeps unknown keys).
        Map<String, Object> period = period(report);
        if (period != null) {
            document.put("period", period);
        }
        // Only when the predicate round-trips: an empty `conditions` used to make the editor emit a
        // bare `WHERE`, and a partial one would have silently dropped the rest of the filter.
        if (!statement && conditions != null && !conditions.isEmpty()) {
            document.put("conditions", conditions);
        }
        // The editor's HAVING rows (#7914), when the clause is a conjunction of plain comparisons - the
        // builder rebuilds them after its GROUP BY, token for token as the query carries them.
        if (having != null && having.rows() != null && !having.rows()
                                                              .isEmpty()) {
            document.put("havings", having.rows());
        }
        // The editor's own ordering model, so its visual builder rebuilds the same ORDER BY and the
        // report keeps round-tripping (#6675); the generated repository reads it to keep the order
        // when it wraps the query in the per-column filters.
        if (!orderings.isEmpty()) {
            document.put("orderings", orderings);
        }
        document.put("security", security(context, report.getName(), PermissionSupport.gates(context.getModel(), context.getSettings())));
        // The tools the application offers to assistants over this report (#9351): the REST template
        // renders each into the report's controller, behind the report's own read gate. Emitted only
        // when declared, so a report nothing offers generates byte-identically.
        List<Map<String, Object>> tools = ToolSupport.reportTools(report, context.getModel());
        if (!tools.isEmpty()) {
            document.put(ToolSupport.MODEL_KEY, tools);
        }
        return new Emission(document, views);
    }

    /**
     * The report's row order as the editor's {@code orderings} rows - {@code { column, direction }},
     * the column the quoted output alias (dirigible #8435). The authored {@code orderBy:} names
     * dimensions and measures as written; without one, a report bucketing a date by {@code month(x)} /
     * {@code year(x)} is chronological - its buckets ascending, in the order declared - and any other
     * report keeps the database's order. Ordering by the output alias rather than the expression keeps
     * an aggregate's ORDER BY valid ({@code ORDER BY "Quantity"}, not a second {@code SUM}) and reads
     * the same on H2 and PostgreSQL.
     *
     * @return the ordering rows, empty for none
     */
    private static List<Map<String, Object>> orderings(ReportIntent report, List<Map<String, Object>> columns,
            Map<String, WidgetDimension> dimensionColumns, Map<String, Map<String, Object>> measureColumns) {
        List<Map<String, Object>> orderings = new ArrayList<>();
        if (!report.getOrderBy()
                   .isEmpty()) {
            for (OrderByIntent term : report.getOrderBy()) {
                if (term == null || term.getField() == null) {
                    continue;
                }
                String key = expressionKey(term.getField());
                Map<String, Object> column = dimensionColumns.containsKey(key) ? dimensionColumns.get(key)
                                                                                                 .column()
                        : measureColumns.get(key);
                if (column == null) {
                    column = columnByAlias(columns, term.getField());
                }
                if (column != null) {
                    orderings.add(ordering(column, term.direction()));
                }
            }
            return orderings;
        }
        for (WidgetDimension dimension : dimensionColumns.values()) {
            // month/year only: an ageing bucket's labels (0-30, 31-60, 90+) would sort as text.
            if ("month".equals(dimension.bucket()) || "year".equals(dimension.bucket())) {
                orderings.add(ordering(dimension.column(), "asc"));
            }
        }
        return orderings;
    }

    /** A column named by its output alias, ignoring case and whitespace - or null. */
    private static Map<String, Object> columnByAlias(List<Map<String, Object>> columns, String name) {
        String key = expressionKey(name);
        for (Map<String, Object> column : columns) {
            if (key.equals(expressionKey((String) column.get("alias")))) {
                return column;
            }
        }
        return null;
    }

    private static Map<String, Object> ordering(Map<String, Object> column, String direction) {
        Map<String, Object> ordering = new LinkedHashMap<>();
        ordering.put("column", "\"" + column.get("alias") + "\"");
        ordering.put("direction", direction.toUpperCase(Locale.ROOT));
        return ordering;
    }

    /**
     * The query with its ORDER BY, spelt token for token as the editor's {@code buildQuery()} appends
     * it.
     */
    private static String orderBy(String query, List<Map<String, Object>> orderings) {
        if (orderings.isEmpty()) {
            return query;
        }
        List<String> terms = new ArrayList<>();
        for (Map<String, Object> ordering : orderings) {
            terms.add(ordering.get("column") + " " + ordering.get("direction"));
        }
        return query + "\nORDER BY " + String.join(", ", terms);
    }

    /**
     * The drill-down of a report's rows to the records they count (#8374): {@code { app, route,
     * columns: [{ alias, property, by }] }}, from which a row links to the source's list, filtered by
     * the row's dimension values. Only where that list can repeat exactly what the row counts:
     * <ul>
     * <li>a plain aggregation - no {@code kind:}, no {@code aging:} - with no {@code filter:} and no
     * lifecycle scope in force, since the list cannot repeat a narrowing it does not know, and a link
     * must never show more rows than the row counts;</li>
     * <li>whose {@code parameters:} - a {@code period:} is two of them - are nothing but one date
     * window the list can repeat (#9080, see {@link #drillWindow}); the block then carries it as
     * {@code window}, and the link names the window's dates beside the row's dimensions;</li>
     * <li>over a same-model source with a browse route of its own (not a composition child, not an
     * extension);</li>
     * <li>with at least one dimension, every one a column of the source's list and either a bare
     * same-model to-one relation, matched by its label (the row carries no key - it is grouped by but
     * not selected, #8102 - so a label two targets share opens both), or an integer, decimal or boolean
     * field, matched by value.</li>
     * </ul>
     *
     * @return the drill block, or {@code null} when the report's rows do not drill
     */
    private static Map<String, Object> drill(IntentGenerationContext context, IntentModel model, EntityIntent source, ReportIntent report,
            List<ResolvedDimension> dimensions, boolean scoped) {
        boolean plain = (report.getKind() == null || report.getKind()
                                                           .isBlank())
                && !report.isAging() && report.isAggregated();
        boolean narrowed = scoped || report.getNotExists() != null || (report.getFilter() != null && !report.getFilter()
                                                                                                            .isBlank());
        if (!plain || narrowed || source == null || dimensions.isEmpty() || context == null) {
            return null;
        }
        boolean parameterized = report.getParameters() != null && !report.getParameters()
                                                                         .isEmpty();
        Map<String, Object> window = parameterized ? drillWindow(source, report.getParameters()) : null;
        if (parameterized && window == null) {
            return null;
        }
        String route = EdmIntentGenerator.browseRoute(model, source);
        if (route == null) {
            return null;
        }
        List<Map<String, Object>> columns = new ArrayList<>();
        for (ResolvedDimension dimension : dimensions) {
            String by = drillMatch(model, source, dimension);
            if (by == null) {
                return null;
            }
            Map<String, Object> column = new LinkedHashMap<>();
            column.put("alias", dimension.column()
                                         .get("alias"));
            column.put("property", IntentNaming.pascalCase(dimension.declared()
                                                                    .trim()));
            column.put("by", by);
            columns.add(column);
        }
        Map<String, Object> drill = new LinkedHashMap<>();
        drill.put("app", IntentNaming.appShellUrl(context));
        drill.put("route", route);
        drill.put("columns", columns);
        if (window != null) {
            drill.put("window", window);
        }
        return drill;
    }

    /** A parameter name a generated page can carry as written - what the query's named marker takes. */
    private static final Pattern DRILL_PARAMETER_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*+");

    /** A literal day, the one fixed {@code initial} a drill link can repeat. */
    private static final Pattern ISO_DAY = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

    /**
     * The date window a drilling report's parameters narrow it to (#9080): {@code { property, from, to,
     * fromInitial, toInitial }} - the list's date column, the names of the lower ({@code ge}) and upper
     * ({@code le}) bound parameters, and the {@code initial} each binds when its input is empty (a
     * relative moment or a literal day; absent for the neutral all-time bound). The source's list
     * repeats exactly that window with its date-range filter, whose bounds are whole days as the
     * parameters' are.
     *
     * <p>
     * Only when EVERY parameter is such a bound over one {@code date}/{@code timestamp} field of the
     * source that is a column of its list, at most one per side. Any other parameter - an {@code eq} or
     * {@code like}, a {@code relation.field} target, a date the list does not show - is a narrowing the
     * list cannot repeat.
     *
     * @return the window, or {@code null} when the parameters are not one repeatable window
     */
    private static Map<String, Object> drillWindow(EntityIntent source, List<ReportParameterIntent> parameters) {
        String target = null;
        Map<String, Object> bounds = new LinkedHashMap<>();
        for (ReportParameterIntent parameter : parameters) {
            String operation = parameter.getNormalizedOp();
            String name = parameter.getName() == null ? ""
                    : parameter.getName()
                               .trim();
            String side = "ge".equals(operation) ? "from" : ("le".equals(operation) ? "to" : null);
            if (side == null || bounds.containsKey(side) || parameter.getNormalizedTarget() == null || !DRILL_PARAMETER_NAME.matcher(name)
                                                                                                                            .matches()) {
                return null;
            }
            if (target != null && !target.equals(parameter.getNormalizedTarget())) {
                return null;
            }
            target = parameter.getNormalizedTarget();
            bounds.put(side, name);
            String initial = parameter.getInitial() == null ? ""
                    : parameter.getInitial()
                               .trim();
            if (ReportMoments.isMoment(initial)) {
                bounds.put(side + "Initial", ReportMoments.canonical(initial));
            } else if (ISO_DAY.matcher(initial)
                              .matches()) {
                bounds.put(side + "Initial", initial);
            } else if (!initial.isEmpty()) {
                return null;
            }
        }
        FieldIntent field = target == null ? null : fieldByName(source, target);
        String type = field == null || field.getType() == null ? ""
                : field.getType()
                       .trim()
                       .toLowerCase(Locale.ROOT);
        if (!("date".equals(type) || "timestamp".equals(type)) || !EdmIntentGenerator.isListColumn(source, target)) {
            return null;
        }
        Map<String, Object> window = new LinkedHashMap<>();
        window.put("property", IntentNaming.pascalCase(target));
        window.putAll(bounds);
        return window;
    }

    /**
     * How the source's list matches one dimension of a drilling report: {@code label} for a bare
     * same-model to-one relation, {@code value} for an integer, decimal or boolean field, or
     * {@code null} when the dimension cannot drill - a bucket, a {@code relation.field} path, a string,
     * date or time field, a cross-model relation, or a property that is no column of the source's list.
     */
    private static String drillMatch(IntentModel model, EntityIntent source, ResolvedDimension dimension) {
        if (dimension.bucket() != null) {
            return null;
        }
        String name = dimension.declared()
                               .trim();
        if (name.contains(".") || !EdmIntentGenerator.isListColumn(source, name)) {
            return null;
        }
        FieldIntent field = fieldByName(source, name);
        if (field != null) {
            String type = field.getType() == null ? ""
                    : field.getType()
                           .trim()
                           .toLowerCase(Locale.ROOT);
            boolean generatedKey = field.isPrimaryKey() && field.isGenerated();
            return !generatedKey && ("integer".equals(type) || "decimal".equals(type) || "boolean".equals(type)) ? "value" : null;
        }
        RelationIntent relation = relationByName(source, name);
        if (relation != null && !relation.isCrossModel() && entityByName(model, relation.getTo()) != null
                && ("manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind()))) {
            return "label";
        }
        return null;
    }

    /**
     * One authored dimension, resolved: the authored expression, the emitted {@code columns} row, the
     * reference it reads, and the bucket function ({@code month}/{@code year}/{@code ageing}) when it
     * is a computed bucket rather than a plain column.
     */
    private record ResolvedDimension(String declared, Map<String, Object> column, ColumnRef ref, String bucket) {
    }

    /**
     * Resolve the report's dimensions, registering the joins they cross. Kept as a list of
     * {@link ResolvedDimension} rather than bare column rows because the correspondence split needs the
     * underlying {@link ColumnRef} again - the translation overlay must stay OUT of the emitted view
     * (it binds {@code :language}) and be re-applied over the view's base column.
     */
    private static List<ResolvedDimension> resolveDimensions(IntentGenerationContext context, IntentModel model, EntityIntent source,
            String baseAlias, ReportIntent report, Map<String, Join> joins, boolean aggregated) {
        List<ResolvedDimension> dimensions = new ArrayList<>();
        for (String dimension : report.getDimensions()) {
            if (dimension == null || dimension.isBlank()) {
                continue;
            }
            // A month(field)/year(field) dimension buckets a date for aggregation: month emits the
            // sortable YYYYMM integer (EXTRACT(YEAR) * 100 + EXTRACT(MONTH) - e.g. 202607), year the
            // plain year. EXTRACT is standard SQL (H2, PostgreSQL); SQL Server does not support it -
            // date-bucketed reports are an H2/PostgreSQL feature for now.
            Matcher bucket = DATE_BUCKET.matcher(dimension.trim());
            if (bucket.matches()) {
                String function = bucket.group(1)
                                        .toLowerCase(Locale.ROOT);
                String fieldReference = bucket.group(2)
                                              .trim();
                ColumnRef ref = resolve(context, model, source, baseAlias, fieldReference);
                registerJoin(joins, ref);
                String expression = "month".equals(function)
                        ? "(EXTRACT(YEAR FROM " + ref.qualified() + ") * 100 + EXTRACT(MONTH FROM " + ref.qualified() + "))"
                        : "EXTRACT(YEAR FROM " + ref.qualified() + ")";
                String alias = humanize(function + " " + fieldReference.replace('.', ' '));
                Map<String, Object> bucketColumn =
                        column(ref.tableAlias, alias, ref.physicalColumn, "INTEGER", "NONE", aggregated, expression);
                dimensions.add(new ResolvedDimension(dimension, bucketColumn, ref, function));
                continue;
            }
            // An ageing(field, [30, 60, 90]) dimension buckets a date by how long ago it fell, so the
            // receivables ageing family (0-30 / 31-60 / 61-90 / 90+) is a report definition instead of
            // hand SQL. Emitted as a CASE over DATE BOUNDARIES (`field > CURRENT_DATE - INTERVAL 'n'
            // DAY`), deliberately NOT as day-count arithmetic: `CURRENT_DATE - field` yields an integer
            // on PostgreSQL but an INTERVAL on H2, so comparing it to a number is not portable - and the
            // .report query is a static string with no dialect to switch on. The interval form is
            // standard SQL and verified on both CI databases.
            Matcher ageing = AGEING_BUCKET.matcher(dimension.trim());
            if (ageing.matches()) {
                String fieldReference = ageing.group(1)
                                              .trim();
                List<Integer> thresholds = ageingThresholds(ageing.group(2));
                ColumnRef ageingRef = resolve(context, model, source, baseAlias, fieldReference);
                registerJoin(joins, ageingRef);
                String expression = ageingExpression(ageingRef.qualified(), thresholds);
                String alias = humanize("ageing " + fieldReference.replace('.', ' '));
                Map<String, Object> ageingColumn =
                        column(ageingRef.tableAlias, alias, ageingRef.physicalColumn, "VARCHAR", "NONE", aggregated, expression);
                dimensions.add(new ResolvedDimension(dimension, ageingColumn, ageingRef, "ageing"));
                continue;
            }
            ColumnRef ref = resolveDimension(context, model, source, baseAlias, dimension.trim());
            registerJoin(joins, ref);
            Map<String, Object> dimensionColumn = column(ref.tableAlias, ref.displayAlias, ref.physicalColumn, ref.reportType, "NONE",
                    aggregated, ref.translationExpression());
            if (ref.leafLabel != null) {
                dimensionColumn.put("label", ref.leafLabel);
            }
            dimensions.add(new ResolvedDimension(dimension, dimensionColumn, ref, null));
        }
        return dimensions;
    }

    /**
     * Resolve a plain dimension. A {@code relation.relation} path - a to-one relation reached through
     * another, whichever model owns the last one - shows the last target's label like a bare relation
     * does, and still groups by the target's key (#9321). It used to read the intermediate entity's
     * foreign-key column, so the report showed a raw id under a column titled with the path. The
     * emitted alias stays the humanized path (what {@link #outputAliases(ReportIntent)} names), the
     * shown header is the relation's own name, and the key is grouped by under
     * {@link #relationPathKeyAlias(String)} - selected when a generation reads the report's rows, so it
     * reads the key rather than the label.
     */
    private static ColumnRef resolveDimension(IntentGenerationContext context, IntentModel model, EntityIntent source, String baseAlias,
            String path) {
        ColumnRef first = resolve(context, model, source, baseAlias, path);
        RelationIntent last = relationPathLeaf(model, source, path);
        if (last == null || first.join == null) {
            return first;
        }
        EntityIntent intermediate = entityByName(model, relationByName(source, path.substring(0, path.indexOf('.'))).getTo());
        // Aliased by the entity it hangs off, so the same target reached through two paths stays two joins.
        String suffix = "_" + first.join.alias;
        String type = REQUIRED_JOIN_TYPE.equals(first.join.type) ? null : OPTIONAL_JOIN_TYPE;
        ColumnRef ref = resolve(context, model, intermediate, first.join.alias, last.getName(), suffix, type);
        ref.via = first.join;
        ref.leafLabel = ref.displayAlias;
        ref.displayAlias = humanize(path.replace('.', ' '));
        if (ref.key != null) {
            String keyAlias = relationPathKeyAlias(path);
            ref.key.put("alias", keyAlias);
            ref.key.put("tId", translationId(keyAlias));
        }
        return ref;
    }

    /**
     * The to-one relation a {@code relation.relation} dimension ends in (#9321): the second segment
     * names a to-one relation, not a field, of the local entity the first segment's local relation
     * reaches. Null for any other dimension.
     */
    private static RelationIntent relationPathLeaf(IntentModel model, EntityIntent source, String path) {
        int dot = path.indexOf('.');
        if (dot <= 0 || source == null) {
            return null;
        }
        String leaf = path.substring(dot + 1);
        RelationIntent through = relationByName(source, path.substring(0, dot));
        if (through == null || through.getTo() == null || through.isCrossModel() || leaf.contains(".")) {
            return null;
        }
        EntityIntent intermediate = entityByName(model, through.getTo());
        RelationIntent last = intermediate == null || fieldByName(intermediate, leaf) != null ? null : relationByName(intermediate, leaf);
        return last != null && isToOne(last) ? last : null;
    }

    /** The alias of the key a {@code relation.relation} dimension groups by (#9321). */
    private static String relationPathKeyAlias(String path) {
        return humanize(path.replace('.', ' ') + " id");
    }

    /**
     * The column a generation reading the report's rows takes a dimension's value from (#9321): a
     * {@code relation.relation} dimension shows its target's label under the dimension's alias, so the
     * generation reads the target's key under its own alias, which the report then selects. Null for
     * any other dimension, whose alias carries the value it reads.
     *
     * @param model the model
     * @param report the report
     * @param dimension the authored dimension
     * @return the key alias, or null
     */
    public static String relationPathKeyAlias(IntentModel model, ReportIntent report, String dimension) {
        if (dimension == null || relationPathLeaf(model, entityByName(model, report.getSource()), dimension.trim()) == null) {
            return null;
        }
        return relationPathKeyAlias(dimension.trim());
    }

    /** Whether a generation of the model reads the report's rows ({@code fromReport}). */
    private static boolean readByGeneration(IntentModel model, ReportIntent report) {
        return model.getGenerates()
                    .stream()
                    .filter(GeneratesIntent::readsReport)
                    .map(g -> g.hasReportRows() ? g.getFromReport()
                            : g.getItems()
                               .getFromReport())
                    .anyMatch(name -> report.getName()
                                            .equals(name));
    }

    private static void addMeasure(IntentGenerationContext context, IntentModel model, EntityIntent source, String baseAlias,
            String measure, Map<String, Join> joins, List<Map<String, Object>> columns) {
        Matcher matcher = AGGREGATE_EXPRESSION.matcher(measure);
        if (matcher.matches()) {
            String aggregate = matcher.group(1)
                                      .toUpperCase(Locale.ROOT);
            String field = matcher.group(2)
                                  .trim();
            if (KNOWN_AGGREGATES.contains(aggregate)) {
                if (field.isEmpty() || "*".equals(field)) {
                    String alias = aggregate.charAt(0) + aggregate.substring(1)
                                                                  .toLowerCase(Locale.ROOT);
                    // The bare star is the column NAME, so the builder emits COUNT(*) rather than
                    // qualifying it as COUNT(<alias>.*), which H2 rejects as an aggregate argument.
                    columns.add(column(baseAlias, alias, "*", "INTEGER", aggregate, false));
                    return;
                }
                ColumnRef ref = resolve(context, model, source, baseAlias, field);
                registerJoin(joins, ref);
                String alias = humanize(aggregate.toLowerCase(Locale.ROOT) + " " + leaf(field));
                String type = "COUNT".equals(aggregate) ? "INTEGER"
                        : ("MIN".equals(aggregate) || "MAX".equals(aggregate) ? ref.reportType : "DECIMAL");
                columns.add(column(ref.tableAlias, alias, ref.physicalColumn, type, aggregate, false));
                return;
            }
        }
        LOGGER.warn("Measure [{}] did not match the aggregate(field) convention - skipping", LoggedValue.of(measure));
    }

    /**
     * A report's {@code having:} as SQL, and as the editor's {@code havings} rows when it is a
     * conjunction of plain comparisons ({@code null} otherwise - the query then carries it alone).
     */
    private record HavingClause(List<Map<String, Object>> rows, String sql) {
    }

    /**
     * The {@code having:} clause (dirigible #7914) with every aggregate call over a field path
     * rewritten to the aggregate of its qualified column - {@code count(*) > 1} ->
     * {@code COUNT(*) > 1}, {@code sum(total) <> 0} -> {@code SUM(Invoice."INVOICE_TOTAL") <> 0} - the
     * same expression a measure over that path SELECTs. Aggregates rather than output aliases, because
     * PostgreSQL does not resolve a SELECT alias inside HAVING. The parser has already refused a column
     * named outside an aggregate call.
     */
    private static HavingClause having(IntentGenerationContext context, IntentModel model, EntityIntent source, String baseAlias,
            String having, Map<String, Join> joins) {
        Matcher matcher = ReportHaving.AGGREGATE_CALL.matcher(having.trim());
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String aggregate = matcher.group(1)
                                      .toUpperCase(Locale.ROOT);
            String argument = matcher.group(2)
                                     .trim();
            String term;
            if (argument.isEmpty() || "*".equals(argument)) {
                term = aggregate + "(*)";
            } else {
                ColumnRef ref = resolve(context, model, source, baseAlias, argument);
                if (ref.join != null) {
                    joins.putIfAbsent(ref.join.alias, ref.join);
                }
                term = aggregate + "(" + ref.qualified() + ")";
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(term));
        }
        matcher.appendTail(out);
        String sql = normalizeEqualityOperator(out.toString()).trim();
        List<Map<String, Object>> rows = conditions(sql, null);
        return new HavingClause(rows, rows == null || rows.isEmpty() ? sql : predicate(rows));
    }

    /** The alias suffix of the entity a {@code notExists:} subquery reads (#7914). */
    private static final String NOT_EXISTS_SUFFIX = "Absent";

    /**
     * A report's {@code notExists:} (dirigible #7914) as a correlated
     * {@code NOT EXISTS (SELECT 1 FROM <target> WHERE ...)}: each {@code match} pair an equality
     * between the target's column (a to-one by its foreign key) and the source row's, the
     * {@code between} window the target's two bounds around the source's date - an empty bound
     * open-ended, both inclusive, compared as dates - and the target's own {@code filter}. A target of
     * another model is read from its owner's table, its properties checked against the owner's resolved
     * {@code .model}, as a cross-model union member is. A NULL source value matches no target row, so
     * the source row is listed: an entry with no company lies in no fiscal year of its company.
     *
     * @return the predicate, ANDed into the report's WHERE
     */
    private static String notExists(IntentGenerationContext context, IntentModel model, EntityIntent source, String baseAlias,
            ReportIntent report, Map<String, Join> joins) {
        ReportNotExistsIntent notExists = report.getNotExists();
        String name = notExists.getEntity()
                               .trim();
        String alias = tableAlias(name + NOT_EXISTS_SUFFIX);
        Map<String, Join> innerJoins = new LinkedHashMap<>();
        String table;
        Function<String, String> targetColumn;
        String filter;
        if (notExists.isCrossModel()) {
            String modelAlias = notExists.getModel()
                                         .trim();
            UsesIntent uses = model.getUses()
                                   .stream()
                                   .filter(candidate -> modelAlias.equals(candidate.getModel()))
                                   .findFirst()
                                   .orElseThrow(() -> new IntentValidationException(List.of(
                                           "report [" + report.getName() + "] notExists uses unknown model alias [" + modelAlias + "]")));
            CrossModelSupport.TargetInfo info = CrossModelSupport.resolve(context, uses, name);
            String subject = "report [" + report.getName() + "] notExists [" + name + "] of model [" + modelAlias + "]";
            table = info.tableDataName();
            targetColumn = property -> {
                requireProperty(info, subject, property);
                return alias + "." + quote(column(name, property));
            };
            filter = crossModelFilter(info, alias, name, notExists.getFilter());
        } else {
            EntityIntent target = entityByName(model, name);
            table = IntentNaming.tableName(context, name);
            targetColumn = property -> alias + "." + quote(column(name, property));
            filter = buildWhere(context, model, target, alias, innerJoins, notExists.getFilter());
        }
        List<String> terms = new ArrayList<>();
        for (Map.Entry<String, String> pair : notExists.getMatch()
                                                       .entrySet()) {
            terms.add(targetColumn.apply(pair.getKey()
                                             .trim())
                    + " = " + notExistsSourceColumn(context, model, source, baseAlias, pair.getValue()
                                                                                           .trim(),
                            joins));
        }
        Map<String, String> between = notExists.getBetween();
        if (!between.isEmpty()) {
            String value = "CAST(" + notExistsSourceColumn(context, model, source, baseAlias, between.get("value")
                                                                                                     .trim(),
                    joins) + " AS DATE)";
            String start = targetColumn.apply(between.get("start")
                                                     .trim());
            String end = targetColumn.apply(between.get("end")
                                                   .trim());
            terms.add("(" + start + " IS NULL OR CAST(" + start + " AS DATE) <= " + value + ")");
            terms.add("(" + end + " IS NULL OR CAST(" + end + " AS DATE) >= " + value + ")");
        }
        if (filter != null && !filter.isBlank()) {
            terms.add("(" + filter + ")");
        }
        StringBuilder sql = new StringBuilder("NOT EXISTS (SELECT 1 FROM ").append(quote(table))
                                                                           .append(" as ")
                                                                           .append(alias);
        for (Join join : innerJoins.values()) {
            sql.append(' ')
               .append(join.type)
               .append(" JOIN ")
               .append(quote(join.table))
               .append(" as ")
               .append(join.alias)
               .append(" ON ")
               .append(join.on);
        }
        return sql.append(" WHERE ")
                  .append(String.join(" AND ", terms))
                  .append(')')
                  .toString();
    }

    /**
     * The source side of a {@code notExists:} pair: a bare to-one of the source is its foreign key (not
     * the label a dimension shows), anything else - an own field, a one-hop {@code Relation.field} or
     * {@code Relation.Relation} - resolves like a dimension, its join registered on the report query.
     */
    private static String notExistsSourceColumn(IntentGenerationContext context, IntentModel model, EntityIntent source, String baseAlias,
            String path, Map<String, Join> joins) {
        if (path.indexOf('.') < 0 && fieldByName(source, path) == null && relationByName(source, path) != null) {
            return baseAlias + "." + quote(column(source.getName(), path));
        }
        ColumnRef ref = resolve(context, model, source, baseAlias, path);
        if (ref.join != null) {
            joins.putIfAbsent(ref.join.alias, ref.join);
        }
        return ref.qualified();
    }

    /**
     * The six balance totals - opening / period / closing debit and credit sums around the runtime
     * {@code :fromDate}/{@code :toDate} window. Opening is strictly before {@code fromDate}, the period
     * is inclusive of both bounds, closing is everything up to and including {@code toDate} - so
     * opening + period = closing for every row. The date and the two amounts resolve like any dimension
     * ({@code relation.field} joins), the window bounds are the named parameters the generated
     * repository binds from the request (or the all-time defaults).
     */
    /**
     * The day thresholds of an {@code ageing(field, [30, 60, 90])} dimension, in the authored order.
     * The parser has already rejected anything but ascending positive integers, so this stays lenient:
     * a value that still does not parse is skipped rather than failing the whole generation.
     *
     * @param raw the comma-separated threshold list
     * @return the thresholds
     */
    private static List<Integer> ageingThresholds(String raw) {
        List<Integer> thresholds = new ArrayList<>();
        for (String threshold : raw.split(",")) {
            try {
                thresholds.add(Integer.valueOf(threshold.trim()));
            } catch (NumberFormatException ex) {
                LOGGER.warn("Skipping non-numeric ageing threshold [{}]", LoggedValue.of(threshold.trim()), ex);
            }
        }
        return thresholds;
    }

    /**
     * The ageing bucket as a portable {@code CASE}: a row falls in the first bucket whose boundary it
     * is still newer than, so {@code [30, 60, 90]} yields {@code 0-30} / {@code 31-60} / {@code 61-90}
     * / {@code 90+}. A null date is bucketed as {@code n/a} rather than falling into the oldest bucket,
     * which would misreport it as maximally overdue.
     *
     * @param qualified the qualified date column
     * @param thresholds the ascending day thresholds
     * @return the CASE expression
     */
    private static String ageingExpression(String qualified, List<Integer> thresholds) {
        StringBuilder expression = new StringBuilder("CASE WHEN ").append(qualified)
                                                                  .append(" IS NULL THEN 'n/a'");
        int previous = 0;
        for (Integer threshold : thresholds) {
            expression.append(" WHEN ")
                      .append(qualified)
                      .append(" > CURRENT_DATE - INTERVAL '")
                      .append(threshold)
                      .append("' DAY THEN '")
                      .append(previous == 0 ? "0" : String.valueOf(previous + 1))
                      .append('-')
                      .append(threshold)
                      .append('\'');
            previous = threshold;
        }
        return expression.append(" ELSE '")
                         .append(previous)
                         .append("+' END")
                         .toString();
    }

    /**
     * What an aging report adds to the query besides its bucket columns: the as-of parameter it
     * declares on its own behalf, and the conditions that keep only the documents open on that date.
     */
    private record AgingQuery(String asOfName, List<Map<String, Object>> conditions) {
    }

    /**
     * The aging buckets (dirigible #7888) - one {@code SUM} column per bucket of days past due as of
     * the {@code :asOf} date, then the {@code Open Amount} they add up to. Every document lands in
     * exactly one bucket, so the buckets of each row reconcile with its open amount:
     * <ul>
     * <li>{@code Not Yet Due} - due ON or after the as-of date, or with no due date at all (it cannot
     * be past one). The day a document falls due it is not late yet (dirigible #9108), as in a
     * {@code due < CURRENT_DATE} overdue list.</li>
     * <li>{@code Overdue a-b} - {@code a} to {@code b} days past due, inclusive; the first bucket
     * starts at ONE day, the day after the due date ({@code Overdue 1-30}).</li>
     * <li>{@code Overdue n+} - more than the last threshold.</li>
     * </ul>
     * The day arithmetic is expressed as DATE BOUNDARIES ({@code due >= asOf - INTERVAL 'n' DAY}), like
     * the {@code ageing(...)} dimension, because {@code asOf - due} is an integer on PostgreSQL but an
     * INTERVAL on H2. A timestamp due is compared as its date.
     *
     * @return the parameter and conditions the query binds besides the columns
     */
    private static AgingQuery addAgingMeasures(IntentGenerationContext context, IntentModel model, EntityIntent source, String baseAlias,
            ReportIntent report, Map<String, Join> joins, List<Map<String, Object>> columns) {
        ReportAgingIntent aging = report.getAging();
        // A union's members map their own due, amount and date onto the union's columns (#7946).
        boolean union = report.isUnion();
        ColumnRef due = resolve(context, model, source, baseAlias, union ? ReportUnion.DUE
                : aging.getDue()
                       .trim());
        registerJoin(joins, due);
        ColumnRef amountColumn = null;
        StringBuilder amount = new StringBuilder();
        List<ReportAgingIntent.AmountTerm> terms =
                union ? List.of(new ReportAgingIntent.AmountTerm(1, ReportUnion.AMOUNT)) : aging.getAmountTerms();
        for (ReportAgingIntent.AmountTerm term : terms) {
            ColumnRef ref = resolve(context, model, source, baseAlias, term.path());
            registerJoin(joins, ref);
            if (amountColumn == null) {
                amountColumn = ref;
                amount.append(term.sign() < 0 ? "-" : "");
            } else {
                amount.append(term.sign() < 0 ? " - " : " + ");
            }
            // A missing paid / credited amount is nothing paid, not an unknown open amount.
            amount.append("COALESCE(")
                  .append(ref.qualified())
                  .append(", 0)");
        }
        String open = amount.toString();
        String asOfName = aging.getAsOfName();
        String asOf = "CAST(:" + asOfName + " AS DATE)";
        String dueDate = "TIMESTAMP".equals(due.reportType) ? "CAST(" + due.qualified() + " AS DATE)" : due.qualified();

        addAgingColumn(columns, amountColumn, AGING_NOT_YET_DUE, dueDate + " IS NULL OR " + dueDate + " >= " + asOf, open);
        int previous = 0;
        String newerBound = dueDate + " < " + asOf;
        for (Integer threshold : aging.getThresholds()) {
            String olderBound = dueDate + " >= " + asOf + " - INTERVAL '" + threshold + "' DAY";
            addAgingColumn(columns, amountColumn, AGING_OVERDUE + " " + (previous + 1) + "-" + threshold, newerBound + " AND " + olderBound,
                    open);
            newerBound = dueDate + " < " + asOf + " - INTERVAL '" + threshold + "' DAY";
            previous = threshold;
        }
        addAgingColumn(columns, amountColumn, AGING_OVERDUE + " " + previous + "+", newerBound, open);
        columns.add(column(amountColumn.tableAlias, AGING_OPEN_AMOUNT, amountColumn.physicalColumn, "DECIMAL", "SUM", false, open));

        // Only the documents open on the as-of date: a settled one adds nothing to any bucket, and a
        // counterparty with nothing open would otherwise list as a row of zeros. A credit balance
        // (overpaid) is open too - it is the opposite sign, not zero.
        List<Map<String, Object>> conditions = new ArrayList<>();
        conditions.add(condition("(" + open + ")", "<>", "0"));
        String documentDateField;
        if (union) {
            documentDateField = fieldByName(source, ReportUnion.DATE) == null ? null : ReportUnion.DATE;
        } else {
            documentDateField = aging.getDate() == null || aging.getDate()
                                                                .isBlank() ? null
                                                                        : aging.getDate()
                                                                               .trim();
        }
        if (documentDateField != null) {
            ColumnRef date = resolve(context, model, source, baseAlias, documentDateField);
            registerJoin(joins, date);
            String documentDate = "TIMESTAMP".equals(date.reportType) ? "CAST(" + date.qualified() + " AS DATE)" : date.qualified();
            // A document issued after the as-of date was not open on it yet.
            conditions.add(condition(documentDate, "<=", asOf));
        }
        return new AgingQuery(asOfName, conditions);
    }

    /** A union report's logical source and the view that is its table (dirigible #7946). */
    private record UnionPrepared(EntityIntent entity, ViewArtifact view) {
    }

    /**
     * A report's {@code union:} (dirigible #7946) as a parameter-free {@code UNION ALL} view - one arm
     * per member, every arm selecting the same logical columns ({@code source}, then
     * {@code counterparty} and the pass-through to-one {@code columns:}, {@code date}, {@code due}
     * where the members declare them, then {@code amount}) under the view's own column names - and the
     * logical entity the report then reads that view as.
     *
     * <p>
     * Each arm carries what belongs to its member and to nothing else: the member's {@code filter}, and
     * the lifecycle scope of the member's own status - a draft invoice is not a receivable, whichever
     * document type it is. The dates are cast to {@code DATE}, so a timestamp member and a date member
     * share a column; the amount is the member's signed sum with every missing term read as zero.
     */
    private static UnionPrepared prepareUnion(IntentGenerationContext context, IntentModel model, ReportIntent report, boolean aggregated) {
        Map<String, ReportUnion.Target> targets = new LinkedHashMap<>();
        for (String column : ReportUnion.toOneColumns(model, report)) {
            targets.put(column, unionTarget(context, model, report, column));
        }
        Map<String, FieldIntent> scalars = ReportUnion.scalarColumns(model, report);
        EntityIntent entity = ReportUnion.entity(report, targets, scalars);
        List<String> arms = new ArrayList<>();
        for (ReportUnionMemberIntent member : report.getUnion()) {
            arms.add(member.isCrossModel() ? crossModelUnionArm(context, model, report, member, targets, scalars, aggregated)
                    : unionArm(context, model, report, member, targets, scalars, aggregated));
        }
        String viewName = IntentNaming.tableName(context, report.getName()) + "_UNION";
        return new UnionPrepared(entity, new ViewArtifact(report.getName() + "Union.view", viewName, String.join("\nUNION ALL\n", arms)));
    }

    /**
     * What one of the union's to-one columns - its {@code counterparty}, or a pass-through
     * {@code columns:} entry (#8619) - points at: the target of a same-model member's relation (its own
     * or one hop away), or - when every member mapping it lives in another model - the entity those
     * members' relation references, provided this model declares it too.
     *
     * @return the target
     */
    private static ReportUnion.Target unionTarget(IntentGenerationContext context, IntentModel model, ReportIntent report, String column) {
        RelationIntent relation = ReportUnion.sameModelRelation(model, report, column);
        if (relation != null) {
            return new ReportUnion.Target(relation.getTo(), relation.isCrossModel() ? relation.getModel() : null);
        }
        for (ReportUnionMemberIntent member : report.getUnion()) {
            String path = ReportUnion.mapping(member, column);
            if (!member.isCrossModel() || path == null) {
                continue;
            }
            Map<String, String> relations = unionMemberInfo(context, model, member).propertyRelations();
            String to = relations == null ? null : relations.get(IntentNaming.pascalCase(path));
            if (to != null && entityByName(model, to) != null) {
                return new ReportUnion.Target(to, null);
            }
        }
        throw new IntentValidationException(List.of("report [" + report.getName() + "] union " + column
                + " cannot be resolved - no member of this model names it, and the entity the other models'"
                + " members point at is not declared here. Add a member of this model, or declare the " + column + " entity here."));
    }

    /** One same-model member's arm of the union view. */
    private static String unionArm(IntentGenerationContext context, IntentModel model, ReportIntent report, ReportUnionMemberIntent member,
            Map<String, ReportUnion.Target> targets, Map<String, FieldIntent> scalars, boolean aggregated) {
        String name = member.getSource()
                            .trim();
        EntityIntent entity = entityByName(model, name);
        String alias = tableAlias(name);
        Map<String, Join> joins = new LinkedHashMap<>();
        Function<String, String> qualify = path -> {
            ColumnRef ref = resolve(context, model, entity, alias, path);
            registerJoin(joins, ref);
            return ref.qualified();
        };
        FieldIntent primaryKey = primaryKeyOf(entity);
        RelationIntent entryRelation = documentRelation(entity, member.getDate());
        List<Map<String, Object>> columns = unionColumns(report, member, targets, scalars, alias, name, qualify,
                entryRelation == null ? null : alias + "." + quote(column(name, entryRelation.getName())),
                primaryKey == null ? null : alias + "." + quote(column(name, primaryKey.getName())));
        String filter = buildWhere(context, model, entity, alias, joins, member.getFilter());
        RelationIntent status = LifecycleStages.statusRelation(entity);
        Map<String, Object> scope = status != null && mentionsWord(member.getFilter(), status.getName()) ? null
                : scopeCondition(context, model, entity, alias, report, aggregated);
        return buildQuery(IntentNaming.tableName(context, name), alias, joinRows(joins), columns, rawWhere(filter, scope, null));
    }

    /**
     * One member's arm when the member is owned by another model: its table and status classification
     * come from the owner's resolved {@code .model}, its columns follow the platform's naming
     * convention - the same convention a cross-model {@code relation.field} reference already relies on
     * - and every field it names is checked against the owner's properties, which is the only place
     * they are known.
     */
    private static String crossModelUnionArm(IntentGenerationContext context, IntentModel model, ReportIntent report,
            ReportUnionMemberIntent member, Map<String, ReportUnion.Target> targets, Map<String, FieldIntent> scalars, boolean aggregated) {
        String name = member.getSource()
                            .trim();
        CrossModelSupport.TargetInfo info = unionMemberInfo(context, model, member);
        String alias = tableAlias(name);
        String subject = "report [" + report.getName() + "] union member [" + name + "] of model [" + member.getModel()
                                                                                                            .trim()
                + "]";
        Function<String, String> qualify = field -> {
            requireProperty(info, subject, field);
            return alias + "." + quote(column(name, field));
        };
        for (Map.Entry<String, ReportUnion.Target> target : targets.entrySet()) {
            if (info.propertyRelations() == null) {
                break;
            }
            String path = ReportUnion.mapping(member, target.getKey());
            requireProperty(info, subject, path);
            String to = info.propertyRelations()
                            .get(IntentNaming.pascalCase(path));
            if (!target.getValue()
                       .to()
                       .equals(to)) {
                throw new IntentValidationException(List
                                                        .of(subject + " " + target.getKey() + " [" + path + "] points at [" + to
                                                                + "], but the union's " + target.getKey() + " is [" + target.getValue()
                                                                                                                            .to()
                                                                + "] - every member must name the same entity"));
            }
        }
        List<Map<String, Object>> columns =
                unionColumns(report, member, targets, scalars, alias, name, qualify, null, alias + "." + quote(info.keyColumn()));
        String filter = crossModelFilter(info, alias, name, member.getFilter());
        String scope = crossModelScope(context, report, member, info, alias, aggregated);
        String where = scope == null ? filter : filter == null ? scope : "(" + filter + ") AND " + scope;
        return buildQuery(info.tableDataName(), alias, List.of(), columns, where);
    }

    /** The owner-model facts of a cross-model union member. */
    private static CrossModelSupport.TargetInfo unionMemberInfo(IntentGenerationContext context, IntentModel model,
            ReportUnionMemberIntent member) {
        String alias = member.getModel()
                             .trim();
        for (UsesIntent uses : model.getUses()) {
            if (alias.equals(uses.getModel())) {
                return CrossModelSupport.resolve(context, uses, member.getSource()
                                                                      .trim());
            }
        }
        // The parser refuses an alias the model does not use; reaching here means an unvalidated model.
        throw new IntentValidationException(List.of("union member [" + member.getSource() + "] uses unknown model alias [" + alias + "]"));
    }

    private static void requireProperty(CrossModelSupport.TargetInfo info, String subject, String field) {
        if (info.propertyNames() != null && !info.propertyNames()
                                                 .contains(IntentNaming.pascalCase(field))) {
            throw new IntentValidationException(List.of(subject + " has no property [" + field + "]"));
        }
    }

    /**
     * The logical columns of one arm, in the order every arm selects them, aliased with the view's own
     * column names.
     *
     * @param scalars the union's scalar columns (dirigible #9567) - the member's field, or a NULL of
     *        the column's type where it maps none
     * @param qualify a member field path to its qualified column
     * @param entryKey the member's document key column, or null when its date does not hang off a
     *        document
     * @param lineKey the member's primary key column - the last ordering key of a ledger's running
     *        balance
     */
    private static List<Map<String, Object>> unionColumns(ReportIntent report, ReportUnionMemberIntent member,
            Map<String, ReportUnion.Target> targets, Map<String, FieldIntent> scalars, String alias, String name,
            Function<String, String> qualify, String entryKey, String lineKey) {
        String union = report.getName();
        List<Map<String, Object>> columns = new ArrayList<>();
        columns.add(unionColumn(union, ReportUnion.SOURCE, "CAST(" + sqlLiteral(name) + " AS " + LEDGER_TEXT_TYPE + ")"));
        for (String column : targets.keySet()) {
            // The member's own to-one is its foreign key column; one hop away (#8619) it is the hop
            // target's foreign key, read over the hop's join - the column `qualify` resolves it to.
            String path = ReportUnion.mapping(member, column);
            String expression = path.indexOf('.') < 0 ? alias + "." + quote(column(name, path)) : qualify.apply(path);
            columns.add(unionColumn(union, column, expression));
        }
        scalars.forEach((column, typed) -> {
            String path = ReportUnion.mapping(member, column);
            columns.add(unionColumn(union, column,
                    path == null ? "CAST(NULL AS " + IntentEntities.sqlType(typed.getType()) + ")" : qualify.apply(path)));
        });
        if (ReportUnion.declares(report, ReportUnionMemberIntent::getDate)) {
            columns.add(unionColumn(union, ReportUnion.DATE, dateExpression(member.getDate(), qualify)));
        }
        if (ReportUnion.declares(report, ReportUnionMemberIntent::getDue)) {
            columns.add(unionColumn(union, ReportUnion.DUE, "CAST(" + qualify.apply(member.getDue()
                                                                                          .trim())
                    + " AS DATE)"));
        }
        if (ReportUnion.hasOpeningRegister(report) || report.isLedger()) {
            columns.add(unionColumn(union, ReportUnion.OPENING, member.isOpening() ? "CAST(1 AS INTEGER)" : "CAST(0 AS INTEGER)"));
        }
        if (report.isLedgerKind()) {
            String debit = signedSum(member.getDebit(), qualify);
            String credit = signedSum(member.getCredit(), qualify);
            if (report.isBalance() && report.hasCorrespondence()) {
                // Exact in every arm, a double and another model's amount included: a document's total less
                // one of its lines has to be the total of the others (isExact).
                debit = "CAST(" + debit + " AS " + ALLOCATION_TYPE + ")";
                credit = "CAST(" + credit + " AS " + ALLOCATION_TYPE + ")";
            }
            columns.add(unionColumn(union, ReportUnion.DEBIT, debit));
            columns.add(unionColumn(union, ReportUnion.CREDIT, credit));
            if (report.isLedger()) {
                columns.add(unionColumn(union, ReportUnion.ORDINAL, String.valueOf(report.getUnion()
                                                                                         .indexOf(member))));
            }
            if (ReportUnion.readsEntries(report)) {
                columns.addAll(entryColumns(union, entryKey, lineKey));
            }
        } else {
            columns.add(unionColumn(union, ReportUnion.AMOUNT, signedSum(member.getAmount(), qualify)));
        }
        return columns;
    }

    /**
     * The document and the own key of each union row: what {@code kind: ledger} orders its running
     * balance by, after the member's position (dirigible #9336), and what finds a line's counter-side
     * (dirigible #9567). A row of a member without a document has none.
     */
    private static List<Map<String, Object>> entryColumns(String union, String entryKey, String lineKey) {
        return List.of(unionColumn(union, ReportUnion.ENTRY, entryKey == null ? "CAST(NULL AS INTEGER)" : entryKey),
                unionColumn(union, ReportUnion.LINE, lineKey));
    }

    /**
     * The to-one relation a member's {@code date:} path leaves through - the document (journal entry)
     * its line belongs to - or null when the date is an own field or a {@code startOfYear(...)}.
     */
    private static RelationIntent documentRelation(EntityIntent entity, String date) {
        if (date == null || ReportUnion.isStartOfYear(date)) {
            return null;
        }
        String path = date.trim();
        int dot = path.indexOf('.');
        return dot <= 0 ? null : relationByName(entity, path.substring(0, dot));
    }

    /**
     * A member's {@code date:} as a date column: a date field, or {@code startOfYear(<year field>)}
     * (dirigible #8298) - the first day of the year a register keyed by fiscal year opens the books on.
     */
    private static String dateExpression(String date, Function<String, String> qualify) {
        String column = qualify.apply(ReportUnion.datePath(date));
        if (ReportUnion.isStartOfYear(date)) {
            return "CAST(CAST(CAST(" + column + " AS INTEGER) AS VARCHAR(4)) || '-01-01' AS DATE)";
        }
        return "CAST(" + column + " AS DATE)";
    }

    /** A member's signed amount ({@code "total - paid"}) as one SQL expression, each term null-safe. */
    private static String signedSum(String amountTerms, Function<String, String> qualify) {
        StringBuilder amount = new StringBuilder();
        for (ReportAgingIntent.AmountTerm term : ReportAgingIntent.amountTerms(amountTerms)) {
            if (amount.isEmpty()) {
                amount.append(term.sign() < 0 ? "-" : "");
            } else {
                amount.append(term.sign() < 0 ? " - " : " + ");
            }
            amount.append("COALESCE(")
                  .append(qualify.apply(term.path()))
                  .append(", 0)");
        }
        return amount.toString();
    }

    /** One selected column of a union arm - what {@link #buildQuery} reads of a column row. */
    private static Map<String, Object> unionColumn(String union, String logical, String expression) {
        Map<String, Object> column = new LinkedHashMap<>();
        column.put("alias", column(union, logical));
        column.put("expression", expression);
        column.put("aggregate", "NONE");
        return column;
    }

    /**
     * A cross-model member's filter with every name of one of the owner's properties - matched
     * case-insensitively, as an intent field and the owner's PascalCase property differ in case only -
     * rewritten to its qualified column. Quoted literals and dotted names are left alone. Without the
     * owner's property list (no repository to read it from) the filter is kept as written.
     */
    private static String crossModelFilter(CrossModelSupport.TargetInfo info, String alias, String name, String filter) {
        if (filter == null || filter.isBlank()) {
            return null;
        }
        Map<String, String> properties = new java.util.HashMap<>();
        if (info.propertyNames() != null) {
            for (String property : info.propertyNames()) {
                properties.put(property.toLowerCase(Locale.ROOT), property);
            }
        }
        String text = filter.trim();
        StringBuilder out = new StringBuilder(text.length());
        int i = 0;
        while (i < text.length()) {
            char character = text.charAt(i);
            if (character == '\'') {
                int end = text.indexOf('\'', i + 1);
                end = end < 0 ? text.length() : end + 1;
                out.append(text, i, end);
                i = end;
            } else if (isIdentifierStart(character) && (i == 0 || (!isWordCharacter(text.charAt(i - 1)) && text.charAt(i - 1) != '.'))) {
                int end = identifierEnd(text, i);
                String property = properties.get(text.substring(i, end)
                                                     .toLowerCase(Locale.ROOT));
                boolean dotted = end < text.length() && text.charAt(end) == '.';
                out.append(property != null && !dotted ? alias + "." + quote(column(name, property)) : text.substring(i, end));
                i = end;
            } else {
                out.append(character);
                i++;
            }
        }
        return ReportMoments.rewrite(normalizeEqualityOperator(out.toString()));
    }

    /**
     * The lifecycle scope of a cross-model member, from the stage classification its owner model
     * records - the same default as {@link #scopeCondition}: {@code live} for an aggregating report,
     * the report's own {@code scope:} when it declares one, nothing when the member's filter already
     * speaks about its status.
     */
    private static String crossModelScope(IntentGenerationContext context, ReportIntent report, ReportUnionMemberIntent member,
            CrossModelSupport.TargetInfo info, String alias, boolean aggregated) {
        String status = info.statusProperty();
        String name = member.getSource()
                            .trim();
        if (status == null || mentionsWord(member.getFilter(), status)) {
            return null;
        }
        String stage = report.getNormalizedScope();
        if (LifecycleStages.SCOPE_ALL.equals(stage) || (stage == null && !aggregated)) {
            return null;
        }
        Map<String, List<Integer>> stages = info.statusStages() == null ? Map.of() : info.statusStages();
        if (stage == null && stages.isEmpty()) {
            context.addIssue("report [" + report.getName() + "] union member [" + name + "] carries a lifecycle status [" + status
                    + "] its model does not classify with `stage:` - draft, cancelled and voided rows are counted in every total");
            return null;
        }
        stage = stage == null ? LifecycleStages.LIVE : stage;
        List<Integer> ids = stages.get(stage);
        if (ids == null || ids.isEmpty()) {
            context.addIssue("report [" + report.getName() + "] union member [" + name + "] scope [" + stage
                    + "] matches no status of its model - the member is read over every status");
            return null;
        }
        return alias + "." + quote(column(name, status)) + " IN (" + ids.stream()
                                                                        .map(String::valueOf)
                                                                        .collect(Collectors.joining(", "))
                + ")";
    }

    /** Whether the text names the word, case-insensitively - a filter speaking about a status. */
    private static boolean mentionsWord(String text, String word) {
        return text != null && word != null && !word.isBlank()
                && Pattern.compile("\\b" + Pattern.quote(word) + "\\b", Pattern.CASE_INSENSITIVE)
                          .matcher(text)
                          .find();
    }

    /**
     * The balance windows - opening, period, closing - over a date column. Opening is strictly before
     * {@code :fromDate}, the period is inclusive of both bounds, closing is everything up to
     * {@code :toDate}. A row of an opening register (dirigible #9472) is dated the 1 January of its
     * year and opens that year's books: on the day the window starts it is opening, not period, so
     * opening + period = closing holds and an earlier year's window never reaches it.
     *
     * @param date the qualified date column
     * @param flag the qualified opening-register flag column, or null when the union has no register
     * @return opening, period and closing conditions
     */
    private static String[] balanceWindows(String date, String flag) {
        String closing = date + " <= :toDate";
        if (flag == null) {
            return new String[] {date + " < :fromDate", date + " >= :fromDate AND " + closing, closing};
        }
        String register = "(" + flag + " = 1 AND " + date + " = :fromDate)";
        return new String[] {"(" + date + " < :fromDate OR " + register + ")",
                date + " >= :fromDate AND " + closing + " AND NOT " + register, closing};
    }

    /**
     * The condition keeping the lines a balance can count (dirigible #9243): a line dated after the
     * window feeds none of its six totals, so it is neither read nor does it list its account. A line
     * without a date feeds none either.
     *
     * <p>
     * The bound is the later end of the window: {@code :toDate}, except for a window given backwards,
     * whose opening total reaches up to {@code :fromDate}. One plain comparison, so the report editor's
     * builder owns it as a condition row. A {@code CASE}, as not every shipped dialect has
     * {@code GREATEST}; the casts type the parameters where no column does. Neither is ever null: the
     * repository binds the all-time default for a bound the request leaves out.
     *
     * @param date the qualified date column
     * @return the condition row
     */
    private static Map<String, Object> balanceReadCondition(String date) {
        return condition(date, "<=", "CASE WHEN CAST(:toDate AS DATE) < CAST(:fromDate AS DATE) THEN CAST(:fromDate AS DATE)"
                + " ELSE CAST(:toDate AS DATE) END");
    }

    /**
     * The qualified opening-register flag of a union report, registering its join, or null for any
     * other report.
     */
    private static String openingFlag(IntentGenerationContext context, IntentModel model, EntityIntent source, String baseAlias,
            ReportIntent report, Map<String, Join> joins) {
        if (!report.isUnion() || !ReportUnion.hasOpeningRegister(report)) {
            return null;
        }
        ColumnRef flag = resolve(context, model, source, baseAlias, ReportUnion.OPENING);
        registerJoin(joins, flag);
        return flag.qualified();
    }

    private static void addAgingColumn(List<Map<String, Object>> columns, ColumnRef amount, String alias, String bucket, String open) {
        String expression = "CASE WHEN " + bucket + " THEN " + open + " ELSE 0 END";
        columns.add(column(amount.tableAlias, alias, amount.physicalColumn, "DECIMAL", "SUM", false, expression));
    }

    private static void addBalanceMeasures(IntentGenerationContext context, IntentModel model, EntityIntent source, String baseAlias,
            ReportIntent report, Map<String, Join> joins, List<Map<String, Object>> columns) {
        ColumnRef date = resolve(context, model, source, baseAlias, report.getDate()
                                                                          .trim());
        registerJoin(joins, date);
        ColumnRef debit = resolve(context, model, source, baseAlias, report.getDebit()
                                                                           .trim());
        registerJoin(joins, debit);
        ColumnRef credit = resolve(context, model, source, baseAlias, report.getCredit()
                                                                            .trim());
        registerJoin(joins, credit);
        String debitAmount = "COALESCE(" + debit.qualified() + ", 0)";
        String creditAmount = "COALESCE(" + credit.qualified() + ", 0)";
        String[] windows = balanceWindows(date.qualified(), openingFlag(context, model, source, baseAlias, report, joins));
        String opening = windows[0];
        String period = windows[1];
        String closing = windows[2];
        addBalanceColumn(columns, debit, opening, debitAmount, "Opening Debit");
        addBalanceColumn(columns, credit, opening, creditAmount, "Opening Credit");
        addBalanceColumn(columns, debit, period, debitAmount, "Debit");
        addBalanceColumn(columns, credit, period, creditAmount, "Credit");
        addBalanceColumn(columns, debit, closing, debitAmount, "Closing Debit");
        addBalanceColumn(columns, credit, closing, creditAmount, "Closing Credit");
    }

    /**
     * Register the {@code correspondence} self-join and resolve its grouping column and the two
     * allocated amounts.
     *
     * <p>
     * The counter-side account is NOT reachable from the source row - it sits on a sibling line of the
     * same journal entry - so the axis is a self-join of the source table on the document the lines
     * share, keyed by the FK of the first hop of {@code date}. The pairing is restricted to the
     * OPPOSITE side (a debit line pairs with the credit lines and vice versa) so no bucket is emitted
     * for a same-side sibling.
     *
     * <p>
     * An amount whose counter side totals zero cannot be shared out: the side is empty, or its lines
     * cancel out, a line and its reversal in one entry (dirigible #9839). Such an amount stays whole,
     * once, in the bucket without a counter-account - the row where the line is joined to ITSELF. That
     * row is what a line carrying both amounts needs when only one of them has a side to face. The join
     * is still LEFT, for a line without a document and for one without any amount.
     */
    private static CorrespondenceAxis correspondenceAxis(IntentGenerationContext context, IntentModel model, EntityIntent source,
            String baseAlias, String baseTable, ReportIntent report, ColumnRef debit, ColumnRef credit, Map<String, Join> joins) {
        String correspondent = source.getName() + CORRESPONDENT_SUFFIX;
        String documentColumn = quote(documentColumn(source, report));
        String keyColumn = quote(keyColumn(source, report));
        String lineDebit = correspondenceAmount(source, report.getDebit(), baseAlias, debit);
        String lineCredit = correspondenceAmount(source, report.getCredit(), baseAlias, credit);
        String counterDebit = correspondenceAmount(source, report.getDebit(), correspondent, debit);
        String counterCredit = correspondenceAmount(source, report.getCredit(), correspondent, credit);
        // What the OTHER lines of the document total on each side: the document's total less this line's.
        String othersDebit = DOCUMENT_TOTALS + "." + quote(DOCUMENT_TOTALS_DEBIT) + " - " + lineDebit;
        String othersCredit = DOCUMENT_TOTALS + "." + quote(DOCUMENT_TOTALS_CREDIT) + " - " + lineCredit;

        String facesCredit = sideTotal(source, report, report.getCredit(), othersCredit);
        String facesDebit = sideTotal(source, report, report.getDebit(), othersDebit);

        String key = correspondent + "." + keyColumn;
        String lineKey = baseAlias + "." + keyColumn;
        String facing = key + " <> " + lineKey;
        String on = correspondent + "." + documentColumn + " = " + baseAlias + "." + documentColumn + " AND ((" + facing + " AND (("
                + lineDebit + " <> 0 AND " + counterCredit + " <> 0 AND " + facesCredit + " <> 0) OR (" + lineCredit + " <> 0 AND "
                + counterDebit + " <> 0 AND " + facesDebit + " <> 0))) OR (" + key + " = " + lineKey + " AND ((" + lineDebit + " <> 0 AND "
                + facesCredit + " = 0) OR (" + lineCredit + " <> 0 AND " + facesDebit + " = 0))))";
        joins.putIfAbsent(correspondent, new Join(baseTable, correspondent, on, CORRESPONDENCE_JOIN_TYPE));

        String path = report.getCorrespondence()
                            .trim();
        ColumnRef bucket = resolve(context, model, source, correspondent, path, CORRESPONDENT_SUFFIX, CORRESPONDENCE_JOIN_TYPE);
        // The row joined to the line itself names no counter-account. The bucket's own join says so, if it
        // has one, and the view exposes a plain column: PostgreSQL has no statistics on a CASE, and grouped
        // the report by a sort on disk instead of a hash.
        UnaryOperator<String> bucketValue = value -> "CASE WHEN " + facing + " THEN " + value + " END";
        if (bucket.join != null) {
            bucket.join = new Join(bucket.join.table, bucket.join.alias, bucket.join.on + " AND " + facing, bucket.join.type);
            bucketValue = UnaryOperator.identity();
        }
        registerJoin(joins, bucket);
        Map<String, Object> bucketColumn = column(bucket.tableAlias, humanize("correspondent " + path.replace('.', ' ')),
                bucket.physicalColumn, bucket.reportType, "NONE", true, bucket.translationExpression());
        // A debit line corresponds with the CREDIT side of its document, so its share of a bucket is
        // that bucket's credit over the document's total credit - and vice versa.
        return new CorrespondenceAxis(bucket, bucketColumn, bucketValue,
                allocated(lineDebit, counterCredit, othersCredit, facesCredit, facing),
                allocated(lineCredit, counterDebit, othersDebit, facesDebit, facing));
    }

    /**
     * The resolved correspondence axis: the bucket dimension it groups by, the bucket's emitted column
     * row, what turns a column of the bucket into the value the view exposes, and the two allocated
     * amounts.
     */
    private record CorrespondenceAxis(ColumnRef bucket, Map<String, Object> bucketColumn, UnaryOperator<String> bucketValue,
            String allocatedDebit, String allocatedCredit) {
    }

    /** The entry-date column every generated correspondence view exposes - the window's driver. */
    private static final String VIEW_ENTRY_DATE = "ENTRY_DATE";

    /** The opening-register flag a correspondence view over such a union exposes (dirigible #9567). */
    private static final String VIEW_OPENING_REGISTER = "OPENING_REGISTER";

    /**
     * The union's rows inside a correspondence view (dirigible #9567), and their account codes inside a
     * statement's lines view (dirigible #9840). Every generated table and view has an underscore in its
     * name, so none can be this one: H2 reads an existing view rather than a WITH of the same name, and
     * a report's earlier {@code _UNION} view is dropped only after the new view is created.
     */
    private static final String UNION_ROWS = "UnionRows";

    /** The allocated line-level amounts every generated correspondence view exposes. */
    private static final String VIEW_ALLOCATED_DEBIT = "ALLOCATED_DEBIT";
    private static final String VIEW_ALLOCATED_CREDIT = "ALLOCATED_CREDIT";

    /** The suffix of a view column exposing the key a translated dimension's language join matches. */
    private static final String LANGUAGE_KEY_SUFFIX = "_LANGUAGE_KEY";

    /** The suffix of a view column exposing the key a relation dimension groups by (#8102). */
    private static final String KEY_SUFFIX = "_KEY";

    /** The prefix of a view column exposing an authored parameter's comparison target. */
    private static final String PARAMETER_COLUMN_PREFIX = "PARAM_";

    /**
     * Everything the correspondence split hands to the document assembly: the emitted column rows, the
     * (language-only) join rows, the declared parameters and their conditions, the thin query, the view
     * artifact, and the widget dimension index.
     */
    private record CorrespondencePrepared(List<Map<String, Object>> columns, List<Map<String, Object>> joinRows,
            List<Map<String, Object>> parameters, List<Map<String, Object>> conditions, String query, ViewArtifact view,
            Map<String, WidgetDimension> dimensionColumns) {
    }

    /**
     * Split a correspondence balance report at the parameter boundary (dirigible #6938).
     *
     * <p>
     * Everything static - the ledger joins, the counter-side self-join, the proportional allocation
     * with its per-document totals, the report filter and the lifecycle scope - is emitted as the
     * {@code <REPORT>_CORRESPONDENCE} view of ALLOCATED LINE-LEVEL rows, with the entry date as a plain
     * column. The {@code .report} keeps a thin aggregation over that view: the six windowed sums
     * binding {@code :fromDate}/{@code :toDate}, the translation overlay binding {@code :language}
     * (re-keyed onto view-exposed base value + key columns, since a view cannot take a named
     * parameter), and the authored parameters' comparisons over view-exposed target columns. The thin
     * query is built by the same {@link #buildQuery} as every plain report, so the editor's visual
     * builder still owns it.
     *
     * <p>
     * Over a union (dirigible #9567) the source is the union's rows, declared at the head of the view:
     * the counter-side and the document totals are its rows of the same entry. A row without a document
     * - an opening register's - finds neither, so it keeps its full amount in the empty bucket, like a
     * line whose document has nothing on the counter side.
     *
     * @param unionView the union's rows when the report reads a union, or null
     * @return the prepared split, or null when the document of the lines cannot be resolved - the flat
     *         emission then runs without the axis
     */
    private static CorrespondencePrepared prepareCorrespondence(IntentGenerationContext context, IntentModel model, EntityIntent source,
            String baseAlias, String baseTable, ReportIntent report, boolean aggregated, ViewArtifact unionView) {
        if (source == null) {
            return null;
        }
        if (documentColumn(source, report) == null) {
            LOGGER.warn(
                    "Balance report [{}] declares correspondence but its date [{}] does not go through a to-one relation of [{}]"
                            + " - the correspondence axis is skipped",
                    LoggedValue.of(report.getName()), LoggedValue.of(report.getDate()), LoggedValue.of(source.getName()));
            return null;
        }
        Map<String, Join> viewJoins = new LinkedHashMap<>();
        List<ResolvedDimension> dimensions =
                new ArrayList<>(resolveDimensions(context, model, source, baseAlias, report, viewJoins, aggregated));

        ColumnRef date = resolve(context, model, source, baseAlias, report.getDate()
                                                                          .trim());
        registerJoin(viewJoins, date);
        ColumnRef debit = resolve(context, model, source, baseAlias, report.getDebit()
                                                                           .trim());
        registerJoin(viewJoins, debit);
        ColumnRef credit = resolve(context, model, source, baseAlias, report.getCredit()
                                                                            .trim());
        registerJoin(viewJoins, credit);

        CorrespondenceAxis axis = correspondenceAxis(context, model, source, baseAlias, baseTable, report, debit, credit, viewJoins);
        // The bucket is one more grouping dimension - after the authored ones, before the totals. It
        // has no authored expression, so it never resolves a widget pin.
        dimensions.add(new ResolvedDimension(null, axis.bucketColumn(), axis.bucket(), null));

        List<String> viewSelects = new ArrayList<>();
        List<Map<String, Object>> columns = new ArrayList<>();
        Map<String, WidgetDimension> dimensionColumns = new LinkedHashMap<>();
        Map<String, Join> repoJoins = new LinkedHashMap<>();
        Map<String, String> exposedKeys = new LinkedHashMap<>();
        List<Map<String, Object>> keyColumns = new ArrayList<>();
        // The fixed structural columns claim their names first, so a dimension that happens to
        // humanize to one of them takes a suffixed name instead of colliding.
        Set<String> usedNames = new LinkedHashSet<>(List.of(VIEW_ENTRY_DATE, VIEW_ALLOCATED_DEBIT, VIEW_ALLOCATED_CREDIT));
        String openingFlag = openingFlag(context, model, source, baseAlias, report, viewJoins);
        if (openingFlag != null) {
            usedNames.add(VIEW_OPENING_REGISTER);
        }

        for (ResolvedDimension dimension : dimensions) {
            Map<String, Object> emitted = dimension.column();
            String alias = (String) emitted.get("alias");
            String viewColumn = uniqueName(usedNames, columnName(alias));
            ColumnRef ref = dimension.ref();
            UnaryOperator<String> exposed = ref == axis.bucket() ? axis.bucketValue() : UnaryOperator.identity();
            String repoExpression = null;
            if (ref.translationExpression() != null) {
                // The view exposes the BASE value plus the key the translation joins on; the .report
                // re-applies the overlay over them, so :language stays where named parameters belong.
                viewSelects.add(exposed.apply(ref.qualified()) + " as " + quote(viewColumn));
                String keyColumn = exposedKeys.computeIfAbsent(ref.languageKey, key -> {
                    String name = uniqueName(usedNames, viewColumn + LANGUAGE_KEY_SUFFIX);
                    viewSelects.add(exposed.apply(key) + " as " + quote(name));
                    return name;
                });
                String languageAlias = ref.tableAlias + LANGUAGE_TABLE_SUFFIX;
                repoJoins.putIfAbsent(languageAlias,
                        new Join(ref.languageTable, languageAlias,
                                languageAlias + "." + quote(LANGUAGE_ID_COLUMN) + " = " + baseAlias + "." + quote(keyColumn) + " AND "
                                        + languageAlias + "." + quote(LANGUAGE_CODE_COLUMN) + " = " + LANGUAGE_PARAMETER,
                                LANGUAGE_JOIN_TYPE, true));
                repoExpression =
                        "COALESCE(" + languageAlias + "." + quote(ref.languageColumn) + ", " + baseAlias + "." + quote(viewColumn) + ")";
            } else {
                // A computed bucket (month/year/ageing) is parameter-free, so the computation itself
                // moves into the view and the .report groups by the plain column.
                String expression = (String) emitted.get("expression");
                viewSelects.add(exposed.apply(expression != null ? expression : ref.qualified()) + " as " + quote(viewColumn));
            }
            Map<String, Object> column = column(baseAlias, alias, viewColumn, (String) emitted.get("type"), "NONE", true, repoExpression);
            columns.add(column);
            if (ref.key != null) {
                // A relation's key (#8102): the view exposes it - shared with the language join when that
                // matches on the same key - and the .report groups by it without selecting it.
                String keyColumn = exposedKeys.computeIfAbsent(columnTerm(ref.key), key -> {
                    String name = uniqueName(usedNames, viewColumn + KEY_SUFFIX);
                    viewSelects.add(exposed.apply(key) + " as " + quote(name));
                    return name;
                });
                Map<String, Object> grouped =
                        column(baseAlias, (String) ref.key.get("alias"), keyColumn, (String) ref.key.get("type"), "NONE", true);
                grouped.put("select", Boolean.FALSE);
                keyColumns.add(grouped);
            }
            if (dimension.declared() != null) {
                dimensionColumns.put(expressionKey(dimension.declared()), new WidgetDimension(column, dimension.bucket()));
            }
        }

        viewSelects.add(date.qualified() + " as " + quote(VIEW_ENTRY_DATE));
        if (openingFlag != null) {
            viewSelects.add(openingFlag + " as " + quote(VIEW_OPENING_REGISTER));
        }
        viewSelects.add(axis.allocatedDebit() + " as " + quote(VIEW_ALLOCATED_DEBIT));
        viewSelects.add(axis.allocatedCredit() + " as " + quote(VIEW_ALLOCATED_CREDIT));

        String dateColumn = baseAlias + "." + quote(VIEW_ENTRY_DATE);
        String debitColumn = baseAlias + "." + quote(VIEW_ALLOCATED_DEBIT);
        String creditColumn = baseAlias + "." + quote(VIEW_ALLOCATED_CREDIT);
        String[] windows = balanceWindows(dateColumn, openingFlag == null ? null : baseAlias + "." + quote(VIEW_OPENING_REGISTER));
        String opening = windows[0];
        String period = windows[1];
        String closing = windows[2];
        columns.add(windowColumn(baseAlias, VIEW_ALLOCATED_DEBIT, opening, debitColumn, "Opening Debit"));
        columns.add(windowColumn(baseAlias, VIEW_ALLOCATED_CREDIT, opening, creditColumn, "Opening Credit"));
        columns.add(windowColumn(baseAlias, VIEW_ALLOCATED_DEBIT, period, debitColumn, "Debit"));
        columns.add(windowColumn(baseAlias, VIEW_ALLOCATED_CREDIT, period, creditColumn, "Credit"));
        columns.add(windowColumn(baseAlias, VIEW_ALLOCATED_DEBIT, closing, debitColumn, "Closing Debit"));
        columns.add(windowColumn(baseAlias, VIEW_ALLOCATED_CREDIT, closing, creditColumn, "Closing Credit"));
        columns.addAll(keyColumns);

        List<Map<String, Object>> parameters = balanceParameters();
        List<Map<String, Object>> conditions = new ArrayList<>();
        conditions.add(balanceReadCondition(dateColumn));
        for (ReportParameterIntent parameter : report.getParameters()) {
            String name = parameter.getName();
            String target = parameter.getNormalizedTarget();
            String operation = SQL_OPERATIONS.get(parameter.getNormalizedOp());
            if (name == null || name.isBlank() || target == null || operation == null) {
                LOGGER.warn("Skipping incomplete parameter [{}] of report [{}]", LoggedValue.of(name), LoggedValue.of(report.getName()));
                continue;
            }
            ColumnRef ref = parameterTarget(context, model, source, baseAlias, report, parameter);
            // Only the entity join: the comparison reads the base value, like parameterConditions.
            if (ref.join != null) {
                viewJoins.putIfAbsent(ref.join.alias, ref.join);
            }
            boolean timestamp = "TIMESTAMP".equals(ref.reportType);
            String type = timestamp ? DATE_TYPE : ref.reportType;
            String left = timestamp ? "CAST(" + ref.qualified() + " AS DATE)" : ref.qualified();
            if (ref.nullable) {
                left = "COALESCE(" + left + ", " + emptyLiteral(type, operation) + ")";
            }
            // The whole left side is static, so it is baked into the view; the .report compares the
            // exposed column against the named marker - a plain condition row the builder owns.
            String viewColumn = uniqueName(usedNames, PARAMETER_COLUMN_PREFIX + IntentNaming.upperSnake(name.trim()));
            boolean like = LIKE_OPERATION.equals(operation);
            // A like search ignores case, as the list search and the report page's filter do (#8431, #9560).
            viewSelects.add((like ? "LOWER(" + left + ")" : left) + " as " + quote(viewColumn));
            String marker = ":" + name.trim();
            String right = like ? "'%' || LOWER(" + marker + ") || '%'" : marker;
            conditions.add(condition(baseAlias + "." + quote(viewColumn), operation, right));
            parameters.add(reportParameter(name.trim(), type, initialValue(parameter, type, operation)));
        }

        // The report filter and the lifecycle scope are static predicates over the base tables, so
        // they restrict the view itself - the .report's WHERE keeps only the parameter bindings.
        String filter = buildWhere(context, model, source, baseAlias, viewJoins, report.getFilter());
        Map<String, Object> scope = scopeCondition(context, model, source, baseAlias, report, aggregated);
        List<Map<String, Object>> staticConditions = conditions(filter, scope);
        String viewWhere = staticConditions == null ? rawWhere(filter, scope, null)
                : (staticConditions.isEmpty() ? null : predicate(staticConditions));

        StringBuilder view = new StringBuilder();
        if (unionView != null) {
            view.append("WITH ")
                .append(quote(baseTable))
                .append(" AS (")
                .append(unionView.query())
                .append(")\n");
        }
        view.append("SELECT ")
            .append(String.join(", ", viewSelects));
        view.append("\nFROM ")
            .append(quote(baseTable))
            .append(" as ")
            .append(baseAlias);
        // First, as the self-join reads the totals.
        view.append(documentTotalsJoin(source, baseAlias, baseTable, report, debit, credit));
        for (Join join : viewJoins.values()) {
            if (join.language) {
                // A view cannot bind :language - the overlay is re-keyed onto the view above.
                continue;
            }
            view.append('\n')
                .append(join.type)
                .append(" JOIN ")
                .append(quote(join.table))
                .append(" as ")
                .append(join.alias)
                .append(" ON ")
                .append(join.on);
        }
        if (viewWhere != null && !viewWhere.isBlank()) {
            view.append("\nWHERE ")
                .append(viewWhere);
        }

        String viewName = IntentNaming.tableName(context, report.getName()) + "_CORRESPONDENCE";
        List<Map<String, Object>> joinRows = joinRows(repoJoins);
        String query = buildQuery(viewName, baseAlias, joinRows, columns, predicate(conditions));
        ViewArtifact artifact = new ViewArtifact(report.getName() + "Correspondence.view", viewName, view.toString());
        return new CorrespondencePrepared(columns, joinRows, parameters, conditions, query, artifact, dimensionColumns);
    }

    /** One of the six windowed totals over the view's allocated amounts. */
    private static Map<String, Object> windowColumn(String baseAlias, String name, String window, String amount, String alias) {
        return column(baseAlias, alias, name, "DECIMAL", "SUM", false, "CASE WHEN " + window + " THEN " + amount + " ELSE 0 END");
    }

    /** A view column name from a display alias: upper-cased, spaces to underscores. */
    private static String columnName(String alias) {
        return alias.trim()
                    .toUpperCase(Locale.ROOT)
                    .replace(' ', '_');
    }

    /** The candidate name, numbered until unused; the winner is recorded as used. */
    private static String uniqueName(Set<String> used, String candidate) {
        String name = candidate;
        int counter = 2;
        while (!used.add(name)) {
            name = candidate + "_" + counter++;
        }
        return name;
    }

    /** The alias of the per-document totals a correspondence view joins, and its columns. */
    private static final String DOCUMENT_TOTALS = "DocumentTotals";
    private static final String DOCUMENT_TOTALS_DOCUMENT = "DOCUMENT";
    private static final String DOCUMENT_TOTALS_DEBIT = "TOTAL_DEBIT";
    private static final String DOCUMENT_TOTALS_CREDIT = "TOTAL_CREDIT";

    /**
     * Both totals of every document, computed once (dirigible #9243) and joined to its lines - summed
     * per line they were most of the general ledger's time. The document's total less the line's own
     * amount is what the other lines total, the denominator of the allocation. It sums over ALL the
     * lines: a same-side sibling contributes 0 to the counter side. It deliberately carries neither the
     * report filter nor the lifecycle scope: the denominator is a fact about the document, not about
     * the window.
     *
     * <p>
     * A LEFT join, as a line without a document keeps its full amount.
     */
    private static String documentTotalsJoin(EntityIntent source, String baseAlias, String baseTable, ReportIntent report, ColumnRef debit,
            ColumnRef credit) {
        String alias = source.getName() + DOCUMENT_TOTAL_SUFFIX;
        String documentColumn = quote(documentColumn(source, report));
        return "\nLEFT JOIN (SELECT " + alias + "." + documentColumn + " as " + quote(DOCUMENT_TOTALS_DOCUMENT) + ", SUM("
                + correspondenceAmount(source, report.getDebit(), alias, debit) + ") as " + quote(DOCUMENT_TOTALS_DEBIT) + ", SUM("
                + correspondenceAmount(source, report.getCredit(), alias, credit) + ") as " + quote(DOCUMENT_TOTALS_CREDIT) + " FROM "
                + quote(baseTable) + " as " + alias + " GROUP BY " + alias + "." + documentColumn + ") as " + DOCUMENT_TOTALS + " ON "
                + DOCUMENT_TOTALS + "." + quote(DOCUMENT_TOTALS_DOCUMENT) + " = " + baseAlias + "." + documentColumn;
    }

    /**
     * One side's amount of a line as the correspondence axis reads it. A {@code double} is read at the
     * allocation's scale, so that a document's total less one of its lines is what the others total.
     *
     * @param field the report's debit or credit field
     * @param alias the alias of the line
     * @param amount the field's column
     */
    private static String correspondenceAmount(EntityIntent source, String field, String alias, ColumnRef amount) {
        String value = "COALESCE(" + alias + "." + quote(amount.physicalColumn) + ", 0)";
        return isExact(source, field) ? value : "CAST(" + value + " AS " + ALLOCATION_TYPE + ")";
    }

    /**
     * What a side totals, to compare with zero. Amounts read off a {@code double} carry a remainder of
     * their own - three thirds of 10 and their reversal leave a 1E-12 - so their total is rounded to
     * {@link #REMAINDER_DECIMALS}. A union casts its members' amounts, whatever they are stored as.
     */
    private static String sideTotal(EntityIntent source, ReportIntent report, String field, String total) {
        return report.isUnion() || !isExact(source, field) ? "ROUND(" + total + ", " + REMAINDER_DECIMALS + ")" : total;
    }

    /** Whether an amount field is stored exactly; a {@code double} is not. */
    private static boolean isExact(EntityIntent source, String field) {
        FieldIntent amount = fieldByName(source, field.trim());
        return amount != null && !"double".equalsIgnoreCase(amount.getType());
    }

    /**
     * The FK column on the source that groups its lines into one document - the first hop of the
     * balance {@code date}, which is the relation to the journal entry / voucher. A union exposes its
     * members' as a column of its own. Null when the date is not such a path (the parser rejects that
     * combination; generation only has to stay quiet).
     */
    private static String documentColumn(EntityIntent source, ReportIntent report) {
        if (report.isUnion()) {
            return column(source.getName(), ReportUnion.ENTRY);
        }
        String date = report.getDate() == null ? ""
                : report.getDate()
                        .trim();
        int dot = date.indexOf('.');
        if (dot <= 0) {
            return null;
        }
        RelationIntent relation = relationByName(source, date.substring(0, dot));
        return relation == null ? null : column(source.getName(), relation.getName());
    }

    /**
     * The source's primary-key column - how a line is excluded from its own correspondent bucket - or
     * the column a union exposes its members' keys as.
     */
    private static String keyColumn(EntityIntent source, ReportIntent report) {
        if (report.isUnion()) {
            return column(source.getName(), ReportUnion.LINE);
        }
        FieldIntent primaryKey = primaryKeyOf(source);
        return column(source.getName(), primaryKey == null ? "id" : primaryKey.getName());
    }

    /**
     * One line's amount on the row of one counter-side line of its document: the amount times that
     * line's share ({@code counter / total}) - written as a product BEFORE the division so the result
     * carries no avoidable rounding.
     *
     * <p>
     * A row without a counter-side line holds the amount whole when there is no total to share it over,
     * and nothing when there is. That keeps the promise of this report shape: each account's totals
     * across its correspondence buckets add up to the figures the plain balance report shows for the
     * same window.
     *
     * @param total what the counter side totals
     * @param comparedTotal the same total as {@link #sideTotal} compares it with zero
     * @param facing the predicate of a row pairing the line with a counter-side one
     */
    private static String allocated(String amount, String counter, String total, String comparedTotal, String facing) {
        String divisor =
                comparedTotal.equals(total) ? "NULLIF(" + total + ", 0)" : "CASE WHEN " + comparedTotal + " <> 0 THEN " + total + " END";
        return "CASE WHEN " + facing + " THEN COALESCE(CAST(" + amount + " AS " + ALLOCATION_TYPE + ") * " + counter + " / " + divisor
                + ", 0) WHEN " + comparedTotal + " <> 0 THEN 0 ELSE " + amount + " END";
    }

    private static void addBalanceColumn(List<Map<String, Object>> columns, ColumnRef amount, String window, String amountExpression,
            String alias) {
        // COALESCE the amount: a one-sided ledger line (the exactlyOne debit/credit shape) holds
        // NULL on the other side, and SUM over all-NULL yields NULL instead of the 0 a balance shows.
        String expression = "CASE WHEN " + window + " THEN " + amountExpression + " ELSE 0 END";
        columns.add(column(amount.tableAlias, alias, amount.physicalColumn, "DECIMAL", "SUM", false, expression));
    }

    /**
     * The balance window as declared {@code .report} parameters, in the report editor's {@code {name,
     * type, initial}} shape the generated repository already binds. The defaults make an
     * unparameterized call return the all-time balance (empty opening, everything in the period).
     */
    private static List<Map<String, Object>> balanceParameters() {
        List<Map<String, Object>> parameters = new ArrayList<>();
        parameters.add(reportParameter("fromDate", DATE_TYPE, NEUTRAL_FROM_DATE));
        parameters.add(reportParameter("toDate", DATE_TYPE, NEUTRAL_TO_DATE));
        return parameters;
    }

    /**
     * The report's authored {@code parameters:} as the {@code WHERE} terms that bind them, appending
     * each one's declaration to {@code parameters} on the way.
     *
     * <p>
     * A parameter is bound on EVERY call - the generated repository falls back to the declared
     * {@code initial} when the request carries no value - so a term is a plain binary comparison
     * against a named marker and the neutral case is expressed by the default, not by a nullable
     * predicate. That keeps each term representable as a structured {@code conditions} row, so
     * declaring a parameter cannot park the report in the editor's free-style mode.
     *
     * <p>
     * A {@code timestamp} target is compared as a DATE ({@code CAST(col AS DATE)}): the input is a date
     * picker, and comparing the raw instant against midnight of the chosen day would silently drop that
     * day's rows from a {@code le} bound. A {@code like} parameter matches anywhere in the value,
     * ignoring case ({@code LOWER(col) LIKE '%' || LOWER(:p) || '%'}), which is also what makes the
     * empty default match every row. A NULLABLE target is read through {@link #emptyLiteral} - without
     * it a row holding no value in the target column would drop out of the report the moment a
     * parameter is declared, before the user sets anything, which is the opposite of what the neutral
     * default promises.
     *
     * <p>
     * A target the report shows translated is compared with the same {@code COALESCE} the column
     * selects (dirigible #9610): the reader types what they read, so the search matches the translation
     * in their language. The author's {@code filter:} and {@code scope:} stay on the base column, where
     * translating a value cannot change what they match.
     *
     * @param context the generation context
     * @param model the intent model
     * @param source the report's source entity
     * @param baseAlias the base table alias
     * @param report the report
     * @param joins the collected joins - a parameter over a {@code relation.field} path joins like a
     *        dimension
     * @param parameters the collecting parameter declarations
     * @return the parameter conditions, in the authored order
     */
    private static List<Map<String, Object>> parameterConditions(IntentGenerationContext context, IntentModel model, EntityIntent source,
            String baseAlias, ReportIntent report, Map<String, Join> joins, List<Map<String, Object>> parameters) {
        List<Map<String, Object>> conditions = new ArrayList<>();
        for (ReportParameterIntent parameter : report.getParameters()) {
            String name = parameter.getName();
            String target = parameter.getNormalizedTarget();
            String operation = SQL_OPERATIONS.get(parameter.getNormalizedOp());
            if (name == null || name.isBlank() || target == null || operation == null) {
                LOGGER.warn("Skipping incomplete parameter [{}] of report [{}]", LoggedValue.of(name), LoggedValue.of(report.getName()));
                continue;
            }
            ColumnRef ref = parameterTarget(context, model, source, baseAlias, report, parameter);
            registerJoin(joins, ref);
            boolean timestamp = "TIMESTAMP".equals(ref.reportType);
            String type = timestamp ? DATE_TYPE : ref.reportType;
            // A translated target is compared as the column shows it (#9610): the reader types what
            // they read. filter: and scope: - written by the author, in the base language - stay on
            // the base column.
            String compared = ref.translationExpression() != null ? ref.translationExpression() : ref.qualified();
            String left = timestamp ? "CAST(" + compared + " AS DATE)" : compared;
            if (ref.nullable) {
                left = "COALESCE(" + left + ", " + emptyLiteral(type, operation) + ")";
            }
            String marker = ":" + name.trim();
            boolean like = LIKE_OPERATION.equals(operation);
            // A like search ignores case, as the list search and the report page's filter do (#8431, #9560).
            String right = like ? "'%' || LOWER(" + marker + ") || '%'" : marker;
            conditions.add(condition(like ? "LOWER(" + left + ")" : left, operation, right));
            parameters.add(reportParameter(name.trim(), type, initialValue(parameter, type, operation)));
        }
        return conditions;
    }

    /**
     * The value a parameter binds when the request carries none - the authored {@code initial} (a
     * relative moment in its canonical spelling, see {@link ReportMoments#canonical}), or the neutral
     * default of the comparisons that have one: a date window bound widens to all time and a
     * {@code like} search to the empty pattern, which matches every value. An {@code eq} selector and a
     * numeric bound have no neutral value; the parser requires their {@code initial}, so an empty one
     * here is a report authored before that check and binds as-is.
     *
     * @param parameter the parameter
     * @param type the parameter's SQL type
     * @param operation the SQL operator it compares with
     * @return the initial value
     */
    private static String initialValue(ReportParameterIntent parameter, String type, String operation) {
        if (parameter.getInitial() != null && !parameter.getInitial()
                                                        .isBlank()) {
            String initial = parameter.getInitial()
                                      .trim();
            // A relative moment (#8506) is carried in its canonical spelling, which the generated
            // repository resolves to a date on every request - never a date frozen here.
            return DATE_TYPE.equals(type) && ReportMoments.isMoment(initial) ? ReportMoments.canonical(initial) : initial;
        }
        if (DATE_TYPE.equals(type) && !LIKE_OPERATION.equals(operation)) {
            return "<=".equals(operation) ? NEUTRAL_TO_DATE : NEUTRAL_FROM_DATE;
        }
        return "";
    }

    /**
     * What a missing value in the target column reads as, so an untouched parameter cannot hide a row:
     * a number counts as zero and a string as empty, both of which the neutral default still matches,
     * and a date as the far end of the window in the direction of the bound. Only a NULLABLE target is
     * coalesced - a required column keeps the plain, index-friendly comparison.
     *
     * @param type the parameter's SQL type
     * @param operation the SQL operator it compares with
     * @return the SQL literal
     */
    private static String emptyLiteral(String type, String operation) {
        if (DATE_TYPE.equals(type)) {
            return "DATE '" + ("<=".equals(operation) ? NEUTRAL_TO_DATE : NEUTRAL_FROM_DATE) + "'";
        }
        return NUMERIC_TYPES.contains(type) ? "0" : "''";
    }

    /**
     * The {@code .report}'s {@code period} block (#8506): the names of the two parameters the period
     * expanded into, the default preset, and each offered preset with the relative moments of its
     * bounds - what the report page resolves when a preset is chosen. Null without a period.
     */
    private static Map<String, Object> period(ReportIntent report) {
        ReportPeriodIntent period = report.getPeriod();
        if (period == null || period.getTarget() == null || period.getTarget()
                                                                  .isBlank()) {
            return null;
        }
        List<Map<String, Object>> presets = new ArrayList<>();
        for (String name : period.getEffectivePresets()) {
            ReportPeriodIntent.Window window = ReportPeriodIntent.PRESETS.get(name);
            if (window != null) {
                Map<String, Object> preset = new LinkedHashMap<>();
                preset.put("name", name);
                preset.put("from", window.from());
                preset.put("to", window.to());
                presets.add(preset);
            }
        }
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("from", period.getFromName());
        block.put("to", period.getToName());
        block.put("default", period.getEffectiveDefault());
        block.put("presets", presets);
        return block;
    }

    private static Map<String, Object> reportParameter(String name, String type, String initial) {
        Map<String, Object> parameter = new LinkedHashMap<>();
        parameter.put("name", name);
        parameter.put("type", type);
        parameter.put("initial", initial);
        return parameter;
    }

    /** The account a {@code kind: ledger} report lists - its runtime parameter, bound by key. */
    private static final String LEDGER_ACCOUNT_PARAMETER = "account";

    /**
     * What the account parameter binds when the request names no account: a key no row carries, so an
     * unparameterized call renders an empty ledger (zero opening, zero closing) instead of guessing an
     * account.
     */
    private static final String LEDGER_NO_ACCOUNT = "0";

    /** The alias of the derived table the three ledger arms are unioned into. */
    private static final String LEDGER_ALIAS = "LEDGER";

    /** The ordering keys every ledger row carries: its arm, its entry and its line. */
    private static final String LEDGER_ROW = "LEDGER_ROW";
    private static final String LEDGER_ENTRY = "LEDGER_ENTRY";
    private static final String LEDGER_LINE = "LEDGER_LINE";

    /** The values of {@link #LEDGER_ROW}, in the order the rows read. */
    private static final int LEDGER_OPENING_ROW = 0;
    private static final int LEDGER_LINE_ROW = 1;
    private static final int LEDGER_CLOSING_ROW = 2;
    /**
     * Under a union, the key between the date and the entry: the register's rows first, then the
     * members in order.
     */
    private static final String LEDGER_RANK = "LEDGER_RANK";

    /** The fixed output columns of a ledger, around the authored per-line ones. */
    private static final String LEDGER_LABEL_COLUMN = "Line";
    private static final String LEDGER_DATE_COLUMN = "Date";
    private static final String LEDGER_DEBIT_COLUMN = "Debit";
    private static final String LEDGER_CREDIT_COLUMN = "Credit";
    private static final String LEDGER_BALANCE_COLUMN = "Balance";
    private static final String LEDGER_CORRESPONDENCE_COLUMN = "Correspondent Accounts";

    /** The labels of the two framing rows. */
    private static final String LEDGER_OPENING_LABEL = "Opening balance";
    private static final String LEDGER_CLOSING_LABEL = "Closing balance";

    /** The alias the account closure view is joined under. */
    private static final String ACCOUNT_TREE_ALIAS = "AccountTree";

    /** The columns of the account closure view: every account paired with itself and each ancestor. */
    private static final String ACCOUNT_TREE_ANCESTOR = "ANCESTOR_ID";
    private static final String ACCOUNT_TREE_ACCOUNT = "ACCOUNT_ID";
    private static final String ACCOUNT_TREE_DEPTH = "DEPTH";

    /**
     * How deep the closure walks a chart of accounts. A real chart is a handful of levels; the bound
     * exists so a cycle in the data (an account made its own ancestor) ends the recursion instead of
     * running the view until the database gives up.
     */
    private static final int ACCOUNT_TREE_MAX_DEPTH = 64;

    /**
     * What each row of a ledger adds to its balance: the opening balance, a line's debit less credit.
     */
    private static final String LEDGER_MOVEMENT = "LEDGER_MOVEMENT";

    /** The derived table listing the correspondent accounts of a ledger's lines, once per side. */
    private static final String LEDGER_CORRESPONDENTS = "\"LedgerCorrespondents\"";

    /** The derived table of the sides the window's lines stand on, inside the correspondents. */
    private static final String LEDGER_SIDES = "\"LedgerSides\"";

    /** The columns of a side: its entry (as in the lines), which amounts it has, the line it is of. */
    private static final String LEDGER_SIDE_DEBITED = "\"DEBITED\"";
    private static final String LEDGER_SIDE_CREDITED = "\"CREDITED\"";
    private static final String LEDGER_SIDE_OWN_LINE = "\"OWN_LINE\"";

    /** The column of {@link #LEDGER_CORRESPONDENTS} listing the accounts a side faces. */
    private static final String LEDGER_CORRESPONDENTS_ACCOUNTS = "\"ACCOUNTS\"";

    /** The type every text cell of a ledger's union is cast to, so the arms agree on it. */
    private static final String LEDGER_TEXT_TYPE = "VARCHAR(255)";

    /**
     * Everything a {@code kind: ledger} report emits besides its document's fixed keys.
     *
     * @param columns the emitted column rows, in output order
     * @param parameters the declared parameters - the window, the account, the authored ones
     * @param query the materialised query
     * @param views the structural views it reads - the account closure, when the account has a tree
     */
    private record LedgerPrepared(List<Map<String, Object>> columns, List<Map<String, Object>> parameters, String query,
            List<ViewArtifact> views) {
    }

    /**
     * How the ledger selects the account's lines: an extra INNER join (the closure view, when the
     * account entity declares a hierarchy) or a plain predicate on the foreign key.
     */
    private record AccountMatch(Join treeJoin, String predicate, ViewArtifact treeView) {
    }

    /**
     * The account analysis ({@code kind: ledger}, dirigible #7887): the posted lines of ONE account in
     * date order with a running balance, framed by its opening and closing balance.
     *
     * <p>
     * The query is the union of three arms over the same restricted ledger - the account's lines that
     * pass the filter, the lifecycle scope and the authored parameters:
     * <ol>
     * <li>the OPENING row: the balance of everything strictly before {@code :fromDate};</li>
     * <li>the LINES of the window;</li>
     * <li>the CLOSING row: the window's debit and credit turnover and the balance up to and including
     * {@code :toDate}.</li>
     * </ol>
     * Each arm carries what its row adds to the balance, and the balance is one running sum over the
     * union, ordered by arm, date, entry and line - the line key last, so two lines of one entry never
     * share a running total. So the opening balance is summed once and no line runs a query of its own
     * (dirigible #9242). The arms are derived tables and not common table expressions: H2 reuses the
     * last result of a union's arm whose own text binds no changed parameter, without looking into the
     * common table expression it reads, and answered one account's totals for another's.
     *
     * <p>
     * The windows are the balance report's to the token, so opening + debit - credit = closing for the
     * account, and equals what {@code kind: balance} shows for it over the same window. The union is
     * ordered by arm, date, entry and line in a trailing {@code ORDER BY}: the generated repository
     * APPENDS its {@code LIMIT}/{@code OFFSET}, so the database pages the ordered result and a 50k-line
     * account is never loaded whole - and a window function is computed over the whole result before
     * the page is cut, so a page's running balance is correct.
     *
     * <p>
     * When the account entity declares a {@code hierarchy}, a group account lists the lines of every
     * account below it through the generated {@code <REPORT>_ACCOUNT_TREE} closure view - see
     * {@link #accountMatch}.
     */
    private static LedgerPrepared prepareLedger(IntentGenerationContext context, IntentModel model, EntityIntent source, String baseAlias,
            String baseTable, ReportIntent report) {
        RelationIntent accountRelation = source == null || report.getAccount() == null ? null
                : relationByName(source, report.getAccount()
                                               .trim());
        if (accountRelation == null || !isToOne(accountRelation)) {
            // The parser refuses both; reaching here means generation was called on an unvalidated model.
            throw new IllegalStateException("Ledger report [" + report.getName() + "] account [" + report.getAccount()
                    + "] is not a to-one relation of its source [" + report.getSource() + "]");
        }
        Map<String, Join> joins = new LinkedHashMap<>();
        List<ViewArtifact> views = new ArrayList<>();
        String accountKey = baseAlias + "." + quote(column(source.getName(), accountRelation.getName()));
        AccountMatch account = accountMatch(context, model, accountRelation, accountKey, report);
        if (account.treeJoin() != null) {
            joins.put(account.treeJoin().alias, account.treeJoin());
            views.add(account.treeView());
        }

        ColumnRef date = resolve(context, model, source, baseAlias, report.getDate()
                                                                          .trim());
        registerJoin(joins, date);
        ColumnRef debit = resolve(context, model, source, baseAlias, report.getDebit()
                                                                           .trim());
        ColumnRef credit = resolve(context, model, source, baseAlias, report.getCredit()
                                                                            .trim());
        String debitAmount = "COALESCE(" + debit.qualified() + ", 0)";
        String creditAmount = "COALESCE(" + credit.qualified() + ", 0)";

        Set<String> usedAliases = new LinkedHashSet<>(List.of(LEDGER_LABEL_COLUMN, LEDGER_DATE_COLUMN, LEDGER_DEBIT_COLUMN,
                LEDGER_CREDIT_COLUMN, LEDGER_BALANCE_COLUMN, LEDGER_ROW, LEDGER_RANK, LEDGER_ENTRY, LEDGER_LINE, LEDGER_MOVEMENT));
        List<Map<String, Object>> lineColumns = new ArrayList<>();
        for (String authored : report.getColumns()) {
            if (authored == null || authored.isBlank()) {
                continue;
            }
            ColumnRef ref = resolve(context, model, source, baseAlias, authored.trim());
            registerJoin(joins, ref);
            lineColumns.add(column(ref.tableAlias, uniqueName(usedAliases, ref.displayAlias), ref.physicalColumn, ref.reportType, "NONE",
                    false, ref.translationExpression()));
        }
        String correspondenceAlias = uniqueName(usedAliases, LEDGER_CORRESPONDENCE_COLUMN);

        String filter = buildWhere(context, model, source, baseAlias, joins, report.getFilter());
        Map<String, Object> scope = scopeCondition(context, model, source, baseAlias, report, true);
        List<Map<String, Object>> parameters = balanceParameters();
        parameters.add(reportParameter(LEDGER_ACCOUNT_PARAMETER, accountKeyType(context, model, accountRelation), LEDGER_NO_ACCOUNT));
        List<Map<String, Object>> parameterConditions = parameterConditions(context, model, source, baseAlias, report, joins, parameters);
        String accountPredicate = and(account.predicate(), parameterConditions.isEmpty() ? null : predicate(parameterConditions));

        String dateColumn = date.qualified();
        String documentColumn = documentColumn(source, report);
        boolean union = report.isUnion();
        String entryKey = documentColumn == null ? "CAST(NULL AS INTEGER)" : baseAlias + "." + quote(documentColumn);
        String lineKey = baseAlias + "." + quote(keyColumn(source, report));
        // Under a union the rows are ordered by date, then the opening register's rows, then the members in
        // the order they are declared, then document and key (dirigible #9336).
        String rank = union
                ? "CASE WHEN " + baseAlias + "." + quote(column(source.getName(), ReportUnion.OPENING)) + " = 1 THEN -1 ELSE " + baseAlias
                        + "." + quote(column(source.getName(), ReportUnion.ORDINAL)) + " END"
                : null;
        // A register row dated the window's first day is part of what the window opens with.
        String registerOpening = union ? baseAlias + "." + quote(column(source.getName(), ReportUnion.OPENING)) + " = 1" : null;
        String beforeWindow = union ? "(" + dateColumn + " < :fromDate OR (" + registerOpening + " AND " + dateColumn + " = :fromDate))"
                : dateColumn + " < :fromDate";
        String inWindow = dateColumn + " >= :fromDate AND " + dateColumn + " <= :toDate";
        if (union) {
            inWindow += " AND NOT (" + registerOpening + " AND " + dateColumn + " = :fromDate)";
        }
        String opening = rawWhere(filter, scope, and(accountPredicate, beforeWindow));

        String period = rawWhere(filter, scope, and(accountPredicate, inWindow));
        Correspondents correspondents = null;
        if (report.hasCorrespondence()) {
            String periodLines = ledgerFrom(baseTable, baseAlias, referencedJoins(joins, period)) + "\nWHERE " + period;
            // Over a union the sibling lines are the view's rows of the same entry - only the member whose
            // date hangs off a document has one, so a register row faces nothing (dirigible #9567).
            correspondents = correspondents(context, model, source, baseTable, report, debit, credit, entryKey, lineKey, periodLines,
                    documentColumn, keyColumn(source, report));
        }

        List<String> aliases = new ArrayList<>();
        List<String> framingCells = new ArrayList<>();
        List<String> lineCells = new ArrayList<>();
        for (Map<String, Object> column : lineColumns) {
            // The framing rows carry no per-line value; an untyped NULL takes the lines arm's type.
            String alias = quote((String) column.get("alias"));
            aliases.add(alias);
            framingCells.add("NULL as " + alias);
            lineCells.add(columnTerm(column) + " as " + alias);
        }
        if (correspondents != null) {
            String alias = quote(correspondenceAlias);
            aliases.add(alias);
            framingCells.add("NULL as " + alias);
            lineCells.add(LEDGER_CORRESPONDENTS + "." + LEDGER_CORRESPONDENTS_ACCOUNTS + " as " + alias);
        }

        String rankCell = union ? "NULL" : null;
        String lineOrder = ledgerColumn(LEDGER_ROW) + ", " + ledgerColumn(LEDGER_DATE_COLUMN) + ", "
                + (union ? ledgerColumn(LEDGER_RANK) + ", " : "") + ledgerColumn(LEDGER_ENTRY) + ", " + ledgerColumn(LEDGER_LINE);
        StringBuilder sql = new StringBuilder("SELECT ").append(ledgerColumn(LEDGER_ROW));
        if (union) {
            sql.append(", ")
               .append(ledgerColumn(LEDGER_RANK));
        }
        for (String keyColumn : List.of(LEDGER_ENTRY, LEDGER_LINE, LEDGER_LABEL_COLUMN, LEDGER_DATE_COLUMN)) {
            sql.append(", ")
               .append(ledgerColumn(keyColumn));
        }
        for (String alias : aliases) {
            sql.append(", ")
               .append(LEDGER_ALIAS)
               .append('.')
               .append(alias);
        }
        sql.append(", ")
           .append(ledgerTotal(LEDGER_DEBIT_COLUMN))
           .append(", ")
           .append(ledgerTotal(LEDGER_CREDIT_COLUMN))
           .append(", SUM(")
           .append(ledgerColumn(LEDGER_MOVEMENT))
           .append(") OVER (ORDER BY ")
           .append(lineOrder)
           .append(") as ")
           .append(quote(LEDGER_BALANCE_COLUMN))
           .append("\nFROM (\n")
           .append(ledgerArmHead(LEDGER_OPENING_ROW, rankCell, "NULL", "NULL", sqlLiteral(LEDGER_OPENING_LABEL), "CAST(:fromDate AS DATE)",
                   framingCells))
           .append(ledgerAmounts("NULL", "NULL", "COALESCE(SUM(" + debitAmount + " - " + creditAmount + "), 0)"))
           .append(ledgerFrom(baseTable, baseAlias, referencedJoins(joins, opening)))
           .append("\nWHERE ")
           .append(opening)
           .append("\nUNION ALL\n")
           .append(ledgerArmHead(LEDGER_LINE_ROW, rank, entryKey, lineKey, "NULL", dateColumn, lineCells))
           .append(ledgerAmounts(debitAmount, creditAmount, debitAmount + " - " + creditAmount))
           .append(ledgerFrom(baseTable, baseAlias, joins.values()));
        if (correspondents != null) {
            sql.append("\nLEFT JOIN (")
               .append(correspondents.query())
               .append("\n) as ")
               .append(LEDGER_CORRESPONDENTS)
               .append(" ON ")
               .append(correspondents.on());
        }
        // The closing row adds nothing. NULL rather than 0: with an arm of another type PostgreSQL plans
        // the
        // union as a whole and computes the correspondent accounts even for the count of the rows.
        sql.append("\nWHERE ")
           .append(period)
           .append("\nUNION ALL\n")
           .append(ledgerArmHead(LEDGER_CLOSING_ROW, rankCell, "NULL", "NULL", sqlLiteral(LEDGER_CLOSING_LABEL), "CAST(:toDate AS DATE)",
                   framingCells))
           .append(ledgerAmounts("NULL", "NULL", "NULL"))
           .append("\n) as ")
           .append(LEDGER_ALIAS)
           .append("\nORDER BY ")
           .append(lineOrder);

        List<Map<String, Object>> columns = new ArrayList<>();
        columns.add(column(LEDGER_ALIAS, LEDGER_LABEL_COLUMN, LEDGER_LABEL_COLUMN, "CHARACTER VARYING", "NONE", false));
        columns.add(column(LEDGER_ALIAS, LEDGER_DATE_COLUMN, LEDGER_DATE_COLUMN, "DATE", "NONE", false));
        for (Map<String, Object> column : lineColumns) {
            String alias = (String) column.get("alias");
            columns.add(column(LEDGER_ALIAS, alias, alias, (String) column.get("type"), "NONE", false));
        }
        if (correspondents != null) {
            columns.add(column(LEDGER_ALIAS, correspondenceAlias, correspondenceAlias, "CHARACTER VARYING", "NONE", false));
        }
        columns.add(column(LEDGER_ALIAS, LEDGER_DEBIT_COLUMN, LEDGER_DEBIT_COLUMN, "DECIMAL", "NONE", false));
        columns.add(column(LEDGER_ALIAS, LEDGER_CREDIT_COLUMN, LEDGER_CREDIT_COLUMN, "DECIMAL", "NONE", false));
        columns.add(column(LEDGER_ALIAS, LEDGER_BALANCE_COLUMN, LEDGER_BALANCE_COLUMN, "DECIMAL", "NONE", false));
        return new LedgerPrepared(columns, parameters, sql.toString(), views);
    }

    /**
     * The leading cells every ledger arm shares - its ordering keys, its label, its date and the
     * per-line columns - up to (not including) the three amounts.
     */
    private static String ledgerArmHead(int row, String rank, String entryKey, String lineKey, String label, String date,
            List<String> cells) {
        StringBuilder head = new StringBuilder("SELECT ").append(row)
                                                         .append(" as ")
                                                         .append(quote(LEDGER_ROW))
                                                         .append(rank == null ? "" : ", " + rank + " as " + quote(LEDGER_RANK))
                                                         .append(", ")
                                                         .append(entryKey)
                                                         .append(" as ")
                                                         .append(quote(LEDGER_ENTRY))
                                                         .append(", ")
                                                         .append(lineKey)
                                                         .append(" as ")
                                                         .append(quote(LEDGER_LINE))
                                                         .append(", CAST(")
                                                         .append(label)
                                                         .append(" AS ")
                                                         .append(LEDGER_TEXT_TYPE)
                                                         .append(") as ")
                                                         .append(quote(LEDGER_LABEL_COLUMN))
                                                         .append(", ")
                                                         .append(date)
                                                         .append(" as ")
                                                         .append(quote(LEDGER_DATE_COLUMN));
        for (String cell : cells) {
            head.append(", ")
                .append(cell);
        }
        return head.toString();
    }

    /** The amounts every ledger arm ends with, after {@link #ledgerArmHead}. */
    private static String ledgerAmounts(String debit, String credit, String movement) {
        return ", " + debit + " as " + quote(LEDGER_DEBIT_COLUMN) + ", " + credit + " as " + quote(LEDGER_CREDIT_COLUMN) + ", " + movement
                + " as " + quote(LEDGER_MOVEMENT);
    }

    /** A column of the ledger's union. */
    private static String ledgerColumn(String name) {
        return LEDGER_ALIAS + "." + quote(name);
    }

    /** An amount column of the result: a line's own, and on the closing row the sum over the lines. */
    private static String ledgerTotal(String name) {
        return "CASE WHEN " + ledgerColumn(LEDGER_ROW) + " = " + LEDGER_CLOSING_ROW + " THEN COALESCE(SUM(" + ledgerColumn(name)
                + ") OVER (), 0) ELSE " + ledgerColumn(name) + " END as " + quote(name);
    }

    /** The FROM clause reading the ledger's lines over the given joins. */
    private static String ledgerFrom(String baseTable, String baseAlias, Collection<Join> joins) {
        StringBuilder from = new StringBuilder("\nFROM ").append(quote(baseTable))
                                                         .append(" as ")
                                                         .append(baseAlias);
        for (Join join : joins) {
            from.append('\n')
                .append(join.type)
                .append(" JOIN ")
                .append(quote(join.table))
                .append(" as ")
                .append(join.alias)
                .append(" ON ")
                .append(join.on);
        }
        return from.toString();
    }

    /**
     * The joins an aggregate over the ledger's lines needs: the INNER ones, which decide which lines
     * exist, and each LEFT one its predicate reads. The rest only bring in what the per-line columns
     * show - a partner's name, a translation - and a LEFT join on a key changes no total (dirigible
     * #9242).
     */
    private static Collection<Join> referencedJoins(Map<String, Join> joins, String predicate) {
        StringBuilder references = new StringBuilder(predicate);
        Deque<Join> referenced = new ArrayDeque<>();
        List<Join> declared = new ArrayList<>(joins.values());
        // From the last: a join's ON may read an earlier join's table, never a later one's.
        for (int index = declared.size() - 1; index >= 0; index--) {
            Join join = declared.get(index);
            if (REQUIRED_JOIN_TYPE.equals(join.type) || references.indexOf(join.alias + ".") >= 0) {
                references.append(join.on);
                referenced.addFirst(join);
            }
        }
        return referenced;
    }

    /**
     * How the ledger selects the lines of the bound account.
     *
     * <p>
     * An account entity declaring a {@code hierarchy} is a chart of accounts, and a group account in it
     * holds no postings of its own - its ledger is the lines of every account below it. That subtree is
     * the parameter-free closure of the tree, so it is emitted as the {@code <REPORT>_ACCOUNT_TREE}
     * view (a recursive CTE pairing every account with itself and each of its ancestors) and the ledger
     * INNER JOINs it on {@code ANCESTOR_ID = :account}: a leaf matches itself alone, a group every leaf
     * below it, and a line is matched once however deep it sits. Without a hierarchy the account is
     * matched by its key.
     */
    private static AccountMatch accountMatch(IntentGenerationContext context, IntentModel model, RelationIntent accountRelation,
            String accountKey, ReportIntent report) {
        String marker = ":" + LEDGER_ACCOUNT_PARAMETER;
        String table;
        String keyColumn;
        String parentColumn;
        CrossModelSupport.TargetInfo info = crossModelInfo(context, model, accountRelation);
        if (info != null) {
            table = info.tableDataName();
            keyColumn = info.keyColumn();
            parentColumn = info.hierarchyColumn();
        } else {
            EntityIntent target = entityByName(model, accountRelation.getTo());
            String hierarchy = target == null ? null : target.getHierarchy();
            FieldIntent primaryKey = target == null ? null : primaryKeyOf(target);
            table = target == null ? null : IntentNaming.tableName(context, target.getName());
            keyColumn = target == null ? null : column(target.getName(), primaryKey == null ? "id" : primaryKey.getName());
            parentColumn = hierarchy == null || hierarchy.isBlank() ? null : column(target.getName(), hierarchy.trim());
        }
        if (parentColumn == null) {
            return new AccountMatch(null, accountKey + " = " + marker, null);
        }
        String viewName = IntentNaming.tableName(context, report.getName()) + "_ACCOUNT_TREE";
        String tree = "ACCOUNT_TREE";
        String root = tableAlias("Account");
        String view = "WITH RECURSIVE " + tree + " (" + quote(ACCOUNT_TREE_ANCESTOR) + ", " + quote(ACCOUNT_TREE_ACCOUNT) + ", "
                + quote(ACCOUNT_TREE_DEPTH) + ") AS (\nSELECT " + root + "." + quote(keyColumn) + ", " + root + "." + quote(keyColumn)
                + ", 0 FROM " + quote(table) + " as " + root + "\nUNION ALL\nSELECT " + tree + "." + quote(ACCOUNT_TREE_ANCESTOR)
                + ", Child." + quote(keyColumn) + ", " + tree + "." + quote(ACCOUNT_TREE_DEPTH) + " + 1 FROM " + tree + " INNER JOIN "
                + quote(table) + " as Child ON Child." + quote(parentColumn) + " = " + tree + "." + quote(ACCOUNT_TREE_ACCOUNT) + " WHERE "
                + tree + "." + quote(ACCOUNT_TREE_DEPTH) + " < " + ACCOUNT_TREE_MAX_DEPTH + "\n)\nSELECT " + tree + "."
                + quote(ACCOUNT_TREE_ANCESTOR) + ", " + tree + "." + quote(ACCOUNT_TREE_ACCOUNT) + " FROM " + tree;
        Join join = new Join(viewName, ACCOUNT_TREE_ALIAS, ACCOUNT_TREE_ALIAS + "." + quote(ACCOUNT_TREE_ACCOUNT) + " = " + accountKey
                + " AND " + ACCOUNT_TREE_ALIAS + "." + quote(ACCOUNT_TREE_ANCESTOR) + " = " + marker, REQUIRED_JOIN_TYPE);
        return new AccountMatch(join, null, new ViewArtifact(report.getName() + "AccountTree.view", viewName, view));
    }

    /** The SQL type the account parameter binds as - the type of the account's key. */
    private static String accountKeyType(IntentGenerationContext context, IntentModel model, RelationIntent accountRelation) {
        CrossModelSupport.TargetInfo info = crossModelInfo(context, model, accountRelation);
        if (info != null) {
            return info.fkType();
        }
        EntityIntent target = entityByName(model, accountRelation.getTo());
        FieldIntent primaryKey = target == null ? null : primaryKeyOf(target);
        return reportType(primaryKey == null ? "integer" : primaryKey.getType());
    }

    /**
     * The correspondent accounts of a ledger's lines.
     *
     * @param query the query of {@link #LEDGER_CORRESPONDENTS}
     * @param on the condition joining it to the lines
     */
    private record Correspondents(String query, String on) {
    }

    /**
     * A ledger line's correspondent accounts - the {@code correspondence} path of every line on the
     * OPPOSITE side of the same entry, distinct and ordered, as one text cell. A line faces several
     * accounts in a compound entry, which is why this is a list rather than the balance report's
     * proportional allocation: the ledger shows each line's own amount, so there is nothing to split.
     * The pairing is the balance axis's - same entry, not the line itself, opposite side.
     *
     * <p>
     * The list is aggregated once per entry and side, not once per line (dirigible #9242): every line
     * carrying one amount faces the whole other side of its entry, and is not on it itself. Only a line
     * carrying BOTH amounts stands on both sides and has to be left out of its own list, so such a line
     * is a side of its own - {@code OWN_LINE}, 0 for the shared sides. The four columns of a side are
     * its key and the lines join it by equality on all of them, which is what lets PostgreSQL drop the
     * whole list from a query that does not read it, such as the count of the report's rows.
     *
     * @param documentColumn the column of a sibling line naming its entry
     * @param keyColumn the column of a sibling line holding its key
     */
    private static Correspondents correspondents(IntentGenerationContext context, IntentModel model, EntityIntent source, String baseTable,
            ReportIntent report, ColumnRef debit, ColumnRef credit, String entryKey, String lineKey, String periodLines,
            String documentColumn, String keyColumn) {
        String correspondent = source.getName() + CORRESPONDENT_SUFFIX;
        ColumnRef bucket = resolve(context, model, source, correspondent, report.getCorrespondence()
                                                                                .trim(),
                CORRESPONDENT_SUFFIX, REQUIRED_JOIN_TYPE);
        String value = "CAST(" + bucket.qualified() + " AS " + LEDGER_TEXT_TYPE + ")";
        String counterDebited = "COALESCE(" + correspondent + "." + quote(debit.physicalColumn) + ", 0) <> 0";
        String counterCredited = "COALESCE(" + correspondent + "." + quote(credit.physicalColumn) + ", 0) <> 0";

        String entryColumn = quote(LEDGER_ENTRY);
        String debited = "COALESCE(" + debit.qualified() + ", 0) <> 0";
        String credited = "COALESCE(" + credit.qualified() + ", 0) <> 0";
        String ownLine = "CASE WHEN " + debited + " AND " + credited + " THEN " + lineKey + " ELSE 0 END";
        String sides = "SELECT DISTINCT " + entryKey + " as " + entryColumn + ", " + debited + " as " + LEDGER_SIDE_DEBITED + ", "
                + credited + " as " + LEDGER_SIDE_CREDITED + ", " + ownLine + " as " + LEDGER_SIDE_OWN_LINE + periodLines;
        String side = LEDGER_SIDES + ".";
        String key = side + entryColumn + ", " + side + LEDGER_SIDE_DEBITED + ", " + side + LEDGER_SIDE_CREDITED + ", " + side
                + LEDGER_SIDE_OWN_LINE;
        String query =
                "SELECT " + key + ", STRING_AGG(DISTINCT " + value + ", ', ' ORDER BY " + value + ") as " + LEDGER_CORRESPONDENTS_ACCOUNTS
                        + ledgerFrom(baseTable, correspondent, bucket.join == null ? List.of() : List.of(bucket.join)) + "\nINNER JOIN ("
                        + sides + ") as " + LEDGER_SIDES + " ON " + correspondent + "." + quote(documentColumn) + " = " + side + entryColumn
                        + " AND ((" + side + LEDGER_SIDE_DEBITED + " AND " + counterCredited + ") OR (" + side + LEDGER_SIDE_CREDITED
                        + " AND " + counterDebited + ")) AND (NOT (" + side + LEDGER_SIDE_DEBITED + " AND " + side + LEDGER_SIDE_CREDITED
                        + ") OR " + correspondent + "." + quote(keyColumn) + " <> " + side + LEDGER_SIDE_OWN_LINE + ")\nGROUP BY " + key;

        String listed = LEDGER_CORRESPONDENTS + ".";
        String on = listed + entryColumn + " = " + entryKey + " AND " + listed + LEDGER_SIDE_DEBITED + " = (" + debited + ") AND " + listed
                + LEDGER_SIDE_CREDITED + " = (" + credited + ") AND " + listed + LEDGER_SIDE_OWN_LINE + " = " + ownLine;
        return new Correspondents(query, on);
    }

    /** The alias of the per-account balance subquery a statement's lines read. */
    private static final String ACCOUNT_BALANCES = "\"ACCOUNT_BALANCES\"";

    /** The alias of the derived table holding the statement's lines. */
    private static final String STATEMENT_LINES_ALIAS = "STATEMENT_LINES";

    /** The same alias, quoted, as the query refers to it. */
    private static final String STATEMENT_LINES = "\"" + STATEMENT_LINES_ALIAS + "\"";

    /** The account-code column the per-account balance subquery exposes to the line selectors. */
    private static final String ACCOUNT_CODE = "\"ACCOUNT_CODE\"";

    /**
     * Resolve a statement's ledger references, register their joins and emit its three output columns.
     *
     * @param context the generation context
     * @param model the intent model
     * @param source the report's source entity
     * @param baseAlias the base-table alias
     * @param baseTable the physical source table - the account enumeration fallback of the lines view
     * @param report the statement report
     * @param joins the joins collected so far, added to
     * @param columns the emitted columns, appended to
     * @param unionView the view of the report's {@code union:}, or null for a single source
     * @return everything the query assembly needs afterwards
     */
    private static StatementQuery prepareStatement(IntentGenerationContext context, IntentModel model, EntityIntent source,
            String baseAlias, String baseTable, ReportIntent report, Map<String, Join> joins, List<Map<String, Object>> columns,
            ViewArtifact unionView) {
        ColumnRef date = resolve(context, model, source, baseAlias, report.getDate()
                                                                          .trim());
        registerJoin(joins, date);
        ColumnRef debit = resolve(context, model, source, baseAlias, report.getDebit()
                                                                           .trim());
        registerJoin(joins, debit);
        ColumnRef credit = resolve(context, model, source, baseAlias, report.getCredit()
                                                                            .trim());
        registerJoin(joins, credit);
        ColumnRef account = resolve(context, model, source, baseAlias, report.getAccount()
                                                                             .trim());
        // Only the entity join, never the language overlay: the account CODE is an identifier the line
        // selectors match on, and matching a translated value would make a statement's lines depend on
        // the reader's language.
        if (account.join != null) {
            joins.putIfAbsent(account.join.alias, account.join);
        }
        columns.add(column(STATEMENT_LINES_ALIAS, "Code", "Code", "CHARACTER VARYING", "NONE", false));
        columns.add(column(STATEMENT_LINES_ALIAS, "Label", "Label", "CHARACTER VARYING", "NONE", false));
        columns.add(column(STATEMENT_LINES_ALIAS, "Amount", "Amount", "DECIMAL", "NONE", false));
        // The lines view enumerates account codes from the nomenclature the account path points at -
        // classification is a fact about accounts, not about postings - or from the source itself when
        // the code is a plain field on it: its table, or the union's members read inside the lines view.
        AccountSource accounts;
        if (account.join != null) {
            accounts = new AccountSource(account.join.table, account.tableAlias, account.physicalColumn, null);
        } else if (unionView != null) {
            String codes = "SELECT DISTINCT " + account.qualified() + " as " + quote(account.physicalColumn) + "\nFROM ("
                    + unionView.query() + ") as " + account.tableAlias;
            accounts = new AccountSource(UNION_ROWS, account.tableAlias, account.physicalColumn, codes);
        } else {
            accounts = new AccountSource(baseTable, account.tableAlias, account.physicalColumn, null);
        }
        String viewName = IntentNaming.tableName(context, report.getName()) + "_LINES";
        String debitAmount = "COALESCE(" + debit.qualified() + ", 0)";
        String creditAmount = "COALESCE(" + credit.qualified() + ", 0)";
        CashBasis cashBasis = null;
        if (report.isCashBasis()) {
            warnOnOptionalAccount(context, report, account);
            cashBasis = cashBasis(context, source, baseAlias, baseTable, report, account, debitAmount, creditAmount);
            joins.putIfAbsent(CASH_TOTALS_ALIAS, cashBasis.join());
            debitAmount = cashBasis.cashPaid();
            creditAmount = cashBasis.cashReceived();
        }
        // A line dated after the window feeds none of the three windows, so it is not read (dirigible
        // #9243). A statement's rows are its declared lines, so an account seen only later costs it no
        // row. The second bound keeps a window given backwards answering as it did: its opening reaches
        // past :toDate.
        String readWindow = "(" + date.qualified() + " <= :toDate OR " + date.qualified() + " <= :fromDate)";
        return new StatementQuery(account.qualified(), readWindow,
                balanceSums(date, openingFlag(context, model, source, baseAlias, report, joins), debitAmount, creditAmount),
                statementLines(report), viewName, accounts, cashBasis);
    }

    /** The alias the per-entry cash totals view is joined under in a cash-basis statement. */
    private static final String CASH_TOTALS_ALIAS = "CashTotals";

    /** The columns of the per-entry cash totals view. */
    private static final String CASH_TOTALS_ENTRY = "ENTRY_ID";
    private static final String CASH_TOTALS_CASH_DEBIT = "CASH_DEBIT";
    private static final String CASH_TOTALS_CASH_CREDIT = "CASH_CREDIT";
    private static final String CASH_TOTALS_TOTAL_DEBIT = "TOTAL_DEBIT";
    private static final String CASH_TOTALS_TOTAL_CREDIT = "TOTAL_CREDIT";

    /**
     * The cash basis of a statement ({@code cashAccounts:}, dirigible #7857): the direct-method
     * cash-flow statement.
     *
     * <p>
     * Every posting of an entry that touches a cash account is attributed its proportional share of
     * that entry's cash movement - cash received is the cash debited in the entry, spread over the
     * entry's credit side by amount; cash paid is the cash credited, spread over its debit side. Over a
     * balanced entry (total debit {@code T} = total credit) the shares of the NON-cash postings add up
     * to exactly the entry's net cash movement: {@code (Dc * Cn - Cc * Dn) / T = Dc - Cc}, since
     * {@code Cn = T - Cc} and {@code Dn = T - Dc} ({@link #cashShare} says what holds when {@code T} is
     * zero). That identity is what makes a complete cash-flow statement reconcile with the change in
     * the cash accounts' balance, and it is why the share is taken over the WHOLE counter side, cash
     * postings included: the cash postings' own shares are the transfers between cash accounts, which
     * are no cash flow and are dropped by excluding the cash accounts from the ledger the lines read.
     *
     * <p>
     * The per-entry totals are parameter-free, so they are the second structural view of the statement
     * - {@code <REPORT>_CASH_TOTALS}, beside the {@code _LINES} classification - and carry only the
     * entries touching cash: the INNER join to it is what restricts the ledger to cash entries. Like
     * the correspondence denominators they are a fact about the entry, so they take neither the report
     * filter nor the lifecycle scope.
     */
    private static CashBasis cashBasis(IntentGenerationContext context, EntityIntent source, String baseAlias, String baseTable,
            ReportIntent report, ColumnRef account, String debitAmount, String creditAmount) {
        // The parser has already reported anything wrong with the selector.
        StatementSupport.Selector cash = StatementSupport.selector(report.getCashAccounts(), new ArrayList<>(), "");
        String isCash = cash.sql(account.qualified());
        String entryColumn = baseAlias + "." + quote(documentColumn(source, report));
        String cashDebit = "SUM(CASE WHEN " + isCash + " THEN " + debitAmount + " ELSE 0 END)";
        String cashCredit = "SUM(CASE WHEN " + isCash + " THEN " + creditAmount + " ELSE 0 END)";
        StringBuilder view = new StringBuilder("SELECT ").append(entryColumn)
                                                         .append(" as ")
                                                         .append(quote(CASH_TOTALS_ENTRY))
                                                         .append(", ")
                                                         .append(cashDebit)
                                                         .append(" as ")
                                                         .append(quote(CASH_TOTALS_CASH_DEBIT))
                                                         .append(", ")
                                                         .append(cashCredit)
                                                         .append(" as ")
                                                         .append(quote(CASH_TOTALS_CASH_CREDIT))
                                                         .append(", SUM(")
                                                         .append(debitAmount)
                                                         .append(") as ")
                                                         .append(quote(CASH_TOTALS_TOTAL_DEBIT))
                                                         .append(", SUM(")
                                                         .append(creditAmount)
                                                         .append(") as ")
                                                         .append(quote(CASH_TOTALS_TOTAL_CREDIT))
                                                         .append("\nFROM ")
                                                         .append(quote(baseTable))
                                                         .append(" as ")
                                                         .append(baseAlias);
        if (account.join != null) {
            view.append('\n')
                .append(account.join.type)
                .append(" JOIN ")
                .append(quote(account.join.table))
                .append(" as ")
                .append(account.join.alias)
                .append(" ON ")
                .append(account.join.on);
        }
        view.append("\nGROUP BY ")
            .append(entryColumn)
            .append("\nHAVING ")
            .append(cashDebit)
            .append(" <> 0 OR ")
            .append(cashCredit)
            .append(" <> 0");
        String viewName = IntentNaming.tableName(context, report.getName()) + "_CASH_TOTALS";
        Join join = new Join(viewName, CASH_TOTALS_ALIAS,
                CASH_TOTALS_ALIAS + "." + quote(CASH_TOTALS_ENTRY) + " = " + entryColumn + " AND NOT " + isCash, "INNER");
        boolean exact = isExact(source, report.getDebit()) && isExact(source, report.getCredit());
        String cashPaid =
                cashShare(debitAmount, creditAmount, CASH_TOTALS_CASH_CREDIT, CASH_TOTALS_TOTAL_DEBIT, CASH_TOTALS_TOTAL_CREDIT, exact);
        String cashReceived =
                cashShare(creditAmount, debitAmount, CASH_TOTALS_CASH_DEBIT, CASH_TOTALS_TOTAL_CREDIT, CASH_TOTALS_TOTAL_DEBIT, exact);
        return new CashBasis(new ViewArtifact(report.getName() + "CashTotals.view", viewName, view.toString()), join, cashPaid,
                cashReceived);
    }

    /**
     * A line left without an account has no code, so {@code NOT <cash selector>} is unknown for it and
     * the join to the cash totals leaves it out: the cash it faced is attributed to no line, and the
     * statement no longer adds up to the change in cash (dirigible #9870). The author is told where the
     * account may be left empty. The join an account relation is crossed with mirrors the nullability
     * of its foreign key ({@link #joinType}); an account field on the line itself says so directly.
     */
    private static void warnOnOptionalAccount(IntentGenerationContext context, ReportIntent report, ColumnRef account) {
        boolean optional = account.join == null ? account.nullable : OPTIONAL_JOIN_TYPE.equals(account.join.type);
        if (optional) {
            context.addIssue("report [" + report.getName() + "] reads the account of a line by [" + report.getAccount()
                    + "], which may be empty - cash facing a line without an account is attributed to no line of the cash-flow"
                    + " statement, so it no longer adds up to the change in cash; declare the account required: true");
        }
    }

    /**
     * A posting's share of its entry's cash movement: its amount times the entry's cash on the opposite
     * side over the entry's total on its own side - multiplied before the division so the result
     * carries no avoidable rounding.
     *
     * <p>
     * A side that totals zero has nothing to share the cash over (dirigible #9856). The cash is then on
     * a side that totals zero too, since the entry balances, so the other postings of the cash's own
     * side cancel it to the cent: each of them is attributed its own amount with the sign turned.
     * Neither way leaves cash over, so the shares of a balanced entry add up to its net cash movement.
     *
     * @param amount the posting's amount on the side facing the cash
     * @param cashSideAmount the posting's amount on the side the cash is on
     * @param cashColumn the entry's cash
     * @param totalColumn the entry's total on the side facing the cash
     * @param cashSideTotalColumn the entry's total on the side the cash is on
     * @param exact whether the amounts are stored exactly
     */
    private static String cashShare(String amount, String cashSideAmount, String cashColumn, String totalColumn, String cashSideTotalColumn,
            boolean exact) {
        String cash = CASH_TOTALS_ALIAS + "." + quote(cashColumn);
        String total = CASH_TOTALS_ALIAS + "." + quote(totalColumn);
        String cashSideTotal = CASH_TOTALS_ALIAS + "." + quote(cashSideTotalColumn);
        String divisor = exact ? "NULLIF(" + total + ", 0)" : "CASE WHEN " + entryTotal(total, false) + " <> 0 THEN " + total + " END";
        return "COALESCE(CAST(" + amount + " AS " + ALLOCATION_TYPE + ") * " + cash + " / " + divisor + ", CASE WHEN "
                + entryTotal(cashSideTotal, exact) + " = 0 AND " + entryTotal(cash, exact) + " <> 0 THEN -" + cashSideAmount
                + " ELSE 0 END)";
    }

    /**
     * An entry's total, to compare with zero: one of {@code double} amounts is rounded, as
     * {@link #sideTotal} does, because it carries a remainder of its own.
     */
    private static String entryTotal(String total, boolean exact) {
        return exact ? total : "ROUND(CAST(" + total + " AS " + ALLOCATION_TYPE + "), " + REMAINDER_DECIMALS + ")";
    }

    /**
     * A cash-basis statement's additions: the per-entry totals view, the join restricting the ledger to
     * the non-cash postings of cash entries, and the two allocated amounts the window sums take in
     * place of the raw debit and credit.
     *
     * @param totalsView the generated per-entry cash totals view
     * @param join the INNER join to it, carrying the cash-account exclusion
     * @param cashPaid the cash paid to a debited counter-account - the debit side of the sums
     * @param cashReceived the cash received from a credited counter-account - the credit side
     */
    private record CashBasis(ViewArtifact totalsView, Join join, String cashPaid, String cashReceived) {
    }

    /**
     * The six per-account windowed sums of the statement subquery, in the {@code <sql> as "<column>"}
     * form. The windows are the balance report's, to the token: opening strictly before
     * {@code :fromDate}, the period inclusive of both bounds, closing everything up to {@code :toDate}
     * - so the two kinds cannot disagree about what a period is.
     *
     * @param date the window-driving date column
     * @param flag the qualified opening-register flag column of a union, or null (see
     *        {@link #balanceWindows})
     * @param debit the debit amount, already coalesced
     * @param credit the credit amount, already coalesced
     * @return the select terms
     */
    private static List<String> balanceSums(ColumnRef date, String flag, String debit, String credit) {
        String[] bounds = balanceWindows(date.qualified(), flag);
        Map<String, String> windows = Map.of("opening", bounds[0], "period", bounds[1], "closing", bounds[2]);
        List<String> sums = new ArrayList<>();
        for (StatementSupport.Balance balance : StatementSupport.balanceColumns()) {
            String amount = balance.debit() ? debit : credit;
            sums.add("SUM(CASE WHEN " + windows.get(balance.window()) + " THEN " + amount + " ELSE 0 END) as " + balance.column());
        }
        return sums;
    }

    /**
     * The statement's lines, each flattened to the signed account terms it selects from the per-account
     * balances. Computed lines are FLATTENED here - a line summing other lines is replaced by their own
     * account terms, recursively - so every emitted line is a plain aggregation over the same rows and
     * no line has to be evaluated before another. The parser has already rejected a cycle and an
     * unknown reference; the walk still carries its own path guard, because a cycle reaching the
     * generator would recurse until the stack ran out rather than report anything.
     *
     * @param report the statement report
     * @return the lines, in the authored order
     */
    private static List<StatementLine> statementLines(ReportIntent report) {
        Map<String, StatementLineIntent> byCode = new LinkedHashMap<>();
        for (StatementLineIntent line : report.getLines()) {
            if (line.getCode() != null && !line.getCode()
                                               .isBlank()) {
                byCode.putIfAbsent(line.getCode()
                                       .trim(),
                        line);
            }
        }
        List<StatementLine> lines = new ArrayList<>();
        for (StatementLineIntent line : report.getLines()) {
            List<StatementTerm> terms = new ArrayList<>();
            collectStatementTerms(line, 1, byCode, terms, new LinkedHashSet<>());
            lines.add(new StatementLine(line.getCode()
                                            .trim(),
                    line.getLabel()
                        .trim(),
                    terms));
        }
        return lines;
    }

    /**
     * Append the signed account terms a line contributes, following its {@code sum}/{@code less}
     * references down to the leaves.
     *
     * @param line the line to flatten
     * @param sign {@code 1} when the line is added, {@code -1} when it is subtracted
     * @param byCode the statement's lines by code
     * @param terms the collected terms, appended to
     * @param path the codes on the current walk, guarding against a cycle
     */
    private static void collectStatementTerms(StatementLineIntent line, int sign, Map<String, StatementLineIntent> byCode,
            List<StatementTerm> terms, Set<String> path) {
        if (line == null) {
            return;
        }
        String code = line.getCode() == null ? null
                : line.getCode()
                      .trim();
        if (code != null && !path.add(code)) {
            LOGGER.warn("Statement line [{}] takes part in a cycle - dropping the reference that closes it", LoggedValue.of(code));
            return;
        }
        if (line.isLeaf()) {
            // The parser has already reported anything wrong with the selector, so the issues it
            // collects here are a duplicate of what the author has been told and are discarded.
            List<String> reported = new ArrayList<>();
            StatementSupport.Selector selector = StatementSupport.selector(line.getAccounts(), reported, "");
            StatementSupport.Measure measure = StatementSupport.measure(line.getMeasure());
            if (selector != null && measure != null) {
                terms.add(new StatementTerm(sign, selector, measure));
            }
        } else {
            for (String reference : line.getSum()) {
                collectStatementTerms(byCode.get(trimmed(reference)), sign, byCode, terms, path);
            }
            for (String reference : line.getLess()) {
                collectStatementTerms(byCode.get(trimmed(reference)), -sign, byCode, terms, path);
            }
        }
        if (code != null) {
            path.remove(code);
        }
    }

    private static String trimmed(String value) {
        return value == null ? null : value.trim();
    }

    /**
     * One flattened statement term: the sign it enters its line with, the accounts it selects, and the
     * per-account balance it takes.
     */
    private record StatementTerm(int sign, StatementSupport.Selector selector, StatementSupport.Measure measure) {
    }

    /** One emitted statement line: its code, its caption and its flattened terms. */
    private record StatementLine(String code, String label, List<StatementTerm> terms) {
    }

    /**
     * Where the lines view enumerates account codes from: the physical table, the SQL alias it is read
     * under, the code column, and - when the table is no table but the codes of a union's members - the
     * query of those codes, which the lines view then declares under the table's name.
     */
    private record AccountSource(String table, String alias, String column, String unionCodes) {
    }

    /**
     * A statement's emission: the per-account balances the repository query aggregates, the declared
     * lines, and the generated lines view carrying their classification.
     *
     * <p>
     * The split is at the parameter boundary (dirigible #6938): the line arms with their account
     * selectors are pure static classification and become the {@code <REPORT>_LINES} view -
     * {@link #linesViewSql()} - while the windowed ledger reduction, which binds
     * {@code :fromDate}/{@code :toDate} and the authored parameters, stays on the {@code .report} as
     * the thin query {@link #sql} builds. A named parameter cannot live in a database view, which is
     * why the boundary is exactly here.
     *
     * @param accountColumn the qualified account-code column of the source
     * @param readWindow the condition keeping the ledger rows some window can count
     * @param balanceSums the six windowed per-account sums, as select terms
     * @param lines the statement's lines, already flattened
     * @param viewName the database name of the generated lines view
     * @param accounts where the lines view enumerates account codes from
     * @param cashBasis the cash-basis additions, or null for a statement on the accrual basis
     */
    private record StatementQuery(String accountColumn, String readWindow, List<String> balanceSums, List<StatementLine> lines,
            String viewName, AccountSource accounts, CashBasis cashBasis) {

        /**
         * The thin statement SQL: one subquery reducing the ledger to a balance per account, joined to the
         * generated lines view that classifies each account into the declared lines.
         *
         * <p>
         * The per-account level is not an optimisation, it is the semantics: a {@code Net} measure nets an
         * account's two sides before the line sums it, so the reduction has to happen per account and
         * exactly once. It is a common table expression for that reason - repeating the subquery per line
         * would re-scan the ledger once per statement line.
         *
         * <p>
         * The join is LEFT from the view: every declared line owns a parameter-free head row there, so a
         * line whose accounts have no postings - or whose selector matches no account at all - still
         * renders, with 0, and the count wrap still sees every line.
         *
         * @param baseTable the physical source table
         * @param baseAlias the source alias
         * @param joins the resolved joins
         * @param where the WHERE predicate restricting which ledger rows count, or null
         * @return the query
         */
        String sql(String baseTable, String baseAlias, List<Map<String, Object>> joins, String where) {
            StringBuilder sql = new StringBuilder("WITH ").append(ACCOUNT_BALANCES)
                                                          .append(" as (\nSELECT ")
                                                          .append(accountColumn)
                                                          .append(" as ")
                                                          .append(ACCOUNT_CODE);
            for (String balance : balanceSums) {
                sql.append(", ")
                   .append(balance);
            }
            sql.append("\nFROM ")
               .append(quote(baseTable))
               .append(" as ")
               .append(baseAlias);
            for (Map<String, Object> join : joins) {
                sql.append('\n')
                   .append(join.get("type"))
                   .append(" JOIN ")
                   .append(quote((String) join.get("name")))
                   .append(" as ")
                   .append(join.get("alias"))
                   .append(" ON ")
                   .append(join.get("condition"));
            }
            if (where != null && !where.isBlank()) {
                sql.append("\nWHERE ")
                   .append(where);
            }
            // The line's ordinal is what ORDERs the statement: a statement's rows are a structure,
            // and its codes sort lexicographically wrong (A.II before A.X). It is grouped by but not
            // projected - the reader gets Code / Label / Amount.
            sql.append("\nGROUP BY ")
               .append(accountColumn)
               .append("\n)\nSELECT ")
               .append(STATEMENT_LINES)
               .append(".\"LINE_CODE\" as \"Code\", ")
               .append(STATEMENT_LINES)
               .append(".\"LINE_LABEL\" as \"Label\", COALESCE(SUM(")
               .append(STATEMENT_LINES)
               .append(".\"TERM_SIGN\" * ")
               .append(measureDecode())
               .append("), 0) as \"Amount\"\nFROM ")
               .append(quote(viewName))
               .append(" as ")
               .append(STATEMENT_LINES)
               .append("\nLEFT JOIN ")
               .append(ACCOUNT_BALANCES)
               .append(" ON ")
               .append(ACCOUNT_BALANCES)
               .append(".")
               .append(ACCOUNT_CODE)
               .append(" = ")
               .append(STATEMENT_LINES)
               .append(".\"ACCOUNT_CODE\"")
               .append("\nGROUP BY ")
               .append(STATEMENT_LINES)
               .append(".\"LINE_ORDINAL\", ")
               .append(STATEMENT_LINES)
               .append(".\"LINE_CODE\", ")
               .append(STATEMENT_LINES)
               .append(".\"LINE_LABEL\"")
               .append("\nORDER BY ")
               .append(STATEMENT_LINES)
               .append(".\"LINE_ORDINAL\"");
            return sql.toString();
        }

        /**
         * The balance each view row takes from the joined per-account sums, decoded from the row's
         * {@code TERM_MEASURE}. Only the measures the statement actually uses get a branch; a head row
         * (NULL measure) and an account the window's ledger never saw both fall out as 0 or NULL, which the
         * surrounding SUM ignores.
         */
        private String measureDecode() {
            Map<String, String> used = new LinkedHashMap<>();
            for (StatementLine line : lines) {
                for (StatementTerm term : line.terms()) {
                    used.putIfAbsent(term.measure()
                                         .authored(),
                            term.measure()
                                .sql());
                }
            }
            if (used.isEmpty()) {
                return "0";
            }
            StringBuilder decode = new StringBuilder("CASE ").append(STATEMENT_LINES)
                                                             .append(".\"TERM_MEASURE\"");
            used.forEach((authored, sql) -> decode.append(" WHEN ")
                                                  .append(sqlLiteral(authored))
                                                  .append(" THEN ")
                                                  .append(sql));
            return decode.append(" ELSE 0 END")
                         .toString();
        }

        /**
         * The lines view: per declared line one parameter-free HEAD arm (so the line renders even when
         * nothing matches its selector) plus one arm per flattened term, classifying every account code the
         * selector matches. All the size of a statement lives here - as data the database plans as a named
         * object, not as a Java literal any source scanner has to chew through (#6936).
         */
        String linesViewSql() {
            String codeColumn = accounts.alias() + "." + quote(accounts.column());
            StringBuilder sql = new StringBuilder();
            if (accounts.unionCodes() != null) {
                sql.append("WITH ")
                   .append(quote(accounts.table()))
                   .append(" AS (")
                   .append(accounts.unionCodes())
                   .append(")\n");
            }
            for (int index = 0; index < lines.size(); index++) {
                StatementLine line = lines.get(index);
                int ordinal = index + 1;
                if (index > 0) {
                    sql.append("\nUNION ALL\n");
                }
                sql.append(lineArm(ordinal, line, "0", "CAST(NULL AS VARCHAR(255))", "CAST(NULL AS VARCHAR(255))", null, null));
                for (StatementTerm term : line.terms()) {
                    sql.append("\nUNION ALL\n")
                       .append(lineArm(ordinal, line, String.valueOf(term.sign()), "CAST(" + sqlLiteral(term.measure()
                                                                                                            .authored())
                               + " AS VARCHAR(255))", codeColumn, quote(accounts.table()) + " as " + accounts.alias(),
                               term.selector()
                                   .sql(codeColumn)));
                }
            }
            return sql.toString();
        }

        /**
         * One arm of the lines view. Every literal is CAST, so the union's own column types are the
         * declared ones rather than whatever the first arm's literal happened to be long enough for; a term
         * arm selects DISTINCT, so a duplicated account code in the nomenclature cannot double its balance
         * into the line.
         */
        private String lineArm(int ordinal, StatementLine line, String sign, String measure, String accountCode, String from,
                String where) {
            StringBuilder arm = new StringBuilder("SELECT ");
            if (from != null) {
                arm.append("DISTINCT ");
            }
            arm.append(ordinal)
               .append(" as \"LINE_ORDINAL\", CAST(")
               .append(sqlLiteral(line.code()))
               .append(" AS VARCHAR(255)) as \"LINE_CODE\", CAST(")
               .append(sqlLiteral(line.label()))
               .append(" AS VARCHAR(4000)) as \"LINE_LABEL\", ")
               .append(sign)
               .append(" as \"TERM_SIGN\", ")
               .append(measure)
               .append(" as \"TERM_MEASURE\", ")
               .append(accountCode)
               .append(" as \"ACCOUNT_CODE\"");
            if (from != null) {
                arm.append("\nFROM ")
                   .append(from)
                   .append("\nWHERE ")
                   .append(where);
            }
            return arm.toString();
        }
    }

    /**
     * A dimension's emitted column plus its date-bucket function ({@code month}/{@code year}), if any.
     */
    record WidgetDimension(Map<String, Object> column, String bucket) {
    }

    /**
     * The report's dashboard KPI, resolved from authored expressions to the report's own column aliases
     * so the runtime can query the generated report controller directly: {@code kind: count} uses the
     * count endpoint, or sums the {@code countColumn} rows of an aggregating report,
     * {@code kind: value} reads {@code valueColumn} off the row matching the {@code at} pins (typed EQ
     * conditions), {@code kind: list} shows the first {@code limit} rows. The {@code now} token stays
     * symbolic - the dashboard resolves it client-side, type-aware per the pinned column's
     * {@code bucket}/{@code type}. No SQL and no URLs live in this block.
     */
    static Map<String, Object> widget(ReportIntent report, Map<String, WidgetDimension> dimensionColumns,
            Map<String, Map<String, Object>> measureColumns) {
        WidgetIntent intent = report.getWidget();
        String kind = intent.getKind() != null && !intent.getKind()
                                                         .isBlank() ? intent.getKind()
                                                                            .trim()
                                                                 : (intent.getValue() != null ? "value" : "count");
        Map<String, Object> widget = new LinkedHashMap<>();
        widget.put("kind", kind);
        widget.put("label", intent.getLabel() != null && !intent.getLabel()
                                                                .isBlank() ? intent.getLabel() : humanize(report.getName()));
        widget.put("tId", translationId("widget" + report.getName()));
        widget.put("icon", intent.getIcon() != null && !intent.getIcon()
                                                              .isBlank() ? intent.getIcon() : "gauge");
        DashboardPlacement.put(widget, intent.getOrder(), intent.getSize(), intent.getSection());
        if ("value".equals(kind)) {
            Map<String, Object> measureColumn = measureColumns.get(expressionKey(intent.getValue()));
            if (measureColumn == null) {
                LOGGER.warn("Widget of report [{}] references measure [{}] which produced no column - the KPI will not resolve",
                        LoggedValue.of(report.getName()), LoggedValue.of(intent.getValue()));
            } else {
                widget.put("valueColumn", measureColumn.get("alias"));
                widget.put("valueType", measureColumn.get("type"));
                if (measureColumn.containsKey("pattern")) {
                    widget.put("pattern", measureColumn.get("pattern"));
                }
            }
        }
        // An aggregating report's rows are groups, so its record count is the `count(*)` measure SUMMED
        // over them (dirigible #7102) - `countColumn` names that column and the dashboard sums it
        // instead of calling the count endpoint, which would report the number of groups. An
        // un-aggregated report keeps the endpoint: there one row is one record. A ledger kind counts its
        // own rows (one per account / statement line), so it carries no count column either.
        if ("count".equals(kind) && report.isAggregated() && !report.isLedgerKind()) {
            String countMeasure = report.getCountMeasure();
            Map<String, Object> countColumn = countMeasure == null ? null : measureColumns.get(expressionKey(countMeasure));
            if (countColumn == null) {
                LOGGER.warn("Widget of report [{}] is of kind [count] over an aggregating report with no count(*) measure"
                        + " - the KPI would show the number of groups", LoggedValue.of(report.getName()));
            } else {
                widget.put("countColumn", countColumn.get("alias"));
            }
        }
        if ("list".equals(kind)) {
            widget.put("limit", intent.getLimit() == null ? 5 : intent.getLimit());
        }
        List<Map<String, Object>> pins = new ArrayList<>();
        for (Map.Entry<String, Object> at : intent.getAt()
                                                  .entrySet()) {
            WidgetDimension dimension = dimensionColumns.get(expressionKey(at.getKey()));
            if (dimension == null) {
                LOGGER.warn("Widget of report [{}] pins unknown dimension [{}] - skipping the pin", LoggedValue.of(report.getName()),
                        LoggedValue.of(at.getKey()));
                continue;
            }
            Map<String, Object> pin = new LinkedHashMap<>();
            pin.put("column", dimension.column()
                                       .get("alias"));
            pin.put("type", dimension.column()
                                     .get("type"));
            if (dimension.bucket() != null) {
                pin.put("bucket", dimension.bucket());
            }
            if ("now".equals(at.getValue())) {
                pin.put("token", "now");
            } else {
                pin.put("value", at.getValue());
            }
            pins.add(pin);
        }
        if (!pins.isEmpty()) {
            widget.put("at", pins);
        }
        return widget;
    }

    /**
     * Whether a report's query reads a translated column - joins a language table on {@code :language}
     * (#6544) - so what it answers depends on the language it runs in: an export over it may then
     * declare the languages its file is written in (#9159).
     *
     * @param context the generation context
     * @param report the report
     * @return whether its query binds the overlay's language
     */
    public static boolean readsTranslations(IntentGenerationContext context, ReportIntent report) {
        Object query = build(context, report).document()
                                             .get("query");
        return query != null && query.toString()
                                     .contains(LANGUAGE_PARAMETER);
    }

    /**
     * The output columns of a plain (non-ledger) report, keyed by the authored dimension or measure
     * they come from (compared as {@link #expressionKey(String)} compares them) and valued by the
     * result-set alias the generated query names them with - what a generated report repository's rows
     * are keyed by.
     *
     * <p>
     * It is derived here, beside the code that names the columns, from the same patterns and the same
     * {@code humanize} spelling, so a consumer of the rows (a declared export) never restates the alias
     * convention. A measure that matches no aggregate produces no column and is absent. A ledger kind's
     * columns are fixed by its own shape rather than by authored expressions, so it has none here.
     *
     * @param report the report
     * @return authored expression key to column alias, in output order; empty for a ledger kind
     */
    public static Map<String, String> outputAliases(ReportIntent report) {
        Map<String, String> aliases = new LinkedHashMap<>();
        if (report.isLedgerKind()) {
            return aliases;
        }
        putDimensionAliases(report, aliases);
        for (String measure : report.getMeasures()) {
            if (measure == null || measure.isBlank()) {
                continue;
            }
            Matcher matcher = AGGREGATE_EXPRESSION.matcher(measure.trim());
            if (!matcher.matches()) {
                continue;
            }
            String aggregate = matcher.group(1)
                                      .toUpperCase(Locale.ROOT);
            String field = matcher.group(2)
                                  .trim();
            if (!KNOWN_AGGREGATES.contains(aggregate)) {
                continue;
            }
            String alias = field.isEmpty() || "*".equals(field) ? aggregate.charAt(0) + aggregate.substring(1)
                                                                                                 .toLowerCase(Locale.ROOT)
                    : humanize(aggregate.toLowerCase(Locale.ROOT) + " " + leaf(field));
            aliases.put(expressionKey(measure), alias);
        }
        return aliases;
    }

    /**
     * The output columns of a {@code kind: balance} report (issue #8329), keyed as
     * {@link #outputAliases(ReportIntent)} keys them: its dimensions, then the six windowed totals by
     * their camel-case names ({@code openingDebit} ... {@code closingCredit}, see
     * {@link #BALANCE_AMOUNT_ALIASES}). What a generation reading the report's rows names its cells by.
     *
     * @param report a {@code kind: balance} report
     * @return authored expression key to column alias, in output order
     */
    public static Map<String, String> balanceAliases(ReportIntent report) {
        Map<String, String> aliases = new LinkedHashMap<>();
        putDimensionAliases(report, aliases);
        BALANCE_AMOUNT_ALIASES.forEach((name, alias) -> aliases.put(expressionKey(name), alias));
        return aliases;
    }

    /** The six windowed totals of a {@code kind: balance} report: camel-case name -> column alias. */
    public static final Map<String, String> BALANCE_AMOUNT_ALIASES = balanceAmountAliases();

    private static Map<String, String> balanceAmountAliases() {
        Map<String, String> aliases = new LinkedHashMap<>();
        aliases.put("openingDebit", "Opening Debit");
        aliases.put("openingCredit", "Opening Credit");
        aliases.put("debit", "Debit");
        aliases.put("credit", "Credit");
        aliases.put("closingDebit", "Closing Debit");
        aliases.put("closingCredit", "Closing Credit");
        return java.util.Collections.unmodifiableMap(aliases);
    }

    /** The authored dimensions' column aliases, keyed by {@link #expressionKey(String)}. */
    private static void putDimensionAliases(ReportIntent report, Map<String, String> aliases) {
        for (String dimension : report.getDimensions()) {
            if (dimension == null || dimension.isBlank()) {
                continue;
            }
            Matcher bucket = DATE_BUCKET.matcher(dimension.trim());
            Matcher ageing = AGEING_BUCKET.matcher(dimension.trim());
            String alias;
            if (bucket.matches()) {
                alias = humanize(bucket.group(1)
                                       .toLowerCase(Locale.ROOT)
                        + " " + bucket.group(2)
                                      .trim()
                                      .replace('.', ' '));
            } else if (ageing.matches()) {
                alias = humanize("ageing " + ageing.group(1)
                                                   .trim()
                                                   .replace('.', ' '));
            } else {
                alias = humanize(dimension.trim());
            }
            aliases.put(expressionKey(dimension), alias);
        }
    }

    /**
     * The key {@link #outputAliases(ReportIntent)} is keyed by: an authored dimension or measure
     * expression with its whitespace removed, lower-cased.
     *
     * @param expression the authored expression
     * @return the key
     */
    public static String columnKey(String expression) {
        return expressionKey(expression);
    }

    /** Whitespace/case-insensitive compare key for authored measure and dimension expressions. */
    private static String expressionKey(String expression) {
        return expression == null ? ""
                : expression.replaceAll("\\s+", "")
                            .toLowerCase(Locale.ROOT);
    }

    /**
     * Resolve a dimension/measure field reference to its physical column, joining when it crosses a
     * relation.
     */
    private static ColumnRef resolve(IntentGenerationContext context, IntentModel model, EntityIntent source, String baseAlias,
            String reference) {
        return resolve(context, model, source, baseAlias, reference, "", null);
    }

    /**
     * Resolve a reference against {@code baseAlias}, aliasing every table it joins with
     * {@code aliasSuffix} and joining it with {@code joinType}. For an ordinary dimension the suffix is
     * empty and the type null - derived per relation by
     * {@link #joinType(EntityIntent, RelationIntent)}; the correspondence axis resolves the same paths
     * a second time against the counter-side line, where the suffix keeps the two sets of aliases apart
     * and an explicit LEFT keeps a line whose document has no counter side.
     */
    private static ColumnRef resolve(IntentGenerationContext context, IntentModel model, EntityIntent source, String baseAlias,
            String reference, String aliasSuffix, String joinType) {
        ColumnRef ref = new ColumnRef();
        int dot = reference.indexOf('.');
        if (dot > 0 && source != null) {
            String relationName = reference.substring(0, dot);
            String fieldName = reference.substring(dot + 1);
            RelationIntent relation = relationByName(source, relationName);
            if (relation != null && relation.getTo() != null) {
                EntityIntent target = entityByName(model, relation.getTo());
                String targetName = relation.getTo();
                String targetAlias = joinAlias(source, relation, targetName, aliasSuffix);
                ref.tableAlias = targetAlias;
                ref.physicalColumn = column(targetName, fieldName);
                FieldIntent targetField = fieldByName(target, fieldName);
                CrossModelSupport.TargetInfo info = crossModelInfo(context, model, relation);
                if (info != null) {
                    // A cross-model target's fields are not in this model: the owner's .model types them.
                    ref.crossModel = true;
                    String type = crossModelReportType(info, relation, reference, fieldName);
                    ref.typeUnknown = type == null;
                    ref.reportType = type == null ? "CHARACTER VARYING" : type;
                } else {
                    ref.reportType = targetField == null ? "CHARACTER VARYING" : reportType(targetField.getType());
                }
                // The column is empty when the target field is, AND when the (left-joined) relation is.
                ref.nullable = targetField == null || !targetField.isRequired() || !mandatory(source, relation);
                ref.displayAlias = humanize(reference.replace('.', ' '));
                ref.join = join(context, model, source, relation, target, targetName, targetAlias, baseAlias, joinType);
                translate(context, ref, target, info, fieldName);
                return ref;
            }
        }
        // A plain field on the source table.
        FieldIntent field = source == null ? null : fieldByName(source, reference);
        if (field != null) {
            ref.tableAlias = baseAlias;
            ref.physicalColumn = column(source.getName(), reference);
            ref.reportType = reportType(field.getType());
            ref.nullable = !field.isRequired();
            ref.displayAlias = humanize(reference);
            translate(context, ref, source, null, reference);
            return ref;
        }
        // A bare to-one relation (e.g. `member`): JOIN the related table and show its label (name)
        // field rather than the raw FK id - "group by member" should display the member, not its id.
        // Use `relation.field` to pick a specific column instead.
        RelationIntent relation = source == null ? null : relationByName(source, reference);
        if (relation != null && relation.getTo() != null
                && ("manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind()))) {
            EntityIntent target = entityByName(model, relation.getTo());
            String targetName = relation.getTo();
            String targetAlias = joinAlias(source, relation, targetName, aliasSuffix);
            // A cross-model target's label comes from the resolved owner model (its Name-like field).
            CrossModelSupport.TargetInfo info = crossModelInfo(context, model, relation);
            String labelField = info != null ? info.labelField() : labelFieldName(target);
            FieldIntent labeled = fieldByName(target, labelField);
            ref.tableAlias = targetAlias;
            ref.physicalColumn = column(targetName, labelField);
            ref.reportType = info != null ? "CHARACTER VARYING" : reportType(labeled == null ? null : labeled.getType());
            ref.displayAlias = humanize(reference);
            ref.join = join(context, model, source, relation, target, targetName, targetAlias, baseAlias, joinType);
            // The label names the target without identifying it - two customers may share a name - so
            // an aggregated report also groups by the target's key, which it never selects (#8102).
            FieldIntent targetKey = info != null || target == null ? null : primaryKeyOf(target);
            String keyName = info != null ? info.keyField() : (targetKey == null ? "id" : targetKey.getName());
            String keyColumn = info != null ? info.keyColumn() : column(targetName, keyName);
            if (!keyColumn.equals(ref.physicalColumn)) {
                ref.key = column(targetAlias, humanize(reference + " " + keyName), keyColumn,
                        info != null ? info.fkType() : reportType(targetKey == null ? "integer" : targetKey.getType()), "NONE", true);
                ref.key.put("select", Boolean.FALSE);
            }
            // The label of a multilingual nomenclature is exactly the value a list page shows
            // translated - this is the column the issue was raised about (dirigible #6544).
            translate(context, ref, target, info, labelField);
            return ref;
        }
        // Best-effort: treat the reference as a raw column on the source.
        ref.tableAlias = baseAlias;
        ref.physicalColumn = column(source == null ? baseAlias : source.getName(), reference);
        ref.reportType = "CHARACTER VARYING";
        ref.displayAlias = humanize(reference);
        return ref;
    }

    /**
     * The report type of a property of a cross-model relation's target, read from the owner's
     * {@code .model} (dirigible #9076). The type used to default to text, so a parameter or a
     * {@code period:} over another model's date bound a text value against a date column and the report
     * failed on every read. A property the owner does not declare is refused by name - the column would
     * not exist. Null is the answer only when nothing says the type: no repository to read the owner
     * from, or a property recorded without a type a report knows; a parameter then refuses the target,
     * while a column that is only shown keeps the text display type.
     *
     * @param info the resolved owner-model facts
     * @param relation the cross-model relation the reference crosses
     * @param reference the authored {@code relation.field} reference
     * @param fieldName the field it names on the target
     * @return the report type, or null when the owner does not say it
     */
    private static String crossModelReportType(CrossModelSupport.TargetInfo info, RelationIntent relation, String reference,
            String fieldName) {
        String property = IntentNaming.pascalCase(fieldName);
        if (info.propertyNames() != null && !info.propertyNames()
                                                 .contains(property)) {
            throw new IntentValidationException(
                    List.of("report reference [" + reference + "] names [" + fieldName + "], which is not a property of ["
                            + relation.getTo() + "] in model [" + relation.getModel() + "] - its properties are " + info.propertyNames()));
        }
        String dataType = info.propertyTypes() == null ? null
                : info.propertyTypes()
                      .get(property);
        return dataType == null ? null : CROSS_MODEL_REPORT_TYPES.get(dataType.toUpperCase(Locale.ROOT));
    }

    /**
     * A parameter's target with the type the parameter binds - refusing, by name, a target whose type
     * the owner model does not say, and the authoring mistakes the parser could not see through a
     * cross-model hop (dirigible #9076): a {@code period:} over a column that is no date, a
     * {@code like} over one that is no text, a moment or a non-date {@code initial} on the wrong kind
     * of column, and a bound with neither an initial nor a neutral default.
     */
    private static ColumnRef parameterTarget(IntentGenerationContext context, IntentModel model, EntityIntent source, String baseAlias,
            ReportIntent report, ReportParameterIntent parameter) {
        String target = parameter.getNormalizedTarget();
        ColumnRef ref = resolve(context, model, source, baseAlias, target);
        if (!ref.crossModel) {
            return ref; // the parser checked a target of this model against its own field
        }
        String name = parameter.getName()
                               .trim();
        ReportPeriodIntent period = report.getPeriod();
        boolean bound = period != null && (name.equals(period.getFromName()) || name.equals(period.getToName()));
        String subject = "report [" + report.getName() + "] " + (bound ? "period" : "parameter [" + name + "]");
        if (ref.typeUnknown) {
            throw new IntentValidationException(List.of(subject + " target [" + target
                    + "] crosses into another model, whose .model does not say a type a report can compare for it - generate the owner"
                    + " model first, or target a field of this model"));
        }
        boolean dated = DATE_TYPE.equals(ref.reportType) || "TIMESTAMP".equals(ref.reportType);
        if (bound && !dated) {
            throw new IntentValidationException(List.of(subject + " target [" + target + "] is a [" + ref.reportType
                    + "] column of its owner model - a period filters a date or timestamp"));
        }
        String operation = SQL_OPERATIONS.get(parameter.getNormalizedOp());
        boolean text = "CHARACTER VARYING".equals(ref.reportType);
        if (LIKE_OPERATION.equals(operation) && !text) {
            throw new IntentValidationException(List.of(
                    subject + " compares with op: like, which matches text - [" + target + "] is a [" + ref.reportType + "] column"));
        }
        if (!dated && !text && !NUMERIC_TYPES.contains(ref.reportType)) {
            throw new IntentValidationException(List.of(subject + " filters [" + target + "], a [" + ref.reportType
                    + "] column - a parameter binds a date, timestamp, number or string"));
        }
        String initial = parameter.getInitial() == null ? ""
                : parameter.getInitial()
                           .trim();
        if (initial.isEmpty()) {
            boolean neutral = LIKE_OPERATION.equals(operation) || dated && !"=".equals(operation);
            if (!neutral) {
                throw new IntentValidationException(List.of(subject + " needs an initial value - it is bound on every call and ["
                        + parameter.getNormalizedOp() + "] has no neutral default"));
            }
        } else if (dated && !ReportMoments.isMoment(initial)) {
            try {
                java.time.LocalDate.parse(initial);
            } catch (java.time.format.DateTimeParseException notADate) {
                throw new IntentValidationException(List.of(subject + " has initial [" + initial
                        + "], which is neither a date (yyyy-MM-dd) nor a relative moment such as CURRENT_DATE-P30D"));
            }
        } else if (!dated && ReportMoments.isMoment(initial)) {
            throw new IntentValidationException(List.of(subject + " has the moment initial [" + initial + "] but filters a ["
                    + ref.reportType + "] column - a moment names a day, so only a date or timestamp parameter takes one"));
        }
        return ref;
    }

    /**
     * Give a resolved column the multilingual overlay when the entity it lives on keeps per-language
     * values and the selected property is one of the translated ones.
     *
     * <p>
     * A multilingual entity's own repository translates every read from its sibling
     * <code>&lt;TABLE&gt;_LANG</code> table for the caller's {@code Accept-Language} - but a report is
     * raw SQL over the base tables, so without this a report column showed the base-language value
     * right next to a list page showing the translated one (dirigible #6544). The column becomes
     * {@code COALESCE(<lang>."<Property>", <base>."<COLUMN>")} over a LEFT JOIN keyed on the base row
     * and the {@code :language} named parameter the generated repository binds; a row with no
     * translation, or a caller with no language, reads its base value.
     *
     * <p>
     * The overlay is deliberately confined to the SELECT list: {@link ReportIntent#getFilter()} and the
     * lifecycle scope compile against the BASE table, which is why translating a nomenclature can never
     * change what a report filter matches.
     *
     * @param context the generation context (for the same-model physical table name)
     * @param ref the resolved column, mutated in place when it is translatable
     * @param owner the entity the column lives on, for a same-model target
     * @param info the resolved owner-model facts, for a cross-model target (null otherwise)
     * @param name the selected property - the authored field name same-model, the target's property
     *        name cross-model
     */
    private static void translate(IntentGenerationContext context, ColumnRef ref, EntityIntent owner, CrossModelSupport.TargetInfo info,
            String name) {
        String property = IntentNaming.pascalCase(name);
        String table;
        String keyColumn;
        if (info != null) {
            if (!info.translatedProperties()
                     .contains(property)) {
                return;
            }
            table = info.tableDataName();
            keyColumn = info.keyColumn();
        } else {
            if (owner == null || !owner.isMultilingual() || !isTranslatable(fieldByName(owner, name))) {
                return;
            }
            FieldIntent primaryKey = primaryKeyOf(owner);
            table = IntentNaming.tableName(context, owner.getName());
            keyColumn = column(owner.getName(), primaryKey == null ? "id" : primaryKey.getName());
        }
        String alias = ref.tableAlias + LANGUAGE_TABLE_SUFFIX;
        ref.languageColumn = property;
        ref.languageTable = table + LANGUAGE_TABLE_SUFFIX;
        ref.languageKey = ref.tableAlias + "." + quote(keyColumn);
        ref.languageJoin = new Join(ref.languageTable, alias, alias + "." + quote(LANGUAGE_ID_COLUMN) + " = " + ref.languageKey + " AND "
                + alias + "." + quote(LANGUAGE_CODE_COLUMN) + " = " + LANGUAGE_PARAMETER, LANGUAGE_JOIN_TYPE, true);
    }

    /**
     * Whether a field has a column in its entity's language table - the shared
     * {@link FieldIntent#hasLanguageColumn()} predicate, which the schema template's own emission
     * mirrors. (A relation is not a field, and the audit columns are not authored ones, so neither can
     * reach this.)
     *
     * @param field the field, or null when the reference names no declared field
     * @return true when the language table carries a column for it
     */
    private static boolean isTranslatable(FieldIntent field) {
        return field != null && field.hasLanguageColumn();
    }

    /**
     * The related entity's label field (its {@code name}-like field; else first text field; else PK).
     */
    private static String labelFieldName(EntityIntent target) {
        if (target == null) {
            return "id";
        }
        for (FieldIntent field : target.getFields()) {
            if (field.getName() != null && "name".equalsIgnoreCase(field.getName())) {
                return field.getName();
            }
        }
        for (FieldIntent field : target.getFields()) {
            if (field.getName() != null && !field.isPrimaryKey() && isTextType(field.getType())) {
                return field.getName();
            }
        }
        FieldIntent pk = primaryKeyOf(target);
        return pk == null ? "id" : pk.getName();
    }

    private static boolean isTextType(String type) {
        if (type == null) {
            return false;
        }
        String t = type.toLowerCase(Locale.ROOT);
        return "string".equals(t) || "text".equals(t) || "uuid".equals(t);
    }

    /**
     * The join a {@code relation.field} path needs. {@code targetName} is the target ENTITY - it names
     * the physical table and prefixes its columns; {@code targetAlias} is only the SQL alias, and the
     * two differ when the same entity is joined twice in one query (the correspondence axis joins the
     * dimension's account and the counter-side account of the same document - see
     * {@link #CORRESPONDENT_SUFFIX}). A null {@code joinType} is derived from the relation - see
     * {@link #joinType(EntityIntent, RelationIntent)}.
     */
    private static Join join(IntentGenerationContext context, IntentModel model, EntityIntent source, RelationIntent relation,
            EntityIntent target, String targetName, String targetAlias, String baseAlias, String joinType) {
        if (joinType == null) {
            joinType = joinType(source, relation);
        }
        String fkColumn = quote(column(source.getName(), relation.getName()));
        // A cross-model target's table and primary-key column come from the resolved owner model -
        // this model's intent-prefixed naming would point at a non-existent local table.
        CrossModelSupport.TargetInfo info = crossModelInfo(context, model, relation);
        if (info != null) {
            return new Join(info.tableDataName(), targetAlias,
                    baseAlias + "." + fkColumn + " = " + targetAlias + "." + quote(info.keyColumn()), joinType);
        }
        FieldIntent targetPk = target == null ? null : primaryKeyOf(target);
        String pkColumn = quote(column(targetName, targetPk == null ? "id" : targetPk.getName()));
        return new Join(IntentNaming.tableName(context, targetName), targetAlias,
                baseAlias + "." + fkColumn + " = " + targetAlias + "." + pkColumn, joinType);
    }

    /**
     * The join type a to-one relation is crossed with: {@code INNER} when every source row has the
     * relation, {@code LEFT} otherwise. Mirrors the EDM generator's nullability rule for the FK column,
     * so the join is exactly as strict as the schema - an optional relation left unset must not remove
     * the row from a report that never asked to filter on it (dirigible #7105). A filter over the
     * relation still behaves as authored: {@code Store.name = 'X'} is false for a row with no store
     * under either join, and a left join additionally lets {@code Store.name IS NULL} be expressed.
     */
    static String joinType(EntityIntent source, RelationIntent relation) {
        return mandatory(source, relation) ? REQUIRED_JOIN_TYPE : OPTIONAL_JOIN_TYPE;
    }

    /**
     * Whether every row has the relation set - the same rule that makes the EDM generator emit the FK
     * column NOT NULL: {@code required: true}, or the composition whose FK the EDM makes NOT NULL.
     * Which composition that is depends on the entity, not on the relation alone - see
     * {@link #impliedRequiredComposition(EntityIntent, RelationIntent)}.
     */
    private static boolean mandatory(EntityIntent source, RelationIntent relation) {
        return relation.isRequired() || impliedRequiredComposition(source, relation);
    }

    /**
     * Whether this is the composition the EDM generator implicitly makes NOT NULL - which is only the
     * FIRST one the entity declares.
     *
     * <p>
     * A second composition is legal (the parser tolerates it, refusing only {@code whenMasterDeleted}
     * there) and {@code EdmIntentGenerator} emits its FK as a plain nullable association unless
     * {@code required: true} says otherwise. Reading {@code isComposition()} alone therefore claimed a
     * strictness the schema does not have, and a report reaching through a second, optional composition
     * INNER JOINed a nullable FK - dropping every row that left it unset, the exact {@code #7105}
     * symptom in the one case that fix believed it had covered (dirigible #7140). A cross-model
     * relation is never implicitly required either: the owner model owns the row, and the local FK
     * follows {@code required:} alone. The iteration mirrors the EDM's own - same kinds, same skips,
     * declaration order - so the two cannot drift on which composition it is.
     */
    private static boolean impliedRequiredComposition(EntityIntent source, RelationIntent relation) {
        if (source == null || !relation.isComposition() || relation.isCrossModel()) {
            return false;
        }
        for (RelationIntent declared : source.getRelations()) {
            if (!isToOne(declared) || declared.isCrossModel() || declared.getName() == null || declared.getTo() == null) {
                continue;
            }
            if (declared.isComposition()) {
                return declared.getName()
                               .equals(relation.getName());
            }
        }
        return false;
    }

    /**
     * The two relation kinds that own an FK column on the declaring entity - the ones a report joins.
     */
    private static boolean isToOne(RelationIntent relation) {
        return "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
    }

    /**
     * The SQL alias a relation's target table is joined under: the target entity name, which is what
     * every report has always emitted - except when the source declares MORE THAN ONE to-one relation
     * to that same target ({@code billTo} / {@code shipTo} -> {@code Customer}). Keying the alias on
     * the target alone collapsed those onto one join through {@code putIfAbsent}: the first ON
     * condition won, both references read the same joined row, and since #7105 whichever was resolved
     * first also decided INNER vs LEFT for both (dirigible #7140). Ambiguous targets are therefore
     * suffixed with the relation, while the relation NAMED after its target keeps the plain alias - so
     * a model with one relation per target, which is nearly all of them, emits byte-identical SQL to
     * before.
     */
    private static String joinAlias(EntityIntent source, RelationIntent relation, String targetName) {
        if (source == null || relation == null || relation.getName() == null) {
            return targetName;
        }
        int references = 0;
        for (RelationIntent declared : source.getRelations()) {
            if (isToOne(declared) && Objects.equals(declared.getTo(), relation.getTo())
                    && Objects.equals(declared.getModel(), relation.getModel())) {
                references++;
            }
        }
        String pascal = IntentNaming.pascalCase(relation.getName());
        return references > 1 && !pascal.equals(targetName) ? targetName + "_" + pascal : targetName;
    }

    /**
     * {@link #joinAlias(EntityIntent, RelationIntent, String)} with {@code aliasSuffix} appended, made
     * safe to emit - the one place a join alias is minted, so the resolver and the filter rewriter
     * agree.
     */
    private static String joinAlias(EntityIntent source, RelationIntent relation, String targetName, String aliasSuffix) {
        return tableAlias(joinAlias(source, relation, targetName) + aliasSuffix);
    }

    /**
     * The unquoted table alias for a name - the name itself, unless some supported database parses it
     * as a keyword (dirigible #8234): then it carries {@link #RESERVED_ALIAS_SUFFIX}, so an entity may
     * be called {@code Order}, {@code User}, {@code Group}, {@code Value}, {@code Year} or {@code Key}
     * and its reports, balance views and correspondence views still run. The suffix keeps every other
     * alias byte-identical, and a suffixed alias ({@code OrderCorrespondent}, {@code Order__LANG}) is
     * never a keyword, so only the bare name is ever touched.
     *
     * @param name the entity name (or a derived alias)
     * @return the alias to emit
     */
    private static String tableAlias(String name) {
        return SqlReservedWords.isReserved(name) ? name + RESERVED_ALIAS_SUFFIX : name;
    }

    /**
     * The resolved owner-model facts for a cross-model relation, or null for a same-model one.
     * Resolution mirrors the EDM generator (workspace, then registry; convention fallback only with a
     * null context) and fails loudly for an unresolvable dependency - generate leaf-first.
     */
    private static CrossModelSupport.TargetInfo crossModelInfo(IntentGenerationContext context, IntentModel model,
            RelationIntent relation) {
        if (!relation.isCrossModel()) {
            return null;
        }
        for (UsesIntent uses : model.getUses()) {
            if (relation.getModel()
                        .equals(uses.getModel())) {
                return CrossModelSupport.resolve(context, uses, relation.getTo());
            }
        }
        return null;
    }

    private static void registerJoin(Map<String, Join> joins, ColumnRef ref) {
        if (ref.via != null) {
            joins.putIfAbsent(ref.via.alias, ref.via);
        }
        if (ref.join != null) {
            joins.putIfAbsent(ref.join.alias, ref.join);
        }
        // The language join is registered right after the entity join it hangs off, so the emitted FROM
        // clause always introduces an alias before the join that references it. Two translated columns
        // of the same entity share one join - same alias, same ON.
        if (ref.languageJoin != null) {
            joins.putIfAbsent(ref.languageJoin.alias, ref.languageJoin);
        }
    }

    /**
     * The SQL, built from the very {@code columns} / {@code joins} / {@code conditions} the document
     * carries - so the structured model and the materialised {@code query} cannot disagree.
     *
     * <p>
     * That is the contract the report editor's round-trip guard checks: it rebuilds the query from the
     * structured model on open and, when the two match, lets the visual builder own the query. A
     * generated report whose model said something else than its query opened dirty and was rewritten
     * destructively on save (dirigible #6675) - so the emission here is aligned token for token with
     * {@code buildQuery()} in {@code editor-report/js/editor.js}. Keep the two in step.
     *
     * @param baseTable the physical base table (unquoted; blank for a source-less report)
     * @param baseAlias the base-table alias
     * @param joins the emitted join rows
     * @param columns the emitted column rows
     * @param where the WHERE predicate, or null/blank for none
     * @return the query
     */
    private static String buildQuery(String baseTable, String baseAlias, List<Map<String, Object>> joins, List<Map<String, Object>> columns,
            String where) {
        List<String> selectParts = new ArrayList<>();
        List<String> groupParts = new ArrayList<>();
        for (Map<String, Object> column : columns) {
            String term = columnTerm(column);
            String aggregate = (String) column.get("aggregate");
            if (!Boolean.FALSE.equals(column.get("select"))) {
                selectParts.add(("NONE".equals(aggregate) ? term : aggregate + "(" + term + ")") + " as \"" + column.get("alias") + "\"");
            }
            if (Boolean.TRUE.equals(column.get("grouping"))) {
                groupParts.add(term);
            }
        }
        StringBuilder sql = new StringBuilder();
        // A report with neither dimensions nor measures still has to run, so it selects everything -
        // the builder has no columns to own there anyway, and the editor opens it free-style.
        sql.append("SELECT ")
           .append(selectParts.isEmpty() ? "*" : String.join(", ", selectParts));
        if (!baseTable.isBlank()) {
            sql.append("\nFROM ")
               .append(quote(baseTable))
               .append(" as ")
               .append(baseAlias);
        }
        for (Map<String, Object> join : joins) {
            sql.append('\n')
               .append(join.get("type"))
               .append(" JOIN ")
               .append(quote((String) join.get("name")))
               .append(" as ")
               .append(join.get("alias"))
               .append(" ON ")
               .append(join.get("condition"));
        }
        if (where != null && !where.isBlank()) {
            sql.append("\nWHERE ")
               .append(where);
        }
        if (!groupParts.isEmpty()) {
            sql.append("\nGROUP BY ")
               .append(String.join(", ", groupParts));
        }
        return sql.toString();
    }

    /**
     * What a column contributes to SELECT and GROUP BY: its {@code expression} verbatim when it has one
     * (a date bucket, an ageing CASE, a balance window), the bare star of a {@code count(*)} measure,
     * else its quoted qualified physical column.
     *
     * @param column the emitted column row
     * @return the SQL term
     */
    private static String columnTerm(Map<String, Object> column) {
        String expression = (String) column.get("expression");
        if (expression != null) {
            return expression;
        }
        String name = (String) column.get("name");
        return "*".equals(name) ? name : column.get("table") + "." + quote(name);
    }

    /** The joins as the {@code .report} rows the editor's builder reads and re-emits. */
    private static List<Map<String, Object>> joinRows(Map<String, Join> joins) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Join join : joins.values()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("alias", join.alias);
            row.put("name", join.table);
            // A language join is LEFT: an untranslated row - or a caller with no language at all - must
            // still appear, carrying the base value the SELECT's COALESCE then falls back to. So is the
            // correspondence axis, for the line whose document has nothing on the counter side.
            row.put("type", join.type);
            row.put("condition", join.on);
            rows.add(row);
        }
        return rows;
    }

    /**
     * The lifecycle predicate a report is restricted by:
     * {@code <alias>."<STATUS FK>" IN (<stage ids>)}.
     *
     * <p>
     * An aggregate over an entity that carries a {@code function: EntityStatus} is wrong by default -
     * drafts nobody has issued, cancelled and voided rows all land in the sum unless the author
     * remembers a status predicate. So a report whose source is stage-classified (see
     * {@link LifecycleStages}) and which aggregates defaults to {@code live}: {@code scope: all} is the
     * explicit opt-out, an explicit stage name selects that stage, and a report whose dimensions or
     * {@code filter} already speak about the status is left exactly as authored (its own predicate is
     * authoritative, and a breakdown BY status must not lose its draft rows).
     *
     * <p>
     * When the nomenclature carries no stage classification at all there is nothing to default to - the
     * omission is then reported as a generation warning rather than silently producing an inflated
     * total, which is the whole point of this feature (dirigible #6645).
     *
     * @return the condition, or {@code null} when the report counts every row
     */
    private static Map<String, Object> scopeCondition(IntentGenerationContext context, IntentModel model, EntityIntent source,
            String baseAlias, ReportIntent report, boolean aggregated) {
        RelationIntent status = LifecycleStages.statusRelation(source);
        if (status == null || status.getTo() == null) {
            return null;
        }
        String declared = report.getNormalizedScope();
        if (LifecycleStages.SCOPE_ALL.equals(declared)) {
            return null;
        }
        // A cross-model nomenclature is seeded in its owner model, so no stage is resolvable here; the
        // parser rejects an explicit scope in that case and the warning below still covers the omission.
        Map<String, List<Integer>> stages = status.isCrossModel() ? Map.of() : LifecycleStages.stagesOf(model, status.getTo());
        String stage = declared;
        if (stage == null) {
            if (!aggregated || referencesStatus(report, status.getName())) {
                return null;
            }
            if (stages.isEmpty()) {
                context.addIssue("report [" + report.getName() + "] aggregates over [" + source.getName()
                        + "], which carries a lifecycle status [" + status.getName()
                        + "], but neither declares `scope:` nor filters on that status - draft, cancelled and voided rows are"
                        + " counted in every total. Classify the seed rows of [" + status.getTo()
                        + "] with `stage:` (draft/live/cancelled/void), or declare `scope: all` to count them deliberately.");
                return null;
            }
            stage = LifecycleStages.LIVE;
        }
        List<Integer> ids = stages.get(stage);
        if (ids == null || ids.isEmpty()) {
            context.addIssue("report [" + report.getName() + "] scope [" + stage + "] matches no seed row of [" + status.getTo()
                    + "] - the report is generated over every status");
            return null;
        }
        return condition(baseAlias + "." + quote(column(source.getName(), status.getName())), "IN", "(" + ids.stream()
                                                                                                             .map(String::valueOf)
                                                                                                             .collect(Collectors.joining(
                                                                                                                     ", "))
                + ")");
    }

    /**
     * Whether the report already speaks about its source's status - as a dimension (a breakdown BY
     * status) or inside its {@code filter} (a hand-written predicate). Either way the authored intent
     * wins over the implicit {@code live} default.
     */
    private static boolean referencesStatus(ReportIntent report, String relationName) {
        if (relationName == null || relationName.isBlank()) {
            return false;
        }
        Pattern token = Pattern.compile("\\b" + Pattern.quote(relationName) + "\\b");
        for (String dimension : report.getDimensions()) {
            if (dimension != null && token.matcher(dimension)
                                          .find()) {
                return true;
            }
        }
        return report.getFilter() != null && token.matcher(report.getFilter())
                                                  .find();
    }

    /**
     * A report has no field-level scoping: its query runs as written and every row it returns reaches
     * everyone the report itself is readable by. So a report that groups by, sums or filters on a
     * {@code visibleTo:} field re-serves the restricted figure through a second door - the same leak
     * the entity closed, one artefact further out. It is a legitimate thing to author (a payroll report
     * over payroll data is exactly the point), so this is a generation warning rather than a refusal:
     * the author is told which report re-exposes which field, and scopes the report's own roles
     * accordingly.
     *
     * <p>
     * Own fields and one-hop {@code relation.field} paths are both scanned, over every expression of
     * the report and of a union's members of this model.
     */
    private static void warnOnRestrictedColumns(IntentGenerationContext context, IntentModel model, EntityIntent source,
            ReportIntent report) {
        if (source == null) {
            return;
        }
        Set<RestrictedField> read = new LinkedHashSet<>(restrictedFields(model, source, readExpressions(report)));
        List<String> shown = new ArrayList<>(report.getDimensions());
        shown.addAll(report.getColumns());
        shown.add(report.getCorrespondence());
        read.addAll(restrictedLabels(model, source, shown));
        read.addAll(restrictedFields(model, source, notExistsSourcePaths(report)));
        for (ReportUnionMemberIntent member : report.getUnion()) {
            EntityIntent entity = member.getModel() == null ? entityByName(model, member.getSource()) : null;
            if (entity != null) {
                read.addAll(restrictedFields(model, entity, readExpressions(member)));
            }
        }
        for (RestrictedField restricted : read) {
            warnRestrictedColumn(context, report, restricted.entity()
                                                            .getName(),
                    restricted.field());
        }
    }

    /**
     * The expressions a report reads its source by: what it shows, sums, filters on, windows by,
     * buckets by and compares a parameter with. What its {@code notExists:} compares is
     * {@link #notExistsSourcePaths}.
     *
     * @param report the report
     * @return the expressions, as authored
     */
    public static List<String> readExpressions(ReportIntent report) {
        List<String> expressions = new ArrayList<>(report.getDimensions());
        expressions.addAll(report.getColumns());
        expressions.addAll(report.getMeasures());
        expressions.addAll(Arrays.asList(report.getFilter(), report.getHaving(), report.getDate(), report.getDebit(), report.getCredit(),
                report.getAccount(), report.getCorrespondence()));
        ReportAgingIntent aging = report.getAging();
        if (aging != null) {
            expressions.addAll(Arrays.asList(aging.getDue(), aging.getAmount(), aging.getDate()));
        }
        report.getParameters()
              .forEach(parameter -> expressions.add(parameter.getTarget()));
        expressions.removeIf(Objects::isNull);
        return expressions;
    }

    /**
     * The paths a report's {@code notExists:} reads its source by: the source side of each
     * {@code match} pair and the {@code between} value (dirigible #9859). Which rows the report lists
     * depends on them. They are apart from {@link #readExpressions} because a bare to-one among them is
     * compared by its key, while a dimension shows it by its target's label.
     *
     * @param report the report
     * @return the paths, as authored; empty without a {@code notExists:}
     */
    public static List<String> notExistsSourcePaths(ReportIntent report) {
        ReportNotExistsIntent notExists = report.getNotExists();
        if (notExists == null) {
            return List.of();
        }
        List<String> paths = new ArrayList<>(notExists.getMatch()
                                                      .values());
        paths.add(notExists.getBetween()
                           .get("value"));
        paths.removeIf(Objects::isNull);
        return paths;
    }

    /**
     * Every expression a union's member reads its own source by.
     *
     * @param member the member
     * @return the expressions, as authored
     */
    public static List<String> readExpressions(ReportUnionMemberIntent member) {
        List<String> expressions = new ArrayList<>(member.getColumns()
                                                         .values());
        expressions.addAll(Arrays.asList(member.getCounterparty(), member.getDate(), member.getDue(), member.getAmount(), member.getDebit(),
                member.getCredit(), member.getFilter()));
        expressions.removeIf(Objects::isNull);
        return expressions;
    }

    /**
     * A {@code visibleTo:} field an expression reads.
     *
     * @param entity the entity that declares, and restricts, the field
     * @param field the field
     */
    public record RestrictedField(EntityIntent entity, FieldIntent field) {
    }

    /**
     * The {@code visibleTo:} fields the expressions read off a source entity: its own fields, and the
     * fields of a same-model entity one {@code relation.field} hop away. A token is matched as a whole
     * word, so {@code supplier.name} reads the supplier's name and not the source's own.
     *
     * @param model the intent
     * @param source the entity the expressions are rooted at
     * @param expressions the expressions; null entries are skipped
     * @return the restricted fields read, own fields first, without repeats
     */
    public static List<RestrictedField> restrictedFields(IntentModel model, EntityIntent source, List<String> expressions) {
        List<RestrictedField> restricted = new ArrayList<>();
        for (FieldIntent field : source.getFields()) {
            if (!field.getVisibleTo()
                      .isEmpty()
                    && mentions(expressions, field.getName())) {
                restricted.add(new RestrictedField(source, field));
            }
        }
        for (RelationIntent relation : source.getRelations()) {
            EntityIntent target = relation.getTo() == null ? null : entityByName(model, relation.getTo());
            if (target == null) {
                continue;
            }
            for (FieldIntent field : target.getFields()) {
                if (!field.getVisibleTo()
                          .isEmpty()
                        && mentions(expressions, relation.getName() + "." + field.getName())) {
                    restricted.add(new RestrictedField(target, field));
                }
            }
        }
        return restricted;
    }

    /**
     * The {@code visibleTo:} labels a report shows (dirigible #9870): a bare to-one among its
     * dimensions, columns or correspondence, and the to-one a {@code relation.relation} dimension ends
     * in (#9321), are shown by their target's label field - the column the report selects for them. One
     * compared by its key - in a filter, a parameter or a {@code notExists:} - reads no label, so only
     * the shown references are passed.
     *
     * @param model the intent
     * @param source the entity the references are rooted at
     * @param shown the references the report shows; null entries are skipped
     * @return the restricted labels shown, in the order of the references
     */
    public static List<RestrictedField> restrictedLabels(IntentModel model, EntityIntent source, List<String> shown) {
        List<RestrictedField> restricted = new ArrayList<>();
        for (String authored : shown) {
            String reference = authored == null ? null : authored.trim();
            if (reference != null && relationPathLeaf(model, source, reference) != null) {
                int dot = reference.indexOf('.');
                restricted.addAll(restrictedLabels(model, entityByName(model, relationByName(source, reference.substring(0, dot)).getTo()),
                        List.of(reference.substring(dot + 1))));
                continue;
            }
            RelationIntent relation = reference == null ? null : relationByName(source, reference);
            if (relation == null || relation.isCrossModel() || !isToOne(relation)) {
                continue;
            }
            EntityIntent target = entityByName(model, relation.getTo());
            FieldIntent label = target == null ? null : fieldByName(target, labelFieldName(target));
            if (label != null && !label.getVisibleTo()
                                       .isEmpty()) {
                restricted.add(new RestrictedField(target, label));
            }
        }
        return restricted;
    }

    /** The report re-exposes one restricted field - say which, and to whom the entity restricts it. */
    private static void warnRestrictedColumn(IntentGenerationContext context, ReportIntent report, String entityName, FieldIntent field) {
        context.addIssue("report [" + report.getName() + "] reads [" + entityName + "." + field.getName() + "], which [" + entityName
                + "] restricts to " + field.getVisibleTo()
                + " with `visibleTo` - a report carries no field-level scoping, so everyone who may open it sees the value");
    }

    /** Whether any of the expressions mentions the token as a whole word (dotted paths included). */
    private static boolean mentions(List<String> expressions, String token) {
        Pattern pattern = Pattern.compile("(?<![\\w.])" + Pattern.quote(token) + "\\b", Pattern.CASE_INSENSITIVE);
        for (String expression : expressions) {
            if (expression != null && pattern.matcher(expression)
                                             .find()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Rewrite the intent filter's field names to qualified physical columns; pass other tokens through.
     */
    private static String buildWhere(IntentGenerationContext context, IntentModel model, EntityIntent source, String baseAlias,
            Map<String, Join> joins, String filter) {
        if (filter == null || filter.isBlank() || source == null) {
            return filter == null ? null : ReportMoments.rewrite(filter.trim());
        }
        String where = outsideLiterals(filter, text -> rewriteNames(context, model, source, baseAlias, joins, text));
        // Authors used to the intent's guard syntax write `Status == 2`; SQL equality is a single
        // `=` (H2 tolerates `==`, PostgreSQL rejects it), so normalize. `<=`/`>=`/`!=` are untouched.
        // Normalize only OUTSIDE single-quoted string literals so a value literal that itself contains
        // `==` (e.g. Code == 'A==B') is left intact.
        where = normalizeEqualityOperator(where);
        // Relative moments last (dirigible #8435): their SQL spells YEAR/MONTH/DAY, which the field
        // rewriting above must never see.
        return ReportMoments.rewrite(where.trim());
    }

    /**
     * Rewrite the names in a piece of the filter that holds no string literal: a {@code Relation.Field}
     * reference, a field of the source and a bare to-one relation each become their qualified column.
     */
    private static String rewriteNames(IntentGenerationContext context, IntentModel model, EntityIntent source, String baseAlias,
            Map<String, Join> joins, String text) {
        String where = rewriteDottedReferences(text, (relationName, fieldName) -> {
            RelationIntent relation = relationByName(source, relationName);
            if (relation == null || relation.getTo() == null) {
                return null;
            }
            EntityIntent target = entityByName(model, relation.getTo());
            String targetName = relation.getTo();
            // The alias may be suffixed per relation (two hops to one target); the physical column is
            // always prefixed with the target ENTITY - the table it lives on has one name.
            String targetAlias = joinAlias(source, relation, targetName, "");
            joins.putIfAbsent(targetAlias, join(context, model, source, relation, target, targetName, targetAlias, baseAlias, null));
            return targetAlias + "." + quote(column(targetName, fieldName));
        });
        for (FieldIntent field : source.getFields()) {
            if (field.getName() != null && !field.getName()
                                                 .isBlank()) {
                where = where.replaceAll("\\b" + Pattern.quote(field.getName()) + "\\b",
                        Matcher.quoteReplacement(baseAlias + "." + quote(column(source.getName(), field.getName()))));
            }
        }
        // A bare to-one RELATION name filters by its FK column (`Status != 8` -> the status FK
        // id column) - previously it passed through untranslated and broke the generated SQL.
        // The negative lookahead skips join-alias usages (`Customer."CUSTOMER_NAME"` from the
        // dotted-ref pass above); the lookbehind skips already-qualified column tokens.
        if (source.getRelations() != null) {
            for (RelationIntent relation : source.getRelations()) {
                if (relation.getName() != null && !relation.getName()
                                                           .isBlank()) {
                    where = where.replaceAll("(?<![.\"\\w])" + Pattern.quote(relation.getName()) + "\\b(?!\\s*[.\"])",
                            Matcher.quoteReplacement(baseAlias + "." + quote(column(source.getName(), relation.getName()))));
                }
            }
        }
        return where;
    }

    /**
     * Rewrite a filter piece by piece, leaving its single-quoted string literals as written: they are
     * values, whatever they spell (dirigible #9553). A doubled quote needs no care - it reads as two
     * adjacent literals with nothing between them.
     *
     * @param filter the WHERE fragment
     * @param rewrite what to apply to each piece between the literals
     * @return the fragment with everything but its literals rewritten
     */
    private static String outsideLiterals(String filter, UnaryOperator<String> rewrite) {
        StringBuilder out = new StringBuilder(filter.length());
        int i = 0;
        while (i < filter.length()) {
            int start = filter.indexOf('\'', i);
            if (start < 0) {
                start = filter.length();
            }
            int close = filter.indexOf('\'', start + 1);
            int end = close < 0 ? filter.length() : close + 1;
            out.append(rewrite.apply(filter.substring(i, start)))
               .append(filter, start, end);
            i = end;
        }
        return out.toString();
    }

    /**
     * Rewrite every {@code Relation.Field} reference in the filter - an identifier, a dot and an
     * identifier, bounded by non-word characters - through the mapping, left to right in one pass; a
     * {@code null} mapping keeps the reference as written. A hand-rolled scan rather than an unanchored
     * regex {@code find()}: the filter is request-tainted since the dry-run validation endpoint, and
     * this walk provably touches every character once.
     *
     * @param filter the authored WHERE fragment
     * @param mapping relation name and field name to the SQL that replaces the reference, or
     *        {@code null}
     * @return the fragment with the references rewritten
     */
    private static String rewriteDottedReferences(String filter, BinaryOperator<String> mapping) {
        StringBuilder out = new StringBuilder(filter.length());
        int length = filter.length();
        int i = 0;
        while (i < length) {
            if (!isIdentifierStart(filter.charAt(i)) || (i > 0 && isWordCharacter(filter.charAt(i - 1)))) {
                out.append(filter.charAt(i++));
                continue;
            }
            int relationEnd = identifierEnd(filter, i);
            boolean dotted =
                    relationEnd + 1 < length && filter.charAt(relationEnd) == '.' && isIdentifierStart(filter.charAt(relationEnd + 1));
            int fieldEnd = dotted ? identifierEnd(filter, relationEnd + 1) : relationEnd;
            if (dotted && (fieldEnd == length || !isWordCharacter(filter.charAt(fieldEnd)))) {
                String rewritten = mapping.apply(filter.substring(i, relationEnd), filter.substring(relationEnd + 1, fieldEnd));
                out.append(rewritten != null ? rewritten : filter.substring(i, fieldEnd));
            } else {
                out.append(filter, i, fieldEnd);
            }
            i = fieldEnd;
        }
        return out.toString();
    }

    /** The index just past the identifier that starts at {@code start}. */
    private static int identifierEnd(String text, int start) {
        int end = start + 1;
        while (end < text.length() && isIdentifierPart(text.charAt(end))) {
            end++;
        }
        return end;
    }

    private static boolean isIdentifierStart(char c) {
        return c == '_' || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private static boolean isIdentifierPart(char c) {
        return isIdentifierStart(c) || (c >= '0' && c <= '9');
    }

    /**
     * What a regex word boundary counts as a word character - the reference must not sit inside one.
     */
    private static boolean isWordCharacter(char c) {
        return c == '_' || Character.isLetterOrDigit(c);
    }

    /**
     * Collapse the guard-style {@code ==} equality operator to SQL {@code =}, but only outside
     * single-quoted string literals so a literal value containing {@code ==} is preserved verbatim.
     *
     * @param where the WHERE fragment
     * @return the fragment with operator-level {@code ==} collapsed to {@code =}
     */
    private static String normalizeEqualityOperator(String where) {
        StringBuilder result = new StringBuilder(where.length());
        boolean inStringLiteral = false;
        for (int i = 0; i < where.length(); i++) {
            char current = where.charAt(i);
            if (current == '\'') {
                inStringLiteral = !inStringLiteral;
                result.append(current);
            } else if (!inStringLiteral && current == '=' && i + 1 < where.length() && where.charAt(i + 1) == '=') {
                result.append('=');
                i++;
            } else {
                result.append(current);
            }
        }
        return result.toString();
    }

    /**
     * The WHERE predicate as the structured {@code conditions} rows the editor's builder owns - or
     * {@code null} when it cannot be represented, in which case the query string stays the only source
     * of truth and the editor opens the report free-style.
     *
     * <p>
     * The rows must reproduce the predicate exactly ({@link #predicate}), so the filter is only
     * decomposed when every {@code AND}-separated term is a plain binary comparison. A term carrying an
     * unbalanced quote or an {@code OR} is refused: the first means the split cut through a string
     * literal, and the second means dropping the filter's parentheses around the whole predicate would
     * change how it binds against the appended scope condition.
     *
     * @param filter the rewritten filter, or null/blank for none
     * @param scope the lifecycle scope condition, or null for none
     * @return the conditions (possibly empty), or null when the predicate does not round-trip
     */
    private static List<Map<String, Object>> conditions(String filter, Map<String, Object> scope) {
        List<Map<String, Object>> conditions = new ArrayList<>();
        if (filter != null && !filter.isBlank()) {
            for (String term : filter.trim()
                                     .split(" AND ")) {
                Matcher matcher = SIMPLE_CONDITION.matcher(term);
                if (!matcher.matches() || countOf(term, '\'') % 2 != 0 || OR_OPERATOR.matcher(term)
                                                                                     .find()) {
                    return null;
                }
                conditions.add(condition(matcher.group(1), matcher.group(2), matcher.group(3)
                                                                                    .trim()));
            }
        }
        if (scope != null) {
            conditions.add(scope);
        }
        return conditions;
    }

    private static Map<String, Object> condition(String left, String operation, String right) {
        Map<String, Object> condition = new LinkedHashMap<>();
        condition.put("left", left);
        condition.put("operation", operation);
        condition.put("right", right);
        return condition;
    }

    /** The conditions as the WHERE predicate - the inverse of {@link #conditions}. */
    private static String predicate(List<Map<String, Object>> conditions) {
        return conditions.stream()
                         .map(condition -> condition.get("left") + " " + condition.get("operation") + " " + condition.get("right"))
                         .collect(Collectors.joining(" AND "));
    }

    /**
     * The WHERE predicate for a filter the builder cannot represent: the filter is parenthesised
     * whenever anything is appended to it, so neither the lifecycle scope nor a parameter predicate can
     * rebind it - an {@code OR}-carrying filter is exactly the one that does not round-trip, and
     * {@code AND} binds tighter than {@code OR}.
     *
     * @param filter the rewritten filter, or null/blank for none
     * @param scope the lifecycle scope condition, or null for none
     * @param parameters the parameter predicate, or null for none
     * @return the predicate, or null when there is nothing to filter by
     */
    private static String rawWhere(String filter, Map<String, Object> scope, String parameters) {
        String appended = and(scope == null ? null : predicate(List.of(scope)), parameters);
        if (filter == null || filter.isBlank()) {
            return appended;
        }
        return appended == null ? filter : "(" + filter + ") AND " + appended;
    }

    /**
     * The two predicates ANDed, tolerating either being absent. The left one is already parenthesised
     * where it needs to be ({@link #rawWhere}); a parameter predicate is a conjunction of plain
     * comparisons, so it needs none.
     *
     * @param left the left predicate, or null
     * @param right the right predicate, or null
     * @return the combined predicate, or null when both are absent
     */
    private static String and(String left, String right) {
        if (left == null || left.isBlank()) {
            return right;
        }
        if (right == null || right.isBlank()) {
            return left;
        }
        return left + " AND " + right;
    }

    private static int countOf(String value, char character) {
        int count = 0;
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) == character) {
                count++;
            }
        }
        return count;
    }

    /**
     * The report's read gate. A {@code permissions[].can: [<Report>:read]} token names the roles that
     * may open it, in which case the convention role is neither the gate nor declared; a report no
     * token names keeps the convention {@code <project>.Report.<Report>ReadOnly} - and so does one only
     * {@code additive: true} entries name, whose roles are added after it (issue #8852). Either gate
     * also admits the deployment's extra roles ({@code .settings} {@code access.extraRoles}), appended
     * after its own. A report has no write gate - it is a query.
     *
     * @param context the generation context
     * @param reportName the report's declared name
     * @param gates the authored read / write role sets
     * @return the report's {@code security} attributes
     */
    private static Map<String, Object> security(IntentGenerationContext context, String reportName, PermissionSupport.Gates gates) {
        Map<String, Object> security = new LinkedHashMap<>();
        String authoredRead = gates.readRoles(reportName);
        security.put("generateDefaultRoles", authoredRead != null ? "false" : "true");
        String project = context.getProjectName();
        String prefix = project == null || project.isEmpty() ? IntentNaming.baseName(context) : project;
        security.put("roleRead", gates.reportReadGate(prefix, reportName));
        return security;
    }

    private static Map<String, Object> column(String tableAlias, String alias, String physicalColumn, String reportType, String aggregate,
            boolean grouping) {
        return column(tableAlias, alias, physicalColumn, reportType, aggregate, grouping, null);
    }

    /**
     * One {@code columns} row.
     *
     * @param tableAlias the alias of the table the column lives on
     * @param alias the display alias
     * @param physicalColumn the physical column name (unquoted; {@code *} for a bare aggregate)
     * @param reportType the SQL type the report editor records
     * @param aggregate the aggregate function, or {@code NONE}
     * @param grouping whether the column is part of the GROUP BY
     * @param expression the verbatim SQL the column emits instead of its qualified physical column (a
     *        date bucket, an ageing CASE, a balance window), or null. The report editor's builder reads
     *        it back, which is what keeps a computed dimension from degrading to its raw column on
     *        save.
     * @return the row
     */
    private static Map<String, Object> column(String tableAlias, String alias, String physicalColumn, String reportType, String aggregate,
            boolean grouping, String expression) {
        Map<String, Object> column = new LinkedHashMap<>();
        column.put("table", tableAlias);
        column.put("alias", alias);
        column.put("name", physicalColumn);
        if (expression != null) {
            column.put("expression", expression);
        }
        column.put("type", reportType);
        column.put("aggregate", aggregate);
        column.put("select", Boolean.TRUE);
        column.put("grouping", grouping && "NONE".equals(aggregate));
        column.put("tId", translationId(alias));
        column.put("label", alias);
        // Rendering metadata carried on the model so every report UI aligns and formats consistently:
        // numeric columns right-align; decimals carry the platform money pattern.
        boolean numeric = "INTEGER".equals(reportType) || "BIGINT".equals(reportType) || "DECIMAL".equals(reportType);
        column.put("align", numeric ? "right" : "left");
        if ("DECIMAL".equals(reportType)) {
            column.put("pattern", "### ### ### ##0.00");
        }
        return column;
    }

    private static String column(String entityName, String fieldName) {
        return IntentNaming.upperSnake(entityName) + "_" + IntentNaming.upperSnake(fieldName);
    }

    /**
     * Double-quote a physical identifier (table or column) so the SQL is portable. Dirigible creates
     * tables/columns as quoted UPPER_SNAKE, and PostgreSQL folds <i>unquoted</i> identifiers to lower
     * case - so an unquoted {@code LIBRARY_LOAN} / {@code LOAN_DUE_ON} would never match the actual
     * object on Postgres. Table aliases are intentionally left unquoted (they fold consistently on both
     * sides), which is why an alias must not be a keyword - see {@link #tableAlias(String)}. H2 accepts
     * the quoted form too, so the output runs on both.
     */
    private static String quote(String identifier) {
        return "\"" + identifier + "\"";
    }

    /** A string as a SQL literal - single quotes doubled, so an authored label cannot break the SQL. */
    private static String sqlLiteral(String value) {
        return "'" + value.replace("'", "''") + "'";
    }

    private static EntityIntent entityByName(IntentModel model, String name) {
        if (name == null) {
            return null;
        }
        for (EntityIntent entity : model.getEntities()) {
            if (name.equals(entity.getName())) {
                return entity;
            }
        }
        return null;
    }

    private static FieldIntent fieldByName(EntityIntent entity, String name) {
        if (entity == null || name == null) {
            return null;
        }
        for (FieldIntent field : entity.getFields()) {
            if (name.equals(field.getName())) {
                return field;
            }
        }
        return null;
    }

    private static RelationIntent relationByName(EntityIntent entity, String name) {
        if (entity == null || name == null) {
            return null;
        }
        for (RelationIntent relation : entity.getRelations()) {
            if (name.equals(relation.getName())) {
                return relation;
            }
        }
        return null;
    }

    private static FieldIntent primaryKeyOf(EntityIntent entity) {
        for (FieldIntent field : entity.getFields()) {
            if (field.isPrimaryKey() && field.getName() != null) {
                return field;
            }
        }
        return null;
    }

    /** Logical intent field type to the SQL type the report editor records. */
    private static String reportType(String type) {
        if (type == null) {
            return "CHARACTER VARYING";
        }
        switch (type.toLowerCase(Locale.ROOT)) {
            case "integer":
            case "int":
                return "INTEGER";
            case "long":
                return "BIGINT";
            case "decimal":
            case "double":
                return "DECIMAL";
            case "boolean":
                return "BOOLEAN";
            case "date":
                return "DATE";
            case "timestamp":
                return "TIMESTAMP";
            case "text":
                return "CHARACTER LARGE OBJECT";
            case "uuid":
            case "string":
            default:
                return "CHARACTER VARYING";
        }
    }

    private static String leaf(String reference) {
        int dot = reference.lastIndexOf('.');
        return dot < 0 ? reference : reference.substring(dot + 1);
    }

    /**
     * The translation id a report column is keyed by in the report's catalog - {@code t.<id>}, which
     * the report page heads the column with.
     *
     * @param raw the column's alias
     * @return the id
     */
    public static String translationId(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replace(" ", "")
                  .replace("_", "")
                  .replace(".", "")
                  .replace(":", "")
                  .replace("*", "all");
    }

    /** camelCase / snake_case / dotted-path / spaced identifier to a human label. */
    private static String humanize(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length() + 4);
        boolean capitalizeNext = true;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '_' || c == '-' || c == '.' || c == ' ') {
                if (out.length() > 0 && out.charAt(out.length() - 1) != ' ') {
                    out.append(' ');
                }
                capitalizeNext = true;
                continue;
            }
            if (i > 0 && Character.isUpperCase(c) && !Character.isUpperCase(raw.charAt(i - 1)) && out.length() > 0
                    && out.charAt(out.length() - 1) != ' ') {
                out.append(' ');
            }
            if (capitalizeNext) {
                out.append(Character.toUpperCase(c));
                capitalizeNext = false;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    /**
     * A resolved column reference: where it lives, its physical name + type, display alias, optional
     * join, and - when its entity is multilingual - the language-table join that overlays it.
     */
    private static final class ColumnRef {
        private String tableAlias;
        private String physicalColumn;
        private String reportType;
        /** Whether the column belongs to another model's entity, reached through a cross-model relation. */
        private boolean crossModel;
        /**
         * Whether nothing says a cross-model column's type, so {@link #reportType} is only a display
         * default.
         */
        private boolean typeUnknown;
        private String displayAlias;
        /** Whether the column may hold no value - what makes a parameter predicate coalesce it. */
        private boolean nullable = true;
        private Join join;
        /**
         * The join of the intermediate entity a to-one relation path crosses before {@link #join} (#9321).
         */
        private Join via;
        /** The header a column reached through a relation path shows, when it is not the path's alias. */
        private String leafLabel;
        private Join languageJoin;
        private String languageColumn;
        /**
         * The physical language table, for a translatable column - {@code
         *
        <TABLE>
         * _LANG}.
         */
        private String languageTable;
        /** The qualified base key the language join matches on - {@code <alias>."<KEY>"}. */
        private String languageKey;
        /**
         * A bare to-one relation's key as a {@code select: false} grouping column: an aggregated report
         * groups by it beside the label it shows, so two targets sharing a label stay two rows (#8102).
         */
        private Map<String, Object> key;

        private String qualified() {
            return tableAlias + "." + quote(physicalColumn);
        }

        /**
         * The verbatim SQL a translated column SELECTs (and groups by): the caller's translation with the
         * base value as its fallback. Null when the column needs no overlay, so it stays a plain qualified
         * physical column.
         */
        private String translationExpression() {
            return languageJoin == null ? null : "COALESCE(" + languageJoin.alias + "." + quote(languageColumn) + ", " + qualified() + ")";
        }
    }

    /**
     * A join to another table - INNER for a relation every row has, LEFT for an optional one (see
     * {@link #joinType(EntityIntent, RelationIntent)}), for a language table, and for the correspondent
     * line of a correspondence balance report.
     */
    private static final class Join {
        private final String table;
        private final String alias;
        private final String on;
        private final String type;
        /**
         * Whether this is a translation-table join. Its ON binds {@code :language}, so it is the one join
         * kind that must never be emitted into a generated view - a database view cannot take a named
         * parameter.
         */
        private final boolean language;

        private Join(String table, String alias, String on, String type) {
            this(table, alias, on, type, false);
        }

        private Join(String table, String alias, String on, String type, boolean language) {
            this.table = table;
            this.alias = alias;
            this.on = on;
            this.type = type;
            this.language = language;
        }
    }
}
