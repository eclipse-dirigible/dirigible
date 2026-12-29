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
import org.eclipse.dirigible.commons.config.Configuration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.eclipse.dirigible.components.ide.template.service.model.ModelValues.asMap;
import static org.eclipse.dirigible.components.ide.template.service.model.ModelValues.asMaps;
import static org.eclipse.dirigible.components.ide.template.service.model.ModelValues.defaultRole;
import static org.eclipse.dirigible.components.ide.template.service.model.ModelValues.isTrue;
import static org.eclipse.dirigible.components.ide.template.service.model.ModelValues.putNumber;
import static org.eclipse.dirigible.components.ide.template.service.model.ModelValues.str;
import static org.eclipse.dirigible.components.ide.template.service.model.ModelValues.strOr;
import static org.eclipse.dirigible.components.ide.template.service.model.ModelValues.truthy;

/**
 * Derives the generation parameters from an entity model, in place.
 *
 * <p>
 * Everything the templates read beyond the raw model is computed here: Java identifiers and package
 * fragments, per-property type names and widget flags, the dropdown lookup URLs, the personal and
 * partner surfaces, the label parts, the perspectives and the default roles. The model's own flags
 * arrive as the strings {@code "true"} / {@code "false"} and are coerced to real booleans, because
 * the templates test them as booleans.
 *
 * <p>
 * The passes run in a fixed order and later ones read what earlier ones wrote - notably the
 * personal / partner inheritance and the {@code dependsOn} resolution both need every entity's own
 * property pass to have completed, which is why they are separate sweeps rather than folded in.
 */
final class ModelParameterProcessor {

    /** The logger. */
    private static final Logger LOGGER = LoggerFactory.getLogger(ModelParameterProcessor.class);

    /** The name of the datasource used when neither the model nor the parameters name one. */
    private static final String DEFAULT_DATASOURCE_NAME_KEY = "DIRIGIBLE_DATABASE_DATASOURCE_NAME_DEFAULT";

    /** The fallback name of the default datasource. */
    private static final String DEFAULT_DATASOURCE_NAME = "DefaultDB";

    /** The display pattern applied to a float property that declares neither a pattern nor a scale. */
    private static final String DEFAULT_FLOAT_PATTERN = "### ### ### ##0.00";

    /** The grouped integer part of a float display pattern; the scale's decimals follow it. */
    private static final String FLOAT_PATTERN_INTEGER_PART = "### ### ### ##0";

    /** The decimals a scaled float always shows; the rest of its scale shows only when present. */
    private static final int MANDATORY_FLOAT_DECIMALS = 2;

    /**
     * Not instantiable.
     */
    private ModelParameterProcessor() {}

    /**
     * Processes the model, mutating both the model and the parameters.
     *
     * @param model the entity model
     * @param parameters the generation parameters
     */
    static void process(Map<String, Object> model, Map<String, Object> parameters) {
        parameters.put("javaGenFolderName", NamingHelper.sanitizeJavaIdentifier(str(parameters, "genFolderName")));

        List<Map<String, Object>> entities = asMaps(model.get("entities"));
        for (Map<String, Object> entity : entities) {
            processEntity(entity, entities, parameters);
        }
        // Before the scoped-surface passes below: they carry the flag onto the child panels they build.
        collectRestrictedProperties(entities);
        if (truthy(parameters, "javaRuntime")) {
            // Before the master-lock pass: a child inherits its master's period guard along with the
            // status one, so the master's own must be resolved first.
            resolvePeriodLock(entities, parameters);
            markDeleteRefusals(entities);
            inheritMasterLock(entities, parameters);
            inheritPersonalScope(entities, parameters);
            resolveDocumentItemsScope(entities);
            inheritPartnerScope(entities, parameters);
            collectSensitiveProperties(entities);
            collectScopedChildren(entities);
            resolveLabelParts(entities);
            resolveRelatedRegisters(entities, parameters);
            resolveBanners(entities, parameters);
            resolveShare(entities, parameters);
            resolveTools(entities, parameters);
            resolveCollectionColumns(entities, parameters);
            resolveRollupGuards(entities, parameters);
            resolveAgreeGuards(entities, parameters);
            resolveLeafOnlyTargets(entities, parameters);
            resolveTargetAgreementRules(entities, parameters);
        }
        markCollectionColumnRendering(entities);
        resolveDependentWidgets(entities);
        resolveRelationshipLabels(entities, parameters);
        collectPerspectives(entities, parameters);
        collectRoles(entities, parameters);
    }

    /**
     * Derives one entity's parameters and those of each of its properties.
     *
     * @param entity the entity
     * @param entities every entity in the model, for cross-entity lookups
     * @param parameters the generation parameters
     */
    private static void processEntity(Map<String, Object> entity, List<Map<String, Object>> entities, Map<String, Object> parameters) {
        resolveDataSource(entity, parameters);
        entity.put("javaPerspectiveName", NamingHelper.sanitizeJavaIdentifier(str(entity, "perspectiveName")));
        // A hand-authored model may leave the menu label out (an intent model always sets it): it is then
        // the plural the catalog writes as the entity's `_plural`, so a page's English literal and its
        // translation name the entity alike (#9494).
        String menuLabel = ModelTranslations.entityPluralLabel(entity);
        entity.put("menuLabel", menuLabel);
        // The perspective descriptors are JSON documents, so the label is written into a JSON string;
        // a page names the entity by it inside a single-quoted JavaScript string (a report's no-rows
        // sentence, dirigible #8784).
        entity.put("menuLabelJson", JsonLiterals.escape(menuLabel));
        // The plural (menuLabelJs) and the singular label (entityLabelJs) a page names the entity by sit
        // inside JavaScript strings, in a page script and in a double-quoted attribute of the markup alike;
        // the repository names it in Java. Written raw, an apostrophe ("Currency's code") ended the string
        // and the page's script did not parse; a double quote ended the attribute (#10007). The labels as
        // authored stay untouched.
        entity.put("menuLabelJs", JsLiterals.attributeSafe(menuLabel));
        String entityLabel = ModelTranslations.entityLabel(entity);
        entity.put("entityLabelJs", JsLiterals.attributeSafe(entityLabel));
        entity.put("entityLabelJavaLiteral", JavaLiterals.escape(entityLabel));
        // The other authored labels a page writes into the same JavaScript strings, escaped alike.
        putLabelJs(entity, "documentLabel");
        putLabelJs(entity, "documentItemsLabel");
        for (Map<String, Object> scopedCalendar : asMaps(entity.get("scopedCalendars"))) {
            putLabelJs(scopedCalendar, "label");
        }
        String tablePrefix = resolveTablePrefix(parameters);
        if (entity.get("dataCount") != null) {
            entity.put("dataCount", str(entity, "dataCount").replace("${tablePrefix}", tablePrefix));
        }
        if (entity.get("dataQuery") != null) {
            entity.put("dataQuery", str(entity, "dataQuery").replace("${tablePrefix}", tablePrefix));
        }

        resolveReferencedProjection(entity, entities);
        String importsCode = str(entity, "importsCode");
        if (importsCode != null && !importsCode.isEmpty()) {
            entity.put("importsCode", new String(Base64.getDecoder()
                                                       .decode(importsCode),
                    StandardCharsets.UTF_8));
        }
        entity.put("referencedProjections", new ArrayList<>());
        splitChecks(entity, parameters);
        resolveResolveCopies(entity, parameters);
        resolveUniqueConstraintLiterals(entity, parameters);
        resolveFixedProperties(entity, parameters);
        resolveTreeEdges(entity, parameters);
        resolveRefusalCatalog(entity, parameters);
        for (Map<String, Object> flag : asMaps(entity.get("singleFlags"))) {
            resolveSingleFlagRefusals(entity, flag, parameters);
        }
        resolveSlotRules(entity, parameters);
        resolveLifecycleStatusNames(entity);
        resolveDataOrder(entity);
        resolveOrderBy(entity);
        resolveRoundTo(entity, parameters);
        resolveFollows(entity, parameters);

        for (Map<String, Object> property : asMaps(entity.get("properties"))) {
            processProperty(property, entity, entities, parameters);
        }
        resolveStatusLabel(entity);
        resolveDetailLayoutWithoutMaster(entity);
        resolveVisibleWhen(entity);
        RequiredByChecks.resolve(entity);
        resolveListProperties(entity);
        resolveSubtitleProperties(entity);
    }

    /**
     * Gives a details layout without a master the plain layout it stands for.
     *
     * <p>
     * A details layout lists an entity's rows under the master its composition names, so the generated
     * list filters by that master's key. A model authored for the removed AngularJS templates gave the
     * layout to entities of their own too - a setting, a status register - which compose into nothing,
     * and the list was generated filtering by a key that does not exist (#8051). Such an entity is
     * managed, or listed, on its own.
     *
     * @param entity the entity, its properties processed
     */
    private static void resolveDetailLayoutWithoutMaster(Map<String, Object> entity) {
        if (entity.get("masterEntityId") != null) {
            return;
        }
        String layoutType = str(entity, "layoutType");
        if ("MANAGE_DETAILS".equals(layoutType)) {
            entity.put("layoutType", "MANAGE");
        } else if ("LIST_DETAILS".equals(layoutType)) {
            entity.put("layoutType", "LIST");
        }
    }

    /**
     * Derives {@code listProperties}, the sequence the list templates iterate their columns in. An
     * entity with a {@code listOrder} (intent {@code list:}, dirigible #7614) lists the named
     * properties first, in that order, then the rest in control order - the rest are not major, so no
     * list shows them. Without one it is the properties themselves, so the list follows the control
     * order as before. Either way the elements are the same property maps the form iterates. A
     * collection column (a {@code list:} collection path, dirigible #8295) is placed where its name
     * stands in the {@code listOrder}; it is not a property, so it carries {@code collectionColumn} and
     * only the list surfaces that render it - the power list, its export, a detail panel, a register -
     * give it a cell.
     *
     * @param entity the entity
     */
    private static void resolveListProperties(Map<String, Object> entity) {
        List<Map<String, Object>> properties = asMaps(entity.get("properties"));
        String listOrder = str(entity, "listOrder");
        if (listOrder == null || listOrder.isBlank()) {
            entity.put("listProperties", properties);
            return;
        }
        List<Map<String, Object>> columns = new ArrayList<>(properties);
        for (Map<String, Object> column : asMaps(entity.get("collectionColumns"))) {
            // The header is printed into JS strings, like a property's label.
            column.put("widgetLabelJs", JsLiterals.escape(str(column, "widgetLabel")));
            columns.add(column);
        }
        List<Map<String, Object>> ordered = new ArrayList<>(columns.size());
        Set<Map<String, Object>> placed = Collections.newSetFromMap(new IdentityHashMap<>());
        for (String wanted : listOrder.split(",")) {
            for (Map<String, Object> property : columns) {
                if (!placed.contains(property) && wanted.trim()
                                                        .equalsIgnoreCase(str(property, "name"))) {
                    ordered.add(property);
                    placed.add(property);
                    break;
                }
            }
        }
        for (Map<String, Object> property : properties) {
            if (!placed.contains(property)) {
                ordered.add(property);
            }
        }
        entity.put("listProperties", ordered);
    }

    /**
     * Derives {@code subtitleProperties}, the values the record page prints on the line under its title
     * (intent {@code subtitle:}, dirigible #8370): the properties the entity's {@code subtitleOrder}
     * names, in that order - the same property maps the form iterates, so each value is printed with
     * its own widget, options and pattern. Without a {@code subtitleOrder} the list is empty and the
     * page has no subtitle line.
     *
     * @param entity the entity
     */
    private static void resolveSubtitleProperties(Map<String, Object> entity) {
        List<Map<String, Object>> subtitle = new ArrayList<>();
        String subtitleOrder = str(entity, "subtitleOrder");
        if (subtitleOrder != null && !subtitleOrder.isBlank()) {
            List<Map<String, Object>> properties = asMaps(entity.get("properties"));
            for (String wanted : subtitleOrder.split(",")) {
                for (Map<String, Object> property : properties) {
                    if (!subtitle.contains(property) && wanted.trim()
                                                              .equalsIgnoreCase(str(property, "name"))) {
                        subtitle.add(property);
                        break;
                    }
                }
            }
        }
        entity.put("subtitleProperties", subtitle);
    }

    /**
     * Renders the {@code visibleWhen} conditions (dirigible #7502) into the JavaScript the views
     * evaluate: on a property, the expression its form / document input's {@code x-show} folds in
     * ({@code visibleWhenJs}); on a composition child, the term list its detail registration hands the
     * shared panel ({@code visibleWhenTermsJs}), read against the master record. A condition that does
     * not render leaves no key, so the templates emit no gate.
     *
     * @param entity the entity
     */
    private static void resolveVisibleWhen(Map<String, Object> entity) {
        for (Map<String, Object> property : asMaps(entity.get("properties"))) {
            String expression = VisibleWhenLiterals.formExpression(str(property, "visibleWhen"), entity);
            if (expression != null) {
                property.put("visibleWhenJs", expression);
            }
        }
        String terms = VisibleWhenLiterals.termsLiteral(str(entity, "visibleWhen"));
        if (terms != null) {
            entity.put("visibleWhenTermsJs", terms);
        }
    }

    /**
     * Resolves the entity's datasource. Note that the parameter-provided datasource only survives for
     * an entity that declares none; in every other case both the entity and the parameters are reset to
     * the platform default.
     *
     * @param entity the entity
     * @param parameters the generation parameters
     */
    private static void resolveDataSource(Map<String, Object> entity, Map<String, Object> parameters) {
        if (truthy(parameters, "dataSource") && !truthy(entity, "dataSource")) {
            entity.put("dataSource", parameters.get("dataSource"));
        } else {
            String defaultDataSourceName = Configuration.get(DEFAULT_DATASOURCE_NAME_KEY, DEFAULT_DATASOURCE_NAME);
            entity.put("dataSource", defaultDataSourceName);
            parameters.put("dataSource", defaultDataSourceName);
        }
    }

    /**
     * Normalizes the table prefix onto the parameters, appending the separating underscore a
     * hand-authored prefix may be missing.
     *
     * @param parameters the generation parameters
     * @return the normalized prefix, possibly empty
     */
    private static String resolveTablePrefix(Map<String, Object> parameters) {
        String tablePrefix = strOr(parameters, "tablePrefix", "");
        if (!tablePrefix.isEmpty() && !tablePrefix.endsWith("_")) {
            tablePrefix = tablePrefix + "_";
        }
        parameters.put("tablePrefix", tablePrefix);
        return tablePrefix;
    }

    /**
     * Marks a details entity whose composition child is a projection owned by another model, so its UI
     * links to the owner's application rather than to a local view that does not exist.
     *
     * @param entity the entity
     * @param entities every entity in the model
     */
    private static void resolveReferencedProjection(Map<String, Object> entity, List<Map<String, Object>> entities) {
        String layoutType = str(entity, "layoutType");
        if (!"DEPENDENT".equals(str(entity, "type")) || !("LIST_DETAILS".equals(layoutType) || "MANAGE_DETAILS".equals(layoutType))) {
            return;
        }
        String relationshipEntityName = null;
        for (Map<String, Object> property : asMaps(entity.get("properties"))) {
            if ("COMPOSITION".equals(str(property, "relationshipType")) && "1_n".equals(str(property, "relationshipCardinality"))) {
                relationshipEntityName = str(property, "relationshipEntityName");
                break;
            }
        }
        if (relationshipEntityName == null) {
            return;
        }
        for (Map<String, Object> candidate : entities) {
            if (relationshipEntityName.equals(str(candidate, "name")) && "PROJECTION".equals(str(candidate, "type"))) {
                entity.put("hasReferencedProjection", Boolean.TRUE);
                ProjectionOwner owner = ProjectionOwner.of(str(candidate, "projectionReferencedModel"));
                if (owner == null) {
                    entity.remove("referencedProjectionProjectName");
                } else {
                    entity.put("referencedProjectionProjectName", owner.project());
                }
                carry(entity, "referencedProjectionPerspectiveName", candidate, "perspectiveName");
                return;
            }
        }
    }

    /**
     * Splits the declarative checks by the scope that enforces them: a row-level check goes to the REST
     * validation, a guard to the repository's create/update precondition, and everything else to the
     * repository's document-level block. A {@code forbidWhen} additionally lands in the delete list,
     * whatever its gate - the one check kind that is about the write happening at all rather than about
     * the values it carries (#7372) - unless its {@code verbs} scope leaves the delete out (#7710).
     *
     * @param entity the entity
     */
    private static void splitChecks(Map<String, Object> entity, Map<String, Object> parameters) {
        List<Map<String, Object>> checks = asMaps(entity.get("checks"));
        if (checks.isEmpty()) {
            return;
        }
        List<Object> rowChecks = new ArrayList<>();
        List<Object> guardChecks = new ArrayList<>();
        List<Object> documentChecks = new ArrayList<>();
        List<Object> forbidWhenGuards = new ArrayList<>();
        List<Object> deleteChecks = new ArrayList<>();
        List<Object> warningChecks = new ArrayList<>();
        List<Object> gatedWarningChecks = new ArrayList<>();
        int index = -1;
        for (Map<String, Object> check : checks) {
            index++;
            String kind = str(check, "kind");
            resolveMessageLiteral(check);
            resolveMessageCatalog(check, ModelTranslations.checkMessageKey(entity, check, index), parameters);
            resolveCheckJavaExpressions(check);
            resolveCheckPathLoads(check, parameters);
            if ("warn".equals(str(check, "severity"))) {
                // The soft tier (#7466), whatever its kind: the repository collects what the write would
                // warn about and the controllers ask the person before persisting. A warning refuses
                // nothing, so it reaches neither validate(), nor the delete verb, nor the transition.
                String code = str(check, "code");
                check.put("codeJavaLiteral", JavaLiterals.escape(code == null ? str(entity, "name") + "." + kind : code));
                // A gated one (#9050) is asked only by the create-from button that writes its status,
                // never on a save - the controllers do not see it.
                (str(check, "status") == null || str(check, "status").isEmpty() ? warningChecks : gatedWarningChecks).add(check);
            } else if ("exactlyOne".equals(kind) || "agree".equals(kind)) {
                // Both hold from the first save and take no gate: one relates the row's own fields, the
                // other the two records a junction row links (#7409).
                rowChecks.add(check);
            } else if ("compare".equals(kind) || "exists".equals(kind)) {
                // A comparison is row-level unless it names the status it is enforced at - the same
                // routing requiredWhen has: without a gate it holds on every user write, with one it is
                // the repository's, so "days > 0 before SUBMITTED" does not forbid the draft (#7338). An
                // existence check routes the same way (#8338).
                (str(check, "status") == null || str(check, "status").isEmpty() ? rowChecks : documentChecks).add(check);
            } else if ("guard".equals(kind)) {
                guardChecks.add(check);
            } else if ("requiredWhen".equals(kind) || "forbidWhen".equals(kind)) {
                // A forbidWhen may scope itself to the verbs it is about (#7710) - absent, all three. A
                // scope naming no create/update leaves the writes alone and reaches only the delete.
                List<Object> verbs = check.get("verbs") instanceof List<?> scoped ? new ArrayList<>(scoped) : null;
                // A conditionally required or forbidden value is row-level unless it names the status it
                // is enforced at: without a gate it must hold on every user write, with one it is the
                // repository's business, like every other gated check.
                if (verbs == null || verbs.contains("create") || verbs.contains("update")) {
                    (str(check, "status") == null || str(check, "status").isEmpty() ? rowChecks : documentChecks).add(check);
                }
                if ("forbidWhen".equals(kind)) {
                    // The UI half (#7275): a forbidWhen that reads the composition master carries a
                    // descriptor the detail-register template emits, so the master-detail panel hides
                    // the child's Add/edit/delete affordance while the condition holds - only the ones
                    // its verbs cover, when it is scoped (#7710).
                    List<Map<String, Object>> masterGuard = asMaps(check.get("masterGuard"));
                    if (!masterGuard.isEmpty()) {
                        Map<String, Object> guard = new LinkedHashMap<>();
                        guard.put("terms", masterGuard);
                        if (verbs != null) {
                            guard.put("verbs", verbs);
                        }
                        forbidWhenGuards.add(guard);
                    }
                    // ...and the third affordance that panel hides is the row's DELETE, which the server
                    // half did not cover (#7372): a rule reading "no line may change while the quotation
                    // is sent" refused the create and the update and let the line be REMOVED - the
                    // largest of the three changes - because forbidWhen is built on requiredWhen, which
                    // is about the CONTENT of a write and so has no delete semantics to inherit. Every
                    // forbidWhen - gated or not - therefore reaches the three controllers' delete verb as
                    // well, and the gate rides along with it rather than routing it elsewhere: a delete
                    // is nobody's transition (no process step deletes a record, and `whenDeleted:` only
                    // REACTS to one), so there is no repository-side write for a gated check to sit on.
                    // The repository renders the same list into requireDeleteAllowed, which a cascade asks
                    // before it deletes the row (#8114). A rule scoped away from the delete (#7710) - "no
                    // new allocation onto a PAID invoice", which must still let a wrong allocation be
                    // removed - stays out of it.
                    if (verbs == null || verbs.contains("delete")) {
                        deleteChecks.add(check);
                    }
                }
            } else {
                documentChecks.add(check);
            }
        }
        entity.put("rowChecks", rowChecks);
        entity.put("guardChecks", guardChecks);
        entity.put("documentChecks", documentChecks);
        // A notExists check refuses a status move while a row of another entity matches (#8002, #8623):
        // the repository runs every write that can carry that move in ONE unit, so the row lock its count
        // takes holds until the move commits.
        entity.put("hasNotExistsChecks", documentChecks.stream()
                                                       .anyMatch(check -> check instanceof Map<?, ?> map
                                                               && "notExists".equals(map.get("kind"))));
        entity.put("forbidWhenGuards", forbidWhenGuards);
        entity.put("deleteChecks", deleteChecks);
        entity.put("warningChecks", warningChecks);
        entity.put("gatedWarningChecks", gatedWarningChecks);
    }

    /**
     * Derives the escaped twin of an authored message, for the templates that write it into a Java
     * string literal.
     *
     * <p>
     * A check's, a guard's or a unique key's message is prose an author writes - and the very messages
     * the DSL's own examples suggest quote a field name ({@code A "due" date is never before the
     * invoice date}). Interpolated verbatim, that quote ends the literal it is written into and fails
     * the compile of every generated class of the module, not just the one carrying the message (#7241,
     * the sibling of #7154). The raw value is left in place for the surfaces that render it as text;
     * only the Java sites read the twin.
     *
     * <p>
     * A holder carrying no message is left untouched rather than given an empty twin, as the default
     * value literal is: the key's absence is what a template reads.
     *
     * @param holder the check or unique constraint
     */
    private static void resolveMessageLiteral(Map<String, Object> holder) {
        String message = str(holder, "message");
        if (message != null) {
            holder.put("messageJavaLiteral", JavaLiterals.escape(message));
        }
    }

    /**
     * Derives the arguments a generated refusal or warning hands {@code CheckMessages} (issue #7611):
     * the message's fully qualified catalog key ({@code <project>:<catalog prefix>.checks.<key>} - the
     * same key the generated en-US catalog writes the message under and a language catalog translates)
     * and the default-language text. The generated code resolves them for the request's language when
     * the check fires, so one declaration reaches every reader in their own language.
     *
     * <p>
     * {@code messageArgsJava} is the two arguments joined, ready to be written into the call; a
     * template appends the placeholder values (`{count}`, `{match}`) after it.
     *
     * @param check the check
     * @param messageKey the check's catalog key
     * @param parameters the generation parameters (project name and model file path)
     */
    private static void resolveMessageCatalog(Map<String, Object> check, String messageKey, Map<String, Object> parameters) {
        String message = str(check, "message");
        if (message == null) {
            return;
        }
        String catalogKey = ModelTranslations.catalogKey(parameters, ModelTranslations.CHECKS_CATALOG + "." + messageKey);
        check.put("messageCatalogKey", catalogKey);
        check.put("messageCatalogKeyJavaLiteral", JavaLiterals.escape(catalogKey));
        check.put("messageArgsJava", "\"" + JavaLiterals.escape(catalogKey) + "\", \"" + JavaLiterals.escape(message) + "\""
                + messageParamArgs(check, parameters));
    }

    /**
     * A message of the model's catalog as the two arguments {@code CheckMessages} takes (#8775): its
     * fully qualified catalog key and its default-language text.
     *
     * @param parameters the generation parameters (project name and model file path)
     * @param messageKey the message's key under the catalog's {@code checks}
     * @param message the default-language text
     * @return the two arguments, joined
     */
    private static String messageArgsJava(Map<String, Object> parameters, String messageKey, String message) {
        String catalogKey = ModelTranslations.catalogKey(parameters, ModelTranslations.CHECKS_CATALOG + "." + messageKey);
        return "\"" + JavaLiterals.escape(catalogKey) + "\", \"" + JavaLiterals.escape(message) + "\"";
    }

    /**
     * The record's values a check message names (intent {@code {field}} / {@code {Relation.field}}
     * placeholders, issue #8665), as the name/value pairs appended to {@code messageArgsJava}: an own
     * value read off {@code entity} - the record every check site judges - and a value one hop away
     * read off the related record, loaded through its generated repository only when the check fires.
     * Empty for a check whose message names none, so its generated code is unchanged.
     *
     * @param check the check
     * @param parameters the generation parameters
     * @return the pairs, each preceded by {@code ", "}
     */
    private static String messageParamArgs(Map<String, Object> check, Map<String, Object> parameters) {
        StringBuilder args = new StringBuilder();
        for (Map<String, Object> param : asMaps(check.get("messageParams"))) {
            String name = str(param, "name");
            String property = str(param, "property");
            if (name == null || property == null) {
                continue;
            }
            Map<String, Object> hop = asMap(param.get("hop"));
            String value;
            if (hop == null) {
                value = "entity." + property;
            } else {
                value = "java.util.Optional.ofNullable((Object) " + str(hop, "sourceExpression") + ").flatMap(messageFk -> new "
                        + generatedClass(hop, parameters) + "Repository().findOne(messageFk)).map(messageHop -> (Object) messageHop."
                        + property + ").orElse(null)";
            }
            args.append(", \"")
                .append(JavaLiterals.escape(name))
                .append("\", ")
                .append(value);
        }
        return args.toString();
    }

    /**
     * Hands a single flag the arguments of its refusals, each a shared sentence naming the entity, the
     * flag and the scope by their labels in the reader's language: {@code takenRefusalArgsJava} for
     * {@code onConflict: refuse} (#8101) - the flag property's {@code refusalFieldArgsJava} (its name,
     * its label and the label's catalog key), followed for a scoped flag by the scope relation's label
     * and its catalog key - and {@code requiredRefusalArgsJava} for {@code required: true} (#8700), the
     * flag property's {@code refusalFieldArgsJava}. A required flag marks the entity
     * {@code hasRequiredSingleFlags}, which the repository and the REST deletes are rendered on.
     *
     * @param entity the entity, its properties' refusal arguments already resolved
     * @param flag the single flag
     * @param parameters the generation parameters (project name and model file path)
     */
    private static void resolveSingleFlagRefusals(Map<String, Object> entity, Map<String, Object> flag, Map<String, Object> parameters) {
        String property = str(flag, "property");
        String fieldArgs = propertyNamed(entity, property).map(candidate -> str(candidate, "refusalFieldArgsJava"))
                                                          .orElse("\"" + JavaLiterals.escape(property) + "\", "
                                                                  + labelArgsJava(property, null, null));
        if ("true".equals(str(flag, "refuse"))) {
            String per = str(flag, "per");
            flag.put("takenRefusalArgsJava",
                    per == null ? fieldArgs
                            : fieldArgs + ", "
                                    + propertyNamed(entity, per).map(scope -> labelArgsJava(scope, ModelTranslations.catalog(parameters)))
                                                                .orElse(labelArgsJava(per, null, null)));
        }
        if ("true".equals(str(flag, "required"))) {
            entity.put("hasRequiredSingleFlags", Boolean.TRUE);
            flag.put("requiredRefusalArgsJava", fieldArgs);
        }
    }

    /** The entity's property of the given name. */
    private static Optional<Map<String, Object>> propertyNamed(Map<String, Object> entity, String name) {
        return asMaps(entity.get("properties")).stream()
                                               .filter(candidate -> name.equals(str(candidate, "name")))
                                               .findFirst();
    }

    /**
     * A property's default-language label and that label's catalog key, as the two Java arguments a
     * refusal names it by.
     */
    private static String labelArgsJava(Map<String, Object> property, String catalog) {
        Object label = ModelTranslations.propertyLabel(property);
        return labelArgsJava(label == null ? str(property, "name") : label.toString(), catalog, str(property, "dataName"));
    }

    private static String labelArgsJava(String label, String catalog, String dataName) {
        return "\"" + JavaLiterals.escape(label) + "\", "
                + (catalog == null || dataName == null ? "null" : "\"" + JavaLiterals.escape(catalog + ".t." + dataName) + "\"");
    }

    /**
     * An entity of this model as a record refusal names it (#8775): a {@code GenerateRefusals.Label} of
     * its default-language label and that label's catalog key.
     */
    private static String refusalLabelJava(Map<String, Object> entity, String catalog) {
        return "new org.eclipse.dirigible.sdk.db.GenerateRefusals.Label("
                + labelArgsJava(ModelTranslations.entityLabel(entity), catalog, str(entity, "dataName")) + ")";
    }

    /**
     * An entity this model does not own as a record refusal names it: its humanized name, which no
     * catalog of this model translates.
     */
    private static String foreignRefusalLabelJava(String entityName) {
        return "new org.eclipse.dirigible.sdk.db.GenerateRefusals.Label(\""
                + JavaLiterals.escape(NamingHelper.humanizeIdentifier(entityName)) + "\", null)";
    }

    /**
     * Hands the entity's repository the status lookup its refusals name statuses by (#8775): the
     * repository of its {@code function: EntityStatus} target and the target's label property, so a
     * status reads as its row does for the request's language - translated when the status entity is
     * multilingual - and not as a positional id. Every entity with a status gets the lookup
     * ({@code hasStatusLabel}), since a transition or a create-from of the model calls it; one whose
     * status target names no label property answers the id.
     *
     * @param entity the entity, its properties processed
     */
    private static void resolveStatusLabel(Map<String, Object> entity) {
        for (Map<String, Object> property : asMaps(entity.get("properties"))) {
            if (!"DOCUMENT_STATUS".equals(str(property, "widgetType"))) {
                continue;
            }
            entity.put("hasStatusLabel", Boolean.TRUE);
            String repositoryClass = str(property, "targetRepositoryClass");
            String labelProperty = str(property, "widgetDropDownValue");
            if (repositoryClass != null && labelProperty != null && !labelProperty.isEmpty()) {
                entity.put("statusLabelRepositoryClass", repositoryClass);
                entity.put("statusLabelEntityClass",
                        repositoryClass.substring(0, repositoryClass.length() - "Repository".length()) + "Entity");
                entity.put("statusLabelProperty", labelProperty);
            }
            return;
        }
    }

    /**
     * Hands each {@code leafOnly} reference the label of the entity it references (#8775), for the
     * refusal of a non-leaf: {@code leafOnlyTargetLabelArgsJava}, the label and its catalog key - the
     * humanized name alone for a target of another model.
     *
     * @param entities every entity in the model
     * @param parameters the generation parameters
     */
    private static void resolveLeafOnlyTargets(List<Map<String, Object>> entities, Map<String, Object> parameters) {
        String catalog = ModelTranslations.catalog(parameters);
        for (Map<String, Object> entity : entities) {
            for (Map<String, Object> property : asMaps(entity.get("properties"))) {
                if (!truthy(property, "leafOnlyRepositoryClass")) {
                    continue;
                }
                String targetName = str(property, "relationshipEntityName");
                Map<String, Object> target = findEntity(entities, targetName);
                property.put("leafOnlyTargetLabelArgsJava",
                        target == null ? "\"" + JavaLiterals.escape(NamingHelper.humanizeIdentifier(targetName)) + "\", null"
                                : labelArgsJava(ModelTranslations.entityLabel(target), catalog, str(target, "dataName")));
            }
        }
    }

    /**
     * Hands every relation the name of the entity it references, for a page to put into a sentence
     * ("New {{name}}", #8778): {@code relationshipEntityLabelKeyJs} and
     * {@code relationshipEntityLabelJs}, the catalog key and the default-language label as JavaScript
     * string contents, which the page passes to {@code T()} when it renders. An entity another model
     * owns has no label in this catalog: its key resolves to nothing, and the humanized name is shown.
     *
     * @param entities every entity in the model
     * @param parameters the generation parameters
     */
    private static void resolveRelationshipLabels(List<Map<String, Object>> entities, Map<String, Object> parameters) {
        for (Map<String, Object> entity : entities) {
            for (Map<String, Object> property : asMaps(entity.get("properties"))) {
                String targetName = str(property, "relationshipEntityName");
                if (targetName == null || targetName.isEmpty()) {
                    continue;
                }
                Map<String, Object> target = findEntity(entities, targetName);
                String dataName = target == null ? null : str(target, "dataName");
                String label = target == null ? NamingHelper.humanizeIdentifier(targetName) : ModelTranslations.entityLabel(target);
                property.put("relationshipEntityLabelKeyJs",
                        JsLiterals.escape(ModelTranslations.catalogKey(parameters, "t." + (dataName == null ? targetName : dataName))));
                property.put("relationshipEntityLabelJs", JsLiterals.escape(label));
            }
        }
    }

    /**
     * Derives the Java twins of a check's NEUTRAL halves - the literal a {@code compare} tests against
     * and the condition a {@code requiredWhen} / {@code forbidWhen} is gated by (issue #7405).
     *
     * <p>
     * The model carries both as data: {@code value} is the reading of the authored literal,
     * {@code when} the typed terms of the condition. The generator resolved and refused them while the
     * author was generating; turning them into Java is this layer's business, exactly as a property's
     * {@code dataDefaultValue} becomes a {@code dataDefaultValueJavaLiteral} here rather than in the
     * model. That split is what lets the same check reach a non-Java template - and what keeps a
     * {@code java.math.BigDecimal} out of an artefact an author opens in the modeler.
     *
     * <p>
     * A half that does not render is left absent rather than empty, as the default value literal is:
     * the key's presence is what the templates read.
     *
     * @param check the check
     */
    private static void resolveCheckJavaExpressions(Map<String, Object> check) {
        Object value = check.get("value");
        if (value instanceof Map<?, ?> reading) {
            String expression = JavaLiterals.compareLiteralExpression(asStringKeyed(reading));
            if (expression != null) {
                check.put("literalJavaExpression", expression);
            }
        }
        // A compare's right-hand side read off another record (#8494): the Calc formula over the record
        // the hop loaded, and null while the row points at none - an absent operand, as for a field.
        String thanFormula = str(check, "thanFormula");
        if (thanFormula != null) {
            String owner = str(check, "thanOwner");
            check.put("thanJavaExpression", "(" + owner + " == null ? null : org.eclipse.dirigible.sdk.utils.Calc.eval(\""
                    + JavaLiterals.escape(thanFormula) + "\", " + owner + ", " + str(check, "thanScale") + "))");
        }
        // The values a duplicate leaves out of its comparison (#9195), each ready to stand between
        // two double quotes.
        if (check.get("except") instanceof List<?> except && !except.isEmpty()) {
            check.put("exceptJavaLiterals", except.stream()
                                                  .map(excepted -> JavaLiterals.escape(String.valueOf(excepted)))
                                                  .toList());
        }
        List<Map<String, Object>> when = asMaps(check.get("when"));
        if (!when.isEmpty()) {
            String expression = JavaLiterals.conditionExpression(when);
            if (expression != null) {
                check.put("guardJavaExpression", expression);
            }
        }
        // The condition over the document's LINES (#7560), read off the `item` local of the loop the
        // repository renders around it.
        List<Map<String, Object>> whenAnyItem = asMaps(check.get("whenAnyItem"));
        if (!whenAnyItem.isEmpty()) {
            String expression = JavaLiterals.conditionExpression(whenAnyItem);
            if (expression != null) {
                check.put("anyItemJavaExpression", expression);
            }
        }
    }

    /**
     * A nested model map under the key type the renderers take - a {@code .model} is JSON, so its keys
     * are strings whatever the deserialiser's wildcard says.
     *
     * @param map the nested map
     * @return the same map, string-keyed
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> asStringKeyed(Map<?, ?> map) {
        return (Map<String, Object>) map;
    }

    /**
     * Derives the escaped twins of a unique key's authored name and message, both of which the REST
     * controllers write into Java string literals when they translate a constraint violation.
     *
     * @param entity the entity
     * @param parameters the generation parameters
     */
    private static void resolveUniqueConstraintLiterals(Map<String, Object> entity, Map<String, Object> parameters) {
        for (Map<String, Object> constraint : asMaps(entity.get("uniqueConstraints"))) {
            resolveMessageLiteral(constraint);
            // The message's translation key (#7611), so a collision is answered in the reader's language.
            String uniqueKey = ModelTranslations.uniqueMessageKey(entity, constraint);
            if (uniqueKey != null) {
                constraint.put("messageCatalogKeyJavaLiteral",
                        JavaLiterals.escape(ModelTranslations.catalogKey(parameters, ModelTranslations.CHECKS_CATALOG + "." + uniqueKey)));
            }
            String name = str(constraint, "name");
            if (name != null) {
                constraint.put("nameJavaLiteral", JavaLiterals.escape(name));
            }
        }
    }

    /**
     * Hands the entity's repository and controllers what a delete refusal is translated through
     * (dirigible #8569), as Java expressions: {@code messageCatalogJava}, the model's catalog the
     * refusal's sentence is looked up in, and {@code labelCatalogKeyJava}, the catalog key of the
     * entity's label - the key the en-US catalog writes the label under. A bare render, with no project
     * or file path, has no catalog: both are {@code null}, and the refusal keeps its default text.
     *
     * <p>
     * The refusals of one property's value are translated through the same catalog (dirigible #8596):
     * {@code entityLabelJava} is the entity's default-language label, and each property's
     * {@code refusalFieldArgsJava} its name, its label and the label's catalog key. A check about one
     * property of the record gets a {@code refusalJava} that names it (#8597), so the error body
     * carries the field a form marks; any other check's refuses as before. A property whose pattern
     * carries the author's message (intent {@code patternMessage:}, #7749) gets
     * {@code patternMessageArgsJava}, the message's catalog key and default text, and the form-side
     * {@code patternMessageTkey} / {@code widgetPatternMessageJs}.
     *
     * @param entity the entity
     * @param parameters the generation parameters (project name and model file path)
     */
    private static void resolveRefusalCatalog(Map<String, Object> entity, Map<String, Object> parameters) {
        String catalog = ModelTranslations.catalog(parameters);
        String dataName = str(entity, "dataName");
        entity.put("messageCatalogJava", catalog == null ? "null" : "\"" + JavaLiterals.escape(catalog) + "\"");
        entity.put("labelCatalogKeyJava",
                catalog == null || dataName == null ? "null" : "\"" + JavaLiterals.escape(catalog + ".t." + dataName) + "\"");
        if (str(entity, "name") != null) {
            entity.put("entityLabelJava", "\"" + JavaLiterals.escape(ModelTranslations.entityLabel(entity)) + "\"");
            // The entity as a record refusal names it (#8775): its label and the label's catalog key.
            entity.put("entityRefusalLabelJava", refusalLabelJava(entity, catalog));
        }
        Set<String> propertyNames = new HashSet<>();
        for (Map<String, Object> property : asMaps(entity.get("properties"))) {
            String name = str(property, "name");
            if (name == null) {
                continue;
            }
            propertyNames.add(name);
            // A refusal of this property's value (#8596): its name, its label and the label's catalog key.
            property.put("refusalFieldArgsJava", "\"" + JavaLiterals.escape(name) + "\", " + labelArgsJava(property, catalog));
            // The author's message for a value off the pattern (#7749): its catalog key and its
            // default-language text, for the controllers' refusal and the form inputs' hint.
            String patternKey = ModelTranslations.patternMessageKey(entity, property);
            if (patternKey != null) {
                String message = str(property, "widgetPatternMessage").trim();
                String catalogKey = ModelTranslations.catalogKey(parameters, ModelTranslations.CHECKS_CATALOG + "." + patternKey);
                property.put("patternMessageArgsJava", (catalog == null ? "null" : "\"" + JavaLiterals.escape(catalogKey) + "\"") + ", \""
                        + JavaLiterals.escape(message) + "\"");
                property.put("patternMessageTkey", JsLiterals.escape(catalogKey));
                property.put("widgetPatternMessageJs", JsLiterals.escape(message));
            }
        }
        for (Map<String, Object> check : asMaps(entity.get("checks"))) {
            String args = str(check, "messageArgsJava");
            if (args == null) {
                continue;
            }
            // A check about one property of the record names it in its refusal (#8597), so a form marks
            // the field; a field one hop away, or on the lines, is not one of this record's form.
            String field = str(check, "field");
            check.put("refusalJava",
                    field != null && propertyNames.contains(field)
                            ? "org.eclipse.dirigible.sdk.db.CheckMessages.fieldRefusal(\"" + JavaLiterals.escape(field) + "\", " + args
                                    + ")"
                            : "org.eclipse.dirigible.sdk.db.CheckMessages.refusal(" + args + ")");
        }
    }

    /**
     * Collects the properties fixed after create (intent {@code fixedAfterCreate: true} on a to-one
     * relation, #7903, or on a field, #8363) into {@code fixedAfterCreateProperties}: each property's
     * name and the arguments its refusal hands {@code CheckMessages} - the fully qualified catalog key
     * the en-US catalog writes the message under and the default-language text - so every REST
     * controller answers a changed value in the reader's language. A decimal property is marked
     * {@code decimal}, so the controllers compare it by value ({@code 100} against a stored
     * {@code 100.00} is no change), and a {@code normalize:} field is marked {@code normalized}, so
     * they normalize the payload before comparing. A relation is neither, so its generated code is
     * unchanged. Always present, empty when the entity fixes nothing. The fields fixed while the record
     * is referenced (intent {@code fixedWhenReferenced: true}, #8194) are collected the same way into
     * {@code fixedWhenReferencedProperties}.
     *
     * @param entity the entity
     * @param parameters the generation parameters (project name and model file path)
     */
    private static void resolveFixedProperties(Map<String, Object> entity, Map<String, Object> parameters) {
        for (String flag : ModelTranslations.FIXED_FLAGS) {
            entity.put(flag + "Properties", fixedProperties(entity, parameters, flag));
        }
    }

    /**
     * Collects the entity's tree edges (#7988) into {@code treeEdges}: every self-reference the
     * repository keeps acyclic, each with its name and the arguments its refusal hands
     * {@code CheckMessages} - the catalog key and the default-language text. An edge is a property
     * carrying {@code treeEdge} (intent {@code tree: true}, or the {@code hierarchy:} edge), and the
     * entity's {@code hierarchyProperty} also when a model generated before the flag existed does not
     * carry it, so its hierarchy keeps the cycle guard it had. Always present, empty when the entity
     * has no tree; {@code hasTreeEdges} says which.
     *
     * @param entity the entity
     * @param parameters the generation parameters (project name and model file path)
     */
    private static void resolveTreeEdges(Map<String, Object> entity, Map<String, Object> parameters) {
        List<Map<String, Object>> edges = new ArrayList<>();
        String hierarchyProperty = str(entity, "hierarchyProperty");
        for (Map<String, Object> property : asMaps(entity.get("properties"))) {
            String name = str(property, "name");
            if (!ModelValues.isTrue(property, "treeEdge") && (name == null || !name.equals(hierarchyProperty))) {
                continue;
            }
            String messageKey = ModelTranslations.treeMessageKey(entity, property);
            String catalogKey = ModelTranslations.catalogKey(parameters, ModelTranslations.CHECKS_CATALOG + "." + messageKey);
            String message = str(property, "treeEdgeMessage");
            if (message == null || message.isBlank()) {
                message = "'" + name + "' cannot be this " + str(entity, "name") + " itself or one of its descendants - the "
                        + str(entity, "name") + " hierarchy would become a cycle";
            }
            Map<String, Object> edge = new LinkedHashMap<>();
            edge.put("name", name);
            edge.put("messageArgsJava", "\"" + JavaLiterals.escape(catalogKey) + "\", \"" + JavaLiterals.escape(message) + "\"");
            edges.add(edge);
        }
        entity.put("treeEdges", edges);
        entity.put("hasTreeEdges", !edges.isEmpty());
    }

    private static List<Map<String, Object>> fixedProperties(Map<String, Object> entity, Map<String, Object> parameters, String flag) {
        List<Map<String, Object>> fixed = new ArrayList<>();
        for (Map<String, Object> property : asMaps(entity.get("properties"))) {
            String messageKey = ModelTranslations.fixedMessageKey(entity, property, flag);
            if (messageKey == null) {
                continue;
            }
            String catalogKey = ModelTranslations.catalogKey(parameters, ModelTranslations.CHECKS_CATALOG + "." + messageKey);
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", property.get("name"));
            entry.put("messageArgsJava",
                    "\"" + JavaLiterals.escape(catalogKey) + "\", \"" + JavaLiterals.escape(str(property, flag + "Message")) + "\"");
            if ("java.math.BigDecimal".equals(ModelDataTypes.parse(str(property, "dataType"))
                                                            .javaClass())) {
                entry.put("decimal", Boolean.TRUE);
            }
            if (declaresNormalize(property)) {
                // Compared as it will be stored: the controller normalizes the payload first.
                entry.put("normalized", Boolean.TRUE);
            }
            fixed.add(entry);
        }
        return fixed;
    }

    /**
     * Hands a slots entity whose start is a timestamp what its repository's {@code requireBookableSlot}
     * holds a user write to (#8097): the {@code slotRules} flag, the resource the slots are booked per
     * as a refusal names it ({@code slotResourceLabelJava}, its label and the label's catalog key,
     * #9491), and the window in minutes of the day - read as the picker reads it, so 09:00-18:00 by 30
     * means the same grid on both sides.
     *
     * @param entity the entity
     * @param parameters the generation parameters (project name and model file path)
     */
    private static void resolveSlotRules(Map<String, Object> entity, Map<String, Object> parameters) {
        if (!ModelTranslations.hasSlotRules(entity)) {
            return;
        }
        entity.put("slotRules", Boolean.TRUE);
        String resource = str(entity, "slotResourceProperty");
        if (resource != null) {
            String catalog = ModelTranslations.catalog(parameters);
            propertyNamed(entity, resource).ifPresent(property -> entity.put("slotResourceLabelJava",
                    "new org.eclipse.dirigible.sdk.db.GenerateRefusals.Label(" + labelArgsJava(property, catalog) + ")"));
        }
        entity.put("slotOpenMinute", minuteOfDay(strOr(entity, "slotOpen", "08:00")));
        entity.put("slotCloseMinute", minuteOfDay(strOr(entity, "slotClose", "18:00")));
        entity.put("slotStepMinutes", Integer.parseInt(strOr(entity, "slotStep", "30").trim()));
    }

    /** {@code HH:MM} as minutes since midnight, split as the picker splits it. */
    private static int minuteOfDay(String time) {
        String[] parts = time.trim()
                             .split(":");
        return Integer.parseInt(parts[0].trim()) * 60 + Integer.parseInt(parts[1].trim());
    }

    /**
     * Hands every bounded derived column (#8096) the largest value it stores, {@code overflowMax},
     * which the repository's {@code requireFits} refuses a larger total with as a value of the shared
     * {@code fieldOverflow} sentence (#9491), the field named by its label. Run by
     * {@code ModelGenerator} once it has marked the columns, which is after {@link #process}.
     *
     * @param entity the entity
     */
    static void resolveOverflowChecks(Map<String, Object> entity) {
        for (Map<String, Object> property : asMaps(entity.get("properties"))) {
            if ("true".equals(property.get("overflowChecked"))) {
                property.put("overflowMax", columnMaximum(property));
                entity.put("hasOverflowChecks", Boolean.TRUE);
            }
        }
    }

    /**
     * The largest value a {@code DECIMAL(p, s)} column stores, e.g. {@code 9999.99} for (6, 2). Only a
     * column whose precision and scale are whole numbers is marked {@code overflowChecked}.
     */
    private static String columnMaximum(Map<String, Object> property) {
        int precision = ModelValues.wholeNumber(property, "dataPrecision");
        int scale = ModelValues.wholeNumber(property, "dataScale");
        return (precision > scale ? "9".repeat(precision - scale) : "0") + (scale > 0 ? "." + "9".repeat(scale) : "");
    }

    /**
     * Normalizes the seeded status names a lifecycle refusal quotes into the escaped entries the
     * generated repository builds its lookup map from.
     *
     * <p>
     * The names used to travel as one {@code id=name,} join that the template split back apart at
     * class-init time (#7295). A status name is authored prose: a comma in one shifted every following
     * entry, and a quote or a backslash ended the Java literal the join was written into and failed the
     * compile of the whole generated module. The model now carries the pairs structurally; a
     * {@code .model} written before that still carries the join and is read back here, so nothing
     * regenerates differently for a name that never held a separator.
     *
     * @param entity the entity
     */
    private static void resolveLifecycleStatusNames(Map<String, Object> entity) {
        List<Object> entries = new ArrayList<>();
        for (Map<String, Object> declared : asMaps(entity.get("lifecycleStatusNameList"))) {
            addLifecycleStatusName(entries, str(declared, "id"), str(declared, "name"));
        }
        if (entries.isEmpty()) {
            String joined = str(entity, "lifecycleStatusNames");
            if (joined != null && !joined.isEmpty()) {
                for (String seeded : joined.split(",")) {
                    int separator = seeded.indexOf('=');
                    if (separator > 0) {
                        addLifecycleStatusName(entries, seeded.substring(0, separator), seeded.substring(separator + 1));
                    }
                }
            }
        }
        if (!entries.isEmpty()) {
            entity.put("lifecycleStatusNameEntries", entries);
        }
    }

    /**
     * Adds one seeded status name, escaped for the Java literal the generated repository writes it
     * into.
     *
     * @param entries the entries collected so far
     * @param id the status id
     * @param name the seeded name
     */
    private static void addLifecycleStatusName(List<Object> entries, String id, String name) {
        if (id == null || id.isEmpty() || name == null || name.isEmpty()) {
            return;
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("idJavaLiteral", JavaLiterals.escape(id));
        entry.put("nameJavaLiteral", JavaLiterals.escape(name));
        entries.add(entry);
    }

    /**
     * Resolves a check's declared path hops to the generated classes that load them - the reader of a
     * {@code Relation.field} value must fetch the related record before it can read the field.
     *
     * <p>
     * A cross-model hop resolves against the owner model's generation folder, as every other
     * cross-model reference does; this is the pass that knows the generation folder at all, which is
     * why the intent generator emits the hop's coordinates and not a class name.
     *
     * @param check the check
     * @param parameters the generation parameters
     */
    private static void resolveCheckPathLoads(Map<String, Object> check, Map<String, Object> parameters) {
        // An exists check's target (#8338) carries a hop's coordinates, so it resolves the same way -
        // unless
        // it is a notExists target counted by name at runtime (#8623), which has no class to resolve.
        Map<String, Object> target = asMap(check.get("target"));
        if (target != null && truthy(target, "lateBound")) {
            check.put("targetGenFolder", NamingHelper.sanitizeJavaIdentifier(str(target, "targetModel")));
            check.put("targetEntity", str(target, "entity"));
        } else if (target != null) {
            check.put("targetRepositoryClass", generatedClass(target, parameters) + "Repository");
        }
        List<Map<String, Object>> hops = asMaps(check.get("pathLoads"));
        if (hops.isEmpty()) {
            return;
        }
        check.put("pathLoads", resolvedPathLoads(hops, parameters));
    }

    /**
     * Each declared path hop with the generated classes that load it.
     *
     * @param hops the hops as the intent generator declares them
     * @param parameters the generation parameters
     * @return the hops the templates render
     */
    private static List<Object> resolvedPathLoads(List<Map<String, Object>> hops, Map<String, Object> parameters) {
        List<Object> loads = new ArrayList<>();
        for (Map<String, Object> hop : hops) {
            String qualified = generatedClass(hop, parameters);
            Map<String, Object> load = new LinkedHashMap<>();
            load.put("local", hop.get("local"));
            load.put("sourceExpression", hop.get("sourceExpression"));
            load.put("entityClass", qualified + "Entity");
            load.put("repositoryClass", qualified + "Repository");
            loads.add(load);
        }
        return loads;
    }

    /**
     * Resolves the {@code resolves:} lookups that copy a scalar onto this record (#7911) to what the
     * generated repository runs at write time: the register's and each path hop's generated classes,
     * and the event guard as Java. Every copied property is marked {@code resolveCopied}, which is what
     * makes the forms ask the lookup before they show the value.
     *
     * @param entity the record entity
     * @param parameters the generation parameters
     */
    private static void resolveResolveCopies(Map<String, Object> entity, Map<String, Object> parameters) {
        Set<String> copied = new HashSet<>();
        for (Map<String, Object> lookup : asMaps(entity.get("resolveCopies"))) {
            Map<String, Object> register = new LinkedHashMap<>();
            register.put("entity", lookup.get("registerEntity"));
            register.put("perspective", lookup.get("registerPerspective"));
            String registerClass = generatedClass(register, parameters);
            lookup.put("registerEntityClass", registerClass + "Entity");
            lookup.put("registerRepositoryClass", registerClass + "Repository");
            lookup.put("pathLoads", resolvedPathLoads(asMaps(lookup.get("pathLoads")), parameters));
            String guard = JavaLiterals.conditionExpression(asMaps(lookup.get("guardTerms")));
            lookup.put("guardExpression", guard == null ? "true" : guard);
            for (Map<String, Object> copy : asMaps(lookup.get("copies"))) {
                copied.add(str(copy, "recordProperty"));
            }
        }
        for (Map<String, Object> property : asMaps(entity.get("properties"))) {
            if (copied.contains(str(property, "name"))) {
                property.put("resolveCopied", "true");
            }
        }
    }

    /**
     * Resolves the money fields rounded to their currency's minor units (intent {@code roundTo:}, issue
     * #8307 / #8327) into what the repository renders: the hops to load, as generated classes (a
     * cross-model one in its owner's generation folder), and one minor-units read per property, in
     * property order, each property carrying its index into that list ({@code roundToIndex}). An entity
     * without the key is left untouched.
     *
     * @param entity the entity
     * @param parameters the generation parameters
     */
    private static void resolveRoundTo(Map<String, Object> entity, Map<String, Object> parameters) {
        List<Object> digits = new ArrayList<>();
        for (Map<String, Object> property : asMaps(entity.get("properties"))) {
            String expression = str(property, "roundToExpression");
            if (expression == null || expression.isBlank()) {
                continue;
            }
            property.put("roundToIndex", String.valueOf(digits.size()));
            Map<String, Object> read = new LinkedHashMap<>();
            read.put("property", str(property, "name"));
            read.put("expression", expression);
            digits.add(read);
        }
        if (digits.isEmpty()) {
            return;
        }
        List<Object> loads = new ArrayList<>();
        for (Map<String, Object> hop : asMaps(entity.get("roundToLoads"))) {
            String qualified = generatedClass(hop, parameters);
            Map<String, Object> load = new LinkedHashMap<>();
            load.put("local", hop.get("local"));
            load.put("sourceExpression", hop.get("sourceExpression"));
            load.put("entityClass", qualified + "Entity");
            load.put("repositoryClass", qualified + "Repository");
            loads.add(load);
        }
        entity.put("roundToLoads", loads);
        entity.put("roundToDigits", digits);
        entity.put("haveRoundTo", "true");
    }

    /**
     * Resolves the records a following date reads its days from (intent {@code follows:}, issue #9210)
     * into what the repository renders: the hops to load, as generated classes (a cross-model one in
     * its owner's generation folder). A read-only following relation (#9475) gets what its refusal
     * names when nothing matches: {@code followsSourceArgsJava}, the property it follows (name, label
     * and the label's catalog key), and {@code followsLabelArgsJava}, its own label. An entity without
     * the key is left untouched.
     *
     * @param entity the entity
     * @param parameters the generation parameters
     */
    private static void resolveFollows(Map<String, Object> entity, Map<String, Object> parameters) {
        boolean follows = false;
        for (Map<String, Object> property : asMaps(entity.get("properties"))) {
            // a model generated before #9326 names a following date by followsDate alone
            if (str(property, "followsKind") == null && str(property, "followsDate") != null) {
                property.put("followsKind", "addDays");
            }
            follows |= str(property, "followsKind") != null;
        }
        if (!follows) {
            return;
        }
        List<Map<String, Object>> loads = new ArrayList<>();
        for (Map<String, Object> hop : asMaps(entity.get("followsLoads"))) {
            String qualified = generatedClass(hop, parameters);
            Map<String, Object> load = new LinkedHashMap<>();
            load.put("local", hop.get("local"));
            load.put("sourceExpression", hop.get("sourceExpression"));
            load.put("source", followsLoadSource(hop));
            load.put("entityClass", qualified + "Entity");
            load.put("repositoryClass", qualified + "Repository");
            loads.add(load);
        }
        entity.put("followsLoads", inFollowsOrder(loads, asMaps(entity.get("properties"))));
        entity.put("followsDates", followedDatesInOrder(asMaps(entity.get("properties"))));
        entity.put("haveFollows", "true");
        entity.put("followedPropertiesJs", followedPropertiesJs(asMaps(entity.get("properties"))));
        String catalog = ModelTranslations.catalog(parameters);
        for (Map<String, Object> property : asMaps(entity.get("properties"))) {
            if (!truthy(property, "followsDerived")) {
                continue;
            }
            String followed = str(property, "followsInput") == null ? str(property, "followsPathRelation") : str(property, "followsInput");
            Map<String, Object> source = followed == null ? null : findProperty(entity, followed);
            if (source != null && str(source, "refusalFieldArgsJava") != null) {
                property.put("followsSourceArgsJava", source.get("refusalFieldArgsJava"));
                property.put("followsLabelArgsJava", labelArgsJava(property, catalog));
            }
        }
    }

    /**
     * The properties that follow others, as the JavaScript list a form reads to know which of them the
     * server decides on when what they follow changes (#9708, #9709), or an empty string when there is
     * none. The names are the generator's own identifiers; a date names the date it follows first.
     */
    private static String followedPropertiesJs(List<Map<String, Object>> properties) {
        return properties.stream()
                         .filter(property -> str(property, "followsKind") != null)
                         .map(ModelParameterProcessor::followedPropertyJs)
                         .collect(Collectors.joining(", ", "[", "]"));
    }

    private static String followedPropertyJs(Map<String, Object> property) {
        boolean date = "addDays".equals(str(property, "followsKind"));
        List<String> inputs = Stream.of("followsDate", "followsDaysRelation", "followsInput", "followsPathRelation")
                                    .map(attribute -> str(property, attribute))
                                    .filter(Objects::nonNull)
                                    .collect(Collectors.toList());
        if (date && str(property, "followsDaysRelation") == null) {
            inputs.add(str(property, "followsDaysProperty"));
        }
        return "{ name: '" + str(property, "name") + "', by: ['" + String.join("', '", inputs) + "']" + (date ? ", date: true" : "")
                + (truthy(property, "followsDerived") ? ", derived: true" : "") + " }";
    }

    /**
     * The to-one of the record a followed value is loaded through: its source expression is the bare
     * foreign key of the record, since a followed path has one hop.
     */
    private static String followsLoadSource(Map<String, Object> hop) {
        String expression = str(hop, "sourceExpression");
        return expression.substring(expression.indexOf('.') + 1);
    }

    /**
     * The records a following value is read from, in the order the repository has to read them: one
     * loaded through a to-one that itself follows a path comes after the record that path reads, so a
     * chain ({@code C: B.x}, {@code B: A.y}) is followed to its end in one pass however it is declared
     * (#9634).
     */
    private static List<Object> inFollowsOrder(List<Map<String, Object>> loads, List<Map<String, Object>> properties) {
        Map<String, Object> bySource = new LinkedHashMap<>();
        loads.forEach(load -> bySource.put(str(load, "source"), load));
        return inChainOrder(bySource.keySet(), followedBy(properties, "followsPathRelation")).stream()
                                                                                             .map(bySource::get)
                                                                                             .filter(Objects::nonNull)
                                                                                             .toList();
    }

    /**
     * The names of the following dates, a date that follows another following one after it (#9709).
     */
    private static List<String> followedDatesInOrder(List<Map<String, Object>> properties) {
        Map<String, String> dates = followedBy(properties, "followsDate");
        return inChainOrder(dates.keySet(), dates).stream()
                                                  .filter(dates::containsKey)
                                                  .toList();
    }

    /** What each following property follows, by the attribute that names it. */
    private static Map<String, String> followedBy(List<Map<String, Object>> properties, String attribute) {
        Map<String, String> followed = new LinkedHashMap<>();
        properties.stream()
                  .filter(property -> str(property, attribute) != null)
                  .forEach(property -> followed.put(str(property, "name"), str(property, attribute)));
        return followed;
    }

    /**
     * The names, each after the ones its chain of links leads back to; a circle ends where it closes.
     */
    private static Set<String> inChainOrder(Set<String> names, Map<String, String> links) {
        Set<String> ordered = new LinkedHashSet<>();
        for (String name : names) {
            Deque<String> chain = new ArrayDeque<>();
            for (String link = name; link != null && !chain.contains(link); link = links.get(link)) {
                chain.push(link);
            }
            ordered.addAll(chain);
        }
        return ordered;
    }

    /**
     * The generated class stem ({@code gen.<folder>.data.<perspective>.<Entity>}) of an entity a check
     * reaches, its owner model's generation folder when it is cross-model.
     *
     * @param coordinates the entity, perspective, crossModel and targetModel the intent generator emits
     * @param parameters the generation parameters
     * @return the fully qualified stem, to which {@code Entity} or {@code Repository} is appended
     */
    private static String generatedClass(Map<String, Object> coordinates, Map<String, Object> parameters) {
        String genFolder = truthy(coordinates, "crossModel") ? NamingHelper.sanitizeJavaIdentifier(str(coordinates, "targetModel"))
                : str(parameters, "javaGenFolderName");
        return "gen." + genFolder + ".data." + NamingHelper.sanitizeJavaIdentifier(str(coordinates, "perspective")) + "."
                + str(coordinates, "entity");
    }

    /**
     * Lifts the ordering declared on the entity's properties onto the entity itself.
     *
     * @param entity the entity
     */
    private static void resolveDataOrder(Map<String, Object> entity) {
        List<Map<String, Object>> ordered = new ArrayList<>();
        for (Map<String, Object> property : asMaps(entity.get("properties"))) {
            if (property.containsKey("dataOrderBy")) {
                ordered.add(property);
            }
        }
        if (ordered.isEmpty()) {
            return;
        }
        entity.put("dataOrderBy", ordered.get(0)
                                         .get("dataOrderBy"));
        List<String> names = new ArrayList<>(ordered.size());
        for (Map<String, Object> property : ordered) {
            names.add(str(property, "name"));
        }
        entity.put("dataOrderBySort", String.join(",", names));
    }

    /**
     * Derives {@code orderByHql}, the default row order of the generated list endpoint - the intent's
     * {@code orderBy:} (dirigible #7727), or, for a hand-modeled entity, the per-property
     * {@code dataOrderBy} the entity editor writes. Both say the same thing, so they resolve to one
     * clause: {@code e.Number asc, e.Date desc, e.Id asc}, the list and search queries append it
     * verbatim. The primary key ends it unless it is declared already (dirigible #9890): rows with
     * equal values would otherwise come in any order, and a page would not mean the same rows on every
     * call. An entity declaring neither leaves no clause, and the templates order its rows by the key.
     *
     * @param entity the entity
     */
    private static void resolveOrderBy(Map<String, Object> entity) {
        List<String> terms = new ArrayList<>();
        String declared = str(entity, "orderBy");
        if (declared != null && !declared.isBlank()) {
            for (String term : declared.split(",")) {
                String[] parts = term.trim()
                                     .split("\\s+");
                if (parts.length > 0 && !parts[0].isBlank()) {
                    terms.add("e." + parts[0] + " " + (parts.length > 1 && "desc".equalsIgnoreCase(parts[1]) ? "desc" : "asc"));
                }
            }
        } else {
            for (Map<String, Object> property : asMaps(entity.get("properties"))) {
                String direction = str(property, "dataOrderBy");
                if (direction != null && !direction.isBlank()) {
                    terms.add("e." + str(property, "name") + " " + ("DESC".equalsIgnoreCase(direction.trim()) ? "desc" : "asc"));
                }
            }
        }
        if (terms.isEmpty()) {
            return;
        }
        for (Map<String, Object> property : asMaps(entity.get("properties"))) {
            String key = "e." + str(property, "name") + " ";
            if (isTrue(property, "dataPrimaryKey") && terms.stream()
                                                           .noneMatch(term -> term.startsWith(key))) {
                terms.add(key + "asc");
            }
        }
        entity.put("orderByHql", String.join(", ", terms));
        // ...and the same order as a Criteria chain, for the scoped surfaces, which list through one.
        StringBuilder chain = new StringBuilder();
        for (String term : terms) {
            String property = term.substring("e.".length(), term.lastIndexOf(' '));
            chain.append(term.endsWith(" desc") ? ".orderByDesc(\"" : ".orderByAsc(\"")
                 .append(property)
                 .append("\")");
        }
        entity.put("orderByCriteria", chain.toString());
    }

    /**
     * The words a boolean property's value reads as wherever a generated view shows it (#8564): the
     * catalog key and the default-language word of each value, which the Harmonia templates pass to
     * {@code T()} - the property's own {@code labels:} ({@code t.<COLUMN>_TRUE} / {@code _FALSE}, the
     * authored word as the fallback) or, without them, the shared {@code defaults.yes} /
     * {@code defaults.no}. Set on a boolean property only, so a template tests
     * {@code $property.booleanTrueKey} to know it holds one.
     *
     * @param property the property, its {@code dataTypeTypescript} already derived
     */
    private static void resolveBooleanWords(Map<String, Object> property) {
        if (!"boolean".equals(property.get("dataTypeTypescript")) && !"CHECKBOX".equals(str(property, "widgetType"))) {
            return;
        }
        boolean own = ModelTranslations.hasBooleanLabels(property);
        String dataName = str(property, "dataName");
        property.put("booleanTrueKey", own ? "t." + dataName + ModelTranslations.BOOLEAN_TRUE_SUFFIX : "defaults.yes");
        property.put("booleanTrueTextJs", own ? JsLiterals.escape(str(property, "widgetLabelTrue")) : "Yes");
        property.put("booleanFalseKey", own ? "t." + dataName + ModelTranslations.BOOLEAN_FALSE_SUFFIX : "defaults.no");
        property.put("booleanFalseTextJs", own ? JsLiterals.escape(str(property, "widgetLabelFalse")) : "No");
    }

    /**
     * Derives one property's parameters.
     *
     * @param property the property
     * @param entity the owning entity
     * @param entities every entity in the model
     * @param parameters the generation parameters
     */
    private static void processProperty(Map<String, Object> property, Map<String, Object> entity, List<Map<String, Object>> entities,
            Map<String, Object> parameters) {
        // dataNotNull reads the original string, so it has to be derived before dataNullable is
        // replaced by its boolean.
        property.put("dataNotNull", "false".equals(property.get("dataNullable")));
        property.put("dataAutoIncrement", isTrue(property, "dataAutoIncrement"));
        property.put("dataNullable", "true".equals(property.get("dataNullable")));
        property.put("dataPrimaryKey", isTrue(property, "dataPrimaryKey"));
        property.put("dataUnique", isTrue(property, "dataUnique"));
        property.put("isRequiredProperty", isTrue(property, "isRequiredProperty"));
        property.put("isCalculatedProperty", isTrue(property, "isCalculatedProperty"));
        property.put("isReadOnlyProperty", isTrue(property, "isReadOnlyProperty"));
        property.put("widgetIsMajor", isTrue(property, "widgetIsMajor"));
        property.put("widgetLabel", strOr(property, "widgetLabel", NamingHelper.humanizeIdentifier(str(property, "name"))));
        // The authored label reaches the Harmonia templates inside single-quoted JS string literals
        // and Alpine T() call arguments - interpolated verbatim, an apostrophe in it ("Owner's copy")
        // closes the literal early and breaks the whole generated page (dirigible #7294, the #7207
        // class). Escaped once here, the same way widgetPatternJs is, so every template can write
        // '${property.widgetLabelJs}' instead of '${property.widgetLabel}' without re-deriving it.
        property.put("widgetLabelJs", JsLiterals.escape(str(property, "widgetLabel")));
        // The label describes the property in the generated entity's @Documentation when the model
        // gives it no description, and so in the schema of every operation that takes or answers it
        // (#9349) - a Java string literal there, escaped for the same reason as the description below.
        property.put("widgetLabelJavaLiteral", JavaLiterals.escape(str(property, "widgetLabel")));
        // The text an empty value reads as (#8605) prints inside single-quoted JS literals and T()
        // arguments, so it is escaped for the same reason as the label (an apostrophe in "Doesn't
        // expire" must not close the literal). Only when authored: a model without it is unchanged.
        if (truthy(property, "widgetEmptyText")) {
            property.put("widgetEmptyTextJs", JsLiterals.escape(str(property, "widgetEmptyText")));
        }
        // A picker rule naming its message's catalog key (#7611) gets the fully qualified key the
        // shared runtime's T() resolves - the namespace is this project and the catalog prefix this
        // model file's, neither of which the model itself may embed.
        String pickable = str(property, "widgetPickable");
        if (pickable != null && pickable.contains("\"messageKey\"")) {
            Map<String, Object> rule = ModelJson.parseObject(pickable);
            if (rule.get("messageKey") instanceof String messageKey) {
                rule.put("messageCatalogKey",
                        ModelTranslations.catalogKey(parameters, ModelTranslations.CHECKS_CATALOG + "." + messageKey));
                property.put("widgetPickable", JavaScriptJson.compact(rule));
            }
        }
        // The authored description is the property's @Documentation argument in the generated entity -
        // a Java string literal, so a quote in it ({@code Customer's "trade" name}) would end that
        // literal and fail the compile of the whole generated module (#7295). The form's help line binds
        // it through T() with its catalog entry `t.<COLUMN>_description` (#9495), so there the default
        // text sits inside an attribute's JS string.
        String description = str(property, "description");
        if (description != null) {
            property.put("descriptionJavaLiteral", JavaLiterals.escape(description));
            if (!description.isBlank()) {
                property.put("descriptionJs", JsLiterals.attributeSafe(description));
            }
        }
        // The series a document number is allocated from: authored free text ("Sales Invoice"), written
        // into the allocator call as a literal by both the repository and the numbering delegate.
        String numberSeries = str(property, "numberSeries");
        if (numberSeries != null) {
            property.put("numberSeriesJavaLiteral", JavaLiterals.escape(numberSeries));
        }
        // The partition the number is drawn in (#9322): one expression over the entity's relation values
        // and the columns where the partition's numbers are already stored, for the repository's draw.
        String numberPartition = NumberPartitions.expression("entity", str(property, "numberPer"), null);
        if (numberPartition != null) {
            property.put("numberPartitionJava", numberPartition);
            String columns = NumberPartitions.columnLiterals(str(property, "numberPartitionColumns"));
            if (columns != null) {
                property.put("numberPartitionColumnsJava", columns);
            }
        }

        String name = str(property, "name");
        if ("ProcessId".equals(name)) {
            entity.put("hasProcess", Boolean.TRUE);
        }
        // Bookkeeping with nothing to say to a reader stays out of every generated form, list and
        // details block: the per-process stamps (ProcessIds, kept by name so a model written before the
        // flag existed still hides them) and whatever the model flags itself, such as the displaced
        // status a capacity roll-up remembers.
        property.put("isHiddenProperty", isTrue(property, "isHiddenProperty") || "ProcessIds".equals(name));
        property.put("widgetDropdownUrl", "");
        property.put("widgetDropdownControllerUrl", "");

        ModelDataTypes.DataType dataType = ModelDataTypes.parse(str(property, "dataType"));
        property.put("dataTypeJava", dataType.java());
        property.put("dataTypeTypescript", dataType.typescript());
        property.put("dataTypeJavaClass", ModelDataTypes.resolveJavaClass(dataType.javaClass(), str(property, "auditType")));
        resolveBooleanWords(property);

        if (Boolean.TRUE.equals(property.get("dataPrimaryKey"))) {
            if (!(entity.get("primaryKeys") instanceof List)) {
                entity.put("primaryKeys", new ArrayList<>());
            }
            List<Object> primaryKeys = ModelValues.asList(entity.get("primaryKeys"));
            primaryKeys.add(name);
            List<String> asStrings = new ArrayList<>(primaryKeys.size());
            for (Object key : primaryKeys) {
                asStrings.add(String.valueOf(key));
            }
            entity.put("primaryKeysString", String.join(", ", asStrings));
        }
        if ("COMPOSITION".equals(str(property, "relationshipType")) && "1_n".equals(str(property, "relationshipCardinality"))) {
            entity.put("masterEntity", property.get("relationshipEntityName"));
            entity.put("masterEntityId", name);
            // The master filter of the generated list is declared with the FK's own Java class, so
            // the controller invoker refuses a non-numeric value with a 400 (dirigible #8237).
            entity.put("masterEntityIdJavaClass", property.get("dataTypeJavaClass"));
            property.put("widgetIsMajor", Boolean.FALSE);
        }

        resolveDefaultValueLiterals(property, entity);

        resolveWidgetLengths(property, entity, dataType);
        // After the widget flags: the seed is emitted in the shape the draft holds, and a numeric
        // column is what decides between a real number and a string.
        resolveDefaultValueJsLiteral(property);
        property.put("inputRule", strOr(property, "widgetPattern", ""));
        collectMasterProperties(property, entity);
        collectReferencedProjections(property, entity, entities);
        resolveDropdown(property, entity, parameters);
        resolveMultiselect(property, entity, entities, parameters);
    }

    /**
     * Derives the authored default as the literals the generated artefacts write it into.
     *
     * <p>
     * The value is a piece of authored text that ends up inside a Java string literal (the repository
     * assigning the default) and inside a JSON string (the {@code .schema} declaring the column
     * DEFAULT). Interpolated verbatim by a template, a value carrying a quote or a backslash ended the
     * literal it was being written into and took the whole artefact with it - a failed compile of the
     * generated module (#7154), an unparseable schema for which the synchronizer then created no table
     * at all (#7206). Resolving the literals here keeps the worst case at one mis-valued field.
     *
     * <p>
     * The JSON literal is the value as authored, because the schema's DEFAULT reaches the DDL verbatim
     * by design - a malformed default is the author's broken SQL, and only escaped so that it cannot
     * break anything but its own column. The Java expression is of the property's own type and exists
     * only where a literal can stand in for the default at all.
     *
     * <p>
     * A key with no value is left absent rather than null: a template reads the key's presence as "this
     * property has a default".
     *
     * @param property the property
     * @param entity the owning entity, to name the property in a refusal
     */
    private static void resolveDefaultValueLiterals(Map<String, Object> property, Map<String, Object> entity) {
        String defaultValue = str(property, "dataDefaultValue");
        if (defaultValue == null || defaultValue.isEmpty()) {
            return;
        }
        String nowShape = nowDefaultShape(property, defaultValue);
        if (nowShape != null) {
            // `defaultValue: now` (#7603) is the moment of the create, in the field's own shape - filled
            // by the repository on save (and by the generated form on open), never handed to the column:
            // a DEFAULT of `now` is not SQL, and no database DEFAULT produces the month or week shape.
            property.put("dataDefaultNowShape", nowShape);
            property.put("dataDefaultValueJavaLiteral", JavaExpressions.expression(Map.of("kind", "now", "shape", nowShape)));
            return;
        }
        property.put("dataDefaultValueJsonLiteral", JsonLiterals.stringLiteral(defaultValue));

        // The generated key is the database's to assign, so its default is never applied in Java - the
        // schema, which only declares what was authored, keeps carrying it.
        if (Boolean.TRUE.equals(property.get("dataPrimaryKey")) || Boolean.TRUE.equals(property.get("dataAutoIncrement"))) {
            return;
        }
        String expression = JavaLiterals.defaultValueExpression(str(property, "dataTypeJavaClass"), defaultValue,
                str(entity, "name") + "." + str(property, "name"));
        if (expression != null) {
            property.put("dataDefaultValueJavaLiteral", expression);
        }
    }

    /**
     * The shape a {@code now} default is the current moment in - {@code date}, {@code timestamp},
     * {@code month} or {@code week}, the set {@code JavaExpressions} and the shell's
     * {@code App.utils.todayAs} render - or null when the default is not the token, or the property
     * holds no moment, in which case it stays an ordinary literal. A month and a week are stored as
     * text, so their widget tells them apart from a string column.
     *
     * @param property the property
     * @param defaultValue its authored default
     * @return the shape, or null
     */
    private static String nowDefaultShape(Map<String, Object> property, String defaultValue) {
        if (!"now".equals(defaultValue.trim())) {
            return null;
        }
        String widget = strOr(property, "widgetType", "");
        if ("MONTH".equals(widget)) {
            return "month";
        }
        if ("WEEK".equals(widget)) {
            return "week";
        }
        return switch (strOr(property, "dataType", "").toUpperCase(Locale.ROOT)) {
            case "DATE" -> "date";
            case "DATETIME", "TIMESTAMP", "TIMESTAMP WITH TIME ZONE" -> "timestamp";
            default -> null;
        };
    }

    /**
     * Derives the authored default as the JavaScript value the item dialog seeds a new line with.
     *
     * <p>
     * The column already carries this value as a DB DEFAULT and the repository applies it on create
     * (#7104); seeding the dialog is what makes it visible and editable before the row is posted. The
     * seed is resolved here rather than assembled in the template, so an authored value carrying an
     * apostrophe or a backslash is escaped instead of ending the literal it is written into and making
     * the whole generated register a syntax error - which fails the page, not the one field (#7207).
     *
     * <p>
     * A key with no expression is left absent rather than null: a template reads the key's presence as
     * "this property has a default to seed".
     *
     * @param property the property
     */
    private static void resolveDefaultValueJsLiteral(Map<String, Object> property) {
        if (property.get("dataDefaultNowShape") != null) {
            return; // today is computed by the page when the form or the line dialog opens
        }
        String expression = JsLiterals.defaultValueExpression(str(property, "widgetType"),
                Boolean.TRUE.equals(property.get("isNumberType")), str(property, "dataDefaultValue"));
        if (expression != null) {
            property.put("dataDefaultValueJsLiteral", expression);
        }
    }

    /**
     * Derives the length bounds and the numeric / date widget flags from the property's type.
     *
     * @param property the property
     * @param entity the owning entity
     * @param dataType the resolved type
     */
    private static void resolveWidgetLengths(Map<String, Object> property, Map<String, Object> entity, ModelDataTypes.DataType dataType) {
        switch (dataType.typescript()) {
            case "string" -> {
                // A minimum length is not expressible in the model, so it is always zero.
                putNumber(property, "minLength", 0);
                double widgetLength = parseIntLenient(property.get("widgetLength"));
                double dataLength = parseIntLenient(property.get("dataLength"));
                putNumber(property, "maxLength", dataLength > widgetLength ? widgetLength : dataLength);
            }
            case "Date" -> {
                property.put("isDateType", Boolean.TRUE);
                entity.put("hasDates", Boolean.TRUE);
            }
            case "number" -> {
                // Every numeric value is right-aligned in tables; a float is additionally rendered
                // through its display pattern.
                property.put("isNumberType", Boolean.TRUE);
                String sqlType = strOr(property, "dataType", "").toUpperCase(Locale.ROOT);
                if ("DECIMAL".equals(sqlType) || "DOUBLE".equals(sqlType) || "FLOAT".equals(sqlType) || "REAL".equals(sqlType)) {
                    property.put("isFloatType", Boolean.TRUE);
                    property.put("formatPattern", floatPattern(property));
                    entity.put("hasFloats", Boolean.TRUE);
                }
            }
            default -> {
                // no length or numeric handling for the remaining types
            }
        }
    }

    /**
     * Collects the properties a master layout renders in its object header - the first major
     * non-identity property becomes the title, the rest the subtitle list.
     *
     * @param property the property
     * @param entity the owning entity
     */
    private static void collectMasterProperties(Map<String, Object> property, Map<String, Object> entity) {
        String layoutType = str(entity, "layoutType");
        if (!("MANAGE_MASTER".equals(layoutType) || "LIST_MASTER".equals(layoutType))
                || !Boolean.TRUE.equals(property.get("widgetIsMajor"))) {
            return;
        }
        Map<String, Object> masterProperties = asMap(entity.get("masterProperties"));
        if (masterProperties == null) {
            masterProperties = new LinkedHashMap<>();
            masterProperties.put("title", null);
            masterProperties.put("properties", new ArrayList<>());
            entity.put("masterProperties", masterProperties);
        }
        if (Boolean.TRUE.equals(property.get("dataAutoIncrement"))) {
            return;
        }
        if (masterProperties.get("title") == null) {
            masterProperties.put("title", property);
        } else {
            ModelValues.asList(masterProperties.get("properties"))
                       .add(property);
        }
    }

    /**
     * Records every projection this property points at, so the dropdown and the "add new" link can
     * address the owning project instead of this one.
     *
     * @param property the property
     * @param entity the owning entity
     * @param entities every entity in the model
     */
    private static void collectReferencedProjections(Map<String, Object> property, Map<String, Object> entity,
            List<Map<String, Object>> entities) {
        String relationshipEntityName = str(property, "relationshipEntityName");
        for (Map<String, Object> candidate : entities) {
            if (relationshipEntityName == null || !relationshipEntityName.equals(str(candidate, "name"))) {
                continue;
            }
            String referencedModel = str(candidate, "projectionReferencedModel");
            ProjectionOwner owner = referencedModel == null ? null : ProjectionOwner.of(referencedModel);
            if (owner == null) {
                continue;
            }
            Map<String, Object> projection = new LinkedHashMap<>();
            projection.put("name", candidate.get("name"));
            projection.put("project", owner.project());
            projection.put("genFolderName", owner.genFolderName());
            ModelValues.asList(entity.get("referencedProjections"))
                       .add(projection);
        }
    }

    /**
     * Builds the lookup URLs and the identity metadata for a relation rendered as a dropdown. A
     * document status is a dropdown-backed foreign key too - it renders as a pill, but it still needs
     * the lookup to resolve the identifier to the status name.
     *
     * @param property the property
     * @param entity the owning entity
     * @param parameters the generation parameters
     */
    private static void resolveDropdown(Map<String, Object> property, Map<String, Object> entity, Map<String, Object> parameters) {
        String widgetType = str(property, "widgetType");
        if (!("DROPDOWN".equals(widgetType) || "DOCUMENT_STATUS".equals(widgetType))) {
            return;
        }
        entity.put("hasDropdowns", Boolean.TRUE);

        String targetProject = str(parameters, "projectName");
        String targetGenFolder = str(parameters, "genFolderName");
        String relationshipEntityName = str(property, "relationshipEntityName");
        for (Map<String, Object> projection : asMaps(entity.get("referencedProjections"))) {
            if (relationshipEntityName != null && relationshipEntityName.equals(str(projection, "name"))) {
                targetProject = str(projection, "project");
                targetGenFolder = str(projection, "genFolderName");
                break;
            }
        }

        if (!truthy(parameters, "javaRuntime")) {
            String perspective = str(property, "relationshipEntityPerspectiveName");
            property.put("widgetDropdownUrl", "/services/ts/" + targetProject + "/gen/" + targetGenFolder + "/api/" + perspective + "/"
                    + relationshipEntityName + "Service.ts");
            property.put("widgetDropdownControllerUrl", "/services/ts/" + targetProject + "/gen/" + targetGenFolder + "/api/" + perspective
                    + "/" + relationshipEntityName + "Controller.ts");
            return;
        }

        String javaGen = NamingHelper.sanitizeJavaIdentifier(targetGenFolder);
        String javaPerspective = NamingHelper.sanitizeJavaIdentifier(str(property, "relationshipEntityPerspectiveName"));
        String javaUrl = "/services/java/" + targetProject + "/gen/" + javaGen + "/api/" + javaPerspective + "/" + relationshipEntityName
                + "Controller";
        property.put("widgetDropdownUrl", javaUrl);
        property.put("widgetDropdownControllerUrl", javaUrl);
        String dataPackage = "gen." + javaGen + ".data." + javaPerspective + ".";

        // leafOnly: the generated validation counts the referenced node's children through the
        // target's own repository - client Java compiles registry-wide, so a cross-model import
        // resolves like any hand-written one.
        if (truthy(property, "widgetLeafOnly") && truthy(property, "widgetHierarchyProperty")) {
            property.put("leafOnlyRepositoryClass", dataPackage + relationshipEntityName + "Repository");
            entity.put("hasReferenceValidations", Boolean.TRUE);
        }
        property.put("targetRepositoryClass", dataPackage + relationshipEntityName + "Repository");
        // The target's generated entity class - the package its repository is resolved into, the owner
        // model's for a cross-model target - is the identity both directions of a reference agree on.
        // A write names it to check the referenced record exists (#8100), and a delete rule (#7547) is
        // keyed by it: the target's repository cannot know which entities reference it - another model
        // may - so this entity's repository contributes the rule the target's delete applies. `keep`
        // (#7634) is held to neither: the reference outlives its target by declaration, and the
        // reversal that posts a deleted source's storno creates a row naming a record already gone.
        if (relationshipEntityName != null && !"keep".equals(String.valueOf(property.get("whenTargetDeleted")))) {
            property.put("targetEntityClass", dataPackage + relationshipEntityName + "Entity");
            entity.put("hasReferenceChecks", Boolean.TRUE);
            if (truthy(property, "whenTargetDeleted")) {
                entity.put("hasTargetDeleteRules", Boolean.TRUE);
            }
        }
        if (truthy(property, "relationshipPersonal") && truthy(property, "relationshipIdentityProperty")) {
            entity.put("personalProperty", property.get("name"));
            entity.put("personalFkJavaClass", property.get("dataTypeJavaClass"));
            entity.put("personalIdentityProperty", property.get("relationshipIdentityProperty"));
            entity.put("personalIdentityLabel",
                    strOr(property, "relationshipIdentityLabel", str(property, "relationshipIdentityProperty")));
            entity.put("personalIdentityEntityClass", dataPackage + relationshipEntityName + "Entity");
            entity.put("personalIdentityRepositoryClass", dataPackage + relationshipEntityName + "Repository");
            entity.put("personalReadOnly", truthy(property, "relationshipPersonalReadOnly"));
        }
        // The standard surface's owner (intent `owner: true`, #8499): the power controller narrows its
        // list, count and search to this FK on ?mine=true, resolving the caller as the personal surface
        // does.
        if (truthy(property, "relationshipOwner") && truthy(property, "relationshipIdentityProperty")) {
            entity.put("ownerProperty", property.get("name"));
            entity.put("ownerFkJavaClass", property.get("dataTypeJavaClass"));
            entity.put("ownerIdentityProperty", property.get("relationshipIdentityProperty"));
            entity.put("ownerIdentityRepositoryClass", dataPackage + relationshipEntityName + "Repository");
        }
        if (truthy(property, "relationshipPartner") && truthy(property, "relationshipPartnerIdentityProperty")) {
            entity.put("partnerProperty", property.get("name"));
            entity.put("partnerFkJavaClass", property.get("dataTypeJavaClass"));
            entity.put("partnerIdentityProperty", property.get("relationshipPartnerIdentityProperty"));
            entity.put("partnerIdentityLabel",
                    strOr(property, "relationshipPartnerIdentityLabel", str(property, "relationshipPartnerIdentityProperty")));
            entity.put("partnerIdentityEntityClass", dataPackage + relationshipEntityName + "Entity");
            entity.put("partnerIdentityRepositoryClass", dataPackage + relationshipEntityName + "Repository");
        }
        // The target's own application, for the "add new" dialog. Its web assets live under the raw
        // folder name while the controllers live under the sanitized one, so this must be built from
        // the raw folder rather than by rewriting the controller URL.
        property.put("widgetDropdownAppUrl", "/services/web/" + targetProject + "/gen/" + targetGenFolder + "/index.html");
    }

    /**
     * Builds the option-source lookup URLs for a MULTISELECT property - a plain value column holding a
     * subset of a lookup entity's keys, whose widget offers that entity's rows. Deliberately a sibling
     * of {@link #resolveDropdown}, never a widened gate: a multiselect is not a relation, so none of
     * the relation-only concerns there (projections, personal/partner identity, the add-new dialog, the
     * target repository) apply, and the two differ on exactly the inputs the whole method keys on -
     * where the target's name and its perspective come from.
     *
     * <p>
     * An unresolvable options entity FAILS the generation rather than degrading: the widget's view
     * block is gated on the widget type while its option loading is gated on the owning entity carrying
     * any option source at all, so a target that resolves to nothing used to emit a Refresh button
     * calling a {@code loadOptions()} that was never generated - a dead widget with nothing anywhere to
     * say why (dirigible #6896).
     *
     * @param property the property
     * @param entity the owning entity
     * @param entities every entity in the model
     * @param parameters the generation parameters
     */
    private static void resolveMultiselect(Map<String, Object> property, Map<String, Object> entity, List<Map<String, Object>> entities,
            Map<String, Object> parameters) {
        if (!"MULTISELECT".equals(str(property, "widgetType"))) {
            return;
        }
        String owner = str(entity, "name") + "." + str(property, "name");
        String optionsEntity = str(property, "widgetOptionsEntityName");
        if (optionsEntity == null || optionsEntity.isEmpty()) {
            throw new IllegalArgumentException("Property [" + owner + "] is a multi-select but names no options entity"
                    + " - it must name the lookup entity whose rows it offers.");
        }
        String perspective = multiselectPerspective(findEntity(entities, optionsEntity));
        if (perspective == null) {
            throw new IllegalArgumentException("Property [" + owner + "] is a multi-select over [" + optionsEntity
                    + "], which is not an entity of this model that publishes a controller - its options could never load.");
        }
        entity.put("hasDropdowns", Boolean.TRUE);
        String targetProject = str(parameters, "projectName");
        String targetGenFolder = str(parameters, "genFolderName");
        if (!truthy(parameters, "javaRuntime")) {
            property.put("widgetDropdownUrl", "/services/ts/" + targetProject + "/gen/" + targetGenFolder + "/api/" + perspective + "/"
                    + optionsEntity + "Service.ts");
            property.put("widgetDropdownControllerUrl", "/services/ts/" + targetProject + "/gen/" + targetGenFolder + "/api/" + perspective
                    + "/" + optionsEntity + "Controller.ts");
            return;
        }
        String javaGen = NamingHelper.sanitizeJavaIdentifier(targetGenFolder);
        String javaPerspective = NamingHelper.sanitizeJavaIdentifier(perspective);
        String javaUrl =
                "/services/java/" + targetProject + "/gen/" + javaGen + "/api/" + javaPerspective + "/" + optionsEntity + "Controller";
        property.put("widgetDropdownUrl", javaUrl);
        property.put("widgetDropdownControllerUrl", javaUrl);
    }

    /**
     * The perspective a multi-select's options controller publishes under, or {@code null} when the
     * target cannot serve options at all - unknown to this model, or an entity with no perspective of
     * its own (a projection). The SETTING rewrite happens in ModelGenerator at render time - AFTER this
     * processor - so a settings target's raw perspectiveName would bake a URL the target never
     * publishes under.
     *
     * @param target the options entity, or null when it resolved to none
     * @return the perspective, or null
     */
    private static String multiselectPerspective(Map<String, Object> target) {
        if (target == null) {
            return null;
        }
        String perspective = "SETTING".equals(str(target, "type")) ? "Settings" : str(target, "perspectiveName");
        return perspective == null || perspective.isEmpty() ? null : perspective;
    }

    /**
     * Propagates a composition master's immutability to its direct children, so that the REST surface
     * forbids what the generated UI already withholds.
     *
     * <p>
     * A child declares no immutability of its own - the lock belongs to the document - yet its writes
     * synchronously recompute the master's aggregate columns. Without this, creating, editing or
     * deleting a line of a locked document succeeded over REST and silently rewrote the very totals the
     * lock protects, after the number was stamped, the snapshot taken and the ledger posted.
     *
     * <p>
     * Only the direct child is covered, which is the shape that writes through to the master. Engine
     * writers stay exempt by construction: they go through the repository rather than the controller,
     * exactly as the master's own guard already assumes. A child that declares
     * {@code locksWithMaster: false} keeps its user writes - the deliberately post-lock collection,
     * such as the payments settling an issued invoice.
     *
     * @param entities every entity in the model
     * @param parameters the generation parameters
     */
    /**
     * Joins the two halves of date-based immutability (intent {@code immutableInPeriod:}) into the one
     * map the controller templates read.
     *
     * <p>
     * The guarded entity carries which register locks it and which of its own dates decides the window;
     * the register carries its bounds, its status property and the seed ids that mean closed. Only this
     * pass knows both, plus the generated package each entity lands in - the same reason a master's
     * inherited lock is resolved here rather than emitted whole.
     *
     * @param entities every entity in the model
     * @param parameters the generation parameters
     */
    /**
     * Renders what a capacity guard needs beyond its coordinates (issue #7542): the row filter, as the
     * {@code Criteria} chain the re-sum appends and the Java test the row being written has to pass,
     * and the refusal - the authored message as a catalog entry whose figures are ordinary
     * placeholders, or, with no message, the shared {@code capacityExceeded} naming the record holding
     * the capacity (#8775).
     *
     * <p>
     * The filter is applied TWICE, and that is the whole point of rendering both halves from the one
     * declaration: the sum re-read from the store must exclude the rows the author retired, and so must
     * the amount of the row in hand - otherwise cancelling an allocation would be refused by the very
     * ceiling the cancellation frees. The guard is skipped outright when the incoming row does not
     * count, since a row outside the filter changes no sum there is anything to refuse.
     *
     * <p>
     * It is done here rather than in the model generator because the comparison has to be written in
     * the property's own Java shape, and this is the pass that has resolved it - a boxed
     * {@code Objects.equals} against a bare literal is the {@code #7237} class of guard that reads as
     * authored and is never true.
     *
     * @param entities the entities
     * @param parameters the generation parameters
     */
    private static void resolveRollupGuards(List<Map<String, Object>> entities, Map<String, Object> parameters) {
        String catalog = ModelTranslations.catalog(parameters);
        for (Map<String, Object> entity : entities) {
            for (Map<String, Object> guard : asMaps(entity.get("rollupGuards"))) {
                List<Map<String, Object>> filter = asMaps(guard.get("filter"));
                if (!filter.isEmpty()) {
                    guard.put("filterChain", JavaLiterals.criteriaChain(filter));
                    guard.put("incomingMatch", incomingRowMatch(entity, filter));
                }
                String messageKey = ModelTranslations.rollupGuardMessageKey(entity, guard);
                if (messageKey != null) {
                    guard.put("messageArgsJava", messageArgsJava(parameters, messageKey, str(guard, "message")));
                }
                Map<String, Object> parent = findEntity(entities, str(guard, "parentEntity"));
                guard.put("parentLabelJava",
                        parent == null || truthy(guard, "parentGenFolder") ? foreignRefusalLabelJava(str(guard, "parentEntity"))
                                : refusalLabelJava(parent, catalog));
                if (truthy(guard, "guardStatusProperty")) {
                    // The targeted write path has to run the gated guards too - a workflow setter is how
                    // a document reaches the gate status - and Velocity cannot ask a list whether any of
                    // its entries carries a key, so the answer is computed once here.
                    entity.put("hasGatedRollupGuards", "true");
                }
            }
        }
    }

    /**
     * The row being written, tested against the roll-up's filter in Java - the clauses ANDed, each in
     * the shape its own property carries.
     *
     * @param entity the child entity
     * @param filter the filter clauses
     * @return the Java boolean expression
     */
    private static String incomingRowMatch(Map<String, Object> entity, List<Map<String, Object>> filter) {
        StringBuilder match = new StringBuilder();
        for (Map<String, Object> clause : filter) {
            String property = str(clause, "property");
            String operator = str(clause, "op");
            String value = JavaLiterals.valueExpression(clause.get("value"));
            if (property == null || value == null) {
                continue;
            }
            Map<String, Object> declared = findProperty(entity, property);
            String javaClass = declared == null ? null : str(declared, "dataTypeJavaClass");
            String read = "entity." + property;
            boolean ne = "ne".equals(operator);
            String test;
            if ("null".equals(value)) {
                // A presence test (#7984), whatever the property's shape - the query renders it as
                // `is null` / `is not null`, and the by-value form below has no null literal.
                test = "(" + read + (ne ? " != null)" : " == null)");
            } else if ("Boolean".equals(javaClass) || "String".equals(javaClass)) {
                test = (ne ? "!" : "") + "java.util.Objects.equals(" + read + ", " + value + ")";
            } else {
                // A number is compared BY VALUE: the literal's own width says nothing about the
                // column's, and a boxed equality across two of them is silently never true.
                test = (ne ? "!" : "") + "(" + read + " != null && " + read + ".longValue() == " + value + "L)";
            }
            if (match.length() > 0) {
                match.append(" && ");
            }
            match.append(test);
        }
        return match.toString();
    }

    private static void resolvePeriodLock(List<Map<String, Object>> entities, Map<String, Object> parameters) {
        String catalog = ModelTranslations.catalog(parameters);
        for (Map<String, Object> entity : entities) {
            String foreignModel = str(entity, "periodLockModel");
            if (foreignModel != null && !foreignModel.isEmpty()) {
                resolveForeignPeriodLock(entity, foreignModel);
                continue;
            }
            Map<String, Object> register = findEntity(entities, str(entity, "periodLockEntity"));
            String dateProperty = str(entity, "periodLockDateProperty");
            if (register == null || dateProperty == null || dateProperty.isEmpty()) {
                continue;
            }
            Map<String, Object> date = findProperty(entity, dateProperty);
            String registerPerspective = NamingHelper.sanitizeJavaIdentifier(str(register, "perspectiveName"));
            String registerPackage = "gen." + str(parameters, "javaGenFolderName") + ".data." + registerPerspective + ".";
            Map<String, Object> periodLock = new LinkedHashMap<>();
            periodLock.put("dateProperty", dateProperty);
            periodLock.put("dateJavaClass", date == null ? "java.time.LocalDate" : str(date, "dataTypeJavaClass"));
            periodLock.put("entity", register.get("name"));
            periodLock.put("entityClass", registerPackage + str(register, "name") + "Entity");
            periodLock.put("repositoryClass", registerPackage + str(register, "name") + "Repository");
            // The covering periods are share-locked by a write judged against them (#9884).
            periodLock.put("keyProperty", primaryKeyName(register));
            periodLock.put("startProperty", str(register, "periodStartProperty"));
            periodLock.put("endProperty", str(register, "periodEndProperty"));
            periodLock.put("statusProperty", str(register, "periodStatusProperty"));
            periodLock.put("closedValues", str(register, "periodClosedValues"));
            periodLock.put("labelJava", refusalLabelJava(register, catalog));
            entity.put("periodLock", periodLock);
        }
    }

    /**
     * A lock by the period register of ANOTHER model (intent {@code immutableInPeriod.model}, #8687).
     * Nothing of the register is known here - its owner uses this model and is generated after it - so
     * the lock carries only what the runtime question needs: the owner's generated folder (the key the
     * register's repository answers to as a {@code PeriodRegister}) and the register's name. The
     * templates ask {@code PeriodRegisters.isClosed} instead of querying a repository of their own.
     *
     * @param entity the locked entity
     * @param foreignModel the model owning the register, as authored
     */
    private static void resolveForeignPeriodLock(Map<String, Object> entity, String foreignModel) {
        String register = str(entity, "periodLockEntity");
        String dateProperty = str(entity, "periodLockDateProperty");
        if (register == null || register.isEmpty() || dateProperty == null || dateProperty.isEmpty()) {
            return;
        }
        Map<String, Object> date = findProperty(entity, dateProperty);
        Map<String, Object> periodLock = new LinkedHashMap<>();
        periodLock.put("dateProperty", dateProperty);
        periodLock.put("dateJavaClass", date == null ? "java.time.LocalDate" : str(date, "dataTypeJavaClass"));
        periodLock.put("entity", register);
        periodLock.put("foreignModel", NamingHelper.sanitizeJavaIdentifier(foreignModel));
        periodLock.put("labelJava", foreignRefusalLabelJava(register));
        entity.put("periodLock", periodLock);
    }

    /**
     * Resolves the lock a composition child inherits from its masters. A master's lock reaches down the
     * WHOLE composition chain, not one hop (#7550): a payslip line is as frozen as its payslip while
     * the payroll run above both is posted, even though the payslip declares no lock of its own. So the
     * child carries its direct master as {@code masterLock} (with that master's own lock, which may be
     * none) plus {@code masterLock.ancestors}: every further master up to the farthest one that locks,
     * each with the FK leading to it from the level below and its own lock. The climb stops at a master
     * declaring {@code locksWithMaster: false} - it outlives the lock above it, and so does everything
     * below it.
     *
     * @param entities every entity in the model
     * @param parameters the generation parameters
     */
    private static void inheritMasterLock(List<Map<String, Object>> entities, Map<String, Object> parameters) {
        for (Map<String, Object> entity : entities) {
            if ("false".equals(str(entity, "locksWithMaster"))) {
                continue;
            }
            Map<String, Object> parentFk = findCompositionProperty(entity);
            if (parentFk == null) {
                continue;
            }
            Map<String, Object> parent = findEntity(entities, str(parentFk, "relationshipEntityName"));
            if (parent == null) {
                continue;
            }
            List<Map<String, Object>> ancestors = lockingAncestors(entities, entity, parent, parameters);
            if (!locks(parent) && ancestors.isEmpty()) {
                continue;
            }
            Map<String, Object> masterLock = lockLevel(parentFk, parent, parameters);
            masterLock.put("ancestors", ancestors);
            entity.put("masterLock", masterLock);
        }
    }

    /**
     * The masters above {@code parent}, nearest first, up to the farthest one that locks - the
     * intermediate ones are kept, being the hops a write walks to reach it. Empty when nothing above
     * {@code parent} locks.
     */
    private static List<Map<String, Object>> lockingAncestors(List<Map<String, Object>> entities, Map<String, Object> entity,
            Map<String, Object> parent, Map<String, Object> parameters) {
        List<Map<String, Object>> chain = new ArrayList<>();
        int lockingDepth = 0;
        Set<String> visited = new HashSet<>(List.of(str(entity, "name"), str(parent, "name")));
        Map<String, Object> level = parent;
        while (!"false".equals(str(level, "locksWithMaster"))) {
            Map<String, Object> fk = findCompositionProperty(level);
            Map<String, Object> master = fk == null ? null : findEntity(entities, str(fk, "relationshipEntityName"));
            if (master == null || !visited.add(str(master, "name"))) {
                break;
            }
            chain.add(lockLevel(fk, master, parameters));
            if (locks(master)) {
                lockingDepth = chain.size();
            }
            level = master;
        }
        return new ArrayList<>(chain.subList(0, lockingDepth));
    }

    /**
     * One level of an inherited lock: the master reached through {@code fk}, where its generated entity
     * and repository live, and the master's own lock - append-only, a status scope, a period.
     */
    private static Map<String, Object> lockLevel(Map<String, Object> fk, Map<String, Object> master, Map<String, Object> parameters) {
        String perspective = NamingHelper.sanitizeJavaIdentifier(str(fk, "relationshipEntityPerspectiveName"));
        String masterPackage = "gen." + str(parameters, "javaGenFolderName") + ".data." + perspective + ".";
        Map<String, Object> level = new LinkedHashMap<>();
        level.put("fkProperty", fk.get("name"));
        level.put("fkJavaClass", fk.get("dataTypeJavaClass"));
        level.put("entity", master.get("name"));
        level.put("entityClass", masterPackage + str(master, "name") + "Entity");
        level.put("repositoryClass", masterPackage + str(master, "name") + "Repository");
        level.put("labelJava", refusalLabelJava(master, ModelTranslations.catalog(parameters)));
        level.put("always", truthy(master, "immutableAlways"));
        level.put("statusProperty", str(master, "immutableStatusProperty"));
        level.put("statusValues", str(master, "immutableStatusValues"));
        if (master.get("periodLock") != null) {
            level.put("period", master.get("periodLock"));
        }
        return level;
    }

    /**
     * Flags an entity whose own delete meets a refusal - its lock, or a {@code checks: forbidWhen} over
     * the delete - so its generated repository carries {@code requireDeleteAllowed} and a cascade that
     * deletes its rows asks that first (#8114). The flag covers exactly the refusals the method holds.
     */
    private static void markDeleteRefusals(List<Map<String, Object>> entities) {
        for (Map<String, Object> entity : entities) {
            if (locks(entity) || !asMaps(entity.get("deleteChecks")).isEmpty()) {
                entity.put("hasDeleteRefusals", Boolean.TRUE);
            }
        }
    }

    /** Whether the entity declares a lock of its own: append-only, a status scope or a period. */
    private static boolean locks(Map<String, Object> entity) {
        String statusProperty = str(entity, "immutableStatusProperty");
        return truthy(entity, "immutableAlways") || (statusProperty != null && !statusProperty.isEmpty())
                || entity.get("periodLock") != null;
    }

    /**
     * Resolves the cross-model parents of each junction's refusing {@code checks: agree} (#7701) into
     * the {@code targetAgreementRules} its generated repository contributes as a
     * {@code TargetAgreementRule}: keyed by the parent's generated entity class - what the parent's
     * repository names itself by when it asks - next to the junction's foreign key, the parent's
     * relied-on property and the check's refusal - its catalog key in this model and its message, the
     * same entry the junction's own write is refused with (#9359). The entity class is the twin of the
     * repository the dropdown resolution already placed on the foreign key, so a parent owned by
     * another model resolves into that model's package. A foreign key that resolved no repository is
     * dropped rather than emitted as a broken reference.
     *
     * @param entities every entity in the model
     * @param parameters the generation parameters
     */
    private static void resolveTargetAgreementRules(List<Map<String, Object>> entities, Map<String, Object> parameters) {
        for (Map<String, Object> entity : entities) {
            List<Map<String, Object>> rules = new ArrayList<>();
            int index = -1;
            for (Map<String, Object> check : asMaps(entity.get("checks"))) {
                index++;
                if (!"agree".equals(str(check, "kind")) || "warn".equals(str(check, "severity"))) {
                    continue;
                }
                for (Map<String, Object> parent : asMaps(check.get("crossModelParents"))) {
                    String repositoryClass = null;
                    for (Map<String, Object> property : asMaps(entity.get("properties"))) {
                        if (str(parent, "fkProperty") != null && str(parent, "fkProperty").equals(str(property, "name"))) {
                            repositoryClass = str(property, "targetRepositoryClass");
                        }
                    }
                    if (repositoryClass == null || !repositoryClass.endsWith("Repository")) {
                        continue;
                    }
                    Map<String, Object> rule = new LinkedHashMap<>();
                    rule.put("targetEntityClass",
                            repositoryClass.substring(0, repositoryClass.length() - "Repository".length()) + "Entity");
                    rule.put("fkProperty", str(parent, "fkProperty"));
                    rule.put("property", str(parent, "property"));
                    rule.put("messageArgsJava",
                            messageArgsJava(parameters, ModelTranslations.checkMessageKey(entity, check, index), str(check, "message")));
                    rules.add(rule);
                }
            }
            if (!rules.isEmpty()) {
                entity.put("targetAgreementRules", rules);
                entity.put("hasTargetAgreementRules", Boolean.TRUE);
            }
        }
    }

    /**
     * Resolves each entity's {@code agreeGuards} (the parent side of a junction's
     * {@code checks: agree}, #7589) into the junction's generated repository, so the DAO can ask
     * whether a junction row still references the record before it lets the agreed property change -
     * same-model only, exactly like {@link #inheritMasterLock} resolves a composition parent's
     * coordinates. The message gets its Java-literal twin here, as a check's does.
     *
     * @param entities every entity in the model
     * @param parameters the generation parameters
     */
    private static void resolveAgreeGuards(List<Map<String, Object>> entities, Map<String, Object> parameters) {
        for (Map<String, Object> entity : entities) {
            List<Map<String, Object>> guards = asMaps(entity.get("agreeGuards"));
            if (guards.isEmpty()) {
                continue;
            }
            List<Map<String, Object>> resolved = new ArrayList<>();
            for (Map<String, Object> guard : guards) {
                Map<String, Object> referencing = findEntity(entities, str(guard, "referencingEntity"));
                if (referencing == null) {
                    continue; // the junction was not generated - drop rather than emit a broken reference
                }
                String referencingPerspective = NamingHelper.sanitizeJavaIdentifier(str(referencing, "perspectiveName"));
                guard.put("repositoryClass", "gen." + str(parameters, "javaGenFolderName") + ".data." + referencingPerspective + "."
                        + str(referencing, "name") + "Repository");
                guard.put("messageArgsJava",
                        messageArgsJava(parameters, ModelTranslations.agreeGuardMessageKey(entity, guard), str(guard, "message")));
                resolved.add(guard);
            }
            entity.put("agreeGuards", resolved);
        }
    }

    /**
     * Propagates the personal scope from a composition parent to its direct children - one hop only,
     * which is what the generated surfaces support. A deeper child simply has no personal surface.
     *
     * @param entities every entity in the model
     * @param parameters the generation parameters
     */
    private static void inheritPersonalScope(List<Map<String, Object>> entities, Map<String, Object> parameters) {
        for (Map<String, Object> entity : entities) {
            if (entity.get("personalProperty") != null) {
                continue;
            }
            Map<String, Object> parentFk = findCompositionProperty(entity);
            if (parentFk == null) {
                continue;
            }
            Map<String, Object> parent = findEntity(entities, str(parentFk, "relationshipEntityName"));
            if (parent == null || parent.get("personalProperty") == null) {
                continue;
            }
            String parentPerspective = NamingHelper.sanitizeJavaIdentifier(str(parentFk, "relationshipEntityPerspectiveName"));
            String parentPackage = "gen." + str(parameters, "javaGenFolderName") + ".data." + parentPerspective + ".";
            Map<String, Object> personalParent = new LinkedHashMap<>();
            personalParent.put("fkProperty", parentFk.get("name"));
            personalParent.put("fkJavaClass", parentFk.get("dataTypeJavaClass"));
            personalParent.put("entity", parent.get("name"));
            personalParent.put("entityClass", parentPackage + str(parent, "name") + "Entity");
            personalParent.put("repositoryClass", parentPackage + str(parent, "name") + "Repository");
            personalParent.put("personalProperty", parent.get("personalProperty"));
            personalParent.put("personalFkJavaClass", parent.get("personalFkJavaClass"));
            entity.put("personalParent", personalParent);
            // The scope comes from the parent; the writes need not. A child whose composition edge
            // declares personalReadOnly (intent #7340) is see-only on the personal surface even though
            // the parent it inherits the scope from is writable - the shape of a user-authored header
            // whose lines only an engine writes.
            entity.put("personalReadOnly", truthy(parent, "personalReadOnly") || truthy(parentFk, "relationshipPersonalReadOnly"));
            entity.put("personalIdentityProperty", parent.get("personalIdentityProperty"));
            entity.put("personalIdentityLabel", parent.get("personalIdentityLabel"));
            entity.put("personalIdentityEntityClass", parent.get("personalIdentityEntityClass"));
            entity.put("personalIdentityRepositoryClass", parent.get("personalIdentityRepositoryClass"));
        }
    }

    /**
     * Whether a document master's inline ITEMS panel is see-only on the personal surface - the master's
     * own see-only flag, or the items child's own opt-out (intent #7340: {@code personalReadOnly} on
     * the child's composition edge). The items panel lives on the MASTER's page, so the flag the
     * document template gates Add / Fill Month / row delete / item save on has to be the master's, and
     * a child that refuses the writes with 403 must not be offered them.
     *
     * <p>
     * Derived here rather than emitted into the model, so a hand-authored {@code .edm} carrying the
     * child's attribute gets the same page.
     *
     * @param entities every entity in the model
     */
    private static void resolveDocumentItemsScope(List<Map<String, Object>> entities) {
        for (Map<String, Object> entity : entities) {
            String itemsEntity = str(entity, "documentItemsEntity");
            if (itemsEntity == null || itemsEntity.isEmpty()) {
                continue;
            }
            Map<String, Object> items = findEntity(entities, itemsEntity);
            entity.put("documentItemsReadOnly", truthy(entity, "personalReadOnly") || (items != null && truthy(items, "personalReadOnly")));
        }
    }

    /**
     * The external-partner mirror of {@link #inheritPersonalScope(List, Map)}.
     *
     * @param entities every entity in the model
     * @param parameters the generation parameters
     */
    private static void inheritPartnerScope(List<Map<String, Object>> entities, Map<String, Object> parameters) {
        for (Map<String, Object> entity : entities) {
            if (entity.get("partnerProperty") != null) {
                continue;
            }
            Map<String, Object> parentFk = findCompositionProperty(entity);
            if (parentFk == null) {
                continue;
            }
            Map<String, Object> parent = findEntity(entities, str(parentFk, "relationshipEntityName"));
            if (parent == null || parent.get("partnerProperty") == null) {
                continue;
            }
            String parentPerspective = NamingHelper.sanitizeJavaIdentifier(str(parentFk, "relationshipEntityPerspectiveName"));
            String parentPackage = "gen." + str(parameters, "javaGenFolderName") + ".data." + parentPerspective + ".";
            Map<String, Object> partnerParent = new LinkedHashMap<>();
            partnerParent.put("fkProperty", parentFk.get("name"));
            partnerParent.put("fkJavaClass", parentFk.get("dataTypeJavaClass"));
            partnerParent.put("entity", parent.get("name"));
            partnerParent.put("entityClass", parentPackage + str(parent, "name") + "Entity");
            partnerParent.put("repositoryClass", parentPackage + str(parent, "name") + "Repository");
            partnerParent.put("partnerProperty", parent.get("partnerProperty"));
            partnerParent.put("partnerFkJavaClass", parent.get("partnerFkJavaClass"));
            entity.put("partnerParent", partnerParent);
            entity.put("partnerIdentityProperty", parent.get("partnerIdentityProperty"));
            entity.put("partnerIdentityLabel", parent.get("partnerIdentityLabel"));
            entity.put("partnerIdentityEntityClass", parent.get("partnerIdentityEntityClass"));
            entity.put("partnerIdentityRepositoryClass", parent.get("partnerIdentityRepositoryClass"));
        }
    }

    /**
     * Collects the property names a scoped response must scrub.
     *
     * @param entities every entity in the model
     */
    private static void collectSensitiveProperties(List<Map<String, Object>> entities) {
        for (Map<String, Object> entity : entities) {
            if (entity.get("personalProperty") == null && entity.get("personalParent") == null && entity.get("partnerProperty") == null
                    && entity.get("partnerParent") == null) {
                continue;
            }
            List<Object> sensitive = new ArrayList<>();
            for (Map<String, Object> property : asMaps(entity.get("properties"))) {
                if (isTrue(property, "sensitiveProperty")) {
                    sensitive.add(property.get("name"));
                }
            }
            entity.put("sensitiveProperties", sensitive);
        }
    }

    /**
     * Flags the entities carrying a read-scoped property - the entity modeler's per-property read role,
     * or the intent's {@code visibleTo:} allow-list, which is emitted as the same attribute - or a
     * display-scoped one ({@code roleDisplay}, the intent's {@code systemProperties.processId}). The
     * generated pages ask the controller which of those fields the caller may not see only when there
     * is such a field, so an application that uses none of this pays nothing for it.
     *
     * @param entities every entity in the model
     */
    private static void collectRestrictedProperties(List<Map<String, Object>> entities) {
        for (Map<String, Object> entity : entities) {
            for (Map<String, Object> property : asMaps(entity.get("properties"))) {
                // roleDisplay (#8692) withholds a property from the PAGE only - the controller's
                // /restricted lists it the same way, so the page asks.
                if (truthy(property, "roleRead") || truthy(property, "roleDisplay")) {
                    entity.put("hasRestrictedFields", Boolean.TRUE);
                    break;
                }
            }
        }
    }

    /**
     * Collects, for each scoped entity, the children that inherit its scope - rendered on its form as
     * an embedded calendar or table panel.
     *
     * @param entities every entity in the model
     */
    private static void collectScopedChildren(List<Map<String, Object>> entities) {
        for (Map<String, Object> entity : entities) {
            if (entity.get("personalProperty") != null || entity.get("personalParent") != null) {
                entity.put("myChildren", scopedChildren(entities, entity, "personalParent", "MyController", true, "personalReadOnly"));
            }
        }
        for (Map<String, Object> entity : entities) {
            if (entity.get("partnerProperty") != null || entity.get("partnerParent") != null) {
                entity.put("partnerChildren", scopedChildren(entities, entity, "partnerParent", "PartnerController", false, null));
            }
        }
    }

    /**
     * Builds the child panels of one scoped entity.
     *
     * @param entities every entity in the model
     * @param parent the scoped entity
     * @param scopeKey the key naming the inherited scope
     * @param controllerSuffix the suffix of the scoped controller the panel talks to
     * @param withCalendar whether a child may render as a calendar panel
     * @param readOnlyKey the child attribute marking the panel see-only, or null when the scope has no
     *        such opt-out
     * @return the panel descriptors
     */
    private static List<Object> scopedChildren(List<Map<String, Object>> entities, Map<String, Object> parent, String scopeKey,
            String controllerSuffix, boolean withCalendar, String readOnlyKey) {
        List<Object> children = new ArrayList<>();
        String parentName = str(parent, "name");
        for (Map<String, Object> child : entities) {
            Map<String, Object> scope = asMap(child.get(scopeKey));
            if (scope == null || parentName == null || !parentName.equals(str(scope, "entity"))) {
                continue;
            }
            String fkProperty = str(scope, "fkProperty");
            Map<String, Object> panel = new LinkedHashMap<>();
            panel.put("name", child.get("name"));
            panel.put("label", strOr(child, "menuLabel", str(child, "name")));
            putLabelJs(panel, "label");
            // One row's label (t.<DATA_NAME>'s text): what a confirmation names the row by.
            panel.put("rowLabel", ModelTranslations.entityLabel(child));
            // The catalog keys the panel's title (t.<DATA_NAME>_plural) and its columns are minted from.
            panel.put("dataName", child.get("dataName"));
            panel.put("fkProperty", fkProperty);
            panel.put("apiPath",
                    "/" + NamingHelper.sanitizeJavaIdentifier(str(child, "perspectiveName")) + "/" + str(child, "name") + controllerSuffix);
            if (withCalendar) {
                panel.put("calendar", isTrue(child, "detailCalendar") ? calendarPanel(child) : null);
            }
            // Whether this child has role-scoped columns at all: only then does the panel ask the
            // child's own scoped controller which of them the caller in front of it may not see.
            panel.put("restrictedFields", truthy(child, "hasRestrictedFields"));
            // A see-only child (intent personalReadOnly) refuses the panel's Add with 403, and a
            // system-written one (#8503) with 405 on every surface, so the panel must not offer it.
            panel.put("readOnly", (readOnlyKey != null && truthy(child, readOnlyKey)) || truthy(child, "systemWritten"));
            // A status-gated panel (intent `visibleWhen:`, #7502): the terms the scoped page reads
            // against the record it holds before showing the panel. Absent = always shown.
            if (child.get("visibleWhenTermsJs") != null) {
                panel.put("visibleWhen", child.get("visibleWhenTermsJs"));
            }
            panel.put("columns", panelColumns(child, fkProperty));
            children.add(panel);
        }
        return children;
    }

    /**
     * Describes a child panel rendered as a calendar.
     *
     * @param child the child entity
     * @return the calendar descriptor
     */
    private static Map<String, Object> calendarPanel(Map<String, Object> child) {
        Map<String, Object> calendar = new LinkedHashMap<>();
        calendar.put("start", child.get("calendarStartProperty"));
        calendar.put("end", child.get("calendarEndProperty"));
        String titleProperty = str(child, "calendarTitleProperty");
        calendar.put("title", titleProperty);
        // A title naming a relation resolves to its referenced label on the panel.
        Map<String, Object> titleLookup = null;
        if (titleProperty != null) {
            for (Map<String, Object> property : asMaps(child.get("properties"))) {
                String widgetType = str(property, "widgetType");
                if (titleProperty.equals(str(property, "name"))
                        && ("DROPDOWN".equals(widgetType) || "DOCUMENT_STATUS".equals(widgetType))) {
                    titleLookup = new LinkedHashMap<>();
                    titleLookup.put("url", property.get("widgetDropdownControllerUrl"));
                    titleLookup.put("key", property.get("widgetDropDownKey"));
                    titleLookup.put("value", property.get("widgetDropDownValue"));
                    break;
                }
            }
        }
        calendar.put("titleLookup", titleLookup);
        calendar.put("view", strOr(child, "calendarInitialView", "month"));
        return calendar;
    }

    /**
     * Selects the columns a child panel's table shows.
     *
     * @param child the child entity
     * @param fkProperty the foreign key pointing back at the parent
     * @return the column descriptors
     */
    private static List<Object> panelColumns(Map<String, Object> child, String fkProperty) {
        List<Object> columns = new ArrayList<>();
        for (Map<String, Object> property : asMaps(child.get("properties"))) {
            String auditType = str(property, "auditType");
            String name = str(property, "name");
            // Note that widgetIsMajor is already a boolean by now, so the original's comparison
            // against the string "false" never excludes anything - kept as it is so the generated
            // panels do not change shape.
            boolean excluded = truthy(property, "sensitiveProperty") || Boolean.TRUE.equals(property.get("dataAutoIncrement"))
                    || (name != null && name.equals(fkProperty)) || "ProcessId".equals(name) || "ProcessIds".equals(name)
                    || (auditType != null && !"NONE".equals(auditType)) || "false".equals(property.get("widgetIsMajor"));
            if (excluded) {
                continue;
            }
            Map<String, Object> column = new LinkedHashMap<>();
            column.put("name", name);
            column.put("label", strOr(property, "widgetLabel", name));
            putLabelJs(column, "label");
            column.put("dataName", property.get("dataName"));
            column.put("number", Boolean.TRUE.equals(property.get("isNumberType")));
            column.put("date", Boolean.TRUE.equals(property.get("isDateType")));
            if ("URL".equals(str(property, "widgetType"))) {
                // A URL field (intent format: url, #9249): the panel shows the address as a link.
                column.put("link", Boolean.TRUE);
            }
            columns.add(column);
        }
        return columns;
    }

    /**
     * Turns each entity's declared related-records registers into what the generated page renders: the
     * referencing entity's controller and application URLs, and one column descriptor per property it
     * shows.
     *
     * <p>
     * The declaration carries facts only - which entity, where it lives, its key, the foreign key back
     * here, the property metadata of its columns - because a model may be authored by hand or emitted
     * by a generator that must stay ignorant of the paths a template publishes. Every URL is therefore
     * built here, from the same coordinates a dropdown's lookup URL is built from, and a register whose
     * source lives in another project resolves against THAT project rather than this one.
     *
     * @param entities every entity in the model
     * @param parameters the generation parameters
     */
    private static void resolveRelatedRegisters(List<Map<String, Object>> entities, Map<String, Object> parameters) {
        for (Map<String, Object> entity : entities) {
            List<Map<String, Object>> registers = asMaps(entity.get("relatedEntities"));
            for (Map<String, Object> register : registers) {
                resolveRelatedRegister(register, entities, parameters);
                // the heading the intent's related: { label } authors freely ("Owner's orders", #10007)
                putLabelJs(register, "label");
            }
        }
    }

    /**
     * Puts {@code <key>Js}: the authored text of {@code key}, escaped for a single-quoted JavaScript
     * string that may sit in a double-quoted HTML attribute (#10007). Nothing when there is no text.
     *
     * @param holder the map carrying the text
     * @param key the text's key
     */
    private static void putLabelJs(Map<String, Object> holder, String key) {
        String text = str(holder, key);
        if (text != null) {
            holder.put(key + "Js", JsLiterals.attributeSafe(text));
        }
    }

    /**
     * Resolves the record-page banners (dirigible #8371) into what the record page evaluates: each
     * condition as the term list {@code basePage.visibleWhenHolds} reads ({@code whenTermsJs}, as a
     * composition child's {@code visibleWhen} renders), the text as a JS string, the register a
     * {@code related} banner reads - the controller its panel searches and the key its rows are read
     * under - the subject's date-typed placeholders, which the page formats as dates, and the id of the
     * action descriptor its button looks up.
     *
     * @param entities every entity in the model, the registers already resolved
     * @param parameters the generation parameters
     */
    private static void resolveBanners(List<Map<String, Object>> entities, Map<String, Object> parameters) {
        for (Map<String, Object> entity : entities) {
            for (Map<String, Object> banner : asMaps(entity.get("banners"))) {
                banner.put("textJs", JsLiterals.escape(strOr(banner, "text", "")));
                banner.put("whenTermsJs", termsOrEmpty(str(banner, "when")));
                Map<String, Object> related = asMap(banner.get("related"));
                if (related != null) {
                    related.put("whenTermsJs", termsOrEmpty(str(related, "when")));
                    for (Map<String, Object> register : asMaps(entity.get("relatedEntities"))) {
                        if (str(register, "entity") != null && str(register, "entity").equals(str(related, "entity"))
                                && Objects.equals(str(register, "fkProperty"), str(related, "fkProperty"))) {
                            related.put("apiPath", str(register, "apiPath"));
                        }
                    }
                    related.put("register", strOr(related, "apiPath", "") + "|" + strOr(related, "fkProperty", ""));
                }
                List<String> dates = new ArrayList<>();
                Map<String, Object> subject = entityNamed(entities, str(banner, "subject"));
                String text = strOr(banner, "text", "");
                for (Map<String, Object> property : subject == null ? List.<Map<String, Object>>of() : asMaps(subject.get("properties"))) {
                    String name = str(property, "name");
                    if (name != null && isTrue(property, "isDateType") && text.contains("{" + name + "}")) {
                        dates.add("'" + JsLiterals.escape(name) + "'");
                    }
                }
                banner.put("datesJs", "[" + String.join(", ", dates) + "]");
                if (str(banner, "action") != null) {
                    banner.put("actionId", str(parameters, "projectName") + "-" + str(banner, "subject") + "-" + str(banner, "action"));
                }
            }
        }
    }

    /**
     * Resolves an entity's {@code share} (dirigible #8613) into what its templates render: the state a
     * record can get a link in as the Java guard the server applies and as the term list the page hides
     * the button by, the role gate as a Java literal, and the snapshot repository's package.
     *
     * <p>
     * A declaration whose condition does not render is refused rather than generated without it: the
     * guard is what keeps a draft from being handed to an anonymous reader. The same holds for each
     * {@code expiry} entry (#8620), whose condition decides how long a link lives; the relations its
     * conditions read are loaded like a check's.
     *
     * @param entities every entity in the model
     * @param parameters the generation parameters
     */
    private static void resolveShare(List<Map<String, Object>> entities, Map<String, Object> parameters) {
        for (Map<String, Object> entity : entities) {
            Map<String, Object> share = asMap(entity.get("share"));
            if (share == null) {
                continue;
            }
            String guard = JavaLiterals.conditionExpression(asMaps(share.get("whenTerms")));
            if (guard == null) {
                throw new IllegalStateException(
                        "The share: of entity [" + str(entity, "name") + "] carries no condition that renders - regenerate the model");
            }
            share.put("whenJavaExpression", guard);
            share.put("whenTermsJs", termsOrEmpty(str(share, "when")));
            share.put("rolesJavaLiteral", JavaLiterals.escape(strOr(share, "roles", "")));
            share.put("javaCopyPerspective", NamingHelper.sanitizeJavaIdentifier(str(share, "copyPerspective")));
            for (Map<String, Object> rule : asMaps(share.get("expiry"))) {
                String condition = JavaLiterals.conditionExpression(asMaps(rule.get("whenTerms")));
                if (condition == null) {
                    throw new IllegalStateException("The share: expiry of entity [" + str(entity, "name")
                            + "] carries a condition that does not render - regenerate the model");
                }
                rule.put("whenJavaExpression", condition);
            }
            resolveCheckPathLoads(share, parameters);
        }
    }

    /**
     * Prepares the tools an entity offers to assistants (the intent's {@code tools:}, #9351) for the
     * generated controller: each tool's Java names, its description as a string literal, the roles that
     * may see it, and the properties it answers, is narrowed by and looks for text in - each with the
     * Java type the entity declares for it. An aggregate (#9352) gets what {@link #resolveAggregate}
     * adds instead, and the repositories it names its relation groups through are collected on the
     * entity as {@code collectionRepositories}, which the controller injects - as are the ones a read
     * and a search name their to-one relations through (#9558, {@link #resolveToolLabels}).
     *
     * @param entities every entity in the model
     */
    private static void resolveTools(List<Map<String, Object>> entities, Map<String, Object> parameters) {
        String catalog = ModelTranslations.catalog(parameters);
        for (Map<String, Object> entity : entities) {
            List<Map<String, Object>> tools = asMaps(entity.get("tools"));
            if (tools.isEmpty()) {
                continue;
            }
            String roles = ToolLiterals.roles(str(entity, "roleRead"), str(entity, "roleWrite"));
            // A tool that proposes a write is shown to, and stored for, a caller who may make that write.
            String writeRoles = str(entity, "roleRead") == null || str(entity, "roleRead").isBlank() ? null
                    : ToolLiterals.roles(strOr(entity, "roleWrite", ""), null);
            Map<String, Map<String, Object>> repositories = new LinkedHashMap<>();
            Map<String, Map<String, Object>> labels = new LinkedHashMap<>();
            for (Map<String, Object> tool : tools) {
                ToolLiterals.name(tool);
                boolean proposes = "create".equals(str(tool, "kind")) || "update".equals(str(tool, "kind"));
                String gate = proposes ? writeRoles : roles;
                if (gate != null) {
                    tool.put("rolesJava", gate);
                }
                if ("aggregate".equals(str(tool, "kind"))) {
                    resolveAggregate(entity, tool, entities, repositories, labels);
                    continue;
                }
                tool.put("fieldProperties", toolProperties(entity, tool.get("fields"), catalog));
                tool.put("byProperties", toolProperties(entity, tool.get("by"), catalog));
                tool.put("textProperties", toolProperties(entity, tool.get("text"), catalog));
                resolveToolLabels(entity, tool, entities, repositories, labels);
            }
            if (!labels.isEmpty()) {
                entity.put("toolLabels", new ArrayList<>(labels.values()));
            }
            if (!repositories.isEmpty()) {
                entity.put("collectionRepositories", new ArrayList<>(repositories.values()));
            }
        }
    }

    /**
     * Prepares the to-one relations a tool answers with their target's label (#9558): the target's
     * repository, key and display property - the ones that relation's dropdown reads -, the roles that
     * may read the target, and the name the label has among the tool's result properties. The reading
     * itself is one method per relation of the generated controller, shared by the entity's tools, so
     * each relation is collected once in {@code labels}. A relation the dropdown can only show by its
     * key has no label to answer.
     *
     * @param entity the entity the tool is over
     * @param tool the tool entry, its {@code fieldProperties} already resolved
     * @param entities every entity in the model
     * @param repositories the repositories the entity's controller injects so far, by class
     * @param labels the relations resolved so far, by property name
     */
    private static void resolveToolLabels(Map<String, Object> entity, Map<String, Object> tool, List<Map<String, Object>> entities,
            Map<String, Map<String, Object>> repositories, Map<String, Map<String, Object>> labels) {
        List<Map<String, Object>> answered = asMaps(tool.get("fieldProperties"));
        Set<String> taken = new HashSet<>();
        for (Map<String, Object> property : asMaps(entity.get("properties"))) {
            taken.add(str(property, "name"));
        }
        for (Map<String, Object> declared : asMaps(tool.get("labels"))) {
            String name = str(declared, "name");
            Map<String, Object> property = findProperty(entity, name);
            String repositoryClass = property == null ? null : str(property, "targetRepositoryClass");
            if (repositoryClass == null) {
                throw new IllegalStateException("The tool [" + str(tool, "name") + "] of entity [" + str(entity, "name")
                        + "] labels the to-one [" + name + "], whose target repository this model cannot resolve - regenerate the model");
            }
            // a target of another model brings its own gate, one of this model is asked for it here
            Map<String, Object> gate =
                    declared.containsKey("roleRead") ? declared : findEntity(entities, str(property, "relationshipEntityName"));
            if (!collectToolLabel(property, gate, repositories, labels)) {
                continue;
            }
            String component = ToolLiterals.property(name + "Label", taken);
            for (Map<String, Object> field : answered) {
                if (name.equals(field.get("name"))) {
                    field.put("labelName", component);
                }
            }
        }
        tool.put("hasLabels", answered.stream()
                                      .anyMatch(field -> field.containsKey("labelName")));
    }

    /**
     * Collects what the generated controller reads the labels of one to-one relation with - the
     * target's repository, key and display property, and the roles that may read the target -, once per
     * relation, whichever tools name it.
     *
     * @param property the relation's property
     * @param gate the holder of the target's read roles
     * @param repositories the repositories the entity's controller injects so far, by class
     * @param labels the relations resolved so far, by property name
     * @return whether the relation has a label, so not when its dropdown can only show it by its key
     */
    private static boolean collectToolLabel(Map<String, Object> property, Map<String, Object> gate,
            Map<String, Map<String, Object>> repositories, Map<String, Map<String, Object>> labels) {
        String name = str(property, "name");
        String key = strOr(property, "widgetDropDownKey", "Id");
        String text = strOr(property, "widgetDropDownValue", "Name");
        if (key.equals(text)) {
            return false;
        }
        if (!labels.containsKey(name)) {
            Map<String, Object> label = new LinkedHashMap<>();
            label.put("name", name);
            label.put("targetRepository", repositoryField(repositories, str(property, "targetRepositoryClass")));
            label.put("targetKey", key);
            label.put("targetText", text);
            label.put("readRolesJava", ToolLiterals.readRoles(gate));
            label.put("perspectiveRoleJava", gate == null ? "" : JavaLiterals.escape(strOr(gate, "perspectiveRole", "")));
            labels.put(name, label);
        }
        return true;
    }

    /**
     * Prepares an aggregate an entity offers to assistants (the intent's {@code aggregate:}, #9352) for
     * the generated controller. Each dimension gets its description and, grouped by a to-one relation,
     * the target's entity and display property - the one that relation's dropdown shows -, whether that
     * property is withheld from some callers, and whether the group is named by it, which the
     * controller's label method of the relation then does for who may read the target (#9794); each
     * measure a name of its own among the result's properties; the window whether its date carries a
     * time of day; the lifecycle scope its status ids as literals of the status property's type.
     *
     * @param entity the entity the aggregate is over
     * @param tool the tool entry
     * @param entities every entity in the model
     * @param repositories the repositories the entity's controller injects so far, by class
     * @param labels the relations whose labels the controller reads so far, by property name
     */
    private static void resolveAggregate(Map<String, Object> entity, Map<String, Object> tool, List<Map<String, Object>> entities,
            Map<String, Map<String, Object>> repositories, Map<String, Map<String, Object>> labels) {
        String owner = "The aggregate [" + str(tool, "name") + "] of entity [" + str(entity, "name") + "]";
        Set<String> taken = new HashSet<>();
        boolean periods = false;
        boolean labelled = false;
        for (Map<String, Object> dimension : asMaps(tool.get("dimensions"))) {
            Map<String, Object> property = aggregateProperty(entity, str(dimension, "name"), owner);
            taken.add(str(dimension, "name"));
            dimension.put("documentationJava", toolDocumentation(property));
            String grouping = str(dimension, "grouping");
            if ("period".equals(grouping)) {
                periods = true;
                ToolLiterals.isTimestamp(str(property, "dataTypeJavaClass"), owner + " groups by [" + dimension.get("name") + "]");
            } else if ("relation".equals(grouping)) {
                String targetRepositoryClass = str(property, "targetRepositoryClass");
                if (targetRepositoryClass == null || !targetRepositoryClass.endsWith("Repository")) {
                    throw new IllegalStateException(owner + " groups by the to-one [" + dimension.get("name")
                            + "], whose target repository this model cannot resolve - regenerate the model");
                }
                String targetText = strOr(property, "widgetDropDownValue", "Name");
                Map<String, Object> target = findEntity(entities, str(property, "relationshipEntityName"));
                Map<String, Object> shown = target == null ? null : findProperty(target, targetText);
                dimension.put("targetEntityClass",
                        targetRepositoryClass.substring(0, targetRepositoryClass.length() - "Repository".length()) + "Entity");
                dimension.put("targetText", targetText);
                dimension.put("targetTextWithheld", shown != null && str(shown, "roleRead") != null);
                boolean named = collectToolLabel(property, target, repositories, labels);
                dimension.put("labelled", named);
                labelled |= named;
            }
        }
        tool.put("hasPeriods", periods);
        tool.put("hasLabels", labelled);
        tool.put("countName", ToolLiterals.property("Count", taken));
        for (Map<String, Object> measure : asMaps(tool.get("measures"))) {
            Map<String, Object> property = aggregateProperty(entity, str(measure, "property"), owner);
            if (!ToolLiterals.isSummed(str(property, "dataTypeJavaClass"))) {
                throw new IllegalStateException(
                        owner + " computes over [" + measure.get("property") + "], which is not a number - regenerate the model");
            }
            measure.put("name", ToolLiterals.property(str(measure, "name"), taken));
            measure.put("average", "avg".equals(str(measure, "function")));
            measure.put("documentationJava", toolDocumentation(property));
        }
        String date = str(tool, "date");
        if (date != null) {
            Map<String, Object> property = aggregateProperty(entity, date, owner);
            String javaClass = str(property, "dataTypeJavaClass");
            tool.put("dateDocumentationJava", toolDocumentation(property));
            tool.put("dateTimestamp", ToolLiterals.isTimestamp(javaClass, owner + " has its window over [" + date + "]"));
        }
        tool.put("minGroupJava", tool.get("minGroup") instanceof Number size ? "Integer.valueOf(" + size.intValue() + ")" : "null");
        String scopeProperty = str(tool, "scopeProperty");
        if (scopeProperty != null && tool.get("scopeValues") instanceof List<?> values && !values.isEmpty()) {
            Map<String, Object> property = aggregateProperty(entity, scopeProperty, owner);
            String suffix = "Long".equals(str(property, "dataTypeJavaClass")) ? "L" : "";
            tool.put("scopeValuesJava", values.stream()
                                              .map(value -> ((Number) value).longValue() + suffix)
                                              .collect(Collectors.joining(", ")));
            tool.put("scopeIsDimension", taken.contains(scopeProperty));
        } else {
            tool.remove("scopeProperty");
        }
    }

    /** The property an aggregate names, or the failure that tells the model is not this pipeline's. */
    private static Map<String, Object> aggregateProperty(Map<String, Object> entity, String name, String owner) {
        Map<String, Object> property = findProperty(entity, name);
        if (property == null) {
            throw new IllegalStateException(
                    owner + " names the property [" + name + "], which the entity does not have - regenerate the model");
        }
        return property;
    }

    /** What a tool tells an assistant a property is: its description, else its label, else its name. */
    private static String toolDocumentation(Map<String, Object> property) {
        return strOr(property, "descriptionJavaLiteral",
                strOr(property, "widgetLabelJavaLiteral", JavaLiterals.escape(String.valueOf(property.get("name")))));
    }

    /** The named properties of an entity as a tool reads them, in the order named. */
    private static List<Object> toolProperties(Map<String, Object> entity, Object names, String catalog) {
        List<Object> properties = new ArrayList<>();
        if (!(names instanceof List<?> list)) {
            return properties;
        }
        for (Object name : list) {
            Map<String, Object> property = findProperty(entity, String.valueOf(name));
            if (property == null) {
                throw new IllegalStateException("A tool of entity [" + str(entity, "name") + "] names the property [" + name
                        + "], which the entity does not have - regenerate the model");
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            String javaClass = str(property, "dataTypeJavaClass");
            entry.put("name", property.get("name"));
            entry.put("javaClass", javaClass);
            entry.put("argumentJavaClass", ToolLiterals.argumentClass(javaClass));
            entry.put("documentationJava", toolDocumentation(property));
            // The label a person reads the property by, and its catalog key: what a proposal's review names it
            // by.
            Object label = ModelTranslations.propertyLabel(property);
            String dataName = str(property, "dataName");
            entry.put("labelJava",
                    "\"" + JavaLiterals.escape(label == null ? String.valueOf(property.get("name")) : label.toString()) + "\"");
            entry.put("labelKeyJava",
                    catalog == null || dataName == null ? "null" : "\"" + JavaLiterals.escape(catalog + ".t." + dataName) + "\"");
            // The roles one of which a person must hold to write the property (the intent's `visibleTo:`): a
            // proposal carrying a value for it is refused for a person holding none, never written without it.
            String roleWrite = str(property, "roleWrite");
            if (roleWrite != null && !roleWrite.isBlank()) {
                entry.put("roleWriteJava", JavaLiterals.escape(roleWrite));
            }
            properties.add(entry);
        }
        return properties;
    }

    /** A condition's term list, or the empty list - which every row and record satisfies. */
    private static String termsOrEmpty(String condition) {
        String terms = VisibleWhenLiterals.termsLiteral(condition);
        return terms == null ? "[]" : terms;
    }

    /** The entity of that name, or null. */
    private static Map<String, Object> entityNamed(List<Map<String, Object>> entities, String name) {
        for (Map<String, Object> entity : entities) {
            if (name != null && name.equals(str(entity, "name"))) {
                return entity;
            }
        }
        return null;
    }

    /**
     * Resolves one register: its owner project, the URLs its panel calls and opens, and its columns.
     *
     * @param register the register
     * @param entities every entity in the model, for resolving a column's projection owner
     * @param parameters the generation parameters
     */
    private static void resolveRelatedRegister(Map<String, Object> register, List<Map<String, Object>> entities,
            Map<String, Object> parameters) {
        ProjectionOwner owner = ProjectionOwner.of(str(register, "referencedModel"));
        String project = owner != null ? owner.project() : str(parameters, "projectName");
        String genFolder = owner != null ? owner.genFolderName() : str(parameters, "genFolderName");
        String entityName = str(register, "entity");
        register.put("apiPath", javaControllerUrl(project, genFolder, str(register, "perspectiveName"), entityName));
        // The source's own application, for opening a listed record in the shared record dialog. Web
        // assets live under the RAW folder name while the controllers live under the sanitized one, so
        // this is built from the raw folder rather than by rewriting the controller URL.
        register.put("appUrl", "/services/web/" + project + "/gen/" + genFolder + "/index.html");
        register.put("local", owner == null);
        List<Object> columns = new ArrayList<>();
        for (Map<String, Object> property : asMaps(register.get("properties"))) {
            columns.add(relatedColumn(property, entities, project, genFolder));
        }
        register.put("columns", columns);
        register.remove("properties");
    }

    /**
     * Resolves what the generated controller needs to answer an entity's collection columns (a
     * {@code list:} collection path, dirigible #8295): the child's generated entity and repository, the
     * order its rows are read in - its {@code orderBy:}, else its primary key - and, for a column
     * showing a to-one, the target's entity, repository, key and display property: the target the
     * to-one's own dropdown reads, a cross-model one included. The roles that may read the child and
     * the target go with it (#9825). Each repository the controller injects is collected once on the
     * entity as {@code collectionRepositories}.
     *
     * @param entities every entity in the model
     * @param parameters the generation parameters
     */
    private static void resolveCollectionColumns(List<Map<String, Object>> entities, Map<String, Object> parameters) {
        for (Map<String, Object> entity : entities) {
            List<Map<String, Object>> columns = asMaps(entity.get("collectionColumns"));
            if (columns.isEmpty()) {
                continue;
            }
            Map<String, Map<String, Object>> repositories = new LinkedHashMap<>();
            // the ones an aggregate of the entity already reads its relation groups through (#9352)
            for (Map<String, Object> injected : asMaps(entity.get("collectionRepositories"))) {
                repositories.put(str(injected, "className"), injected);
            }
            for (Map<String, Object> column : columns) {
                String owner = str(entity, "name") + "." + str(column, "name");
                Map<String, Object> child = findEntity(entities, str(column, "collectionEntity"));
                if (child == null) {
                    throw new IllegalArgumentException("Collection column [" + owner + "] lists the rows of ["
                            + str(column, "collectionEntity") + "], which is not an entity of this model.");
                }
                String childPackage = "gen." + str(parameters, "javaGenFolderName") + ".data."
                        + NamingHelper.sanitizeJavaIdentifier(str(column, "collectionEntityPerspectiveName")) + ".";
                String name = str(column, "name");
                column.put("variable", Character.toLowerCase(name.charAt(0)) + name.substring(1));
                column.put("childEntityClass", childPackage + str(child, "name") + "Entity");
                column.put("childRepository", repositoryField(repositories, childPackage + str(child, "name") + "Repository"));
                column.put("childOrderCriteria", strOr(child, "orderByCriteria", ".orderByAsc(\"" + primaryKeyName(child) + "\")"));
                List<String> gates = new ArrayList<>(readGates(child));
                if (isTrue(column, "collectionToOne")) {
                    Map<String, Object> shown = findProperty(child, str(column, "collectionProperty"));
                    String targetRepositoryClass = shown == null ? null : str(shown, "targetRepositoryClass");
                    if (targetRepositoryClass == null || !targetRepositoryClass.endsWith("Repository")) {
                        throw new IllegalArgumentException(
                                "Collection column [" + owner + "] shows the to-one [" + str(column, "collectionEntity") + "."
                                        + str(column, "collectionProperty") + "], whose target repository this model cannot resolve.");
                    }
                    column.put("targetEntityClass",
                            targetRepositoryClass.substring(0, targetRepositoryClass.length() - "Repository".length()) + "Entity");
                    column.put("targetRepository", repositoryField(repositories, targetRepositoryClass));
                    column.put("targetKey", strOr(shown, "widgetDropDownKey", "Id"));
                    column.put("targetText", strOr(column, "collectionDisplayProperty", strOr(shown, "widgetDropDownValue", "Name")));
                    gates.addAll(readGates(collectionTargetGate(column, shown, entities, owner)));
                }
                column.put("readGatesJava", gates);
            }
            entity.put("collectionRepositories", new ArrayList<>(repositories.values()));
        }
    }

    /**
     * The holder of the read roles of the to-one target a collection column shows: the {@code
     * collectionTargetGate} the intent put on the column for a target of another model, whose roles
     * this model does not hold, else the target itself.
     */
    private static Map<String, Object> collectionTargetGate(Map<String, Object> column, Map<String, Object> shown,
            List<Map<String, Object>> entities, String owner) {
        if (column.get("collectionTargetGate") instanceof Map<?, ?> gate) {
            return asMap(gate);
        }
        Map<String, Object> target = findEntity(entities, str(shown, "relationshipEntityName"));
        if (target == null || "PROJECTION".equals(str(target, "type"))) {
            throw new IllegalArgumentException("Collection column [" + owner + "] shows the to-one [" + str(shown, "name")
                    + "] of another model, and this model does not say who may read it - generate the model from its intent again.");
        }
        return target;
    }

    /**
     * The role lists a caller must hold one of each to read an entity's records, as its controller
     * asks.
     */
    private static List<String> readGates(Map<String, Object> entity) {
        return Stream.of(JavaLiterals.escape(strOr(entity, "perspectiveRole", "")), ToolLiterals.readRoles(entity))
                     .filter(roles -> !roles.isBlank())
                     .toList();
    }

    /**
     * Marks every entity {@code rendersCollectionColumns} when the model renders a collection column
     * anywhere - an entity's own, or one a related register reproduces from its source. The record
     * pages render the panels of OTHER entities (a composition child's, a register's), so whether a
     * panel cell may be a chip list is a property of the model, not of the page's entity; and a model
     * without one generates its pages exactly as before.
     *
     * @param entities every entity in the model
     */
    private static void markCollectionColumnRendering(List<Map<String, Object>> entities) {
        boolean renders = false;
        for (Map<String, Object> entity : entities) {
            renders |= !asMaps(entity.get("collectionColumns")).isEmpty();
            for (Map<String, Object> register : asMaps(entity.get("relatedEntities"))) {
                for (Map<String, Object> column : asMaps(register.get("columns"))) {
                    renders |= isTrue(column, "list");
                }
            }
        }
        if (renders) {
            for (Map<String, Object> entity : entities) {
                entity.put("rendersCollectionColumns", Boolean.TRUE);
            }
        }
    }

    /**
     * The controller field a collection column reads a repository through - one per repository class,
     * named after the class and kept clear of the controller's own {@code repository} and
     * {@code masterRepository}.
     *
     * @param repositories the entity's injected repositories so far, by class
     * @param repositoryClass the repository's fully qualified class name
     * @return the field name
     */
    private static String repositoryField(Map<String, Map<String, Object>> repositories, String repositoryClass) {
        Map<String, Object> known = repositories.get(repositoryClass);
        if (known != null) {
            return str(known, "field");
        }
        String simpleName = repositoryClass.substring(repositoryClass.lastIndexOf('.') + 1);
        String base = Character.toLowerCase(simpleName.charAt(0)) + simpleName.substring(1);
        Set<String> taken = new HashSet<>(List.of("repository", "masterRepository"));
        for (Map<String, Object> repository : repositories.values()) {
            taken.add(str(repository, "field"));
        }
        String field = base;
        for (int i = 2; taken.contains(field); i++) {
            field = base + i;
        }
        Map<String, Object> repository = new LinkedHashMap<>();
        repository.put("className", repositoryClass);
        repository.put("field", field);
        repositories.put(repositoryClass, repository);
        return field;
    }

    /**
     * The entity's primary key property name, {@code Id} when it declares none.
     *
     * @param entity the entity
     * @return the property name
     */
    private static String primaryKeyName(Map<String, Object> entity) {
        for (Map<String, Object> property : asMaps(entity.get("properties"))) {
            if (isTrue(property, "dataPrimaryKey")) {
                return str(property, "name");
            }
        }
        return "Id";
    }

    /**
     * Describes one register column: its heading, how the cell renders (number / float pattern / date)
     * and, for a foreign key or a multi-select, where to fetch the referenced rows its label comes
     * from.
     *
     * @param property the source property's metadata, as the model declares it
     * @param entities every entity in the model, for resolving a projection owner
     * @param sourceProject the project owning the register's source entity
     * @param sourceGenFolder the generation folder owning the register's source entity
     * @return the column descriptor
     */
    private static Map<String, Object> relatedColumn(Map<String, Object> property, List<Map<String, Object>> entities, String sourceProject,
            String sourceGenFolder) {
        String name = str(property, "name");
        Map<String, Object> column = new LinkedHashMap<>();
        column.put("name", name);
        column.put("label", strOr(property, "widgetLabel", NamingHelper.humanizeIdentifier(name)));
        putLabelJs(column, "label");
        if (property.get("dataName") != null) {
            column.put("dataName", property.get("dataName"));
        }
        if (isTrue(property, "collectionColumn")) {
            // A collection column (dirigible #8295): the source's controller answers the texts of the
            // record's child rows, so the cell renders them as chips - nothing to look up.
            column.put("list", Boolean.TRUE);
            return column;
        }
        ModelDataTypes.DataType dataType = ModelDataTypes.parse(str(property, "dataType"));
        String widgetType = str(property, "widgetType");
        boolean relation =
                ("DROPDOWN".equals(widgetType) || "DOCUMENT_STATUS".equals(widgetType)) && truthy(property, "relationshipEntityName");
        if (relation) {
            // The referenced rows resolve the foreign key to its label. The target may live in a third
            // project (a projection of the source's model), so its owner wins over the source's.
            ProjectionOwner target = ProjectionOwner.of(relatedColumnOwnerModel(property, entities));
            String project = target != null ? target.project() : sourceProject;
            String genFolder = target != null ? target.genFolderName() : sourceGenFolder;
            Map<String, Object> lookup = new LinkedHashMap<>();
            lookup.put("url", javaControllerUrl(project, genFolder, str(property, "relationshipEntityPerspectiveName"),
                    str(property, "relationshipEntityName")));
            lookup.put("key", strOr(property, "widgetDropDownKey", "Id"));
            lookup.put("text", strOr(property, "widgetDropDownValue", "Name"));
            putDocumentNumberLabel(lookup, property);
            column.put("lookup", lookup);
        } else if ("MULTISELECT".equals(widgetType) && truthy(property, "widgetOptionsEntityName")) {
            // A subset column holds a KEY LIST ("1,3"), so the panel resolves EACH key through the
            // options entity's rows and joins the labels - the same lookup shape as a foreign key,
            // routed by the explicit `multi` flag (never by sniffing the value for commas). A subset
            // cannot be cross-model, so the options entity belongs to the register SOURCE's project;
            // its perspective travels on the property, the only place a source owned by another model
            // can carry it.
            String optionsEntity = str(property, "widgetOptionsEntityName");
            String perspective =
                    strOr(property, "widgetOptionsEntityPerspectiveName", multiselectPerspective(findEntity(entities, optionsEntity)));
            if (perspective == null) {
                LOGGER.warn("Register column [{}] is a multi-select over [{}], whose perspective this model cannot resolve"
                        + " - the column renders the raw keys", name, optionsEntity);
            } else {
                Map<String, Object> lookup = new LinkedHashMap<>();
                lookup.put("url", javaControllerUrl(sourceProject, sourceGenFolder, perspective, optionsEntity));
                lookup.put("key", strOr(property, "widgetDropDownKey", "Id"));
                lookup.put("text", strOr(property, "widgetDropDownValue", "Name"));
                putDocumentNumberLabel(lookup, property);
                column.put("multi", Boolean.TRUE);
                column.put("lookup", lookup);
            }
        } else if ("URL".equals(widgetType)) {
            // A URL field (intent format: url, #9249): the register shows the address as a link.
            column.put("link", Boolean.TRUE);
        } else if ("Date".equals(dataType.typescript())) {
            column.put("date", Boolean.TRUE);
        } else if ("number".equals(dataType.typescript())) {
            column.put("number", Boolean.TRUE);
            String sqlType = strOr(property, "dataType", "").toUpperCase(Locale.ROOT);
            if ("DECIMAL".equals(sqlType) || "DOUBLE".equals(sqlType) || "FLOAT".equals(sqlType) || "REAL".equals(sqlType)) {
                column.put("float", Boolean.TRUE);
                column.put("pattern", floatPattern(property));
            }
        } else if ("boolean".equals(dataType.typescript())) {
            // Read as this application's Yes / No (#8564): the source's own words live in its catalog,
            // which a register of another project cannot read.
            column.put("bool", Boolean.TRUE);
        }
        if (isTrue(property, "sensitiveProperty")) {
            // Marked, not dropped: a register renders on the power surfaces, where the owning entity's
            // own lists render the column too.
            column.put("sensitive", Boolean.TRUE);
        }
        if (isTrue(property, "numberStampOnIssue")) {
            // A number: { stampOn: issue } column holds a UUID placeholder until its document is
            // issued; the register shows the draft marker instead (issue #7722).
            column.put("documentNumber", Boolean.TRUE);
        }
        if (truthy(property, "widgetEmptyText")) {
            // The text an empty cell reads as (#8605), in place of the em dash.
            column.put("emptyText", str(property, "widgetEmptyText"));
            column.put("emptyTextJs", JsLiterals.escape(str(property, "widgetEmptyText")));
        }
        return column;
    }

    /**
     * Mark a register column's lookup whose label is a {@code number: { stampOn: issue }} field, so the
     * register resolves an unissued document to the draft marker rather than its UUID placeholder
     * (issue #7722).
     *
     * @param lookup the column's lookup descriptor
     * @param property the source property's metadata
     */
    private static void putDocumentNumberLabel(Map<String, Object> lookup, Map<String, Object> property) {
        if (isTrue(property, "widgetDropDownDocumentNumber")) {
            lookup.put("documentNumber", Boolean.TRUE);
        }
    }

    /**
     * The model a register column's referenced entity is owned by: the one the declaration names (the
     * source's own cross-model reference), else the projection this model carries for it, else null for
     * a target owned by the register's own model.
     *
     * @param property the column's source property
     * @param entities every entity in the model
     * @return the owner's referenced-model path, or null
     */
    private static String relatedColumnOwnerModel(Map<String, Object> property, List<Map<String, Object>> entities) {
        String declared = str(property, "referencedModel");
        if (declared != null) {
            return declared;
        }
        String target = str(property, "relationshipEntityName");
        for (Map<String, Object> entity : entities) {
            if ("PROJECTION".equals(str(entity, "type")) && target != null && target.equals(str(entity, "name"))) {
                return str(entity, "projectionReferencedModel");
            }
        }
        return null;
    }

    /**
     * The URL of a generated Java controller. The package segments are sanitized Java identifiers while
     * the project stays as authored, exactly as the dropdown lookup URLs are built.
     *
     * @param project the owning project
     * @param genFolderName the owning generation folder
     * @param perspectiveName the entity's perspective
     * @param entityName the entity
     * @return the controller URL
     */
    private static String javaControllerUrl(String project, String genFolderName, String perspectiveName, String entityName) {
        return "/services/java/" + project + "/gen/" + NamingHelper.sanitizeJavaIdentifier(genFolderName) + "/api/"
                + NamingHelper.sanitizeJavaIdentifier(perspectiveName) + "/" + entityName + "Controller";
    }

    /**
     * Resolves each relation token of a computed label to the repository the generated name computation
     * loads through, dropping the parts whose foreign key does not resolve.
     *
     * @param entities every entity in the model
     */
    private static void resolveLabelParts(List<Map<String, Object>> entities) {
        for (Map<String, Object> entity : entities) {
            if (entity.get("labelParts") == null) {
                continue;
            }
            List<Object> kept = new ArrayList<>();
            for (Map<String, Object> part : asMaps(entity.get("labelParts"))) {
                if (!"relation".equals(str(part, "kind"))) {
                    kept.add(part);
                    continue;
                }
                Map<String, Object> foreignKey = findProperty(entity, str(part, "relation"));
                if (foreignKey == null || !truthy(foreignKey, "targetRepositoryClass")) {
                    continue;
                }
                part.put("repositoryClass", foreignKey.get("targetRepositoryClass"));
                kept.add(part);
            }
            for (Object part : kept) {
                resolveLabelPartLiterals(asMap(part));
            }
            entity.put("labelParts", kept);
            entity.put("hasLabel", Boolean.TRUE);
        }
    }

    /**
     * Derives the escaped twins of a label part's authored text, for the generated name computation
     * that writes them into Java string literals.
     *
     * <p>
     * A label pattern is prose an author writes around the fields it interpolates - a quote in a
     * literal segment, or in a format, is interpolated verbatim into the {@code computeName} body,
     * where it ends the literal it is written into and fails the compile of every generated class of
     * the module (#7295, the #7241 class). The raw value stays for the surfaces that render it as text;
     * only the Java site reads the twin.
     *
     * @param part the label part
     */
    private static void resolveLabelPartLiterals(Map<String, Object> part) {
        if (part == null) {
            return;
        }
        String text = str(part, "text");
        if (text != null) {
            part.put("textJavaLiteral", JavaLiterals.escape(text));
        }
        String format = str(part, "format");
        if (format != null) {
            part.put("formatJavaLiteral", JavaLiterals.escape(format));
        }
    }

    /**
     * Resolves the lookup URLs a dependent widget needs at runtime. This runs as its own sweep so it
     * works regardless of property order - the trigger is always a dropdown, whose URL the property
     * pass has already built, but it may belong to another entity.
     *
     * @param entities every entity in the model
     */
    private static void resolveDependentWidgets(List<Map<String, Object>> entities) {
        for (Map<String, Object> entity : entities) {
            for (Map<String, Object> property : asMaps(entity.get("properties"))) {
                resolveDependsOn(property, entity, entities);
                resolveFollowsDays(property, entity);
                resolveWidgetLiterals(property);
                if (resolveNormalizeLiterals(property)) {
                    entity.put("hasNormalize", Boolean.TRUE);
                }
            }
        }
    }

    /**
     * Resolves where the form of a following date (intent {@code follows:}, issue #9210) reads its days
     * when they are on the record a to-one points at, and where the form of a to-one following another
     * to-one's target (#9326) reads it: that relation's lookup URL.
     *
     * @param property the property
     * @param entity the owning entity
     */
    private static void resolveFollowsDays(Map<String, Object> property, Map<String, Object> entity) {
        String relation = str(property, "followsDaysRelation");
        Map<String, Object> source = relation == null ? null : findProperty(entity, relation);
        if (source != null && truthy(source, "widgetDropdownControllerUrl")) {
            property.put("followsDaysControllerUrl", source.get("widgetDropdownControllerUrl"));
        }
        String through = str(property, "followsPathRelation");
        Map<String, Object> pathSource = through == null ? null : findProperty(entity, through);
        if (pathSource != null && truthy(pathSource, "widgetDropdownControllerUrl")) {
            property.put("followsPathControllerUrl", pathSource.get("widgetDropdownControllerUrl"));
        }
    }

    /**
     * Resolves the trigger and classifier lookup URLs of one dependent widget.
     *
     * @param property the property
     * @param entity the owning entity
     * @param entities every entity in the model
     */
    private static void resolveDependsOn(Map<String, Object> property, Map<String, Object> entity, List<Map<String, Object>> entities) {
        String dependsOnProperty = str(property, "widgetDependsOnProperty");
        if (dependsOnProperty == null) {
            return;
        }
        // A header-mediated trigger belongs to the document header, not to this item, so its URL has
        // to be resolved on the header entity.
        Map<String, Object> triggerOwner =
                isTrue(property, "widgetDependsOnHeader") ? findEntity(entities, str(property, "widgetDependsOnHeaderEntity")) : entity;
        Map<String, Object> trigger = triggerOwner == null ? null : findProperty(triggerOwner, dependsOnProperty);
        // Every property carries the lookup URL key, empty unless it is a relation, so an empty one
        // must leave the dependent widget's key unset rather than set it to nothing.
        if (trigger != null && truthy(trigger, "widgetDropdownControllerUrl")) {
            property.put("widgetDependsOnControllerUrl", trigger.get("widgetDropdownControllerUrl"));
        }
        resolveDependsOnTriggers(property, entity);
        // A conditional value whose path hops through a relation needs that relation's URL to fetch
        // the classifier record: the relation is either on this entity or on the document header.
        String valueBy = str(property, "widgetDependsOnValueBy");
        if (valueBy == null) {
            return;
        }
        String[] segments = valueBy.split("\\.", -1);
        Map<String, Object> hopOwner = null;
        String hopProperty = null;
        if (isTrue(property, "widgetDependsOnValueByHeader") && segments.length == 3) {
            hopOwner = findEntity(entities, str(property, "widgetDependsOnValueByHeaderEntity"));
            hopProperty = segments[1];
        } else if (!isTrue(property, "widgetDependsOnValueByHeader") && segments.length == 2) {
            hopOwner = entity;
            hopProperty = segments[0];
        }
        if (hopOwner == null || hopProperty == null) {
            return;
        }
        Map<String, Object> hop = findProperty(hopOwner, hopProperty);
        if (hop != null && truthy(hop, "widgetDropdownControllerUrl")) {
            property.put("widgetDependsOnValueByUrl", hop.get("widgetDropdownControllerUrl"));
        }
    }

    /**
     * A relation narrowed by several triggers (#9619): every trigger, the first one included, with the
     * URL its record is read from, as the JavaScript list the generated pages narrow the picker by
     * ({@code widgetDependsOnTriggers}). A trigger whose URL is unknown is left out, as a single
     * trigger without one is.
     *
     * @param property the property
     * @param entity the owning entity
     */
    private static void resolveDependsOnTriggers(Map<String, Object> property, Map<String, Object> entity) {
        List<Map<String, Object>> more = asMaps(property.get("widgetDependsOnMore"));
        if (more.isEmpty() || !truthy(property, "widgetDependsOnControllerUrl")) {
            return;
        }
        StringBuilder triggers = new StringBuilder("[");
        appendDependsOnTrigger(triggers, str(property, "widgetDependsOnProperty"), str(property, "widgetDependsOnControllerUrl"),
                str(property, "widgetDependsOnValueFrom"), str(property, "widgetDependsOnFilterBy"));
        for (Map<String, Object> trigger : more) {
            Map<String, Object> source = findProperty(entity, str(trigger, "property"));
            if (source != null && truthy(source, "widgetDropdownControllerUrl")) {
                appendDependsOnTrigger(triggers, str(trigger, "property"), str(source, "widgetDropdownControllerUrl"),
                        str(trigger, "valueFrom"), str(trigger, "filterBy"));
            }
        }
        property.put("widgetDependsOnTriggers", triggers.append(']')
                                                        .toString());
    }

    private static void appendDependsOnTrigger(StringBuilder triggers, String property, String url, String valueFrom, String filterBy) {
        triggers.append(triggers.length() == 1 ? "" : ", ")
                .append("{ property: '")
                .append(JsLiterals.escape(property))
                .append("', url: '")
                .append(JsLiterals.escape(url))
                .append("', valueFrom: '")
                .append(JsLiterals.escape(valueFrom))
                .append("', filterBy: '")
                .append(JsLiterals.escape(filterBy))
                .append("' }");
    }

    /**
     * Pre-renders the property's regular expression and static option filter as ready literals, so the
     * templates can emit them verbatim. Escaping them here rather than in the templates is what keeps a
     * backslash intact through both a JavaScript string and a Java one.
     *
     * @param property the property
     */
    private static void resolveWidgetLiterals(Map<String, Object> property) {
        String widgetPattern = str(property, "widgetPattern");
        if (widgetPattern != null && !widgetPattern.isEmpty()) {
            property.put("widgetPatternJs", "'" + JsLiterals.escape(widgetPattern) + "'");
            // The same expression as the body of a Java string literal, without the quotes: an
            // unescaped backslash would make the generated controller fail to compile, and the
            // client Java batch is all-or-nothing.
            property.put("widgetPatternJava", JavaLiterals.escape(widgetPattern));
        }
        if (property.get("widgetOptionsFilterBy") != null && property.containsKey("widgetOptionsFilterValue")) {
            String raw = String.valueOf(property.get("widgetOptionsFilterValue"));
            property.put("widgetOptionsFilterValueJs", raw.matches("-?\\d+(\\.\\d+)?") ? raw : "'" + JsLiterals.escape(raw) + "'");
        }
    }

    /**
     * Whether a property declares a {@code normalize:} (#7726) the generated repository applies: a
     * trim, characters to strip, an upper/lower case fold, {@code emptyToNull} (#8492), or a phone dial
     * prefix (#8920).
     *
     * @param property the property
     * @return true when the repository's {@code normalize} rewrites the property's value
     */
    private static boolean declaresNormalize(Map<String, Object> property) {
        Object strip = property.get("normalizeStrip");
        String caseFold = str(property, "normalizeCase");
        String dialPrefix = str(property, "normalizePhone");
        return "true".equals(str(property, "normalizeTrim")) || (strip != null && !strip.toString()
                                                                                        .isEmpty())
                || "upper".equals(caseFold) || "lower".equals(caseFold) || "true".equals(str(property, "normalizeEmptyToNull"))
                || (dialPrefix != null && !dialPrefix.isEmpty());
    }

    /**
     * Pre-renders a property's {@code normalize:} (#7726) for the templates: the characters it strips
     * as the body of a Java string literal ({@code normalizeStripJava}), and the whole step as a
     * JavaScript function ({@code normalizeJs}) the generated form applies on blur - the same
     * transforms, in the same order, as {@code org.eclipse.dirigible.sdk.db.Normalize} on the server.
     * The function is written so it can sit verbatim inside a double-quoted HTML attribute and inside a
     * JavaScript file: every character of the strip set outside a plain safe set is a {@code \\uXXXX}
     * escape. {@code emptyToNull} alone renders no function: the forms already send an emptied field as
     * null, so only the server has a blank to turn into NULL.
     *
     * @param property the property
     * @return whether the property normalizes anything
     */
    private static boolean resolveNormalizeLiterals(Map<String, Object> property) {
        if (!declaresNormalize(property)) {
            return false;
        }
        boolean trim = "true".equals(str(property, "normalizeTrim"));
        Object stripValue = property.get("normalizeStrip");
        String strip = stripValue == null ? null : stripValue.toString();
        String caseFold = str(property, "normalizeCase");
        boolean hasStrip = strip != null && !strip.isEmpty();
        boolean hasCase = "upper".equals(caseFold) || "lower".equals(caseFold);
        String dialPrefix = str(property, "normalizePhone");
        boolean hasPhone = dialPrefix != null && !dialPrefix.isEmpty();
        if (!trim && !hasStrip && !hasCase && !hasPhone) {
            return true;
        }
        StringBuilder js = new StringBuilder("((v) => typeof v === 'string' ? v");
        if (trim) {
            js.append(".trim()");
        }
        if (hasStrip) {
            property.put("normalizeStripJava", JavaLiterals.escape(strip));
            js.append(".split('').filter((c) => !'")
              .append(JsLiterals.attributeSafe(strip))
              .append("'.includes(c)).join('')");
        }
        if (hasPhone) {
            // #8920: 00<digits> -> +<digits> first, so the national rule never sees it.
            property.put("normalizePhoneJava", JavaLiterals.escape(dialPrefix));
            js.append(".replace(/^00/, '+').replace(/^0/, '")
              .append(JsLiterals.attributeSafe(dialPrefix))
              .append("')");
        }
        if (hasCase) {
            js.append("upper".equals(caseFold) ? ".toUpperCase()" : ".toLowerCase()");
        }
        js.append(" : v)");
        property.put("normalizeJs", js.toString());
        return true;
    }

    /**
     * Collects the perspectives the model's entities belong to, with the views registered under each.
     *
     * @param entities every entity in the model
     * @param parameters the generation parameters
     */
    private static void collectPerspectives(List<Map<String, Object>> entities, Map<String, Object> parameters) {
        Map<String, Object> perspectives = new LinkedHashMap<>();
        parameters.put("perspectives", perspectives);
        for (Map<String, Object> entity : entities) {
            String perspectiveName = str(entity, "perspectiveName");
            if (perspectiveName == null) {
                continue;
            }
            Map<String, Object> perspective = asMap(perspectives.get(perspectiveName));
            if (perspective == null) {
                perspective = new LinkedHashMap<>();
                perspective.put("views", new ArrayList<>());
                perspectives.put(perspectiveName, perspective);
            }
            perspective.put("name", perspectiveName);
            perspective.put("label", perspectiveName);
            // A key the entity does not carry is left out rather than set to null: the original assigns
            // an absent value, which drops the key from the serialized parameters entirely.
            carry(perspective, "header", entity, "perspectiveHeader");
            carry(perspective, "order", entity, "perspectiveOrder");
            carry(perspective, "navId", entity, "perspectiveNavId");
            carry(perspective, "icon", entity, "perspectiveIcon");
            carry(perspective, "role", entity, "perspectiveRole");
            ModelValues.asList(perspective.get("views"))
                       .add(entity.get("name"));
        }
    }

    /**
     * Collects the default read and write roles the model asks to be generated - each gate's own role,
     * its first (see {@link ModelValues#defaultRole}). A projection owns no table, and a report or
     * filter is read-only, so neither contributes a write role.
     *
     * @param entities every entity in the model
     * @param parameters the generation parameters
     */
    private static void collectRoles(List<Map<String, Object>> entities, Map<String, Object> parameters) {
        List<Object> roles = new ArrayList<>();
        parameters.put("roles", roles);
        for (Map<String, Object> entity : entities) {
            if (!isTrue(entity, "generateDefaultRoles")) {
                continue;
            }
            String type = str(entity, "type");
            if ("PROJECTION".equals(type)) {
                continue;
            }
            Map<String, Object> rolePair = new LinkedHashMap<>();
            rolePair.put("entityName", entity.get("name"));
            String roleRead = defaultRole(entity, "roleRead");
            if (roleRead != null) {
                rolePair.put("roleRead", roleRead);
            }
            String roleWrite = defaultRole(entity, "roleWrite");
            if (!"REPORT".equals(type) && !"FILTER".equals(type) && roleWrite != null) {
                rolePair.put("roleWrite", roleWrite);
            }
            roles.add(rolePair);
        }
    }

    /**
     * Copies a value under a new key, leaving the key out when the source does not carry it.
     *
     * @param target the target node
     * @param targetKey the key to write
     * @param source the source node
     * @param sourceKey the key to read
     */
    private static void carry(Map<String, Object> target, String targetKey, Map<String, Object> source, String sourceKey) {
        if (source.containsKey(sourceKey)) {
            target.put(targetKey, source.get(sourceKey));
        } else {
            target.remove(targetKey);
        }
    }

    /**
     * Finds the entity's first composition property, the one pointing at its parent.
     *
     * @param entity the entity
     * @return the property, or null when the entity is not a composition child
     */
    private static Map<String, Object> findCompositionProperty(Map<String, Object> entity) {
        for (Map<String, Object> property : asMaps(entity.get("properties"))) {
            if ("COMPOSITION".equals(str(property, "relationshipType"))) {
                return property;
            }
        }
        return null;
    }

    /**
     * Finds an entity by name.
     *
     * @param entities every entity in the model
     * @param name the entity name, may be null
     * @return the entity, or null
     */
    private static Map<String, Object> findEntity(List<Map<String, Object>> entities, String name) {
        if (name == null) {
            return null;
        }
        for (Map<String, Object> entity : entities) {
            if (name.equals(str(entity, "name"))) {
                return entity;
            }
        }
        return null;
    }

    /**
     * Finds a property of an entity by name.
     *
     * @param entity the entity
     * @param name the property name, may be null
     * @return the property, or null
     */
    static Map<String, Object> findProperty(Map<String, Object> entity, String name) {
        if (name == null) {
            return null;
        }
        for (Map<String, Object> property : asMaps(entity.get("properties"))) {
            if (name.equals(str(property, "name"))) {
                return property;
            }
        }
        return null;
    }

    /**
     * The display pattern of a float property: its own {@code widgetPattern}, else one with as many
     * decimals as its {@code dataScale} (#8701 - a scale-6 rate read 1.955834 as 1.96), else the
     * two-decimal default. Above two, the decimals are optional ({@code #}): a scale-6 quantity of 10
     * reads 10.00, not 10.000000, while 1.955834 keeps all six (#8878).
     *
     * @param property the property
     * @return the pattern
     */
    private static String floatPattern(Map<String, Object> property) {
        String widgetPattern = str(property, "widgetPattern");
        if (widgetPattern != null && !widgetPattern.isBlank()) {
            return widgetPattern;
        }
        Object rawScale = property.get("dataScale");
        double scale = rawScale == null || rawScale.toString()
                                                   .isBlank() ? Double.NaN : parseIntLenient(rawScale);
        if (Double.isNaN(scale) || scale < 0) {
            return DEFAULT_FLOAT_PATTERN;
        }
        if (scale == 0) {
            return FLOAT_PATTERN_INTEGER_PART;
        }
        int mandatory = (int) Math.min(scale, MANDATORY_FLOAT_DECIMALS);
        return FLOAT_PATTERN_INTEGER_PART + "." + "0".repeat(mandatory) + "#".repeat((int) scale - mandatory);
    }

    /**
     * Parses a leading integer the way the model's free-text length fields are read: an absent or empty
     * value counts as zero, a value with a trailing suffix keeps its leading digits, and a non-numeric
     * value yields not-a-number - which the scrub then drops.
     *
     * @param value the raw value
     * @return the parsed number, possibly {@link Double#NaN}
     */
    private static double parseIntLenient(Object value) {
        if (value instanceof Number number) {
            return Math.floor(number.doubleValue());
        }
        String text = value == null ? ""
                : value.toString()
                       .trim();
        if (text.isEmpty()) {
            return 0d;
        }
        int end = 0;
        if (end < text.length() && (text.charAt(end) == '+' || text.charAt(end) == '-')) {
            end++;
        }
        int digits = end;
        while (digits < text.length() && Character.isDigit(text.charAt(digits))) {
            digits++;
        }
        if (digits == end) {
            return Double.NaN;
        }
        return Double.parseDouble(text.substring(0, digits));
    }

    /**
     * The project and generation folder a projection's owner model lives in.
     *
     * @param project the owning project
     * @param genFolderName the owner's generation folder
     */
    private record ProjectionOwner(String project, String genFolderName) {

        /**
         * Reads the owner out of a referenced-model path. The last two segments are used rather than fixed
         * indices, so both the {@code /<project>/<model>.model} form and the older
         * {@code /<workspace>/<project>/<model>.model} one - still written by the entity editor and present
         * in every already-committed model - resolve identically.
         *
         * @param referencedModel the referenced model path
         * @return the owner, or null when the path is too short to name one
         */
        static ProjectionOwner of(String referencedModel) {
            if (referencedModel == null) {
                return null;
            }
            List<String> tokens = new ArrayList<>();
            for (String token : referencedModel.split("/", -1)) {
                if (!token.isEmpty()) {
                    tokens.add(token);
                }
            }
            if (tokens.size() < 2) {
                return null;
            }
            String file = tokens.get(tokens.size() - 1);
            int dot = file.indexOf('.');
            return new ProjectionOwner(tokens.get(tokens.size() - 2), dot >= 0 ? file.substring(0, dot) : file);
        }
    }

}
