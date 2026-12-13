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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.base.i18n.PluralCategories;

/**
 * Builds the refusal of a delete that other records still reference (intent
 * {@code whenTargetDeleted: restrict}, dirigible #7547), its message resolved for the language of
 * the request exactly as a generated check's is - see {@link CheckMessages} (dirigible #8569).
 *
 * <p>
 * One refusal names EVERY kind of record that references the deleted one, each with its count, so
 * the person deleting it learns at once what has to go first. The sentence, and the way one kind of
 * reference is written into it, are entries of the deleted entity's model catalog, under
 * {@code <catalog>.checks.deleteReferenced} and {@code <catalog>.checks.deleteReference}; the
 * entities are named by their labels in their own models' catalogs ({@code <catalog>.t.<name>}). A
 * language catalog that does not carry an entry falls back to the default-language text below, and
 * an entity without a catalog key to the English label it is given.
 *
 * <p>
 * A master whose composition children refuse its delete (intent {@code whenMasterDeleted: refuse})
 * is refused the same way, under {@code <catalog>.checks.deleteHasChildren} (dirigible #8635).
 *
 * <p>
 * The entries that carry a {@code {count}} have plural forms (dirigible #8777): a catalog writes
 * them as {@code deleteReference_one} / {@code deleteReference_other} (and the other CLDR
 * categories its language uses), and the plain key stays the fallback for a catalog written before.
 */
public final class DeleteRefusals {

    /** The key, under a catalog's {@code checks}, of the sentence refusing a referenced record. */
    public static final String REFERENCED_KEY = "deleteReferenced";

    /**
     * The default-language sentence refusing a referenced record: {@code {entity}} is its label,
     * {@code {references}} the referencing kinds, one per line, each written as
     * {@link #REFERENCE_TEXT}; the sentence ends with the next step, because the person reading it sees
     * records of several modules and cannot tell what to do (dirigible #9318).
     */
    public static final String REFERENCED_TEXT =
            "This {entity} is referenced by these records and cannot be deleted:\n{references}\nRemove or change the links in these records, then try deleting again.";

    /** The key, under a catalog's {@code checks}, of one kind of reference inside the sentence. */
    public static final String REFERENCE_KEY = "deleteReference";

    /**
     * The default-language text of one kind of reference: {@code {count}} records of the entity
     * labelled {@code {label}} - the plural form, {@code deleteReference_other}.
     */
    public static final String REFERENCE_TEXT = "{count} {label} records";

    /** The singular form of {@link #REFERENCE_TEXT}, {@code deleteReference_one}. */
    public static final String REFERENCE_ONE_TEXT = "{count} {label} record";

    /**
     * The key, under a catalog's {@code checks}, of the sentence refusing a record the database found
     * referenced by records no delete rule counts.
     */
    public static final String REFERENCED_BY_OTHERS_KEY = "deleteReferencedByOthers";

    /** The default-language sentence refusing a record referenced by records no rule counts. */
    public static final String REFERENCED_BY_OTHERS_TEXT = "This {entity} is referenced by other records and cannot be deleted";

    /**
     * The key, under a catalog's {@code checks}, of the sentence refusing a master that still has
     * composition children which refuse its delete.
     */
    public static final String HAS_CHILDREN_KEY = "deleteHasChildren";

    /**
     * The default-language sentence refusing a master that still has children: {@code {entity}} is its
     * label, {@code {children}} the children's.
     */
    public static final String HAS_CHILDREN_TEXT = "This {entity} still has {children} records - delete those first";

    /**
     * The key, under a catalog's {@code checks}, of the sentence refusing a child under a tree record
     * that leaf-only relations reference (dirigible #7826).
     */
    public static final String LEAF_REFERENCED_KEY = "leafReferenced";

    /**
     * The default-language sentence refusing a child under a referenced leaf: {@code {entity}} is the
     * tree entity's label, {@code {references}} the referencing kinds, each written as
     * {@link #REFERENCE_TEXT}.
     */
    public static final String LEAF_REFERENCED_TEXT = "This {entity} is referenced as a leaf by {references} and cannot be given a child";

    /**
     * The default-language sentence refusing a master that still has {@code {count}} children - the
     * plural form, {@code deleteHasChildren_other}.
     */
    public static final String HAS_CHILDREN_COUNT_TEXT = "This {entity} still has {count} {children} records - delete those first";

    /** The singular form of {@link #HAS_CHILDREN_COUNT_TEXT}, {@code deleteHasChildren_one}. */
    public static final String HAS_CHILDREN_COUNT_ONE_TEXT = "This {entity} still has {count} {children} record - delete it first";

    /** How the kinds of reference are joined inside an inline sentence. */
    private static final String INLINE_SEPARATOR = ", ";

    /** How the kinds of reference are joined inside a sentence that lists them, one per line. */
    private static final String LINE_SEPARATOR = "\n";

    /**
     * One kind of record referencing the record being deleted.
     *
     * @param label the referencing entity's default-language label, e.g. {@code Expense Claim}
     * @param labelKey the fully qualified catalog key of that label, or {@code null} when it has none
     * @param count how many records of that entity reference the deleted one
     */
    public record Reference(String label, String labelKey, int count) {
    }

    private DeleteRefusals() {}

    /**
     * The refusal of a record that the given records reference, resolved for the request's language.
     *
     * @param catalog the deleted entity's model catalog ({@code <project>:<catalog prefix>}), or
     *        {@code null} for the default-language text
     * @param entityLabel the deleted entity's default-language label
     * @param entityLabelKey the fully qualified catalog key of that label, or {@code null}
     * @param references every kind of record referencing it, in the order the refusal lists them
     * @return the exception to throw - mapped to HTTP 409 carrying the key and the parameters
     */
    public static DeleteRestrictionException referenced(String catalog, String entityLabel, String entityLabelKey,
            List<Reference> references) {
        return referenced(CheckMessages.language(), CheckMessages::readCatalog, catalog, entityLabel, entityLabelKey, references);
    }

    /**
     * The refusal of a record the database found referenced by records no delete rule counts - a
     * foreign key the generated rules do not know - resolved for the request's language.
     *
     * @param catalog the deleted entity's model catalog ({@code <project>:<catalog prefix>}), or
     *        {@code null} for the default-language text
     * @param entityLabel the deleted entity's default-language label
     * @param entityLabelKey the fully qualified catalog key of that label, or {@code null}
     * @return the exception to throw - mapped to HTTP 409 carrying the key and the parameters
     */
    public static DeleteRestrictionException referencedByOthers(String catalog, String entityLabel, String entityLabelKey) {
        return referencedByOthers(CheckMessages.language(), CheckMessages::readCatalog, catalog, entityLabel, entityLabelKey);
    }

    /**
     * The refusal of a master that still has composition children which refuse its delete (intent
     * {@code whenMasterDeleted: refuse}), resolved for the request's language - the form a repository
     * generated before dirigible #8777 throws, which does not count the children.
     *
     * @param catalog the master's model catalog ({@code <project>:<catalog prefix>}), or {@code null}
     *        for the default-language text
     * @param entityLabel the master's default-language label
     * @param entityLabelKey the fully qualified catalog key of that label, or {@code null}
     * @param childLabel the child's default-language label
     * @param childLabelKey the fully qualified catalog key of that label, or {@code null}
     * @return the exception to throw - mapped to HTTP 400 carrying the key and the parameters
     */
    public static ValidationException hasChildren(String catalog, String entityLabel, String entityLabelKey, String childLabel,
            String childLabelKey) {
        return hasChildren(CheckMessages.language(), CheckMessages::readCatalog, catalog, entityLabel, entityLabelKey, childLabel,
                childLabelKey);
    }

    /**
     * The refusal of a child under a tree record that the given records reference through a leaf-only
     * relation (intent {@code leafOnly: true}, dirigible #7826), resolved for the request's language:
     * the child would turn the referenced leaf into a group, with the references still on it.
     *
     * @param catalog the tree entity's model catalog ({@code <project>:<catalog prefix>}), or
     *        {@code null} for the default-language text
     * @param entityLabel the tree entity's default-language label
     * @param entityLabelKey the fully qualified catalog key of that label, or {@code null}
     * @param references every kind of record referencing it as a leaf, in the order the refusal lists
     *        them
     * @return the exception to throw - mapped to HTTP 400 carrying the key and the parameters
     */
    public static ValidationException leafReferenced(String catalog, String entityLabel, String entityLabelKey,
            List<Reference> references) {
        return leafReferenced(CheckMessages.language(), CheckMessages::readCatalog, catalog, entityLabel, entityLabelKey, references);
    }

    static ValidationException leafReferenced(String language, CheckMessages.CatalogReader catalogs, String catalog, String entityLabel,
            String entityLabelKey, List<Reference> references) {
        Map<String, Object> params = CheckMessages.params("entity", label(language, catalogs, entityLabelKey, entityLabel), "references",
                listReferences(language, catalogs, catalog, references, INLINE_SEPARATOR));
        String messageKey = checkKey(catalog, LEAF_REFERENCED_KEY);
        return new ValidationException(CheckMessages.resolve(language, catalogs, messageKey, LEAF_REFERENCED_TEXT, params), messageKey,
                params);
    }

    /**
     * The refusal of a master that still has {@code count} composition children which refuse its delete
     * (intent {@code whenMasterDeleted: refuse}), resolved for the request's language in the plural
     * form the count takes.
     *
     * @param catalog the master's model catalog ({@code <project>:<catalog prefix>}), or {@code null}
     *        for the default-language text
     * @param entityLabel the master's default-language label
     * @param entityLabelKey the fully qualified catalog key of that label, or {@code null}
     * @param childLabel the child's default-language label
     * @param childLabelKey the fully qualified catalog key of that label, or {@code null}
     * @param count how many children the master still has
     * @return the exception to throw - mapped to HTTP 400 carrying the key and the parameters
     */
    public static ValidationException hasChildren(String catalog, String entityLabel, String entityLabelKey, String childLabel,
            String childLabelKey, long count) {
        return hasChildren(CheckMessages.language(), CheckMessages::readCatalog, catalog, entityLabel, entityLabelKey, childLabel,
                childLabelKey, count);
    }

    static DeleteRestrictionException referenced(String language, CheckMessages.CatalogReader catalogs, String catalog, String entityLabel,
            String entityLabelKey, List<Reference> references) {
        Map<String, Object> params = CheckMessages.params("entity", label(language, catalogs, entityLabelKey, entityLabel), "references",
                listReferences(language, catalogs, catalog, references, LINE_SEPARATOR));
        return refusal(language, catalogs, checkKey(catalog, REFERENCED_KEY), REFERENCED_TEXT, params);
    }

    static DeleteRestrictionException referencedByOthers(String language, CheckMessages.CatalogReader catalogs, String catalog,
            String entityLabel, String entityLabelKey) {
        Map<String, Object> params = CheckMessages.params("entity", label(language, catalogs, entityLabelKey, entityLabel));
        return refusal(language, catalogs, checkKey(catalog, REFERENCED_BY_OTHERS_KEY), REFERENCED_BY_OTHERS_TEXT, params);
    }

    static ValidationException hasChildren(String language, CheckMessages.CatalogReader catalogs, String catalog, String entityLabel,
            String entityLabelKey, String childLabel, String childLabelKey) {
        Map<String, Object> params = CheckMessages.params("entity", label(language, catalogs, entityLabelKey, entityLabel), "children",
                label(language, catalogs, childLabelKey, childLabel));
        String messageKey = checkKey(catalog, HAS_CHILDREN_KEY);
        return new ValidationException(CheckMessages.resolve(language, catalogs, messageKey, HAS_CHILDREN_TEXT, params), messageKey,
                params);
    }

    static ValidationException hasChildren(String language, CheckMessages.CatalogReader catalogs, String catalog, String entityLabel,
            String entityLabelKey, String childLabel, String childLabelKey, long count) {
        Map<String, Object> params = CheckMessages.params("entity", label(language, catalogs, entityLabelKey, entityLabel), "children",
                label(language, catalogs, childLabelKey, childLabel), "count", count);
        String messageKey = checkKey(catalog, HAS_CHILDREN_KEY);
        return new ValidationException(
                CheckMessages.resolve(language, catalogs, messageKey, plural(HAS_CHILDREN_COUNT_ONE_TEXT, HAS_CHILDREN_COUNT_TEXT), params),
                messageKey, params);
    }

    private static DeleteRestrictionException refusal(String language, CheckMessages.CatalogReader catalogs, String messageKey, String text,
            Map<String, Object> params) {
        return new DeleteRestrictionException(CheckMessages.resolve(language, catalogs, messageKey, text, params), messageKey, params);
    }

    /**
     * The referencing kinds, each written in the plural form its count takes
     * ({@link #REFERENCE_ONE_TEXT} / {@link #REFERENCE_TEXT}), joined by {@code separator} for the
     * sentence.
     */
    private static String listReferences(String language, CheckMessages.CatalogReader catalogs, String catalog, List<Reference> references,
            String separator) {
        String referenceKey = checkKey(catalog, REFERENCE_KEY);
        List<String> listed = new ArrayList<>(references.size());
        for (Reference reference : references) {
            String label = CheckMessages.resolve(language, catalogs, reference.labelKey(), reference.label(), Map.of());
            listed.add(CheckMessages.resolve(language, catalogs, referenceKey, plural(REFERENCE_ONE_TEXT, REFERENCE_TEXT),
                    CheckMessages.params("count", reference.count(), "label", label)));
        }
        return String.join(separator, listed);
    }

    private static String label(String language, CheckMessages.CatalogReader catalogs, String labelKey, String label) {
        return CheckMessages.resolve(language, catalogs, labelKey, label, Map.of());
    }

    /** An English default text by its plural category. */
    private static Map<String, String> plural(String one, String other) {
        return Map.of(PluralCategories.ONE, one, PluralCategories.OTHER, other);
    }

    /** The fully qualified key of a catalog's {@code checks} entry; {@code null} without a catalog. */
    private static String checkKey(String catalog, String key) {
        return catalog == null || catalog.isBlank() ? null : catalog + ".checks." + key;
    }
}
