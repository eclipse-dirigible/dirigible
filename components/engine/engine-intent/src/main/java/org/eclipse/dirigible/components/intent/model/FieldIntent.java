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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Single attribute on an {@link EntityIntent}. {@link #type} carries a logical type string
 * ({@code string}, {@code integer}, {@code decimal}, {@code boolean}, {@code date},
 * {@code timestamp}, {@code uuid}, {@code text}, {@code month}, {@code week}) that the entity
 * generator maps to JDBC and EDM types. {@code month} ({@code YYYY-MM}) and {@code week}
 * ({@code YYYY-Www}) are stored as strings and render as the Harmonia month / week pickers.
 */
public class FieldIntent {

    private String name;
    private String type;
    /**
     * Optional display label, replacing the humanized field name in every generated surface: the form
     * input's caption, the list column header, the read-only details block. It seeds the generated
     * en-US catalog entry for the property, so a translation of it is authored the same way as any
     * other label. Use it for what humanizing a name cannot produce - an acronym ({@code nationalId} as
     * "National ID", not "National Id"), a unit, a term of art.
     */
    private String label;
    /**
     * Optional label variants keyed by ISO 3166-1 alpha-2 <b>country</b> code, resolved from the
     * tenant's country ({@code DIRIGIBLE_APPLICATION_COUNTRY}) rather than from the language the user
     * reads the UI in.
     *
     * <p>
     * A national identification number is called ЕГН in Bulgaria and Steuer-ID in Germany: which term
     * applies is a property of the company, not of the reader. Keying such a label off the language
     * catalogs gets it wrong in both directions - an English-speaking accountant at a Bulgarian company
     * sees the generic term, their Bulgarian colleague the local one, on the same record (dirigible
     * #6424). The variant therefore overrides the label for EVERY language, and {@link #label} (or the
     * humanized name) remains the fallback for a country that declares none.
     */
    private Map<String, String> countryLabels = new LinkedHashMap<>();
    /**
     * Optional words a {@code boolean} field's two values read as - {@code labels: { true: Active,
     * false: Inactive }} - in the default language, as {@link #label} is (dirigible #8564). Null when
     * not declared, and the value then reads as the shared Yes / No.
     */
    private Map<String, String> labels;
    private boolean required;
    private boolean primaryKey;
    private boolean generated;
    /**
     * The floor of a generated primary key ({@code generated: { from: 1000000000000 }}, dirigible
     * #9275): the first value the database generates, and the value a seed import never moves the
     * counter below, so keys a seed takes from a lower range never meet a key a user's create gets.
     * Null when the key is generated from the database's default start. Transient: the parser lifts it
     * off the raw {@code generated} mapping, so it is never a key an author spells on its own.
     */
    private transient Long generatedFrom;
    /**
     * {@code unique: true} or {@code unique: { ignoreCase: true }} (dirigible #8095), null when the
     * field is not a key. See {@link FieldUniqueIntent}.
     */
    private FieldUniqueIntent unique;
    private Integer length;
    /** Override for the default DECIMAL precision (16) - the total number of digits. */
    private Integer precision;
    /** Override for the default DECIMAL scale (2) - the digits after the decimal point. */
    private Integer scale;
    /**
     * The decimal places a money field is rounded to, read off the record ({@code roundTo:
     * Invoice.Currency.rounding}, dirigible #8307 / #8327): a path of to-one relations ending in an
     * integer field - its currency's minor units. The value is rounded half up to those digits, never
     * to more than the column's {@link #scale}, and to the scale when the record reaches no currency.
     */
    private String roundTo;
    private String defaultValue;
    private String description;
    /**
     * Optional expression evaluated to populate this property on create. When set, the property is
     * marked calculated and the generated repository assigns it on insert. The expression is emitted
     * verbatim into the chosen runtime (it must be valid in that language - e.g. a Java expression for
     * the Java DAO).
     */
    private String calculatedOnCreate;
    /**
     * Optional expression evaluated to populate this property on update (see
     * {@link #calculatedOnCreate}).
     */
    private String calculatedOnUpdate;
    /**
     * Optional fully-qualified Java class that computes this property on create, as the server-side
     * call-out alternative to {@link #calculatedOnCreate}. The class is a {@code @Component}
     * implementing {@code org.eclipse.dirigible.sdk.db.CalculatedField}; the generated repository
     * invokes it via {@code Beans.get(<class>.class).calculate(entity)} and it takes precedence over
     * the expression. Reference the class from the owning entity's {@link EntityIntent#getImports()}.
     */
    private String calculatedActionOnCreate;
    /**
     * Optional fully-qualified Java class that computes this property on update (see
     * {@link #calculatedActionOnCreate}).
     */
    private String calculatedActionOnUpdate;
    /**
     * Render hint: a document (header-items) layout shows this property in the right-aligned totals
     * footer under the items table, not in the header form. Typically a calculated numeric total
     * ({@code net} / {@code vat} / {@code total}). Purely presentational - the value is produced by the
     * calculated-field expressions ({@link #calculatedOnCreate} / {@link #calculatedOnUpdate}).
     */
    private boolean aggregate;
    /**
     * Whether the field is read-only in generated forms: shown in the read-only details block (Label:
     * Value) above the action buttons rather than as an editable input. System fields
     * ({@code ProcessId}, the audit columns, {@code uuid}) are flagged automatically by the EDM
     * generator; set this on any other field (e.g. a workflow-managed {@code status}) to do the same.
     */
    private boolean readOnly;
    /**
     * Set on create, fixed afterwards ({@code fixedAfterCreate: true}, dirigible #8363 - the field twin
     * of the to-one relation's key, #7903): the New form takes the value, the Edit form shows it
     * read-only, and a user update through the generated controllers that changes it is answered 409.
     * System writers (repository calls, process steps, generates) are unaffected. Unlike
     * {@link #readOnly}, the caller still writes the field on create.
     */
    private boolean fixedAfterCreate;
    /**
     * Fixed while other records reference this one ({@code fixedWhenReferenced: true}, dirigible #8194
     * - the update twin of the delete {@code restrict}): editable while nothing references the record,
     * and from the first reference on - through a to-one of this model or another - a user update
     * through the generated controllers that changes it is answered 409. System writers are unaffected.
     */
    private boolean fixedWhenReferenced;

    /**
     * Hidden from the personal (my) surface entirely: absent from its pages and stripped from the
     * personal REST controller's responses; write attempts are ignored. The power surface is
     * unaffected. Not valid on the primary key, the identity field, or the personal FK.
     */
    private boolean sensitive;

    /**
     * Whether a tool may answer this field (dirigible #9351). {@code tools: false} keeps it out of
     * every tool the application offers to assistants - its result, its arguments and what a report
     * tool reads - while the pages and the REST API keep answering it. Absent means offered.
     */
    private Boolean tools;

    /**
     * Role allow-list scoping this field on EVERY generated surface: the value is stripped from the
     * REST responses and ignored on writes unless the caller holds one of the listed roles, and the
     * generated UI leaves out the column / input for everyone else. An allow-list on purpose - a role
     * added to the application later sees nothing until it is listed here, and a misspelled role hides
     * the value rather than exposing it. Every listed role must be declared in the intent's
     * {@code permissions}. Empty (the default) = visible to every caller who may read the entity.
     */
    private List<String> visibleTo = new ArrayList<>();
    /**
     * Status-gated visibility ({@code visibleWhen}, dirigible #7502): the generated form and document
     * views leave the field out until the condition holds against the record they show - the status
     * gate {@link #visibleTo} is the role gate of. A comparison string or a list of them (an implicit
     * AND), over the record's own fields and to-one relations, with the {@code requiredWhen} grammar; a
     * status is named by its seed name or id. UI-only: the value is still served, stored and validated
     * - a hidden field is never a deleted one.
     */
    private Object visibleWhen;
    /**
     * Document role: marks this field as the document's <b>number/title</b> (widget {@code
     * DOCUMENT_NUMBER}). In the document (header-items) layout the value is shown in the form's title
     * (e.g. {@code SALES INVOICE 00001231}) instead of as an editable field.
     */
    private boolean documentTitle;

    /** Explicit field role selecting a document slot - currently {@code DocumentTitle}. */
    private String function;
    /**
     * Chat role: marks this field (on a document's line-items child) as the <b>message body</b> when
     * the master declares {@code documentItemsLayout: chat}. The document view then renders each item
     * as a chat bubble whose text is this field; the author and timestamp come from the child's audit
     * columns.
     */
    private boolean messageBody;
    /**
     * Chat role: an optional boolean field (on the chat items child) flagging an <b>internal</b> memo -
     * the bubble is tinted distinctly (and hidden from the external partner surface). External by
     * default.
     */
    private boolean messageInternal;
    /**
     * Whether the field appears as a column in the entity <b>list</b> table (the model's
     * {@code widgetIsMajor}). Defaults to {@code true}; set {@code major: false} to keep the field off
     * the list/table view (it is still shown in forms and the record details pane). {@code Boolean}
     * (nullable) so an unset value keeps the default-true behaviour.
     */
    private Boolean major;
    /**
     * Whether this string field participates in the sibling <code>&lt;TABLE&gt;_LANG</code> translation
     * table of a {@code multilingual} entity. Defaults to {@code true} - on a multilingual entity every
     * character-typed property is translatable, which is right for a label and wrong for a <b>key</b>:
     * a code a determination rule matches on, a business key an arrival resolves a relation by. Such a
     * value is not text to be translated but the identity of the row, and translating it breaks the
     * match silently - the read overlay hands the UI the translated value, saving the form writes it
     * back into the BASE column, and from then on nothing matches the literal the model was authored
     * with (dirigible #6545). {@code translatable: false} keeps the field out of the language table
     * altogether, so it has no translation to overlay anywhere: not in a read, not in a report column,
     * not in a translation seed. {@code Boolean} (nullable) so an unset value keeps the default-true
     * behaviour.
     */
    private Boolean translatable;
    /**
     * Optional name this field had before (#7635). A publish renames the live column in place, so the
     * values follow the new name instead of staying behind in the old column while the new one starts
     * empty. Harmless to keep once the rename is done: it acts only while the old column exists and the
     * new one does not.
     */
    private String renamedFrom;
    /**
     * Optional form-control width as a 12-column grid span (3/4/6/12: 3 = quarter, 4 = third, 6 = half,
     * 12 = full). Emitted as the property's {@code widgetSize}; the Harmonia form maps it to
     * {@code grid-column: span N}. Absent (the default) leaves it unset (the form falls back to half
     * width). Textarea/checkbox widgets always span the full row regardless.
     */
    private Integer size;

    /**
     * Where the field sits on the generated record page (dirigible #8369): {@code main} - the main
     * column; {@code details} - the Details rail, the default for a read-only field, accepted to make
     * that explicit; {@code hidden} - no generated page at all (a technical column a reader has no use
     * for), while the value stays in the table and in every REST read. Absent, a read-only field sits
     * in the rail and every other one in the main column.
     */
    private String placement;

    /**
     * Optional text an empty value reads as ({@code emptyText: No limit}, dirigible #8605): every
     * generated surface that prints the field's value - the record and document pages (main column and
     * Details rail), the personal and partner pages, the lists, composition panels, {@code related:}
     * registers and the subtitle / summary line - prints it in place of a null, blank or empty value,
     * instead of the em dash, and a Details rail row of the field is shown even when empty. It is also
     * the placeholder of the field's text-like or number input on the create and edit forms. It seeds
     * the en-US catalog entry {@code t.<DATA_NAME>_empty}, so it is translated like a label. Nothing is
     * stored: data, REST answers, exports and prints are unchanged. Trimmed; refused blank and on a
     * field that is never empty or never shown as a value.
     */
    private String emptyText;

    /**
     * Optional named input format for a {@code string} field - a preset over {@link #pattern}.
     * {@code email} selects the EMAIL widget in the generated UI (so the input is a
     * {@code type="email"} control) and supplies the canonical address regex, giving the same
     * server-side 400 and client-side feedback an authored {@code pattern} would. {@code iban} (#8302)
     * also checks the check digits. {@code url} (#9249) accepts an absolute {@code http(s)} address
     * only and selects the URL widget: a {@code type="url"} input, and a link that opens in a new tab
     * wherever the value is shown (forms in preview, record pages, lists, task forms). Mutually
     * exclusive with {@code pattern}: declaring both would leave which one wins ambiguous.
     */
    private String format;

    /**
     * Optional input-format regex for a {@code string} / {@code text} field (IBAN, VAT number,
     * postcode, e-mail, ...). Emitted as the property's {@code widgetPattern}: the generated REST
     * controller rejects a non-matching value with 400, and the form input carries it as an HTML
     * {@code pattern} so the user is told before submitting.
     *
     * <p>
     * Restricted to string-typed fields on purpose - on a numeric property {@code widgetPattern} is the
     * DISPLAY format ({@code ModelParameterProcessor} reads it as {@code formatPattern}), so a regex
     * there would silently corrupt how the number renders.
     */
    private String pattern;

    /**
     * Optional message a {@link #pattern} refusal reads as
     * ({@code patternMessage: "9, 10 or 13 digits"}, dirigible #7749), instead of the generic sentence
     * that quotes the regex. The generated controllers answer a value off the pattern with it (a 400
     * naming the field), and the form inputs carry it as their hint. It seeds the en-US catalog entry
     * {@code checks.<Entity>_pattern_<field>}, so it is translated like a {@code checks:} message; it
     * may name the field as {@code {label}} and the regex as {@code {pattern}}. Requires
     * {@code pattern}; refused blank.
     */
    private String patternMessage;

    /**
     * Optional normalization of a {@code string} / {@code text} value before it is validated and stored
     * (#7726): {@code trim}, {@code strip: <chars>}, {@code upper}, {@code lower}, {@code emptyToNull}
     * (#8492, a blank result is stored as NULL, so an optional unique key holds any number),
     * {@code phone: {default: "+359"}} (#8920, a national {@code 0...} or {@code 00...} number gets its
     * international {@code +...} form). A pasted phone {@code +359 898 123 456} under
     * {@code normalize: [strip: " -()"]} is stored as {@code +359898123456}, so a {@code pattern:} can
     * demand the canonical form without refusing the way people actually type it. The generated
     * repository applies it on every create and update, the controllers before their checks, and the
     * generated form on blur. The transforms run in one fixed order (trim, strip, phone, case,
     * emptyToNull) whatever order they are listed in.
     *
     * <p>
     * Each entry is a transform name or a single-key mapping ({@code strip: " -"}); a scalar
     * {@code normalize: upper} is wrapped into a one-entry list before the typed mapping.
     */
    private List<Object> normalize;

    /**
     * Optional Depends-On declaration: this scalar field is <b>auto-populated</b> from a property of a
     * sibling to-one relation's target when that relation's selection changes (e.g. {@code price}
     * copied from the chosen {@code Product}). Requires {@code valueFrom}; {@code filterBy} is not
     * applicable to a scalar. Emitted as the {@code widgetDependsOn*} attributes. See
     * {@link DependsOnIntent}.
     */
    private DependsOnIntent dependsOn;

    /**
     * A date that follows another date plus a number of days until the user edits it
     * ({@code follows: addDays(Date, Customer.DueDays)}, dirigible #9210): the first operand is a date
     * field of the same entity, the second the days - an integer field of the entity, or of the record
     * one of its to-one relations points at. The generated form recomputes the field when an input
     * changes, while it is empty or still holds the value the form computed. The generated repository
     * fills it only when it arrives empty; on an update it then keeps the stored date as long as the
     * inputs are the same or the date is not what they give, and otherwise computes it again - or
     * empties it when an input is missing (dirigible #9709).
     */
    private String follows;

    /**
     * Optional first-class document numbering: the platform maintains a per-series counter and stamps
     * the formatted number onto this string field (at create or at a modeled issue step). Replaces the
     * hand-written placeholder action + {@code generateNumber} service-task delegate. See
     * {@link NumberIntent}.
     */
    private NumberIntent number;

    /**
     * Optional status stamp ({@code stampOn: { status: X }}, dirigible #7874): this {@code timestamp} /
     * {@code date} field records when the record entered status {@code X}, written by the generated
     * repository in the same statement as the move. The field is then read-only to callers. Not to be
     * confused with {@link NumberIntent#getStampOn()}, the moment a document number is allocated; the
     * two never sit on the same field. See {@link StatusStampIntent}.
     */
    private StatusStampIntent stampOn;

    /**
     * Optional at-most-one-holder rule on a boolean field ({@code single: true} or {@code single: {
     * per: <to-one relation>, onConflict: refuse }}, dirigible #8101). See {@link SingleIntent}.
     */
    private SingleIntent single;

    public String getFormat() {
        return format;
    }

    public String getPattern() {
        return pattern;
    }

    public String getPatternMessage() {
        return patternMessage;
    }

    public void setPatternMessage(String patternMessage) {
        this.patternMessage = patternMessage;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public String getLabel() {
        return label;
    }

    public void setLabel(String label) {
        this.label = label;
    }

    public Map<String, String> getCountryLabels() {
        return countryLabels;
    }

    public void setCountryLabels(Map<String, String> countryLabels) {
        this.countryLabels = countryLabels == null ? new LinkedHashMap<>() : countryLabels;
    }

    public Map<String, String> getLabels() {
        return labels;
    }

    public void setLabels(Map<String, String> labels) {
        this.labels = labels;
    }

    public boolean isRequired() {
        return required;
    }

    public void setRequired(boolean required) {
        this.required = required;
    }

    public boolean isPrimaryKey() {
        return primaryKey;
    }

    public void setPrimaryKey(boolean primaryKey) {
        this.primaryKey = primaryKey;
    }

    public boolean isGenerated() {
        return generated;
    }

    public void setGenerated(boolean generated) {
        this.generated = generated;
    }

    public Long getGeneratedFrom() {
        return generatedFrom;
    }

    public void setGeneratedFrom(Long generatedFrom) {
        this.generatedFrom = generatedFrom;
    }

    public boolean isUnique() {
        return unique != null;
    }

    /**
     * Whether a value differing from another row's only in letter case collides with it ({@code unique:
     * { ignoreCase: true }}, dirigible #8095).
     *
     * @return true for a case-insensitive key
     */
    public boolean isUniqueIgnoringCase() {
        return unique != null && unique.isIgnoreCase();
    }

    public Integer getLength() {
        return length;
    }

    public void setLength(Integer length) {
        this.length = length;
    }

    public Integer getPrecision() {
        return precision;
    }

    public void setPrecision(Integer precision) {
        this.precision = precision;
    }

    public Integer getScale() {
        return scale;
    }

    public void setScale(Integer scale) {
        this.scale = scale;
    }

    public String getRoundTo() {
        return roundTo;
    }

    public void setRoundTo(String roundTo) {
        this.roundTo = roundTo;
    }

    public String getCalculatedOnCreate() {
        return calculatedOnCreate;
    }

    public void setCalculatedOnCreate(String calculatedOnCreate) {
        this.calculatedOnCreate = calculatedOnCreate;
    }

    public String getCalculatedOnUpdate() {
        return calculatedOnUpdate;
    }

    public void setCalculatedOnUpdate(String calculatedOnUpdate) {
        this.calculatedOnUpdate = calculatedOnUpdate;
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

    /** Whether this property is computed (has a create/update expression or a create/update action). */
    public boolean isCalculated() {
        return (calculatedOnCreate != null && !calculatedOnCreate.isBlank())
                || (calculatedOnUpdate != null && !calculatedOnUpdate.isBlank())
                || (calculatedActionOnCreate != null && !calculatedActionOnCreate.isBlank())
                || (calculatedActionOnUpdate != null && !calculatedActionOnUpdate.isBlank());
    }

    public boolean isAggregate() {
        return aggregate;
    }

    public void setAggregate(boolean aggregate) {
        this.aggregate = aggregate;
    }

    public boolean isReadOnly() {
        return readOnly;
    }

    public void setReadOnly(boolean readOnly) {
        this.readOnly = readOnly;
    }

    public boolean isFixedAfterCreate() {
        return fixedAfterCreate;
    }

    public void setFixedAfterCreate(boolean fixedAfterCreate) {
        this.fixedAfterCreate = fixedAfterCreate;
    }

    public boolean isFixedWhenReferenced() {
        return fixedWhenReferenced;
    }

    public void setFixedWhenReferenced(boolean fixedWhenReferenced) {
        this.fixedWhenReferenced = fixedWhenReferenced;
    }

    public String getFunction() {
        return function;
    }

    public void setFunction(String function) {
        this.function = function;
    }

    /**
     * Whether this field is the document's title/number - the explicit {@code function: DocumentTitle}
     * or the legacy {@code documentTitle: true}.
     */
    public boolean isDocumentTitle() {
        return documentTitle || (function != null && "DocumentTitle".equalsIgnoreCase(function.trim()));
    }

    /** Whether this field is the chat message body ({@code messageBody: true}). */
    public boolean isMessageBody() {
        return messageBody;
    }

    public void setMessageBody(boolean messageBody) {
        this.messageBody = messageBody;
    }

    /** Whether this field is the chat internal/external flag ({@code messageInternal: true}). */
    public boolean isMessageInternal() {
        return messageInternal;
    }

    public void setMessageInternal(boolean messageInternal) {
        this.messageInternal = messageInternal;
    }

    public void setDocumentTitle(boolean documentTitle) {
        this.documentTitle = documentTitle;
    }

    public Boolean getMajor() {
        return major;
    }

    public void setMajor(Boolean major) {
        this.major = major;
    }

    /** Whether this field is a list-table column - defaults to true when {@code major} is unset. */
    public boolean isMajor() {
        return major == null || major;
    }

    public List<Object> getNormalize() {
        return normalize;
    }

    public void setNormalize(List<Object> normalize) {
        this.normalize = normalize;
    }

    /** Whether {@code normalize:} lists {@code trim}. */
    public boolean normalizeTrim() {
        return normalizeEntry("trim") != null;
    }

    /** The characters {@code normalize: [strip: ...]} removes, or null when it lists none. */
    public String normalizeStrip() {
        Object strip = normalizeEntry("strip");
        return strip instanceof String chars && !chars.isEmpty() ? chars : null;
    }

    /** {@code upper} or {@code lower} when {@code normalize:} folds the case, otherwise null. */
    public String normalizeCase() {
        return normalizeEntry("upper") != null ? "upper" : normalizeEntry("lower") != null ? "lower" : null;
    }

    /**
     * Whether {@code normalize:} lists {@code emptyToNull}: a blank result is stored as NULL (#8492).
     */
    public boolean normalizeEmptyToNull() {
        return normalizeEntry("emptyToNull") != null;
    }

    /**
     * The dial prefix {@code normalize: [phone: {default: "+359"}]} gives a national number (#8920), or
     * null when it lists none.
     */
    public String normalizePhone() {
        return normalizeEntry("phone") instanceof Map<?, ?> phone && phone.get("default") instanceof String prefix ? prefix : null;
    }

    /**
     * The value a {@code normalize:} entry carries: the argument of a mapping entry, the name itself
     * for a bare one, null when the transform is not listed.
     */
    private Object normalizeEntry(String transform) {
        if (normalize == null) {
            return null;
        }
        for (Object entry : normalize) {
            if (entry instanceof String name && transform.equals(name.trim())) {
                return name;
            }
            if (entry instanceof Map<?, ?> map && map.size() == 1 && map.containsKey(transform)) {
                return map.get(transform);
            }
        }
        return null;
    }

    public String getRenamedFrom() {
        return renamedFrom;
    }

    public void setRenamedFrom(String renamedFrom) {
        this.renamedFrom = renamedFrom;
    }

    public Boolean getTranslatable() {
        return translatable;
    }

    public void setTranslatable(Boolean translatable) {
        this.translatable = translatable;
    }

    /**
     * Whether the field is translatable at all - defaults to true when {@code translatable} is unset.
     *
     * @return false only when {@code translatable: false} is authored
     */
    public boolean isTranslatable() {
        return translatable == null || translatable;
    }

    /**
     * Whether a {@code multilingual} entity's language table carries a column for this field - the one
     * predicate every consumer of the translation overlay must agree on: the schema template that EMITS
     * the language column, the report generator that overlays it, the CSVIM generator that seeds it,
     * and the parser that refuses a translation seeding what has no column. A character-typed field
     * that is neither the primary key (the language row's own reference to the base row) nor calculated
     * (assigned by the repository on every write) nor issued by the platform
     * ({@link #isPlatformIssued}, #9614) nor marked {@code translatable: false}.
     *
     * <p>
     * Says nothing about the owning entity: a field of a non-multilingual entity has no language table
     * to have a column in, so the caller pairs this with {@code entity.isMultilingual()}.
     *
     * @return true when the field's value can carry a per-language translation
     */
    public boolean hasLanguageColumn() {
        if (primaryKey || isCalculated() || isPlatformIssued() || !isTranslatable()) {
            return false;
        }
        String logical = type == null ? "string" : type.toLowerCase(java.util.Locale.ROOT);
        return "string".equals(logical) || "text".equals(logical);
    }

    /**
     * Whether the platform issues the field's value - a {@code uuid}, or a document number
     * ({@code number:}, its placeholder included) - rather than a person writing a label (#9614).
     *
     * @return true for a uuid or a numbered field
     */
    public boolean isPlatformIssued() {
        return "uuid".equalsIgnoreCase(type) || number != null;
    }

    public String getDefaultValue() {
        return defaultValue;
    }

    public void setDefaultValue(String defaultValue) {
        this.defaultValue = defaultValue;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getPlacement() {
        return placement;
    }

    public void setPlacement(String placement) {
        this.placement = placement;
    }

    /** Whether the field declares {@code placement: <value>} (case-insensitive). */
    public boolean isPlacement(String value) {
        return placement != null && placement.trim()
                                             .equalsIgnoreCase(value);
    }

    public String getEmptyText() {
        return emptyText;
    }

    public void setEmptyText(String emptyText) {
        this.emptyText = emptyText;
    }

    public Integer getSize() {
        return size;
    }

    public void setSize(Integer size) {
        this.size = size;
    }

    public String getFollows() {
        return follows;
    }

    public void setFollows(String follows) {
        this.follows = follows;
    }

    public DependsOnIntent getDependsOn() {
        return dependsOn;
    }

    public NumberIntent getNumber() {
        return number;
    }

    public void setNumber(NumberIntent number) {
        this.number = number;
    }

    public void setDependsOn(DependsOnIntent dependsOn) {
        this.dependsOn = dependsOn;
    }

    public StatusStampIntent getStampOn() {
        return stampOn;
    }

    public void setStampOn(StatusStampIntent stampOn) {
        this.stampOn = stampOn;
    }

    public SingleIntent getSingle() {
        return single;
    }

    public boolean isSensitive() {
        return sensitive;
    }

    public Boolean getTools() {
        return tools;
    }

    public void setTools(Boolean tools) {
        this.tools = tools;
    }

    /**
     * Whether this field is kept out of tools ({@code tools: false}).
     *
     * @return true when no tool may answer it
     */
    public boolean isKeptOutOfTools() {
        return Boolean.FALSE.equals(tools);
    }

    public void setSensitive(boolean sensitive) {
        this.sensitive = sensitive;
    }

    public List<String> getVisibleTo() {
        return visibleTo;
    }

    public void setVisibleTo(List<String> visibleTo) {
        this.visibleTo = visibleTo == null ? new ArrayList<>() : visibleTo;
    }

    public Object getVisibleWhen() {
        return visibleWhen;
    }

    public void setVisibleWhen(Object visibleWhen) {
        this.visibleWhen = visibleWhen;
    }
}
