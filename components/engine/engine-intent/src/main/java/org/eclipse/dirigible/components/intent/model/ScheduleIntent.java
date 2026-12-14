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

/**
 * A time-driven activity: on a cron schedule, query an entity and run an action per matching row.
 * The "overdue reminders" pattern of the declarative-glue catalog.
 *
 * <p>
 * Generates a client-Java {@code @Scheduled} {@code JobHandler} that queries {@link #entity} with a
 * typed {@code Criteria} built from {@link #where} and, for each matching row, performs exactly one
 * action:
 * <ul>
 * <li>{@link #notify} - send a mail per row (reusing the notification machinery against the row
 * entity); the notify's {@code event}/{@code channel} are unused here - the cron + {@code where}
 * are the trigger and filter; or</li>
 * <li>{@link #generate} - create a new record per row ("scheduled record generation"): map the row
 * onto a fresh target entity and save through the target's generated repository, so its create-time
 * logic (document numbering, status init, calculated fields) fires. The row is the source, so the
 * reused {@link GeneratesIntent#getFrom()} is the schedule's {@link #entity}; item cloning is out
 * of scope here (use an on-demand {@code generates} action for document-to-document cloning);
 * or</li>
 * <li>{@link #delegate} - hand the row to hand-written code (issue #9253), or, without an
 * {@link #entity}, call that code once per firing. The clock of the application stays in the model
 * even for the work the DSL does not express.</li>
 * </ul>
 * A schedule declares either a {@code delegate} alone or at least one of {@code notify} /
 * {@code generate}; those two may be declared <b>together</b> (issue #7276): one tick then both
 * creates the record and mails about it, with the {@code generate}'s {@code unique:} natural key
 * gating the send as well - so the history is a record of what was actually sent, and the same
 * (document, level) is never mailed twice. A combined block without that key is refused: it would
 * re-mail every matched row on every tick.
 *
 * <p>
 * {@link #getEscalate()} adds the other half of real dunning - the days-past-due ladder that picks
 * WHICH level a row is at, so the tick advances First -> Second -> Final as the document ages.
 */
public class ScheduleIntent {

    private String name;
    private String cron;
    private String entity;

    /**
     * Optional model alias (from the model's {@code uses:} list) the {@link #entity} source lives in.
     * Blank means the source is a local entity of this model (the default, fully backward compatible).
     * A cross-model source is read-only and supports the {@code generate} action only; its
     * {@code where}/{@code map}/{@code match} field references are validated at generation time against
     * the owner's {@code .model}.
     */
    private String model;
    private List<ScheduleConditionIntent> where = new ArrayList<>();
    private NotificationIntent notify;
    private GeneratesIntent generate;

    /**
     * Optional days-past-due escalation ladder (issue #7276). Requires {@link #generate} - the created
     * record, keyed on the chosen level, is what makes a level go out once.
     */
    private EscalateIntent escalate;

    /**
     * The fully qualified client-Java class this schedule hands its work to (issue #9253): a
     * {@code @Component} implementing {@code java.util.function.Consumer} of the queried entity, called
     * once per matching row, or - when the schedule names no {@link #entity} - a {@code Runnable},
     * called once per firing. It is the schedule's only action: it combines with neither
     * {@link #notify}, {@link #generate} nor {@link #escalate}.
     */
    private String delegate;

    /**
     * The most rows one tick selects (issue #9327), in ascending key order; a positive number, or
     * {@code null} for the unbounded tick every schedule had before. A tick that fills the batch is
     * followed by a continuation tick, about a minute later and in the same tenant, that selects the
     * next batch after the last key it handled, until a tick selects fewer rows than the batch. Only a
     * schedule that does its work itself ({@link #notify} and/or {@link #generate}) can be bounded: a
     * {@link #delegate} owns its own loop.
     */
    private Integer batch;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getCron() {
        return cron;
    }

    public void setCron(String cron) {
        this.cron = cron;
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

    public List<ScheduleConditionIntent> getWhere() {
        return where;
    }

    public void setWhere(List<ScheduleConditionIntent> where) {
        this.where = where == null ? new ArrayList<>() : where;
    }

    public NotificationIntent getNotify() {
        return notify;
    }

    public void setNotify(NotificationIntent notify) {
        this.notify = notify;
    }

    public GeneratesIntent getGenerate() {
        return generate;
    }

    public void setGenerate(GeneratesIntent generate) {
        this.generate = generate;
    }

    public EscalateIntent getEscalate() {
        return escalate;
    }

    public void setEscalate(EscalateIntent escalate) {
        this.escalate = escalate;
    }

    public String getDelegate() {
        return delegate;
    }

    public void setDelegate(String delegate) {
        this.delegate = delegate;
    }

    public Integer getBatch() {
        return batch;
    }

    public void setBatch(Integer batch) {
        this.batch = batch;
    }
}
