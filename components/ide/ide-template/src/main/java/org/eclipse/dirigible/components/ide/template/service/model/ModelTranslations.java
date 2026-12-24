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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.eclipse.dirigible.components.ide.template.service.model.ModelValues.asMap;
import static org.eclipse.dirigible.components.ide.template.service.model.ModelValues.asMaps;
import static org.eclipse.dirigible.components.ide.template.service.model.ModelValues.str;
import static org.eclipse.dirigible.components.ide.template.service.model.ModelValues.strOr;

/**
 * Builds the translation catalogs a generation emits, and migrates the two model formats that
 * predate them.
 *
 * <p>
 * A catalog is keyed by a translation id derived from the label itself, so the same label always
 * resolves to the same key across regenerations. The catalog is nested under the model file's own
 * prefix, which keeps two models in one project from colliding.
 */
final class ModelTranslations {

    /** The suffix of an input control's error-message key ({@code t.<id>_error}). */
    static final String ERROR_SUFFIX = "_error";

    /** The suffix of the key of the line explaining an element ({@code t.<label id>_help}, #9196). */
    static final String HELP_SUFFIX = "_help";

    /**
     * Not instantiable.
     */
    private ModelTranslations() {}

    /**
     * Derives the translation id of a label by stripping the characters that are not allowed in a key.
     *
     * @param value the label
     * @return the translation id
     */
    static String translationId(String value) {
        return value.replace(" ", "")
                    .replace("_", "")
                    .replace(".", "")
                    .replace(":", "");
    }

    /**
     * Derives the catalog prefix from the model file's path - its file name, with the extension
     * separator turned into a hyphen.
     *
     * @param filePath the model file path
     * @return the catalog prefix
     */
    static String catalogPrefix(String filePath) {
        return filePath.substring(filePath.lastIndexOf('/') + 1)
                       .replace(" ", "")
                       .replace("_", "")
                       .replace(".", "-")
                       .replace(":", "");
    }

    /**
     * The entity-model catalog's sub-object the check and picker-rule messages live under (issue
     * #7611): {@code <prefix>.checks.<key>}.
     */
    static final String CHECKS_CATALOG = "checks";

    /**
     * The suffix of a field's help line in the {@code t} section: {@code <COLUMN>_description} (#9495).
     */
    static final String DESCRIPTION_SUFFIX = "_description";

    /** The {@code t} entry of the application's title, which the shell's header shows (#9495). */
    static final String APP_TITLE_KEY = "appTitle";

    /** The {@code t} entry of the application's description, under its title in the header (#9495). */
    static final String APP_DESCRIPTION_KEY = "appDescription";

    /** The entity-model catalog's sub-object the record-page banner texts live under (#8371). */
    static final String BANNERS_CATALOG = "banners";

    /** The entity-model catalog's sub-object the notify blocks' mail texts live under (#8787). */
    static final String MAIL_CATALOG = "mail";

    /**
     * The fully qualified i18next key of an entry of this model's catalog -
     * {@code <project>:<catalog prefix>.<path>}, the form the generated views pass to {@code T()} and
     * the generated server code resolves a check message by.
     *
     * @param parameters the generation parameters (project name and model file path)
     * @param path the entry's path inside the catalog
     * @return the key; without a project or a file path (a bare render), the path alone
     */
    static String catalogKey(Map<String, Object> parameters, String path) {
        String project = str(parameters, "projectName");
        String filePath = str(parameters, "filePath");
        if (project == null || filePath == null) {
            return path;
        }
        return project + ":" + catalogPrefix(filePath) + "." + path;
    }

    /**
     * The model's own catalog, {@code <project>:<catalog prefix>} - the root a generated repository
     * resolves its delete refusals under (dirigible #8569).
     *
     * @param parameters the generation parameters (project name and model file path)
     * @return the catalog; {@code null} without a project or a file path (a bare render)
     */
    static String catalog(Map<String, Object> parameters) {
        String project = str(parameters, "projectName");
        String filePath = str(parameters, "filePath");
        return project == null || filePath == null ? null : project + ":" + catalogPrefix(filePath);
    }

    /**
     * The default-language texts of a delete refusal (dirigible #8569), by their key under the
     * catalog's {@code checks}, in catalog order: the sentence naming every kind of referencing record,
     * the way one kind is written into it, the sentence for references no delete rule counts, and the
     * sentence refusing a master that still has composition children (dirigible #8635), and the one
     * refusing a child under a leaf that leafOnly relations reference (dirigible #7826). They are the
     * ones {@code org.eclipse.dirigible.sdk.db.DeleteRefusals} falls back to, written into the en-US
     * catalog for a translator to copy into another language's. The two that carry a {@code {count}}
     * are written in their plural forms, {@code _one} / {@code _other}, as i18next names them
     * (dirigible #8777): a language that has more forms adds its own ({@code _few}, {@code _many}).
     */
    static final List<Map.Entry<String, String>> DELETE_REFUSAL_MESSAGES = List.of( //
            Map.entry("deleteReferenced",
                    "This {entity} is referenced by these records and cannot be deleted:\n{references}\nRemove or change the links in these records, then try deleting again."), //
            Map.entry("deleteReference_one", "{count} {label} record"), //
            Map.entry("deleteReference_other", "{count} {label} records"), //
            Map.entry("deleteReferencedByOthers", "This {entity} is referenced by other records and cannot be deleted"), //
            Map.entry("deleteHasChildren_one", "This {entity} still has {count} {children} record - delete it first"), //
            Map.entry("deleteHasChildren_other", "This {entity} still has {count} {children} records - delete those first"), //
            Map.entry("leafReferenced", "This {entity} is referenced as a leaf by {references} and cannot be given a child"));

    /**
     * The default-language texts of the refusals of one property's value (dirigible #8596) - a required
     * value left out, a too long text, a value off its pattern, a repeated unique value, a to-one
     * naming no record (#8978) - by their key under the catalog's {@code checks}. They are the ones
     * {@code org.eclipse.dirigible.sdk.db.FieldRefusals} falls back to, written into the en-US catalog
     * for a translator to copy into another language's.
     */
    static final List<Map.Entry<String, String>> FIELD_REFUSAL_MESSAGES = List.of( //
            Map.entry("fieldRequired", "The '{label}' property is required"), //
            Map.entry("fieldTooLong", "The '{label}' exceeds the maximum length of {length}"), //
            Map.entry("fieldPattern", "The value of '{label}' does not match the required pattern '{pattern}'"), //
            Map.entry("fieldDuplicate", "{entity} with this '{label}' already exists"), //
            Map.entry("fieldReferenceMissing", "{label} {id} does not exist"));

    /**
     * The default-language texts of the refusal of a {@code single: { onConflict: refuse }} flag
     * another record holds (dirigible #8101) - fleet-wide, and within the flag's {@code per:} scope -
     * by their key under the catalog's {@code checks}: the ones
     * {@code org.eclipse.dirigible.sdk.db.FieldRefusals} falls back to, written into the en-US catalog
     * of a model that declares such a flag, for a translator to copy into another language's.
     */
    static final List<Map.Entry<String, String>> SINGLE_TAKEN_MESSAGES = List.of( //
            Map.entry("fieldSingleTaken", "Another {entity} is already '{label}'"), //
            Map.entry("fieldSingleTakenInScope", "Another {entity} is already '{label}' for this {scope}"));

    /**
     * The default-language text of the refusal to leave a {@code single: { required: true }} flag
     * without a holder (dirigible #8700), by its key under the catalog's {@code checks}: the one
     * {@code org.eclipse.dirigible.sdk.db.FieldRefusals} falls back to, written into the en-US catalog
     * of a model that declares such a flag, for a translator to copy into another language's.
     */
    static final Map.Entry<String, String> SINGLE_REQUIRED_MESSAGE =
            Map.entry("fieldSingleRequired", "One {entity} must stay '{label}' - mark another one '{label}' first");

    /**
     * The default-language text of the refusal of a value that is no IBAN (dirigible #8302), by its key
     * under the catalog's {@code checks}: written only into the catalog of a model with a
     * {@code format: iban} field, so every other model's catalog stays as it was.
     */
    static final Map.Entry<String, String> IBAN_REFUSAL_MESSAGE = Map.entry("fieldIban", "The value of '{label}' is not a valid IBAN");

    /**
     * The default-language texts of the refusals of a value that is no month or no ISO week (dirigible
     * #8328), keyed by the widget of the field they refuse: written only into the catalog of a model
     * with such a field, so every other model's catalog stays as it was.
     */
    static final Map<String, Map.Entry<String, String>> CALENDAR_REFUSAL_MESSAGES =
            Map.of("MONTH", Map.entry("fieldMonth", "The value of '{label}' is not a month of the form YYYY-MM"), "WEEK",
                    Map.entry("fieldWeek", "The value of '{label}' is not a week of the form YYYY-Www"));

    /**
     * The default-language texts of a create-from's refusals (dirigible #8646) - a source the report it
     * reads cannot be run for, no row qualifying, a refused target line's source row, a report value
     * the target cannot hold - by their key under the catalog's {@code checks}. They are the ones
     * {@code org.eclipse.dirigible.sdk.db.GenerateRefusals} falls back to, written into the en-US
     * catalog for a translator to copy into another language's.
     */
    static final List<Map.Entry<String, String>> GENERATE_REFUSAL_MESSAGES = List.of( //
            Map.entry("generateReportValueMissing", "{entity} [{id}] has no {property}, which report {report} is run with as {parameter}"), //
            Map.entry("generateNothingQualifies", "no row of report {report} qualifies for {action}, so there is nothing to generate"), //
            Map.entry("generateNoItemQualifies",
                    "no {item} row of the {entity} qualifies for {action}, so the {target} would have no lines"), //
            Map.entry("generateNoReportRowQualifies",
                    "no row of report {report} qualifies for {action}, so the {target} would have no lines"), //
            Map.entry("generateFromItem", "{message} (from {item} [{id}])"), //
            Map.entry("generateReportValueTooLarge", "report column [{column}] holds [{value}], too large to be read exactly"), //
            Map.entry("generateReportValueNotWhole", "report column [{column}] holds [{value}], which is not a whole number"), //
            Map.entry("generateReportValueRounding",
                    "report column [{column}] holds [{value}], which a field of {scale} decimal places cannot hold without rounding"), //
            Map.entry("generateAlreadyGeneratedRows",
                    "{action} already generated {count} {target} rows from this {entity} - undo them before running it again"), //
            Map.entry("generateAlreadyGeneratedDocument",
                    "{action} already generated {target} [{id}] from this {entity} - undo it before running it again"), //
            Map.entry("generateNothingToUndo", "{action} has generated no {target} from this {entity} - there is nothing to undo"), //
            Map.entry("generateNothingLiveToUndo", "{action} has generated no live {target} from this {entity} - there is nothing to undo"), //
            Map.entry("generateAlreadyReversed", "{target} [{id}] is already reversed by [{reversal}] - post that reversal"), //
            Map.entry("generateReversalStatus", "{target} [{id}] is not in a status its reversal accepts ({allowed}) - it is {status}"));

    /**
     * The default-language texts of the refusals about a record as a whole (dirigible #8775), by
     * feature: each group is written into the en-US catalog only for a model that declares the feature,
     * so every other model's catalog stays as it was. They are the ones
     * {@code org.eclipse.dirigible.sdk.db.RecordRefusals} and {@code FieldRefusals} fall back to; the
     * platform catalog ({@code application-core/i18n/<locale>/generated.json}) translates them.
     */
    static final List<Map.Entry<String, String>> STATUS_ACTION_MESSAGES = List.of( //
            Map.entry("actionStatusNotAllowed", "{action} is allowed only from {allowed} - this {entity} is {status}"), //
            Map.entry("actionGuardNotMet", "{action} is not possible for this {entity} in its current state"), //
            Map.entry("actionAlreadyGenerated", "{action} was already generated from this {entity}"));

    /** The refusals of a status move a {@code lifecycle:} does not declare (dirigible #8775). */
    static final List<Map.Entry<String, String>> LIFECYCLE_MESSAGES = List.of( //
            Map.entry("lifecycleNoStatus", "This {entity} is {status} and cannot be left without a status"), //
            Map.entry("lifecycleMove", "This {entity} cannot move from {from} to {to} - that is not a step its lifecycle allows"), //
            Map.entry("lifecycleStart", "A new {entity} starts at {initial}, not at {status}"));

    /** The refusal of a write a roll-up's capacity cannot take, for a guard with no message. */
    static final Map.Entry<String, String> CAPACITY_MESSAGE = Map.entry("capacityExceeded",
            "The {parent} capacity is exceeded: capacity {capacity}, already consumed {sum}, requested {requested}");

    /** The refusals of a change to a locked record or to the detail of a locked master. */
    static final List<Map.Entry<String, String>> LOCK_MESSAGES = List.of( //
            Map.entry("recordAppendOnly", "This {entity} is append-only - records can neither be edited nor deleted"), //
            Map.entry("recordImmutable", "This {entity} is immutable in its current status - corrections go through the workflow"), //
            Map.entry("recordPeriodClosed", "The {period} covering this date is closed - book the correction in an open period"), //
            Map.entry("masterAppendOnly", "This {entity} belongs to an append-only {master} and can no longer be changed"), //
            Map.entry("masterImmutable",
                    "The {master} of this {entity} is immutable in its current status - corrections go through the workflow"), //
            Map.entry("masterPeriodClosed", "The {period} covering this {master} is closed - book the correction in an open period"));

    /** The refusal of a period register's row whose window overlaps another (dirigible #8944). */
    static final Map.Entry<String, String> PERIOD_OVERLAP_MESSAGE = Map.entry("periodOverlap",
            "The {period} {start} - {end} overlaps {period} {other} ({otherStart} - {otherEnd}) - a date can fall in only one {period}");

    /**
     * The refusal of a derived total its column cannot hold (dirigible #8096, #9491): the field by its
     * label, the total and the column's maximum as values, so no model-specific word is in the text.
     */
    static final Map.Entry<String, String> OVERFLOW_MESSAGE =
            Map.entry("fieldOverflow", "'{label}' would become {value}, more than the {max} it can hold");

    /**
     * The refusals of the slot picker's promise (dirigible #8097, #9491): a start on a closed weekday,
     * outside the opening hours, off the step grid; the entity by its label.
     */
    static final List<Map.Entry<String, String>> SLOT_MESSAGES = List.of( //
            Map.entry("slotsClosed", "{entity} slots are closed on this day"), //
            Map.entry("slotsHours", "{entity} slots run from {open} to {close}"), //
            Map.entry("slotsGrid", "{entity} slots start every {step} minutes from {open}"));

    /** The refusal of a slot another record holds, for slots booked by the entity alone. */
    static final Map.Entry<String, String> SLOT_BOOKED_MESSAGE = Map.entry("slotsBooked", "This {entity} slot is already booked");

    /** The refusal of a slot another record holds for the same resource. */
    static final Map.Entry<String, String> SLOT_BOOKED_FOR_MESSAGE =
            Map.entry("slotsBookedFor", "This {entity} slot is already booked for this {resource}");

    /** The refusal of a direct edit of a workflow-owned status. */
    static final Map.Entry<String, String> WORKFLOW_OWNED_MESSAGE =
            Map.entry("fieldWorkflowOwned", "'{label}' changes through the workflow, not a direct edit");

    /**
     * The refusal of an edit of a translated value in the language it is translated into (dirigible
     * #9597), for a model with a multilingual entity.
     */
    static final Map.Entry<String, String> TRANSLATED_MESSAGE =
            Map.entry("fieldTranslated", "'{label}' is translated and cannot be changed in this language");

    /**
     * The refusal of a proposal of an assistant that sets a value its person may not write, for a model
     * with a proposing tool over a role-scoped property.
     */
    static final Map.Entry<String, String> PROPOSAL_NOT_ALLOWED_MESSAGE = Map.entry("fieldProposalNotAllowed",
            "This proposal sets '{label}', which you are not allowed to change, so nothing of it was written");

    /** The refusal of the delete of a record whose process is still running. */
    static final Map.Entry<String, String> IN_FLOW_MESSAGE =
            Map.entry("recordInFlow", "This {entity} is still in its {process} flow - complete or cancel it before deleting");

    /** The refusals of a process restart (dirigible #9061). */
    static final List<Map.Entry<String, String>> RESTART_MESSAGES = List.of( //
            Map.entry("restartRunning", "This {entity} is still in its {process} flow - cancel it before restarting"), //
            Map.entry("restartCompleted", //
                    "This {entity} has already completed its {process} flow - a restart would run it again over the finished record"), //
            Map.entry("restartConditionNotMet", "This {entity} does not meet the condition the {process} flow starts on"));

    /** The refusals of a share link that cannot be made. */
    static final List<Map.Entry<String, String>> SHARE_MESSAGES = List.of( //
            Map.entry("shareNotShareable", "This {entity} cannot be shared in its current state"), //
            Map.entry("shareSwitchedOff", "Sharing documents through a link is switched off"), //
            Map.entry("shareNoIssuedCopy",
                    "This {entity} has no issued copy yet - a link serves the stored copy, which is minted when the document is issued"));

    /** The refusal of a {@code leafOnly} reference to a record with children. */
    static final Map.Entry<String, String> LEAF_ONLY_MESSAGE =
            Map.entry("fieldLeafOnly", "The '{label}' must reference a leaf {target} - the selected one has children");

    /**
     * The refusals of a required, read-only following relation that finds no record (dirigible #9475).
     */
    static final List<Map.Entry<String, String>> FOLLOWS_MESSAGES = List.of( //
            Map.entry("fieldFollowsNoMatch", "No {target} corresponds to the '{label}' {value}"), //
            Map.entry("fieldFollowsNone", "The selected '{label}' has no {target}"));

    /** The refusal of a multi-select value that is not the chosen ids. */
    static final Map.Entry<String, String> SELECTION_MESSAGE =
            Map.entry("fieldSelection", "The '{label}' selection must be the chosen ids, comma-separated");

    /**
     * The catalog key of a check's message (issue #7611): the one the generator recorded, or - for a
     * model written before it did - the same derivation it uses, the check's kind and position in its
     * entity's list.
     *
     * @param entity the entity
     * @param check the check
     * @param index the check's position in the entity's {@code checks}
     * @return the key, relative to the catalog's {@code checks} sub-object
     */
    static String checkMessageKey(Map<String, Object> entity, Map<String, Object> check, int index) {
        String key = str(check, "messageKey");
        if (key != null && !key.isBlank()) {
            return key;
        }
        return str(entity, "name") + "_" + str(check, "kind") + "_" + index;
    }

    /**
     * The catalog key of a business key's ({@code unique:}) message (issue #7611).
     *
     * @param entity the entity
     * @param constraint the unique constraint
     * @return the key, relative to the catalog's {@code checks} sub-object; {@code null} without a
     *         message or a name
     */
    static String uniqueMessageKey(Map<String, Object> entity, Map<String, Object> constraint) {
        String name = str(constraint, "name");
        String message = str(constraint, "message");
        if (name == null || name.isBlank() || message == null || message.isBlank()) {
            return null;
        }
        return str(entity, "name") + "_unique_" + name.replaceAll("[^A-Za-z0-9_]", "_");
    }

    /**
     * The catalog key of a roll-up guard's authored {@code message:} (dirigible #8775):
     * {@code <Entity>_rollupGuard_<FK>_<capacity field>} - one per guard, since an entity may be
     * guarded by several roll-ups.
     *
     * @param entity the guarded child entity
     * @param guard the guard
     * @return the key, relative to the catalog's {@code checks} sub-object; {@code null} when the guard
     *         carries no message
     */
    static String rollupGuardMessageKey(Map<String, Object> entity, Map<String, Object> guard) {
        String message = str(guard, "message");
        if (message == null || message.isBlank()) {
            return null;
        }
        return str(entity, "name") + "_rollupGuard_" + str(guard, "fkProperty") + "_" + str(guard, "capacityField");
    }

    /**
     * The catalog key of the refusal a junction's {@code checks: agree} raises on the record it links
     * (dirigible #8775): {@code <Entity>_agreeGuard_<junction>_<FK>}.
     *
     * @param entity the linked record's entity
     * @param guard the agree guard
     * @return the key, relative to the catalog's {@code checks} sub-object
     */
    static String agreeGuardMessageKey(Map<String, Object> entity, Map<String, Object> guard) {
        return str(entity, "name") + "_agreeGuard_" + str(guard, "referencingEntity") + "_" + str(guard, "fkProperty");
    }

    /**
     * The flags that fix a property, each with its default-language refusal in {@code <flag>Message}.
     */
    static final List<String> FIXED_FLAGS = List.of("fixedAfterCreate", "fixedWhenReferenced");

    /**
     * The catalog key of a fixed property's refusal: {@code fixedAfterCreate} - a to-one relation
     * (issue #7903) or a field (#8363) - under {@code <Entity>_fixed_<Property>}, and
     * {@code fixedWhenReferenced} (#8194) under {@code <Entity>_fixedWhenReferenced_<Property>}.
     *
     * @param entity the entity
     * @param property the fixed property (a field, or a relation's FK)
     * @param flag one of {@link #FIXED_FLAGS}
     * @return the key, relative to the catalog's {@code checks} sub-object; {@code null} when the
     *         property does not carry the flag or carries no message
     */
    static String fixedMessageKey(Map<String, Object> entity, Map<String, Object> property, String flag) {
        String message = str(property, flag + "Message");
        if (!ModelValues.isTrue(property, flag) || message == null || message.isBlank()) {
            return null;
        }
        String infix = "fixedAfterCreate".equals(flag) ? "_fixed_" : "_" + flag + "_";
        return str(entity, "name") + infix + str(property, "name");
    }

    /**
     * The catalog key of a tree edge's cycle refusal (intent {@code tree: true} or the
     * {@code hierarchy:} edge, #7988): {@code <Entity>_tree_<Property>}.
     *
     * @param entity the entity
     * @param property the tree edge's FK property
     * @return the key, relative to the catalog's {@code checks} sub-object
     */
    static String treeMessageKey(Map<String, Object> entity, Map<String, Object> property) {
        return str(entity, "name") + "_tree_" + str(property, "name");
    }

    /**
     * The catalog key of the message a value off a property's {@code pattern} is refused with (intent
     * {@code patternMessage:}, #7749).
     *
     * @param entity the entity
     * @param property the property
     * @return the key, relative to the catalog's {@code checks} sub-object; {@code null} when the
     *         property has no pattern or no message for it
     */
    static String patternMessageKey(Map<String, Object> entity, Map<String, Object> property) {
        String message = str(property, "widgetPatternMessage");
        if (!ModelValues.truthy(property, "widgetPattern") || message == null || message.isBlank()) {
            return null;
        }
        return str(entity, "name") + "_pattern_" + str(property, "name");
    }

    /**
     * Whether the repository holds a user write to the slot picker's promise (#8097): the entity has a
     * slots view whose start is a timestamp - a date start has no time to place on the grid, and the
     * picker never marks one booked.
     *
     * @param entity the entity
     * @return whether the entity's slots are checked
     */
    static boolean hasSlotRules(Map<String, Object> entity) {
        return "true".equals(str(entity, "slotsView")) && isTimestamp(entity, str(entity, "slotStartProperty"));
    }

    private static boolean isTimestamp(Map<String, Object> entity, String propertyName) {
        for (Map<String, Object> property : asMaps(entity.get("properties"))) {
            if (propertyName != null && propertyName.equals(str(property, "name"))) {
                return "java.time.Instant".equals(ModelDataTypes.parse(str(property, "dataType"))
                                                                .javaClass());
            }
        }
        return false;
    }

    /**
     * Derives the path a catalog is written to.
     *
     * @param filePath the model file path
     * @return the project-relative catalog path
     */
    static String catalogPath(String filePath) {
        return "i18n/en-US/" + filePath.substring(filePath.lastIndexOf('/') + 1) + ".json";
    }

    /**
     * The key of an input control's own texts: its {@code id}, which the form builder requires of every
     * input control (#8786). Its label is {@code t.<id>} and its error message {@code t.<id>_error}, so
     * renaming the label keeps its translations and two fields with one label are translated apart.
     * Every other element - a header, a paragraph, a button, an option of a select - is keyed by its
     * text, and so is an input control without an id.
     *
     * @param element a form element
     * @return the key, or {@code null} when the element is keyed by its text
     */
    static String inputControlKey(Map<String, Object> element) {
        Object controlId = element.get("controlId");
        Object id = element.get("id");
        if (!(controlId instanceof String control) || !control.startsWith("input-") || id == null || id.toString()
                                                                                                       .isBlank()) {
            return null;
        }
        return translationId(id.toString());
    }

    /**
     * Collects every label and error message in a form model, replacing each with a reference to its
     * translation id. The model is annotated in place, so the rendered form points at the catalog.
     *
     * @param node the model, or any node of it
     * @return the collected translations
     */
    static Map<String, Object> formTranslations(Object node) {
        Map<String, Object> translations = new LinkedHashMap<>();
        collectFormTranslations(node, translations);
        return translations;
    }

    /**
     * Walks one node of a form model.
     *
     * @param node the node
     * @param translations the catalog being built
     */
    private static void collectFormTranslations(Object node, Map<String, Object> translations) {
        if (node instanceof List<?> list) {
            for (Object element : list) {
                collectFormTranslations(element, translations);
            }
            return;
        }
        Map<String, Object> map = asMap(node);
        if (map == null) {
            return;
        }
        String controlKey = inputControlKey(map);
        for (Map.Entry<String, Object> entry : new ArrayList<>(map.entrySet())) {
            String key = entry.getKey();
            Object value = entry.getValue();
            boolean translatable = "label".equals(key) || "errorMessage".equals(key);
            if (translatable && value != null && !"".equals(value)) {
                boolean error = "errorMessage".equals(key);
                String id = controlKey == null ? translationId(value.toString()) : controlKey + (error ? ERROR_SUFFIX : "");
                translations.put(id, value);
                map.put(error ? "errorTranslation" : "translation", id);
            } else if (!translatable && (value instanceof Map || value instanceof List)) {
                collectFormTranslations(value, translations);
            }
        }
        // The line explaining an element (a task-form action's `help`, #9196) is keyed beside the label
        // it explains, so the two are translated together; an element without a label has no key to
        // sit beside and keeps its text.
        Object help = map.get("help");
        Object label = map.get("label");
        if (help instanceof String text && !text.isEmpty() && label != null && !"".equals(label)) {
            String id = (controlKey == null ? translationId(label.toString()) : controlKey) + HELP_SUFFIX;
            translations.put(id, text);
            map.put("helpTranslation", id);
        }
    }

    /**
     * Collects a report's own label, its description and its column labels. The description is keyed
     * separately so it is localized too, and a report-attached dashboard widget contributes its tile
     * label.
     *
     * @param report the report model
     * @return the collected translations
     */
    static Map<String, Object> reportTranslations(Map<String, Object> report) {
        Map<String, Object> translations = new LinkedHashMap<>();
        translations.put(str(report, "tId"), report.get("label"));
        String descriptionId = str(report, "descriptionTId");
        if (descriptionId != null && ModelValues.truthy(report, "description")) {
            translations.put(descriptionId, report.get("description"));
        }
        for (Map<String, Object> column : asMaps(report.get("columns"))) {
            translations.put(str(column, "tId"), column.get("label"));
        }
        for (Map<String, Object> parameter : asMaps(report.get("parameters"))) {
            translations.put(str(parameter, "tId"), parameter.get("label"));
        }
        Map<String, Object> widget = asMap(report.get("widget"));
        if (widget != null && widget.get("tId") != null) {
            translations.put(str(widget, "tId"), strOr(widget, "label", str(report, "label")));
        }
        return translations;
    }

    /**
     * Fills the entity-model catalog: the entities' singular and plural display names, their property
     * labels, the dashboard widget labels, the custom action and process task labels, and the notify
     * blocks' mail texts.
     *
     * @param model the entity model
     * @param catalog the parsed catalog to fill, as loaded from the template
     */
    static void fillEntityCatalog(Map<String, Object> model, Map<String, Object> catalog) {
        Map<String, Object> texts = asMap(catalog.get("t"));
        if (texts == null) {
            texts = new LinkedHashMap<>();
            catalog.put("t", texts);
        }
        for (Map<String, Object> entity : asMaps(model.get("entities"))) {
            String dataName = str(entity, "dataName");
            String name = str(entity, "name");
            if (dataName != null && name != null) {
                // The singular name feeds the form captions and the "New X" actions, the plural one
                // the sidebar entries and the list titles. A model that carries its own labels wins;
                // a hand-authored one gets them derived here.
                texts.put(dataName, entityLabel(entity));
                texts.put(dataName + "_plural", entityPluralLabel(entity));
            }
            collectPropertyLabels(asMaps(entity.get("properties")), texts);
            // A collection column's header (a `list:` collection path, dirigible #8295) translates
            // like any other column's.
            collectPropertyLabels(asMaps(entity.get("collectionColumns")), texts);
            collectMasterPropertyLabels(asMap(entity.get("masterProperties")), texts);
        }
        // The application's own title and description (#9495), which the shell's header shows.
        if (ModelValues.truthy(model, "title") && !str(model, "title").isBlank()) {
            texts.put(APP_TITLE_KEY, model.get("title"));
        }
        if (ModelValues.truthy(model, "description") && !str(model, "description").isBlank()) {
            texts.put(APP_DESCRIPTION_KEY, model.get("description"));
        }
        for (Map<String, Object> widget : asMaps(model.get("widgets"))) {
            if (widget.get("tId") != null) {
                texts.put(str(widget, "tId"), strOr(widget, "label", str(widget, "name")));
            }
        }
        Map<String, Object> checkMessages = checkMessages(model);
        if (!checkMessages.isEmpty()) {
            catalog.put(CHECKS_CATALOG, checkMessages);
        }
        // A record-page banner's sentence (#8371), under `banners.<Entity><n>`: translated, then filled.
        Map<String, Object> bannerTexts = new LinkedHashMap<>();
        for (Map<String, Object> entity : asMaps(model.get("entities"))) {
            for (Map<String, Object> banner : asMaps(entity.get("banners"))) {
                String key = str(banner, "key");
                String text = str(banner, "text");
                if (key != null && text != null && !text.isBlank()) {
                    bannerTexts.put(key, text);
                }
            }
        }
        if (!bannerTexts.isEmpty()) {
            catalog.put(BANNERS_CATALOG, bannerTexts);
        }
        // Per-record custom action labels and BPM user-task labels live under their own sub-objects,
        // because the views resolve them through those namespaces.
        Map<String, Object> customActionLabels = asMap(model.get("customActionLabels"));
        if (customActionLabels != null) {
            catalog.put("actions", new LinkedHashMap<>(customActionLabels));
        }
        // A create-from dialog's own texts (#9197), nested by action name exactly as its descriptor's
        // `texts` key reads them: description, submit and help.<Property>.
        Map<String, Object> customActionTexts = asMap(model.get("customActionTexts"));
        if (customActionTexts != null) {
            catalog.put("actionTexts", new LinkedHashMap<>(customActionTexts));
        }
        Map<String, Object> processTaskLabels = asMap(model.get("processTaskLabels"));
        if (processTaskLabels != null) {
            catalog.put("processes", new LinkedHashMap<>(processTaskLabels));
        }
        // The notify blocks' subjects and bodies (#8787), nested by call site exactly as the generated
        // senders resolve them, so a mail is translated in its recipient's language.
        Map<String, Object> mailTexts = asMap(model.get("mailTexts"));
        if (mailTexts != null) {
            catalog.put(MAIL_CATALOG, new LinkedHashMap<>(mailTexts));
        }
        // The texts the postings and create-froms write into records (#9697), under the sections the
        // generated code resolves them by (postings, generates), so a record's text is written in the
        // application's language.
        Map<String, Object> writtenTexts = asMap(model.get("writtenTexts"));
        if (writtenTexts != null) {
            writtenTexts.forEach(catalog::put);
        }
    }

    /**
     * Collects the user-facing messages of the entities' checks, business keys, picker rules (issue
     * #7611), fixed relations (#7903), bounded derived totals (#8096), field pattern messages (#7749),
     * delete refusals (#8569), create-from refusals (#8646), IBAN refusals (#8302) and month / week
     * refusals (#8328), in the default language, keyed as the generated code resolves them - so a
     * language catalog translates a refusal, a warning or a picker hint exactly as it translates a
     * label.
     *
     * @param model the entity model
     * @return key to default-language message, in model order
     */
    static Map<String, Object> checkMessages(Map<String, Object> model) {
        Map<String, Object> messages = new LinkedHashMap<>();
        List<Map<String, Object>> entities = asMaps(model.get("entities"));
        if (!entities.isEmpty()) {
            DELETE_REFUSAL_MESSAGES.forEach(message -> messages.put(message.getKey(), message.getValue()));
            FIELD_REFUSAL_MESSAGES.forEach(message -> messages.put(message.getKey(), message.getValue()));
            if (hasSingleFlag(entities, "refuse")) {
                SINGLE_TAKEN_MESSAGES.forEach(message -> messages.put(message.getKey(), message.getValue()));
            }
            if (hasSingleFlag(entities, "required")) {
                messages.put(SINGLE_REQUIRED_MESSAGE.getKey(), SINGLE_REQUIRED_MESSAGE.getValue());
            }
            GENERATE_REFUSAL_MESSAGES.forEach(message -> messages.put(message.getKey(), message.getValue()));
            recordRefusalMessages(entities, messages);
        }
        // A create-from's authored refusal sentences (#8646), keyed by the intent.
        Map<String, Object> generateRefusals = asMap(model.get("generateRefusals"));
        if (generateRefusals != null) {
            messages.putAll(generateRefusals);
        }
        for (Map<String, Object> entity : entities) {
            int index = -1;
            for (Map<String, Object> check : asMaps(entity.get("checks"))) {
                index++;
                String message = str(check, "message");
                if (message != null && !message.isBlank()) {
                    messages.put(checkMessageKey(entity, check, index), message);
                }
            }
            for (Map<String, Object> constraint : asMaps(entity.get("uniqueConstraints"))) {
                String key = uniqueMessageKey(entity, constraint);
                if (key != null) {
                    messages.put(key, constraint.get("message"));
                }
            }
            for (Map<String, Object> guard : asMaps(entity.get("rollupGuards"))) {
                String key = rollupGuardMessageKey(entity, guard);
                if (key != null) {
                    messages.put(key, guard.get("message"));
                }
            }
            for (Map<String, Object> guard : asMaps(entity.get("agreeGuards"))) {
                if (ModelValues.truthy(guard, "message")) {
                    messages.put(agreeGuardMessageKey(entity, guard), guard.get("message"));
                }
            }
            for (Map<String, Object> property : asMaps(entity.get("properties"))) {
                for (String flag : FIXED_FLAGS) {
                    String fixedKey = fixedMessageKey(entity, property, flag);
                    if (fixedKey != null) {
                        messages.put(fixedKey, property.get(flag + "Message"));
                    }
                }
                String treeMessage = str(property, "treeEdgeMessage");
                if (ModelValues.isTrue(property, "treeEdge") && treeMessage != null && !treeMessage.isBlank()) {
                    messages.put(treeMessageKey(entity, property), treeMessage);
                }
                if ("IBAN".equals(str(property, "inputFormat"))) {
                    messages.put(IBAN_REFUSAL_MESSAGE.getKey(), IBAN_REFUSAL_MESSAGE.getValue());
                }
                Map.Entry<String, String> calendarRefusal = CALENDAR_REFUSAL_MESSAGES.get(String.valueOf(property.get("widgetType")));
                if (calendarRefusal != null) {
                    messages.put(calendarRefusal.getKey(), calendarRefusal.getValue());
                }
                String patternKey = patternMessageKey(entity, property);
                if (patternKey != null) {
                    messages.put(patternKey, property.get("widgetPatternMessage"));
                }
                String pickable = str(property, "widgetPickable");
                if (pickable == null || !pickable.contains("\"messageKey\"")) {
                    continue;
                }
                Map<String, Object> rule = ModelJson.parseObject(pickable);
                if (rule.get("messageKey") instanceof String key && rule.get("message") instanceof String message && !message.isBlank()) {
                    messages.put(key, message);
                }
            }
        }
        return messages;
    }

    /**
     * Writes the record refusals (dirigible #8775) of the features the model declares - see
     * {@link #STATUS_ACTION_MESSAGES} and the groups after it.
     *
     * @param entities the model's entities
     * @param messages the catalog's check messages being filled
     */
    private static void recordRefusalMessages(List<Map<String, Object>> entities, Map<String, Object> messages) {
        boolean status = false;
        boolean lifecycle = false;
        boolean capacity = false;
        boolean locks = false;
        boolean periodOverlap = false;
        boolean workflowOwned = false;
        boolean inFlow = false;
        boolean restart = false;
        boolean share = false;
        boolean leafOnly = false;
        boolean selection = false;
        boolean overflow = false;
        boolean slots = false;
        boolean slotsBooked = false;
        boolean slotsBookedFor = false;
        boolean follows = false;
        boolean translated = false;
        boolean proposalNotAllowed = false;
        for (Map<String, Object> entity : entities) {
            proposalNotAllowed |= proposesRoleScopedProperty(entity);
            if (hasSlotRules(entity)) {
                slots = true;
                if (ModelValues.truthy(entity, "slotResourceProperty")) {
                    slotsBookedFor = true;
                } else {
                    slotsBooked = true;
                }
            }
            lifecycle |= ModelValues.truthy(entity, "lifecycleEdges");
            capacity |= asMaps(entity.get("rollupGuards")).stream()
                                                          .anyMatch(guard -> rollupGuardMessageKey(entity, guard) == null);
            locks |= ModelValues.isTrue(entity, "immutableAlways") || ModelValues.truthy(entity, "immutableStatusProperty")
                    || ModelValues.truthy(entity, "periodLockEntity");
            periodOverlap |= ModelValues.truthy(entity, "periodStatusProperty");
            workflowOwned |= ModelValues.truthy(entity, "workflowStatusProperty");
            inFlow |= ModelValues.truthy(entity, "processDeleteGuards");
            // a process starts from this record, and its restart can be refused
            restart |= asMaps(entity.get("properties")).stream()
                                                       .anyMatch(property -> "ProcessIds".equals(str(property, "name")));
            share |= entity.get("share") != null;
            translated |= ModelValues.isTrue(entity, "multilingual");
            for (Map<String, Object> property : asMaps(entity.get("properties"))) {
                status |= "DOCUMENT_STATUS".equals(str(property, "widgetType"));
                leafOnly |= ModelValues.isTrue(property, "widgetLeafOnly");
                selection |= "MULTISELECT".equals(str(property, "widgetType"));
                overflow |= "true".equals(property.get("overflowChecked"));
                follows |= ModelValues.truthy(property, "followsDerived");
            }
        }
        putAll(messages, status, STATUS_ACTION_MESSAGES);
        putAll(messages, lifecycle, LIFECYCLE_MESSAGES);
        putAll(messages, capacity, List.of(CAPACITY_MESSAGE));
        putAll(messages, locks, LOCK_MESSAGES);
        putAll(messages, periodOverlap, List.of(PERIOD_OVERLAP_MESSAGE));
        putAll(messages, workflowOwned, List.of(WORKFLOW_OWNED_MESSAGE));
        putAll(messages, inFlow, List.of(IN_FLOW_MESSAGE));
        putAll(messages, restart, RESTART_MESSAGES);
        putAll(messages, share, SHARE_MESSAGES);
        putAll(messages, leafOnly, List.of(LEAF_ONLY_MESSAGE));
        putAll(messages, selection, List.of(SELECTION_MESSAGE));
        putAll(messages, overflow, List.of(OVERFLOW_MESSAGE));
        putAll(messages, slots, SLOT_MESSAGES);
        putAll(messages, slotsBooked, List.of(SLOT_BOOKED_MESSAGE));
        putAll(messages, slotsBookedFor, List.of(SLOT_BOOKED_FOR_MESSAGE));
        putAll(messages, follows, FOLLOWS_MESSAGES);
        putAll(messages, translated, List.of(TRANSLATED_MESSAGE));
        putAll(messages, proposalNotAllowed, List.of(PROPOSAL_NOT_ALLOWED_MESSAGE));
    }

    /** Whether a create or update tool of the entity may carry a value only some roles may write. */
    private static boolean proposesRoleScopedProperty(Map<String, Object> entity) {
        for (Map<String, Object> tool : asMaps(entity.get("tools"))) {
            String kind = str(tool, "kind");
            if (!"create".equals(kind) && !"update".equals(kind) || !(tool.get("fields") instanceof List<?> fields)) {
                continue;
            }
            for (Map<String, Object> property : asMaps(entity.get("properties"))) {
                if (ModelValues.truthy(property, "roleWrite") && fields.contains(property.get("name"))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void putAll(Map<String, Object> messages, boolean declared, List<Map.Entry<String, String>> entries) {
        if (declared) {
            entries.forEach(entry -> messages.put(entry.getKey(), entry.getValue()));
        }
    }

    /** The catalog key suffix of a boolean property's word for {@code true} (#8564). */
    static final String BOOLEAN_TRUE_SUFFIX = "_TRUE";

    /** The catalog key suffix of a boolean property's word for {@code false} (#8564). */
    static final String BOOLEAN_FALSE_SUFFIX = "_FALSE";

    /**
     * Whether a property declares its own words for both boolean values (intent {@code labels:},
     * #8564).
     *
     * @param property the property
     * @return true when both {@code widgetLabelTrue} and {@code widgetLabelFalse} are set
     */
    static boolean hasBooleanLabels(Map<String, Object> property) {
        return ModelValues.truthy(property, "widgetLabelTrue") && ModelValues.truthy(property, "widgetLabelFalse");
    }

    /**
     * The default-language singular label the catalog writes an entity under
     * ({@code <prefix>.t.<dataName>}): the model's own, else one derived from the name.
     *
     * @param entity the entity, carrying a name
     * @return the label
     */
    static String entityLabel(Map<String, Object> entity) {
        return strOr(entity, "entityLabel", NamingHelper.humanizeIdentifier(str(entity, "name")));
    }

    /**
     * The default-language plural label the catalog writes an entity under
     * ({@code <prefix>.t.<dataName>_plural}): its menu label, else the plural of its singular label.
     *
     * @param entity the entity, carrying a name
     * @return the label
     */
    static String entityPluralLabel(Map<String, Object> entity) {
        return strOr(entity, "menuLabel", NamingHelper.pluralizeLabel(entityLabel(entity)));
    }

    /**
     * The default-language label the catalog writes a property under ({@code <prefix>.t.<dataName>}) -
     * the one a generated refusal names the property by, too (dirigible #8596).
     *
     * @param property the property
     * @return the label, or {@code null} when the property has none
     */
    static Object propertyLabel(Map<String, Object> property) {
        if (ModelValues.truthy(property, "perspectiveLabel")) {
            return property.get("perspectiveLabel");
        }
        if (ModelValues.truthy(property, "widgetLabel")) {
            return property.get("widgetLabel");
        }
        return ModelValues.truthy(property, "name") ? property.get("name") : null;
    }

    /**
     * Collects the labels of a property list, preferring the perspective label, then the widget label,
     * then the property name.
     *
     * @param properties the properties
     * @param texts the catalog being filled
     */
    private static void collectPropertyLabels(List<Map<String, Object>> properties, Map<String, Object> texts) {
        for (Map<String, Object> property : properties) {
            String dataName = str(property, "dataName");
            if (dataName != null) {
                Object label = propertyLabel(property);
                if (label != null) {
                    texts.put(dataName, label);
                }
                // A field's help line (#9495), which the form shows under the field.
                if (ModelValues.truthy(property, "description")) {
                    texts.put(dataName + DESCRIPTION_SUFFIX, property.get("description"));
                }
                // A boolean's own words for its two values (#8564), next to its label - only both,
                // because the views fall back to the shared Yes / No for a property without them.
                if (hasBooleanLabels(property)) {
                    texts.put(dataName + BOOLEAN_TRUE_SUFFIX, property.get("widgetLabelTrue"));
                    texts.put(dataName + BOOLEAN_FALSE_SUFFIX, property.get("widgetLabelFalse"));
                }
                if (ModelValues.truthy(property, "widgetEmptyText")) {
                    // The text an empty value reads as (#8605), beside the label - translated the same way.
                    texts.put(dataName + "_empty", property.get("widgetEmptyText"));
                }
            }
            collectMasterPropertyLabels(asMap(property.get("masterProperties")), texts);
        }
    }

    /**
     * Collects the labels of a master layout's object header.
     *
     * @param masterProperties the master properties, may be null
     * @param texts the catalog being filled
     */
    private static void collectMasterPropertyLabels(Map<String, Object> masterProperties, Map<String, Object> texts) {
        if (masterProperties == null) {
            return;
        }
        Map<String, Object> title = asMap(masterProperties.get("title"));
        if (title != null && title.get("dataName") != null) {
            if (ModelValues.truthy(title, "widgetLabel")) {
                texts.put(str(title, "dataName"), title.get("widgetLabel"));
            } else if (ModelValues.truthy(title, "name")) {
                texts.put(str(title, "dataName"), title.get("name"));
            }
        }
        if (masterProperties.get("properties") != null) {
            collectPropertyLabels(asMaps(masterProperties.get("properties")), texts);
        }
    }

    /**
     * Brings a form model authored before the current field names up to date, in place.
     *
     * @param model the form model
     * @param fileName the model's file name, used when the form declares no name
     */
    static void migrateForm(Map<String, Object> model, String fileName) {
        Map<String, Object> metadata = asMap(model.get("metadata"));
        if (metadata == null) {
            metadata = new LinkedHashMap<>();
            metadata.put("name", formName(model, fileName));
            model.put("metadata", metadata);
        } else if (!metadata.containsKey("name")) {
            metadata.put("name", formName(model, fileName));
        }
        for (Map<String, Object> item : asMaps(model.get("form"))) {
            rename(item, "title", "label");
            rename(item, "name", "label");
            rename(item, "errorState", "errorMessage");
            rename(item, "size", "headerSize");
            if ("header".equals(str(item, "controlId")) && !item.containsKey("level")) {
                ModelValues.putNumber(item, "level", 1);
            }
        }
    }

    /**
     * Derives a form's display name from its top-level header, falling back to the file name.
     *
     * @param model the form model
     * @param fileName the model's file name
     * @return the form name
     */
    private static String formName(Map<String, Object> model, String fileName) {
        for (Map<String, Object> item : asMaps(model.get("form"))) {
            Object headerSize = item.get("headerSize");
            if ("header".equals(str(item, "controlId")) && headerSize instanceof Number number && number.doubleValue() == 1d) {
                return str(item, "label") + " Form";
            }
        }
        return fileName;
    }

    /**
     * Brings a report model authored before the translation ids up to date, in place.
     *
     * @param report the report model
     */
    static void migrateReport(Map<String, Object> report) {
        if (!report.containsKey("tId")) {
            report.put("tId", translationId(strOr(report, "alias", "")));
            report.put("label", report.get("alias"));
        }
        for (Map<String, Object> column : asMaps(report.get("columns"))) {
            if (!column.containsKey("tId")) {
                column.put("tId", translationId(strOr(column, "alias", "")));
                column.put("label", column.get("alias"));
            }
        }
    }

    /**
     * Gives every report parameter a translation id and a label, in place, so the report page's
     * parameter inputs are named from the report's catalog like its title and columns. A parameter is
     * authored by name only ({@code fromDate}); its label is that name spelled out ("From Date") and
     * its id is prefixed, so a parameter never shares a catalog key with a column alias. An authored id
     * or label is kept.
     *
     * @param report the report model
     */
    static void labelReportParameters(Map<String, Object> report) {
        for (Map<String, Object> parameter : asMaps(report.get("parameters"))) {
            String name = strOr(parameter, "name", "");
            if (!ModelValues.truthy(parameter, "tId")) {
                String id = translationId(name);
                parameter.put("tId", "param" + (id.isEmpty() ? id : Character.toUpperCase(id.charAt(0)) + id.substring(1)));
            }
            if (!ModelValues.truthy(parameter, "label")) {
                parameter.put("label", spelledOut(name));
            }
        }
    }

    /**
     * Spells an identifier out as words: {@code fromDate} or {@code from_date} becomes "From Date".
     *
     * @param name the identifier
     * @return the words, the first capitalized
     */
    private static String spelledOut(String name) {
        String words = name.replaceAll("[_-]+", " ")
                           .replaceAll("([a-z0-9])([A-Z])", "$1 $2")
                           .replaceAll("\\s+", " ")
                           .trim();
        return words.isEmpty() ? words : Character.toUpperCase(words.charAt(0)) + words.substring(1);
    }

    /**
     * Moves a value to its current key, leaving an already-present target key in place so the model's
     * key order - which the catalog's key order follows - does not shift.
     *
     * @param item the node
     * @param from the legacy key
     * @param to the current key
     */
    private static void rename(Map<String, Object> item, String from, String to) {
        if (item.containsKey(from)) {
            item.put(to, item.get(from));
            item.remove(from);
        }
    }

    /**
     * Whether an entity of the model declares a single flag with the given option set - {@code refuse}
     * ({@code onConflict: refuse}, #8101) or {@code required} ({@code required: true}, #8700).
     */
    private static boolean hasSingleFlag(List<Map<String, Object>> entities, String option) {
        return entities.stream()
                       .flatMap(entity -> asMaps(entity.get("singleFlags")).stream())
                       .anyMatch(flag -> "true".equals(str(flag, option)));
    }
}
