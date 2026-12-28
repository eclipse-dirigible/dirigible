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
            if (!statusGroup(rollup).isEmpty()) {
                // Decided with the other roll-ups on the relation, once the handler has every sum (#9978).
                out.append("                ")
                   .append(sumMovedVariable(rollup))
                   .append(" = true;\n");
            } else if (!statusField.isEmpty()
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
        return new StatusBand(owned, band, target, keptStatus(rollup, "parent." + statusField, whenFull, whenPartial));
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
                keptStatus(rollup, "entity." + statusField, strOrEmpty(rollup, "statusWhenFull"), strOrEmpty(rollup, "statusWhenPartial"));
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
     * The condition under which the status judged is one the roll-up leaves alone, or {@code ""} when
     * the roll-up may take over any status: a {@code statusKeeps} entry, or - when the parent's
     * lifecycle decides - a status no declared edge leads from into the status this sum moves it to. A
     * status is compared by its number, so a {@code long} key compares as an {@code int} one.
     *
     * @param rollup the roll-up descriptor
     * @param subject the Java expression of the status judged: a status property, or a {@code Long}
     * @param whenFull the full-band seed id, or empty
     * @param whenPartial the partial-band seed id, or empty
     * @return the Java condition, or empty
     */
    private static String keptStatus(Map<String, Object> rollup, String subject, String whenFull, String whenPartial) {
        List<String> terms = new ArrayList<>();
        for (String kept : seeds(rollup, "statusKeeps")) {
            terms.add(isStatus(subject, kept));
        }
        if ("true".equals(String.valueOf(rollup.get("statusFollowsLifecycle")))) {
            String intoFull = anyStatus(subject, seeds(rollup, "statusDisplacesFull"));
            String intoPartial = anyStatus(subject, seeds(rollup, "statusDisplacesPartial"));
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
        return subject + " != null && (" + String.join(" || ", terms) + ")";
    }

    /** Whether the status is one of the seeds - {@code false} for none. */
    private static String anyStatus(String subject, List<String> seeds) {
        if (seeds.isEmpty()) {
            return "false";
        }
        return "(" + seeds.stream()
                          .map(seed -> isStatus(subject, seed))
                          .collect(Collectors.joining(" || "))
                + ")";
    }

    private static String statusIs(String statusField, String seed) {
        return statusIs("parent", statusField, seed);
    }

    private static String statusIs(String owner, String statusField, String seed) {
        return isStatus(owner + "." + statusField, seed);
    }

    private static String isStatus(String subject, String seed) {
        return subject + ".longValue() == " + seed + "L";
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
     * The roll-ups that decide the parent's status together with this one (#9978): every status roll-up
     * on its status relation, in declaration order, when there are two or more; empty otherwise.
     *
     * @param rollup the roll-up descriptor
     * @return the member summaries
     */
    static List<Map<String, Object>> statusGroup(Map<String, Object> rollup) {
        List<Map<String, Object>> members = new ArrayList<>();
        if (rollup.get("statusGroup") instanceof List<?> list) {
            for (Object member : list) {
                if (member instanceof Map<?, ?> map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> summary = (Map<String, Object>) map;
                    members.add(summary);
                }
            }
        }
        return members;
    }

    /**
     * The flag a handler raises when the sum of a roll-up of the status relation moved, so the status
     * is decided again - and only then, as a lone roll-up moves it only when its sum moves.
     *
     * @param rollup a roll-up descriptor carrying {@code statusGroup}
     * @return the Java variable name
     */
    private static String sumMovedVariable(Map<String, Object> rollup) {
        return "sumMoved" + str(rollup, "statusField");
    }

    /**
     * Declares the flag of {@link #sumMovedVariable}, ahead of the handler's aggregate blocks.
     *
     * @param rollup a roll-up descriptor carrying {@code statusGroup}
     * @return the Java source of the declaration
     */
    static String renderStatusGroupFlag(Map<String, Object> rollup) {
        return "        boolean " + sumMovedVariable(rollup) + " = false;\n";
    }

    /**
     * Decides the status of a parent two or more roll-ups move (#9978), from the parent row alone:
     * every roll-up's stored sum against its capacity, and the authored status they displaced. One
     * displaced column serves the relation, so roll-ups that each moved the status on their own took
     * each other's status over and recorded it as the one to restore - payments' Paid replaced by
     * credit notes' Partially credited and back, the status whichever handler ran last. Decided from
     * the row, the status is the same whatever order the events came in:
     *
     * <ul>
     * <li>every roll-up whose sum is in its band and which does not leave the authored status alone
     * ({@code statusKeeps}, or its lifecycle) proposes its status; a full band goes before a partial
     * one, and among equals the roll-up declared first;</li>
     * <li>the status the first proposal displaces is the authored one, recorded once; while a roll-up's
     * status is held, the displaced column is the authored status, so the lifecycle and the kept
     * statuses are judged on it;</li>
     * <li>when no roll-up proposes, the authored status comes back - so when one roll-up hands the
     * status back, another with money takes the parent over in the same recompute;</li>
     * <li>a displaced column holding one of the roll-ups' own statuses - written before #9978, when
     * they took each other's statuses over - is not an authored status, so it is cleared, never
     * restored (#9985); with nothing displaced, a full status falls back to its roll-up's partial one
     * as a lone roll-up's does (#8312).</li>
     * </ul>
     *
     * <p>
     * Two roll-ups may share a seed: the shared status stays while either sum puts the parent there.
     * The handler holds the parent's row lock (#9893), so two roll-ups' events for one parent decide in
     * turn, the second on the first's sum.
     *
     * @param rollup the descriptor of a roll-up of the handler that carries {@code statusGroup}
     * @return the Java source of the decision, run when a sum of the handler moved
     */
    static String renderStatusGroup(Map<String, Object> rollup) {
        List<Map<String, Object>> members = statusGroup(rollup);
        String statusField = str(rollup, "statusField");
        String displacedField = str(rollup, "statusDisplacedField");
        StringBuilder out = new StringBuilder(2048);
        out.append("        if (")
           .append(sumMovedVariable(rollup))
           .append(") {\n");
        out.append("            // ")
           .append(statusField)
           .append(" is decided by the roll-ups ")
           .append(memberNames(members))
           .append(" together (#9978).\n");
        appendStatusNow(out, members, statusField);
        String seedsOf = anyStatus("statusDisplaced", groupSeeds(members));
        out.append("            Long statusDisplaced = parent.")
           .append(displacedField)
           .append(" == null ? null : parent.")
           .append(displacedField)
           .append(".longValue();\n");
        out.append("            if (statusDisplaced != null && ")
           .append(seedsOf)
           .append(") {\n");
        out.append("                // A roll-up's own status is not the authored one (#9985): written before #9978, when the\n");
        out.append("                // roll-ups took each other's statuses over. Cleared, never restored.\n");
        out.append(
                "                LOG.warn(\"Roll-up: [{}] recorded the roll-up-owned status [{}] as the status to restore - cleared\", entity.")
           .append(str(rollup, "fkProperty"))
           .append(", statusDisplaced);\n");
        appendWrite(out, displacedField, "null", "                ");
        out.append("                statusDisplaced = null;\n");
        out.append("            }\n");
        out.append("            Long statusBase = statusHeld ? statusDisplaced : statusNow;\n");
        appendProposals(out, members, "statusBase", "");
        out.append("            if (statusTarget != null) {\n");
        out.append("                if (!statusHeld) {\n");
        appendWrite(out, displacedField, "parent." + statusField, "                    ");
        out.append("                }\n");
        out.append("                if (!statusTarget.equals(statusNow)) {\n");
        appendWrite(out, statusField, statusTargetLiteral(rollup), "                    ");
        out.append("                }\n");
        out.append("            } else if (statusHeld) {\n");
        out.append("                if (statusDisplaced != null) {\n");
        appendWrite(out, statusField, "parent." + displacedField, "                    ");
        appendWrite(out, displacedField, "null", "                    ");
        out.append("                } else {\n");
        appendGroupFallback(out, rollup, members, statusField);
        out.append("                }\n");
        out.append("            }\n");
        out.append("        }\n");
        return out.toString();
    }

    /**
     * The take-over of {@link #renderStatusTakeOver} for a parent two or more roll-ups move: on the
     * parent's authored move out of a status one of them leaves alone, into a status none of them sets,
     * the parent takes the status {@link #renderStatusGroup} decides - only while it still holds what
     * the move wrote, and never after a move out of one of the roll-ups' own statuses, which is the
     * author's.
     *
     * @param rollup the descriptor of a roll-up of the handler that carries {@code statusGroup}
     * @return the Java source of the take-over
     */
    static String renderStatusGroupTakeOver(Map<String, Object> rollup) {
        List<Map<String, Object>> members = statusGroup(rollup);
        String statusField = str(rollup, "statusField");
        String displacedField = str(rollup, "statusDisplacedField");
        StringBuilder out = new StringBuilder(2048);
        out.append("        {\n");
        out.append("            // ")
           .append(statusField)
           .append(" is decided by the roll-ups ")
           .append(memberNames(members))
           .append(" together (#9978).\n");
        appendStatusNow(out, members, statusField);
        out.append("            if (statusNow != null && !statusHeld && statusNow.equals(written(written, \"")
           .append(statusField)
           .append("\")) && !(entity.")
           .append(statusField)
           .append(" != null && ")
           .append(anyStatus("entity." + statusField, groupSeeds(members)))
           .append(")) {\n");
        out.append("                Long statusBase = statusNow;\n");
        out.append("                boolean keptBefore = false;\n");
        appendProposals(out, members, "statusBase", "entity." + statusField);
        out.append("                if (keptBefore && statusTarget != null) {\n");
        appendWrite(out, displacedField, "parent." + statusField, "                    ");
        appendWrite(out, statusField, statusTargetLiteral(rollup), "                    ");
        out.append("                }\n");
        out.append("            }\n");
        out.append("        }\n");
        return out.toString();
    }

    /**
     * Declares the status the parent holds, as a number, and whether it is one of the roll-ups' own.
     */
    private static void appendStatusNow(StringBuilder out, List<Map<String, Object>> members, String statusField) {
        out.append("            Long statusNow = parent.")
           .append(statusField)
           .append(" == null ? null : parent.")
           .append(statusField)
           .append(".longValue();\n");
        out.append("            boolean statusHeld = statusNow != null && ")
           .append(anyStatus("statusNow", groupSeeds(members)))
           .append(";\n");
    }

    /**
     * Declares {@code statusTarget}: the status the roll-ups' sums propose against the base, a full
     * band before a partial one, then the roll-up declared first. With a {@code before} subject, also
     * raises {@code keptBefore} when a roll-up left that status alone.
     *
     * @param out the Java source being built
     * @param members the roll-ups, in declaration order
     * @param base the variable holding the authored status the proposals are judged against
     * @param before the status the parent held before an authored move, or empty
     */
    private static void appendProposals(StringBuilder out, List<Map<String, Object>> members, String base, String before) {
        String indent = before.isEmpty() ? "            " : "                ";
        out.append(indent)
           .append("Long statusTarget = null;\n");
        out.append(indent)
           .append("int statusRank = 0;\n");
        for (Map<String, Object> member : members) {
            String whenFull = strOrEmpty(member, "statusWhenFull");
            String whenPartial = strOrEmpty(member, "statusWhenPartial");
            String capacityField = str(member, "capacityField");
            String countField = str(member, "countField");
            out.append(indent)
               .append("{\n");
            out.append(indent)
               .append("    // ")
               .append(str(member, "name"))
               .append("\n");
            out.append(indent)
               .append("    java.math.BigDecimal sum = parent.")
               .append(countField)
               .append(" == null ? java.math.BigDecimal.ZERO : ")
               .append(decimal(member, "countFieldType", "parent." + countField))
               .append(";\n");
            out.append(indent)
               .append("    java.math.BigDecimal capacity = parent.")
               .append(capacityField)
               .append(" == null ? java.math.BigDecimal.ZERO : ")
               .append(decimal(member, "capacityFieldType", "parent." + capacityField))
               .append(";\n");
            if (!before.isEmpty()) {
                String keptBefore = keptStatus(member, before, whenFull, whenPartial);
                if (!keptBefore.isEmpty()) {
                    out.append(indent)
                       .append("    if (")
                       .append(keptBefore)
                       .append(") {\n");
                    out.append(indent)
                       .append("        keptBefore = true;\n");
                    out.append(indent)
                       .append("    }\n");
                }
            }
            // A member already holding one of its own statuses moves between them freely, as a lone
            // roll-up does: its lifecycle edge from the partial status into the full one starts at a
            // status of its own, never at the authored one.
            String kept = keptStatus(member, base, whenFull, whenPartial);
            String free = kept.isEmpty() ? ""
                    : " && (statusNow != null && " + anyStatus("statusNow", groupSeeds(List.of(member))) + " || !(" + kept + "))";
            if (!whenFull.isEmpty() && !whenPartial.isEmpty()) {
                out.append(indent)
                   .append("    if (sum.signum() > 0")
                   .append(free)
                   .append(") {\n");
                out.append(indent)
                   .append("        if (sum.compareTo(capacity) >= 0) {\n");
                appendPropose(out, indent + "            ", whenFull, 2);
                out.append(indent)
                   .append("        } else {\n");
                appendPropose(out, indent + "            ", whenPartial, 1);
                out.append(indent)
                   .append("        }\n");
                out.append(indent)
                   .append("    }\n");
            } else if (!whenFull.isEmpty()) {
                out.append(indent)
                   .append("    if (sum.signum() > 0 && sum.compareTo(capacity) >= 0")
                   .append(free)
                   .append(") {\n");
                appendPropose(out, indent + "        ", whenFull, 2);
                out.append(indent)
                   .append("    }\n");
            } else {
                out.append(indent)
                   .append("    if (sum.signum() > 0 && sum.compareTo(capacity) < 0")
                   .append(free)
                   .append(") {\n");
                appendPropose(out, indent + "        ", whenPartial, 1);
                out.append(indent)
                   .append("    }\n");
            }
            out.append(indent)
               .append("}\n");
        }
    }

    /** Proposes the seed at the rank unless an earlier roll-up proposed at that rank or higher. */
    private static void appendPropose(StringBuilder out, String indent, String seed, int rank) {
        out.append(indent)
           .append("if (statusRank < ")
           .append(rank)
           .append(") {\n");
        out.append(indent)
           .append("    statusTarget = ")
           .append(seed)
           .append("L;\n");
        out.append(indent)
           .append("    statusRank = ")
           .append(rank)
           .append(";\n");
        out.append(indent)
           .append("}\n");
    }

    /**
     * Nothing displaced to restore at a zero sum: a full status falls back to the partial one of the
     * first roll-up whose full status it is (#8312); a partial status of a roll-up with both seeds
     * stays; any other is reported rather than guessed.
     */
    private static void appendGroupFallback(StringBuilder out, Map<String, Object> rollup, List<Map<String, Object>> members,
            String statusField) {
        String indent = "                    ";
        Set<String> fulls = new LinkedHashSet<>();
        Set<String> partials = new LinkedHashSet<>();
        String opening = "";
        for (Map<String, Object> member : members) {
            String whenFull = strOrEmpty(member, "statusWhenFull");
            String whenPartial = strOrEmpty(member, "statusWhenPartial");
            if (whenFull.isEmpty() || whenPartial.isEmpty()) {
                continue;
            }
            partials.add(whenPartial);
            if (fulls.add(whenFull)) {
                out.append(opening.isEmpty() ? indent : opening)
                   .append("if (")
                   .append(isStatus("statusNow", whenFull))
                   .append(") {\n");
                appendWrite(out, statusField, statusLiteral(rollup, whenPartial), indent + "    ");
                opening = indent + "} else ";
            }
        }
        partials.removeAll(fulls);
        String warned = partials.isEmpty() ? "" : "if (!" + anyStatus("statusNow", new ArrayList<>(partials)) + ") ";
        if (opening.isEmpty() && warned.isEmpty()) {
            out.append(indent)
               .append(noDisplacedStatusWarning(rollup, statusField));
            return;
        }
        out.append(opening.isEmpty() ? indent : opening)
           .append(warned)
           .append("{\n");
        out.append(indent)
           .append("    ")
           .append(noDisplacedStatusWarning(rollup, statusField));
        out.append(indent)
           .append("}\n");
    }

    private static String noDisplacedStatusWarning(Map<String, Object> rollup, String statusField) {
        return "LOG.warn(\"Roll-up: [{}] holds the roll-up-owned status [{}] with nothing summed, but records no"
                + " displaced status to restore - left as it is\", entity." + str(rollup, "fkProperty") + ", parent." + statusField
                + ");\n";
    }

    /** Writes a parent property, as one derived column, and marks the parent changed. */
    private static void appendWrite(StringBuilder out, String property, String value, String indent) {
        out.append(indent)
           .append("parent.")
           .append(property)
           .append(" = ")
           .append(value)
           .append(";\n");
        out.append(indent)
           .append("derived.put(\"")
           .append(property)
           .append("\", parent.")
           .append(property)
           .append(");\n");
        out.append(indent)
           .append("changed = true;\n");
    }

    /** The proposed status as the value the status property takes (#9897). */
    private static String statusTargetLiteral(Map<String, Object> rollup) {
        return "long".equals(str(rollup, "statusKeyType")) ? "statusTarget" : "statusTarget.intValue()";
    }

    /** Every seed of the roll-ups, in declaration order, without duplicates. */
    private static List<String> groupSeeds(List<Map<String, Object>> members) {
        Set<String> seeds = new LinkedHashSet<>();
        for (Map<String, Object> member : members) {
            for (String key : List.of("statusWhenFull", "statusWhenPartial")) {
                String seed = strOrEmpty(member, key);
                if (!seed.isEmpty()) {
                    seeds.add(seed);
                }
            }
        }
        return new ArrayList<>(seeds);
    }

    private static String memberNames(List<Map<String, Object>> members) {
        return members.stream()
                      .map(member -> str(member, "name"))
                      .collect(Collectors.joining(", ", "[", "]"));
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
