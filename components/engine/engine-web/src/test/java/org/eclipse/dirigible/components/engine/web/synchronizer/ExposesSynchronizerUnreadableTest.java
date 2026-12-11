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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.text.ParseException;
import java.util.HashMap;
import java.util.List;

import org.eclipse.dirigible.components.base.artefact.ArtefactLifecycle;
import org.eclipse.dirigible.components.base.artefact.ArtefactPhase;
import org.eclipse.dirigible.components.base.artefact.topology.TopologyWrapper;
import org.eclipse.dirigible.components.base.synchronizer.SynchronizerCallback;
import org.eclipse.dirigible.components.engine.web.domain.Expose;
import org.eclipse.dirigible.components.engine.web.exposure.ExposeManager;
import org.eclipse.dirigible.components.engine.web.service.ExposeService;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IResource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A {@code web.json} that cannot be read is not a file without restrictions: what it meant to
 * expose is unknown, so nothing of its project is served, and the artefact is registered as fatal
 * with the reason, which is what the Problems view and the health census report (#9262). It is
 * parsed into an artefact carrying that reason instead of being refused as a definition, so that
 * the refusal is stored and every process that reads the artefact applies it.
 */
class ExposesSynchronizerUnreadableTest {

    /** The project whose {@code web.json} the tests parse. */
    private static final String PROJECT = "unreadable-probe";

    /** The name of the file. */
    private static final String FILE = "web.json";

    /** The location of the project's {@code web.json}. */
    private static final String LOCATION = "/" + PROJECT + "/" + FILE;

    /** A file under the folder the readable {@code web.json} exposes. */
    private static final String EXPOSED_FILE = PROJECT + "/ui/index.html";

    /** A file outside that folder. */
    private static final String HIDDEN_FILE = PROJECT + "/data/customers.csv";

    /** A readable {@code web.json}. */
    private static final String READABLE = "{ \"exposes\": [ \"ui\" ] }";

    /** A {@code web.json} cut off in the middle of its list. */
    private static final String TRUNCATED = "{ \"exposes\": [ \"ui\"";

    /** The synchronizer under test. */
    private ExposesSynchronizer synchronizer;

    /** The service the synchronizer stores the artefacts through. */
    private ExposeService exposeService;

    /** The repository, which holds no file the synchronizer reads again when it starts. */
    private IRepository repository;

    /**
     * Wires the synchronizer over a service that stores nothing and a callback that writes the
     * registered state onto the artefact, as the synchronization processor does.
     */
    @BeforeEach
    void setUp() {
        exposeService = mock(ExposeService.class);
        when(exposeService.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        repository = mock(IRepository.class);
        when(repository.getResource(anyString())).thenReturn(mock(IResource.class));
        synchronizer = new ExposesSynchronizer(exposeService, repository);

        SynchronizerCallback callback = mock(SynchronizerCallback.class);
        doAnswer(invocation -> {
            TopologyWrapper<?> wrapper = invocation.getArgument(1);
            synchronizer.setStatus((Expose) wrapper.getArtefact(), invocation.getArgument(2), invocation.getArgument(3));
            return null;
        }).when(callback)
          .registerState(any(), any(TopologyWrapper.class), any(ArtefactLifecycle.class), anyString());
        synchronizer.setCallback(callback);
    }

    /**
     * The registered projects are static, so the probe is removed for the tests that follow.
     */
    @AfterEach
    void forgetProject() {
        ExposeManager.unregisterProject(PROJECT);
    }

    /**
     * Content that is not a {@code web.json} - cut off, of the wrong shape, or empty - yields the
     * project's artefact with the reason, instead of failing the definition. So does an exposed path
     * the stored artefact cannot hold as written: a {@code null} failed the save and left the project
     * served whole, and a comma or a surrounding blank came back from the stored column as other paths
     * than the file's.
     *
     * @param content the content of the file
     * @throws ParseException never, which is the point
     */
    @ParameterizedTest
    @ValueSource(strings = {TRUNCATED, "{ \"exposes\": \"ui\" }", "[ \"ui\" ]", "", "   ", "{ \"exposes\": [ \"ui\", null ] }",
            "{ \"exposes\": [ \"ui,data\" ] }", "{ \"exposes\": [ \" ui\" ] }", "{ \"exposes\": [ \"ui \" ] }"})
    void contentThatCannotBeReadYieldsAnArtefactCarryingTheReason(String content) throws ParseException {
        List<Expose> parsed = synchronizer.parseImpl(LOCATION, content.getBytes(StandardCharsets.UTF_8));

        assertEquals(1, parsed.size(), "The project keeps one artefact for its web.json");
        Expose expose = parsed.get(0);
        assertNotNull(expose.getParseError(), "The artefact carries why the file could not be read");
        assertNull(expose.getExposes(), "Nothing is read out of such a file");
        assertEquals(PROJECT, expose.getName(), "The artefact is the project's");
        assertEquals(LOCATION, expose.getLocation(), "The artefact stays at the file's location");
    }

    /**
     * Only the {@code web.json} directly in the project's folder is the project's: a file of that name
     * deeper in the project yields no artefact, however it reads, and a file whose name merely ends
     * with it is not collected at all.
     *
     * @throws ParseException from the synchronizer
     */
    @Test
    void onlyTheWebJsonInTheProjectFolderIsTheProjects() throws ParseException {
        assertTrue(synchronizer.parseImpl("/" + PROJECT + "/ui/vendor/web.json", "{}".getBytes(StandardCharsets.UTF_8))
                               .isEmpty(),
                "A readable web.json deeper in the project is not the project's");
        assertTrue(synchronizer.parseImpl("/" + PROJECT + "/data/web.json", TRUNCATED.getBytes(StandardCharsets.UTF_8))
                               .isEmpty(),
                "An unreadable one is not either");
        verify(exposeService, never()).save(any());

        assertTrue(synchronizer.isAccepted(Path.of("/registry", PROJECT, FILE), null), "The project's web.json is collected");
        assertFalse(synchronizer.isAccepted(Path.of("/registry", PROJECT, "my" + FILE), null), "A name ending with it is not");
    }

    /**
     * A file that is read restricts as before, and a file without an {@code exposes} list is a readable
     * one that restricts nothing.
     *
     * @throws ParseException from the synchronizer
     */
    @Test
    void contentThatIsReadCarriesNoReason() throws ParseException {
        Expose restricting = synchronizer.parseImpl(LOCATION, READABLE.getBytes(StandardCharsets.UTF_8))
                                         .get(0);
        assertNull(restricting.getParseError(), "A readable file carries no reason");
        assertArrayEquals(new String[] {"ui"}, restricting.getExposes(), "The exposed paths are the file's");

        Expose unrestricting = synchronizer.parseImpl(LOCATION, "{}".getBytes(StandardCharsets.UTF_8))
                                           .get(0);
        assertNull(unrestricting.getParseError(), "A file without an exposes list is readable");
        assertNull(unrestricting.getExposes(), "... and exposes nothing in particular");
    }

    /**
     * A file cannot declare itself unreadable or readable: the reason is the parser's alone.
     *
     * @throws ParseException from the synchronizer
     */
    @Test
    void theReasonCannotBeSetFromTheFile() throws ParseException {
        String content = "{ \"exposes\": [ \"ui\" ], \"parseError\": \"from the file\" }";

        Expose expose = synchronizer.parseImpl(LOCATION, content.getBytes(StandardCharsets.UTF_8))
                                    .get(0);

        assertNull(expose.getParseError(), "A readable file carries no reason, whatever it says");
    }

    /**
     * Fixing the file updates the artefact the unreadable one stored, and clears the reason.
     *
     * @throws ParseException from the synchronizer
     */
    @Test
    void aReadableFileReplacesTheUnreadableArtefact() throws ParseException {
        Expose stored = synchronizer.parseImpl(LOCATION, TRUNCATED.getBytes(StandardCharsets.UTF_8))
                                    .get(0);
        stored.setId(42L);
        when(exposeService.findByKey(stored.getKey())).thenReturn(stored);

        Expose fixed = synchronizer.parseImpl(LOCATION, READABLE.getBytes(StandardCharsets.UTF_8))
                                   .get(0);

        assertEquals(42L, fixed.getId(), "The same artefact is updated");
        assertNull(fixed.getParseError(), "The reason is gone with the cause");
    }

    /**
     * A new unreadable {@code web.json}: nothing of the project is served, and the artefact is fatal
     * with the reason - never created, which would read as a file in order.
     *
     * @throws ParseException from the synchronizer
     */
    @Test
    void aNewUnreadableWebJsonRefusesItsProjectAndIsRegisteredFatal() throws ParseException {
        Expose expose = parsed(TRUNCATED, ArtefactLifecycle.NEW);

        assertTrue(synchronizer.completeImpl(wrapper(expose), ArtefactPhase.CREATE), "Nothing is left to retry until the file changes");

        assertEquals(ArtefactLifecycle.FATAL, expose.getLifecycle(), "An unreadable web.json must not read as created");
        assertEquals(expose.getParseError(), expose.getError(), "The recorded error is the reason the file could not be read");
        assertFalse(ExposeManager.isPathExposed(EXPOSED_FILE), "Nothing of the project is served");
        assertFalse(ExposeManager.isPathExposed(HIDDEN_FILE), "Nothing of the project is served");
        assertTrue(ExposeManager.isProjectUnreadable(HIDDEN_FILE), "The refusal names its reason");
    }

    /**
     * A {@code web.json} that was read and no longer is gets the same treatment: the paths it exposed
     * before are not kept.
     *
     * @throws ParseException from the synchronizer
     */
    @Test
    void aWebJsonThatStoppedBeingReadableRefusesItsProjectToo() throws ParseException {
        synchronizer.completeImpl(wrapper(parsed(READABLE, ArtefactLifecycle.NEW)), ArtefactPhase.CREATE);
        assertTrue(ExposeManager.isPathExposed(EXPOSED_FILE), "The exposed folder is served while the file is read");
        Expose broken = parsed(TRUNCATED, ArtefactLifecycle.MODIFIED);

        assertTrue(synchronizer.completeImpl(wrapper(broken), ArtefactPhase.UPDATE));

        assertEquals(ArtefactLifecycle.FATAL, broken.getLifecycle(), "An unreadable web.json must not read as updated");
        assertFalse(ExposeManager.isPathExposed(EXPOSED_FILE), "The folder exposed before is refused with the rest");
    }

    /**
     * Fixing the file serves the project by its paths again.
     *
     * @throws ParseException from the synchronizer
     */
    @Test
    void aFixedWebJsonServesItsProjectByItsPathsAgain() throws ParseException {
        synchronizer.completeImpl(wrapper(parsed(TRUNCATED, ArtefactLifecycle.NEW)), ArtefactPhase.CREATE);
        Expose fixed = parsed(READABLE, ArtefactLifecycle.MODIFIED);

        assertTrue(synchronizer.completeImpl(wrapper(fixed), ArtefactPhase.UPDATE));

        assertEquals(ArtefactLifecycle.UPDATED, fixed.getLifecycle(), "The fixed file reads as updated");
        assertTrue(ExposeManager.isPathExposed(EXPOSED_FILE), "The exposed folder is served");
        assertFalse(ExposeManager.isPathExposed(HIDDEN_FILE), "A file outside the exposed folder is refused");
        assertFalse(ExposeManager.isProjectUnreadable(HIDDEN_FILE), "That refusal is the ordinary one");
    }

    /**
     * The artefact of the given content, in the lifecycle the processor gives it after the parse.
     *
     * @param content the content of the project's {@code web.json}
     * @param lifecycle the lifecycle
     * @return the artefact
     * @throws ParseException from the synchronizer
     */
    private Expose parsed(String content, ArtefactLifecycle lifecycle) throws ParseException {
        Expose expose = synchronizer.parseImpl(LOCATION, content.getBytes(StandardCharsets.UTF_8))
                                    .get(0);
        expose.setLifecycle(lifecycle);
        return expose;
    }

    private TopologyWrapper<Expose> wrapper(Expose expose) {
        return new TopologyWrapper<>(expose, new HashMap<>(), synchronizer);
    }
}
