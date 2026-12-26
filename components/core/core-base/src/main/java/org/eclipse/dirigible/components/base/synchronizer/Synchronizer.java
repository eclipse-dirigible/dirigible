/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.base.synchronizer;

import org.eclipse.dirigible.components.base.artefact.Artefact;
import org.eclipse.dirigible.components.base.artefact.ArtefactLifecycle;
import org.eclipse.dirigible.components.base.artefact.ArtefactPhase;
import org.eclipse.dirigible.components.base.artefact.ArtefactService;
import org.eclipse.dirigible.components.base.artefact.topology.TopologyWrapper;

import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.text.ParseException;
import java.util.List;

/**
 * The Interface Synchronizer.
 *
 */
public interface Synchronizer<A extends Artefact, ID> {

    /**
     * Gets the service.
     *
     * @return the service
     */
    ArtefactService<A, ID> getService();

    /**
     * Checks if is accepted.
     *
     * @param file the file
     * @param attrs the attrs
     * @return true, if is accepted
     */
    boolean isAccepted(Path file, BasicFileAttributes attrs);

    /**
     * Checks if is accepted.
     *
     * @param type the type
     * @return true, if is accepted
     */
    boolean isAccepted(String type);

    /**
     * Parse the definition and produce artefacts.
     *
     * @param location the location
     * @param content the content
     * @return the list
     * @throws ParseException the parse exception
     */
    List<A> parse(String location, byte[] content) throws ParseException;

    /**
     * Returns the content whose checksum decides whether the definition at the given location has been
     * modified. By default the definition file's own bytes. A synchronizer whose artefact imports other
     * files by reference (e.g. CSVIM referencing CSV files) extends the result with the referenced
     * files' content, so that editing only a referenced file marks the definition MODIFIED and the
     * UPDATE flow re-processes it.
     *
     * @param location the definition location
     * @param content the definition file's own content
     * @return the content to checksum for change detection
     */
    default byte[] checksumContent(String location, byte[] content) {
        return content;
    }

    /**
     * Brings the stored artefacts of an unchanged definition in line with its file, before they are
     * retrieved in place of a parse. The rows are a copy of the file, and may hold more than it
     * declares: an earlier release did not remove what left the file. When it fails, nothing is
     * attempted from the rows until it succeeds: they may hold what the file dropped.
     *
     * @param location the definition location
     * @param content the definition file's own content, which the stored artefacts were parsed from
     * @throws ParseException the refusal of the file, which an earlier release accepted
     */
    default void followFile(String location, byte[] content) throws ParseException {}

    /**
     * Retrieve all the processed artefacts by the definition location.
     *
     * @param location the location
     * @return the list
     */
    List<A> retrieve(String location);

    /**
     * Retrieve all the processed artefacts by the definition location.
     *
     * @param artefact the artefact
     * @param lifecycle the lifecycle
     * @param message the message
     */
    void setStatus(A artefact, ArtefactLifecycle lifecycle, String message);

    /**
     * Complete.
     *
     * @param wrapper the topology wrapper
     * @param flow the flow
     * @return true, if successful
     */
    boolean complete(TopologyWrapper<A> wrapper, ArtefactPhase flow);

    /**
     * Cleanup.
     *
     * @param artefact the artefact
     */
    void cleanup(A artefact);

    /**
     * Whether the file of the artefact no longer declares it, although it is still there. Such an
     * artefact is cleaned up like one whose file is gone.
     *
     * @param artefact the artefact
     * @return true, if the artefact is only registered until it is cleaned up
     */
    default boolean isRetired(A artefact) {
        return false;
    }

    /**
     * Whether the last {@link #cleanup(Artefact)} of the artefact was refused by a collaborator, so the
     * artefact stays registered, {@code FAILED} with the reason. The cleanup is then attempted again:
     * in the same pass once another artefact is cleaned up, and by the retry of the failed artefacts.
     *
     * @param artefact the artefact whose source is gone or no longer declares it
     * @return true, if the artefact is still registered because its cleanup was refused
     */
    default boolean isCleanupRefused(A artefact) {
        return false;
    }

    /**
     * Set the callback.
     *
     * @param callback the new callback
     */
    void setCallback(SynchronizerCallback callback);

    /**
     * Gets the file extension.
     *
     * @return the file extension
     */
    String getFileExtension();

    /**
     * Gets the artefact type.
     *
     * @return the artefact type
     */
    String getArtefactType();

    /**
     * Checks if current syncronizer must have multitenant processing.
     *
     * @return true, if the execution must be multitenant
     */
    boolean multitenantExecution();

    /**
     * Perform finalization activities, if any
     */
    default void finishing() {}

}
