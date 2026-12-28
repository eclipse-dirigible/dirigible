/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.initializers.synchronizer;

import org.apache.commons.io.FilenameUtils;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.artefact.Artefact;
import org.eclipse.dirigible.components.base.artefact.ArtefactLifecycle;
import org.eclipse.dirigible.components.base.artefact.ArtefactProblemReporter;
import org.eclipse.dirigible.components.base.artefact.ArtefactPhase;
import org.eclipse.dirigible.components.base.artefact.topology.TopologicalDepleter;
import org.eclipse.dirigible.components.base.artefact.topology.TopologicalSorter;
import org.eclipse.dirigible.components.base.artefact.topology.TopologyFactory;
import org.eclipse.dirigible.components.base.artefact.topology.TopologyWrapper;
import org.eclipse.dirigible.components.base.healthcheck.status.HealthCheckStatus;
import org.eclipse.dirigible.components.base.healthcheck.status.HealthCheckStatus.Jobs.JobStatus;
import org.eclipse.dirigible.components.base.readiness.ArtefactCensus;
import org.eclipse.dirigible.components.base.registry.RegistryMutationTracker;
import org.eclipse.dirigible.components.base.script.ScriptEngineUnavailableException;
import org.eclipse.dirigible.components.base.synchronizer.SynchronizationWatcher;
import org.eclipse.dirigible.components.base.synchronizer.Synchronizer;
import org.eclipse.dirigible.components.base.synchronizer.SynchronizerCallback;
import org.eclipse.dirigible.components.base.tenant.TenantArtefactLedger;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.initializers.definition.Definition;
import org.eclipse.dirigible.components.initializers.definition.DefinitionService;
import org.eclipse.dirigible.components.initializers.definition.DefinitionState;
import org.eclipse.dirigible.components.initializers.synchronizer.tenants.TenantArtefactLedgerService;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.text.ParseException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

/**
 * The Class SynchronizationProcessor.
 */
@Component
@Scope("singleton")
public class SynchronizationProcessor implements SynchronizationWalkerCallback, SynchronizerCallback, DisposableBean {

    /** The Constant logger. */
    private static final Logger logger = LoggerFactory.getLogger(SynchronizationProcessor.class);

    /** The definitions. */
    private final Map<Synchronizer<? extends Artefact, ?>, Map<String, Definition>> definitions =
            Collections.synchronizedMap(new HashMap<>());

    /** The artefacts. */
    private final Map<String, Artefact> artefacts = Collections.synchronizedMap(new HashMap<>());

    /** The repository. */
    private final IRepository repository;

    /** The synchronizers. */
    private final List<Synchronizer<?, ?>> synchronizers;

    /** The errors. */
    private final Set<String> errors = Collections.synchronizedSet(new HashSet<>());

    /** The definition service. */
    private final DefinitionService definitionService;

    /** The synchronization watcher. */
    private final SynchronizationWatcher synchronizationWatcher;

    /** Tells whether a client is publishing to (or unpublishing from) the registry. */
    private final RegistryMutationTracker registryMutationTracker;

    /** Restricts the per-tenant fan-out to the tenants being initialized. */
    private final TenantContext tenantContext;

    /** The outcome of each per-tenant artefact, per tenant. */
    private final TenantArtefactLedgerService tenantArtefactLedger;

    /**
     * Surfaces FAILED/FATAL artefacts in the Problems view; absent in an assembly without that store.
     */
    private final ObjectProvider<ArtefactProblemReporter> problemReporter;

    /** The initialized. */
    private final AtomicBoolean initialized;

    /** The prepared. */
    private final AtomicBoolean prepared;

    /** The processing. */
    private final AtomicBoolean processing;

    /**
     * When the FAILED artefacts left by the last pass are due one more START attempt (#7248), or -1
     * when the last pass left none. JVM-local on purpose: the boot pass processes everything anyway.
     */
    private final AtomicLong failedRetryDueAt = new AtomicLong(-1);

    /**
     * The unchanged definitions whose stored artefacts could not be brought in line with their files in
     * the last pass. Nothing is created from those rows (#9860).
     */
    private final Map<String, UnfollowedDefinition> unfollowedDefinitions = new ConcurrentHashMap<>();

    /**
     * The keys of the artefacts that failed because the script engine their handler needs is not
     * deployed (#8176). That is a property of the edition, not a transient failure, so such an artefact
     * is not attempted again until its file changes. JVM-local on purpose: the process that recorded it
     * is the one without the engine, and the boot pass of another one attempts everything anyway.
     */
    private final Set<String> missingEngineFailures = ConcurrentHashMap.newKeySet();

    /**
     * Instantiates a new synchronization processor.
     *
     * @param repository the repository
     * @param synchronizers the synchronizers
     * @param definitionService the definition service
     * @param synchronizationWatcher the synchronization watcher
     * @param registryMutationTracker the registry mutation tracker
     * @param tenantContext the tenant context
     * @param tenantArtefactLedger the outcome of each per-tenant artefact, per tenant
     */
    @Autowired
    public SynchronizationProcessor(IRepository repository, List<Synchronizer<?, ?>> synchronizers, DefinitionService definitionService,
            SynchronizationWatcher synchronizationWatcher, RegistryMutationTracker registryMutationTracker, TenantContext tenantContext,
            TenantArtefactLedgerService tenantArtefactLedger, ObjectProvider<ArtefactProblemReporter> problemReporter) {
        this.repository = repository;
        this.synchronizers = Collections.synchronizedList(synchronizers);
        logger.info("Registered [{}] synchronizers: [{}]", synchronizers.size(), synchronizers);

        this.definitionService = definitionService;
        this.synchronizationWatcher = synchronizationWatcher;
        this.registryMutationTracker = registryMutationTracker;
        this.tenantContext = tenantContext;
        this.tenantArtefactLedger = tenantArtefactLedger;
        this.problemReporter = problemReporter;
        this.synchronizers.forEach(s -> s.setCallback(this));

        this.initialized = new AtomicBoolean(false);
        this.prepared = new AtomicBoolean(false);
        this.processing = new AtomicBoolean(false);
    }

    /**
     * Prepare synchronizers.
     */
    public synchronized void prepareSynchronizers() {
        logger.info("Preparing synchronizers...");
        this.synchronizers.forEach(s -> s.getService()
                                         .setRunningToAll(false));
        try {
            this.synchronizationWatcher.initialize(getRegistryFolder());
            prepared.set(true);
            logger.info("Synchronizers have been preapred.");
        } catch (IOException | InterruptedException e) {
            logger.error(e.getMessage(), e);
        }
    }

    /**
     * Gets the registry folder.
     *
     * @return the registry folder
     */
    public String getRegistryFolder() {
        String internalRegistryPath = repository.getInternalResourcePath(IRepositoryStructure.PATH_REGISTRY_PUBLIC);
        File registry = Path.of(internalRegistryPath)
                            .toFile();
        if (!registry.exists()) {
            registry.mkdirs();
        }
        return internalRegistryPath;
    }

    /** How long {@link #forceProcessSynchronizers()} waits for a full pass to run after the force. */
    private static final long FORCE_SYNC_TIMEOUT_MILLIS = 5 * 60 * 1000L;

    /**
     * Pause of a tenant initialization before it follows again a file that could not be followed. Each
     * attempt logs its failure in full, hence no more often than the idle retry.
     */
    private static final long UNFOLLOWED_RETRY_MILLIS = 30 * 1000L;

    /** Pause between retries while another synchronization run holds the processing slot. */
    private static final long FORCE_SYNC_RETRY_MILLIS = 100L;

    /**
     * Force process synchronizers and wait (bounded) until a full pass has actually run.
     *
     * <p>
     * {@link #processSynchronizers()} silently skips when the runtime is not prepared yet or when
     * another synchronization (e.g. the scheduled {@code SynchronizationJob}) is mid-run. Callers of
     * the <i>force</i> variant - tests and the IDE publish flow - rely on the registry state being
     * reconciled when this method returns, so a silent skip is a race: the caller immediately queries
     * for an artefact the skipped pass never persisted. This method therefore retries until the force
     * flag has been consumed by a completed pass (ours or a concurrent one) and no run is still in
     * progress, up to {@link #FORCE_SYNC_TIMEOUT_MILLIS}.
     */
    public void forceProcessSynchronizers() {
        this.synchronizationWatcher.force();
        long deadline = System.currentTimeMillis() + FORCE_SYNC_TIMEOUT_MILLIS;
        while (true) {
            processSynchronizers();
            if (!synchronizationWatcher.isModified() && !isSynchronizationRunning()) {
                return;
            }
            if (System.currentTimeMillis() >= deadline) {
                logger.warn("Forced synchronization did not complete within [{}] ms - modified: [{}], running: [{}]",
                        FORCE_SYNC_TIMEOUT_MILLIS, synchronizationWatcher.isModified(), isSynchronizationRunning());
                return;
            }
            logger.debug("Forced synchronization is waiting for a concurrent run to finish...");
            try {
                Thread.sleep(FORCE_SYNC_RETRY_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread()
                      .interrupt();
                logger.warn("Forced synchronization wait interrupted", e);
                return;
            }
        }
    }

    /**
     * Initializes newly provisioned or activated tenants: every per-tenant artefact is created in each
     * of them, and in no other tenant (#7799).
     *
     * <p>
     * The tenants already initialized are not touched. Re-running their artefacts - what blanking the
     * checksums of every per-tenant definition used to do - is not merely redundant: it alters every
     * tenant's tables again, re-imports seed rows a tenant deleted, and resets seeded rows a tenant
     * edited. So the per-tenant fan-out is restricted to the given tenants, and the stored artefacts
     * are applied to them as NEW, whatever lifecycle the shared artefact row carries - for these
     * tenants the artefacts do not exist yet.
     *
     * <p>
     * The pass holds the same processing slot as a full pass, so the two never interleave, and it waits
     * (bounded) for the boot pass and for a running pass. The shared artefact rows are restored when it
     * ends: a synchronizer registers its state on the one row every tenant shares, and the state of
     * this initialization belongs to the tenants it ran for, which the {@link TenantArtefactLedger}
     * records. A definition that is new or modified is left to the next full pass, which applies it to
     * every tenant, these included.
     *
     * @param tenantIds the ids of the tenants to initialize
     * @throws IllegalStateException when no synchronization slot could be claimed in time, or the
     *         stored artefacts of some file could not be brought in line with it in time
     */
    public void initializeTenants(Set<String> tenantIds) {
        initializeTenants(tenantIds, FORCE_SYNC_TIMEOUT_MILLIS, UNFOLLOWED_RETRY_MILLIS);
    }

    void initializeTenants(Set<String> tenantIds, long timeoutMillis, long pauseMillis) {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        claimForTenantInitialization(tenantIds, deadline);
        while (!followUnfollowedDefinitions()) {
            Set<String> unfollowed = Set.copyOf(unfollowedDefinitions.keySet());
            // another pass may run meanwhile, and follow them too
            processing.set(false);
            if (System.currentTimeMillis() + pauseMillis >= deadline) {
                throw new IllegalStateException("The tenants " + tenantIds + " cannot be initialized, because the stored artefacts of "
                        + unfollowed + " cannot be brought in line with their files");
            }
            pauseTenantInitialization(tenantIds, pauseMillis);
            claimForTenantInitialization(tenantIds, deadline);
        }
        List<SharedState> sharedStates = List.of();
        try {
            logger.info("Initializing tenants [{}]...", tenantIds);
            tenantArtefactLedger.clear(tenantIds);
            sharedStates = retrieveMultitenantArtefacts();
            List<Artefact> artefactsToCreate = new ArrayList<>(sharedStates.size());
            for (SharedState state : sharedStates) {
                Artefact artefact = state.artefact();
                artefact.setLifecycle(ArtefactLifecycle.NEW);
                artefact.setPhase(ArtefactPhase.CREATE);
                artefactsToCreate.add(artefact);
            }
            tenantContext.executeScopedTo(tenantIds, () -> {
                completeArtefacts(artefactsToCreate);
                return null;
            });
            logger.info("Initialization of tenants [{}] has completed - [{}] artefacts processed.", tenantIds, artefactsToCreate.size());
        } finally {
            sharedStates.forEach(SharedState::restore);
            processing.set(false);
        }
    }

    /**
     * Claims the processing slot for an initialization of tenants, once the boot pass is done.
     *
     * @param tenantIds the tenants the initialization is for
     * @param deadline when to give up
     */
    private void claimForTenantInitialization(Set<String> tenantIds, long deadline) {
        while (!(prepared.get() && initialized.get() && processing.compareAndSet(false, true))) {
            if (System.currentTimeMillis() >= deadline) {
                throw new IllegalStateException(
                        "The initialization of tenants " + tenantIds + " could not start before its deadline - prepared: [" + prepared.get()
                                + "], initialized: [" + initialized.get() + "], running: [" + processing.get() + "]");
            }
            pauseTenantInitialization(tenantIds, FORCE_SYNC_RETRY_MILLIS);
        }
    }

    private static void pauseTenantInitialization(Set<String> tenantIds, long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread()
                  .interrupt();
            throw new IllegalStateException("Interrupted while waiting to initialize tenants " + tenantIds, e);
        }
    }

    /**
     * Follows again the files the last pass could not follow, before a tenant is created from their
     * rows. One that another instance has processed anew meanwhile is left to the next pass.
     *
     * @return true, if none is left
     */
    private boolean followUnfollowedDefinitions() {
        try {
            followAgain();
            return unfollowedDefinitions.isEmpty();
        } catch (Throwable e) {
            processing.set(false);
            throw e;
        }
    }

    private void followAgain() {
        for (UnfollowedDefinition unfollowed : List.copyOf(unfollowedDefinitions.values())) {
            Definition definition = unfollowed.definition();
            Definition current = definitionService.findByKey(definition.getKey());
            if (current == null || DefinitionState.PARSED != current.getState()
                    || !Objects.equals(current.getChecksum(), definition.getChecksum())) {
                unfollowedDefinitions.remove(definition.getKey());
            } else {
                followFile(unfollowed.synchronizer(), definition);
            }
        }
    }

    /**
     * The per-tenant artefacts of the definitions every full pass has processed, with the state their
     * shared rows carry. A FATAL artefact is left out, as the full pass leaves it out.
     *
     * @return the artefacts and their shared states
     */
    private List<SharedState> retrieveMultitenantArtefacts() {
        List<Synchronizer<?, ?>> multitenantSynchronizers = synchronizers.stream()
                                                                         .filter(Synchronizer::multitenantExecution)
                                                                         .toList();
        Set<String> types = multitenantSynchronizers.stream()
                                                    .map(Synchronizer::getArtefactType)
                                                    .collect(Collectors.toSet());
        List<SharedState> states = new ArrayList<>();
        for (Definition definition : definitionService.findByTypes(types)) {
            if (DefinitionState.PARSED != definition.getState()) {
                continue;
            }
            multitenantSynchronizers.stream()
                                    .filter(synchronizer -> synchronizer.getArtefactType()
                                                                        .equals(definition.getType()))
                                    .findFirst()
                                    .ifPresent(synchronizer -> synchronizer.retrieve(definition.getLocation())
                                                                           .stream()
                                                                           .filter(artefact -> ArtefactLifecycle.FATAL != artefact.getLifecycle())
                                                                           .forEach(artefact -> states.add(
                                                                                   SharedState.of(synchronizer, artefact))));
        }
        return states;
    }

    /**
     * The state a shared artefact row carried before an initialization of tenants ran over it.
     *
     * @param synchronizer the synchronizer owning the artefact
     * @param artefact the artefact
     * @param lifecycle the lifecycle the row carried
     * @param phase the phase the row carried
     * @param error the error the row carried
     */
    private record SharedState(Synchronizer<Artefact, ?> synchronizer, Artefact artefact, ArtefactLifecycle lifecycle, ArtefactPhase phase,
            String error) {

        @SuppressWarnings("unchecked")
        static SharedState of(Synchronizer<?, ?> synchronizer, Artefact artefact) {
            return new SharedState((Synchronizer<Artefact, ?>) synchronizer, artefact, artefact.getLifecycle(), artefact.getPhase(),
                    artefact.getError());
        }

        /**
         * Writes the row back as it was. Some synchronizers save the artefact directly while they complete
         * it, so the row may hold a lifecycle of this initialization even where no state was registered.
         */
        void restore() {
            try {
                artefact.setPhase(phase);
                synchronizer.setStatus(artefact, lifecycle, error);
            } catch (RuntimeException ex) {
                logger.error("Failed to restore the shared state [{}] of artefact [{}] after a tenant initialization", lifecycle,
                        artefact.getKey(), ex);
            }
        }
    }

    /**
     * Forgets the per-tenant outcomes of an artefact that has been cleaned up.
     *
     * @param artefact the artefact
     */
    private void forgetTenantOutcomes(Artefact artefact) {
        try {
            tenantArtefactLedger.forget(artefact.getKey());
        } catch (RuntimeException ex) {
            logger.warn("Failed to forget the per-tenant outcomes of artefact [{}]", artefact.getKey(), ex);
        }
    }

    /**
     * Process synchronizers.
     */
    public void processSynchronizers() {

        if (!isSynchronizationNeeded() && !isFailedRetryDue()) {
            logger.debug("Skipping synchronization since it is not needed...");
            return;
        }
        // The checks above are only the cheap skip; this is the claim. The scheduled job and a
        // forceProcessSynchronizers() caller can both pass them, and two passes at once share the
        // definitions/artefacts working set and insert the same artefacts twice (#7655).
        if (!processing.compareAndSet(false, true)) {
            logger.debug("Skipping synchronization since another one has just claimed it...");
            return;
        }
        logger.info("Executing synchronization...");

        org.eclipse.dirigible.components.base.readiness.PlatformReadiness.getInstance()
                                                                         .passStarted();
        synchronizationWatcher.reset();
        // Sampled before the walk, compared at cleanup: a publish that came and went while this pass
        // ran is as dangerous as one still in flight.
        long mutationsBeforePass = registryMutationTracker.completedMutations();
        // The artefacts whose source is gone, or no longer declares them, and whose cleanup a collaborator
        // refused (#9845).
        List<RefusedCleanup> refusedCleanups = new ArrayList<>();

        try {

            prepare();

            // prepare map
            synchronizers.forEach(s -> definitions.put(s, Collections.synchronizedMap(new HashMap<>())));

            logger.trace("Collecting files...");

            // collect definitions for processing
            collectFiles();

            logger.debug("Collecting files done. {} known types of definitions collected - {}.", synchronizers.size(),
                    synchronizers.stream()
                                 .map(Synchronizer::getArtefactType)
                                 .toList());
            logger.trace("Loading definitions...");

            // mark the deleted definitions, which previousely processed
            markDeleted();

            // parse definitions to artefacts
            parseDefinitions();

            int countNew = 0;
            int countModified = 0;
            int countFailed = 0;
            for (Artefact artefact : artefacts.values()) {
                if (ArtefactLifecycle.NEW.equals(artefact.getLifecycle())) {
                    logger.debug("Processing a new artefact: {}", artefact.getKey());
                    countNew++;
                }
                if (ArtefactLifecycle.MODIFIED.equals(artefact.getLifecycle())) {
                    logger.debug("Processing a modified artefact: {}", artefact.getKey());
                    countModified++;
                }
                if (ArtefactLifecycle.FAILED.equals(artefact.getLifecycle()) && !isMissingItsEngine(artefact)) {
                    countFailed++;
                }
            }

            logger.debug("Loading of [{}] definitions done. [{}] artefacts found in total. [{}] new and [{}] modified.", definitions.size(),
                    artefacts.size(), countNew, countModified);

            if (countNew > 0 || countModified > 0 || !initialized.get()) {
                completeArtefacts(artefacts.values()
                                           .stream()
                                           .filter(artefact -> !isMissingItsEngine(artefact))
                                           .toList());
            } else if (countFailed > 0) {
                retryFailed();
            }

            logger.trace("Cleaning up removed artefacts...");

            // An artefact whose source is gone is removed - UNLESS a publish was in flight while this
            // pass ran. A publish replaces a collection by DELETING it and copying it back
            // milliseconds later, and a pass that looks into that hole deletes artefacts whose
            // sources are about to reappear. That is not cosmetic: a reconciler that rebuilds from
            // the WHOLE artefact set - the client-Java batch compile - then compiles a half-empty
            // codebase, the batch fails as a whole, and the instance is left with no controllers
            // registered until something else changes.
            //
            // The question asked is "was a client writing to the registry", NOT "did the registry
            // change": the file-system watcher reports a genuine deletion exactly like a publish, so
            // keying on it would defer every deletion by a pass. A publish always ends by marking the
            // registry modified, which schedules the next pass - and forceProcessSynchronizers()
            // waits for it - so the deferred cleanup happens promptly.
            boolean registryChangedDuringPass =
                    registryMutationTracker.isMutating() || registryMutationTracker.completedMutations() != mutationsBeforePass;
            // The same walk collects what stays registered for the census (#7533), keyed so that a
            // service shared by two synchronizers counts its artefacts once.
            Map<String, Artefact> remaining = new HashMap<>();
            // The artefacts still in a failed state after this pass - surfaced in the Problems view below.
            List<Artefact> failedArtefacts = new ArrayList<>();
            for (Synchronizer synchronizer : synchronizers) {
                List<? extends Artefact> registered = synchronizer.getService()
                                                                  .getAll();
                for (Artefact artefact : registered) {
                    if (synchronizer.isAccepted(artefact.getType())) {
                        if (isSourceGone(artefact) || synchronizer.isRetired(artefact)) {
                            if (registryChangedDuringPass) {
                                logger.info(
                                        "Source of artefact [{}] is missing or no longer declares it, but the registry changed during this pass - deferring its cleanup to the next one",
                                        artefact.getLocation());
                                remaining.put(artefact.getKey(), artefact);
                            } else {
                                cleanup(synchronizer, artefact);
                                if (synchronizer.isCleanupRefused(artefact)) {
                                    refusedCleanups.add(new RefusedCleanup(synchronizer, artefact));
                                }
                            }
                        } else {
                            remaining.put(artefact.getKey(), artefact);
                            if (ArtefactLifecycle.FAILED == artefact.getLifecycle() || ArtefactLifecycle.FATAL == artefact.getLifecycle()) {
                                failedArtefacts.add(artefact);
                            }
                        }
                    }
                }
            }
            retryRefusedCleanups(refusedCleanups);
            // What is still refused stays registered, reported and retried like any other failure.
            for (RefusedCleanup refused : refusedCleanups) {
                remaining.put(refused.artefact()
                                     .getKey(),
                        refused.artefact());
                failedArtefacts.add(refused.artefact());
            }
            // Reflect the outcome in the Problems view: a failure (a deploy or parse that could not
            // reconcile) becomes a problem the developer sees, and a healed or removed artefact's
            // problem is cleared. One reconcile over the authoritative failed set, skipped where the
            // Problems store is not on the classpath.
            problemReporter.ifAvailable(reporter -> reporter.reconcileSynchronizationProblems(failedArtefacts));
            logger.trace("Cleaning up removed artefacts done.");

            // finishing
            for (Synchronizer synchronizer : synchronizers) {
                synchronizer.finishing();
            }
            logger.trace("Finalization step done.");

            // The census is taken AFTER finishing, from a fresh read: a synchronizer may settle its
            // artefacts' lifecycles there - the client-Java batch compile marks the sources it could not
            // compile or wire FAILED in finishing() - and a census of the instances read before it
            // reported them as healthy until some later pass re-counted (#8239).
            org.eclipse.dirigible.components.base.readiness.PlatformReadiness.getInstance()
                                                                             .recordArtefacts(takeCensus(remaining.keySet()));

            // report results
            getErrors().forEach(errMsg -> {
                logger.error("Error occured during synchronization: [{}]", errMsg);
            });

            logger.info("Processing synchronizers completed!");

        } finally {
            int countCreated = 0;
            int countUpdated = 0;
            int countFailed = 0;
            int countFatal = 0;
            for (Artefact artefact : artefacts.values()) {
                if (ArtefactLifecycle.CREATED.equals(artefact.getLifecycle()))
                    countCreated++;
                if (ArtefactLifecycle.UPDATED.equals(artefact.getLifecycle()))
                    countUpdated++;
                if (ArtefactLifecycle.FAILED.equals(artefact.getLifecycle()) && !isMissingItsEngine(artefact))
                    countFailed++;
                if (ArtefactLifecycle.FATAL.equals(artefact.getLifecycle()))
                    countFatal++;
            }
            logger.debug("Processing synchronizers done. {} artefacts processed in total. {} ({}/{}) successful, {} failed and {} fatal.",
                    artefacts.size(), countCreated + countUpdated, countCreated, countUpdated, countFailed, countFatal);
            scheduleFailedRetry(countFailed + refusedCleanups.size() + unfollowedDefinitions.size());
            // clear maps
            definitions.clear();
            artefacts.clear();

            initialized.set(true);
            processing.set(false);
            // The queue is depleted - the instance is READY (#6448). Artefacts that parked FAILED
            // after their retries degrade the state but never block it. Deliberately in the finally:
            // the boot gate is keyed to this latch, so a pass that THREW must not pin the instance at
            // INITIALIZING forever - one broken pass blocks traffic no more than one broken artefact.
            org.eclipse.dirigible.components.base.readiness.PlatformReadiness.getInstance()
                                                                             .passCompleted(getErrors().size());
        }
    }

    /**
     * An artefact whose source is gone, or no longer declares it, and whose cleanup a collaborator
     * refused.
     */
    private record RefusedCleanup(Synchronizer<Artefact, ?> synchronizer, Artefact artefact) {
    }

    private void cleanup(Synchronizer<Artefact, ?> synchronizer, Artefact artefact) {
        synchronizer.cleanup(artefact);
        missingEngineFailures.remove(artefact.getKey());
        // one that stays registered, refused or left to another instance, keeps its outcomes
        if (synchronizer.multitenantExecution() && synchronizer.getService()
                                                               .findByKey(artefact.getKey()) == null) {
            forgetTenantOutcomes(artefact);
        }
    }

    /**
     * Attempts the refused cleanups again as long as one of them succeeds: the artefacts of a removed
     * project are cleaned up in no particular order, so a view may be refused only because the view
     * reading it was still to be dropped.
     *
     * @param refusedCleanups the refused cleanups, left with those refused to the end
     */
    private void retryRefusedCleanups(List<RefusedCleanup> refusedCleanups) {
        boolean progress = !refusedCleanups.isEmpty();
        while (progress) {
            progress = refusedCleanups.removeIf(refused -> {
                cleanup(refused.synchronizer(), refused.artefact());
                return !refused.synchronizer()
                               .isCleanupRefused(refused.artefact());
            });
        }
    }

    /**
     * The census of the registered artefacts as the synchronizers' services hold them now.
     *
     * @param registeredKeys the keys of the artefacts that stay registered after the cleanup
     * @return the census
     */
    private ArtefactCensus takeCensus(Set<String> registeredKeys) {
        Map<String, Artefact> registered = new HashMap<>();
        for (Synchronizer synchronizer : synchronizers) {
            List<? extends Artefact> held = synchronizer.getService()
                                                        .getAll();
            for (Artefact artefact : held) {
                if (synchronizer.isAccepted(artefact.getType()) && registeredKeys.contains(artefact.getKey())) {
                    registered.put(artefact.getKey(), artefact);
                }
            }
        }
        return ArtefactCensus.of(registered.values());
    }

    /**
     * Runs the artefacts through the phases - topological order, PREPARE, then CREATE / UPDATE / START
     * per synchronizer, and the cross-retry of whatever is left undepleted. The machinery of a pass,
     * shared by the full pass and the initialization of newly activated tenants.
     *
     * @param values the artefacts
     */
    private void completeArtefacts(Collection<? extends Artefact> values) {
        TopologicalSorter<TopologyWrapper<? extends Artefact>> sorter = new TopologicalSorter<>();
        TopologicalDepleter<TopologyWrapper<? extends Artefact>> depleter = new TopologicalDepleter<>();

        List<TopologyWrapper<? extends Artefact>> wrappers = TopologyFactory.wrap(values, synchronizers);

        logger.trace("Topological sorting...");

        // topological sorting by dependencies
        wrappers = sorter.sort(wrappers);

        // reverse the order
        Collections.reverse(wrappers);

        logger.trace("Preparing for processing...");

        Set<TopologyWrapper<? extends Artefact>> undepleted = new HashSet<>();

        // preparing and depleting
        for (Synchronizer<? extends Artefact, ?> synchronizer : synchronizers) {
            Set<TopologyWrapper<? extends Artefact>> unmodifiable = wrappers.stream()
                                                                            .filter(w -> w.getSynchronizer()
                                                                                          .equals(synchronizer))
                                                                            .collect(Collectors.toSet());
            try {
                Set<TopologyWrapper<? extends Artefact>> results = depleter.deplete(unmodifiable, ArtefactPhase.PREPARE);
                undepleted.addAll(results);
                registerErrors(results, ArtefactLifecycle.PREPARED);
            } catch (Exception e) {
                logger.error(e.getMessage(), e);
                addError(e.getMessage());
            }
        }
        logger.trace("Preparing for processing done.");

        // return back to the sorted the order
        Collections.reverse(wrappers);

        logger.trace("Processing of artefacts...");
        // processing and depleting
        for (Synchronizer<? extends Artefact, ?> synchronizer : synchronizers) {
            HealthCheckStatus.getInstance()
                             .getJobs()
                             .setStatus(synchronizer.getClass()
                                                    .getSimpleName(),
                                     JobStatus.Running);
            Set<TopologyWrapper<? extends Artefact>> unmodifiable = wrappers.stream()
                                                                            .filter(w -> w.getSynchronizer()
                                                                                          .equals(synchronizer))
                                                                            .collect(Collectors.toSet());
            try {

                // phase create
                Set<TopologyWrapper<? extends Artefact>> results = depleter.deplete(unmodifiable, ArtefactPhase.CREATE);
                undepleted.addAll(results);
                registerErrors(results, ArtefactLifecycle.CREATED);

                // phase update
                results = depleter.deplete(unmodifiable, ArtefactPhase.UPDATE);
                undepleted.addAll(results);
                registerErrors(results, ArtefactLifecycle.UPDATED);

                // phase start
                results = depleter.deplete(unmodifiable, ArtefactPhase.START);
                undepleted.addAll(results);
                registerErrors(results, ArtefactLifecycle.STARTED);

            } catch (Exception e) {
                logger.error(e.getMessage(), e);
                addError(e.getMessage());
                HealthCheckStatus.getInstance()
                                 .getJobs()
                                 .setStatus(synchronizer.getClass()
                                                        .getSimpleName(),
                                         JobStatus.Failed);
            }
            HealthCheckStatus.getInstance()
                             .getJobs()
                             .setStatus(synchronizer.getClass()
                                                    .getSimpleName(),
                                     JobStatus.Succeeded);
        }

        // Processing of cross-synchronizer artefacts once again due to eventual dependency issues
        int crossRetryCount = DirigibleConfig.SYNCHRONIZER_CROSS_RETRY_COUNT.getIntValue();
        int crossRetryInterval = DirigibleConfig.SYNCHRONIZER_CROSS_RETRY_INTERVAL_MILLIS.getIntValue();
        int retryCount = 0;
        // No retry gives an artefact the engine its handler needs (#8176).
        undepleted.removeIf(wrapper -> isMissingItsEngine(wrapper.getArtefact()));
        if (!undepleted.isEmpty()) {
            logger.warn("Cross-processing of undepleated artefacts...");
            try {
                while (!undepleted.isEmpty()) {
                    logger.info("Wait [{}] millis before next retry", crossRetryInterval);
                    Thread.sleep(crossRetryInterval);
                    // An artefact unpublished while the loop waits is the cleanup's, not the retry's: kept,
                    // it held the pass - and with it its own removal - for the rest of the loop (#8218).
                    undepleted.removeIf(wrapper -> isSourceGone(wrapper.getArtefact()));
                    if (undepleted.isEmpty()) {
                        break;
                    }

                    logger.info("Retry [{}] - cross-processing of [{}] undepleated artefacts: [{}]", (retryCount + 1), undepleted.size(),
                            undepleted);
                    // Progress for the readiness endpoint and the IDE indicator (#6448).
                    org.eclipse.dirigible.components.base.readiness.PlatformReadiness.getInstance()
                                                                                     .passProgress(undepleted.size());
                    Set<TopologyWrapper<? extends Artefact>> cross = new HashSet<>();
                    Set<TopologyWrapper<? extends Artefact>> results = depleter.deplete(undepleted, ArtefactPhase.PREPARE);
                    cross.addAll(results);
                    registerErrors(results, ArtefactLifecycle.PREPARED);

                    results = depleter.deplete(undepleted, ArtefactPhase.CREATE);
                    cross.addAll(results);
                    registerErrors(results, ArtefactLifecycle.CREATED);

                    results = depleter.deplete(undepleted, ArtefactPhase.UPDATE);
                    cross.addAll(results);
                    registerErrors(results, ArtefactLifecycle.UPDATED);

                    results = depleter.deplete(undepleted, ArtefactPhase.START);
                    cross.addAll(results);
                    registerErrors(results, ArtefactLifecycle.STARTED);

                    String crossArtefactsLeft = cross.stream()
                                                     .map(e -> e.getArtefact()
                                                                .getKey())
                                                     .collect(Collectors.joining(", "));

                    logger.warn("Retrying to deplete artefacts left after cross-processing: [{}] ", crossArtefactsLeft);

                    undepleted.clear();
                    undepleted.addAll(cross);

                    if (++retryCount == crossRetryCount) {
                        logger.error("Final retry completed. Left artefacts after cross-processing: [{}]", crossArtefactsLeft);
                        break;
                    }

                    logger.info("Retry [{}] completed - left [{}] undepleated artefacts: [{}].", retryCount, undepleted.size(), undepleted);
                }
            } catch (Exception e) {
                logger.error("Error occurred while cross-processing of undepleated artefacts", e);
            }
            logger.warn("Cross-processing of undepleated artefacts done.");
        }

        logger.trace("Processing of artefacts done.");
    }

    public boolean isSynchronizationNeeded() {
        logger.debug("Checking whether synchronization is needed...");

        if (!this.synchronizationWatcher.isModified() && initialized.get()) {
            logger.debug("Skipped synchronization as NO changes in the Registry.");
            return false;
        }

        if (!prepared.get()) {
            logger.debug("Skipped synchronization as the runtime is NOT prepared yet.");
            return false;
        }

        if (isSynchronizationRunning()) {
            logger.debug("Skipped synchronization as it is CURRENTLY IN PROGRESS.");
            return false;
        }

        return true;
    }

    /**
     * Whether the FAILED artefacts the last pass left are due one more START attempt (#7248). Kept out
     * of {@link #isSynchronizationNeeded()} on purpose: that answer means "the registry changed", and
     * the test framework waits on it for a quiet period.
     *
     * @return true when a retry pass should run now
     */
    /**
     * Whether a FAILED artefact is still waiting for the retry that may heal it (issue #7364). The
     * answer a test framework needs and {@link #isSynchronizationNeeded()} deliberately does not give:
     * a pass that left an artefact FAILED reports itself finished, so a journey asserting right after
     * it observes the window between the failure and the retry - a controller whose compile unit failed
     * has no route, and the GET is a 404 seconds before the retry installs it.
     * <p>
     * It stays true for an artefact that keeps failing, since each pass re-arms the retry. A caller
     * waiting on it must bound its wait rather than require a false.
     *
     * @return whether a retry of the FAILED artefacts is armed
     */
    public boolean isFailedRetryPending() {
        return failedRetryDueAt.get() >= 0;
    }

    private boolean isFailedRetryDue() {
        long dueAt = failedRetryDueAt.get();
        return dueAt >= 0 && System.currentTimeMillis() >= dueAt && initialized.get() && prepared.get() && !processing.get();
    }

    /**
     * Arms the next FAILED retry after a pass, or disarms it when the pass left nothing FAILED.
     *
     * @param countFailed the artefacts the pass left FAILED, those whose cleanup was refused included
     */
    private void scheduleFailedRetry(int countFailed) {
        if (countFailed == 0) {
            failedRetryDueAt.set(-1);
            return;
        }
        long intervalMillis = TimeUnit.SECONDS.toMillis(DirigibleConfig.SYNCHRONIZER_FAILED_RETRY_INTERVAL_SECONDS.getIntValue());
        failedRetryDueAt.set(System.currentTimeMillis() + intervalMillis);
    }

    /**
     * A pass with nothing new or modified gives every FAILED artefact one START attempt (#7248). A
     * start refused by a collaborator that was not ready yet - the embedded broker still taking its
     * store lease, the scheduler's store, a handler published later - heals only by being attempted
     * again, and the phases otherwise run only on a pass carrying a change, so an idle instance never
     * retried it. One attempt per artefact per pass and no cross-retry loop: a permanently failing
     * artefact costs one refused call per pass, not the loop. The synchronizer records the outcome
     * itself, so the error stays the cause rather than the undepleted rewrite, which is what lets a
     * repeat log quietly.
     */
    private void retryFailed() {
        TopologicalDepleter<TopologyWrapper<? extends Artefact>> depleter = new TopologicalDepleter<>();
        List<Artefact> failed = artefacts.values()
                                         .stream()
                                         .filter(a -> ArtefactLifecycle.FAILED.equals(a.getLifecycle()))
                                         .filter(a -> !isMissingItsEngine(a))
                                         .collect(Collectors.toList());
        List<TopologyWrapper<? extends Artefact>> wrappers = TopologyFactory.wrap(failed, synchronizers);
        logger.info("Retrying [{}] FAILED artefacts: [{}]", wrappers.size(), wrappers);
        for (Synchronizer<? extends Artefact, ?> synchronizer : synchronizers) {
            Set<TopologyWrapper<? extends Artefact>> own = wrappers.stream()
                                                                   .filter(w -> w.getSynchronizer()
                                                                                 .equals(synchronizer))
                                                                   .collect(Collectors.toSet());
            if (own.isEmpty()) {
                continue;
            }
            try {
                Set<TopologyWrapper<? extends Artefact>> left = depleter.deplete(own, ArtefactPhase.START);
                if (!left.isEmpty()) {
                    logger.warn("[{}] artefacts are still FAILED after the retry: [{}]", left.size(), left);
                }
            } catch (Exception e) {
                logger.error("Error occurred while retrying FAILED artefacts of [{}]", synchronizer, e);
                addError(e.getMessage());
            }
        }
    }

    public boolean isSynchronizationRunning() {
        return processing.get();
    }

    /**
     * Whether the artefact is FAILED because the script engine its handler needs is not deployed - a
     * failure no retry heals, so it is left alone until its file changes (#8176). A changed file brings
     * the artefact back NEW or MODIFIED, which attempts it again.
     *
     * @param artefact the artefact
     * @return whether the artefact waits for its file to change
     */
    private boolean isMissingItsEngine(Artefact artefact) {
        return ArtefactLifecycle.FAILED == artefact.getLifecycle() && missingEngineFailures.contains(artefact.getKey());
    }

    private void recordMissingEngine(Artefact artefact, ArtefactLifecycle lifecycle, Throwable cause) {
        if (ArtefactLifecycle.FAILED == lifecycle || ArtefactLifecycle.FATAL == lifecycle) {
            if (isScriptEngineUnavailable(cause)) {
                missingEngineFailures.add(artefact.getKey());
            }
        } else {
            missingEngineFailures.remove(artefact.getKey());
        }
    }

    private static boolean isScriptEngineUnavailable(Throwable cause) {
        for (Throwable current = cause; current != null; current = current.getCause() == current ? null : current.getCause()) {
            if (current instanceof ScriptEngineUnavailableException) {
                return true;
            }
        }
        return false;
    }

    private boolean isSourceGone(Artefact artefact) {
        return !repository.getResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + artefact.getLocation())
                          .exists();
    }

    /**
     * Prepare.
     */
    private void prepare() {
        errors.clear();
        definitions.clear();
        artefacts.clear();
    }

    /**
     * Collect files.
     */
    private void collectFiles() {
        String registryFolder = getRegistryFolder();
        SynchronizationWalker synchronizationWalker = new SynchronizationWalker(this);
        try {
            synchronizationWalker.walk(registryFolder);
        } catch (IOException e) {
            logger.error(e.getMessage(), e);
            addError(e.getMessage());
        }
    }

    /**
     * Marks deleted every definition this pass did not collect. Matched by key - type and location -
     * not by location alone: a file another synchronizer has taken over (a print template the generic
     * CMS seed handled before #7755) leaves the old type's definition behind at the same location, and
     * a location match would keep it alive forever, unprocessed - which the tenant initialization
     * status reads as a definition still awaiting its pass.
     */
    private void markDeleted() {
        Map<String, Definition> found = new HashMap<>();
        for (Synchronizer<? extends Artefact, ?> synchronizer : synchronizers) {
            Map<String, Definition> map = checkSynchronizerMap(synchronizer);
            Collection<Definition> immutableDefinitions = Collections.synchronizedCollection(map.values());
            for (Definition definition : immutableDefinitions) {
                found.put(definition.getKey(), definition);
            }
        }
        List<Definition> existings = definitionService.getAll();
        for (Definition existing : existings) {
            if (found.get(existing.getKey()) == null && !existing.getState()
                                                                 .equals(DefinitionState.DELETED)) {
                registerDeleteState(existing);
            }
        }

    }

    /**
     * Brings the stored artefacts of an unchanged definition in line with its file. Where storing them
     * fails, the definition is not broken, its file is as good as before: it is left out of this pass
     * and followed again by the next one. Where the file itself is refused, as one an earlier release
     * accepted may be, the definition is broken until the file changes, like one refused on a publish.
     *
     * @return true, if the stored artefacts are what the file declares
     */
    private boolean followFile(Synchronizer<?, ?> synchronizer, Definition definition) {
        try {
            synchronizer.followFile(definition.getLocation(), definition.getContent());
            unfollowedDefinitions.remove(definition.getKey());
            return true;
        } catch (ParseException e) {
            registerRefusedFile(synchronizer, definition, e);
            unfollowedDefinitions.remove(definition.getKey());
            return false;
        } catch (RuntimeException e) {
            logger.error("The stored artefacts of [{}] cannot be brought in line with it and are left out of this pass",
                    definition.getLocation(), e);
            addError(e.getMessage());
            unfollowedDefinitions.put(definition.getKey(), new UnfollowedDefinition(synchronizer, definition));
            return false;
        }
    }

    /**
     * Reports the file, and its stored artefacts with it. What they created stays as it is: nothing is
     * attempted from a broken definition, neither again nor for a new tenant.
     */
    private void registerRefusedFile(Synchronizer<?, ?> synchronizer, Definition definition, ParseException refusal) {
        registerBrokenState(definition, refusal);
        Synchronizer s = synchronizer;
        List<? extends Artefact> stored = s.retrieve(definition.getLocation());
        stored.forEach(artefact -> s.setStatus(artefact, ArtefactLifecycle.FAILED, refusal.getMessage()));
    }

    /**
     * An unchanged definition whose stored artefacts could not be brought in line with its file.
     *
     * @param synchronizer the synchronizer owning the artefacts
     * @param definition the definition, with the content of the file
     */
    private record UnfollowedDefinition(Synchronizer<?, ?> synchronizer, Definition definition) {
    }

    /**
     * Load definitions.
     */
    private void parseDefinitions() {
        unfollowedDefinitions.clear();
        for (Synchronizer synchronizer : synchronizers) {
            Map<String, Definition> map = checkSynchronizerMap(synchronizer);
            Collection<Definition> immutableDefinitions = Collections.synchronizedCollection(map.values());
            for (Definition definition : immutableDefinitions) {
                try {
                    if (definition.getContent() == null) {
                        String error = String.format("Content of %s has not been loaded correctly", definition.getLocation());
                        registerBrokenState(definition, error);
                        continue;
                    }

                    List<? extends Artefact> parsed;
                    switch (definition.getState()) {
                        case NEW: // brand new definition
                            try {
                                parsed = synchronizer.parse(definition.getLocation(), definition.getContent());
                                parsed.forEach(a -> {
                                    a.setPhase(ArtefactPhase.CREATE);
                                    synchronizer.setStatus((a), ArtefactLifecycle.NEW, "");
                                });
                                addArtefacts(parsed);
                                registerParsedState(definition);
                            } catch (ParseException e) {
                                registerBrokenState(definition, e.getMessage());
                            }
                            break;
                        case MODIFIED: // modified existing definition
                            try {
                                parsed = synchronizer.parse(definition.getLocation(), definition.getContent());
                                parsed.forEach(a -> {
                                    a.setPhase(ArtefactPhase.UPDATE);
                                    synchronizer.setStatus((a), ArtefactLifecycle.MODIFIED, "");
                                });
                                addArtefacts(parsed);
                                registerParsedState(definition);
                            } catch (ParseException e) {
                                registerBrokenState(definition, e.getMessage());
                            }
                            break;
                        case PARSED: // not new nor modified
                            if (!followFile(synchronizer, definition)) {
                                break;
                            }
                            parsed = synchronizer.retrieve(definition.getLocation());
                            if (parsed.isEmpty()) {
                                // PARSED, yet no artefact row: lost to a write that failed after the
                                // definition's own (two instances synchronizing one SystemDB, a crash in
                                // between). Trusting the table here left the artefact gone until the
                                // file's bytes changed, so it is parsed again exactly as a NEW one. A
                                // definition that legitimately yields nothing stays PARSED, unlogged
                                // and unwritten - only its parse is repeated once per pass.
                                try {
                                    parsed = synchronizer.parse(definition.getLocation(), definition.getContent());
                                    parsed.forEach(a -> {
                                        a.setPhase(ArtefactPhase.CREATE);
                                        synchronizer.setStatus((a), ArtefactLifecycle.NEW, "");
                                    });
                                    addArtefacts(parsed);
                                    if (!parsed.isEmpty()) {
                                        logger.info("Definition [{}] was PARSED without artefacts and is processed again",
                                                definition.getLocation());
                                    }
                                } catch (ParseException e) {
                                    registerBrokenState(definition, e.getMessage());
                                }
                                break;
                            }

                            Iterator<? extends Artefact> iterator = parsed.iterator();
                            while (iterator.hasNext()) {
                                Artefact a = iterator.next();
                                if (ArtefactLifecycle.FATAL.equals(a.getLifecycle())) {
                                    iterator.remove();
                                }
                            }
                            addArtefacts(parsed);
                            break;
                        case BROKEN: // has been broken - retry every pass (self-healing)
                            // The original failure may have been transient: a race with a concurrent
                            // publish, or a cross-artefact condition that a later pass resolved (a
                            // duplicate-FQN Java source whose twin was since deleted). Skipping until
                            // the content changes leaves the definition permanently dead - one
                            // unparsed .java source is invisible to the client-Java batch compile and
                            // fails the WHOLE batch until someone edits the file's bytes. A genuinely
                            // broken definition re-fails cheaply; state and message are rewritten only
                            // when the error changes, so there is no per-pass churn.
                            try {
                                parsed = synchronizer.parse(definition.getLocation(), definition.getContent());
                                parsed.forEach(a -> {
                                    a.setPhase(ArtefactPhase.CREATE);
                                    synchronizer.setStatus((a), ArtefactLifecycle.NEW, "");
                                });
                                addArtefacts(parsed);
                                registerParsedState(definition);
                                logger.info("Previously broken definition [{}] parsed successfully on retry", definition.getLocation());
                            } catch (ParseException e) {
                                if (!Objects.equals(definition.getMessage(), e.getMessage())) {
                                    registerBrokenState(definition, e.getMessage());
                                } else {
                                    logger.debug("Definition [{}] is still broken: {}", definition.getLocation(), e.getMessage(), e);
                                }
                            }
                            break;
                        case DELETED: // has been deleted before, but appeared again
                            try {
                                parsed = synchronizer.parse(definition.getLocation(), definition.getContent());
                                parsed.forEach(a -> {
                                    a.setPhase(ArtefactPhase.CREATE);
                                    synchronizer.setStatus((a), ArtefactLifecycle.NEW, "");
                                });
                                addArtefacts(parsed);
                                registerParsedState(definition);
                            } catch (ParseException e) {
                                registerBrokenState(definition, e);
                            }
                            break;
                    }
                } catch (Exception e) {
                    registerBrokenState(definition, e);
                }
            }
        }
    }

    /**
     * Register parsed state.
     *
     * @param definition the definition
     */
    public void registerParsedState(Definition definition) {
        if (!definition.getState()
                       .equals(DefinitionState.PARSED)) {
            definition.setState(DefinitionState.PARSED);
            definition.setMessage("");
            definitionService.save(definition);
        }
    }

    /**
     * Register broken state.
     *
     * @param definition the definition
     * @param errorMessage the error message
     */
    public void registerBrokenState(Definition definition, String errorMessage) {
        registerBrokenState(definition, null, errorMessage);
    }

    /**
     * Register broken state.
     *
     * @param definition the definition
     * @param e the e
     */
    public void registerBrokenState(Definition definition, Exception e) {
        registerBrokenState(definition, e, e.getMessage());
    }

    /**
     * Register broken state.
     *
     * @param definition the definition
     * @param ex the ex
     * @param errorMessage the error message
     */
    private void registerBrokenState(Definition definition, Exception ex, String errorMessage) {
        if (null != ex) {
            logger.error(errorMessage, ex);
        } else {
            logger.error(errorMessage);
        }
        addError(errorMessage);
        definition.setState(DefinitionState.BROKEN);
        definition.setMessage(errorMessage);
        definitionService.save(definition);
    }

    /**
     * Register delete state.
     *
     * @param definition the definition
     */
    public void registerDeleteState(Definition definition) {
        String msg = "Definition deleted: " + definition.getLocation();
        logger.warn(msg);
        definition.setState(DefinitionState.DELETED);
        definition.setMessage(msg);
        definitionService.save(definition);
    }

    /**
     * Adds the artefacts.
     *
     * @param <T> the generic type
     * @param parsed the parsed
     */
    private <T extends Artefact> void addArtefacts(List<T> parsed) {
        for (T artefact : parsed) {
            artefacts.put(artefact.getKey(), artefact);
        }
    }

    /**
     * Visit file.
     *
     * @param file the file
     * @param attrs the attrs
     * @param location the location
     */
    @Override
    public void visitFile(Path file, BasicFileAttributes attrs, String location) {
        checkFile(file, attrs, location);
    }

    /**
     * Check file.
     *
     * @param file the file
     * @param attrs the attrs
     * @param location the location
     */
    private void checkFile(Path file, BasicFileAttributes attrs, String location) {
        for (Synchronizer<? extends Artefact, ?> synchronizer : synchronizers) {
            if (synchronizer.isAccepted(file, attrs)) {
                // synchronizer knows this artifact, hence check whether to process it or not
                try {
                    checkAndCollect(file, location, synchronizer);
                } catch (IOException e) {
                    logger.error(e.getMessage(), e);
                }
                break;
            }
        }
    }

    /**
     * Collect for processing, if new or modified.
     *
     * @param file the file
     * @param location the location
     * @param synchronizer the synchronizer
     * @throws IOException Signals that an I/O exception has occurred.
     * @throws FileNotFoundException the file not found exception
     */
    private void checkAndCollect(Path file, String location, Synchronizer<? extends Artefact, ?> synchronizer)
            throws IOException, FileNotFoundException {

        String type = synchronizer.getArtefactType();

        // load the content to calculate the checksum
        byte[] content = Files.readAllBytes(file);
        if (content == null) {
            logger.error("Reading file {} returns null content", file.toString());
            return;
        }
        Definition definition = new Definition(location, FilenameUtils.getBaseName(file.getFileName()
                                                                                       .toString()),
                type, content);
        // change detection may span more than the file's own bytes (e.g. CSVIM + its referenced CSVs)
        byte[] checksumContent = synchronizer.checksumContent(location, content);
        if (checksumContent != content) {
            definition.updateChecksum(checksumContent);
        }
        // check whether this artefact has been processed in the past already
        Definition maybe = definitionService.findByKey(definition.getKey());
        Map<String, Definition> map = checkSynchronizerMap(synchronizer);
        if (maybe != null) {
            // artefact has been processed in the past
            if (!maybe.getChecksum()
                      .equals(definition.getChecksum())) {
                // the content has been modified since the last processing
                maybe.setChecksum(definition.getChecksum());
                maybe.setState(DefinitionState.MODIFIED);
                maybe.setContent(definition.getContent());
                // update the artefact with the new checksum and status
                definitionService.save(maybe);
                // added to artefacts for processing
                map.put(maybe.getKey(), maybe);
            } else {
                // not modified content, but still known definition
                switch (maybe.getState()) {
                    case NEW: // has been started to be processed as new, but not completed
                    case MODIFIED: // has been started to be processed as modified, but not completed
                    case PARSED: // has been successfully parsed in the past
                        if (map.get(maybe.getKey()) == null) {
                            maybe.setContent(definition.getContent());
                            map.put(maybe.getKey(), maybe);
                        }
                        break;
                    case BROKEN: // has been started in the past, but failed to parse the file
                        logger.warn("Definition with key: {} has been failed with reason: {}", maybe.getKey(), maybe.getMessage());
                        if (map.get(maybe.getKey()) == null) {
                            maybe.setContent(definition.getContent());
                            map.put(maybe.getKey(), maybe);
                        }
                        break;
                    case DELETED: // has been deleted in the past
                        if (map.get(maybe.getKey()) == null) {
                            maybe.setContent(definition.getContent());
                            maybe.setState(DefinitionState.NEW);
                            map.put(maybe.getKey(), maybe);
                        }
                        break;
                }
            }
        } else {
            // artefact is new, hence stored for processing
            definition.setState(DefinitionState.NEW);
            definitionService.save(definition);
            map.put(definition.getKey(), definition);
        }
    }

    /**
     * Check synchronizer map.
     *
     * @param synchronizer the synchronizer
     * @return the map
     */
    public Map<String, Definition> checkSynchronizerMap(Synchronizer synchronizer) {
        Map<String, Definition> map = definitions.get(synchronizer);
        if (map == null) {
            map = Collections.synchronizedMap(new HashMap<>());
            definitions.put(synchronizer, map);
        }
        return map;
    }

    /**
     * Adds the error.
     *
     * @param error the error
     */
    @Override
    public void addError(String error) {
        this.errors.add(error);
    }

    /**
     * Gets the errors.
     *
     * @return the errors
     */
    @Override
    public Set<String> getErrors() {
        return errors;
    }

    /**
     * Register errors.
     *
     * @param remained the remained
     * @param lifecycle the lifecycle
     */
    @Override
    public void registerErrors(Set<TopologyWrapper<? extends Artefact>> remained, ArtefactLifecycle lifecycle) {
        if (remained.size() > 0) {
            for (TopologyWrapper<? extends Artefact> wrapper : remained) {
                Artefact artefact = wrapper.getArtefact();
                if (isMissingItsEngine(artefact)) {
                    // Already FAILED with the missing engine as its reason, and reported once (#8176).
                    continue;
                }
                String cause = artefact.getError();
                boolean hasCause = cause != null && !cause.isBlank();
                String context =
                        String.format("Undepleted artefact in lifecycle [%s] and phase [%s] with key [%s], location [%s], type [%s]",
                                lifecycle, artefact.getPhase(), artefact.getKey(), artefact.getLocation(), artefact.getType());
                String logMessage = hasCause ? context + ", error [" + cause + "]" : context;
                errors.add(logMessage);

                Synchronizer synchronizer = wrapper.getSynchronizer();
                // Keep the artefact's own failure cause (why the synchronizer refused it); fall back to the
                // undepleted context only when it has none. Folding the previous error back in grows an
                // ever-deeper "error [... error [...]]" nest on a FAILED artefact retried every pass (#8269)
                // and buries the real cause past the Problems-view cause column.
                synchronizer.setStatus(artefact, ArtefactLifecycle.FAILED, hasCause ? cause : context);
                logger.warn(logMessage);
            }
        }
    }

    /**
     * Register fatal errors.
     *
     * @param remained the remained
     */
    @Override
    public void registerFatals(Set<TopologyWrapper<? extends Artefact>> remained) {
        if (remained.size() > 0) {
            for (TopologyWrapper<? extends Artefact> wrapper : remained) {
                Artefact artefact = wrapper.getArtefact();
                String errorMessage = String.format(
                        "Fatal undepleted artefact in phase [%s] with key [%s], location [%s], type [%s], error [%s]",
                        ArtefactLifecycle.FATAL, artefact.getKey(), artefact.getLocation(), artefact.getType(), artefact.getError());
                logger.error(errorMessage);
                errors.add(errorMessage);
                Synchronizer synchronizer = wrapper.getSynchronizer();
                synchronizer.setStatus(artefact, ArtefactLifecycle.FATAL, errorMessage);
            }
        }
    }

    @Override
    public void registerState(Synchronizer<? extends Artefact, ?> synchronizer, TopologyWrapper<? extends Artefact> wrapper,
            ArtefactLifecycle lifecycle) {
        registerState(synchronizer, wrapper.getArtefact(), lifecycle);
    }

    @Override
    public void registerState(Synchronizer<? extends Artefact, ?> synchronizer, Artefact artefact, ArtefactLifecycle lifecycle) {
        this.registerState(synchronizer, artefact, lifecycle, "");
    }

    /**
     * Register state.
     *
     * @param synchronizer the synchronizer
     * @param artefact the artefact
     * @param lifecycle the lifecycle
     * @param message the message
     */
    @Override
    public void registerState(Synchronizer<? extends Artefact, ?> synchronizer, Artefact artefact, ArtefactLifecycle lifecycle,
            String message) {
        this.registerState(synchronizer, artefact, lifecycle, message, null);
    }

    @Override
    public void registerState(Synchronizer<? extends Artefact, ?> synchronizer, Artefact artefact, ArtefactLifecycle lifecycle,
            String message, Throwable cause) {
        recordMissingEngine(artefact, lifecycle, cause);
        switch (lifecycle) {

            case FAILED:
            case FATAL:
                if (isRepeated(message, artefact.getError())) {
                    // The same failure again - a FAILED artefact is retried every pass (#7248), and a
                    // permanently refused one must not stack-trace at ERROR on each of them.
                    logger.debug("Processing of artefact with key [{}], location [{}] for lifecycle [{}] failed again with [{}]",
                            artefact.getKey(), artefact.getLocation(), lifecycle, message, cause);
                    break;
                }
                logger.error(
                        "Processing of artefact with key [{}], location [{}] for lifecycle [{}] has failed, synchronizer [{}], error [{}], message [{}]",
                        artefact.getKey(), artefact.getLocation(), lifecycle, synchronizer, artefact.getError(), message, cause);
                break;
            default: {
                logger.debug(
                        "Registering artefact lifecycle status [{}] for artefact with key [{}], location [{}], message [{}], error [{}]",
                        lifecycle, artefact.getKey(), artefact.getLocation(), message, artefact.getError(), cause);
            }
        }
        Synchronizer s = synchronizer;
        s.setStatus(artefact, lifecycle, message);
    }

    /** Where only some tenants fail, the artefact's error carries their reasons under their names. */
    private static boolean isRepeated(String message, String error) {
        return message != null && error != null && (message.equals(error) || !message.isBlank() && error.contains(message));
    }

    public void registerState(Synchronizer<? extends Artefact, ?> synchronizer, TopologyWrapper<? extends Artefact> wrapper,
            ArtefactLifecycle lifecycle, Throwable cause) {
        registerState(synchronizer, wrapper.getArtefact(), lifecycle, cause);
    }

    @Override
    public void registerState(Synchronizer<? extends Artefact, ?> synchronizer, Artefact artefact, ArtefactLifecycle lifecycle,
            Throwable cause) {
        this.registerState(synchronizer, artefact, lifecycle, getMessage(cause), cause);
    }

    private String getMessage(Throwable cause) {
        if (null == cause) {
            return "";
        }
        String message = cause.getMessage() == null ? cause.toString() : cause.getMessage();
        // The reason often lives in the cause chain (a deploy wraps the engine's validation error), so
        // append the deepest message when it adds something the top one does not already carry (#8269).
        Throwable root = cause;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String rootMessage = root.getMessage();
        if (root != cause && rootMessage != null && !rootMessage.isBlank() && !message.contains(rootMessage)) {
            message = message + " | caused by: " + rootMessage;
        }
        return message;
    }

    /**
     * Register state.
     *
     * @param synchronizer the synchronizer
     * @param wrapper the wrapper
     * @param lifecycle the lifecycle
     * @param message the message
     */
    @Override
    public void registerState(Synchronizer<? extends Artefact, ?> synchronizer, TopologyWrapper<? extends Artefact> wrapper,
            ArtefactLifecycle lifecycle, String message) {
        registerState(synchronizer, wrapper.getArtefact(), lifecycle, message);
    }

    @Override
    public void registerState(Synchronizer<? extends Artefact, ?> synchronizer, TopologyWrapper<? extends Artefact> wrapper,
            ArtefactLifecycle lifecycle, String message, Throwable cause) {
        registerState(synchronizer, wrapper.getArtefact(), lifecycle, message, cause);
    }

    @Override
    public void destroy() {
        logger.info("Destroying [{}}", this);

        synchronizers.clear();
        errors.clear();
        artefacts.clear();
        definitions.clear();

        this.initialized.set(false);
        this.prepared.set(false);
        this.processing.set(false);
    }
}

