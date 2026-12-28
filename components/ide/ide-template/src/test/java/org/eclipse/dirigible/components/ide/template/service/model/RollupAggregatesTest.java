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

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * Covers the emitted roll-up compute blocks, whose optional fields the intent layer writes as the
 * EMPTY STRING rather than leaving out.
 *
 * <p>
 * That distinction is the whole point of these tests. The JavaScript this was ported from tested
 * truthiness ({@code if (ru.capacityField)}), which is false for {@code ""}; a null check is not,
 * so an unused capacity emitted {@code parent. == null} - a member access with no member. It does
 * not compile, and because the client-Java runtime compiles the whole registry in one javac task,
 * it took every controller in the generated application down with it (a 404 on endpoints that had
 * nothing to do with roll-ups).
 */
class RollupAggregatesTest {

    /**
     * A roll-up whose optional capacity, balance and status are unset the way the intent writes them.
     */
    private static Map<String, Object> sumRollup(String capacityField, String balanceField, String statusField) {
        Map<String, Object> rollup = new LinkedHashMap<>();
        rollup.put("op", "sum");
        rollup.put("childEntity", "SalesOrderItem");
        rollup.put("countField", "Total");
        rollup.put("sumField", "Amount");
        rollup.put("capacityField", capacityField);
        rollup.put("balanceField", balanceField);
        rollup.put("statusField", statusField);
        rollup.put("statusWhenFull", "");
        rollup.put("statusWhenPartial", "");
        rollup.put("statusDisplacedField", statusField.isEmpty() ? "" : "Displaced" + statusField);
        rollup.put("fkProperty", "SalesOrder");
        return rollup;
    }

    @Test
    void emptyOptionalsEmitNoCapacityBlockAtAll() {
        String rendered = RollupAggregates.render(sumRollup("", "", ""), "totals", "Criteria.create()");

        assertThat(rendered).as("the sum itself is always emitted")
                            .contains("parent.Total = sum;");
        assertThat(rendered).as("an unset capacity must not emit a capacity block")
                            .doesNotContain("capacity");
        assertThat(rendered).as("no member access may be left without its member")
                            .doesNotContain("parent. ")
                            .doesNotContain("parent.;")
                            .doesNotContain("parent.)");
    }

    @Test
    void populatedOptionalsEmitTheCapacityBalanceAndStatusBlock() {
        Map<String, Object> rollup = sumRollup("Capacity", "Available", "Status");
        rollup.put("statusWhenFull", "3");
        rollup.put("statusWhenPartial", "2");

        String rendered = RollupAggregates.render(rollup, "totals", "Criteria.create()");

        assertThat(rendered).contains("parent.Capacity")
                            .contains("parent.Available = capacity.subtract(sum);")
                            .contains("parent.Status = sum.compareTo(capacity) >= 0 ? 3 : 2;");
    }

    /**
     * An unenforced capacity (#7904) is a measurement: no capacity, no balance - not the negated sum.
     */
    @Test
    void anUnenforcedCapacityLeavesNoBalanceWithoutACapacity() {
        Map<String, Object> rollup = sumRollup("Budget", "Remaining", "");
        rollup.put("enforce", false);

        assertThat(RollupAggregates.render(rollup, "totals", "Criteria.create()")).contains(
                "parent.Remaining = parent.Budget == null ? null : capacity.subtract(sum);");
    }

    /**
     * The status moves in BOTH directions (#7016): a sum that returns to zero must give back the status
     * the roll-up set, and give it back to what it displaced - not to a declared constant, which is
     * wrong for a parent that entered the roll-up's region from another status.
     */
    @Test
    void aZeroSumRestoresTheStatusTheRollupDisplaced() {
        Map<String, Object> rollup = sumRollup("Capacity", "Available", "Status");
        rollup.put("statusWhenFull", "3");
        rollup.put("statusWhenPartial", "2");

        String rendered = RollupAggregates.render(rollup, "totals", "Criteria.create()");

        String owned = "parent.Status != null && (parent.Status.longValue() == 3L || parent.Status.longValue() == 2L)";
        assertThat(rendered).as("the first move INTO a roll-up-owned status snapshots the status it displaces")
                            .contains("if (!(" + owned + ")) {")
                            .contains("parent.DisplacedStatus = parent.Status;")
                            .contains("derived.put(\"DisplacedStatus\", parent.DisplacedStatus);");
        assertThat(rendered).as("a zero sum relinquishes only a status the roll-up itself set")
                            .contains("} else if (" + owned + ") {")
                            .contains("parent.Status = parent.DisplacedStatus;")
                            .contains("parent.DisplacedStatus = null;")
                            .contains("derived.put(\"Status\", parent.Status);")
                            .contains("derived.put(\"DisplacedStatus\", null);");
        assertThat(rendered).as("with nothing displaced, a FULL status falls back to the partial one (#8312)")
                            .contains("if (parent.DisplacedStatus == null) {\n"
                                    + "                        if (parent.Status != null && parent.Status.longValue() == 3L) {\n"
                                    + "                            parent.Status = 2;\n"
                                    + "                            derived.put(\"Status\", parent.Status);\n"
                                    + "                        }\n" + "                    } else {")
                            .doesNotContain("LOG.warn(");
    }

    /**
     * A status entity keyed by {@code long} makes the status a {@code Long} (#9897): an {@code int}
     * seed can neither be assigned to it nor {@code Objects.equals} it, so the seeds are written as
     * long literals and compared by number.
     */
    @Test
    void aLongKeyedStatusIsWrittenWithLongLiteralsAndComparedByNumber() {
        Map<String, Object> rollup = sumRollup("Capacity", "Available", "Status");
        rollup.put("statusWhenFull", "3");
        rollup.put("statusWhenPartial", "2");
        rollup.put("statusKeyType", "long");

        String rendered = RollupAggregates.render(rollup, "totals", "Criteria.create()");

        assertThat(rendered).contains("parent.Status = sum.compareTo(capacity) >= 0 ? 3L : 2L;")
                            .contains("if (parent.Status != null && parent.Status.longValue() == 3L) {\n"
                                    + "                            parent.Status = 2L;\n")
                            .doesNotContain("Objects.equals(parent.Status");
    }

    /**
     * The take-over on the parent's own move (#9896) moves a parent that LEFT a kept status - the row
     * as it stood before the move is {@code entity} - into the band its money puts it in, recording the
     * status it now holds; nothing else: a move out of the roll-up's own statuses is the author's, a
     * parent already in one of the roll-up's statuses is left alone (so the write settles), a kept
     * status stays, and money leaving is never decided here.
     */
    @Test
    void theTakeOverOnAParentMoveOnlyMovesAParentThatLeftAKeptStatusIntoItsBand() {
        Map<String, Object> rollup = sumRollup("Gross", "Balance", "Status");
        rollup.put("statusWhenFull", "2");
        rollup.put("statusWhenPartial", "1");
        rollup.put("statusKeeps", List.of("5"));
        rollup.put("statusKeyType", "long");

        String rendered = RollupAggregates.renderStatusTakeOver(rollup, "totals");

        assertThat(rendered).contains("java.math.BigDecimal sum = totals.sum(\"Amount\");")
                            .contains("java.math.BigDecimal capacity = parent.Gross == null ? java.math.BigDecimal.ZERO : parent.Gross;")
                            .contains(
                                    "if (parent.Status != null && java.util.Objects.equals(written(written, \"Status\"), parent.Status.longValue())"
                                            + " && !(entity.Status != null && (entity.Status.longValue() == 2L || entity.Status.longValue() == 1L))"
                                            + " && entity.Status != null && (entity.Status.longValue() == 5L)"
                                            + " && sum.signum() > 0 && !(parent.Status != null && (parent.Status.longValue() == 2L"
                                            + " || parent.Status.longValue() == 1L)) && !(parent.Status != null && (parent.Status.longValue() == 5L))) {")
                            .contains("parent.DisplacedStatus = parent.Status;")
                            .contains("parent.Status = sum.compareTo(capacity) >= 0 ? 2L : 1L;")
                            .contains("changed = true;");
        assertThat(rendered).as("money leaving is a child event: nothing is restored or written to the totals here")
                            .doesNotContain("parent.Status = parent.DisplacedStatus")
                            .doesNotContain("parent.Total =")
                            .doesNotContain("parent.Balance =");
    }

    /**
     * Under a lifecycle the kept test reads every status without an edge into the band as kept - the
     * roll-up's own statuses included - so the take-over rules a move OUT of them out first: a paid
     * invoice disputed stays disputed (#9896). And it takes over only while the parent holds the status
     * the move wrote, so a notice handled late never undoes a later move.
     */
    @Test
    void underALifecycleAMoveOutOfTheRollupsOwnStatusIsNeverTakenOver() {
        Map<String, Object> rollup = sumRollup("Gross", "Balance", "Status");
        rollup.put("statusWhenFull", "2");
        rollup.put("statusWhenPartial", "1");
        rollup.put("statusFollowsLifecycle", true);
        rollup.put("statusDisplacesFull", List.of("4", "7"));
        rollup.put("statusDisplacesPartial", List.of("4"));

        String rendered = RollupAggregates.renderStatusTakeOver(rollup, "totals");

        assertThat(rendered).contains("java.util.Objects.equals(written(written, \"Status\"), parent.Status.longValue())")
                            .contains("&& !(entity.Status != null && (entity.Status.longValue() == 2L || entity.Status.longValue() == 1L))"
                                    + " && entity.Status != null && (!(sum.compareTo(capacity) >= 0 ? (entity.Status.longValue() == 4L"
                                    + " || entity.Status.longValue() == 7L) : (entity.Status.longValue() == 4L))) && sum.signum() > 0");
    }

    /** A roll-up that keeps nothing never leaves money in a status it did not take over (#9896). */
    @Test
    void aRollupThatKeepsNothingRendersNoTakeOver() {
        Map<String, Object> rollup = sumRollup("Gross", "Balance", "Status");
        rollup.put("statusWhenFull", "2");
        rollup.put("statusWhenPartial", "1");

        assertThat(RollupAggregates.renderStatusTakeOver(rollup, "totals")).isEmpty();
    }

    @Test
    void aKeptStatusIsNeverTakenOverByAPositiveSum() {
        Map<String, Object> rollup = sumRollup("Total", "Balance", "Status");
        rollup.put("statusWhenFull", "2");
        rollup.put("statusWhenPartial", "1");
        rollup.put("statusKeeps", List.of("5", "8"));

        String rendered = RollupAggregates.render(rollup, "totals", "Criteria.create()");

        String owned = "parent.Status != null && (parent.Status.longValue() == 2L || parent.Status.longValue() == 1L)";
        assertThat(rendered).as("a voided or cancelled parent keeps its status while the sum moves (#9883)")
                            .contains("if (sum.signum() > 0 && (" + owned + " || !(parent.Status != null && ("
                                    + "parent.Status.longValue() == 5L || parent.Status.longValue() == 8L)))) {");
    }

    @Test
    void aLifecycleLetsTheRollupMoveOnlyAlongAnEdgeIntoTheStatusTheSumPicks() {
        Map<String, Object> rollup = sumRollup("Total", "Balance", "Status");
        rollup.put("statusWhenFull", "2");
        rollup.put("statusWhenPartial", "1");
        rollup.put("statusFollowsLifecycle", true);
        rollup.put("statusDisplacesFull", List.of("3", "6"));
        rollup.put("statusDisplacesPartial", List.of("3"));

        String rendered = RollupAggregates.render(rollup, "totals", "Criteria.create()");

        assertThat(rendered).as("Overdue (6) has an edge into Paid only, so a partial sum leaves it (#9883)")
                            .contains(" || !(parent.Status != null && (!(sum.compareTo(capacity) >= 0"
                                    + " ? (parent.Status.longValue() == 3L || parent.Status.longValue() == 6L)"
                                    + " : (parent.Status.longValue() == 3L)))))) {");
    }

    @Test
    void aLifecycleWithNoEdgeIntoOneBandNeverMovesIntoIt() {
        Map<String, Object> rollup = sumRollup("Total", "Balance", "Status");
        rollup.put("statusWhenFull", "2");
        rollup.put("statusWhenPartial", "1");
        rollup.put("statusFollowsLifecycle", true);
        rollup.put("statusDisplacesFull", List.of("3"));
        rollup.put("statusDisplacesPartial", List.of());

        assertThat(RollupAggregates.render(rollup, "totals", "Criteria.create()")).contains(
                "(sum.compareTo(capacity) >= 0 ? (parent.Status.longValue() == 3L) : false)");
    }

    @Test
    void aRollupThatKeepsNothingTakesOverAnyStatusAsBefore() {
        Map<String, Object> rollup = sumRollup("Total", "Balance", "Status");
        rollup.put("statusWhenFull", "2");
        rollup.put("statusWhenPartial", "1");

        assertThat(RollupAggregates.render(rollup, "totals", "Criteria.create()")).contains("                if (sum.signum() > 0) {\n");
    }

    @Test
    void absentOptionalsBehaveLikeEmptyOnes() {
        Map<String, Object> rollup = new LinkedHashMap<>();
        rollup.put("op", "sum");
        rollup.put("childEntity", "SalesOrderItem");
        rollup.put("countField", "Total");
        rollup.put("sumField", "Amount");

        String rendered = RollupAggregates.render(rollup, "totals", "Criteria.create()");

        assertThat(rendered).doesNotContain("capacity")
                            .doesNotContain("parent. ");
    }

    /**
     * A roll-up that owns only the FULL band (#7941): no status is spliced in for the missing partial
     * one - the emitted {@code Objects.equals(parent.Status, )} / {@code ? 3 : ;} did not compile and
     * took the whole client-Java batch down. Below the capacity the roll-up owns nothing, so a parent
     * that drops out of the full band gets back the status it displaced, as at a zero sum.
     */
    @Test
    void aFullOnlyStatusSetsTheFullBandAndRelinquishesBelowIt() {
        Map<String, Object> rollup = sumRollup("Capacity", "Available", "Status");
        rollup.put("statusWhenFull", "3");

        String rendered = RollupAggregates.render(rollup, "totals", "Criteria.create()");

        assertThat(rendered).as("no seed id may be left empty")
                            .doesNotContain(", )")
                            .doesNotContain(": ;")
                            .doesNotContain("? ;");
        assertThat(rendered).contains("if (sum.signum() > 0 && sum.compareTo(capacity) >= 0) {")
                            .contains("parent.Status = 3;")
                            .contains("} else if (parent.Status != null && (parent.Status.longValue() == 3L)) {")
                            .contains("parent.Status = parent.DisplacedStatus;");
        assertThat(rendered).as("a single-seed roll-up has no status of its own to fall back to (#8312)")
                            .contains("LOG.warn(")
                            .doesNotContain("parent.Status = 2;");
    }

    /**
     * The mirror of the full-only roll-up (#7941): only the partial band is owned, so reaching the
     * capacity relinquishes the status the same way a zero sum does.
     */
    @Test
    void aPartialOnlyStatusSetsThePartialBandAndRelinquishesOutsideIt() {
        Map<String, Object> rollup = sumRollup("Capacity", "", "Status");
        rollup.put("statusWhenPartial", "2");

        String rendered = RollupAggregates.render(rollup, "totals", "Criteria.create()");

        assertThat(rendered).doesNotContain(", )")
                            .doesNotContain(": ;")
                            .doesNotContain("? ;");
        assertThat(rendered).contains("if (sum.signum() > 0 && sum.compareTo(capacity) < 0) {")
                            .contains("parent.Status = 2;")
                            .contains("} else if (parent.Status != null && (parent.Status.longValue() == 2L)) {");
    }

    /**
     * A status relation with no seed at all is refused by the parser; the emitter, handed one anyway,
     * leaves the status alone rather than emitting a block that cannot compile.
     */
    @Test
    void aStatusWithNoSeedEmitsNoStatusBlock() {
        String rendered = RollupAggregates.render(sumRollup("Capacity", "Available", "Status"), "totals", "Criteria.create()");

        assertThat(rendered).contains("parent.Available = capacity.subtract(sum);")
                            .doesNotContain("parent.Status")
                            .doesNotContain(", )");
    }

    /**
     * Integral columns (#7944): the roll-up computes in BigDecimal, so an Integer / Long read is
     * converted and an Integer / Long write narrowed. Assigned as they were, {@code sum.add(row.Seats)}
     * and {@code parent.Booked = sum} did not compile and took the whole client-Java batch down.
     */
    @Test
    void integralColumnsAreConvertedInAndNarrowedOut() {
        Map<String, Object> rollup = sumRollup("Capacity", "Available", "");
        rollup.put("sumFieldType", "Integer");
        rollup.put("countFieldType", "Integer");
        rollup.put("capacityFieldType", "Long");
        rollup.put("balanceFieldType", "Long");

        String rendered = RollupAggregates.render(rollup, "totals", "Criteria.create()");

        assertThat(rendered).contains("java.math.BigDecimal sum = totals.sum(\"Amount\");")
                            .contains("Integer total = sum.intValue();")
                            .as("an integral total is compared narrowed, or a fractional sum would rewrite it for ever")
                            .contains("if (!total.equals(parent.Total)) {")
                            .contains("parent.Total = total;")
                            .contains("java.math.BigDecimal capacity = parent.Capacity == null ? java.math.BigDecimal.ZERO"
                                    + " : java.math.BigDecimal.valueOf(parent.Capacity);")
                            .contains("parent.Available = capacity.subtract(sum).longValue();")
                            .doesNotContain("parent.Total = sum;");
    }

    /** A decimal roll-up carries no type key and renders exactly as before. */
    @Test
    void decimalColumnsAreReadAndWrittenAsTheyAre() {
        String rendered = RollupAggregates.render(sumRollup("Capacity", "Available", ""), "totals", "Criteria.create()");

        assertThat(rendered).contains("java.math.BigDecimal sum = totals.sum(\"Amount\");")
                            .contains("parent.Total = sum;")
                            .contains("parent.Available = capacity.subtract(sum);")
                            .doesNotContain("valueOf", "for (var row");
    }

    /**
     * A "latest" roll-up reads the one newest row from the database, and a count reads the aggregate
     * (#9309).
     */
    @Test
    void latestAndCountReadOneRowAndOneAggregateNotTheSiblings() {
        Map<String, Object> latest = new LinkedHashMap<>();
        latest.put("op", "latest");
        latest.put("childEntity", "SalesOrderItem");
        latest.put("countField", "LastAmount");
        latest.put("byField", "Date");
        latest.put("ofField", "Amount");

        assertThat(RollupAggregates.render(latest, "totals",
                "Criteria.create().eq(\"SalesOrder\", entity.SalesOrder)")).contains(
                        "new SalesOrderItemRepository().findAll(Criteria.create().eq(\"SalesOrder\", entity.SalesOrder)"
                                + ".isNotNull(\"Date\").orderByDesc(\"Date\"), 1, 0)")
                                                                           .doesNotContain("for (var row");
        Map<String, Object> count = new LinkedHashMap<>();
        count.put("op", "count");
        count.put("countField", "Items");
        assertThat(RollupAggregates.render(count, "totals", "Criteria.create()")).contains("int count = (int) totals.count();");
    }
}
