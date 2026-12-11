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

import java.util.LinkedHashSet;
import java.util.Set;

import org.eclipse.dirigible.components.intent.LoggedValue;
import org.eclipse.dirigible.components.intent.model.ScheduleIntent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Scaffolds the {@code custom/} class a schedule's {@code delegate:} names (issue #9253) when the
 * project does not have it yet.
 *
 * <p>
 * The generated job injects the delegate by its type, and client Java compiles as one batch, so a
 * delegate nobody has written yet would take the whole project's beans down rather than just this
 * schedule. A named boundary hands the developer a file to open instead, exactly as a calculated
 * action does ({@link CalculatedActionStubGenerator}): a {@code Consumer} of the row for a schedule
 * that queries an entity, a {@code Runnable} for one called once per firing.
 *
 * <p>
 * <b>Generate-once, never overwritten</b> - {@code custom/} is the tier the intent layer does not
 * own. And only a class under {@code custom.} is scaffolded: one in another package belongs to
 * another project, and a second compilation unit declaring its binary name would fail the
 * registry-wide batch.
 */
@Component
@Order(366)
public class ScheduleDelegateStubGenerator implements IntentTargetGenerator {

    private static final Logger LOGGER = LoggerFactory.getLogger(ScheduleDelegateStubGenerator.class);

    /** The package a scaffolded delegate lives under - the project's own hand-written tier. */
    private static final String CUSTOM_PACKAGE = "custom.";

    @Override
    public String name() {
        return "schedule-delegate-stub";
    }

    @Override
    public void generate(IntentGenerationContext context) {
        Set<String> scaffolded = new LinkedHashSet<>();
        for (ScheduleIntent schedule : context.getModel()
                                              .getSchedules()) {
            String delegate = schedule.getDelegate() == null ? null
                    : schedule.getDelegate()
                              .trim();
            String fileName = targetFile(delegate);
            if (fileName == null || !scaffolded.add(delegate)) {
                continue;
            }
            // No repository/project to look into (a dry run over an unsaved proposal): nothing can exist,
            // so the stub "is produced" - and the dry-run context then discards the write.
            boolean canLookUp = context.getRepository() != null && context.getProjectRoot() != null;
            if (canLookUp && context.getRepository()
                                    .getResource(context.getProjectRoot() + "/" + fileName)
                                    .exists()) {
                continue; // preserve the developer's implementation
            }
            context.writeModelFile(fileName, stub(delegate, schedule.getName(), schedule.getEntity()));
            LOGGER.info("Scaffolded schedule delegate stub [{}] (implement it - it will not be regenerated)", LoggedValue.of(fileName));
        }
    }

    /**
     * The {@code custom/} file this project would own for the delegate, or {@code null} when it is not
     * this project's to write: no delegate, or a class outside {@code custom.}.
     *
     * @param delegate the qualified class name the schedule names
     * @return the project-relative file name, or {@code null}
     */
    static String targetFile(String delegate) {
        if (delegate == null || !delegate.startsWith(CUSTOM_PACKAGE)) {
            return null;
        }
        return delegate.replace('.', '/') + ".java";
    }

    /**
     * The stub's source.
     *
     * <p>
     * The row type is deliberately {@code Object}, as in the calculated-action stub: the generated
     * entity class is the template engine's output, and naming its package here would pin a path this
     * generator must stay ignorant of. The developer narrows it - the generated job passes the typed
     * row, so either form compiles.
     *
     * @param delegate the qualified class name, under {@code custom.}
     * @param schedule the schedule's name
     * @param entity the entity the schedule queries, blank for a once-per-firing delegate
     * @return the Java source
     */
    static String stub(String delegate, String schedule, String entity) {
        String packageName = delegate.substring(0, delegate.lastIndexOf('.'));
        String className = delegate.substring(delegate.lastIndexOf('.') + 1);
        String scheduleName = commentSafe(schedule);
        if (entity == null || entity.isBlank()) {
            return """
                    package %s;

                    import org.eclipse.dirigible.sdk.component.Component;

                    /**
                     * Called once on every firing of the schedule [%s] - the intent declares the clock, the generated
                     * job calls this.
                     *
                     * Scaffolded once under custom/ - it is yours: implement the real work here, it is never
                     * regenerated or overwritten. Writes that must commit together belong in one UnitOfWork.call.
                     */
                    @Component
                    public class %s implements Runnable {

                        @Override
                        public void run() {
                        }
                    }
                    """.formatted(packageName, scheduleName, className);
        }
        String entityName = commentSafe(entity);
        return """
                package %s;

                import java.util.function.Consumer;

                import org.eclipse.dirigible.sdk.component.Component;

                /**
                 * Called by the generated job of the schedule [%s] once for every %s row its where: conditions
                 * select on a firing.
                 *
                 * Scaffolded once under custom/ - it is yours: implement the real work here, it is never
                 * regenerated or overwritten. A row that throws is logged and the tick goes on with the next one;
                 * writes that must commit together belong in one UnitOfWork.call.
                 *
                 * TODO narrow the Object to the generated %sEntity, then handle the row.
                 */
                @Component
                public class %s implements Consumer<Object> {

                    @Override
                    public void accept(Object row) {
                    }
                }
                """.formatted(packageName, scheduleName, entityName, entityName, className);
    }

    /** An authored name as it may stand inside a Java comment: one that cannot close it. */
    private static String commentSafe(String value) {
        return value == null ? "" : value.replace("*/", "* /");
    }
}
