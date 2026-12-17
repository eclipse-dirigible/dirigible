/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.engine.java.synchronizer;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.text.ParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.dirigible.components.base.artefact.ArtefactLifecycle;
import org.eclipse.dirigible.components.base.artefact.ArtefactPhase;
import org.eclipse.dirigible.components.base.artefact.ArtefactService;
import org.eclipse.dirigible.components.base.artefact.topology.TopologyWrapper;
import org.eclipse.dirigible.components.base.synchronizer.BaseSynchronizer;
import org.eclipse.dirigible.components.base.synchronizer.SynchronizerCallback;
import org.eclipse.dirigible.components.api.platform.ProblemsFacade;
import org.eclipse.dirigible.engine.java.domain.JavaFile;
import org.eclipse.dirigible.engine.java.runtime.ClientTestSources;
import org.eclipse.dirigible.engine.java.runtime.CompileDiagnostic;
import org.eclipse.dirigible.engine.java.runtime.JavaLoader;
import org.eclipse.dirigible.engine.java.runtime.JavaSourceParser;
import org.eclipse.dirigible.engine.java.service.JavaFileService;
import org.eclipse.dirigible.repository.api.RepositoryPath;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Discovers client {@code .java} sources in the registry and reconciles them into runtime state.
 *
 * <p>
 * Two-phase processing:
 * <ol>
 * <li>{@link #parseImpl}, called per file, parses the package + primary class name and persists a
 * {@link JavaFile} artefact. FQN uniqueness across all projects is enforced here — a second
 * artefact claiming the same FQN is rejected with a {@link ParseException}.</li>
 * <li>{@link #completeImpl}, called per artefact per phase, only flips lifecycle and sets a
 * {@code dirty} flag. No compilation happens here.</li>
 * <li>{@link #finishing()}, called once per synchronization cycle after every artefact has been
 * visited, performs a <b>single</b> batch compile + reload across the whole client codebase via
 * {@link JavaLoader#rebuild(List)}. Per-FQN successes and failures are then folded back into the
 * matching artefact's lifecycle ({@code CREATED} or {@code FAILED}).</li>
 * </ol>
 * The deferred-batch model exists because every client class is loaded under a single shared
 * {@link org.eclipse.dirigible.engine.java.runtime.ClientClassLoader ClientClassLoader} so client
 * code can reference any other client class (entity classes from handlers, shared utilities, …). A
 * batch compile lets {@code javac} resolve those cross-file references in a single pass.
 *
 * <p>
 * Ordering: this synchronizer runs after {@code JOB} (50) / {@code LISTENER} (60) but before
 * {@code EXPOSE} (70) — chosen so URL routing artefacts and other late-binding components can
 * observe registered classes if needed. The endpoint resolves classes at request time, so ordering
 * is not load-bearing; this just keeps the boot timeline tidy.
 */
@Component
@Order(JavaSynchronizer.SYNCHRONIZER_ORDER)
public class JavaSynchronizer extends BaseSynchronizer<JavaFile, Long> {

    public static final int SYNCHRONIZER_ORDER = 65;
    public static final String FILE_EXTENSION = ".java";

    /** Problems-view grouping for client-Java compile failures (scopes the delete-before-insert). */
    private static final String PROBLEM_CATEGORY = "Compilation";
    private static final String PROBLEM_MODULE = "engine-java";
    private static final String PROBLEM_SOURCE = "JavaSourceCompiler";
    private static final String PROBLEM_PROGRAM = "Eclipse Dirigible";
    /** Problem.cause column is VARCHAR(1024). */
    private static final int PROBLEM_CAUSE_MAX = 1024;

    private static final Logger LOGGER = LoggerFactory.getLogger(JavaSynchronizer.class);

    private final JavaFileService javaFileService;
    private final JavaLoader javaLoader;

    /**
     * Set by any per-artefact lifecycle change in the current cycle; consumed by {@link #finishing}.
     * Also true on startup so that existing CREATED artefacts are re-registered after a restart.
     */
    private final AtomicBoolean dirty = new AtomicBoolean(true);

    /**
     * The source each FAILED artefact had when the rebuild that failed it read it, keyed by location.
     * The FAILED retry (#7248) offers such an artefact only a {@code START}; a rebuild is owed then
     * exactly when the source no longer matches what failed - a read that caught a file a publish was
     * still writing - and never for a file that is merely broken, which would otherwise recompile the
     * whole client codebase on every retry interval.
     */
    private final Map<String, String> failedSources = new ConcurrentHashMap<>();

    private SynchronizerCallback callback;

    @Autowired
    public JavaSynchronizer(JavaFileService javaFileService, JavaLoader javaLoader) {
        this.javaFileService = javaFileService;
        this.javaLoader = javaLoader;
    }

    @Override
    public ArtefactService<JavaFile, Long> getService() {
        return javaFileService;
    }

    @Override
    public boolean isAccepted(String type) {
        return JavaFile.ARTEFACT_TYPE.equals(type);
    }

    /**
     * Every {@code .java} file except a project's unit tests ({@code custom/test/**}): those are
     * compiled by the module's own Maven build against JUnit, which the platform does not ship, so
     * compiling them here could only fail, and report a compilation problem for a file that is not
     * broken.
     */
    @Override
    public boolean isAccepted(Path file, BasicFileAttributes attrs) {
        return super.isAccepted(file, attrs) && !ClientTestSources.isTestSource(file);
    }

    @Override
    public String getFileExtension() {
        return FILE_EXTENSION;
    }

    @Override
    public String getArtefactType() {
        return JavaFile.ARTEFACT_TYPE;
    }

    @Override
    protected List<JavaFile> parseImpl(String location, byte[] content) throws ParseException {
        RepositoryPath repositoryPath = new RepositoryPath(location);
        if (repositoryPath.getSegments().length < 2) {
            throw new ParseException("Java source location must include at least project and file: " + location, 0);
        }
        String project = repositoryPath.getSegments()[0];
        String source = new String(content, StandardCharsets.UTF_8);

        JavaSourceParser.ParsedSource parsed;
        try {
            parsed = JavaSourceParser.parse(source);
        } catch (JavaSourceParser.JavaSourceParseException e) {
            throw new ParseException("Cannot parse Java source at [" + location + "]: " + e.getMessage(), 0);
        }

        // Enforce global FQN uniqueness. The single shared classloader cannot host two definitions
        // of the same fully-qualified class — surfacing the collision here gives a clear error per
        // duplicate rather than a confusing "produces no class file" downstream.
        JavaFile existingByFqn = findByFqn(parsed.fqn());
        if (existingByFqn != null && !existingByFqn.getLocation()
                                                   .equals(location)) {
            throw new ParseException("Java class [" + parsed.fqn() + "] is already declared at [" + existingByFqn.getLocation()
                    + "]; refusing to register a duplicate at [" + location + "]", 0);
        }

        JavaFile javaFile = new JavaFile(location, parsed.simpleName(), project, parsed.fqn());
        try {
            JavaFile existing = javaFileService.findByKey(javaFile.getKey());
            if (existing != null) {
                javaFile.setId(existing.getId());
            }
            javaFile = javaFileService.save(javaFile);
        } catch (RuntimeException e) {
            LOGGER.error("Failed to persist Java artefact [{}]: {}", location, e.getMessage(), e);
            throw new ParseException("Failed to persist Java artefact [" + location + "]: " + e.getMessage(), 0);
        }
        return List.of(javaFile);
    }

    private JavaFile findByFqn(String fqn) {
        for (JavaFile candidate : javaFileService.getAll()) {
            if (fqn.equals(candidate.getClassFqn())) {
                return candidate;
            }
        }
        return null;
    }

    @Override
    public List<JavaFile> retrieve(String location) {
        return javaFileService.findByLocation(location);
    }

    @Override
    public void setStatus(JavaFile artefact, ArtefactLifecycle lifecycle, String error) {
        artefact.setLifecycle(lifecycle);
        artefact.setError(error);
        javaFileService.save(artefact);
    }

    @Override
    protected boolean completeImpl(TopologyWrapper<JavaFile> wrapper, ArtefactPhase flow) {
        JavaFile artefact = wrapper.getArtefact();
        ArtefactLifecycle lifecycle = artefact.getLifecycle();

        switch (flow) {
            case CREATE:
                if (lifecycle == ArtefactLifecycle.NEW || lifecycle == ArtefactLifecycle.FAILED) {
                    dirty.set(true);
                    // The lifecycle is finalised in finishing() once we know whether the batch
                    // compile succeeded for this FQN.
                }
                break;
            case UPDATE:
                if (lifecycle == ArtefactLifecycle.MODIFIED || lifecycle == ArtefactLifecycle.FAILED) {
                    dirty.set(true);
                }
                break;
            case DELETE:
                if (lifecycle != ArtefactLifecycle.DELETED) {
                    dirty.set(true);
                    callback.registerState(this, wrapper, ArtefactLifecycle.DELETED, "");
                }
                break;
            case START:
                if (lifecycle == ArtefactLifecycle.FAILED && sourceChangedSinceFailure(artefact)) {
                    dirty.set(true);
                }
                break;
            case PREPARE:
            case STOP:
                // No-op.
                break;
        }
        return true;
    }

    /**
     * Whether a FAILED artefact's source differs from the one its failed rebuild read. Unknown (a
     * failure recorded before a restart, or a read failure) counts as changed, so it is attempted once.
     */
    private boolean sourceChangedSinceFailure(JavaFile artefact) {
        if (!RegistrySourceLoader.exists(artefact.getLocation())) {
            // Gone or mid-publish: the cleanup, or the pass after the publish, deals with it.
            return false;
        }
        String failed = failedSources.get(artefact.getLocation());
        try {
            return failed == null || !failed.equals(new String(RegistrySourceLoader.read(artefact.getLocation()), StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            return true;
        }
    }

    @Override
    public void finishing() {
        if (dirty.compareAndSet(true, false)) {
            rebuildAll();
        }
        reportFailures();
    }

    /**
     * Reports every client source still FAILED - by this pass's rebuild or an earlier one - as an error
     * of the pass, so the readiness the pass completes with is degraded by it (#8239). Its lifecycle is
     * settled here, outside the per-artefact phases whose errors the orchestrator collects itself; and
     * a FAILED file whose source has not changed is not rebuilt on a later pass, yet it still does not
     * run, exactly as an artefact of another type that a later pass retries in vain.
     */
    private void reportFailures() {
        for (JavaFile file : javaFileService.getAll()) {
            if (ArtefactLifecycle.FAILED == file.getLifecycle()) {
                callback.addError(String.format("Failed client Java source with key [%s], location [%s], type [%s], error [%s]",
                        file.getKey(), file.getLocation(), file.getType(), file.getError()));
            }
        }
    }

    /**
     * Recompiles and reloads the whole client codebase outside a synchronization pass - called after a
     * dependency-layer swap, so client sources compile against the new JAR set and the new
     * {@code ClientClassLoader} generation parents on the new modules classloader. {@code JavaLoader}'s
     * own synchronization serializes this with a concurrently running pass.
     *
     * @return whether a generation was installed - false when the rebuild deferred itself to the next
     *         cycle, in which case the caller still owes the dispatch of whatever it recorded
     */
    boolean rebuildOnDependenciesChanged() {
        return rebuildAll();
    }

    private boolean rebuildAll() {
        List<JavaFile> all = javaFileService.getAll();
        List<JavaLoader.ClientSource> sources = new ArrayList<>(all.size());
        Map<String, String> read = new HashMap<>(all.size());
        for (JavaFile file : all) {
            if (!RegistrySourceLoader.exists(file.getLocation())) {
                // The source of a still-registered artefact is momentarily gone - a publish replaces
                // a collection by deleting it and copying it back. Compiling now would submit a
                // knowingly incomplete batch: every class referencing a missing one fails, javac can
                // emit no bytecode for the whole batch, and the client codebase falls back to its
                // last-good state - or, on a first publish, to nothing at all. Rebuild on the next
                // cycle instead, by when the file is back or the orchestrator's cleanup has dropped
                // the artefact.
                LOGGER.info("Java source [{}] is registered but currently missing - deferring the rebuild to the next cycle",
                        file.getLocation());
                dirty.set(true);
                return false;
            }
            byte[] bytes;
            try {
                bytes = RegistrySourceLoader.read(file.getLocation());
            } catch (RuntimeException e) {
                LOGGER.error("Failed to read Java source at [{}]: {}", file.getLocation(), e.getMessage(), e);
                String message = "Read failure: " + e.getMessage();
                file.setLifecycle(ArtefactLifecycle.FAILED);
                file.setError(message);
                javaFileService.save(file);
                recordCompilationProblems(file.getLocation(), List.of(), message);
                continue;
            }
            String source = new String(bytes, StandardCharsets.UTF_8);
            read.put(file.getLocation(), source);
            sources.add(new JavaLoader.ClientSource(file.getProject(), file.getClassFqn(), source));
        }

        JavaLoader.RebuildResult result = javaLoader.rebuild(sources);

        for (JavaFile file : all) {
            String fqn = file.getClassFqn();
            if (result.failures()
                      .containsKey(fqn)) {
                String message = result.failures()
                                       .get(fqn);
                file.setLifecycle(ArtefactLifecycle.FAILED);
                file.setError(message);
                javaFileService.save(file);
                rememberFailedSource(file, read);
                recordCompilationProblems(file.getLocation(), result.diagnostics()
                                                                    .getOrDefault(fqn, List.of()),
                        message);
            } else if (result.wiringErrors()
                             .containsKey(fqn)) {
                // Compiled cleanly but the bean container could not wire it (unsatisfied/ambiguous
                // dependency, cycle, duplicate name, throwing constructor). Surface it on the file so
                // the developer sees it in the Problems view, not only in the server log.
                String message = result.wiringErrors()
                                       .get(fqn);
                file.setLifecycle(ArtefactLifecycle.FAILED);
                file.setError(message);
                javaFileService.save(file);
                rememberFailedSource(file, read);
                recordCompilationProblems(file.getLocation(), List.of(), message);
            } else if (result.succeededFqns()
                             .contains(fqn)) {
                file.setLifecycle(ArtefactLifecycle.CREATED);
                file.setError(null);
                javaFileService.save(file);
                failedSources.remove(file.getLocation());
                String warning = result.wiringWarnings()
                                       .get(fqn);
                if (warning != null) {
                    // Compiled and wired, but breaks a container rule (a bean that is also a JavaDelegate)
                    // or a consumer reported it (a tool whose answer has no schema). The artefact stays CREATED - it
                    // works - yet the entry lands in the
                    // Problems view at publish, in front of the developer who wrote the annotation,
                    // rather than only in a WARN whoever runs the process later may or may not read.
                    recordCompilationProblems(file.getLocation(), List.of(), warning);
                } else {
                    clearCompilationProblems(file.getLocation());
                }
            }
        }
        return true;
    }

    private void rememberFailedSource(JavaFile file, Map<String, String> read) {
        String source = read.get(file.getLocation());
        if (source != null) {
            failedSources.put(file.getLocation(), source);
        }
    }

    /**
     * Project a file's compile failure - or a wiring error/warning - onto the Problems view: replace
     * its previous compilation problems (so resolved ones disappear), then add one entry per structured
     * diagnostic at its line/column - or a single entry with the formatted message when no positioned
     * diagnostic is available (e.g. a read failure, a class that compiled but failed to load, or a bean
     * that broke a container rule).
     */
    private void recordCompilationProblems(String location, List<CompileDiagnostic> diagnostics, String message) {
        try {
            ProblemsFacade.deleteProblem(location, JavaFile.ARTEFACT_TYPE, PROBLEM_CATEGORY);
            if (diagnostics.isEmpty()) {
                saveProblem(location, "", "", message);
            } else {
                for (CompileDiagnostic diagnostic : diagnostics) {
                    saveProblem(location, position(diagnostic.line()), position(diagnostic.column()), diagnostic.message());
                }
            }
        } catch (RuntimeException e) {
            LOGGER.error("Failed to record compilation problems for [{}]: {}", location, e.getMessage(), e);
        }
    }

    private void clearCompilationProblems(String location) {
        try {
            ProblemsFacade.deleteProblem(location, JavaFile.ARTEFACT_TYPE, PROBLEM_CATEGORY);
        } catch (RuntimeException e) {
            LOGGER.error("Failed to clear compilation problems for [{}]: {}", location, e.getMessage(), e);
        }
    }

    private static void saveProblem(String location, String line, String column, String cause) {
        ProblemsFacade.save(location, JavaFile.ARTEFACT_TYPE, line, column, truncate(cause), "", PROBLEM_CATEGORY, PROBLEM_MODULE,
                PROBLEM_SOURCE, PROBLEM_PROGRAM);
    }

    private static String position(long value) {
        return value > 0 ? Long.toString(value) : "";
    }

    private static String truncate(String cause) {
        if (cause == null) {
            return "";
        }
        return cause.length() > PROBLEM_CAUSE_MAX ? cause.substring(0, PROBLEM_CAUSE_MAX) : cause;
    }

    @Override
    protected void cleanupImpl(JavaFile artefact) {
        try {
            LOGGER.info("Removing Java artefact [{}] ([{}]) - its source is gone", artefact.getLocation(), artefact.getClassFqn());
            javaFileService.delete(artefact);
            failedSources.remove(artefact.getLocation());
            // Clear any compilation problems for the removed source - the next rebuild won't see it,
            // so its entries would otherwise linger.
            clearCompilationProblems(artefact.getLocation());
            // Mark the cycle dirty so finishing() rebuilds the classloader without the removed
            // source; the consumer's onClassUnloaded fires from the rebuild's diff.
            dirty.set(true);
        } catch (RuntimeException e) {
            LOGGER.error("Cleanup failed for [{}]: {}", artefact.getLocation(), e.getMessage(), e);
            callback.addError(e.getMessage());
            callback.registerState(this, artefact, ArtefactLifecycle.DELETED, e.getMessage());
        }
    }

    @Override
    public void setCallback(SynchronizerCallback callback) {
        this.callback = callback;
    }

}
