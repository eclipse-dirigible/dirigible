/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.pages.template;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The compiled page files. A file is compiled when it is first asked for and again whenever its
 * version changed, which is checked on every use: an edited page is live with the publish that
 * brought it, with nothing to restart or to flush.
 *
 * <p>
 * The key is the registry path alone. The registry is one for all tenants and a compiled file holds
 * no data of a request, so a tenant is no part of it.
 */
final class TemplateStore {

    /** A compiled file with the version of the source it was compiled from. */
    private record Entry(TemplateSource.Version version, CompiledTemplate template) {
    }

    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    private final TemplateSource source;

    private final TemplateCompiler compiler;

    /**
     * Creates the store.
     *
     * @param source where the page files are read from
     * @param compiler the compiler of the page files
     */
    TemplateStore(TemplateSource source, TemplateCompiler compiler) {
        this.source = source;
        this.compiler = compiler;
    }

    /**
     * Whether a project has a page file.
     *
     * @param project the project
     * @param path the file's path relative to the project
     * @return true when the file exists
     */
    boolean exists(String project, String path) {
        return source.version(registryPath(project, path)) != null;
    }

    /**
     * The compiled form of a page file, compiled now when it is new or changed.
     *
     * @param project the project
     * @param path the file's path relative to the project
     * @return the compiled file
     * @throws PageTemplateException when there is no such file, or it does not compile
     */
    CompiledTemplate get(String project, String path) {
        String registryPath = registryPath(project, path);
        TemplateSource.Version version = source.version(registryPath);
        if (version == null) {
            entries.remove(registryPath);
            throw new PageTemplateException(registryPath, 0, "there is no such page file", null);
        }
        Entry cached = entries.get(registryPath);
        if (cached != null && cached.version()
                                    .equals(version)) {
            return cached.template();
        }
        String content = source.read(registryPath);
        if (content == null) {
            entries.remove(registryPath);
            throw new PageTemplateException(registryPath, 0, "there is no such page file", null);
        }
        CompiledTemplate compiled = compiler.compile(registryPath, content);
        entries.put(registryPath, new Entry(version, compiled));
        return compiled;
    }

    /** Forgets every compiled file. */
    void clear() {
        entries.clear();
    }

    private static String registryPath(String project, String path) {
        return "/" + project + "/" + path;
    }
}
