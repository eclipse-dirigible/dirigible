/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.store.java.repository;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.Supplier;

import org.eclipse.dirigible.commons.config.AppLanguage;
import org.eclipse.dirigible.components.base.context.LoginIdentity;
import org.eclipse.dirigible.components.base.i18n.EffectiveLanguage;
import org.eclipse.dirigible.components.base.spring.BeanProvider;
import org.eclipse.dirigible.components.data.store.java.store.JavaEntityStore;
import org.eclipse.dirigible.sdk.db.ConcurrentWriteException;
import org.eclipse.dirigible.sdk.db.ConflictException;
import org.eclipse.dirigible.sdk.db.DeleteRefusals;
import org.eclipse.dirigible.sdk.db.DeleteRestrictionException;
import org.eclipse.dirigible.sdk.db.DuplicateKeyException;
import org.eclipse.dirigible.sdk.db.FieldRefusals;
import org.eclipse.dirigible.sdk.db.TargetAgreementRule;
import org.eclipse.dirigible.sdk.db.TargetDeleteRule;
import org.eclipse.dirigible.sdk.db.ValidationException;
import org.eclipse.dirigible.sdk.extensions.Extensions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Typed CRUD facade for a single Dirigible {@code @Entity} type. Client code subclasses this,
 * supplying the entity {@link Class} via the protected constructor, and exposes a clean typed API
 * to controllers without ever touching {@link JavaEntityStore} directly.
 *
 * <p>
 * Usage sketch (client code; tags are shown as literals to keep this javadoc valid):
 * {@code @Repository class CountryRepository extends JavaRepository<Country> { ... }} and
 * {@code @Inject private CountryRepository countries;} inside a {@code @Controller}.
 *
 * <p>
 * The class is intentionally a thin wrapper: it forwards each call to the singleton
 * {@code JavaEntityStore}, resolved lazily through {@link BeanProvider} so the client class doesn't
 * need to be Spring-scanned. Repositories are stateless and reused across requests.
 *
 * <p>
 * The reads of a {@code @Multilingual} entity - {@code findById}, {@code findOne}, every
 * {@code findAll}, {@code findWhere}, {@code count(Criteria)}, {@code countWhere} and
 * {@code findByIdentity} - are made in the language of the work, translated in the query (dirigible
 * #9165): each {@code @Translatable} property is read as its translation where the record has one,
 * and an order, a page or a condition on it applies to that value. Work without a language reads
 * the base values; {@link #findBaseById(Object)} always does.
 *
 * @param <T> the entity type managed by this repository
 */
public abstract class JavaRepository<T> {

    private static final Logger LOGGER = LoggerFactory.getLogger(JavaRepository.class);

    /**
     * The records being deleted on this thread, keyed by entity class and id - so a cascade that comes
     * back round to one of them stops there instead of recursing for ever.
     */
    private static final ThreadLocal<Set<String>> DELETING = ThreadLocal.withInitial(HashSet::new);

    private final Class<T> entityClass;

    /**
     * Subclass-only constructor that pins the entity type this repository operates on.
     *
     * @param entityClass the entity class; must not be {@code null}
     */
    protected JavaRepository(Class<T> entityClass) {
        if (entityClass == null) {
            throw new IllegalArgumentException("entityClass must not be null");
        }
        this.entityClass = entityClass;
    }

    /**
     * @return the entity {@link Class} this repository operates on
     */
    public final Class<T> getEntityClass() {
        return entityClass;
    }

    /**
     * Insert a new entity instance.
     *
     * @param entity the entity to insert
     * @return the saved entity (with any generated identifier populated)
     */
    public T save(T entity) {
        try {
            return store().save(entity);
        } catch (RuntimeException e) {
            throw duplicateKeyOr(e);
        }
    }

    /**
     * Insert a new entity instance and publish it on the given topic — atomically. The event is
     * recorded in the tenant's event outbox inside the insert's own transaction, so the row and its
     * event commit together; the broker sees the event only once the row is durable, and a broker that
     * refuses it leaves the entry for the relay to retry instead of failing this call.
     *
     * @param entity the entity to insert
     * @param eventTopic the topic to publish the saved entity on
     * @return the saved entity (with any generated identifier populated)
     */
    public T save(T entity, String eventTopic) {
        try {
            return store().save(entity, eventTopic);
        } catch (RuntimeException e) {
            throw duplicateKeyOr(e);
        }
    }

    /**
     * Insert a new entity instance, publishing it on the given topic plus any further events the write
     * emits about other rows — e.g. a create-from announcing its source's completed transition only
     * once the document that transition was about exists. All of them share the insert's transaction.
     *
     * @param entity the entity to insert
     * @param eventTopic the topic to publish the saved entity on; {@code null} publishes nothing
     * @param additionalEvents further events to record with the same write
     * @return the saved entity (with any generated identifier populated)
     */
    public T save(T entity, String eventTopic, List<DomainEvent> additionalEvents) {
        try {
            return store().save(entity, eventTopic, additionalEvents);
        } catch (RuntimeException e) {
            throw duplicateKeyOr(e);
        }
    }

    /**
     * Update an existing entity instance.
     *
     * @param entity the entity to update
     * @return the updated entity
     */
    public T update(T entity) {
        requireTargetAgreement(entity);
        try {
            return store().update(entity);
        } catch (RuntimeException e) {
            throw duplicateKeyOr(e);
        }
    }

    /**
     * Update an existing entity instance and publish it on the given topic — atomically, see
     * {@link #save(Object, String)}.
     *
     * @param entity the entity to update
     * @param eventTopic the topic to publish the updated entity on
     * @return the updated entity
     */
    public T update(T entity, String eventTopic) {
        requireTargetAgreement(entity);
        try {
            return store().update(entity, eventTopic);
        } catch (RuntimeException e) {
            throw duplicateKeyOr(e);
        }
    }

    /**
     * Update an existing entity instance, publishing it on the given topic plus any further events the
     * write emits about other rows — an aggregate's {@code "-rekeyed"} notice about the tuple the row
     * just left. All of them share the update's transaction.
     *
     * @param entity the entity to update
     * @param eventTopic the topic to publish the updated entity on
     * @param additionalEvents further events to record with the same write
     * @return the updated entity
     */
    public T update(T entity, String eventTopic, List<DomainEvent> additionalEvents) {
        requireTargetAgreement(entity);
        try {
            return store().update(entity, eventTopic, additionalEvents);
        } catch (RuntimeException e) {
            throw duplicateKeyOr(e);
        }
    }

    /**
     * Update a single property of one row, touching nothing else — the workflow/system write-back
     * primitive (the process trigger persisting {@code ProcessId}, a minted document number). Unlike
     * {@link #update(Object)}, which writes every column from the caller's snapshot and can silently
     * revert a concurrent write (a document's recalculated totals, a workflow status), this statement
     * carries only the named column. No validations, no events, no translation overlay — reserve it for
     * system columns; user data goes through the generated repository's normal write path.
     *
     * @param id the primary-key value
     * @param property the entity property to set (a plain identifier)
     * @param value the new value
     * @return the number of updated rows ({@code 0} when the id does not exist)
     */
    public int updateProperty(Object id, String property, Object value) {
        requireTargetAgreement(id, Map.of(property, value == null ? NULL : value));
        try {
            return store().updateProperty(entityClass, id, property, value);
        } catch (RuntimeException e) {
            throw duplicateKeyOr(e);
        }
    }

    /**
     * Update several properties of one row in a single atomic statement, touching nothing else — the
     * multi-column sibling of {@link #updateProperty(Object, String, Object)} for workflow/system
     * write-backs that persist more than one field (e.g. a user task's reviewed edits). Every column
     * not named in {@code values} is untouched, so a concurrent write to an unrelated column cannot be
     * reverted. No validations, no events, no translation overlay — reserve it for system writes; user
     * data goes through the generated repository's normal write path.
     *
     * @param id the primary-key value
     * @param values the properties to set (plain identifiers) with their new values
     * @return the number of updated rows ({@code 0} when the id does not exist or {@code values} is
     *         empty)
     */
    public int updateProperties(Object id, Map<String, Object> values) {
        // Deliberately NOT delegating to the event-carrying overload: a generated repository overrides
        // both, and its recalculation path reaches the plain write through `super` precisely to bypass
        // the semantics it adds. Re-dispatching here would drag them back in.
        requireTargetAgreement(id, values);
        try {
            return store().updateProperties(entityClass, id, values, null);
        } catch (RuntimeException e) {
            throw duplicateKeyOr(e);
        }
    }

    /**
     * Targeted multi-column write that publishes the resulting row on the given topic — atomically, see
     * {@link #save(Object, String)}. This is the derived-column path (roll-up totals, keyed
     * aggregates): every column not named is left alone, and the event still fires so downstream
     * reactions keep cascading.
     *
     * <p>
     * A generated repository that adds semantics to targeted writes (declarative checks, a stored
     * display name) overrides <em>this</em> method, so both {@link #updateProperties(Object, Map)} and
     * the event-carrying path go through it.
     *
     * @param id the primary-key value
     * @param values the properties to set (plain identifiers) with their new values
     * @param eventTopic the topic to publish the resulting row on; {@code null} publishes nothing
     * @return the number of updated rows ({@code 0} when the id does not exist or {@code values} is
     *         empty)
     */
    public int updateProperties(Object id, Map<String, Object> values, String eventTopic) {
        requireTargetAgreement(id, values);
        try {
            return store().updateProperties(entityClass, id, values, eventTopic);
        } catch (RuntimeException e) {
            throw duplicateKeyOr(e);
        }
    }

    /**
     * Targeted multi-column write publishing the resulting row on the given topic plus any further
     * events the write emits about other rows — an aggregate's {@code "-rekeyed"} notice about the
     * tuple the row just left. All of them share the mutation's transaction and are recorded only when
     * the row actually existed to be written.
     *
     * @param id the primary-key value
     * @param values the properties to set (plain identifiers) with their new values
     * @param eventTopic the topic to publish the resulting row on; {@code null} publishes nothing
     * @param additionalEvents further events to record with the same write
     * @return the number of updated rows ({@code 0} when the id does not exist or {@code values} is
     *         empty)
     */
    public int updateProperties(Object id, Map<String, Object> values, String eventTopic, List<DomainEvent> additionalEvents) {
        requireTargetAgreement(id, values);
        try {
            return store().updateProperties(entityClass, id, values, eventTopic, additionalEvents);
        } catch (RuntimeException e) {
            throw duplicateKeyOr(e);
        }
    }

    /**
     * Targeted write of a change somebody AUTHORED - a transition, a workflow setter, a task form's
     * reviewed edits, a create-from's flip of its source status - that also moves the entity's
     * {@code @UpdatedAt} / {@code @UpdatedBy} properties, in the same statement (issue #8690). A plain
     * targeted write leaves them alone, because it is also how the platform writes what it derives
     * (roll-up totals, a stored display name, a process id stamped back), and a recompute must never
     * read as somebody's edit; that left a record approved by a workflow looking untouched since its
     * last form save, so nobody could ask what changed since a given moment.
     *
     * <p>
     * The user is the one acting on this thread: the request's user, or the user whose action raised
     * the event or completed the task this thread is handling. An entity without update-audit
     * properties is written exactly as {@link #updateProperties(Object, Map)} writes it. Dispatched to
     * {@link #updateProperties(Object, Map, String)}, so a generated repository's semantics apply.
     *
     * @param id the primary-key value
     * @param values the properties to set (plain identifiers) with their new values
     * @return the number of updated rows ({@code 0} when the id does not exist or {@code values} is
     *         empty)
     */
    public int updateAuthored(Object id, Map<String, Object> values) {
        return updateAuthored(id, values, null);
    }

    /**
     * {@link #updateAuthored(Object, Map)} publishing the resulting row - audit values included - on
     * the given topic, atomically with the write.
     *
     * @param id the primary-key value
     * @param values the properties to set (plain identifiers) with their new values
     * @param eventTopic the topic to publish the resulting row on; {@code null} publishes nothing
     * @return the number of updated rows ({@code 0} when the id does not exist or {@code values} is
     *         empty)
     */
    public int updateAuthored(Object id, Map<String, Object> values, String eventTopic) {
        if (values == null || values.isEmpty()) {
            return 0;
        }
        Map<String, Object> stamped = new LinkedHashMap<>(values);
        store().updateAuditValues(entityClass)
               .forEach(stamped::putIfAbsent);
        return updateProperties(id, stamped, eventTopic);
    }

    /**
     * Locks this entity's row until the current unit of work ends, so no other writer can change it
     * between this unit's read of the row and its write - see
     * {@link JavaEntityStore#lockForUpdate(Class, Object)}. Call it inside {@link UnitOfWork#run}.
     *
     * @param id the primary-key value
     * @return {@code true} when the row exists and is now locked, {@code false} when there is no such
     *         row
     */
    public boolean lockForUpdate(Object id) {
        return store().lockForUpdate(entityClass, id);
    }

    /**
     * Locks this entity's row until the current unit of work ends, as {@link #lockForUpdate(Object)}
     * does, and answers what it holds - from the unit's first such read while nothing can have changed
     * the row since, see {@link JavaEntityStore#lockAndFind(Class, Object)}. Call it inside
     * {@link UnitOfWork#run}.
     *
     * @param id the primary-key value
     * @return the row as stored, in its base values whatever the caller's language, or {@code null}
     *         when there is no such row
     */
    public T lockAndFind(Object id) {
        return store().lockAndFind(entityClass, id);
    }

    /**
     * Locks this entity's row against its update and its delete until the current unit of work ends,
     * while other share-lockers proceed - see {@link JavaEntityStore#lockForShare(String, Object)}. It
     * holds a row a write is judged by (a period that must stay open) without making the writes judged
     * by it wait for each other. Call it inside {@link UnitOfWork#run}.
     *
     * @param id the primary-key value
     * @return {@code true} when the row exists and is now locked, {@code false} when there is no such
     *         row
     */
    public boolean lockForShare(Object id) {
        return store().lockForShare(entityClass.getName(), id);
    }

    /**
     * Locks every row of this entity until the current unit of work ends - the serialization point of a
     * rule that compares a row with all the others; see
     * {@link JavaEntityStore#lockAllForUpdate(Class)}. Call it inside {@link UnitOfWork#run}.
     *
     * @return how many rows are now locked
     */
    public int lockAllForUpdate() {
        return store().lockAllForUpdate(entityClass);
    }

    /**
     * Look up an entity by primary key. An absent id is an ordinary outcome — a dangling foreign key an
     * event handler should skip, a path parameter a controller should answer {@code 404} for — so it
     * reads back as {@code null} rather than as a thrown exception. Callers that require the row to
     * exist use {@link #findOne(Object)} and choose their own failure, e.g.
     * {@code findOne(id).orElseThrow(() -> new ResponseStatusException(NOT_FOUND))}.
     *
     * @param id the primary-key value
     * @return the entity, or {@code null} if not found
     */
    public T findById(Object id) {
        return store().findById(entityClass, id, readLanguage());
    }

    /**
     * The stored row by primary key, in its base values whatever the language of the work - what a
     * write compares with or carries over, never a translation (dirigible #8735). For an entity that is
     * not {@code @Multilingual} this is {@link #findById(Object)}.
     *
     * @param id the primary-key value
     * @return the entity, or {@code null} if not found
     */
    protected T findBaseById(Object id) {
        return store().findById(entityClass, id);
    }

    /**
     * Look up an entity by primary key — the {@link Optional} variant of {@link #findById(Object)}, for
     * callers that chain the absent case (an {@code orElseThrow} carrying their own status, an
     * {@code orElseGet} default).
     *
     * @param id the primary-key value
     * @return an optional carrying the entity if it exists
     */
    public Optional<T> findOne(Object id) {
        return store().findOne(entityClass, id, readLanguage());
    }

    /**
     * @return every entity of this repository's type
     */
    public List<T> findAll() {
        return store().findAll(entityClass, -1, -1, null, readLanguage());
    }

    /**
     * Paginated variant of {@link #findAll()}.
     *
     * @param limit max rows to return
     * @param offset rows to skip
     * @return the requested page
     */
    public List<T> findAll(int limit, int offset) {
        return store().findAll(entityClass, limit, offset, null, readLanguage());
    }

    /**
     * The same page in a declared order - the generated list endpoint's default row order
     * ({@code orderBy:}, dirigible #7727). Ordering in the database is what keeps paging coherent: an
     * unordered query is free to return a different slice on every call.
     *
     * @param limit max rows to return; non-positive means unlimited
     * @param offset rows to skip; non-positive means none
     * @param orderBy the {@code order by} fragment over the alias {@code e}, without the keywords
     * @return the requested page
     */
    public List<T> findAll(int limit, int offset, String orderBy) {
        return store().findAll(entityClass, limit, offset, orderBy, readLanguage());
    }

    /**
     * One page of the rows matching a condition, in a declared order - the read of a generated list,
     * search or master's lines. Both fragments are HQL over the alias {@code e}
     * ({@code e.Status = :status}, {@code e.Name asc}); on a {@code @Multilingual} entity a reference
     * {@code e.<property>} to a translatable property reads, matches and orders by its translation in
     * the language of the work, in the database (dirigible #9165).
     *
     * @param where the condition, without the keyword; blank means every row
     * @param parameters the condition's named parameters; may be {@code null}
     * @param orderBy the {@code order by} fragment, without the keywords; blank means unordered
     * @param limit max rows to return; non-positive means unlimited
     * @param offset rows to skip; non-positive means none
     * @return the requested page
     */
    public List<T> findWhere(String where, Map<String, Object> parameters, String orderBy, int limit, int offset) {
        return store().findWhere(entityClass, where, parameters, orderBy, limit, offset, readLanguage());
    }

    /**
     * Count the rows matching a condition over the alias {@code e} - the count of
     * {@link #findWhere(String, Map, String, int, int)}, matching translations the same way.
     *
     * @param where the condition, without the keyword; blank means every row
     * @param parameters the condition's named parameters; may be {@code null}
     * @return the number of matching rows
     */
    public long countWhere(String where, Map<String, Object> parameters) {
        return store().countWhere(entityClass, where, parameters, readLanguage());
    }

    /**
     * Find every entity matching a typed {@link Criteria} — the type-safe alternative to
     * {@link #query(String, Map)}. Conditions are combined with {@code AND}; values are bound as
     * parameters.
     *
     * @param criteria the query criteria
     * @return the matching entities
     */
    public List<T> findAll(Criteria criteria) {
        return store().findAll(entityClass, criteria, -1, -1, readLanguage());
    }

    /**
     * One page of {@link #findAll(Criteria)}, bounded in the database (dirigible #7982).
     *
     * @param criteria the query criteria
     * @param limit max rows to return; non-positive means unlimited
     * @param offset rows to skip; non-positive means none
     * @return the requested page
     */
    public List<T> findAll(Criteria criteria, int limit, int offset) {
        return store().findAll(entityClass, criteria, limit, offset, readLanguage());
    }

    /**
     * {@link #findAll(Criteria, int, int)} over the stored base values, whatever the language of the
     * work - what a write compares with, never a translation (dirigible #9596). A uniqueness or
     * duplicate check compares the base value being written; read translated, it would compare it with
     * the other rows' translations, and the writer's language would decide the answer. For an entity
     * that is not {@code @Multilingual} this is {@link #findAll(Criteria, int, int)}.
     *
     * @param criteria the query criteria, compared with the base values
     * @param limit max rows to return; non-positive means unlimited
     * @param offset rows to skip; non-positive means none
     * @return the requested page, in its base values
     */
    protected List<T> findAllBase(Criteria criteria, int limit, int offset) {
        return store().findAll(entityClass, criteria, limit, offset, null);
    }

    /**
     * The record a login maps to through the entity's identity property - the person behind the
     * personal, partner and owner surfaces. The generated repository stores the identity value in its
     * {@link LoginIdentity} canonical form (trimmed, lower-cased) whatever case it was typed in, so the
     * login is brought to that form once and matched exactly.
     *
     * @param identityProperty the entity's identity property
     * @param login the login to resolve
     * @return the identity record, or empty when the login is blank or maps to no record
     */
    public Optional<T> findByIdentity(String identityProperty, String login) {
        if (login == null || login.isBlank()) {
            return Optional.empty();
        }
        return findAll(Criteria.create()
                               .eq(identityProperty, LoginIdentity.canonical(login))).stream()
                                                                                     .findFirst();
    }

    /**
     * Delete an entity instance, applying the delete rules of the records that reference it - see
     * {@link #requireDeletable(Object)}.
     *
     * @param entity the entity to delete
     */
    public void delete(T entity) {
        deleteApplyingRules(store().idOf(entity), () -> store().delete(entity));
    }

    /**
     * Delete an entity instance and publish it on the given topic — atomically, see
     * {@link #save(Object, String)}. The payload is the row as it was read inside the deleting
     * transaction, so a caller holding a partial snapshot still announces the whole row. The delete
     * rules of the records that reference it apply, see {@link #requireDeletable(Object)}.
     *
     * @param entity the entity to delete
     * @param eventTopic the topic to publish the deleted row on
     */
    public void delete(T entity, String eventTopic) {
        deleteApplyingRules(store().idOf(entity), () -> store().delete(entity, eventTopic));
    }

    /**
     * Delete an entity by primary key, applying the delete rules of the records that reference it - see
     * {@link #requireDeletable(Object)}.
     *
     * @param id the primary-key value
     */
    public void deleteById(Object id) {
        deleteApplyingRules(id, () -> store().deleteById(entityClass, id));
    }

    /**
     * Delete an entity by primary key and publish the deleted row on the given topic — atomically, see
     * {@link #save(Object, String)}. The payload is the row as it was read inside the deleting
     * transaction. The delete rules of the records that reference it apply, see
     * {@link #requireDeletable(Object)}.
     *
     * @param id the primary-key value
     * @param eventTopic the topic to publish the deleted row on
     */
    public void deleteById(Object id, String eventTopic) {
        deleteApplyingRules(id, () -> store().deleteById(entityClass, id, eventTopic));
    }

    /**
     * Refuses a write whose to-one relation names a record that does not exist - the write-side twin of
     * {@link #requireDeletable(Object)} (dirigible #8100). Without it a create or an update accepted
     * any id, and the row it stored pointed at nothing: never refused, never used, and - on a numbered
     * document - already numbered and handed to its process before anyone noticed.
     *
     * <p>
     * The target is NAMED by its generated entity class rather than typed, the same identity the delete
     * rules agree on, so a repository referencing a record another model generates does not compile
     * against that model. A target whose entity is not registered - its model is not deployed - cannot
     * be checked, and the write is let through with a warning rather than refused for a reason the
     * caller cannot fix.
     *
     * <p>
     * Inside a unit of work - where a generated repository runs this check together with its insert or
     * update - the target row is share-locked until the unit ends (dirigible #8252): a delete of the
     * target, which locks it first and counts its references only then, either waits for this write's
     * commit and is refused by the reference it now sees, or has already deleted the row this check
     * waited for and refuses it here. Outside a unit it is a plain lookup, a read-then-act guard.
     *
     * @param relation the referencing property, as the refusal names it
     * @param targetEntityClass the fully-qualified name of the target's generated entity class
     * @param targetId the referenced primary key; {@code null} references nothing and passes
     * @throws ValidationException when no record of the target has that primary key
     */
    protected void requireReferenceExists(String relation, String targetEntityClass, Object targetId) {
        requireReferenceExists(messageCatalog(), relation, relation, null, targetEntityClass, targetId);
    }

    /**
     * {@link #requireReferenceExists(String, String, Object)} refusing in the reader's language
     * (dirigible #8978): the relation named by its label in the entity's model catalog, the refusal
     * carrying its key and the relation as {@code field}.
     *
     * @param catalog the entity's model catalog, or {@code null}
     * @param relation the referencing property
     * @param label the relation's default-language label
     * @param labelKey the fully qualified catalog key of that label, or {@code null}
     * @param targetEntityClass the fully-qualified name of the target's generated entity class
     * @param targetId the referenced primary key; {@code null} references nothing and passes
     * @throws ValidationException when no record of the target has that primary key
     */
    protected void requireReferenceExists(String catalog, String relation, String label, String labelKey, String targetEntityClass,
            Object targetId) {
        if (targetId == null) {
            return;
        }
        JavaEntityStore store = store();
        if (!store.isRegistered(targetEntityClass)) {
            LOGGER.warn("Cannot check that {}.{} {} exists - [{}] is not a registered entity; the write is let through", label(), relation,
                    targetId, targetEntityClass);
            return;
        }
        boolean exists =
                store.isInUnitOfWork() ? store.lockForShare(targetEntityClass, targetId) : store.existsById(targetEntityClass, targetId);
        if (!exists) {
            throw FieldRefusals.referenceMissing(catalog, relation, label, labelKey, targetId);
        }
    }

    /**
     * Counts the rows of an entity another model generates and this one does not compile against (a
     * {@code notExists} check on a model that uses this one, dirigible #8623): the entity is named by
     * its owner's generated folder and its name. A model that is not deployed holds no rows, so it
     * counts zero.
     *
     * @param genFolder the owner model's generated folder name
     * @param entity the entity's name
     * @param criteria the rows to count
     * @return the number of matching rows; {@code 0} when the entity is not registered
     */
    protected long countRowsOf(String genFolder, String entity, Criteria criteria) {
        OptionalLong rows = store().countGenerated(genFolder, entity, criteria);
        if (rows.isEmpty()) {
            LOGGER.debug("{} counts no {}.{} rows - that model is not deployed", label(), genFolder, entity);
            return 0L;
        }
        return rows.getAsLong();
    }

    /**
     * The count and the sums of the rows of an entity another model generates, named as in
     * {@link #countRowsOf(String, String, Criteria)}, in one statement (a {@code notExists} check with
     * {@code having:}, dirigible #9106). A model that is not deployed holds no rows.
     *
     * @param genFolder the owner model's generated folder name
     * @param entity the entity's name
     * @param criteria the rows to aggregate
     * @param sumProperties the numeric properties to sum; may be empty
     * @return the count and the sums; zero rows and zero sums when the entity is not registered
     */
    protected Totals totalsOf(String genFolder, String entity, Criteria criteria, List<String> sumProperties) {
        return store().totalsGenerated(genFolder, entity, criteria, sumProperties)
                      .orElseGet(() -> {
                          LOGGER.debug("{} sums no {}.{} rows - that model is not deployed", label(), genFolder, entity);
                          Map<String, java.math.BigDecimal> zeros = new LinkedHashMap<>();
                          sumProperties.forEach(property -> zeros.put(property, java.math.BigDecimal.ZERO));
                          return new Totals(0L, zeros);
                      });
    }

    /**
     * Refuses the delete of a record while a record referencing it through a relation that RESTRICTS
     * its delete still exists (intent {@code whenTargetDeleted: restrict}, the default for a to-one,
     * dirigible #7547). Every delete runs it before anything is written; a generated repository whose
     * own delete writes first - a composition master deleting its children - calls it at the very top,
     * so the refusal arrives before any of those writes (the history trail is not part of the
     * transaction, and would otherwise record deletes that were rolled back).
     *
     * <p>
     * The rules come from the REFERENCING side: this entity's own generation cannot know which entities
     * point at it - another model may - so each referencing repository contributes a
     * {@link TargetDeleteRule}, and this asks all of them.
     *
     * <p>
     * Inside a unit of work - where every delete runs it, together with the delete - the record is
     * locked for update BEFORE its references are counted (dirigible #8252): a write naming it holds a
     * share lock until it commits, so the count waits for that commit and sees the new reference, and a
     * write that comes later waits for this delete and finds the record gone. Counted first and locked
     * never, a reference committed between the count and the delete was not seen, and both requests
     * won.
     *
     * <p>
     * Every rule is counted, and the refusal names every kind of record that references the record,
     * with its count, in the language of the request (dirigible #8569) - see {@link DeleteRefusals}.
     *
     * @param id the primary key of the record about to be deleted
     * @throws DeleteRestrictionException while a restricting reference to it exists
     */
    protected void requireDeletable(Object id) {
        requireDeletable(id, deleteRules());
    }

    private void requireDeletable(Object id, List<TargetDeleteRule> rules) {
        if (id == null || rules.isEmpty()) {
            return;
        }
        JavaEntityStore store = store();
        if (store.isInUnitOfWork()) {
            store.lockForUpdate(entityClass, id);
        }
        String target = entityClass.getName();
        List<DeleteRefusals.Reference> references = new ArrayList<>();
        for (TargetDeleteRule rule : rules) {
            int referencing = rule.countRestricting(target, id);
            if (referencing > 0) {
                references.add(new DeleteRefusals.Reference(rule.referencingLabel(), rule.referencingLabelKey(), referencing));
            }
        }
        if (!references.isEmpty()) {
            throw DeleteRefusals.referenced(messageCatalog(), label(), labelCatalogKey(), references);
        }
    }

    /**
     * The delete itself, with the referencing records' rules around it, all in ONE transaction: first
     * the record is locked and every restriction is checked, then every rule releases its references (a
     * {@code nullify} clears the foreign key, a {@code cascade} deletes the referencing record through
     * its own repository, its own rules applying in turn). A cascade that comes back round to a record
     * already being deleted on this thread stops there, so a cycle of cascading relations terminates.
     *
     * <p>
     * A cascade loads the referencing rows before it deletes them, and another writer may replace them
     * in between - a posting handler rewriting a journal entry's lines on its own listener thread - so
     * the delete finds a row it loaded already gone. The whole transaction is then rolled back and,
     * when this delete owns it (no unit of work was open around it), run ONCE more from a fresh read:
     * the other writer has committed by then, so the cascade sees the rows as they are now. A second
     * collision, or one inside a caller's own unit of work - whose earlier writes this delete cannot
     * repeat - reaches the caller as the {@link ConcurrentWriteException} itself, a 409 (dirigible
     * #7716).
     *
     * @param id the primary key of the record to delete
     * @param delete the store call that deletes it
     */
    private void deleteApplyingRules(Object id, Runnable delete) {
        List<TargetDeleteRule> rules = deleteRules();
        if (id == null || rules.isEmpty()) {
            delete.run();
            return;
        }
        String key = entityClass.getName() + "#" + id;
        Set<String> deleting = DELETING.get();
        if (!deleting.add(key)) {
            return; // already being deleted further up this cascade
        }
        try {
            if (store().isInUnitOfWork()) {
                releaseAndDelete(id, rules, delete);
                return;
            }
            try {
                releaseAndDelete(id, rules, delete);
            } catch (ConcurrentWriteException collision) {
                LOGGER.debug(
                        "Deleting [{}] collided with a concurrent write to the records referencing it - retrying once from a fresh read",
                        key, collision);
                releaseAndDelete(id, rules, delete);
            }
        } finally {
            deleting.remove(key);
            if (deleting.isEmpty()) {
                DELETING.remove();
            }
        }
    }

    /**
     * One attempt at the delete, in ONE transaction: the record locked and the restrictions checked,
     * then the references released and the record deleted. A deadlock victim is run again within it
     * (dirigible #9618).
     */
    private void releaseAndDelete(Object id, List<TargetDeleteRule> rules, Runnable delete) {
        String target = entityClass.getName();
        UnitOfWork.callRetryingDeadlock(() -> {
            requireDeletable(id, rules);
            rules.forEach(rule -> rule.release(target, id));
            delete.run();
            return null;
        });
    }

    /**
     * Runs what a record's own delete removes BEFORE the record itself - a composition master deleting
     * the children it owns - with the record marked as being deleted on this thread, as it already is
     * while the referencing records' rules release theirs (dirigible #8965). See
     * {@link #isBeingDeleted(String, Object)}.
     *
     * @param id the primary key of the record being deleted
     * @param cascade the deletes that go first
     */
    protected void whileDeleting(Object id, Runnable cascade) {
        String key = entityClass.getName() + "#" + id;
        Set<String> deleting = DELETING.get();
        boolean marked = deleting.add(key);
        try {
            cascade.run();
        } finally {
            if (marked) {
                deleting.remove(key);
            }
            if (deleting.isEmpty()) {
                DELETING.remove();
            }
        }
    }

    /**
     * Whether a record's delete is under way on this thread, the records it takes with it going first
     * (dirigible #8965). A guard over a group of rows asks before it refuses the removal of one of
     * them: when the record the group belongs to is going, the whole group goes with it, and what the
     * rows sum to half-way through that cascade breaches nothing.
     *
     * @param entityClassName the fully-qualified name of the record's generated entity class
     * @param id the record's primary key
     * @return whether that record is being deleted on this thread
     */
    protected static boolean isBeingDeleted(String entityClassName, Object id) {
        Set<String> deleting = DELETING.get();
        boolean being = id != null && deleting.contains(entityClassName + "#" + id);
        if (deleting.isEmpty()) {
            DELETING.remove();
        }
        return being;
    }

    /**
     * Refuses to give a tree record a child while a record references it through a relation that
     * accepts only a leaf (intent {@code hierarchy:} with an inbound {@code leafOnly: true}, dirigible
     * #7826): the child would turn the referenced leaf into a group, and the references - a journal
     * line's account, say - would stay on it. The generated repository of a tree entity runs it when a
     * create or an update names a parent it did not have.
     *
     * <p>
     * As for a delete, the rules come from the REFERENCING side, so a referencing entity of another
     * model is asked too. Inside a unit of work the parent is locked for update BEFORE its references
     * are counted: a leaf-only reference being written holds a share lock on it until it commits, so
     * the count waits for that commit and sees it, and a reference written later waits for this child
     * and then finds the parent no longer a leaf.
     *
     * @param parentId the primary key of the record about to gain a child; {@code null} asks nothing
     * @throws ValidationException naming every kind of record that references it as a leaf
     */
    protected void requireMayGainChild(Object parentId) {
        List<TargetDeleteRule> rules = deleteRules();
        if (parentId == null || rules.isEmpty()) {
            return;
        }
        JavaEntityStore store = store();
        if (store.isInUnitOfWork()) {
            store.lockForUpdate(entityClass, parentId);
        }
        String target = entityClass.getName();
        List<DeleteRefusals.Reference> references = new ArrayList<>();
        for (TargetDeleteRule rule : rules) {
            int referencing = rule.countLeafReferences(target, parentId);
            if (referencing > 0) {
                references.add(new DeleteRefusals.Reference(rule.referencingLabel(), rule.referencingLabelKey(), referencing));
            }
        }
        if (!references.isEmpty()) {
            throw DeleteRefusals.leafReferenced(messageCatalog(), label(), labelCatalogKey(), references);
        }
    }

    /**
     * Whether another record references this one through a to-one relation, of this model or another
     * (intent {@code fixedWhenReferenced: true}, dirigible #8194). Asks the same
     * {@link TargetDeleteRule} contributions a delete asks - only the referencing side knows that it
     * references this entity. A read-then-act check like every reference check the platform generates:
     * a reference inserted between this lookup and the caller's write is not seen.
     *
     * @param id the primary key of the record
     * @return {@code true} when some record references it
     */
    public boolean isReferenced(Object id) {
        if (id == null) {
            return false;
        }
        String target = entityClass.getName();
        for (TargetDeleteRule rule : deleteRules()) {
            if (rule.references(target, id)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Every contributed delete rule. Outside a running platform there is no bean container, so no
     * contribution either.
     */
    private static List<TargetDeleteRule> deleteRules() {
        return BeanProvider.isInitialzed() ? Extensions.find(TargetDeleteRule.class) : List.of();
    }

    /**
     * Refuses a full-row update that changes a property a referencing record relies on (intent
     * {@code checks: agree} on a junction owned by another model, dirigible #7701) - see
     * {@link TargetAgreementRule}. The stored row is read only when some contribution relies on a
     * property of this entity, and a contribution is asked only about a property the update actually
     * changes, so an ordinary save that carries the stored values back costs no junction query. The
     * stored row is read through the store, not through a subclass's read: a multilingual repository
     * overlays a translation there, and a translated value compared with the stored one reads as a
     * change.
     *
     * <p>
     * A read-then-act guard, like every other reference check the platform generates: a referencing row
     * inserted between this lookup and the write is not seen.
     *
     * @param entity the entity about to be written
     * @throws ValidationException carrying the contribution's refusal when the update is refused
     */
    private void requireTargetAgreement(T entity) {
        List<TargetAgreementRule> rules = agreementRules();
        if (rules.isEmpty() || entity == null) {
            return;
        }
        String target = entityClass.getName();
        Object id = null;
        T stored = null;
        for (TargetAgreementRule rule : rules) {
            for (String property : rule.agreedProperties(target)) {
                if (stored == null) {
                    id = store().idOf(entity);
                    stored = id == null ? null : store().findById(entityClass, id);
                    if (stored == null) {
                        return; // no stored row - nothing references it yet
                    }
                }
                Field field = fieldOf(property);
                if (field != null && !same(read(field, stored), read(field, entity))) {
                    refuseIfRelied(rule, target, id, property);
                }
            }
        }
    }

    /**
     * The targeted-write twin of {@link #requireTargetAgreement(Object)}: only the named columns
     * change, so only those are compared with the stored row.
     *
     * @param id the primary key of the row about to be written
     * @param values the properties the write sets
     * @throws ValidationException carrying the contribution's refusal when the write is refused
     */
    private void requireTargetAgreement(Object id, Map<String, Object> values) {
        List<TargetAgreementRule> rules = agreementRules();
        if (rules.isEmpty() || id == null || values == null || values.isEmpty()) {
            return;
        }
        String target = entityClass.getName();
        T stored = null;
        for (TargetAgreementRule rule : rules) {
            for (String property : rule.agreedProperties(target)) {
                if (!values.containsKey(property)) {
                    continue;
                }
                if (stored == null) {
                    stored = store().findById(entityClass, id);
                    if (stored == null) {
                        return; // no stored row - the write updates nothing
                    }
                }
                Field field = fieldOf(property);
                Object value = values.get(property);
                if (field != null && !same(read(field, stored), value == NULL ? null : value)) {
                    refuseIfRelied(rule, target, id, property);
                }
            }
        }
    }

    private static void refuseIfRelied(TargetAgreementRule rule, String target, Object id, String property) {
        ValidationException refusal = rule.refuse(target, id, property);
        if (refusal != null) {
            throw refusal;
        }
    }

    /** Stands for a {@code null} value in an immutable map - {@code Map.of} refuses null values. */
    private static final Object NULL = new Object();

    /**
     * Two values of one property compared as the column holds them: numbers by value, so a decimal read
     * back with another scale, or an id bound as a {@code Long} against an {@code Integer} field, is
     * not a change.
     */
    private static boolean same(Object left, Object right) {
        if (left instanceof Number && right instanceof Number) {
            return new BigDecimal(left.toString()).compareTo(new BigDecimal(right.toString())) == 0;
        }
        if (left instanceof Number || right instanceof Number) {
            return Objects.equals(Objects.toString(left, null), Objects.toString(right, null));
        }
        return Objects.equals(left, right);
    }

    /** The entity's field backing the property, or null when it has none. */
    private Field fieldOf(String property) {
        for (Class<?> type = entityClass; type != null && type != Object.class; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(property);
                field.trySetAccessible();
                return field;
            } catch (NoSuchFieldException e) {
                // keep looking up the hierarchy
            }
        }
        return null;
    }

    private static Object read(Field field, Object entity) {
        try {
            return field.get(entity);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Cannot read " + field.getName() + " of " + entity.getClass()
                                                                                              .getName(),
                    e);
        }
    }

    /**
     * Every contributed agreement rule. Outside a running platform there is no bean container, so no
     * contribution either.
     */
    private static List<TargetAgreementRule> agreementRules() {
        return BeanProvider.isInitialzed() ? Extensions.find(TargetAgreementRule.class) : List.of();
    }

    /**
     * The model catalog this entity's refusals are translated in (dirigible #8569) - a generated
     * repository answers its model's, {@code <project>:<catalog prefix>}.
     *
     * @return the catalog, or {@code null} - the default - for refusals in the default language only
     */
    protected String messageCatalog() {
        return null;
    }

    /**
     * The catalog key of this entity's label, through which a refusal names it in the language of the
     * request (dirigible #8569) - a generated repository answers
     * {@code <project>:<catalog prefix>.t.<name>}.
     *
     * @return the fully qualified key, or {@code null} - the default - to name it by its class
     */
    protected String labelCatalogKey() {
        return null;
    }

    /**
     * The refusal of a delete the database blocked on a reference no delete rule counts (dirigible
     * #8569): a generated controller answers such a foreign-key violation with it, in the language of
     * the request, through this repository's own catalog.
     *
     * @return the refusal, to throw
     */
    public DeleteRestrictionException referencedByOthers() {
        return DeleteRefusals.referencedByOthers(messageCatalog(), label(), labelCatalogKey());
    }

    /**
     * The refusal of each business key of this entity, by the name the database puts into the violation
     * it raises - a composite key by the constraint name the model emitted, a single-column
     * {@code unique} by its column name (dirigible #8661). A generated repository answers its model's
     * keys; a write colliding with one of them is refused with that key's message rather than the
     * driver's text, whoever made the write - a REST create, a generate action, a schedule.
     *
     * @return the refusals by key name; empty - the default - when the entity declares no business key
     */
    protected Map<String, Supplier<ValidationException>> duplicateKeys() {
        return Map.of();
    }

    /**
     * The refusal a failed write is answered with when it collided with one of this entity's business
     * keys, else the failure itself. Every write of this repository already answers so; a caller that
     * runs the write inside its own unit of work - where the collision may surface only as the unit
     * commits - hands the failure of the unit here.
     *
     * @param failure what the write raised
     * @return a {@link DuplicateKeyException} carrying the key's refusal, or {@code failure} unchanged
     */
    public RuntimeException duplicateKeyOr(RuntimeException failure) {
        if (failure instanceof DuplicateKeyException) {
            return failure;
        }
        ValidationException refusal = DuplicateKeys.refusalFor(failure, duplicateKeys());
        return refusal == null ? failure : new DuplicateKeyException(refusal, failure);
    }

    /** This entity as a refusal names it - {@code ExpenseCategoryEntity} reads "Expense Category". */
    private String label() {
        String name = entityClass.getSimpleName();
        if (name.endsWith("Entity") && name.length() > "Entity".length()) {
            name = name.substring(0, name.length() - "Entity".length());
        }
        return name.replaceAll("(?<=[a-z0-9])(?=[A-Z])", " ");
    }

    /**
     * Count the entities matching a typed {@link Criteria}, in the database - without loading them.
     *
     * @param criteria the query criteria
     * @return the number of matching entities
     */
    public long count(Criteria criteria) {
        return store().count(entityClass, criteria, readLanguage());
    }

    /**
     * {@link #count(Criteria)} over the stored base values, whatever the language of the work - the
     * count a uniqueness check asks (dirigible #9596); see {@link #findAllBase(Criteria, int, int)}.
     *
     * @param criteria the query criteria, compared with the base values
     * @return the number of matching entities
     */
    protected long countBase(Criteria criteria) {
        return store().count(entityClass, criteria, null);
    }

    /**
     * The count of the entities matching a {@link Criteria} and the sum of the given numeric properties
     * over them, in one database statement - without loading a row. Any ordering is ignored.
     *
     * @param criteria the query criteria
     * @param sumProperties the numeric properties to sum; may be empty
     * @return the count and the sums, a sum of no value being zero
     */
    public Totals totals(Criteria criteria, java.util.List<String> sumProperties) {
        return store().totals(entityClass, criteria, sumProperties, readLanguage());
    }

    /**
     * The entities counted, summed and averaged by group, in the database - without loading a row
     * (dirigible #9352). A group of fewer rows than the query's minimum is not answered.
     *
     * @param query what to group by, what to compute and which rows to count
     * @return the groups, in the query's order
     */
    public Groups groups(GroupedQuery query) {
        return store().groups(entityClass, query, readLanguage());
    }

    /**
     * @return the number of stored entities of this repository's type
     */
    public long count() {
        return store().count(entityClass);
    }

    /**
     * Execute a named-parameter HQL/JPQL query bound to this repository's entity. On a
     * {@code @Multilingual} entity the rows are translated after the query, in the order the query gave
     * them: the query's own conditions and order apply to the base values. A read that must match or
     * order by the translation goes through {@link #findWhere(String, Map, String, int, int)} or a
     * {@link Criteria}.
     *
     * @param hql the query string
     * @param parameters named parameter bindings
     * @return the query results
     */
    public List<T> query(String hql, Map<String, Object> parameters) {
        return store().translate(entityClass, store().query(entityClass, hql, parameters), readLanguage());
    }

    /**
     * One page of {@link #query(String, Map)}, bounded in the database (dirigible #7982), translated
     * the same way. The query should carry an {@code order by}, or the page is a slice of an undefined
     * order.
     *
     * @param hql the query string
     * @param parameters named parameter bindings
     * @param limit max rows to return; non-positive means unlimited
     * @param offset rows to skip; non-positive means none
     * @return the requested page
     */
    public List<T> query(String hql, Map<String, Object> parameters, int limit, int offset) {
        return store().translate(entityClass, store().query(entityClass, hql, parameters, limit, offset), readLanguage());
    }

    /**
     * Run a {@code select count(...)} HQL query over this repository's entity - a filtered count in the
     * database, without loading the rows (dirigible #7982).
     *
     * @param countHql the HQL query, selecting a single count
     * @param parameters named parameter bindings
     * @return the count
     */
    public long countQuery(String countHql, Map<String, Object> parameters) {
        return store().countQuery(entityClass, countHql, parameters);
    }

    /**
     * Put back, onto an entity about to be updated, the stored base value of every property a read in
     * the language of the work translated - the write-side guard of a {@code @Multilingual} entity
     * (dirigible #8735). A record read translated and saved whole carries the translations; without
     * this they would overwrite the base values. Exactly the properties the record has a translation of
     * are kept; in a language the record has no translation in, or without a language, the entity is
     * left as it is. Reads only the language row of this record and, when it has one, the stored row. A
     * property sent with another value than its translation is an edit the application cannot store
     * (translations come only from the seeds), so the update is refused with a 409 naming it rather
     * than answered 200 with the edit dropped (dirigible #9597).
     *
     * @param entity the entity about to be updated
     * @return the same entity
     * @throws ConflictException naming the first property whose translated value the write changes
     */
    protected T keepBaseValues(T entity) {
        List<String> edited = store().keepBaseValues(entityClass, entity, readLanguage());
        if (!edited.isEmpty()) {
            throw new ConflictException(translatedRefusal(edited.get(0)));
        }
        return entity;
    }

    /**
     * The refusal of an edit of a property's translated value. A generated repository names the
     * property by its catalog label; this default names it by the property.
     *
     * @param property the translated property the write changes
     * @return the refusal
     */
    protected ValidationException translatedRefusal(String property) {
        return FieldRefusals.translated(null, property, property, null);
    }

    /**
     * The language a read of a {@code @Multilingual} entity is in (dirigible #9165): the work's own -
     * the thread's bound language, else the request's {@code Accept-Language} - as its primary subtag.
     * Work without a person (a job, a timer) has none and reads the base values, never the
     * installation's default (#9147).
     */
    private static String readLanguage() {
        return EffectiveLanguage.find()
                                .flatMap(AppLanguage::of)
                                .map(AppLanguage::code)
                                .orElse(null);
    }

    /**
     * Takes the lock that stands for a whole register shared, until the current unit of work ends -
     * what a write judged against a period register holds, so a write that closes a date waits for it
     * (dirigible #9969). Call it inside {@link UnitOfWork#run}.
     *
     * @param register the register, as {@code <model>/<entity>}
     */
    public void lockRegisterForShare(String register) {
        BeanProvider.getBean(RegisterLocks.class)
                    .lock(register, false);
    }

    /**
     * Takes the lock that stands for a whole register exclusively, until the current unit of work ends
     * - what a write that can close a date holds: a period created, its bounds moved, its status
     * changed (dirigible #9969). Call it inside {@link UnitOfWork#run}, after the register rows the
     * write locks.
     *
     * @param register the register, as {@code <model>/<entity>}
     */
    public void lockRegisterForUpdate(String register) {
        BeanProvider.getBean(RegisterLocks.class)
                    .lock(register, true);
    }

    /**
     * The shared {@link JavaEntityStore} bean. Fetched lazily so the repository (a client bean built by
     * the engine's component container, not a Spring-scanned bean) can reach the platform store.
     *
     * @return the platform {@link JavaEntityStore} singleton
     */
    protected JavaEntityStore store() {
        return BeanProvider.getBean(JavaEntityStore.class);
    }
}
