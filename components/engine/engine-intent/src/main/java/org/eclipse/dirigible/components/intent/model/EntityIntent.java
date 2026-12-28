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

import java.util.ArrayList;
import java.util.List;

import com.google.gson.annotations.SerializedName;

/**
 * Domain entity declaration in an {@code .intent}. Generates one EDM entity, one DSM table, one TS
 * or Java entity decorator, and a default repository / controller pair downstream.
 */
public class EntityIntent {

    private String name;
    private String description;
    /**
     * Optional {@code extends:} declaration. When present, this entity is an EXTENSION: it owns no
     * table of its own; its fields are contributed to the referenced base entity (folded into the base
     * table at generation). Authored as {@code extends: { model: <base-model>, entity: <base> }}
     * ({@code extends} is a Java keyword, so the field is {@code extend} bound to the YAML key).
     */
    @SerializedName("extends")
    private ExtendsIntent extend;
    /**
     * Optional entity classification. {@code setting} marks the entity as nomenclature / configuration
     * data: the EDM generator emits it with {@code type="SETTING"} so the template engine routes it
     * under the dashboard's Settings menu instead of generating a top-level perspective. Absent (the
     * default) means a regular managed entity.
     */
    private String kind;

    /**
     * Explicit presentation role that selects the entity's UI template - {@code Document},
     * {@code DocumentItem}, {@code Master}, {@code Detail}, {@code List}, {@code Setting}, or
     * {@code Calendar} (the role alias for {@code view: calendar} - the entity renders on the Harmonia
     * calendar, configured by the {@code calendar:} block; reserved values such as
     * {@code Board}/{@code Gantt} stay gated). Authoritative when set; otherwise the role is inferred
     * from structure and the legacy flags ({@code kind: setting}, an {@code *Item}-named child).
     */
    private String function;
    /**
     * Optional icon for the entity's navigation entry. A short icon name (e.g. {@code book},
     * {@code user}); the Harmonia UI renders it as a Lucide icon and the EDM generator also maps it to
     * a unicons SVG URL for the AngularJS perspective. Absent → a default list icon.
     */
    private String icon;
    /**
     * Whether the generator adds the four standard audit columns ({@code CreatedAt}, {@code CreatedBy},
     * {@code UpdatedAt}, {@code UpdatedBy}) the platform's {@code org.eclipse.dirigible.sdk.db} audit
     * annotations populate. Absent (the default) → no audit columns.
     */
    private Boolean audit;
    /**
     * Whether the generator keeps a full change history for this entity in a shadow table (a sibling
     * {@code
     *
    <TABLE>
     * _HISTORY}, like the multilingual {@code _LANG} table). Where {@link #audit} records only the LAST
     * writer and time in four columns of the row itself, the history records every write as field-level
     * deltas - property, old value, new value, who, when, and whether the write came from a user or
     * from the system (a roll-up, a workflow write-back). The generated repository appends the rows on
     * every write it performs and the record's form shows them in a read-only History panel; nothing
     * offers a write path to the shadow table. Absent (the default) → no history.
     */
    private Boolean history;
    /**
     * Optional navigation-group id. When set, the generated perspective for this entity carries this as
     * its {@code groupId}, so the shared application shell nests it under the matching navigation group
     * (defined once, e.g. in a dedicated navigation-groups project). Absent → the perspective is
     * top-level (or under the platform's default group). Does not affect the project's own standalone
     * shell.
     */
    private String group;
    /**
     * Optional Java import lines injected verbatim into the generated entity Repository so calculated
     * fields can reference custom classes - chiefly a {@code calculatedActionOnCreate} action's
     * {@code org.eclipse.dirigible.sdk.db.CalculatedField} implementation. A multi-line string of
     * {@code import ...;} statements; the EDM generator Base64-encodes it into the model's
     * {@code importsCode} the DAO template emits. Absent → no custom imports.
     */
    private String imports;
    /**
     * Marks the entity as <b>multilingual</b>: its translatable (string-typed) properties may carry
     * per-language values in a sibling {@code
     *
    <TABLE>
     * _LANG} table (the codbex convention). Emitted as the EDM entity attribute
     * {@code multilingual="true"}; the schema template then generates the language table and the Java
     * DAO template overlays translated values on every read for the caller's {@code Accept-Language}.
     * Translation rows are authored as {@code seeds} with a {@code language:} code.
     */
    private Boolean multilingual;
    /**
     * Marks a document entity as <b>duplicable</b>: its generated document view shows a built-in
     * Duplicate action that clones the current record (header + composition line items) into a new
     * draft and opens it. The clone creates through the normal REST create path, so the number
     * ({@code calculatedActionOnCreate}), the initial status ({@code init}) and calculated fields are
     * reassigned by the server. Absent (the default) → no Duplicate action.
     *
     * <p>
     * Authored either as the shorthand {@code duplicable: true} or as the object form
     * {@code duplicable: { defaults: {...}, reset: [...] }}, which says which fields the copy must NOT
     * carry over from the source (the invoice's date, due date and tax-event date). The parser
     * normalizes the shorthand to an empty object, so both arrive here as this type.
     */
    private DuplicateIntent duplicable;
    /**
     * Copies the lines of a picked source document on a plain create (issue #9194) - see
     * {@link CreateItemsIntent}. Absent (the default): a create writes the header alone.
     */
    private CreateItemsIntent createItems;
    /**
     * Optional explicit ordering of the generated UI controls (form inputs, list columns, detail rows)
     * by property name - fields and to-one relations interleaved, in the given order. Names match the
     * authored field / relation names (case-insensitive). Any property not listed keeps its default
     * position, appended after the listed ones. Absent → the default order (fields in declaration
     * order, then to-one relations), which pushes all relations to the end.
     */
    private List<String> order = new ArrayList<>();
    /**
     * Optional list-only column set and order (issue #7614): the property names - fields and to-one
     * relations, case-insensitive - the generated list tables show, in that order. When set it is the
     * exact column set: it overrides every property's {@code major} for the list, and {@code order}
     * keeps sequencing the form and detail rows alone. Absent or empty → the list shows the
     * {@code major} properties in control order, as before.
     */
    private List<String> list = new ArrayList<>();
    /**
     * Optional line under the record page's title (dirigible #8370): the own fields and to-one
     * relations it shows, in order - at most four, which is what fits one line. Absent → no line under
     * the title.
     */
    private List<String> subtitle = new ArrayList<>();
    /**
     * Optional banners on the record page (dirigible #8371): sentences shown above the form while the
     * record, or one of its related rows, needs attention - with the action that fixes it.
     */
    private List<BannerIntent> banners = new ArrayList<>();
    /**
     * Optional default ROW order (issue #7727): the property names - fields and to-one relations,
     * case-insensitive - the entity's rows are sorted by, each optionally with a direction
     * ({@code orderBy: [number]}, {@code orderBy: [{ field: date, dir: desc }, number]}). Applied as
     * the {@code ORDER BY} of the list endpoint (server side, so paging stays correct), hence also as
     * the sibling order of a {@code hierarchy:} tree, and as the option order of every to-one picker
     * targeting this entity - which overrides the display-text sort pickers otherwise default to. A
     * header click still re-sorts the list; this is only the default. Rows with equal values follow the
     * primary key; absent or empty &rarr; so does every row (#9890).
     */
    private List<OrderByIntent> orderBy = new ArrayList<>();
    /**
     * Optional names of fields and to-one relations this entity no longer has, whose columns a publish
     * removes from the live table, data included (#7635) - the explicit contract step of a schema
     * change. A field that is simply deleted from the intent keeps its column and its values, so a
     * mistaken removal or a rename costs nothing; listing it here is how the data is let go.
     */
    private List<String> dropped = new ArrayList<>();
    /**
     * Optional UI view type for this entity. {@code calendar} / {@code range} render its records as
     * events on a Harmonia calendar (see {@link #calendar}) - an ADDITIONAL page: the entity keeps the
     * list / manage / document layout inferred from structure (and everything it brings - the document
     * editor, Print, inline process tasks), the calendar becomes its landing browse page and that
     * layout's own list moves to {@code /<Entity>/list}. On a composition child the calendar is instead
     * how the master renders that child's panel. {@code slots} does replace the layout (it is an
     * authoring surface, not a second way to browse). Absent → no calendar page.
     */
    private String view;
    /**
     * Optional rendering of a document master's line-items pane. Default (unset) renders the items as
     * an editable table; {@code documentItemsLayout: chat} renders them as a conversation thread
     * (bubbles + a composer) - the document header/status/process stay intact. Only meaningful on a
     * document master. The third rendering, a calendar, is not declared here but on the items child
     * itself ({@code view: calendar}), which is where its date/title configuration lives; the two are
     * mutually exclusive.
     */
    private String documentItemsLayout;
    /** Calendar-view configuration; used when {@code view: calendar} or {@code view: range}. */
    private CalendarIntent calendar;
    /** Slots-view configuration; used when {@code view: slots}. */
    private SlotsIntent slots;
    private List<FieldIntent> fields = new ArrayList<>();
    private List<RelationIntent> relations = new ArrayList<>();
    /**
     * RETIRED spelling, bound only so the parser can reject it with a migration message: status-scoped
     * immutability is authored as {@code immutableWhen} since the rename.
     */
    private List<Integer> immutableIn;
    /**
     * Optional status-scoped immutability: a boolean expression over the entity's
     * {@code function: EntityStatus} relation - terms {@code <Status> == <seed id>} joined with
     * {@code ||} - while true the record is READ-ONLY for user writes (e.g.
     * {@code immutableWhen: "Status == 2"} = a POSTED journal entry can no longer be edited or deleted
     * through the REST surface). Workflow/system writes through the repository (storno generation,
     * roll-ups) are deliberately unaffected - this guards the USER surface. Requires the entity to
     * declare a {@code function: EntityStatus} relation.
     */
    private String immutableWhen;
    /**
     * Optional {@code refresh:} (issue #8375): the entity's pages re-read themselves while a record
     * they show is in one of the listed statuses - one the server moves on its own.
     */
    private RefreshIntent refresh;
    /**
     * Optional {@code share:} (issue #8613): the entity's issued copy may be handed to an external
     * reader through a link a user creates on the record. Absent, no link can exist for the entity.
     */
    private ShareIntent share;
    /**
     * Optional append-only marker: {@code immutable: true} makes every record READ-ONLY for user writes
     * from the moment it is created (audit trails, ledger lines, event logs) - REST update and delete
     * always return 409. System writes through the repository stay possible. Mutually exclusive with
     * {@code immutableWhen} - always-immutable subsumes any status scope.
     */
    private Boolean immutable;
    /**
     * Optional system-written marker (issue #8503): {@code systemWritten: true} declares that only the
     * application itself writes this entity - a create-from's {@code link:} row, a settlement's
     * allocation, a reaction or a delegate. The generated controllers refuse POST, PUT and DELETE with
     * 405 for every caller, ADMINISTRATOR included, and the generated pages offer no New, Edit or
     * Delete. Repository writes are unaffected, and so is the composition cascade of a master delete.
     */
    private Boolean systemWritten;
    /**
     * Optional date-based immutability: while the period covering the named date of this record is
     * closed, user writes are refused (409), exactly as for {@code immutableWhen}. Composes with the
     * status-scoped guard rather than replacing it - a record can be frozen by what it IS and by WHEN
     * it falls, independently.
     */
    private PeriodLockIntent immutableInPeriod;
    /**
     * Optional period-register marker: this entity's rows ARE the dated windows other entities are
     * locked by, and this names its two bounds and the statuses that mean CLOSED.
     */
    private PeriodIntent period;
    /**
     * Whether this composition child freezes together with its master ({@code locksWithMaster}, default
     * true). A master's {@code immutableWhen} locks the document's own CONTENT; it says nothing about a
     * child collection that is a different entity with its own controller and its own rules. Declaring
     * {@code locksWithMaster: false} keeps this collection's user-write affordances alive while the
     * master is locked - the settlement case: an issued invoice's lines are frozen, but the payment
     * allocations against it go on being recorded for months.
     */
    private Boolean locksWithMaster;
    /**
     * Status-gated panel ({@code visibleWhen}, dirigible #7502): on a composition child, the condition
     * under which its detail panel shows on the MASTER's page, read against the master record the page
     * holds and written in the master's own terms ({@code "Status != DRAFT"}). Until it holds the panel
     * is absent - a draft invoice shows no empty payments panel. UI-only: the child's rows, its own
     * write rules ({@code locksWithMaster}, {@code forbidWhen}) and its controller are unchanged, so a
     * master that regresses keeps the rows and only hides the panel.
     */
    private Object visibleWhen;
    /**
     * Optional hierarchy declaration: names this entity's to-one SELF-relation that forms the tree edge
     * (e.g. {@code hierarchy: Parent} on a chart-of-accounts Account). The generated list renders as a
     * tree, relations targeting this entity get a hierarchy-aware picker, and {@code leafOnly}
     * references become valid. Explicit by design - a self-FK alone does not imply a hierarchy.
     */
    private String hierarchy;

    /**
     * Names the field of THIS entity matched against the logged-in username to resolve the current
     * user's record (e.g. {@code identity: email}) - the mapping that personal surfaces are scoped by.
     * Declared once, on the entity that represents the person; consumers referencing it cross-model
     * inherit the mapping through the resolved model.
     */
    private String identity;

    /**
     * On the entity that declares {@code identity:}, the record made and kept for each member of the
     * tenant (#9180): which platform signals make it, what it is made with, what a member's removal and
     * erasure write on it. Null when the entity keeps no record per member.
     */
    private MembersIntent members;

    /**
     * A display-label expression - literals plus {@code &#123;field&#125;} /
     * {@code &#123;Relation.field&#125;} tokens (one hop; {@code |format} applies a date pattern to
     * temporal values). Generates a stored, read-only {@code Name} property recomputed by the
     * repository on every write, so lookups and dropdowns show it everywhere. Compose across hops by
     * referencing the related entity's own generated label: {@code &#123;Parent.Name&#125;}.
     */
    private String label;
    /**
     * Optional declarative validations - the cross-field / cross-line rules plain field attributes
     * cannot express: {@code exactlyOne} (row-level one-of), {@code itemsSumEqual} (the document's
     * items balance - the double-entry invariant) and {@code itemsMin} (minimum line count), the latter
     * two gated on an EntityStatus seed id so drafting stays unconstrained. See {@link CheckIntent}.
     */
    private List<CheckIntent> checks;
    /**
     * Optional business keys spanning more than one column - the composite counterpart of a field's
     * {@code unique}. Each entry names the fields and/or to-one relations the key spans and the message
     * a colliding write is answered with. Absent (the default) → the entity has no composite key.
     */
    private List<UniqueIntent> unique;

    /**
     * Optional read-only registers of the records that REFERENCE this entity - the reverse of an
     * incoming to-one association. Each entry lists a referencing entity's records, filtered to the
     * open record, on this entity's own page (a project-month showing its per-employee timesheet lines,
     * a customer showing its invoices). Declared here, on the referenced side, because the referencing
     * model may be generated later and in general is unknown to this one. See {@link RelatedIntent}.
     */
    private List<RelatedIntent> related = new ArrayList<>();

    /**
     * Optional declarative state machine over the entity's {@code function: EntityStatus} relation: the
     * whole set of legal status edges, enforced on EVERY status write (user form, workflow setter,
     * transition button, custom action) instead of only on the flips that happen to go through a
     * {@code transitions:} button. See {@link LifecycleIntent}.
     */
    private LifecycleIntent lifecycle;

    /**
     * Optional named enrichment PHASES this entity announces - the moments between "the row was
     * inserted" and "the row is complete" that a declarative consumer can bind to. An enrichment a
     * listener computes and writes back event-silently (a costing pool, a snapshot column, an external
     * lookup) publishes nothing, so a consumer bound to {@code onCreate} races it and reads the
     * un-enriched row. A phase is that write's own channel: the enriching listener applies the values
     * through the generated repository's {@code announce<Phase>} method - one write, so the value and
     * the notice commit together - and a consumer binds {@code event: { onPhase: <Entity>, phase:
     * <name> }} to observe the ENRICHED row. Absent (the default) → the entity announces no phase.
     */
    private List<String> phases = new ArrayList<>();

    /**
     * The entity events a tenant's external system may subscribe to as webhooks (#8689): any of
     * {@code created}, {@code updated}, {@code deleted} and {@code transitioned}. The Java DAO template
     * renders them into a {@code <Entity>.webhooks.json} descriptor the platform's webhook registry
     * validates a subscription against, so an internal channel never becomes a public contract by
     * accident. Absent (the default) - no event of the entity is exposed, and nothing is generated.
     */
    private List<String> webhooks = new ArrayList<>();

    /**
     * On a {@code function: Snapshot} child only: the fixed print-template language its generated
     * copies are rendered in (a {@code languages:} code, e.g. {@code bg}). Mutually exclusive with
     * {@link #languageFrom}; absent both, the mint falls back to the first entry of the tenant-resolved
     * application language set at run time.
     */
    private String language;
    /**
     * On a {@code function: Snapshot} child only: a {@code relation.field} path on the snapshot's
     * DOCUMENT MASTER that determines the render language per record (e.g.
     * {@code languageFrom: customer.language} - the customer decides the invoice's language). The
     * relation is a to-one of the master; the field a string field of its target. Mutually exclusive
     * with {@link #language}; a blank resolved value falls back like an absent knob.
     */
    private String languageFrom;
    /**
     * On a {@code function: Snapshot} child only: the name its minted copies are stored under - a
     * pattern of literals and {@code {token}} interpolations over the DOCUMENT MASTER
     * ({@code {Number}_{Date:yyyyMMdd}_{Company.ShortName|Company.Name}}), with {@code _v<version>} and
     * {@code .pdf} appended (the version suffix is skipped when the pattern places {@code {Version}}
     * itself). Absent, the name is the document's own number, or the master's name plus the record id
     * when it has none, plus the version - the same expression the mailed copy uses, so the archive and
     * the customer's inbox no longer disagree about what the document is called.
     */
    private String fileName;


    public String getName() {
        return name;
    }

    public String getView() {
        return view;
    }

    public void setView(String view) {
        this.view = view;
    }

    private boolean viewIs(String role) {
        return view != null && role.equalsIgnoreCase(view.trim());
    }

    /**
     * Whether this entity uses the calendar renderer - {@code view: calendar}, {@code view: range}, or
     * the presentation role {@code function: Calendar} (the role alias for {@code view: calendar}; the
     * {@code calendar:} block configures it either way).
     */
    public boolean isCalendar() {
        return viewIs("calendar") || viewIs("range") || functionIs("Calendar");
    }

    /**
     * Whether this entity is a date-range/span calendar ({@code view: range}) - events span start..end,
     * all-day.
     */
    public boolean isRange() {
        return viewIs("range");
    }

    /** Whether this entity is rendered as a slot picker ({@code view: slots}). */
    public boolean isSlots() {
        return viewIs("slots");
    }

    public String getDocumentItemsLayout() {
        return documentItemsLayout;
    }

    public void setDocumentItemsLayout(String documentItemsLayout) {
        this.documentItemsLayout = documentItemsLayout;
    }

    /**
     * Whether this document master renders its line-items as a chat thread ({@code documentItemsLayout:
     * chat}) instead of the default editable table.
     */
    public boolean isChatItems() {
        return documentItemsLayout != null && "chat".equalsIgnoreCase(documentItemsLayout.trim());
    }

    public CalendarIntent getCalendar() {
        return calendar;
    }

    public void setCalendar(CalendarIntent calendar) {
        this.calendar = calendar;
    }

    public SlotsIntent getSlots() {
        return slots;
    }

    public void setSlots(SlotsIntent slots) {
        this.slots = slots;
    }

    public List<String> getDropped() {
        return dropped;
    }

    public void setDropped(List<String> dropped) {
        this.dropped = dropped == null ? new ArrayList<>() : dropped;
    }

    public List<String> getOrder() {
        return order;
    }

    public void setOrder(List<String> order) {
        this.order = order == null ? new ArrayList<>() : order;
    }

    public List<BannerIntent> getBanners() {
        return banners;
    }

    public void setBanners(List<BannerIntent> banners) {
        this.banners = banners == null ? new ArrayList<>() : banners;
    }

    public List<String> getSubtitle() {
        return subtitle;
    }

    public void setSubtitle(List<String> subtitle) {
        this.subtitle = subtitle == null ? new ArrayList<>() : subtitle;
    }

    public List<String> getList() {
        return list;
    }

    public void setList(List<String> list) {
        this.list = list == null ? new ArrayList<>() : list;
    }

    public List<OrderByIntent> getOrderBy() {
        return orderBy;
    }

    public void setOrderBy(List<OrderByIntent> orderBy) {
        this.orderBy = orderBy == null ? new ArrayList<>() : orderBy;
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

    public ExtendsIntent getExtend() {
        return extend;
    }

    public void setExtend(ExtendsIntent extend) {
        this.extend = extend;
    }

    public String getFunction() {
        return function;
    }

    public void setFunction(String function) {
        this.function = function;
    }

    /** Case-insensitive test that the entity's {@code function} equals the given role. */
    private boolean functionIs(String role) {
        return function != null && role.equalsIgnoreCase(function.trim());
    }

    /**
     * Whether this entity is declared as a setting / nomenclature - the explicit
     * {@code function: Setting}, or the legacy {@code kind: setting}.
     */
    public boolean isSetting() {
        return functionIs("Setting") || "setting".equalsIgnoreCase(kind);
    }

    /** Whether this entity is explicitly declared a document master ({@code function: Document}). */
    public boolean isDocument() {
        return functionIs("Document");
    }

    /**
     * Whether this entity is explicitly declared the line-items of its composition parent document
     * ({@code function: DocumentItem}) - the explicit form of the legacy {@code *Item} naming.
     */
    public boolean isDocumentItem() {
        return functionIs("DocumentItem");
    }

    /**
     * Whether this entity is a file-attachment child ({@code function: Attachment}) - a composition
     * detail of its master holding one uploaded file's metadata (the bytes live in the CMS). The EDM
     * generator injects the standard attachment columns; the generated controller and Harmonia view
     * render it as an "Attachments" section.
     */
    public boolean isAttachment() {
        return functionIs("Attachment");
    }

    /**
     * Whether this entity is a generated-copy child ({@code function: Snapshot}) - a composition detail
     * holding one system-generated, immutable, versioned file (e.g. the printed invoice stored on
     * issue). Like an attachment it carries the standard file-metadata columns and renders in the Files
     * panel, but read-only (download + list only; created server-side, never uploaded or deleted by the
     * user) and with an added {@code Version} column.
     */
    public boolean isSnapshot() {
        return functionIs("Snapshot");
    }

    /**
     * Whether this entity is any file-child kind (attachment or snapshot) - shares metadata injection.
     */
    public boolean isFileChild() {
        return isAttachment() || isSnapshot();
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getIcon() {
        return icon;
    }

    public void setIcon(String icon) {
        this.icon = icon;
    }

    /** Whether this entity gets the four standard audit columns ({@code audit: true}). */
    public boolean isAudited() {
        return Boolean.TRUE.equals(audit);
    }

    public Boolean getAudit() {
        return audit;
    }

    public void setAudit(Boolean audit) {
        this.audit = audit;
    }

    /** Whether this entity keeps a full field-level change history in a shadow table. */
    public boolean isHistorized() {
        return Boolean.TRUE.equals(history);
    }

    public Boolean getHistory() {
        return history;
    }

    public void setHistory(Boolean history) {
        this.history = history;
    }

    public String getGroup() {
        return group;
    }

    public void setGroup(String group) {
        this.group = group;
    }

    public String getImports() {
        return imports;
    }

    public void setImports(String imports) {
        this.imports = imports;
    }

    public List<FieldIntent> getFields() {
        return fields;
    }

    public void setFields(List<FieldIntent> fields) {
        this.fields = fields == null ? new ArrayList<>() : fields;
    }

    public List<Integer> getImmutableIn() {
        return immutableIn;
    }

    public void setImmutableIn(List<Integer> immutableIn) {
        this.immutableIn = immutableIn;
    }

    public String getImmutableWhen() {
        return immutableWhen;
    }

    public RefreshIntent getRefresh() {
        return refresh;
    }

    public void setRefresh(RefreshIntent refresh) {
        this.refresh = refresh;
    }

    public ShareIntent getShare() {
        return share;
    }

    public void setShare(ShareIntent share) {
        this.share = share;
    }

    public void setImmutableWhen(String immutableWhen) {
        this.immutableWhen = immutableWhen;
    }

    public Boolean getImmutable() {
        return immutable;
    }

    public void setImmutable(Boolean immutable) {
        this.immutable = immutable;
    }

    public Boolean getSystemWritten() {
        return systemWritten;
    }

    public void setSystemWritten(Boolean systemWritten) {
        this.systemWritten = systemWritten;
    }

    /**
     * Whether only the application writes this entity ({@code systemWritten: true}).
     *
     * @return true only for an explicit {@code systemWritten: true}
     */
    public boolean isSystemWritten() {
        return Boolean.TRUE.equals(systemWritten);
    }

    public PeriodLockIntent getImmutableInPeriod() {
        return immutableInPeriod;
    }

    public void setImmutableInPeriod(PeriodLockIntent immutableInPeriod) {
        this.immutableInPeriod = immutableInPeriod;
    }

    public PeriodIntent getPeriod() {
        return period;
    }

    public void setPeriod(PeriodIntent period) {
        this.period = period;
    }

    public String getHierarchy() {
        return hierarchy;
    }

    public void setHierarchy(String hierarchy) {
        this.hierarchy = hierarchy;
    }

    /**
     * Gets the composite business keys.
     *
     * @return the unique declarations, never null
     */
    public List<String> getPhases() {
        return phases == null ? List.of() : phases;
    }

    public void setPhases(List<String> phases) {
        this.phases = phases;
    }

    /**
     * Gets the entity events exposed as webhooks.
     *
     * @return the actions, never null
     */
    public List<String> getWebhooks() {
        return webhooks == null ? List.of() : webhooks;
    }

    public void setWebhooks(List<String> webhooks) {
        this.webhooks = webhooks;
    }

    public List<UniqueIntent> getUnique() {
        return unique == null ? List.of() : unique;
    }

    public List<CheckIntent> getChecks() {
        return checks;
    }

    public void setChecks(List<CheckIntent> checks) {
        this.checks = checks;
    }

    public List<RelatedIntent> getRelated() {
        return related;
    }

    public void setRelated(List<RelatedIntent> related) {
        this.related = related == null ? new ArrayList<>() : related;
    }

    public LifecycleIntent getLifecycle() {
        return lifecycle;
    }

    public void setLifecycle(LifecycleIntent lifecycle) {
        this.lifecycle = lifecycle;
    }

    public List<RelationIntent> getRelations() {
        return relations;
    }

    public void setRelations(List<RelationIntent> relations) {
        this.relations = relations == null ? new ArrayList<>() : relations;
    }

    /** Whether this entity keeps per-language values in a sibling language table. */
    public boolean isMultilingual() {
        return multilingual != null && multilingual;
    }

    public Boolean getMultilingual() {
        return multilingual;
    }

    public void setMultilingual(Boolean multilingual) {
        this.multilingual = multilingual;
    }

    /**
     * Whether this entity's document view offers the built-in Duplicate action
     * ({@code duplicable: true}).
     */
    public boolean isDuplicable() {
        return duplicable != null;
    }

    public DuplicateIntent getDuplicable() {
        return duplicable;
    }

    /**
     * Whether this child collection freezes when its master becomes immutable. Defaults to TRUE, so an
     * entity that says nothing keeps the behaviour it has always had.
     */
    public boolean locksWithMaster() {
        return !Boolean.FALSE.equals(locksWithMaster);
    }

    public Boolean getLocksWithMaster() {
        return locksWithMaster;
    }

    public void setLocksWithMaster(Boolean locksWithMaster) {
        this.locksWithMaster = locksWithMaster;
    }

    public Object getVisibleWhen() {
        return visibleWhen;
    }

    public void setVisibleWhen(Object visibleWhen) {
        this.visibleWhen = visibleWhen;
    }

    public void setDuplicable(DuplicateIntent duplicable) {
        this.duplicable = duplicable;
    }

    public CreateItemsIntent getCreateItems() {
        return createItems;
    }

    public void setCreateItems(CreateItemsIntent createItems) {
        this.createItems = createItems;
    }

    public String getIdentity() {
        return identity;
    }

    public void setIdentity(String identity) {
        this.identity = identity;
    }

    public MembersIntent getMembers() {
        return members;
    }

    public void setMembers(MembersIntent members) {
        this.members = members;
    }

    public String getLabel() {
        return label;
    }

    public void setLabel(String label) {
        this.label = label;
    }

    public String getLanguage() {
        return language;
    }

    public void setLanguage(String language) {
        this.language = language;
    }

    public String getLanguageFrom() {
        return languageFrom;
    }

    public void setLanguageFrom(String languageFrom) {
        this.languageFrom = languageFrom;
    }

    public String getFileName() {
        return fileName;
    }

    public void setFileName(String fileName) {
        this.fileName = fileName;
    }
}
