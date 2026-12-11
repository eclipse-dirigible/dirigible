/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.web.synchronizer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.eclipse.dirigible.components.base.artefact.ArtefactLifecycle;
import org.eclipse.dirigible.components.engine.web.domain.Expose;
import org.eclipse.dirigible.components.engine.web.exposure.ExposeManager;
import org.eclipse.dirigible.components.engine.web.service.ExposeService;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * The restriction of a project's {@code web.json} is the one its stored artefact carries, from the
 * moment the synchronizer exists and after every pass - not only while the process that parsed the
 * file is alive (#9262). A restart reads an unchanged artefact back without sending it through a
 * phase that registers it, and a {@code web.json} that no longer parses reaches no phase at all.
 */
class ExposesSynchronizerStoredRowsTest {

    /** The project the stored artefact restricts. */
    private static final String PROJECT = "stored-rows-probe";

    /** A second project, for the rows that come and go between passes. */
    private static final String OTHER_PROJECT = "stored-rows-other";

    /** A file under the exposed folder. */
    private static final String EXPOSED_FILE = PROJECT + "/ui/index.html";

    /** A file outside the exposed folder. */
    private static final String HIDDEN_FILE = PROJECT + "/data/customers.csv";

    /** The service the synchronizer reads the stored artefacts from. */
    private ExposeService exposeService;

    /**
     * The repository the synchronizer reads the files again from; it holds none unless a test adds one.
     */
    private IRepository repository;

    /**
     * Starts from what a new process has: no project registered.
     */
    @BeforeEach
    void setUp() {
        exposeService = mock(ExposeService.class);
        repository = mock(IRepository.class);
        when(repository.getResource(anyString())).thenReturn(mock(IResource.class));
        forgetProjects();
    }

    /**
     * The registered projects are static, so they are removed for the tests that follow.
     */
    @AfterEach
    void forgetProjects() {
        ExposeManager.unregisterProject(PROJECT);
        ExposeManager.unregisterProject(OTHER_PROJECT);
    }

    /**
     * After a restart: the artefact is stored as created and nothing is running, and the project is
     * restricted before any pass has run.
     */
    @Test
    void aStoredArtefactRestrictsItsProjectAsSoonAsTheSynchronizerExists() {
        assertTrue(ExposeManager.isPathExposed(HIDDEN_FILE), "A new process knows no project, so it serves all of it");
        store(expose(PROJECT, ArtefactLifecycle.CREATED, false, "ui"));

        new ExposesSynchronizer(exposeService, repository);

        assertTrue(ExposeManager.isPathExposed(EXPOSED_FILE), "The exposed folder is served");
        assertFalse(ExposeManager.isPathExposed(HIDDEN_FILE), "A file outside the exposed folder is refused");
    }

    /**
     * The stored paths restrict whatever state the row is in: another instance on the same SystemDB may
     * have marked it running, and a failed row still carries the last paths that were parsed.
     *
     * @param lifecycle the lifecycle the stored artefact carries
     */
    @ParameterizedTest
    @EnumSource(value = ArtefactLifecycle.class, names = {"CREATED", "UPDATED", "FAILED"})
    void theRestrictionDependsNeitherOnTheLifecycleNorOnRunning(ArtefactLifecycle lifecycle) {
        store(expose(PROJECT, lifecycle, true, "ui"));

        new ExposesSynchronizer(exposeService, repository);

        assertFalse(ExposeManager.isPathExposed(HIDDEN_FILE), "A file outside the exposed folder is refused");
    }

    /**
     * An artefact another instance stored never passes through a phase of this one; the end of the pass
     * registers it.
     */
    @Test
    void theEndOfAPassRestrictsAProjectWhoseArtefactAppearedWithoutAPhase() {
        ExposesSynchronizer synchronizer = new ExposesSynchronizer(exposeService, repository);
        store(expose(PROJECT, ArtefactLifecycle.CREATED, false, "ui"));

        synchronizer.finishing();

        assertTrue(ExposeManager.isPathExposed(EXPOSED_FILE), "The exposed folder is served");
        assertFalse(ExposeManager.isPathExposed(HIDDEN_FILE), "A file outside the exposed folder is refused");
    }

    /**
     * The end of the pass follows the stored paths when they changed.
     */
    @Test
    void theEndOfAPassServesThePathsTheStoredArtefactCarriesNow() {
        store(expose(PROJECT, ArtefactLifecycle.CREATED, false, "ui"));
        ExposesSynchronizer synchronizer = new ExposesSynchronizer(exposeService, repository);
        store(expose(PROJECT, ArtefactLifecycle.UPDATED, false, "data"));

        synchronizer.finishing();

        assertTrue(ExposeManager.isPathExposed(HIDDEN_FILE), "The folder exposed now is served");
        assertFalse(ExposeManager.isPathExposed(EXPOSED_FILE), "The folder exposed before is refused");
    }

    /**
     * A project whose artefact is gone is no longer restricted, and the others keep their restriction.
     */
    @Test
    void theEndOfAPassLiftsTheRestrictionOfAProjectWhoseArtefactIsGone() {
        store(expose(PROJECT, ArtefactLifecycle.CREATED, false, "ui"), expose(OTHER_PROJECT, ArtefactLifecycle.CREATED, false, "ui"));
        ExposesSynchronizer synchronizer = new ExposesSynchronizer(exposeService, repository);
        store(expose(PROJECT, ArtefactLifecycle.CREATED, false, "ui"));

        synchronizer.finishing();

        assertTrue(ExposeManager.isPathExposed(OTHER_PROJECT + "/data/customers.csv"), "A project without an artefact is served whole");
        assertFalse(ExposeManager.isPathExposed(HIDDEN_FILE), "The project whose artefact stayed is still restricted");
    }

    /**
     * A {@code web.json} without an {@code exposes} list restricts nothing.
     */
    @Test
    void anArtefactWithoutExposesLeavesItsProjectUnrestricted() {
        store(expose(PROJECT, ArtefactLifecycle.CREATED, false, (String[]) null));

        new ExposesSynchronizer(exposeService, repository);

        assertTrue(ExposeManager.isPathExposed(HIDDEN_FILE), "Nothing is restricted without an exposes list");
    }

    /**
     * A stored artefact whose {@code web.json} could not be read refuses all of its project, the folder
     * an earlier version exposed included, before any pass has run.
     */
    @Test
    void aStoredArtefactOfAnUnreadableWebJsonRefusesItsWholeProject() {
        store(unreadable(PROJECT));

        new ExposesSynchronizer(exposeService, repository);

        assertFalse(ExposeManager.isPathExposed(EXPOSED_FILE), "Nothing of the project is served");
        assertFalse(ExposeManager.isPathExposed(HIDDEN_FILE), "Nothing of the project is served");
        assertTrue(ExposeManager.isProjectUnreadable(EXPOSED_FILE), "The refusal names its reason");
    }

    /**
     * The end of the pass follows an artefact that became readable, and one that stopped being.
     */
    @Test
    void theEndOfAPassFollowsAnArtefactInAndOutOfBeingReadable() {
        store(unreadable(PROJECT));
        ExposesSynchronizer synchronizer = new ExposesSynchronizer(exposeService, repository);

        store(expose(PROJECT, ArtefactLifecycle.UPDATED, false, "ui"));
        synchronizer.finishing();
        assertTrue(ExposeManager.isPathExposed(EXPOSED_FILE), "The exposed folder is served once the file is read");
        assertFalse(ExposeManager.isPathExposed(HIDDEN_FILE), "A file outside the exposed folder is refused");
        assertFalse(ExposeManager.isProjectUnreadable(HIDDEN_FILE), "That refusal is the ordinary one");

        store(unreadable(PROJECT));
        synchronizer.finishing();
        assertFalse(ExposeManager.isPathExposed(EXPOSED_FILE), "Nothing of the project is served again");
    }

    /**
     * A project whose unreadable artefact is gone - its {@code web.json} was removed - is served whole.
     */
    @Test
    void theEndOfAPassLiftsTheRefusalOfAProjectWhoseUnreadableArtefactIsGone() {
        store(unreadable(PROJECT));
        ExposesSynchronizer synchronizer = new ExposesSynchronizer(exposeService, repository);
        store();

        synchronizer.finishing();

        assertTrue(ExposeManager.isPathExposed(HIDDEN_FILE), "A project without an artefact is served whole");
    }

    /**
     * Only the {@code web.json} directly in the project's folder is the project's. A file of that name
     * deeper in the project - a library's, a translation's - stored by an earlier version neither lifts
     * the restriction nor refuses the project, whatever order the artefacts are read in.
     */
    @Test
    void aStoredArtefactOfAWebJsonDeeperInTheProjectIsIgnored() {
        Expose nestedWithoutExposes = expose(PROJECT, ArtefactLifecycle.CREATED, false, (String[]) null);
        nestedWithoutExposes.setLocation("/" + PROJECT + "/ui/vendor/web.json");
        Expose nestedUnreadable = unreadable(PROJECT);
        nestedUnreadable.setLocation("/" + PROJECT + "/data/web.json");
        store(expose(PROJECT, ArtefactLifecycle.CREATED, false, "ui"), nestedWithoutExposes, nestedUnreadable);

        new ExposesSynchronizer(exposeService, repository);

        assertTrue(ExposeManager.isPathExposed(EXPOSED_FILE), "The exposed folder is served");
        assertFalse(ExposeManager.isPathExposed(HIDDEN_FILE), "A file outside the exposed folder is refused");
        assertFalse(ExposeManager.isProjectUnreadable(HIDDEN_FILE), "That refusal is the ordinary one");
    }

    /**
     * A row an earlier version stored for {@code "ui,data"} reads back as two paths, and its file is
     * unchanged, so no pass parses it again. The file is read when the process starts, and the row is
     * corrected to what a pass decides for that file: the project is refused, and the row is fatal with
     * the reason.
     */
    @Test
    void aStoredRowThatSplitAPathContainingACommaIsCorrectedFromTheFile() {
        Expose stored = expose(PROJECT, ArtefactLifecycle.CREATED, false, "ui", "data");
        store(stored);
        file(stored.getLocation(), "{\"exposes\":[\"ui,data\"]}");

        new ExposesSynchronizer(exposeService, repository);

        assertTrue(ExposeManager.isProjectUnreadable(HIDDEN_FILE), "The project is refused");
        assertFalse(ExposeManager.isPathExposed(HIDDEN_FILE), "... the folder the split row exposed too");
        assertFalse(ExposeManager.isPathExposed(EXPOSED_FILE), "... and every other file");
        verify(exposeService).save(stored);
        assertNotNull(stored.getParseError(), "The row carries the reason");
        assertEquals(ArtefactLifecycle.FATAL, stored.getLifecycle(), "... and is fatal, for the Problems view");
    }

    /**
     * A row that says what its file says is registered as it is and not written.
     */
    @Test
    void aStoredRowMatchingItsFileIsNotRewritten() {
        Expose stored = expose(PROJECT, ArtefactLifecycle.CREATED, false, "ui", "data");
        store(stored);
        file(stored.getLocation(), "{\"exposes\":[\"ui\",\"data\"]}");

        new ExposesSynchronizer(exposeService, repository);

        assertTrue(ExposeManager.isPathExposed(HIDDEN_FILE), "Both exposed folders are served");
        assertFalse(ExposeManager.isPathExposed(PROJECT + "/secret/key.csv"), "Another folder is refused");
        verify(exposeService, never()).save(any());
    }

    /**
     * A row whose file is gone is left to the cleanup of the next pass, and restricts until then.
     */
    @Test
    void aStoredRowWithoutItsFileStillRestricts() {
        store(expose(PROJECT, ArtefactLifecycle.CREATED, false, "ui"));

        new ExposesSynchronizer(exposeService, repository);

        assertFalse(ExposeManager.isPathExposed(HIDDEN_FILE), "A file outside the exposed folder is refused");
        verify(exposeService, never()).save(any());
    }

    /**
     * Makes the repository hold a project's {@code web.json}.
     *
     * @param location the registry-relative location
     * @param content the content
     */
    private void file(String location, String content) {
        IResource resource = mock(IResource.class);
        when(resource.exists()).thenReturn(true);
        when(resource.getContent()).thenReturn(content.getBytes(StandardCharsets.UTF_8));
        when(repository.getResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + location)).thenReturn(resource);
    }

    /**
     * A stored artefact whose {@code web.json} could not be read.
     *
     * @param project the project
     * @return the artefact
     */
    private static Expose unreadable(String project) {
        Expose expose = expose(project, ArtefactLifecycle.FATAL, false, (String[]) null);
        expose.setParseError("The web.json cannot be read");
        return expose;
    }

    /**
     * Makes the service answer the given artefacts as the stored ones.
     *
     * @param stored the stored artefacts
     */
    private void store(Expose... stored) {
        when(exposeService.getAll()).thenReturn(List.of(stored));
    }

    /**
     * A stored artefact, as the synchronizer's service reads it back.
     *
     * @param project the project
     * @param lifecycle the lifecycle
     * @param running whether the row is marked running
     * @param exposes the exposed paths, {@code null} for none declared
     * @return the artefact
     */
    private static Expose expose(String project, ArtefactLifecycle lifecycle, boolean running, String... exposes) {
        Expose expose = new Expose("/" + project + "/web.json", project, "", exposes);
        expose.setProject(project);
        expose.setLifecycle(lifecycle);
        expose.setRunning(running);
        return expose;
    }
}
