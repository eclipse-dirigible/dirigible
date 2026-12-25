/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.api;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.transport.Daemon;
import org.eclipse.jgit.transport.DaemonClient;
import org.eclipse.jgit.transport.resolver.FileResolver;

/**
 * Serves the git repositories a test builds in a folder over {@code git://} on a free port, so a
 * test clones from a remote address without a network.
 */
class GitTestServer implements AutoCloseable {

    private final Path folder;
    private final Daemon daemon;

    GitTestServer(Path folder) throws IOException {
        this.folder = folder;
        this.daemon = new Daemon(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        this.daemon.setRepositoryResolver(new FileResolver<DaemonClient>(folder.toFile(), true));
        this.daemon.start();
    }

    /**
     * Builds a repository with one commit on {@code master}.
     *
     * @param name the repository's name, without {@code .git}
     * @param files the content of its files by their path
     * @return the repository's folder
     */
    Path createRepository(String name, Map<String, String> files) throws IOException, GitAPIException {
        Path repository = folder.resolve(name + ".git");
        for (Map.Entry<String, String> file : files.entrySet()) {
            Path path = repository.resolve(file.getKey());
            Files.createDirectories(path.getParent());
            Files.writeString(path, file.getValue());
        }
        try (Git git = Git.init()
                          .setDirectory(repository.toFile())
                          .setInitialBranch("master")
                          .call()) {
            git.add()
               .addFilepattern(".")
               .call();
            PersonIdent author = new PersonIdent("it", "it@example.com");
            git.commit()
               .setMessage("project")
               .setAuthor(author)
               .setCommitter(author)
               .setSign(false)
               .call();
        }
        return repository;
    }

    String url(String name) {
        return "git://localhost:" + daemon.getAddress()
                                          .getPort()
                + "/" + name + ".git";
    }

    @Override
    public void close() {
        daemon.stop();
    }
}
