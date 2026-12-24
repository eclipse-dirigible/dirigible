/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.sdk.mcp;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import org.eclipse.dirigible.sdk.db.CheckMessages;

/**
 * How a change an assistant proposed reads to the person who confirms it: what it is about, and for
 * each field the label the person knows it by, its current value and the names behind the ids. It
 * is answered by the {@code @Get} at a proposing {@link Tool}'s path followed by {@code /review}.
 *
 * <p>
 * The proposed values themselves are not taken from here: the platform shows the ones it keeps,
 * which are the ones a confirmation writes.
 *
 * <pre>
 * return ProposalReview.of("Order 1042")
 *                      .with("city", "City", order.city)
 *                      .with("carrier", "Carrier", order.carrier, nameOf(order.carrier), nameOf(carrier));
 * </pre>
 *
 * @param subject what the proposal is about, in the reader's language: the record it changes, or
 *        the kind of record it creates
 * @param fields the fields the proposal may carry
 */
public record ProposalReview(String subject, List<Field> fields) {

    private static final Pattern UUID_PLACEHOLDER = Pattern.compile("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");

    /**
     * A review with its fields as given.
     *
     * @param subject what the proposal is about
     * @param fields the fields the proposal may carry
     */
    public ProposalReview {
        fields = fields == null ? List.of() : List.copyOf(fields);
    }

    /**
     * One field of a proposal as the person reads it.
     *
     * @param name the argument of the tool the field is proposed by
     * @param label the label of the field, in the reader's language
     * @param current the value the field has now; {@code null} when it has none, or for a record that
     *        does not exist yet
     * @param currentText what {@code current} stands for when it is an id or a code - the name of the
     *        record it points at; {@code null} to show the value itself
     * @param proposedText what the proposed value stands for when it is an id or a code; {@code null}
     *        to show the value itself
     */
    public record Field(String name, String label, Object current, String currentText, String proposedText) {
    }

    /**
     * A review of a proposal about a subject, with no field yet.
     *
     * @param subject what the proposal is about, in the reader's language
     * @return the review
     */
    public static ProposalReview of(String subject) {
        return new ProposalReview(subject, List.of());
    }

    /**
     * A review of a proposal about one record, with no field yet. The subject names the record as its
     * page is titled: what is done or what it is, then the record's label.
     *
     * @param caption what is proposed for the record, or what the record is, in the reader's language
     * @param label the record's label; the id is shown instead when it is empty, and when it is the
     *        placeholder a document holds until its number is issued
     * @param id the record's id
     * @return the review
     */
    public static ProposalReview ofRecord(String caption, Object label, Object id) {
        String name = label == null ? null : issued(String.valueOf(label));
        Object record = name == null || name.isBlank() ? id : name;
        return of(CheckMessages.message("application-core:generated.defaults.entityRecord", "{{entity}} {{record}}", "entity", caption,
                "record", record));
    }

    /**
     * This review with one more field, shown by its values.
     *
     * @param name the argument of the tool the field is proposed by
     * @param label the label of the field, in the reader's language
     * @param current the value the field has now
     * @return the review with the field
     */
    public ProposalReview with(String name, String label, Object current) {
        return with(name, label, current, null, null);
    }

    /**
     * This review with one more field whose values are ids or codes, shown by what they stand for. A
     * text that is the placeholder a document holds until its number is issued names nothing, so the
     * value itself is shown.
     *
     * @param name the argument of the tool the field is proposed by
     * @param label the label of the field, in the reader's language
     * @param current the value the field has now
     * @param currentText what the current value stands for; {@code null} to show the value itself
     * @param proposedText what the proposed value stands for; {@code null} to show the value itself
     * @return the review with the field
     */
    public ProposalReview with(String name, String label, Object current, String currentText, String proposedText) {
        List<Field> extended = new ArrayList<>(fields);
        extended.add(new Field(name, label, current, issued(currentText), issued(proposedText)));
        return new ProposalReview(subject, extended);
    }

    private static String issued(String text) {
        return text != null && UUID_PLACEHOLDER.matcher(text)
                                               .matches() ? null : text;
    }
}
