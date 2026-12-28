/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator.form;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.eclipse.dirigible.components.base.helpers.JsonHelper;
import org.eclipse.dirigible.components.intent.LoggedValue;
import org.eclipse.dirigible.components.intent.generator.CheckSupport;
import org.eclipse.dirigible.components.intent.generator.IntentEntities;
import org.eclipse.dirigible.components.intent.generator.IntentGenerationContext;
import org.eclipse.dirigible.components.intent.generator.IntentNaming;
import org.eclipse.dirigible.components.intent.generator.IntentTargetGenerator;
import org.eclipse.dirigible.components.intent.generator.StatusStepsSupport;
import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.FieldIntent;
import org.eclipse.dirigible.components.intent.model.FormActionIntent;
import org.eclipse.dirigible.components.intent.model.FormIntent;
import org.eclipse.dirigible.components.intent.model.FormItemsIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.LifecycleStages;
import org.eclipse.dirigible.components.intent.model.ProcessIntent;
import org.eclipse.dirigible.components.intent.model.RelationIntent;
import org.eclipse.dirigible.components.intent.model.SeedIntent;
import org.eclipse.dirigible.components.intent.model.StepIntent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Emits one {@code <form>.form} per {@link FormIntent} declared in the intent. The output is the
 * JSON shape consumed by the form-builder editor in the IDE - a {@code form} array of typed
 * controls (header, input-textfield / input-number / input-date / input-checkbox, container-hbox
 * with buttons) plus the customary {@code metadata} / {@code feeds} / {@code scripts} /
 * {@code code} companions.
 *
 * <p>
 * When the form has a {@code forEntity}, every entry in the intent's {@code fields} list is looked
 * up against the bound entity to pick a typed control:
 * <ul>
 * <li>{@code string} / {@code uuid} -> {@code input-textfield} (of type {@code url} for a
 * {@code format: url} string, #9249)</li>
 * <li>{@code text} -> {@code input-textarea}</li>
 * <li>{@code integer} / {@code long} / {@code decimal} / {@code double} ->
 * {@code input-number}</li>
 * <li>{@code boolean} -> {@code input-checkbox}</li>
 * <li>{@code date} -> {@code input-date}</li>
 * <li>{@code timestamp} -> {@code input-datetime-local}</li>
 * </ul>
 * Fields that are not declared on the bound entity (or forms with no {@code forEntity}) fall back
 * to {@code input-textfield}.
 *
 * <p>
 * A field written as a {@code relation.field} path (e.g. {@code book.price} on a form bound to
 * {@code Loan}) is a one-hop to-one relation of the bound entity. Such a control binds to the
 * {@code <relation>_<field>} process variable ({@code book_price}) that the process's resolver step
 * publishes - the form model of a BPM task form is the process variables, which hold the FK id but
 * not the related entity's own fields - and is rendered {@code readonly}, typed from the target
 * entity's field. See
 * {@link org.eclipse.dirigible.components.intent.generator.ProcessResolverSupport}.
 *
 * <p>
 * When the form backs a BPM user task it is rendered <b>read-only by default</b> (each control is
 * marked {@code readonly}; the runtime shows a Label: Value card), with only the fields listed in
 * {@code editable} kept as bound inputs - those edits are written back to the entity by the
 * process's writer service task. An {@code editable} entry naming a <b>to-one relation</b> renders
 * as a picker over the related records ({@code input-select}) rather than an input, which is what
 * lets a person choose the driver / the account / the approver inside the flow instead of in a
 * separate entity form. A {@code close} action is auto-appended (a non-completing button that just
 * closes the form/dialog, like the dialog frame's X), so the task stays open in the inbox. The
 * form's other actions are the task's choices: list {@code approve}/{@code reject} when a decision
 * branches on the chosen {@code action}, or a single action (e.g. {@code issue}) when the task
 * flows on linearly with no branching.
 * <p>
 * Actions become buttons in a trailing {@code container-hbox}. The button {@code type} is inferred
 * from the action name ({@code approve} -> positive, {@code reject}/{@code decline}/{@code delete}
 * -> negative, {@code save}/{@code submit} -> emphasized, {@code close} -> transparent, anything
 * else -> standard). An action written as an object ({@code name} plus {@code label}, {@code help},
 * {@code when}, {@code primary}, #9196) adds its caption, its explanation, the condition over the
 * form's record under which the button shows and the primary look to that button - what the form
 * shows only: the task takes every action the form declares. Each button carries a {@code callback}
 * like {@code onApproveClicked()} wired in the {@code code} block to complete the current BPM user
 * task: the Inbox/Process perspective opens the form with {@code ?taskId=&processInstanceId=}, and
 * the handler POSTs {@code COMPLETE} to {@code /services/inbox/tasks/<taskId>} (the per-task
 * permission-checked Inbox endpoint, so a candidate-group user - not only
 * ADMINISTRATOR/DEVELOPER/OPERATOR - can complete) with the action name and the form model as
 * process variables (so a downstream gateway can branch on the action). On success the handler
 * closes its host via both {@code DialogHub.closeWindow()} and {@code window.close()} - the former
 * closes the dialog when the form is opened from an entity view, the latter a standalone
 * (script-opened) window; each is a harmless no-op where it does not apply, including the Inbox's
 * inline iframe (which clears its own pane on its refresh cycle). The non-completing {@code close}
 * action closes through {@code DialogHub.cancelWindow()} instead, so the host can tell an abandoned
 * action from a finished one and say nothing (issue #7149). Forms opened outside a task report the
 * missing {@code taskId} instead of failing silently. Business logic beyond completing the task
 * belongs in a hand-written form override under {@code custom/}.
 *
 * <p>
 * Idempotent: identical input always produces byte-identical output.
 */
@Component
@Order(400)
public class FormIntentGenerator implements IntentTargetGenerator {

    private static final Logger LOGGER = LoggerFactory.getLogger(FormIntentGenerator.class);

    @Override
    public String name() {
        return "form";
    }

    @Override
    public void generate(IntentGenerationContext context) {
        IntentModel model = context.getModel();
        if (model.getForms()
                 .isEmpty()) {
            return;
        }
        Map<String, EntityIntent> entitiesByName = indexEntities(model);
        // A form referenced by a userTask is a BPM task form: read-only by default (it presents the
        // entity for an Approve/Reject decision), with only the explicitly listed `editable` fields
        // bound. Forms not used by a user task (e.g. an inbound create form) keep editable controls.
        Set<String> taskFormNames = taskFormNames(model);
        Set<String> seenFiles = new HashSet<>();
        for (FormIntent form : model.getForms()) {
            if (form.getName() == null || form.getName()
                                              .isBlank()) {
                LOGGER.warn("Skipping unnamed form in intent [{}]", LoggedValue.of(IntentNaming.baseName(context)));
                continue;
            }
            String fileName = form.getName() + ".form";
            if (!seenFiles.add(fileName)) {
                LOGGER.warn("Duplicate form [{}] in intent [{}] - keeping the first occurrence", LoggedValue.of(form.getName()),
                        LoggedValue.of(IntentNaming.baseName(context)));
                continue;
            }
            if (!context.getSettings()
                        .shouldGenerate("forms", form.getName())) {
                LOGGER.info("Settings opt-out: keeping existing form [{}] (not generated)", LoggedValue.of(form.getName()));
                continue;
            }
            EntityIntent boundEntity = form.getForEntity() == null ? null : entitiesByName.get(form.getForEntity());
            Map<String, Object> document = buildForm(form, boundEntity, entitiesByName, taskFormNames.contains(form.getName()), model);
            context.writeModelFile(fileName, JsonHelper.toJson(document));
        }
    }

    /** Names of forms referenced by a {@code userTask} step in any process (the BPM task forms). */
    private static Set<String> taskFormNames(IntentModel model) {
        Set<String> names = new HashSet<>();
        for (ProcessIntent process : model.getProcesses()) {
            for (StepIntent step : process.getSteps()) {
                if ("userTask".equals(step.getKind()) && step.getArgs() != null) {
                    Object form = step.getArgs()
                                      .get("form");
                    if (form != null) {
                        names.add(form.toString());
                    }
                }
            }
        }
        return names;
    }

    private static Map<String, EntityIntent> indexEntities(IntentModel model) {
        Map<String, EntityIntent> index = new HashMap<>();
        for (EntityIntent entity : model.getEntities()) {
            if (entity.getName() != null) {
                index.put(entity.getName(), entity);
            }
        }
        return index;
    }

    /**
     * Test seam: build the form documents ({@code form name -> document}) for a parsed model without
     * writing any files - so emission (e.g. the status-flow step-indicator metadata) can be asserted.
     */
    static Map<String, Map<String, Object>> buildFormsForTest(IntentModel model) {
        Map<String, EntityIntent> entitiesByName = indexEntities(model);
        Set<String> taskFormNames = taskFormNames(model);
        Map<String, Map<String, Object>> documents = new LinkedHashMap<>();
        for (FormIntent form : model.getForms()) {
            if (form.getName() == null || form.getName()
                                              .isBlank()) {
                continue;
            }
            EntityIntent boundEntity = form.getForEntity() == null ? null : entitiesByName.get(form.getForEntity());
            documents.put(form.getName(), buildForm(form, boundEntity, entitiesByName, taskFormNames.contains(form.getName()), model));
        }
        return documents;
    }

    private static Map<String, Object> buildForm(FormIntent form, EntityIntent entity, Map<String, EntityIntent> entitiesByName,
            boolean isTaskForm, IntentModel model) {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("metadata", buildMetadata(form, isTaskForm, entity, model));
        document.put("feeds", new ArrayList<>());
        document.put("scripts", new ArrayList<>());
        document.put("code", buildCode(form, isTaskForm));
        document.put("form", buildControls(form, entity, entitiesByName, isTaskForm));
        return document;
    }

    /**
     * Form-builder metadata. For a BPM task form it records {@code taskForm: true} (so the runtime
     * renders the controls as a read-only Label: Value card and surfaces the change-warning) plus the
     * bound entity's logical name and the editable-field set. Only logical model names are emitted -
     * never a template-engine output path, which the intent layer must stay agnostic about.
     */
    private static Map<String, Object> buildMetadata(FormIntent form, boolean isTaskForm, EntityIntent entity, IntentModel model) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        if (isTaskForm) {
            metadata.put("taskForm", true);
            if (form.getForEntity() != null) {
                metadata.put("entity", form.getForEntity());
            }
            metadata.put("editable", new ArrayList<>(form.getEditable()));
            putStatusSteps(metadata, entity, model, form.getName());
        }
        return metadata;
    }

    /**
     * The status flow for the read-only step indicator. When the bound entity has a
     * {@code function: EntityStatus} relation to a LOCAL status entity, emit as {@code steps} the
     * statuses THE FLOW THIS FORM BELONGS TO walks - the ones its own process writes
     * ({@link #walkedStatusNames}) plus the entry status - in seed order, dropping the
     * cancel/reject/void-style terminals via {@link StatusStepsSupport#isTerminal}; plus
     * {@code statusVar}, the model variable holding the current status id (the relation name) - each
     * step carries its seed {@code id}, which is what it is matched on (#8912). The runtime renders
     * these as a horizontal step indicator with the current status active.
     *
     * <p>
     * A stepper states "this flow goes 1, 2, 3", so it must list what the flow actually walks. The
     * nomenclature is a LIST and a list cannot express a branch: taken whole it turns every status of
     * the document into a step of whatever flow the form belongs to, so an approval form claimed
     * PARTIAL and PAID as its steps 6 and 7 - settlement states a document reaches from ISSUED on
     * payment, which no one walking an approval ever steps through (issue #7085). A process whose steps
     * write no status at all says nothing about the walk, and then the whole non-terminal nomenclature
     * is still the best available reading.
     *
     * <p>
     * Skipped when the status entity is cross-model (its seeds are not on this model) or the flow has
     * fewer than two steps - one step is not a flow.
     */
    private static void putStatusSteps(Map<String, Object> metadata, EntityIntent entity, IntentModel model, String formName) {
        if (entity == null || entity.getRelations() == null || model == null) {
            return;
        }
        RelationIntent statusRel = null;
        for (RelationIntent relation : entity.getRelations()) {
            if (relation.isEntityStatus()) {
                statusRel = relation;
                break;
            }
        }
        if (statusRel == null || statusRel.getTo() == null) {
            return;
        }
        if (statusRel.getModel() != null && !statusRel.getModel()
                                                      .isBlank()) {
            return; // cross-model status entity: its seeds live in the owner module, not resolvable here
        }
        Set<String> walked = walkedStatusNames(model, entity, statusRel, formName);
        FieldIntent statusKey = IntentEntities.primaryKeyOf(indexEntities(model).get(statusRel.getTo()));
        String idField = statusKey == null ? "id" : statusKey.getName();
        List<Map<String, Object>> steps = new ArrayList<>();
        for (SeedIntent seed : model.getSeeds()) {
            if (seed.getLanguage() != null || !statusRel.getTo()
                                                        .equals(seed.getEntity())
                    || seed.getRows() == null) {
                continue; // base rows of the status entity only (skip translation seeds)
            }
            for (Map<String, Object> row : seed.getRows()) {
                Object name = row.get("name");
                Object id = row.get(idField);
                if (name == null || id == null) {
                    continue; // the record's status is matched on the seed id, which a step cannot lack
                }
                String label = name.toString();
                if (!walked.isEmpty() && !walked.contains(label.trim())) {
                    continue; // a status this flow never walks - not a step of it
                }
                if (StatusStepsSupport.isTerminal(label)) {
                    continue; // terminal / off-path status - stays the pill, not a step
                }
                Map<String, Object> step = new LinkedHashMap<>();
                // The id is what the record's status holds (#8912); the label stays the seed name the
                // step's catalog key is built from.
                step.put("id", String.valueOf(id));
                step.put("label", label);
                Object description = row.get("description");
                if (description != null && !description.toString()
                                                       .isBlank()) {
                    // Optional per-status help text, authored as a `description` seed column on the
                    // status entity - shown under the step title. Absent -> title only.
                    step.put("description", description.toString());
                }
                steps.add(step);
            }
        }
        if (steps.size() >= 2) {
            metadata.put("steps", steps);
            metadata.put("statusVar", statusRel.getName());
        }
    }

    /**
     * The statuses the flow this form belongs to WALKS, by their seeded names: the status the flow
     * ENTERS at (see {@link StatusStepsSupport#walkedStatusIds}) plus every status a step of the owning
     * process writes ({@code setRelationField: <status relation>} + {@code value:}). Empty when nothing
     * is known - the form is not a step of any process that writes a status on this entity - which the
     * caller reads as "no filter", keeping the whole non-terminal nomenclature.
     *
     * <p>
     * The owning process is the one whose {@code userTask} references the form AND whose trigger entity
     * is the entity the form is bound to (a write on another entity's status says nothing about this
     * one). A form driven from several such processes contributes the union of their writes: each is a
     * flow the form is genuinely part of, and every one of them is narrower than the nomenclature.
     *
     * @param model the whole intent - the processes are declared beside the entities
     * @param entity the entity the form is bound to
     * @param statusRel the entity's {@code function: EntityStatus} relation
     * @param formName the form being emitted
     * @return the walked statuses' seeded names, or empty when the flow writes none
     */
    private static Set<String> walkedStatusNames(IntentModel model, EntityIntent entity, RelationIntent statusRel, String formName) {
        if (formName == null) {
            return Set.of();
        }
        Set<Integer> walked = StatusStepsSupport.walkedStatusIds(model, entity, statusRel, process -> referencesForm(process, formName));
        Set<String> names = new HashSet<>();
        for (Map.Entry<Integer, String> seeded : LifecycleStages.seededStatuses(model, statusRel.getTo())
                                                                .entrySet()) {
            if (walked.contains(seeded.getKey()) && seeded.getValue() != null) {
                names.add(seeded.getValue());
            }
        }
        return names;
    }

    /** Whether any {@code userTask} of the process opens this form. */
    private static boolean referencesForm(ProcessIntent process, String formName) {
        for (StepIntent step : process.getSteps()) {
            if ("userTask".equals(step.getKind()) && step.getArgs() != null && formName.equals(String.valueOf(step.getArgs()
                                                                                                                  .get("form")))) {
                return true;
            }
        }
        return false;
    }

    /**
     * The form's actions, with a {@code close} action appended for a BPM task form when the author did
     * not declare one. {@code close} is a non-completing action - it just closes the form/dialog (the
     * same as the dialog frame's X), leaving the task open in the inbox - so every task form has an
     * explicit "leave without deciding" button next to its Approve/Reject. Other forms are unchanged.
     */
    private static List<String> effectiveActions(FormIntent form, boolean isTaskForm) {
        List<String> actions = new ArrayList<>();
        for (String action : form.getActions()) {
            if (action != null && !action.isBlank()) {
                actions.add(action);
            }
        }
        if (isTaskForm && actions.stream()
                                 .noneMatch(FormIntentGenerator::isCloseAction)) {
            actions.add("close");
        }
        return actions;
    }

    /**
     * {@code close} is the non-completing "just close the form" action (mirrors the dialog frame X).
     */
    private static boolean isCloseAction(String action) {
        return "close".equalsIgnoreCase(action);
    }

    private static String buildCode(FormIntent form, boolean isTaskForm) {
        List<String> actions = effectiveActions(form, isTaskForm);
        if (actions.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        // Process user-task form: the Inbox/Process perspective opens it with
        // ?taskId=&processInstanceId=. Each action completes the current task via the platform BPM API,
        // passing the action name plus the form model as process variables so a downstream gateway can
        // branch on them. A form opened outside a task (no taskId) reports it instead of failing silently.
        // Every outcome is reported in the form runtime's own words ($scope.messages), which the user
        // reads in their language (#8785): a title saying what happened, then the reason - for a failure
        // the server's refusal when it may be quoted, never a fault's technical text.
        sb.append(
                """
                        const __taskParams = new URLSearchParams(window.location.search);
                        const __taskId = __taskParams.get('taskId');
                        const __notifications = new NotificationHub();
                        const __dialogs = new DialogHub();

                        function __completeTask(action) {
                            if (!__taskId) {
                                __notifications.show({ type: 'negative', title: $scope.messages.cannotSubmit(), description: $scope.messages.notOpenedFromTask() });
                                return;
                            }
                            // The clicked button's `action` MUST win. The form model can carry a STALE
                            // `action` (a prior task in the flow set it as a process variable, preloaded
                            // into the model on open) plus control-only vars (__*) that are not entity
                            // data; strip both, then set `action` LAST so the gateway branches on the
                            // button, not the stale value (fixes approve-completing-as-reject).
                            const __data = {};
                            const __model = $scope.model || {};
                            Object.keys(__model).forEach((key) => {
                                if (key !== 'action' && key.indexOf('__') !== 0) {
                                    __data[key] = __model[key];
                                }
                            });
                            __data.action = action;
                            $http.post('/services/inbox/tasks/' + __taskId, {
                                action: 'COMPLETE',
                                data: __data
                            }).then(() => {
                                __notifications.show({ type: 'positive', title: $scope.messages.taskSubmitted(), description: $scope.messages.taskCompleted() });
                                __dialogs.closeWindow();
                                window.close();
                            }).catch((error) => {
                                const message = App.services.apiErrors.refusalMessageFor(error, $scope.messages.taskNotSubmitted());
                                __notifications.show({ type: 'negative', title: $scope.messages.taskSubmitFailed(), description: message });
                            });
                        }

                        """);
        for (String action : actions) {
            if (isCloseAction(action)) {
                // Close does NOT complete the task: it just closes the dialog/window (same as the X), so
                // the task stays open in the inbox. closeWindow() covers the dialog/inbox iframe host;
                // window.close() covers a standalone window. Each is a harmless no-op where it doesn't apply.
                //
                // It closes with cancelWindow(), not closeWindow(): a plain close says nothing about the
                // outcome, and a host that announces every outcome then reports the default
                // "<label> completed" for an action the user deliberately ABANDONED (issue #7149).
                // cancelWindow() says so, and the host stays quiet. The closeWindow() fallback keeps a
                // form generated here running on a host runtime that predates cancelWindow().
                sb.append("$scope.on")
                  .append(pascalCase(action))
                  .append("Clicked = function () { ")
                  .append("(__dialogs.cancelWindow ? __dialogs.cancelWindow() : __dialogs.closeWindow()); window.close(); };\n");
            } else {
                sb.append("$scope.on")
                  .append(pascalCase(action))
                  .append("Clicked = function () { __completeTask('")
                  .append(action)
                  .append("'); };\n");
            }
        }
        return sb.toString();
    }

    private static List<Map<String, Object>> buildControls(FormIntent form, EntityIntent entity, Map<String, EntityIntent> entitiesByName,
            boolean isTaskForm) {
        List<Map<String, Object>> controls = new ArrayList<>();
        controls.add(headerControl(form));
        Map<String, FieldIntent> fieldsByName = new HashMap<>();
        if (entity != null) {
            for (FieldIntent field : entity.getFields()) {
                if (field.getName() != null) {
                    fieldsByName.put(field.getName(), field);
                }
            }
        }
        Set<String> editable = new HashSet<>(form.getEditable());
        for (String fieldName : form.getFields()) {
            if (fieldName == null || fieldName.isBlank()) {
                continue;
            }
            if (fieldName.indexOf('.') > 0) {
                // A relation.field is always read-only (editing it would not write back to the related
                // entity); on a task form it shows the resolved name/value variable.
                controls.add(relationFieldControl(fieldName, entity, entitiesByName));
            } else {
                // Task-form fields are read-only unless explicitly opted in via `editable`; other forms
                // keep the legacy "editable except a generated PK" behavior.
                boolean readonly = isTaskForm ? !editable.contains(fieldName) : isReadonlyByDefault(fieldsByName.get(fieldName));
                // The picker is a TASK-FORM control: it locates its option list through the
                // __<Fk>EntityUrl / __<Fk>EntityLabel process variables the trigger seeds, which exist
                // only there. On a non-task form a to-one relation keeps the plain text control - the
                // picker branch would render an editable select that stays permanently empty.
                RelationIntent relation = fieldsByName.containsKey(fieldName) || entity == null ? null : toOneRelation(entity, fieldName);
                if (isTaskForm && relation != null && !readonly) {
                    controls.add(relationPickerControl(relation, entitiesByName));
                } else {
                    Map<String, Object> control = fieldControl(fieldName, fieldsByName.get(fieldName), readonly);
                    if (relation != null) {
                        control.put("label", displayLabel(relation.getLabel(), fieldName));
                    }
                    controls.add(control);
                }
            }
        }
        if (isTaskForm && entity != null && form.getItems() != null) {
            EntityIntent child = entitiesByName.get(form.getItems()
                                                        .getEntity());
            if (child != null) {
                controls.add(itemsControl(form.getItems(), child, entity));
            }
        }
        List<String> actions = effectiveActions(form, isTaskForm);
        if (!actions.isEmpty()) {
            controls.add(actionRow(actions, form, entity));
        }
        return controls;
    }

    /**
     * The read-only lines table of a task form ({@code items:}, issue #7907) - the form-builder
     * {@code table} control: {@code headers} name the columns (label + property), {@code model} the
     * array of rows it renders. Each header also carries its field's control type and number pattern,
     * so a cell is formatted the way the same value is in the header fields above it.
     * <p>
     * The rows are the child's own rows of the task's record, listed by the child's controller with its
     * master filter. As for a relation picker, this layer emits no path: {@code source} names the
     * process variable the trigger seeds with the child's controller URL ({@code __<Child>RowsUrl}),
     * and {@code masterProperty} the child's foreign key to the record - a logical model name. Both the
     * locator and the rows are {@code __}-prefixed, so a completion never posts them back.
     */
    private static Map<String, Object> itemsControl(FormItemsIntent items, EntityIntent child, EntityIntent master) {
        List<Map<String, Object>> headers = new ArrayList<>();
        for (String fieldName : items.getFields()) {
            FieldIntent field = fieldOf(child, fieldName);
            Control control = pickControl(field);
            Map<String, Object> header = new LinkedHashMap<>();
            RelationIntent relation = field == null ? toOneRelation(child, fieldName) : null;
            String label = field != null ? field.getLabel() : relation != null ? relation.getLabel() : null;
            header.put("label", displayLabel(label, fieldName));
            header.put("value", IntentNaming.pascalCase(fieldName));
            header.put("controlId", control.controlId);
            if ("input-number".equals(control.controlId)) {
                header.put("pattern", numberPattern(field));
            }
            headers.add(header);
        }
        String masterProperty = null;
        for (RelationIntent relation : child.getRelations()) {
            if (relation.isComposition() && master.getName()
                                                  .equals(relation.getTo())) {
                masterProperty = IntentNaming.pascalCase(relation.getName());
                break;
            }
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("controlId", "table");
        map.put("groupId", "fb-display");
        map.put("id", child.getName() + "Rows");
        // The heading the document page gives the same lines.
        map.put("label", IntentNaming.pluralize(IntentNaming.humanize(child.getName())));
        map.put("headers", headers);
        map.put("model", "__" + child.getName() + "Rows");
        map.put("source", "__" + child.getName() + "RowsUrl");
        map.put("masterProperty", masterProperty);
        return map;
    }

    private static boolean isReadonlyByDefault(FieldIntent field) {
        return field != null && field.isPrimaryKey() && field.isGenerated();
    }

    /**
     * The picker for an {@code editable} to-one relation - the one control on a task form that lets a
     * person choose a RELATED RECORD (the driver, the account, the approver) rather than type a value.
     * <p>
     * Its {@code model} is the FK property, so the chosen id lands in the process variable the
     * generated Writer reads. The option list is NOT a URL baked in here - the intent layer must stay
     * agnostic about the paths a template publishes. Instead it names the two process variables the
     * trigger listener already seeds for every to-one relation of its trigger entity:
     * {@code __<Fk>EntityUrl} (the target's controller) and {@code __<Fk>EntityLabel} (which property
     * to show). The form runtime reads the URL out of its own model and loads the options from there,
     * the same coordinates it already uses to render a read-only FK as a name.
     * <p>
     * {@code optionValue} is the target's own key property - a logical model name, which this layer
     * does know.
     */
    private static Map<String, Object> relationPickerControl(RelationIntent relation, Map<String, EntityIntent> entitiesByName) {
        String property = IntentNaming.pascalCase(relation.getName());
        EntityIntent target = entitiesByName.get(relation.getTo());
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("controlId", "input-select");
        map.put("groupId", "fb-controls");
        map.put("id", property + "Id");
        map.put("label", displayLabel(relation.getLabel(), relation.getName()));
        map.put("horizontal", false);
        map.put("isCompact", false);
        map.put("readonly", false);
        map.put("staticData", false);
        map.put("model", property);
        map.put("options", "__" + property + "EntityUrl");
        map.put("optionLabel", "__" + property + "EntityLabel");
        map.put("optionValue", IntentEntities.keyFieldName(target));
        map.put("required", relation.isRequired());
        return map;
    }

    /**
     * A control for a {@code relation.field} form field (e.g. {@code book.price} on an approval form
     * bound to {@code Loan}). The form model of a BPM task form is the process variables, which carry
     * the {@code Book} FK id but not the book's own fields; a resolver step generated for the process
     * (see {@link org.eclipse.dirigible.components.intent.generator.ProcessResolverSupport}) loads the
     * related entity and publishes the field as the {@code <relation>_<field>} process variable
     * ({@code book_price}), so this control binds its {@code model} to that variable. The control type
     * is picked from the <em>target</em> entity's field (so {@code book.price} is a number control),
     * and it is {@code readonly} - it is contextual related data shown to the reviewer, not an editable
     * property of the bound entity (editing it would not write back to the related entity).
     */
    private static Map<String, Object> relationFieldControl(String path, EntityIntent boundEntity,
            Map<String, EntityIntent> entitiesByName) {
        int dot = path.indexOf('.');
        String relationName = path.substring(0, dot);
        String fieldName = path.substring(dot + 1);
        FieldIntent targetField = null;
        RelationIntent relation = boundEntity == null ? null : toOneRelation(boundEntity, relationName);
        if (relation != null) {
            EntityIntent target = entitiesByName.get(relation.getTo());
            if (target != null) {
                targetField = fieldOf(target, fieldName);
            }
        }
        Control control = pickControl(targetField);
        String variable = relationName + "_" + fieldName; // matches the resolver-set process variable
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("controlId", control.controlId);
        map.put("groupId", "fb-controls");
        map.put("id", IntentNaming.pascalCase(relationName) + IntentNaming.pascalCase(fieldName) + "Id");
        String relationLabel = relation == null ? null : relation.getLabel();
        String fieldLabel = targetField == null ? null : targetField.getLabel();
        String label = humanizePath(path);
        if ((relationLabel != null && !relationLabel.isBlank()) || (fieldLabel != null && !fieldLabel.isBlank())) {
            label = displayLabel(relationLabel, relationName) + " " + displayLabel(fieldLabel, fieldName);
        }
        map.put("label", label);
        map.put("horizontal", false);
        map.put("isCompact", false);
        map.put("readonly", true);
        if (control.htmlType != null) {
            map.put("type", control.htmlType);
        }
        map.put("model", variable);
        map.put("required", false);
        putDocumentNumber(map, targetField);
        if ("input-number".equals(control.controlId)) {
            map.put("pattern", numberPattern(targetField));
        }
        if ("input-textfield".equals(control.controlId) || "input-textarea".equals(control.controlId)) {
            map.put("minLength", 0);
            map.put("maxLength", targetField != null && targetField.getLength() != null ? targetField.getLength() : -1);
            map.put("errorMessage", "Incorrect input");
        }
        return map;
    }

    /**
     * Mark a control bound to a {@code number: { stampOn: issue }} field: until the document is issued
     * its value is a UUID placeholder, which the form shows as the draft marker instead (issue #7722).
     */
    private static void putDocumentNumber(Map<String, Object> map, FieldIntent field) {
        if (field != null && field.getNumber() != null && "issue".equalsIgnoreCase(field.getNumber()
                                                                                        .getStampOn())) {
            map.put("documentNumber", true);
        }
    }

    /**
     * A DecimalFormat-style display pattern for a number field, derived from its decimal scale (a
     * grouped integer part plus that many decimals): {@code decimal scale 2 -> "#,##0.00"},
     * {@code integer -> "#,##0"}. The runtime's read-only Label: Value rendering formats with it, the
     * same way the document/list views format their numbers.
     */
    private static String numberPattern(FieldIntent field) {
        String type = field == null || field.getType() == null ? "decimal"
                : field.getType()
                       .toLowerCase(Locale.ROOT);
        int decimals;
        if ("integer".equals(type) || "int".equals(type) || "long".equals(type)) {
            decimals = 0;
        } else {
            decimals = field != null && field.getScale() != null ? field.getScale() : 2;
        }
        StringBuilder pattern = new StringBuilder("#,##0");
        if (decimals > 0) {
            pattern.append('.');
            for (int i = 0; i < decimals; i++) {
                pattern.append('0');
            }
        }
        return pattern.toString();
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

    private static FieldIntent fieldOf(EntityIntent entity, String name) {
        for (FieldIntent field : entity.getFields()) {
            if (name.equals(field.getName())) {
                return field;
            }
        }
        return null;
    }

    /**
     * Humanize each dot-separated segment of a {@code relation.field} path: {@code book.price} -> "Book
     * Price".
     */
    private static String humanizePath(String path) {
        StringBuilder out = new StringBuilder();
        for (String segment : path.split("\\.")) {
            if (out.length() > 0) {
                out.append(' ');
            }
            out.append(humanize(segment));
        }
        return out.toString();
    }

    private static Map<String, Object> headerControl(FormIntent form) {
        Map<String, Object> header = new LinkedHashMap<>();
        header.put("controlId", "header");
        header.put("groupId", "fb-display");
        String label = form.getDescription() != null && !form.getDescription()
                                                             .isBlank() ? form.getDescription() : humanize(form.getName());
        header.put("label", label);
        header.put("headerSize", 2);
        header.put("level", 1);
        header.put("padding", "tiny");
        header.put("side", "bottom");
        return header;
    }

    private static Map<String, Object> fieldControl(String fieldName, FieldIntent field, boolean readonly) {
        Control control = pickControl(field);
        // The control binds to the entity property, whose name the EDM generator emits in PascalCase
        // (loanedOn -> LoanedOn); the `model` binding (and the control id) must match it so the form
        // reads/writes the right field. Use the same IntentNaming.pascalCase the EDM uses.
        String property = IntentNaming.pascalCase(fieldName);
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("controlId", control.controlId);
        map.put("groupId", "fb-controls");
        map.put("id", property + "Id");
        map.put("label", displayLabel(field == null ? null : field.getLabel(), fieldName));
        map.put("horizontal", false);
        map.put("isCompact", false);
        map.put("readonly", readonly);
        if (control.htmlType != null) {
            map.put("type", control.htmlType);
        }
        map.put("model", property);
        map.put("required", field != null && field.isRequired());
        putDocumentNumber(map, field);
        if ("input-number".equals(control.controlId)) {
            map.put("pattern", numberPattern(field));
        }
        if ("input-textfield".equals(control.controlId) || "input-textarea".equals(control.controlId)) {
            map.put("minLength", 0);
            map.put("maxLength", field != null && field.getLength() != null ? field.getLength() : -1);
            map.put("errorMessage", "Incorrect input");
        }
        return map;
    }

    private static Map<String, Object> actionRow(List<String> actions, FormIntent form, EntityIntent entity) {
        // Once the form names its primary action, the other completing ones step back to the outline
        // look - one filled button per case (#9196). A form that names none keeps every look it had.
        boolean primaryDeclared = form.getActionOptions()
                                      .stream()
                                      .anyMatch(option -> Boolean.TRUE.equals(option.getPrimary()));
        List<Map<String, Object>> buttons = new ArrayList<>();
        for (String action : actions) {
            if (action == null || action.isBlank()) {
                continue;
            }
            buttons.add(actionButton(action, form, entity, primaryDeclared));
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("controlId", "container-hbox");
        row.put("groupId", "fb-containers");
        row.put("children", buttons);
        row.put("justify", "end");
        return row;
    }

    /**
     * The caption of an action's button on a generated form: the action's name humanized.
     *
     * @param action the action name
     * @return the caption in the default language
     */
    public static String actionButtonLabel(String action) {
        return humanize(action);
    }

    /**
     * The caption of an action's button on a generated form: the {@code label:} its object form
     * declares (#9196), else the action's name humanized.
     *
     * @param form the form, or {@code null} when the action belongs to none
     * @param action the action name
     * @return the caption in the default language
     */
    public static String actionButtonLabel(FormIntent form, String action) {
        FormActionIntent option = form == null ? null : form.actionOption(action);
        return option == null || option.getLabel() == null ? actionButtonLabel(action)
                : option.getLabel()
                        .trim();
    }

    /**
     * The catalog key the generated form translates an action's button caption under:
     * {@code <project>:<form>-form.t.<caption without spaces, '_', '.', ':'>} - the form's catalog
     * prefix and the id the template engine gives a label that is not an input's (its
     * {@code ModelTranslations.catalogPrefix} / {@code translationId}). A BPM task names the action a
     * separation refusal is about by this key (#8734).
     *
     * @param project the project name
     * @param form the form
     * @param action the action name
     * @return the fully qualified key
     */
    public static String actionButtonLabelKey(String project, FormIntent form, String action) {
        String prefix = (form.getName() + ".form").replace(" ", "")
                                                  .replace("_", "")
                                                  .replace(".", "-")
                                                  .replace(":", "");
        String id = actionButtonLabel(form, action).replace(" ", "")
                                                   .replace("_", "")
                                                   .replace(".", "")
                                                   .replace(":", "");
        return project + ":" + prefix + ".t." + id;
    }

    /**
     * An action's button. What the object form of the action declares (#9196) is added to the button
     * the bare name gives: its {@code label}, a {@code help} line the form shows with the button, the
     * {@code primary} look, and {@code visibleWhen} - the terms of its {@code when}, each naming the
     * form-model variable it reads, which the form evaluates on every change of its model. Each key is
     * emitted only when declared, so a form of bare names is generated as it always was.
     */
    private static Map<String, Object> actionButton(String action, FormIntent form, EntityIntent entity, boolean primaryDeclared) {
        FormActionIntent option = form.actionOption(action);
        Map<String, Object> button = new LinkedHashMap<>();
        button.put("controlId", "button");
        button.put("groupId", "fb-controls");
        button.put("label", actionButtonLabel(form, action));
        button.put("type", buttonType(action, option, primaryDeclared));
        // Close just dismisses the form (no task completion), so it must not act as a submit button.
        button.put("isSubmit", !isCloseAction(action));
        button.put("isCompact", false);
        button.put("callback", "on" + pascalCase(action) + "Clicked()");
        if (option != null && option.getHelp() != null) {
            button.put("help", option.getHelp()
                                     .trim());
        }
        if (option != null && option.getWhen() != null && entity != null) {
            button.put("visibleWhen", visibleWhenTerms(option.getWhen(), form, entity));
        }
        return button;
    }

    /**
     * The terms of an action's {@code when}, as the form evaluates them: {@code model} is the variable
     * of the form's model the term reads - the record's property, or for a one-hop
     * {@code relation.field} the {@code <relation>_<field>} variable the process's resolver publishes
     * for the form's field of that path - {@code equal} the comparison, and {@code value} the literal
     * as text. A term without a {@code value} is the presence test ({@code == null} / {@code != null}).
     * Status names are seed ids by now, and the parser has held every term to the grammar.
     */
    private static List<Map<String, Object>> visibleWhenTerms(Object when, FormIntent form, EntityIntent entity) {
        List<Map<String, Object>> terms = new ArrayList<>();
        for (String term : CheckSupport.terms(when)) {
            CheckSupport.Comparison comparison = CheckSupport.parse(term);
            if (comparison == null) {
                continue;
            }
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("model", modelVariable(comparison.property(), form, entity));
            map.put("equal", comparison.equal());
            if (!CheckSupport.isNullTest(comparison)) {
                map.put("value", CheckSupport.unquote(comparison.literal()));
            }
            terms.add(map);
        }
        return terms;
    }

    /** The form-model variable holding a condition's property - see {@link #visibleWhenTerms}. */
    private static String modelVariable(String property, FormIntent form, EntityIntent entity) {
        if (property.indexOf('.') > 0) {
            String listed = form.getFields()
                                .stream()
                                .filter(property::equalsIgnoreCase)
                                .findFirst()
                                .orElse(property);
            return listed.replace('.', '_');
        }
        FieldIntent field = CheckSupport.field(entity, property);
        if (field != null) {
            return IntentNaming.pascalCase(field.getName());
        }
        RelationIntent relation = CheckSupport.toOne(entity, property);
        return IntentNaming.pascalCase(relation == null ? property : relation.getName());
    }

    /**
     * The look of an action's button: the one its name implies, unless the form says which action is
     * its primary one (#9196) - that one is the filled primary, an action declaring
     * {@code primary: false} the outline, and once any action of the form is declared primary, every
     * other one whose name implied the primary look steps back to the outline too.
     */
    private static String buttonType(String action, FormActionIntent option, boolean primaryDeclared) {
        Boolean primary = option == null ? null : option.getPrimary();
        if (Boolean.TRUE.equals(primary)) {
            return "emphasized";
        }
        String inferred = buttonType(action);
        boolean demoted = Boolean.FALSE.equals(primary) || primaryDeclared;
        return demoted && "emphasized".equals(inferred) ? "outline" : inferred;
    }

    private static String buttonType(String action) {
        switch (action.toLowerCase(Locale.ROOT)) {
            case "close":
                // Non-completing dismiss: a bordered (outline) secondary button, distinct from the
                // primary action - "transparent" had no border until hover.
                return "outline";
            case "approve":
            case "accept":
            case "confirm":
                return "positive";
            case "reject":
            case "decline":
            case "delete":
            case "remove":
            case "cancel":
                return "negative";
            default:
                // Every other completing action (issue, send, save, submit, ...) is the task's primary
                // action -> emphasized, which the runtime renders as the primary (blue) button.
                return "emphasized";
        }
    }

    private static String displayLabel(String label, String name) {
        return label != null && !label.isBlank() ? label.trim() : humanize(name);
    }

    private static Control pickControl(FieldIntent field) {
        if (field == null || field.getType() == null) {
            return new Control("input-textfield", "text");
        }
        switch (field.getType()
                     .toLowerCase(Locale.ROOT)) {
            case "text":
                return new Control("input-textarea", "text");
            case "integer":
            case "int":
            case "long":
            case "decimal":
            case "double":
                return new Control("input-number", "number");
            case "boolean":
                return new Control("input-checkbox", null);
            case "date":
                return new Control("input-date", "date");
            case "timestamp":
                return new Control("input-datetime-local", "datetime-local");
            case "month":
                return new Control("input-month", "month");
            case "week":
                return new Control("input-week", "week");
            case "string":
                // format: url (#9249): the task form shows a read-only one as a link to open.
                return new Control("input-textfield", "url".equalsIgnoreCase(field.getFormat()) ? "url" : "text");
            case "uuid":
            default:
                return new Control("input-textfield", "text");
        }
    }

    /**
     * Convert a camelCase / snake_case / kebab-case identifier to a human label. {@code firstName}
     * becomes {@code First Name}; {@code from_date} becomes {@code From Date}.
     */
    private static String humanize(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length() + 4);
        boolean capitalizeNext = true;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '_' || c == '-') {
                out.append(' ');
                capitalizeNext = true;
                continue;
            }
            if (i > 0 && Character.isUpperCase(c) && !Character.isUpperCase(raw.charAt(i - 1))) {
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
     * Convert an action name to PascalCase suitable for an Angular callback identifier.
     * {@code submit-request} becomes {@code SubmitRequest}.
     */
    private static String pascalCase(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length());
        boolean capitalizeNext = true;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '_' || c == '-' || c == ' ') {
                capitalizeNext = true;
                continue;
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
     * Internal pairing of form-builder control id with HTML input type. The HTML {@code type} attribute
     * is omitted for control IDs that don't take one (e.g. checkbox).
     */
    private static final class Control {
        final String controlId;
        final String htmlType;

        Control(String controlId, String htmlType) {
            this.controlId = controlId;
            this.htmlType = htmlType;
        }
    }
}
