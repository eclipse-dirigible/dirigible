/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.engine.java.runtime;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.dirigible.engine.java.component.ComponentContainer;
import org.eclipse.dirigible.engine.java.spi.JavaClassConsumer;
import org.eclipse.dirigible.engine.java.spi.LoadedClass;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * Batch compile + load + dispatch entry point for client {@code .java} sources.
 *
 * <p>
 * On each rebuild:
 * <ol>
 * <li>Hand all sources to {@link JavaSourceCompiler#compileBatch(java.util.List)} — a single
 * {@code javac} task so cross-file references in client code resolve.</li>
 * <li>Build a fresh {@link ClientClassLoader} from the resulting bytecode; install it under
 * {@link ClientClassLoaderHolder}.</li>
 * <li>Load every primary class from the new loader.</li>
 * <li>Compute the delta against the previous generation and notify every registered
 * {@link JavaClassConsumer}: {@code onClassUnloaded} for FQNs that disappeared or are being
 * replaced, then {@code onClassLoaded} for FQNs in the new generation.</li>
 * <li>Write compiled {@code .class} files to the {@link JavaCompiledOutputDirectory} and delete
 * stale ones; publish a {@link JavaCompiledEvent} so listeners (e.g. JDT.LS) can react.</li>
 * </ol>
 * A class that fails to recompile (or whose batch produced no bytecode at all) keeps its last-good
 * bytecode in the new loader, so a single uncompilable source does not unload or delete the other
 * classes - only classes whose source was actually removed leave the generation. The prior
 * {@link ClassLoader} becomes unreachable once in-flight code releases its references.
 */
@Component
public class JavaLoader {

    private static final Logger LOGGER = LoggerFactory.getLogger(JavaLoader.class);

    private final JavaSourceCompiler compiler;
    private final ClientClassLoaderHolder loaderHolder;
    private final ModulesClassLoaderHolder modulesLoaderHolder;
    private final ComponentContainer componentContainer;
    private final List<JavaClassConsumer> consumers;
    private final JavaCompiledOutputDirectory outputDirectory;
    private final ApplicationEventPublisher eventPublisher;

    /** FQN → {@link LoadedClass} record for the currently-installed generation (the union below). */
    private final Map<String, LoadedClass> currentGeneration = new HashMap<>();

    /** Registry-compiled sub-generation (produced by {@link #rebuild}). */
    private final Map<String, LoadedClass> registryGeneration = new HashMap<>();

    /**
     * Classpath-discovered sub-generation for AOT-packaged {@code compiled} modules (produced by
     * {@link #installCompiledModules}). These classes are already loaded by the application classloader
     * - never compiled at runtime. The installed generation is the union of the two.
     */
    private final Map<String, LoadedClass> compiledGeneration = new HashMap<>();

    /**
     * Binary class name (top-level + nested) → bytecode for the currently-installed generation.
     * Retained so a class that fails to recompile this cycle can fall back to its last-good bytecode
     * instead of being unloaded and having its {@code .class} deleted.
     */
    private final Map<String, byte[]> currentBytecode = new HashMap<>();

    @Autowired
    public JavaLoader(JavaSourceCompiler compiler, ClientClassLoaderHolder loaderHolder, ModulesClassLoaderHolder modulesLoaderHolder,
            ComponentContainer componentContainer, List<JavaClassConsumer> consumers, JavaCompiledOutputDirectory outputDirectory,
            ApplicationEventPublisher eventPublisher) {
        this.compiler = compiler;
        this.loaderHolder = loaderHolder;
        this.modulesLoaderHolder = modulesLoaderHolder;
        this.componentContainer = componentContainer;
        this.consumers = consumers;
        this.outputDirectory = outputDirectory;
        this.eventPublisher = eventPublisher;
    }

    /**
     * Recompile + reload the entire client code surface.
     *
     * @param sources every client {@code .java} that should be visible in the new generation (i.e.
     *        {@link org.eclipse.dirigible.engine.java.service.JavaFileService#getAll()} filtered for
     *        the ones whose source files currently exist in the registry, minus any that failed
     *        FQN-uniqueness pre-check)
     * @return per-FQN outcomes — successes (in the new generation) and per-FQN compile error messages
     *         for the ones that failed to produce bytecode
     */
    public synchronized RebuildResult rebuild(List<ClientSource> sources) {
        List<JavaSourceCompiler.SourceUnit> compileUnits = new ArrayList<>(sources.size());
        Map<String, String> fqnToProject = new HashMap<>();
        for (ClientSource s : sources) {
            compileUnits.add(new JavaSourceCompiler.SourceUnit(s.fqn(), s.source()));
            fqnToProject.put(s.fqn(), s.project());
        }

        JavaSourceCompiler.BatchResult batch = compiler.compileBatch(compileUnits);

        // Effective generation bytecode: carry over the LAST-GOOD bytecode for any class that still
        // has source this cycle but did not (re)compile, then overlay this cycle's fresh bytecode.
        // Classes whose source was deleted are dropped. This is what stops one uncompilable class from
        // clearing the others: javac can emit ZERO bytecode for the whole batch on some errors (e.g. an
        // unresolvable import aborts code generation for every unit), so survivors are preserved by
        // falling back to their previous bytecode instead of being unloaded and deleted.
        Set<String> submitted = new HashSet<>(fqnToProject.keySet());
        Set<String> freshlyCompiledOwners = new HashSet<>();
        for (String binaryName : batch.bytecode()
                                      .keySet()) {
            freshlyCompiledOwners.add(topLevelName(binaryName));
        }
        Map<String, byte[]> effectiveBytecode = new LinkedHashMap<>();
        for (Map.Entry<String, byte[]> entry : currentBytecode.entrySet()) {
            String owner = topLevelName(entry.getKey());
            if (submitted.contains(owner) && !freshlyCompiledOwners.contains(owner)) {
                effectiveBytecode.put(entry.getKey(), entry.getValue());
            }
        }
        effectiveBytecode.putAll(batch.bytecode());

        // Build the new ClientClassLoader from the effective bytecode. Parent is the current modules
        // classloader generation - its own parent is the platform CL, so user code sees the project's
        // maven dependency jars AND JavaHandler, our annotations, Spring, Hibernate, etc.
        ClassLoader parent = modulesLoaderHolder.current();
        ClientClassLoader nextLoader = new ClientClassLoader(parent, effectiveBytecode);

        // Resolve every primary (top-level) FQN in the new generation through the new loader. The
        // generation includes freshly compiled classes AND last-good carry-overs; only the freshly
        // compiled ones are reported in succeededFqns.
        Map<String, LoadedClass> nextGeneration = new LinkedHashMap<>();
        Set<String> succeeded = new HashSet<>();
        Map<String, String> failures = new HashMap<>(batch.failures());
        for (String binaryName : effectiveBytecode.keySet()) {
            if (binaryName.indexOf('$') >= 0) {
                // A nested type's binary name (com.example.Outer$Inner): kept in the loader for linking
                // but not surfaced to consumers — only top-level classes flow through.
                continue;
            }
            String project = fqnToProject.get(binaryName);
            if (project == null) {
                continue; // not a submitted top-level source
            }
            try {
                Class<?> type = nextLoader.loadClass(binaryName);
                nextGeneration.put(binaryName, new LoadedClass(project, binaryName, type, nextLoader));
                if (freshlyCompiledOwners.contains(binaryName)) {
                    succeeded.add(binaryName);
                }
            } catch (ClassNotFoundException | LinkageError e) {
                LOGGER.error("Compiled bytecode could not be loaded for [{}]: {}", binaryName, e.getMessage(), e);
                failures.put(binaryName, "Failed to load class [" + binaryName + "]: " + e.getMessage());
            }
        }

        // Install the new generation as the union of the registry-compiled classes (this rebuild) and
        // any classpath-discovered compiled modules. Extracted (applyGeneration) so both producers
        // drive the identical consumer/container dispatch.
        registryGeneration.clear();
        registryGeneration.putAll(nextGeneration);
        Set<String> removed = applyGeneration(mergedGeneration(), nextLoader);
        logBatch(compileUnits.size(), batch);

        currentBytecode.clear();
        currentBytecode.putAll(effectiveBytecode);

        RebuildResult result = new RebuildResult(Collections.unmodifiableSet(succeeded), Collections.unmodifiableMap(failures),
                Collections.unmodifiableSet(removed), Collections.unmodifiableMap(batch.diagnostics()), componentContainer.wiringErrors(),
                warnings());

        // Writes this cycle's fresh bytecode and deletes only source-removed FQNs. Carried-over
        // (failed-to-recompile) classes keep their existing .class files untouched.
        writeClassFiles(batch, result.unloadedFqns());
        eventPublisher.publishEvent(new JavaCompiledEvent(this, result.succeededFqns(), result.unloadedFqns()));

        return result;
    }

    /**
     * The warnings of the generation just installed: the bean container's, then each consumer's, one
     * line each when a class has several.
     */
    private Map<String, String> warnings() {
        Map<String, String> warnings = new LinkedHashMap<>(componentContainer.wiringWarnings());
        for (JavaClassConsumer consumer : consumers) {
            consumer.warnings()
                    .forEach((fqn, warning) -> warnings.merge(fqn, warning, (first, second) -> first + System.lineSeparator() + second));
        }
        return Collections.unmodifiableMap(warnings);
    }

    /**
     * Install a freshly-built generation into the running state: diff it against the current
     * generation, notify every {@link JavaClassConsumer} ({@code onClassUnloaded} for removed/replaced
     * FQNs, then {@code onClassLoaded} for the new set), swap the client {@link ClassLoader}, and
     * rebuild the client bean container so behaviour consumers wire over ready instances.
     *
     * <p>
     * <b>Source-agnostic by design.</b> The generation is just a {@code FQN -> LoadedClass} map plus
     * the loader to install; it may originate from compiled registry sources (the {@link #rebuild}
     * path) or, for AOT-packaged {@code compiled} modules, from classes discovered on the application
     * classpath. Both drive the identical consumer/container dispatch here.
     *
     * <p>
     * The whole install is bracketed by {@link JavaClassConsumer#beginGeneration()} /
     * {@link JavaClassConsumer#endGeneration()}, so a consumer can collapse the unload and load passes
     * of one generation into a single rebuild of its shared state.
     *
     * @return the FQNs removed from the generation (present before, absent now)
     */
    private Set<String> applyGeneration(Map<String, LoadedClass> nextGeneration, ClientClassLoader nextLoader) {
        List<JavaClassConsumer> begun = beginGeneration(consumers);
        try {
            return installGeneration(nextGeneration, nextLoader);
        } finally {
            endGeneration(begun);
        }
    }

    private Set<String> installGeneration(Map<String, LoadedClass> nextGeneration, ClientClassLoader nextLoader) {
        // Diff against the previous generation: notify consumers of removals first, then additions.
        Set<String> previousFqns = new HashSet<>(currentGeneration.keySet());
        Set<String> nextFqns = new HashSet<>(nextGeneration.keySet());

        Set<String> removed = new HashSet<>(previousFqns);
        removed.removeAll(nextFqns);
        List<LoadedClass> toUnload = new ArrayList<>();
        for (String fqn : removed) {
            toUnload.add(currentGeneration.get(fqn));
        }
        Set<String> replaced = new HashSet<>(previousFqns);
        replaced.retainAll(nextFqns);
        for (String fqn : replaced) {
            toUnload.add(currentGeneration.get(fqn));
        }
        // Consumer-outer / class-inner: every consumer drains its claimed classes before the next
        // consumer runs. Bean instantiation + injection happens once, centrally, in the
        // ComponentContainer rebuild below; the consumers here only wire behaviour over the ready
        // instances they fetch from the container.
        //
        // The unload pass runs the consumers in REVERSE @Order, the load pass in order: a consumer
        // depends on the ones before it (a job, a listener or a controller on the entities), so it is
        // torn down before them and set up after them. Unloaded in load order, the entities left about
        // a second before the jobs were unscheduled, and a job firing in between failed with "is not a
        // registered @Entity" (#8703).
        notifyAll(consumers.reversed(), toUnload, /* loaded */ false);

        // Install the loader BEFORE notifying onClassLoaded so consumers see consistent state via
        // the holder if they look it up.
        loaderHolder.swap(nextLoader);

        // Build the client bean container for the new generation BEFORE the load pass: every
        // @Component (and the meta-annotated @Controller / @Repository / @Scheduled / @Listener /
        // @Websocket) is instantiated here with constructor + field injection, so the
        // behaviour consumers below just fetch ready instances via ComponentContainer#instanceOf.
        componentContainer.rebuild(nextGeneration.values());

        notifyAll(consumers, new ArrayList<>(nextGeneration.values()), /* loaded */ true);

        currentGeneration.clear();
        currentGeneration.putAll(nextGeneration);
        return removed;
    }

    /**
     * Install the classes of AOT-packaged {@code compiled} modules discovered on the application
     * classpath. Unlike {@link #rebuild}, these are <b>not compiled at runtime</b> - they are already
     * loaded by the application classloader; this only records them as the compiled sub-generation and
     * installs the union with the current registry-compiled generation through {@link #applyGeneration}
     * (the same consumer/container dispatch). Idempotent: re-invoking replaces the compiled set.
     *
     * @param classes the compiled modules' top-level classes to surface to consumers
     * @return the FQNs removed from the installed generation as a result (compiled classes dropped
     *         since the previous compiled install; never registry-source classes)
     */
    public synchronized Set<String> installCompiledModules(List<LoadedClass> classes) {
        recordCompiledModules(classes);
        // No runtime-compiled client code yet → give the holder an empty ClientClassLoader whose parent
        // chain (modules loader → platform classloader) already resolves the compiled-module classes.
        ClientClassLoader loader = loaderHolder.current();
        if (loader == null) {
            loader = new ClientClassLoader(modulesLoaderHolder.current(), Map.of());
        }
        return applyGeneration(mergedGeneration(), loader);
    }

    /**
     * Records the compiled sub-generation <b>without</b> dispatching it - the half of
     * {@link #installCompiledModules(List)} that a caller uses when a {@link #rebuild(List)} is about
     * to follow: the rebuild's own {@code applyGeneration} then dispatches the union once, over a
     * {@code ClientClassLoader} parented on the new modules generation. Dispatching here as well would
     * re-instantiate every client bean and re-register every job, listener, controller mapping and
     * websocket twice per swap, the first time against the retired dependency jars.
     *
     * @param classes the compiled modules' top-level classes
     */
    public synchronized void recordCompiledModules(List<LoadedClass> classes) {
        compiledGeneration.clear();
        for (LoadedClass info : classes) {
            if (info != null) {
                compiledGeneration.put(info.fqn(), info);
            }
        }
    }

    /**
     * The installed generation: the union of the registry-compiled and classpath-compiled
     * sub-generations. On an FQN clash (a capability provided by both a registry source and a compiled
     * module - a mis-assembled image) the registry source wins and the clash is logged; a clean
     * "exactly one provider" assembly check is expected to catch this earlier.
     */
    private Map<String, LoadedClass> mergedGeneration() {
        Map<String, LoadedClass> union = new LinkedHashMap<>(compiledGeneration);
        for (Map.Entry<String, LoadedClass> entry : registryGeneration.entrySet()) {
            if (union.put(entry.getKey(), entry.getValue()) != null) {
                LOGGER.warn("FQN [{}] is provided by BOTH a compiled module and a registry source; using the registry source",
                        entry.getKey());
            }
        }
        return union;
    }

    /**
     * Writes newly compiled {@code .class} files to the output directory and deletes files for FQNs
     * that were removed. Each file operation is guarded independently so a single failure does not
     * abort the rest.
     */
    private void writeClassFiles(JavaSourceCompiler.BatchResult batch, Set<String> unloadedFqns) {
        Path outDir = outputDirectory.get();

        for (Map.Entry<String, byte[]> entry : batch.bytecode()
                                                    .entrySet()) {
            String fqn = entry.getKey();
            // fqn may be a nested type (Outer$Inner) — convert dots to slashes but keep '$' intact.
            Path classFile = outDir.resolve(fqn.replace('.', '/') + ".class");
            try {
                Files.createDirectories(classFile.getParent());
                Files.write(classFile, entry.getValue());
            } catch (IOException e) {
                LOGGER.error("[java-lsp] Failed to write class file for [{}]: {}", fqn, e.getMessage(), e);
            }
        }

        for (String fqn : unloadedFqns) {
            Path classFile = outDir.resolve(fqn.replace('.', '/') + ".class");
            try {
                Files.deleteIfExists(classFile);
            } catch (IOException e) {
                LOGGER.warn("[java-lsp] Failed to delete stale class file for [{}]: {}", fqn, e.getMessage(), e);
            }
        }
    }

    /**
     * Iterate each consumer in the given sequence and drain its claimed classes before moving on.
     * {@code loaded=true} dispatches {@code onClassLoaded}, {@code false} dispatches
     * {@code onClassUnloaded}.
     */
    private static void notifyAll(List<JavaClassConsumer> consumers, List<LoadedClass> classes, boolean loaded) {
        for (JavaClassConsumer consumer : consumers) {
            for (LoadedClass info : classes) {
                if (info == null) {
                    continue;
                }
                try {
                    if (consumer.accepts(info.type())) {
                        if (loaded) {
                            consumer.onClassLoaded(info);
                        } else {
                            consumer.onClassUnloaded(info);
                        }
                    }
                } catch (Exception | LinkageError e) {
                    // LinkageError (NoClassDefFoundError / ClassFormatError / …) is recoverable in a
                    // hot-reload context — a controller whose @Inject field-type failed to compile must
                    // not abort the whole rebuild and unregister every other working controller.
                    // VirtualMachineError / ThreadDeath still propagate.
                    LOGGER.error("Consumer [{}] threw on {} for [{}]: {}", consumer.getClass()
                                                                                   .getSimpleName(),
                            loaded ? "onClassLoaded" : "onClassUnloaded", info.fqn(), e.getMessage(), e);
                }
            }
        }
    }

    /**
     * Open a generation on every consumer, in {@code @Order} sequence. A consumer that throws is logged
     * and left out, as {@code notifyAll} does for a class, and is then not closed either.
     *
     * @return the consumers whose {@code beginGeneration} returned normally
     */
    private static List<JavaClassConsumer> beginGeneration(List<JavaClassConsumer> consumers) {
        List<JavaClassConsumer> begun = new ArrayList<>(consumers.size());
        for (JavaClassConsumer consumer : consumers) {
            try {
                consumer.beginGeneration();
                begun.add(consumer);
            } catch (Exception | LinkageError e) {
                LOGGER.error("Consumer [{}] threw on beginGeneration: {}", consumer.getClass()
                                                                                   .getSimpleName(),
                        e.getMessage(), e);
            }
        }
        return begun;
    }

    /**
     * Close the generation on every consumer that opened it; one that throws does not skip the rest.
     */
    private static void endGeneration(List<JavaClassConsumer> begun) {
        for (JavaClassConsumer consumer : begun) {
            try {
                consumer.endGeneration();
            } catch (Exception | LinkageError e) {
                LOGGER.error("Consumer [{}] threw on endGeneration: {}", consumer.getClass()
                                                                                 .getSimpleName(),
                        e.getMessage(), e);
            }
        }
    }

    /**
     * The batch summary, printed once the generation it compiled is installed: classes loaded, beans
     * wired, every consumer notified and every generation closed - the entity consumer's close is the
     * Hibernate {@code SessionFactory} rebuild. Printed straight after the compile, it came while the
     * new controllers still queried the previous ORM model, and a client that started on it got "Could
     * not interpret path expression" for the entities the batch had changed (#8497). Tooling reads a
     * clean line as "the new code is serving".
     *
     * <p>
     * INFO, not DEBUG: the batch runs only when the source set changed, and after a mid-publish failure
     * this line is the ONLY visible evidence that the next cycle recovered - at DEBUG the stale failure
     * ERROR stays the log's last word and a green system diagnoses as dead.
     */
    private static void logBatch(int units, JavaSourceCompiler.BatchResult batch) {
        Map<String, String> failures = batch.failures();
        if (failures.isEmpty()) {
            LOGGER.info("Compiled batch: [{}] units, [{}] class file(s), no failures", units, batch.bytecode()
                                                                                                   .size());
        } else if (batch.rounds() <= 1) {
            LOGGER.error("Compiled batch: [{}] units, [{}] class file(s); [{}] unit(s) failed to compile: {}", units, batch.bytecode()
                                                                                                                           .size(),
                    failures.size(), failures.keySet());
        } else {
            LOGGER.error("Compiled batch: [{}] units, [{}] class file(s) over [{}] compile rounds; [{}] unit(s) failed to compile: {}",
                    units, batch.bytecode()
                                .size(),
                    batch.rounds(), failures.size(), failures.keySet());
        }
    }

    /** The top-level binary name for a class - strips a nested {@code $Inner} suffix. */
    private static String topLevelName(String binaryName) {
        int dollar = binaryName.indexOf('$');
        return dollar < 0 ? binaryName : binaryName.substring(0, dollar);
    }

    /** A client {@code .java} source as input to {@link #rebuild(List)}. */
    public record ClientSource(String project, String fqn, String source) {
    }

    /**
     * Per-FQN outcomes of a rebuild.
     *
     * @param succeededFqns FQNs that compiled successfully <em>this cycle</em> (not the whole live
     *        generation - classes kept on last-good bytecode are reported via {@code failures}, not
     *        here)
     * @param failures per failed FQN → a formatted error message
     * @param unloadedFqns FQNs removed from the generation because their source was deleted
     * @param diagnostics per failed FQN → the structured compiler diagnostics behind the failure
     *        (line/column/message); empty for failures with no attributable diagnostic (e.g. a class
     *        that compiled but could not be loaded)
     * @param wiringErrors per FQN → a bean-container wiring error (unsatisfied/ambiguous dependency,
     *        construction cycle, duplicate bean name, throwing constructor) for classes that compiled
     *        but could not be wired
     * @param wiringWarnings per FQN → a warning for classes that compiled and wired fine but break a
     *        rule: the bean container's (a bean that is also a Flowable {@code JavaDelegate}) and each
     *        consumer's {@link JavaClassConsumer#warnings()} (a tool an assistant cannot read the
     *        answer of). Surfaced on the Problems view like an error, but it does not fail the artefact
     */
    public record RebuildResult(Set<String> succeededFqns, Map<String, String> failures, Set<String> unloadedFqns,
            Map<String, List<CompileDiagnostic>> diagnostics, Map<String, String> wiringErrors, Map<String, String> wiringWarnings) {
    }

}
