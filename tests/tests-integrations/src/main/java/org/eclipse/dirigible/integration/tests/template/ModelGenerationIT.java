/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.template;

import org.apache.commons.io.IOUtils;
import org.eclipse.dirigible.components.ide.template.service.model.GeneratedFile;
import org.eclipse.dirigible.components.ide.template.service.model.ModelGenerationService;
import org.eclipse.dirigible.components.workspace.domain.Project;
import org.eclipse.dirigible.components.workspace.domain.Workspace;
import org.eclipse.dirigible.components.ide.workspace.service.WorkspaceService;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.graalvm.polyglot.Context;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the model-generation pipeline over every template it serves.
 *
 * <p>
 * This started as a parity harness: it generated each fixture through the JavaScript pipeline and
 * through the Java one and compared them byte for byte, which is what let the Java port replace the
 * JavaScript path. The JavaScript path is gone, and with it the oracle - so what remains is the net
 * that oracle left behind: every template still renders, renders the same thing twice, and renders
 * something for each of the shapes that used to be compared (the entity layers, the process glue, a
 * form, a report, a mapping, the additional-page views, and a model another project contributes
 * fields to).
 *
 * <p>
 * Rendering twice is not a formality. The rendered graph is handed to template engines that have
 * been caught writing into it (the Mustache engine adds an indexed twin of every collection), and
 * the descriptor recording what a model was generated with is re-read on the next regeneration - so
 * anything a render leaves behind in the parameters accumulates in a committed file. The second
 * render, and the descriptor assertion below, are what would catch that coming back.
 */
class ModelGenerationIT extends IntegrationTest {

    /** The template rendering the database schema. */
    private static final String TEMPLATE_SCHEMA = "template-application-schema/template/template.js";

    /** The template rendering the Java data-access layer. */
    private static final String TEMPLATE_DAO = "template-application-dao-java/template/template.js";

    /** The template rendering the Java REST layer. */
    private static final String TEMPLATE_REST = "template-application-rest-java/template/template.js";

    /** The template rendering the full application stack. */
    private static final String TEMPLATE_APPLICATION = "template-application-ui-harmonia-java/template/template.js";

    /** The template rendering the process glue. */
    private static final String TEMPLATE_GLUE = "template-application-events-java/template/template.js";

    /** The template rendering a form. */
    private static final String TEMPLATE_FORM = "template-form-builder-harmonia/template/template.js";

    /** The template rendering a standalone report. */
    private static final String TEMPLATE_REPORT = "template-application-ui-harmonia-java/template/template-report-file.js";

    /** The template rendering a mapping into a client-Java mapper. */
    private static final String TEMPLATE_MAPPING = "template-mapping-java/template/template.js";

    /** The project every case generates in. */
    private static final String PROJECT = "generation";

    /** An attribute name no template reads - injected into a copy of a fixture to probe the audit. */
    private static final String UNREAD_ATTRIBUTE = "widgetNobodyReadsThis";

    /** A property's own name key, where the probe attribute is injected next to it. */
    private static final Pattern PROPERTY_NAME = Pattern.compile("\"dataName\"\\s*:");

    /** The extension of the descriptor recording what a model was generated with. */
    private static final String DESCRIPTOR_EXTENSION = ".gen";

    /** The sibling project contributing an entity extension to the model under generation. */
    private static final String CONTRIBUTOR = "contributor";

    /** The column the contributed extension adds, which the merged output has to carry. */
    private static final String CONTRIBUTED_COLUMN = "BOOK_ISBN";

    /**
     * A key an engine appended to the parameter graph rather than one a generator put there: the
     * Mustache engine names its indexed collection twins by suffixing an underscore.
     */
    private static final Pattern ENGINE_ADDED_KEY = Pattern.compile("\"[A-Za-z0-9]+_\"\\s*:");

    /**
     * A Velocity reference that survived rendering. {@code ${JavaTask}} is excluded: it is a literal
     * Flowable delegate expression that generated code carries on purpose.
     */
    private static final Pattern UNRESOLVED_REFERENCE = Pattern.compile("\\$\\{(?!JavaTask\\b)[A-Za-z]\\w*\\}?");

    /**
     * An indented {@code package} or {@code import}, which Java never has. It is what template
     * whitespace looks like once it reaches the output: Velocity gobbles the indentation of a line
     * holding only a directive but not of a line holding only a {@code ##} comment, so an indented
     * comment inside a loop emits its leading spaces once per iteration and they flush in front of the
     * next literal the template renders - the first import (#6754).
     */
    private static final Pattern INDENTED_TOP_LEVEL_DECLARATION = Pattern.compile("^([ \\t]+)(package|import)[ \\t]", Pattern.MULTILINE);

    /**
     * Two or more consecutive blank lines, which Java never has. It is what a collapsed
     * {@code #if}/{@code #end} block leaves behind: Velocity gobbles the newline of a line holding only
     * a directive but keeps the literal blank lines around it, so a block that emits nothing when its
     * condition is false yet is surrounded by blank-line separators leaves both separators back to back
     * (#6823).
     */
    private static final Pattern CONSECUTIVE_BLANK_LINES = Pattern.compile("\\n[ \\t]*\\n[ \\t]*\\n");

    /**
     * A member access whose member is missing - {@code parent. == null}, {@code target. = row.X} or
     * {@code derived.put("X", parent.)} - which is what an emitted-code helper produces when the field
     * name it interpolates is empty. Deliberately same-line only: generated code breaks a chained call
     * after the dot, so a dot at end of line is normal and its member is on the next one.
     *
     * <p>
     * Matched against {@link #code(String)} rather than the raw file: outside code the same three
     * characters are ordinary prose. A parenthetical remark that ends in a full stop - "(... a flow
     * that never runs.)" - reads as {@code s.)}, and a template comment worded that way turned master
     * red for two days (#6862) while the generated code it described was perfectly sound.
     */
    private static final Pattern DANGLING_MEMBER_ACCESS = Pattern.compile("\\w\\.[ \\t]*[=;),!]");

    /** The fixture whose Item entity has the LIST layout and a relation column to Category. */
    private static final String CATALOG = "catalog.model";

    /** The fixture whose entities - one in the sidebar, one in Settings - declare no menu label. */
    private static final String UNLABELLED = "unlabelled.model";

    /** The fixture regenerated over the catalogs an earlier generation and a translator left. */
    private static final String REGENERATED = "simple.model";

    /** The en-US catalog generation writes for {@link #REGENERATED}. */
    private static final String REGENERATED_CATALOG = "i18n/en-US/" + REGENERATED + ".json";

    /** A module's own Bulgarian catalog of {@link #REGENERATED}, which no generation writes. */
    private static final String REGENERATED_TRANSLATION = "i18n/bg-BG/" + REGENERATED + ".json";

    /**
     * The en-US catalog a generation before #8782 wrote: the shared chrome copied in beside the model's
     * labels.
     */
    private static final String CATALOG_WITH_CHROME = """
            {"simple-model": {"aria": {"options": "{{name}} options"}, "state": {"busy": "Loading..."},
              "messages": {"noDataYet": "No {{name}} yet"}, "defaults": {"save": "Save"}, "extName": "{{content}}", "t": {}}}
            """;

    /** A module's own Bulgarian override of a chrome text, which a regeneration must leave alone. */
    private static final String CHROME_OVERRIDE = "{\"simple-model\": {\"defaults\": {\"save\": \"Съхрани\"}}}";

    /**
     * The sections of an entity model's catalog: its labels, check messages, banners, action and
     * process labels. The chrome is the platform's shared catalog, never the module's (#8782).
     */
    private static final Set<String> MODEL_CATALOG_SECTIONS = Set.of("t", "checks", "banners", "actions", "processes");

    private static final ObjectMapper JSON = new ObjectMapper();

    /** The shared shell mixin every generated page spreads, evaluated under the rendered list page. */
    private static final String BASE_PAGE = "/META-INF/dirigible/application-core/shell/js/components/pages/basePage.js";

    /** The workspace service. */
    @Autowired
    private WorkspaceService workspaceService;

    /** The pipeline under test. */
    @Autowired
    private ModelGenerationService modelGenerationService;

    /**
     * One fixture generated with one template.
     *
     * @param fixture the model file name
     * @param templateId the template's module path
     * @param withContributor whether a sibling project contributing an entity extension is seeded
     *        alongside, which makes generation fold its fields into this model
     */
    private record Case(String fixture, String templateId, boolean withContributor) {
    }

    /** Every fixture paired with each template that generates from it. */
    private static final List<Case> CASES = List.of(//
            new Case("sales-order.model", TEMPLATE_SCHEMA, false), //
            new Case("sales-order.model", TEMPLATE_DAO, false), //
            new Case("sales-order.model", TEMPLATE_REST, false), //
            new Case("sales-order.model", TEMPLATE_APPLICATION, false), //
            new Case("simple.model", TEMPLATE_SCHEMA, false), //
            new Case("simple.model", TEMPLATE_APPLICATION, false), //
            // The additional-page views (#6547): a calendar entity and a slot-picker entity, each
            // keeping its own MANAGE layout - the partitions no other fixture exercises, because none
            // of them declares a view.
            new Case("views.model", TEMPLATE_APPLICATION, false), //
            // The LIST layout (an entity browsed read-only, no manage page), with a relation column -
            // the one layout no other fixture declares (#7721).
            new Case(CATALOG, TEMPLATE_APPLICATION, false), //
            // A hand-written model's entities without a menu label (#9494): the label is then derived,
            // so no `${menuLabelJson}` survives into a perspective descriptor.
            new Case(UNLABELLED, TEMPLATE_APPLICATION, false), //
            // The in-application report pages (#7390): a REPORT_TABLE and a REPORT_BAR entity, the
            // layouts no other fixture declares.
            new Case("reports.model", TEMPLATE_APPLICATION, false), //
            // The glue fixture's posting is deliberately written in the shape a .glue committed before
            // #7163 holds - a header assignment carrying its expression alone, none of the keys the
            // hoisted-local comparison reads. Velocity renders an undefined reference as its own
            // literal, so a binder that stops normalising those entries emits `var $a.local = ...`
            // and the unresolved-reference check below catches it (#7195).
            new Case("orders.glue", TEMPLATE_GLUE, false), //
            new Case("leave-request.form", TEMPLATE_FORM, false), //
            new Case("revenue.report", TEMPLATE_REPORT, false), //
            // The same report drawn as a chart: the page's Chart / Table switch and chart surface.
            new Case("revenue-chart.report", TEMPLATE_REPORT, false), //
            // The mapping compiler: the one template whose preparation derives Java expressions rather
            // than marshalling a model.
            new Case("prices.mapping", TEMPLATE_MAPPING, false), //
            // The same model again, this time with another project contributing fields to its Book
            // entity - one new field to merge, and a primary key, a colliding name and an audit column
            // to skip.
            new Case("extended.model", TEMPLATE_SCHEMA, true), //
            new Case("extended.model", TEMPLATE_APPLICATION, true));

    /**
     * Runs every case in one go, reporting all problems rather than stopping at the first.
     *
     * <p>
     * One test method on purpose: the base class discards the application context after each method, so
     * a method per case would boot the whole application once per case. Each message names the fixture
     * and the template, which is what a diagnosis needs.
     *
     * @throws IOException when a fixture or a template is missing, or rendering fails
     */
    @Test
    void everyTemplateRendersItsModel() throws IOException {
        List<String> problems = new ArrayList<>(danglingDetectorProblems());
        for (Case testCase : CASES) {
            problems.addAll(check(testCase));
        }
        problems.addAll(listSortProblems());
        problems.addAll(listHeaderProblems());
        problems.addAll(unlabelledEntityProblems());
        problems.addAll(regeneratedCatalogProblems());
        assertTrue(problems.isEmpty(),
                () -> "The generation pipeline has " + problems.size() + " problem(s):\n\n" + String.join("\n\n", problems));
    }

    /**
     * Renders one fixture with one template, twice, and collects what is wrong with the result.
     *
     * @param testCase the case to run
     * @return the problems found, empty when the case is sound
     * @throws IOException when a fixture or a template is missing, or rendering fails
     */
    private List<String> check(Case testCase) throws IOException {
        String fixture = testCase.fixture();
        String templateId = testCase.templateId();
        String workspace = workspaceName(fixture, templateId);
        seed(workspace, fixture, readFixture(fixture));
        if (testCase.withContributor()) {
            seed(workspace, CONTRIBUTOR, CONTRIBUTOR + ".model", readFixture(CONTRIBUTOR + ".model"));
        }

        String label = fixture + " with " + templateId;
        List<String> problems = new ArrayList<>();
        Map<String, String> rendered = render(workspace, fixture, templateId);
        if (rendered.isEmpty()) {
            problems.add("[" + label + "] rendered nothing");
            return problems;
        }

        for (Map.Entry<String, String> file : rendered.entrySet()) {
            if (file.getValue() == null || file.getValue()
                                               .isBlank()) {
                problems.add("[" + label + "] rendered an empty file: " + file.getKey());
            }
            if (file.getKey()
                    .contains("{{")) {
                problems.add("[" + label + "] a rendered path kept its placeholder: " + file.getKey());
            }
            problems.addAll(unresolvedReferences(label, file.getKey(), file.getValue()));
        }
        // Named after the model file's whole name, so two model files of one project differing only in
        // extension ('orders.model' and 'orders.glue') keep their own record rather than overwriting
        // each other's (#7057).
        String descriptorPath = fixture + DESCRIPTOR_EXTENSION;
        String descriptor = rendered.get(descriptorPath);
        if (descriptor == null) {
            problems.add("[" + label + "] rendered no " + descriptorPath + " descriptor, which regeneration reads to decide what changed");
        } else if (ENGINE_ADDED_KEY.matcher(descriptor)
                                   .find()) {
            problems.add("[" + label + "] the descriptor carries a key an engine added to the parameter graph, which regeneration would"
                    + " accumulate:\n" + descriptor);
        }

        // Same input, same output: the pipeline may not carry state from one render into the next.
        Map<String, String> again = render(workspace, fixture, templateId);
        TreeSet<String> firstPaths = new TreeSet<>(rendered.keySet());
        TreeSet<String> secondPaths = new TreeSet<>(again.keySet());
        if (!firstPaths.equals(secondPaths)) {
            problems.add("[" + label + "] rendering twice produced different files: " + firstPaths + " then " + secondPaths);
        } else {
            for (Map.Entry<String, String> file : rendered.entrySet()) {
                if (!file.getValue()
                         .equals(again.get(file.getKey()))) {
                    problems.add("[" + label + "] rendering twice produced different content for " + file.getKey() + "\n--- first ---\n"
                            + file.getValue() + "\n--- second ---\n" + again.get(file.getKey()));
                }
            }
        }

        problems.addAll(consumedAttributeProblems(label, workspace, fixture, templateId));

        // Agreeing on nothing is not coverage: assert the contributed column actually reached the
        // output, or a pipeline that dropped the extension entirely would still look sound.
        if (testCase.withContributor() && rendered.values()
                                                  .stream()
                                                  .noneMatch(content -> content.contains(CONTRIBUTED_COLUMN))) {
            problems.add("[" + label + "] the contributed extension field " + CONTRIBUTED_COLUMN + " is missing from the output, so the"
                    + " cross-project entity extension was not merged at all");
        }
        return problems;
    }

    /**
     * Runs the consumed-attributes manifest over one case and collects what is wrong with it (dirigible
     * #6543).
     *
     * <p>
     * Two oracles, because either alone is worthless. <b>Nothing is reported</b> for a fixture whose
     * every attribute the full-stack template reads - a manifest that cried wolf on a sound model would
     * be turned off within a week. And <b>the injected attribute IS reported</b> - the same model with
     * one attribute no template has ever heard of - because an audit that reports nothing on everything
     * would pass the first oracle perfectly. This is the only place the real path is exercised end to
     * end: the descriptor executed, its source list read out of the registry, and the tokens scanned.
     *
     * <p>
     * Only the full-stack template is audited. A narrower one (the schema alone) legitimately reads
     * none of the UI attributes, so on it the report is a long true statement about nothing actionable
     * - and the recipe an intent project scaffolds is the full-stack template.
     *
     * @param label the case label, for the message
     * @param workspace the workspace name
     * @param fixture the model file name
     * @param templateId the template's module path
     * @return the problems found, empty when the manifest behaves on this case
     * @throws IOException when the model or a template is missing
     */
    private List<String> consumedAttributeProblems(String label, String workspace, String fixture, String templateId) throws IOException {
        if (!fixture.endsWith(".model") || !TEMPLATE_APPLICATION.equals(templateId)) {
            return List.of();
        }
        List<String> problems = new ArrayList<>();
        List<String> reported =
                modelGenerationService.auditConsumedAttributes(workspace, PROJECT, fixture, templateId, new LinkedHashMap<>());
        if (!reported.isEmpty()) {
            problems.add("[" + label + "] the consumed-attributes audit reports " + reported.size() + " attribute(s) of a fixture the"
                    + " full-stack template is supposed to read in full:\n" + String.join("\n", reported));
        }

        String probeFixture = baseName(fixture) + "-probe.model";
        seed(workspace, probeFixture, withUnreadAttribute(readFixture(fixture)));
        List<String> probed =
                modelGenerationService.auditConsumedAttributes(workspace, PROJECT, probeFixture, templateId, new LinkedHashMap<>());
        if (probed.stream()
                  .noneMatch(warning -> warning.contains(UNREAD_ATTRIBUTE))) {
            problems.add("[" + label + "] the consumed-attributes audit did not report [" + UNREAD_ATTRIBUTE + "], an attribute no"
                    + " template reads, so it would not catch a stale template or a drifted attribute name either: " + probed);
        }
        return problems;
    }

    /**
     * Adds an attribute no template has ever read to every property of a model - the injected defect
     * the audit has to find.
     *
     * @param model the model file's content
     * @return the same model, with the attribute added to each property
     */
    private static String withUnreadAttribute(String model) {
        return PROPERTY_NAME.matcher(model)
                            .replaceAll(Matcher.quoteReplacement("\"" + UNREAD_ATTRIBUTE + "\": \"asked-for\", ") + "$0");
    }

    /**
     * Regenerates a model over the catalogs an earlier generation and a translator left, and collects
     * what is wrong with them afterwards (dirigible #8782).
     *
     * <p>
     * The generated pages resolve their chrome through the platform's shared catalog, so the module's
     * en-US catalog holds only the model's own sections: a regeneration drops the chrome an older
     * generation copied in. Generation writes en-US alone, so the module's Bulgarian override of a
     * chrome text stays as the translator left it.
     *
     * @return the problems found, empty when the catalogs are sound
     * @throws IOException when the fixture or a template is missing, or rendering fails
     */
    private List<String> regeneratedCatalogProblems() throws IOException {
        String workspace = "generation-regenerated-catalog";
        seed(workspace, REGENERATED, readFixture(REGENERATED));
        seed(workspace, REGENERATED_CATALOG, CATALOG_WITH_CHROME);
        seed(workspace, REGENERATED_TRANSLATION, CHROME_OVERRIDE);
        modelGenerationService.generate(workspace, PROJECT, REGENERATED, TEMPLATE_APPLICATION, new LinkedHashMap<>());

        Project project = workspaceService.getWorkspace(workspace)
                                          .getProject(PROJECT);
        String label = "[" + REGENERATED + " regenerated with " + TEMPLATE_APPLICATION + "] ";
        List<String> problems = new ArrayList<>();
        String catalog = new String(project.getFile(REGENERATED_CATALOG)
                                           .getContent(),
                StandardCharsets.UTF_8);
        Set<String> sections = new TreeSet<>();
        for (Map.Entry<String, JsonNode> prefix : JSON.readTree(catalog)
                                                      .properties()) {
            prefix.getValue()
                  .properties()
                  .forEach(section -> sections.add(section.getKey()));
        }
        if (!sections.contains("t") || !MODEL_CATALOG_SECTIONS.containsAll(sections)) {
            problems.add(label + "the en-US catalog must hold only the model's own sections " + MODEL_CATALOG_SECTIONS + ", got " + sections
                    + ":\n" + catalog);
        }
        String translation = new String(project.getFile(REGENERATED_TRANSLATION)
                                               .getContent(),
                StandardCharsets.UTF_8);
        if (!CHROME_OVERRIDE.equals(translation)) {
            problems.add(label + "the module's own Bulgarian catalog must be left as it was, got:\n" + translation);
        }
        return problems;
    }

    /**
     * Runs the rendered LIST page's column sort and search box and collects what is wrong with the
     * requests they send (dirigible #9273).
     *
     * <p>
     * The list holds one page, so its sort and its search are the server's: a sort asks {@code /search}
     * for the first page in that column's order ({@code $sort} / {@code $order}), and the search asks
     * for the rows whose columns hold the typed text ({@code anyOf}) - a relation column by the keys
     * whose label holds it, as the cell shows it (dirigible #8561), never by a key no cell shows. The
     * page is evaluated over the shipped {@code basePage.js}, so the request is the runtime's own.
     *
     * @return the problems found, empty when the requests are the server-paged ones
     * @throws IOException when the fixture or a template is missing, or rendering fails
     */
    private List<String> listSortProblems() throws IOException {
        Map<String, String> rendered = render(workspaceName(CATALOG, TEMPLATE_APPLICATION), CATALOG, TEMPLATE_APPLICATION);
        String page = rendered.entrySet()
                              .stream()
                              .filter(file -> file.getKey()
                                                  .endsWith("/ItemListPage.js"))
                              .map(Map.Entry::getValue)
                              .findFirst()
                              .orElse(null);
        if (page == null) {
            return List.of("[" + CATALOG + "] rendered no ItemListPage.js for its LIST entity: " + rendered.keySet());
        }
        List<String> problems = new ArrayList<>();
        String ascending = listRequest(page, "page.cycleSort('Category');");
        if (!"$sort Category asc | $limit 20 $offset 0".equals(ascending)) {
            problems.add(
                    "[" + CATALOG + "] sorting the Category column must ask the server for the first page in its order, got " + ascending);
        }
        String descending = listRequest(page, "page.sortColumn = 'Category'; page.sortDirection = 'asc'; page.cycleSort('Category');");
        if (!"$sort Category desc | $limit 20 $offset 0".equals(descending)) {
            problems.add("[" + CATALOG + "] a second click on the Category column must ask for the descending order, got " + descending);
        }
        String byLabel = listRequest(page, "page.searchTerm = 'GARD'; page.onSearchChange();");
        if (!byLabel.contains("{\"propertyName\":\"Category\",\"operator\":\"IN\",\"value\":[2]}")) {
            problems.add("[" + CATALOG + "] searching 'GARD' must look for the rows whose Category column shows 'garden' (key 2), got "
                    + byLabel);
        }
        String byKey = listRequest(page, "page.searchTerm = '2'; page.onSearchChange();");
        if (byKey.contains("\"propertyName\":\"Category\"")) {
            problems.add("[" + CATALOG + "] searching '2' must not look for Category's key - no cell shows it - got " + byKey);
        }
        String byName = listRequest(page, "page.searchTerm = 'atl'; page.onSearchChange();");
        if (!byName.contains("{\"propertyName\":\"Name\",\"operator\":\"CONTAINS\",\"value\":\"atl\"}")) {
            problems.add("[" + CATALOG + "] searching 'atl' must look for it in the Name column, got " + byName);
        }
        return problems;
    }

    /**
     * Collects the list headers that print a property's name where its label belongs (dirigible #8132).
     *
     * <p>
     * A header's text is {@code T(key, default)}, and the default is what shows wherever the catalog
     * has no entry for the column - English, in a generated application. Both Name properties of the
     * fixture carry a label, so both the LIST page (Item) and the manage list (Category) must default
     * their Name header to it, as the record sheet and the forms do.
     *
     * @return the problems found, empty when both headers default to the label
     * @throws IOException when the fixture or a template is missing, or rendering fails
     */
    private List<String> listHeaderProblems() throws IOException {
        Map<String, String> rendered = render(workspaceName(CATALOG, TEMPLATE_APPLICATION), CATALOG, TEMPLATE_APPLICATION);
        List<String> problems = new ArrayList<>();
        for (Map.Entry<String, String> expected : Map.of("/Item-list.html", "Item Name", "/Category-manage-list.html", "Category Name")
                                                     .entrySet()) {
            String view = rendered.entrySet()
                                  .stream()
                                  .filter(file -> file.getKey()
                                                      .endsWith(expected.getKey()))
                                  .map(Map.Entry::getValue)
                                  .findFirst()
                                  .orElse(null);
            if (view == null || view.indexOf("<thead") < 0) {
                problems.add("[" + CATALOG + "] rendered no table header in " + expected.getKey() + ": " + rendered.keySet());
                continue;
            }
            String header = view.substring(view.indexOf("<thead"), view.indexOf("</thead>"));
            if (!header.contains("', '" + expected.getValue() + "')") || header.contains("', 'Name')")) {
                problems.add("[" + CATALOG + "] the Name header of " + expected.getKey() + " must default to its label ["
                        + expected.getValue() + "], not the property name: " + header);
            }
        }
        return problems;
    }

    /**
     * Collects where an entity without a menu label is named otherwise than by the plural its catalog
     * writes (#9494): the English literals of the sidebar, the Settings page and the perspective
     * descriptor all read the catalog's {@code _plural}, so English and a translated language name the
     * entity alike.
     *
     * @return the problems found, empty when every place names the entity alike
     * @throws IOException when the fixture or a template is missing, or rendering fails
     */
    private List<String> unlabelledEntityProblems() throws IOException {
        Map<String, String> rendered = render(workspaceName(UNLABELLED, TEMPLATE_APPLICATION), UNLABELLED, TEMPLATE_APPLICATION);
        List<String> problems = new ArrayList<>();
        String catalog = renderedFile(rendered, "(.*/)?i18n/en-US/" + Pattern.quote(UNLABELLED + ".json"));
        if (catalog == null) {
            return List.of("[" + UNLABELLED + "] rendered no en-US catalog: " + rendered.keySet());
        }
        JsonNode texts = JSON.readTree(catalog)
                             .values()
                             .iterator()
                             .next()
                             .path("t");
        Map<String, String> plurals = Map.of("PURCHASE_ORDER_plural", "Purchase Orders", "PAYMENT_TERM_plural", "Payment Terms");
        plurals.forEach((key, plural) -> {
            JsonNode text = texts.get(key);
            if (text == null || !text.isString() || !plural.equals(text.asString())) {
                problems.add("[" + UNLABELLED + "] the catalog names " + key + " [" + texts.path(key) + "], not [" + plural + "]");
            }
        });
        // The shell, its Settings page and the entity's perspective descriptor, by path below the gen
        // folder.
        Map<String, String> literals = Map.of("gen/[^/]+/index\\.html", "navLabel('Purchase Orders')", "gen/[^/]+/views/_settings\\.html",
                "PAYMENT_TERM_plural', 'Payment Terms')", "gen/[^/]+/perspectives/PurchaseOrder/perspective\\.json",
                "\"label\": \"Purchase Orders\"");
        literals.forEach((path, literal) -> {
            String content = renderedFile(rendered, path);
            if (content == null || !content.contains(literal)) {
                problems.add("[" + UNLABELLED + "] " + path + " does not name the entity by its catalog plural [" + literal + "]");
            }
        });
        return problems;
    }

    /**
     * The content of the first rendered file whose path matches a pattern.
     *
     * @param rendered the rendered files by path
     * @param path the path pattern
     * @return the content, or {@code null} when no file matches
     */
    private static String renderedFile(Map<String, String> rendered, String path) {
        return rendered.entrySet()
                       .stream()
                       .filter(file -> file.getKey()
                                           .matches(path))
                       .map(Map.Entry::getValue)
                       .findFirst()
                       .orElse(null);
    }

    /**
     * Runs an action on the rendered list page, with the Category relation's labels loaded, against a
     * stubbed REST client, and describes the last {@code /search} it posted.
     *
     * @param page the rendered ItemListPage.js
     * @param action the script run against {@code page}
     * @return {@code $sort <column> <order> | } when sorted, {@code anyOf <json> | } when searched,
     *         then {@code $limit <n> $offset <n>}
     * @throws IOException when the shipped basePage.js is missing
     */
    private static String listRequest(String page, String action) throws IOException {
        String basePage;
        try (InputStream in = ModelGenerationIT.class.getResourceAsStream(BASE_PAGE)) {
            if (in == null) {
                throw new IOException("Missing classpath resource [" + BASE_PAGE + "]");
            }
            basePage = IOUtils.toString(in, StandardCharsets.UTF_8);
        }
        try (Context context = Context.newBuilder("js")
                                      // The interpreter-only notice is written straight to the native
                                      // stream, which the forked test JVM reports as a corrupted channel.
                                      .option("engine.WarnInterpreterOnly", "false")
                                      .build()) {
            context.eval("js",
                    "var pages = {}; var window = this; var localStorage = { getItem: () => null };"
                            + " var document = { addEventListener: (event, callback) => callback() };"
                            + " var Alpine = { data: (name, factory) => { pages[name] = factory; }, store: () => undefined };"
                            + " var T = (key, fallback) => fallback; var __search = null;"
                            + " var __seed = { Category: { 1: 'Tools', 2: 'garden', 3: 'Books' } };"
                            // A search without $offset is a relation's label search (#8358), answered
                            // from the seeded labels of the relation whose controller it names.
                            + " var App = { services: { api: { post: (url, body) => {"
                            + "   if (/\\/search/.test(url) && body.$offset === undefined) {"
                            + "     var rel = Object.entries(page.relations || {}).find(e => url.indexOf(e[1].url) === 0);"
                            + "     if (!rel) return Promise.resolve([]);"
                            + "     var map = __seed[rel[0]] || {}; var c = body.conditions[body.conditions.length - 1];"
                            + "     var t = String(c.value).replace(/%/g, '').toLowerCase();"
                            + "     return Promise.resolve(Object.keys(map).filter(k => String(map[k]).toLowerCase().includes(t))"
                            + "       .map(k => ({ [rel[1].key]: Number(k), [rel[1].text]: map[k] })));" + "   }"
                            + "   if (/\\/search/.test(url)) { __search = body; return Promise.resolve([]); }"
                            + "   return Promise.resolve({ count: 0 }); } } } };");
            context.eval("js", basePage);
            context.eval("js", page);
            context.eval("js", "var page = pages['ItemListPage'](); page.lookups = JSON.parse(JSON.stringify(__seed)); " + action);
            return context.eval("js",
                    "!__search ? 'no request' : (__search.$sort ? '$sort ' + __search.$sort + ' ' + __search.$order + ' | ' : '')"
                            + " + (__search.anyOf ? 'anyOf ' + JSON.stringify(__search.anyOf) + ' | ' : '')"
                            + " + '$limit ' + __search.$limit + ' $offset ' + __search.$offset")
                          .asString();
        }
    }

    /**
     * Renders one case, without writing anything into the project.
     *
     * @param workspace the workspace name
     * @param fixture the model file name
     * @param templateId the template's module path
     * @return the rendered files, keyed by project-relative path
     * @throws IOException when a fixture or a template is missing, or rendering fails
     */
    private Map<String, String> render(String workspace, String fixture, String templateId) throws IOException {
        Map<String, String> files = new TreeMap<>();
        for (GeneratedFile file : modelGenerationService.render(workspace, PROJECT, fixture, templateId, new LinkedHashMap<>())) {
            files.put(file.path(), file.content());
        }
        return files;
    }

    /**
     * Seeds a model file into the case's own project.
     *
     * @param workspace the workspace name
     * @param fixture the model file name
     * @param content the model content
     */
    private void seed(String workspace, String fixture, String content) {
        seed(workspace, PROJECT, fixture, content);
    }

    /**
     * Seeds a model file into a project of the case's workspace, creating both as needed.
     *
     * @param workspace the workspace name
     * @param project the project name
     * @param fixture the model file name
     * @param content the model content
     */
    private void seed(String workspace, String project, String fixture, String content) {
        Workspace workspaceObject = workspaceService.existsWorkspace(workspace) ? workspaceService.getWorkspace(workspace)
                : workspaceService.createWorkspace(workspace);
        Project projectObject = workspaceObject.getProject(project);
        if (projectObject == null || !projectObject.exists()) {
            projectObject = workspaceObject.createProject(project);
        }
        projectObject.createFile(fixture, content.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Reads a fixture from the test resources.
     *
     * @param fixture the fixture file name
     * @return the fixture content
     * @throws IOException when the fixture is missing
     */
    private String readFixture(String fixture) throws IOException {
        try (InputStream in = ModelGenerationIT.class.getResourceAsStream("/ModelGenerationIT/" + fixture)) {
            if (in == null) {
                throw new IOException("Missing fixture [" + fixture + "]");
            }
            return IOUtils.toString(in, StandardCharsets.UTF_8);
        }
    }

    /**
     * Builds a workspace name unique to one case, so the cases stay isolated from each other.
     *
     * @param fixture the fixture file name
     * @param templateId the template's module path
     * @return the workspace name
     */
    private static String workspaceName(String fixture, String templateId) {
        String template = templateId.substring(templateId.lastIndexOf('/') + 1, templateId.lastIndexOf('.'));
        String module = templateId.substring(0, templateId.indexOf('/'));
        return ("generation-" + baseName(fixture) + "-" + module + "-" + template).toLowerCase()
                                                                                  .replaceAll("[^a-z0-9-]", "-");
    }

    /**
     * Reads a model file's base name, the way generation derives it.
     *
     * @param fixture the fixture file name
     * @return the base name
     */
    private static String baseName(String fixture) {
        int dot = fixture.indexOf('.');
        return dot > 0 ? fixture.substring(0, dot) : fixture;
    }

    /**
     * Collects what would not compile in a rendered {@code .java} file.
     *
     * <p>
     * Generated Java is the one output whose validity can be judged without running it, and it is the
     * output where a rendering gap is most expensive: the client-Java runtime compiles the whole
     * registry in ONE javac task, so a single broken generated file unregisters every controller in the
     * application - the symptom is a 404 on an endpoint that has nothing to do with the defect. Both
     * checks below are here because both defects reached master:
     * <ul>
     * <li>a surviving {@code ${reference}} - Velocity renders an undefined reference verbatim, so a key
     * the binder forgot to put in the context (it was {@code fromGenFolder}) becomes a syntax error
     * rather than a missing value;</li>
     * <li>a dangling {@code .} - what an emitted-code helper produces when a field name it interpolates
     * is the empty string, which is what the intent glue writes for an unused optional field;</li>
     * <li>an indented {@code package} or {@code import} - template whitespace that leaked into the
     * output. It still compiles, but {@code gen/} is committed so that template changes are diffable,
     * and a leak puts a run of spaces into every generated file of every module.</li>
     * <li>two consecutive blank lines - what a collapsed {@code #if}/{@code #end} block whose
     * surrounding separators both survive leaves behind. Harmless to javac, but it modifies every
     * generated file that omits the block, obscuring real changes in review (#6823).</li>
     * </ul>
     *
     * @param label the case label
     * @param path the rendered file path
     * @param content the rendered content
     * @return the problems found, empty when the file is sound
     */
    private static List<String> unresolvedReferences(String label, String path, String content) {
        if (!path.endsWith(".java") || content == null) {
            return List.of();
        }
        List<String> problems = new ArrayList<>();
        Matcher reference = UNRESOLVED_REFERENCE.matcher(content);
        while (reference.find()) {
            problems.add("[" + label + "] " + path + " kept an unresolved template reference: " + reference.group());
        }
        Matcher dangling = DANGLING_MEMBER_ACCESS.matcher(code(content));
        while (dangling.find()) {
            problems.add("[" + label + "] " + path + " emitted a member access with no member, so an interpolated field name was"
                    + " empty: " + dangling.group()
                                           .trim());
        }
        Matcher indented = INDENTED_TOP_LEVEL_DECLARATION.matcher(content);
        while (indented.find()) {
            problems.add("[" + label + "] " + path + " preceded its " + indented.group(2) + " with " + indented.group(1)
                                                                                                               .length()
                    + " characters of whitespace, so a template leaked its indentation into the output");
        }
        Matcher blankLines = CONSECUTIVE_BLANK_LINES.matcher(content);
        while (blankLines.find()) {
            problems.add("[" + label + "] " + path + " has two consecutive blank lines, so a collapsed template block left both"
                    + " of its surrounding separators in the output");
        }
        return problems;
    }

    /**
     * What {@link #DANGLING_MEMBER_ACCESS} must and must not see, pinned on literal samples.
     *
     * <p>
     * The detector reports a defect in someone else's template, so a false positive costs whoever wrote
     * that template a red master and a hunt through generated code that turns out to be correct - which
     * is exactly what a comment reading "(... a flow that never runs.)" did (#6862). Checked here
     * rather than in a test of its own because the base class discards the application context per
     * method, and these two samples do not need an application at all.
     *
     * @return the problems found, empty when the detector draws the line where it should
     */
    private static List<String> danglingDetectorProblems() {
        List<String> problems = new ArrayList<>();
        for (String prose : List.of("        // duplicate start rather than a flow that never runs.)",
                "        LOG.warn(\"the record's own flow ended.\");", "        /* a remark that ends in a full stop. */")) {
            if (DANGLING_MEMBER_ACCESS.matcher(code(prose))
                                      .find()) {
                problems.add("[detector] a comment or a string literal was read as a dangling member access: " + prose.trim());
            }
        }
        for (String broken : List.of("        if (entity. == null) {", "        target. = row.X;",
                "        derived.put(\"X\", parent.);")) {
            if (!DANGLING_MEMBER_ACCESS.matcher(code(broken))
                                       .find()) {
                problems.add("[detector] an empty interpolated field name went unnoticed: " + broken.trim());
            }
        }
        return problems;
    }

    /**
     * The file with its comments and its string/character literals blanked out, so a pattern that
     * describes CODE is not matched against prose.
     *
     * <p>
     * Blanked rather than removed: every remaining character keeps its offset and every line keeps its
     * length, so what a match reports still lines up with the file the reader opens.
     *
     * @param content the rendered file
     * @return the same text with everything that is not code replaced by spaces
     */
    private static String code(String content) {
        char[] out = content.toCharArray();
        int index = 0;
        while (index < out.length) {
            char current = content.charAt(index);
            char next = index + 1 < out.length ? content.charAt(index + 1) : 0;
            if (current == '/' && next == '/') {
                while (index < out.length && content.charAt(index) != '\n') {
                    out[index++] = ' ';
                }
            } else if (current == '/' && next == '*') {
                out[index++] = ' ';
                out[index++] = ' ';
                while (index < out.length
                        && !(content.charAt(index) == '*' && index + 1 < out.length && content.charAt(index + 1) == '/')) {
                    blank(out, content, index++);
                }
                // An unterminated block comment runs to the end of the file; there is no closer to skip.
                if (index + 1 < out.length) {
                    out[index++] = ' ';
                    out[index++] = ' ';
                }
            } else if (current == '"' || current == '\'') {
                // A quote inside a comment never reaches here - the comment consumed it - so a string
                // opened here is a real literal, and an escaped quote inside it does not close it.
                out[index++] = ' ';
                while (index < out.length && content.charAt(index) != current) {
                    boolean escape = content.charAt(index) == '\\' && index + 1 < out.length;
                    blank(out, content, index++);
                    if (escape) {
                        blank(out, content, index++);
                    }
                }
                if (index < out.length) {
                    out[index++] = ' ';
                }
            } else {
                index++;
            }
        }
        return new String(out);
    }

    /** Blanks one character, keeping newlines so line numbers and line lengths survive. */
    private static void blank(char[] out, String content, int index) {
        if (content.charAt(index) != '\n') {
            out[index] = ' ';
        }
    }

}
