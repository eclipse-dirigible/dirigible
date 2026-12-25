/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.ide.git.remote;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.util.function.Consumer;

import org.eclipse.dirigible.components.git.domain.GitConnectorFactory;
import org.eclipse.dirigible.components.git.domain.IGitConnector;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.StoredConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Which repository addresses the IDE's git operations accept, and that a repository whose stored
 * remote is not one of them connects to nothing.
 */
class RemoteRepositoryRuleTest {

    @TempDir
    Path tempDir;

    private String repository;

    private String other;

    @BeforeEach
    void twoRepositories() throws Exception {
        repository = initRepository("repository.git");
        other = initRepository("other.git");
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://github.com/dirigiblelabs/sample.git", "https://github.com/dirigiblelabs/sample",
            "http://localhost:8080/sample.git", "https://user:p%40ss@example.com/sample.git", "https://[::1]:8443/sample.git",
            "https://example.com/with%20space/sample.git", "ssh://git@example.com:2222/sample.git", "ssh://example.com/~user/sample.git",
            "git://example.com/sample.git", "git@github.com:dirigiblelabs/sample.git", "git@example.com:/srv/sample.git",
            "git@example.com:~/sample.git", "https://example.com/sample.bundle"})
    void acceptsARemoteAddress(String address) {
        assertDoesNotThrow(() -> RemoteRepositoryRule.require("The address", address));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " ", "\t",
            // file URLs
            "file:/srv/sample.git", "file:///srv/sample.git", "file://localhost/srv/sample.git", "file://user@localhost/srv/sample.git",
            "FILE:///srv/sample.git", "File:/srv/sample.git", "file:sample.git", "file://C:/sample.git", "file:///srv/sample.bundle",
            // paths
            "/srv/sample.git", "//srv/sample.git", "/srv/sample", "/srv/sample.bundle", "sample.git", "sample", "./sample.git",
            "../other/sample.git", ".", "..", "~/sample.git", "~user/sample.git", "/srv/a@b:c/sample.git", "%2Fsrv%2Fsample.git",
            // Windows drive and UNC paths
            "C:\\sample.git", "C:/sample.git", "C:sample.git", "c:\\srv\\sample.git", "\\\\server\\share\\sample.git",
            "//server/share/sample.git",
            // cannot be told from a path
            "example.com:sample.git", "example.com:/srv/sample.git", "@example.com:sample.git",
            // whitespace around another form
            " /srv/sample.git", "/srv/sample.git ", " file:///srv/sample.git", " https://example.com/sample.git",
            // no host
            "https:///srv/sample.git", "http:/srv/sample.git", "ssh:///srv/sample.git", "git:///srv/sample.git", "https://",
            "https://:8080/sample.git", "https://%20/sample.git",
            // other or unknown schemes, and a scheme JGit reads as a path
            "ftp://example.com/sample.git", "sftp://example.com/sample.git", "amazon-s3://key@bucket/sample.git",
            "jar:file:///srv/sample.jar", "ext::sh -c id", "HTTPS://example.com/sample.git",
            // not parseable
            "https://example.com:99999999999/sample.git", "https://example.com/%zz.git"})
    void refusesAnythingElse(String address) {
        assertThrows(NotRemoteRepositoryException.class, () -> RemoteRepositoryRule.require("The address", address));
    }

    @Test
    void theRefusalNamesWhatWasRefusedButNotTheAddress() {
        NotRemoteRepositoryException refusal = assertThrows(NotRemoteRepositoryException.class,
                () -> RemoteRepositoryRule.require("The address of the dependency [a\nb]", "ftp://user:secret@example.com/sample.git"));

        assertEquals("The address of the dependency [a_b] must be the address of a remote git repository:"
                + " https://, http://, ssh:// or git:// with a host, or user@host:path", refusal.getMessage());
        assertFalse(refusal.getMessage()
                           .contains("secret"));
    }

    @Test
    void aStoredLocalRemoteIsRefusedByEveryOperationThatConnects() throws Exception {
        configure(config -> config.setString("remote", "origin", "url", other));

        assertNothingConnects();
    }

    @Test
    void anAddressRewrittenToALocalOneIsRefused() throws Exception {
        configure(config -> {
            config.setString("remote", "origin", "url", "https://example.com/other.git");
            config.setString("url", other, "insteadOf", "https://example.com/other.git");
        });

        IGitConnector connector = GitConnectorFactory.getConnector(repository, RemoteRepositoryRule.ON_TRANSPORT);
        assertRefused(() -> connector.pull("user", "password"));
        assertRefused(() -> connector.push("user", "password"));
    }

    @Test
    void aStoredLocalPushAddressIsRefused() throws Exception {
        configure(config -> {
            config.setString("remote", "origin", "url", "https://example.com/other.git");
            config.setString("remote", "origin", "pushurl", other);
        });

        IGitConnector connector = GitConnectorFactory.getConnector(repository, RemoteRepositoryRule.ON_TRANSPORT);
        assertRefused(() -> connector.push("user", "password"));
    }

    @Test
    void aBranchThatPullsFromAnotherLocalRemoteIsRefused() throws Exception {
        configure(config -> {
            config.setString("remote", "origin", "url", "https://example.com/other.git");
            config.setString("remote", "elsewhere", "url", other);
            config.setString("branch", "master", "remote", "elsewhere");
        });

        IGitConnector connector = GitConnectorFactory.getConnector(repository, RemoteRepositoryRule.ON_TRANSPORT);
        assertRefused(() -> connector.pull("user", "password"));
    }

    @Test
    void aConnectorWithoutTheRuleStillUsesALocalRemote() throws Exception {
        configure(config -> config.setString("remote", "origin", "url", other));

        IGitConnector connector = GitConnectorFactory.getConnector(repository);
        assertDoesNotThrow(() -> connector.push("user", "password"));
    }

    private void assertNothingConnects() throws Exception {
        IGitConnector connector = GitConnectorFactory.getConnector(repository, RemoteRepositoryRule.ON_TRANSPORT);
        assertRefused(connector::pull);
        assertRefused(() -> connector.pull("user", "password"));
        assertRefused(() -> connector.push("user", "password"));
        assertRefused(connector::getRemoteBranches);
        assertRefused(() -> connector.createRemoteBranch("feature", "HEAD", "user", "password"));
        assertRefused(() -> connector.deleteRemoteBranch("feature", "user", "password"));
    }

    private static void assertRefused(Executable operation) {
        assertThrows(NotRemoteRepositoryException.class, operation);
    }

    private String initRepository(String name) throws Exception {
        Path directory = tempDir.resolve(name);
        try (Git git = Git.init()
                          .setDirectory(directory.toFile())
                          .setInitialBranch("master")
                          .call()) {
            git.commit()
               .setMessage("initial")
               .setAllowEmpty(true)
               .setAuthor("test", "test@example.com")
               .setCommitter("test", "test@example.com")
               .setSign(false)
               .call();
        }
        return directory.toString()
                        .replace('\\', '/');
    }

    private void configure(Consumer<StoredConfig> change) throws Exception {
        try (Git git = Git.open(Path.of(repository)
                                    .toFile())) {
            StoredConfig config = git.getRepository()
                                     .getConfig();
            change.accept(config);
            config.save();
        }
    }
}
