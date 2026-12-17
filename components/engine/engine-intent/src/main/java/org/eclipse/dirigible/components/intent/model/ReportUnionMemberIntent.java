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

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One member of a report's {@code union:} (dirigible #7946) - an entity whose rows join the
 * report's rows, each mapped onto the same logical columns:
 *
 * <pre>
 * union:
 *   - { source: SalesInvoice, counterparty: customer, date: date, due: due, amount: "payable - paid" }
 *   - { source: CreditNote,   counterparty: customer, date: date, due: date, amount: "allocated - total" }
 *   - { source: OpeningBalance, counterparty: customer, date: documentDate, due: dueDate,
 *       amount: "debit - credit", filter: "customer IS NOT NULL" }
 * </pre>
 *
 * <p>
 * The report then reads {@code source} (the member's entity name), {@code counterparty},
 * {@code date}, {@code due} and {@code amount} as if they were the fields of one entity - as
 * dimensions, measures, parameters and as the {@code aging:} block's inputs.
 */
public class ReportUnionMemberIntent {

    /** The member entity. */
    private String source;
    /** The {@code uses:} alias of the model owning {@link #source}, when it is not this model's. */
    private String model;
    /**
     * The member's to-one relation the report reads as {@code counterparty} - its own, or one hop away
     * ({@code SalesInvoice.Customer} on an allocation row, dirigible #8619). Every member that names
     * one must point at the same entity.
     */
    private String counterparty;
    /** The member's document date, read as {@code date}. */
    private String date;
    /** The member's due date, read as {@code due}. */
    private String due;
    /**
     * The member's signed amount, read as {@code amount}: one numeric field, or numeric fields joined
     * by {@code +} and {@code -}, optionally with a leading sign. A credit note subtracts by writing
     * its fields the other way round ({@code allocated - total}) or negated ({@code -total}).
     */
    private String amount;
    /**
     * Under a ledger {@code kind:} (dirigible #8298), in place of {@link #amount}: the member's debit
     * side, read as {@code debit} - one numeric field, or numeric fields joined by {@code +} and
     * {@code -}. An opening-balance register keeps it beside the posted lines' own debit.
     */
    private String debit;
    /**
     * Under a ledger {@code kind:}, in place of {@link #amount}: the member's credit side, read as
     * {@code credit}.
     */
    private String credit;
    /** An optional predicate over the member's own fields, narrowing the rows it contributes. */
    private String filter;
    /**
     * Under a ledger kind (dirigible #9472, #9336): the member is an opening-balance register dated
     * {@code startOfYear(<year>)}. Its rows open the books on 1 January, so a window starting on that
     * day reads them in its opening columns (a balance's, a statement's and an account card's opening
     * row), while a window of an earlier year never sees them.
     */
    private boolean opening;
    /**
     * Further to-one columns the member passes through (dirigible #8619), by logical name: the member's
     * to-one relation - or a one-hop {@code Relation.Relation} path - the report reads under that name,
     * e.g. {@code { currency: Currency }}. Like {@link #counterparty}, a column is mapped by every
     * member or by none, and every member's points at the same entity.
     */
    private Map<String, String> columns = new LinkedHashMap<>();

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public String getModel() {
        return model;
    }

    public void setModel(String model) {
        this.model = model;
    }

    /** Whether the member entity is owned by another model. */
    public boolean isCrossModel() {
        return model != null && !model.isBlank();
    }

    public String getCounterparty() {
        return counterparty;
    }

    public void setCounterparty(String counterparty) {
        this.counterparty = counterparty;
    }

    public String getDate() {
        return date;
    }

    public void setDate(String date) {
        this.date = date;
    }

    public String getDue() {
        return due;
    }

    public void setDue(String due) {
        this.due = due;
    }

    public String getAmount() {
        return amount;
    }

    public void setAmount(String amount) {
        this.amount = amount;
    }

    public String getDebit() {
        return debit;
    }

    public void setDebit(String debit) {
        this.debit = debit;
    }

    public String getCredit() {
        return credit;
    }

    public void setCredit(String credit) {
        this.credit = credit;
    }

    public String getFilter() {
        return filter;
    }

    public void setFilter(String filter) {
        this.filter = filter;
    }

    public boolean isOpening() {
        return opening;
    }

    public void setOpening(boolean opening) {
        this.opening = opening;
    }

    public Map<String, String> getColumns() {
        return columns;
    }

    public void setColumns(Map<String, String> columns) {
        this.columns = columns == null ? new LinkedHashMap<>() : columns;
    }
}
