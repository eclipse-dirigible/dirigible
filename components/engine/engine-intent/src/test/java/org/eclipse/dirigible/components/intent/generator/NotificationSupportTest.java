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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.FieldIntent;
import org.eclipse.dirigible.components.intent.model.NotificationIntent;
import org.eclipse.dirigible.components.intent.model.RelationIntent;
import org.junit.jupiter.api.Test;

class NotificationSupportTest {

    private static FieldIntent field(String name) {
        FieldIntent f = new FieldIntent();
        f.setName(name);
        f.setType("string");
        return f;
    }

    private static RelationIntent toOne(String name, String to) {
        RelationIntent r = new RelationIntent();
        r.setName(name);
        r.setKind("manyToOne");
        r.setTo(to);
        return r;
    }

    /** Order(id, total) --customer--> Customer(id, name, email). */
    private static Map<String, EntityIntent> libraryModel() {
        EntityIntent customer = new EntityIntent();
        customer.setName("Customer");
        customer.setFields(List.of(field("id"), field("name"), field("email")));
        EntityIntent order = new EntityIntent();
        order.setName("Order");
        order.setFields(List.of(field("id"), field("total")));
        order.setRelations(List.of(toOne("customer", "Customer")));
        Map<String, EntityIntent> byName = new LinkedHashMap<>();
        byName.put("Customer", customer);
        byName.put("Order", order);
        return byName;
    }

    private static NotificationIntent notification(String to, String subject) {
        NotificationIntent n = new NotificationIntent();
        n.setName("orderNote");
        n.setEvent(new LinkedHashMap<>(Map.of("onUpdate", "Order")));
        n.setTo(to);
        n.setSubject(subject);
        return n;
    }

    @Test
    void resolvesEventAndTopicSuffix() {
        NotificationIntent n = notification("ops@x.com", "s");
        assertEquals("onUpdate", NotificationSupport.eventKind(n));
        assertEquals("Order", NotificationSupport.eventEntity(n));
        assertEquals("", NotificationSupport.topicSuffix("onCreate"));
        assertEquals("-updated", NotificationSupport.topicSuffix("onUpdate"));
        assertEquals("-deleted", NotificationSupport.topicSuffix("onDelete"));
        // The status axis. A workflow setter, a transitions: button and a generates completion hook
        // publish "-transitioned" and never "-updated", so a notification bound to onUpdate could not
        // see a status the system itself wrote - there was no vocabulary to switch to.
        assertEquals("-transitioned", NotificationSupport.topicSuffix("onTransition"));
    }

    @Test
    void directFieldsAndLiterals() {
        Map<String, EntityIntent> byName = libraryModel();
        NotificationSupport.Plan plan =
                NotificationSupport.plan(notification("ops@x.com", "Order {id} total {total}"), byName.get("Order"), byName, Map.of());
        assertTrue(plan.loads()
                       .isEmpty(),
                "no relations referenced -> no loads");
        assertEquals("\"ops@x.com\"", plan.toExpression());
        assertEquals("\"Order \" + entity.Id + \" total \" + entity.Total", plan.subjectExpression());
    }

    @Test
    void appUrlResolvesToTheConfigBackedTokenNotAnEntityField() {
        Map<String, EntityIntent> byName = libraryModel();
        NotificationSupport.Plan plan =
                NotificationSupport.plan(notification("ops@x.com", "Order {id} total {total}. Review it here: {appUrl}/orders/{id}"),
                        byName.get("Order"), byName, Map.of());

        assertTrue(plan.loads()
                       .isEmpty(),
                "appUrl is a config token, not a relation - it must not register a relation load");
        assertEquals(
                "\"Order \" + entity.Id + \" total \" + entity.Total + \". Review it here: \""
                        + " + org.eclipse.dirigible.sdk.core.Configurations.appBaseUrl()" + " + \"/orders/\"" + " + entity.Id",
                plan.subjectExpression());
    }

    @Test
    void appUrlWorksAlongsideARelationFieldInTheSameBody() {
        Map<String, EntityIntent> byName = libraryModel();
        NotificationSupport.Plan plan =
                NotificationSupport.plan(notification("customer.email", "Hi {customer.name}, review it here: {appUrl}/orders/{id}"),
                        byName.get("Order"), byName, Map.of());

        assertEquals(1, plan.loads()
                            .size(),
                "the relation.field placeholder still registers its own load");
        assertEquals(
                "\"Hi \" + (customer == null ? null : customer.Name) + \", review it here: \""
                        + " + org.eclipse.dirigible.sdk.core.Configurations.appBaseUrl()" + " + \"/orders/\"" + " + entity.Id",
                plan.subjectExpression());
    }

    @Test
    void recordUrlAndInboxUrlResolveToTemplateDeclaredLocalsAndAreReported() {
        Map<String, EntityIntent> byName = libraryModel();
        NotificationSupport.Plan plan = NotificationSupport.plan(notification("ops@x.com", "Order {id}: {recordUrl} - inbox {inboxUrl}"),
                byName.get("Order"), byName, Map.of());

        // Bare identifiers, NOT expressions: the locals are declared by the events template, which is
        // the only layer that knows the generated application's routes.
        assertEquals("\"Order \" + entity.Id + \": \" + recordUrl + \" - inbox \" + inboxUrl", plan.subjectExpression());
        assertTrue(plan.loads()
                       .isEmpty(),
                "a link token is not a relation - it must not register a relation load");
        assertTrue(plan.usesRecordUrl(), "the plan must report the record link so the template declares it");
        assertTrue(plan.usesInboxUrl(), "the plan must report the inbox link so the template declares it");
    }

    @Test
    void anUnusedLinkIsNotReportedSoTheTemplateDeclaresNothing() {
        Map<String, EntityIntent> byName = libraryModel();
        NotificationSupport.Plan plan =
                NotificationSupport.plan(notification("ops@x.com", "Order {id}: {recordUrl}"), byName.get("Order"), byName, Map.of());

        assertTrue(plan.usesRecordUrl());
        assertFalse(plan.usesInboxUrl(), "an unreferenced link must not be declared - a generated class carries no dead local");
        assertFalse(plan.usesShareUrl(), "a share link is minted only for a message that carries one");
    }

    @Test
    void shareUrlResolvesToTheLocalTheTemplateMintsAndIsReported() {
        Map<String, EntityIntent> byName = libraryModel();
        NotificationSupport.Plan plan =
                NotificationSupport.plan(notification("ops@x.com", "Order {id}: {shareUrl}"), byName.get("Order"), byName, Map.of());

        // A bare identifier: the events template mints the link into it, once per message.
        assertEquals("\"Order \" + entity.Id + \": \" + shareUrl", plan.subjectExpression());
        assertTrue(plan.usesShareUrl(), "the plan must report the share link so the template mints it");
    }

    @Test
    void oneHopRelationFieldLoadsTheRelatedEntity() {
        Map<String, EntityIntent> byName = libraryModel();
        NotificationSupport.Plan plan = NotificationSupport.plan(notification("customer.email", "Order for {customer.name}"),
                byName.get("Order"), byName, Map.of());

        assertEquals(1, plan.loads()
                            .size());
        NotificationSupport.RelationLoad load = plan.loads()
                                                    .get(0);
        assertEquals("customer", load.local());
        assertEquals("Customer", load.targetEntity());
        assertEquals("Customer", load.fkProperty());
        assertEquals("(customer == null ? null : customer.Email)", plan.toExpression());
        assertEquals("\"Order for \" + (customer == null ? null : customer.Name)", plan.subjectExpression());
    }

    @Test
    void settingEntityRelationLoadsFromTheSettingsPerspective() {
        // Signal --Status--> SignalStatus (function: Setting): the DAO/entity of a setting entity are
        // generated under data/settings, so the load's perspective must be "Settings" - the entity-named
        // perspective produced imports of a non-existent gen.<model>.data.<entityname> package and the
        // whole client-Java batch failed to compile (the Sofia city-signals first-use failure).
        EntityIntent status = new EntityIntent();
        status.setName("SignalStatus");
        status.setFunction("Setting");
        status.setFields(List.of(field("id"), field("name")));
        EntityIntent signal = new EntityIntent();
        signal.setName("Signal");
        signal.setFields(List.of(field("id"), field("title")));
        signal.setRelations(List.of(toOne("Status", "SignalStatus")));
        Map<String, EntityIntent> byName = new LinkedHashMap<>();
        byName.put("SignalStatus", status);
        byName.put("Signal", signal);

        NotificationSupport.Plan plan =
                NotificationSupport.plan(notification("ops@x.com", "Signal is now {Status.name}"), byName.get("Signal"), byName, Map.of());

        assertEquals(1, plan.loads()
                            .size());
        assertEquals("Settings", plan.loads()
                                     .get(0)
                                     .targetPerspective());
    }

    @Test
    void configRecipientIsReadAtSendTimeNotMailedAsTheKey() {
        Map<String, EntityIntent> byName = libraryModel();
        // The operations mailbox differs per environment (#7385). Before this, `@config:OPS_EMAIL`
        // contained an '@' and was therefore quoted as a literal address: the mail went to the key.
        NotificationSupport.Plan plan =
                NotificationSupport.plan(notification("@config:OPS_EMAIL", "Order {id}"), byName.get("Order"), byName, Map.of());

        assertEquals("org.eclipse.dirigible.sdk.core.Configurations.get(\"OPS_EMAIL\")", plan.toExpression());
        assertTrue(plan.loads()
                       .isEmpty(),
                "a configuration key is not a relation - it must not register a relation load");
    }

    @Test
    void configRecipientToleratesSurroundingWhitespaceAroundTheKey() {
        Map<String, EntityIntent> byName = libraryModel();
        NotificationSupport.Plan plan =
                NotificationSupport.plan(notification("  @config: OPS_EMAIL  ", "s"), byName.get("Order"), byName, Map.of());

        assertEquals("org.eclipse.dirigible.sdk.core.Configurations.get(\"OPS_EMAIL\")", plan.toExpression());
    }

    @Test
    void anAddressThatMerelyCONTAINSTheMarkerStaysALiteral() {
        Map<String, EntityIntent> byName = libraryModel();
        // The rule is the PREFIX, exactly as it is for an integration url: and a payload value - a
        // marker in the middle of a value is part of the address, not a reference.
        NotificationSupport.Plan plan =
                NotificationSupport.plan(notification("ops+@config:x@x.com", "s"), byName.get("Order"), byName, Map.of());

        assertEquals("\"ops+@config:x@x.com\"", plan.toExpression());
    }

    @Test
    void unresolvableRecipientRelationYieldsNoPlan() {
        Map<String, EntityIntent> byName = libraryModel();
        // 'nope' is not a to-one relation of Order -> recipient cannot resolve -> skip the notification.
        assertNull(NotificationSupport.plan(notification("nope.email", "s"), byName.get("Order"), byName, Map.of()));
    }

    /** Order --partner (cross-model)--> Partner owned by another model, referenced as partner.email. */
    private static Map<String, EntityIntent> crossModelEventModel() {
        RelationIntent partner = toOne("partner", "Partner");
        partner.setModel("acme-partners"); // cross-model: Partner is NOT a local entity
        EntityIntent order = new EntityIntent();
        order.setName("Order");
        order.setFields(List.of(field("id"), field("total")));
        order.setRelations(List.of(partner));
        Map<String, EntityIntent> byName = new LinkedHashMap<>();
        byName.put("Order", order); // Partner is intentionally absent from the local byName map
        return byName;
    }

    @Test
    void crossModelRecipientResolvesThroughTheLookupAndLoadsFromTheOwner() {
        Map<String, EntityIntent> byName = crossModelEventModel();
        NotificationSupport.CrossModelLookup lookup = relation -> new NotificationSupport.CrossModelTarget("Partner", "acme-partners",
                "acme-partners", java.util.Set.of("Id", "Name", "Email"));
        NotificationSupport.Plan plan = NotificationSupport.plan(notification("partner.email", "Order for {partner.name}"),
                byName.get("Order"), byName, Map.of(), lookup);

        assertEquals(1, plan.loads()
                            .size());
        NotificationSupport.RelationLoad load = plan.loads()
                                                    .get(0);
        assertTrue(load.crossModel(), "a cross-model relation load must be flagged so the owner package is imported");
        assertEquals("Partner", load.targetEntity());
        assertEquals("Partner", load.targetPerspective());
        assertEquals("acme-partners", load.targetModel());
        assertEquals("acme-partners", load.targetProject());
        assertEquals("Partner", load.fkProperty());
        assertEquals("(partner == null ? null : partner.Email)", plan.toExpression());
    }

    /** Order --customer--> Customer --partner--> Partner (owned by another model). */
    private static Map<String, EntityIntent> chainedModel() {
        RelationIntent partner = toOne("partner", "Partner");
        partner.setModel("acme-partners");
        EntityIntent customer = new EntityIntent();
        customer.setName("Customer");
        customer.setFields(List.of(field("id"), field("name")));
        customer.setRelations(List.of(partner));
        EntityIntent order = new EntityIntent();
        order.setName("Order");
        order.setFields(List.of(field("id")));
        order.setRelations(List.of(toOne("customer", "Customer")));
        Map<String, EntityIntent> byName = new LinkedHashMap<>();
        byName.put("Customer", customer);
        byName.put("Order", order);
        return byName;
    }

    /** A cross-model relation may end a walk: its load reads the FK off the previous hop's local. */
    @Test
    void aCrossModelLastRelationLoadsFromTheOwnerOffThePreviousHop() {
        Map<String, EntityIntent> byName = chainedModel();
        NotificationSupport.CrossModelLookup lookup = relation -> new NotificationSupport.CrossModelTarget("Partner", "acme-partners",
                "acme-partners", java.util.Set.of("Id", "Email"));
        NotificationSupport.Plan plan =
                NotificationSupport.plan(notification("customer.partner.email", "Order"), byName.get("Order"), byName, Map.of(), lookup);

        assertEquals("(customer_partner == null ? null : customer_partner.Email)", plan.toExpression());
        assertEquals(2, plan.loads()
                            .size());
        NotificationSupport.RelationLoad customer = plan.loads()
                                                        .get(0);
        assertEquals("entity", customer.source());
        assertFalse(customer.crossModel());
        NotificationSupport.RelationLoad partner = plan.loads()
                                                       .get(1);
        assertEquals("customer_partner", partner.local());
        assertEquals("customer", partner.source());
        assertEquals("Partner", partner.fkProperty());
        assertTrue(partner.crossModel());
        assertEquals("acme-partners", partner.targetModel());
        assertEquals("customer", NotificationSupport.loadFields(plan.loads())
                                                    .get(1)
                                                    .get("source"));
        assertFalse(NotificationSupport.loadFields(plan.loads())
                                       .get(0)
                                       .containsKey("source"),
                "a load read off the record projects as it always did");
    }

    /**
     * The resolver the other path sites share (a payload, a report bind, a create-from map) keeps one
     * hop: a walk is a notify path only.
     */
    @Test
    void theSharedResolverKeepsOneHop() {
        Map<String, EntityIntent> byName = chainedModel();
        NotificationSupport.Resolver resolver = NotificationSupport.resolver(byName.get("Order"), byName, Map.of(), null);
        assertNull(resolver.access("customer.partner.email", false));
        assertEquals("(customer == null ? null : customer.Name)", resolver.access("customer.name", false));
        assertEquals(1, resolver.loads()
                                .size());
    }

    @Test
    void crossModelRecipientFieldValidatedAgainstOwnerProperties() {
        Map<String, EntityIntent> byName = crossModelEventModel();
        // The owner model has no 'ceo' property -> the field is rejected -> no plan (recipient
        // unresolvable).
        NotificationSupport.CrossModelLookup lookup = relation -> new NotificationSupport.CrossModelTarget("Partner", "acme-partners",
                "acme-partners", java.util.Set.of("Id", "Name", "Email"));
        assertNull(NotificationSupport.plan(notification("partner.ceo", "s"), byName.get("Order"), byName, Map.of(), lookup));
    }

    /**
     * With a catalog key the texts are catalog messages (#8787): the authored text is the default, each
     * resolvable placeholder is passed once as a named parameter - a relation path through its load -
     * and an unresolvable one is passed none, so it stays the literal text it always degraded to.
     */
    @Test
    void aKeyedPlanResolvesItsTextsThroughTheCatalog() {
        Map<String, EntityIntent> byName = libraryModel();
        NotificationIntent n = notification("customer.email", "Order {id} for {customer.name} ({id}) {nobody.name}");
        n.setBody("Total {total}");
        NotificationSupport.Plan plan =
                NotificationSupport.plan(n, byName.get("Order"), null, byName, Map.of(), null, "shop:shop-model.mail.x", List.of());
        assertEquals(GlueRendering.message("shop:shop-model.mail.x.subject", "Order {id} for {customer.name} ({id}) {nobody.name}", "id",
                "entity.Id", "customer.name", "(customer == null ? null : customer.Name)"), plan.subjectExpression());
        assertEquals(GlueRendering.message("shop:shop-model.mail.x.body", "Total {total}", "total", "entity.Total"), plan.bodyExpression());
        assertEquals(1, plan.loads()
                            .size());
    }

    /** An absent text stays the empty string, keyed or not - there is nothing to translate. */
    @Test
    void aKeyedPlanKeepsAnAbsentTextEmpty() {
        Map<String, EntityIntent> byName = libraryModel();
        NotificationSupport.Plan plan = NotificationSupport.plan(notification("ops@x.com", "s"), byName.get("Order"), null, byName,
                Map.of(), null, "shop:shop-model.mail.x", List.of());
        assertEquals("\"\"", plan.bodyExpression());
        assertNull(plan.htmlExpression());
    }

    @Test
    void crossModelRecipientWithoutLookupYieldsNoPlan() {
        Map<String, EntityIntent> byName = crossModelEventModel();
        // No lookup (e.g. a unit path with no repository) -> a cross-model recipient cannot resolve.
        assertNull(NotificationSupport.plan(notification("partner.email", "s"), byName.get("Order"), byName, Map.of()));
    }

    @Test
    void guardTranslatesSingleComparisonElseFiresAlways() {
        assertEquals("true", GlueRendering.eventGuardOf(NotificationSupport.guardTerms(null)));
        assertEquals("true", GlueRendering.eventGuardOf(NotificationSupport.guardTerms("  ")));
        assertEquals("java.util.Objects.equals(entity.Status, \"APPROVED\")",
                GlueRendering.eventGuardOf(NotificationSupport.guardTerms("status == 'APPROVED'")));
        assertEquals("!java.util.Objects.equals(entity.Status, \"CLOSED\")",
                GlueRendering.eventGuardOf(NotificationSupport.guardTerms("status != 'CLOSED'")));
        assertEquals("true", GlueRendering.eventGuardOf(NotificationSupport.guardTerms("amount > 10 and status == 'X'")));
    }
}
