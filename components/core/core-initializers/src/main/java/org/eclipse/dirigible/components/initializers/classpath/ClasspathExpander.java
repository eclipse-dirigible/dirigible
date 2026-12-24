/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.initializers.classpath;

import org.apache.commons.io.FileUtils;
import org.apache.commons.io.IOUtils;
import org.eclipse.dirigible.repository.api.ICollection;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.JarURLConnection;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLConnection;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * The Class ClasspathExpander.
 */
@Component
public class ClasspathExpander {

    private static final Logger LOGGER = LoggerFactory.getLogger(ClasspathExpander.class);
    /**
     * The Constant logger.
     */
    private static final Logger logger = LoggerFactory.getLogger(ClasspathExpander.class);

    /**
     * Server-side scripts an earlier version laid into the registry and no module ships any more. The
     * registry outlives an upgrade and the startup sweep only adds to it, so they are removed by name.
     * Add a path here when a server-side script is deleted from a module or moved.
     */
    private static final List<String> RETIRED_CONTENT = List.of( //
            "/perspective-git/services/env.js", //
            "/ide-git/services/env.js", //
            "/perspective-tracing/service/enable-tracing.js", //
            "/view-databases/js/databaseTable.js", //
            "/view-result/js/databaseTable.js", //
            "/view-result/js/crud.js", //
            "/ide-result/js/databaseTable.js", //
            "/ide-result/js/crud.js");

    /** The repository. */
    private final IRepository repository;

    /**
     * Instantiates a new classpath expander.
     *
     * @param repository the repository
     */
    @Autowired
    public ClasspathExpander(IRepository repository) {
        this.repository = repository;
    }

    /**
     * Lays the content of every module on the classpath into the registry, after removing what the
     * modules no longer ship.
     */
    public void expandContent() {
        remove(RETIRED_CONTENT);
        expandContent("dirigible");
        // expandContent("resources" + File.separator + "webjars");
    }

    /**
     * Expand content.
     *
     * @param root the root
     */
    private void expandContent(String root) {
        long startedAtMillis = System.currentTimeMillis();
        LOGGER.info("Expanding the content of [{}]...", root);
        try {
            Enumeration<URL> urls = ClasspathExpander.class.getClassLoader()
                                                           .getResources("META-INF");

            while (urls.hasMoreElements()) {
                URL url = urls.nextElement();
                try {
                    URLConnection urlConnection = url.openConnection();
                    if (urlConnection instanceof JarURLConnection) {
                        handleJarURLConnection(root, urlConnection);
                    } else {
                        Path dirPath = Path.of(url.toURI())
                                           .resolve(root);
                        handleLocalDirectory(dirPath);
                    }
                } catch (URISyntaxException | IOException e) {
                    logDirectoryExpandingError(url.toString(), e);
                }
            }
            long elapsedMillis = System.currentTimeMillis() - startedAtMillis;
            LOGGER.info("The content of [{}] has been expanded. It took [{}] millis", root, elapsedMillis);
        } catch (IOException e) {
            throw new RuntimeException("Failed to expand content for " + root, e);
        }
    }

    /**
     * Handle jar URL connection.
     *
     * @param root the root
     * @param urlConnection the url connection
     * @throws IOException Signals that an I/O exception has occurred.
     */
    private void handleJarURLConnection(String root, URLConnection urlConnection) throws IOException {
        JarURLConnection jarUrlConnection = (JarURLConnection) urlConnection;
        // A cached JarURLConnection hands out the JVM-wide shared JarFile - the very instance the
        // application class loader reads resources from. Closing it breaks every read of that JAR
        // that is in flight elsewhere: the JDT.LS installer, which streams a ~50 MB tar.gz out of
        // its own JAR on a background thread while this expansion runs, died with "ZipFile closed".
        // Opting out of the cache yields a handle this method exclusively owns and may close.
        jarUrlConnection.setUseCaches(false);
        try (JarFile jar = jarUrlConnection.getJarFile()) {
            copyRegistryContent(root, jar);
        }
    }

    /**
     * Lays a single jar's {@code META-INF/dirigible/**} payload into the registry - the per-jar
     * counterpart of the startup sweep, used when a module jar joins the running system without a
     * restart. The {@code .skip} marker is honored exactly as at startup.
     *
     * @param jarPath the jar to expand
     */
    public void expand(Path jarPath) {
        try (JarFile jar = new JarFile(jarPath.toFile())) {
            copyRegistryContent("dirigible", jar);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to expand the registry content of [" + jarPath + "]", e);
        }
    }

    /**
     * Removes the given registry paths - the inverse of {@link #expand(Path)}, used when the module jar
     * carrying them leaves the running system, and for the content the modules retired. Only the
     * resources the leaving jar actually carried are deleted (an upgrade is a remove followed by a
     * re-expand, so deleting the whole project collection would destroy anything else published under
     * it), and a collection left empty by the removal is pruned up to - but never including - the
     * registry root. The per-artefact synchronizers clean up the runtime state of the removed files on
     * their next pass.
     *
     * @param registryPaths the registry-relative paths, in {@code /<project>/<path>} form
     */
    public void remove(Collection<String> registryPaths) {
        Set<String> emptyCandidates = new LinkedHashSet<>();
        int removed = 0;
        for (String registryPath : registryPaths) {
            String path = IRepositoryStructure.PATH_REGISTRY_PUBLIC + normalized(registryPath);
            if (repository.hasResource(path)) {
                repository.removeResource(path);
                removed++;
            }
            int slash = path.lastIndexOf(IRepository.SEPARATOR.charAt(0));
            if (slash > 0) {
                emptyCandidates.add(path.substring(0, slash));
            }
        }
        pruneEmptyCollections(emptyCandidates);
        if (removed > 0) {
            LOGGER.info("Removed [{}] registry resource(s) their module no longer provides", removed);
        }
    }

    /**
     * Removes the collections left empty by a payload removal, walking upwards while the parent is
     * itself empty. The registry root is never removed.
     *
     * @param candidates the collections to check
     */
    private void pruneEmptyCollections(Set<String> candidates) {
        for (String candidate : candidates) {
            String path = candidate;
            while (path.length() > IRepositoryStructure.PATH_REGISTRY_PUBLIC.length() && repository.hasCollection(path)) {
                ICollection collection = repository.getCollection(path);
                if (!collection.getChildren()
                               .isEmpty()) {
                    break;
                }
                repository.removeCollection(path);
                int slash = path.lastIndexOf(IRepository.SEPARATOR.charAt(0));
                if (slash <= 0) {
                    break;
                }
                path = path.substring(0, slash);
            }
        }
    }

    /**
     * The registry-relative path with exactly one leading separator.
     *
     * @param registryPath the path
     * @return the normalized path
     */
    private static String normalized(String registryPath) {
        String path = registryPath;
        while (path.startsWith(IRepository.SEPARATOR)) {
            path = path.substring(1);
        }
        return IRepository.SEPARATOR + path;
    }

    /**
     * Copies every entry under {@code META-INF/<root>/} into the registry, honoring the {@code .skip}
     * marker.
     *
     * @param root the root under META-INF, e.g. dirigible
     * @param jar the open jar
     * @throws IOException on a read failure
     */
    private void copyRegistryContent(String root, JarFile jar) throws IOException {
        String jarRoot = "META-INF/" + root;
        Enumeration<JarEntry> entries = jar.entries();
        JarEntry maybeSkip = jar.getJarEntry("META-INF/dirigible/.skip");
        if (maybeSkip != null) {
            return;
        }
        Path registryRoot = Path.of(IRepositoryStructure.PATH_REGISTRY_PUBLIC);
        while (entries.hasMoreElements()) {
            JarEntry entry = entries.nextElement();
            if (entry.getName()
                     .startsWith(jarRoot)) {
                if (!entry.isDirectory()) {
                    // Zip Slip guard: resolve the entry against the registry root, normalize, and
                    // require the result to stay strictly below the root - a crafted '..' entry is
                    // skipped and lands nowhere
                    String relative = entry.getName()
                                           .substring(jarRoot.length());
                    while (relative.startsWith("/")) {
                        relative = relative.substring(1);
                    }
                    // Path parsing is platform-dependent: on Windows an entry name carrying ':', '?',
                    // '*' or '"' throws InvalidPathException, which would otherwise abort the whole
                    // sweep (or the whole swap) over one skippable entry
                    Path target;
                    try {
                        target = relative.isEmpty() || relative.indexOf('\\') >= 0 ? null
                                : registryRoot.resolve(relative)
                                              .normalize();
                    } catch (InvalidPathException e) {
                        target = null;
                    }
                    if (target == null || !target.startsWith(registryRoot) || target.equals(registryRoot)) {
                        LOGGER.warn("Skipping the jar entry [{}] - its path would escape the registry root", entry.getName()
                                                                                                                  .replace('\r', '_')
                                                                                                                  .replace('\n', '_'));
                        continue;
                    }
                    byte[] content = IOUtils.toByteArray(jar.getInputStream(entry));
                    repository.createResource(target.toString()
                                                    .replace(File.separatorChar, IRepository.SEPARATOR.charAt(0)),
                            content);
                }
            }
        }
    }

    /**
     * Handle local directory.
     *
     * @param dirPath the dir path
     */
    private void handleLocalDirectory(Path dirPath) {
        try {
            File maybeDir = dirPath.toFile();
            if (!maybeDir.exists() || maybeDir.isFile()) {
                return;
            }
            String registryPath = repository.getInternalResourcePath(IRepositoryStructure.PATH_REGISTRY_PUBLIC);
            FileUtils.copyDirectory(maybeDir, new File(registryPath));
        } catch (IOException e) {
            logDirectoryExpandingError(dirPath.toString(), e);
        }
    }

    /**
     * Log directory expanding error.
     *
     * @param dirPath the dir path
     * @param e the e
     */
    private void logDirectoryExpandingError(String dirPath, Exception e) {
        logger.error("Could not collect dir '" + dirPath + "'", e);
    }
}
