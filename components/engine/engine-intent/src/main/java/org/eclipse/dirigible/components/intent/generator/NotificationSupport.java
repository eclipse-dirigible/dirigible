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
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.dirigible.components.ide.template.service.model.JavaLiterals;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.FieldIntent;
import org.eclipse.dirigible.components.intent.model.NotificationIntent;
import org.eclipse.dirigible.components.intent.model.RelationIntent;
import org.eclipse.dirigible.components.intent.model.SeedIntent;

/**
 * Translates a {@link NotificationIntent}'s author-facing fields into the Java the generated
 * {@code @Listener} pastes in. Kept free of Spring/IO so the tricky bits are unit-tested directly.
 *
 * <p>
 * A value or {@code {placeholder}} is one of: a <b>reserved link token</b> ({@code appUrl} - the
 * application's external base URL, see {@link #APP_URL_TOKEN}; {@code recordUrl} / {@code inboxUrl}
 * - the ready-made deep links, see {@link #RECORD_URL_TOKEN}), a <b>direct field</b> of the event
 * entity (rendered {@code entity.<PascalField>}), or a <b>relation path</b> ending at a field
 * ({@code relation.field}, {@code subscription.customer.name}): every segment but the last names a
 * {@code manyToOne} / {@code oneToOne} relation - the first of the entity the message is about,
 * each further one of the previous segment's target - and the last is a field of the last target.
 * There is no depth limit; a cross-model relation may only be the last relation segment, its target
 * being a projection without relations (see {@link ToOneWalk}). The listener loads each distinct
 * relation prefix once by FK id, null-guarded, into a local named after the prefix's segments
 * joined by {@code _} - so a one-hop path loads into a local named after the relation, as it always
 * did. A notify <b>plan</b> walks the whole chain; the {@link #resolver} other call sites use (a
 * declared {@code payload:}, a report {@code bind:}, a create-from {@code map:}) keeps one hop. The
 * {@code when} guard is one {@code <Property> ==|!= <literal>} comparison over the record's own
 * properties - or the list form meaning their AND - read into neutral terms against the property's
 * declared type by {@link CheckSupport#conditionTerms} where the entity is known; see
 * {@link #guardTerms(Object, EntityIntent, Map)}.
 *
 * <p>
 * Inside a <b>fan-out</b> the entity every bare path resolves against is the ROW; a placeholder
 * (never the recipient) reaches the record the rows hang off through the explicit
 * {@link NotifySupport#RECORD_SCOPE} prefix - {@code {record.<field>}}.
 */
public final class NotificationSupport {

    private static final Pattern PATH = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*)*");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*)*)\\}");
    /**
     * The opening of a conditional block of a message text (#9252), {@code {#if <condition>}} - the
     * condition as {@code MailTexts} reads it at send time, so the name of the outcome the generated
     * code passes is the one the renderer looks up.
     */
    /**
     * A block's opening tag; its condition is group 1, trimmed - the key MailTexts looks it up by. One
     * whitespace then anything but a brace, so the regex cannot share a run of spaces between its
     * parts.
     */
    private static final Pattern CONDITION = Pattern.compile("\\{#if\\s([^{}]*)\\}");
    private static final Pattern SIMPLE_COMPARISON = Pattern.compile("\\s*([A-Za-z_][A-Za-z0-9_]*)\\s*(==|!=)\\s*(.+?)\\s*");

    /**
     * The reserved {@code {appUrl}} placeholder name - a config-backed token, not an entity field or
     * relation. Resolves to the application's external base URL ({@link DirigibleConfig#APP_BASE_URL},
     * tenant-overridable, else {@link DirigibleConfig#HOST}; see the SDK's
     * {@code Configurations.appBaseUrl()}), so a body can compose a deep link by hand, e.g.
     * {@code "Review it here: {appUrl}/orders/{id}"}. Deliberately supplies only the origin - the
     * concrete per-entity route is the template layer's knowledge, not the intent layer's (see the
     * engine-intent guide's path-agnostic rule), so the author appends the rest of the path as plain
     * text and other placeholders.
     * <p>
     * Resolved per dispatch inside the sending tenant's own configuration scope - the generated
     * listener (via {@code ListenerClassConsumer}) loads that tenant's overrides before invoking the
     * handler, the same way {@code TenantConfigurationInitFilter} does for HTTP requests, so a tenant
     * override of {@code DIRIGIBLE_APP_BASE_URL} takes effect here, falling back to the global value
     * and then to {@code DIRIGIBLE_HOST} (#7843) - an instance that sets only its host still mails
     * absolute links.
     */
    public static final String APP_URL_TOKEN = "appUrl";

    /** The Java expression {@link #APP_URL_TOKEN} resolves to. */
    private static final String APP_URL_EXPRESSION = "org.eclipse.dirigible.sdk.core.Configurations.appBaseUrl()";

    /**
     * The reserved {@code {recordUrl}} placeholder name - the ready-made deep link to the record the
     * message is about ("you have an approval waiting" is useless without one), where
     * {@link #APP_URL_TOKEN} supplies only the origin and leaves the author to type the route by hand.
     * <p>
     * It resolves to a bare Java identifier, not to an expression: the local is <b>declared by the
     * events template</b>, which is the layer that knows the generated application's routes. The intent
     * layer contributes only model facts - the entity and its key property, carried in the glue as
     * {@code recordUrlEntity} / {@code recordUrlKeyProperty} - so the path-agnostic rule holds (see the
     * engine-intent guide) and a change to the generated app's URL layout is a template change alone.
     * <p>
     * Inside a fan-out it links the <b>row</b>, like every other bare path: the row is what that
     * message is about. The anchor record is reachable for VALUES through {@code {record.<field>}}, but
     * not as a link - a fan-out that wants to point at its anchor should say so with {@code {appUrl}}.
     */
    public static final String RECORD_URL_TOKEN = "recordUrl";

    /**
     * The reserved {@code {inboxUrl}} placeholder name - the deep link to the recipient's process
     * Inbox, the other half of "a notification cannot carry a link to the record or task". Declared by
     * the events template exactly like {@link #RECORD_URL_TOKEN}, and needing no model facts at all.
     */
    public static final String INBOX_URL_TOKEN = "inboxUrl";

    /**
     * The reserved {@code {shareUrl}} placeholder name (#8616) - a share link to the issued copy of the
     * record the message is about, minted at send time exactly as a user's Share action mints one, for
     * the reader who has no account. Like {@link #RECORD_URL_TOKEN} it resolves to a bare identifier:
     * the events template mints the link into that local once per message, after the recipient is
     * known, and the generated repository of the entity's {@code share:} decides whether it may exist.
     * A text placeholder only - a recipient is a mailbox, and a link is no address.
     */
    public static final String SHARE_URL_TOKEN = "shareUrl";

    /**
     * The {@code escalation.<field>} scope - the level a schedule's days-past-due ladder placed the row
     * at (issue #7276), reachable from the message text so the wording can differ per level ("a
     * friendly reminder" at the first, "final notice before collection" at the last). It is also the
     * NAME of the local the generated job holds that level in, which is what keeps the rendered access
     * and the declaration in step.
     *
     * <p>
     * Placeholders only, exactly like {@link NotifySupport#RECORD_SCOPE}: a recipient is a person, and
     * a ladder of settings has no mailbox. One field of the level, never a walk on - a second hop would
     * be a load per message, and the composed value belongs on the level itself.
     */
    public static final String ESCALATION_LOCAL = "escalation";

    /**
     * The {@code @config:KEY} prefix a recipient may carry instead of an address (issue #7385) - the
     * same authoring sugar an integration's {@code url:} and a declared payload value already take. The
     * mailbox an operations notice goes to differs per environment, so the model names the
     * configuration KEY and the address is read at send time; without it the address had to be
     * hard-coded and the model became environment-specific.
     */
    public static final String CONFIG_PREFIX = "@config:";

    /** The Java expression a {@link #CONFIG_PREFIX} recipient resolves to, less the quoted key. */
    private static final String CONFIG_EXPRESSION = "org.eclipse.dirigible.sdk.core.Configurations.get(";

    /**
     * The {@code @var:<name>} prefix a recipient may carry on a process step's notify block (issue
     * #7935) - a declared process variable an earlier step computed, such as the approvers of a
     * document, which no field of the record carries. The parser admits it only there, and only for a
     * var the step lists in {@code uses:}, so the rendered read always has an {@code execution} to
     * read.
     */
    public static final String VAR_PREFIX = "@var:";

    /** The Java expression a {@link #VAR_PREFIX} recipient resolves to, less the quoted name. */
    private static final String VAR_EXPRESSION = "(String) execution.getVariable(";

    /**
     * The call an interpolated value of an {@code html:} alternative is wrapped in, less the argument
     * and the closing parenthesis. Fully qualified for the same reason as {@link #CONFIG_EXPRESSION}.
     */
    private static final String HTML_ESCAPE_EXPRESSION = "org.eclipse.dirigible.sdk.mail.Html.escape(";

    /**
     * The call a translated subject or body is rendered as (#8787, #9252), less its arguments: the
     * catalog text of the delivery language, else the authored one, its conditional blocks decided and
     * its placeholders interpolated after translation, so a translation may move both.
     */
    private static final String TEXT_EXPRESSION = "org.eclipse.dirigible.sdk.mail.MailTexts.text(";

    /**
     * The call a translated marked-up alternative is rendered as: {@link #TEXT_EXPRESSION}, with every
     * interpolated value HTML-escaped at send time.
     */
    private static final String HTML_EXPRESSION = "org.eclipse.dirigible.sdk.mail.MailTexts.html(";

    /** The call a {@code {#if <path>}} condition tests its value with, less the argument. */
    private static final String PRESENT_EXPRESSION = "org.eclipse.dirigible.sdk.mail.MailTexts.present(";

    /**
     * The prefix of the parameter a condition's outcome is passed under -
     * {@code MailTexts.CONDITION_PREFIX}.
     */
    private static final String CONDITION_PARAMETER_PREFIX = "#if ";

    /**
     * The local a translated text reads its delivery language from - declared by the events template,
     * like the deep links: the language of {@code language:} / {@code languageFrom:} when declared (the
     * one an attachment renders in), else the application language.
     */
    static final String LANGUAGE_LOCAL = "language";

    private NotificationSupport() {}

    /**
     * A to-one relation the listener must load before building the message. A cross-model relation
     * ({@code crossModel} true) points at an entity owned by another model, so the generated listener
     * imports the OWNER's {@code targetModel}/{@code targetProject} generated Entity/Repository (the
     * same registry-wide-compile mechanism the relation links / personal assignee use), not this
     * project's. {@code source} is the local the foreign key is read off: the record itself
     * ({@link NotifySupport#ENTITY_LOCAL}) for a first hop, the previous prefix's local for a further
     * hop of a relation path.
     */
    public record RelationLoad(String local, String targetEntity, String targetPerspective, String fkProperty, boolean crossModel,
            String targetModel, String targetProject, String source) {

        /** A load read off the record itself - every load but a further hop of a relation path. */
        public RelationLoad(String local, String targetEntity, String targetPerspective, String fkProperty, boolean crossModel,
                String targetModel, String targetProject) {
            this(local, targetEntity, targetPerspective, fkProperty, crossModel, targetModel, targetProject, NotifySupport.ENTITY_LOCAL);
        }
    }

    /**
     * The glue projection of a set of relation loads - the shape every consuming template iterates
     * ({@code local} / {@code targetEntity} / {@code targetPerspective} / {@code fkProperty} plus the
     * cross-model coordinates the generation pipeline turns into the OWNER-package import). Kept beside
     * the record so the two cannot drift.
     *
     * @param resolved the loads, in first-use order
     * @return one map per load
     */
    public static List<Map<String, Object>> loadFields(List<RelationLoad> resolved) {
        List<Map<String, Object>> loads = new ArrayList<>();
        for (RelationLoad load : resolved) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("local", load.local());
            entry.put("targetEntity", load.targetEntity());
            entry.put("targetPerspective", load.targetPerspective());
            entry.put("fkProperty", load.fkProperty());
            // Cross-model recipient/placeholder: the owner's model alias + project drive the OWNER-package
            // import in the generated listener/job (the generation pipeline picks the gen folder from these).
            entry.put("crossModel", load.crossModel());
            entry.put("targetModel", load.targetModel());
            entry.put("targetProject", load.targetProject());
            // Carried only for a further hop of a relation path, so a load read off the record - every
            // load there was before relation paths - projects exactly as it always did.
            if (!NotifySupport.ENTITY_LOCAL.equals(load.source())) {
                entry.put("source", load.source());
            }
            loads.add(entry);
        }
        return loads;
    }

    /**
     * Resolves a cross-model to-one relation's target facts so a {@code relation.field} recipient or
     * placeholder can reference an entity owned by another model. The lookup performs the IO (reads the
     * owner's {@code .model} via {@code CrossModelSupport}); {@code NotificationSupport} stays free of
     * Spring/IO so its path logic remains directly unit-testable. Returns {@code null} when the
     * relation is not a resolvable cross-model target.
     */
    @FunctionalInterface
    public interface CrossModelLookup {
        CrossModelTarget resolve(RelationIntent relation);
    }

    /**
     * The facts about a cross-model relation target a notification needs: the owner perspective and
     * project/alias (to import the owner's generated Entity/Repository) plus its property names
     * (PascalCase) to validate the referenced field. A {@code null} {@code propertyNames} means "not
     * validated" (a naming-convention fallback) - the caller then trusts the authored field.
     */
    public record CrossModelTarget(String perspectiveName, String project, String modelAlias, java.util.Set<String> propertyNames) {
    }

    /**
     * The translated, ready-to-render shape of a notification. The two {@code uses*} flags report which
     * template-declared deep-link locals the expressions reference, so a generated handler declares
     * only the links its message actually uses. The guard travels as the NEUTRAL terms the glue carries
     * (issue #7425) - empty for no guard - and the template layer renders the Java boolean.
     * {@code htmlExpression} is the block's marked-up alternative with every interpolated value
     * HTML-escaped, or {@code null} when none is declared. {@code ccExpression} / {@code bccExpression}
     * are the copy recipients, {@code null} when not authored, and {@code usesVariables} reports a
     * recipient read off the process instance ({@link #VAR_PREFIX}), which needs the step's
     * {@code execution} in scope. {@code usesShareUrl} reports a {@link #SHARE_URL_TOKEN} the template
     * must mint.
     */
    public record Plan(List<RelationLoad> loads, List<Map<String, Object>> guardTerms, String toExpression, String ccExpression,
            String bccExpression, String subjectExpression, String bodyExpression, String htmlExpression, boolean usesRecordUrl,
            boolean usesInboxUrl, boolean usesVariables, boolean usesShareUrl) {
    }

    /**
     * The <b>lifecycle</b> half of the event axis only - a notification bound to a process step
     * ({@link StepEventSupport}) has no lifecycle kind and yields {@code null} here.
     *
     * @param notification the notification
     * @return the lifecycle event kind it binds to, or {@code null}
     */
    public static String eventKind(NotificationIntent notification) {
        return EventBinding.kind(notification.getEvent());
    }

    /**
     * The <b>lifecycle</b> half of the event axis only - use
     * {@link StepEventSupport#eventEntity(org.eclipse.dirigible.components.intent.model.IntentModel, Map)}
     * to resolve a binding of either axis (a step event is about the process's trigger entity).
     *
     * @param notification the notification
     * @return the entity named by the bound lifecycle event, or {@code null}
     */
    public static String eventEntity(NotificationIntent notification) {
        return EventBinding.entity(notification.getEvent());
    }

    /**
     * The per-operation topic suffix the Java DAO publishes to: create uses the unsuffixed base topic,
     * update/delete use {@code -updated}/{@code -deleted}.
     *
     * @param eventKind the lifecycle event kind
     * @return the topic suffix, possibly empty
     */
    public static String topicSuffix(String eventKind) {
        return EventBinding.topicSuffix(eventKind);
    }

    /**
     * Build the full translation plan for a notification against its event entity.
     *
     * @param notification the notification
     * @param eventEntity the entity whose event fires it
     * @param byName all entities by name (to resolve relation targets)
     * @param compositionParents composition-parent map (to resolve a target's perspective)
     * @return the plan, or {@code null} if a {@code relation.field} in {@code to} cannot be resolved (a
     *         bad recipient is fatal; the caller skips the notification)
     */
    public static Plan plan(NotificationIntent notification, EntityIntent eventEntity, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents) {
        return plan(notification, eventEntity, byName, compositionParents, null);
    }

    /**
     * Build the full translation plan, resolving cross-model {@code relation.field} paths through the
     * given {@code crossModel} lookup (pass {@code null} to keep the local-only behavior, e.g. in unit
     * tests).
     *
     * @param notification the notification
     * @param eventEntity the entity whose event fires it
     * @param byName all LOCAL entities by name (to resolve same-model relation targets)
     * @param compositionParents composition-parent map (to resolve a target's perspective)
     * @param crossModel resolver for a cross-model relation's owner facts, or {@code null}
     * @return the plan, or {@code null} if the {@code to} recipient cannot be resolved
     */
    public static Plan plan(NotificationIntent notification, EntityIntent eventEntity, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, CrossModelLookup crossModel) {
        return plan(notification, eventEntity, null, byName, compositionParents, crossModel);
    }

    /**
     * The same translation with an escalation LADDER in scope: the message text may read one field of
     * the level a schedule's {@code escalate:} placed the row at, through {@code {escalation.<field>}}
     * (issue #7276). Pass {@code null} for the ladder everywhere an escalation cannot apply - a
     * placeholder then stays unresolvable and degrades to its own literal text, as every unknown
     * placeholder does.
     *
     * @param notification the notification
     * @param eventEntity the entity whose event fires it
     * @param escalation the escalation ladder entity, or {@code null}
     * @param byName all LOCAL entities by name (to resolve same-model relation targets)
     * @param compositionParents composition-parent map (to resolve a target's perspective)
     * @param crossModel resolver for a cross-model relation's owner facts, or {@code null}
     * @return the plan, or {@code null} if the {@code to} recipient cannot be resolved
     */
    public static Plan plan(NotificationIntent notification, EntityIntent eventEntity, EntityIntent escalation,
            Map<String, EntityIntent> byName, Map<String, String> compositionParents, CrossModelLookup crossModel) {
        return plan(notification, eventEntity, escalation, byName, compositionParents, crossModel, null, List.of());
    }

    /**
     * The same translation with the texts resolved through the model catalog (#8787): the subject, body
     * and marked-up alternative become catalog messages under {@code messageKey} ({@code .subject} /
     * {@code .body} / {@code .html}), resolved in the delivery language the generated code holds in
     * {@link #LANGUAGE_LOCAL}, the authored text being the default.
     *
     * @param notification the notification
     * @param eventEntity the entity whose event fires it
     * @param escalation the escalation ladder entity, or {@code null}
     * @param byName all LOCAL entities by name (to resolve same-model relation targets)
     * @param compositionParents composition-parent map (to resolve a target's perspective)
     * @param crossModel resolver for a cross-model relation's owner facts, or {@code null}
     * @param messageKey the fully qualified catalog key of the block's texts, or {@code null} to
     *        concatenate them as authored
     * @param seeds the model's seeds, the ids a {@code {#if Status == NAME}} block's status name stands
     *        for
     * @return the plan, or {@code null} if the {@code to} recipient cannot be resolved
     */
    public static Plan plan(NotificationIntent notification, EntityIntent eventEntity, EntityIntent escalation,
            Map<String, EntityIntent> byName, Map<String, String> compositionParents, CrossModelLookup crossModel, String messageKey,
            Collection<SeedIntent> seeds) {
        Object when = notification.getEvent()
                                  .get("when");
        Resolver resolver = new Resolver(eventEntity, null, escalation, byName, compositionParents, crossModel, true, messageKey, seeds);
        String recipient = resolver.value(notification.getTo());
        String ccExpression = isBlank(notification.getCc()) ? null : resolver.value(notification.getCc());
        String bccExpression = isBlank(notification.getBcc()) ? null : resolver.value(notification.getBcc());
        if (recipient == null || !isBlank(notification.getCc()) && ccExpression == null
                || !isBlank(notification.getBcc()) && bccExpression == null) {
            return null; // an unresolvable recipient relation.field - skip rather than email garbage
        }
        // Rendered BEFORE the loads are read: a placeholder is what registers most relation loads, and an
        // argument list evaluated left to right would snapshot the loads before the text added any.
        String subjectExpression = resolver.message(notification.getSubject(), "subject");
        String bodyExpression = resolver.message(notification.getBody(), "body");
        String htmlExpression = resolver.html(notification.getHtml());
        return new Plan(resolver.loads(), guardTerms(when, eventEntity, byName), recipient, ccExpression, bccExpression, subjectExpression,
                bodyExpression, htmlExpression, resolver.usesRecordUrl(), resolver.usesInboxUrl(), resolver.usesVariables(),
                resolver.usesShareUrl());
    }

    /**
     * Build the translation plan from the raw recipient / subject / body / guard, against the entity
     * the message is about. This is the entry point for every embedded <b>notify block</b> - a
     * {@code transitions[].notify}, a {@code serviceTask}'s {@code args.notify} - where there is no
     * event map because the call site itself IS the event.
     *
     * @param to the recipient: an {@code @config:KEY} reference, a literal address, a direct field, or
     *        a relation path ({@code relation.field}, {@code a.b.field})
     * @param subject the subject, with {@code {field}} / {@code {relation.field}} placeholders
     * @param body the body, with the same placeholders
     * @param when an optional guard - a comparison, a list of them, or {@code null} for none
     * @param entity the entity the message is about (its fields back the paths)
     * @param byName all LOCAL entities by name (to resolve same-model relation targets)
     * @param compositionParents composition-parent map (to resolve a target's perspective)
     * @param crossModel resolver for a cross-model relation's owner facts, or {@code null}
     * @return the plan, or {@code null} if the recipient cannot be resolved
     */
    public static Plan plan(String to, String subject, String body, Object when, EntityIntent entity, Map<String, EntityIntent> byName,
            Map<String, String> compositionParents, CrossModelLookup crossModel) {
        return plan(to, subject, body, when, entity, null, byName, compositionParents, crossModel);
    }

    /**
     * Build the translation plan of a <b>fan-out</b> notify block: {@code entity} is the ROW every bare
     * path resolves against, and {@code anchor} is the record the rows hang off, reachable only through
     * the explicit {@code {record.<field>}} scope (see {@link NotifySupport#RECORD_SCOPE}). The
     * recipient may not be record-scoped - a fan-out sends to its rows - so a record-scoped {@code to}
     * stays unresolvable and the caller drops the block instead of mailing one address N times.
     *
     * @param to the recipient: an {@code @config:KEY} reference, a literal address, a direct field, or
     *        a relation path ({@code relation.field}, {@code a.b.field})
     * @param subject the subject, with {@code {field}} / {@code {relation.field}} /
     *        {@code {record.field}} placeholders
     * @param body the body, with the same placeholders
     * @param when an optional guard - a comparison, a list of them, or {@code null} for none
     * @param entity the entity the message is about (a fan-out's row)
     * @param anchor the fan-out's anchor record, or {@code null} outside a fan-out
     * @param byName all LOCAL entities by name (to resolve same-model relation targets)
     * @param compositionParents composition-parent map (to resolve a target's perspective)
     * @param crossModel resolver for a cross-model relation's owner facts, or {@code null}
     * @return the plan, or {@code null} if the recipient cannot be resolved
     */
    public static Plan plan(String to, String subject, String body, Object when, EntityIntent entity, EntityIntent anchor,
            Map<String, EntityIntent> byName, Map<String, String> compositionParents, CrossModelLookup crossModel) {
        return plan(to, subject, body, null, when, entity, anchor, byName, compositionParents, crossModel);
    }

    /**
     * The fan-out translation plan of a notify block that may carry an {@code html:} alternative
     * (dirigible #7488), resolved through the same resolver as the body so both parts read the same
     * values and register the same relation loads.
     *
     * @param to the recipient
     * @param subject the subject
     * @param body the plain-text body
     * @param html the marked-up alternative, or {@code null} for a plain-text message
     * @param when an optional guard - a comparison, a list of them, or {@code null} for none
     * @param entity the entity the message is about (a fan-out's row)
     * @param anchor the fan-out's anchor record, or {@code null} outside a fan-out
     * @param byName all LOCAL entities by name (to resolve same-model relation targets)
     * @param compositionParents composition-parent map (to resolve a target's perspective)
     * @param crossModel resolver for a cross-model relation's owner facts, or {@code null}
     * @return the plan, or {@code null} if the recipient cannot be resolved
     */
    public static Plan plan(String to, String subject, String body, String html, Object when, EntityIntent entity, EntityIntent anchor,
            Map<String, EntityIntent> byName, Map<String, String> compositionParents, CrossModelLookup crossModel) {
        return plan(to, null, null, subject, body, html, when, entity, anchor, byName, compositionParents, crossModel);
    }

    /**
     * The fan-out translation plan of a notify block that may also carry copy recipients (issue #7935).
     * {@code cc} / {@code bcc} resolve exactly like {@code to} - per ROW inside a fan-out - and an
     * unresolvable one drops the block for the same reason an unresolvable {@code to} does.
     *
     * @param to the recipient, may be blank when a copy recipient is authored
     * @param cc the copy recipient, or {@code null}
     * @param bcc the blind-copy recipient, or {@code null}
     * @param subject the subject
     * @param body the plain-text body
     * @param html the marked-up alternative, or {@code null} for a plain-text message
     * @param when an optional guard - a comparison, a list of them, or {@code null} for none
     * @param entity the entity the message is about (a fan-out's row)
     * @param anchor the fan-out's anchor record, or {@code null} outside a fan-out
     * @param byName all LOCAL entities by name (to resolve same-model relation targets)
     * @param compositionParents composition-parent map (to resolve a target's perspective)
     * @param crossModel resolver for a cross-model relation's owner facts, or {@code null}
     * @return the plan, or {@code null} if a recipient cannot be resolved
     */
    public static Plan plan(String to, String cc, String bcc, String subject, String body, String html, Object when, EntityIntent entity,
            EntityIntent anchor, Map<String, EntityIntent> byName, Map<String, String> compositionParents, CrossModelLookup crossModel) {
        return plan(to, cc, bcc, subject, body, html, when, entity, anchor, byName, compositionParents, crossModel, null, List.of());
    }

    /**
     * The fan-out translation plan of a notify block with its texts resolved through the model catalog
     * (#8787) under {@code messageKey}, as
     * {@link #plan(NotificationIntent, EntityIntent, EntityIntent, Map, Map, CrossModelLookup, String, Collection)}
     * does for a notification.
     *
     * @param to the recipient, may be blank when a copy recipient is authored
     * @param cc the copy recipient, or {@code null}
     * @param bcc the blind-copy recipient, or {@code null}
     * @param subject the subject
     * @param body the plain-text body
     * @param html the marked-up alternative, or {@code null} for a plain-text message
     * @param when an optional guard - a comparison, a list of them, or {@code null} for none
     * @param entity the entity the message is about (a fan-out's row)
     * @param anchor the fan-out's anchor record, or {@code null} outside a fan-out
     * @param byName all LOCAL entities by name (to resolve same-model relation targets)
     * @param compositionParents composition-parent map (to resolve a target's perspective)
     * @param crossModel resolver for a cross-model relation's owner facts, or {@code null}
     * @param messageKey the fully qualified catalog key of the block's texts, or {@code null} to
     *        concatenate them as authored
     * @param seeds the model's seeds, the ids a {@code {#if Status == NAME}} block's status name stands
     *        for
     * @return the plan, or {@code null} if a recipient cannot be resolved
     */
    public static Plan plan(String to, String cc, String bcc, String subject, String body, String html, Object when, EntityIntent entity,
            EntityIntent anchor, Map<String, EntityIntent> byName, Map<String, String> compositionParents, CrossModelLookup crossModel,
            String messageKey, Collection<SeedIntent> seeds) {
        Resolver resolver = new Resolver(entity, anchor, null, byName, compositionParents, crossModel, true, messageKey, seeds);
        String recipient = resolver.value(to);
        String ccExpression = isBlank(cc) ? null : resolver.value(cc);
        String bccExpression = isBlank(bcc) ? null : resolver.value(bcc);
        if (recipient == null || !isBlank(cc) && ccExpression == null || !isBlank(bcc) && bccExpression == null) {
            return null; // an unresolvable recipient relation.field - skip rather than email garbage
        }
        String subjectExpression = resolver.message(subject, "subject");
        String bodyExpression = resolver.message(body, "body");
        String htmlExpression = resolver.html(html);
        return new Plan(resolver.loads(), guardTerms(when, entity, byName), recipient, ccExpression, bccExpression, subjectExpression,
                bodyExpression, htmlExpression, resolver.usesRecordUrl(), resolver.usesInboxUrl(), resolver.usesVariables(),
                resolver.usesShareUrl());
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /**
     * Read a {@code when} guard into the NEUTRAL terms the glue carries (issue #7425), UNTYPED: the
     * scalar comparison {@code field == 'literal'} / {@code field != 'literal'} on a direct field, or a
     * LIST of them - an implicit AND (dirigible #6957). Each term names the record's property, whether
     * the comparison is an equality, and the literal with the type its own spelling says - a quoted or
     * unrecognised text is a string, a number a {@code number}, {@code true} / {@code false} a boolean.
     * A term that does not parse contributes nothing, exactly as it always did, so a list is never
     * stricter than what its author could say with scalars; blank or absent yields no term at all,
     * which the template layer renders as {@code true}.
     *
     * @param when the guard - a comparison string, a list of them, or {@code null}
     * @return the terms, empty for no guard
     */
    public static List<Map<String, Object>> guardTerms(Object when) {
        List<Map<String, Object>> terms = new java.util.ArrayList<>();
        for (String term : CheckSupport.terms(when)) {
            Matcher matcher = SIMPLE_COMPARISON.matcher(term);
            if (!matcher.matches()) {
                continue;
            }
            String literal = matcher.group(3)
                                    .trim();
            boolean quoted = literal.length() >= 2
                    && (literal.startsWith("'") && literal.endsWith("'") || literal.startsWith("\"") && literal.endsWith("\""));
            String value = quoted ? literal.substring(1, literal.length() - 1) : literal;
            String type = quoted ? "string"
                    : value.matches("-?\\d+(\\.\\d+)?") ? "number" : "true".equals(value) || "false".equals(value) ? "boolean" : "string";
            // The same keys, in the same order, a typed term carries (CheckSupport.term) - one shape for
            // the template layer to render, whichever reader produced it.
            Map<String, Object> read = new java.util.LinkedHashMap<>();
            read.put("owner", CheckSupport.RECORD);
            read.put("property", IntentNaming.pascalCase(matcher.group(1)));
            read.put("equal", "==".equals(matcher.group(2)));
            read.put("type", type);
            read.put("value", value);
            read.put("numericKey", false);
            terms.add(read);
        }
        return terms;
    }

    /**
     * A {@code when} guard read against the guarded property's DECLARED type - the form every guard of
     * the declarative glue event axis takes (issue #7289), where the parser holds the guard to the same
     * closed grammar a {@code requiredWhen} condition is held to.
     *
     * <p>
     * The typed reading is the point. An untyped guard quotes whatever it cannot recognise, so
     * {@code Status == ISSUED} - the natural authoring of a status guard, with the name resolved to its
     * seed id before the typed mapping - used to compare the integer status FK with a string and never
     * hold: the mail never went out, the departure never left, and parse, generation, compile and
     * publish were all green. A to-one's key is compared numerically because its width is not knowable
     * here; see {@link CheckSupport#conditionTerms}.
     *
     * <p>
     * When the condition does not read - which for a glue guard the parser has already refused, and for
     * a call site with no entity to read the types off (a cross-model schedule row) it cannot know -
     * the untyped {@link #guardTerms(Object)} answers instead, so nothing that renders today stops
     * rendering.
     *
     * @param when the guard - a comparison string, a list of them, or {@code null}
     * @param entity the entity the guard is read off, or {@code null} when it is not resolvable
     * @param byName the local entities by name (a to-one's key type comes from its target)
     * @return the terms, empty for no guard
     */
    public static List<Map<String, Object>> guardTerms(Object when, EntityIntent entity, Map<String, EntityIntent> byName) {
        List<Map<String, Object>> typed = CheckSupport.conditionTerms(entity, byName, when);
        return typed == null ? guardTerms(when) : typed;
    }

    static String quote(String value) {
        return "\"" + JavaLiterals.escape(value) + "\"";
    }

    /**
     * A resolver over one entity, for a caller that needs the path vocabulary on its own terms - the
     * declared {@code payload:} of an outward-facing entry ({@link PayloadSupport}), which classifies
     * its own value forms but must resolve a field / one-hop {@code relation.field} exactly the way a
     * notification does, and accumulate the same relation loads. It resolves ONE hop: a longer relation
     * path is a notify path only, and is unresolvable here.
     *
     * @param entity the entity the paths resolve against
     * @param byName all LOCAL entities by name
     * @param compositionParents composition-parent map (to resolve a target's perspective)
     * @param crossModel resolver for a cross-model relation's owner facts, or {@code null}
     * @return a fresh resolver
     */
    static Resolver resolver(EntityIntent entity, Map<String, EntityIntent> byName, Map<String, String> compositionParents,
            CrossModelLookup crossModel) {
        return new Resolver(entity, null, null, byName, compositionParents, crossModel, false, null, List.of());
    }

    /** Resolves values/text against the event entity, accumulating the relation loads they require. */
    static final class Resolver {

        private final EntityIntent entity;
        private final EntityIntent anchor;
        private final EntityIntent escalation;
        private final Map<String, EntityIntent> byName;
        private final Map<String, String> compositionParents;
        private final Set<String> settingEntities;
        private final CrossModelLookup crossModel;
        private final boolean walksChains;
        /** The catalog key a block's texts are resolved under, or {@code null} to concatenate them. */
        private final String messageKey;
        /** The model's seeds, which a block condition's status name is looked up in. */
        private final Collection<SeedIntent> seeds;
        private final Map<String, RelationLoad> loads = new LinkedHashMap<>();
        /** The relation prefix each registered local loads, to refuse a second prefix landing on it. */
        private final Map<String, String> prefixByLocal = new LinkedHashMap<>();
        private boolean usesRecordUrl;
        private boolean usesInboxUrl;
        private boolean usesVariables;
        private boolean usesShareUrl;

        Resolver(EntityIntent entity, EntityIntent anchor, EntityIntent escalation, Map<String, EntityIntent> byName,
                Map<String, String> compositionParents, CrossModelLookup crossModel, boolean walksChains, String messageKey,
                Collection<SeedIntent> seeds) {
            this.entity = entity;
            this.anchor = anchor;
            this.escalation = escalation;
            this.byName = byName;
            this.compositionParents = compositionParents;
            this.settingEntities = IntentEntities.settingEntities(byName.values());
            this.crossModel = crossModel;
            this.walksChains = walksChains;
            this.messageKey = messageKey;
            this.seeds = seeds;
        }

        List<RelationLoad> loads() {
            return new ArrayList<>(loads.values());
        }

        boolean usesRecordUrl() {
            return usesRecordUrl;
        }

        boolean usesInboxUrl() {
            return usesInboxUrl;
        }

        boolean usesVariables() {
            return usesVariables;
        }

        boolean usesShareUrl() {
            return usesShareUrl;
        }

        /**
         * A single value (a {@code to} / {@code cc} / {@code bcc} recipient): an {@code @config:KEY}
         * reference, an {@code @var:<name>} process variable, a literal, a direct field, or a
         * relation.field.
         */
        String value(String raw) {
            if (raw == null || raw.isBlank()) {
                return "null";
            }
            String trimmed = raw.trim();
            if (trimmed.startsWith(CONFIG_PREFIX)) {
                // Read at send time, inside the sending tenant's configuration scope, exactly as
                // {appUrl} is. Fully qualified because the expression lands in four different events
                // templates and not all of them import the facade.
                return CONFIG_EXPRESSION + quote(trimmed.substring(CONFIG_PREFIX.length())
                                                        .trim())
                        + ")";
            }
            if (trimmed.startsWith(VAR_PREFIX)) {
                // Read off the running process instance - the value an earlier step produced. Matched
                // before the literal-address rule below, which would otherwise quote it for its `@`.
                usesVariables = true;
                return VAR_EXPRESSION + quote(trimmed.substring(VAR_PREFIX.length())
                                                     .trim())
                        + ")";
            }
            if (trimmed.contains("@") || !PATH.matcher(trimmed)
                                              .matches()) {
                return quote(trimmed);
            }
            // A record-scoped recipient is deliberately NOT resolved: a fan-out mails its rows, so one
            // record-scoped address would go out once per row. It reads as a relation named `record`
            // and, finding none, drops the block - which the parser has already reported precisely.
            return access(trimmed, false); // null when an unresolvable relation.field
        }

        /**
         * The marked-up alternative into a Java String expression: the authored segments stay literal and
         * every resolved value - the deep links included - is HTML-escaped at send time.
         *
         * @param raw the authored markup, may be {@code null}
         * @return the expression, or {@code null} when no markup was authored
         */
        String html(String raw) {
            if (raw == null) {
                return null;
            }
            return messageKey == null ? text(raw, true) : translated(raw, messageKey + ".html", true);
        }

        /**
         * One plain-text part of a notify block - its subject or body - into a Java String expression: a
         * catalog message under {@code <messageKey>.<part>} when the plan carries a key (#8787), else the
         * text concatenated as authored.
         *
         * @param raw the authored text, may be {@code null}
         * @param part the part's name under the block's key ({@code subject} / {@code body})
         * @return the expression
         */
        String message(String raw, String part) {
            return messageKey == null ? text(raw, false) : translated(raw, messageKey + "." + part, false);
        }

        /**
         * A text resolved through the catalog in the delivery language: the authored text is the default,
         * and every resolvable placeholder becomes a named parameter - once, however often it appears -
         * interpolated after translation, so a translation may reorder them. An unresolvable placeholder is
         * passed no parameter and stays the literal text it always degraded to. The renderer escapes the
         * values of a marked-up alternative itself, after it decided the blocks on the raw ones.
         *
         * <p>
         * Every {@code {#if <condition>}} block's condition becomes a boolean parameter named
         * {@link #CONDITION_PARAMETER_PREFIX} plus the condition as written (#9252), computed here once per
         * condition: the text keeps the condition readable for its translators, and the type rules a
         * {@code when} guard is held to stay at generation. A condition that does not compile is passed no
         * parameter, and the renderer leaves its block out.
         */
        private String translated(String raw, String key, boolean html) {
            if (raw == null || raw.isEmpty()) {
                return "\"\"";
            }
            Map<String, String> params = new LinkedHashMap<>();
            Matcher matcher = PLACEHOLDER.matcher(raw);
            while (matcher.find()) {
                String name = matcher.group(1);
                if (params.containsKey(name)) {
                    continue;
                }
                String access = access(name, true);
                if (access != null) {
                    params.put(name, access);
                }
            }
            Matcher conditions = CONDITION.matcher(raw);
            while (conditions.find()) {
                String authored = conditions.group(1)
                                            .trim();
                String name = CONDITION_PARAMETER_PREFIX + authored;
                if (params.containsKey(name)) {
                    continue;
                }
                String condition = condition(authored);
                if (condition != null) {
                    params.put(name, condition);
                }
            }
            StringBuilder call = new StringBuilder(html ? HTML_EXPRESSION : TEXT_EXPRESSION).append(LANGUAGE_LOCAL)
                                                                                            .append(", ")
                                                                                            .append(quote(key))
                                                                                            .append(", ")
                                                                                            .append(quote(raw));
            params.forEach((name, value) -> call.append(", ")
                                                .append(quote(name))
                                                .append(", ")
                                                .append(value));
            return call.append(")")
                       .toString();
        }

        /**
         * The Java boolean a block's condition compiles to (#9252), or {@code null} when it does not
         * compile - the parser has reported it. Either the comparison a {@code when} guard takes, over a
         * property of the record itself and typed by it, a status NAME standing for its seed id; or a path
         * a placeholder may read, which holds when its value is set.
         */
        private String condition(String raw) {
            CheckSupport.Comparison comparison = CheckSupport.parse(raw);
            if (comparison != null) {
                String term = seededTerm(comparison);
                List<Map<String, Object>> terms = term == null ? null : CheckSupport.conditionTerms(entity, byName, term);
                return terms == null ? null : JavaLiterals.conditionExpression(terms);
            }
            if (!PATH.matcher(raw)
                     .matches()) {
                return null;
            }
            String access = access(raw, true);
            return access == null ? null : PRESENT_EXPRESSION + access + ")";
        }

        /**
         * The comparison with a seeded relation's row NAME read as its seed id, the way the parser's symbol
         * rewrite reads a {@code when} guard's - a notify text is not rewritten, so its translators keep
         * reading the name. Any other comparison is returned as written; {@code null} for a name no seed
         * row carries.
         */
        private String seededTerm(CheckSupport.Comparison comparison) {
            String literal = comparison.literal();
            String written = comparison.property() + (comparison.equal() ? " == " : " != ") + literal;
            RelationIntent relation =
                    CheckSupport.field(entity, comparison.property()) == null ? CheckSupport.toOne(entity, comparison.property()) : null;
            if (relation == null || CheckSupport.isNullTest(comparison) || !Character.isLetter(literal.charAt(0))) {
                return written;
            }
            Integer id = IntentEntities.seededId(IntentEntities.seededIds(seeds, byName.get(relation.getTo())), literal);
            return id == null ? null : comparison.property() + (comparison.equal() ? " == " : " != ") + id;
        }

        private String text(String raw, boolean html) {
            if (raw == null || raw.isEmpty()) {
                return "\"\"";
            }
            List<String> terms = new ArrayList<>();
            Matcher matcher = PLACEHOLDER.matcher(raw);
            int last = 0;
            while (matcher.find()) {
                if (matcher.start() > last) {
                    terms.add(quote(raw.substring(last, matcher.start())));
                }
                String access = access(matcher.group(1), true);
                // An unresolvable placeholder degrades to the literal text rather than failing the build.
                terms.add(access == null ? quote(matcher.group()) : html ? HTML_ESCAPE_EXPRESSION + access + ")" : access);
                last = matcher.end();
            }
            if (last < raw.length()) {
                terms.add(quote(raw.substring(last)));
            }
            if (terms.isEmpty()) {
                return "\"\"";
            }
            if (terms.size() == 1 && !terms.get(0)
                                           .startsWith("\"")) {
                return "\"\" + " + terms.get(0); // force a String result
            }
            return String.join(" + ", terms);
        }

        /**
         * A Java access expression for a {@code field} or {@code relation.field} path, registering the
         * relation load when needed. Returns {@code null} for an unresolvable relation.field.
         *
         * @param path the authored path
         * @param recordScope whether the {@code record.<field>} scope may address the fan-out's anchor here
         *        (placeholders yes, the recipient no)
         */
        String access(String path, boolean recordScope) {
            if (APP_URL_TOKEN.equals(path)) {
                return APP_URL_EXPRESSION;
            }
            // The two deep links are locals the events template declares - the layer that knows the
            // generated routes. Emitting the identifier here is what keeps the route out of the intent
            // layer; the flags tell that template which of them to declare.
            if (RECORD_URL_TOKEN.equals(path)) {
                usesRecordUrl = true;
                return RECORD_URL_TOKEN;
            }
            if (INBOX_URL_TOKEN.equals(path)) {
                usesInboxUrl = true;
                return INBOX_URL_TOKEN;
            }
            if (recordScope && SHARE_URL_TOKEN.equals(path)) {
                usesShareUrl = true;
                return SHARE_URL_TOKEN;
            }
            if (recordScope && escalation != null && path.startsWith(ESCALATION_LOCAL + ".")) {
                // The escalation level this row was placed at, already loaded by the generated job: one
                // field of it, never a walk on - the same rule the anchor scope below states.
                String field = path.substring(ESCALATION_LOCAL.length() + 1);
                if (field.isEmpty() || field.indexOf('.') >= 0 || fieldOf(escalation, field) == null) {
                    return null;
                }
                return ESCALATION_LOCAL + "." + IntentNaming.pascalCase(field);
            }
            if (recordScope && anchor != null && path.startsWith(NotifySupport.RECORD_SCOPE + ".")) {
                // The anchor record of a fan-out, already loaded by the generated code: one field of it,
                // never a walk on (that would need a second load per message, and the composed value
                // belongs in a field of the record).
                String field = path.substring(NotifySupport.RECORD_SCOPE.length() + 1);
                if (field.isEmpty() || field.indexOf('.') >= 0 || fieldOf(anchor, field) == null) {
                    return null;
                }
                return NotifySupport.RECORD_LOCAL + "." + IntentNaming.pascalCase(field);
            }
            String[] segments = path.split("\\.");
            if (segments.length == 1) {
                return "entity." + IntentNaming.pascalCase(path);
            }
            if (segments.length > 2 && !walksChains) {
                return null; // a walk past one hop is a notify path only
            }
            List<String> relations = Arrays.asList(segments)
                                           .subList(0, segments.length - 1);
            String fieldName = segments[segments.length - 1];
            ToOneWalk.Result walk = ToOneWalk.walk(entity, relations, byName);
            if (!walk.resolved()) {
                return null;
            }
            List<ToOneWalk.Link> links = walk.links();
            ToOneWalk.Link last = links.get(links.size() - 1);
            String pascalField = IntentNaming.pascalCase(fieldName);
            // The OWNER's coordinates of a cross-model last relation - only the last relation of a walk can be
            // one (ToOneWalk refuses a segment past it), so they are carried for that load alone.
            String ownerPerspective = "";
            String ownerModel = "";
            String ownerProject = "";
            if (last.crossModel()) {
                // Cross-model last relation (e.g. Customer.email where Customer is owned by another model):
                // resolve the owner's facts through the injected lookup and load from the OWNER's package.
                CrossModelTarget xm = crossModel == null ? null : crossModel.resolve(last.relation());
                if (xm == null) {
                    return null;
                }
                // Validate the field against the owner model when its properties are known; a naming-
                // convention fallback carries null propertyNames - then trust the authored field.
                if (xm.propertyNames() != null && !xm.propertyNames()
                                                     .contains(pascalField)) {
                    return null;
                }
                ownerPerspective = xm.perspectiveName();
                ownerModel = xm.modelAlias();
                ownerProject = xm.project();
            } else if (fieldOf(last.target(), fieldName) == null) {
                return null;
            }
            // Each prefix loads into a local named after its segments joined by `_` - the relation's own
            // name for a first hop. Two prefixes landing on one local (a relation literally named
            // `subscription_customer` beside the walk subscription.customer) would declare it twice.
            for (int i = 0; i < links.size(); i++) {
                String taken = prefixByLocal.get(String.join("_", relations.subList(0, i + 1)));
                if (taken != null && !taken.equals(String.join(".", relations.subList(0, i + 1)))) {
                    return null;
                }
            }
            String source = NotifySupport.ENTITY_LOCAL;
            for (int i = 0; i < links.size(); i++) {
                ToOneWalk.Link link = links.get(i);
                String local = String.join("_", relations.subList(0, i + 1));
                String perspective = link.crossModel() ? ownerPerspective
                        : IntentEntities.resolvePerspective(link.relation()
                                                                .getTo(),
                                compositionParents, settingEntities);
                prefixByLocal.putIfAbsent(local, String.join(".", relations.subList(0, i + 1)));
                // Registered in walk order, so a prefix always precedes its extensions and is loaded once
                // however many paths share it.
                loads.putIfAbsent(local, new RelationLoad(local, link.relation()
                                                                     .getTo(),
                        perspective, IntentNaming.pascalCase(link.segment()), link.crossModel(), link.crossModel() ? ownerModel : "",
                        link.crossModel() ? ownerProject : "", source));
                source = local;
            }
            // The listener loads the last related entity into the local of the whole relation prefix.
            return "(" + source + " == null ? null : " + source + "." + pascalField + ")";
        }

        /**
         * The NEUTRAL reading of a {@code field} or {@code relation.field} path (issue #7425) - a read off
         * the record, or a null-guarded read off the local the relation is loaded into - registering the
         * relation load exactly as {@link #access(String, boolean)} does. The deep-link and scope tokens
         * are placeholders of a message text, not values a mapping copies, so only the two path shapes are
         * read here.
         *
         * @param path the authored path
         * @return the reading, or {@code null} for an unresolvable relation.field
         */
        Map<String, Object> reading(String path) {
            if (access(path, false) == null) {
                return null;
            }
            int dot = path.indexOf('.');
            if (dot < 0) {
                return Readings.read(NotifySupport.ENTITY_LOCAL, IntentNaming.pascalCase(path));
            }
            return Readings.hop(path.substring(0, dot), IntentNaming.pascalCase(path.substring(dot + 1)));
        }

        private static FieldIntent fieldOf(EntityIntent entity, String name) {
            for (FieldIntent field : entity.getFields()) {
                if (name.equals(field.getName())) {
                    return field;
                }
            }
            return null;
        }
    }
}
