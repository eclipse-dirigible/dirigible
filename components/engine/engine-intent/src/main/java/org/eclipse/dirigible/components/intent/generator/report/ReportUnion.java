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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.FieldIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.RelationIntent;
import org.eclipse.dirigible.components.intent.model.ReportIntent;
import org.eclipse.dirigible.components.intent.model.ReportUnionMemberIntent;

/**
 * The logical source a report's {@code union:} reads (dirigible #7946): one entity, named after the
 * report, whose fields are the columns every member maps - {@code source}, {@code counterparty},
 * {@code date}, {@code due} and {@code amount}, plus the {@code columns:} its members pass through
 * - to-one (dirigible #8619) or scalar (dirigible #9567). The parser validates a union report's
 * dimensions, measures and parameters against it and the generator resolves them against it, so a
 * union report is an ordinary report over that entity - its table being the generated
 * {@code UNION ALL} view.
 */
public final class ReportUnion {

    /** The member's entity name - which document type a row is. */
    public static final String SOURCE = "source";
    /** The to-one relation every member maps onto the same target. */
    public static final String COUNTERPARTY = "counterparty";
    /** The document date. */
    public static final String DATE = "date";
    /** The due date. */
    public static final String DUE = "due";
    /** The signed amount. */
    public static final String AMOUNT = "amount";
    /** The debit side, of a union under a ledger kind (dirigible #8298). */
    public static final String DEBIT = "debit";
    /** The credit side, of a union under a ledger kind (dirigible #8298). */
    public static final String CREDIT = "credit";
    /** The member's document key, of a union that reads its entries ({@link #readsEntries}). */
    public static final String ENTRY = "entry";
    /** The member's own primary key, of a union that reads its entries ({@link #readsEntries}). */
    public static final String LINE = "line";
    /** The member's order among the union's members, of a union under {@code kind: ledger}. */
    public static final String ORDINAL = "ordinal";
    /**
     * The flag column of a union whose members include an opening register (dirigible #9472): 1 for its
     * rows.
     */
    public static final String OPENING = "openingRegister";
    /** The date function that reads a year number as the first day of that year. */
    public static final String START_OF_YEAR = "startOfYear";

    private ReportUnion() {}

    /**
     * Whether any member declares the column the accessor reads. A logical column is declared by every
     * member or by none - the parser refuses anything else - so this is also whether the union has it.
     *
     * @param report the union report
     * @param column the member's mapping of the column
     * @return whether the column exists on the union
     */
    public static boolean declares(ReportIntent report, Function<ReportUnionMemberIntent, String> column) {
        return report.getUnion()
                     .stream()
                     .anyMatch(member -> member != null && !isBlank(column.apply(member)));
    }

    /**
     * The union's to-one columns, in the order the view selects them: {@code counterparty} when the
     * members map it, then the pass-through {@code columns:} (dirigible #8619) in the order they are
     * first declared - every one but the scalar columns ({@link #scalarColumns}).
     *
     * @param model the intent model
     * @param report the union report
     * @return the logical names of the to-one columns
     */
    public static List<String> toOneColumns(IntentModel model, ReportIntent report) {
        Set<String> names = new LinkedHashSet<>();
        if (declares(report, ReportUnionMemberIntent::getCounterparty)) {
            names.add(COUNTERPARTY);
        }
        Set<String> scalars = scalarColumns(model, report).keySet();
        for (String name : passThroughColumns(report)) {
            if (!scalars.contains(name)) {
                names.add(name);
            }
        }
        return new ArrayList<>(names);
    }

    /**
     * Every name the members' {@code columns:} pass through, to-one or scalar, in the order they are
     * first declared.
     *
     * @param report the union report
     * @return the logical names
     */
    public static List<String> passThroughColumns(ReportIntent report) {
        Set<String> names = new LinkedHashSet<>();
        for (ReportUnionMemberIntent member : report.getUnion()) {
            if (member != null) {
                for (String name : member.getColumns()
                                         .keySet()) {
                    if (!isBlank(name)) {
                        names.add(name.trim());
                    }
                }
            }
        }
        return new ArrayList<>(names);
    }

    /**
     * The union's scalar columns (dirigible #9567): the pass-through {@code columns:} no same-model
     * member maps to a to-one path and one maps to a field path ({@link #fieldPath}) - an entry number,
     * a document number, a note. A member that does not map one reads NULL, so an opening register
     * shows no entry number beside the posted lines' own. Each is typed as the field of the first
     * same-model member mapping it.
     *
     * @param model the intent model
     * @param report the union report
     * @return the field each scalar column is typed after, by logical name, in declared order
     */
    public static Map<String, FieldIntent> scalarColumns(IntentModel model, ReportIntent report) {
        Map<String, FieldIntent> scalars = new LinkedHashMap<>();
        for (String column : passThroughColumns(report)) {
            FieldIntent first = null;
            boolean toOne = false;
            for (ReportUnionMemberIntent member : report.getUnion()) {
                if (member == null || member.isCrossModel() || isBlank(member.getSource())) {
                    continue;
                }
                EntityIntent entity = entity(model, member.getSource()
                                                          .trim());
                String path = mapping(member, column);
                toOne |= toOnePath(model, entity, path) != null;
                first = first != null ? first : fieldPath(model, entity, path);
            }
            if (!toOne && first != null) {
                scalars.put(column, first);
            }
        }
        return scalars;
    }

    /**
     * The field a member path names: the entity's own field, or - one hop away - a field of the entity
     * a SAME-model to-one of it points at ({@code JournalEntry.number} on a journal line).
     *
     * @param model the intent model
     * @param entity the member entity
     * @param path the member's path
     * @return the field the path ends in, or null
     */
    public static FieldIntent fieldPath(IntentModel model, EntityIntent entity, String path) {
        if (entity == null || isBlank(path)) {
            return null;
        }
        String[] segments = path.trim()
                                .split("\\.");
        EntityIntent owner = entity;
        if (segments.length == 2) {
            RelationIntent hop = toOne(entity, segments[0]);
            owner = hop == null || hop.isCrossModel() || hop.getTo() == null ? null : entity(model, hop.getTo());
        }
        if (owner == null || segments.length > 2) {
            return null;
        }
        for (FieldIntent field : owner.getFields()) {
            if (segments[segments.length - 1].equals(field.getName())) {
                return field;
            }
        }
        return null;
    }

    /**
     * How a member maps one of the union's to-one columns - its {@code counterparty}, or the entry of
     * its {@code columns:} - or null when it does not.
     *
     * @param member the member
     * @param column the logical column
     * @return the member's path, trimmed, or null
     */
    public static String mapping(ReportUnionMemberIntent member, String column) {
        String path = COUNTERPARTY.equals(column) ? member.getCounterparty()
                : member.getColumns()
                        .entrySet()
                        .stream()
                        .filter(entry -> entry.getKey() != null && column.equals(entry.getKey()
                                                                                      .trim()))
                        .map(Map.Entry::getValue)
                        .findFirst()
                        .orElse(null);
        return isBlank(path) ? null : path.trim();
    }

    /**
     * The to-one relation a member path names: the entity's own to-one, or - one hop away - a to-one of
     * the entity a SAME-model to-one of it points at ({@code SalesInvoice.Customer} on an allocation
     * row, dirigible #8619). The hop's target is read from this model, so a hop into another model is
     * no path here.
     *
     * @param model the intent model
     * @param entity the member entity
     * @param path the member's path
     * @return the relation the path ends in, or null
     */
    public static RelationIntent toOnePath(IntentModel model, EntityIntent entity, String path) {
        if (entity == null || isBlank(path)) {
            return null;
        }
        String[] segments = path.trim()
                                .split("\\.");
        if (segments.length == 1) {
            return toOne(entity, segments[0]);
        }
        if (segments.length != 2) {
            return null;
        }
        RelationIntent hop = toOne(entity, segments[0]);
        if (hop == null || hop.isCrossModel() || hop.getTo() == null) {
            return null;
        }
        EntityIntent target = entity(model, hop.getTo());
        return target == null ? null : toOne(target, segments[1]);
    }

    /**
     * The counterparty relation of the first SAME-model member that names one - the relation whose
     * target the union's {@code counterparty} points at - or {@code null} when no same-model member
     * names a to-one relation of that name.
     *
     * @param model the intent model
     * @param report the union report
     * @return the relation, or null
     */
    public static RelationIntent sameModelCounterparty(IntentModel model, ReportIntent report) {
        return sameModelRelation(model, report, COUNTERPARTY);
    }

    /**
     * The relation one of the union's to-one columns resolves to on the first SAME-model member that
     * maps it to a to-one path, or {@code null} when none does.
     *
     * @param model the intent model
     * @param report the union report
     * @param column the logical column
     * @return the relation, or null
     */
    public static RelationIntent sameModelRelation(IntentModel model, ReportIntent report, String column) {
        for (ReportUnionMemberIntent member : report.getUnion()) {
            if (member == null || member.isCrossModel() || isBlank(member.getSource())) {
                continue;
            }
            RelationIntent relation = toOnePath(model, entity(model, member.getSource()
                                                                           .trim()),
                    mapping(member, column));
            if (relation != null && relation.getTo() != null) {
                return relation;
            }
        }
        return null;
    }

    /**
     * The entity one of the union's to-one columns points at, and the {@code uses:} alias owning it
     * (null for this model's own).
     */
    public record Target(String to, String model) {
    }

    /**
     * The union's logical entity.
     *
     * @param report the union report
     * @param targets what each of its to-one columns points at, by logical name, in the order of
     *        {@link #toOneColumns} - a column missing here (its target is not known here) has no
     *        relation on the entity
     * @param scalars its scalar columns ({@link #scalarColumns})
     * @return the entity, named after the report
     */
    public static EntityIntent entity(ReportIntent report, Map<String, Target> targets, Map<String, FieldIntent> scalars) {
        EntityIntent entity = new EntityIntent();
        entity.setName(report.getName());
        List<FieldIntent> fields = new ArrayList<>();
        fields.add(field(SOURCE, "string", true));
        if (declares(report, ReportUnionMemberIntent::getDate)) {
            fields.add(field(DATE, "date", false));
        }
        if (declares(report, ReportUnionMemberIntent::getDue)) {
            fields.add(field(DUE, "date", false));
        }
        if (hasOpeningRegister(report)) {
            fields.add(field(OPENING, "integer", false));
        }
        if (report.isLedgerKind()) {
            fields.add(field(DEBIT, "decimal", false));
            fields.add(field(CREDIT, "decimal", false));
        } else {
            fields.add(field(AMOUNT, "decimal", false));
        }
        scalars.forEach((name, typed) -> fields.add(field(name, typed.getType(), false)));
        entity.setFields(fields);
        List<RelationIntent> relations = new ArrayList<>();
        targets.forEach((column, target) -> {
            RelationIntent relation = new RelationIntent();
            relation.setName(column);
            relation.setKind("manyToOne");
            relation.setTo(target.to());
            relation.setModel(target.model());
            relations.add(relation);
        });
        if (!relations.isEmpty()) {
            entity.setRelations(relations);
        }
        return entity;
    }

    /**
     * Whether any member is an opening-balance register ({@code opening: true}, dirigible #9472).
     *
     * @param report the union report
     * @return whether the union carries the {@link #OPENING} flag column
     */
    public static boolean hasOpeningRegister(ReportIntent report) {
        return report.getUnion()
                     .stream()
                     .anyMatch(member -> member != null && member.isOpening());
    }

    /**
     * Whether the report reads which document and line a union row is: an account analysis orders its
     * running balance by them (dirigible #9336), and {@code correspondence:} finds the other lines of a
     * line's document by them (dirigible #9567).
     *
     * @param report the union report
     * @return whether the union carries the {@link #ENTRY} and {@link #LINE} columns
     */
    public static boolean readsEntries(ReportIntent report) {
        return report.isLedger() || report.hasCorrespondence();
    }

    private static FieldIntent field(String name, String type, boolean required) {
        FieldIntent field = new FieldIntent();
        field.setName(name);
        field.setType(type);
        field.setRequired(required);
        return field;
    }

    private static EntityIntent entity(IntentModel model, String name) {
        for (EntityIntent entity : model.getEntities()) {
            if (name.equals(entity.getName())) {
                return entity;
            }
        }
        return null;
    }

    private static RelationIntent toOne(EntityIntent entity, String name) {
        for (RelationIntent relation : entity.getRelations()) {
            if (name.equals(relation.getName()) && ("manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind()))) {
                return relation;
            }
        }
        return null;
    }

    /**
     * The field path a member's {@code date:} reads: the path itself, or - for
     * {@code startOfYear(<path>)}, an opening register keyed by fiscal year - the path inside.
     *
     * @param date the member's date mapping
     * @return the path, trimmed
     */
    public static String datePath(String date) {
        String text = date.trim();
        return isStartOfYear(text) ? text.substring(START_OF_YEAR.length() + 1, text.length() - 1)
                                         .trim()
                : text;
    }

    /**
     * Whether a member's {@code date:} is {@code startOfYear(<path>)}: the first day of the year the
     * path's number names, so a row keyed by a year opens the books on 1 January of it.
     *
     * @param date the member's date mapping
     * @return whether it is the function form
     */
    public static boolean isStartOfYear(String date) {
        String text = date.trim();
        return text.startsWith(START_OF_YEAR + "(") && text.endsWith(")");
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
