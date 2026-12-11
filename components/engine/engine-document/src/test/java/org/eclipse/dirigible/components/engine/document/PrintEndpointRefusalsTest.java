/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.document;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import java.io.IOException;
import java.util.Map;

import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.engine.document.PrintTemplateException.Reason;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * A refused template operation reaches the Print Templates page as a catalog sentence; a template
 * that is not there, a CMS grant that does not allow it and a failed CMS access carry no text,
 * since theirs names CMS paths.
 */
class PrintEndpointRefusalsTest {

    private final PrintTemplateCatalog catalog = mock(PrintTemplateCatalog.class);

    private final PrintEndpoint endpoint = new PrintEndpoint(catalog, mock(PrintImageResolver.class));

    @Test
    void aConflictIsARefusalWithItsSentence() throws Exception {
        doThrow(new PrintTemplateException(Refusal.conflict("application-core:refusals.print.alreadyExists",
                "The print template {name} already exists.", "name", "acme"))).when(catalog)
                                                                              .delete(any(), any(), any(), any());

        Refusal refused = assertThrows(Refusal.class, () -> endpoint.deleteTemplate("Invoice", "acme", "en", null));

        assertEquals(HttpStatus.CONFLICT, refused.getStatus());
        assertEquals("application-core:refusals.print.alreadyExists", refused.getMessageKey());
        assertEquals(Map.of("name", "acme"), refused.getMessageParams());
    }

    @Test
    void anInvalidValueIsABadRequestRefusal() throws Exception {
        doThrow(new PrintTemplateException(
                Refusal.badRequest("application-core:refusals.print.empty", "The print template is empty."))).when(catalog)
                                                                                                             .write(any(), any(), any(),
                                                                                                                     any(), any());

        Refusal refused = assertThrows(Refusal.class, () -> endpoint.writeTemplate("Invoice", "acme", "en", "", null));

        assertEquals(HttpStatus.BAD_REQUEST, refused.getStatus());
        assertEquals("application-core:refusals.print.empty", refused.getMessageKey());
    }

    @Test
    void aMissingTemplateIsABare404() throws Exception {
        doThrow(new PrintTemplateException(Reason.NOT_FOUND, "No print template [acme] in /Templates/x/Print/en")).when(catalog)
                                                                                                                  .read(any(), any(), any(),
                                                                                                                          any());

        ResponseStatusException missing =
                assertThrows(ResponseStatusException.class, () -> endpoint.readTemplate("Invoice", "acme", "en", null));

        assertEquals(HttpStatus.NOT_FOUND, missing.getStatusCode());
        assertNull(missing.getReason());
    }

    @Test
    void aFailedCmsAccessIsABare500() throws Exception {
        doThrow(new IOException("disk full")).when(catalog)
                                             .delete(any(), any(), any(), any());

        ResponseStatusException failed =
                assertThrows(ResponseStatusException.class, () -> endpoint.deleteTemplate("Invoice", "acme", "en", null));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, failed.getStatusCode());
        assertNull(failed.getReason());
    }
}
