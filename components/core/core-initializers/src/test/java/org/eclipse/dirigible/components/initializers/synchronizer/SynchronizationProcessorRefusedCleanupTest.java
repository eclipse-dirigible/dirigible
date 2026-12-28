/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.initializers.synchronizer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.components.base.artefact.Artefact;
import org.eclipse.dirigible.components.base.artefact.ArtefactService;
import org.eclipse.dirigible.components.base.registry.RegistryMutationTracker;
import org.eclipse.dirigible.components.base.synchronizer.SynchronizationWatcher;
import org.eclipse.dirigible.components.base.synchronizer.Synchronizer;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.initializers.definition.DefinitionService;
import org.eclipse.dirigible.components.initializers.synchronizer.tenants.TenantArtefactLedgerService;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IResource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;

/**
 * An artefact whose source is gone and whose cleanup is refused because another one still needs it
 * is attempted again in the pass that cleans up the other one, and by the retry of the failed
 * artefacts when nothing in the pass frees it (#9845).
 */
class SynchronizationProcessorRefusedCleanupTest {

    private static final String TYPE = "view";

    @TempDir
    Path registry;

    private final List<Artefact> registered = new ArrayList<>();
    private final List<String> attempts = new ArrayList<>();
    private final Set<String> retired = new HashSet<>();
    private final Map<String, String> readBy = new HashMap<>();

    private boolean sourceExists;

    private SynchronizationProcessor processor;

    @BeforeEach
    @SuppressWarnings({"unchecked", "rawtypes"})
    void bootTheProcessor() {
        Configuration.set("DIRIGIBLE_SYNCHRONIZER_FAILED_RETRY_INTERVAL_SECONDS", "0");
        IRepository repository = mock(IRepository.class);
        when(repository.getInternalResourcePath(anyString())).thenReturn(registry.toString());
        IResource source = mock(IResource.class);
        when(source.exists()).thenAnswer(invocation -> sourceExists);
        when(repository.getResource(anyString())).thenReturn(source);

        ArtefactService service = mock(ArtefactService.class);
        when(service.getAll()).thenAnswer(invocation -> List.copyOf(registered));
        Synchronizer synchronizer = mock(Synchronizer.class);
        when(synchronizer.getService()).thenReturn(service);
        when(synchronizer.getArtefactType()).thenReturn(TYPE);
        when(synchronizer.isAccepted(TYPE)).thenReturn(true);
        when(synchronizer.isRetired(any())).thenAnswer(invocation -> retired.contains(invocation.<Artefact>getArgument(0)
                                                                                                .getName()));
        when(synchronizer.isCleanupRefused(any())).thenAnswer(invocation -> registered.contains(invocation.getArgument(0)));
        doAnswer(invocation -> {
            Artefact artefact = invocation.getArgument(0);
            attempts.add(artefact.getName());
            String reader = readBy.get(artefact.getName());
            if (registered.stream()
                          .noneMatch(other -> other.getName()
                                                   .equals(reader))) {
                registered.remove(artefact);
            }
            return null;
        }).when(synchronizer)
          .cleanup(any());

        List<Synchronizer<?, ?>> synchronizers = new ArrayList<>();
        synchronizers.add(synchronizer);
        DefinitionService definitionService = mock(DefinitionService.class);
        when(definitionService.getAll()).thenReturn(List.of());
        processor = new SynchronizationProcessor(repository, synchronizers, definitionService, mock(SynchronizationWatcher.class),
                new RegistryMutationTracker(), mock(TenantContext.class), mock(TenantArtefactLedgerService.class),
                mock(ObjectProvider.class));
        processor.prepareSynchronizers();
    }

    @AfterEach
    void resetTheConfiguration() {
        Configuration.remove("DIRIGIBLE_SYNCHRONIZER_FAILED_RETRY_INTERVAL_SECONDS");
    }

    @Test
    void aChainIsCleanedUpInOnePassWhateverItsOrder() {
        register("base", "middle", "top");
        readBy.put("base", "middle");
        readBy.put("middle", "top");

        processor.processSynchronizers();

        assertTrue(registered.isEmpty(), registered.toString());
        assertFalse(processor.isFailedRetryPending());
    }

    @Test
    void whatStaysRefusedIsRetriedLater() {
        register("base", "reader");
        readBy.put("base", "reader");
        readBy.put("reader", "reader");

        processor.processSynchronizers();

        assertEquals(List.of("base", "reader", "base", "reader"), attempts, "one more attempt, as the first one freed nothing");
        assertTrue(processor.isFailedRetryPending(), "an idle instance attempts it again");

        readBy.clear();
        processor.processSynchronizers();

        assertTrue(registered.isEmpty(), registered.toString());
        assertFalse(processor.isFailedRetryPending());
    }

    @Test
    void onlyWhatItsFileNoLongerDeclaresIsCleanedUpWhileTheFileIsThere() {
        sourceExists = true;
        register("declared", "retired");
        retired.add("retired");

        processor.processSynchronizers();

        assertEquals(List.of("retired"), attempts);
        assertEquals(1, registered.size());
    }

    private void register(String... names) {
        for (String name : names) {
            registered.add(new Artefact("/project/" + name + ".view", name, TYPE, "", null) {});
        }
    }
}
