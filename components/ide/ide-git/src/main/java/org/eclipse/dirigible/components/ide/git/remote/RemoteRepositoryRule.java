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

import java.net.URISyntaxException;
import java.util.Set;

import org.eclipse.dirigible.components.workspace.domain.WorkspacePaths;
import org.eclipse.jgit.api.TransportConfigCallback;
import org.eclipse.jgit.transport.URIish;

/**
 * The one rule for the repository addresses the IDE's git operations use: an address names a
 * repository on another host. JGit also opens a path on the server's own file system (a repository
 * or a bundle file), so whatever is not recognised as remote is refused.
 * <p>
 * {@link #require(String, String)} checks an address a caller gives, before anything is done with
 * it. {@link #ON_TRANSPORT} checks the address JGit is about to connect to, so a repository whose
 * stored remote is not a remote one is refused as well, whichever way its configuration names it.
 */
public final class RemoteRepositoryRule {

    /** The rule applied to every connection a repository opens, those of its submodules included. */
    public static final TransportConfigCallback ON_TRANSPORT = transport -> {
        if (!isRemote(transport.getURI())) {
            throw new NotRemoteRepositoryException("The remote of the repository");
        }
    };

    private static final Set<String> SCHEMES = Set.of("https", "http", "ssh", "git");

    private RemoteRepositoryRule() {}

    /**
     * Checks an address a caller gives.
     *
     * @param what what the address is, as the start of the message's sentence
     * @param address the address
     * @throws NotRemoteRepositoryException when it is not the address of a remote repository
     */
    public static void require(String what, String address) {
        if (!isRemote(address)) {
            throw new NotRemoteRepositoryException(WorkspacePaths.printable(what));
        }
    }

    private static boolean isRemote(String address) {
        try {
            return isRemote(new URIish(address));
        } catch (URISyntaxException | NumberFormatException e) { // the latter for a port out of range
            return false;
        }
    }

    /**
     * Decides on the parts JGit itself parsed, as those are what it picks the transport by. An address
     * without a scheme is remote only with a user: {@code host:path} cannot be told from a Windows
     * drive path.
     */
    private static boolean isRemote(URIish address) {
        if (address.getHost() == null || address.getHost()
                                                .isBlank()) {
            return false;
        }
        return address.getScheme() == null ? address.getUser() != null : SCHEMES.contains(address.getScheme());
    }
}
