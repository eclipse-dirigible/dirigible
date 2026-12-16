/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.cms.documents;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.engine.cms.CmisObjectNotFoundException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * How the Documents endpoint answers what the service refuses or fails at: a refusal passes to the
 * platform's refusal handler as it is, and no other failure's text reaches the body (dirigible
 * #8856).
 */
class DocumentsEndpointTest {

    private final DocumentsService documentsService = mock(DocumentsService.class);
    private final DocumentsEndpoint endpoint = new DocumentsEndpoint(documentsService, mock(DocumentZipService.class));

    @Test
    void aBlankNameIsRefusedAboutTheNameInput() {
        Refusal refusal = assertThrows(Refusal.class, () -> endpoint.rename(Map.of("path", "/docs/a.txt", "name", " "), null));

        assertEquals(HttpStatus.BAD_REQUEST, refusal.getStatus());
        assertEquals("application-core:refusals.cms.nameRequired", refusal.getMessageKey());
        assertEquals("name", refusal.getField());
        verifyNoInteractions(documentsService);
    }

    @Test
    void aMissingPathIsRefusedAboutThePathInput() {
        Refusal refusal = assertThrows(Refusal.class, () -> endpoint.rename(Map.of("name", "b.txt"), null));

        assertEquals("application-core:refusals.cms.pathRequired", refusal.getMessageKey());
        assertEquals("path", refusal.getField());
    }

    @Test
    void aRefusalOfTheServicePassesUnchanged() throws IOException {
        Refusal refused = Refusal.conflict("application-core:refusals.cms.nameTaken", "An item named {name} already exists in this folder.",
                "name", "b.txt");
        doThrow(refused).when(documentsService)
                        .rename(anyString(), anyString(), any());

        assertSame(refused, assertThrows(Refusal.class, () -> endpoint.rename(Map.of("path", "/docs/a.txt", "name", "b.txt"), null)));
    }

    @Test
    void aDeniedPathIsForbiddenWithoutText() throws IOException {
        doThrow(new DocumentAccessDeniedException("/secret")).when(documentsService)
                                                             .delete(any(), anyBoolean(), any());

        ResponseStatusException answer = assertThrows(ResponseStatusException.class, () -> endpoint.delete(List.of("/secret"), true, null));

        assertEquals(HttpStatus.FORBIDDEN, answer.getStatusCode());
        assertNull(answer.getReason());
    }

    @Test
    void aMissingDocumentIsNotFoundWithoutText() throws IOException {
        doThrow(new DocumentNotFoundException("/docs/gone.txt")).when(documentsService)
                                                                .read(anyString(), any());

        ResponseStatusException answer = assertThrows(ResponseStatusException.class, () -> endpoint.download("/docs/gone.txt", null));

        assertEquals(HttpStatus.NOT_FOUND, answer.getStatusCode());
        assertNull(answer.getReason());
    }

    @Test
    void aFailureOfTheCmsIsAnInternalErrorWithoutItsText() throws IOException {
        doThrow(new IOException("Object with id: /docs/a.txt does not exist")).when(documentsService)
                                                                              .rename(anyString(), anyString(), any());

        ResponseStatusException answer =
                assertThrows(ResponseStatusException.class, () -> endpoint.rename(Map.of("path", "/docs/a.txt", "name", "b.txt"), null));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, answer.getStatusCode());
        assertNull(answer.getReason());
    }

    @Test
    void anObjectThatIsGoneIsAConflictNamingItWhicheverProviderSaidSo() throws IOException {
        doThrow(new CmisObjectNotFoundException("/docs/a.txt")).when(documentsService)
                                                               .delete(any(), anyBoolean(), any());

        Refusal refusal = assertThrows(Refusal.class, () -> endpoint.delete(List.of("/docs/a.txt"), true, null));

        assertEquals(HttpStatus.CONFLICT, refusal.getStatus());
        assertEquals("application-core:refusals.cms.itemGone", refusal.getMessageKey());
        assertEquals("a.txt", refusal.getMessageParams()
                                     .get("name"));
    }
}
