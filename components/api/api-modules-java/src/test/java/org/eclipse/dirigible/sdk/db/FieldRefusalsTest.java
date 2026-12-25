/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.sdk.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * dirigible #8596: a required, too long, off-pattern or repeated unique value is refused in the
 * language of the request - the sentence from the entity's catalog, the field and the entity by
 * their translated labels - with the key, the parameters and the field it is about.
 */
class FieldRefusalsTest {

    private static final String CATALOG = "uoms:uoms-model";
    private static final String UOM_LABEL_KEY = CATALOG + ".t.UOM";
    private static final String SAP_LABEL_KEY = CATALOG + ".t.UOM_SAP";
    private static final String BASE_LABEL_KEY = CATALOG + ".t.UOM_BASE";
    private static final String COMPANY_LABEL_KEY = CATALOG + ".t.UOM_COMPANY";

    private static final Map<String, String> BG = Map.ofEntries( //
            Map.entry(CATALOG + ".checks.fieldRequired", "Полето '{label}' е задължително"), //
            Map.entry(CATALOG + ".checks.fieldTooLong", "Полето '{label}' е по-дълго от {length} знака"), //
            Map.entry(CATALOG + ".checks.fieldDuplicate", "Вече съществува {entity} с това '{label}'"), //
            Map.entry(CATALOG + ".checks.fieldIban", "Стойността на '{label}' не е валиден IBAN"), //
            Map.entry(CATALOG + ".checks.UoM_pattern_Sap", "{label}: три главни латински букви"), //
            Map.entry(CATALOG + ".checks.fieldSingleRequired",
                    "Поне една {entity} трябва да е '{label}' - първо отбележете друга като '{label}'"), //
            Map.entry(CATALOG + ".checks.fieldSingleTaken", "Друга {entity} вече е '{label}'"), //
            Map.entry(CATALOG + ".checks.fieldSingleTakenInScope", "Друга {entity} вече е '{label}' за тази {scope}"), //
            Map.entry(BASE_LABEL_KEY, "Основна"), //
            Map.entry(UOM_LABEL_KEY, "мерна единица"), //
            Map.entry(SAP_LABEL_KEY, "САП код"), //
            Map.entry(COMPANY_LABEL_KEY, "фирма"));

    private static final CheckMessages.CatalogReader CATALOGS = (language, key) -> "bg".equals(language) ? BG.get(key) : null;

    @Test
    void aRequiredValueIsRefusedInTheDefaultLanguageWithTheFieldsLabel() {
        ValidationException refusal = FieldRefusals.refusal(null, CATALOGS, CATALOG, FieldRefusals.REQUIRED_KEY,
                FieldRefusals.REQUIRED_TEXT, "Sap", "SAP Code", SAP_LABEL_KEY);

        assertEquals("The 'SAP Code' property is required", refusal.getMessage());
        assertEquals(CATALOG + ".checks.fieldRequired", refusal.getMessageKey());
        assertEquals(Map.of("label", "SAP Code"), refusal.getMessageParams());
        assertEquals("Sap", refusal.getField());
    }

    @Test
    void aTooLongValueIsRefusedInTheReadersLanguage() {
        ValidationException refusal = FieldRefusals.refusal("bg", CATALOGS, CATALOG, FieldRefusals.TOO_LONG_KEY,
                FieldRefusals.TOO_LONG_TEXT, "Sap", "SAP Code", SAP_LABEL_KEY, "length", 20);

        assertEquals("Полето 'САП код' е по-дълго от 20 знака", refusal.getMessage());
        assertEquals("Sap", refusal.getField());
    }

    @Test
    void aRepeatedUniqueValueNamesTheEntityAndTheFieldByTheirTranslatedLabels() {
        ValidationException refusal =
                FieldRefusals.duplicate("bg", CATALOGS, CATALOG, "UoM", UOM_LABEL_KEY, "Sap", "SAP Code", SAP_LABEL_KEY);

        assertEquals("Вече съществува мерна единица с това 'САП код'", refusal.getMessage());
        assertEquals(CATALOG + ".checks.fieldDuplicate", refusal.getMessageKey());
        assertEquals("Sap", refusal.getField());
        assertEquals("UoM with this 'SAP Code' already exists",
                FieldRefusals.duplicate(null, CATALOGS, CATALOG, "UoM", UOM_LABEL_KEY, "Sap", "SAP Code", SAP_LABEL_KEY)
                             .getMessage());
    }

    /**
     * dirigible #8700: a required single flag left without a holder, named by the translated labels.
     */
    @Test
    void aRequiredSingleFlagLeftWithoutAHolderNamesTheEntityAndTheFlagByTheirTranslatedLabels() {
        ValidationException refusal =
                FieldRefusals.singleRequired("bg", CATALOGS, CATALOG, "UoM", UOM_LABEL_KEY, "Base", "Base", BASE_LABEL_KEY);

        assertEquals("Поне една мерна единица трябва да е 'Основна' - първо отбележете друга като 'Основна'", refusal.getMessage());
        assertEquals(CATALOG + ".checks.fieldSingleRequired", refusal.getMessageKey());
        assertEquals("Base", refusal.getField());
        assertEquals("One UoM must stay 'Base' - mark another one 'Base' first",
                FieldRefusals.singleRequired(null, CATALOGS, CATALOG, "UoM", UOM_LABEL_KEY, "Base", "Base", BASE_LABEL_KEY)
                             .getMessage());
    }

    /**
     * dirigible #8101: a refusing single flag another record holds, named by the translated labels -
     * fleet-wide, and within the scope of the relation the flag is scoped by.
     */
    @Test
    void aTakenSingleFlagNamesTheEntityTheFlagAndItsScopeByTheirTranslatedLabels() {
        ValidationException refusal =
                FieldRefusals.singleTaken("bg", CATALOGS, CATALOG, "UoM", UOM_LABEL_KEY, "Base", "Base", BASE_LABEL_KEY);

        assertEquals("Друга мерна единица вече е 'Основна'", refusal.getMessage());
        assertEquals(CATALOG + ".checks.fieldSingleTaken", refusal.getMessageKey());
        assertEquals("Base", refusal.getField());
        assertEquals("Another UoM is already 'Base'",
                FieldRefusals.singleTaken(null, CATALOGS, CATALOG, "UoM", UOM_LABEL_KEY, "Base", "Base", BASE_LABEL_KEY)
                             .getMessage());

        ValidationException scoped = FieldRefusals.singleTakenInScope("bg", CATALOGS, CATALOG, "UoM", UOM_LABEL_KEY, "Base", "Base",
                BASE_LABEL_KEY, "Company", COMPANY_LABEL_KEY);

        assertEquals("Друга мерна единица вече е 'Основна' за тази фирма", scoped.getMessage());
        assertEquals(CATALOG + ".checks.fieldSingleTakenInScope", scoped.getMessageKey());
        assertEquals("Base", scoped.getField());
        assertEquals("Another UoM is already 'Base' for this Company",
                FieldRefusals.singleTakenInScope(null, CATALOGS, CATALOG, "UoM", UOM_LABEL_KEY, "Base", "Base", BASE_LABEL_KEY, "Company",
                        COMPANY_LABEL_KEY)
                             .getMessage());
    }

    /** dirigible #8302: a value of a {@code format: iban} field that is no IBAN names the field. */
    @Test
    void aValueThatIsNoIbanNamesTheFieldByItsTranslatedLabel() {
        ValidationException refusal = FieldRefusals.refusal("bg", CATALOGS, CATALOG, FieldRefusals.IBAN_KEY, FieldRefusals.IBAN_TEXT, "Sap",
                "SAP Code", SAP_LABEL_KEY);

        assertEquals("Стойността на 'САП код' не е валиден IBAN", refusal.getMessage());
        assertEquals(CATALOG + ".checks.fieldIban", refusal.getMessageKey());
        assertEquals("Sap", refusal.getField());
        assertEquals("The value of 'SAP Code' is not a valid IBAN",
                FieldRefusals.refusal(null, CATALOGS, CATALOG, FieldRefusals.IBAN_KEY, FieldRefusals.IBAN_TEXT, "Sap", "SAP Code",
                        SAP_LABEL_KEY)
                             .getMessage());
    }

    /**
     * dirigible #8328: a value of a {@code month} or {@code week} field off its shape names the field.
     */
    @Test
    void aValueThatIsNoMonthOrWeekNamesTheField() {
        ValidationException month =
                FieldRefusals.refusal(null, CATALOGS, CATALOG, FieldRefusals.MONTH_KEY, FieldRefusals.MONTH_TEXT, "Period", "Period", null);
        ValidationException week =
                FieldRefusals.refusal(null, CATALOGS, CATALOG, FieldRefusals.WEEK_KEY, FieldRefusals.WEEK_TEXT, "Sprint", "Sprint", null);

        assertEquals("The value of 'Period' is not a month of the form YYYY-MM", month.getMessage());
        assertEquals(CATALOG + ".checks.fieldMonth", month.getMessageKey());
        assertEquals("Period", month.getField());
        assertEquals("The value of 'Sprint' is not a week of the form YYYY-Www", week.getMessage());
        assertEquals(CATALOG + ".checks.fieldWeek", week.getMessageKey());
        assertEquals("Sprint", week.getField());
    }

    /**
     * A proposal that sets a value its person may not write is refused naming the property by its
     * label, with the key the catalogs carry and the property as its field.
     */
    @Test
    void aProposalOfAValueItsPersonMayNotWriteNamesTheProperty() {
        ValidationException refusal = FieldRefusals.refusal("bg", CATALOGS, CATALOG, FieldRefusals.PROPOSAL_NOT_ALLOWED_KEY,
                FieldRefusals.PROPOSAL_NOT_ALLOWED_TEXT, "Sap", "SAP Code", SAP_LABEL_KEY);

        assertEquals("This proposal sets 'САП код', which you are not allowed to change, so nothing of it was written",
                refusal.getMessage());
        assertEquals(CATALOG + ".checks.fieldProposalNotAllowed", refusal.getMessageKey());
        assertEquals("Sap", refusal.getField());
    }

    /** A sentence the language's catalog does not carry keeps its default-language text. */
    @Test
    void anUntranslatedSentenceFallsBackToTheDefaultText() {
        ValidationException refusal = FieldRefusals.refusal("bg", CATALOGS, CATALOG, FieldRefusals.PATTERN_KEY, FieldRefusals.PATTERN_TEXT,
                "Sap", "SAP Code", SAP_LABEL_KEY, "pattern", "^[A-Z]{3}$");

        assertEquals("The value of 'САП код' does not match the required pattern '^[A-Z]{3}$'", refusal.getMessage());
    }

    /**
     * dirigible #7749: a pattern with the author's message is refused with that message, in the
     * reader's language, instead of the generic sentence quoting the regex.
     */
    @Test
    void anAuthoredPatternMessageIsRefusedInTheReadersLanguage() {
        ValidationException refusal = FieldRefusals.authoredPattern("bg", CATALOGS, CATALOG + ".checks.UoM_pattern_Sap",
                "{label}: three capital Latin letters", "Sap", "SAP Code", SAP_LABEL_KEY, "^[A-Z]{3}$");

        assertEquals("САП код: три главни латински букви", refusal.getMessage());
        assertEquals(CATALOG + ".checks.UoM_pattern_Sap", refusal.getMessageKey());
        assertEquals(Map.of("label", "САП код", "pattern", "^[A-Z]{3}$"), refusal.getMessageParams());
        assertEquals("Sap", refusal.getField());
    }

    @Test
    void anAuthoredPatternMessageKeepsItsDefaultTextWhereItIsNotTranslated() {
        ValidationException refusal = FieldRefusals.authoredPattern(null, CATALOGS, CATALOG + ".checks.UoM_pattern_Sap",
                "{label}: three capital Latin letters", "Sap", "SAP Code", SAP_LABEL_KEY, "^[A-Z]{3}$");

        assertEquals("SAP Code: three capital Latin letters", refusal.getMessage());
        assertEquals("Sap", refusal.getField());
    }

    /**
     * dirigible #9544: a refusal built without a catalog - by hand-written code - reads the platform's
     * shared sentence and carries its key; the label it was given without a key stays as given.
     */
    @Test
    void withoutACatalogTheRefusalReadsTheSharedSentenceAndCarriesItsKey() {
        CheckMessages.CatalogReader shared =
                (language, key) -> "bg".equals(language) && "application-core:generated.checks.fieldRequired".equals(key)
                        ? "Полето „{label}“ е задължително"
                        : null;
        ValidationException refusal =
                FieldRefusals.refusal("bg", shared, null, FieldRefusals.REQUIRED_KEY, FieldRefusals.REQUIRED_TEXT, "Sap", "SAP Code", null);

        assertEquals("Полето „SAP Code“ е задължително", refusal.getMessage());
        assertEquals("application-core:generated.checks.fieldRequired", refusal.getMessageKey());
        assertEquals("Sap", refusal.getField());
        assertEquals("The 'SAP Code' property is required",
                FieldRefusals.refusal(null, shared, null, FieldRefusals.REQUIRED_KEY, FieldRefusals.REQUIRED_TEXT, "Sap", "SAP Code", null)
                             .getMessage());
    }

    /**
     * dirigible #9491: a derived total its column cannot hold names the field by its translated label
     * and carries the total and the column's maximum as values, so no language copies a technical name
     * or a number that changes with the column.
     */
    @Test
    void anOverflowNamesTheFieldByItsLabelAndCarriesTheMaximumAsAValue() {
        String net = CATALOG + ".t.UOM_NET";
        Map<String, String> bg = Map.of(net, "Нето", "application-core:generated.checks.fieldOverflow",
                "Полето „{label}“ би станало {value} - повече от {max}, колкото може да побере");
        CheckMessages.CatalogReader catalogs = (language, key) -> "bg".equals(language) ? bg.get(key) : null;

        ValidationException refusal = FieldRefusals.refusal("bg", catalogs, CATALOG, FieldRefusals.OVERFLOW_KEY,
                FieldRefusals.OVERFLOW_TEXT, "Net", "Net", net, "value", "12000.00", "max", "9999.99");

        assertEquals("Полето „Нето“ би станало 12000.00 - повече от 9999.99, колкото може да побере", refusal.getMessage());
        assertEquals(CATALOG + ".checks.fieldOverflow", refusal.getMessageKey());
        assertEquals(Map.of("label", "Нето", "value", "12000.00", "max", "9999.99"), refusal.getMessageParams());
        assertEquals("Net", refusal.getField());
    }

    /**
     * dirigible #9475: a required, read-only following relation that finds no record names the typed
     * field, its value and the relation by their translated labels, and marks the typed field.
     */
    @Test
    void aDerivedRelationWithoutAMatchNamesTheTypedFieldItsValueAndTheRelation() {
        CheckMessages.CatalogReader catalogs = (language, key) -> !"bg".equals(language) ? null : switch (key) {
            case CATALOG + ".checks.fieldFollowsNoMatch" -> "На '{label}' {value} не съответства '{target}'";
            case CATALOG + ".checks.fieldFollowsNone" -> "Избраният запис в '{label}' няма '{target}'";
            case SAP_LABEL_KEY -> "САП код";
            case COMPANY_LABEL_KEY -> "фирма";
            default -> null;
        };

        ValidationException refusal = FieldRefusals.followsNoMatch("bg", catalogs, CATALOG, "Sap", "SAP Code", SAP_LABEL_KEY, "Company",
                COMPANY_LABEL_KEY, "9000");

        assertEquals("На 'САП код' 9000 не съответства 'фирма'", refusal.getMessage());
        assertEquals(CATALOG + ".checks.fieldFollowsNoMatch", refusal.getMessageKey());
        assertEquals(Map.of("label", "САП код", "target", "фирма", "value", "9000"), refusal.getMessageParams());
        assertEquals("Sap", refusal.getField());
        assertEquals("No Company corresponds to the 'SAP Code' 9000",
                FieldRefusals.followsNoMatch(null, catalogs, CATALOG, "Sap", "SAP Code", SAP_LABEL_KEY, "Company", COMPANY_LABEL_KEY,
                        "9000")
                             .getMessage());

        ValidationException none =
                FieldRefusals.followsNone("bg", catalogs, CATALOG, "Sap", "SAP Code", SAP_LABEL_KEY, "Company", COMPANY_LABEL_KEY);

        assertEquals("Избраният запис в 'САП код' няма 'фирма'", none.getMessage());
        assertEquals(CATALOG + ".checks.fieldFollowsNone", none.getMessageKey());
        assertEquals("Sap", none.getField());
        assertEquals("The selected 'SAP Code' has no Company",
                FieldRefusals.followsNone(null, catalogs, CATALOG, "Sap", "SAP Code", SAP_LABEL_KEY, "Company", COMPANY_LABEL_KEY)
                             .getMessage());
    }
}
