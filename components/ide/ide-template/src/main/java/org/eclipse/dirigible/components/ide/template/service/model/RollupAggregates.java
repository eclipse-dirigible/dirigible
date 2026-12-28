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

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.eclipse.dirigible.components.ide.template.service.model.ModelValues.str;

/**
 * Renders the compute block of one roll-up aggregate, for the handler that maintains a parent's
 * totals when its children change.
 *
 * <p>
 * The emitted code references the {@code parent}, {@code derived} and {@code changed} names the
 * roll-up handler template provides, and the totals under the variable it is handed: one database
 * aggregate (the count and the sums) per distinct filter of a coalesced handler (see
 * {@link #renderTotals}) - never the child rows themselves, whose number grows with the data
 * (#9309). Every aggregate is wrapped in its own block so that locals never collide when several
 * are coalesced into one handler, and every one is guarded so it writes the parent - and so raises
 * the parent's update event - only when the value actually moves. Without that guard the cascade a
 * parent update triggers would not terminate.
 */
final class RollupAggregates {

    /**
     * Not instantiable.
     */
    private RollupAggregates() {}

    /**
     * Renders one aggregate.
     *
     * @param rollup the roll-up descriptor
     * @param totals the variable holding the totals of the rows this roll-up's own filter selects
     * @param criteriaExpression the query selecting those rows
     * @return the Java source of the compute block
     */
    static String render(Map<String, Object> rollup, String totals, String criteriaExpression) {
        String countField = str(rollup, "countField");
        return switch (strOrEmpty(rollup, "op")) {
            case "latest" -> renderLatest(rollup, countField, criteriaExpression);
            case "sum" -> renderSum(rollup, countField, totals);
            default -> renderCount(countField, totals);
        };
    }

    /**
     * Declares the totals of one row set of a coalesced handler: the count of the child rows one
     * distinct filter selects and the sum of every field its roll-ups add up, read from the database in
     * a single statement (#8330, #9309). Roll-ups sharing a child and a relation share one handler, but
     * not necessarily one {@code where:} - each must be computed over the rows its own filter selects.
     *
     * @param childEntity the child entity
     * @param totals the variable to declare
     * @param criteriaExpression the query selecting the rows
     * @param rollups the roll-ups reading this row set
     * @return the Java source of the declaration
     */
    static String renderTotals(String childEntity, String totals, String criteriaExpression, List<Map<String, Object>> rollups) {
        Set<String> sumFields = new LinkedHashSet<>();
        for (Map<String, Object> rollup : rollups) {
            if ("sum".equals(strOrEmpty(rollup, "op"))) {
                sumFields.add(str(rollup, "sumField"));
            }
        }
        return "        org.eclipse.dirigible.components.data.store.java.repository.Totals " + totals + " = new " + childEntity
                + "Repository().totals(" + criteriaExpression + ", java.util.List.of(" + sumFields.stream()
                                                                                                  .map(field -> "\"" + field + "\"")
                                                                                                  .collect(Collectors.joining(", "))
                + "));\n";
    }

    /**
     * Copies the value of the child row with the greatest ordering date onto the parent. The row is the
     * first of the filter's rows in descending order of the ordering date, read as one row from the
     * database; reading the row rather than the value keeps this independent of the copied field's Java
     * type, and a parent left with no rows resets to null.
     *
     * @param rollup the roll-up descriptor
     * @param countField the parent field to write
     * @param criteriaExpression the query selecting the child rows
     * @return the Java source
     */
    private static String renderLatest(Map<String, Object> rollup, String countField, String criteriaExpression) {
        String childEntity = str(rollup, "childEntity");
        String byField = str(rollup, "byField");
        String ofField = str(rollup, "ofField");
        StringBuilder out = new StringBuilder(512);
        out.append("        {\n");
        out.append("            ")
           .append(childEntity)
           .append("Entity latestRow = new ")
           .append(childEntity)
           .append("Repository().findAll(")
           .append(criteriaExpression)
           .append(".isNotNull(\"")
           .append(byField)
           .append("\").orderByDesc(\"")
           .append(byField)
           .append("\"), 1, 0).stream().findFirst().orElse(null);\n");
        out.append("            var latestValue = latestRow == null ? null : latestRow.")
           .append(ofField)
           .append(";\n");
        out.append("            if (!java.util.Objects.equals(parent.")
           .append(countField)
           .append(", latestValue)) {\n");
        out.append("                parent.")
           .append(countField)
           .append(" = latestValue;\n");
        out.append("                derived.put(\"")
           .append(countField)
           .append("\", parent.")
           .append(countField)
           .append(");\n");
        out.append("                changed = true;\n");
        out.append("            }\n");
        out.append("        }\n");
        return out.toString();
    }

    /**
     * Sums a child field into the parent, additionally maintaining the balance and the status of a
     * capacity-bearing parent.
     *
     * @param rollup the roll-up descriptor
     * @param countField the parent field to write
     * @param totals the variable holding the totals of the child rows
     * @return the Java source
     */
    private static String renderSum(Map<String, Object> rollup, String countField, String totals) {
        String sumField = str(rollup, "sumField");
        // Emptiness, not nullness: the intent glue writes "" for an unused optional field
        // (GlueIntentGenerator), and the JavaScript this was ported from tested truthiness - so a null
        // check let "" through and emitted `parent. == null ? ...`, which does not compile. That broke
        // the WHOLE client-Java batch (one javac task per generation), so every controller in the app
        // 404-ed, not just the roll-up.
        String capacityField = strOrEmpty(rollup, "capacityField");
        String balanceField = strOrEmpty(rollup, "balanceField");
        String statusField = strOrEmpty(rollup, "statusField");
        StringBuilder out = new StringBuilder(512);
        out.append("        {\n");
        out.append("            java.math.BigDecimal sum = ")
           .append(totals)
           .append(".sum(\"")
           .append(sumField)
           .append("\");\n");
        String countType = strOrEmpty(rollup, "countFieldType");
        if (countType.isEmpty()) {
            out.append("            if (parent.")
               .append(countField)
               .append(" == null || parent.")
               .append(countField)
               .append(".compareTo(sum) != 0) {\n");
            out.append("                parent.")
               .append(countField)
               .append(" = sum;\n");
        } else {
            // An integral total is compared AFTER narrowing: compared as a decimal, a fractional sum
            // would differ from the stored integer on every recompute, and every write raises the
            // parent's update event - a cascade that never settles.
            out.append("            ")
               .append(countType)
               .append(" total = ")
               .append(narrow(countType, "sum"))
               .append(";\n");
            out.append("            if (!total.equals(parent.")
               .append(countField)
               .append(")) {\n");
            out.append("                parent.")
               .append(countField)
               .append(" = total;\n");
        }
        out.append("                derived.put(\"")
           .append(countField)
           .append("\", parent.")
           .append(countField)
           .append(");\n");
        if (!capacityField.isEmpty()) {
            out.append("                java.math.BigDecimal capacity = parent.")
               .append(capacityField)
               .append(" == null ? java.math.BigDecimal.ZERO : ")
               .append(decimal(rollup, "capacityFieldType", "parent." + capacityField))
               .append(";\n");
            if (!balanceField.isEmpty()) {
                // An unenforced capacity is a measurement (#7904): a parent with none has no balance,
                // where an enforced one keeps reading a missing capacity as zero.
                out.append("                parent.")
                   .append(balanceField)
                   .append(" = ");
                if ("false".equals(str(rollup, "enforce"))) {
                    out.append("parent.")
                       .append(capacityField)
                       .append(" == null ? null : ");
                }
                out.append(narrow(strOrEmpty(rollup, "balanceFieldType"), "capacity.subtract(sum)"))
                   .append(";\n");
                out.append("                derived.put(\"")
                   .append(balanceField)
                   .append("\", parent.")
                   .append(balanceField)
                   .append(");\n");
            }
            if (!statusField.isEmpty()
                    && !(strOrEmpty(rollup, "statusWhenFull").isEmpty() && strOrEmpty(rollup, "statusWhenPartial").isEmpty())) {
                appendStatus(out, rollup, statusField);
            }
        }
        out.append("                changed = true;\n");
        out.append("            }\n");
        out.append("        }\n");
        return out.toString();
    }

    /**
     * Moves the parent's status with the sum, in BOTH directions. A positive sum sets
     * {@code statusWhenFull} / {@code statusWhenPartial}; the status that move displaces is remembered
     * in the parent's displaced-status column the first time the roll-up takes the status over, and a
     * sum back at zero restores it - so deleting the only allocation of a PAID invoice puts the invoice
     * back where the payment found it (CONFIRMED, or ISSUED if it was paid straight from there), not
     * left PAID with nothing paid (#7016). Only the two roll-up-owned statuses are ever relinquished: a
     * document somebody voided or cancelled while partially paid stays voided when its allocation goes.
     * A parent that was already in {@code statusWhenPartial} when the sum first moved displaced
     * nothing, so at a zero sum its FULL status falls back to the partial one (#8312).
     *
     * <p>
     * Nor is every status taken over (#9883): a status the roll-up leaves alone - one of its
     * {@code statusKeeps}, or, with a {@code lifecycle:} on the parent, any status outside the
     * {@code statusDisplaces} its edges lead from into the roll-up's own - stays while the sum moves,
     * so a voided invoice is not partially paid again when one of its payments is deleted. A parent
     * without a status yet has nothing to keep.
     *
     * <p>
     * Either seed may be left out (#7941): the roll-up then owns only the band it names, and a sum in
     * the other band relinquishes the status exactly as a zero sum does - a fully depreciated asset
     * whose last depreciation is reversed goes back to the status it had, not left FULLY DEPRECIATED.
     * Splicing the missing seed in as an empty literal emitted Java that did not compile, which took
     * the whole client-Java batch down.
     *
     * <p>
     * The status is compared by its number and written as a literal of its key's type (#9897): with a
     * status entity keyed by {@code long} the property is a {@code Long}, which never
     * {@code Objects.equals} an {@code int} seed and cannot be assigned one.
     *
     * @param out the Java source being built
     * @param rollup the roll-up descriptor, naming at least one of the two seeds
     * @param statusField the parent status property
     */
    private static void appendStatus(StringBuilder out, Map<String, Object> rollup, String statusField) {
        String displacedField = str(rollup, "statusDisplacedField");
        String whenFull = strOrEmpty(rollup, "statusWhenFull");
        String whenPartial = strOrEmpty(rollup, "statusWhenPartial");
        StatusBand status = statusBand(rollup, statusField);
        String owned = status.owned();
        String band = status.kept()
                            .isEmpty() ? status.band() : status.band() + " && (" + owned + " || !(" + status.kept() + "))";
        out.append("                if (")
           .append(band)
           .append(") {\n");
        out.append("                    if (!(")
           .append(owned)
           .append(")) {\n");
        out.append("                        parent.")
           .append(displacedField)
           .append(" = parent.")
           .append(statusField)
           .append(";\n");
        out.append("                        derived.put(\"")
           .append(displacedField)
           .append("\", parent.")
           .append(displacedField)
           .append(");\n");
        out.append("                    }\n");
        out.append("                    parent.")
           .append(statusField)
           .append(" = ")
           .append(status.target())
           .append(";\n");
        out.append("                    derived.put(\"")
           .append(statusField)
           .append("\", parent.")
           .append(statusField)
           .append(");\n");
        out.append("                } else if (")
           .append(owned)
           .append(") {\n");
        out.append("                    if (parent.")
           .append(displacedField)
           .append(" == null) {\n");
        if (!whenFull.isEmpty() && !whenPartial.isEmpty()) {
            appendFullFallsBackToPartial(out, statusField, whenFull, statusLiteral(rollup, whenPartial));
        } else {
            appendNoDisplacedStatusWarning(out, rollup, statusField);
        }
        out.append("                    } else {\n");
        out.append("                        parent.")
           .append(statusField)
           .append(" = parent.")
           .append(displacedField)
           .append(";\n");
        out.append("                        parent.")
           .append(displacedField)
           .append(" = null;\n");
        out.append("                        derived.put(\"")
           .append(statusField)
           .append("\", parent.")
           .append(statusField)
           .append(");\n");
        out.append("                        derived.put(\"")
           .append(displacedField)
           .append("\", null);\n");
        out.append("                    }\n");
        out.append("                }\n");
    }

    /**
     * The Java conditions one status roll-up is decided by, shared by the recompute on a child's event
     * and the take-over on the parent's own move (#9896).
     *
     * @param owned the parent holds one of the roll-up's own statuses
     * @param band the sum puts the parent in the roll-up's band
     * @param target the status the band moves the parent to
     * @param kept the parent holds a status the roll-up leaves alone, or empty when it may take over
     *        any
     */
    private record StatusBand(String owned, String band, String target, String kept) {
    }

    private static StatusBand statusBand(Map<String, Object> rollup, String statusField) {
        String whenFull = strOrEmpty(rollup, "statusWhenFull");
        String whenPartial = strOrEmpty(rollup, "statusWhenPartial");
        String owned = ownedStatus(rollup, "parent", statusField);
        String band;
        String target;
        if (whenPartial.isEmpty()) {
            band = "sum.signum() > 0 && sum.compareTo(capacity) >= 0";
            target = statusLiteral(rollup, whenFull);
        } else if (whenFull.isEmpty()) {
            band = "sum.signum() > 0 && sum.compareTo(capacity) < 0";
            target = statusLiteral(rollup, whenPartial);
        } else {
            band = "sum.signum() > 0";
            target = "sum.compareTo(capacity) >= 0 ? " + statusLiteral(rollup, whenFull) + " : " + statusLiteral(rollup, whenPartial);
        }
        return new StatusBand(owned, band, target, keptStatus(rollup, statusField, whenFull, whenPartial));
    }

    /**
     * Whether the owner's status is one of the roll-up's own - its {@code statusWhenFull} /
     * {@code statusWhenPartial}.
     */
    private static String ownedStatus(Map<String, Object> rollup, String owner, String statusField) {
        return owner + "." + statusField + " != null && ("
                + Stream.of(strOrEmpty(rollup, "statusWhenFull"), strOrEmpty(rollup, "statusWhenPartial"))
                        .filter(seed -> !seed.isEmpty())
                        .map(seed -> statusIs(owner, statusField, seed))
                        .collect(Collectors.joining(" || "))
                + ")";
    }

    /**
     * Renders the take-over half of a status roll-up for the handler on the parent's
     * {@code "-statusMoved"} notice (#9896), whose {@code entity} is the parent row as it stood BEFORE
     * an authored move of its status and whose {@code written} holds the status(es) that move wrote. A
     * parent can hold money in a status the roll-up leaves alone - a {@code statusKeeps} entry, or a
     * status its lifecycle leads no edge from into the roll-up's own - and an authored move of the
     * parent out of it changes no child, so no child event recomputes it. Here the parent, moved out of
     * such a status into one the roll-up may displace, is moved into the band its money puts it in, the
     * status it now holds recorded as displaced, exactly as the first payment would have done.
     *
     * <p>
     * Only that move is made, and only for a parent that LEFT a status the roll-up was kept from and
     * still holds what the move wrote: a move out of one of the roll-up's own statuses (a paid invoice
     * shipped) is the author's and stays - under a lifecycle the kept test alone reads the roll-up's
     * own statuses as kept, so they are ruled out first -, a notice handled late or twice never undoes
     * a later move, a parent already in one of the roll-up's statuses is left as it is (so the write
     * settles after one step), and money leaving is a child event, handled by the recompute there.
     *
     * @param rollup the roll-up descriptor, a capacity sum with a status and at least one seed
     * @param totals the variable holding the totals of the rows the roll-up's filter selects
     * @return the Java source of the take-over block
     */
    static String renderStatusTakeOver(Map<String, Object> rollup, String totals) {
        String statusField = str(rollup, "statusField");
        String displacedField = str(rollup, "statusDisplacedField");
        String capacityField = str(rollup, "capacityField");
        StatusBand status = statusBand(rollup, statusField);
        String keptBefore =
                keptStatus(rollup, "entity", statusField, strOrEmpty(rollup, "statusWhenFull"), strOrEmpty(rollup, "statusWhenPartial"));
        if (keptBefore.isEmpty()) {
            // A roll-up that keeps nothing never leaves money in a status it did not take over.
            return "";
        }
        StringBuilder out = new StringBuilder(512);
        out.append("        {\n");
        out.append("            java.math.BigDecimal sum = ")
           .append(totals)
           .append(".sum(\"")
           .append(str(rollup, "sumField"))
           .append("\");\n");
        out.append("            java.math.BigDecimal capacity = parent.")
           .append(capacityField)
           .append(" == null ? java.math.BigDecimal.ZERO : ")
           .append(decimal(rollup, "capacityFieldType", "parent." + capacityField))
           .append(";\n");
        out.append("            if (parent.")
           .append(statusField)
           .append(" != null && java.util.Objects.equals(written(written, \"")
           .append(statusField)
           .append("\"), parent.")
           .append(statusField)
           .append(".longValue()) && !(")
           .append(ownedStatus(rollup, "entity", statusField))
           .append(") && ")
           .append(keptBefore)
           .append(" && ")
           .append(status.band())
           .append(" && !(")
           .append(status.owned())
           .append(") && !(")
           .append(status.kept())
           .append(")) {\n");
        out.append("                parent.")
           .append(displacedField)
           .append(" = parent.")
           .append(statusField)
           .append(";\n");
        out.append("                derived.put(\"")
           .append(displacedField)
           .append("\", parent.")
           .append(displacedField)
           .append(");\n");
        out.append("                parent.")
           .append(statusField)
           .append(" = ")
           .append(status.target())
           .append(";\n");
        out.append("                derived.put(\"")
           .append(statusField)
           .append("\", parent.")
           .append(statusField)
           .append(");\n");
        out.append("                changed = true;\n");
        out.append("            }\n");
        out.append("        }\n");
        return out.toString();
    }

    /**
     * The condition under which the parent's current status is one the roll-up leaves alone, or
     * {@code ""} when the roll-up may take over any status: a {@code statusKeeps} entry, or - when the
     * parent's lifecycle decides - a status no declared edge leads from into the status this sum moves
     * it to. A status is compared by its number, so a {@code long} key compares as an {@code int} one.
     *
     * @param rollup the roll-up descriptor
     * @param statusField the parent status property
     * @param whenFull the full-band seed id, or empty
     * @param whenPartial the partial-band seed id, or empty
     * @return the Java condition, or empty
     */
    private static String keptStatus(Map<String, Object> rollup, String statusField, String whenFull, String whenPartial) {
        return keptStatus(rollup, "parent", statusField, whenFull, whenPartial);
    }

    private static String keptStatus(Map<String, Object> rollup, String owner, String statusField, String whenFull, String whenPartial) {
        List<String> terms = new ArrayList<>();
        for (String kept : seeds(rollup, "statusKeeps")) {
            terms.add(statusIs(owner, statusField, kept));
        }
        if ("true".equals(String.valueOf(rollup.get("statusFollowsLifecycle")))) {
            String intoFull = anyStatus(owner, statusField, seeds(rollup, "statusDisplacesFull"));
            String intoPartial = anyStatus(owner, statusField, seeds(rollup, "statusDisplacesPartial"));
            String displaceable;
            if (whenPartial.isEmpty()) {
                displaceable = intoFull;
            } else if (whenFull.isEmpty()) {
                displaceable = intoPartial;
            } else {
                displaceable = "(sum.compareTo(capacity) >= 0 ? " + intoFull + " : " + intoPartial + ")";
            }
            terms.add("!" + displaceable);
        }
        if (terms.isEmpty()) {
            return "";
        }
        return owner + "." + statusField + " != null && (" + String.join(" || ", terms) + ")";
    }

    /** Whether the parent's status is one of the seeds - {@code false} for none. */
    private static String anyStatus(String owner, String statusField, List<String> seeds) {
        if (seeds.isEmpty()) {
            return "false";
        }
        return "(" + seeds.stream()
                          .map(seed -> statusIs(owner, statusField, seed))
                          .collect(Collectors.joining(" || "))
                + ")";
    }

    private static String statusIs(String statusField, String seed) {
        return statusIs("parent", statusField, seed);
    }

    private static String statusIs(String owner, String statusField, String seed) {
        return owner + "." + statusField + ".longValue() == " + seed + "L";
    }

    /**
     * A seed id as a literal the status property takes (#9897): a {@code long} one for a status entity
     * keyed by {@code long}, whose foreign key is a {@code Long} an {@code int} cannot be assigned to.
     */
    private static String statusLiteral(Map<String, Object> rollup, String seed) {
        return "long".equals(str(rollup, "statusKeyType")) ? seed + "L" : seed;
    }

    /** The seed ids a descriptor key lists, or none. */
    private static List<String> seeds(Map<String, Object> rollup, String key) {
        List<String> seeds = new ArrayList<>();
        if (rollup.get(key) instanceof List<?> list) {
            for (Object seed : list) {
                if (seed != null && !seed.toString()
                                         .isBlank()) {
                    seeds.add(seed.toString()
                                  .trim());
                }
            }
        }
        return seeds;
    }

    /**
     * A zero sum with no displaced status recorded means the parent was already in
     * {@code statusWhenPartial} when the roll-up first summed something - the roll-up's own "not full"
     * status, so taking it over displaced nothing (#8312). A FULL status must not outlive the sum that
     * produced it, so it falls back to that partial status; a parent resting in the partial status at a
     * zero sum is left alone.
     *
     * @param out the Java source being built
     * @param statusField the parent status property
     * @param whenFull the full-band seed id
     * @param partialLiteral the partial-band seed, as the literal the status property takes
     */
    private static void appendFullFallsBackToPartial(StringBuilder out, String statusField, String whenFull, String partialLiteral) {
        out.append("                        if (parent.")
           .append(statusField)
           .append(" != null && ")
           .append(statusIs(statusField, whenFull))
           .append(") {\n");
        out.append("                            parent.")
           .append(statusField)
           .append(" = ")
           .append(partialLiteral)
           .append(";\n");
        out.append("                            derived.put(\"")
           .append(statusField)
           .append("\", parent.")
           .append(statusField)
           .append(");\n");
        out.append("                        }\n");
    }

    /**
     * A single-seed roll-up that holds its status outside its band without a displaced status has no
     * status of its own to fall back to, so it reports the state rather than guessing one.
     *
     * @param out the Java source being built
     * @param rollup the roll-up descriptor
     * @param statusField the parent status property
     */
    private static void appendNoDisplacedStatusWarning(StringBuilder out, Map<String, Object> rollup, String statusField) {
        out.append(
                "                        LOG.warn(\"Roll-up: [{}] holds the roll-up-owned status [{}] with nothing summed, but records no"
                        + " displaced status to restore - left as it is\", entity.")
           .append(str(rollup, "fkProperty"))
           .append(", parent.")
           .append(statusField)
           .append(");\n");
    }

    /**
     * Counts the child rows into the parent.
     *
     * @param countField the parent field to write
     * @param totals the variable holding the totals of the child rows
     * @return the Java source
     */
    private static String renderCount(String countField, String totals) {
        StringBuilder out = new StringBuilder(256);
        out.append("        {\n");
        out.append("            int count = (int) ")
           .append(totals)
           .append(".count();\n");
        out.append("            if (parent.")
           .append(countField)
           .append(" == null || parent.")
           .append(countField)
           .append(".intValue() != count) {\n");
        out.append("                parent.")
           .append(countField)
           .append(" = count;\n");
        out.append("                derived.put(\"")
           .append(countField)
           .append("\", parent.")
           .append(countField)
           .append(");\n");
        out.append("                changed = true;\n");
        out.append("            }\n");
        out.append("        }\n");
        return out.toString();
    }

    /**
     * A numeric column read as the {@code BigDecimal} a roll-up computes in (#7944): an integral one
     * ({@code Integer} / {@code Long}, named by the descriptor's type key) is converted, any other is
     * already one and is read as it is.
     *
     * @param rollup the roll-up descriptor
     * @param typeKey the descriptor key naming the column's integral Java class, if it has one
     * @param expression the non-null column expression
     * @return the Java expression of the decimal value
     */
    private static String decimal(Map<String, Object> rollup, String typeKey, String expression) {
        return strOrEmpty(rollup, typeKey).isEmpty() ? expression : "java.math.BigDecimal.valueOf(" + expression + ")";
    }

    /**
     * A computed decimal narrowed to the column it is written into (#7944) - {@code intValue()} for an
     * {@code Integer} column, {@code longValue()} for a {@code Long} one, as the generated repository
     * narrows a calculated field; unchanged for a decimal column (an empty type).
     *
     * @param javaClass the column's integral Java class, or empty
     * @param expression the decimal expression
     * @return the Java expression of the value to write
     */
    private static String narrow(String javaClass, String expression) {
        return switch (javaClass) {
            case "Integer" -> expression + ".intValue()";
            case "Long" -> expression + ".longValue()";
            default -> expression;
        };
    }

    /**
     * Reads a key as a string, never null, so it can be switched on.
     *
     * @param map the node
     * @param key the key
     * @return the value, or the empty string
     */
    private static String strOrEmpty(Map<String, Object> map, String key) {
        String value = str(map, key);
        return value == null ? "" : value;
    }

}
