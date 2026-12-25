/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.model;

import java.util.List;
import java.util.Map;

/**
 * Relationship between two {@link EntityIntent}s. {@link #kind} is one of {@code oneToMany},
 * {@code manyToOne}, {@code oneToOne}, {@code manyToMany}, {@code subset}. A {@code subset} is a
 * set-valued reference to a small lookup entity: the record holds a subset of the target's rows as
 * a single value (the selected keys, comma-separated, ascending, de-duplicated; empty selection =
 * null), never as rows - no FK, no link entity, no reverse navigation. For rows (bridge data,
 * forEach/related/rollups/reports), use {@code manyToMany} or author the intermediate entity.
 */
public class RelationIntent {

    private String name;
    private String kind;
    private String to;
    private boolean required;
    private boolean composition;
    private String description;
    /**
     * Whether a tool may answer this relation (dirigible #9351). {@code tools: false} keeps it out of
     * every tool the application offers to assistants - its result, its arguments and what a report
     * tool reads - while the pages and the REST API keep answering it. Absent means offered.
     */
    private Boolean tools;
    /**
     * Optional cross-model reference: the {@code uses[].model} alias of the intent model that owns the
     * {@link #to} target entity. Absent (the default) means the target is an entity in this same model.
     * Present means the relation is a cross-model association - the generator emits a
     * {@code PROJECTION} to the owner model plus an integer FK + dropdown, and never a local table for
     * the target.
     */
    private String model;
    /**
     * Optional name for the intermediate (link) entity a {@code manyToMany} materialises into -
     * {@code <Declaring><Target>} when absent. Use it to give the link a domain name
     * ({@code Enrollment} rather than {@code StudentCourse}) or to keep two n:m relations between the
     * same pair of entities apart. Valid on {@code manyToMany} only.
     */
    private String through;

    /**
     * Pre-rename boolean form of the status role - REJECTED by the parser with a clear migration
     * message; kept as a field only so the validator can detect it. Author {@code function:
     * EntityStatus} instead.
     */
    private boolean documentStatus;

    /**
     * Explicit relation role - currently {@code EntityStatus}: marks this to-one relation as the
     * entity's system-managed <b>status</b> (widget {@code DOCUMENT_STATUS}). Valid on ANY entity, not
     * only documents. It renders as a read-only coloured badge (title-bar pill in the document and
     * shared manage forms, badge pills in the list tables) instead of an editable dropdown - the value
     * is managed by the platform (an {@code init:} seed, a workflow step, a roll-up status), never
     * typed by the user. An entity whose status must be hand-set simply does not mark the relation.
     */
    private String function;
    /**
     * Optional initial value for this to-one relation's FK: the integer id of a seed row of the target
     * (e.g. a status nomenclature). Emitted as the FK column's {@code dataDefaultValue}, so a new row
     * gets this FK at the <b>database level</b> on insert when the column is left unset. Use this for
     * an initial document status (e.g. {@code Status} defaults to the DRAFT seed) instead of a process
     * step - a default is race-free, whereas a process step that sets it on start races the trigger's
     * {@code ProcessId} write-back. Named {@code init} for readability (it is the relation's analogue
     * of a field's {@code defaultValue}).
     */
    private String init;
    /**
     * The object form of {@link #init} ({@code init: { flag: Base }}, dirigible #8683): the name of the
     * target's fleet-wide {@code single:} boolean, so a new row takes the target row holding that flag
     * when it is created - none when no row holds it - instead of a fixed id. Transient: the parser
     * lifts it off the raw {@code init} mapping, so it is never a key an author spells on its own.
     */
    private transient String initFlag;
    /**
     * The other object form of {@link #init} ({@code init: { from: Kind, valueFrom: StartStatus }},
     * dirigible #9305): a to-one relation of this entity, whose record's {@code valueFrom} to-one a new
     * row takes when it is created - a start status that is data on a related row, not a constant.
     * Transient, lifted off the raw {@code init} mapping like {@link #initFlag}.
     */
    private transient String initFrom;
    /** The to-one of the {@link #initFrom} record whose value a new row takes (dirigible #9305). */
    private transient String initValueFrom;
    /**
     * Optional form-control width as a 12-column grid span (3/4/6/12: 3 = quarter, 4 = third, 6 = half,
     * 12 = full). Emitted as the FK property's {@code widgetSize}; the Harmonia form maps it to
     * {@code grid-column: span N}. Absent (the default) leaves it unset (the form falls back to half
     * width). Use a small span (e.g. 4) to pack several short dropdowns onto one row.
     */
    /**
     * Optional display label for the PICKER this relation renders as, replacing the humanized relation
     * name in every generated surface - the form control's caption, the list column header and the
     * details row - and seeding its en-US catalog entry (issue #7650).
     *
     * <p>
     * The same key a field carries (#6424), for the same reason: the humanized name is derived from an
     * identifier the author chose for the MODEL, and a picklist relation that cannot be called after
     * the thing it picks (because a stored column already owns that name) renders as the identifier -
     * {@code VatGroundPick} as "Vat Ground Pick". The generated en-US catalog is rewritten on every
     * Generate, so there is nowhere else to author the English caption.
     */
    private String label;

    /**
     * Optional label variants keyed by ISO 3166-1 alpha-2 <b>country</b> code (issue #7650), exactly as
     * on a field (#6424): what a picker is called may follow the tenant's country rather than the
     * reader's language, so the variant overrides {@link #label} in EVERY language.
     */
    private java.util.Map<String, String> countryLabels = new java.util.LinkedHashMap<>();

    private Integer size;
    /**
     * Whether this to-one relation shows as a column in the entity's list / document-items table
     * ({@code widgetIsMajor}). Defaults to {@code true} (relations are list columns). Set
     * {@code major: false} to keep the dropdown in the create/edit form and detail pane but off the
     * list table - the relation counterpart of a field's {@code major: false}.
     */
    private boolean major = true;
    /**
     * Optional list of the target entity's field names to surface as extra <b>read-only</b> columns
     * wherever this to-one relation shows as a lookup column (the master-detail / document allocation
     * tables). The FK lookup already fetches the referenced rows to resolve the display label, so these
     * columns are pulled from that same fetched row - no extra request, no URL construction (works for
     * a cross-model target too). Names are the target's logical field names (e.g.
     * {@code [date, number]}); the generator PascalCases them to match the REST JSON.
     */
    private List<String> show;

    /**
     * Optional Depends-On declaration: this dropdown reacts to a sibling to-one relation - its option
     * list is re-filtered (and a single match auto-selected) when the trigger's selection changes.
     * Emitted as the {@code widgetDependsOn*} attributes on the FK property. See
     * {@link DependsOnIntent}.
     *
     * <p>
     * One trigger, or a list of them (#9619): each trigger that holds a value adds its condition and an
     * empty one adds none, so a City picker narrows by the Region when one is picked and by the Country
     * otherwise. The parser wraps the one-trigger form into the list; the triggers after the first are
     * emitted as {@code widgetDependsOnMore}.
     */
    private List<DependsOnIntent> dependsOn;

    /**
     * A to-one that follows a value until the user picks one of their own (dirigible #9326): the record
     * whose field holds the longest proper prefix of a typed text ({@code longestPrefix(number)}), the
     * one record whose field equals a typed text or a part of it
     * ({@code lookup(id, substring(number, 1,
     * 1))}), or the record another to-one of the entity points at ({@code Parent.SettlementClass}). The
     * generated form previews it while the field is empty or still holds the value it computed; the
     * generated repository fills it only when it arrives empty, and no match leaves it empty. Its
     * object form ({@code follows: { of: Parent.SettlementClass, otherwise: 1 }}, dirigible #9475)
     * names the record taken when nothing matches - see {@link #followsOtherwise}. Beside
     * {@code readOnly: true} the relation is never a caller's: the form shows it disabled and previews
     * it, and the repository derives it again on every create and every full-row update.
     */
    private String follows;
    /**
     * The record a following relation takes when what it follows gives none ({@code follows: { of: ...,
     * otherwise: <seed id or name> }}, dirigible #9475) - the key of a row of the relation's target.
     * Transient: the parser lifts it off the raw {@code follows} mapping, so it is never a key an
     * author spells on its own.
     */
    private transient String followsOtherwise;

    /**
     * Optional static option filter: a single {@code <target property>: <literal>} pair that narrows
     * this dropdown's option list to the target rows matching it (e.g. a stock line's Product picker
     * showing only {@code Type: 1} = real products, never services). Unlike {@code dependsOn} (which
     * reacts to a sibling selection) the condition is constant. Emitted as the
     * {@code widgetOptionsFilterBy} / {@code widgetOptionsFilterValue} attributes on the FK property;
     * label-resolution lookups deliberately keep the full set so historical rows still resolve.
     */
    private Map<String, Object> where;

    /**
     * Optional picker rule (issue #7496): which TARGET rows this to-one's picker offers. A row failing
     * the rule is shown disabled with a message ({@code else: mark}, the default) or left out
     * ({@code else: hide}) - the customer with no registration number is visibly not pickable onto an
     * invoice, instead of being discovered only when the invoice is refused at Issue. Unlike
     * {@link #where} it names a completeness rule rather than narrowing to one value, and it never
     * gates the server. Emitted as the {@code widgetPickable} attribute on the FK property. See
     * {@link PickableIntent}.
     */
    private PickableIntent pickable;

    /**
     * Whether the picker of this to-one offers to create a target row inline (issue #7748) - the "New
     * &lt;Entity&gt;" button beside the form's and the document header's dropdown, and in the document
     * item dialog. Absent, the generated UI decides as it always did (offered for any target outside
     * Settings). {@code false} keeps the picker to existing rows: a row created from the dialog commits
     * ON ITS OWN, before the record holding the relation is saved, so its create-time consumers run
     * first - an {@code autoAllocate} settlement spread such a payment over the oldest open invoice and
     * the allocation the clerk was entering was then refused. The value already held keeps its label
     * either way.
     */
    private Boolean inlineCreate;

    /**
     * Restricts this to-one relation to LEAF nodes of its (hierarchical) target: the picker offers only
     * childless nodes and the generated REST validation rejects an FK to a node with children (e.g. a
     * journal line may reference an analytical account, never a synthetic one). Valid only when the
     * target entity declares {@code hierarchy}.
     */
    private boolean leafOnly;

    /**
     * What a DELETE of the MASTER does to this composition's children - {@code cascade} (the default)
     * or {@code refuse}. Valid on a {@code composition: true} to-one only, where it is the child that
     * declares the ownership edge.
     *
     * <p>
     * {@code cascade}: the master's generated repository deletes the children with it, in the same
     * transaction and through their own repository, so each child's {@code -deleted} event fires and
     * every roll-up over the child relinquishes what it counted. {@code refuse}: the master's delete is
     * rejected while any child exists, naming both entities - for a document whose lines must be
     * removed deliberately. Either way no row is left pointing at a master that is gone: an orphan is
     * invisible in the UI (no parent page renders it) and still counted by every report and roll-up
     * over the child.
     */
    private String whenMasterDeleted;

    /**
     * What a DELETE of this to-one relation's TARGET does when this entity still references it -
     * {@code restrict} refuses the target's delete while any referencing row exists, naming both
     * entities and the count. Valid on a {@code manyToOne}/{@code oneToOne} that is NOT a
     * {@code composition} (composition already answers this through {@code whenMasterDeleted}) and, in
     * this v1, only same-model - the target's repository is constructed directly, which a cross-model
     * reference cannot resolve.
     */
    private String whenTargetDeleted;

    /**
     * Marks this to-one relation as the OWNER of the record for the personal surface: on the generated
     * personal (my) REST controller, reads are filtered to the logged-in user's mapped identity record
     * and writes force this FK server-side. Valid only when the target entity declares
     * {@code identity}. Composition children inherit the scope through their parent chain.
     */
    private boolean personal;

    /**
     * When set together with {@link #personal}, the personal (my) surface is READ-ONLY for the owner:
     * the generated {@code <Entity>MyController} exposes only the scoped reads (getAll / get / count)
     * and its create/update/delete return 405, and the personal pages render without New / Edit /
     * Delete. Use for records the owner may SEE but never author (a leave-balance account, a payslip);
     * the regular (power) controller is unaffected. Ignored unless {@link #personal} is also true.
     */
    private boolean personalReadOnly;

    /**
     * Marks this to-one relation as the OWNER of the record for the PARTNER surface: the generated
     * partner REST controller scopes reads to the logged-in external partner's mapped identity record
     * and forces this FK server-side on writes, and the partner perspective registers on the Partner
     * shell's extension point (disjoint from the personal shell). The exact mirror of {@link #personal}
     * keyed to an external partner entity (Customer / Supplier, which carry {@code identity: email}).
     * Valid only when the target declares {@code identity}. Composition children inherit the scope.
     */
    private boolean partner;

    /**
     * Marks this to-one relation as the record's OWNER on the STANDARD surface (dirigible #8499): the
     * generated controller's list, count and search narrow to the rows whose FK is the logged-in user's
     * mapped identity record when the caller asks for {@code ?mine=true}, and the manage list offers an
     * All / Mine toggle. The controller, its roles and every other surface are unchanged - unlike
     * {@link #personal}, no extra controller or Personal-shell page is generated. Valid only when the
     * target declares {@code identity}; at most one per entity.
     */
    private boolean owner;

    /**
     * Optional fully-qualified Java class that computes this to-one relation's FK on create - the
     * relation counterpart of {@link FieldIntent#getCalculatedActionOnCreate()}, for a default that
     * must be DERIVED rather than fixed. {@code init:} already covers the fixed case (a literal target
     * seed id); this covers "read it off another record" - a document's currency defaulting from its
     * company's base currency - which no other hook expresses: {@code init:} is a literal, {@code
     * dependsOn} is a UI-only cascade, and the {@code setRelationField} process step also takes a
     * literal id.
     *
     * <p>
     * The class is a {@code @Component} implementing
     * {@code org.eclipse.dirigible.sdk.db.CalculatedField} returning the FK's Java type (an
     * {@code Integer} for the usual integer-keyed target); the generated repository invokes it as
     * {@code Beans.get(<class>.class).calculate(entity)} and assigns the result to the FK property.
     * Reference the class from the owning entity's {@link EntityIntent#getImports()}. Valid on
     * {@code manyToOne}/{@code oneToOne} only.
     */
    private String calculatedActionOnCreate;

    /**
     * Optional fully-qualified Java class that computes this to-one relation's FK on update (see
     * {@link #calculatedActionOnCreate}).
     */
    private String calculatedActionOnUpdate;

    /**
     * Marks this to-one relation as picked on CREATE and fixed from then on (dirigible #7903): the New
     * form offers the picker, the Edit form renders it read-only, and a user update through any
     * generated REST controller that carries a different value than the stored row is refused with a
     * 409 whose message is translatable under {@code checks.<Entity>_fixed_<Relation>}. A payload that
     * omits the relation keeps the stored value. System writes (roll-ups, workflow steps, generates)
     * reach the repository directly and are unaffected. Valid on a {@code manyToOne}/{@code oneToOne}
     * that is not an EntityStatus and not recomputed on update. A composition parent is fixed after
     * create without it (dirigible #8306, see {@link #isFixedOnceCreated()}), so on a composition it is
     * accepted and changes nothing.
     */
    private boolean fixedAfterCreate;
    /**
     * Fixed while other records reference this one ({@code fixedWhenReferenced: true}, dirigible #8194
     * - the relation twin of the field key): the FK stays re-pickable while nothing references the
     * record, and from the first reference on a user update through the generated controllers that
     * changes it is answered 409 under {@code checks.<Entity>_fixedWhenReferenced_<Relation>}. Valid
     * where {@link #fixedAfterCreate} is.
     */
    private boolean fixedWhenReferenced;
    /**
     * A to-one only the system sets ({@code readOnly: true}, dirigible #8662) - a storno's link to the
     * order it reverses, written by a posting delegate. Emitted as the FK property's
     * {@code isReadOnlyProperty}, the same flag a {@code readOnly} field carries: the New and Edit
     * forms render no picker (a set value is shown in the record's read-only details), the generated
     * controllers drop a value a create carries and keep the stored one on update, and repository
     * writes (create-from, postings, delegates, workflow steps) still set it. Beside {@code follows:}
     * (dirigible #9475) the value is derived instead: the forms show the picker disabled, and the
     * repository computes it on every create and full-row update, whoever writes. Valid on a plain
     * {@code manyToOne}/{@code oneToOne} - not an EntityStatus, a composition parent, the
     * personal/partner/owner relation, nor beside a calculated action or the fixed keys.
     */
    private boolean readOnly;
    /**
     * Declares this self-reference a TREE edge ({@code tree: true}, dirigible #7988): the generated
     * repository refuses a create or update whose value is the row itself or one of its own
     * descendants, so every walk up the edge (a tree view, a roll-up, a breadcrumb) ends at a root.
     * Valid on a plain same-entity {@code manyToOne} only. The edge an entity names in
     * {@code hierarchy:} is a tree without declaring it.
     */
    private boolean tree;
    /**
     * What a write that would close a cycle on a {@link #tree} edge is refused with
     * ({@code treeMessage:}), instead of the generated sentence. Valid only beside {@code tree: true}.
     */
    private String treeMessage;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getKind() {
        return kind;
    }

    public void setKind(String kind) {
        this.kind = kind;
    }

    public Boolean getTools() {
        return tools;
    }

    public void setTools(Boolean tools) {
        this.tools = tools;
    }

    /**
     * Whether this relation is kept out of tools ({@code tools: false}).
     *
     * @return true when no tool may answer it
     */
    public boolean isKeptOutOfTools() {
        return Boolean.FALSE.equals(tools);
    }

    public String getTo() {
        return to;
    }

    public void setTo(String to) {
        this.to = to;
    }

    public boolean isRequired() {
        return required;
    }

    public void setRequired(boolean required) {
        this.required = required;
    }

    public boolean isComposition() {
        return composition;
    }

    public void setComposition(boolean composition) {
        this.composition = composition;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getModel() {
        return model;
    }

    public void setModel(String model) {
        this.model = model;
    }

    /** Whether this relation targets an entity owned by another intent model. */
    public boolean isCrossModel() {
        return model != null && !model.isBlank();
    }

    public String getThrough() {
        return through;
    }

    public void setThrough(String through) {
        this.through = through;
    }

    public String getFunction() {
        return function;
    }

    public void setFunction(String function) {
        this.function = function;
    }

    /**
     * Whether this to-one relation is the entity's status badge - {@code function: EntityStatus}. The
     * pre-rename {@code function: DocumentStatus} and the {@code documentStatus: true} boolean are
     * rejected at parse time with a migration message.
     */
    public boolean isEntityStatus() {
        return function != null && "EntityStatus".equalsIgnoreCase(function.trim());
    }

    /** Whether the pre-rename {@code documentStatus: true} boolean was authored (parse-rejected). */
    public boolean isLegacyDocumentStatus() {
        return documentStatus;
    }

    public void setDocumentStatus(boolean documentStatus) {
        this.documentStatus = documentStatus;
    }

    public String getInit() {
        return init;
    }

    public void setInit(String init) {
        this.init = init;
    }

    public String getInitFlag() {
        return initFlag;
    }

    public void setInitFlag(String initFlag) {
        this.initFlag = initFlag;
    }

    public String getInitFrom() {
        return initFrom;
    }

    public void setInitFrom(String initFrom) {
        this.initFrom = initFrom;
    }

    public String getInitValueFrom() {
        return initValueFrom;
    }

    public void setInitValueFrom(String initValueFrom) {
        this.initValueFrom = initValueFrom;
    }

    public Integer getSize() {
        return size;
    }

    public void setSize(Integer size) {
        this.size = size;
    }

    public String getLabel() {
        return label;
    }

    public void setLabel(String label) {
        this.label = label;
    }

    public java.util.Map<String, String> getCountryLabels() {
        return countryLabels;
    }

    public void setCountryLabels(java.util.Map<String, String> countryLabels) {
        this.countryLabels = countryLabels == null ? new java.util.LinkedHashMap<>() : countryLabels;
    }

    public boolean isMajor() {
        return major;
    }

    public void setMajor(boolean major) {
        this.major = major;
    }

    public List<String> getShow() {
        return show;
    }

    public void setShow(List<String> show) {
        this.show = show;
    }

    /** The first (or only) trigger, or null when none is declared. */
    public DependsOnIntent getDependsOn() {
        return dependsOn == null || dependsOn.isEmpty() ? null : dependsOn.get(0);
    }

    /** Every trigger in the order declared; empty when none is. */
    public List<DependsOnIntent> getDependsOnTriggers() {
        return dependsOn == null ? List.of() : dependsOn;
    }

    public void setDependsOn(DependsOnIntent dependsOn) {
        this.dependsOn = dependsOn == null ? null : List.of(dependsOn);
    }

    public String getFollows() {
        return follows;
    }

    public void setFollows(String follows) {
        this.follows = follows;
    }

    public String getFollowsOtherwise() {
        return followsOtherwise;
    }

    public void setFollowsOtherwise(String followsOtherwise) {
        this.followsOtherwise = followsOtherwise;
    }

    public Map<String, Object> getWhere() {
        return where;
    }

    public void setWhere(Map<String, Object> where) {
        this.where = where;
    }

    public PickableIntent getPickable() {
        return pickable;
    }

    public void setPickable(PickableIntent pickable) {
        this.pickable = pickable;
    }

    public Boolean getInlineCreate() {
        return inlineCreate;
    }

    public void setInlineCreate(Boolean inlineCreate) {
        this.inlineCreate = inlineCreate;
    }

    /**
     * Whether the author turned the inline create off.
     *
     * @return true only for an explicit {@code inlineCreate: false}
     */
    public boolean isInlineCreateDisabled() {
        return Boolean.FALSE.equals(inlineCreate);
    }

    public String getWhenMasterDeleted() {
        return whenMasterDeleted;
    }

    public void setWhenMasterDeleted(String whenMasterDeleted) {
        this.whenMasterDeleted = whenMasterDeleted;
    }

    /**
     * Whether a delete of the master must be REFUSED while this composition has children, rather than
     * cascading into them.
     *
     * @return true when {@code whenMasterDeleted: refuse} was authored
     */
    public boolean isMasterDeleteRefused() {
        return "refuse".equals(whenMasterDeleted == null ? null : whenMasterDeleted.trim());
    }

    public String getWhenTargetDeleted() {
        return whenTargetDeleted;
    }

    public void setWhenTargetDeleted(String whenTargetDeleted) {
        this.whenTargetDeleted = whenTargetDeleted;
    }

    /**
     * What a DELETE of the record this to-one points at does to the records pointing at it:
     * {@code restrict} (refused while they exist), {@code nullify} (their foreign key is cleared) or
     * {@code cascade} (they are deleted with it). The authored value, else {@code restrict} - a
     * reference left pointing at a deleted record is never a valid state (#7547). Meaningful only on a
     * plain (non-composition) to-one association.
     *
     * @return the rule, never null
     */
    public String getTargetDeleteRule() {
        return whenTargetDeleted == null || whenTargetDeleted.isBlank() ? "restrict" : whenTargetDeleted.trim();
    }

    public boolean isLeafOnly() {
        return leafOnly;
    }

    public void setLeafOnly(boolean leafOnly) {
        this.leafOnly = leafOnly;
    }

    public boolean isPersonal() {
        return personal;
    }

    public void setPersonal(boolean personal) {
        this.personal = personal;
    }

    public boolean isPersonalReadOnly() {
        return personalReadOnly;
    }

    public void setPersonalReadOnly(boolean personalReadOnly) {
        this.personalReadOnly = personalReadOnly;
    }

    public boolean isPartner() {
        return partner;
    }

    public void setPartner(boolean partner) {
        this.partner = partner;
    }

    public boolean isOwner() {
        return owner;
    }

    public void setOwner(boolean owner) {
        this.owner = owner;
    }

    public String getCalculatedActionOnCreate() {
        return calculatedActionOnCreate;
    }

    public void setCalculatedActionOnCreate(String calculatedActionOnCreate) {
        this.calculatedActionOnCreate = calculatedActionOnCreate;
    }

    public String getCalculatedActionOnUpdate() {
        return calculatedActionOnUpdate;
    }

    public void setCalculatedActionOnUpdate(String calculatedActionOnUpdate) {
        this.calculatedActionOnUpdate = calculatedActionOnUpdate;
    }

    public boolean isFixedAfterCreate() {
        return fixedAfterCreate;
    }

    public void setFixedAfterCreate(boolean fixedAfterCreate) {
        this.fixedAfterCreate = fixedAfterCreate;
    }

    public boolean isTree() {
        return tree;
    }

    public void setTree(boolean tree) {
        this.tree = tree;
    }

    public String getTreeMessage() {
        return treeMessage;
    }

    public void setTreeMessage(String treeMessage) {
        this.treeMessage = treeMessage;
    }

    public boolean isFixedWhenReferenced() {
        return fixedWhenReferenced;
    }

    public void setFixedWhenReferenced(boolean fixedWhenReferenced) {
        this.fixedWhenReferenced = fixedWhenReferenced;
    }

    public boolean isReadOnly() {
        return readOnly;
    }

    public void setReadOnly(boolean readOnly) {
        this.readOnly = readOnly;
    }

    /**
     * Whether this relation's FK is fixed once the record exists: an explicit {@code fixedAfterCreate}
     * (dirigible #7903), or a composition parent (#8306) - a detail line belongs to the master it was
     * created on, and a PUT naming another master would move the line and its amounts to that master.
     * Moving a line is a delete plus a create on the other master.
     */
    public boolean isFixedOnceCreated() {
        return fixedAfterCreate || composition;
    }

    /** Whether this relation's FK is computed (has a create or update action). */
    public boolean isCalculated() {
        return (calculatedActionOnCreate != null && !calculatedActionOnCreate.isBlank())
                || (calculatedActionOnUpdate != null && !calculatedActionOnUpdate.isBlank());
    }
}
