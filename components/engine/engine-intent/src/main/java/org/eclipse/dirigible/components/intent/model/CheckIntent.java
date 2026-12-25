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

/**
 * A declarative validation on an {@link EntityIntent} - the cross-field / cross-line rules a plain
 * {@code required}/{@code unique} cannot express. Five kinds:
 * <ul>
 * <li>{@code exactlyOne} (row-level): exactly one of {@link #fields} is non-null on the record (a
 * journal line is either debit or credit) - enforced on every user write;</li>
 * <li>{@code compare}: {@link #field} compared with {@link #op} either to {@link #than} - another
 * value of the SAME row that it must stand in a relation to (a due date not before the document
 * date, a validity end not before its start) - or to a {@link #value} LITERAL (a quantity greater
 * than zero, a percentage at most 100, a date not in the past). Row-level by default, so it is
 * enforced on every user write; with a {@link #status} gate it is the repository's, and holds when
 * the record is persisted carrying that status - "days &gt; 0 before SUBMITTED" rather than on the
 * first draft;</li>
 * <li>{@code agree}: the two to-one {@link #relations} of a junction row must AGREE on
 * {@link #onProperty} - the property both their targets declare (a payment allocated against an
 * invoice of another customer, or in another currency, is the rule a hand-written guard class used
 * to carry). Row-level, so it is enforced on every user write; {@link #whenNull} decides what an
 * unset side means, and defaults to skipping (the relation's own {@code required} is what makes it
 * mandatory);</li>
 * <li>{@code requiredWhen}: {@link #field} - the record's own field, or a one-hop
 * {@code Relation.field} - must carry a value while {@link #when} holds (an e-mailed invoice needs
 * the customer's address); a {@link #when} term may name a one-hop {@code Relation.field} too (a
 * business customer's registration number, keyed on the customer's kind). Enforced on every user
 * write, or, with a {@link #status} gate, when the document is persisted carrying that status - the
 * moment the value is finally needed;</li>
 * <li>{@code forbidWhen}: the reject-twin of {@code requiredWhen} - reject the write while
 * {@link #when} holds (a payment allocation cannot be added to an already PAID invoice). It carries
 * no {@link #field}/value, only the condition; a {@link #when} term may name a one-hop
 * {@code Relation.field}, so a child can test its parent (the status literal there resolving
 * against the relation target's nomenclature). Same gate rule as {@code requiredWhen}: no gate =
 * every user write (a 400 the generated controller raises), a gate = the repository when the record
 * is persisted carrying that status;</li>
 * <li>{@code itemsSumEqual} (document-level): the sums of the two {@link #over} fields across the
 * document's composition items are equal (the double-entry invariant) - enforced when the document
 * is persisted carrying the {@link #status} gate seed id, i.e. at the workflow transition;</li>
 * <li>{@code itemsMin} (document-level): the document has at least {@link #count} items - same
 * gate.</li>
 * <li>{@code duplicate} and {@code itemsCompare}: the soft tier only - see {@link #severity};
 * {@link #except} leaves a shared placeholder value out of a {@code duplicate}.</li>
 * <li>{@code exists}: the write is refused unless a row of ANOTHER {@link #entity} - owned by this
 * model or, with {@link #model}, by one it {@code uses:} - carries the values {@link #match} reads
 * off the record (a billable expense line needs the employee's assignment to the project). Same
 * routing as {@code requiredWhen}: no gate = every user write, a {@link #status} gate = the
 * repository at that transition; {@link #when} narrows it, and a null match value skips it.</li>
 * <li>{@code notExists}: the inverse - the move into the {@link #status} gate is refused WHILE a
 * row of {@link #entity} matches {@link #match} and every {@link #where} term (a month is not
 * closed while a draft entry is dated inside it, a deal is not marked lost while one of its
 * quotations is accepted). Always gated; {@link #model} may also name a model this one does not
 * {@code uses:}, whose rows are then counted by name at runtime. With {@link #having} the rows
 * refuse the move only while an aggregate of them holds (a store is not closed while the signed sum
 * of its stock movements is not zero).</li>
 * </ul>
 */
public class CheckIntent {

    private String kind;
    /** {@code exactlyOne}: the record's own fields, exactly one of which must be non-null. */
    private List<String> fields;
    /**
     * The value the check is ABOUT - the two row-level kinds that name one share the key.
     * {@code compare}: the record's own field on the left of the comparison. {@code requiredWhen}: the
     * value that must be present - the record's own field, or a one-hop {@code Relation.field} over a
     * to-one (whose target may be owned by another model, as everywhere else a path is walked).
     */
    private String field;
    /**
     * {@code compare}: the comparison - {@code ge}, {@code gt}, {@code le}, {@code lt}, {@code eq} or
     * {@code ne}. Required: an omitted operator has no defensible default (a due date not BEFORE the
     * document date and one strictly AFTER it are different rules).
     */
    private String op;
    /** {@code compare}: the record's own field on the right of the comparison. */
    private String than;
    /**
     * {@code compare}: a LITERAL on the right of the comparison, the alternative to {@link #than}
     * (issue #7338) - exactly one of the two, since a comparison has one right-hand side. Typed by the
     * field it is compared with: a number for a numeric field, and for a temporal one either a moment
     * ({@code CURRENT_DATE}, {@code CURRENT_TIMESTAMP}, {@code NOW}, with at most one signed ISO-8601
     * offset - the vocabulary a schedule's {@code where:} already carries, resolved against the clock
     * of the write) or a quoted ISO-8601 date/instant. This is what makes "a quantity is positive", "a
     * percentage is at most 100" and "a date is not in the past" declarations rather than a hand-edited
     * {@code validate()} or a calculation that throws.
     */
    private Object value;
    /** {@code itemsSumEqual}: the two numeric item fields whose sums must be equal. */
    private List<String> over;
    /**
     * {@code agree}: exactly two to-one relations of the entity - the two records the junction row
     * links, which must point at the same {@link #onProperty}.
     */
    private List<String> relations;
    /**
     * {@code agree}: the property BOTH targets declare and must agree on - a to-one of theirs (compared
     * by its foreign key: the same {@code Customer}, the same {@code Currency}) or a scalar field with
     * an exact equality. Spelled {@code onProperty} and not {@code on}, because YAML 1.1 resolves a
     * bare {@code on} key to the boolean {@code true} and the declaration would silently bind to
     * nothing - the parser refuses that spelling by name rather than dropping it.
     */
    private String onProperty;
    /**
     * {@code agree}: what an unset side means - {@code skip} (the default: a row that does not carry
     * both values yet has nothing to disagree about, and requiredness is its own declaration) or
     * {@code refuse}.
     */
    private String whenNull;
    /**
     * {@code exists}: the entity a matching row must exist in - another entity of this model, or of the
     * {@link #model} it names.
     */
    private String entity;
    /** {@code exists}: the {@code uses:} model owning {@link #entity}; omitted for this model's own. */
    private String model;
    /**
     * {@code exists}: the target's property to the path on this record its value must equal - the
     * record's own field or to-one, or a one-hop {@code Relation.field}. All pairs must match one row.
     */
    private java.util.Map<String, String> match;
    /**
     * {@code notExists}: the conditions on the TARGET's rows besides {@link #match} - a
     * {@code <target property> <op> <operand>} term, or a list of them (an implicit AND), the operator
     * one of {@code == != >= <= > <} or {@code in [..]}, the operand a literal or a path on this record
     * ({@code date >= fromDate}).
     */
    private Object where;
    /**
     * {@code notExists} only (dirigible #9106): conditions on an AGGREGATE of the rows {@link #match}
     * and {@link #where} select - {@code count(*)} or {@code sum(<target property>)} compared with a
     * number, one term or a list of them (an implicit AND). The move is refused while the matching rows
     * exist and every term holds over them ({@code sum(quantity) != 0}).
     */
    private Object having;
    /** {@code itemsMin}: the minimum number of items. */
    private Integer count;
    /**
     * {@code requiredWhen} / {@code forbidWhen}: the condition - a {@code <Property> == <literal>} /
     * {@code != } comparison, or a list of them (an implicit AND), each over the record's own property
     * or a one-hop {@code Relation.field} (a child testing its parent, an invoice testing its
     * customer). A status name resolves to its seed id, as in every other guard.
     */
    private Object when;
    /**
     * Optional, {@code forbidWhen} only (issue #7710): the verbs the refusal covers - {@code create},
     * {@code update}, {@code delete}. Omitted = all three, the #7372 reading ("no line may change on a
     * sent quotation"). A rule about ADDING only - "no further allocation onto a PAID invoice" - says
     * {@code verbs: [create, update]}, so the allocation stays removable and its delete runs the
     * roll-up's relinquish like any other. {@code create} and {@code update} are one pair: the
     * generated controllers and the repository read the same check on both, so a scope names both or
     * neither. Spelled {@code verbs}, never {@code on}, which YAML 1.1 reads as the boolean
     * {@code true}.
     */
    private List<String> verbs;

    /**
     * Optional, {@code requiredWhen} only (issue #7560): a condition over the document's LINES - the
     * value is required when ANY item satisfies it ("the legal ground for a zero VAT rate is required
     * at ISSUED when any line has {@code vatRate == 0}", ЗДДС чл. 114). The same
     * {@code <Property> ==|!= <literal>} grammar as {@link #when}, read off each line; an amount or
     * rate compares by value. Requires the {@link #status} gate: the lines are read where the document
     * is persisted carrying it, never on every user write.
     */
    private Object whenAnyItem;
    /**
     * The {@code status} gate. On the document-level checks it is required; on {@code requiredWhen} /
     * {@code forbidWhen} it is optional and it is the routing: without one the check holds on every
     * user write (the generated controller), with one it runs in the repository when the record is
     * persisted carrying this status (the workflow transition into e.g. POSTED), so drafting
     * item-by-item stays unconstrained. On a {@code duplicate} it turns the warning into a refusal at
     * that transition (issue #7750), counting only the other rows that hold one of {@link #among}.
     */
    private Integer status;
    /**
     * {@code duplicate} with a {@link #status} gate only (issue #7750): the statuses (seed ids, a name
     * resolved at parse) another row must hold to count as the duplicate that refuses the move. Two
     * DRAFT bills of one supplier with the same supplier invoice number may coexist; the second one may
     * not be APPROVED while the first is APPROVED, PARTIAL or PAID. Required with the gate - a row in a
     * status left out (a cancelled bill) never refuses anything.
     */
    private List<Integer> among;
    /**
     * {@code duplicate} over ONE text field only (issue #9195): the values left out of the comparison -
     * a placeholder many records legitimately share (the stand-in VAT number of the individuals who
     * have none). A record carrying one of them repeats nothing, like one with the field unset, so it
     * is neither asked about nor refused at a gate. Each entry is quoted text, compared as the check
     * compares the field: ignoring case and surrounding spaces.
     */
    private List<Object> except;
    /**
     * The user-facing message when the check fails, in the module's default language. Other languages
     * translate it in the module's catalogs ({@code i18n/<locale>/<model>.model.json}) under
     * {@code checks.<key>} - never inline (issue #7611).
     */
    private String message;
    /**
     * An optional stable name for the check's message in the module's translation catalogs (issue
     * #7611): the catalog key is {@code checks.<Entity>_<id>} instead of the one {@link CheckKeys}
     * derives - what the check is about, or its position where that does not single it out (#9492) - so
     * reordering the entity's checks does not orphan the translations already written for it. A warning
     * ({@link #isWarning()}, or the gated one a create-from button asks) is confirmed by it as well
     * (issue #9126): its code is {@code <Entity>_<id>}.
     */
    private String id;
    /**
     * What a failing check does to the write (issue #7466). {@code error} (the default) refuses it -
     * every kind above. {@code warn} is the soft tier: the write stays legitimate and possible, but the
     * person making it is told first and has to confirm - the generated controller answers
     * {@code 428 Precondition Required} listing the warnings, and the same request repeated with their
     * codes in {@code X-Confirm-Warnings} goes through. Taken by the ungated row-level kinds
     * ({@code compare}, {@code requiredWhen}, {@code forbidWhen}, {@code exactlyOne}, {@code agree}),
     * and implied by the two kinds that exist only as warnings: {@code duplicate} - another record
     * already carries the same {@link #fields} (a second customer with the same name, where a hard
     * unique key would be wrong) - and {@code itemsCompare} - document-level, every item's
     * {@link #field} compared with {@link #op} to the {@link #value} literal, asked ONCE per document
     * save for all the lines that break it (a line at price zero).
     */
    private String severity;
    /**
     * {@code guard}: the name of an {@code aggregates:} entry whose {@code of} is THIS entity. The
     * guard recomputes that keyed sum from the store for the incoming record's key-tuple (race-free,
     * unlike the async-maintained target) and blocks the write when the post-state would break
     * {@link #minimum} - the negative-stock / credit-limit precondition. v1: the guarded entity is the
     * aggregate source.
     */
    private String aggregate;
    /**
     * {@code guard}: the recomputed sum (prior rows + this row) must stay {@code >= minimum} (default
     * 0).
     */
    private java.math.BigDecimal minimum;
    /**
     * {@code guard} (optional): a configuration key gating the guard - it is enforced only when
     * {@code Configurations.get(enabledBy)} equals {@code "true"} (case-insensitive). Omitted = always
     * on.
     */
    private String enabledBy;
    /**
     * {@code guard}: what a violation does. {@code block} (the default) throws, so the write fails with
     * 4xx. {@code task} does NOT fail the write: it stamps {@link #marker} so the entity's process can
     * branch to a hold/review step (the credit-limit shape - the order is accepted but parked). {@code
     * reject} does not fail the write either: it forces the record's {@code function: EntityStatus} FK
     * to {@link #setStatus} (the leave-request shape - the request is filed, already rejected).
     */
    private String outcome;
    /**
     * {@code guard} with {@code outcome: task}: a boolean field of the entity set to {@code false} when
     * the guard is violated and {@code true} when it holds. It is the BRANCH INPUT a process
     * {@code decision} reads to route to the hold step - this keyword stamps the flag, the process
     * decides what to do with it.
     */
    private String marker;
    /**
     * {@code guard} with {@code outcome: reject}: the EntityStatus seed id forced onto the record when
     * the guard is violated.
     */
    private Integer setStatus;

    public String getKind() {
        return kind;
    }

    public String getField() {
        return field;
    }

    public void setField(String field) {
        this.field = field;
    }

    public Object getWhen() {
        return when;
    }

    public void setWhen(Object when) {
        this.when = when;
    }

    public List<String> getVerbs() {
        return verbs;
    }

    public void setVerbs(List<String> verbs) {
        this.verbs = verbs;
    }

    /**
     * Whether this check covers the given verb - always, unless a {@code forbidWhen} scoped itself with
     * {@link #verbs} (issue #7710).
     *
     * @param verb {@code create}, {@code update} or {@code delete}
     * @return true when the check applies to that verb
     */
    public boolean coversVerb(String verb) {
        return verbs == null || verbs.contains(verb);
    }

    public Object getWhenAnyItem() {
        return whenAnyItem;
    }

    public void setWhenAnyItem(Object whenAnyItem) {
        this.whenAnyItem = whenAnyItem;
    }

    public String getSeverity() {
        return severity;
    }

    public void setSeverity(String severity) {
        this.severity = severity;
    }

    /**
     * Whether this check is the soft tier - declared {@code severity: warn}, or a kind that exists only
     * as a warning ({@code itemsCompare}, and a {@code duplicate} without a {@link #status} gate).
     *
     * @return true for a warning
     */
    public boolean isWarning() {
        return "warn".equals(severity) || ("duplicate".equals(kind) && status == null) || "itemsCompare".equals(kind);
    }

    public List<Integer> getAmong() {
        return among;
    }

    public void setAmong(List<Integer> among) {
        this.among = among;
    }

    public List<Object> getExcept() {
        return except;
    }

    public void setExcept(List<Object> except) {
        this.except = except;
    }

    public String getOutcome() {
        return outcome;
    }

    public void setOutcome(String outcome) {
        this.outcome = outcome;
    }

    public String getMarker() {
        return marker;
    }

    public void setMarker(String marker) {
        this.marker = marker;
    }

    public Integer getSetStatus() {
        return setStatus;
    }

    public void setSetStatus(Integer setStatus) {
        this.setStatus = setStatus;
    }

    public String getAggregate() {
        return aggregate;
    }

    public void setAggregate(String aggregate) {
        this.aggregate = aggregate;
    }

    public java.math.BigDecimal getMinimum() {
        return minimum;
    }

    public void setMinimum(java.math.BigDecimal minimum) {
        this.minimum = minimum;
    }

    public String getEnabledBy() {
        return enabledBy;
    }

    public void setEnabledBy(String enabledBy) {
        this.enabledBy = enabledBy;
    }

    public void setKind(String kind) {
        this.kind = kind;
    }

    public String getOp() {
        return op;
    }

    public void setOp(String op) {
        this.op = op;
    }

    public String getThan() {
        return than;
    }

    public Object getValue() {
        return value;
    }

    public void setValue(Object value) {
        this.value = value;
    }

    public void setThan(String than) {
        this.than = than;
    }

    public List<String> getFields() {
        return fields;
    }

    public void setFields(List<String> fields) {
        this.fields = fields;
    }

    public List<String> getOver() {
        return over;
    }

    public void setOver(List<String> over) {
        this.over = over;
    }

    public List<String> getRelations() {
        return relations;
    }

    public void setRelations(List<String> relations) {
        this.relations = relations;
    }

    public String getOnProperty() {
        return onProperty;
    }

    public void setOnProperty(String onProperty) {
        this.onProperty = onProperty;
    }

    public String getWhenNull() {
        return whenNull;
    }

    public void setWhenNull(String whenNull) {
        this.whenNull = whenNull;
    }

    public String getEntity() {
        return entity;
    }

    public void setEntity(String entity) {
        this.entity = entity;
    }

    public String getModel() {
        return model;
    }

    public void setModel(String model) {
        this.model = model;
    }

    public java.util.Map<String, String> getMatch() {
        return match;
    }

    public void setMatch(java.util.Map<String, String> match) {
        this.match = match;
    }

    public Object getWhere() {
        return where;
    }

    public void setWhere(Object where) {
        this.where = where;
    }

    public Object getHaving() {
        return having;
    }

    public void setHaving(Object having) {
        this.having = having;
    }

    public Integer getCount() {
        return count;
    }

    public void setCount(Integer count) {
        this.count = count;
    }

    public Integer getStatus() {
        return status;
    }

    public void setStatus(Integer status) {
        this.status = status;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }
}
