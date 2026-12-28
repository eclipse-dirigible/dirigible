/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.LifecycleEdgeIntent;
import org.eclipse.dirigible.components.intent.model.RelationIntent;
import org.eclipse.dirigible.components.intent.model.RollupIntent;
import org.eclipse.dirigible.components.intent.model.TransitionIntent;

/**
 * Which parent statuses a roll-up's {@code status:} may move away from (dirigible #9883). A
 * positive sum used to take the status over from whatever the parent stood in, so a voided invoice
 * came back as partially paid when one of its payments was deleted. The roll-up now leaves alone
 * every status its author did not let it move from: the {@code statusKeeps:} it lists, and - when
 * the parent declares a {@code lifecycle:} over the same status with an edge into one of the
 * roll-up's own - every move into {@code statusWhenFull} / {@code statusWhenPartial} that no edge
 * declares.
 */
public final class RollupStatusSupport {

    private RollupStatusSupport() {}

    /**
     * Whether the parent's lifecycle decides where the roll-up may move from: it is over the roll-up's
     * status and declares at least one edge from another status into the roll-up's own. A lifecycle
     * without such an edge does not model the roll-up, whose writes it does not refuse either (#8750).
     *
     * @param parent the roll-up's local parent, or {@code null} when it belongs to another model
     * @param rollup the roll-up
     * @return whether the lifecycle restricts the roll-up
     */
    public static boolean followsLifecycle(EntityIntent parent, RollupIntent rollup) {
        return !displaceableInto(parent, rollup, rollup.getStatusWhenFull()).isEmpty()
                || !displaceableInto(parent, rollup, rollup.getStatusWhenPartial()).isEmpty();
    }

    /**
     * Whether the roll-up leaves any status alone - a {@code statusKeeps} entry, a lifecycle that
     * restricts it, or a status another roll-up on the same status relation sets (#9978). Only then can
     * its parent hold money in a status it does not take over, and only then is the parent's move out
     * of such a status a moment for the roll-up to take it over (#9896).
     *
     * @param parent the roll-up's local parent, or {@code null} when it belongs to another model
     * @param rollup the roll-up
     * @param othersStatuses the statuses the other roll-ups on its status relation set
     *        ({@link #othersStatuses})
     * @return whether some status is kept from the roll-up
     */
    public static boolean keepsAStatus(EntityIntent parent, RollupIntent rollup, List<Integer> othersStatuses) {
        return !rollup.getStatusKeeps()
                      .isEmpty()
                || followsLifecycle(parent, rollup) || !othersStatuses.isEmpty();
    }

    /**
     * The statuses the OTHER status roll-ups on the same status relation of the same local parent set -
     * their {@code statusWhenFull} / {@code statusWhenPartial} - which this roll-up leaves alone
     * (#9978). The parent has one displaced-status column per relation, so two roll-ups that each took
     * the other's status over would each record it as displaced, and the status would be whichever
     * handler ran last: payments' Paid replaced by credit notes' Partially credited, and back. Kept
     * from each other, the roll-up that holds the status keeps it, and the displaced status stays the
     * one it displaced. A seed both set is refused by the parser, since neither could leave it alone.
     *
     * @param model the whole intent
     * @param byName the model's entities, by name
     * @param rollup the roll-up
     * @return the statuses, in declaration order, the roll-up's own excluded; empty for a roll-up that
     *         moves no status of a local parent
     */
    public static List<Integer> othersStatuses(IntentModel model, Map<String, EntityIntent> byName, RollupIntent rollup) {
        if (!movesAStatus(rollup)) {
            return List.of();
        }
        String parent = statusParent(rollup, byName);
        if (parent == null) {
            return List.of();
        }
        Set<Integer> own = owned(rollup);
        Set<Integer> others = new LinkedHashSet<>();
        for (RollupIntent other : model.getRollups()) {
            if (other != rollup && onTheSameStatus(rollup, parent, other, byName)) {
                for (Integer status : owned(other)) {
                    if (!own.contains(status)) {
                        others.add(status);
                    }
                }
            }
        }
        return new ArrayList<>(others);
    }

    /**
     * Whether the other roll-up moves the same status relation of the same local parent as the roll-up
     * does.
     *
     * @param rollup a roll-up that moves a status
     * @param parent its local parent
     * @param other the other roll-up
     * @param byName the model's entities, by name
     * @return whether both move one status
     */
    public static boolean onTheSameStatus(RollupIntent rollup, String parent, RollupIntent other, Map<String, EntityIntent> byName) {
        return movesAStatus(other) && IntentNaming.pascalCase(other.getStatus())
                                                  .equals(IntentNaming.pascalCase(rollup.getStatus()))
                && parent.equals(statusParent(other, byName));
    }

    /**
     * The local parent whose status the roll-up moves: the {@code parent:} of a cross-model child, the
     * target of a local {@code via} otherwise.
     *
     * @param rollup the roll-up
     * @param byName the model's entities, by name
     * @return the parent entity name, or {@code null} for a cross-model or unknown parent
     */
    public static String statusParent(RollupIntent rollup, Map<String, EntityIntent> byName) {
        String parent;
        if (rollup.isCrossModelChild()) {
            parent = rollup.getParent();
        } else {
            EntityIntent child = byName.get(rollup.getEntity());
            RelationIntent via = child == null || rollup.getVia() == null ? null
                    : child.getRelations()
                           .stream()
                           .filter(relation -> ("manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind()))
                                   && rollup.getVia()
                                            .equals(relation.getName()))
                           .findFirst()
                           .orElse(null);
            parent = via == null || via.getModel() != null && !via.getModel()
                                                                  .isBlank() ? null : via.getTo();
        }
        return parent != null && byName.containsKey(parent) ? parent : null;
    }

    /** A capacity sum that moves a status through at least one seed of its own. */
    private static boolean movesAStatus(RollupIntent rollup) {
        return "sum".equals(rollup.getOp()) && rollup.getCapacity() != null && !rollup.getCapacity()
                                                                                      .isBlank()
                && rollup.getStatus() != null && !rollup.getStatus()
                                                        .isBlank()
                && !owned(rollup).isEmpty();
    }

    /**
     * The statuses a declared lifecycle edge leads from into the given roll-up status, the roll-up's
     * own excluded. Empty without a lifecycle over the roll-up's status, or for a {@code null} target.
     *
     * @param parent the roll-up's local parent, or {@code null}
     * @param rollup the roll-up
     * @param target {@code statusWhenFull} or {@code statusWhenPartial}
     * @return the statuses, in declaration order
     */
    public static List<Integer> displaceableInto(EntityIntent parent, RollupIntent rollup, Integer target) {
        if (target == null || parent == null || parent.getLifecycle() == null || !movesTheLifecycleStatus(parent, rollup)) {
            return List.of();
        }
        Set<Integer> owned = owned(rollup);
        Set<Integer> sources = new LinkedHashSet<>();
        for (LifecycleEdgeIntent edge : parent.getLifecycle()
                                              .getEdges()) {
            if (edge.getFrom() != null && !owned.contains(edge.getFrom()) && edge.getTo()
                                                                                 .contains(target)) {
                sources.add(edge.getFrom());
            }
        }
        return new ArrayList<>(sources);
    }

    /**
     * Whether the roll-up never moves the parent out of the given status, into either of its own: a
     * {@code statusKeeps} entry, or, under a lifecycle, a status no edge leads from into the roll-up's
     * statuses. A workflow step writing such a status writes the status itself, not the status the
     * roll-up restores. A status another roll-up on the relation sets ({@link #othersStatuses}) is not
     * counted here: its callers ask whether EVERY roll-up on the relation leaves a status alone, and
     * the roll-up that sets it never does.
     *
     * @param parent the roll-up's local parent, or {@code null}
     * @param rollup the roll-up
     * @param status the status written
     * @return whether the roll-up leaves the status alone
     */
    public static boolean leavesAlone(EntityIntent parent, RollupIntent rollup, Integer status) {
        if (status == null || owned(rollup).contains(status)) {
            return false;
        }
        return rollup.getStatusKeeps()
                     .contains(status)
                || followsLifecycle(parent, rollup) && !displaceableInto(parent, rollup, rollup.getStatusWhenFull()).contains(status)
                        && !displaceableInto(parent, rollup, rollup.getStatusWhenPartial()).contains(status);
    }

    /**
     * What to tell the author about the statuses the roll-up will take over or leave alone. Under a
     * lifecycle: one advisory naming where the roll-up still moves from, since an edge declared for a
     * transition is enough to restrict it. Otherwise: one advisory per transition into a status no
     * transition leaves - a void, a cancel - that the roll-up would take over as soon as a sum it
     * counts changes, unless {@code statusKeeps} lists it.
     *
     * @param model the whole intent
     * @param parent the roll-up's local parent, or {@code null} when it belongs to another model
     * @param rollup the roll-up
     * @return the advisories, in declaration order
     */
    public static List<String> advisories(IntentModel model, EntityIntent parent, RollupIntent rollup) {
        if (parent == null || !movesTheLifecycleStatus(parent, rollup)) {
            return List.of();
        }
        List<String> advisories = new ArrayList<>();
        if (followsLifecycle(parent, rollup)) {
            advisories.add("rollup [" + rollup.getName() + "] follows the lifecycle of [" + parent.getName()
                    + "]: it moves the status into " + rollup.getStatusWhenFull() + " only from "
                    + displaceableInto(parent, rollup, rollup.getStatusWhenFull()) + " and into " + rollup.getStatusWhenPartial()
                    + " only from " + displaceableInto(parent, rollup, rollup.getStatusWhenPartial())
                    + "; every other status stays while its sum moves");
            return advisories;
        }
        Set<Integer> owned = owned(rollup);
        // A status another roll-up on the relation sets is left alone already (#9978).
        owned.addAll(othersStatuses(model, IntentEntities.byName(model), rollup));
        Set<Integer> left = new LinkedHashSet<>();
        for (TransitionIntent transition : model.getTransitions()) {
            if (parent.getName()
                      .equals(transition.getForEntity())
                    && transition.getFrom() != null) {
                left.addAll(transition.getFrom());
            }
        }
        for (TransitionIntent transition : model.getTransitions()) {
            Integer status = transition.getSetStatus();
            if (status == null || !parent.getName()
                                         .equals(transition.getForEntity())
                    || owned.contains(status) || left.contains(status) || rollup.getStatusKeeps()
                                                                                .contains(status)) {
                continue;
            }
            advisories.add("rollup [" + rollup.getName() + "] moves [" + parent.getName() + "] out of status " + status
                    + ", which transition [" + transition.getName() + "] sets, as soon as a sum it counts changes - list " + status
                    + " in the roll-up's statusKeeps to leave it alone");
        }
        return advisories;
    }

    private static boolean movesTheLifecycleStatus(EntityIntent parent, RollupIntent rollup) {
        RelationIntent status = IntentEntities.entityStatusRelation(parent);
        return status != null && rollup.getStatus() != null && IntentNaming.pascalCase(status.getName())
                                                                           .equals(IntentNaming.pascalCase(rollup.getStatus()));
    }

    private static Set<Integer> owned(RollupIntent rollup) {
        Set<Integer> owned = new LinkedHashSet<>();
        if (rollup.getStatusWhenFull() != null) {
            owned.add(rollup.getStatusWhenFull());
        }
        if (rollup.getStatusWhenPartial() != null) {
            owned.add(rollup.getStatusWhenPartial());
        }
        return owned;
    }
}
