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

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs the status decision of two or more roll-ups on one status relation (#9978): the emitted Java
 * is compiled into a small class over a parent row and executed, so the rule itself is what is
 * tested, not the text that spells it.
 *
 * <p>
 * The parent is an invoice: payments ({@code Paid}, Paid 2 / Partially paid 1, leaving Voided 5
 * alone) declared first, credit notes ({@code Credited}, Credited 7 / Partially credited 6) second,
 * both against {@code Total}, Draft 3 the authored status.
 */
class RollupStatusGroupTest {

    private static final int PARTIALLY_PAID = 1;
    private static final int PAID = 2;
    private static final int DRAFT = 3;
    private static final int VOIDED = 5;
    private static final int PARTIALLY_CREDITED = 6;
    private static final int CREDITED = 7;

    @TempDir
    Path classes;

    @Test
    void theStatusIsDecidedFromTheSumsWhateverOrderTheyMovedIn() throws Exception {
        Parents invoices = compile(group(payments(), credits()), "");

        Object paidThenCredited = invoices.row(DRAFT, null, 0, 0);
        invoices.decide(invoices.sums(paidThenCredited, 100, 0));
        invoices.decide(invoices.sums(paidThenCredited, 100, 40));
        Object creditedThenPaid = invoices.row(DRAFT, null, 0, 0);
        invoices.decide(invoices.sums(creditedThenPaid, 0, 40));
        invoices.decide(invoices.sums(creditedThenPaid, 100, 40));

        assertThat(invoices.status(paidThenCredited)).as("a full band goes before a partial one")
                                                     .isEqualTo(PAID);
        assertThat(invoices.status(creditedThenPaid)).as("the same sums, the other order: the same status")
                                                     .isEqualTo(PAID);
        assertThat(invoices.displaced(paidThenCredited)).as("the authored status is the one displaced")
                                                        .isEqualTo(DRAFT);
        assertThat(invoices.displaced(creditedThenPaid)).as("never the other roll-up's status")
                                                        .isEqualTo(DRAFT);
    }

    @Test
    void amongEqualBandsTheRollupDeclaredFirstWins() throws Exception {
        Parents invoices = compile(group(payments(), credits()), "");

        Object invoice = invoices.row(DRAFT, null, 0, 0);
        invoices.decide(invoices.sums(invoice, 0, 30));
        assertThat(invoices.status(invoice)).isEqualTo(PARTIALLY_CREDITED);
        invoices.decide(invoices.sums(invoice, 20, 30));
        assertThat(invoices.status(invoice)).as("both partial: the payments, declared first")
                                            .isEqualTo(PARTIALLY_PAID);
        invoices.decide(invoices.sums(invoice, 20, 100));
        assertThat(invoices.status(invoice)).as("only the credit notes full")
                                            .isEqualTo(CREDITED);
        invoices.decide(invoices.sums(invoice, 100, 100));
        assertThat(invoices.status(invoice)).as("both full: the payments, declared first")
                                            .isEqualTo(PAID);
        assertThat(invoices.displaced(invoice)).isEqualTo(DRAFT);
    }

    @Test
    void whenOneRollupHandsTheStatusBackAnotherWithMoneyTakesItAtOnce() throws Exception {
        Parents invoices = compile(group(payments(), credits()), "");

        Object invoice = invoices.row(DRAFT, null, 0, 0);
        invoices.decide(invoices.sums(invoice, 100, 0));
        invoices.decide(invoices.sums(invoice, 100, 40));
        invoices.decide(invoices.sums(invoice, 0, 40));

        assertThat(invoices.status(invoice)).isEqualTo(PARTIALLY_CREDITED);
        assertThat(invoices.displaced(invoice)).isEqualTo(DRAFT);

        invoices.decide(invoices.sums(invoice, 0, 0));
        assertThat(invoices.status(invoice)).as("no roll-up in its band: the authored status")
                                            .isEqualTo(DRAFT);
        assertThat(invoices.displaced(invoice)).isNull();
    }

    @Test
    void aSharedSeedStaysWhileEitherSumPutsTheParentThere() throws Exception {
        Map<String, Object> settledByCredit = credits();
        settledByCredit.put("statusWhenFull", String.valueOf(PAID));
        Parents invoices = compile(group(payments(), settledByCredit), "");

        Object invoice = invoices.row(DRAFT, null, 0, 0);
        invoices.decide(invoices.sums(invoice, 100, 0));
        invoices.decide(invoices.sums(invoice, 100, 100));
        invoices.decide(invoices.sums(invoice, 0, 100));
        assertThat(invoices.status(invoice)).as("the payments left, the credit notes still settle it")
                                            .isEqualTo(PAID);
        assertThat(invoices.displaced(invoice)).isEqualTo(DRAFT);

        invoices.decide(invoices.sums(invoice, 0, 0));
        assertThat(invoices.status(invoice)).isEqualTo(DRAFT);
    }

    @Test
    void aStatusOneRollupLeavesAloneIsTakenOnlyByAnotherThatDoesNot() throws Exception {
        Parents invoices = compile(group(payments(), credits()), "");

        Object voided = invoices.row(VOIDED, null, 0, 0);
        assertThat(invoices.decide(invoices.sums(voided, 50, 0))).as("the payments leave Voided alone")
                                                                 .isFalse();
        assertThat(invoices.status(voided)).isEqualTo(VOIDED);

        invoices.decide(invoices.sums(voided, 50, 30));
        assertThat(invoices.status(voided)).as("the credit notes do not, and judge the authored status - Voided")
                                           .isEqualTo(PARTIALLY_CREDITED);
        assertThat(invoices.displaced(voided)).isEqualTo(VOIDED);
        invoices.decide(invoices.sums(voided, 50, 0));
        assertThat(invoices.status(voided)).as("the payments still leave the authored Voided alone")
                                           .isEqualTo(VOIDED);
    }

    @Test
    void aDecisionThatChangesNothingWritesNothing() throws Exception {
        Parents invoices = compile(group(payments(), credits()), "");

        Object invoice = invoices.row(DRAFT, null, 0, 0);
        assertThat(invoices.decide(invoices.sums(invoice, 100, 40))).isTrue();
        assertThat(invoices.decide(invoice)).as("a second run of the same row settles")
                                            .isFalse();
    }

    @Test
    void aRollupsOwnStatusRecordedAsDisplacedBeforeTheUpgradeIsClearedNotRestored() throws Exception {
        Parents invoices = compile(group(payments(), credits()), "");

        // Written before #9978: the credit notes took the paid invoice over and recorded Paid.
        Object invoice = invoices.row(PARTIALLY_CREDITED, PAID, 0, 30);
        invoices.decide(invoices.sums(invoice, 0, 0));

        assertThat(invoices.status(invoice)).as("not restored into Paid with nothing paid (#9985)")
                                            .isNotEqualTo(PAID);
        assertThat(invoices.displaced(invoice)).isNull();
        assertThat(invoices.warned()).as("the cleared value is reported")
                                     .isTrue();

        Object paid = invoices.row(PARTIALLY_CREDITED, PAID, 0, 30);
        invoices.decide(invoices.sums(paid, 100, 30));
        assertThat(invoices.status(paid)).isEqualTo(PAID);
        assertThat(invoices.displaced(paid)).as("a roll-up's own status is never the one to restore")
                                            .isNull();
    }

    @Test
    void aFullStatusWithNothingDisplacedFallsBackToItsRollupsPartialOne() throws Exception {
        Parents invoices = compile(group(payments(), credits()), "");

        // Created straight in Partially paid (#8312): nothing was displaced.
        Object invoice = invoices.row(PARTIALLY_PAID, null, 0, 0);
        invoices.decide(invoices.sums(invoice, 0, 100));
        assertThat(invoices.status(invoice)).isEqualTo(CREDITED);
        invoices.decide(invoices.sums(invoice, 0, 0));
        assertThat(invoices.status(invoice)).isEqualTo(PARTIALLY_CREDITED);
        assertThat(invoices.warned()).isFalse();
    }

    @Test
    void rollupsWithOneSeedEachMoveOnlyInTheirBand() throws Exception {
        Map<String, Object> fullOnly = payments();
        fullOnly.put("statusWhenPartial", "");
        Map<String, Object> partialOnly = credits();
        partialOnly.put("statusWhenFull", "");
        Parents invoices = compile(group(fullOnly, partialOnly), "");

        Object invoice = invoices.row(DRAFT, null, 0, 0);
        invoices.decide(invoices.sums(invoice, 50, 0));
        assertThat(invoices.status(invoice)).as("the payments own only Paid")
                                            .isEqualTo(DRAFT);
        invoices.decide(invoices.sums(invoice, 50, 100));
        assertThat(invoices.status(invoice)).as("the credit notes own only the partial band")
                                            .isEqualTo(DRAFT);
        invoices.decide(invoices.sums(invoice, 100, 30));
        assertThat(invoices.status(invoice)).isEqualTo(PAID);
        invoices.decide(invoices.sums(invoice, 0, 30));
        assertThat(invoices.status(invoice)).isEqualTo(PARTIALLY_CREDITED);
        invoices.decide(invoices.sums(invoice, 0, 0));
        assertThat(invoices.status(invoice)).isEqualTo(DRAFT);
    }

    @Test
    void aLongKeyedStatusOverIntegralColumnsIsDecidedAlike() throws Exception {
        Map<String, Object> payments = payments();
        payments.put("countFieldType", "Integer");
        payments.put("capacityFieldType", "Long");
        Map<String, Object> credits = credits();
        credits.put("countFieldType", "Long");
        credits.put("capacityFieldType", "Long");
        Parents invoices = compile(group(payments, credits), "long");

        Object invoice = invoices.row(DRAFT, null, 0, 0);
        invoices.decide(invoices.sums(invoice, 100, 40));
        invoices.decide(invoices.sums(invoice, 0, 40));

        assertThat(invoices.status(invoice)).isEqualTo(PARTIALLY_CREDITED);
        assertThat(invoices.displaced(invoice)).isEqualTo(DRAFT);
    }

    /**
     * Under a lifecycle the edge into the full status may start only at the partial one: a member
     * holding its own status moves between its statuses freely, as a lone roll-up does, and is never
     * sent back to the authored status as money arrives.
     */
    @Test
    void underALifecycleAMemberHoldingItsOwnStatusMovesBetweenItsStatuses() throws Exception {
        Map<String, Object> payments = payments();
        payments.remove("statusKeeps");
        payments.put("statusFollowsLifecycle", true);
        payments.put("statusDisplacesFull", List.of());
        payments.put("statusDisplacesPartial", List.of(String.valueOf(DRAFT)));
        Parents invoices = compile(group(payments, credits()), "");

        Object invoice = invoices.row(DRAFT, null, 0, 0);
        invoices.decide(invoices.sums(invoice, 40, 0));
        assertThat(invoices.status(invoice)).isEqualTo(PARTIALLY_PAID);
        invoices.decide(invoices.sums(invoice, 100, 0));
        assertThat(invoices.status(invoice)).as("Partially paid -> Paid, not back to Draft")
                                            .isEqualTo(PAID);
        invoices.decide(invoices.sums(invoice, 40, 0));
        assertThat(invoices.status(invoice)).isEqualTo(PARTIALLY_PAID);
        assertThat(invoices.displaced(invoice)).isEqualTo(DRAFT);

        Object fullAtOnce = invoices.row(DRAFT, null, 0, 0);
        invoices.decide(invoices.sums(fullAtOnce, 100, 0));
        assertThat(invoices.status(fullAtOnce)).as("no edge from Draft into Paid")
                                               .isEqualTo(DRAFT);
    }

    @Test
    void aMoveOutOfAKeptStatusIsTakenOverAsTheSumsDecide() throws Exception {
        Parents invoices = compile(group(payments(), credits()), "");

        Object before = invoices.row(VOIDED, null, 100, 40);
        Object reopened = invoices.row(DRAFT, null, 100, 40);
        assertThat(invoices.takeOver(before, reopened, DRAFT)).isTrue();
        assertThat(invoices.status(reopened)).isEqualTo(PAID);
        assertThat(invoices.displaced(reopened)).isEqualTo(DRAFT);

        Object moved = invoices.row(DRAFT, null, 100, 40);
        assertThat(invoices.takeOver(invoices.row(VOIDED, null, 100, 40), moved, VOIDED)).as("moved on since the notice")
                                                                                         .isFalse();
        Object shipped = invoices.row(DRAFT, null, 100, 40);
        assertThat(invoices.takeOver(invoices.row(PAID, DRAFT, 100, 40), shipped, DRAFT)).as("a move out of a roll-up's own status")
                                                                                         .isFalse();
        Object notKept = invoices.row(DRAFT, null, 100, 40);
        assertThat(invoices.takeOver(invoices.row(4, null, 100, 40), notKept, DRAFT)).as("left a status no roll-up keeps")
                                                                                     .isFalse();
    }

    private static Map<String, Object> payments() {
        Map<String, Object> member = new LinkedHashMap<>();
        member.put("name", "payments");
        member.put("countField", "Paid");
        member.put("capacityField", "Total");
        member.put("statusWhenFull", String.valueOf(PAID));
        member.put("statusWhenPartial", String.valueOf(PARTIALLY_PAID));
        member.put("statusKeeps", List.of(String.valueOf(VOIDED)));
        return member;
    }

    private static Map<String, Object> credits() {
        Map<String, Object> member = new LinkedHashMap<>();
        member.put("name", "credits");
        member.put("countField", "Credited");
        member.put("capacityField", "Total");
        member.put("statusWhenFull", String.valueOf(CREDITED));
        member.put("statusWhenPartial", String.valueOf(PARTIALLY_CREDITED));
        return member;
    }

    @SafeVarargs
    private static List<Map<String, Object>> group(Map<String, Object>... members) {
        return new ArrayList<>(List.of(members));
    }

    private Parents compile(List<Map<String, Object>> members, String keyType) throws Exception {
        Map<String, Object> rollup = new LinkedHashMap<>(members.get(0));
        rollup.put("op", "sum");
        rollup.put("statusField", "Status");
        rollup.put("statusDisplacedField", "DisplacedStatus");
        rollup.put("fkProperty", "Invoice");
        if (!keyType.isEmpty()) {
            rollup.put("statusKeyType", keyType);
        }
        rollup.put("statusGroup", members);
        String statusType = keyType.isEmpty() ? "Integer" : "Long";
        String source = """
                public class Invoices {
                    public static class Invoice {
                        public %5$s Paid;
                        public %6$s Credited;
                        public %7$s Total;
                        public %1$s Status;
                        public %1$s DisplacedStatus;
                    }
                    public static class Payment {
                        public Integer Invoice = 1;
                    }
                    public static final class Log {
                        public boolean warned;
                        public void warn(String message, Object... arguments) {
                            warned = true;
                        }
                    }
                    public static final Log LOG = new Log();
                    public static boolean decide(Invoice parent) {
                        Payment entity = new Payment();
                        boolean changed = false;
                        java.util.Map<String, Object> derived = new java.util.LinkedHashMap<>();
                %2$s%3$s
                        return changed;
                    }
                    public static boolean takeOver(Invoice entity, Invoice parent, java.util.Map<String, Object> written) {
                        boolean changed = false;
                        java.util.Map<String, Object> derived = new java.util.LinkedHashMap<>();
                %4$s
                        return changed;
                    }
                    private static Long written(java.util.Map<String, Object> written, String property) {
                        Object value = written == null ? null : written.get(property);
                        return value instanceof Number number ? number.longValue() : null;
                    }
                }
                """.formatted(statusType, RollupAggregates.renderStatusGroupFlag(rollup)
                                                          .replace("false", "true"),
                RollupAggregates.renderStatusGroup(rollup), RollupAggregates.renderStatusGroupTakeOver(rollup),
                columnType(members.get(0), "countFieldType"), columnType(members.get(1), "countFieldType"),
                columnType(members.get(0), "capacityFieldType"));
        Path file = classes.resolve("Invoices.java");
        Files.writeString(file, source, StandardCharsets.UTF_8);
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        int exit = javac.run(null, null, null, "-d", classes.toString(), file.toString());
        assertThat(exit).as("the emitted decision compiles:%n%s", source)
                        .isZero();
        return new Parents(classes, statusType.equals("Long"));
    }

    private static String columnType(Map<String, Object> member, String key) {
        Object type = member.get(key);
        return type == null ? "java.math.BigDecimal" : type.toString();
    }

    /** The compiled class, driven by reflection. */
    private static final class Parents {

        private final Class<?> invoices;
        private final Class<?> invoice;
        private final Object log;
        private final boolean longKey;

        Parents(Path classes, boolean longKey) throws IOException, ReflectiveOperationException {
            try (URLClassLoader loader = new URLClassLoader(new URL[] {classes.toUri()
                                                                              .toURL()},
                    RollupStatusGroupTest.class.getClassLoader())) {
                this.invoices = loader.loadClass("Invoices");
                this.invoice = loader.loadClass("Invoices$Invoice");
                loader.loadClass("Invoices$Payment");
                loader.loadClass("Invoices$Log");
                this.log = invoices.getField("LOG")
                                   .get(null);
            }
            this.longKey = longKey;
        }

        Object row(int status, Integer displaced, int paid, int credited) throws ReflectiveOperationException {
            Object row = invoice.getConstructor()
                                .newInstance();
            set(row, "Total", column("Total", 100));
            set(row, "Status", key(status));
            set(row, "DisplacedStatus", displaced == null ? null : key(displaced));
            return sums(row, paid, credited);
        }

        Object sums(Object row, int paid, int credited) throws ReflectiveOperationException {
            set(row, "Paid", column("Paid", paid));
            set(row, "Credited", column("Credited", credited));
            return row;
        }

        boolean decide(Object row) throws ReflectiveOperationException {
            Method decide = invoices.getMethod("decide", invoice);
            return (boolean) decide.invoke(null, row);
        }

        boolean takeOver(Object before, Object row, int written) throws ReflectiveOperationException {
            Method takeOver = invoices.getMethod("takeOver", invoice, invoice, Map.class);
            return (boolean) takeOver.invoke(null, before, row, Map.of("Status", written));
        }

        Integer status(Object row) throws ReflectiveOperationException {
            return number(row, "Status");
        }

        Integer displaced(Object row) throws ReflectiveOperationException {
            return number(row, "DisplacedStatus");
        }

        boolean warned() throws ReflectiveOperationException {
            return log.getClass()
                      .getField("warned")
                      .getBoolean(log);
        }

        private Object column(String property, int value) throws ReflectiveOperationException {
            Class<?> type = invoice.getField(property)
                                   .getType();
            if (type == Integer.class) {
                return value;
            }
            return type == Long.class ? (Object) Long.valueOf(value) : (Object) BigDecimal.valueOf(value);
        }

        private Object key(int status) {
            return longKey ? (Object) Long.valueOf(status) : (Object) Integer.valueOf(status);
        }

        private Integer number(Object row, String property) throws ReflectiveOperationException {
            Object value = invoice.getField(property)
                                  .get(row);
            return value == null ? null : ((Number) value).intValue();
        }

        private void set(Object row, String property, Object value) throws ReflectiveOperationException {
            Field field = invoice.getField(property);
            field.set(row, value);
        }
    }
}
