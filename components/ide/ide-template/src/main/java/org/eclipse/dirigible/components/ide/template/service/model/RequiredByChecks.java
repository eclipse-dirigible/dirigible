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

import static org.eclipse.dirigible.components.ide.template.service.model.ModelValues.asMaps;
import static org.eclipse.dirigible.components.ide.template.service.model.ModelValues.isTrue;
import static org.eclipse.dirigible.components.ide.template.service.model.ModelValues.str;
import static org.eclipse.dirigible.components.ide.template.service.model.ModelValues.truthy;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The fields a check makes required on every write (dirigible #9626), handed to the pages so they
 * mark such a field and ask for it before the save instead of after the refusal.
 *
 * <p>
 * Two shapes qualify: a {@code requiredWhen} over a property of the record, required while its
 * condition holds, and a {@code forbidWhen} whose only term is {@code <property> == null}, required
 * always. Read off the entity's {@code rowChecks}, so a check gated by a status and a warning never
 * count, and neither does one that reads another record: the page does not hold it.
 */
final class RequiredByChecks {

    /** The type of a condition term asking whether the value is set at all (dirigible #7555). */
    private static final String NULL_TEST = "null";

    private RequiredByChecks() {}

    /**
     * Puts {@code requiredByChecksJs} on every property a check requires: a JavaScript array of
     * {@code { when: record => <boolean>, tkey, message }}. An entry the server may still satisfy
     * itself, or whose message names the record's values, carries no message: it marks the field and
     * leaves the refusal to the server.
     *
     * @param entity the entity, its checks split and its properties processed
     */
    static void resolve(Map<String, Object> entity) {
        for (Map<String, Object> property : asMaps(entity.get("properties"))) {
            if (!isAsked(property)) {
                continue;
            }
            List<String> entries = new ArrayList<>();
            for (Map<String, Object> check : asMaps(entity.get("rowChecks"))) {
                String entry = entry(check, property, entity);
                if (entry != null) {
                    entries.add(entry);
                }
            }
            if (!entries.isEmpty()) {
                property.put("requiredByChecksJs", "[" + String.join(", ", entries) + "]");
            }
        }
    }

    /**
     * Whether the property is an input a marker can be about: not one the model already requires, not a
     * value the application derives, and not a checkbox, whose unticked state is an answer.
     */
    private static boolean isAsked(Map<String, Object> property) {
        return !isTrue(property, "isRequiredProperty") && !isTrue(property, "isCalculatedProperty")
                && !isTrue(property, "isReadOnlyProperty") && !isTrue(property, "followsDerived") && !isTrue(property, "aggregate")
                && !"DOCUMENT_STATUS".equals(str(property, "widgetType")) && !"CHECKBOX".equals(str(property, "widgetType"));
    }

    private static String entry(Map<String, Object> check, Map<String, Object> property, Map<String, Object> entity) {
        if (!str(property, "name").equals(str(check, "field")) || !asMaps(check.get("pathLoads")).isEmpty()) {
            return null;
        }
        List<Map<String, Object>> when = asMaps(check.get("when"));
        String condition;
        boolean known = true;
        if ("requiredWhen".equals(str(check, "kind")) && !when.isEmpty()) {
            for (Map<String, Object> term : when) {
                Map<String, Object> read = ModelParameterProcessor.findProperty(entity, str(term, "property"));
                if (read == null || isWithheld(read)) {
                    return null;
                }
                known &= !isSuppliedByServer(read);
            }
            condition = VisibleWhenLiterals.expression(terms(when), entity, "record");
        } else if ("forbidWhen".equals(str(check, "kind")) && when.size() == 1 && isEmptyTest(when.get(0))) {
            condition = "true";
        } else {
            return null;
        }
        String entry = "{ when: record => " + condition;
        String message = str(check, "message");
        if (message != null && known && asMaps(check.get("messageParams")).isEmpty() && !hasDefault(property)
                && !isSuppliedByServer(property)) {
            entry += ", tkey: '" + JsLiterals.escape(str(check, "messageCatalogKey")) + "', message: '" + JsLiterals.escape(message) + "'";
        }
        return entry + " }";
    }

    /** The check's typed terms as the comparisons a page reads; "not set" is the empty value there. */
    private static List<VisibleWhenLiterals.Term> terms(List<Map<String, Object>> when) {
        List<VisibleWhenLiterals.Term> terms = new ArrayList<>();
        for (Map<String, Object> term : when) {
            String value = NULL_TEST.equals(str(term, "type")) ? "" : str(term, "value");
            terms.add(new VisibleWhenLiterals.Term(str(term, "property"), isTrue(term, "equal"), value));
        }
        return terms;
    }

    private static boolean isEmptyTest(Map<String, Object> term) {
        return NULL_TEST.equals(str(term, "type")) && isTrue(term, "equal");
    }

    /** A value some callers are not served, so the page cannot judge a condition over it. */
    private static boolean isWithheld(Map<String, Object> property) {
        return truthy(property, "roleRead") || isTrue(property, "sensitiveProperty");
    }

    private static boolean hasDefault(Map<String, Object> property) {
        return truthy(property, "dataDefaultValue");
    }

    /** A value the server computes or fills on the write, before the checks read it. */
    private static boolean isSuppliedByServer(Map<String, Object> property) {
        return isTrue(property, "isCalculatedProperty") || truthy(property, "followsKind") || truthy(property, "resolveCopied")
                || truthy(property, "relationshipInitFlag") || truthy(property, "relationshipInitFrom") || truthy(property, "numberSeries");
    }
}
